"""Names the planned tasks of a run that never had a fair start: they did not run at all, their setup failed, or the phone or its
servers broke down.

The signs are fixed and come from the benchmark's own server log and from missing results. Scores are never looked at, so a task
that SkyPilot failed is not repeated: not even when its wrong result makes the benchmark's checker stumble, that counts as failed.
The benchmark sets a task up again by itself when the phone breaks down: only the last setup, the one the task really ran with,
counts.  Usage: broken.py RESULTS_FOLDER SERVER_LOG TASK,TASK,...
"""

import os
import re
import sys

SETUP_FAILED = re.compile(r"Failed to create channel|Unable to find channel|cannot read user credentials|Failed to login as admin")
PHONE_GONE = re.compile(r"Device is not healthy|Unhealthy devices detected|Health check failed|device '[\w-]+' not found|device offline|error: closed")


def broken(folder: str, server_log: str, planned: list[str]) -> list[str]:
    bad, checked, task, ready, phone_gone = {}, set(), None, False, False
    lines = open(server_log, encoding="utf-8", errors="replace") if os.path.exists(server_log) else []
    for line in lines:
        line = re.sub(r"\x1b\[[0-9;]*m", "", line)
        if m := re.search(r"\[TASK_INIT\] Initializing task: (\w+)", line):
            task, ready, phone_gone = m[1], False, False
            bad[task] = False
            checked.discard(task)
        elif not task:
            continue
        elif "POST /task/init" in line:
            ready, bad[task] = True, bad[task] or " 500" in line
        elif "[TASK_IS_SUCCESSFUL]" in line:
            phone_gone = False
        elif "GET /task/eval" in line:
            checked.add(task)
            bad[task] = bad[task] or " 500" in line and phone_gone
        elif PHONE_GONE.search(line):
            phone_gone = True
        elif not ready and SETUP_FAILED.search(line):
            bad[task] = True

    def has_result(t: str) -> bool:
        return t in checked or os.path.exists(os.path.join(folder, t, "result.txt"))

    return sorted(t for t in planned if bad.get(t) or not has_result(t))


if __name__ == "__main__":
    print(",".join(broken(sys.argv[1], sys.argv[2], [t for t in sys.argv[3].split(",") if t])))
