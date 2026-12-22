# Guest retailer discovery

Android and iOS Discover load live Shopify listings on entry, without account or developer code. Search, category and retailer filters use the read-only GET /v1/discover endpoint. Retailer filters reflect actual returned sellers, not a guaranteed list of brands. Images are loaded only from the Shopify CDN; checkout is at the retailer. Saves are temporary session-only, not synchronized with Closet. Listing sessions refresh every five minutes to keep prices current. Samples remain separate. Guest try-on is not enabled: developer routes and garment approvals are unchanged.

## Rollout
- Both production Wrangler configs enable SWAY_PUBLIC_CATALOG_ENABLED; preview configs disable it. The existing catalog configuration, Shopify credentials, developer secret and two rate-limiter bindings must be present at runtime. No secret is included in the clients.
- GET /health should return guest_catalog:true. Verify GET /v1/discover?category=jackets without Authorization returns actual products and no try_on_id fields. Check the app on Android and iOS, including unavailable, empty, throttled, image-failure, filter, pagination and undo states.
- Limit: 20 requests per client IP per minute, 120 requests per edge location per minute. These are approximate location-scoped limits, not a hard global billing cap or a capacity guarantee. A missing limiter fails closed. Set SWAY_PUBLIC_CATALOG_ENABLED=false to disable guest requests. Confirm provider terms and quotas before inviting testers.
- Keep public browsing distinct from GPU compute and do not expose developer credentials. No change to billing, hardware or GPU grant.
