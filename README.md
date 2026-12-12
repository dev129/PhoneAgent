# PhoneAgent

A personal Android agent: you give it a task (in the app or by long-pressing home), it opens apps, reads the screen, taps and types until the task is done. It runs on Claude or Google Gemini (free tier works) through your own API key.

Logins and payments stay yours: password, OTP, PIN and card fields are hidden from the model, banking/UPI apps are off-limits, login and checkout screens are handed back to you, and Pay / Book / Send / Delete need your **Allow**. These rules are enforced in code, not only in the prompt.

## Install and auto-update (Obtainium)

Every version is published under [Releases](../../releases) as an APK.

1. Install **Obtainium** (open-source app updater) from its GitHub releases page or F-Droid.
2. In Obtainium: **Add App**, paste this repo's URL (`https://github.com/dev129/PhoneAgent`), tap **Add**, then **Install**.
3. When a new release comes out, Obtainium shows the update; one tap installs it over the old version (all releases are signed with the same key).

Then follow [SETUP.md](SETUP.md) from step 3 (accessibility permission, API key, assistant).

- Install and setup: [SETUP.md](SETUP.md)
- Design and safety model: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- Latest APK: see [Releases](../../releases) (not yet tested end to end on a phone)

## Code map (`app/src/main/java/com/dev129/phoneagent/`)

| File | Job |
|---|---|
| `AgentAccessibilityService.kt` | Reads the screen tree, screenshots, taps, types, scrolls, opens apps |
| `ScreenReader.kt`, `Screen.kt` | Turns the tree into numbered elements, hides secret fields |
| `SafetyGate.kt` | Masks codes and card numbers, classifies screens, blocks typing into secrets, flags final actions |
| `AgentLoop.kt` | The Claude tool-use loop: observe, ask the model, check with the gate, act |
| `Tools.kt` | System prompt and tool definitions |
| `LlmClient.kt` | Provider interface |
| `ClaudeClient.kt` | Claude Messages API over HTTPS with retries |
| `GeminiClient.kt` | Gemini generateContent, converted to and from the same format |
| `UserGate.kt`, `Notifier.kt`, `ControlReceiver.kt` | Hand-off, Allow/Deny and Stop through notifications |
| `MainActivity.kt` | Chat screen and settings |
| `AssistActivity.kt` | Long-press home assistant box (type or voice) |
| `SecureStore.kt`, `Settings.kt` | API key in Android Keystore, preferences |

No third-party libraries: only the Android framework, `HttpURLConnection` and `org.json`.
