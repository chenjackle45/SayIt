import XCTest
#if os(macOS)
import Darwin
#endif

@MainActor
final class TraditionalChineseConverterTests: XCTestCase {
    private var iosRoot: URL { URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent() }
    private var resource: URL { iosRoot.appendingPathComponent("Generated/OpenCC/cn2tw.bin") }

    func testAllMacGoldenVectorsAndThreeRequiredPhrases() async throws {
        struct Vector: Decodable { let input: String; let expected: String }
        let bundle = Bundle(for: Self.self)
        let fixture = bundle.url(forResource: "opencc-golden", withExtension: "json") ?? iosRoot.appendingPathComponent("Tests/Fixtures/opencc-golden.json")
        let vectors = try JSONDecoder().decode([Vector].self, from: Data(contentsOf: fixture))
        XCTAssertEqual(vectors.count, 240)
        let converter = TraditionalChineseConverter(resourceURL: resource)
        for vector in vectors { XCTAssertEqual(Array(try converter.convert(vector.input).unicodeScalars), Array(vector.expected.unicodeScalars), vector.input) }
        for input in ["里面的头发", "面条", "台湾周末发表回复"] {
            let vector = try XCTUnwrap(vectors.first { $0.input == input })
            XCTAssertEqual(try converter.convert(input), vector.expected)
        }
        XCTAssertEqual(try converter.convert(""), "")
    }

    func testNormalizationLongestPrefixUnicodeAndIDS() throws {
        let converter = TraditionalChineseConverter(resourceURL: resource)
        let vectors = [("神发", "神發"), ("𠮷发", "𠮷發"), ("发型发", "髮型發"),
            ("⿰发里", "⿰发里"), ("⿲发里面", "⿲发里面"), ("⿰⿱发", "⿰⿱发"),
            ("⿰发", "⿰發"), ("⿲发里", "⿲發裡"), ("⿰⿱发里头发", "⿰⿱发里头發")]
        // 比 Unicode scalar：String == 會把相容字 U+FA19 與 U+795E 視為相等，測不出正規化。
        for (input, expected) in vectors { XCTAssertEqual(Array(try converter.convert(input).unicodeScalars), Array(expected.unicodeScalars), input) }
    }

    func testLazyLoadingReuseAndConcurrentConversions() async throws {
        XCTAssertTrue(TraditionalChineseConverter.shared === TraditionalChineseConverter.shared)
        let copy = FileManager.default.temporaryDirectory.appendingPathComponent("sayit-opencc-\(UUID()).bin")
        defer { try? FileManager.default.removeItem(at: copy) }
        let converter = TraditionalChineseConverter(resourceURL: copy)
        XCTAssertEqual(converter.statistics.loads, 0)
        try FileManager.default.copyItem(at: resource, to: copy)
        let outputs = try await withThrowingTaskGroup(of: String.self) { group in
            for _ in 0..<32 { group.addTask { try converter.convert("里面的头发") } }
            var outputs: [String] = []
            for try await output in group { outputs.append(output) }
            return outputs
        }
        XCTAssertEqual(outputs, Array(repeating: "裡面的頭髮", count: 32))
        XCTAssertEqual(converter.statistics.loads, 1)
        try FileManager.default.removeItem(at: copy)
        XCTAssertEqual(try converter.convert("面条"), "麵條")
        XCTAssertEqual(converter.statistics.loads, 1)
    }

    func testSortedIndexUsesLogarithmicEdgeSearch() throws {
        let converter = TraditionalChineseConverter(resourceURL: resource)
        XCTAssertEqual(try converter.convert(String(repeating: "𠮷", count: 1024)), String(repeating: "𠮷", count: 1024))
        // 四張 trie 每個 scalar 的 root 查找，最寬 root 也不超過 Unicode scalar 數。
        XCTAssertGreaterThan(converter.statistics.comparisons, 0)
        XCTAssertLessThanOrEqual(converter.statistics.comparisons, 1024 * 4 * 21)
    }

