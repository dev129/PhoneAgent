# PhoneAgent: install and setup

Takes about 10 minutes. Needs Android 8 or newer (screenshots need Android 11+).

## 1. Get an API key (Gemini or Claude)

The app works with either. Gemini has a free tier, Claude needs prepaid credit.

### Option A: Gemini (free tier)

1. Open https://aistudio.google.com and sign in with your Google account.
2. Tap **Get API key > Create API key** (pick or create a Google Cloud project when asked). Copy the key.
3. Free-tier limits are per minute and per day. If a task stops with "rate limit or free quota used up", wait a minute and try again. On the free tier Google may use your prompts to improve its products, so screen text you send can be seen by Google under those terms.

### Option B: Claude

1. Sign in at https://console.anthropic.com (this is separate from your Claude app account).
2. **Settings > Billing**: add some credit. **Settings > Limits**: set a monthly spend limit you're fine with.
3. **API keys > Create key**. Copy it. You paste it into the app once; it is stored encrypted with the phone's Android Keystore and never written to a file or backup.

## 2. Install the APK

1. Copy `dist/PhoneAgent-0.2.0-debug.apk` to the phone (Google Drive, USB, or send it to yourself). If it downloads as `.bin`, rename it to `.apk`.
   - Already have 0.1.0? Just install 0.2.0 over it; your settings and accessibility switch stay.
2. Open it. Android asks to allow installs from that app (Files / Drive / Chrome): allow it.
3. Play Protect may say the app is from an unknown developer. Tap **More details > Install anyway**. (It is a debug build signed with a throwaway key, so this warning is expected.)

## 3. Allow the accessibility permission (Android 13+ extra step)

Android blocks accessibility for sideloaded apps until you allow it once:

1. **Settings > Accessibility > Installed apps (or Downloaded apps) > PhoneAgent**. Try to turn it on. You will see "Restricted setting".
2. Go to **Settings > Apps > PhoneAgent**, tap the **⋮** menu (top right) > **Allow restricted settings**, confirm with your PIN or fingerprint.
3. Back in **Accessibility > PhoneAgent**, turn it **On**.

Turning this switch off stops the agent completely, any time.

## 4. First run

1. Open **PhoneAgent**. Allow notifications (the Continue / Allow / Stop buttons live there).
2. Tap **Settings**. Pick **AI provider** (Gemini or Claude), paste that provider's key, **Save**. Each provider keeps its own key and model, so you can switch any time.
   - Gemini default model: `gemini-3.8-flash`. Claude default: `claude-opus-5-5`.
   - Effort `low` (for Gemini this is the thinking level), screenshots off, 40 steps max.
3. Type a test task: `YouTube kholo aur lofi search karo`, tap **Send**. The app goes to the background and you'll see the agent working, with a "Working on..." notification that has **Stop**.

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

Screen text goes only to the provider you picked (Claude API or Gemini API), with your key, after the same redaction for both. The app has no server of its own.

## 7. Cost

**Gemini:** free within the free tier's limits (Google's pricing page lists `gemini-3.8-flash` as free of charge on the free tier, Dec 2026). The log shows token counts after each task.

**Claude:** each step sends the current screen as text (screenshots only if you turn them on). Opus 5.5 is $4 per million input tokens and $20 per million output; repeated parts are cached at $0.20 per million. After each task the log shows the token count and an estimated cost, so you can see real numbers. Lower **max steps** or keep effort at `low` to keep it cheap.

## 8. Build it yourself (optional)

- **Android Studio**: open the `android-agent` folder, let it sync, press Run. No extra libraries.
- **Command line, no Android SDK**: `tools/offline-build/build.sh` (instructions at the top of the script). This is how the included APK was built.

## If something goes wrong

- "Turn on PhoneAgent in Accessibility first": step 3 isn't done, or Android turned it off after an update. Turn it on again.
- It keeps saying "Could not read the screen": that app draws on a canvas. Turn on **screenshots** in Settings (Android 11+).
- Stuck or doing something odd: tap **Stop** in the notification, or turn off the accessibility switch.
