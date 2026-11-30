import Foundation

enum KeyboardOnboarding {
    /// 共用鑰匙圈只由鍵盤在完整取用開啟時寫入 ISO 8601 時間；顯示歷史而非即時狀態。
    static func fullAccessMessage(_ confirmation: Result<String?, Error>, timeZone: TimeZone = .current) -> String {
        switch confirmation {
        case .success(let time?): return "上次確認：已開（\(localTime(time, timeZone: timeZone))）"
        case .success(nil): return "尚未確認"
        case .failure(let error): return "無法讀取上次確認：\(error.localizedDescription)"
        }
    }

    /// 鍵盤寫入的是 UTC ISO 8601；顯示時轉成使用者時區。解析失敗就原樣顯示。
    static func localTime(_ iso: String, timeZone: TimeZone = .current) -> String {
        guard let date = ISO8601DateFormatter().date(from: iso) else { return iso }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "zh_Hant_TW")
        formatter.timeZone = timeZone
        formatter.dateFormat = "yyyy/M/d HH:mm"
        return formatter.string(from: date)
    }
}
