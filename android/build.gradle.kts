plugins { id("com.android.application"); kotlin("android"); id("org.jetbrains.kotlin.plugin.compose") }
android {
 namespace = "mirror.android"; compileSdk = 36
 defaultConfig { applicationId = "mirror.android"; minSdk = 26; targetSdk = 36; versionCode = 2; versionName = "0.2" }
 buildFeatures { compose = true; buildConfig = true }
 val googleClientId = providers.gradleProperty("swayGoogleWebClientId").orElse("").get()
 require(googleClientId.isEmpty() || googleClientId.matches(Regex("[A-Za-z0-9_-]+\\.apps\\.googleusercontent\\.com")))
 defaultConfig { buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleClientId\""); buildConfigField("boolean", "ACCOUNT_DELETION_ENABLED", providers.gradleProperty("swayAccountDeletionEnabled").orElse("false").get().toBoolean().toString()) }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(17) }
dependencies {
 implementation(project(":shared"))
 implementation("androidx.credentials:credentials:1.5.0")
 implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
 implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
 implementation(platform("androidx.compose:compose-bom:2026.12.00"))
 implementation("androidx.compose.material3:material3")
 implementation("androidx.activity:activity-compose:1.10.1")
}
