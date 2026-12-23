#!/usr/bin/env python3
"""Run one on-phone test and record everything: screen video, app log, and what the phone itself did.

    python -X utf8 record_test.py NAME --say "open the calculator" --for 25
    python -X utf8 record_test.py NAME --at 0 say "count to 9" --at 12 tap 900 300 --for 30

Actions (--at SECONDS ACTION ...): say TEXT | tap X Y | key CODE | shell COMMAND | stop (floating stop button)
Output (local only, never commit it: it shows the phone's screen and notifications):
    test-recordings/<time>-NAME/  both.mp4 (screen | what SkyPilot saw | what was said)  video.mp4  report.md
                                  sheet_*.jpg  steps.jpg  log.txt  state.json  seen/ (pictures the model received)
"""
import argparse, atexit, io, json, os, re, shutil, subprocess, sys, tarfile, threading, time
from pathlib import Path

import numpy as np

ADB = os.environ.get("ADB") or shutil.which("adb") or os.path.join(
    os.environ.get("LOCALAPPDATA", ""), "Android/Sdk/platform-tools/adb.exe")
DEVICE = os.environ.get("SP_DEVICE") or next(iter(re.findall(  # the first connected phone, unless SP_DEVICE names one
    r"^(\S+)\s+device$", subprocess.run([ADB, "devices"], capture_output=True, text=True).stdout, re.M)), "")
PKG = "com.skypilot.agent"
REMOTE = "/data/local/tmp/sp_test.mp4"
ROOT = Path(__file__).resolve().parents[2] / "test-recordings"
SECRET = re.compile(r"AQ\.[\w-]{10,}|AIza[\w-]{20,}|sk-[\w-]{16,}")


def sh(cmd, timeout=20):
    r = subprocess.run([ADB, "-s", DEVICE, "shell", cmd], capture_output=True, timeout=timeout)
    return r.stdout.decode("utf-8", "replace").replace("\r", "")


def state():
    """What the phone looks like right now."""
    raw = sh("date +%s.%N; echo @@; dumpsys activity activities | grep -m1 topResumedActivity; echo @@;"
             "dumpsys battery | grep -E '^  (level|status|temperature):'; echo @@; dumpsys notification --noredact; echo @@;"
             "dumpsys power | grep -m1 mWakefulness=; echo @@; dumpsys audio | grep -A6 -m1 'STREAM_MUSIC:' | grep -E 'Muted:|streamVolume'; echo @@;"
             "settings get secure enabled_accessibility_services; settings get system screen_brightness;"
             f"echo @@; dumpsys window windows | grep -E 'Window #.*{PKG}'; echo @@; pidof {PKG}", 40).split("@@")
    notes = {}
    for m in re.finditer(r"NotificationRecord\(0x\w+: pkg=(\S+).*?(?=NotificationRecord\(|\Z)", raw[3], re.S):
        key = re.search(r"key=(\S+)", m[0])
        title = re.search(r"android\.title=\w+ \((.*?)\)\n", m[0])
        notes[key[1] if key else m[1]] = f"{m[1]}: {title[1] if title else ''}"
    top = re.search(r"u0 (\S+?)[ }]", raw[1])
    return {"foreground": top[1] if top else "", "battery": " ".join(raw[2].split()), "notifications": notes,
            "screen": raw[4].strip(), "music_volume": " ".join(raw[5].split()), "settings": raw[6].split(),
            "skypilot_windows": re.findall(r"u0 (\S+?)}", raw[7]), "skypilot_pid": raw[8].strip()}


def protected_windows():
    """Visible windows that forbid capture: they are black in the video, so the report has to name them."""
    found = []
    for block in sh("dumpsys window windows").split("Window #")[1:]:
        flags = re.search(r"\bfl=([0-9a-f]+)", block)
        name = re.search(r"u0 (\S+?)}", block)
        if flags and name and int(flags[1], 16) & 0x2000 and "isOnScreen=true" in block and "isVisible=true" in block:
            found.append(name[1])
    return found


