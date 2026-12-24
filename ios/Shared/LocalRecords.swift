import Foundation

struct LocalRecord: Codable, Equatable {
    let id: UUID
    let createdAt: Date
    let rawText: String
    var finalText: String?
    var wasEnhanced: Bool
    let recordMs: Int
    let transcribeMs: Int
    var enhanceMs: Int?
    /// 選字修改：原文是說的指令，結果是改好的字。舊的記錄檔沒有這欄。
    var isEdit: Bool?
}

enum RecordRetention: String, CaseIterable {
    case forever, thirtyDays, sevenDays, none

    var title: String {
        switch self {
        case .forever: return "永遠"
        case .thirtyDays: return "30 天"
        case .sevenDays: return "7 天"
        case .none: return "不保留"
        }
    }

    var days: Int? {
        switch self {
        case .forever: return nil
        case .thirtyDays: return 30
        case .sevenDays: return 7
        case .none: return 0
        }
    }

    func includes(_ date: Date, now: Date) -> Bool {
        guard let days else { return true }
        return days > 0 && date >= now.addingTimeInterval(-Double(days) * 86_400)
    }
}

struct RecordPreferences {
    static let group = "group.tw.jackle.sayit"
    static let forceTraditionalChineseKey = "forceTraditionalChinese"
    let defaults: UserDefaults

    init(defaults: UserDefaults = UserDefaults(suiteName: group)!) { self.defaults = defaults }

    var savesRecords: Bool {
        get { defaults.object(forKey: "savesRecords") as? Bool ?? true }
        nonmutating set { defaults.set(newValue, forKey: "savesRecords") }
    }
    /// #97：iPhone 自己的設定，不跟 Mac 同步；開啟後中文結果一律轉成繁體（台灣用字）。
    var forcesTraditionalChinese: Bool { defaults.bool(forKey: Self.forceTraditionalChineseKey) }
    var retention: RecordRetention {
        get { RecordRetention(rawValue: defaults.string(forKey: "recordRetention") ?? "") ?? .forever }
        nonmutating set { defaults.set(newValue.rawValue, forKey: "recordRetention") }
    }
}

/// 每筆 atomic 提交；跨程序只新增或刪除完整檔，不替換資料夾、不加鎖。
struct LocalRecordStore {
    let directory: URL
    let now: () -> Date
    let readData: (URL) throws -> Data
    let writeData: (Data, URL, Data.WritingOptions) throws -> Void

