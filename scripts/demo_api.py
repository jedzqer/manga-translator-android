"""Loopback-only OpenAI chat fixture for Qingxu_API_35. No forwarding or body logging."""
import json
import random
import time
import unicodedata
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MODEL = "manga-demo"
LINES = {
    "出発しよう！": "出发吧！",
    "海が見えるよ。": "能看到大海了。",
    "次はどこ？": "下一站是哪儿？",
    "もうすぐ駅だ。": "马上就到站了。",
    "星がきれい！": "星星真漂亮！",
    "また明日。": "明天见。",
}

# Match the NFKC normalization used by OcrTextSanitizer.
NORMALIZED_LINES = {unicodedata.normalize("NFKC", text): translation for text, translation in LINES.items()}


def reply(content):
    if "{" not in content:
        return "OK"
    payload = json.loads(content[content.index("{"):])
    if "items" not in payload:
        return json.dumps({"glossary_used": {}, "synopsis": "两人乘车前往海边。"})
    items = []
    for item in payload["items"]:
        text = unicodedata.normalize("NFKC", item["text"])
        translation = NORMALIZED_LINES.get(text) or random.choice(tuple(LINES.values()))
        items.append({"id": item["id"], "translation": translation})
    return json.dumps({"items": items, "glossary_used": {}}, ensure_ascii=False)


class DemoHandler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def send_json(self, data):
        body = json.dumps(data, ensure_ascii=False).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/v1/models":
            self.send_json({"object": "list", "data": [{"id": MODEL, "object": "model"}]})
        else:
            self.send_error(404)

    def do_POST(self):
        if self.path != "/v1/chat/completions":
            return self.send_error(404)
        if self.headers.get("Authorization") != "Bearer local-demo":
            return self.send_error(401)
        try:
            size = int(self.headers["Content-Length"])
            if not 0 < size <= 4_194_304:
                return self.send_error(413)
            request = json.loads(self.rfile.read(size))
            if request["model"] != MODEL:
                return self.send_error(404)
            content = reply(request["messages"][-1]["content"])
        except (ValueError, TypeError, KeyError, IndexError):
            return self.send_error(400)
        time.sleep(1.5)  # Leave time to observe queue transitions.
        self.send_json({"model": MODEL, "choices": [{"index": 0, "finish_reason": "stop",
                        "message": {"role": "assistant", "content": content}}]})


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", 18765), DemoHandler).serve_forever()
