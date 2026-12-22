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


@asynccontextmanager
async def lifespan(app):
    # Keep health available if the gateway secret is not installed, without loading GPU.
    key = os.environ.get("SWAY_GATEWAY_KEY", "")
    app.state.pipeline = None
    app.state.lock = asyncio.Lock()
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
    if app.state.lock.locked():
        raise HTTPException(429, "GPU busy")
    async with app.state.lock:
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
            result = await run_in_threadpool(render, app.state.pipeline, photos, category, photo_type)
            return Response(result, media_type="image/png", headers={"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff"})
        except HTTPException:
            raise
        except (ValueError, UnidentifiedImageError, Image.DecompressionBombError):
            raise HTTPException(400, "Invalid image or form") from None
        except Exception:
            raise HTTPException(502, "Generation failed") from None
