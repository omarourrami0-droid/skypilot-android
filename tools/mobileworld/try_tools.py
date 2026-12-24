"""Calls SkyPilot's tools directly on the benchmark's phone, without any model: does a touch do what it should? Needs no key."""

import json
import re
import subprocess
import time

from mobile_world.runtime.client import AndroidEnvClient

from skypilot_agent import PKG, RECEIVER, SkyPilotAgent

CALL = """import json,sys,urllib.request
token, body = sys.stdin.read().split("\\n", 1)
r = urllib.request.Request("http://127.0.0.1:8765/mcp", body.encode(), {"Authorization": "Bearer " + token, "Content-Type": "application/json", "Accept": "application/json"})
print(urllib.request.urlopen(r, timeout=60).read().decode())"""

env = AndroidEnvClient("http://localhost:6800", "emulator-5554", step_wait_time=0.2)
env.switch_suite_family("mobile_world")
env.initialize_task(task_name="CheckInvoiceTask1")
agent = SkyPilotAgent(env=env)
agent.keys = {"key": "not-a-key"}
agent.set_up()
agent.sh(f"am start -n {PKG}/.MainActivity >/dev/null; sleep 2; am broadcast -n {RECEIVER} --ez computer true --ez token true")
time.sleep(3)
token = re.findall(r"token=(\S+)", agent.adb("logcat", "-d", "-s", "SkyPilotTest:I"))[-1]
agent.adb("forward", "tcp:8765", "tcp:8765")


def tool(name, **args):
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}})
    done = subprocess.run(["docker", "exec", "-i", agent.box, "python3", "-c", CALL], input=f"{token}\n{body}", capture_output=True, text=True, timeout=90)
    try:
        said = " ".join(c.get("text", "") for c in json.loads(done.stdout)["result"]["content"])
    except Exception:
        said = (done.stdout + done.stderr)[-300:].replace(token, "***")
    time.sleep(1.5)
    front = re.findall(r"mCurrentFocus=.*? (\S+)}", agent.sh("dumpsys window | grep mCurrentFocus"))
    print(f"{name} {args}\n   in front: {front}\n   {said[:420]}", flush=True)
    return said


def files():
    agent.sh("am force-stop com.google.android.documentsui")
    tool("open_app", query="Files")
    time.sleep(2)


print("== a real finger on invoice.pdf"); files(); agent.sh("input tap 540 734"); time.sleep(3)
print(agent.sh("dumpsys window | grep mCurrentFocus"), agent.adb("logcat", "-d", "-t", "12", "-s", "ActivityTaskManager:I")[-900:])
agent.adb("logcat", "-c")
for word, args in (("tap_text", {"text": "invoice.pdf"}), ("tap", {"x": 500, "y": 306}), ("tap_text", {"text": "28_report_Q4_2025.zip"}), ("long_press", {"x": 500, "y": 306})):
    print(f"== {word} {args}"); files(); tool(word, **args)
print(agent.adb("logcat", "-d", "-v", "time", "-s", "PhoneToolExecutor:I", "ActivityTaskManager:I", "AndroidRuntime:E")[-5000:])
