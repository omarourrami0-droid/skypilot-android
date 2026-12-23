#!/usr/bin/env python3
"""How exact is a timed touch? Presses Start and Stop of the clock app's stopwatch without any model and reads what it shows.

    python -X utf8 timing.py [SECONDS] [RUNS]        default 3 seconds, 10 times

Every run is appended to test-recordings/timing.jsonl, with a picture of the stopwatch next to it.
"""
import json, re, statistics, subprocess, sys, time, urllib.request

sys.dont_write_bytecode = True
from record_test import ADB, DEVICE, ROOT, RECEIVER, session_running, sh, someone_is_touching

class Phone:
    """The app's own MCP server, reached through adb. Debug builds hand out the token through their log."""

    def __init__(self):
        sh("logcat -c -b main")
        self.was_on = "isForeground=true" in sh("dumpsys activity services com.skypilot.agent/.mcp.ComputerAccessService")
        sh(f"am broadcast -n {RECEIVER} --ez token true --ez computer true >/dev/null")
        time.sleep(1.5)
        self.token = re.search(r"token=(\S+)", sh("logcat -d -s SkyPilotTest:I"))[1]
        subprocess.run([ADB, "-s", DEVICE, "forward", "tcp:8765", "tcp:8765"], capture_output=True)

    def call(self, name, **args):
        body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}}).encode()
        req = urllib.request.Request("http://127.0.0.1:8765/mcp", body, {"Authorization": f"Bearer {self.token}", "Content-Type": "application/json",
                                                                         "Accept": "application/json, text/event-stream"})
        out = json.loads(urllib.request.urlopen(req, timeout=60).read())
        return next((c["text"] for c in out["result"]["content"] if c["type"] == "text"), "")

    def close(self):
        if "--keep-log" not in sys.argv:
            sh("logcat -c -b main")  # the token does not stay in the log
        if not self.was_on:
            sh(f"am broadcast -n {RECEIVER} --ez computer false >/dev/null")


def main():
    numbers = [a for a in sys.argv[1:] if not a.startswith("-")]
    want = float(numbers[0]) if numbers else 3.0
    runs = int(numbers[1]) if len(numbers) > 1 else 10
    if session_running() or someone_is_touching(3):
        sys.exit("Somebody is using the phone: stopped.")
    folder = ROOT / "timing"
    folder.mkdir(parents=True, exist_ok=True)
    phone = Phone()
    pictures, measured, shown = [], [], []
    try:
        phone.call("open_app", query="clock")
        phone.call("tap_text", text="Stopwatch")
        if "Reset" in phone.call("see_screen", include_image=False):
            phone.call("tap_text", text="Reset")
        for i in range(runs):
            answer = phone.call("tap_sequence", steps=f"Start|wait {want:g}|Stop")
            m = re.search(r'"measured_waits_ms":\[(\d+)', answer.replace(" ", ""))
            measured.append(int(m[1]) if m else None)
            if not m:
                print("   ", answer[:200])
            picture = folder / f"{time.strftime('%m%d-%H%M%S')}.png"
            png = subprocess.run([ADB, "-s", DEVICE, "exec-out", "screencap", "-p"], capture_output=True).stdout
            subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", "-", "-vf", "crop=iw*0.6:ih*0.06:iw*0.2:ih*0.24,negate", str(picture)], input=png)
            pictures.append(picture)
            # Samsung's clock writes "2.96Seconds" for people who cannot see it
            m = re.search(r"([\d.]+)\s*Seconds?", phone.call("see_screen", include_image=False))
            shown.append(float(m[1]) if m else None)
            phone.call("tap_text", text="Reset")
    finally:
        phone.close()
        sh("input keyevent 3")
    for p, s, ms in zip(pictures, shown, measured):
        print(f"stopwatch {s}   between the touches {ms} ms   {p.name}")
        with open(ROOT / "timing.jsonl", "a", encoding="utf-8") as f:
            f.write(json.dumps({"picture": p.name, "wanted": want, "shown": s, "between_touches_ms": ms}) + "\n")
    good = [s for s in shown if s is not None]
    if good:
        errors = [abs(s - want) for s in good]
        print(f"{len(good)} of {len(shown)} read: mean {statistics.mean(good):.3f} s, median error {statistics.median(errors) * 1000:.0f} ms, largest {max(errors) * 1000:.0f} ms")


if __name__ == "__main__":
    main()
