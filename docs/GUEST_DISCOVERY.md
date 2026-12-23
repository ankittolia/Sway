# Guest retailer discovery

Android and iOS Discover load live Shopify listings on entry, without account or developer code. Search, category and retailer filters use the read-only GET /v1/discover endpoint. Retailer filters reflect actual returned sellers, not a guaranteed list of brands. Images are loaded only from the Shopify CDN; checkout is at the retailer. Saves are temporary session-only, not synchronized with Closet. Listing sessions refresh every five minutes to keep prices current. Samples remain separate. Guest try-on is not enabled: developer routes and garment approvals are unchanged.

## Rollout
- Both production Wrangler configs enable SWAY_PUBLIC_CATALOG_ENABLED; preview configs disable it. The existing catalog configuration, Shopify credentials, developer secret and two rate-limiter bindings must be present at runtime. No secret is included in the clients.
- GET /health should return guest_catalog:true. Verify GET /v1/discover?category=jackets without Authorization returns actual products and no try_on_id fields. Check the app on Android and iOS, including unavailable, empty, throttled, image-failure, filter, pagination and undo states.
- Limit: 20 requests per client IP per minute, 120 requests per edge location per minute. These are approximate location-scoped limits, not a hard global billing cap or a capacity guarantee. A missing limiter fails closed. Set SWAY_PUBLIC_CATALOG_ENABLED=false to disable guest requests. Confirm provider terms and quotas before inviting testers.
- Keep public browsing distinct from GPU compute and do not expose developer credentials. No change to billing, hardware or GPU grant.

## Loading experience
- Initial/search requests show an indeterminate accent progress bar and card-shaped skeleton; photos fade in independently. A missing or failed photo has a distinct unavailable state. Reduced Motion is honored on iOS.
- The visible photo and next two download concurrently, using bounded in-memory data and Shopify CDN width=1080 when the URL has no existing sizing/signature query. No product links are rewritten. iOS reuses an ephemeral URLSession for connections.
- On a user swipe with three or fewer cards remaining, fetch the next page in the background once per cursor. Existing cards remain interactive; a failed page is manually retryable. No speculative bulk crawling.
- Device test: observe first product and first image separately on wifi and cellular; measure warm/cold search and swipes near pagination, verify error/retry and rapid filter changes. Target first visible listing within two seconds on warm wifi where upstream permits; no verified response-time guarantee.

## Personalized swipe ranking
- Rank each newly retrieved page using the user's profile category and USD budget, genuine 1–5 retailer review ratings/counts when supplied, and recent pass/save signals for garment, style, color and seller. Save strengthens and pass weakens matching tags. Undo removes the corresponding recent vote; unseen cards beyond the next prefetched card are re-ranked without reshuffling already consumed cards.
- Missing or invalid reviews are neutral. Review popularity is not live trending or sales velocity; the UI says For you. Sorting is limited to retrieved pages, not the entire retailer inventory. The provider's ordering breaks equal scores.
- The last 40 votes retain only product ID, tags and direction in memory for the current Discover visit; refresh preserves these preferences while clearing old listing data, leaving Discover clears them. No backend tracking or long-term learning is introduced. Explicit filters still control retrieval.
- Device verify: open Discover and confirm Swipe first, choose Grid and return to Swipe, confirm current card continuity, exercise pass/save/undo and compare ranking in fixtures with/without review counts.

## Scrollable catalog
- Discover opens in a one-card Swipe deck titled For you; Grid is a separate one-tap option for the two-column native lazy grid. Switching modes retains the current browsing position. A product/seller appears once per session deck rather than repeating every size variant. Original retailer link and matching offer price remain intact.
- Initial request asks Shopify for 12 product groups. Only when the user nears the tail of the visible grid (within four cards) is the next opaque cursor requested. Single in-flight page; duplicate cursors, errors and empty duplicate pages stop automatic chaining. Filter/search changes reset the cursor and scroll. If needed, retry explicitly.
- Grid cells request smaller 540px display-only photos as they are composed and release cell-local image state offscreen. Android bounds image fetch concurrency to four; iOS uses cancellable cell tasks and shared ephemeral networking. Swipe uses its existing larger image prefetch.
- A rolling 240-card target removes older consumed metadata when a scroll anchor is available, retaining 24 preceding items. Stable row keys preserve position as pages append/trim; validate on both devices. Existing five-minute freshness refresh still resets the session; long uninterrupted browsing is not yet verified. There is no standing product inventory or bulk crawl. Catalog reach depends on provider filters, available listings and quota.
- Device verify: scroll a retailer/category across at least three pages, confirm no duplicate requests/cards, scroll rapidly while images load, change filters during pagination, test end, retry, duplicate cursor, and switch grid/swipe. Verify no jumps when pruning old cards.

## Live failure triage
- A successful health response with guest_catalog:true confirms configuration, not a successful Shopify search. Test /v1/discover?category=jackets&limit=12 separately.
- Failed requests return a fixed diagnostic code and a safe generic message. CATALOG_CLIENT_LIMIT / CATALOG_EDGE_LIMIT identify quota binding errors; CATALOG_AUTH identifies token acquisition, CATALOG_SEARCH identifies the catalog request, CATALOG_SEARCH_RESPONSE identifies the response, and CATALOG_NORMALIZE identifies unexpected result structure. Codes distinguish HTTP status, timeout, invalid JSON, transport/runtime and other known failures. The Worker emits only diagnostic code and status to console for 5xx errors. No URL query, user IP, provider response body or credential is logged by this patch. No GPU access or rate-limit bypass.
- Reproduce from a browser and record only the code and HTTP status; verify a successful search returns real product data before declaring the integration ready.
