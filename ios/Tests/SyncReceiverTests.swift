import Network
import XCTest

@MainActor private final class FakeCamera: SyncScanner {
    var receive: ((String) -> Void)!
    var stopped = false
    func start(_ receive: @escaping (String) -> Void) { self.receive = receive }
    func stop() { stopped = true }
}

@MainActor private final class FakeConnection: SyncConnection {
    var update: ((NWConnection.State, NWPath.UnsatisfiedReason?) -> Void)!
    var completion: ((Data?, Bool, NWError?) -> Void)?
    func deliver(_ data: Data?, _ eof: Bool) { completion?(data, eof, nil) }
    var writeError: NWError?
    var delayedWrite: ((NWError?) -> Void)?
    var holdWrite = false
    var sent: Data?
    func write(_ data: Data, completion: @escaping (NWError?) -> Void) {
        sent = data
        if holdWrite { delayedWrite = completion } else { completion(writeError) }
    }
    var cancelled = false
    var requests: [Int] = []
    func start(_ update: @escaping (NWConnection.State, NWPath.UnsatisfiedReason?) -> Void) { self.update = update }
    func read(maximum: Int, completion: @escaping (Data?, Bool, NWError?) -> Void) {
        requests.append(maximum)
        self.completion = completion
    }
    func cancel() { cancelled = true }

    func send(_ data: Data) {
        update(.ready, nil)
        let size = UInt32(data.count).bigEndian
        let prefix = withUnsafeBytes(of: size) { Data($0) }
        deliver(prefix.prefix(1), false)
        deliver(prefix.dropFirst(), false)
        deliver(data.prefix(32), false)
        deliver(data.dropFirst(32), true)
    }
}

@MainActor final class SyncReceiverTests: XCTestCase {
    private let vault = FakeSyncKeychain()
    private let camera = FakeCamera()
    private let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    /// 名稱給成暫存資料夾裡的路徑，設定檔就寫在那裡、跟著 root 一起刪。只給名稱的話，會在這台電腦的偏好設定資料夾留下一個檔
    private lazy var defaults = UserDefaults(suiteName: root.appendingPathComponent("defaults").path)!
    private let endpoint = ["host": "172.16.0.1", "port": 1234] as [String: Any]
    private var sockets = [FakeConnection]()
    private var display = SyncPresentation()
    private var statuses = [SyncLan.Status]()
    private var rejected = [SyncError]()
    private var saved = [SyncStore.Receipt]()
    private var channel: SyncReceiver.Channel?
    private var failed = false
    private var expired = false
    private var checks = 0
    private var progress = [Int]()
    private var check: () async -> GroqKeyValidation.Check = { .verified }
    private var deadlines = [ContinuousClock.Instant]()
    private var expireAfter: Duration?
    private var resumeCancelled = false
    private var receiver: SyncReceiver!

    override func setUp() async throws {
        receiver = try SyncReceiver(scanner: camera, store: SyncStore(keychain: vault, container: root, defaults: defaults),
            prompts: testPrompts(), connect: { [unowned self] ip, port in
                XCTAssertEqual(ip, IPv4Address("172.16.0.1"))
                XCTAssertEqual(port.rawValue, 1234)
                if let previous = sockets.last { XCTAssertTrue(previous.cancelled) }
                let fake = FakeConnection()
                sockets.append(fake)
                return fake
            }, validate: { [unowned self] _ in
                checks += 1
                return await check()
            }, wait: { [unowned self] end in
                try Task.checkCancellation()
                deadlines.append(end)
                if let timeout = expireAfter, abs((end - .now - timeout).components.seconds) == 0 { return }
                do { try await Task.sleep(until: end, clock: .continuous) }
                catch { if !resumeCancelled { throw error } }
            }, report: { [unowned self] event in
                display.update(event)
                switch event {
                case .network(let status): statuses.append(status)
                case .rejected(let error): rejected.append(error)
                case .saved(let receipt, let via): saved.append(receipt); channel = via
                case .failed: failed = true
                case .expired: expired = true
                case .progress(let count, _): progress.append(count)
                default: break
                }
            })
    }

    override func tearDown() async throws {
        receiver.cancel()
        try? FileManager.default.removeItem(at: root)
    }

    private func until(_ ready: () -> Bool) async throws {
        let end = ContinuousClock.now + .seconds(2)
        while !ready(), .now < end { try await Task.sleep(for: .milliseconds(2)) }
        XCTAssertTrue(ready())
    }

