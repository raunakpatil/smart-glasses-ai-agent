"""A stand-in Hermes whose voice line is a real WebRTC call. It plays a scripted user to the app on the emulator and checks every reply.
Usage: voice.py results.txt   (exits 0 when every check passed)"""
import asyncio, base64, json, sys, time
from aiohttp import web
from aiortc import RTCConfiguration, RTCPeerConnection, RTCSessionDescription
from aiortc.mediastreams import AudioStreamTrack

out, results, finished = sys.argv[1], [], asyncio.Event()
watch = "watch" in sys.argv[2:]  # the script for the watch, see watch.sh
calls, released, asked, audio, loud = 0, [], [], 0, []

def check(name, ok, detail=""):
    results.append(ok)
    line = f"{'PASS' if ok else 'FAIL'} {name} {detail}".strip()
    print(line, flush=True)
    open(out, "a").write(line + "\n")

async def hear(track):
    global audio
    try:
        while True:
            f = await track.recv()
            audio += 1
            if watch and abs(f.to_ndarray().astype("int32")).max() > 1500: loud.append(time.time())
    except Exception as e:
        print("sound ended:", repr(e), flush=True)

async def session(request):
    global calls
    body = await request.json()
    calls += 1
    n = calls
    notes = json.dumps(body.get("history", []))
    pc = RTCPeerConnection(RTCConfiguration(iceServers=[]))
    pc.addTrack(AudioStreamTrack())
    pc.on("track", lambda t: asyncio.ensure_future(hear(t)))
    pc.on("connectionstatechange", lambda: print(f"call {n}: {pc.connectionState}", flush=True))

    @pc.on("datachannel")
    def on_channel(ch):
        replies = asyncio.Queue()
        ch.on("message", lambda m: replies.put_nowait(json.loads(m)))
        asyncio.ensure_future(((wrist if n == 1 else held if n == 2 else noise) if watch else first if n == 1 else second if n == 2 else third)(ch, replies, notes))

    await pc.setRemoteDescription(RTCSessionDescription(body["sdp"], "offer"))
    await pc.setLocalDescription(await pc.createAnswer())
    return web.json_response({"ok": True, "transport": {"sdp": pc.localDescription.sdp}, "protocol": "frameless_bidi",
                              "greeting": "Hello there" if n == 1 else "", "release_id": f"call-{n}"})

def heard(ch, text):
    ch.send(json.dumps({"type": "input_transcript.added", "item": {"text": text}}))

async def ask(ch, replies, number, text):
    heard(ch, text)
    ch.send(json.dumps({"type": "delegation.created", "item": {"type": "delegation", "target": "client", "id": f"d{number}"}}))
    said, end = "", time.time() + 60
    while time.time() < end:
        try:
            m = await asyncio.wait_for(replies.get(), 4 if said else 60)
        except asyncio.TimeoutError:
            break
        if m.get("delegation_item_id") == f"d{number}":
            said += m["content"][0]["text"]
    if ch.readyState == "open":  # changing mode closes the call
        ch.send(json.dumps({"type": "output_transcript.added", "item": {"text": said}}))
    return said

async def first(ch, replies, notes):
    try:
        hello = await asyncio.wait_for(replies.get(), 20)
        check("greeting is spoken", hello.get("type") == "session.context.append" and "Hello there" in json.dumps(hello))
        check("voice gets the glasses instructions", "smart glasses" in notes and "Your name is Kish" in notes and '"developer"' in notes)
        r = await ask(ch, replies, 1, "Set a timer for twenty seconds"); check("timer", r == "Timer set for 20 seconds.", r)
        r = await ask(ch, replies, 2, "What's the weather today?"); check("question goes to Hermes", r == "Fake answer 1." and "weather" in asked[-1], r)
        r = await ask(ch, replies, 3, "What am I looking at?"); check("photo reaches Hermes during a call", r.startswith("Fake answer") and len(photos) == 1 and photos[0][:2] == b"\xff\xd8" and attached[-1], r)
        r = await ask(ch, replies, 31, "Text the landlord that rent's two days late. Be nice."); check("text is read back first", r == 'To Ravi Landlord: "Hi Ravi, sorry, rent will be two days late." Shall I send it?', r)
        r = await ask(ch, replies, 32, "Make it shorter"); check("text can be changed", r == 'To Ravi Landlord: "Rent is two days late, sorry!" Shall I send it?', r)
        heard(ch, "Yes, send it")  # not handed over, as the voice sometimes does
        m = await asyncio.wait_for(replies.get(), 10); check("yes sends it", "Sent to Ravi Landlord" in json.dumps(m), json.dumps(m)[-90:])
        ch.send(json.dumps({"type": "output_transcript.added", "item": {"text": "Sent."}}))
        r = await ask(ch, replies, 33, "Book the 7 am to Mumbai tomorrow"); check("booking link goes to the phone", r == "The 7 am has seats. It's on your phone to finish.", r)
        r = await ask(ch, replies, 34, "Where did I leave my keys?"); check("remembers what was seen", "Fake answer" in r and "What the user's glasses saw" in asked[-1] and "Looked" in asked[-1], r)
        r = await ask(ch, replies, 35, "Show the score on my laptop"); check("PC not paired is explained", "isn't connected" in r, r)
        r = await ask(ch, replies, 4, "Turn the TV off"); check("TV not paired is explained", "isn't connected" in r, r)
        for ws in list(sockets): await ws.close()
        await asyncio.sleep(1)
        began = time.time(); r = await ask(ch, replies, 5, "Tell me a joke"); took = time.time() - began
        check("recovers quickly from a dropped Hermes line", r.startswith("Fake answer") and took < 9, f"{r} {took:.0f}s")
        r = await ask(ch, replies, 6, "ಕನ್ನಡ " * 3); check("long Kannada answer arrives whole", r.strip() == KANNADA.strip(), f"{len(r)} letters")
        check("microphone sound reaches the voice", audio > 100, f"{audio} frames")
        r = await ask(ch, replies, 7, "Switch to tour guide mode"); check("mode switch is confirmed", r.startswith("Tour guide mode"), r)
        await asyncio.sleep(40)
        if calls < 2: check("call reopens in the new mode", False); finished.set()
    except Exception as e:
        check("first call", False, repr(e)); finished.set()

