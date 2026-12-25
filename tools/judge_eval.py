"""How good are free models at saying whether a finished task is really finished? Recorded tasks whose result is known, no phone needed."""

import base64
import collections
import concurrent.futures as cf
import glob
import json
import os
import random
import re
import statistics
import sys
import time
import urllib.error
import urllib.request

KEY = os.environ["GEMINI_API_KEY"]
BASE = "https://generativelanguage.googleapis.com/v1beta/"


def call(path, body=None, timeout=90):
    r = urllib.request.Request(BASE + path, json.dumps(body).encode() if body else None, {"x-goog-api-key": KEY, "Content-Type": "application/json"})
    try:
        return 200, json.loads(urllib.request.urlopen(r, timeout=timeout).read())
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")
    except Exception as e:
        return 0, type(e).__name__


code, listed = call("models?pageSize=1000")
names = [m["name"].split("/")[1] for m in listed["models"] if "generateContent" in m.get("supportedGenerationMethods", [])]
print("models that answer:", ", ".join(n for n in names if not re.search(r"image|tts|embedding|lyria|veo|audio", n)))

kt = open(sys.argv[1], encoding="utf-8").read()
kt = kt[kt.index("val prompt ="):kt.index("val schema =")]
PROMPT = "".join(json.loads('"' + s + '"') for s in re.findall(r'"((?:[^"\\]|\\.)*)"', kt))
SCHEMA = {"type": "OBJECT", "properties": {"done": {"type": "BOOLEAN"}, "missing": {"type": "STRING"}, "kind": {"type": "STRING", "enum": ["wrong_on_screen", "wrong_answer", "never_done", "not_visible"]}},
          "required": ["done", "missing", "kind"]}

cases = []
for f in glob.glob(sys.argv[2] + "/**/result.txt", recursive=True):
    d = os.path.dirname(f)
    if "backup" in d or not os.path.exists(d + "/traj.json"):
        continue
    score = re.search(r"score: *([\d.]+)", open(f, encoding="utf-8", errors="replace").read())
    tr = json.load(open(d + "/traj.json", encoding="utf-8"))
    steps = tr.get("0", tr).get("traj", [])
    if not score or not steps or not str(steps[-1].get("prediction", "")).startswith("reported:"):
        continue
    pics = sorted(glob.glob(d + "/screenshots/*.jpg"), key=lambda p: int(re.findall(r"-(\d+)\.jpg$", p)[0]))
    if len(pics) < 3:
        continue
    cases.append({"task": os.path.basename(d), "ok": float(score[1]) == 1, "goal": steps[0]["task_goal"], "claim": steps[-1]["prediction"][9:].strip(),
                  "steps": ", ".join(str(s.get("prediction", ""))[:110] for s in steps[:-1])[-2400:], "pics": pics})
random.seed(4)
bad, good = [c for c in cases if not c["ok"]], [c for c in cases if c["ok"]]
random.shuffle(bad), random.shuffle(good)
cases = bad[:70] + good[:55]
print(len(cases), "cases,", sum(c["ok"] for c in cases), "of them right")


def ask(model, level, pictures, c):
    p = PROMPT.replace("$request", c["goal"]).replace("$claim", c["claim"]).replace("$steps", c["steps"])
    chosen = c["pics"][-1:] if pictures == 1 else [c["pics"][-1 - i * max(1, len(c["pics"]) // 6)] for i in reversed(range(pictures)) if i * max(1, len(c["pics"]) // 6) < len(c["pics"])]
    if pictures > 1:
        p = p.replace("Judge only from the picture of the phone's screen after its last step.", "The pictures show the phone's screen at some moments of the work, the last one after its last step.")
    parts = [{"text": p}] + [{"inline_data": {"mime_type": "image/jpeg", "data": base64.b64encode(open(x, "rb").read()).decode()}} for x in chosen]
    body = {"contents": [{"role": "user", "parts": parts}], "generationConfig": {"temperature": 0, "responseMimeType": "application/json", "responseSchema": SCHEMA, "thinkingConfig": {"thinkingLevel": level}}}
    began = time.time()
    for attempt in range(3):
        code, r = call(f"models/{model}:generateContent", body)
        if code == 200:
            try:
                text = "".join(x.get("text", "") for x in r["candidates"][0]["content"]["parts"] if not x.get("thought"))
                v = json.loads(text[text.index("{"):text.rindex("}") + 1])
                return {"v": v, "s": time.time() - began, "in": r["usageMetadata"].get("promptTokenCount"), "out": r["usageMetadata"].get("candidatesTokenCount", 0), "think": r["usageMetadata"].get("thoughtsTokenCount", 0)}
            except Exception as e:
                return {"err": f"unreadable {type(e).__name__} {str(r)[:160]}"}
        why = " ".join(re.findall(r'"quotaId": "([^"]+)"|"quotaValue": "([^"]+)"', r)[0] if isinstance(r, str) and "quotaId" in r else [str(r)[:140].replace("\n", " ")])
        if code == 429 and "PerDay" in why:
            return {"err": f"429 {why}"}
        time.sleep(12 if code == 429 else 4)
        last = f"{code} {why}"
    return {"err": last}


for model, level, pictures, workers in (("gemma-4-31b-it", "high", 1, 4), ("gemma-4-31b-it", "high", 3, 4), ("gemma-4-26b-a4b-it", "high", 3, 4), ("gemma-4-31b-it", "minimal", 1, 4), ("gemini-3.1-flash-lite", "low", 1, 3)):
    if model not in names:
        print(f"\n== {model} is not offered to this key"); continue
    began = time.time()
    with cf.ThreadPoolExecutor(workers) as ex:
        out = list(ex.map(lambda c: ask(model, level, pictures, c), cases))
    ok = [(c, o) for c, o in zip(cases, out) if "v" in o]
    errs = collections.Counter(re.sub(r"\d{5,}", "#", o["err"])[:150] for o in out if "err" in o)
    print(f"\n== {model} thinking {level}, {pictures} picture(s): {len(ok)} answers in {time.time() - began:.0f} s; errors {dict(errs)}")
    if not ok:
        continue
    secs = sorted(o["s"] for _, o in ok)
    print(f"   seconds: half within {statistics.median(secs):.1f}, nine of ten within {secs[int(len(secs) * .9)]:.1f}; tokens in {statistics.median(o['in'] or 0 for _, o in ok):.0f}, thought {statistics.median(o['think'] or 0 for _, o in ok):.0f}")
    for right in (False, True):
        group = [(c, o) for c, o in ok if c["ok"] == right]
        said = [(c, o) for c, o in group if not o["v"]["done"]]
        kinds = collections.Counter(o["v"].get("kind") for _, o in said)
        print(f"   {'right' if right else 'WRONG'} work: {len(group)}, objected to {len(said)} = {100 * len(said) / max(1, len(group)):.0f} %  {dict(kinds)}")
        for c, o in said[:60 if not right else 25]:
            print(f"      {c['task'][:38]:38} {o['v'].get('kind')}: {o['v']['missing'][:170]}")
