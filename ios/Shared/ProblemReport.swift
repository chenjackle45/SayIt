import Foundation

/// 回報信的內容：頁面上看到什麼，信裡就寫什麼。
struct ProblemReport {
    struct Field { let title: String; let value: String }
    static let address = "sayit-support@googlegroups.com"
    /// 再長就不交給郵件 App，跟 Android 同一個上限。
    static let maxMailLength = 10_000

    static func fields(version: String, build: String, model: String, machine: String, system: String,
                       lastError: LastError?, keyboardAdded: Bool, fullAccess: Date?, timeZone: TimeZone = .current) -> [Field] {
        func time(_ date: Date, _ format: String) -> String {
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "zh_Hant_TW")
            formatter.timeZone = timeZone
            formatter.dateFormat = format
            return formatter.string(from: date)
        }
        var fields = [Field(title: "SayIt", value: "iPhone 版 \(version) (\(build))"),
                      Field(title: "手機", value: "\(model)（\(machine)），\(system)")]
        if let lastError {
            fields.append(Field(title: "最近一次錯誤", value: "\(lastError.step)，\(lastError.code)，\(time(lastError.at, "M/d HH:mm"))"))
        }
        // 重裝後鍵盤留下的時間可能是舊的，所以寫「上次鍵盤回報」
        let access = fullAccess.map { "上次鍵盤回報已開（\(time($0, "yyyy/M/d HH:mm"))）" } ?? "沒有鍵盤回報的紀錄"
        fields.append(Field(title: "SayIt 鍵盤", value: "\(keyboardAdded ? "已加入" : "還沒加入")；完整取用：\(access)"))
        return fields
    }

    static let vpnTitle = "VPN"
    static let vpnChoices = ["開著", "沒開", "不知道"]

    static func body(message: String, fields: [Field], vpn: String, removed: Set<String>) -> String {
        let shown = (fields + [Field(title: vpnTitle, value: vpn)]).filter { !removed.contains($0.title) }
        return ([message, ""] + shown.map { "\($0.title)：\($0.value)" }).joined(separator: "\n")
    }

    static func mailURL(body: String) -> URL {
        // 只留英數字，其餘全部編碼：「&」「+」「#」原樣放進去會被當成網址的一部分
        func encode(_ text: String) -> String {
            text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\n", with: "\r\n")
                .addingPercentEncoding(withAllowedCharacters: CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"))!
        }
        return URL(string: "mailto:\(address)?subject=\(encode("SayIt 問題回報"))&body=\(encode(body))")!
    }

    /// 機型代號，例如 iPhone16,2；不是使用者取的裝置名稱。
    static var machine: String {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }
}