def someone_is_touching(seconds=5):
    """True when a finger is on the glass: injected taps do not show up in the kernel's touch events."""
    return "BTN_TOUCH" in sh(f"timeout {seconds} getevent -l 2>/dev/null | grep -m1 BTN_TOUCH", seconds + 15)


def session_running():
    """Somebody is working with SkyPilot: a test would speak into their session and close it."""
    # Asked for the session's own service: "Use from a computer" also runs in the foreground, but nobody is talking to it.
    return "isForeground=true" in sh(f"dumpsys activity services {PKG}/.service.SkyPilotForegroundService")


RECEIVER = f"{PKG}/.testing.TestCommandReceiver"  # in debug builds only


def say(text):
    """Give SkyPilot a task as if it had been typed into its text box."""
    # The app has to be visible: Android does not let an app in the background start using the microphone.
    out = sh(f"""am start -n {PKG}/.MainActivity >/dev/null
        for i in 1 2 3 4 5 6 7 8 9 10; do dumpsys window | grep mCurrentFocus | grep -q '{PKG}/' && break; sleep 0.4; done; sleep 0.5
        am broadcast -n {RECEIVER} --es say '{text.replace("'", chr(39) + chr(92) + chr(39) + chr(39))}'""", 40)
    return "" if "result=0" in out else out.strip()[:200]


def end_session():
    sh(f"am broadcast -n {RECEIVER} --ez stop true")


def tap_stop(opened=True):
    """Press the stop button of the floating pill: its place is read from the live window list."""
    # The pill is the only touchable SkyPilot overlay that is not full screen; stop is its right-hand button.
    out = sh("dumpsys window windows")
    for block in out.split("Window #")[1:]:
        if PKG not in block and "SkyPilot" not in block:
            continue
        m = re.search(r"frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]", block)
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if 100 < x2 - x1 < 1000 and 60 < y2 - y1 < 700 and "NOT_TOUCHABLE" not in block:
                if x2 - x1 < 260 and opened:  # the small bar shows only the character until it is touched
                    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                    time.sleep(0.6)
                    return tap_stop(opened=False)
                x, y = x2 - 66, y1 + 66
                sh(f"input tap {x} {y}")
                return f"tapped {x},{y} in pill [{x1},{y1}][{x2},{y2}]"
    return "NO FLOATING PILL ON SCREEN"


def act(words):
    kind, rest = words[0], words[1:]
    if kind == "say":
        return say(" ".join(rest))
    if kind == "tap":
        return sh(f"input tap {rest[0]} {rest[1]}")
    if kind == "key":
        return sh(f"input keyevent {rest[0]}")
    if kind == "shell":
        return sh(" ".join(rest)).strip()[:200]
    if kind == "stop":
        return tap_stop()
    raise SystemExit(f"unknown action {kind}")


# (pattern, what it means). First match wins; the text after "tag: " is what the pattern sees.
EVENTS = [
    (r"PhoneToolExecutor.*?: Executing tool: (.*)", "TOOL START"),
    (r"PhoneToolExecutor.*?: Tool (\S+ BLOCKED.*)", "TOOL BLOCKED"),
    (r"PhoneToolExecutor.*?: Tool (.*)", "TOOL END"),
    (r"(?:SkyPilotService|LiveInteractionsClient|SkyPilotAutomation\w*|SkyPilotHud|SkyPilotA11y\w*).*?: (.*)", "SKYPILOT"),
    (r"wm_set_resumed_activity.*?: \[\d+,([^,\]]+)", "SCREEN CHANGED"),
    (r"input_focus.*?: \[Focus entering \S+ ([^,\]]+)", "WINDOW FOCUS"),
    (r"notification_enqueue.*?: \[\d+,\d+,([^,]+),(-?\d+),[^,]*,\d+,(.{0,140})", "NOTIFICATION POSTED"),
    # only real removals: apps constantly cancel ids that were never posted
    (r"notification_canceled.*?: \[(.{0,120})", "NOTIFICATION REMOVED"),
    (r"(?:am_crash|am_anr).*?: (.*)", "CRASH/ANR"),
    (r"AndroidRuntime.*?: (FATAL.*|Process: .*|\S*(?:Exception|Error).*)", "CRASH/ANR"),
    (r"(?:screen_toggled|power_screen_state).*?: (.*)", "SCREEN POWER"),
    (r"Toast\s*\(.*?: (.*show.*)", "TOAST"),
]


