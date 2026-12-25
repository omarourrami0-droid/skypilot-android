"""Checks on the benchmark's phone, without any model or key: when does the browser's sign-in end, and do the new tools do what they say?"""

import json
import re
import subprocess
import time
import traceback
import xml.etree.ElementTree as ET

from mobile_world.runtime.client import AndroidEnvClient

from skypilot_agent import PKG, RECEIVER, SkyPilotAgent

CALL = """import json,sys,urllib.request
token, body = sys.stdin.read().split("\\n", 1)
r = urllib.request.Request("http://127.0.0.1:8765/mcp", body.encode(), {"Authorization": "Bearer " + token, "Content-Type": "application/json", "Accept": "application/json"})
print(urllib.request.urlopen(r, timeout=60).read().decode())"""
env = AndroidEnvClient("http://localhost:6800", "emulator-5554", step_wait_time=0.2)
env.switch_suite_family("mobile_world")
agent = SkyPilotAgent(env=env)
agent.keys = {"key": "not-a-key"}
token = ""


def task(name, app=True):
    global token
    for _ in range(3):
        try:
            agent.wait_for_phone()
            env.initialize_task(task_name=name)
            break
        except Exception as e:
            print("   setup failed:", str(e)[:120], flush=True)
    if app:
        agent.set_up()
        agent.sh(f"am start -n {PKG}/.MainActivity >/dev/null; sleep 2; am broadcast -n {RECEIVER} --ez computer true --ez token true")
        time.sleep(3)
        token = re.findall(r"token=(\S+)", agent.adb("logcat", "-d", "-s", "SkyPilotTest:I"))[-1]
        agent.adb("forward", "tcp:8765", "tcp:8765")
        agent.sh("input keyevent HOME")


def tool(tool_name, /, **args):
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": tool_name, "arguments": args}})
    began = time.time()
    done = subprocess.run(["docker", "exec", "-i", agent.box, "python3", "-c", CALL], input=f"{token}\n{body}", capture_output=True, text=True, timeout=90)
    try:
        said = " ".join(c.get("text", "") for c in json.loads(done.stdout)["result"]["content"])
    except Exception:
        said = (done.stdout + done.stderr)[-300:].replace(token, "***")
    head = re.sub(r'"(?:screen_now|elements)":.*', "", said)
    print(f"{tool_name} {args} [{time.time() - began:.1f} s]\n      {head[:520]}", flush=True)
    return said


def dump():
    agent.sh("uiautomator dump /sdcard/w.xml >/dev/null 2>&1")
    raw = agent.sh("cat /sdcard/w.xml")
    try:
        return list(ET.fromstring(raw[raw.index("<?xml"):]).iter("node"))
    except Exception as e:
        print("no dump:", type(e).__name__, raw[:200])
        return []


def show(nodes, keep=lambda n: True, limit=70):
    for n in [n for n in nodes if keep(n)][:limit]:
        a = n.attrib
        flags = "".join(k[0].upper() if a.get(k) == "true" else "-" for k in ("clickable", "selected", "enabled")) + ("K" if a.get("checked") == "true" else "k" if a.get("checkable") == "true" else "-")
        print(f"   {flags} {a['class'].split('.')[-1]:14} {a['bounds']:26} {a['resource-id'].split('/')[-1]:22} {(a['text'] or a['content-desc'])[:60]!r}", flush=True)


def middle(n):
    l, t, r, b = map(int, re.findall(r"-?\d+", n.attrib["bounds"]))
    return (l + r) // 2, (t + b) // 2


def finger(n, hold=False):
    x, y = middle(n)
    agent.sh(f"input swipe {x} {y} {x} {y} 900" if hold else f"input tap {x} {y}")
    time.sleep(2.5)


def find(nodes, *words):
    return [n for n in nodes if any(w.lower() in (n.attrib["text"] + "|" + n.attrib["content-desc"]).lower() for w in words)]


def part(title, work):
    print(f"\n== {title}", flush=True)
    try:
        work()
    except Exception:
        print(traceback.format_exc()[-900:], flush=True)


