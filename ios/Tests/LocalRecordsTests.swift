import Foundation
import XCTest
#if os(macOS)
import Darwin
#endif

final class LocalRecordsTests: XCTestCase {
    private var root: URL!
    private var preferences: RecordPreferences!
    private var suite: String!
    private let date = Date(timeIntervalSince1970: 1_800_000_000)

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        // 名稱給成暫存資料夾裡的路徑，設定檔跟著 root 一起刪。只給名稱的話，清空後還是會在這台電腦的偏好設定資料夾留一個空檔
        suite = root.appendingPathComponent("defaults").path
        preferences = RecordPreferences(defaults: UserDefaults(suiteName: suite)!)
    }
    override func tearDownWithError() throws {
        preferences.defaults.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: root)
    }
    private func store() throws -> LocalRecordStore { try LocalRecordStore(container: root, now: { self.date }) }
    private func record(daysAgo: Double = 0, raw: String = "原文😀", final: String? = "整理後", ms: Int = 1000) -> LocalRecord {
        LocalRecord(id: UUID(), createdAt: date.addingTimeInterval(-daysAgo * 86400), rawText: raw,
                    finalText: final, wasEnhanced: final != nil, recordMs: ms, transcribeMs: 200, enhanceMs: 300)
    }

    func testRoundTripDefaultsAndReopen() throws {
        XCTAssertTrue(preferences.savesRecords)
        XCTAssertEqual(preferences.retention, .forever)
        let value = record()
        XCTAssertTrue(try store().append(value, preferences: preferences))
        XCTAssertEqual(try store().list(retention: .forever), [value])
        XCTAssertEqual(try store().statistics(retention: .forever).characters, 4)
        preferences.savesRecords = false
        XCTAssertFalse(RecordPreferences(defaults: UserDefaults(suiteName: suite)!).savesRecords)
    }

    func testUpdateReplacesOnlyExistingRecord() throws {
        let store = try store()
        var value = record(final: nil)
        let other = record(daysAgo: 1)
        for item in [value, other] { try store.append(item, preferences: preferences) }
        value.finalText = "重新整理後"; value.wasEnhanced = true
        XCTAssertTrue(try store.update(value, retention: .forever))
        XCTAssertEqual(try store.list(retention: .forever), [value, other])
        try store.delete(value.id)
        XCTAssertFalse(try store.update(value, retention: .forever))
        XCTAssertEqual(try store.list(retention: .forever), [other])
        // 等待整理時跨過保留期限，檔案還沒清掉也不能寫回
        var expired = record(daysAgo: 8)
        try store.append(expired, preferences: preferences)
        expired.finalText = "太晚回來"
        XCTAssertFalse(try store.update(expired, retention: .sevenDays))
    }

    func testDisabledAndNoneDoNotWrite() throws {
        let store = try store()
        preferences.savesRecords = false
        XCTAssertFalse(try store.append(record(), preferences: preferences))
        preferences.savesRecords = true
        preferences.retention = .none
        XCTAssertFalse(try store.append(record(), preferences: preferences))
        XCTAssertTrue(try store.recordFiles().isEmpty)
    }

    func testRetentionCleanupAndListFiltering() throws {
        for (retention, days) in [(RecordRetention.sevenDays, 7), (.thirtyDays, 30)] {
            let store = try store()
            try store.deleteAll()
            let old = record(daysAgo: Double(days) + 1)
            let edge = record(daysAgo: Double(days))
            let recent = record()
            for value in [old, edge, recent] { try store.append(value, preferences: preferences) }
            XCTAssertEqual(Set(try store.list(retention: retention).map(\.id)), [edge.id, recent.id])
            XCTAssertEqual(try store.statistics(retention: retention).count, 2)
            preferences.retention = retention
            let new = record()
            // 第八天只有鍵盤寫入也會清理。
            try store.append(new, preferences: preferences)
            XCTAssertEqual(Set(try store.list(retention: .forever).map(\.id)), [edge.id, recent.id, new.id])
            preferences.retention = .forever
        }
    }

    func testNoneFiltersAndPurgesExistingRecords() throws {
        let store = try store()
        try store.append(record(), preferences: preferences)
        XCTAssertTrue(try store.list(retention: .none).isEmpty)
        try store.removeExpired(retention: .none)
        XCTAssertTrue(try store.recordFiles().isEmpty)
    }

    func testHundredRecordsPaginationCorruptionAndOrder() throws {
        let store = try store()
        var values: [LocalRecord] = []
        for index in 0..<100 {
            let value = record(daysAgo: Double(index))
            values.append(value)
            try store.append(value, preferences: preferences)
        }
        try Data("破損".utf8).write(to: store.directory.appendingPathComponent("\(UUID()).json"))
        try JSONEncoder().encode(values[0]).write(to: store.directory.appendingPathComponent("pending.tmp"))
        let first = try store.list(retention: .forever)
        let second = try store.list(offset: 50, retention: .forever)
        XCTAssertEqual(first, Array(values.prefix(50)))
        XCTAssertEqual(second, Array(values.suffix(50)))
        XCTAssertEqual(try store.statistics(retention: .forever).count, 100)
        XCTAssertEqual(Set((first + second).map(\.id)).count, 100)
    }

    func testDeleteAllBeforeAndAfterCommitKeepsDirectoryAndBackupFlag() throws {
        let store = try store()
        let old = record(), new = record()
        try store.append(old, preferences: preferences)
        let enumerated = try store.recordFiles()
        // 列舉後才提交：新檔不在刪除集合。
        try store.append(new, preferences: preferences)
        try store.deleteFiles(enumerated)
        XCTAssertEqual(try store.list(retention: .forever), [new])
        // 提交後才列舉：新檔會被刪除。
        try store.deleteAll()
        XCTAssertTrue(try store.list(retention: .forever).isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: store.directory.path))
        try assertExcludedFromBackup(store)
        try store.append(new, preferences: preferences)
        XCTAssertEqual(try store.list(retention: .forever), [new])
    }

    func testReadAndDeleteOfVanishedFile() throws {
        let store = try store()
        let value = record()
        try store.append(value, preferences: preferences)
        let files = try store.recordFiles()
        try store.delete(value.id)
        XCTAssertNil(store.read(files[0]))
        XCTAssertNoThrow(try store.deleteFiles(files))
        XCTAssertTrue(try store.list(retention: .forever).isEmpty)
        try store.append(value, preferences: preferences)
        XCTAssertEqual(try store.list(retention: .forever), [value])
    }

    func testForeverDoesNotScanForExpiry() throws {
        let store = try store()
        try FileManager.default.removeItem(at: store.directory)
        // 若有掃描，資料夾消失會 throw。
        XCTAssertNoThrow(try store.removeExpired(retention: .forever))
    }

    func testWriteFailureIsReported() throws {
        let store = try store()
        try FileManager.default.removeItem(at: store.directory)
        XCTAssertThrowsError(try store.append(record(), preferences: preferences))
    }

    func testRetentionIsRereadAfterCleanup() throws {
        preferences.retention = .sevenDays
        let app = try store()
        let keyboard = try LocalRecordStore(container: root, now: {
            self.preferences.retention = .none
            try! app.removeExpired(retention: .none)
            return self.date
        })
        XCTAssertFalse(try keyboard.append(record(), preferences: preferences))
        XCTAssertEqual(preferences.retention, .none)
        XCTAssertTrue(try app.recordFiles().isEmpty)
    }

    func testFileDisappearsBetweenIndexAndPageRead() throws {
        let store = try store()
        let value = record()
        try store.append(value, preferences: preferences)
        var reads = 0
        let reader = try LocalRecordStore(container: root, now: { self.date }, readData: { file in
            reads += 1
            if reads == 2 { try FileManager.default.removeItem(at: file) }
            return try Data(contentsOf: file)
        })
        XCTAssertTrue(try reader.list(retention: .forever).isEmpty)
        try store.append(value, preferences: preferences)
        XCTAssertEqual(try reader.list(retention: .forever), [value])
    }

    func testSameDatePaginationIsStable() throws {
        let store = try store()
        for _ in 0..<100 { try store.append(record(), preferences: preferences) }
        let first = try store.list(retention: .forever)
        XCTAssertEqual(first, try store.list(retention: .forever))
        let second = try store.list(offset: 50, retention: .forever)
        XCTAssertEqual(Set((first + second).map(\.id)).count, 100)
    }

    /// 寫記錄排在低優先權的背景佇列，機器忙時會晚很久才輪到（GitHub 上量到約 7 秒）；提早放棄的話，晚到的回呼還會打進下一條測試。
    private let writerWait: TimeInterval = 60

    func testWriterIsNonblockingAndReportsFailureMessage() {
        let writer = LocalRecordWriter()
        let started = expectation(description: "背景開始")
        let completed = expectation(description: "背景完成")
        let release = DispatchSemaphore(value: 0)
        writer.enqueue(record(), save: { _ in
            XCTAssertFalse(Thread.isMainThread)
            started.fulfill()
            release.wait()
            throw CocoaError(.fileWriteNoPermission)
        }, completion: { message in
            XCTAssertEqual(message, "記錄沒存到")
            completed.fulfill()
        })
        // enqueue 已返回，背景仍卡在清理／寫入；主執行緒可繼續插字。
        wait(for: [started], timeout: writerWait)
        release.signal()
        wait(for: [completed], timeout: writerWait)
    }

    func testWriterSuccessAndFallbackFinalText() throws {
        let writer = LocalRecordWriter()
        let completed = expectation(description: "儲存成功")
        let value = LocalRecord(id: UUID(), createdAt: date, rawText: "里面的头发", finalText: "裡面的頭髮",
                                wasEnhanced: false, recordMs: 1000, transcribeMs: 100, enhanceMs: nil)
        let store = try store()
        writer.enqueue(value, save: { try store.append($0, preferences: self.preferences) }, completion: { message in
            XCTAssertNil(message)
            completed.fulfill()
        })
        wait(for: [completed], timeout: writerWait)
        let saved = try XCTUnwrap(store.list(retention: .forever).first)
        XCTAssertFalse(saved.wasEnhanced)
        XCTAssertEqual(saved.finalText ?? saved.rawText, "裡面的頭髮")
        XCTAssertEqual(saved.rawText, "里面的头发")
    }

    func testConcurrentListingSkipsUncommittedData() throws {
        let store = try store()
        let completed = DispatchGroup()
        let text = String(repeating: "甲", count: 1_000_000)
        let value = record(raw: text)
        completed.enter()
        DispatchQueue.global().async {
            defer { completed.leave() }
            do { try store.append(value, preferences: self.preferences) }
            catch { XCTFail("寫入失敗：\(error)") }
        }
        repeat {
            for saved in try store.list(retention: .forever) {
                XCTAssertEqual(saved.rawText.utf16.count, text.utf16.count)
            }
        } while completed.wait(timeout: .now()) != .success
        XCTAssertEqual(try store.list(retention: .forever), [value])
    }

    func testOpeningExistingDirectoryDoesNotResetBackupAttribute() throws {
        var calls = 0
        let mark: (inout URL) throws -> Void = { directory in
            calls += 1
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try directory.setResourceValues(values)
        }
        _ = try LocalRecordStore(container: root, markExcludedFromBackup: mark)
        XCTAssertEqual(calls, 1)
        _ = try LocalRecordStore(container: root, markExcludedFromBackup: mark)
        XCTAssertEqual(calls, 1, "只在建立目錄時設定，不因開啟而重設")
    }

    func testFailedBackupExclusionIsRetriedOnNextOpen() throws {
        struct MarkFailure: Error {}
        XCTAssertThrowsError(try LocalRecordStore(container: root, markExcludedFromBackup: { _ in throw MarkFailure() }))
        var calls = 0
        let store = try LocalRecordStore(container: root, markExcludedFromBackup: { directory in
            calls += 1
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try directory.setResourceValues(values)
        })
        XCTAssertEqual(calls, 1, "第一次標記失敗後，下次開啟要重建資料夾並再標一次")
        try assertExcludedFromBackup(store)
    }

    private func assertExcludedFromBackup(_ store: LocalRecordStore) throws {
        #if os(macOS)
        // macOS /tmp 的 URLResourceValues 讀回 false，但排除備份 xattr 確實存在。
        let name = "com.apple.metadata:com_apple_backup_excludeItem"
        let size = getxattr(store.directory.path, name, nil, 0, 0, 0)
        XCTAssertGreaterThan(size, 0)
        var data = Data(count: max(0, size))
        let count = data.withUnsafeMutableBytes { getxattr(store.directory.path, name, $0.baseAddress, $0.count, 0, 0) }
        XCTAssertEqual(count, size)
        let attribute = try PropertyListSerialization.propertyList(from: data, format: nil) as? String
        XCTAssertEqual(attribute, "com.apple.backupd")
        #else
        XCTAssertEqual(try store.directory.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
        #endif
    }

    func testDeletionPermissionFailurePropagates() throws {
        let store = try store()
        let value = record()
        try store.append(value, preferences: preferences)
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: store.directory.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: store.directory.path) }
        XCTAssertThrowsError(try store.delete(value.id))
    }

    func testAtomicWriteContractAndDeleteBeforeCommit() throws {
        let entered = expectation(description: "尚未提交")
        let completed = expectation(description: "提交完成")
        let release = DispatchSemaphore(value: 0)
        let app = try store()
        let value = record()
        let keyboard = try LocalRecordStore(container: root, writeData: { data, url, options in
            XCTAssertEqual(options, .atomic)
            entered.fulfill()
            release.wait()
            try data.write(to: url, options: options)
        })
        LocalRecordWriter().enqueue(value, save: { try keyboard.append($0, preferences: self.preferences) }, completion: { message in
            XCTAssertNil(message)
            completed.fulfill()
        })
        wait(for: [entered], timeout: writerWait)
        try app.deleteAll()
        release.signal()
        wait(for: [completed], timeout: writerWait)
        XCTAssertEqual(try app.list(retention: .forever), [value])
        try app.deleteAll()
        XCTAssertTrue(try app.list(retention: .forever).isEmpty)
    }

    func testTenThousandCleanup() throws {
        let store = try store()
        for _ in 0..<10_000 { try store.append(record(daysAgo: 8), preferences: preferences) }
        let began = Date()
        try store.removeExpired(retention: .sevenDays)
        print("記錄清理 10000 筆：\(Date().timeIntervalSince(began)) 秒")
        XCTAssertEqual(try store.statistics(retention: .forever).count, 0)
    }
}

