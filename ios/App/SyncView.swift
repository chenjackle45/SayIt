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
            if display.legacyLan { Text("此電腦版本未使用確認碼").foregroundStyle(AppStyle.warning) }
            switch display.result {
            case .success(let receipt, let channel):
                AppPanel {
                    AppRow(title: SyncFrame.success, subtitle: "透過\(channel.rawValue)取得 · 已切換到掃碼（電腦）", icon: "checkmark.circle")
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
                    VStack(alignment: .leading, spacing: 6) {
                        Text("電腦選「同步到手機」，兩台連同一 Wi-Fi。\n手機請允許相機與區域網路。")
                        Text("只掃自己的電腦。金鑰、設定與詞庫會存到這支 iPhone，並切換到掃碼來源。新 Groq 金鑰會送到 Groq 驗證。")
                        Label("不要截圖或分享。多張碼被拍到就等於金鑰外流。", systemImage: "eye.slash")
                            .foregroundStyle(AppStyle.warning)
                        SyncTutorial()
                    }
                    .font(.footnote)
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
            if !display.requiresPin && display.total > 0 && !display.verifying {
                ProgressView("已收到 \(display.received)／\(display.total) 張", value: Double(display.received), total: Double(display.total))
            }
            Text(display.hint).font(.headline)
            if display.enteringPin {
                SyncPinInput { session.receiver?.retryLan(pin: $0) }.id(display.round)
            }
            if let warning = display.warning { Text(warning).foregroundStyle(AppStyle.warning) }
            if display.canRetryLan {
                Button("前往設定", action: model.openSettings)
                Button("重試 Wi-Fi 連線") { session.receiver?.retryLan() }
            }
        }.frame(maxWidth: .infinity)
    }
}

private struct SyncPinInput: View {
    @State private var pin = ""
    @FocusState private var focused: Bool
    let submit: (String) -> Void

    var body: some View {
        SecureField("4 位數確認碼", text: $pin)
            .keyboardType(.numberPad)
            .font(.title.monospacedDigit())
            .multilineTextAlignment(.center)
            .focused($focused)
            .onAppear { focused = true }
            .onChange(of: pin) { _, value in
                pin = String(value.filter { $0.isASCII && $0.isNumber }.prefix(4))
            }
        AppPrimaryButton(title: "確認") { submit(pin) }.disabled(pin.count != 4)
    }
}

private struct SyncTutorial: View {
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var start = Date()

    var body: some View {
        Group {
            if reduced {
                SyncFrame(t: 0.735).scene(reduced: true)
            } else {
                TimelineView(.animation) { clock in
                    let elapsed = max(0, clock.date.timeIntervalSince(start))
                    SyncFrame(t: elapsed.truncatingRemainder(dividingBy: 8.64) / 8).scene(reduced: false)
                }
                .onAppear { start = Date() }
            }
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("教學示意。" + SyncFrame.steps)
    }
}

private struct SyncFrame {
    static let success = "同步成功"
    static let captions = [
        "在電腦選「同步到手機」\n按「顯示同步碼」",
        "點「開始掃碼」\n相機權限請按「允許」",
        "對準電腦上的同步碼\n依提示輸入 4 位數確認碼",
        "看到「\(success)」\n就能移開手機",
    ]
    static let steps = captions.joined(separator: "\n")
    let t: CGFloat
    var step: Int {
        if t < 0.22 || t >= 1.06 { return 0 }
        if t < 0.50 { return 1 }
        if t < 0.82 { return 2 }
        return 3
    }

    func ease(_ start: CGFloat, _ end: CGFloat) -> CGFloat {
        let x = min(1, max(0, (t - start) / (end - start)))
        return x * x * (3 - 2 * x)
    }

    func scene(reduced: Bool) -> some View {
        VStack(spacing: 0) {
            Canvas(renderer: draw)
                .aspectRatio(250.0 / 154, contentMode: .fit)
            Text(reduced ? Self.steps : Self.captions[step])
                .font(.subheadline.weight(.medium))
                .foregroundStyle(AppStyle.ink)
                .multilineTextAlignment(reduced ? .leading : .center)
                .lineLimit(2...)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: 400)
    }

