import Foundation
import Network

@MainActor protocol SyncScanner: AnyObject {
    func start(_ receive: @escaping (String) -> Void)
    func stop()
}

/// 一次開啟相機對應一個接收器。取消、離頁或提交完成後不再接受回呼。
@MainActor final class SyncReceiver {
    enum Event {
        case started, pinRequired, legacyLan
        case network(SyncLan.Status)
        case progress(Int, Int)
        case rejected(SyncError)
        case verifying
        case saved(SyncStore.Receipt, Channel)
        case failed(Error)
        case expired
    }

    enum Channel: String { case qr = "掃碼", lan = "Wi-Fi" }
    private let scanner: SyncScanner
    private let store: SyncStore
    private let prompts: SyncPrompts
    private let connect: (IPv4Address, NWEndpoint.Port) -> SyncConnection
    private let validate: (String) async -> GroqKeyValidation.Check
    private let wait: SyncLan.Wait
    private let report: (Event) -> Void
    private var slices = SyncSlices()
    private var lan: SyncLan?
    private var jobs = [Channel: Task<Void, Never>]()
    private var deadline: ContinuousClock.Instant?
    private var pinDeadline: ContinuousClock.Instant?
    private var expiry: Task<Void, Never>?
    private var claimed = false
    private var stopped = false

    init(scanner: SyncScanner, store: SyncStore, prompts: SyncPrompts,
         connect: @escaping (IPv4Address, NWEndpoint.Port) -> SyncConnection = {
             NWConnection(host: .ipv4($0), port: $1, using: .tcp)
         },
         validate: @escaping (String) async -> GroqKeyValidation.Check = { await GroqKeyValidation.validate($0) },
         wait: @escaping SyncLan.Wait = { try await Task.sleep(until: $0, clock: .continuous) },
         report: @escaping (Event) -> Void) {
        self.scanner = scanner
        self.store = store
        self.prompts = prompts
        self.connect = connect
        self.validate = validate
        self.wait = wait
        self.report = report
        scanner.start { [weak self] text in self?.receive(text) }
    }

    func cancel() {
        stopped = true
        clearRound()
        slices = SyncSlices()
        scanner.stop()
    }

    private func clearRound() {
        pinDeadline = nil
        expiry?.cancel()
        lan?.cancel()
        lan = nil
        for job in jobs.values { job.cancel() }
        jobs.removeAll()
        claimed = false
    }

    private func receive(_ text: String) {
        guard !stopped else { return }
        if text.hasPrefix("SAYIT2D:"), claimed || jobs[.qr] != nil { return }
        let previous = slices.header?.sid
        let received = slices.received
        let data: Data?
        do { data = try slices.accept(text) }
        catch { return report(.rejected(.invalidHeader)) }
        if let header = slices.header, previous != header.sid {
            clearRound()
            report(.started)
            if header.requiresPin { report(.pinRequired) }
            else if header.lan != nil { report(.legacyLan) }
            let end = ContinuousClock.now + .seconds(120)
            deadline = end
            expire(at: end)
            retryLan()
        }
        if let data { verify(data, via: .qr) }
        else if !claimed, received != slices.received || previous != slices.header?.sid {
            report(.progress(slices.received, slices.total))
        }
    }

    private func expire(at end: ContinuousClock.Instant) {
        expiry?.cancel()
        expiry = Task { [weak self, wait] in
            do { try await wait(end) } catch { return }
            guard !Task.isCancelled else { return }
            self?.cancel()
            self?.report(.expired)
        }
    }

    func retryLan(pin: String? = nil) {
        if let pin {
            guard let pinDeadline, .now < pinDeadline, pin.utf8.count == 4,
                  pin.utf8.allSatisfy({ (48...57).contains($0) }) else { return }
        }
        guard !claimed, let header = slices.header, let endpoint = header.lan,
              let ip = endpoint.address, let port = NWEndpoint.Port(rawValue: endpoint.port) else { return }
        lan?.cancel()
        jobs[.lan]?.cancel()
        let verifyingPin = pin != nil
        lan = SyncLan(connection: connect(ip, port), header: header, pin: pin, wait: wait) { [weak self] status in
            guard let self else { return }
            switch status {
            case .prompt(let milliseconds):
                let end = ContinuousClock.now + .milliseconds(milliseconds)
                self.pinDeadline = end
                self.expire(at: end)
            case .received(let data):
                if header.requiresPin, let deadline = self.deadline { self.expire(at: deadline) }
                return self.verify(data, via: .lan)
            case .failed, .denied:
                if verifyingPin { return self.report(.network(.closed)) }
            default: break
            }
            self.report(.network(status))
        }
        lan?.start()
    }

    private nonisolated static func decode(_ data: Data, header: SyncHeader) async throws -> SyncBundle {
        try header.open(data)
    }

    private func verify(_ data: Data, via channel: Channel) {
        guard let header = slices.header, let deadline else { return }
        jobs[channel] = Task { [weak self] in
            let bundle: SyncBundle
            do { bundle = try await Self.decode(data, header: header) }
            catch {
                guard !Task.isCancelled else { return }
                self?.jobs[channel] = nil
                if header.requiresPin { self?.report(.network(.closed)); return }
                if channel == .lan { self?.report(.network(.failed)) }
                self?.report(.rejected(error as? SyncError ?? .invalidData))
                return
            }
            guard let self, !Task.isCancelled else { return }
            self.claimed = true
            self.lan?.cancel()
            self.jobs[channel == .qr ? .lan : .qr]?.cancel()
            self.report(.verifying)
            let event: Event
            do {
                let result = try await self.store.apply(bundle, prompts: self.prompts, isCurrent: {
                    !Task.isCancelled && .now < deadline
                }, validate: self.validate)
                event = .saved(result, channel)
            } catch { event = .failed(error) }
            guard !Task.isCancelled else { return }
            self.cancel()
            self.report(event)
        }
    }
}
