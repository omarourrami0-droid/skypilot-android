# Changelog

All notable changes to **SkyPilot** are documented in this file.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added
- **Several touches in one step.** A whole calculation is entered at once instead of asking the model after every key, and controls that fade away, such as a video's pause button, can be caught in time. Everything is checked before the first touch. Buttons that send, pay, delete or allow something are never part of it, at any trust level: they stay a single touch with its own question.
- **Exact times.** "Stop it after three seconds" is measured by the phone and not guessed by the model. On a Galaxy A25 the two touches were 3000 or 3001 ms apart. SkyPilot also reads what the stopwatch really shows and learns how late that app starts counting: after that, eight timed stops showed 2.94 to 3.03 seconds.
- **It learns the way.** When a task is proved to be done, the buttons that led there are remembered, encrypted on the phone, and the model knows them next time. A shorter way replaces a longer one. Nothing is remembered from tasks in which something was typed, sent, called or read from the web. Settings show how much was learned, with a button to forget it.

- **GPT Live 1.2.** OpenAI's newest voice model listens and speaks, and GPT-6.2 Sol does the work on the phone behind it. It needs a paid OpenAI key.
- **Sliders** (font size, volume, filters) are moved to an exact value instead of being tapped at.
- **Questions are worked out before they are answered,** and the second check looks at the working too.
- **Counts and sums are counted twice.** With a Gemini key, other free Gemini models list the items from the screens the task has shown, without knowing SkyPilot's answer, and the phone itself does the arithmetic. SkyPilot looks again when two of them agree against it, or when something the answer depends on was never opened.
- **A second head that thinks.** The live voice model answers in half a second and hardly thinks. With a Gemini key, a slower free model now writes a short plan for longer requests while the work already begins, and looks at the last screens when SkyPilot goes round in circles, wants to give up or has been at it for a while. It only advises; every touch still goes through the same checks.
- **Files on the phone can be read** without opening an app: PDF, pictures, text, Word and ZIP archives, with the exact number of lines. SkyPilot picks the file in Android's own file picker and has no permission for any other.
- **Whole pages in one step.** A long list, chat, cart or article is read from its beginning to its end, and scrolling can go on until a certain word or the last entry appears.
- **Zoom** into a part of the screen for small print and icons.
- **Notes for a task,** so that names, numbers and what is already done are not forgotten in a long one.
- **"All" means all.** SkyPilot counts how many there are before it says that all are done, and "nothing found" gets a second look.

### Changed
- **The model you choose is the one that works.** When its free daily limit is used up, SkyPilot says so, and when it is back, instead of continuing with Gemini 4 Live.
- **Faster steps.** The picture of the screen is taken while its controls are being read, and the pointer travels faster by default. Its speed can still be changed in the settings.

### Fixed
- **A floating video caught the touches.** A button under a picture-in-picture window is now pressed where it is still visible. If nothing of it is left, nothing is touched, and SkyPilot is told to move the window first.
- After you refused something, SkyPilot could ask for it a second time, because it was told to look for another way. A refusal now ends that attempt.
- **On Samsung phones with the edge panel handle, SkyPilot was told at every step that the home screen was open** instead of the app in front, and could go back, reopen the app or start over for no reason.
- Brightness could not be set to the very end of its range in either direction.
- A touch that a busy phone lost, such as one digit of a calculation, is noticed and made again.
- A touch right after a window opened could land beside the button while the window was still sliding in.
- The controls of a task's film covered the buttons below it. A touch on the film now plays or pauses it, and a line moves through it.
- A text message that was written but not sent counted as sent.
- In one task the same message could be sent twice and the same alarm set several times.
- Files could not be opened or selected in the system's Files app: its list ignores the touches of an accessibility service, so SkyPilot now presses it by the click action.
- A task started from SkyPilot's own screen could end at once with "blocked by the privacy shield".
- An app that had just been closed was reported as already open and did not come up again.
- A window that opens a second after the touch, such as the share sheet, was reported as "nothing changed".
- SkyPilot asked for approval of shell commands on phones that cannot run them, and waited for the answer.
- **SkyPilot pressed its own floating bar** when something below it was meant, and could open its own menu or press Stop. The bar now steps aside for certain, and only when it is in the way.
- Text could be written into another field than the chosen one, for example a phone number behind the name.
- Appointments could end up at the wrong hour or in the wrong year, because the model had to calculate timestamps. It now gives the time as people write it and is told which day was used.
- After a check had opened a finished task again, finished work could be undone or a message sent a second time.
- A date in the wrong year is stopped once before it is sent.
- A model that fell silent in the middle of a task left it hanging.
- "New post" asked for approval although it only opens an empty page. Publishing still asks.
- Long texts were cut without a sign, and rows with the same words were read as one.
- Icons without a name are now marked as such, so that the model looks at the picture instead of guessing: it had taken Send for Attach.
- SkyPilot never tries out user names or passwords it was not given.
- SkyPilot now knows the phone's date, and does not write next year's.
- Numbers typed into a time picker were taken for not typed, and typed again.
- "Set a timer but do not start it" started it.
- With a floating video on the screen, SkyPilot took the video's app for the one you were working in.

