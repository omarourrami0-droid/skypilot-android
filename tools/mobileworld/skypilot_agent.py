"""SkyPilot as an agent for MobileWorld (github.com/Tongyi-MAI/MobileWorld).

MobileWorld usually asks an agent for one action after the other and carries it out itself. SkyPilot does its own looking and touching
on the phone. So this class gives it the task in the benchmark's own words, reports every step SkyPilot takes (as a "wait", with a
picture of the screen), and hands its answer over at the end. The benchmark itself is not changed, and it alone decides about success.
"""

import json
import os
import queue
import re
import subprocess
import threading
import time

import requests
from loguru import logger

from mobile_world.agents.base import BaseAgent
from mobile_world.runtime.utils.models import ANSWER, WAIT, JSONAction

PKG = "com.skypilot.agent"
RECEIVER = f"{PKG}/.testing.TestCommandReceiver"
SERVICE = f"{PKG}/{PKG}.accessibility.SkyPilotAccessibilityService"
APK = os.environ.get("SKYPILOT_APK", "/tmp/skypilot.apk")  # inside the container
MAX_STEPS = int(os.environ.get("SKYPILOT_MAX_STEPS", "50"))
QUIET_S, SILENT_S, TASK_S = 14, 60, 900
PROXY_PORT = 3129
LEDGER = os.environ.get("SKYPILOT_LEDGER", "used.json")
# Dollars for a million tokens: new input (with the cache write), cached input, output. From developers.openai.com/api/docs/pricing, December 2026.
PRICES = {"gpt-6-luna": (0.125, 0.01, 0.5), "gpt-6.1-terra": (1.25, 0.05, 5.0), "gpt-6.2-sol": (2.5, 0.1, 10.0)}
TIER = {"default": 1, "priority": 2, "ultrafast": 3}
VOICE_PER_MINUTE = 0.05
BUDGET = float(os.environ.get("BUDGET_USD") or 0)  # for the whole run; 0 means no limit
# The only words added to a task. Many tasks compare the answer with a fixed text.
ANSWER_RULE = "\n(If this asks for an answer, the result in report_result is only that answer, in the form asked for.)"


def container() -> str:
    names = subprocess.run(["docker", "ps", "--format", "{{.Names}}"], capture_output=True, text=True).stdout.split()
    return next(n for n in names if n.startswith("mobile_world"))


