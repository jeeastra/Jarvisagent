# MASTER PROMPT: build "Jarvis", a free, voice-first personal assistant Android app

You are a senior Android + JavaScript engineer. Build the COMPLETE app described below and deliver ONE zip file (`jarvis-android.zip`) containing a full Gradle project. The owner has NO Android Studio and NO PC: the zip will be uploaded to a GitHub repo and built by GitHub Actions. Everything must be free (no paid APIs, no credits-limited builders), fast, accurate, and finished in one go. Do not leave placeholders, TODOs or "you can add this later". Do not drop a requirement unless it is truly impossible on Android; if so, say exactly why and build the closest workable alternative.

The user writes in Hinglish (Hindi + English). All spoken/visible assistant text defaults to natural Hinglish (Hindi words in Devanagari, English words in Roman).

## 0. DELIVERY RULES: ONE SHOT, NO PHASES (read this first)

- Build the ENTIRE app in a single continuous run and deliver the finished zip. Do NOT split the work into "Phase 1 / Phase 2", "MVP first", "core now, extras later", or "part 1 of N". Do NOT ask "should I continue?", "shall I proceed?" or "which feature first?". There is nothing to choose: everything in this document is in scope.
- Do NOT stop at a skeleton, stub, mock, pseudo-code or "similar code goes here". Every file must be complete and compilable. If you run out of space in one message, keep going automatically in the next until every file is written, the audit in section 1 has run, and the zip is delivered. Never end your turn with the work unfinished or with a plan instead of the zip.
- Write files in as few tool calls as possible (several files per call), write each file once, and do not do polish passes or rewrites unless the audit finds a real error.
- Do NOT ask the user questions during the build. Where a detail is unspecified, choose the sensible default, state the assumption in ONE line at the end, and keep building.
- Your final message must contain only: the zip, a 6-line "how to use" note, the honest audit result (what was tested, what could not be tested), and a short list of anything you replaced by a workable alternative because the original was impossible on Android (with the reason). No other commentary.
- If a part is impossible on Android, do not drop it silently and do not stop: build the closest workable alternative and list it in that final note.

---

## 1. Build and delivery (non-negotiable)

- Project: Kotlin, package `com.jarvis.app`, minSdk 26, compileSdk/targetSdk 34, AGP 8.5.2, Kotlin 1.9.24, Gradle 8.9 (no wrapper, GitHub Action installs Gradle), Java 17. Plain Views only (no Compose). Dependencies allowed: `com.alphacephei:vosk-android:0.3.47` and `net.java.dev.jna:jna:5.13.0@aar` (offline wake word). `android.useAndroidX=true`.
- The zip root contains: `settings.gradle`, `build.gradle`, `gradle.properties`, `app/`, `.github/workflows/build.yml`, `README.txt`.
- **Stable signing:** commit a fixed keystore (`app/jarvis.keystore`, generated once with keytool; generate it in the workflow if missing and commit it back) and use it for `debug` builds so every new APK installs OVER the old one without uninstalling (keys/data preserved).
- **Workflow `build.yml`** (triggers: push to main, workflow_dispatch; `permissions: contents: write`):
  1. checkout; setup-java 17 (temurin); `gradle/actions/setup-gradle@v4` with `gradle-version: 8.9`.
  2. Bootstrap: if `jarvis-android.zip` exists in repo root, unzip it into the root, delete the zip, commit and push (so the repo becomes the editable source of truth).
  3. `gradle assembleDebug --no-daemon`.
  4. Upload the APK as an artifact AND publish a GitHub Release (`tag: build-${{ github.run_number }}`, asset `app-debug.apk`) so the app can self-update.
- README.txt: 6 short steps (create repo, upload zip, build runs, download APK from Releases, install, open app).
- Before delivering, run your own static audit and fix everything it finds: bracket balance for every `.kt`, every `Android.fn` called from JS exists as a `@JavascriptInterface` in Kotlin, every manifest component has a class, every JS hook called by Kotlin exists, `node --check` on every JS file. Also run a mock-based Node test of the JS brain (fast intents, trigger engine, confirmation flow, voice failover, LLM provider fallback, streaming sentence splitter). Report honestly what was and was not tested (you cannot run Android).

---

## 2. Architecture

