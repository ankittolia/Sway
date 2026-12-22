# Shopify discovery — developer integration

The Worker uses Shopify Global Catalog MCP UCP 2026-08-25, not the retired REST endpoint. This is an authenticated, read-only developer API shared by future Android and iOS clients. No app UI changes in this PR; the existing sample decks and sample-only GPU configuration stay unchanged.

## Browser-only deployment (existing development Worker)
- In the Cloudflare Worker Settings → Builds, connect `ankittolia/Sway`, production branch `main`, root directory `cloud-worker`. Leave the build command blank; use deploy command `npx wrangler deploy --config wrangler.dashboard.jsonc`.
- This separate configuration omits runtime vars and sets `keep_vars: true`; the original Wrangler configuration still has safe development defaults and must not be used to overwrite dashboard-managed runtime settings. Verify current vars/secrets before and after deploying. Do not switch on dedicated GPU or change quotas.
- If the Git connection asks for new GitHub permissions, select only the SWAY repository. If the dashboard requires a new paid plan, stop. Verify `/health` and `/.well-known/ucp` after deployment.

## Enable in Cloudflare (after review)
- Keep existing Worker vars and secrets, including try-on settings; do not replace them with sample defaults.
- Add secrets `SHOPIFY_CLIENT_ID` (agent identity API key) and `SHOPIFY_CLIENT_SECRET`.
- Ensure `SWAY_DEV_TOKEN` is at least 32 characters, server-side and not embedded in mobile code.
- Deploy the merged Worker bundle (includes catalog.mjs). Confirm the public `/.well-known/ucp` profile is accessible at the existing worker hostname. If moving to another hostname, update PROFILE_URL first.
- Set `SWAY_CATALOG_ENABLED` to the string `true` only for a controlled developer smoke test. Default off. Keep the flag synced with deployment configuration. No Supabase migration or buyer OAuth redirect is needed for this path.
- GET /health reports catalog configuration, not live upstream access.
- GET /v1/catalog/search?category=jackets&size=M&color=Black&max_price_cents=10000 with Authorization: Bearer <SWAY_DEV_TOKEN>. Optional q, shop (exact domain), cursor (opaque provider cursor), limit (1–20, default 12). US market only. Categories: all, jackets, shirts, t-shirts, pants, hats, sunglasses, shoes, dresses.
- Confirm real merchant offers, prices in minor currency units, availability, image URLs and exact attributed product links. Empty results must not be treated as provider failure. 401 = invalid developer code; 429 = busy; 502 = upstream failure; 503 = disabled/unconfigured. No automatic retry or fallback to fake products.

## Security and product constraints
Credentials are sent only to Shopify's fixed OAuth endpoint and its fixed catalog endpoint (access token only). No photo uploads, no buyer identity, no cart/checkout writes. Product results are uncached, with a bounded request/response and isolate-local token reuse and admission guard. Developer token is not a tester credential; before a beta, add distributed rate limiting and scoped tester access independent of GPU quotas. No claim of unlimited or free throughput.

Shopify's usage guidelines prohibit bulk catalog harvesting, a standing product database without consent, and AI training without permission. Preserve product attribution. Product images are for the associated listing; never route them to try-on/model vendors unless appropriate permission is confirmed. The API defaults to try_on_allowed:false; an exact, separately authorized retailer variant can expose try_on_id for the sample-only developer pilot. See [Retailer try-on](RETAILER_TRY_ON.md). User preferences can be kept separately from product metadata; refresh saved product references on demand. Retailer coverage must be verified against actual returned offers, not assumed.

## Validation
Run `node --test cloud-worker/*.test.mjs`. These are mocked protocol and gateway tests, not a live Shopify account verification. Actual credential scope, UCP negotiation, usage limits, product coverage, policy approval, native app UI and live deployment remain unverified.

References:
- https://shopify.dev/docs/agents/get-started/authentication
- https://shopify.dev/docs/agents/catalog/global-catalog
- https://shopify.dev/docs/agents/catalog#usage-guidelines


## Browser developer Discover preview
After deploying the PR, open `/dev/discover` on the existing development Worker. Enter the existing SWAY developer token in the password field (never in a URL, chat, or repository). Select a category and optional exact retailer domain, color, size, and price, then tap Find looks. Verify actual products, variant offers, original retailer images and attributed links. Returned retailers are selectable for the current page; Next results requests the next provider page only when tapped. The preview supports pass/save/love and undo within the current page; new searches clear selections and a five-minute expiry clears pricing and metadata. No sample fallback or persistent catalog cache. Retailer-image AI processing is disabled unless the exact variant is explicitly authorized and configured; see [Retailer try-on](RETAILER_TRY_ON.md). The shell is public but every live search still requires the private developer token. This is not a public beta or native mobile release. Do not share the developer token with testers. Native integration follows live validation and scoped tester access.
