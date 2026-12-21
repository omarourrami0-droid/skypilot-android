# Privacy Policy & Data Egress Disclosure

SkyPilot is open-source, self-brought-key software with **zero SkyPilot backend servers, zero telemetry, zero ads, and zero analytics**.

## What Stays Strictly On Your Device
- **API Keys & Endpoints:** Stored locally, encrypted with AES-256-GCM in hardware-backed Android Keystore (StrongBox/TEE). Never exported or backed up to Google Drive.
- **Optional Lock Screen Credential (PIN / Password / 3×3 Pattern):** Stored under an isolated Android Keystore alias (`skypilot_unlock_v2`). Never transmitted to any AI model or third party.
- **Mission History, Routines & Thumbnails:** Stored locally encrypted on-device and pruned automatically.
- **Privacy-Shielded Apps:** Banking apps, crypto wallets, 2FA authenticators, password managers, SkyPilot itself, and any custom packages you exclude are automatically blocked from screen capture, accessibility text extraction, and notification reading.

## What Leaves Your Device (Directly to Your Chosen AI Provider)
When you start an active live session (after accepting the in-app disclosure modal), SkyPilot communicates **directly** with the AI provider you selected in Settings:
- **Voice audio / text commands** you speak or type during an active session.
- **Redacted screen frames & UI snapshots** (password/OTP boxes masked; Privacy-Shielded apps excluded) while Vision is toggled ON.
- **Optional encrypted memory notes** — included in the session prompt only if **Include Memory Notes in AI Context** is enabled (can be turned OFF in Settings).

## 100% Local / Offline Mode
Select **Local / Custom (Ollama · LM Studio · vLLM)** in the Model Picker and point SkyPilot to your own local or LAN server (`http://127.0.0.1:11434/v1` or `http://192.168.x.x:...`) so **zero bytes ever leave your local network**.

## Instant User Control
- Toggle **Vision** or **Microphone** off at any moment from the Floating Island, Cockpit, or persistent notification.
- Stop the entire session immediately via the red **Kill Switch**, the notification **Stop** button, or by saying **"Stop" / "توقف" / "Arrête"**.