async def second(ch, replies, notes):
    try:
        check("call reopens in the new mode", "TOUR GUIDE MODE" in notes)
        check("first call was released", released == ["call-1"], str(released))
        r = await ask(ch, replies, 1, "Tell me when my bus shows up"); check("starts watching", "tell you" in r, r)
        for _ in range(60):
            await asyncio.sleep(1)
            if watched >= 2: break
        check("watches after the call", watched >= 2 and "call-2" in released, f"{watched} looks")
        open(out, "a").write("WATCHED\n")
    except Exception as e:
        check("second call", False, repr(e)); finished.set()

async def third(ch, replies, notes):
    try:
        await asyncio.sleep(4)
        heard(ch, "Okay, bye")
        for _ in range(20):
            await asyncio.sleep(1)
            if "call-3" in released: break
        check("bye hangs up", "call-3" in released, str(released))
        await asyncio.sleep(1)
    except Exception as e:
        check("third call", False, repr(e))
    finished.set()

async def wrist(ch, replies, notes):
    """Talks while watch.sh presses the buttons on the watch."""
    try:
        await asyncio.sleep(3)
        r = await ask(ch, replies, 1, "What's the weather today?"); check("answer is spoken during a call from the watch", r.startswith("Fake answer"), r)
        await asyncio.sleep(20)
        r = await ask(ch, replies, 2, "What am I looking at?"); check("photo question", len(photos) == 1, r)
        await asyncio.sleep(20)
        r = await ask(ch, replies, 3, "Text the landlord that rent's two days late. Be nice."); check("text is read back", "Shall I send it?" in r, r)
        while not replies.empty(): replies.get_nowait()
        said = ""
        for _ in range(12):
            try: said += json.dumps(await asyncio.wait_for(replies.get(), 10))
            except asyncio.TimeoutError: pass
            if "Sent to Ravi" in said: break
        check("Send on the watch is confirmed in the glasses", "Sent to Ravi Landlord" in said, said[-90:])
        r = await ask(ch, replies, 4, "Book the 7 am to Mumbai tomorrow"); check("booking during the call", "It's on your phone" in r, r)
        for _ in range(90):
            await asyncio.sleep(1)
            if released: break
        check("Stop on the watch ends the call", bool(released), str(released))
    except Exception as e:
        check("call from the watch", False, repr(e))

def replied(replies):
    said, to = "", None
    while not replies.empty():
        m = replies.get_nowait()
        if m.get("channel") == "speakable": said += m["content"][0]["text"]; to = m.get("delegation_item_id")
    return said, to

async def held(ch, replies, notes):
    """The microphone button is held on the watch: listen, stay silent, answer after letting go."""
    try:
        check("button mode is explained to the voice", "BUTTON MODE" in notes)
        loud.clear()
        for _ in range(300):
            await asyncio.sleep(0.1)
            if len(loud) > 20: break
        check("words said while holding reach the voice", len(loud) > 20, f"{len(loud)} loud frames")
        heard(ch, "What time does")
        ch.send(json.dumps({"type": "delegation.created", "item": {"type": "delegation", "target": "client", "id": "h1"}}))
        ch.send(json.dumps({"type": "output_transcript.added", "item": {"text": "Hmm"}}))
        await asyncio.sleep(1.5)
        heard(ch, " the shop close?")
        check("nothing is answered while holding", replied(replies)[0] == "")
        for _ in range(200):
            await asyncio.sleep(0.1)
            said, to = replied(replies)
            if said: break
        check("answers after letting go", said.startswith("Fake answer") and to == "h1" and "What time does the shop close?" in asked[-1] and "listen button" in asked[-1], f"{said} {to}")
        await asyncio.sleep(1.5); loud.clear(); await asyncio.sleep(2)
        check("the line hears nothing between questions", len(loud) == 0, f"{len(loud)} loud frames")
        open(out, "a").write("HELD\n")
    except Exception as e:
        check("held call", False, repr(e))

