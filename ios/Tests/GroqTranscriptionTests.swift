import XCTest

final class GroqTranscriptionTests: XCTestCase {
    func testReuploadRemovesOnlySameRecordingTemporaryFiles() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let pcm = directory.appendingPathComponent("A.pcm")
        try Data([0, 0]).write(to: pcm)
        let other = directory.appendingPathComponent("B.old.multipart")
        try Data([7]).write(to: other)
        let old = try GroqTranscription.makeUpload(pcmURL: pcm, key: "fixture", boundary: "old").file
        let new = try GroqTranscription.makeUpload(pcmURL: pcm, key: "fixture", boundary: "new").file
        XCTAssertFalse(FileManager.default.fileExists(atPath: old.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: new.path))
        XCTAssertEqual(try Data(contentsOf: other), Data([7]))
    }

    func testWAVKnownSamplesAndAll44HeaderBytes() {
        // JS 的 [-1, -0.5, 0, 0.5, 1] → Int16 LE，負值亦乘 32767。
        let pcm = Data([0x01, 0x80, 0x01, 0xc0, 0, 0, 0xff, 0x3f, 0xff, 0x7f])
        let wav = GroqTranscription.makeWAV(pcm: pcm, sampleRate: 48000)
        XCTAssertEqual(Array(wav.prefix(44)), [
            0x52, 0x49, 0x46, 0x46, 46, 0, 0, 0,
            0x57, 0x41, 0x56, 0x45, 0x66, 0x6d, 0x74, 0x20,
            16, 0, 0, 0, 1, 0, 1, 0,
            0x80, 0xbb, 0, 0, 0, 0x77, 1, 0,
            2, 0, 16, 0, 0x64, 0x61, 0x74, 0x61, 10, 0, 0, 0,
        ])
        XCTAssertEqual(wav.count, 44 + pcm.count)
        XCTAssertEqual(wav.dropFirst(44), pcm)
    }

    func testWAVUsesActualSampleRateAndEmptyPayloadSize() {
        let wav = GroqTranscription.makeWAV(pcm: Data(), sampleRate: 44100)
        XCTAssertEqual(wav.count, 44)
        XCTAssertEqual(Array(wav[4..<8]), [36, 0, 0, 0])
        XCTAssertEqual(Array(wav[24..<32]), [0x44, 0xac, 0, 0, 0x88, 0x58, 1, 0])
        XCTAssertEqual(Array(wav[40..<44]), [0, 0, 0, 0])
    }

    func testMultipartContainsExactCRLFFieldsFileAndClosingBoundary() {
        let wav = GroqTranscription.makeWAV(pcm: Data([0, 0x80, 0xff, 0x7f]), sampleRate: 16000)
        var expected = Data((
            "--fixture\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nwhisper-large-v3\r\n" +
            "--fixture\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n" +
            "--fixture\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\nContent-Type: audio/wav\r\n\r\n"
        ).utf8)
        expected.append(wav)
        expected.append(contentsOf: "\r\n--fixture--\r\n".utf8)
        XCTAssertEqual(GroqTranscription.makeMultipart(wav: wav, boundary: "fixture"), expected)
    }

    func testRequestEndpointAuthorizationBoundaryBodyAndTimeout() {
        let request = GroqTranscription.makeRequest(key: "fixture-key", boundary: "test-boundary")
        XCTAssertEqual(request.url?.absoluteString, "https://api.groq.com/openai/v1/audio/transcriptions")
        XCTAssertEqual(request.httpMethod, "POST")
        XCTAssertEqual(request.timeoutInterval, 120)
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer fixture-key")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Content-Type"), "multipart/form-data; boundary=test-boundary")
        XCTAssertNil(request.httpBody)
        XCTAssertEqual(GroqTranscription.networkConfiguration().timeoutIntervalForRequest, 120)
        XCTAssertEqual(GroqTranscription.networkConfiguration().timeoutIntervalForResource, 120)
        let other = GroqTranscription.makeRequest(key: "fixture-key")
        XCTAssertTrue(other.value(forHTTPHeaderField: "Content-Type")!.hasPrefix("multipart/form-data; boundary="))
    }

    func testResponseKeepsRawTextWithoutAutomaticInsertionOrCleanup() throws {
        XCTAssertEqual(try GroqTranscription.readResponse(data: Data("{\"text\":\" 原始文字。 \",\"ignored\":1}".utf8), status: 200), " 原始文字。 ")
    }

    func testHTTPAndInvalidResponseMessages() {
        let cases: [(Int, String, String)] = [
            (401, "{}", "金鑰無效（401），請在主 App 重新設定"),
            (429, "{}", "Groq 額度用完，請稍後再試"),
            (500, "{}", "Groq 服務暫時異常（500），請稍後再試"),
            (599, "{}", "Groq 服務暫時異常（599），請稍後再試"),
            (400, "{}", "Groq 請求失敗（HTTP 400）"),
            (200, "{}", "Groq 回應格式錯誤，未取得文字"),
            (200, "invalid", "Groq 回應格式錯誤，未取得文字"),
            (200, "{\"text\":\"  \\n\"}", "未辨識到文字，請重新錄音"),
        ]
        for (status, json, expected) in cases {
            XCTAssertThrowsError(try GroqTranscription.readResponse(data: Data(json.utf8), status: status)) {
                XCTAssertEqual($0.localizedDescription, expected)
            }
        }
    }

    func testQuotaMessageTellsWhenToRetryAndToleratesBadHeader() {
        for (header, expected) in [("864", "Groq 額度用完，約 15 分鐘後可再試"), ("45", "Groq 額度用完，約 45 秒後可再試"),
                                   ("0", "Groq 額度用完，約 1 秒後可再試"), ("3541", "Groq 額度用完，約 1 小時後可再試"),
                                   ("3900", "Groq 額度用完，約 1 小時 5 分鐘後可再試")] {
            XCTAssertEqual(RecordingSession.Failure.rateLimited(retryAfter: header).message, expected)
        }
        for header in [nil, "", "soon", "-5", "Wed, 21 Oct 2026 07:28:00 GMT"] {
            XCTAssertEqual(RecordingSession.Failure.rateLimited(retryAfter: header).message, "Groq 額度用完，請稍後再試")
        }
    }

    func testOfflineTimeoutAndConnectionFailureMessages() {
        XCTAssertEqual(GroqTranscription.networkMessage(URLError(.notConnectedToInternet)), "目前離線，請連上網路後重送")
        XCTAssertEqual(GroqTranscription.networkMessage(URLError(.timedOut)), "Groq 轉文字逾時（120 秒），可重送同一段錄音")
        XCTAssertEqual(GroqTranscription.networkMessage(URLError(.networkConnectionLost)), "網路連線失敗，請檢查連線後重送")
    }
}
