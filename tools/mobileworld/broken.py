"""Names the tasks of a run that never had a fair start: their setup failed, or the phone or its servers broke down.

The signs are fixed and come from the benchmark's own server log and from missing results. Scores are never looked at, so a task
that SkyPilot failed is not repeated.  Usage: broken.py RESULTS_FOLDER SERVER_LOG
"""

import os
import re
import sys

folder, server_log = sys.argv[1:3]
SETUP_FAILED = re.compile(r"Failed to create channel|Unable to find channel|cannot read user credentials|Failed to login as admin|POST /task/init HTTP/1.1\" 500|POST /task/eval HTTP/1.1\" 500")

broken = {t for t in os.listdir(folder) if os.path.isdir(os.path.join(folder, t)) and not os.path.exists(os.path.join(folder, t, "result.txt"))}
task = None
for line in open(server_log, encoding="utf-8", errors="replace"):
    line = re.sub(r"\x1b\[[0-9;]*m", "", line)
    if m := re.search(r"\[TASK_INIT\] Initializing task: (\w+)", line):
        task, ready = m[1], False
    elif task and "POST /task/init" in line:
        if " 500" in line:
            broken.add(task)
        ready = True
    elif task and SETUP_FAILED.search(line) and (not ready or "/task/eval" in line):
        broken.add(task)
print(",".join(sorted(t for t in broken if os.path.isdir(os.path.join(folder, t)))))