    func testMissingAndUnreadableResourcesKeepSpecificErrorsAndDoNotSendAI() async {
        for (url, reason) in [(nil as URL?, "找不到繁中轉換資源"),
            (FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString), "無法載入繁中轉換資源")] {
            let converter = TraditionalChineseConverter(resourceURL: url)
            XCTAssertThrowsError(try converter.convert("原文")) { XCTAssertEqual($0.localizedDescription, reason) }
            let snapshot = IosSnapshot(version: 1, whisperPrompt: "", whisperModel: "whisper-large-v3", language: nil,
                transcriptLocale: "zh-TW", provider: .groq, model: "llama", systemPrompt: "整理", wrapTranscript: true, threshold: 0, updatedAt: "fixture")
            var sends = 0
            let result = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot), read: { _ in "groq" },
                isCurrent: { true }, hasFullAccess: { true }, convert: { try converter.convert($0) },
                send: { _ in sends += 1; return (Data(), 200) })
            XCTAssertEqual(result, .init(text: "原文", reason: reason))
            XCTAssertEqual(sends, 0)
        }
    }

#if os(macOS)
    func testGeneratorPriorityFirstAlternativeAndSegmentationBoundaries() throws {
        let output = FileManager.default.temporaryDirectory.appendingPathComponent("sayit-trie-\(UUID())", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: output) }
        let root = iosRoot.deletingLastPathComponent()
        let scriptURL = root.appendingPathComponent("scripts/prepare-ios-opencc.mjs")
        var script = try String(contentsOf: scriptURL, encoding: .utf8)
        // 透過真實編譯器產生刻意有衝突、多值與跨切詞邊界的字典，不複製編譯邏輯。
        let config = #"{"normalizationChain":[["神 神"]],"segmentation":["甲乙 甲乙"],"conversionChain":[["甲乙 丙|甲 丁|神发 神髮|发 發|重 高|多 首 次|𠮷 吉","重 低"],["丙戊 錯|丙 正|戊 後"]]}"#
        script = script.replacingOccurrences(of: "const config = configs.s2tw;", with: "const config = \(config);")
        script = script.replacingOccurrences(of: "new URL('../', import.meta.url)", with: "new URL(\(String(reflecting: root.absoluteString)))")
        script = script.replacingOccurrences(of: "new URL('ios/Generated/OpenCC/', root)", with: "new URL(\(String(reflecting: output.absoluteString)))")
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        process.arguments = ["node", "--input-type=module", "-e", script]
        process.currentDirectoryURL = root
        let pipe = Pipe()
        process.standardOutput = pipe
        process.standardError = pipe
        try process.run()
        let log = String(decoding: pipe.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
        process.waitUntilExit()
        XCTAssertEqual(process.terminationStatus, 0, log)
        let converter = TraditionalChineseConverter(resourceURL: output.appendingPathComponent("cn2tw.bin"))
        for (input, expected) in [("重多", "高首"), ("甲乙戊", "正後"), ("神发", "神髮"),
            ("甲乙xz甲乙", "正xz正"), ("𠮷", "吉"), ("甲乙", "正")] {
            XCTAssertEqual(try converter.convert(input), expected, input)
        }
    }

    func testMappedResourceDoesNotCopyUnusedPages() throws {
        let copy = FileManager.default.temporaryDirectory.appendingPathComponent("sayit-map-\(UUID()).bin")
        defer { try? FileManager.default.removeItem(at: copy) }
        try FileManager.default.copyItem(at: resource, to: copy)
        let file = try FileHandle(forWritingTo: copy)
        try file.truncate(atOffset: UInt64(try file.seekToEnd()) + 32 * 1024 * 1024)
        try file.close()
        func resident() -> UInt64 {
            var info = mach_task_basic_info()
            var count = mach_msg_type_number_t(MemoryLayout<mach_task_basic_info>.size / MemoryLayout<natural_t>.size)
            let status = withUnsafeMutablePointer(to: &info) {
                $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                    task_info(mach_task_self_, task_flavor_t(MACH_TASK_BASIC_INFO), $0, &count)
                }
            }
            XCTAssertEqual(status, KERN_SUCCESS)
            return info.resident_size
        }
        let before = resident()
        let converter = TraditionalChineseConverter(resourceURL: copy)
        XCTAssertEqual(try converter.convert("里面的头发"), "裡面的頭髮")
        let delta = Int64(resident()) - Int64(before)
        XCTAssertLessThanOrEqual(delta, 10_000_000, "映射不可複製32MB未觸及的頁面")
    }

    func testMemoryFootprint() throws {
        func memory() throws -> (resident: UInt64, footprint: UInt64) {
            var basic = mach_task_basic_info()
            var basicCount = mach_msg_type_number_t(MemoryLayout<mach_task_basic_info>.size / MemoryLayout<natural_t>.size)
            let basicResult = withUnsafeMutablePointer(to: &basic) {
                $0.withMemoryRebound(to: integer_t.self, capacity: Int(basicCount)) {
                    task_info(mach_task_self_, task_flavor_t(MACH_TASK_BASIC_INFO), $0, &basicCount)
                }
            }
            XCTAssertEqual(basicResult, KERN_SUCCESS)
            var vm = task_vm_info_data_t()
            var vmCount = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
            let vmResult = withUnsafeMutablePointer(to: &vm) {
                $0.withMemoryRebound(to: integer_t.self, capacity: Int(vmCount)) {
                    task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &vmCount)
                }
            }
            XCTAssertEqual(vmResult, KERN_SUCCESS)
            return (basic.resident_size, vm.phys_footprint)
        }
        let before = try memory()
        let converter = TraditionalChineseConverter(resourceURL: resource)
        let start = DispatchTime.now().uptimeNanoseconds
        XCTAssertEqual(try converter.convert("里面的头发"), "裡面的頭髮")
        let first = DispatchTime.now().uptimeNanoseconds - start
        let inputs = ["里面的头发", "面条", "台湾周末发表回复", "这个软件处理电脑里面的数据"]
        for index in 1..<20 { _ = try converter.convert(inputs[index % inputs.count]) }
        let after = try memory()
        let delta = Int64(after.resident) - Int64(before.resident)
        print("OpenCC memory resident before=\(before.resident) after=\(after.resident) delta=\(delta); phys_footprint before=\(before.footprint) after=\(after.footprint) delta=\(Int64(after.footprint) - Int64(before.footprint)); first_load_convert_ms=\(Double(first) / 1_000_000)")
        XCTAssertLessThanOrEqual(delta, 10_000_000)
        XCTAssertLessThanOrEqual(Int64(after.footprint) - Int64(before.footprint), 10_000_000)
        XCTAssertEqual(converter.statistics.loads, 1)
    }
