import XCTest
import SoundAnalysis
import Darwin

final class SpeechTrimTests: XCTestCase {
    private func residentMB() -> Double {
        var info = mach_task_basic_info()
        var count = mach_msg_type_number_t(MemoryLayout<mach_task_basic_info>.size / MemoryLayout<natural_t>.size)
        let status = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                task_info(mach_task_self_, task_flavor_t(MACH_TASK_BASIC_INFO), $0, &count)
            }
        }
        XCTAssertEqual(status, KERN_SUCCESS)
        return Double(info.resident_size) / 1_048_576
    }

    func testFiveMinuteAnalysisMemoryStaysBounded() async throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("memory-\(UUID()).pcm")
        defer { try? FileManager.default.removeItem(at: file) }
        try Data(repeating: 0, count: 32_000).write(to: file)
        _ = try await SpeechTrim.analyze(file) // 先載入分類器，排除固定模型成本。
        func heapMB() -> Double {
            var stats = malloc_statistics_t()
            malloc_zone_statistics(nil, &stats)
            return Double(stats.size_in_use) / 1_048_576
        }
        func measureHeap(seconds: UInt64) async throws -> (level: Double, peak: Double) {
            let handle = try FileHandle(forWritingTo: file)
            try handle.truncate(atOffset: seconds * 32_000)
            try handle.close()
            let queue = DispatchQueue(label: "speech-memory-sampler")
            var samples: [Double] = []
            let timer = DispatchSource.makeTimerSource(queue: queue)
            timer.schedule(deadline: .now(), repeating: .milliseconds(2))
            timer.setEventHandler { samples.append(heapMB()) }
            timer.resume()
            defer { timer.cancel(); queue.sync {} }
            let ranges = try await SpeechTrim.analyze(file)
            timer.cancel()
            XCTAssertEqual(ranges, [])
            let levels = queue.sync { samples }
            guard levels.count >= 50 else {
                XCTFail("只抽到 \(levels.count) 個樣本，量不準")
                return (0, 0)
            }
            // level 是連續 5 個樣本取中位數，再取最高：偶爾有一瞬間多配 3 MiB，長短錄音都會遇到，不算進來。
            let level = (0...(levels.count - 5)).map { levels[$0..<($0 + 5)].sorted()[2] }.max()!
            return (level, levels.max()!)
        }
        // 比絕對值，不減起點：前一次分析的記憶體有時還沒釋放完，起點會偏高 3 到 12 MiB。
        let short = try await measureHeap(seconds: 60)
        let long = try await measureHeap(seconds: 300)
        let difference = long.level - short.level
        let spike = long.peak - short.level
        let message = "分析時的 heap：60 秒 \(short.level) MiB；300 秒 \(long.level) MiB；差值 \(difference) MiB；瞬間最高多 \(spike) MiB"
        print(message)
        // 比較長短錄音，消除與長度無關、隨環境變動的固定成本。
        XCTAssertLessThan(difference, 3, message)
        // 一次讀進 300 秒的錄音會多約 9 MiB，就算只留一瞬間也要抓到；平常的瞬間突波約 3 MiB。
        XCTAssertLessThan(spike, 6, message)
    }

    func testFiveMinuteUploadMemoryStaysBounded() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("upload-memory-\(UUID())")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appendingPathComponent("audio.pcm")
        try Data(repeating: 0, count: 32_000).write(to: file)
        _ = try GroqTranscription.makeUpload(pcmURL: file, key: "fixture", boundary: "warm")
        let handle = try FileHandle(forWritingTo: file)
        try handle.truncate(atOffset: 300 * 32_000)
        try handle.close()
        let delta = try await Task.detached {
            let before = self.residentMB()
            var peak = before
            _ = try GroqTranscription.makeUpload(pcmURL: file, key: "fixture", boundary: "memory",
                readChunk: { input, count in
                    let chunk = try input.read(upToCount: count) ?? Data()
                    peak = max(peak, self.residentMB())
                    return chunk
                })
            return peak - before
        }.value
        print("組包 5 分鐘 RSS 增量：\(delta) MiB")
        XCTAssertLessThan(delta, 3, "組包記憶體不可隨 PCM 長度累積")
    }

    func testMergeBeforeDiscardAndPadWithoutMergingPaddedSegments() {
        let windows: [SpeechTrim.Window] = [
            .init(start: 0, end: 0.1, speech: 0.5),
            .init(start: 0.8, end: 0.9, speech: 0.8),
            .init(start: 2, end: 2.3, speech: 0.9),
            .init(start: 4, end: 4.249, speech: 1),
            .init(start: 5, end: 6, speech: 0.49)]
        XCTAssertEqual(SpeechTrim.segments(windows: windows, sampleCount: 96_000), [0..<22_400, 24_000..<44_800])
        XCTAssertEqual(SpeechTrim.segments(windows: [.init(start: 0, end: 8, speech: 1)], sampleCount: 16_000), [0..<16_000])
        XCTAssertEqual(SpeechTrim.segments(windows: [.init(start: 0, end: 1, speech: 0.49)], sampleCount: 16_000), [])
    }

    func testActualStreamCompletesZeroWindowsForShortPCM() async throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("short-\(UUID()).pcm")
        defer { try? FileManager.default.removeItem(at: file) }
        try Data(repeating: 0, count: 25_600).write(to: file)
        let result = try await SpeechTrim.analyze(file)
        XCTAssertNil(result)
    }

    func testActualStreamRetainsShortSpeechAtIncompleteTailWithoutExtendingAudio() async throws {
        let fixture = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("Fixtures/speech-tail-hao.pcm")
        // 量測用 TTS「好」的 0.4 秒 PCM；前置靜音使人聲落在未滿的最後分類窗。
        var pcm = Data(repeating: 0, count: 33_600)
        pcm.append(try Data(contentsOf: fixture))
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("tail-\(UUID()).pcm")
        defer { try? FileManager.default.removeItem(at: file) }
        try pcm.write(to: file)
        let ranges = try await SpeechTrim.analyze(file)
        XCTAssertEqual(ranges, [0..<(pcm.count / 2)])
        XCTAssertEqual(try Data(contentsOf: file), pcm)
    }

    func testAlignedAudioDoesNotAddAnotherClassificationWindow() async throws {
        let fixture = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("Fixtures/speech-tail-hao.pcm")
        var pcm = Data(repeating: 0, count: 40_000)
        pcm.append(try Data(contentsOf: fixture).prefix(8_000))
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("aligned-\(UUID()).pcm")
        defer { try? FileManager.default.removeItem(at: file) }
        try pcm.write(to: file)
        let ranges = try await SpeechTrim.analyze(file)
        XCTAssertEqual(ranges, [], "已對齊的尾端不應多造一窗，改變原分類結果")
    }

    func testActualStreamReportsFirstWindowAndLowConfidenceSilence() async throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("silence-\(UUID()).pcm")
        defer { try? FileManager.default.removeItem(at: file) }
        try Data(repeating: 0, count: 96_000).write(to: file)
        var firstWindows = 0
        let ranges = try await SpeechTrim.analyze(file, onFirstWindow: { firstWindows += 1 })
        XCTAssertEqual(ranges, [])
        XCTAssertEqual(firstWindows, 1)
        try FileManager.default.removeItem(at: file)
        do { _ = try await SpeechTrim.analyze(file); XCTFail("遺失檔案應回報錯誤") }
        catch { XCTAssertTrue(error is CocoaError) }
    }

    func testObserverWaitsForCompletionAndPropagatesError() throws {
        let request = try SNClassifySoundRequest(classifierIdentifier: .version1)
        let observer = SpeechTrim.Collector(onFirstWindow: {})
        let started = DispatchSemaphore(value: 0)
        let finished = DispatchSemaphore(value: 0)
        DispatchQueue.global().async {
            started.signal()
            do { XCTAssertEqual(try observer.result().count, 0) } catch { XCTFail("\(error)") }
            finished.signal()
        }
        XCTAssertEqual(started.wait(timeout: .now() + 2), .success)
        XCTAssertEqual(finished.wait(timeout: .now() + 0.05), .timedOut)
        observer.requestDidComplete(request)
        XCTAssertEqual(finished.wait(timeout: .now() + 2), .success)
        let failed = SpeechTrim.Collector(onFirstWindow: {})
        failed.request(request, didFailWithError: CocoaError(.fileReadUnknown))
        XCTAssertThrowsError(try failed.result()) { XCTAssertEqual(($0 as? CocoaError)?.code, .fileReadUnknown) }
    }

    func testSelectedMultipartExactBytesClampsSamplesAndSkipsOddByte() throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("ranges-\(UUID()).pcm")
        defer { try? FileManager.default.removeItem(at: file); try? FileManager.default.removeItem(at: file.deletingPathExtension().appendingPathExtension("fixed.multipart")) }
        let pcm = Data([1, 2, 3, 4, 5, 6, 7, 8, 99])
        try pcm.write(to: file)
        let upload = try GroqTranscription.makeUpload(pcmURL: file, key: "fixture", boundary: "fixed", sampleRanges: [-3..<1, 3..<20, 20..<30])
        var expected = Data([1, 2]); expected.append(Data(repeating: 0, count: 9_600)); expected.append(contentsOf: [7, 8])
        XCTAssertEqual(try Data(contentsOf: upload.file), GroqTranscription.makeMultipart(wav: GroqTranscription.makeWAV(pcm: expected, sampleRate: 16_000), boundary: "fixed"))
        let full = try GroqTranscription.makeUpload(pcmURL: file, key: "fixture", boundary: "fixed")
        XCTAssertEqual(try Data(contentsOf: full.file), GroqTranscription.makeMultipart(wav: GroqTranscription.makeWAV(pcm: Data(pcm.prefix(8)), sampleRate: 16_000), boundary: "fixed"))
        XCTAssertThrowsError(try GroqTranscription.makeUpload(pcmURL: file, key: "fixture", readChunk: { _, _ in Data() })) {
            XCTAssertEqual($0.localizedDescription, "錄音檔提前結束，未送出")
        }
    }

    func testExactLimitAndOneSampleOverAndOversizedOriginalTrimmed() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("limit-\(UUID())")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appendingPathComponent("large.pcm")
        try Data().write(to: file)
        let handle = try FileHandle(forWritingTo: file)
        defer { try? handle.close() }
        try handle.truncate(atOffset: 25_000_000)
        let count = (25_000_000 - 44) / 2
        let exact = try GroqTranscription.makeUpload(pcmURL: file, key: "fixture", boundary: "fixed", sampleRanges: [0..<count])
        let bytes = try Data(contentsOf: exact.file)
        XCTAssertEqual(bytes, GroqTranscription.makeMultipart(wav: GroqTranscription.makeWAV(pcm: Data(repeating: 0, count: count * 2), sampleRate: 16_000), boundary: "fixed"))
        XCTAssertThrowsError(try GroqTranscription.makeUpload(pcmURL: file, key: "fixture", sampleRanges: [0..<(count + 1)]))
        XCTAssertThrowsError(try GroqTranscription.makeUpload(pcmURL: file, key: "fixture"))
        XCTAssertNoThrow(try GroqTranscription.makeUpload(pcmURL: file, key: "fixture", sampleRanges: [0..<10]))
    }
}
