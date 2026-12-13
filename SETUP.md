# PhoneAgent: install and setup

Takes about 10 minutes. Needs Android 8 or newer (screenshots need Android 11+).

## 1. What you need

Nothing but the phone. Since 0.5.0 PhoneAgent runs only on a small AI model (Qwen3) that it
downloads once and runs on the phone itself. No API key, no account, no cost per task, and no
screen content ever leaves the phone. Upgrading from 0.4.0 or older deletes any Claude or Gemini
key the old version had saved.

## 2. Install the APK

1. Easiest: install it through Obtainium (see the README), which also gives one-tap updates. Or
   download `apk/PhoneAgent-0.5.6.apk` from the repo. If it downloads as `.bin`, rename it to `.apk`.
   - Already have an older version? Install over it; your accessibility switch and model stay.
2. Open it. Android asks to allow installs from that app (Files / Drive / Chrome): allow it.
3. Play Protect may say the app is from an unknown developer. Tap **More details > Install anyway**. (It is a debug build signed with a throwaway key, so this warning is expected.)

## 3. Allow the accessibility permission (Android 13+ extra step)

Android blocks accessibility for sideloaded apps until you allow it once:

1. **Settings > Accessibility > Installed apps (or Downloaded apps) > PhoneAgent**. Try to turn it on. You will see "Restricted setting".
2. Go to **Settings > Apps > PhoneAgent**, tap the **⋮** menu (top right) > **Allow restricted settings**, confirm with your PIN or fingerprint.
3. Back in **Accessibility > PhoneAgent**, turn it **On**.

Turning this switch off stops the agent completely, any time.

## 4. First run

Open PhoneAgent. A **Set up in 2 steps** card shows what's left:

1. **Download the AI model.** Tap **Download**. The app shows the exact size (about 1.1 GB for
   the default Qwen3 1.7B) and asks once more. It waits for Wi-Fi unless you turn on
   *Download on mobile data* in Settings. The bar shows progress; it resumes if the connection
   drops and checks the file against Hugging Face's own SHA-256 hash.
2. **Turn on PhoneAgent in Accessibility** (step 3 above). The card ticks it off when it's on.

When both are done the card disappears and the dot at the top turns green: *Ready · runs on this
phone*. Type a task, or tap one of the examples, and press the send button.

### The screens

- **Chat:** your task on the right, the agent's notes on the left, and one **steps** card per task
  that shows the latest step while it works. Tap it to see every step with its time.
- **Your turn card** (amber, at the top): a login or payment screen, a question from the agent, or
  an **Allow / Deny** before a final tap.
- **Result:** a green **Done** card, or an amber **Couldn't finish – your turn** card (below).
- **Send button** turns into a red **Stop** button while it works.
- **Settings** (gear, top right): pick the model, download or delete it, mobile data, max steps,
  apps that block accessibility, accessibility status. Changes save by themselves.
- Follows the phone's light or dark mode, and on a wide screen (tablet, landscape) the content
  stays in a readable centered column.

### Models

- **Qwen3 1.7B (default)**: about 1.1 GB. Works on the 6 GB and 8 GB S20 FE.
- **Qwen3 4B**: about 2.5 GB. Smarter, about twice as slow, needs the 8 GB model. Settings shows your
  phone's RAM and warns if a model may be too big.
- **Custom**: any Hugging Face GGUF repo (`owner/name`); the app picks the Q4_K_M file.

The first task loads the model (10–40 s). It stays loaded for 3 minutes after a task, then unloads.

### When the model can't do it

A small model on a phone gets stuck sometimes. PhoneAgent doesn't loop or pretend: it stops, taps
nothing more, and shows a **Couldn't finish – your turn** card plus a notification with:

- **the task**, and **why** it stopped,
- **where it stopped** (the app and the screen),
- **its last steps**, and the model's own note if it left one.

It stops when 3 actions in a row fail, when it repeats the same action 3 times on a screen that
doesn't change, when it answers twice without doing anything, when it runs out of steps (25 by
default, change it in Settings), or when the model itself says it can't. You take over from there.

### Honest expectations

Numbers are estimates for a Snapdragon 865, not measured on your phone:
- **Speed**: first step about 30–60 s, later steps about 10–25 s with 1.7B (twice that with 4B).
  The steps list shows each step's time.
- **Heat and battery**: all cores run while it thinks, so the phone gets warm on long tasks.
- **Smarts**: short jobs ("open YouTube and search lofi", "open Chrome and go to irctc.co.in") work
  best. Long multi-step bookings often end in *Couldn't finish*, and then you finish by hand.

## 5. Make it your long-press home assistant

1. **Settings > Apps > Default apps > Digital assistant app > Default digital assistant app > PhoneAgent**.
   - Samsung: **Settings > Apps > Choose default apps > Digital assistant app**.
2. Now **long-press home** (3-button navigation) or **swipe up from a bottom corner** (gesture navigation). A small box opens.
3. Type or tap 🎤, then **Go**. The box closes and the agent works on the screen you were on, so "is article ko summarize karo" or "is chat mein 'kal milte hain' likh do" work.
4. Samsung: if a long side-key press opens Bixby, change it in **Settings > Advanced features > Side key**.

