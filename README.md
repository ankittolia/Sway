# SWAY — Sprint 2
Native SwiftUI and Jetpack Compose with shared Kotlin discovery state. Local fictional catalog; no network requests. Preferences persist locally. Photo picker previews are session-only.

## Build prerequisites
Use the repository Gradle wrapper and the existing build configuration, Android SDK 36, and the JDK required by the configured toolchain. For iOS: macOS, Xcode and XcodeGen. The current dependency versions and wrapper are preserved from main; compatibility and security still require a successful native build and dependency review.

Android: `./gradlew :android:assembleDebug` or open root in Android Studio and run android.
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

## Dedicated Hugging Face beta v0.6 (development)
See [grant-gated Hugging Face setup](docs/HF_DEDICATED_BETA.md) for the dedicated GPU option and [Supabase beta access](docs/BETA_ACCESS.md) for the invite and quota safeguards. The beta targets up to 50 sample-only testers; deployment, real GPU throughput and billing terms are not validated. Both cloud modes remain disabled by default.


## Native retailer developer pilot
See [native retailer pilot](docs/NATIVE_RETAILER_PILOT.md). Debug Android and iOS include a live retailer Discover entry with an authorization-gated sample-only Mirror. Release builds retain existing sample discovery. Native compilation and live inference remain unverified.
