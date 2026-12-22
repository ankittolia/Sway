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
