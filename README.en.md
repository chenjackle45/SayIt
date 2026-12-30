<p align="center">
  <img src="https://jackle.pro/media/sayit/app-icon.webp" width="96" alt="SayIt icon">
</p>

<h1 align="center">SayIt (言) · Type by talking</h1>

<p align="center">
  Hold a shortcut and talk. Let go, and clean, finished text lands in whatever app you're using.<br>
  Slips and filler words are removed for you. Mac · Windows · iPhone — free and open source.
</p>

<p align="center">
  <a href="https://jackle.pro/en/tools/sayIt"><b>Website</b></a> ·
  <a href="#download">Download</a> ·
  <a href="https://apps.apple.com/app/id6840703161">App Store</a> ·
  <a href="CHANGELOG.md">Changelog</a> ·
  <a href="README.md">繁體中文</a>
</p>

<p align="center">
  <a href="https://jackle.pro/en/tools/sayIt">
    <img src="https://jackle.pro/media/sayit/video/mac-demo-poster.webp" width="720" alt="SayIt on Mac: hold the shortcut, talk, let go and the cleaned-up text is pasted (click for the demo video on the website)">
  </a>
</p>

## How it works

1. **Hold**: anywhere you can type, hold the shortcut (`Fn` on Mac, right `Alt` on Windows; both can be changed).
2. **Talk**: say it the way you'd normally talk.
3. **Let go**: the cleaned-up text is pasted right at your cursor — chat apps, Slack, email, documents.

On iPhone, switch to the SayIt keyboard, tap the mic and talk. Tap again and the text is typed into the field.

| What you say | What gets pasted |
|---|---|
| uh so the meeting tomorrow moves to two, no, three pm | The meeting tomorrow moves to 3 pm. |

## Features

- **Slips and filler words removed**: "uh", "like" are gone; when you correct yourself, only the final version stays.
- **Names get more accurate over time**: fix a misheard word once and SayIt remembers it — you decide whether to apply it.
- **Select text, say one line to rewrite it**: select a passage and say "make it more polite" or "translate to English"; the original is replaced.
- **You decide how much cleanup**: fix typos only, turn it into a list, follow your own instructions, or transcribe without cleanup.
- **Uses the text on your screen (Mac, experimental, off by default)**: cleanup can look at the window you're reading to spell names and terms correctly.
- **Everything you've said is searchable**: history stays on your computer; press `⌘K` (`Ctrl+K` on Windows) to search and copy again.
- **Pick your AI service**: speech-to-text uses Groq; cleanup can use Groq, OpenAI, Anthropic or Google Gemini.
- **Mac and iPhone stay in sync**: on the same Apple Account, your dictionary, cleanup style, instructions and service keys carry over to iPhone.

<p align="center">
  <img src="https://jackle.pro/media/sayit/mac-main.webp" width="640" alt="SayIt main window on Mac">
</p>

## Download