    private static let code: Path = {
        var path = Path()
        for y in 0...20 {
            for x in 0...20 {
                let dx = abs(min(x, 20 - x) - 3)
                let dy = abs(min(y, 20 - y) - 3)
                let dark: Bool
                if dx <= 4 && dy <= 4 && (x < 8 || y < 8) {
                    dark = max(dx, dy) == 3 || max(dx, dy) < 2
                } else {
                    dark = (x * 17 + y * 31 + x * y * 7) % 23 < 11
                }
                if dark {
                    path.addRect(CGRect(x: CGFloat(x) - 10.5, y: CGFloat(y) - 10.5, width: 1, height: 1))
                }
            }
        }
        return path
    }()

    private func draw(context: inout GraphicsContext, size: CGSize) {
        let target = CGPoint(x: 137, y: 71)
        let enter = ease(0.22, 0.26) - ease(1.03, 1.06)
        let offset = 1 - ease(0.50, 0.65) + ease(0.86, 0.94)
        let blue = Color(red: 0, green: 0.4, blue: 0.8)
        let coral = Color(red: 1, green: 0.50, blue: 0.34)
        let ink = AppStyle.ink
        let paper = AppStyle.secondaryBackground
        var g = context
        g.scaleBy(x: size.width / 250, y: size.width / 250)
        let stage = g

        func box(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ radius: CGFloat, _ color: Color) {
            g.fill(Path(roundedRect: CGRect(x: x, y: y, width: w, height: h), cornerRadius: radius), with: .color(color))
        }
        func label(_ text: String, _ x: CGFloat, _ y: CGFloat, _ font: CGFloat, _ color: Color) {
            g.draw(Text(text).font(.system(size: font, weight: .medium)).foregroundColor(color), at: CGPoint(x: x, y: y))
        }
        func qr(_ unit: CGFloat) {
            g.scaleBy(x: unit, y: unit)
            box(-12.5, -12.5, 25, 25, 0, .white)
            g.fill(Self.code, with: .color(.black))
        }

        // 手機入場時，電腦從置中退到左側。
        g.translateBy(x: 15 * (1 - enter), y: 0)
        g.fill(Path(ellipseIn: CGRect(x: 12, y: 116, width: 196, height: 12)),
               with: .radialGradient(Gradient(colors: [ink.opacity(0.16), .clear]),
                                     center: CGPoint(x: 110, y: 122), startRadius: 0, endRadius: 98))
        box(29, 23, 162, 96, 7, ink)
        box(31, 25, 158, 92, 5, paper)
        box(35, 29, 150, 84, 3, AppStyle.card)
        box(35, 29, 55, 84, 3, paper)
        box(89, 29, 1, 84, 0, AppStyle.line)
        label("SayIt", 55, 42, 12, ink)
        if step == 2 && t >= 0.65 {
            label("4826", 62, 60, 14, ink)
        } else {
            box(42, 53, 31, 3, 1.5, AppStyle.line)
            box(42, 61, 23, 3, 1.5, AppStyle.line)
        }
        box(38, 71, 50, 17, 4, ink)
        label("同步到手機", 63, 79.5, 9, AppStyle.inverse)
        box(16, 112, 188, 10, 5, ink)
        box(18, 114, 184, 6, 3, paper)
        box(94, 113, 32, 3, 1.5, AppStyle.secondary)
        g.translateBy(x: target.x, y: target.y)
        var screen = g
        if t >= 0.16 {
            qr(2 + 0.4 * ease(0.16, 0.20))
            g = screen
            box(-31, -31, 62, 62, 0, AppStyle.card.opacity(ease(1.04, 1.06)))
        }
        screen.opacity = t < 0.16 ? 1 : ease(1.06, 1.08)
        screen.drawLayer { layer in
            g = layer
            let press = t < 0.16 ? 1 - 0.06 * ease(0.12, 0.15) : 1
            g.scaleBy(x: press, y: press)
            box(-40, -12, 80, 24, 5, blue)
            label("顯示同步碼", 0, 0, 12, .white)
            let travel = t < 0.16 ? 1 - ease(0.025, 0.12) : 1
            g.translateBy(x: 18 + 16 * travel, y: 4 + 18 * travel)
            var pointer = Path()
            pointer.addLines([.zero, CGPoint(x: 14, y: 9), CGPoint(x: 8, y: 10), CGPoint(x: 12, y: 17),
                              CGPoint(x: 8, y: 19), CGPoint(x: 4, y: 12), CGPoint(x: 0, y: 16)])
            pointer.closeSubpath()
            g.stroke(pointer, with: .color(.black), lineWidth: 2)
            g.fill(pointer, with: .color(.white))
        }
        g = stage
        label("教學示意", 221, 12, 10, AppStyle.secondary)

        var phone = stage
        phone.opacity = enter
        phone.drawLayer { layer in
            g = layer
            let dx = 76 * offset
            g.translateBy(x: target.x + dx + 36 * (1 - enter), y: target.y + 10 * offset)
            g.rotate(by: .degrees(6 * offset))
            box(-33, -53, 68, 116, 14, .black.opacity(0.14))
            box(-32, -56, 64, 112, 12, ink)
            box(-29, -53, 58, 106, 9, AppStyle.card)
            box(-8, -50, 16, 4, 2, ink)
            box(-10, 47, 20, 2, 1, ink)
            switch step {
            case 1:
                let permit = t >= 0.405
                if permit {
                    box(-26, -25, 52, 50, 7, paper)
                    label("相機", 0, -11, 11, ink)
                }
                let tap = permit ? ease(0.47, 0.50) : ease(0.37, 0.405)
                let pulse = 4 * tap * (1 - tap)
                let scale = 1 - 0.08 * pulse
                let button = g
                g.translateBy(x: 0, y: permit ? 11 : 0)
                g.scaleBy(x: scale, y: scale)
                if permit {
                    box(-22, -13, 44, 26, 5, blue)
                    label("允許", 0, -3, 11, .white)
                } else {
                    box(-26, -13, 52, 26, 5, ink)
                    label("開始掃碼", 0, -3, 11, AppStyle.inverse)
                }
                g = button
                let radius = 2 + 6 * tap
                g.stroke(Path(ellipseIn: CGRect(x: -radius, y: (permit ? 18 : 7) - radius,
                                                width: 2 * radius, height: 2 * radius)),
                         with: .color(coral.opacity(pulse)), lineWidth: 1.5)
            case 2:
                box(-28, -43, 56, 86, 6, .black)
                let camera = g
                g.clip(to: Path(CGRect(x: -28, y: -25, width: 56, height: 50)))
                g.translateBy(x: -dx, y: 0)
                qr(1.6)
                g = camera
                for x: CGFloat in [-23, 23] {
                    for y: CGFloat in [-23, 23] {
                        var corner = Path()
                        corner.addLines([CGPoint(x: x * 0.64, y: y), CGPoint(x: x, y: y), CGPoint(x: x, y: y * 0.64)])
                        g.stroke(corner, with: .color(coral), style: StrokeStyle(lineWidth: 2.5, lineCap: .round, lineJoin: .round))
                    }
                }
                if t < 0.65 {
                    label("對準同步碼", 0, -34, 10, .white)
                } else {
                    label("確認碼", 0, -34, 10, .white)
                    label("• • • •", 0, 34, 12, .white)
                }
            default:
                box(-19, -28, 38, 38, 19, AppStyle.goodBackground)
                label(Self.success, 0, 23, 10, AppStyle.good)
                let reveal = ease(0.82, 0.87)
                g.translateBy(x: 0, y: -9)
                g.scaleBy(x: reveal, y: reveal)
                var check = Path()
                check.addLines([CGPoint(x: -10, y: 0), CGPoint(x: -3, y: 7), CGPoint(x: 11, y: -8)])
                g.stroke(check, with: .color(AppStyle.good), style: StrokeStyle(lineWidth: 3.5, lineCap: .round, lineJoin: .round))
            }
        }
    }
}
