# PhoneAgent

A personal Android agent: you give it a task (in the app or by long-pressing home), it opens apps, reads the screen, taps and types until the task is done. It runs fully on the phone with a small open model (Qwen3 through llama.cpp): no API key, no cost, nothing leaves the phone. When the model gets stuck it stops and tells you what it couldn't do and where it stopped.

Logins and payments stay yours: password, OTP, PIN and card fields are hidden from the model, banking/UPI apps are off-limits, login and checkout screens are handed back to you, and Pay / Book / Send / Delete need your **Allow**. These rules are enforced in code, not only in the prompt.

## Install and auto-update (Obtainium)

The latest APK always sits in the [`apk/`](apk) folder of this repo (the previous one stays for one more version so old links keep working).
Direct download: https://raw.githubusercontent.com/dev129/PhoneAgent/main/apk/PhoneAgent-0.5.3.apk

One-time setup for one-tap updates:

1. Install **Obtainium** (open-source app updater). It is not on the Play Store: get it from
   F-Droid or from its GitHub releases page (`ImranR98/Obtainium`).
2. In Obtainium tap **Add App** and paste this URL:
   `https://raw.githubusercontent.com/dev129/PhoneAgent/main/apk/index.html`
   It will pick the "HTML" source by itself. Tap **Add**, then **Install**.
3. Each new version changes the link on that page, so Obtainium shows an update.
   One tap installs it over the old version (every build is signed with the same key).

Then follow [SETUP.md](SETUP.md) from step 3 (accessibility permission, model download, assistant).

- Install and setup: [SETUP.md](SETUP.md)
- Design and safety model: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- Status: built and unit-checked off-device; not yet tested end to end on a phone.

## Code map (`app/src/main/java/com/dev129/phoneagent/`)

- `LocalModels.kt`, `ModelDownloader.kt`, `LocalServer.kt`, `LocalEngine.kt`, `LocalClient.kt`: the on-device model (v0.4): model catalog and download from Hugging Face, starting llama.cpp's server inside the app, and converting to its OpenAI-style chat API.
- `Blockers.kt`, `Reenable.kt`: apps that refuse to work while accessibility is on (IRCTC), auto turn-off and "Turn back on" (v0.3).

| File | Job |
|---|---|
| `AgentAccessibilityService.kt` | Reads the screen tree, screenshots, taps, types, scrolls, opens apps |
| `ScreenReader.kt`, `Screen.kt` | Turns the tree into numbered elements, hides secret fields |
| `SafetyGate.kt` | Masks codes and card numbers, classifies screens, blocks typing into secrets, flags final actions |
| `AgentLoop.kt` | The tool-use loop: observe, ask the model, check with the gate, act |
| `GiveUp.kt` | When to stop because the model is stuck, and the "couldn't finish" report |
| `Tools.kt` | System prompt and tool definitions |
| `LlmClient.kt` | Model interface (one message format inside the app) |
| `UserGate.kt`, `Notifier.kt`, `ControlReceiver.kt` | Hand-off, Allow/Deny and Stop through notifications |
| `MainActivity.kt` | Chat screen and settings screen |
| `Ui.kt` | Small Material 3 style kit in code: colors for light/dark, buttons, cards, max-width column |
| `ModelSetup.kt` | Model download state shared by the setup card and settings |
| `AssistActivity.kt` | Long-press home assistant box (type or voice) |
| `DownloadService.kt` | Runs the model download in the background with a progress notification |
| `CrashLog.kt` | Logs crashes and screen freezes; Settings > About > Share crash log |
| `Settings.kt` | Preferences (and removes keys saved by versions before 0.5.0) |

No third-party libraries: only the Android framework, `HttpURLConnection` and `org.json`.