## [3.6.0] - 2026-12-23

### Added
- **A new look.** A pointer with a face shows where SkyPilot is and what it is doing. Three screens: Home, Activity, Settings. A guided start, a "Test key" button, light and dark, English, Arabic and French.
- **Automations:** tasks that run at a time or when a notification arrives, created by asking, approved on screen, and listed under Activity. Runs are silent and report their result as a notification.
- **A film of every task,** kept on the phone, with your words, the answers and the steps under the picture. Watch or share it under Activity. Banking and password apps are never filmed. It can be turned off.
- **A second check.** With a Gemini key, another model compares the final screen with what you asked before a task counts as done.
- **Use the phone from a computer:** an MCP server on the phone for Claude Code, Cursor and others. Off by default, protected by a token, reachable through adb only.
- **Skills:** Markdown files that explain an app. Six are included, and you can add your own.
- **Take over and carry on:** do a step yourself, then let SkyPilot continue.
- **Show me:** ask where something is, and the pointer shows the place instead of pressing it.
- **When the free daily limit of a Gemini model is used up,** SkyPilot continues with Gemini 4 Live instead of ending the session. That model never started on a free key while Google search was on; it does now.

### Fixed
- **It stopped halfway.** A model that ends its turn early is sent back to work, and waiting for the second check could freeze a task for up to a minute.
- **It did not stop.** After a task is done, only looking at the phone is allowed until you ask for something new. Every task has a limit of 60 steps and 12 minutes.
- **The floating bar caught SkyPilot's own touches,** and could even press its own stop button. It is now a small round button that lets them pass, and it can be hidden.
- Typing into a search box that opens another page could get lost, and the task was still reported as done.
- After a search, "tap My Mom" pressed the search field with the same words instead of the contact.
- "Stop stop stop" and a stop word mixed with others ("ok, stop now") were not understood as stop.
- "Message" and other placeholder texts were typed in front of your words.
- "Back" out of an app opened by SkyPilot returned to SkyPilot itself.
- Saying "don't send it" approved a pending message. Only an unmistakable yes approves now.
- "Stop" silenced the voice but the task went on. It now ends the running step, everything queued and the open confirmation.
- Local phone numbers always got the same country code. They now follow the country of the SIM.
- "Ali" could match "Khalid". Contacts match on whole words, an unclear match asks you, and the confirmation shows the real name and number.
- Text of protected apps could still reach the model after opening them or waiting on them, and banks outside the built-in list were not protected.
- Pressing Enter, a very short swipe, or typing into a button could send or confirm something without approval.
- A slow screen could make one tap run twice.
- WhatsApp, SMS, calls, calendar, sharing and system toggles reported success before the action had happened.
- Direct SMS crashed on Android 11, and long messages were lost.
- Typing could insert the text twice in fields that reformat it.
- Ollama, LM Studio and vLLM servers on the local network could never connect.
- Claude, OpenRouter and local models: long tasks ended in an error, one failed request erased the conversation, and a stopped task could continue in the next session.
- OpenAI Realtime dropped the session when two tools ran in one answer.
- The microphone stayed deaf after another app started playing media.
- Screen updates stayed paused after unlocking without a PIN.
- A key pasted with an invisible character crashed the app.
- After Android restarted the accessibility service, the confirmation card and the floating pill never appeared again, and every request that needed approval was cancelled silently.
- When the model asked for several steps at once, it was answered after the first one and repeated the rest: 7 × 8 became 448. Results of one batch are now sent together, with the newest picture only.
- An app reopened with old input mixed it into the new task. The old input is now reported and cleared first, and what a field really shows is part of every result.
- Typing could erase the text you had copied. On Android 13+ SkyPilot types without the clipboard.
- A scheduled automation was lost when a session was still open. It now runs inside an idle session and waits for a busy one.
- Opening Settings returned to the page left open last instead of the main page.
- With the keyboard open, the model saw it squashed with the app showing through, and could press a letter key instead of the app's button.
- The aim circle was drawn below the control being tapped, "Waiting for your confirmation" stayed after approval, and the step counter never restarted.

