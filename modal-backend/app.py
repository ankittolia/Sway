"""SWAY development GPU worker. Access requires Modal proxy credentials."""
import io
import modal
from fastapi import Request, Response, HTTPException
from starlette.datastructures import UploadFile

SOURCE = "194a30deb69ebf9acc445a13a8695a0d85aa16ea"
MAX_IMAGE = 2_000_000
image = (modal.Image.debian_slim(python_version="3.11")
    .apt_install("git", "libgl1", "libglib2.0-0")
    .env({"HF_HOME": "/opt/hf"})
    .pip_install("fastapi", "python-multipart")
    .run_commands(
        "git clone https://github.com/fashn-AI/fashn-vton-1.5.git /opt/fashn",
        f"cd /opt/fashn && git checkout {SOURCE} && pip install .",
        "cd /opt/fashn && python scripts/download_weights.py --weights-dir /opt/weights",
    ))
app = modal.App("sway-try-on-dev")

@app.cls(image=image, gpu="L4", cpu=2, memory=8192, min_containers=0,
         max_containers=2, buffer_containers=0, scaledown_window=30, timeout=150)
class TryOn:
    @modal.enter()
    def load(self):
        from fashn_vton import TryOnPipeline
        self.pipeline = TryOnPipeline(weights_dir="/opt/weights", device="cuda")

    @modal.fastapi_endpoint(method="POST", requires_proxy_auth=True, docs=False)
    async def render(self, request: Request):
        from PIL import Image, UnidentifiedImageError
        # Only trusted gateway clients have proxy credentials. Still validate at the GPU boundary.
        try:
            length = int(request.headers.get("content-length", "0"))
        except ValueError:
            raise HTTPException(400, "Invalid length") from None
        if not 0 < length <= 4_100_000:
            raise HTTPException(413, "Invalid request size")
        try:
            async with request.form(max_files=2, max_fields=4) as form:
                category, photo_type = form.get("category"), form.get("photo_type")
                if category not in ("tops", "bottoms", "one-pieces") or photo_type not in ("flat-lay", "model"):
                    raise HTTPException(400, "Invalid garment options")
                if form.get("sample_consent") != "true":
                    raise HTTPException(400, "Consent required")
                photos = []
                for name in ("person", "garment"):
                    file = form.get(name)
                    if not isinstance(file, UploadFile) or file.content_type != "image/jpeg":
                        raise HTTPException(400, "JPEG required")
                    data = await file.read(MAX_IMAGE + 1)
                    if not 0 < len(data) <= MAX_IMAGE:
                        raise HTTPException(413, "Image too large")
                    with Image.open(io.BytesIO(data)) as source:
                        if source.format != "JPEG" or not (1 <= source.width <= 2400 and 1 <= source.height <= 2400):
                            raise HTTPException(400, "Invalid image dimensions")
                        photos.append(source.convert("RGB"))
            result = self.pipeline(person_image=photos[0], garment_image=photos[1],
                category=category, garment_photo_type=photo_type, num_samples=1,
                num_timesteps=50, guidance_scale=1.5, seed=42, segmentation_free=True)
            output = io.BytesIO()
            result.images[0].save(output, format="PNG")
            return Response(output.getvalue(), media_type="image/png",
                headers={"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff"})
        except HTTPException:
            raise
        except (UnidentifiedImageError, Image.DecompressionBombError, ValueError):
            raise HTTPException(400, "Invalid image or form") from None
        except Exception:
            # Do not log image bytes, exception details, or request data.
            raise HTTPException(502, "Generation failed") from None
