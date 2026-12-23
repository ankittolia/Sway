# Developer pilot: one tap from Discover to Mirror

This is a browser-first developer evaluation, not a native app rollout or a public beta. It uses the existing public Hugging Face sample-only provider and the existing developer code. It does not change the model, upgrade compute, enable personal-photo processing or change invite quotas.

## Use
1. Open `/dev/discover` and enter the developer access code. Search for a garment or retailer.
2. An eligible exact variant displays **Try on me**. If none do, browse listings normally; no retailer photo is sent to inference.
3. Pick a licensed/synthetic sample model JPEG (up to 2 MB), confirm permission and generate. No additional photo upload is required when changing garments in the same session. Subsequent eligible items start generation on tap if consent is still active.
4. Compare original and AI output. Up to three generated results are cached as temporary browser object URLs on the current catalog page. New searches/page expiration clear results; removing the sample, changing/clearing access code or leaving the page clears the sample. No browser storage or database is used. The provider may retain uploads; personal and sensitive photos are not permitted in this evaluation. Canceling in the browser does not guarantee cancellation of GPU work upstream.
5. Open the original retailer listing for purchase. Generated appearance does not validate size or actual physical fit.

## Enable approved items only
Default: **no approved items**. Shopify Catalog access is not permission to send third-party images to a model. Obtain and document applicable merchant/platform authorization specifically for transferring the product image to Hugging Face and rendering the try-on preview. Use a permitted licensed sample-person photo; no training.

Set the Worker runtime variable `SWAY_APPROVED_GARMENTS` only after approval. It is a JSON array, max 50 entries, with one unique stable ID per exact product/variant/image combination. Keep permission documentation outside the public repo and use a non-sensitive reference. Example shape below uses fictitious values, not real permissions or a usable image:

```json
[
  {
    "id": "merchant-jacket-m-v1",
    "product_id": "EXACT_CATALOG_PRODUCT_ID",
    "variant_id": "EXACT_CATALOG_VARIANT_ID",
    "seller_domain": "merchant.example",
    "image_url": "https://cdn.shopify.com/s/files/1/2/approved-jacket.jpg?v=1",
    "category": "tops",
    "photo_type": "flat-lay",
    "permission_ref": "INTERNAL_APPROVAL_REFERENCE",
    "expires_at": "2027-01-01T00:00:00Z"
  }
]
```

Read exact product ID, offer ID, seller domain, and effective image URL from the authorized developer catalog API response; preserve exact variant association and versioned URL. The initial allowlist supports only HTTPS cdn.shopify.com /s/files/ JPEG images under 2 MB, no redirects, with future permission expiry. Category is tops, bottoms or one-pieces; photo type is flat-lay or model. No arbitrary URL is accepted from a client. Permission is operator-verified, not automatically verified by SWAY. Remove an entry to revoke new generation; rotate its ID if the approved garment asset changes. Do not repurpose catalog results for training or bulk extraction.

The Worker adds `try_on_id` only to offers that exactly match the allowlist, and rechecks the registry at generation. A new catalog try-on sends only the sample JPEG, consent, and opaque ID to SWAY's gateway; the gateway resolves the approved JPEG and invokes the existing model. The dedicated GPU/invite flow remains unchanged and does not accept this catalog route.

## Validation
Use mock approved and unapproved offers to verify that only the approved one has a CTA; verify auth, consent, expiry, wrong host, photo removal, repeat cache, and no silent fallback. Until an actual authorized garment is configured, the CTA will not appear on real catalog results. Test real inference latency/identity fidelity and provider data handling before enabling a wider beta.


---

## Code-free native retailer try-on pilot

The original developer-only browser and native tools remain available with their private developer access code. The code-free native Discover pilot described here is separate: browse live listings without a code and open a sample Mirror from Swipe, Grid or session saves when an exact variant is explicitly authorized. No tester Hugging Face account or developer code is needed. Neither ordinary retailer browsing nor Shopify access implies authorization for AI use.

## Pilot controls (disabled by default)

Before any activation, obtain documented merchant/platform permission for transfer of the exact product image to the configured Hugging Face model and rendering. Review grant hardware, duration, billing, privacy and provider retention terms. Complete isolated database tests and dedicated beta setup in [BETA_ACCESS.md](BETA_ACCESS.md). Only licensed or synthetic non-sensitive sample person photos are in scope.

- The code-free retailer pilot requires the configured dedicated provider, existing guest enrollment and catalog bindings, existing dedicated catalog try-on flag, and **SWAY_GUEST_CATALOG_TRY_ON_ENABLED=true**. Do not enable on the shared public HF demo. No deployment config enables the new flag.
- Configure SWAY_APPROVED_GARMENTS only for permission-approved product, variant, seller and image combinations. Example with fictitious values:
  
  ```json
  [{"id":"approved-jacket-v1","product_id":"EXACT_PRODUCT_ID","variant_id":"EXACT_VARIANT_ID","seller_domain":"merchant.example","image_url":"https://cdn.shopify.com/s/files/1/2/approved.jpg?v=1","category":"tops","photo_type":"flat-lay","permission_ref":"INTERNAL_REFERENCE","expires_at":"2027-01-01T00:00:00Z"}]
  ```
  
  Max 50 unique stable IDs; only HTTPS cdn.shopify.com /s/files/ JPEG under 2 MB, no redirects, future permission expiry; category tops, bottoms, one-pieces; photo type flat-lay or model. Never publish actual permission documents or secrets. Rotate the ID if the approved image/variant changes. Remove or expire the entry to revoke new renders.
- Guest Discover exposes only opaque IDs for exact matches when all required flags are configured; otherwise all listings remain display-only. The new /v1/beta/catalog-try-on route requires the same flags, an enrolled beta credential, consent and a catalog ID, never a caller-supplied garment or URL. The server rechecks the allowlist and reserves quota before fetching any retailer JPEG or invoking the dedicated GPU. The ID itself is not authorization. Database pause and quota apply even if the app still shows a previously fetched CTA.
- Disable SWAY_GUEST_CATALOG_TRY_ON_ENABLED to close the new route and hide IDs on fresh guest searches. Disable SWAY_BETA_CATALOG_TRY_ON_ENABLED to stop **all dedicated catalog renders** including the existing legacy invite route. Pause guest reservations in Supabase to stop new guest renders. Flags do not cancel in-flight work or hardware billing.
- Each selected look opens a native sample Mirror with an explicit Generate action, an indeterminate progress indicator and original/result images. The sample and result clear when the sheet closes; no disk cache or repeated auto-generation. Consent is required again for a retry. Closing may not cancel upstream processing. Images are for appearance only, not measured fit. Personal photo support and cross-look reusable photo/preview sessions are not in scope yet.

## Validation

Mock tests cover exposure default-off, provider and flag isolation, exact variant and expiry, missing consent and auth, malformed submissions, quota rejection before retailer fetch, and one dedicated render per accepted reservation. Test Android Debug and iOS Debug on-device (native compilers unavailable in this environment), with a mock authorized fixture first, then a licensed live garment after approval; check release builds hide the CTA, both browse modes, saves, dismiss, refusal, and busy/quota errors. Keep browsing working for unapproved products. No actual permission, hardware grant, database migration or deployment is implied by this change.