def read_events(path, t0):
    rows, last = [], None
    for line in path.read_text("utf-8", "replace").splitlines():
        m = re.match(r"\s*(\d+\.\d+)\s+(.*)", line)
        if not m:
            continue
        for pat, kind in EVENTS:
            hit = re.search(pat, m[2])
            if hit:
                text = " ".join(g for g in hit.groups() if g).strip()[:230]
                if (kind, text) != last:  # the system logs some transitions twice
                    rows.append((float(m[1]) - t0, kind, text))
                last = (kind, text)
                break
    return [r for r in rows if r[0] > -1]


def ff(*args):
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", *map(str, args)], check=True)


W, H = 108, 234      # size of the pictures that are compared: one calculator digit is still about 30 pixels
SMALL = 15 / (W * H)  # share of changed pixels that is only a blinking cursor or compression noise
OTHER = 0.12         # share of changed pixels that means another screen, even allowing for the element numbers drawn on it


def pull_trace(out, t0):
    """Pictures the model received and words of both sides, saved by the debug app. Returns ([(t, file)], [(t, who, text)])."""
    tar = subprocess.run([ADB, "-s", DEVICE, "exec-out", f"run-as {PKG} tar -c -C files test-trace 2>/dev/null"],
                         capture_output=True).stdout
    sh(f"run-as {PKG} rm -rf files/test-trace")
    frames, words = [], []
    (out / "seen").mkdir(exist_ok=True)
    if not tar:
        return frames, words
    with tarfile.open(fileobj=io.BytesIO(tar)) as t:
        for m in t.getmembers():
            name = Path(m.name).name
            if name.endswith(".jpg"):
                ms, source = name[:-4].split("-", 1)
                at = int(ms) / 1000 - t0
                file = out / "seen" / f"{at:07.2f}-{source}.jpg"
                file.write_bytes(t.extractfile(m).read())
                frames.append((at, file))
            elif name == "words.tsv":
                for line in t.extractfile(m).read().decode("utf-8", "replace").splitlines():
                    ms, who, text = line.split("\t", 2)
                    words.append((int(ms) / 1000 - t0, who, text))
    return sorted(frames), words


def grey(source, *filters):
    raw = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", str(source), "-vf",
                          ",".join([*filters, f"scale={W}:{H}:flags=area", "format=gray"]), "-f", "rawvideo", "-"],
                         capture_output=True, check=True).stdout
    return np.frombuffer(raw, np.uint8).reshape(-1, H, W).astype(np.int16)


def compare(out, frames, rows, length):
    """Did the model see what a person saw, and at the same moment?"""
    screen = grey(out / "video.mp4", "fps=10")
    # leave out the status bar, SkyPilot's floating pill and its coloured edge: only the person sees those
    seen = np.zeros((H, W), bool)
    seen[11:-3, 4:-4] = True
    seen[31:47, :68] = False

    def differ(i, pic):
        return float((np.abs(screen[max(0, min(i, len(screen) - 1))] - pic) > 45)[seen].sum()) / (W * H)

    lines, view, pics = [], [], []
    for t, f in frames:
        if not 0 < t < length:
            continue
        pic, now = grey(f)[0], round(t * 10)
        scores = [differ(now - k, pic) for k in range(0, min(50, now) + 1)]
        best = min(scores)
        # newest moment, up to 5 s back, at which the real screen looked like this picture
        age = next(k for k, x in enumerate(scores) if x <= best + SMALL) / 10
        pics.append((t, pic, best))
        lines.append(f"- {t:6.2f}s {f.stem.split('-', 1)[1]}: " + (
            f"**DIFFERENT from the screen** ({100 * best:.0f}% of it)" if best > OTHER else
            "same as the screen at that moment" if age <= 0.2 else f"same screen as {age:.1f}s earlier"))
    if pics:
        for i in range(round(pics[0][0] * 10), len(screen)):
            here = [x for t, k, x in rows if k == "SCREEN CHANGED" and t * 10 <= i]
            if here and here[-1].startswith(PKG):
                continue  # SkyPilot never shows its own screens to the model
            _, pic, best = [p for p in pics if round(p[0] * 10) <= i][-1]
            view.append(best <= OTHER and differ(i, pic) <= best + 2 * SMALL)
        gap = longest = 0
        for ok in view:
            gap = 0 if ok else gap + 1
            longest = max(longest, gap)
        if view:
            lines.insert(0, f"- the newest picture the model had matched the real screen {100 * sum(view) / len(view):.0f}% of the time; "
                            f"longest time out of date: {longest / 10:.1f}s")
    return lines or ["- the model received no picture"]