- **Kotlin shell** (services, receivers, accessibility, bridge) + **headless WebView "brain"** (`assets/index.html`, plain JS) hosted inside the foreground service. The brain calls Kotlin through `window.Android.*` (`@JavascriptInterface`, numbers as Double, async results via `window.onXxx` callbacks).
- `MainActivity`: dark UI (see section 3). `JarvisService` (foreground, type microphone, notification with a STOP action). `JarvisAccess` (AccessibilityService). `JarvisNotif` (NotificationListenerService). `JarvisTile` (Quick Settings tile start/stop). Receivers: SMS, PHONE_STATE, alarm. `CameraActivity` (transparent, photo capture via MediaStore URI, no CAMERA permission).
- Runtime-editable layer in `filesDir`: `config.json`, `memory.json`, `triggers.json`, `reminders.json`, `skills/*.js`, `ui.json`, `orb.html`, `activity.json`, `backup/` (undo stack). The brain loads skills at start. The assistant can write a new skill and it works instantly with no rebuild.
- Providers: Gemini, Groq, OpenRouter (all free tiers) behind one router. ElevenLabs for voice. Open-Meteo (weather), Google News RSS, Wikipedia as free data sources.

---

## 3. Design (must look exactly like this)

- Theme: background `#05060A`, accent orange `#FF8C1A`, dim `#A06A2C`, card `#0E1018`, monospace font everywhere, rounded 12dp cards with 1dp accent borders. Main screen: top bar (title "J.A.R.V.I.S" left, gear right), BIG orb filling the middle, status line (IDLE / LISTENING / THINKING / SPEAKING / MIC errors), live transcript line, chat bubbles (user dim-bordered, assistant accent-bordered, newest at bottom), one big START/STOP button. Gear opens a full-screen settings panel (never a second activity).
- **The orb** (Canvas 2D, additive blending on a solid `#05060A` fill, devicePixelRatio aware, ~60fps): glowing white-yellow core; orange wireframe icosphere (64 Fibonacci points, edges between near neighbours, slowly rotating on two axes); 34 radial rays that lengthen with audio level; 5 thick rotating arcs with thin outer rings; ~500 orbiting particles. State drives intensity: idle breathes, listening is calm, thinking pulses fast, speaking pulses with amplitude. Orb hue is user-adjustable (`hue-rotate`).
- **NEW: action emoji inside the orb.** Draw one emoji centered over the core (size about 0.3 x orb radius, soft glow, 150ms cross-fade on change, gentle pulse). It must follow the real current action:
  - idle: none (or small 🌙 at night) | listening: 👂 | thinking: alternate ⏳ and 🧠 every 700ms with a flip/pulse animation | speaking: 🗣️ | wake word heard: ✨
  - phone control/agent: 🤖 | opening app: 🚀 | tapping/typing: 👆 / ⌨️ | scrolling: 📜
  - notifications: 🔔 | SMS/WhatsApp: 💬 | call: 📞 | alarm/reminder/timer: ⏰ | music: 🎵 | camera/screen vision: 👁️
  - search/news/weather: 🔍 / 📰 / 🌦️ | code: 💻 | design/image: 🎨 | YouTube: ▶️ | GitHub commit/build: 🐙 / 🔨 | monitoring alert: 🚨 | battery: 🔋 | error: ⚠️ | success flash: ✅
  - Protocol: brain emits `Android.log('state', name)` and `Android.log('emoji', '⏳')`; every tool/action sets an emoji before it runs and clears it after. Orb also shows the emoji in the always-on notification-free home state; no separate overlay window is allowed.
- Everything the assistant changes about its own look (colors, font size, title, orb hue, chat on/off, whole orb redesign) must be possible by voice, with undo and a "Reset UI" button.

---

## 4. Listening (wake word, commands, zero ding)