#endif
}

#if canImport(UIKit)
import UIKit

@MainActor
final class EnhancementSurfaceTests: XCTestCase {
    func testFallbackNoticeAppearsInHeaderForInsertedAndPending() {
        for state: RecordingSession.State in [.inserted, .readyToInsert(automatically: false)] {
            for mode: KeyboardPresentation.Mode in [.voice, .typing] {
                let surface = KeyboardSurface(frame: CGRect(x: 0, y: 0, width: 393, height: 261))
                surface.render(mode: mode, page: 0, shifted: false, state: state,
                               issue: nil, prompt: nil, notice: nil,
                               returnTitle: "換行", globe: true, enhancementNotice: "未整理：字數未達門檻")
                surface.layoutIfNeeded()
                let caption = descendants(surface).compactMap { $0 as? UILabel }.first { $0.accessibilityIdentifier == "enhancementNotice" }
                XCTAssertEqual(caption?.text, "未整理：字數未達門檻")
                XCTAssertLessThanOrEqual(caption!.convert(caption!.bounds, to: surface).maxY, KeyboardTokens.Layout.headerHeight)
                XCTAssertGreaterThan(caption!.bounds.width, 0)
            }
        }
    }

    /// 上一次插入成功後，下一次被擋下也要看得到原因。
    func testBlockedReasonAppearsWhetherOrNotSomethingWasJustInserted() {
        for state: RecordingSession.State in [.idle, .inserted] {
            let surface = KeyboardSurface(frame: CGRect(x: 0, y: 0, width: 393, height: 261))
            surface.render(mode: .voice, page: 0, shifted: false, state: state, issue: nil, prompt: nil,
                           notice: SelectionReading.incompleteMessage, returnTitle: "換行", globe: true)
            XCTAssertTrue(descendants(surface).contains { ($0 as? UILabel)?.text == SelectionReading.incompleteMessage })
        }
    }

    func testEnhancementConsentCardNamesProviderAndBothChoices() {
        let surface = KeyboardSurface(frame: CGRect(x: 0, y: 0, width: 393, height: 261))
        surface.render(mode: .voice, page: 0, shifted: false, state: .idle,
                       issue: nil, prompt: .enhancement(.iCloud, .groq), notice: nil,
                       returnTitle: "換行", globe: true)
        let views = descendants(surface)
        XCTAssertTrue(views.compactMap { $0 as? UILabel }.contains { ($0.text ?? "").contains("Groq 會收到逐字稿、整理指示（含自訂指示），以及你選來修改的文字") })
        for title in ["同意", "只轉文字、不整理"] { XCTAssertTrue(views.contains { $0.accessibilityLabel == title }) }
    }

    private func descendants(_ view: UIView) -> [UIView] { view.subviews + view.subviews.flatMap(descendants) }
}
#endif