    func testV3HeaderIgnoresSlices() throws {
        let v = try SyncVector.load()
        let fields = try JSONDecoder().decode([String:String].self, from: syncFixture("sync-v3"))
        var slices = SyncSlices()
        _ = try slices.accept(v.slices[0])
        XCTAssertNil(try slices.accept(fields["header"]!))
        XCTAssertEqual(slices.header?.sid, v.sid)
        XCTAssertNil(try slices.accept(v.slices[0]))
        XCTAssertEqual(slices.received, 0)
        XCTAssertThrowsError(try SyncHeader(v.header.replacingOccurrences(of: "SAYIT2", with: "SAYIT3")))
    }

    private func v3(_ key: String) throws -> Data {
        let fields = try JSONDecoder().decode([String:String].self, from: syncFixture("sync-v3"))
        let value = fields[key]!.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        return try XCTUnwrap(Data(base64Encoded: value + String(repeating: "=", count: (4 - value.count % 4) % 4)))
    }

    private func hello() throws {
        camera.receive(try JSONDecoder().decode([String:String].self, from: syncFixture("sync-v3"))["header"]!)
        let socket = try XCTUnwrap(sockets.last)
        socket.update(.waiting(.posix(.ENETDOWN)), .localNetworkDenied)
        XCTAssertFalse(socket.cancelled)
        XCTAssertEqual(display.network, .permissionNeeded)
        socket.update(.ready, nil)
        XCTAssertEqual(socket.sent, try v3("H"))
        let reply = try v3("P")
        socket.deliver(reply.prefix(7), false)
        socket.deliver(reply.suffix(4), true)
        XCTAssertTrue(display.enteringPin)
        XCTAssertTrue(socket.cancelled)
    }

    func testV3VectorsAndRetry() async throws {
        try hello()
        XCTAssertEqual(display.hint, "請輸入電腦上的 4 位數確認碼")
        receiver.retryLan(pin: "123")
        receiver.retryLan(pin: "ab12")
        XCTAssertEqual(sockets.count, 1)
        receiver.retryLan(pin: "1111")
        let bad = try XCTUnwrap(sockets.last)
        bad.update(.ready, nil)
        bad.deliver(try v3("X").prefix(7), false)
        bad.deliver(try v3("X").suffix(1), true)
        XCTAssertEqual(display.hint, "確認碼錯誤，還剩 2 次。")
        receiver.retryLan(pin: "0073")
        let good = try XCTUnwrap(sockets.last)
        good.update(.ready, nil)
        XCTAssertEqual(good.sent, try v3("V"))
        XCTAssertEqual(good.sent?.suffix(32), try v3("mac"))
        let reply = try v3("O")
        good.deliver(reply.prefix(3), false)
        good.deliver(reply[3..<7], false)
        good.deliver(reply[7..<11], false)
        good.deliver(reply.dropFirst(11), true)
        try await until { saved.count == 1 }
        XCTAssertTrue(display.requiresPin)
        XCTAssertFalse(display.enteringPin)
    }

    func testV3ExpiryAtFiveSeconds() async throws {
        expireAfter = .seconds(5)
        try hello()
        try await until { expired }
        XCTAssertFalse(display.enteringPin)
        guard case .failure("同步碼已逾時，請在電腦按「顯示同步碼」。") = display.result else { return XCTFail() }
    }

    func testV3ClosedAndSwitch() throws {
        try hello()
        receiver.retryLan(pin: "0073")
        let socket = try XCTUnwrap(sockets.last)
        socket.update(.ready, nil)
        socket.deliver(try v3("C"), true)
        XCTAssertEqual(display.hint, "請在電腦按「顯示同步碼」重掃；碼還在畫面上就先關閉")
        let v = try SyncVector.load("vector-multi")
        camera.receive(v.header)
        socket.deliver(try v3("C"), true)
        XCTAssertFalse(display.requiresPin)
        XCTAssertNil(display.network)
    }

    func testV3SwitchDuringInput() throws {
        try hello()
        camera.receive(try SyncVector.load("vector-multi").header)
        XCTAssertFalse(display.enteringPin)
        receiver.retryLan(pin: "0073")
        XCTAssertEqual(sockets.count, 1)
    }

