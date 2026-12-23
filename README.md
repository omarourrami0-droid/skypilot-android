<p align="center">
  <img src="assets/banner.png" alt="SkyPilot: you talk, it does the tapping" width="100%" />
</p>

<p align="center">
  <b>English</b> · <a href="docs/i18n/README.zh-CN.md">简体中文</a> · <a href="docs/i18n/README.es.md">Español</a> · <a href="docs/i18n/README.fr.md">Français</a> · <a href="docs/i18n/README.ar.md">العربية</a>
</p>

<p align="center">
  <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/latest"><img src="https://img.shields.io/github/v/release/omarourrami0-droid/skypilot-android?style=flat-square&color=D9F63F&labelColor=14181A" alt="Latest release"/></a>
  <a href="https://github.com/omarourrami0-droid/skypilot-android/releases"><img src="https://img.shields.io/github/downloads/omarourrami0-droid/skypilot-android/total?style=flat-square&color=D9F63F&labelColor=14181A" alt="Downloads"/></a>
  <a href="https://github.com/omarourrami0-droid/skypilot-android/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/omarourrami0-droid/skypilot-android/ci.yml?label=tests&style=flat-square&labelColor=14181A" alt="Tests"/></a>
  <img src="https://img.shields.io/badge/Android-11%2B-FF6A1A?style=flat-square&labelColor=14181A" alt="Android 11 or newer"/>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-FF6A1A?style=flat-square&labelColor=14181A" alt="MIT license"/></a>
</p>

**Talk to your Android phone and it does the tapping.** SkyPilot hears you, looks at your screen, and works inside the apps you already have. It is free and open source. You need no PC, no root, no account and no ChatGPT Pro plan: a free Gemini API key is enough to start.

> *"Tell Mina I'm ten minutes late."*
> *"Every weekday at eight, read me my notifications."*
> *"Find that song on YouTube and play it."*

<table align="center"><tr>
<td width="74%" align="center"><a href="https://github.com/omarourrami0-droid/skypilot-android/releases/latest/download/SkyPilot-film.mp4"><img src="assets/film.gif" alt="A short preview of the SkyPilot film" width="100%" /></a><br /><sub><a href="https://github.com/omarourrami0-droid/skypilot-android/releases/latest/download/SkyPilot-film.mp4">Watch the whole film with sound (84 seconds)</a></sub></td>
<td width="26%" align="center"><img src="assets/phone.gif" alt="A real task on a real phone: SkyPilot starts the stopwatch, stops it after three seconds and resets it" width="100%" /><br /><sub>A real phone, filmed by the app itself</sub></td>
</tr></table>

<p align="center"><a href="https://github.com/omarourrami0-droid/skypilot-android/releases/latest"><b>Download the APK</b></a> · <a href="#install">Install</a> · <a href="#use-your-phone-from-claude-code-or-cursor">Use it from Claude Code</a> · <a href="#skills">Write a skill</a></p>

## Know this first

