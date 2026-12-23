# Contributing to SkyPilot

Thank you for helping make open-source mobile AI automation faster, safer, and accessible on every Android device!

## Local Development Setup

1. Install **JDK 17** and **Android SDK** (API 35 platform + Build-Tools).
2. Clone the repository:
   ```bash
   git clone https://github.com/omarourrami0-droid/skypilot-android.git
   cd skypilot-android
   ```
3. Run unit tests and build debug + release APKs:
   ```bash
   ./gradlew testDebugUnitTest assembleDebug assembleRelease --no-daemon
   ```
4. Install on a connected device:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

## Security & Code Standards
- Safety is enforced in code, never only in the instruction for the model. A change to `SafetyGuard`, `mcp/` or the confirmation needs a test that fails without it.
- Never report success before the screen or the system proves it.
- Every new text needs all three languages. Every new tool needs labels in `AppStrings` and a place in `SafetyGuard`.
- Never use `am force-stop` on the app while testing: Android then switches its accessibility service off.
- **Never commit secrets, API keys, keystores, or personal test data.**
- **Security changes must include unit tests** under `app/src/test/java/com/skypilot/agent/`.
- **All tool schemas** must remain synchronized across `ToolDefinitions` (`toLiveInteractionsToolsJson`, `toBidiToolsJson`, `toOpenAiRealtimeToolsJson`, `toOpenAiChatToolsJson`, `toAnthropicToolsJson`) and `AppStrings`.
- **Keep release R8 builds green** (`assembleRelease`) whenever adding reflection or Binder/Shizuku classes (`app/proguard-rules.pro`).

## Where things are (`app/src/main/java/com/skypilot/agent`)

| Path | What |
|---|---|
| `service/SkyPilotForegroundService.kt` | A live session: connection, tool calls, missions, films |
| `live/TaskDriver.kt` | When a task goes on and when it is over. No Android types, fully tested |
| `live/ToolDefinitions.kt` | All tools and the instruction for the model, one list for every provider |
| `control/PhoneToolExecutor.kt` | Runs a tool and reports what the screen shows afterwards |
| `control/SafetyGuard.kt` | What needs a yes, what is blocked, which apps are hidden |
| `accessibility/` | Reading the screen, gestures, typing |
| `overlay/` | The floating button, the pointer, the confirmation sheet |
| `mcp/` | The server for other AI programs |
| `skills/`, `src/main/assets/skills/` | Skills as Markdown |
| `i18n/` | Every text, in English, Arabic and French |

## Add a skill (no Kotlin needed)
Copy a file in `app/src/main/assets/skills`, change it, and open a pull request. The name in the file must be the file's name. Write what you had to find out yourself: where a button hides, what looks like a result but is not, when to wait. Say on which phone and app version you tried it. `./gradlew testDebugUnitTest` checks the format.

## High-Impact Contribution Areas
- OEM compatibility quirks (`compat/DeviceCompatibility.kt`)
- New 0ms local instant command patterns (`control/InstantCommandRouter.kt`)
- Additional UI translations (`i18n/AppStrings.kt` & `DeckCopy.kt`, `SettingsCopy.kt`)
- New provider adapters implementing `LiveSessionClient`