### Changed
- Wi-Fi, Bluetooth, auto-rotate, Do Not Disturb, airplane mode and battery saver: SkyPilot knows the current state and flips the right quick settings tile once, instead of searching for it. It sets the brightness the same way.
- After a touch, SkyPilot waits until the screen has come to rest instead of a fixed time.
- Opening an app takes about 2 seconds instead of 8 on a phone with many apps.
- The default thinking level is Minimal, the one that runs tools reliably on the free Gemini tier.

## [3.5.0] - 2026-12-21

### Added
- **Multi-Provider AI Architecture:** Unified support for **Google Gemini Live** (`gemini-live-1`, `gemini-live-duplex-1`, `gemini-4-live`), **OpenAI Realtime WebSocket** (`gpt-realtime`, `gpt-realtime-mini` with real-time 16 kHz → 24 kHz PCM resampling and rolling 2-frame image pruning), **Anthropic Claude Vision** (`claude-sonnet-4-6`, `claude-haiku-4-5`), **OpenRouter**, and **Local / Custom OpenAI-compatible servers** (**Ollama**, **LM Studio**, **vLLM**, **Groq**, **DeepSeek**).
- **Universal Local Lock Screen Unlock:** Supports **Swipe**, **PIN (4–16 digits)**, **Alphanumeric Password**, and **3×3 Pattern Lock** (interactive Pattern Pad UI), gated by `BiometricPrompt`, verified strictly against `com.android.systemui`, with hardware `KeyEvent` injection, `CharArray` memory zeroization, and a hard 2-failure lockout fuse.
- **0ms Local Instant Commands & Spoken Stop-Word:** Offline local execution for common device controls and instant emergency halt without waiting for cloud round-trips.
- **Dynamic Language Sync:** Interface language switching (English, Arabic RTL, French, System) dynamically updates AI system instructions while listening and responding across 70+ spoken languages.
- **Cross-OEM Compatibility Doctor:** Built-in 1-tap configuration guidance for Samsung OneUI, Xiaomi HyperOS/MIUI, OPPO/Realme/OnePlus, Vivo/iQOO, Huawei/Honor, and Google Pixel/AOSP (Android 11–15+).
- **Flight Deck 3.0 UI:** Sculpted AGSL Live Orb with 48-segment VU ring, zero-border layered slate surfaces, WCAG AA contrast verification, and reduced-motion compliance.
- **Release Media & Integrity:** 26s HD Launch Film, 1m51s Narrated Motion-Graphics Walkthrough, and verified `SHA256SUMS.txt` checksums.

### Security
- **23 Red-Team Audit Findings Closed & Verified by 56/56 Automated Unit/Security Tests.**
- **Isolated Hardware Keystore (`StrongBox` / TEE):** Separate AES-256-GCM aliases for API keys (`skypilot_secrets_v2`) and unlock credentials (`skypilot_unlock_v2`) with `allowBackup="false"`.
- **Indirect Prompt-Injection Taint Tracking:** Session tainting after reading external notifications, browsers, clipboard, shared documents, or `open_url`, forcing physical human confirmation before outbound actions.
- **Homoglyph-Hardened Risky-Button Floor:** Unicode NFKC normalization + invisible-character stripping + Cyrillic/Greek confusable folding defeats spoofed payment/send buttons across EN/AR/FR/ES/DE.
- **Multi-Window Privacy Shield:** Automatically blocks screenshots, accessibility text, and notifications whenever banking, crypto, 2FA, password manager, SkyPilot itself, or custom-excluded apps appear in any visible window (including split-screen and PiP).
- **Anti-Tapjacking & Network Hardening:** `FLAG_SECURE`, 1.0s physical hold with `filterTouchesWhenObscured`, header-only API auth, redirect blocking, `SecretRedactor` scrubbing, Shizuku `Binder.getCallingUid()` check, and bounded `call_id` idempotency.
- **CI & Static Analysis:** GitHub Actions Android CI + CodeQL Security Scanning passing with zero alerts.