def both(out, frames, words, rows, length):
    """The real screen and the model's view side by side, with what the user said and what SkyPilot answered."""
    def stamp(t):
        t = max(0, t)
        return f"{int(t // 3600)}:{int(t // 60 % 60):02}:{t % 60:05.2f}"
    def clean(x):
        return x.replace("\\", "/").replace("{", "(").replace("}", ")")
    style = "Arial,{size},{color},&H00000000,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,0,{align},16,16,{v},1"
    head = ["[Script Info]", "PlayResX: 960", "PlayResY: 1260", "WrapStyle: 0", "[V4+ Styles]",
            "Format: Name,Fontname,Fontsize,PrimaryColour,SecondaryColour,OutlineColour,BackColour,Bold,Italic,Underline,StrikeOut,"
            "ScaleX,ScaleY,Spacing,Angle,BorderStyle,Outline,Shadow,Alignment,MarginL,MarginR,MarginV,Encoding",
            "Style: T," + style.format(size=26, color="&H00FFFFFF", align=8, v=8),
            "Style: U," + style.format(size=32, color="&H0000E5FF", align=8, v=1052),
            "Style: A," + style.format(size=30, color="&H0080FF90", align=8, v=1130),
            "Style: S," + style.format(size=22, color="&H00BBBBBB", align=8, v=1214),
            "[Events]", "Format: Layer,Start,End,Style,Text"]
    end = stamp(length + 1)
    head.append(f"Dialogue: 0,{stamp(0)},{end},T,{{\\an7\\pos(130,8)}}PHONE SCREEN")
    head.append(f"Dialogue: 0,{stamp(0)},{end},T,{{\\an7\\pos(590,8)}}WHAT SKYPILOT SAW")
    def track(items, name, prefix, keep):
        for i, (t, text) in enumerate(items):
            until = min(items[i + 1][0] if i + 1 < len(items) else length + 1, t + keep)
            head.append(f"Dialogue: 1,{stamp(t)},{stamp(until)},{name},{prefix}{clean(text)[:170]}")
    track([(t, x) for t, who, x in words if who == "USER"], "U", "USER: ", 60)
    track([(t, x) for t, who, x in words if who != "USER"], "A", "SKYPILOT: ", 12)
    track([(t, f"{k.lower()}: {x[:80]}") for t, k, x in rows if k.startswith("TOOL") or k in ("SCREEN CHANGED", "NOTIFICATION POSTED")],
          "S", "", 4)
    (out / "words.ass").write_text("\n".join(head), "utf-8")

    # Each picture stays until the next one arrives, exactly as the model's knowledge does.
    size = (460, 998)
    blank = np.full((size[1], size[0], 3), 32, np.uint8).tobytes()
    pics = [(t, subprocess.run(["ffmpeg", "-loglevel", "error", "-i", str(f), "-vf", f"scale={size[0]}:{size[1]}", "-f", "rawvideo",
                                "-pix_fmt", "rgb24", "-"], capture_output=True, check=True).stdout) for t, f in frames]
    p = subprocess.Popen(["ffmpeg", "-y", "-loglevel", "error", "-i", "video.mp4", "-f", "rawvideo", "-pix_fmt", "rgb24",
                          "-s", f"{size[0]}x{size[1]}", "-r", "10", "-i", "-", "-filter_complex",
                          f"[0:v]fps=10,scale={size[0]}:{size[1]},setsar=1[l];[1:v]setsar=1[v];[l][v]hstack=shortest=1,"
                          "pad=960:1260:20:44:black,ass=words.ass,format=yuv420p[o]",
                          "-map", "[o]", "-c:v", "libx264", "-preset", "veryfast", "-crf", "24", "both.mp4"],
                         cwd=out, stdin=subprocess.PIPE)
    try:
        for i in range(int(length * 10) + 5):
            p.stdin.write(next((pic for t, pic in reversed(pics) if t * 10 <= i), blank))
        p.stdin.close()
    except (BrokenPipeError, OSError):
        pass  # ffmpeg stops reading when the phone video ends
    if p.wait():
        raise SystemExit("both.mp4 could not be made")
    (out / "words.ass").unlink()


