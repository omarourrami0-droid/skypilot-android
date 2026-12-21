# Changelog

All notable changes to **SkyPilot** are documented in this file.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and [Semantic Versioning](https://semver.org/).

## [3.5.0] - 2026-12-21

### Added
- **Multi-Provider AI Architecture:** Unified support for **Google Gemini Live** (`gemini-live-1`, `gemini-live-duplex-1`, `gemini-4-live`), **OpenAI Realtime WebSocket** (`gpt-realtime`, `gpt-realtime-mini` with real-time 16 kHz → 24 kHz PCM resampling and rolling 2-frame image pruning), **Anthropic Claude Vision** (`claude-sonnet-4-6`, `claude-haiku-4-5`), **OpenRouter**, and **Local / Custom OpenAI-compatible servers** (**Ollama**, **LM Studio**, **vLLM**, **Groq**, **DeepSeek**).
- **Universal Local Lock Screen Unlock:** Supports **Swipe**, **PIN (4–16 digits)**, **Alphanumeric Password**, and **3×3 Pattern Lock** (interactive Pattern Pad UI), gated by `BiometricPrompt`, verified strictly against `com.android.systemui`, with hardware `KeyEvent` injection, `CharArray` memory zeroization, and a hard 2-failure lockout fuse.
- **0ms Local Instant Commands & Spoken Stop-Word:** Offline local execution for common device controls and instant emergency halt without waiting for cloud round-trips.
- **Dynamic Language Sync:** Interface language switching (English, Arabic RTL, French, System) dynamically updates AI system instructions while listening and responding across 70+ spoken languages.
- **Cross-OEM Compatibility Doctor:** Built-in 1-tap configuration guidance for Samsung OneUI, Xiaomi HyperOS/MIUI, OPPO/Realme/OnePlus, Vivo/iQOO, Huawei/Honor, and Google Pixel/AOSP (Android 11–15+).
- **Flight Deck 3.0 UI (`DESIGN.md`):** Sculpted AGSL Live Orb with 48-segment VU ring, zero-border layered slate surfaces, WCAG AA contrast verification, and reduced-motion compliance.
- **Release Media & Integrity:** 26s HD Launch Film, 1m51s Narrated Motion-Graphics Walkthrough, and verified `SHA256SUMS.txt` checksums.

### Security
- **23 Red-Team Audit Findings Closed & Verified by 56/56 Automated Unit/Security Tests.**
- **Isolated Hardware Keystore (`StrongBox` / TEE):** Separate AES-256-GCM aliases for API keys (`skypilot_secrets_v2`) and unlock credentials (`skypilot_unlock_v2`) with `allowBackup="false"`.
- **Indirect Prompt-Injection Taint Tracking:** Session tainting after reading external notifications, browsers, clipboard, shared documents, or `open_url`, forcing physical human confirmation before outbound actions.
- **Homoglyph-Hardened Risky-Button Floor:** Unicode NFKC normalization + invisible-character stripping + Cyrillic/Greek confusable folding defeats spoofed payment/send buttons across EN/AR/FR/ES/DE.
- **Multi-Window Privacy Shield:** Automatically blocks screenshots, accessibility text, and notifications whenever banking, crypto, 2FA, password manager, SkyPilot itself, or custom-excluded apps appear in any visible window (including split-screen and PiP).
- **Anti-Tapjacking & Network Hardening:** `FLAG_SECURE`, 1.0s physical hold with `filterTouchesWhenObscured`, header-only API auth, redirect blocking, `SecretRedactor` scrubbing, Shizuku `Binder.getCallingUid()` check, and bounded `call_id` idempotency.
- **CI & Static Analysis:** GitHub Actions Android CI + CodeQL Security Scanning passing with zero alerts.
