<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/skypilot-banner-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="assets/skypilot-banner-light.svg" />
    <img alt="SkyPilot — Open-Source Android AI Phone Pilot" src="assets/skypilot-banner-dark.svg" width="100%" />
  </picture>
</p>

<p align="center">
  <b>English</b> &nbsp;·&nbsp;
  <a href="docs/i18n/README.zh-CN.md">简体中文</a> &nbsp;·&nbsp;
  <a href="docs/i18n/README.es.md">Español</a> &nbsp;·&nbsp;
  <a href="docs/i18n/README.fr.md">Français</a> &nbsp;·&nbsp;
  <a href="docs/i18n/README.ar.md">العربية</a>
</p>

<p align="center">
  <a href="https://omarourrami0-droid.github.io/skypilot-android/"><img src="https://img.shields.io/badge/Website-Live%20Landing%20Page-10B981?style=flat-square&logo=githubpages&logoColor=white" alt="Website"/></a>
  <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/latest"><img src="https://img.shields.io/github/v/release/omarourrami0-droid/skypilot-android?style=flat-square&color=38BDF8" alt="Latest Release"/></a>
  <a href="https://github.com/omarourrami0-droid/skypilot-android/releases"><img src="https://img.shields.io/github/downloads/omarourrami0-droid/skypilot-android/total?style=flat-square&color=7F52FF" alt="Downloads"/></a>
  <a href="https://github.com/omarourrami0-droid/skypilot-android/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/omarourrami0-droid/skypilot-android/ci.yml?label=CI%20%26%20Tests&style=flat-square" alt="CI Status"/></a>
  <a href="https://github.com/omarourrami0-droid/skypilot-android/actions/workflows/codeql.yml"><img src="https://img.shields.io/github/actions/workflow/status/omarourrami0-droid/skypilot-android/codeql.yml?label=CodeQL%20Security&style=flat-square" alt="CodeQL"/></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-10B981?style=flat-square" alt="MIT License"/></a>
  <img src="https://img.shields.io/badge/Android-11%E2%80%9315%2B-38BDF8?style=flat-square" alt="Android 11-15+"/>
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square" alt="Kotlin & Jetpack Compose"/>
  <img src="https://img.shields.io/badge/Zero%20Backend-BYOK%20%2B%20Local%20Ollama-F59E0B?style=flat-square" alt="BYOK + Local"/>
</p>

---

**SkyPilot** is an open-source, privacy-hardened, **Skydive-class AI pilot that runs 100% natively on your Android phone** — no tethered PC, no cloud relay servers, no vendor lock-in. Speak naturally in **any language** (English, Spanish, French, Chinese, Arabic, and 70+ languages), stream your live redacted screen, and let SkyPilot execute verified multi-step workflows across any app with **code-enforced security**.

<p align="center">
  <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Launch-Film.mp4">
    <img src="assets/skypilot-demo.gif" alt="SkyPilot v3.5 Launch Film Preview" width="88%" />
  </a>
  <br />
  <sub>
    <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Launch-Film.mp4"><b>Watch the 26s HD Launch Film (MP4)</b></a>
    &nbsp;·&nbsp;
    <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Explainer-Full.mp4"><b>Watch the Full 1m51s Narrated Walkthrough Explainer (MP4)</b></a>
  </sub>
</p>

---

## Why SkyPilot Beats Closed & PC-Tethered Agents

| Capability | **SkyPilot (This Repo)** | ChatGPT Skydive | Freefall | DroidRun / Open-AutoGLM |
|---|:---:|:---:|:---:|:---:|
| **Runs 100% On-Device (No PC Required)** | **Yes (Native Android APK)** | Closed / Waitlist | No (macOS/PC) | PC ADB Required |
| **Multi-Provider AI Support** | **Gemini Live · OpenAI Realtime · Claude · OpenRouter · Local Ollama/vLLM** | OpenAI only | OpenAI / Claude / Local | Limited REST |
| **Real-Time Bidirectional Voice + Vision** | **Yes (Gemini Live + OpenAI Realtime WebSocket)** | Yes | Desktop only | Text / Turn-based |
| **Code-Enforced Security Fortress** | **Taint Tracking + Homoglyph Floor + Split-Screen Privacy Shield + StrongBox Keystore** | Closed | Desktop Gate | Basic |
| **0ms Local Instant Commands + Spoken Stop-Word** | **Yes (Multilingual: EN / ES / FR / AR)** | No | Desktop EN | No |
| **Universal Lock Screen (Swipe · PIN · Password · 3×3 Pattern)** | **Yes (Hardware Keystore + 2-Fail Fuse)** | No | No | No |
| **Fast Input Mode (Shizuku Optional)** | **Sub-25ms `InputManagerGlobal` (works without Shizuku too)** | N/A | N/A | ADB Shell |
| **Open-Source License** | **MIT (Zero Telemetry)** | Proprietary | MIT | Apache/MIT |

