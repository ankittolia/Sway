# SWAY — Swipe into your style

## Vision
A premium AI personal stylist and shopping experience where users discover real retailer products by seeing themselves wearing them, rather than browsing generic models.

## Experience
- Optional guided full-body photo and selfie, progressive front/side measurements and eventual 360 scan. Browsing without photos remains available.
- Separate user-correctable appearance profile (colors/undertone, hair, face/body proportions) from preference learning.
- Natural-language shopping search across authorized retailer catalogs with product identity, size, price, availability and links.
- Swipe left pass, right save, up love; undo; saved collections and daily personalized edits.
- Agentic stylist: complete outfits, occasion-based recommendations, price alerts, optional store discovery.
- Photo virtual try-on: secure processing, cached render results, clear distinction between product photo and generated visualization.
- Live AR: start with face accessories, then shoes and full-body clothing as tracking and rendering mature.
- 360 digital twin: head-to-toe rotation, zoom, front/side/back, size and color comparison, layering and eventually garment physics, movement and lighting.
- Style battles, daily drops, challenges and optional friend voting.

## Design and architecture
Native SwiftUI and Jetpack Compose with shared KMP domain logic and one secure backend. Dark obsidian, ivory, sage accents; animated top tabs, floating-style bottom navigation, tactile swipe cards and accessibility. Prefer compatible stable platform APIs and maintain fallbacks. No unnecessary third-party dependencies.

## Accuracy and privacy
Appearance renders are not validated size predictions. Precision fit needs measured body and actual garment dimensions/material specifications and validation. Photos must remain private with explicit processing consent, deletion controls and no training without consent. No embedded provider secrets. Brand name is provisional pending clearance.

## Roadmap
1. Native premium UX and device validation.
2. Secure backend, authorized sample-to-real catalog migration, photo virtual try-on vertical slice.
3. Style DNA and conversational shopping agent.
4. Live accessory AR.
5. Measured 360 twin and validated fit, then fabric simulation.
6. Gamification, alerts and public beta.

Current v0.3 is an offline prototype: sample sorts are simulated, garment art is illustrative, photo previews session-only, AI and AR screens are entry points. Full Android/iOS compilation and UI tests remain to be verified.
