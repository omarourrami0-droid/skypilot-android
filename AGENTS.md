# For AI coding agents

SkyPilot is an Android app (Kotlin, Compose, minSdk 30) that lets a model use the phone through the accessibility service.

## Commands

```bash
./gradlew testDebugUnitTest          # all unit tests; run them after every change
./gradlew assembleDebug              # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease            # R8 build; run it after touching reflection, Binder or proguard-rules.pro
python -X utf8 tools/phone-test/bench.py    # real tasks on a connected phone (debug build)
```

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

## Rules

- Safety is enforced in code, never only in the instruction for the model. A change to `SafetyGuard`, `mcp/` or the confirmation needs a test that fails without it.
- Never report success before the screen or the system proves it.
- Every new text needs all three languages. Every new tool needs labels in `AppStrings` and a place in `SafetyGuard`.
- Never commit keys, keystores or anything from `test-recordings/`.
- Never use `am force-stop` on the app while testing: Android then switches its accessibility service off.
