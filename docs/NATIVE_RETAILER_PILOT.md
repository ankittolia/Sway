# Native retailer discovery (developer builds)

The Android Compose and iOS SwiftUI Discover screens now offer a separate **Shop real retailers** entry in development builds. Existing sample discovery, preference snapshots, native tab bar and Android sample queue remain unchanged. Release builds do not expose this developer catalog.

## Test on a device
1. Build the Android debug app or regenerate the iOS XcodeGen project and run the Debug configuration. Open Discover → Shop real retailers.
2. Enter the private SWAY developer access code directly into the app. Do not distribute it to testers. The existing Worker needs the real catalog flags/secrets configured. No local backend is necessary.
3. Search by category or keyword, optionally set retailer domain, size, color and maximum USD. Select a returned seller to repeat a filtered search. Swipe left/pass, right/save or up/love, undo, revisit saved offers from this page, or explicitly fetch next results. The saved page list is intentionally temporary; no fake products or cached pricing on failure.
4. Open the exact seller offer via its original link. Pictures load only from the public Shopify CDN, without sending credentials. Other image hosts, failed loads or unsupported formats show an unavailable state rather than placeholder fashion art.
5. A variant with an operator-approved `try_on_id` enables Try on me. The native Mirror panel requests a licensed/synthetic sample photo and explicit cloud-processing consent once; further approved looks reuse the sample. No personal/sensitive uploads in this pilot. The server rechecks the authorization, expiry, trusted CDN and consent. No client-supplied garment URL is sent.
6. Compare original and generated appearance. Up to three results are held in RAM per current catalog page; no disk cache. New searches, expiry (five minutes), removing sample/consent, or leaving the developer screen clears applicable data. The provider may retain uploads, and cancellation does not guarantee upstream GPU cancellation. This does not measure physical fit.

## Boundaries
- No new paid service, secrets in app binaries, new SDK dependencies, shipping configuration, live AR, or sizing model.
- The developer credential is distinct from dedicated GPU beta invites. Retailer image authorization remains operator-managed per docs/RETAILER_TRY_ON.md; no default approvals.
- Native clients share the existing versioned backend contract; this isolated developer screen does not alter the existing KMP preference store. Live swipe saves only exist for the current catalog page.
- iOS developer catalog Mirror is independent of its placeholder general Mirror, and Android developer catalog Mirror is independent of the existing sample queue. Both keep a reusable sample while browsing within the developer screen.
- Before 50-person release: use scoped user auth/quotas rather than the developer token, review privacy and image authorization, validate actual retailer coverage and GPU latency, and run both native builds and device tests.

## Validation checklist
- Debug entry visible, release entry absent; inspect a debug and release build.
- Correct and incorrect developer credentials; no fake fallback; category, retailer, size, color, budget, next page and empty responses.
- Swipe, save, previous/undo; card and link attribution; expired listings cleared.
- Missing/nonapproved variant does not offer inference; approved fixture generates using exact server ID, not URL. Replace/clear photo, decline consent, revisit cached look.
- Check both light/dark themes, VoiceOver/TalkBack, small displays, image limits, network errors, real inference latency and appearance fidelity.
