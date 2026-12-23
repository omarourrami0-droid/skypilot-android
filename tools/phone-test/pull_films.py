#!/usr/bin/env python3
"""Copy the films a debug build made of the user's own tasks from the phone, and print what happened in each.

    python -X utf8 pull_films.py [HOW_MANY]      newest first, default 5

Films are saved in test-recordings/films (local only, never commit them: they show the phone's screen).
"""
import io, json, subprocess, sys, tarfile

sys.dont_write_bytecode = True
from record_test import ADB, DEVICE, PKG, ROOT, SECRET, sh

want = int(sys.argv[1]) if len(sys.argv) > 1 else 5
out = ROOT / "films"
out.mkdir(parents=True, exist_ok=True)
names = sh(f"run-as {PKG} ls -t files/films 2>/dev/null").split()
ids = [n[:-4] for n in names if n.endswith(".mp4")][:want]
for mission in ids:
    if not (out / f"{mission}.mp4").exists():
        tar = subprocess.run([ADB, "-s", DEVICE, "exec-out", f"run-as {PKG} tar -c -C files/films {mission}.mp4 {mission}.json"],
                             capture_output=True).stdout
        with tarfile.open(fileobj=io.BytesIO(tar)) as t:
            for m in t.getmembers():
                (out / m.name.split("/")[-1]).write_bytes(t.extractfile(m).read())
    story = json.loads((out / f"{mission}.json").read_text("utf-8"))
    print(f"\n== {out / (mission + '.mp4')}\n   {story['title']}")
    for e in story["events"]:
        print(f"   {e['ms'] / 1000:6.1f}s {e['kind']:9} {SECRET.sub('<KEY>', e['text'])[:150]}")
print(f"\n{len(ids)} films")