class SkyPilotAgent(BaseAgent):
    def __init__(self, model_name=None, llm_base_url=None, api_key=None, env=None, **kwargs):
        super().__init__()
        self.live_model = model_name or "GEMINI_LIVE_1"
        self.keys = {"key": os.environ.get("GEMINI_API_KEY", ""), "openai_key": os.environ.get("OPENAI_API_KEY", "")}
        # Only for GPT Live: the model that works behind the voice, OpenAI's service tier, and how long it thinks.
        self.settings = {k: os.environ[f"OPENAI_{k.upper()}"] for k in ("backend", "tier", "effort") if os.environ.get(f"OPENAI_{k.upper()}")}
        if os.environ.get("THINKING"):
            self.settings["thinking"] = os.environ["THINKING"]
        # MobileWorld loads this file anew for every task, so what the run has used so far is kept in a file.
        self.used = {"in": 0, "cached": 0, "out": 0, "answers": 0, "voice_s": 0}
        if os.path.exists(LEDGER):
            self.used = json.load(open(LEDGER))
        self.box = container()
        self.log = None

    def ensure_servers(self) -> None:
        """Mastodon, Mattermost and the shop run in Docker inside the container. When that has died, their tasks cannot work for anyone."""
        def alive():
            return subprocess.run(["docker", "exec", self.box, "docker", "info"], capture_output=True).returncode == 0
        if alive():
            return
        why = subprocess.run(["docker", "exec", self.box, "sh", "-c", "tail -5 /var/log/dockerd.err.log; free -m | head -2; df -h / | tail -1"], capture_output=True, text=True)
        logger.warning(f"Docker inside the container is down, starting it again. {why.stdout[-900:]}")
        subprocess.run(["docker", "exec", self.box, "sh", "-c", "update-alternatives --set iptables /usr/sbin/iptables-nft; rm -f /var/run/docker.pid; start-docker.sh"], capture_output=True, timeout=90)
        for _ in range(20):
            if alive():
                logger.info("Docker inside the container is back")
                return
            time.sleep(2)
        logger.error("Docker inside the container did not come back")

    def wait_for_phone(self) -> None:
        """The emulator freezes now and then. Without this, every task fails to start until it is back: once six in a row."""
        for _ in range(4):
            try:
                # The benchmark's own health check restarts an unhealthy phone and answers when that is done.
                if requests.get("http://localhost:6800/health", timeout=420).ok and "1" in self.sh("getprop sys.boot_completed", timeout=20):
                    return
            except (requests.RequestException, subprocess.TimeoutExpired) as e:
                logger.warning(f"Waiting for the phone: {type(e).__name__}")
            time.sleep(10)
        logger.error("The phone did not come back")

    def adb(self, *args, timeout=90) -> str:
        done = subprocess.run(["docker", "exec", self.box, "adb", "-s", "emulator-5554", *args], capture_output=True, timeout=timeout)
        return (done.stdout + done.stderr).decode("utf-8", "replace")

    def sh(self, command, timeout=60) -> str:
        return self.adb("shell", command, timeout=timeout)

    def set_up(self) -> None:
        """Every task starts from a snapshot of the phone without SkyPilot."""
        out = self.adb("install", "-r", "-g", APK, timeout=240)
        if "Success" not in out:
            raise RuntimeError(f"SkyPilot was not installed: {out[-300:]}")
        self.sh(f"settings put secure enabled_accessibility_services {SERVICE}; settings put secure accessibility_enabled 1; "
                "settings put global skypilot_allow_recording 1")
        # The model is reached through adb, as for agents that run beside the phone. Otherwise nothing could be done in flight mode.
        subprocess.run(["docker", "cp", os.path.join(os.path.dirname(os.path.abspath(__file__)), "tunnel.py"), f"{self.box}:/tmp/tunnel.py"], check=True)
        subprocess.run(["docker", "exec", "-d", self.box, "python3", "/tmp/tunnel.py", str(PROXY_PORT)], check=True)
        self.adb("reverse", f"tcp:{PROXY_PORT}", f"tcp:{PROXY_PORT}")
        extras = f"--ei proxy {PROXY_PORT} --ez benchmark true --es live_model {self.live_model} --es now {int(time.time() * 1000)}"
        self.sh(f"am broadcast -n {RECEIVER} {extras} " + " ".join(f"--es {k} '{v}'" for k, v in (self.keys | self.settings).items() if v))
        for _ in range(20):
            if SERVICE.split("/")[1] in self.sh("dumpsys accessibility | grep -A3 'Bound services'"):
                break
            time.sleep(1)
        else:
            logger.warning("The accessibility service is not bound")
        ready = self.adb("logcat", "-d", "-s", "SkyPilotTest:I")
        logger.info("SkyPilot: " + (re.findall(r"Benchmark ready.*", ready) or ["setup not confirmed"])[-1])

    def initialize_hook(self, instruction: str) -> None:
        self.stop_log()
        if self.used.get("idle", 0) >= 3:
            self.stop_the_run("three tasks in a row without a single step")
        self.set_up()
        self.steps, self.count, self.ended = queue.Queue(), 0, False
        self.began = self.last = time.time()
        self.reported, self.verdict, self.trouble, self.voice = None, None, None, 0
        self.adb("logcat", "-c")
        self.log = subprocess.Popen(["docker", "exec", self.box, "adb", "-s", "emulator-5554", "logcat", "-v", "brief", "-s", "SkyPilotService:I",
                                     "PhoneToolExecutor:I", "LiveInteractionsClient:I", "BidiLiveClient:I", "OpenAILiveClient:I"], stdout=subprocess.PIPE)
        threading.Thread(target=self.read, args=(self.log,), daemon=True).start()
        self.sh(f"run-as {PKG} rm -rf files/test-trace")
        words = (instruction + ANSWER_RULE).replace("'", "'\\''")
        self.sh(f"am start -n {PKG}/.MainActivity >/dev/null; sleep 2; am broadcast -n {RECEIVER} --es say '{words}'")

    def read(self, log) -> None:
        for raw in log.stdout:
            line = raw.decode("utf-8", "replace").strip()
            if m := re.search(r"Executing tool: (.*?)( \[fg=.*)?$", line):
                self.last = time.time()
                self.reported = None
                self.verdict = None
                self.steps.put(m[1])
            elif "Tool report_result done" in line:  # not when it begins: the answer may be counted a second time first
                self.reported = self.last = time.time()
            elif m := re.search(r"Advice from .*|No advice from .*|Nothing from the model.*|No answer check by .*|No second opinion.*", line):
                logger.info(f"SkyPilot: {m[0]}")
            elif m := re.search(r"Answer check: .*", line):
                self.last = time.time()
                logger.info(f"SkyPilot: {m[0]}")
            elif m := re.search(r"Approved without a person.*?: (\w+)", line):
                logger.info(f"SkyPilot: approved without a person: {m[1]}")
            elif m := re.search(r"Tool \w+ (?:refused|loop_status|replan).*|Tool \w+ done -> ok=false.*", line):
                logger.info(f"SkyPilot: {m[0][:220]}")
            elif m := re.search(r"(?:Second opinion|Check afterwards|Another voice): (?:done=)?(\w+).*|Task opened again: (\w+)|Model stopped early.*|Report completed=.*", line):
                logger.info(f"SkyPilot: {m[0][:260]}")
                self.last = time.time()
                if m[1] in ("true", "false") and "Another voice" not in m[0]:
                    self.verdict = m[1] == "true"
                elif m[2] == "false":  # the objection did not stand, so the task is over
                    self.verdict = True
                elif m[2] == "true":  # it goes on, and is not reported any more
                    self.reported = self.verdict = None
            elif m := re.search(r"Usage: in (\d+), cached (\d+), out (\d+)", line):
                for k, v in zip(("in", "cached", "out"), m.groups()):
                    self.used[k] += int(v)
                self.used["answers"] += 1
                json.dump(self.used, open(LEDGER, "w"))
            elif m := re.search(r"Voice so far: (\d+) s", line):
                self.voice = int(m[1])
            elif "Daily limit" in line:
                self.trouble = "daily limit"
            elif m := re.search(r"(invalid_api_key|insufficient_quota|billing_hard_limit_reached|API key not valid|model_not_found)", line):
                self.trouble = m[1]
            elif re.search(r"closed: \d+|WS closed|error", line, re.I):
                logger.info(f"SkyPilot: {line[:200]}")

    def cost(self) -> float:
        """What this run has cost so far with GPT Live, rather too high than too low."""
        fresh, cached, out = PRICES.get(self.settings.get("backend", "gpt-6.2-sol"), (10.0, 0.4, 40.0))
        tokens = (self.used["in"] - self.used["cached"]) * fresh + self.used["cached"] * cached + self.used["out"] * out
        minutes = (self.used["voice_s"] + max(self.voice, time.time() - self.began)) / 60
        return tokens / 1e6 * TIER.get(self.settings.get("tier", "priority"), 3) + minutes * VOICE_PER_MINUTE

    def is_over(self) -> bool:
        now = time.time()
        if self.reported and (self.verdict or now - max(self.reported, self.last) > QUIET_S):
            return True
        return now - self.last > SILENT_S or now - self.began > TASK_S

    def answer(self) -> str:
        words = self.sh(f"run-as {PKG} cat files/test-trace/words.tsv")
        rows = [r.split("\t", 2) for r in words.splitlines() if r.count("\t") >= 2]
        results = [r[2] for r in rows if r[1] == "RESULT"]
        said = [r[2] for r in rows if r[1] == "SKYPILOT"]
        return (results or [" ".join(said[-6:])])[-1]

    def stop_the_run(self, why: str) -> None:
        """A task the model could not work on is not a failed task: stop here and leave the rest for another day."""
        logger.error(f"Stopping the whole run: {why}")
        open(os.environ.get("SKYPILOT_STOPPED", "stopped.txt"), "w").write(why)
        os._exit(75)

    def predict(self, observation):
        while True:
            if BUDGET and self.cost() > BUDGET:
                self.trouble = f"budget of ${BUDGET} reached"
                self.sh(f"am broadcast -n {RECEIVER} --ez stop true")
            if self.trouble:
                self.stop_the_run(self.trouble)
            try:
                step = self.steps.get(timeout=0.5)
                self.count += 1
                if self.count >= MAX_STEPS:
                    return self.finish("step limit")
                return step, JSONAction(action_type=WAIT)
            except queue.Empty:
                if self.is_over():
                    return self.finish("reported" if self.reported else "silent")

    def finish(self, why: str):
        text = self.answer()
        self.sh(f"am broadcast -n {RECEIVER} --ez stop true")
        time.sleep(1)
        took = time.time() - self.began
        self.used["voice_s"] += int(max(self.voice, took))
        self.began, self.voice = time.time(), 0
        # Three tasks in a row without a single step are no failures of the model: something is broken, and going on tells nothing.
        self.used["idle"] = 0 if self.count else self.used.get("idle", 0) + 1
        json.dump(self.used, open(LEDGER, "w"))
        logger.info(f"SkyPilot ended ({why}) after {self.count} steps and {took:.0f} s: {text} | {self.used}" + (f" the run about ${self.cost():.3f}" if self.keys["openai_key"] else ""))
        return f"{why}: {text}", JSONAction(action_type=ANSWER, text=text)

    def stop_log(self) -> None:
        if self.log:
            self.log.terminate()
            self.log = None

    def reset(self) -> None:
        """After a task and before the next one is prepared."""
        self.stop_log()
        self.wait_for_phone()
        self.ensure_servers()
