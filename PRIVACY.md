# Privacy Policy & Data Egress Disclosure

SkyPilot is open-source, self-brought-key software with **zero SkyPilot backend servers, zero telemetry, zero ads, and zero analytics**.

## What Stays Strictly On Your Device
- **API Keys & Endpoints:** Stored locally, encrypted with AES-256-GCM in hardware-backed Android Keystore (StrongBox/TEE). Never exported or backed up to Google Drive.
- **Optional Lock Screen Credential (PIN / Password / 3×3 Pattern):** Stored under an isolated Android Keystore alias (`skypilot_unlock_v2`). Never transmitted to any AI model or third party.
- **Mission History, Routines & Thumbnails:** Stored locally encrypted on-device and pruned automatically.
- **Ways that worked:** After a task that was proved to be done, the names of the buttons that led there are stored encrypted on-device (at most 24 ways). Nothing is stored from tasks in which something was typed, sent, called or read from the web. **Settings → Memory** shows how many there are and deletes them.
- **Films of your tasks:** Pictures of the screen while SkyPilot works, with your words and its steps. They stay in the app's private storage (400 MB at most, oldest deleted first), are never uploaded, and leave out Privacy-Shielded apps and password fields. Turn them off under **Settings → Privacy**, or delete them with the task.
- **Privacy-Shielded Apps:** Banking apps, crypto wallets, 2FA authenticators, password managers, SkyPilot itself, and any custom packages you exclude are automatically blocked from screen capture, accessibility text extraction, and notification reading.

## What Leaves Your Device (Directly to Your Chosen AI Provider)
When you start an active live session (after accepting the in-app disclosure modal), SkyPilot communicates **directly** with the AI provider you selected in Settings:
- **Voice audio / text commands** you speak or type during an active session.
- **Redacted screen frames & UI snapshots** (password/OTP boxes masked; Privacy-Shielded apps excluded) while Vision is toggled ON.
- **With a Gemini key, the final picture of a task** is also sent to a second Gemini model of the same provider, which checks whether the task is done.
- **With a Gemini key, longer requests are also sent to other Gemini models of the same provider,** which plan the work and help when it is stuck. A plan gets only your words and today's date. Help gets your words, the steps done, SkyPilot's notes for the task and its last three pictures of the screen, with the same parts hidden as before.
- **A file you ask SkyPilot to read** is picked in Android's file picker. Text, Word files and archives are read on the phone; the parts needed for the answer go to your chosen model. A PDF or a picture is sent to a Gemini model with your question.
- **When you ask for a count or a sum,** the screens of that task (at most the last twelve, words and pictures, with the same parts hidden as before) are sent once or twice to up to three other Gemini models of the same provider, which work the answer out a second time. They are kept in memory only, until the next task.
- **Optional encrypted memory notes** — included in the session prompt only if **Include Memory Notes in AI Context** is enabled (can be turned OFF in Settings).
- **Ways that worked** — included in the session prompt under the same switch as memory notes.

- **If you switch on "Use from a computer",** the AI program on that computer gets the screen (with the same protected apps and fields left out) and passes it on to its own provider. It is off by default and does not start again by itself.

## 100% Local / Offline Mode
Select **Local / Custom (Ollama · LM Studio · vLLM)** in the Model Picker and point SkyPilot to your own local or LAN server (`http://127.0.0.1:11434/v1` or `http://192.168.x.x:...`) so **zero bytes ever leave your local network**.

## Instant User Control
- Toggle **Vision** or **Microphone** off at any moment from the floating button, the app, or the notification.
- Stop the entire session immediately with the **Stop** button, the notification **Stop** button, or by saying **"Stop" / "توقف" / "Arrête"**.
