# SWAY cloud try-on (v0.4 development)

This is a sample-only prototype, not a production photo processor. The Android debug app sends two JPEGs over HTTPS to the user's Cloudflare Worker, which submits them to the public FASHN VTON 1.5 Hugging Face Space using the Gradio REST API. No local Python, model, server, ADB reverse, or paid subscription is needed. The old Python backend remains in the repository for reference only. iOS and release builds do not yet call the cloud API.

## Deploy using the Cloudflare dashboard (no terminal)

1. Open your existing Worker `late-lab-917csway-api-dev` in Workers & Pages. Choose Edit code. Replace the Hello World code with **all** of `cloud-worker/worker.mjs`. Deploy. The health endpoint should show `sway-cloud-dev`, with `try_on: false`.
2. In the Worker's Settings > Variables and Secrets, set `HF_TOKEN` as a **Secret** (a Hugging Face read/fine-grained token for the public Space) and `SWAY_DEV_TOKEN` as a **Secret** (your own randomly generated 32–256 character access code, no whitespace). Store both privately. Do not commit, send in chat, or embed them in the app. Only enter the SWAY access code in the Android debug screen; never enter the HF token there.
3. Set the non-secret variable `SWAY_SAMPLE_ONLY` to `true` only for non-sensitive sample-image testing. Optional variable `HF_API_NAME` defaults to `try_on`. Check the FASHN Space's **Use via API** footer and confirm the endpoint name and parameter order before sending an actual example. If it differs, adjust the backend, not the mobile UI. The Worker health endpoint then indicates configuration present, not successful GPU connectivity.
4. Deploy the settings and open `https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/health`.
5. On Mac, fetch the `feature/cloud-try-on-v04` branch from GitHub. Open the Android project in Android Studio, run the **debug** app, then Mirror > choose a sample person photo > choose a garment > select garment type/photo source > enter the SWAY development access code > consent > Try on. Use before/after/compare. No ADB port forwarding is required.

## Safety, UX, limitations

- Public third-party demo may retain uploads. Use licensed/non-sensitive sample images only. No claim of secure deletion or production privacy; do not enable real customer photo uploads until a controlled provider and retention policy are established.
- Secrets stay in Cloudflare. Gateway rejects unmatched developer access codes before parsing photos and sending requests. Size limits, no redirects, HTTPS, no-store, fixed provider host, explicit opt-in, fixed API parameters. Avoid exposing the test access code; HF free account GPU quota is the current downstream spend/usage cap. Keep free plans and no billing credits. The public developer demo has no application-wide distributed concurrency or per-user quota; the dedicated beta has separate Supabase limits.
- Free Cloudflare Worker CPU limits may be too low for parsing larger multipart images. GPU queues may take minutes or be unavailable. No automatic retries or false progress estimate. Do not pay/upgrade without reviewing usage. If the free Worker is insufficient, evaluate streaming or a different free hosted gateway.
- FASHN produces appearance previews, not actual measured size predictions. Skin tone/body characteristics can change. Keep original and compare. Before shipping, benchmark across varied skin tones, lighting, bodies, poses, garments; reject drift, evaluate segmentation and compositing that preserves unchanged original regions. The preservation layer is not implemented yet.
- Supabase is not connected to the public developer demo. The separate dedicated beta supports invite-code reservations once its migration and configuration are applied; user accounts and photo storage are future work. See [beta access](BETA_ACCESS.md).

## Validation

`node --test cloud-worker/worker.test.mjs` uses mocked upstream responses to exercise authentication, consent, valid/invalid inputs, quota errors, origin checks and binary output. This does not validate the live Space API, Cloudflare CPU budget, GPU queue, native Android compilation, or appearance quality. The endpoint name is inferred from the public Gradio app function; live schema must be checked during deployment.

References: https://huggingface.co/docs/hub/spaces-api-endpoints ; https://huggingface.co/spaces/fashn-ai/fashn-vton-1.5 ; https://developers.cloudflare.com/workers/get-started/dashboard/
