"""Local-only SWAY try-on development service. Python 3.11+, standard library."""
import base64
import binascii
import hmac
import json
import os
import secrets
import threading
import urllib.request
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MAX_IMAGE = 5_000_000
MAX_BODY = 14_000_000
MAX_OUTPUT = 25_000_000
LOCK = threading.BoundedSemaphore(1)
PROMPT = ("Create a realistic fashion appearance preview. The first reference is the person; "
          "the second is the garment. Dress the person in the referenced garment, retaining their face, "
          "body proportions, pose and background. Preserve garment color and design. "
          "Keep the person fully clothed. Do not add unrelated accessories. This is an appearance visualization, not size or fit advice.")

def image_bytes(value):
    if not isinstance(value, str) or len(value) > 4 * ((MAX_IMAGE + 2) // 3):
        raise ValueError("Invalid image size")
    try:
        data = base64.b64decode(value, validate=True)
    except (ValueError, binascii.Error):
        raise ValueError("Invalid image encoding") from None
    if len(data) > MAX_IMAGE or not data.startswith(b"\xff\xd8\xff"):
        raise ValueError("Use JPEG images up to 5 MB")
    return data

def decode_request(data):
    obj = json.loads(data)
    if not isinstance(obj, dict) or obj.get("consent") is not True:
        raise ValueError("Explicit processing consent is required")
    return image_bytes(obj.get("person")), image_bytes(obj.get("garment"))

def generate(person, garment):
    boundary = secrets.token_hex(24)
    body = bytearray()
    def field(name, value):
        body.extend(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode())
    def file(name, data):
        body.extend(f'--{boundary}\r\nContent-Disposition: form-data; name="image[]"; filename="{name}.jpg"\r\nContent-Type: image/jpeg\r\n\r\n'.encode())
        body.extend(data)
        body.extend(b"\r\n")
    field("model", os.environ.get("SWAY_IMAGE_MODEL", "gpt-image-1"))
    field("prompt", PROMPT)
    field("size", "1024x1536")
    file("person", person)
    file("garment", garment)
    body.extend(f"--{boundary}--\r\n".encode())
    request = urllib.request.Request("https://api.openai.com/v1/images/edits", data=bytes(body), headers={
        "Authorization": "Bearer " + os.environ["OPENAI_API_KEY"],
        "Content-Type": "multipart/form-data; boundary=" + boundary,
    })
    with urllib.request.urlopen(request, timeout=180) as response:
        raw = response.read(MAX_OUTPUT + 1)
    if len(raw) > MAX_OUTPUT:
        raise ValueError("Provider output too large")
    result = json.loads(raw)["data"][0]["b64_json"]
    decoded = base64.b64decode(result, validate=True)
    if not decoded.startswith(b"\x89PNG\r\n\x1a\n") and not decoded.startswith(b"\xff\xd8\xff"):
        raise ValueError("Unexpected image format")
    return result

class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # Never log request bodies, credentials or photos.
    def reply(self, status, payload):
        raw = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)
    def do_GET(self):
        if self.path == "/health":
            self.reply(200, {"status": "ok"})
        else:
            self.reply(404, {"error": "Not found"})
    def do_POST(self):
        if self.path != "/v1/try-on":
            self.reply(404, {"error": "Not found"}); return
        if not hmac.compare_digest(self.headers.get("Authorization", ""), "Bearer " + os.environ["SWAY_DEV_TOKEN"]):
            self.reply(401, {"error": "Unauthorized"}); return
        if self.headers.get_content_type() != "application/json":
            self.reply(415, {"error": "Expected JSON"}); return
        try:
            n = int(self.headers.get("Content-Length", "0"))
            if not 0 < n <= MAX_BODY:
                raise ValueError()
        except ValueError:
            self.reply(413, {"error": "Invalid request size"}); return
        if not LOCK.acquire(blocking=False):
            self.reply(429, {"error": "Another generation is running"}); return
        try:
            self.connection.settimeout(20)
            try:
                person, garment = decode_request(self.rfile.read(n))
            except (ValueError, OSError, UnicodeError):
                self.reply(400, {"error": "Invalid images or missing consent"}); return
            try:
                result = generate(person, garment)
            except Exception:
                self.reply(502, {"error": "Image provider failed. Check model access and billing."}); return
            self.reply(200, {"image": result, "type": "appearance_preview"})
        finally:
            LOCK.release()

if __name__ == "__main__":
    if not os.environ.get("OPENAI_API_KEY") or len(os.environ.get("SWAY_DEV_TOKEN", "")) < 32:
        raise SystemExit("Set OPENAI_API_KEY and a random SWAY_DEV_TOKEN (32+ characters).")
    print("SWAY development service listening on loopback:8765")
    ThreadingHTTPServer(("127.0.0.1", 8765), Handler).serve_forever()