    func testV3RefusedAndTimeout() async throws {
        try hello()
        receiver.retryLan(pin: "0073")
        sockets.last?.update(.failed(.posix(.ECONNREFUSED)), nil)
        XCTAssertEqual(display.hint, "請在電腦按「顯示同步碼」重掃；碼還在畫面上就先關閉")
        camera.receive(try SyncVector.load("vector-multi").header)
        try hello()
        expireAfter = .milliseconds(1500)
        receiver.retryLan(pin: "0073")
        try await until { display.network == .closed }
        XCTAssertEqual(display.hint, "請在電腦按「顯示同步碼」重掃；碼還在畫面上就先關閉")
    }

    func testV3RejectOldResponseAndWrongStage() throws {
        let v = try SyncVector.load()
        for response in ["O", "X", "C"] {
            camera.receive(try v.head(["lan": endpoint]).replacingOccurrences(of: "SAYIT2", with: "SAYIT3"))
            let socket = try XCTUnwrap(sockets.last)
            socket.update(.ready, nil)
            socket.deliver(try v3(response).prefix(7), false)
            XCTAssertEqual(display.network, response == "C" ? .closed : .failed)
            XCTAssertFalse(display.canRetryLan)
            camera.receive(try SyncVector.load("vector-multi").header)
        }
        try hello()
        receiver.retryLan(pin: "0073")
        sockets.last?.update(.ready, nil)
        sockets.last?.deliver(try v3("P").prefix(7), false)
        XCTAssertEqual(display.network, .closed)
    }

    func testV3NoNetwork() throws {
        for n in [0, 1] {
            let code = try SyncVector.load().head(["lan": endpoint, "n": n])
            camera.receive(code.replacingOccurrences(of: "SAYIT2", with: "SAYIT3"))
            sockets.last?.update(.failed(.posix(.ECONNREFUSED)), nil)
            XCTAssertTrue(display.hint.contains(n == 0 ? "換到同一個 Wi-Fi 後，在電腦關閉同步碼，再按「顯示同步碼」重新掃" : "改用多張碼"))
            XCTAssertTrue(display.hint.contains("顯示同步碼"))
            XCTAssertFalse(display.canRetryLan)
            camera.receive(try SyncVector.load("vector-multi").header)
        }
    }

    func testV3ImportFailure() async throws {
        check = { .failed("拒絕") }
        try hello()
        receiver.retryLan(pin: "0073")
        let socket = try XCTUnwrap(sockets.last)
        socket.update(.ready, nil)
        let data = try v3("O")
        socket.deliver(data.prefix(7), false)
        socket.deliver(data[7..<11], false)
        socket.deliver(data.dropFirst(11), true)
        try await until { failed }
        guard case .failure(let message) = display.result else { return XCTFail() }
        XCTAssertTrue(message.contains("拒絕"), message)
        XCTAssertTrue(message.contains("顯示同步碼"))
    }

    func testV3WriteFailureAndLateCallback() throws {
        try hello()
        receiver.retryLan(pin: "0073")
        let socket = try XCTUnwrap(sockets.last)
        socket.writeError = .posix(.EPIPE)
        socket.update(.ready, nil)
        XCTAssertEqual(display.network, .closed)
        camera.receive(try SyncVector.load("vector-multi").header)
        try hello()
        receiver.retryLan(pin: "0073")
        let delayed = try XCTUnwrap(sockets.last)
        delayed.holdWrite = true
        delayed.update(.ready, nil)
        camera.receive(try SyncVector.load("vector-multi").head(["lan": endpoint]))
        let count = sockets.count
        delayed.delayedWrite?(.posix(.EPIPE))
        receiver.retryLan(pin: "0073")
        XCTAssertEqual(sockets.count, count)
        XCTAssertTrue(display.legacyLan)
        XCTAssertEqual(display.network, .connecting)
    }

    func testV3DelayedWriteAfterDeadline() async throws {
        try hello()
        try await until { deadlines.contains { $0 - .now < .seconds(6) } }
        receiver.retryLan(pin: "0073")
        let socket = try XCTUnwrap(sockets.last)
        socket.holdWrite = true
        expireAfter = .seconds(5)
        socket.update(.ready, nil)
        try await until { display.network == .closed }
        socket.delayedWrite?(nil)
        XCTAssertTrue(socket.requests.isEmpty)
    }

    func testV3CancelledDeadlineCannotCloseNewRound() async throws {
        try hello()
        try await until { deadlines.contains { $0 - .now < .seconds(6) } }
        resumeCancelled = true
        camera.receive(try SyncVector.load("vector-multi").header)
        try await Task.sleep(for: .milliseconds(20))
        XCTAssertFalse(expired)
        XCTAssertFalse(camera.stopped)
        resumeCancelled = false
    }

