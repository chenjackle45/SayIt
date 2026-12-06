import Foundation
import AVFoundation
import SoundAnalysis

/// 與量測工具相同的分類窗與剪輯規則；區間最後才換成半開 sample 範圍。
enum SpeechTrim {
    struct Window {
        let start: Double
        let end: Double
        let speech: Double
    }

    static func segments(windows: [Window], sampleCount: Int) -> [Range<Int>] {
        let duration = Double(sampleCount) / 16_000
        var merged: [(Double, Double)] = []
        for window in windows where window.speech >= 0.5 {
            let end = min(window.end, duration)
            if let last = merged.last, window.start - last.1 < 1 {
                merged[merged.count - 1].1 = max(last.1, end)
            } else { merged.append((window.start, end)) }
        }
        return merged.filter { $0.1 - $0.0 >= 0.25 }.map { start, end in
            let lower = max(0, Int((start - 0.5) * 16_000))
            let upper = min(sampleCount, Int((end + 0.5) * 16_000))
            return lower..<upper
        }
    }

    /// nil 表示零分類窗，必須送原音；空陣列表示已完成分類但沒有可送的人聲。
    static func analyze(_ file: URL, onFirstWindow: @escaping () -> Void = {}) async throws -> [Range<Int>]? {
        // 明確在 MainActor 之外分析，避免未來預設 actor 隔離改變執行位置。
        try await Task.detached {
            let input = try FileHandle(forReadingFrom: file)
            defer { try? input.close() }
            let format = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 16_000,
                                       channels: 1, interleaved: false)!
            let analyzer = SNAudioStreamAnalyzer(format: format)
            let request = try SNClassifySoundRequest(classifierIdentifier: .version1)
            request.windowDuration = CMTime(seconds: 1, preferredTimescale: 1000)
            request.overlapFactor = 0.5
            let observer = Collector(onFirstWindow: onFirstWindow)
            try analyzer.add(request, withObserver: observer)
            var position: Int64 = 0
            while try autoreleasepool(invoking: {
                let data = try input.read(upToCount: 32_768) ?? Data()
                let count = data.count / 2
                if count == 0 { return false }
                let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(count))!
                buffer.frameLength = AVAudioFrameCount(count)
                for index in 0..<count {
                    let value = UInt16(data[index * 2]) | UInt16(data[index * 2 + 1]) << 8
                    buffer.floatChannelData![0][index] = Float(Int16(bitPattern: value)) / 32768
                }
                analyzer.analyze(buffer, atAudioFramePosition: position)
                position += Int64(count)
                return true
            }) {}
            // stream 完成時不會補尾窗；只補分析用靜音，原音樣本數仍由 position 記錄。
            if position >= 16_000, position % 8_000 != 0 {
                let count = Int(8_000 - position % 8_000)
                let tail = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(count))!
                tail.frameLength = AVAudioFrameCount(count)
                for index in 0..<count { tail.floatChannelData![0][index] = 0 }
                analyzer.analyze(tail, atAudioFramePosition: position)
            }
            analyzer.completeAnalysis()
            let windows = try observer.result()
            return windows.isEmpty ? nil : segments(windows: windows, sampleCount: Int(position))
        }.value
    }

    final class Collector: NSObject, SNResultsObserving {
        var windows: [Window] = []
        var error: Error?
        let completed = DispatchSemaphore(value: 0)
        let onFirstWindow: () -> Void
        init(onFirstWindow: @escaping () -> Void) { self.onFirstWindow = onFirstWindow }
        func request(_ request: SNRequest, didProduce result: SNResult) {
            let result = result as! SNClassificationResult
            if windows.isEmpty { onFirstWindow() }
            windows.append(Window(start: result.timeRange.start.seconds, end: result.timeRange.end.seconds,
                                  speech: result.classification(forIdentifier: "speech")?.confidence ?? 0))
        }
        func request(_ request: SNRequest, didFailWithError error: Error) {
            self.error = error
            completed.signal()
        }
        func result() throws -> [Window] {
            completed.wait()
            if let error { throw error }
            return windows
        }
        func requestDidComplete(_ request: SNRequest) { completed.signal() }
    }
}
