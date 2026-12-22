# SWAY — Sprint 2
Native SwiftUI and Jetpack Compose with shared Kotlin discovery state. Local fictional catalog; no network requests. Preferences persist locally. Photo picker previews are session-only.

## Build prerequisites
JDK 17, Gradle 8.13 (install from official distribution), Android SDK 36. For iOS: macOS, Xcode 26.0 compatible with Kotlin 2.2.21, XcodeGen, Gradle on PATH (including Xcode build environment). Versions are compatibility baseline, not a security clearance or latest-version claim. No Gradle wrapper binary is bundled; generate and verify one locally before CI.

Android: `gradle :android:assembleDebug` or open root in Android Studio and run android.
iOS: `cd ios && xcodegen generate`, open Mirror.xcodeproj and select simulator. Direct Kotlin framework integration uses the Xcode prebuild script; signing needed for real devices.

## Local domain smoke test
`kotlinc shared/src/commonMain/kotlin/mirror/*.kt shared/src/jvmTest/kotlin/mirror/Smoke.kt -include-runtime -d /tmp/mirror-smoke.jar && java -jar /tmp/mirror-smoke.jar`

## Status
Domain tests and Swift parser can run on Linux; full Gradle/Xcode builds, generated framework Swift interop, UI tests, dependency resolution and vulnerability scans have not been verified. Do not ship until those pass. No real retailer, AR, virtual try-on or 3D simulation yet.

## Sprint 2
- Native category and budget controls, local preference snapshot/restore, reset and photo selection preview.
- Android photo preview currently requires API 28+; iOS uses PhotosPicker. Neither uploads photos. No actual try-on or AR yet.
- Internal module and bundle identifiers retain Mirror to avoid unnecessary migration; SWAY is a working brand pending clearance.
- Verified: Kotlin JVM smoke tests (including restore, malformed data, reset and filters); Swift parser. Not verified: native compilation, UI behavior, dependency security or device builds.

## Cloud try-on v0.4 (development)
See [browser-only cloud setup](docs/CLOUD_TRY_ON.md) for the sample-only Hugging Face + Cloudflare integration. The older local-only status above describes Sprint 2; the Android debug cloud flow is not yet live-validated.

## Modal private beta v0.5 (development)
See [browser-only Modal and Supabase setup](docs/MODAL_BETA.md) for the opt-in sample-only beta, invite codes and quota guardrails. Deployment and actual GPU latency/cost are not yet validated.
