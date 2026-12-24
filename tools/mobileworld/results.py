"""Adds up a run, always with both numbers: every task as it first ran, and with the tasks repeated that had no fair start.

A repeat whose own setup failed never replaces anything. A task without one fair start is "not scored" and counts as not passed, and
so does a planned task that never ran, because the run was stopped early for example.
Usage: results.py FOLDER...   (each with tasks.txt, server.log, broken.json and skypilot/, again1/, again2/)
"""

import json
import os
import re
import sys

from broken import broken


def score(folder: str) -> float | None:
    path = os.path.join(folder, "result.txt")
    found = re.search(r"score: *([\d.]+)", open(path, encoding="utf-8", errors="replace").read()) if os.path.exists(path) else None
    return float(found[1]) if found else None


def add_up(folder: str) -> dict[str, tuple[float | None, float | None]]:
    """Task -> (first run, fair start)."""
    known = os.path.join(folder, "broken.json")
    bad = json.load(open(known)) if os.path.exists(known) else {}
    todo = [t for t in open(os.path.join(folder, "tasks.txt")).read().strip().split(",") if t]
    out = {t: (None, None) for t in todo}
    for run in ("skypilot", "again1", "again2"):
        place = os.path.join(folder, run)
        if not todo or not os.path.isdir(place):
            break
        if run not in bad:  # the run was cut short before anybody looked at the setups
            bad[run] = broken(place, os.path.join(folder, "server.log"), todo)
        for task in todo:
            # A checker that stumbled over what SkyPilot left behind has judged it, too: not passed.
            now = score(os.path.join(place, task))
            now = 0.0 if now is None and task not in bad[run] else now
            first, last = out[task]
            out[task] = (now if run == "skypilot" else first, now if task not in bad[run] else last)
        todo = bad[run]
    return out


if __name__ == "__main__":
    all_tasks = {}
    for f in sys.argv[1:]:
        all_tasks |= add_up(f)
    for t, (first, fair) in sorted(all_tasks.items()):
        print(f"{t}: {'not scored' if fair is None else fair}" + ("" if first == fair else f" (first run: {'none' if first is None else first})"))
    n = len(all_tasks)
    print(f"\nFirst run: {sum(f == 1 for f, _ in all_tasks.values())} of {n}. "
          f"With broken starts repeated: {sum(f == 1 for _, f in all_tasks.values())} of {n}, {sum(f is None for _, f in all_tasks.values())} not scored.")