def seen(r):
    return re.findall(r'"label":"([^"]{1,60})"', r)


def typing():
    task("SendInterviewEmailTask")
    r = tool("open_app", query="email"); time.sleep(4)
    r = tool("tap_text", text="Compose"); time.sleep(2); r = tool("see_screen", include_image=False)
    epoch = int(re.findall(r'"epoch":(\d+)', r)[0]); fields = re.findall(r'"id":(\d+),"label":"([^"]*)"[^{}]*?"editable":true', r); print("   fields:", fields)
    r = tool("type_text", element_id=int(fields[-1][0]), epoch=epoch, text="The first part."); print("   ", re.findall(r'"field_now":"[^"]*"', r))
    r = tool("type_text", text=" The second part."); print("   ", re.findall(r'"field_now":"[^"]*"', r))
    r = tool("type_text", text=" And a third."); print("   ", re.findall(r'"field_now":"[^"]*"', r))
    r = tool("tap_text", text="Send")
    t = time.time(); r = tool("tap", x=694, y=86); print("   attach:", seen(r)[-6:])
    t = time.time(); r = tool("tap_text", text="Files"); print(f"   picker after {time.time() - t:.1f} s:", re.findall(r'"app_package":"[^"]*"|"screen_changed":\w+', r), seen(r)[6:16])
    r = tool("tap_text", text="Show roots"); print("   menu:", seen(r)[:14])


def storage():
    task("MastodonNewFilterTask")
    r = tool("open_app", query="Files"); print("   shows:", seen(r)[5:24])
    r = tool("read_file", name="filter_BCS.txt"); print("   ", r[:500])
    r = tool("read_file", name="21_archive_20250711.zip"); print("   ", r[:300])


def pile():
    task("CartManagementTask")
    tool("open_app", query="淘店"); time.sleep(5)
    r = tool("see_screen", include_image=False); print("   home:", len(seen(r)), seen(r)[6:12])
    r = tool("tap_text", text="分类"); time.sleep(3); r = tool("see_screen", include_image=False); print("   categories:", len(seen(r)), seen(r)[5:30])
    r = tool("tap_text", text="首页"); time.sleep(3); r = tool("see_screen", include_image=False); print("   home again:", len(seen(r)), seen(r)[5:20])
    r = tool("tap_text", text="购物车"); time.sleep(3); r = tool("see_screen", include_image=False); print("   login:", len(seen(r)), seen(r)[5:30])


def switch():
    task("MastodonFavoriteTootsTask")
    tool("open_app", query="Mastodon"); time.sleep(4)
    r = tool("tap_text", text="Favorite"); print("   ", re.findall(r'"(?:now_selected|switched)":[^,]+', r))
    r = tool("tap_text", text="Favorite"); r = tool("tap_text", text="Favorite"); print("   ", re.findall(r'"(?:now_selected|switched)":[^,]+', r))
    r = tool("tap_text", text="Explore"); r = tool("tap_text", text="Home"); r = tool("tap_text", text="Home"); print("   tabs:", re.findall(r'"(?:ok|now_selected|switched|error)":[^,]+', r)[:3])


def side_menu():
    task("ReviewPaperEmailTask")
    tool("open_app", query="Files")
    r = tool("tap_text", text="Show roots"); print("   menu:", seen(r)[5:26])
    r = tool("tap_text", text="Downloads"); print("   shows:", seen(r)[5:20])
    r = tool("tap_text", text="Show roots"); r = tool("tap_text", text="sdk_gphone64_x86_64"); print("   shows:", seen(r)[5:20])
    r = tool("scroll", direction="down", amount="large"); r = tool("tap_text", text="Show roots"); print("   menu after scrolling:", seen(r)[5:14])
    r = tool("press_key", key="back"); r = tool("tap_text", text="Documents", occurrence=0); print("   folder:", seen(r)[5:24])


part("typing in parts, a late picker", typing)
part("the side menu", side_menu)
part("a star", switch)
print(agent.adb("logcat", "-d", "-v", "time", "-s", "AndroidRuntime:E")[-1500:])
print("DUMP DONE")
