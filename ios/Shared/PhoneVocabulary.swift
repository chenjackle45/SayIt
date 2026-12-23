import Foundation

/// 手機自己加的詞，和在這支手機上隱藏的電腦詞。比對一律忽略大小寫，跟電腦判斷重複詞的方式一致。
struct PhoneVocabulary: Codable {
    /// 依加入順序，越晚加的越優先
    private(set) var terms: [String] = []
    private(set) var hidden: [String] = []

    static func key(_ term: String) -> String { term.lowercased() }

    /// 空白或已經有的詞回傳 false。
    mutating func add(_ text: String) -> Bool {
        let term = text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !term.isEmpty, !terms.contains(where: { Self.key($0) == Self.key(term) }) else { return false }
        terms.append(term)
        return true
    }

    mutating func remove(_ term: String) { terms.removeAll { Self.key($0) == Self.key(term) } }
    mutating func hide(_ term: String) { hidden.append(term) }
    mutating func restore(_ term: String) { hidden.removeAll { Self.key($0) == Self.key(term) } }

    /// 電腦送來的是排好的一整串，沒有完整排名：拿掉隱藏的詞，再把手機的詞接在最優先的尾端。
    func whisperPrompt(synced: String, dictionary: @autoclosure () -> [String]) -> String {
        guard !terms.isEmpty || !hidden.isEmpty else { return synced }
        let dropped = Set((terms + hidden).map(Self.key))
        let computer = split(synced, dictionary: dictionary()).filter { !dropped.contains(Self.key($0)) }
        return SyncPrompts.whisperPrompt(ranked: (computer + terms).reversed())
    }

    /// 詞本身可能有逗號（例：「Acme, Inc.」），所以每次先認最長的已知詞，認不出來才照逗號切。
    /// 詞表和詞庫不一定是同一批，有歧義時隱藏的優先：寧可少送，不送出隱藏的詞。
    private func split(_ synced: String, dictionary: [String]) -> [String] {
        let pieces = synced.dropFirst(SyncPrompts.whisperPrefix.count).components(separatedBy: ", ")
        var known = Set((dictionary + terms + hidden).map(Self.key))
        let longest = known.map { $0.components(separatedBy: ", ").count }.max() ?? 1
        var result = [String]()
        var start = 0
        while start < pieces.count {
            let limit = min(longest, pieces.count - start)
            let count = (1...limit).last { known.contains(Self.key(pieces[start..<start + $0].joined(separator: ", "))) } ?? 1
            let term = pieces[start..<start + count].joined(separator: ", ")
            known.remove(Self.key(term)) // 一個詞只會出現一次，後面相同的字是拆開的詞
            result.append(term)
            start += count
        }
        return result.filter { !$0.isEmpty }
    }
}

/// 不放在掃碼資料夾，重新掃碼會清掉那裡。只有主 App 寫，鍵盤只讀。
struct PhoneVocabularyFile {
    let directory: URL?
    private var file: URL? { directory?.appendingPathComponent("words.json") }

    func read() throws -> PhoneVocabulary {
        guard let file else { throw CocoaError(.fileNoSuchFile) }
        do { return try JSONDecoder().decode(PhoneVocabulary.self, from: Data(contentsOf: file)) }
        catch CocoaError.fileReadNoSuchFile { return PhoneVocabulary() }
    }

    /// 讀不到就不寫，免得把還在的詞蓋成空的。
    func update<Value>(_ change: (inout PhoneVocabulary) -> Value) throws -> Value {
        var vocabulary = try read()
        let result = change(&vocabulary)
        guard var directory, let file else { throw CocoaError(.fileNoSuchFile) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try directory.setResourceValues(values)
        try JSONEncoder().encode(vocabulary).write(to: file, options: [.atomic, .completeFileProtection])
        return result
    }
}

/// 詞庫頁要顯示的內容：依來源分組，隱藏的另外列。
struct VocabularyList {
    enum Filter: Int { case all, phone, computer }

    struct Row: Identifiable {
        enum Origin {
            case phone(alsoOnComputer: Bool)
            case computer(IosDictionary.Term.Source)
            case hidden
        }
        let term: String
        let origin: Origin
        /// 整份清單裡不能重複，重複的列在畫面上會是空白。同一個詞可能手機、電腦各一列；
        /// 用位元組比，因為看起來一樣的「é」有兩種寫法，Swift 當成同一個字，電腦的資料庫會存成兩筆。
        var id: [UInt8] { Array("\(action) \(term)".utf8) }

        var label: String {
            switch origin {
            case .phone(let alsoOnComputer): return alsoOnComputer ? "這支手機 · 電腦也有" : "這支手機"
            case .computer(let source): return source == .manual ? "從電腦 · 手動" : "從電腦 · 自動學的"
            case .hidden: return "已隱藏"
            }
        }

        var action: String {
            switch origin {
            case .phone: return "刪除"
            case .computer: return "隱藏"
            case .hidden: return "恢復"
            }
        }
    }

    struct Section {
        let title: String
        let rows: [Row]
    }

    let sections: [Section]
    let hidden: [Row]

    init(phone: PhoneVocabulary, dictionary: IosDictionary?, query: String, filter: Filter) {
        let key = PhoneVocabulary.key
        func matches(_ term: String) -> Bool { query.isEmpty || term.localizedCaseInsensitiveContains(query) }
        let hiddenKeys = Set(phone.hidden.map(key))
        let computer = (dictionary?.terms ?? []).filter { matches($0.term) }
        let visible = computer.filter { !hiddenKeys.contains(key($0.term)) }
        let computerKeys = Set(visible.map { key($0.term) })
        let phoneKeys = Set(phone.terms.map(key))
        let own = phone.terms.reversed().filter(matches).map { Row(term: $0, origin: .phone(alsoOnComputer: computerKeys.contains(key($0)))) }
        func rows(_ source: IosDictionary.Term.Source) -> [Row] {
            visible.filter { $0.source == source && (filter == .computer || !phoneKeys.contains(key($0.term))) }
                .map { Row(term: $0.term, origin: .computer(source)) }
        }
        var sections = [Section]()
        if filter != .computer { sections.append(Section(title: "這支手機", rows: own)) }
        if filter != .phone {
            sections.append(Section(title: "從電腦（手動加的）", rows: rows(.manual)))
            sections.append(Section(title: "從電腦（自動學的）", rows: rows(.auto)))
        }
        self.sections = sections.filter { !$0.rows.isEmpty }
        hidden = filter == .phone ? [] : computer.filter { hiddenKeys.contains(key($0.term)) }.map { Row(term: $0.term, origin: .hidden) }
    }
}