    init(container: URL? = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: RecordPreferences.group),
         now: @escaping () -> Date = Date.init,
         readData: @escaping (URL) throws -> Data = { try Data(contentsOf: $0) },
         writeData: @escaping (Data, URL, Data.WritingOptions) throws -> Void = { try $0.write(to: $1, options: $2) },
         markExcludedFromBackup: (inout URL) throws -> Void = { directory in
             var values = URLResourceValues()
             values.isExcludedFromBackup = true
             try directory.setResourceValues(values)
         }) throws {
        guard let container else { throw CocoaError(.fileNoSuchFile) }
        var directory = container.appendingPathComponent("records", isDirectory: true)
        if !FileManager.default.fileExists(atPath: directory.path) {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            do { try markExcludedFromBackup(&directory) }
            catch {
                // 標記失敗就把資料夾刪掉，下次重建時再標一次；否則之後永遠不會補標。
                try? FileManager.default.removeItem(at: directory)
                throw error
            }
        }
        self.directory = directory
        self.now = now
        self.readData = readData
        self.writeData = writeData
    }

    @discardableResult
    func append(_ record: LocalRecord, preferences: RecordPreferences) throws -> Bool {
        let retention = preferences.retention
        // 清理即使在關閉保存時也執行，整段由背景 writer 執行。
        try removeExpired(retention: retention)
        guard preferences.savesRecords, preferences.retention != .none else { return false }
        try writeData(JSONEncoder().encode(record), url(for: record.id), .atomic)
        return true
    }

    /// 只更新還在的那一筆：等待整理時被刪除或過期的記錄，不可以再寫回來。
    func update(_ record: LocalRecord, retention: RecordRetention) throws -> Bool {
        let file = url(for: record.id)
        guard FileManager.default.fileExists(atPath: file.path), retention.includes(record.createdAt, now: now()) else { return false }
        try writeData(JSONEncoder().encode(record), file, .atomic)
        return true
    }

    func recordFiles() throws -> [URL] {
        try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "json" }
    }

    func read(_ file: URL) -> LocalRecord? {
        guard let data = try? readData(file) else { return nil }
        return try? JSONDecoder().decode(LocalRecord.self, from: data)
    }

    func list(offset: Int = 0, retention: RecordRetention) throws -> [LocalRecord] {
        let date = now()
        // 掃描時只保留日期與路徑；不把全部正文留在記憶體。
        let index = try recordFiles().compactMap { file -> (URL, Date)? in
            guard let record = read(file), retention.includes(record.createdAt, now: date) else { return nil }
            return (file, record.createdAt)
        }.sorted { $0.1 > $1.1 }
        return index.dropFirst(offset).prefix(50).compactMap { read($0.0) }
    }

    func statistics(retention: RecordRetention, calendar: Calendar = .current) throws -> RecordStatistics {
        let date = now()
        var stats = RecordStatistics(now: date, calendar: calendar)
        for file in try recordFiles() {
            if let record = read(file), retention.includes(record.createdAt, now: date) { stats.add(record) }
        }
        return stats
    }

    func removeExpired(retention: RecordRetention) throws {
        guard retention != .forever else { return }
        let date = now()
        let files = try recordFiles().filter { file in
            guard let record = read(file) else { return false }
            return !retention.includes(record.createdAt, now: date)
        }
        try deleteFiles(files)
    }

    func delete(_ id: UUID) throws { try deleteFiles([url(for: id)]) }
    func deleteAll() throws {
        let recordings = directory.deletingLastPathComponent().appendingPathComponent("recordings", isDirectory: true)
        if FileManager.default.fileExists(atPath: recordings.path) {
            let files = try FileManager.default.contentsOfDirectory(at: recordings, includingPropertiesForKeys: nil)
            try deleteFiles(files.filter { $0.pathExtension == "pcm" || $0.pathExtension == "multipart" })
        }
        try deleteFiles(recordFiles())
    }

    func deleteFiles(_ files: [URL]) throws {
        for file in files {
            do { try FileManager.default.removeItem(at: file) }
            catch let error as NSError where error.domain == NSCocoaErrorDomain && error.code == NSFileNoSuchFileError { continue }
        }
    }

    private func url(for id: UUID) -> URL { directory.appendingPathComponent("\(id.uuidString).json") }
}

struct RecordStatistics {
    private let dayStart: Date
    private let weekStart: Date
    private(set) var count = 0
    private(set) var characters = 0
    private(set) var recordMs = 0
    private(set) var todayCount = 0
    private(set) var todayCharacters = 0
    private(set) var weekCharacters = 0

    init(now: Date, calendar: Calendar = .current) {
        dayStart = calendar.startOfDay(for: now)
        let daysSinceMonday = (calendar.component(.weekday, from: now) + 5) % 7
        weekStart = calendar.date(byAdding: .day, value: -daysSinceMonday, to: dayStart)!
    }

    mutating func add(_ record: LocalRecord) {
        let chars = record.rawText.utf16.count
        count += 1
        characters += chars
        recordMs += record.recordMs
        if record.createdAt >= dayStart { todayCount += 1; todayCharacters += chars }
        if record.createdAt >= weekStart { weekCharacters += chars }
    }

    var savedMs: Int { max(0, Int((Double(characters) / 40 * 60_000).rounded()) - recordMs) }
}

/// 寫入與過期掃描不佔接收／插字所在的主執行緒。
final class LocalRecordWriter {
    private let queue = DispatchQueue(label: "tw.jackle.sayit.records", qos: .utility)

    func enqueue(_ record: LocalRecord,
                 save: @escaping (LocalRecord) throws -> Void = { record in
                     let preferences = RecordPreferences()
                     do { try LocalRecordStore().append(record, preferences: preferences) }
                     // 沒開保存時本來就不寫，清理失敗不需要提示「記錄沒存到」。
                     catch where !preferences.savesRecords || preferences.retention == .none {}
                 },
                 completion: @escaping (String?) -> Void) {
        queue.async {
            do { try save(record); completion(nil) }
            catch { completion("記錄沒存到") }
        }
    }
}
