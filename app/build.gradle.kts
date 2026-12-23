import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val engineAarFile = System.getenv("KIWA_ENGINE_AAR_PATH")
    ?.takeIf { it.isNotBlank() }
    ?.let { file(it) }
    ?: file("libs/KiwaCaptureEngine.aar")
val hasEngineAar = engineAarFile.isFile

// Debug/Robolectric builds may run without the native engine so UI tests can
// execute in IDEs and cloud previews. A Release APK must never silently omit it.
val verifyEngineAarForRelease = tasks.register("verifyEngineAarForRelease") {
    group = "verification"
    description = "Verifies that the ARM64 gomobile engine is bundled before a Release build."

    doLast {
        if (!engineAarFile.isFile) {
            throw GradleException(
                "KiwaCaptureEngine.aar is missing. Generate it with gomobile bind " +
                    "and place it at app/libs/KiwaCaptureEngine.aar before building Release. " +
                    "A Release APK without libgojni.so is not a functional KiwaCapture build."
            )
        }

        ZipFile(engineAarFile).use { aar ->
            val classes = aar.getEntry("classes.jar")
            val nativeEngine = aar.getEntry("jni/arm64-v8a/libgojni.so")
            if (classes == null || classes.size <= 0L) {
                throw GradleException("KiwaCaptureEngine.aar has no valid classes.jar.")
            }
            if (nativeEngine == null || nativeEngine.size <= 0L) {
                throw GradleException(
                    "KiwaCaptureEngine.aar has no ARM64 native engine at jni/arm64-v8a/libgojni.so."
                )
            }
        }
    }
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(verifyEngineAarForRelease)
}

tasks.matching { it.name == "preIsolatedTestBuild" }.configureEach {
    dependsOn(verifyEngineAarForRelease)
}

val appVersionName = System.getenv("KIWA_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "0.1.0"
val appVersionCode = System.getenv("KIWA_VERSION_CODE")?.toIntOrNull()?.takeIf { it > 0 } ?: 1

val releaseStoreFilePath = System.getenv("KIWA_KEYSTORE_PATH")
val releaseStorePassword = System.getenv("KIWA_KEYSTORE_PASSWORD")
val releaseKeyAlias = System.getenv("KIWA_KEY_ALIAS")
val releaseKeyPassword = System.getenv("KIWA_KEY_PASSWORD")
val hasReleaseSigning = !releaseStoreFilePath.isNullOrBlank() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank() &&
    file(releaseStoreFilePath).exists()

android {
    namespace = "io.github.leaenojqdo.kiwacapture"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.leaenojqdo.kiwacapture"
        minSdk = 30
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "ENGINE_AAR_BUNDLED", hasEngineAar.toString())
        buildConfigField("String", "ENGINE_AAR_PACKAGE", "\"com.kiwacapture.engine\"")
    }

    signingConfigs {
        create("debugConfig") {
            storeFile = file("${rootDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debugConfig")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            ndk {
                abiFilters += "arm64-v8a"
            }
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        // Side-by-side device tests must never require or reuse the production
        // release key. The isolated package is signed with the local debug key.
        create("isolatedTest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".isolatedtest"
            versionNameSuffix = "-isolatedtest"
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debugConfig")
            ndk {
                abiFilters += "arm64-v8a"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    if (hasEngineAar) {
        implementation(files(engineAarFile))
    }

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    // Minimal LGPL FFmpeg build: remux MP4/TS recordings to Matroska without re-encoding.
    implementation(libs.ffmpeg.kit.min)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.compose.ui.test.junit4)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