| Platform | Download |
|---|---|
| Mac (Apple silicon) | [SayIt-mac-arm64.dmg](https://github.com/chenjackle45/SayIt/releases/latest/download/SayIt-mac-arm64.dmg) |
| Mac (Intel) | [SayIt-mac-x64.dmg](https://github.com/chenjackle45/SayIt/releases/latest/download/SayIt-mac-x64.dmg) |
| Windows (64-bit) | [SayIt-windows-x64.exe](https://github.com/chenjackle45/SayIt/releases/latest/download/SayIt-windows-x64.exe) |
| iPhone (voice keyboard) | [App Store](https://apps.apple.com/app/id6840703161) |

### First run

1. Open SayIt after installing. It walks you through permissions, connecting Groq and saying your first sentence.
2. Create a free Groq account, paste its key into SayIt and press "Test". Need help? See the [3-minute illustrated guide](https://jackle.pro/tools/sayIt-groq) (Traditional Chinese).
3. In any text field, hold the shortcut and talk.

<p align="center">
  <img src="https://jackle.pro/media/sayit/kb-voice-done-light.webp" width="320" alt="SayIt iPhone keyboard after dictation">
</p>

## Privacy and cost

Recordings go straight from your device to **your own Groq account** to be turned into text. SayIt has no server and no sign-up, so we can't see what you say.

```
Your device ──audio──▶ your Groq account (speech to text)
            ──text───▶ the AI service you choose (cleanup, can be turned off)
            SayIt server: doesn't exist
```

- No ads, no usage tracking, no selling data.
- On Mac, recordings are deleted automatically after 3 days by default (adjustable). iPhone doesn't keep recordings.
- SayIt is free. You pay the services you choose directly; Groq's free plan allows 100 requests per model per day and, for audio, 30 minutes per hour and 2 hours per day (checked 2026-12-31; Groq's current terms apply). Heavier use means upgrading to a paid plan in the Groq console.
- Full details in the [privacy policy](PRIVACY.md).

## FAQ

<details>
<summary>Does it cost anything?</summary>

SayIt itself is free. You only pay the speech-recognition and AI cleanup services you choose. Groq's free plan allows 100 requests per model per day and, for audio, 30 minutes per hour and 2 hours per day (checked 2026-12-31; Groq's current terms apply). When it runs out, SayIt tells you when you can try again. For a higher limit, upgrade in the Groq console and pay Groq's prices.
</details>

<details>
<summary>Why do I need a Groq account?</summary>

Turning speech into text runs on your own Groq account, so recordings go straight from your device to Groq without passing through any SayIt server. For cleanup you can use Groq, switch to OpenAI, Anthropic or Google, or turn cleanup off.
</details>

<details>
<summary>Which languages can I speak?</summary>

It can detect the language automatically, or you can choose one — Cantonese included. The interface is available in Traditional Chinese, Simplified Chinese, English, Japanese and Korean.
</details>

<details>
<summary>Does Windows sync with iPhone too?</summary>

No. Sync runs through your Apple Account, only between a Mac and an iPhone on the same account. Windows settings stay on that computer.
</details>

<details>
<summary>What permissions does the Mac app need?</summary>

Microphone (to hear you) and Accessibility (to paste text at your cursor and read the text you've selected). It walks you through both the first time you open it.
</details>

<details>
<summary>Windows Defender says it's a virus?</summary>

It's a false positive. The Windows build isn't code-signed yet, and the system features used for the global shortcut and simulated paste overlap with ones malware also uses, so Defender occasionally flags it. All source code is public — inspect it or build it yourself. You can [report the false positive to Microsoft](https://www.microsoft.com/wdsi/filesubmission); discussion in [#6](https://github.com/chenjackle45/SayIt/issues/6).
</details>

Questions or ideas? Open an [issue](https://github.com/chenjackle45/SayIt/issues).

## Development

The desktop app is Tauri v2 (Rust) + Vue 3 + TypeScript. The iPhone app is a Swift keyboard extension in [`ios/`](ios/README.md).

- **Frontend**: Vue 3 + TypeScript + shadcn-vue + Tailwind CSS
- **Backend**: Rust (Tauri v2)
- **AI**: Groq Whisper (speech to text) + Groq / OpenAI / Anthropic / Gemini (cleanup)
- **Storage**: SQLite (history) + tauri-plugin-store (settings); API keys live in the system keychain

### Requirements

- Node.js 24 (see `.nvmrc`)
- pnpm 10.28.2 (`corepack enable`)
- Rust stable
- Xcode Command Line Tools (macOS)

### Commands

```bash
pnpm install          # install dependencies
pnpm tauri dev        # run in development
pnpm tauri build      # build
pnpm test             # tests
npx vue-tsc --noEmit  # type check
```

Development process, community PRs and release rules: [`docs/development-process.md`](docs/development-process.md) (Traditional Chinese).

## License

[MIT](LICENSE)
