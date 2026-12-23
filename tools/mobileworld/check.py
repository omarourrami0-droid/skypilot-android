"""Before a key is spent: is the phone what SkyPilot needs, and does the app come up on it?"""

import subprocess
import time

from mobile_world.runtime.client import AndroidEnvClient

from skypilot_agent import PKG, RECEIVER, SkyPilotAgent

env = AndroidEnvClient("http://localhost:6800", "emulator-5554", step_wait_time=0.2)
env.switch_suite_family("mobile_world")
tasks = env.get_suite_task_list(enable_mcp=False, enable_user_interaction=False)
print(len(tasks), "GUI-only tasks")
open("all_tasks.txt", "w").write("\n".join(tasks) + "\n")
print("goal:", env.get_task_goal(task_type="AdjustBrightnessMaximumTask"))
env.initialize_task(task_name="AdjustBrightnessMaximumTask")
agent = SkyPilotAgent(env=env)
agent.keys = {"key": "not-a-key"}  # Google has to answer, and has to refuse it: that proves the connection in spite of the phone's old date
print(agent.sh("date; getprop ro.build.version.release; wm size; getprop ro.hardware; getprop ro.build.fingerprint"))
started = time.time()
agent.set_up()
print(f"installed and set up in {time.time() - started:.0f} s")
print(agent.adb("logcat", "-d", "-s", "SkyPilotTest:V", "SkyPilotA11yService:V", "AndroidRuntime:E")[-1500:])
agent.adb("logcat", "-c")
agent.sh(f"am start -n {PKG}/.MainActivity >/dev/null; sleep 2; am broadcast -n {RECEIVER} --es say 'Turn the brightness up'")
time.sleep(15)
print(agent.sh("dumpsys window | grep mCurrentFocus"))
log = agent.adb("logcat", "-d", "-v", "brief", "-s", "LiveInteractionsClient:V", "SkyPilotService:I", "SkyPilotTest:V", "AndroidRuntime:E")
print(log[-3500:])
agent.sh(f"am broadcast -n {RECEIVER} --ez stop true")
assert "FATAL EXCEPTION" not in log, "SkyPilot crashed"
bad = [w for w in ("CertificateException", "CERTIFICATE", "UnknownHost", "Trust anchor") if w in log]
assert not bad, f"no connection to Google: {bad}"
agent.ensure_servers()
print(subprocess.run(["docker", "exec", agent.box, "sh", "-c", "docker info 2>&1 | grep -E 'Server Version|Storage|Images|ERROR'; docker images | head; free -m | head -2; df -h / | tail -1"], capture_output=True, text=True).stdout)
print("CHECK DONE")
