import json,http.server
class H(http.server.BaseHTTPRequestHandler):
    def log_message(s,*a): pass
    def do_GET(s): s.out({"data":[{"id":"stub","context_length":128000}]})
    def do_POST(s):
        b=json.loads(s.rfile.read(int(s.headers["content-length"])))
        u=[m for m in b["messages"] if m["role"]=="user"][-1]["content"]
        open("seen.log","a").write(json.dumps({"tools":[t["function"]["name"] for t in b.get("tools",[])],"user":str(u)[:900],"kinds":[p.get("type") for p in u] if isinstance(u,list) else "text"})+"\n")
        t="Stub answer from Hermes."
        if b.get("stream"):
            s.send_response(200); s.send_header("content-type","text/event-stream"); s.end_headers()
            for d in ({"role":"assistant","content":t},{}):
                s.wfile.write(("data: "+json.dumps({"id":"x","object":"chat.completion.chunk","model":"stub","choices":[{"index":0,"delta":d,"finish_reason":None if d else "stop"}]})+"\n\n").encode())
            s.wfile.write(b"data: [DONE]\n\n")
        else: s.out({"id":"x","object":"chat.completion","model":"stub","choices":[{"index":0,"message":{"role":"assistant","content":t},"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}})
    def out(s,d):
        b=json.dumps(d).encode(); s.send_response(200); s.send_header("content-type","application/json"); s.send_header("content-length",str(len(b))); s.end_headers(); s.wfile.write(b)
http.server.ThreadingHTTPServer(("127.0.0.1",9555),H).serve_forever()
