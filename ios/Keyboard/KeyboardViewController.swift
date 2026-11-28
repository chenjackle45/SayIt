import UIKit

final class KeyboardViewController: UIInputViewController {
    private let globeButton = UIButton(type: .system)

    override func viewDidLoad() {
        super.viewDidLoad()

        let characters = UIStackView(arrangedSubviews: [
            makeButton("測試") { [weak self] in self?.textDocumentProxy.insertText("測試") },
            makeButton("SayIt") { [weak self] in self?.textDocumentProxy.insertText("SayIt") },
        ])
        globeButton.setImage(UIImage(systemName: "globe"), for: .normal)
        globeButton.accessibilityLabel = "下一個鍵盤"
        globeButton.addTarget(self, action: #selector(handleInputModeList(from:with:)), for: .allTouchEvents)

        let controls = UIStackView(arrangedSubviews: [
            globeButton,
            makeButton("空白") { [weak self] in self?.textDocumentProxy.insertText(" ") },
            makeButton("刪除") { [weak self] in self?.textDocumentProxy.deleteBackward() },
            makeButton("換行") { [weak self] in self?.textDocumentProxy.insertText("\n") },
        ])
        for row in [characters, controls] {
            row.distribution = .fillEqually
            row.spacing = 8
        }
        let keyboard = UIStackView(arrangedSubviews: [characters, controls])
        keyboard.axis = .vertical
        keyboard.distribution = .fillEqually
        keyboard.spacing = 8
        keyboard.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(keyboard)
        NSLayoutConstraint.activate([
            keyboard.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 8),
            keyboard.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -8),
            keyboard.topAnchor.constraint(equalTo: view.topAnchor, constant: 8),
            keyboard.bottomAnchor.constraint(equalTo: view.bottomAnchor, constant: -8),
        ])
    }

    override func viewWillLayoutSubviews() {
        super.viewWillLayoutSubviews()
        globeButton.isHidden = !needsInputModeSwitchKey
    }

    private func makeButton(_ title: String, action: @escaping () -> Void) -> UIButton {
        let button = UIButton(type: .system)
        button.setTitle(title, for: .normal)
        button.addAction(UIAction { _ in action() }, for: .touchUpInside)
        return button
    }
}
