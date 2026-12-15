import Foundation
import Network

@MainActor protocol SyncConnection: AnyObject {
    func start(_ update: @escaping (NWConnection.State, NWPath.UnsatisfiedReason?) -> Void)
    func read(maximum: Int, completion: @escaping (Data?, Bool, NWError?) -> Void)
    func cancel()
}

extension NWConnection: SyncConnection {
    func start(_ update: @escaping (State, NWPath.UnsatisfiedReason?) -> Void) {
        stateUpdateHandler = { [weak self] state in update(state, self?.currentPath?.unsatisfiedReason) }
        start(queue: .main)
    }

    func read(maximum: Int, completion: @escaping (Data?, Bool, NWError?) -> Void) {
        receive(minimumIncompleteLength: 1, maximumLength: maximum) { data, _, eof, error in
            completion(data, eof, error)
        }
    }
}

@MainActor final class SyncLan {
    enum Status: Equatable {
        case connecting, permissionNeeded, denied, reading, failed, received(Data)
    }

    typealias Wait = @MainActor (ContinuousClock.Instant) async throws -> Void
    private let wait: Wait
    private let connection: SyncConnection
    private let length: Int
    private let update: (Status) -> Void
    private var timer: Task<Void, Never>?
    private var startTime = ContinuousClock.now
    private var pausedAt: ContinuousClock.Instant?
    private var reading = false
    private var prefix = Data()
    private var body = Data()

    init(connection: SyncConnection, header: SyncHeader, wait: @escaping Wait, update: @escaping (Status) -> Void) {
        self.connection = connection
        self.length = header.len
        self.wait = wait
        self.update = update
    }

    func start() {
        update(.connecting)
        schedule()
        connection.start { [weak self] state, reason in self?.handle(state, reason) }
    }

    func cancel() {
        timer?.cancel()
        timer = nil
        connection.cancel()
    }

    private func finish(_ status: Status) {
        cancel()
        update(status)
    }

    // 權限框開著時保留連線。工作階段的 120 秒由接收端從頭碼起算，不隨重試重設。
    private func handle(_ state: NWConnection.State, _ reason: NWPath.UnsatisfiedReason?) {
        guard timer != nil else { return }
        let now = ContinuousClock.now
        if case .waiting = state, reason == .localNetworkDenied {
            timer?.cancel()
            pausedAt = pausedAt ?? now
            update(.permissionNeeded)
            return
        }
        if let pausedAt {
            startTime += now - pausedAt
            self.pausedAt = nil
            update(.connecting)
            schedule()
        }
        switch state {
        case .ready:
            guard !reading else { return }
            reading = true
            schedule()
            update(.reading)
            readNext()
        case .failed:
            finish(reason == .localNetworkDenied ? .denied : .failed)
        default: break
        }
    }

    private func schedule() {
        timer?.cancel()
        let deadline = startTime + (reading ? .seconds(5) : .milliseconds(1500))
        timer = Task { [weak self, wait] in
            do { try await wait(deadline) } catch { return }
            self?.finish(.failed)
        }
    }

    private func readNext() {
        let remaining = prefix.count < 4 ? 4 - prefix.count : length - body.count
        connection.read(maximum: min(remaining, 64 * 1024)) { [weak self] data, eof, error in
            guard let self, self.timer != nil else { return }
            guard error == nil, let data, !data.isEmpty else { return self.finish(.failed) }
            if self.prefix.count < 4 {
                self.prefix.append(data)
                if self.prefix.count == 4 {
                    let size = self.prefix.reduce(0) { $0 * 256 + Int($1) }
                    guard size == self.length else { return self.finish(.failed) }
                    self.body.reserveCapacity(size)
                }
            } else {
                self.body.append(data)
                if self.body.count == self.length { return self.finish(.received(self.body)) }
            }
            if eof { return self.finish(.failed) }
            self.readNext()
        }
    }
}