    func testV3InvalidBodyRequiresRegeneration() async throws {
        try hello()
        try await until { deadlines.contains { $0 - .now < .seconds(6) } }
        deadlines.removeAll()
        receiver.retryLan(pin: "0073")
        let socket = try XCTUnwrap(sockets.last)
        socket.update(.ready, nil)
        var data = try v3("O")
        data[11] ^= 1
        socket.deliver(data.prefix(7), false)
        socket.deliver(data[7..<11], false)
        socket.deliver(data.dropFirst(11), true)
        try await until { display.network == .closed }
        XCTAssertTrue(deadlines.contains { $0 - .now > .seconds(100) })
        XCTAssertFalse(display.canRetryLan)
    }

    func testV3TruncatedBody() throws {
        try hello()
        receiver.retryLan(pin: "0073")
        let socket = try XCTUnwrap(sockets.last)
        socket.update(.ready, nil)
        let reply = try v3("O")
        socket.deliver(reply.prefix(7), false)
        socket.deliver(reply[7..<11], false)
        socket.deliver(reply[11..<20], true)
        XCTAssertEqual(display.hint, "請在電腦按「顯示同步碼」重掃；碼還在畫面上就先關閉")
        XCTAssertFalse(display.canRetryLan)
    }

    func testLeavingBeforeFirstCodeStopsCamera() throws {
        let scanner = FakeCamera()
        let session = try SyncReceiver(scanner: scanner, store: SyncStore(keychain: vault, container: root, defaults: defaults),
                                       prompts: testPrompts()) { _ in XCTFail("取消後不再回報") }
        session.cancel()
        XCTAssertTrue(scanner.stopped)
        scanner.receive(try SyncVector.load().header)
        XCTAssertTrue(vault.reads.isEmpty)
    }

    func testOnlyChangedProgressIsReported() throws {
        let v = try SyncVector.load("vector-multi")
        for code in ["其他條碼", v.header, v.header, v.slices[0], v.slices[0], v.header, "其他條碼"] {
            camera.receive(code)
        }
        XCTAssertEqual(progress, [0, 1])
        XCTAssertEqual(display.received, 1)
        XCTAssertEqual(display.total, v.slices.count)
    }

    func testCancellationDropsQueuedWork() async throws {
        let a = try SyncVector.load()
        let b = try SyncVector.load("vector-multi")
        camera.receive(a.header)
        camera.receive(a.slices[0])
        camera.receive(b.header)
        camera.receive(b.slices[0])
        XCTAssertEqual(progress.last, 1)
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(checks, 0)
        XCTAssertFalse(camera.stopped)
        camera.receive(a.header)
        camera.receive("SAYIT2D:\(a.sid):0/1:" + Data(count: a.len).url64)
        receiver.cancel()
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertTrue(rejected.isEmpty)
    }

    func testSameHeaderAfterRotationDoesNotReviveOldValidation() async throws {
        let v = try SyncVector.load()
        var resume: CheckedContinuation<Void, Never>?
        check = { await withCheckedContinuation { resume = $0 }; return .verified }
        let h = try v.head(["lan": endpoint])
        camera.receive(h)
        try XCTUnwrap(sockets.first).send(v.cipher())
        try await until { resume != nil }
        camera.receive(v.slices[0])
        try await Task.sleep(for: .milliseconds(20))
        XCTAssertEqual(checks, 1)
        camera.receive(try v.head(["sid": "01234567"]))
        camera.receive(h)
        resume?.resume()
        try await Task.sleep(for: .milliseconds(25))
        XCTAssertEqual(vault.writes, 0)
        XCTAssertFalse(camera.stopped)
    }

    func testQRCodeClosesPendingConnectionBeforeValidation() async throws {
        let v = try SyncVector.load()
        camera.receive(try v.head(["lan": endpoint]))
        let connection = try XCTUnwrap(sockets.first)
        check = {
            XCTAssertTrue(connection.cancelled)
            return .verified
        }
        camera.receive(v.slices[0])
        try await until { !saved.isEmpty }
    }

    func testRetryDropsPreviousLanDecode() async throws {
        let v = try SyncVector.load()
        camera.receive(try v.head(["lan": endpoint]))
        try XCTUnwrap(sockets.first).send(v.cipher())
        receiver.retryLan()
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(checks, 0)
        XCTAssertFalse(camera.stopped)
    }

