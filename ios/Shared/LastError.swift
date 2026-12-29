import Foundation

/// 最近一次連線錯誤，給「回報問題」用。只存步驟、代碼和時間；
/// 服務回傳的原文、請求內容和金鑰都不經過這裡。存在 App 與鍵盤共用的本機設定。
struct LastError: Codable, Equatable {
    let step: String
    let code: String
    let at: Date

    static let key = "lastError"
    static var shared: UserDefaults? { UserDefaults(suiteName: RecordPreferences.group) }

    static func latest(_ defaults: UserDefaults? = shared) -> LastError? {
        defaults?.data(forKey: key).flatMap { try? JSONDecoder().decode(LastError.self, from: $0) }
    }

    static func record(_ step: String, status: Int?, error: Error?, defaults: UserDefaults? = shared, at date: Date = Date()) {
        if (error as? URLError)?.code == .cancelled { return } // 使用者自己取消不算錯誤
        let code: String
        if let status, !(200..<300).contains(status) {
            code = "HTTP \(status)"
        } else if let error = error as? URLError {
            code = error.code == .timedOut ? "逾時" : "連線失敗（\(error.code.rawValue)）"
        } else { return }
        defaults?.set(try? JSONEncoder().encode(LastError(step: step, code: code, at: date)), forKey: key)
    }

    static func track(_ step: String, _ send: () async throws -> (Data, Int)) async throws -> (Data, Int) {
        do {
            let answer = try await send()
            record(step, status: answer.1, error: nil)
            return answer
        } catch {
            record(step, status: nil, error: error)
            throw error
        }
    }
}