- **It uses Android's Accessibility permission.** That is strong access: it can read the screen and press buttons. The code is here for you to check.
- **Your screen and voice go to the AI provider you choose** while a session is running, and nowhere else. There is no SkyPilot server. With Ollama, LM Studio or vLLM on your own computer, they stay in your network.
- **Free keys have limits.** Google allows about 20 requests a day for Gemini Live 1 on its free tier. When they are used up, SkyPilot continues with Gemini 4 Live by itself.
- **Play Protect blocks apps like this one** when they are installed from a browser. [How to install it anyway](#install).

## What it does

| | |
|---|---|
| **Works in real apps** | It taps, types, scrolls and searches in the apps on your phone, and it sees the same screen as you, keyboard included. |
| **Finishes, then stops** | A task ends only when the result is on the screen. With a Gemini model, a second model that did not do the work checks the final picture. After that, SkyPilot may only look at your phone until you ask for something new. |
| **Asks before it sends** | It shows the real name and number, and waits. "Don't send it" is never taken for a yes. You choose how often it asks. |
| **Films every task** | You can watch what it did, from your first word to the result. The film stays on your phone, and banking and password apps are never filmed. |
| **Repeats** | "Every day at 7:30…" or "when a message contains 'urgent'…". You approve each automation once and can pause it. |
| **Gives the phone back** | Say "stop", press the round button, or take over, do a step yourself, and let it carry on. |
| **Stays out of the way** | A small round button instead of a bar. It lets SkyPilot's own touches pass through, and you can hide it completely. |
| **Shows you how** | Ask "where do I change this?" and the pointer shows you the place instead of pressing it. |
| **Learns your apps** | [Skills](#skills) are short text files that explain an app. Six come with it, and you can write your own. |
| **Works for your computer too** | Claude Code, Cursor and other AI programs can [use your phone](#use-your-phone-from-claude-code-or-cursor) through SkyPilot. |
| **Speaks your language** | Talk in the language you like. The app itself is in English, Arabic and French. |

## Install

1. Download the APK from [the latest release](https://github.com/omarourrami0-droid/skypilot-android/releases/latest), or add this repository to [Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/omarourrami0-droid/skypilot-android) to get updates.
2. Get a free key in [Google AI Studio](https://aistudio.google.com/apikey).
3. Open SkyPilot. It guides you through the key, the permissions and a first task.

<details>
<summary><b>"App blocked to protect your device"</b></summary>

Play Protect blocks apps that use Accessibility when they come from a browser. First check the file against `SHA256SUMS.txt` in the release. Then either install it from a computer with `adb install`, or open **Play Store → your picture → Play Protect → ⚙**, turn **Scan apps** off, install, and **turn it back on right away**.
</details>

<details>
<summary><b>The Accessibility switch is grey (Android 13 and newer)</b></summary>

Open **Settings → Apps → SkyPilot → ⋮ → Allow restricted settings**, then try again.
</details>

<details>
<summary><b>It stops when the screen is off, on Xiaomi, OPPO, Vivo, Huawei or Samsung</b></summary>

These phones close background apps. **SkyPilot → Settings → Phone access** opens the right page for your phone.
</details>

## Choose a model

| Provider | Voice | You need |
|---|---|---|
| **Gemini Live 1**, Gemini 4 Live | live, both ways | a free or paid key |
| **OpenAI Realtime** | live, both ways | a paid key |
| **Claude**, **OpenRouter** | your phone's own speech | a paid key |
| **Ollama, LM Studio, vLLM** | your phone's own speech | a computer in your network and a model that can see pictures |

I test with Gemini on a Galaxy A25. Reports about other phones and providers are very welcome.

## Use your phone from Claude Code or Cursor

SkyPilot has an MCP server on the phone. It is off until you switch it on under **Settings → Use from a computer**. The page shows the two commands with your own token:

```bash
adb forward tcp:8765 tcp:8765
claude mcp add --transport http phone http://127.0.0.1:8765/mcp --header "Authorization: Bearer YOUR_TOKEN"
```

Then ask, for example: *"Open my app on the phone, go through the sign-up, and tell me where the layout breaks."*

It has 19 tools for looking and touching. It has none for notifications, contacts, the clipboard, messages, calls, shell or unlocking. Sending and calling wait for your yes on the phone, and banking and password apps stay hidden. Details: [docs/MCP.md](docs/MCP.md).

## Skills

A skill is a Markdown file that tells SkyPilot how an app works:

```markdown
---
name: my-podcasts
description: Find an episode and play it
app: com.example.podcasts
---
- New episodes are under "Inbox", not on the home page.
- Tap the round arrow to play. The three dots only open the menu.
```

Add it under **Settings → Skills**. To share it with everybody, put it into [`app/src/main/assets/skills`](app/src/main/assets/skills) and open a pull request. You need no Kotlin for that. A skill is only advice: it cannot add tools or skip a question.

### Skills wanted

These apps don't have a skill yet. Each one is a small Markdown file, no Kotlin needed:

- [ ] Telegram ([#13](https://github.com/omarourrami0-droid/skypilot-android/issues/13))
- [ ] Spotify ([#14](https://github.com/omarourrami0-droid/skypilot-android/issues/14))
- [ ] Gmail ([#15](https://github.com/omarourrami0-droid/skypilot-android/issues/15))
- [ ] Google Calendar ([#16](https://github.com/omarourrami0-droid/skypilot-android/issues/16))
- [ ] Chrome ([#17](https://github.com/omarourrami0-droid/skypilot-android/issues/17))

Using an app that isn't listed? Write a skill for it and open a pull request.

## Phones that work

People have used SkyPilot on these phones. Tried it on yours? [Tell us in this issue](https://github.com/omarourrami0-droid/skypilot-android/issues/12) and it goes in the list with your name.

| Phone | Android | Model used | Added by |
|---|---|---|---|
| Samsung Galaxy A25 | ? | Gemini | @omarourrami0-droid |

## How a task runs

```mermaid
flowchart LR
    U["You ask"] --> L["Look: screen text + picture,<br/>every control numbered"]
    L --> G{"Guard<br/>(in code, not in the prompt)"}
    G -- "sends, calls, deletes" --> Y["You say yes or no"]
    Y --> D
    G -- "harmless" --> D["Do one step"]
    D --> W["Wait until the screen is still,<br/>then look again"]
    W -- "not finished" --> L
    W -- "reported as finished" --> J{"Second check of<br/>the final screen"}
    J -- "something is missing" --> L
    J -- "done" --> S["Stop. Hands off<br/>until you ask again"]
```

- **It does not stop halfway.** If the model ends its turn early, the task goes back to it with a fresh picture. If one route fails, it has to take another.
- **It does not run forever.** Each task has a limit of 60 steps and 12 minutes, and repeated or circling actions are stopped earlier.
- **It types exactly your words.** After typing, the field is read again and has to match.

## Safety

- After it has read a web page, a notification or a document, nothing is sent and nobody is called without your yes, whatever that text says and however much you trust it.
- Banking, crypto, authenticator and password apps are hidden from the model and from the films. You can add other apps.
- Keys are encrypted with the Android Keystore. There are no ads, no analytics and no account.
- Deleting, paying and shell commands need a finger on the screen. Voice is not enough.

The full threat model is in [SECURITY.md](SECURITY.md), and everything that leaves the phone is in [PRIVACY.md](PRIVACY.md).

## Compared with others

Checked in December 2026. Please open an issue if something has changed.

| | SkyPilot | Skydive | Joyride | Pinky |
|---|---|---|---|---|
| Runs on | Android phone | Mac | Android phone | computer that controls a phone |
| You need | any supported key, free Gemini included | a higher ChatGPT plan | ChatGPT Pro | your own agent |
| Live voice | yes | yes | yes | no |
| Automations | time and notification | not checked | not checked | yes |
| Films each task | yes | not checked | not checked | yes |

**What others do better today:** Pinky, [Mika](https://github.com/wangzan101/Mika) and ClosePaw can work on a hidden second screen while you use your phone. OpenDroid has a wake word and a model that runs on the phone. [OpenPhoneUse](https://github.com/joungminsung/OpenPhoneUse) can start a task at a place and has published a larger benchmark.

## Build it

```bash
git clone https://github.com/omarourrami0-droid/skypilot-android.git
cd skypilot-android
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

[`tools/phone-test`](tools/phone-test) runs a task on a real phone and records the screen, what the model saw, what was said and every step, side by side. If you report a bug, that report helps most. `bench.py` runs a fixed list of tasks and lets the phone's own settings decide whether each one worked.

## Help

Bugs, odd phones and ideas: [open an issue](https://github.com/omarourrami0-droid/skypilot-android/issues). Code: [CONTRIBUTING.md](CONTRIBUTING.md). Security problems: please report them privately, as described in [SECURITY.md](SECURITY.md).

If SkyPilot saved you some tapping, a star helps other people find it.

[MIT](LICENSE) · The font is [Readex Pro](licenses/ReadexPro-OFL.txt) (OFL).
