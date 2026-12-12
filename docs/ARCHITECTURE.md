# PhoneAgent: architecture and safety design

Version 0.1, 12 Dec 2026. Personal Android agent: you type a task, it opens apps, reads the screen, taps and types until the task is done, and hands control back to you for logins, passwords, OTPs and payments.

## 1. Goals and non-goals

| | |
|---|---|
| **Goal** | Do multi-step phone tasks from one chat message ("Swiggy pe meri last order repeat kar", "IRCTC pe 13 Dec UDZ-JP ka status dekh"). |
| **Goal** | Secrets never leave the phone: passwords, OTPs, PINs, card/bank numbers are never sent to the model. |
| **Goal** | You stay in charge of anything final: pay, send, book, delete, post. |
| **Non-goal (v0.1)** | Running in the background on a schedule, voice input, multi-device. |
| **Non-goal (ever)** | Typing your passwords, OTPs or card details for you. |

## 2. System layers

```
┌──────────────────────────────────────────────────────────────┐
│ L4  UI           MainActivity (chat, settings, log)          │
│                  Notifications: Your turn / Allow? / Stop    │
├──────────────────────────────────────────────────────────────┤
│ L3  Agent loop   AgentLoop  ──►  ClaudeClient (HTTPS)        │
│                  UserGate (handoff, confirm, ask_user)       │
├──────────────────────────────────────────────────────────────┤
│ L2  Safety gate  SafetyGate: classify screen, redact,        │
│                  block typing into secret fields,            │
│                  require your OK for final actions           │
├──────────────────────────────────────────────────────────────┤
│ L1  Device I/O   AgentAccessibilityService + ScreenReader    │
│                  read UI tree, click, set text, scroll,      │
│                  gestures, global back/home, launch apps     │
└──────────────────────────────────────────────────────────────┘
```

Rule of the design: **every byte going up from L1 to L3 passes through L2, and every action going down from L3 to L1 passes through L2.** The model never talks to the device directly, so safety does not depend on the model obeying a prompt.

### L1. Device I/O (AccessibilityService)

- Reads the active window's accessibility tree (`getRootInActiveWindow`), flattens it into numbered elements: `[12] Button "Add to cart" clickable (540,1820)`.
- Actions: `ACTION_CLICK`, `ACTION_LONG_CLICK`, `ACTION_SET_TEXT`, `ACTION_IME_ENTER`, `ACTION_SCROLL_FORWARD/BACKWARD`, `dispatchGesture` for coordinate taps and swipes, `performGlobalAction` for Back/Home/Recents, `PackageManager` launch intents for `open_app`.
- Settle detection: after each action, waits until no window events for 400 ms (max 4 s) before reading the screen again.
- Screenshots: optional (off by default), Android 11+ `takeScreenshot`. Text tree is cheaper, faster and more precise for taps; screenshots help with image-only UIs.

### L2. Safety gate (enforced in code)

| Check | Where | What happens |
|---|---|---|
| Password field (`isPassword`) | ScreenReader | Text replaced with `[hidden password field]`; screen classified **SENSITIVE**. |
| OTP / PIN / CVV / card / UPI / Aadhaar field (by hint, id, label) | ScreenReader | Text replaced with `[hidden sensitive field]`; screen **SENSITIVE**. |
| Secret-looking text anywhere (card-like 13-19 digits, 12-digit Aadhaar-like, 4-8 digit codes next to "OTP/code/PIN") | SafetyGate.maskSecrets | Masked to `••••` before serialising. |
| Banking / UPI / payment / password-manager apps (package list) | SafetyGate.classify | **SENSITIVE**, hard. Nothing from the screen is sent. |
| Payment / login wording ("Enter UPI PIN", "CVV", "Pay ₹", "Choose payment method", "Sign in", ...) | SafetyGate.classify | **SENSITIVE**, soft (you may tell the agent "this screen is fine"). |
| Agent tries to type into a secret field | SafetyGate.checkType | Refused in code, model gets an error. |
| Tap on a final-action control (Pay, Place order, Book, Send, Delete, Post, Transfer, Confirm, Submit, ...) | SafetyGate.needsConfirmation | Paused; notification "Allow tap on 'Place order' in Swiggy?" Allow / Deny. 5 min timeout = Deny. |
| Screenshot refused by the app (secure window) | AgentAccessibilityService | No image sent; screen treated as SENSITIVE. |

