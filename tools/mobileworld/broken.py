"""Names the tasks of a run that never had a fair start: their setup failed, or the phone or its servers broke down.

The signs are fixed and come from the benchmark's own server log and from missing results. Scores are never looked at, so a task
that SkyPilot failed is not repeated. The benchmark sets a task up again by itself when the phone breaks down: only the last setup,
the one the task really ran with, counts.  Usage: broken.py RESULTS_FOLDER SERVER_LOG
"""

import os
import re
import sys

SETUP_FAILED = re.compile(r"Failed to create channel|Unable to find channel|cannot read user credentials|Failed to login as admin")


def broken(folder: str, server_log: str) -> list[str]:
    ran = {t for t in os.listdir(folder) if os.path.isdir(os.path.join(folder, t))}
    bad, task, ready = {}, None, False
    for line in open(server_log, encoding="utf-8", errors="replace"):
        line = re.sub(r"\x1b\[[0-9;]*m", "", line)
        if m := re.search(r"\[TASK_INIT\] Initializing task: (\w+)", line):
            task, ready = m[1], False
            bad[task] = False
        elif task and "POST /task/init" in line:
            ready, bad[task] = True, bad[task] or " 500" in line
        elif task and "POST /task/eval" in line:
            bad[task] = bad[task] or " 500" in line
        elif task and not ready and SETUP_FAILED.search(line):
            bad[task] = True
    return sorted(t for t in ran if bad.get(t) or not os.path.exists(os.path.join(folder, t, "result.txt")))


if __name__ == "__main__":
    print(",".join(broken(*sys.argv[1:3])))
