plugins { kotlin("multiplatform"); id("com.android.kotlin.multiplatform.library") }
kotlin {
 androidLibrary { namespace = "mirror.shared"; compileSdk = 36; minSdk = 26 }
 jvm()
 listOf(iosArm64(), iosSimulatorArm64(), iosX64()).forEach { target -> target.binaries.framework { baseName = "MirrorShared"; isStatic = true } }
}
