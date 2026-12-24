"""Adds up a run, always with both numbers: every task as it first ran, and with the tasks repeated whose setup had failed.

A repeat whose own setup failed never replaces anything; a task without one fair start is "not scored" and counts as not passed.
Usage: results.py FOLDER...   (each with skypilot/, again1/, again2/ and broken.json)
"""

import json
import os
import re
import sys


def score(folder: str) -> float | None:
    path = os.path.join(folder, "result.txt")
    found = re.search(r"score: *([\d.]+)", open(path, encoding="utf-8", errors="replace").read()) if os.path.exists(path) else None
    return float(found[1]) if found else None


def add_up(folder: str) -> dict[str, tuple[float | None, float | None]]:
    """Task -> (first run, fair start)."""
    bad = json.load(open(os.path.join(folder, "broken.json")))
    out = {}
    for run in ("skypilot", "again1", "again2"):
        place = os.path.join(folder, run)
        for task in sorted(os.listdir(place)) if os.path.isdir(place) else []:
            if not os.path.isdir(os.path.join(place, task)):
                continue
            now, fair = score(os.path.join(place, task)), task not in bad.get(run, [])
            first, last = out.get(task, (now, None))
            out[task] = (first, now if fair and now is not None else last)
    return out


if __name__ == "__main__":
    all_tasks = {}
    for f in sys.argv[1:]:
        all_tasks |= add_up(f)
    for t, (first, fair) in sorted(all_tasks.items()):
        print(f"{t}: {'not scored' if fair is None else fair}" + ("" if first == fair else f" (first run: {'none' if first is None else first})"))
    n = len(all_tasks)
    print(f"\nFirst run: {sum(f == 1 for f, _ in all_tasks.values())} of {n}. "
          f"With broken setups repeated: {sum(f == 1 for _, f in all_tasks.values())} of {n}, {sum(f is None for _, f in all_tasks.values())} not scored.")
