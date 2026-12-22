# SWAY non-blocking try-on sprint

Android debug sample-only flow, with the existing invite code and endpoint:
- Choose a licensed sample person, a licensed garment photo, garment options and consent. Tap Try on, then navigate, swipe, or save while the request runs.
- An in-app FIFO admits up to three outstanding looks (one sending/processing, two waiting). Select another garment to enqueue another look. Waiting jobs can be removed; no automatic retries.
- Identical selected image objects and garment options reuse the newest cached result or suppress a duplicate outstanding job. No inference call or new quota reservation is made for an in-memory cache hit. Reselecting or separately importing a photo may create a new image object and miss the cache. Changing the access code or person photo clears the session queue/history.
- Up to four completed previews remain in memory, with their exact input snapshot; browse them in Mirror or via Closet. The reveal slider compares the actual original with the generated appearance. Results and photo previews are downsampled for bounded memory.
- No app-side disk cache, cross-user shared cache, background service, push notification, or restart recovery. Keep SWAY open and in the foreground for reliable completion. Activity recreation/app closure loses local queue/history. Clear images or remove the person photo to discard local history and waiting jobs; already transmitted images and active reservations cannot be recalled. 
- The user-selected garment image is the inference reference. The illustrated sample catalog is not a real retailer image feed; product prefetching is not included.
- iOS and release builds do not enable cloud generation. All receipts are appearance previews, not measured fit. Do not use personal photos yet.

## Dedicated endpoint
One renderer, at most two waiting requests per process and a 20-second queue wait maximum. Overflow/timeout returns 429. The queue is intentionally in-process and not durable. No automatic retries, no server photo persistence, no cross-device shared cache. Cancelled active renders retain the slot until the render thread exits. The existing gateway 180-second timeout includes queue waiting and network time. Every accepted quota reservation counts, including a provider 429/timeout. Existing Supabase default pause and caps are unchanged.

## Verification before launch
- Run `python -m unittest -v test_queue` in hf-backend with FastAPI, Pillow, httpx and python-multipart installed. Uses a mock renderer, not GPU.
- Run `node --test cloud-worker/worker.test.mjs`.
- Compile/run the shared JVM queue smoke (TryOnQueueSmoke.kt) and Android debug/release through a compatible native toolchain. On a debug device: valid consent, queue up to three, change tabs, remove a waiting job, wait for result, compare, reuse the unchanged inputs, delete result, switch token/person while a request is in flight, rotate/close the Activity, and inspect memory/traffic. Check the release build cannot generate. 
- After grant terms are confirmed and the paused pilot is manually enabled, benchmark multiple simultaneous devices, queue rejection, latency, appearance fidelity and quotas. Progress is indeterminate; actual render duration depends on hardware. Do not promise 40 attempts per person until measured and approved.
