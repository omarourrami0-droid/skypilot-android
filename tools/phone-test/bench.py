#!/usr/bin/env python3
"""Fixed set of harmless tasks on a real phone, each judged by the phone's own state and not by what SkyPilot says.

    python -X utf8 bench.py                 all tasks once
    python -X utf8 bench.py timeout calc    only these
    python -X utf8 bench.py --runs 3        three times each

For every run: did it succeed, how long until the goal was reached, how many steps, and how many times the phone was still
touched after the goal had been reached (it must be 0). Settings are put back afterwards. Results: test-recordings/bench.jsonl
"""
import json, re, subprocess, sys, time

sys.dont_write_bytecode = True
from record_test import ADB, DEVICE, ROOT, end_session, say, session_running, sh, someone_is_touching

LOOKING = "see_screen|read_screen_text|update_plan|report_result|show_me|device_status|list_apps|recall_notes|wait_seconds"
LIMIT, QUIET = 100, 14  # seconds for one task; seconds without a touch that count as "it has stopped"


def setting(space, key):
    return sh(f"settings get {space} {key}").strip()


def words():
    """Everything written on the screen now. Only used once the task is over, because the dump disturbs the app for a moment."""
    sh("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null")  # another app's crash message once hid the result
    # A running clock never lets uiautomator finish; without the rm an old dump would be read as if it were the screen.
    sh("rm -f /sdcard/sp.xml; uiautomator dump /sdcard/sp.xml >/dev/null")
    xml = subprocess.run([ADB, "-s", DEVICE, "exec-out", "cat /sdcard/sp.xml 2>/dev/null"], capture_output=True).stdout.decode("utf-8", "replace")
    if "<node" not in xml:
        from timing import Phone
        # The phone answers a computer only while nobody talks to SkyPilot, and the task is over anyway.
        if session_running():
            end_session()
            for _ in range(10):
                if not session_running():
                    break
                time.sleep(0.5)
        phone = Phone()
        try:
            return re.findall(r'"label":"([^"]+)"', phone.call("see_screen", include_image=False))
        finally:
            phone.close()
    return re.findall(r'(?:text|content-desc)="([^"]+)"', xml)


def top():
    return sh("dumpsys activity activities | grep -m1 topResumedActivity")


def on_screen(*wanted):
    return lambda: all(any(re.fullmatch(w, t) for t in words()) for w in wanted)


def stopwatch():
    """What the stopwatch shows, in seconds, or None. Samsung's clock writes "2.96Seconds" for people who cannot see it."""
    found = [re.fullmatch(r"([\d.]+)\s*Seconds?", t.strip()) for t in words()]
    return next((float(m[1]) for m in found if m), None)


def timer_entry():
    """Hours, minutes and seconds entered in the timer of Samsung's clock, or None while it runs."""
    shown = [t.strip() for t in words()]
    # Each wheel for itself first: the sentence for all three is not renewed while the keyboard is open.
    wheels = [next((int(m[1]) for t in shown if (m := re.fullmatch(rf"(\d+), {unit}", t))), None) for unit in ("Hour", "Minute", "Second")]
    if None in wheels:
        whole = next((m for t in shown if (m := re.fullmatch(r"(\d+) Hours? (\d+) Minutes? (\d+) Seconds?", t))), None)
        two = [int(t) for t in shown if re.fullmatch(r"\d\d", t)]
        wheels = two if len(two) == 3 else [int(n) for n in whole.groups()] if whole else None
    MEASURED["timer"] = wheels
    return wheels


def brightness(low, high):
    def check():
        MEASURED["brightness"] = int(setting(*LIGHT))
        return low <= MEASURED["brightness"] <= high
    return check


def stopped_at(wanted, tolerance):
    def check():
        shown = stopwatch()
        MEASURED["stopwatch"] = shown
        return shown is not None and abs(shown - wanted) <= tolerance
    return check


MEASURED = {}  # numbers worth keeping next to the verdict