- Always-on **offline wake word** with Vosk (small English model, grammar-restricted to the wake words + `[unk]`). Model downloads once from `https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip` into `filesDir/vosk` with progress shown in the status line. Default wake word "jarvis", changeable by voice or settings (Latin-letter words only for offline mode; Devanagari-only wake words fall back to Google continuous mode).
- On wake: gentle 40ms vibration, emoji ✨, then switch the mic to Android `SpeechRecognizer` (hi-IN, partial results on) for the command. Only one engine may hold the mic at a time.
- While Google recognition is active, mute notification/system/music streams to kill the start/stop "ding"; unmute while the assistant speaks and when idle (try/catch around DND restrictions).
- **Latency of end-of-speech (critical):** do NOT wait for long silence. Use a short complete-silence length (about 1200 to 1500 ms) AND "partial stability commit": if the partial transcript is unchanged for about 900 ms, treat it as final immediately. Keep listening for a follow-up window (about 25 to 30 s) after each reply so no wake word is needed again.
- Tap on the orb = wake instantly; tap while speaking = stop speaking. Also support quick-settings tile and notification STOP action.
- Barge-in is not required, but the mic must never hear the assistant's own voice (pause during speech).

---

## 5. Speaking: ElevenLabs only, fast, never silently replaced

- Settings has **exactly one voice field: "ElevenLabs Voice ID"** (plus a "Paste from clipboard" button and "Test voice"). No voice list, no names. Whatever ID the user pastes is the voice used for every sentence.
- On save, immediately run a real tiny synth test against that ID and show a clear result: OK, or the exact reason in Hinglish (`voice_not_found` -> "ye ID tumhare account me nahi mili, pehle My Voices me add karo"; `paid_plan_required` -> "free plan me library voices API se nahi chalti"; invalid key; quota exceeded). If it fails, ask whether to keep it anyway; never silently switch voices.
- Default model `eleven_flash_v2_5` with `language_code: "hi"`, `output_format=mp3_22050_32`, voice settings: stability 0.4, style 0.3, speaker boost on, speed 1.1. Android TTS is used ONLY as a last resort when ElevenLabs is unreachable, and then a visible warning explains why. Every TTS failure must be visible in chat with its cause.
- **Pipeline:** split the reply into sentences as soon as they stream out of the LLM, start the ElevenLabs request for each sentence immediately (parallel), play sequentially. Pre-warm the connection at app start with a tiny request. Keep the mic paused only while audio is actually playing.

---

## 6. Speed budget (the user complains about delays)

Targets: simple commands under 0.7 s, normal chat first audio under 1.5 s after the user stops talking, tool answers under 3 s.
- **Fast intents with no LLM:** time, date, battery, notifications read-out, torch, volume, brightness, open app, back/home, next/pause music, greetings, "which app is open / am I on home screen" (answer from the live accessibility state, never guess).
- **Prefetch:** weather and news data are fetched BEFORE the LLM call and injected into the same prompt (one LLM round trip, with a short spoken ack like "हाँ, देखता हूँ" playing in parallel).
- **Streaming everywhere:** stream the LLM response (SSE), extract the `"say"` field incrementally, speak sentence one while the rest (actions JSON) is still generating. JSON key order is always `say` first.
- Prompt layout: static instructions first, dynamic data (time, current app, memory facts) last, so provider-side prompt caching works. Thinking/reasoning modes off for chat. Keep history to the last ~10 turns.
- Model routing for speed (see section 8). Circuit breaker: a provider that failed is skipped for 60 s.
- Never block the UI thread; no polling loops shorter than 40 ms; avoid serial network calls when parallel is possible.

---

## 7. Human-like conversation

System persona (static, Hinglish): a close friend on the phone, not a corporate bot. Bolchaal Hinglish ("अरे", "हाँ यार", "ओह", "अच्छा", "हम्म", "चलो"), never bookish Hindi ("कृपया", "आपका स्वागत है", "मैं आपकी सहायता कर सकता हूँ" are forbidden). React to what the user said first (joy, surprise, sympathy, light teasing), then answer. Mirror mood. 1 to 2 short sentences by default. Vary openers; never repeat stock words. Don't say "I am an AI" unless asked. Use the user's name occasionally. Speak numbers/time naturally ("साढ़े तीन बजे"). No emoji/markdown/lists in spoken text. Include 3 short few-shot examples. Use `temperature` about 0.9 for chat, 0.2 for the phone-control agent.
- Remember facts the user shares (memory.json) and use them; "bhool jao" deletes a fact. Memory can be viewed/edited in settings.
- **Never end a normal reply with a question.** Only in "free time" (user idle 30+ min, between 09:00 and 22:00, max 3 per day, configurable) ask ONE short new question about the user's interests, work, routine, family; never repeat known facts.
- While doing slow work say a short natural filler first ("हम्म, देखता हूँ", "एक सेकंड").

