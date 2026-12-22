# SWAY dedicated GPU grant beta (not deployed)

Goal: 20 invited testers without Hugging Face accounts. The public ZeroGPU demo is still limited to the gateway account quota, so hosting another ZeroGPU Space would not solve the quota problem. A dedicated sponsored GPU is requested, not confirmed. No paid compute authorized.

## When the grant team responds
- Confirm the hardware, duration, eligibility for a private sample-only app/API, license, permitted usage and no-billing conditions in writing. If approval does not cover this setup, do not deploy.
- Create a Space under the owner's Hugging Face account and upload the three files in hf-backend/ to the Space repository root. Use private visibility if eligible. Do not purchase hardware. Check model dependencies/weights licenses and retention, audit the dependency versions and rebuild before use. The Docker image is a prototype, not yet built or tested on a GPU; PyTorch/ONNX CUDA compatibility must be validated.
- Add a randomly generated server-only SWAY_GATEWAY_KEY of at least 32 characters to Space secrets. In Space settings set SWAY_SAMPLE_ONLY=true only when approved. Verify the root health endpoint reports ready and verify /render refuses unauthorized requests. Only use consenting, licensed non-sensitive samples. No personal images.
- Reuse the Supabase invite migration in docs/MODAL_BETA.md, including the sample-only limit of 20 named invites, 5 attempts per person/day and 500 combined/month. Failed requests consume quota. No user HF account or user HF credential is needed.
- Set Cloudflare Worker variables SWAY_PROVIDER=hf-dedicated, SWAY_BETA_ENABLED=true, SWAY_SAMPLE_ONLY=true, HF_DEDICATED_URL=https://YOUR-EXACT-SPACE.hf.space/render, and SUPABASE_URL. In secrets configure HF_DEDICATED_KEY (same value as the Space gateway key), HF_TOKEN (server account token scoped for the owned Space), SUPABASE_SERVER_KEY. Keep all keys away from clients and source control. Deploy explicitly, never by a default branch change. Provider failover is disabled to prevent unapproved photo transfer.
- Run a single sample request; then benchmark latency, queue behavior, skin tone and face/garment preservation. The single GPU endpoint refuses concurrent requests rather than making uncontrolled GPU queues. Measure actual throughput before inviting 20 people.
- Disable the worker using SWAY_BETA_ENABLED=false and disable/stop the Space BEFORE any sponsored period expires. Check that no automatic paid conversion occurs. Do not enable personal photos until privacy/retention review and secure photo handling are verified.

The app keeps the same try-on endpoint and invite-code format. No live AR or accurate size simulation is added. No new external account is needed for testers. Sample-only remains mandatory. No grant approval, deployment, Docker/GPU test, SQL validation, or native app test has occurred as of this change.

Official references: https://huggingface.co/docs/hub/spaces-gpus ; https://huggingface.co/docs/hub/spaces-sdks-docker ; https://github.com/fashn-AI/fashn-vton-1.5
