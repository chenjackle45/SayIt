import AVFoundation
import SwiftUI
import VisionKit

@MainActor private final class VisionScanner: NSObject, SyncScanner, DataScannerViewControllerDelegate {
    let controller = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])],
                                               qualityLevel: .accurate, recognizesMultipleItems: false)
    var unavailable: (() -> Void)?
    private var receive: ((String) -> Void)?

    func start(_ receive: @escaping (String) -> Void) {
        self.receive = receive
        controller.delegate = self
        do { try controller.startScanning() }
        catch { unavailable?() }
    }

    func stop() {
        receive = nil
        controller.delegate = nil
        controller.stopScanning()
    }

    func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
        read(addedItems)
    }

    func dataScanner(_ dataScanner: DataScannerViewController, didUpdate updatedItems: [RecognizedItem], allItems: [RecognizedItem]) {
        read(updatedItems)
    }

    private func read(_ items: [RecognizedItem]) {
        for case .barcode(let code) in items {
            if let payload = code.payloadStringValue { receive?(payload) }
        }
    }

    func dataScanner(_ dataScanner: DataScannerViewController, becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable) {
        unavailable?()
    }
}

private struct CameraPreview: UIViewControllerRepresentable {
    let controller: DataScannerViewController
    func makeUIViewController(context: Context) -> DataScannerViewController { controller }
    func updateUIViewController(_ controller: DataScannerViewController, context: Context) {}
}

@MainActor private final class ScanSession: ObservableObject {
    @Published var display = SyncPresentation()
    @Published var scanner: VisionScanner?
    private(set) var receiver: SyncReceiver?

    func authorize() async {
        guard DataScannerViewController.isSupported else {
            display.result = .failure("這台裝置無法掃碼，請手動設定金鑰")
            return
        }
        guard await AVCaptureDevice.requestAccess(for: .video),
              DataScannerViewController.isAvailable else {
            display.result = .failure("無法使用相機。請到設定允許相機，或改用手動設定。")
            return
        }
        guard !Task.isCancelled else { return }
        let camera = VisionScanner()
        camera.unavailable = { [weak self] in
            self?.display.result = .failure("相機目前無法使用，請稍後再試或手動設定。")
            self?.stop()
        }
        scanner = camera
    }

    func start(_ camera: VisionScanner, model: AppModel) {
        do {
            receiver = try SyncReceiver(scanner: camera, store: model.store, prompts: SyncPrompts.load(from: .main)) { [weak self] event in
                self?.display.update(event)
                if case .saved = event { model.refresh() }
            }
        } catch { display.result = .failure("無法載入整理設定，請更新 SayIt。") }
    }

    func stop() {
        receiver?.cancel()
        receiver = nil
        scanner = nil
    }
}

struct SyncView: View {
    @ObservedObject var model: AppModel
    var onboarding = false
    @Environment(\.dismiss) private var dismiss
    @StateObject private var session = ScanSession()
    @State private var scanning = false
    private var display: SyncPresentation { session.display }

    var body: some View {
        AppPage(title: "從電腦同步", back: scanning && display.result == nil ? "取消" : "返回", onBack: session.stop) {
            switch display.result {
            case .success(let receipt, let channel):
                AppPanel {
                    AppRow(title: "同步成功", subtitle: "透過\(channel.rawValue)取得 · 已切換到掃碼（電腦）", icon: "checkmark.circle")
                    ForEach(receipt.notices, id: \.self) { AppRow(title: $0, icon: "exclamationmark.circle", warning: true) }
                }
                Text("之後在電腦修改設定，請重新掃碼。也可以在設定切回 iCloud（Mac）。")
                AppPrimaryButton(title: "完成") { dismiss() }
            case .failure(let message):
                AppPanel { AppRow(title: "同步失敗", subtitle: message, icon: "exclamationmark.circle", warning: true) }
                AppPrimaryButton(title: "再試一次") { session.display = SyncPresentation() }
                if DataScannerViewController.isSupported { Button("前往設定", action: model.openSettings) }
                if onboarding { Button("返回手動設定") { dismiss() } }
                else { NavigationLink("手動設定金鑰") { TranscriptionSettingsView(model: model, back: "從電腦同步") } }
            case nil:
                if scanning {
                    scanningView.task { await session.authorize() }.onDisappear { session.stop() }
                } else {
                    AppPanel {
                        AppRow(title: "在電腦開啟 SayIt", subtitle: "選「同步到手機」→「顯示同步碼」。", icon: "laptopcomputer")
                        AppRow(title: "用手機對準同步碼", subtitle: "允許相機與區域網路。同一個 Wi-Fi 掃一張就能取得設定。", icon: "qrcode.viewfinder")
                    }
                    Text("只掃自己的電腦。金鑰、設定與詞庫會存到這支 iPhone，並切換到掃碼來源。新 Groq 金鑰會送到 Groq 驗證。")
                    Label("不要截圖或分享。倒數結束後，拍下的碼與資料仍能解密。", systemImage: "eye.slash")
                        .foregroundStyle(AppStyle.warning)
                    AppPrimaryButton(title: "開始掃碼") { scanning = true }
                }
            }
        }
    }

    private var scanningView: some View {
        VStack(spacing: 14) {
            if let camera = session.scanner {
                CameraPreview(controller: camera.controller).frame(height: 280).clipShape(RoundedRectangle(cornerRadius: 20))
                    .onAppear { session.start(camera, model: model) }
            } else { ProgressView() }
            if display.total > 0 && !display.verifying {
                ProgressView("已收到 \(display.received)／\(display.total) 張", value: Double(display.received), total: Double(display.total))
            }
            Text(display.hint).font(.headline)
            if let warning = display.warning { Text(warning).foregroundStyle(AppStyle.warning) }
            if display.canRetryLan {
                Button("前往設定", action: model.openSettings)
                Button("重試 Wi-Fi 連線") { session.receiver?.retryLan() }
            }
        }.frame(maxWidth: .infinity)
    }
}
