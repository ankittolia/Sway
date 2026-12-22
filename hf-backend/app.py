"""Sample-only dedicated inference endpoint for an explicitly sponsored GPU Space."""
import asyncio
import hmac
import io
import os
from contextlib import asynccontextmanager

from fastapi import FastAPI, HTTPException, Request, Response
from starlette.concurrency import run_in_threadpool
from starlette.datastructures import UploadFile

MAX_BODY = 4_100_000
MAX_IMAGE = 2_000_000


class GpuGate:
    """Single renderer, at most two waiters per process; no durable jobs."""
    def __init__(self, max_waiters=2, wait_seconds=20):
        self.lock = asyncio.Lock()
        self.admitted = 0
        self.capacity = max_waiters + 1
        self.wait_seconds = wait_seconds

    @asynccontextmanager
    async def slot(self):
        if self.admitted >= self.capacity:
            raise HTTPException(429, "GPU queue full")
        self.admitted += 1
        acquired = False
        try:
            try:
                # Acquire without spawning a child task; cancellation cannot orphan the lock.
                async with asyncio.timeout(self.wait_seconds):
                    await self.lock.acquire()
                    acquired = True
            except TimeoutError:
                raise HTTPException(429, "GPU queue wait exceeded") from None
            yield
        finally:
            if acquired:
                self.lock.release()
            self.admitted -= 1

@asynccontextmanager
async def lifespan(app):
    # Keep health available if the gateway secret is not installed, without loading GPU.
    key = os.environ.get("SWAY_GATEWAY_KEY", "")
    app.state.pipeline = None
    app.state.gate = GpuGate()
    if len(key) >= 32 and os.environ.get("SWAY_SAMPLE_ONLY") == "true":
        from fashn_vton import TryOnPipeline
        app.state.pipeline = TryOnPipeline(weights_dir="/opt/weights", device="cuda")
    yield


app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


@app.get("/")
async def health():
    return {"service": "sway-sample-inference", "ready": app.state.pipeline is not None}


def render(pipeline, photos, category, photo_type):
    output = pipeline(person_image=photos[0], garment_image=photos[1],
        category=category, garment_photo_type=photo_type, num_samples=1,
        num_timesteps=50, guidance_scale=1.5, seed=42, segmentation_free=True)
    buf = io.BytesIO()
    output.images[0].save(buf, format="PNG")
    return buf.getvalue()


async def render_to_completion(pipeline, photos, category, photo_type):
    # The underlying GPU thread cannot be interrupted safely. Keep its slot
    # until it actually exits, even if the HTTP task gets cancelled.
    task = asyncio.create_task(run_in_threadpool(render, pipeline, photos, category, photo_type))
    cancelled = False
    while True:
        try:
            result = await asyncio.shield(task)
            break
        except asyncio.CancelledError:
            if task.cancelled():
                raise
            cancelled = True
        except Exception:
            if cancelled:
                raise asyncio.CancelledError from None
            raise
    if cancelled:
        raise asyncio.CancelledError
    return result


@app.post("/render")
async def preview(request: Request):
    from PIL import Image, UnidentifiedImageError

    key = os.environ.get("SWAY_GATEWAY_KEY", "")
    supplied = request.headers.get("X-Sway-Key", "")
    if len(key) < 32 or len(supplied) > 512 or not hmac.compare_digest(supplied.encode(), key.encode()):
        raise HTTPException(401, "Unauthorized")
    if os.environ.get("SWAY_SAMPLE_ONLY") != "true" or app.state.pipeline is None:
        raise HTTPException(503, "Sample inference disabled")
    if not request.headers.get("content-type", "").startswith("multipart/form-data;"):
        raise HTTPException(415, "Expected multipart images")
    # Enforce the received body size even if the reported Content-Length is missing or false.
    try:
        length = int(request.headers.get("content-length", "0"))
    except ValueError:
        raise HTTPException(400, "Invalid length") from None
    if length < 0 or length > MAX_BODY:
        raise HTTPException(413, "Request too large")
    async with app.state.gate.slot():
        try:
            data = bytearray()
            async for chunk in request.stream():
                if len(data) + len(chunk) > MAX_BODY:
                    raise HTTPException(413, "Request too large")
                data.extend(chunk)
            async def receive():
                return {"type": "http.request", "body": bytes(data), "more_body": False}
            bounded = Request(request.scope, receive)
            async with bounded.form(max_files=2, max_fields=3) as form:
                category, photo_type = form.get("category"), form.get("photo_type")
                if category not in ("tops", "bottoms", "one-pieces") or photo_type not in ("flat-lay", "model"):
                    raise HTTPException(400, "Invalid garment options")
                if form.get("sample_consent") != "true":
                    raise HTTPException(400, "Sample consent required")
                photos = []
                for name in ("person", "garment"):
                    file = form.get(name)
                    if not isinstance(file, UploadFile) or file.content_type != "image/jpeg":
                        raise HTTPException(400, "JPEG required")
                    raw = await file.read(MAX_IMAGE + 1)
                    if not 0 < len(raw) <= MAX_IMAGE:
                        raise HTTPException(413, "Image too large")
                    with Image.open(io.BytesIO(raw)) as source:
                        if source.format != "JPEG" or not (1 <= source.width <= 2400 and 1 <= source.height <= 2400):
                            raise HTTPException(400, "Invalid image dimensions")
                        photos.append(source.convert("RGB"))
            result = await render_to_completion(app.state.pipeline, photos, category, photo_type)
            return Response(result, media_type="image/png", headers={"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff"})
        except HTTPException:
            raise
        except (ValueError, UnidentifiedImageError, Image.DecompressionBombError):
            raise HTTPException(400, "Invalid image or form") from None
        except Exception:
            raise HTTPException(502, "Generation failed") from None