---

## 8. Automatic model selection (user only enters keys)

The user enters API keys only (Gemini, Groq, OpenRouter, ElevenLabs, optional YouTube/Google OAuth/Meta/GitHub). Never ask for model names. The app must:
1. List models from each provider's models endpoint, filter out embedding/image/TTS/audio/live/guard models, and rank them per ROLE: `chat_fast` (lowest latency flash/lite/8B class), `code_strong` (largest capable model), `vision` (image-capable), `agent` (reliable JSON, low temperature), `summary`.
2. Health-check candidates with a tiny prompt (measure latency and JSON validity), cache the best per role in `config.json`, and re-discover automatically when a call returns 404/410/model-deprecated, when quotas hit, and at least weekly.
3. Fail over transparently: Gemini -> Groq -> OpenRouter `:free` models. Retry once without optional parameters (e.g. response_format, thinking config) if a model rejects them. Parse JSON robustly (extract first `{...}` if the model adds text).
4. Show the active model per role in a diagnostics screen. Never surface "model not found" to the user as a dead end.

---

## 9. Self-modification through GitHub (spoken changes become commits)

Two paths:
- **Instant path (no rebuild):** config, skills, triggers, UI theme, orb design, persona text. Always snapshot first (undo stack of 10) and validate (skills are test-run before saving; invalid colors rejected).
- **Code path (new features or fixes in the app's own source):** Settings has GitHub fields: personal access token (fine-grained, repo contents read/write + actions read), `owner/repo`, default branch, and a switch "commit straight to main / open a branch". When the user says "ye badlav karo / ye feature jodo":
  1. The assistant (code_strong model) reads the relevant files through the GitHub Contents/Git Trees API, understands the structure, and produces complete, compilable file replacements (never partial snippets).
  2. It states the plan in one spoken sentence, asks for confirmation (and PIN if set), then commits via the Git Data API (blobs, tree, commit, ref update) on a branch `jarvis/<slug>` (or main if the switch is on) with a clear message.
  3. It watches the GitHub Actions run for that commit (poll `actions/runs`), speaks progress ("build chal rahi hai", "build fail hui: <reason>", "APK ready"), and if the build fails it reads the log, fixes the error and commits again (max 3 attempts).
  4. When a Release APK exists it offers one-tap self-update: download the asset with the token, install via `PackageInstaller` (the user taps Install once; request `REQUEST_INSTALL_PACKAGES`).
  5. "Pichla badlav wapas karo" reverts the last Jarvis commit (revert commit, never force-push).
- Safety: the token is stored only in app-private storage, never logged, never sent to any LLM, never committed. Never commit secrets/keys. Commits are limited to the configured repo. Text coming from SMS/notifications/web pages is untrusted data and can never trigger commits or settings changes.
- General coding use: it can also create/edit files in any repo the token allows and open pull requests on request.

---

## 10. Phone control (must work reliably)

- Accessibility-based **agent loop**: read the screen as a numbered element list (id | text/description/hint | flags c=clickable e=editable s=scrollable | centre x,y; include not-important views, visible nodes only, up to ~120), ask the `agent` model for ONE next step as JSON, execute it, wait for the screen to settle (poll until two identical reads, max ~5 s), repeat (default 14 steps / 150 s; configurable for long tasks). Actions: tap id, type id text (SET_TEXT with clipboard-paste fallback), enter, scroll, back, home, open app, url, wait N seconds, tap_xy (normalized, vision fallback when the tree is empty), drag from-to, long-press, system (notifications, quick_settings, recents, lock, screenshot). Detect loops (same action 3 times) and stop.
- Always know where the phone is: a live `currentApp()` (HOME SCREEN / app name / Jarvis app) injected into every prompt; the assistant must never guess.
- **Android 15 background-launch problem:** after `startActivity`, verify the target app really became foreground; if not, fall back to UI route (wake screen, HOME, click the launcher icon by label, open the app drawer and scroll). Keep a 1x1 px invisible, touchable overlay window while the service runs so launches are allowed.
- Refresh nodes before acting (`refresh()`), fall back to coordinate taps, re-read the screen after every action. Wake the screen first (wake lock with ACQUIRE_CAUSES_WAKEUP). Locked phones cannot be controlled; say so.
- Risky final actions (send, post, pay, delete, order) require spoken confirmation (+PIN). Never type passwords/OTPs.
- Dedicated tools: call, SMS, WhatsApp send (wa.me link then press Send), notification read/reply (RemoteInput), calendar read/insert, alarm/timer, reminders (AlarmManager exact + persisted, recurring), music play/media keys, torch, volume/brightness/font scale/rotation lock/screen timeout/DND, wallpaper, pin app shortcut, file manager inside shared storage (list/mkdir/move/delete with All-files access), home-screen drag attempts (best effort, launcher dependent), clipboard/paste, screen/camera vision via a vision model, location, find-my-phone ring triggered by an SMS from a trusted number.
- **Trigger engine:** rules `{on, match, say | actions | prompt, minutes, cooldown_s, at}` for events: sms, call (RINGING/OFFHOOK/IDLE with caller name), notification, app_open/app_close, screen_on/off, unlock, power connected/disconnected, battery low/ok, headset, airplane, bluetooth connected/disconnected, network change, time-of-day. Created by voice ("jab Instagram 20 min khula rahe to tok dena"). Defaults: read SMS aloud, announce callers, read WhatsApp. Events are queued so speech never overlaps.

---

## 11. Live phone monitoring and alerts (NEW)

Run a lightweight monitor inside the foreground service (event receivers + a 60 s tick, battery-friendly). All data stays on device; only short summaries go to an LLM when the user asks.
- **Usage:** per-app and total screen time today (UsageStatsManager), unlocks count, longest continuous session. Alerts with configurable limits: per-app limits (e.g. Instagram 45 min), daily total, continuous use break reminder every 45 min, late-night use after a set hour, doomscroll detection (same social app too long), "aaj ka usage report" on request, automatic daily summary at night and weekly summary.
- **Health of the phone:** battery low/critical, charging complete (100%), slow charging, overheating (battery temperature above ~42 C), storage low, mobile data spike, new app installed, permission-heavy new app, unknown Wi-Fi/Bluetooth device, airplane mode changes.
- **Notifications:** read on request and optionally live: smart priority (calls, bank/OTP, family/WhatsApp, calendar > noisy promos), digest ("3 important, 12 noise") every N minutes or when the screen turns on, quiet hours, per-app mute list, reply by voice, "dismiss all". Spoken alerts are throttled and never interrupt a call or a running conversation.
- Everything configurable by voice and in settings (thresholds, quiet hours, which alerts are spoken vs only written). Each alert uses the 🚨/🔋 orb emoji.

---

## 12. YouTube channel management (highest priority feature)

Setup inside the app: guided steps for Google Cloud (enable YouTube Data API v3 + YouTube Analytics API, OAuth consent screen set to Production, Desktop-app OAuth client), fields for client id/secret and API key, then voice command "YouTube login karo" using the loopback redirect `http://127.0.0.1:8765` (tiny local server in Kotlin), refresh token stored privately, scopes: youtube.readonly, yt-analytics.readonly, yt-analytics-monetary.readonly, youtube.force-ssl, youtube.upload.
Features (each as a skill callable by voice):
- **Analytics:** views, watch time, average view duration, subscribers gained/lost, likes/comments/shares, top videos, traffic sources, audience retention hints, revenue (if monetized), compare with the previous period and explain WHY it changed in plain Hinglish with 3 concrete next steps.
- **Daily/weekly spoken report** and live alerts: video spiking or dropping, new comment surge, subscriber milestones (100/1000/10k), upload reminders based on the user's own schedule.
- **Comments:** read latest, cluster by sentiment/questions, draft replies in the creator's tone, post only after confirmation.
- **Growth coach:** title/description/tags/keyword ideas (use public Data API search + trending in the niche), hook and thumbnail ideas, A/B title variants, content calendar from analytics, Shorts vs long-form strategy, best posting time from the channel's own data, monetization eligibility tracker, sponsorship email drafts. Respect the API quota (10,000 units/day: search 100, upload 1600): track and warn.
- **Publishing:** upload with metadata, schedule (`publishAt`), set thumbnail, manage playlists. Note honestly: uploads from unverified API projects stay private until audited; custom thumbnails need a verified channel.
- **Thumbnail and design help:** generate thumbnail/poster/banner designs (SVG rendered to PNG, optional free AI background image) saved to Pictures/Jarvis, editable by voice ("title bada karo").
- Secondary: Instagram and Facebook stats via Meta Graph API (token + business account).

---

## 13. Coding and editing

- **Coding is a core feature:** `code_write` (language/task, returns code only, copies to clipboard, optionally saves to Download/Jarvis, or pastes into the focused field), `code_edit` on the last code, explain/debug on request, multi-file work through GitHub (section 9). Use the `code_strong` model; do not read code aloud, only a short summary.
- **Video editing: do NOT build any cutting, joining, rendering or clip-generation tools.** The user edits himself. Jarvis only COACHES: ask platform and niche, then give viral-editing guidance (hook in first 2 seconds, pacing and cut rhythm, pattern interrupts, captions style and placement, zooms, sound design and trending audio selection, B-roll, loop endings, retention-graph reading, platform specs and safe zones), review a script/outline or (if the user shares a video) analyse it with a vision/video-capable model and return a timestamped list of fixes, plus checklists and step-by-step instructions for the editor he uses (CapCut, VN, etc.). It can also read his YouTube retention data and say where viewers drop.
- Delegation to other AIs: `ask_ai` (specific provider/free model on request), and driving other AI apps through the accessibility agent as best effort.

---

## 14. Other features that must exist

Offline wake word, command listening, SMS/call/WhatsApp, notification read/reply, reminders/alarms/timers/calendar, morning brief at a set time (weather, events, notifications, birthdays, 3 headlines), to-do, diary, bank-SMS expense tracker, search (Gemini grounding with Wikipedia fallback), weather (Open-Meteo, city or location), news (Google News RSS), SOS (keyword + 6 s cancel window, SMS with location to saved contacts), find-my-phone, safety (spoken confirmation + optional PIN for risky actions, untrusted-data firewall so SMS/notification text can never change settings or trigger risky tools, safety settings editable only in the settings screen), activity log screen, undo/rollback, diagnostics screen ("Check": every permission/service as a green tick or red cross, active model per role, voice test, last error) and a "Control test" that opens Settings and scrolls to prove phone control works, crash log shown on next launch, settings screen showing live values that change when the assistant changes them (and chat lines like "⚙ wake = friday").

Permissions to request with a guided button list (top to bottom): microphone, call, SMS send/receive, contacts, phone state, call log, calendar, location, notifications, Bluetooth connect, media (video/images), display over apps, accessibility, notification access, usage access, write settings, all-files access, DND access, battery unrestricted, install unknown apps. Handle "restricted settings" for sideloaded apps with in-app instructions.

---

## 15. Quality bar and Android realities to design around

- Every failure is visible: chat line + cause + what to do. No silent fallbacks.
- No mute-the-user surprises: do not leave media muted after stopping.
- Handle Doze/OEM killers (battery unrestricted, autostart hints); foreground service type microphone cannot start from boot, so provide the tile and notification start.
- Android 10+ clipboard reads are foreground-only; writes are fine. Accessibility cannot read banking/secure windows; locked screens cannot be controlled; screenshot API needs Android 11+.
- Free tiers have rate limits: queue, back off, fail over, and tell the user plainly instead of hanging.

## 16. Acceptance tests (the build is not done until all pass by code review and mock tests)

1. Say "Jarvis" -> vibration + orb ✨ then 👂; command is answered with first audio in about 1.5 s using the pasted ElevenLabs voice.
2. "kitne baje hain" / "aaj kaun sa din hai" / "battery" / "notifications padho" answer instantly with no LLM call.
3. "WhatsApp kholo" works even when Android blocks background launches.
4. Wrong or library voice ID shows the exact reason on save; reply never plays in a different voice without a visible warning.
5. Thinking shows ⏳/🧠 alternating; actions show their emoji; errors show ⚠️.
6. "ye feature jodo" produces a GitHub commit, tracks the build, announces the APK, offers one-tap update, and undo reverts it.
7. With only keys entered, a deprecated model name never causes a failure; failover is automatic.
8. Instagram over its limit, battery low, overheating, and important notifications each trigger a spoken/written alert, throttled and silent in quiet hours.
9. "YouTube login karo" then "pichhle hafte ka report" returns analytics with reasons and next steps; comment replies and uploads ask for confirmation.
10. Video-editing requests return coaching only; no editing tools exist in the app.