Picking PhoneAgent replaces Google Assistant / Gemini for that gesture. Switch back from the same setting any time.

## 5b. Apps that block login while PhoneAgent is on (IRCTC)

Some apps, like **IRCTC Rail Connect**, refuse login while any accessibility service is on.
PhoneAgent 0.3.0 handles this three ways:

1. **Auto turn-off (on by default).** When IRCTC opens and no task is running, PhoneAgent turns
   itself off and shows a "PhoneAgent is off" notification. Log in, do your thing, then tap
   **Turn back on** in that notification. You can switch this off, or add more apps
   (package names), in Settings inside PhoneAgent.
2. **Volume-key shortcut (recommended).** Settings > Accessibility > PhoneAgent > turn on
   **PhoneAgent shortcut** and pick "Hold volume keys". Now holding both volume keys for
   3 seconds turns PhoneAgent on or off from anywhere. (Menu names vary a bit by phone brand.)
3. **For train bookings the agent uses the IRCTC website** (www.irctc.co.in) in Chrome
   instead of the app, so the service can stay on. You still log in and pay yourself.

Optional, makes "Turn back on" one tap (needs a computer once): with USB debugging on, run
```
adb shell pm grant com.dev129.phoneagent android.permission.WRITE_SECURE_SETTINGS
```
Without it, "Turn back on" opens the Accessibility settings page and you flip the switch.

## 6. What it will and won't do

| Situation | What happens |
|---|---|
| Password, OTP, PIN, CVV, card fields | Hidden from the model ("[hidden password field]"); it cannot type into them. |
| Login screens | It stops, buzzes you "Your turn: sign in". You log in, tap **Continue**. |
| Payment / checkout screens | It stops and hands over. You pay yourself, tap **Continue**. If a page only *mentions* payment and is safe, tap **Screen is safe**. |
| Banking, UPI, wallet, broker, password-manager apps | Never opened or read by the agent. Always yours. |
| Pay / Book / Place order / Send / Delete / Post / Call buttons | It asks **Allow / Deny** first. No answer in 5 minutes = Deny. |
| OTPs on screen or in notifications | Masked before anything is sent; screenshots are skipped while a code is showing. |

Screen text goes only to the model on the phone. Nothing leaves the phone; the only internet use is the one-time model download from huggingface.co. The app has no server of its own.

## 7. Cost

Free. The one-time model download is 1.1 GB (or 2.5 GB for 4B); after that it costs battery and heat.

## 8. Build it yourself (optional)

- **Android Studio**: open the `android-agent` folder, let it sync, press Run. No extra libraries.
- **Command line, no Android SDK**: `tools/offline-build/build.sh` (instructions at the top of the script). This is how the included APK was built.
- **On-device engine**: `tools/offline-build/build-llama.sh` rebuilds `app/src/main/jniLibs/arm64-v8a/libllamaserver.so` from llama.cpp (MIT licence, see `third_party/llama.cpp-LICENSE`).

## If something goes wrong

- "Turn on PhoneAgent in Accessibility first": step 3 isn't done, or Android turned it off after an update. Turn it on again.
- It keeps saying "Could not read the screen": that app draws its own screen (games, some banking-style apps), so the agent can't read it. Do that one by hand.
- "Couldn't find the model file" or the download stops: check Wi-Fi and tap **Download** again; it resumes.
- Stuck or doing something odd: tap **Stop** in the notification, or turn off the accessibility switch.

## If the app closes or freezes

0.5.0 closed when you tapped Download, because the Wi-Fi check was missing a permission. 0.5.1 fixes that, and the download now runs in the background with a notification, so you can leave the app while it downloads.

0.5.2: if the app still closes, open it again. It now reads Android's own record of why it closed (including native crashes and "not responding"), shows a red card, and Share log sends that record. A small error the app handled no longer shows the red card.

0.5.3 fixes the real cause of the Download error in 0.5.2 (`NoSuchMethodError: ... LambdaMetafactory.metafactory`): the build now turns every Java 8 lambda into a plain class that Android can run.

0.5.4: an error while a task runs, or while reading a screen change, now shows as a message in the chat and goes in the crash log, instead of closing the app.

0.5.5: the on-device model works again. Android blocks plain http by default, which also blocked the app from talking to its own engine on 127.0.0.1, so every task waited 3 minutes and said "The model took too long to load". Now only 127.0.0.1 is allowed over plain http. "Hi", "thanks" and similar messages get a chat answer straight away, and the model can answer a question in chat (the reply tool) instead of treating it as a phone task.

0.5.6: faster steps. Each screen is sent in about half the words (no pixel positions, short flags, no repeated text), only the newest screen is sent in full, and the instructions the model reads every time are prepared in the background when you tap the task box or open the assistant. That preparation is saved to the phone (about 200 MB in the app's own storage), so after the model has been unloaded it comes back in a second instead of re-reading everything.

If PhoneAgent ever closes or freezes, open it again: a red card says so, with **Share log**. The log has only error details, the app version and your phone model, nothing you typed. You can also find it in Settings > About > Share crash log.
