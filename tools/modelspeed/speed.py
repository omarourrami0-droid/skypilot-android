"""How fast and how right is each free Gemini model on two small jobs of a phone agent? Prints one line per model, never a key."""
import base64, json, os, re, statistics, threading, time, urllib.error, urllib.request

BASE = "https://generativelanguage.googleapis.com/v1beta/"
KEY = os.environ["GEMINI_API_KEY"]
WANTED = ["gemini-helium", "gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.6-flash", "gemini-3-flash-preview", "gemini-3.5-flash-lite",
          "gemini-3.1-flash-lite", "gemini-2.5-flash-lite", "gemini-robotics-er-2-preview", "gemma-4-31b-it", "gemma-4-26b-a4b-it"]
ROUNDS, GAP = 3, 13  # 13 s apart: under 5 requests a minute, the lowest free limit
SCREEN = base64.b64encode(open(os.path.join(os.path.dirname(__file__), "screen.jpg"), "rb").read()).decode()
EVENTS = [("Conference in Tokyo", 4, 9), ("Conference meeting", 7, 9), ("Conference in Paris", 11, 15), ("Conference call London", 14, 16), ("Lunch with Sam", 20, 20)]
DAYS = len({d for n, a, b in EVENTS if "Conference" in n for d in range(a, b + 1)})
TAP = {"functionDeclarations": [{"name": "tap", "description": "Tap the screen. x and y go from 0 to 1000, from the top left corner.", "parameters": {
    "type": "OBJECT", "properties": {"x": {"type": "INTEGER"}, "y": {"type": "INTEGER"}}, "required": ["x", "y"]}}]}


def call(path, body=None):
    req = urllib.request.Request(BASE + path, data=json.dumps(body).encode() if body else None, headers={"x-goog-api-key": KEY, "Content-Type": "application/json"})
    start = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.status, json.load(r), time.monotonic() - start
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(errors="replace").replace(KEY, "***"), time.monotonic() - start
    except Exception as e:
        return 0, type(e).__name__, time.monotonic() - start


def thinking(model, level):
    if model.startswith("gemma"): return {}
    if "2.5" in model: return {"thinkingConfig": {"thinkingBudget": 0 if level == "minimal" else 1024}}
    return {"thinkingConfig": {"thinkingLevel": level}}


def job(kind, model, level):
    if kind == "step":
        body = {"contents": [{"role": "user", "parts": [{"inlineData": {"mimeType": "image/jpeg", "data": SCREEN}}, {"text": "Open the page 'Display size and text'. Call tap once."}]}],
                "tools": [TAP], "toolConfig": {"functionCallingConfig": {"mode": "ANY"}}}
    else:
        body = {"contents": [{"role": "user", "parts": [{"text": "My calendar for October:\n" + "\n".join(f"- {n}: Oct {a} to Oct {b}" for n, a, b in EVENTS) +
                "\nOn how many different days do I have a conference? End with the number alone on the last line."}]}]}
    body["generationConfig"] = thinking(model, level)
    return body


def right(kind, answer):
    parts = answer.get("candidates", [{}])[0].get("content", {}).get("parts", [])
    if kind == "step":
        a = next((p["functionCall"]["args"] for p in parts if "functionCall" in p), {})
        return a.get("x", 999) < 700 and 860 <= a.get("y", 0) <= 905
    text = "".join(p.get("text", "") for p in parts if not p.get("thought"))
    return (re.findall(r"\d+", text) or [""])[-1] == str(DAYS)


lines, lock = [], threading.Lock()


def measure(model, delay):
    time.sleep(delay)
    out, notes = {}, []
    levels = {"step": "minimal", "count": "low"}
    for kind in ("step", "count"):
        times, good = [], 0
        for _ in range(ROUNDS):
            status, answer, took = call(f"models/{model}:generateContent", job(kind, model, levels[kind]))
            if status == 400 and levels[kind] == "minimal":
                notes.append("no minimal"); levels[kind] = "low"; time.sleep(GAP)
                status, answer, took = call(f"models/{model}:generateContent", job(kind, model, "low"))
            if status == 200:
                times.append(took); good += right(kind, answer)
            else:
                quota = re.findall(r'"quota(?:Id|Value)": *"([^"]+)"', str(answer))
                notes.append(f"{status} {' '.join(quota) or str(answer)[:160]}".replace("\n", " "))
            time.sleep(GAP)
        out[kind] = f"{statistics.median(times):5.1f}s ({min(times):.1f}-{max(times):.1f}) right {good}/{len(times)}" if times else "no answer"
    with lock: lines.append(f"{model:30} step {out['step']:34} count {out['count']:34} {'; '.join(dict.fromkeys(notes))}")


status, listed, _ = call("models?pageSize=1000")
names = {m["name"].split("/")[1] for m in listed["models"]} if status == 200 else set()
print("conference days:", DAYS, "| models listed:", len(names), "| not listed:", [m for m in WANTED if m not in names])
threads = [threading.Thread(target=measure, args=(m, i)) for i, m in enumerate(m for m in WANTED if m in names)]
[t.start() for t in threads]; [t.join() for t in threads]
print("\n".join(sorted(lines)))