def sheets(out, length, rows):
    """One frame every two seconds with its time, and one frame just after every step or phone event."""
    font = "fontfile='C\\:/Windows/Fonts/arialbd.ttf':fontsize=26:fontcolor=yellow:box=1:boxcolor=black@0.8:x=6:y=6"
    frames = []
    for t, kind, _ in rows:
        if kind not in ("SKYPILOT", "TOOL START", "NOTIFICATION REMOVED") and 0 < t < length - 0.6:
            if not frames or t + 0.3 - frames[-1] / 10 > 0.6:
                frames.append(round((t + 0.3) * 10))
    frames = frames[:15] or [0]
    pick = "+".join(f"eq(n,{n})" for n in frames)
    # one pass over the video for both pictures
    ff("-i", out / "both.mp4", "-filter_complex",
       f"[0:v]fps=10,scale=370:-2:flags=fast_bilinear,drawtext={font}:text='%{{eif\\:t\\:d}}s',split[a][b];"
       f"[a]select='not(mod(n,20))',tile=5x2:padding=4,format=yuvj420p[s];[b]select='{pick}',tile=5x3:padding=4,format=yuvj420p[e]",
       "-map", "[s]", "-fps_mode", "passthrough", "-q:v", 4, out / "sheet_%02d.jpg",
       "-map", "[e]", "-fps_mode", "passthrough", "-frames:v", 1, "-q:v", 4, out / "steps.jpg")