---

## Architecture

```mermaid
flowchart LR
    U["Voice + Redacted Screen\n(16kHz PCM + Set-of-Marks JPEG)"] --> IR{"0ms Local Instant Router\n& Spoken Stop-Word"}
    IR -- "Simple local cmd" --> SG
    IR -- "Complex task" --> MP["Multi-Provider Engine\nGemini Live · OpenAI Realtime\nClaude · OpenRouter · Ollama"]
    MP --> SG["Code-Enforced SafetyGuard\n• 4-Tier Trust Dial\n• Prompt-Injection Taint\n• Homoglyph Button Floor\n• Split-Screen Privacy Shield"]
    SG -- "Sensitive / Tainted" --> HUD["Anti-Tapjacking HUD Card\n(FLAG_SECURE + 1.0s Physical Hold)"]
    SG -- "Approved" --> EX["39-Tool Executor\n(Accessibility + Optional Shizuku)"]
    HUD -- "Owner Hold" --> EX
    EX --> V["Fresh Annotated Screenshot\n+ Diff Payload Verification"]
    V --> MP
```

---

## Key Features

### 1. Any AI Provider — Real-Time Cloud or 100% Local
Switch providers seamlessly from the **Model Picker**:
- **Google Gemini Live:** `gemini-live-1`, `gemini-live-duplex-1`, and `gemini-4-live` (header-only auth, `BidiGenerateContent` & Live Interactions, session resumption).
- **OpenAI Realtime WebSocket:** `gpt-realtime` & `gpt-realtime-mini` with built-in 16→24 kHz PCM resampler and rolling 2-frame `input_image` context pruning.
- **Anthropic Claude Vision:** `claude-sonnet-4-6` & `claude-haiku-4-5` via native Messages API + managed on-device STT/TTS voice loop.
- **OpenRouter:** Any vision model (`anthropic/claude-sonnet-4.6`, `openai/gpt-4o`, `qwen/qwen2.5-vl-72b-instruct`, etc.) with one key.
- **Local / Custom Server (100% Offline Privacy):** Point to **Ollama**, **LM Studio**, **vLLM**, **Groq**, or **DeepSeek** — cleartext HTTP is allowed strictly for loopback & private LAN hosts.

### 2. Dynamic Language Sync (Settings + Live Speech)
- Changing the interface language (**English**, **Arabic RTL**, **French**, or **System**) dynamically updates the AI system prompt and plan labels.
- Simultaneously listens across **any language or dialect** (English, Spanish, French, Chinese, Arabic, German, and 70+ more) and responds immediately in the exact language you speak — even switching mid-conversation.

### 3. Security Fortress (Code-Enforced, Red-Teamed)
Read the full threat model in [SECURITY.md](SECURITY.md) and egress disclosure in [PRIVACY.md](PRIVACY.md):
- **4-Tier Biometric Trust Dial:** `Read-Only` · `Interactive` · `Autonomous` · `Full Authority` (fails closed on biometric errors).
- **Indirect Prompt-Injection Taint Tracking:** Reading notifications, browsers, clipboard, shared PDFs, or `open_url` taints the session so outbound actions (`whatsapp_send`, `send_sms`, `make_call`, `reply_notification`, `share_screenshot`) always demand human confirmation.
- **Homoglyph-Hardened Risky-Button Floor:** Unicode NFKC + invisible-character stripping + Cyrillic/Greek confusable folding defeats `"Ѕеnd"` / `"Рау"` spoofed buttons across EN/AR/FR/ES/DE.
- **Multi-Window Privacy Shield:** Automatically suppresses screenshots, accessibility text, and notifications whenever banking, crypto, 2FA authenticators, password managers, SkyPilot itself, or custom-excluded apps appear in **any** visible window (including split-screen & PiP).
- **Hardware Keystore Isolation:** AES-256-GCM encryption via StrongBox (with TEE fallback), isolated aliases for API keys vs. unlock credentials, `allowBackup="false"`, `FLAG_SECURE`, anti-tapjacking touch filtering, and `SecretRedactor` scrubbing across all logs and errors.
- **Idempotent Tool Execution:** Bounded `call_id` deduplication prevents duplicate actions across WebSocket reconnects.

### 4. Universal Lock Screen Support
Optional owner-configured local unlock supporting **Swipe**, **PIN (4–16 digits)**, **Alphanumeric Password**, and **3×3 Pattern Lock** (interactive Pattern Pad UI):
- Biometric-gated setup & testing; strictly verifies `com.android.systemui` before inputting.
- Hardware `KeyEvent` injection (never shell `input text`), `CharArray` memory zeroization, and a **hard 2-failure auto-lockout fuse**.

