# Security Policy & Threat Model

SkyPilot operates with high Android privileges (`AccessibilityService`, `NotificationListenerService`, and optional `Shizuku`). Security is enforced **in compiled Kotlin code**, never delegated purely to LLM prompt instructions.

## Defense-in-Depth Architecture

| Threat Vector | Code-Enforced Mitigation |
|---|---|
| **Indirect Prompt Injection** (malicious instructions inside SMS, WhatsApp, notifications, web pages, clipboard, or shared PDFs) | `SafetyGuard` tracks an untrusted-taint flag (`read_notifications`, `read_document`, `open_url`, `get_clipboard`, or any screen inspection inside a browser). While tainted, outbound tools (`whatsapp_send`, `send_sms`, `make_call`, `reply_notification`, `share_screenshot`) and privileged actions require explicit confirmation even in `FULL_AUTHORITY`. Taint only clears on a deliberate owner command while idle/listening. |
| **Homoglyph / Invisible-Char Button Spoofing** (`"Ѕеnd"`, `"Рау"`, zero-width joiners) | `UiTreeExtractor.foldConfusables()` applies Unicode NFKC normalization, strips format characters (`\p{Cf}`), and folds Cyrillic/Greek confusables before evaluating `SafetyGuard.evaluateTapTarget()` on `tap_element`, `tap_text`, `tap`, `double_tap`, and `long_press`. |
| **Financial, 2FA & Password Manager Exposure** (including Split-Screen / PiP) | `SafetyGuard.isPrivacyShieldedPackage()` checks **all visible windows** (`getAllVisibleAppPackages()`), suppressing screenshots, accessibility trees, and notifications for banking apps, crypto wallets, 2FA authenticators, password managers, SkyPilot itself, and user-excluded packages. |
| **Password & OTP Leakage** | Password fields and OTP notifications are redacted before frames/text leave the device. Password typing never falls back to the Android clipboard. `MainActivity` and confirmation overlays set `FLAG_SECURE`. |
| **API Key & Credential Storage** | All provider keys, custom instructions, personal memory notes, mission logs, and optional unlock credentials are encrypted via AES-256-GCM inside **Android Keystore (StrongBox when available, TEE fallback)** using isolated key aliases (`skypilot_secrets_v2` and `skypilot_unlock_v2`). Cloud backup and device-to-device transfer are disabled (`allowBackup="false"`, `data_extraction_rules.xml`). |
| **Network Secret Exposure & Redirect Leaks** | `SecureHttpClient` enforces modern TLS (`RESTRICTED_TLS` / `MODERN_TLS`), disables all HTTP/SSL redirects so `Authorization`, `x-goog-api-key`, and `x-api-key` headers are never forwarded, passes all keys strictly via headers (never URL query strings), and blocks cleartext HTTP/WS for remote hosts (permitted only for loopback/RFC1918 local servers). `SecretRedactor` scrubs keys, Bearer tokens, JWTs, and URL paths from all errors and logs. |
| **Tapjacking & Audio-Replay Approval** | Confirmation overlays enable `filterTouchesWhenObscured = true`, reject `FLAG_WINDOW_IS_OBSCURED` / `FLAG_WINDOW_IS_PARTIALLY_OBSCURED`, and disable voice confirmation for destructive/financial/shell actions — requiring a physical 1.0-second uninterrupted touch hold. |
| **Local IPC & Binder Surface** | `SkyPilotImeService` uses strictly in-process invocation (no BroadcastReceiver). `ShizukuUserService` validates `Binder.getCallingUid()` against SkyPilot's own package UID. `MainActivity` rejects external API key / auto-start intent extras and validates shared `content://` MIME types with a 12 MB streaming cap. |
| **Lock Screen Protection** | Optional local unlock (Swipe / PIN / Password / 3×3 Pattern) is biometric-gated to configure/test, verifies `com.android.systemui` exclusively before entering digits/patterns, uses hardware `KeyEvent` injection (never shell `input text`), wipes in-memory `CharArray`s after use, and locks out automatically after 2 consecutive failures. |
| **Computer access (MCP)** | Off by default and never restarted by the system. Listens on `127.0.0.1` only, needs a 192-bit token compared in constant time, refuses any request with an `Origin` header or a foreign `Host`. Allow-list of 20 tools without shell, unlock, notifications, contacts, clipboard, messages and calls. Its input always counts as untrusted, so outbound taps need the owner's yes even at the highest trust level. |
| **Skills** | Plain text without rights: they add no tools and cannot skip a confirmation. Added skills stay off until the owner switches them on, with the full text on the same page. |

## Supported Versions

Only the latest release on the `main` branch receives security updates.

## Reporting a Vulnerability

Please **do not** open a public GitHub issue for security vulnerabilities.

1. Use **GitHub Security Advisories** ("Report a vulnerability" under the repository's **Security** tab), OR
2. Email the maintainer via the contact listed on the GitHub profile with reproduction steps, affected Android API level, and proof of concept.

We aim to acknowledge reports within 48 hours and release a verified fix promptly with credit to the reporter.