sounded = False
async def noise(ch, replies, notes):
    """A sound without words, after two shakes. Later calls hear nothing."""
    global sounded
    if sounded: return
    sounded = True
    try:
        for _ in range(600):
            await asyncio.sleep(0.1)
            said, to = replied(replies)
            if said: break
        check("names a sound without words", said.startswith("Fake answer") and "No words were heard" in asked[-1] and ("iren" in asked[-1] or "Sine wave" in asked[-1]), asked[-1][-420:-150])
    except Exception as e:
        check("sound call", False, repr(e))

KANNADA = "ನಮಸ್ಕಾರ ಗುರು, today weather ಚೆನ್ನಾಗಿದೆ. " * 25
sockets, photos, attached, watched = set(), [], [], 0

async def chat(request):
    ws = web.WebSocketResponse(max_msg_size=0); await ws.prepare(request); sockets.add(ws)
    async for m in ws:
        q = json.loads(m.data); p = q.get("params", {}); r = {}
        if q["method"] == "session.create": r = {"session_id": "s"}
        if q["method"] == "image.attach_bytes":
            photos.append(base64.b64decode(p["content_base64"])); r = {"path": "/tmp/p.jpg", "mime": "image/jpeg"}
            open(out.replace("results.txt", "photo-in-call.jpg"), "wb").write(photos[-1])
        if q["method"] == "prompt.submit":
            attached.append(bool(p.get("attachments")))
            asked.append(p["text"]); r = {"admission_id": f"a{len(asked)}"}
        await ws.send_str(json.dumps({"jsonrpc": "2.0", "id": q["id"], "result": r}))
        if "admission_id" in r:
            global watched
            said = p["text"]
            special = None
            if "Automatic check" in said:
                watched += 1; special = "NO" if watched < 2 else "YES. Your bus is here, number 96."
            elif "Rewrite this text" in said: special = '{"to": "x", "text": "Rent is two days late, sorry!"}'
            elif "send a text message" in said: special = '```json\n{"to": "landlord", "text": "Hi Ravi, sorry, rent will be two days late."}\n```'
            elif "Booking rules" in said: special = "The 7 am has seats.\nLINK: https://example.com/book"
            text = special if special else KANNADA if "ಕನ್ನಡ" in p["text"] else f"Fake answer {len(asked)}."
            await ws.send_str(json.dumps({"jsonrpc": "2.0", "method": "event", "params": {"type": "message.complete", **r, "payload": {"text": text}}}))
    sockets.discard(ws)
    return ws

async def release(request):
    released.append((await request.json())["release_id"]); return web.json_response({"ok": True})

MEMORIES = ["Likes strong filter coffee", "Plays cricket on weekends", "The user lives in Melbourne", "Learning chess openings"]
async def graph(request):
    return web.json_response({"nodes": [{"id": f"memory:profile:{i}:x", "kind": "memory"} for i in range(len(MEMORIES))],
                              "memory": [{"title": m[:20], "body": m} for m in MEMORIES]})
async def voices(request): return web.json_response({"engines": {"gpt-live": {"available": True, "model": "gpt-live-1"}}})
async def model(request): return web.json_response({"model": "openai/gpt-6.2-sol", "provider": "nous"})
async def status(request): return web.json_response({"ok": True})
async def ticket(request): return web.json_response({"ticket": "t"})

async def main():
    app = web.Application()
    app.add_routes([web.get("/api/status", status), web.post("/api/audio/voice-live/session", session),
                    web.post("/api/audio/voice-live/release", release), web.get("/api/learning/graph", graph),
                    web.get("/api/audio/voice-live/status", voices), web.get("/api/model/info", model), web.get("/api/ws", chat),
                    web.post("/api/auth/ws-ticket", ticket)])
    run = web.AppRunner(app); await run.setup(); await web.TCPSite(run, "0.0.0.0", 9130).start()
    print("stand-in Hermes is up", flush=True)
    if watch: await asyncio.sleep(1500)
    try: await asyncio.wait_for(finished.wait(), 1500)
    except asyncio.TimeoutError: check("finished in time", False)
    open(out, "a").write("DONE\n")
    sys.exit(0 if results and all(results) else 1)

asyncio.run(main())