### 5. Broad Cross-OEM Android Compatibility (Android 11–15+)
Works **out of the box with AccessibilityService alone** on any Android 11+ device, with **optional Shizuku** for sub-25ms `InputManagerGlobal` injection and direct radio toggles. Includes a built-in **OEM Compatibility Doctor** for:

| OEM / ROM | Built-In Compatibility Guidance & 1-Tap Deep Link |
|---|---|
| **Samsung OneUI** | Unrestricted Battery + Sleeping Apps exclusion + Android 13+ Restricted Settings |
| **Xiaomi HyperOS / MIUI** | Autostart + Background Pop-up Windows + USB Debugging (Security Settings) |
| **OPPO / Realme / OnePlus** | Auto-Launch + Disable Permission Monitoring |
| **Vivo / iQOO** | High Background Power + iManager Whitelist |
| **Huawei / Honor** | Manual App Launch (Auto-launch + Run in background) |
| **Google Pixel / AOSP** | Standard Accessibility + Android 13+ Restricted Settings |

### 6. 39 Precision Phone Tools & 0ms Instant Commands
- **Precision Vision:** `see_screen`, `read_screen_text`, `tap_text` (zero ID-drift bilingual search), `tap_element` (epoch + `expected_label` self-healing), `tap`, `double_tap`, `long_press`, `swipe`, `scroll`, `type_text` (4-level Arabic/Unicode ladder), `press_key`.
- **Direct Fast-Paths:** `whatsapp_send`, `resolve_contact`, `toggle_setting`, `navigate_to`, `play_media`, `calendar_add`, `share_screenshot`, `read_document`, `open_settings_page`, `open_app`, `list_apps`, `open_url`, `wake_and_unlock`, `device_status`, `device_control`, `make_call`, `send_sms`, `set_alarm`, `set_timer`, `read_notifications`, `reply_notification`, `run_shell`, `force_stop_app`, `wait_seconds`, `remember_note`, `recall_notes`, `update_plan`.
- **0ms Local Instant Commands:** Simple commands (`back`, `home`, `turn off wifi`, `flashlight on`, `battery`, `volume up`) execute instantaneously on-device without waiting for cloud round-trips.

---

## Quick Start

### Download Prebuilt APK (Verified)
Grab the latest release binary directly from [GitHub Releases](https://github.com/omarourrami0-droid/skypilot-android/releases/latest) (see [CHANGELOG.md](CHANGELOG.md) for release notes) or track automatic updates with **Obtainium**:

<p align="left">
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/omarourrami0-droid/skypilot-android">
    <img src="https://img.shields.io/badge/Get%20it%20on-Obtainium-7C3AED?style=for-the-badge&logo=android&logoColor=white" alt="Get it on Obtainium" height="36" />
  </a>
</p>

Verify cryptographic integrity against `SHA256SUMS.txt`:

```bash
curl -LO https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5.0-android.apk
curl -LO https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SHA256SUMS.txt
sha256sum --ignore-missing -c SHA256SUMS.txt
```

### Build & Run from Source

```bash
git clone https://github.com/omarourrami0-droid/skypilot-android.git
cd skypilot-android

# Run the full unit & security test suite
./gradlew testDebugUnitTest

# Build Debug APK (or assembleRelease for R8-minified build)
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### In-App Setup (60 Seconds)
1. Open **SkyPilot → Settings (Authority tab)**.
2. Choose your AI provider (**Gemini**, **OpenAI**, **Claude**, **OpenRouter**, or **Local Ollama**) and save your key in the Hardware Keystore vault.
3. Enable **Accessibility Service** and **Microphone** (plus optional **Shizuku** for turbo input).
4. Tap the **Flight Deck Orb** and speak naturally!

---

## Contributing & Security
- Found a bug or OEM quirk? Open an issue via our [templates](.github/ISSUE_TEMPLATE).
- Want to contribute? See [CONTRIBUTING.md](CONTRIBUTING.md).
- Found a security vulnerability? Please report privately per [SECURITY.md](SECURITY.md).

## Star History

<p align="center">
  <a href="https://star-history.com/#omarourrami0-droid/skypilot-android&Date">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=omarourrami0-droid/skypilot-android&type=Date&theme=dark" />
      <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=omarourrami0-droid/skypilot-android&type=Date" />
      <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=omarourrami0-droid/skypilot-android&type=Date" width="82%" />
    </picture>
  </a>
</p>

## License
Released under the [MIT License](LICENSE). Built by [Omar Ourrami](https://github.com/omarourrami0-droid).
