# Tests on a real phone

These need a debug build on a phone that is connected with adb, and Python with numpy, Pillow and ffmpeg on the computer.
None of them starts while somebody touches the phone or while a SkyPilot session is running.

| Script | What it does |
|---|---|
| `record_test.py NAME --say "…"` | Runs one task and records the screen, what the model saw, what was said and every step, side by side, with a report. |
| `bench.py` | Runs a fixed list of harmless tasks. The phone's own state decides whether a task succeeded, not what SkyPilot says. It also counts touches after the goal was reached. Settings are put back. |
| `timing.py` | Presses Start and Stop of a stopwatch through the app's own MCP server, without a model, and reads what the stopwatch shows. |
| `pull_films.py` | Copies the films the app made of your own tasks, and prints what happened in each. |

Everything is written to `test-recordings/`, which is not in the repository: it shows the phone's screen and notifications.