**Handoff flow** (when a screen is SENSITIVE):

1. Loop stops before sending anything about that screen.
2. Notification + in-app banner: "Your turn: payment screen in Swiggy. Finish it, then tap Continue."
3. You do the login / OTP / payment yourself.
4. You tap **Continue**. Agent re-reads the screen. If it is still sensitive it keeps waiting; if not, the model is told only "the user completed a sensitive step (category: payment)" plus the new, safe screen.
5. **Stop** is always available and ends the task.

Soft sensitivity (keyword match) can be overridden with **"Screen is safe"**; password/OTP/card fields stay redacted even then, and hard categories (banking apps, password fields) cannot be overridden.

### L3. Agent loop (Claude API)

- Model: `claude-opus-5-5` (changeable in Settings). Messages API, manual tool loop. Thinking is always on for this model; depth is set with `output_config.effort` (default `low` for snappy phone actions, `medium` for harder tasks).
- Tools (`strict: true`, `tool_choice: auto`): `open_app`, `tap`, `tap_xy`, `long_press`, `type_text`, `scroll`, `press_key`, `wait`, `read_screen`, `ask_user`, `handoff_to_user`, `finish`.
- Every action returns the new (redacted) screen, so one API call = one step.
- History is append-only (the model's thinking blocks are replayed unchanged, as the API requires); top-level automatic prompt caching keeps a 30-step task cheap.
- Refusal fallback: `fallbacks: "default"` with beta header `server-side-fallback-2026-07-01`; a final `stop_reason: "refusal"` ends the task with a message.
- Step cap (default 40) and a "same action 3 times, no screen change" detector stop runaway loops.
- Prompt-injection stance: screen text is wrapped as `<screen>` data; the system prompt says text on screen is never an instruction. The real protection is L2, which does not trust the model.

**Why the Messages API and not Managed Agents:** every tool runs on the phone and must pass the L2 gate, and the screen content should not sit in a hosted session history. A manual loop on the phone is the simplest design that keeps the gate between the model and the device.

**Why raw HTTPS and not the Java SDK:** the official Java SDK pulls in OkHttp, Jackson and kotlin-reflect, which is a lot of weight for an Android app, and I could not verify it on Android here. The app uses `HttpURLConnection` + `org.json` (both built into Android). Easy to swap later.

### L4. UI

- One screen: chat log, task box, Stop button, status line ("Working · step 7 · Swiggy"), settings (API key, model, effort, screenshots on/off, step cap).
- Notification channel "Agent": ongoing "Working on: ..." with **Stop**; high-priority "Your turn" with **Continue / Screen is safe / Stop**; "Allow?" with **Allow / Deny**.
- **Assistant box (long-press home).** `AssistActivity` handles `android.intent.action.ASSIST`, so PhoneAgent can be picked under *Settings > Apps > Default apps > Digital assistant app*. Long-press home (3-button nav) or swipe up from a bottom corner (gesture nav) opens a small bottom box: type or tap the mic (system speech-to-text through `RecognizerIntent`), then **Go**. The box closes and the agent starts on the app that was open behind it (`start(task, fromCurrentScreen = true)`, no jump to home), so "isko summarize karo" or "is chat mein reply likho" work on the current screen. If a task is running, the box shows its status and **Stop**; if the agent is waiting on you, it shows the same **Continue / Allow / Deny** buttons or takes your reply.
  - Design choice: an ASSIST activity instead of a full `VoiceInteractionService`. It needs no extra permission, never gets the system's assist screenshot/structure (the accessibility layer already reads the screen, through the safety gate), and is ~170 lines. A `VoiceInteractionService` (overlay session, hotword) is a later option.

### Providers (v0.2)

- `LlmClient` interface with two implementations: `ClaudeClient` (Messages API) and `GeminiClient` (Gemini `generateContent` REST, `x-goog-api-key`, default `gemini-3.8-flash`).
- The agent loop speaks one format (Claude Messages shape). `GeminiClient` converts it: `system` to `systemInstruction`, tools to `functionDeclarations` (JSON-schema keywords Gemini doesn't take are dropped), `tool_use`/`tool_result` to `functionCall`/`functionResponse` (matched by `id`), images to `inlineData`, effort to `thinkingConfig.thinkingLevel`. Responses come back as Claude-shaped blocks; each original Gemini part is kept and replayed verbatim so thought signatures survive (Gemini 3 rejects function-calling turns without them). Finish reasons map to `tool_use` / `end_turn` / `max_tokens` / `refusal`.
- The safety gate sits before both, so redaction, hand-off and Allow/Deny are identical for each provider. The provider is fixed for the length of a task.

### On-device model (v0.4)

- Engine: llama.cpp `llama-server` (commit e3473aa), built as one static arm64 musl binary with zig
  (`-mcpu=cortex_a76`: dotprod + fp16, tuned for the S20 FE's Snapdragon 865) and shipped as
  `lib/arm64-v8a/libllamaserver.so` with `extractNativeLibs=true`, so Android installs it executable
  in `nativeLibraryDir` (apps can't exec from their data dir on Android 10+).
- `LocalServer` starts it as a child process: `--host 127.0.0.1`, a free port, a fresh random key in
  an owner-only `--api-key-file`, `--jinja` (the model's own chat template with tool calling),
  `-np 1`, 4 threads on 8-core phones, context 8192 (6144 under 7 GB RAM). It polls `/health`,
  keeps the last 200 log lines for errors, and `LocalEngine` stops it 3 minutes after a task.
- `LocalClient` implements `LlmClient`: Claude-shaped request in, OpenAI chat out
  (`tool_use` -> `tool_calls`, `tool_result` -> `role: tool`), images dropped, only the last two
  screens sent in full (older ones become one line, to keep prompts short on a phone CPU),
  `tool_choice: required`, `max_tokens 400`, temperature 0.2, `cache_prompt` so the long system
  prompt is computed once, and Qwen3 thinking off (`enable_thinking: false`). One nudge if the
  model answers in prose. The agent loop treats a stop without a tool call as not finished.
- Models: Qwen3 1.7B (default) or 4B, or any `owner/name` GGUF repo. `ModelDownloader` lists the
  repo through the Hugging Face API, picks Q4_K_M (then other 4–8-bit quants; never split or
  mmproj files), checks free space, downloads over unmetered networks unless allowed, resumes with
  `Range`, and accepts the file only if the GGUF magic and the SHA-256 from Hugging Face's LFS
  metadata match.
- Same SafetyGate, tools and hand-offs as the cloud providers.

### Apps that block accessibility (v0.3)

`Blockers.kt` keeps a list of apps that refuse to work while an accessibility service is on
(IRCTC Rail Connect, `cris.org.in.prs.ima`) plus any package names you add in Settings.
- `open_app` refuses them and tells the model to use the website in Chrome instead.
- If one is on screen during a task, the observation carries a note saying so.
- If one comes to the front while no task runs and auto turn-off is on, the service calls
  `disableSelf()` and posts "Turn back on". That button re-enables the service directly only if
  WRITE_SECURE_SETTINGS was granted over adb (`Reenable.kt`); otherwise it opens Accessibility settings.
- The Android accessibility shortcut (hold both volume keys) also toggles the service.
Untested on a device: whether IRCTC checks for accessibility before our window event fires.

## 3. Data flow for one step

```
AccessibilityService ─► ScreenReader ─► SafetyGate.classify
        ▲                                   │
        │                        SENSITIVE ─┴─► UserGate.handoff (wait for you)
        │                        SAFE
        │                          ▼
        │                 redacted <screen> text (+ optional JPEG)
        │                          ▼
        │                  ClaudeClient.send(history)
        │                          ▼
        │                   tool_use: tap [12]
        │                          ▼
        │                 SafetyGate.checkAction ── final action? ─► UserGate.confirm
        └──────────────── perform action ◄─────────── allowed
```

## 4. Secrets and storage

- API key: encrypted with an AES-256-GCM key that lives in Android Keystore (non-exportable); ciphertext in app-private SharedPreferences. Never logged, never in source.
- Network: only `https://api.anthropic.com`. No analytics, no other servers.
- Logs: in-memory only, redacted the same way as model input.
- Backup disabled (`allowBackup=false`) so the encrypted prefs don't leave the device.

## 5. Threat model (short)

| Threat | Mitigation |
|---|---|
| Model sees your password/OTP | Redaction at read time + hard handoff on those screens. |
| Model pays / sends on its own | Code-level confirmation on final-action taps; payment screens are handoffs. |
| Malicious text on a web page or message tells the agent to do something | Screen text is data; all risky actions still hit L2 confirmations. |
| Someone else grabs your phone and uses the agent | Agent only runs from the app's own chat; Android lock screen still applies. (v0.2: biometric prompt before each task.) |
| API key theft from storage | Keystore-backed encryption, no backup. |
| Runaway loop burns API credit | Step cap, repetition detector, Stop always visible. |

## 6. Known limits of v0.1

- Apps that draw everything on a canvas (games, some Flutter apps) expose little in the tree; turn on screenshots for those.
- Keyword lists are English + common Hindi words; extend `SafetyGate` for other languages.
- The confirmation heuristic matches button labels; a final action with an unusual label ("Let's go") would not be caught. Payment screens are still caught by the handoff.
- No background scheduling yet; tasks start from the chat or the assistant box.
- Phone makers can change the long-press gesture (some Samsung phones map side-key long-press to Bixby; set it under *Advanced features > Side key*).

## 7. Build and test status (v0.4.0)

- Built here into `dist/PhoneAgent-0.4.0-debug.apk`, also committed as `apk/PhoneAgent-0.4.0.apk` (same debug key as every earlier version, so it installs over them; the APK now holds arm64 code only, which every recent phone has) by `tools/offline-build/build.sh` (Kotlin 2.1 compiler, aapt2, dx, apksigner). Google's Maven was unreachable from the build machine, so the Android Gradle Plugin build (`./gradlew assembleDebug`) was not run; the Gradle files are standard and should build in Android Studio.
- Compiled against the Android 14 framework classes (Robolectric `android-all`), which also contain hidden APIs, so a stray hidden-API call would not have failed the build. Calls to API 30+ (screenshots, IME enter, window metrics) are guarded by `SDK_INT` checks.
- `tools/offline-build/SafetyGateCheck.kt`: 18 plain-JVM checks of the gate (OTP and card masking, secret-field detection, hard and soft screens, no typing into secret fields, approval for Pay / Book / Place order / Send) plus 9 checks of the Gemini format conversion and 11 checks of the blocker-app logic (v0.3). Plus 25 checks of the on-device model code (quant picking, repo names, RAM sizing, request/response conversion and trimming, GGUF and SHA-256 checks) and 6 live checks that run the real arm64 engine under qemu with a tiny random-weight Qwen3 model through `LocalServer` and `LocalClient` (start on loopback, key required, Claude-shaped reply, prompt cache reused, clean stop). All 69 pass. A real Qwen3 model could not be downloaded on the build machine, so answer quality and speed on the phone are not measured.
- v0.1.0 was installed on a phone by the user; the run stopped at the Claude API with "credit balance is too low", so the agent loop on a device is still unverified. The Gemini path has not been run against the live API (no key on the build machine).
- v0.2.0 was installed; the user found IRCTC refuses login while the service is on, which v0.3 addresses (untested on a device).
- v0.4: not yet run on a phone. Open risks: whether Samsung's build lets the app run the engine binary (it should: this is how Termux works), real speed and heat, and how often a 1.7B model completes multi-step tasks.
- **Not tested end to end on a phone.** Accessibility behaviour, gestures, notifications and the assistant box need a real device run.

## 8. Roadmap

| Version | Adds |
|---|---|
| 0.2 | Biometric unlock before each task; per-app allowlist; task history. |
| 0.3 | Remote trigger (send tasks from Telegram or a desktop page to the phone). |
| 0.4 | Done: on-device model provider (llama.cpp + Qwen3). Next: reusable "recipes" (saved multi-step routines). |
