FROM python:3.11-slim
RUN apt-get update && apt-get install -y --no-install-recommends git libgl1 libglib2.0-0 && rm -rf /var/lib/apt/lists/*
ENV HF_HOME=/home/user/.cache/huggingface PYTHONUNBUFFERED=1
RUN useradd -m -u 1000 user && mkdir -p /opt/weights /home/user/app && chown -R user:user /opt/weights /home/user
RUN git clone https://github.com/fashn-AI/fashn-vton-1.5.git /opt/fashn && cd /opt/fashn && git checkout 194a30deb69ebf9acc445a13a8695a0d85aa16ea && pip install --no-cache-dir . fastapi uvicorn python-multipart
USER user
RUN cd /opt/fashn && python scripts/download_weights.py --weights-dir /opt/weights
WORKDIR /home/user/app
COPY --chown=user:user app.py .
EXPOSE 7860
CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "7860", "--workers", "1", "--no-access-log"]