final class RecordStatisticsTests: XCTestCase {
    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Taipei")!
        return calendar
    }
    private func date(_ text: String) -> Date { ISO8601DateFormatter().date(from: text)! }
    private func value(_ at: String, raw: String = "😀", ms: Int = 1000) -> LocalRecord {
        LocalRecord(id: UUID(), createdAt: date(at), rawText: raw, finalText: "整理後長很多個字",
                    wasEnhanced: true, recordMs: ms, transcribeMs: 0, enhanceMs: nil)
    }
    func testRawUTF16AndNegativeClamp() {
        var stats = RecordStatistics(now: date("2026-11-30T12:00:00+08:00"), calendar: calendar)
        stats.add(value("2026-11-30T11:00:00+08:00", raw: "😀a", ms: 10_000))
        XCTAssertEqual(stats.characters, 3)
        XCTAssertEqual(stats.todayCharacters, 3)
        XCTAssertEqual(stats.todayCount, 1)
        XCTAssertEqual(stats.savedMs, 0)
        stats.add(value("2026-11-30T11:30:00+08:00", raw: "1234567890", ms: 0))
        XCTAssertEqual(stats.savedMs, 9500)
    }
    func testStatisticsUsesInjectedCalendar() {
        var western = calendar
        western.timeZone = TimeZone(secondsFromGMT: -8 * 3600)!
        var stats = RecordStatistics(now: date("2026-11-30T00:30:00+08:00"), calendar: western)
        stats.add(value("2026-11-29T23:59:00+08:00"))
        XCTAssertEqual(stats.todayCount, 1)
        XCTAssertEqual(stats.weekCharacters, 2)
    }
    func testSundayMondayAndMidnight() {
        let sunday = value("2026-11-29T23:59:59+08:00")
        let monday = value("2026-11-30T00:00:00+08:00", raw: "abc")
        var before = RecordStatistics(now: date("2026-11-29T23:59:59+08:00"), calendar: calendar)
        before.add(value("2026-11-23T00:00:00+08:00", raw: "a"))
        before.add(sunday)
        XCTAssertEqual(before.todayCount, 1)
        XCTAssertEqual(before.weekCharacters, 3)
        var after = RecordStatistics(now: date("2026-11-30T00:00:00+08:00"), calendar: calendar)
        after.add(sunday); after.add(monday)
        XCTAssertEqual(after.todayCount, 1)
        XCTAssertEqual(after.todayCharacters, 3)
        XCTAssertEqual(after.weekCharacters, 3)
        XCTAssertEqual(after.count, 2)
    }
}