def main():
    argv, actions = sys.argv[1:], []
    clean, i = [], 0
    while i < len(argv):  # --at takes a free number of words, which argparse cannot express
        if argv[i] == "--at":
            j = i + 2
            while j < len(argv) and not argv[j].startswith("--"):
                j += 1
            actions.append((float(argv[i + 1]), argv[i + 2:j]))
            i = j
        else:
            clean.append(argv[i])
            i += 1
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("name")
    ap.add_argument("--say")
    ap.add_argument("--for", dest="secs", type=float, default=25)
    a = ap.parse_args(clean)
    if a.say:
        actions.append((0, ["say", a.say]))
    actions.sort(key=lambda x: x[0])

    if session_running() or someone_is_touching():
        sys.exit("Somebody is using the phone right now: test not started.")
    out = ROOT / f"{time.strftime('%m%d-%H%M%S')}-{re.sub(r'[^A-Za-z0-9_-]', '_', a.name)}"
    out.mkdir(parents=True)
    # Read by debug builds only. Undone on any exit, so a failed test cannot leave the app recordable.
    atexit.register(sh, "settings delete global skypilot_allow_recording")
    sh("settings put global skypilot_allow_recording 1")
    sh(f"run-as {PKG} rm -rf files/test-trace")
    before = state()
    clock = time.time()
    logfile = open(out / "raw.txt", "wb")
    log = subprocess.Popen([ADB, "-s", DEVICE, "logcat", "-b", "main,system,events,crash", "-v", "epoch", "-T", "1"],
                           stdout=logfile)
    rec = subprocess.Popen(
        [ADB, "-s", DEVICE, "shell",
         f"date +%s.%N; exec screenrecord --size 720x1560 --bit-rate 4M --time-limit {int(a.secs) + 25} {REMOTE}"],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    t0 = float(rec.stdout.readline())
    touches, ahead = [], float(sh("date +%s.%N")) - time.time()  # phone clock minus PC clock
    touch = subprocess.Popen([ADB, "-s", DEVICE, "shell", "getevent -l | grep --line-buffered 'BTN_TOUCH.*DOWN'"],
                             stdout=subprocess.PIPE)
    threading.Thread(target=lambda: [touches.append(time.time() + ahead - t0) for _ in touch.stdout], daemon=True).start()
    # screenrecord needs a moment to start; the first action must be on the video
    time.sleep(1.2)
    began, done = time.time(), []
    hidden, recording = {}, threading.Event()

    def watch():
        while not recording.wait(1.5):
            for w in protected_windows():
                hidden.setdefault(w, float(sh("date +%s.%N")) - t0)

    watcher = threading.Thread(target=watch, daemon=True)
    watcher.start()
    for at, words in actions:
        time.sleep(max(0, began + at - time.time()))
        stamp = float(sh("date +%s.%N")) - t0
        done.append((stamp, "TEST ACTION", " ".join(words) + (f" -> {r}" if (r := act(words)) else "")))
    time.sleep(max(0, began + a.secs - time.time()))
    recording.set()
    watcher.join(10)
    sh("pkill -INT screenrecord")
    end_session()  # a session left open would answer the person who picks up the phone
    rec.wait(15)
    after = state()
    log.terminate()
    touch.terminate()
    touch.wait()
    log.wait()
    logfile.close()
    subprocess.run([ADB, "-s", DEVICE, "pull", REMOTE, str(out / "video.mp4")], capture_output=True, check=True)
    sh(f"rm {REMOTE}")

    done += [(t, "HUMAN TOUCH", "a finger touched the screen: the result may not be the app's own") for t in touches]
    done += [(t, "BLACK IN VIDEO", f"{w} forbids screen capture") for w, t in hidden.items()]
    rows = sorted(read_events(out / "raw.txt", t0) + done)
    (out / "raw.txt").unlink()
    frames, words = pull_trace(out, t0)
    rows = sorted(rows + [(t, f"{who} SAID", x) for t, who, x in words])
    rows = [(t, k, SECRET.sub("<KEY>", x)) for t, k, x in rows]
    probe = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0",
                            str(out / "video.mp4")], capture_output=True, text=True)
    length = float(probe.stdout or 0)
    rows = [r for r in rows if r[0] <= length + 1]  # what came after the recording cannot be checked against it
    (out / "log.txt").write_text("\n".join(f"{t:7.2f}  {k:21} {x}" for t, k, x in rows), "utf-8")
    (out / "state.json").write_text(json.dumps({"before": before, "after": after}, ensure_ascii=False, indent=1), "utf-8")

    new = {k: v for k, v in after["notifications"].items() if k not in before["notifications"]}
    gone = {k: v for k, v in before["notifications"].items() if k not in after["notifications"]}
    lines = [f"# {a.name}", "", f"Video {length:.1f}s. Times are seconds in the video.", "", "## Phone before -> after", ""]
    for k in ("foreground", "battery", "screen", "music_volume", "settings", "skypilot_windows", "skypilot_pid"):
        lines.append(f"- {k}: {before[k]}" + (" (unchanged)" if before[k] == after[k] else f" -> **{after[k]}**"))
    lines += [f"- new notifications: {list(new.values()) or 'none'}", f"- removed notifications: {list(gone.values()) or 'none'}",
              "", "## Did SkyPilot see what we saw?", ""] + compare(out, frames, rows, length) + ["", "## Timeline", ""] + [f"- {t:6.2f}s **{k}** {x}" for t, k, x in rows]
    (out / "report.md").write_text("\n".join(lines), "utf-8")
    both(out, frames, words, rows, length)
    sheets(out, length, rows)
    print(out, f"(finished {time.time() - clock:.0f}s after start)")
    print("\n".join(lines[4:]))


if __name__ == "__main__":
    main()
