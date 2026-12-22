# SWAY v0.5: Modal sample-only private beta
This branch adds a selectable Modal GPU provider, the same FASHN 1.5 model, two maximum L4 containers, zero warm containers, a protected HTTPS endpoint and 20 unique invite codes backed by Supabase. It does NOT automatically deploy, approve spending, enable personal photos, or send photos to Hugging Face as a fallback. The existing Hugging Face dev mode remains the default. iOS generation is not connected.

## 1. Modal spending guard first
Create a personal Starter workspace. Check Usage & Billing; confirm the current monthly included compute credits and set the **net spend limit to $0** (and a workspace usage budget no greater than available credits). If either cannot be reliably configured, stop before deploying. Credits cover custom compute, not all products. Build time, storage, idle and GPU startup may consume credits. The app has no minimum GPU containers, max two L4 containers, and 30-second scale-down; this is a concurrency constraint, not a monetary cap. Review costs and model quality before enabling the beta. No personal images yet.

## 2. Deploy through GitHub Actions (browser only)
1. Create a Modal API token pair for deployments; add them in GitHub Sway > Settings > Secrets and variables > Actions > repository **secrets** as MODAL_TOKEN_ID and MODAL_TOKEN_SECRET. These are deployment credentials, not proxy credentials. Never paste them into chat.
2. Once the spend limits above are confirmed, set repository **variable** SWAY_MODAL_DEPLOY_ENABLED=true. The workflow only deploys from feature/modal-beta-v05, after this opt-in.
3. In GitHub, make a small commit to the feature branch (e.g. append a dated note to this file) to trigger the workflow; or rerun the branch workflow if available. Workflow dispatch is normally available only after it is on the default branch, so the feature-branch push trigger is provided. Check Actions for the result. Turn SWAY_MODAL_DEPLOY_ENABLED back to false after the deployment.
4. In Modal Apps, find sway-try-on-dev and its render HTTPS URL. Create a separate Modal proxy token pair for inference. Direct endpoint calls require proxy authentication. Keep both values private.
Model source commit is pinned; dependency and weight downloads are not yet fully locked or audited. Cold start and CUDA compatibility must be measured. The build downloads public model weights and does not use any user photos.

## 3. Set up Supabase beta quota
1. Open the existing sway-dev project. SQL Editor > New query. Paste and execute supabase/migrations/20261221_beta_invites.sql. This creates private tables and a service-role-only RPC. Verify successful execution; **do not continue if SQL fails**.
2. Run supabase/create_beta_invites.sql once. It returns 20 labeled unique codes. Copy each privately to a password manager and distribute individually to approved testers only. Store no raw codes in source control. Repeat runs do not recover existing codes. Disable an invite in the SQL Editor by setting its enabled field false. No emails, body measurements, photo data, or raw codes stored.
3. Create a server-side Supabase secret key for the Worker. Never put it in mobile code. Test each code's rejection/limit behavior on sample requests. SQL has not been executed in a real project in development.
The RPC serializes reservations, limits each invite to 5 attempts per UTC day, the whole beta to 100 per day and 500 per calendar month (about 25 per person if evenly shared). Failed GPU requests count. Limits are not monetary guarantees. No user account auth yet: invites are a limited beta access mechanism.

## 4. Cloudflare configuration
Replace the existing dashboard Worker's code with cloud-worker/worker.mjs on this branch (no CLI). Keep existing secrets. Add:
- Text SWAY_PROVIDER=modal (omit or set huggingface to keep old mode)
- Text SWAY_BETA_ENABLED=true
- Text SWAY_SAMPLE_ONLY=true (non-sensitive, licensed sample photos only; unchanged policy)
- Text MODAL_TRY_ON_URL=your exact render HTTPS URL
- Secret MODAL_PROXY_KEY and MODAL_PROXY_SECRET (Modal inference proxy token pair, not deploy token)
- Text SUPABASE_URL=https://clfbjacetvujofaxgaji.supabase.co
- Secret SUPABASE_SERVER_KEY (server-only Supabase secret key)
Deploy and check /health returns try_on=true, provider=modal. This is a configuration check, not a GPU or database test. Do not connect if live credentials or spending caps are unverified. You can immediately disable try-on via SWAY_SAMPLE_ONLY=false or SWAY_BETA_ENABLED=false. There is no automatic provider fallback.

## 5. Test first, then start beta
Android debug build stays on the same Cloudflare URL. Enter one private invite code (64 lowercase hexadecimal characters), choose two non-sensitive samples, accept consent, press Try on. Try 1-2 devices first and measure elapsed time, compute usage and skin/garment fidelity. Test 401, 429, timeout and no duplicate calls. Then invite up to 20 people with sample photos only; do not share deployment/proxy/Supabase secrets. Review retention and delete controls before accepting personal photos. Appearance generation is not accurate physical sizing. No image storage or caching currently. No validated 20-person concurrent throughput.

## Tests
Run node --test cloud-worker/worker.test.mjs (mocked HTTP provider and quota responses). Python source syntax checked with py_compile. Live GPU deployment, provider schema, CUDA dependencies, SQL migration execution, billing cap enforcement, Android/iOS builds and privacy review remain unverified.
References: https://modal.com/docs/guide/budgets ; https://modal.com/docs/guide/webhook-proxy-auth ; https://modal.com/docs/guide/continuous-deployment ; https://github.com/fashn-AI/fashn-vton-1.5
