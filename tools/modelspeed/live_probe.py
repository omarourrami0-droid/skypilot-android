"""Does Gemini 4 Live work with deeper thinking and SkyPilot's tools? One spoken task per session, the first two steps answered, nothing executed."""
import asyncio, base64, copy, json, os, sys, time
import websockets

KEY = os.environ["GEMINI_API_KEY"]; HERE = os.path.dirname(os.path.abspath(__file__))
URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
TOOLS = json.load(open(HERE + "/tools.json", encoding="utf-8")); SYSTEM = open(HERE + "/system.txt", encoding="utf-8").read()
JPEG = base64.b64encode(open(HERE + "/screen.jpg", "rb").read()).decode()
TASK = "Turn the screen's font size up to the maximum."


def setup(level, kind="full"):
    s = {"model": "models/gemini-4-live", "generationConfig": {"responseModalities": ["AUDIO"], "thinkingConfig": {"thinkingLevel": level}}, "outputAudioTranscription": {},
         "systemInstruction": {"parts": [{"text": SYSTEM}]}, "tools": copy.deepcopy(TOOLS), "contextWindowCompression": {"slidingWindow": {}}, "sessionResumption": {}}
    if kind == "example":
        s["systemInstruction"] = {"parts": [{"text": "You operate the user's phone with your tools."}]}; s.pop("contextWindowCompression"); s.pop("sessionResumption")
        s["tools"] = [{"functionDeclarations": [{"name": "open_app", "description": "Open an app on the phone.", "behavior": "NON_BLOCKING", "parameters": {"type": "OBJECT", "properties": {"query": {"type": "STRING"}}, "required": ["query"]}}]}]
    if kind == "old empty schemas":
        for d in s["tools"][0]["functionDeclarations"]: d.setdefault("parameters", {"type": "OBJECT", "properties": {}})
    if kind == "plain session": s.pop("contextWindowCompression"); s.pop("sessionResumption")
    return s


async def run(name, level, kind, picture=True):
    log, said, calls, statuses, unknown = [], "", [], [], set(); t0 = None
    try:
        async with websockets.connect(URL, additional_headers={"x-goog-api-key": KEY}, max_size=None, open_timeout=15) as ws:
            await ws.send(json.dumps({"setup": setup(level, kind)}))
            first = json.loads(await asyncio.wait_for(ws.recv(), 20))
            if "setupComplete" not in first: return f"{name}: no setup: {json.dumps(first)[:200]}"
            t0 = time.monotonic(); since = t0; answered = 0
            await ws.send(json.dumps({"clientContent": {"turns": [{"role": "user", "parts": [{"text": TASK}]}], "turnComplete": True}}))
            while time.monotonic() - t0 < 50:
                try: m = json.loads(await asyncio.wait_for(ws.recv(), 25))
                except asyncio.TimeoutError: log.append("silent 25 s"); break
                sc = m.get("serverContent", {}); said += (sc.get("outputTranscription") or {}).get("text", "")
                if sc.get("interactionStatus"): statuses.append(f"{sc['interactionStatus']}@{time.monotonic()-t0:.1f}")
                if sc.get("turnComplete"): statuses.append(f"turnComplete@{time.monotonic()-t0:.1f}")
                unknown |= set(m) - {"serverContent", "toolCall", "sessionResumptionUpdate", "usageMetadata"}
                for c in (m.get("toolCall") or {}).get("functionCalls", []):
                    now = time.monotonic(); calls.append(f"{c['name']}({json.dumps(c.get('args'), ensure_ascii=False)[:110]}) after {now-since:.1f}s")
                    if answered >= 3: return line(name, calls, said, statuses, log, unknown)
                    answered += 1; r = {"id": c["id"], "name": c["name"], "response": {"ok": True, "screen_changed": True, "app": "Settings", "elements": [{"id": 7, "label": "Display size and text", "x": 281, "y": 882, "clickable": True}]}}
                    if picture: r["parts"] = [{"inlineData": {"mimeType": "image/jpeg", "data": JPEG}}]
                    await ws.send(json.dumps({"toolResponse": {"functionResponses": [r]}})); since = time.monotonic()
                if any(s.startswith(("IDLE", "INTERACTION_STATUS_IDLE")) for s in statuses) and not calls: break
                if level == "MINIMAL" and sc.get("turnComplete") and not calls: break
    except Exception as e: log.append(f"{type(e).__name__}: {str(e)[:200]}".replace(KEY, "***"))
    return line(name, calls, said, statuses, log, unknown)


def line(name, calls, said, statuses, log, unknown): return f"== {name}\n   calls: {calls}\n   said: {said[:260]!r}\n   status: {statuses[:12]}\n   other: {log} {sorted(unknown)}"


async def main():
    plan = [("example, low", "LOW", "example", True), ("full, minimal", "MINIMAL", "full", True), ("full, low", "LOW", "full", True), ("full, low, old empty schemas", "LOW", "old empty schemas", True),
            ("full, low, answers without pictures", "LOW", "full", False), ("full, low, plain session", "LOW", "plain session", True), ("full, medium", "MEDIUM", "full", True), ("full, high", "HIGH", "full", True)] * 2
    gate = asyncio.Semaphore(4)
    async def one(p):
        async with gate: return await run(*p)
    for text in await asyncio.gather(*(one(p) for p in plan)): print(text, flush=True)

asyncio.run(main())