    func testBothValidClaimOnlyOnce() async throws {
        let v = try SyncVector.load()
        let header = try v.head(["lan": endpoint])
        camera.receive(header)
        camera.receive(header)
        XCTAssertEqual(sockets.count, 1)
        let socket = try XCTUnwrap(sockets.first)
        check = {
            try? await Task.sleep(for: .milliseconds(50))
            return .verified
        }
        socket.send(try v.cipher())
        XCTAssertEqual(socket.requests, [4, 3, v.len, v.len - 32])
        camera.receive(v.slices[0])
        camera.receive(v.slices[0])
        try await until { !saved.isEmpty }
        XCTAssertEqual(checks, 1)
        XCTAssertEqual(vault.writes, 1)
        XCTAssertTrue(camera.stopped)
        camera.receive(header)
        XCTAssertEqual(sockets.count, 1)
    }

    func testBadQRDoesNotCancelLan() async throws {
        let v = try SyncVector.load()
        camera.receive(try v.head(["lan": endpoint]))
        let socket = try XCTUnwrap(sockets.first)
        camera.receive("SAYIT2D:\(v.sid):0/1:" + Data(count: v.len).url64)
        try await until { rejected == [.invalidData] }
        XCTAssertFalse(socket.cancelled)
        XCTAssertEqual(checks, 0)
        socket.send(try v.cipher())
        try await until { saved.count == 1 }
    }

    func testBadLanAndBadQRCanRescan() async throws {
        let v = try SyncVector.load()
        camera.receive("SAYIT2H:!")
        camera.receive(try v.head(["lan": endpoint]))
        try XCTUnwrap(sockets.first).send(Data(count: v.len))
        try await until { rejected == [.invalidHeader, .invalidData] }
        XCTAssertEqual(statuses.last, .failed)
        camera.receive("SAYIT2D:\(v.sid):0/1:" + Data(count: v.len).url64)
        try await until { rejected.count == 3 }
        camera.receive(v.slices[0])
        try await until { saved.count == 1 }
        XCTAssertEqual(checks, 1)
    }

    func testPermissionAndRetryWithoutRestartingSession() async throws {
        let v = try SyncVector.load()
        let header = try v.head(["lan": endpoint, "n": 0])
        camera.receive(header)
        XCTAssertTrue(display.legacyLan)
        let first = try XCTUnwrap(sockets.first)
        first.update(.waiting(.posix(.ENETDOWN)), .localNetworkDenied)
        try await until { !deadlines.isEmpty }
        XCTAssertEqual(statuses.last, .permissionNeeded)
        XCTAssertGreaterThan(deadlines[0] - .now, .seconds(119))
        XCTAssertFalse(first.cancelled)
        camera.receive(header)
        receiver.retryLan()
        XCTAssertTrue(first.cancelled)
        let second = try XCTUnwrap(sockets.last)
        second.update(.waiting(.posix(.ENETDOWN)), .localNetworkDenied)
        second.update(.failed(.posix(.EACCES)), .localNetworkDenied)
        XCTAssertEqual(statuses.last, .denied)
        receiver.retryLan()
        let third = try XCTUnwrap(sockets.last)
        third.update(.waiting(.posix(.ENETDOWN)), .localNetworkDenied)
        try await Task.sleep(for: .milliseconds(20))
        let resumed = ContinuousClock.now
        third.update(.preparing, nil)
        try await until { deadlines.count > 1 }
        XCTAssertGreaterThan(deadlines.last! - resumed, .milliseconds(1490))
        third.send(try v.cipher())
        try await until { saved.count == 1 }
        XCTAssertEqual(channel?.rawValue, "Wi-Fi")
        XCTAssertEqual(deadlines.filter { $0 - .now > .seconds(100) }.count, 1)
    }

    func testQRWhileWaitingForPermission() async throws {
        let v = try SyncVector.load()
        camera.receive(try v.head(["lan": endpoint]))
        let connection = try XCTUnwrap(sockets.first)
        connection.update(.waiting(.posix(.ENETDOWN)), .localNetworkDenied)
        camera.receive(v.slices[0])
        try await until { saved.count == 1 }
        XCTAssertEqual(channel?.rawValue, "掃碼")
        XCTAssertTrue(connection.cancelled)
    }

