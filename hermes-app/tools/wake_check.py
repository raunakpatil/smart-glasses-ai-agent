"""Checks which wake phrases the phone's offline speech model knows and how reliably it hears them.

Speaks each phrase with several synthetic voices (espeak-ng), adds noise, and also plays ordinary sentences that
must NOT wake the app. Run by .github/workflows/wake-check.yml.
"""
import json, os, subprocess, sys, wave
import numpy as np
from vosk import KaldiRecognizer, Model, SetLogLevel

SetLogLevel(-1)
model = Model(sys.argv[1])
CANDIDATES = ["hermes", "hermit", "hermies", "her", "mees", "miss", "hey", "hi", "ok", "okay", "hello", "ronnie", "jarvis", "friday", "computer", "namaskara", "guru", "maga", "buddy"]
print("KNOWN", {w: model.vosk_model_find_word(w) >= 0 for w in CANDIDATES})
VOICES = ["en-us", "en-gb", "en-gb-scotland", "en-us+f3", "en-gb+m3", "en-gb+f2", "hi", "kn"]


def say(text, voice, speed, noise, tail=True):
    p = "/tmp/a.wav"
    subprocess.run(["espeak-ng", "-v", voice, "-s", str(speed), "-w", p, text], check=True, stderr=subprocess.DEVNULL)
    with wave.open(p) as w:
        rate, x = w.getframerate(), np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(float)
    n = int(len(x) * 16000 / rate)
    x = np.interp(np.linspace(0, len(x) - 1, n), np.arange(len(x)), x)
    x = np.concatenate([np.zeros(4800), x, np.zeros(16000)])
    rng = np.random.default_rng(1)
    return (x * 0.6 + rng.normal(0, noise, len(x))).clip(-32768, 32767).astype(np.int16).tobytes()


def heard(pcm, grammar, names, calls, low, high):
    r = KaldiRecognizer(model, 16000, json.dumps(grammar)); r.SetWords(True)
    hits = []
    for i in range(0, len(pcm), 3200):
        if r.AcceptWaveform(pcm[i:i + 3200]): hits.append(json.loads(r.Result()))
    hits.append(json.loads(r.FinalResult()))
    for h in hits:
        ws = h.get("result", [])
        best = max([w["conf"] for w in ws if w["word"] in names], default=0)
        called = any(w["word"] in calls for w in ws)
        if best and best >= (low if called else high): return True
    return False


NAMES = {"hermes": ["hermes"], "jarvis": ["jarvis"], "computer": ["computer"], "ronnie": ["ronnie", "ronny"]}
ORDINARY = ["what time is the train to the city", "her mess is in the kitchen", "I bought a hermes bag yesterday for my mother",
            "hey how are you going mate", "the permits are in the office", "he turned the thermostat up", "can you pass me the salt please",
            "hey mum is dinner ready", "it was a terrific game of cricket last night", "the harmless dog barked at the postman"]
for name, words in NAMES.items():
    if not all(model.vosk_model_find_word(w) >= 0 for w in words[:1]):
        print("SKIP", name); continue
    calls = ["hey", "ok", "okay", "hello", "hi"]
    grammar = [f"{c} {w}" for c in calls for w in words] + words + ["[unk]"]
    for need_call in (True, False):
        ok = tot = bad = btot = 0
        for v in VOICES:
            for speed in (140, 175):
                for noise in (50, 600):
                    tot += 1
                    ok += heard(say(f"hey {name}", v, speed, noise), grammar, words, calls, 0.45, 2 if need_call else 0.8)
        for s in ORDINARY:
            for v in VOICES[:6]:
                btot += 1
                bad += heard(say(s, v, 165, 200), grammar, words, calls, 0.45, 2 if need_call else 0.8)
        print("RESULT", name, "needs 'hey'" if need_call else "name alone allowed", f"heard {ok}/{tot}", f"false wakes {bad}/{btot}")
