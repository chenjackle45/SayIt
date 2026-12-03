import UIKit
import WebKit

/// 網頁回傳 PCM 與量測值；金鑰與網路只在原生端處理。
@MainActor
final class WebAudioCapture: NSObject, WKUIDelegate, WKNavigationDelegate {
    var onStatus: ((String) -> Void)?
    var onStarted: ((UUID, UInt32) -> Void)?
    /// 每段收音的音量（RMS，0–1），給錄音波形用。
    var onLevel: ((Double) -> Void)?
    var onPCM: ((UUID, Data) -> Void)?
    var onEnd: ((UUID, RecordingEndReason) -> Void)?
    var onUnavailable: ((String) -> Void)?
    #if SAYIT_EXPERIMENT
    var onExperimentFailure: ((String) -> Void)?
    #endif
    private var recordingID: UUID?
    private var deadline: Timer?
    private var isReady = false
    private var totalSamples = 0
    private var peakRMS = 0.0
    private var heartbeat: Timer?
    private let webView: WKWebView
    private static let pageURL = URL(string: "https://sayit-capture.invalid/")!

    override init() {
        let configuration = WKWebViewConfiguration()
        configuration.allowsInlineMediaPlayback = true
        configuration.mediaTypesRequiringUserActionForPlayback = []
        webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 1, height: 1), configuration: configuration)
        super.init()
        configuration.userContentController.add(CaptureMessageHandler(self), name: "capture")
        webView.uiDelegate = self
        webView.navigationDelegate = self
        webView.alpha = 0.01
        webView.isUserInteractionEnabled = false
        webView.accessibilityElementsHidden = true
    }

    func attach(to view: UIView) {
        view.addSubview(webView)
        view.sendSubviewToBack(webView)
        webView.loadHTMLString(Self.page, baseURL: Self.pageURL)
    }

    func start(id: UUID) {
        guard isReady else {
            onEnd?(id, .failure("收音頁尚未就緒，請稍後再試"))
            return
        }
        recordingID = id
        onStatus?("正在啟動收音，可按停止取消")
        heartbeat = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] _ in
            self?.webView.evaluateJavaScript("captureHeartbeat()")
        }
        deadline = Timer.scheduledTimer(withTimeInterval: 30, repeats: false) { [weak self] _ in
            MainActor.assumeIsolated { self?.stop(reason: .failure("麥克風遲遲未開始收音，未送出")) }
        }
        webView.evaluateJavaScript("startCapture('\(id.uuidString)'); 0") { [weak self] _, error in
            guard self?.recordingID == id else { return }
            if let error { self?.finish(.failure(error.localizedDescription)) }
        }
    }

    func stop(reason: RecordingEndReason) {
        guard recordingID != nil else { return }
        // 取消先作廢 UUID；手動停止則等 FIFO bridge 收完 PCM 與 stopped 才交接。
        heartbeat?.invalidate()
        heartbeat = nil
        deadline?.invalidate()
        deadline = nil
        if reason != .userStop { finish(reason) }
        let argument = String(data: try! JSONEncoder().encode(reason.message), encoding: .utf8)!
        let id = recordingID
        webView.evaluateJavaScript("stopCapture(\(argument)); 0") { [weak self] _, error in
            guard let id, self?.recordingID == id else { return }
            if let error { self?.finish(.failure(error.localizedDescription)) }
        }
    }

    private func finish(_ reason: RecordingEndReason) {
        guard let id = recordingID else { return }
        recordingID = nil
        heartbeat?.invalidate()
        heartbeat = nil
        deadline?.invalidate()
        deadline = nil
        onEnd?(id, reason)
    }

    fileprivate func handle(_ message: [String: Any]) {
        if message["type"] as? String == "ready" {
            isReady = true
            return
        }
        if message["type"] as? String == "pageHidden" {
            onUnavailable?("收音頁離開")
            return
        }
        guard let rawID = message["id"] as? String,
              let id = UUID(uuidString: rawID), recordingID == id else { return }
        switch message["type"] as? String {
        case "started":
            let sampleRate = (message["sampleRate"] as! NSNumber).uint32Value
            totalSamples = 0
            peakRMS = 0
            onStarted?(id, sampleRate)
            onStatus?("收音中 RMS=0.000 最高=0.000 累計樣本=0")
        case "audio":
            deadline?.invalidate(); deadline = nil
            let rms = message["rms"] as! Double
            let count = message["count"] as! Int
            let chunk = Data(base64Encoded: message["pcm"] as! String)!
            onPCM?(id, chunk)
            guard recordingID == id else { return }
            totalSamples += count
            peakRMS = max(peakRMS, rms)
            onLevel?(rms)
            onStatus?(String(format: "收音中 RMS=%.3f 最高=%.3f 累計樣本=%d", rms, peakRMS, totalSamples))
        case "stopped":
            finish(RecordingEndReason(webReason: message["reason"] as! String))
        case "failed":
            #if SAYIT_EXPERIMENT
            onExperimentFailure?(message["reason"] as! String)
            #endif
            finish(.failure(message["reason"] as! String))
        default:
            break
        }
    }

    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        let isOwnOrigin = origin.protocol == "https" && origin.host == Self.pageURL.host && origin.port == 0
        decisionHandler(isOwnOrigin && type == .microphone ? .grant : .deny)
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        isReady = false
        finish(.failure("WebKit 收音頁程序已終止，請重新測試"))
        // 手動停止後也可能仍在上傳；頁面失效必須讓呼叫端取消該請求。
        onUnavailable?("WebKit 收音頁程序已終止，請重新測試")
        webView.loadHTMLString(Self.page, baseURL: Self.pageURL)
    }

    // 牆鐘只看啟動逾時；錄滿由原生已成功寫入的 16 kHz 樣本數判定。
    private static let page = """
    <!doctype html><html><body><script>
    // 與 Mac 共用 63-tap sinc、受輸入奈奎斯特限制的 cutoff 與輸出採樣相位。
    window.createResampler = rate => {
      const cutoff = Math.min(6000, 0.45 * rate) / rate;
      const weights = Array.from({length: 63}, (_, i) => {
        const x = i - 31;
        const sinc = x === 0 ? 2 * cutoff : Math.sin(2 * Math.PI * cutoff * x) / (Math.PI * x);
        return sinc * (0.54 - 0.46 * Math.cos(2 * Math.PI * i / 62));
      });
      const ring = new Float64Array(64);
      let received = 0, emitted = 0;
      return samples => {
        const pcm = new Int16Array(Math.floor((received + samples.length) * 16000 / rate) - emitted);
        let output = 0;
        for (const sample of samples) {
          const value = Math.trunc(Math.max(-1, Math.min(1, sample)) * 32767);
          ring[received % 64] = value;
          received++;
          while (emitted < Math.floor(received * 16000 / rate)) {
            const position = (emitted + 1) * rate / 16000 - 1;
            const end = Math.ceil(position), fraction = position - Math.floor(position);
            let filtered = value;
            if (rate !== 16000) {
              let current = 0, previous = 0;
              for (let i = 0; i < 63 && i <= end; i++) {
                current += ring[(end - i) % 64] * weights[i];
                if (i < end) previous += ring[(end - 1 - i) % 64] * weights[i];
              }
              if (rate < 16000) {
                filtered = 0;
                for (let i = 0; i < 63 && i <= end; i++) {
                  const x = i - 31 - (end - position);
                  const sinc = x === 0 ? 2 * cutoff : Math.sin(2 * Math.PI * cutoff * x) / (Math.PI * x);
                  filtered += ring[(end - i) % 64] * sinc;
                }
              } else filtered = fraction === 0 ? current : previous + (current - previous) * fraction;
            }
            pcm[output++] = Math.max(-32768, Math.min(32767, filtered));
            emitted++;
          }
        }
        return pcm;
      };
    };
    const post = message => window.webkit.messageHandlers.capture.postMessage(message);
    let lastHeartbeat = performance.now();
    window.captureHeartbeat = () => { lastHeartbeat = performance.now(); };
    window.stopCapture = () => {};
    window.startCapture = async id => {
      const send = message => post({...message, id});
      let stopping = false, stream, context, source, processor, sink;
      let watchdog, deadline;
      const audioSession = navigator.audioSession;
      const previousType = audioSession?.type;
      const cleanup = () => {
        stopping = true;
        clearInterval(watchdog);
        clearTimeout(deadline);
        if (processor) { processor.onaudioprocess = null; processor.disconnect(); }
        source?.disconnect();
        sink?.disconnect();
        stream?.getTracks().forEach(track => { track.stop(); stream.removeTrack(track); });
        context?.close();
        if (audioSession) audioSession.type = previousType;
      };
      const stop = reason => {
        if (stopping) return;
        cleanup();
        send({type: 'stopped', reason});
      };
      window.stopCapture = stop;
      captureHeartbeat();
      watchdog = setInterval(() => {
        if (performance.now() - lastHeartbeat > 1500) stop('原生心跳逾時');
      }, 250);
      deadline = setTimeout(() => stop('麥克風遲遲未開始收音，未送出'), 30000);
      try {
        if (audioSession) audioSession.type = 'play-and-record';
        stream = await navigator.mediaDevices.getUserMedia({audio: true});
        if (stopping) { stream.getTracks().forEach(track => { track.stop(); stream.removeTrack(track); }); return; }
        stream.getTracks().forEach(track => { track.onended = () => stop('麥克風被系統收回'); });
        context = new AudioContext();
        await context.resume();
        if (stopping) return;
        source = context.createMediaStreamSource(stream);
        processor = context.createScriptProcessor(1024, 1, 1);
        sink = context.createGain();
        sink.gain.value = 0;
        source.connect(processor);
        processor.connect(sink);
        sink.connect(context.destination);
        const resample = createResampler(context.sampleRate);
        processor.onaudioprocess = event => {
          clearTimeout(deadline);
          const samples = event.inputBuffer.getChannelData(0);
          const pcm = resample(samples);
          let energy = 0, binary = '';
          const bytes = new DataView(new ArrayBuffer(pcm.length * 2));
          for (let i = 0; i < samples.length; i++) energy += samples[i] * samples[i];
          for (let i = 0; i < pcm.length; i++) bytes.setInt16(i * 2, pcm[i], true);
          for (let i = 0; i < bytes.byteLength; i++) binary += String.fromCharCode(bytes.getUint8(i));
          send({type: 'audio', rms: Math.sqrt(energy / samples.length), count: pcm.length, pcm: btoa(binary)});
        };
        send({type: 'started', sampleRate: 16000});
      } catch (error) {
        if (stopping) return;
        cleanup();
        send({type: 'failed', reason: error.name + ': ' + error.message});
      }
    };
    window.addEventListener('pagehide', () => { post({type: 'pageHidden'}); stopCapture('收音頁離開'); });
    post({type: 'ready'});
    </script></body></html>
    """
}

private final class CaptureMessageHandler: NSObject, WKScriptMessageHandler {
    weak var target: WebAudioCapture?
    init(_ target: WebAudioCapture) { self.target = target }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        target?.handle(message.body as! [String: Any])
    }
}
