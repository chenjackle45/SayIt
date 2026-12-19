import Foundation
import Network

@MainActor protocol SyncConnection: AnyObject {
    func start(_ update: @escaping (NWConnection.State, NWPath.UnsatisfiedReason?) -> Void)
    func write(_ data: Data, completion: @escaping (NWError?) -> Void)
    func read(maximum: Int, completion: @escaping (Data?, Bool, NWError?) -> Void)
    func cancel()
}

extension NWConnection: SyncConnection {
    func start(_ update: @escaping (State, NWPath.UnsatisfiedReason?) -> Void) {
        stateUpdateHandler = { [weak self] state in update(state, self?.currentPath?.unsatisfiedReason) }
        start(queue: .main)
    }

    func write(_ data: Data, completion: @escaping (NWError?) -> Void) {
        send(content: data, completion: .contentProcessed(completion))
    }

    func read(maximum: Int, completion: @escaping (Data?, Bool, NWError?) -> Void) {
        receive(minimumIncompleteLength: 1, maximumLength: maximum) { data, _, eof, error in
            completion(data, eof, error)
        }
    }
}

@MainActor final class SyncLan {
    enum Status: Equatable {
        case prompt(Int), wrong(Int), closed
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
    private let request: Data?
    private let hello: Bool
    private var prefixSize: Int
    private var prefix = Data()
    private var body = Data()

    init(connection: SyncConnection, header: SyncHeader, pin: String? = nil, wait: @escaping Wait, update: @escaping (Status) -> Void) {
        self.connection = connection
        hello = header.requiresPin && pin == nil
        request = header.requiresPin ? header.request(pin: pin) : nil
        prefixSize = header.requiresPin ? 7 : 4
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
            if let request {
                connection.write(request) { [weak self] error in
                    guard let self, self.timer != nil else { return }
                    if error != nil { return self.finish(.failed) }
                    self.readNext()
                }
            } else { readNext() }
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
        let remaining = prefix.count < prefixSize ? prefixSize - prefix.count : length - body.count
        connection.read(maximum: min(remaining, 64 * 1024)) { [weak self] data, eof, error in
            guard let self, self.timer != nil else { return }
            guard error == nil, let data, !data.isEmpty else { return self.finish(.failed) }
            if self.prefix.count < self.prefixSize {
                self.prefix.append(data)
                if self.prefix.count == 7 && self.prefixSize == 7 {
                    switch String(decoding: self.prefix, as: UTF8.self) {
                    case "SAYIT3C": return self.finish(.closed)
                    case "SAYIT3P" where self.hello: self.prefixSize = 11
                    case "SAYIT3O" where !self.hello: self.prefixSize = 11
                    case "SAYIT3X" where !self.hello: self.prefixSize = 8
                    default: return self.finish(.failed)
                    }
                } else if self.prefix.count == self.prefixSize {
                    if self.prefixSize == 8 { return self.finish(.wrong(Int(self.prefix[7]))) }
                    let size = self.prefix.suffix(4).reduce(0) { $0 * 256 + Int($1) }
                    if self.hello { return self.finish(.prompt(size)) }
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