    func testConnectionAndTotalDeadlines() async throws {
        let v = try SyncVector.load()
        expireAfter = .milliseconds(1500)
        camera.receive(try v.head(["lan": endpoint, "n": 0]))
        let first = try XCTUnwrap(sockets.first)
        first.update(.waiting(.posix(.ENETUNREACH)), .notAvailable)
        try await until { first.cancelled }
        XCTAssertEqual(statuses.last, .failed)
        deadlines.removeAll()
        expireAfter = .seconds(5)
        receiver.retryLan()
        let second = try XCTUnwrap(sockets.last)
        second.update(.ready, nil)
        second.deliver(Data([0]), false)
        try await until { second.cancelled }
        XCTAssertEqual(deadlines.count, 1)
        XCTAssertTrue(deadlines.contains { $0 - .now > .seconds(3) && $0 - .now <= .seconds(5) })
        XCTAssertEqual(statuses.last, .failed)
        receiver.retryLan()
        try XCTUnwrap(sockets.last).send(v.cipher())
        try await until { saved.count == 1 }
    }

    func testPermissionExpiresAt120Seconds() async throws {
        expireAfter = .seconds(120)
        let v = try SyncVector.load()
        camera.receive(try v.head(["lan": endpoint]))
        let socket = try XCTUnwrap(sockets.first)
        socket.update(.waiting(.posix(.ENETDOWN)), .localNetworkDenied)
        try await until { expired }
        XCTAssertTrue(socket.cancelled)
        XCTAssertTrue(camera.stopped)
    }

    func testLengthMismatchEofAndBoundedReads() throws {
        let v = try SyncVector.load()
        camera.receive(try v.head(["lan": endpoint, "n": 0, "len": 1048576]))
        for (bytes, eof) in [(Data([0, 1]), true), (Data([0, 0, 0, 1]), false), (Data(), false)] {
            let socket = try XCTUnwrap(sockets.last)
            socket.update(.ready, nil)
            socket.deliver(bytes, eof)
            XCTAssertTrue(socket.cancelled)
            XCTAssertEqual(socket.requests, [4])
            receiver.retryLan()
        }
        let reset = try XCTUnwrap(sockets.last)
        reset.update(.ready, nil)
        reset.completion?(Data([0]), false, .posix(.ECONNRESET))
        XCTAssertTrue(reset.cancelled)
        receiver.retryLan()
        let socket = try XCTUnwrap(sockets.last)
        socket.update(.ready, nil)
        socket.update(.ready, nil)
        socket.deliver(Data([0, 16, 0, 0]), false)
        XCTAssertEqual(socket.requests, [4, 65536])
        socket.deliver(Data([1]), true)
        XCTAssertEqual(statuses.last, .failed)
        socket.update(.failed(.posix(.EACCES)), .localNetworkDenied)
        socket.deliver(Data([1]), false)
        XCTAssertEqual(statuses.last, .failed)
        XCTAssertEqual(socket.requests.count, 2)
        receiver.retryLan()
        try XCTUnwrap(sockets.last).update(.failed(.posix(.ECONNREFUSED)), nil)
        XCTAssertEqual(statuses.last, .failed)
    }

    func testSwitchSessionWhileReadingThenDuringCheck() async throws {
        let v = try SyncVector.load()
        camera.receive(try v.head(["lan": endpoint]))
        let old = try XCTUnwrap(sockets.first)
        old.update(.ready, nil)
        camera.receive(try v.head(["sid": "12345678", "lan": endpoint]))
        XCTAssertTrue(old.cancelled)
        XCTAssertFalse(camera.stopped)
        var resume: CheckedContinuation<Void, Never>?
        check = { await withCheckedContinuation { resume = $0 }; return .verified }
        try XCTUnwrap(sockets.last).send(v.cipher())
        try await until { resume != nil }
        receiver.retryLan()
        XCTAssertEqual(sockets.count, 2)
        XCTAssertTrue(display.verifying)
        camera.receive(v.header)
        XCTAssertFalse(display.verifying)
        XCTAssertNil(display.network)
        resume?.resume()
        try await Task.sleep(for: .milliseconds(20))
        XCTAssertEqual(vault.writes, 0)
        XCTAssertFalse(camera.stopped)
        check = { .failed("401") }
        camera.receive(v.slices[0])
        try await until { failed }
        XCTAssertEqual(vault.writes, 0)
        XCTAssertEqual(checks, 2)
    }
}
