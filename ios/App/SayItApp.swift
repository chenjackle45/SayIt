import SwiftUI
import AVFAudio

@main
struct SayItApp: App {
    var body: some Scene {
        WindowGroup {
            #if SAYIT_EXPERIMENT
            switch KeyboardPreviewOptions.launch(arguments: ProcessInfo.processInfo.arguments) {
            case .normal: MainAppView()
            case .preview(let options): KeyboardPreviewGallery(options: options)
            case .invalid(let message):
                ContentUnavailableView("預覽參數錯誤", systemImage: "exclamationmark.triangle", description: Text(message))
            }
            #else
            MainAppView()
            #endif
        }
    }
}
