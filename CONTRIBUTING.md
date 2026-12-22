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
- **Never commit secrets, API keys, keystores, or personal test data.**
- **Security changes must include unit tests** under `app/src/test/java/com/skypilot/agent/`.
- **All tool schemas** must remain synchronized across `ToolDefinitions` (`toLiveInteractionsToolsJson`, `toBidiToolsJson`, `toOpenAiRealtimeToolsJson`, `toOpenAiChatToolsJson`, `toAnthropicToolsJson`) and `AppStrings`.
- **Keep release R8 builds green** (`assembleRelease`) whenever adding reflection or Binder/Shizuku classes (`app/proguard-rules.pro`).

## Add a skill (no Kotlin needed)
Copy a file in `app/src/main/assets/skills`, change it, and open a pull request. The name in the file must be the file's name. Write what you had to find out yourself: where a button hides, what looks like a result but is not, when to wait. Say on which phone and app version you tried it. `./gradlew testDebugUnitTest` checks the format.

## High-Impact Contribution Areas
- OEM compatibility quirks (`compat/DeviceCompatibility.kt`)
- New 0ms local instant command patterns (`control/InstantCommandRouter.kt`)
- Additional UI translations (`i18n/AppStrings.kt` & `DeckCopy.kt`, `SettingsCopy.kt`)
- New provider adapters implementing `LiveSessionClient`