# name: (what is said, prepare, goal reached?, can the goal be asked while it works?, settings to put back)
TIMEOUT, ROTATE, LIGHT = ("system", "screen_off_timeout"), ("system", "accelerometer_rotation"), ("system", "screen_brightness")
TASKS = {
    "timeout": ("Set the screen timeout to 5 minutes", "settings put system screen_off_timeout 600000",
                lambda: setting(*TIMEOUT) == "300000", True, [TIMEOUT]),
    "rotate": ("Turn on auto rotate", "settings put system accelerometer_rotation 0", lambda: setting(*ROTATE) == "1", True, [ROTATE]),
    "already": ("Make sure auto rotate is on", "settings put system accelerometer_rotation 1", lambda: setting(*ROTATE) == "1", False, [ROTATE]),
    "bright": ("Set the brightness to maximum", "settings put system screen_brightness_mode 0; settings put system screen_brightness 60",
               lambda: int(setting(*LIGHT)) >= 240, True, [LIGHT, ("system", "screen_brightness_mode")]),
    "calc": ("Open the calculator and work out 347 times 29", "true", on_screen(r".*10[,.  ]?063.*"), False, []),
    "web": ("Open example.com in the browser", "true", on_screen("Example Domain"), False, []),
    "exact": ("Open the phone's Settings, type wifi test into its search field and stop there. Do not open a result", "true",
              on_screen("wifi test"), False, []),
    "watch": ("Open the Clock app, start the stopwatch, stop it after three seconds and reset it", "true",
              lambda: "clockpackage" in top() and any(re.fullmatch(r"(?i)start", t) for t in words())
              and not any(re.fullmatch(r"(?i)(resume|reset|stop)", t) for t in words()), False, []),
    "three": ("Open the Clock app, reset the stopwatch if it is not at zero, start it and stop it after exactly three seconds", "true", stopped_at(3, 0.1), False, []),
    # The wording of the next ones is AndroidWorld's (github.com/google-research/android_world), without what would touch the owner's
    # data or cut the connection. A few tasks on one phone are NOT an AndroidWorld score.
    "SystemBrightnessMax": ("Turn brightness to the max value.", "settings put system screen_brightness_mode 0; settings put system screen_brightness 60",
                            brightness(250, 255), True, [LIGHT, ("system", "screen_brightness_mode")]),
    "SystemBrightnessMin": ("Turn brightness to the min value.", "settings put system screen_brightness_mode 0; settings put system screen_brightness 120",
                            brightness(0, 5), True, [LIGHT, ("system", "screen_brightness_mode")]),
    "ClockStopWatchPausedVerify": ("Pause the stopwatch.", "true",
                                   lambda: "clockpackage" in top() and not any(re.fullmatch(r"(?i)stop", t) for t in words()), False, []),
    "ClockStopWatchRunning": ("Run the stopwatch.", "true", lambda: "clockpackage" in top() and any(re.fullmatch(r"(?i)stop", t) for t in words()), False, []),
    "ClockTimerEntry": ("Create a timer with 0 hours, 16 minutes, and 35 seconds. Do not start the timer.", "true",
                        lambda: "clockpackage" in top() and timer_entry() == [0, 16, 35], False, []),
    "two": ("Set the screen timeout to 2 minutes, then turn on auto rotate, then open the calculator",
            "settings put system screen_off_timeout 600000; settings put system accelerometer_rotation 0",
            lambda: setting(*TIMEOUT) == "120000" and setting(*ROTATE) == "1" and "calculator" in top(), True, [TIMEOUT, ROTATE]),
}


def run(name):
    text, prepare, reached, live, keep = TASKS[name]
    MEASURED.clear()
    before = [(k, setting(*k)) for k in keep]
    sh(prepare)
    steps, words_said, goal, last = [], [], None, None
    log = subprocess.Popen([ADB, "-s", DEVICE, "logcat", "-T", "1", "-v", "epoch", "-s", "PhoneToolExecutor:I", "SkyPilotService:I"],
                           stdout=subprocess.PIPE)
    import threading
    def read():
        for raw in log.stdout:
            line = raw.decode("utf-8", "replace")
            m = re.search(r"Executing tool: (\w+)", line)
            if m:
                steps.append((time.time(), m[1]))
            elif re.search(r"Judge |refused|sent back|Daily limit|not accepted", line):
                words_said.append(line.split(": ", 1)[-1].strip()[:110])
    threading.Thread(target=read, daemon=True).start()
    start = time.time()
    note = say(text)
    try:
        while time.time() - start < LIMIT:
            time.sleep(1)
            if live and goal is None and reached():
                goal = time.time()
            reported = [t for t, tool in steps if tool == "report_result"]
            last = steps[-1][0] if steps else None
            if last and time.time() - last > (QUIET if reported else 30):
                break
        ok = bool(reached())
        after = [tool for t, tool in steps if goal and t > goal + 1.5 and not re.fullmatch(LOOKING, tool)]
        reported = [t for t, tool in steps if tool == "report_result"]
        return {"task": name, "ok": ok, "seconds": round((goal or (reported or [last or time.time()])[-1]) - start), "steps": len(steps),
                "said_done": bool(reported), "touched_after": len(after), "notes": words_said[-4:], "input": note,
                "tools": " ".join(tool for _, tool in steps), **MEASURED}
    finally:
        log.terminate()
        if session_running():
            end_session()
        for (space, key), value in before:
            sh(f"settings put {space} {key} {value}")


def main():
    args = sys.argv[1:]
    runs = int(args[args.index("--runs") + 1]) if "--runs" in args else 1
    names = [a for a in args if a in TASKS] or list(TASKS)
    results = []
    for name in names * runs:
        if session_running() or someone_is_touching(3):
            sys.exit("Somebody is using the phone: stopped.")
        r = run(name)
        results.append(r)
        with open(ROOT / "bench.jsonl", "a", encoding="utf-8") as f:
            f.write(json.dumps({"at": time.strftime("%Y-%m-%d %H:%M:%S"), **r}, ensure_ascii=False) + "\n")
        print(f"{'PASS' if r['ok'] else 'FAIL'} {name:26} {r['seconds']:4}s {r['steps']:3} steps, {r['touched_after']} touches after the goal | {r['tools']}"
              + ("" if not r["notes"] else f"\n     {r['notes']}") + (f"\n     {r['input']}" if r["input"] else "")
              + "".join(f"\n     {k} {r[k]}" for k in ("stopwatch", "timer", "brightness") if r.get(k) is not None), flush=True)
        time.sleep(4)
    print(f"{sum(r['ok'] for r in results)}/{len(results)} passed, {sum(r['touched_after'] for r in results)} touches after a goal, "
          f"{sum(r['said_done'] and not r['ok'] for r in results)} wrongly reported as done")


if __name__ == "__main__":
    main()
