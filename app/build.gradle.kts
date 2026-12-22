plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

/**
 * The release notes in .github/release-notes, copied into the app's assets,
 * so What's new reads the same notes as the release page.
 */
abstract class BundleReleaseNotes : DefaultTask() {
    @get:InputDirectory
    abstract val notes: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun copy() {
        val target = output.get().asFile.resolve("release-notes")
        target.deleteRecursively()
        target.mkdirs()
        notes.get().asFile.listFiles { file -> file.name.endsWith(".md") }?.forEach { it.copyTo(target.resolve(it.name)) }
    }
}

val bundleReleaseNotes = tasks.register<BundleReleaseNotes>("bundleReleaseNotes") {
    notes.set(rootProject.layout.projectDirectory.dir(".github/release-notes"))
}

androidComponents {
    onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(bundleReleaseNotes, BundleReleaseNotes::output) }
}

// Release signing: only with the private key from the environment
// (KULTRDL_KEYSTORE_FILE, set by the release workflow from repository
// secrets). Without it a release build is left unsigned. No signing key is
// ever kept in this repository.
val envKeystore = System.getenv("KULTRDL_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.isFile }

android {
    namespace = "app.kultr.dl"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.kultr.dl"
        minSdk = 26
        targetSdk = 36
        versionCode = 14
        versionName = "1.7.1"
    }

    signingConfigs {
        create("release") {
            if (envKeystore != null) {
                storeFile = envKeystore
                storeType = "PKCS12"
                storePassword = System.getenv("KULTRDL_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KULTRDL_KEY_ALIAS") ?: "kultrdl"
                keyPassword = System.getenv("KULTRDL_KEY_PASSWORD") ?: System.getenv("KULTRDL_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            if (envKeystore != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    // yt-dlp, Python and ffmpeg are native per processor type: one APK per
    // ABI keeps each download small, and a universal one fits any phone.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            isUniversalApk = true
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

    packaging {
        // youtubedl-android runs Python and ffmpeg from the extracted native library directory.
        jniLibs {
            useLegacyPackaging = true
            // Prebuilt and already stripped (the Python and ffmpeg archives are not ELF at all).
            keepDebugSymbols += "**/*.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/DEPENDENCIES"
            excludes += "/META-INF/LICENSE*"
            excludes += "/META-INF/NOTICE*"
        }
    }

    lint {
        disable += "UnsafeOptInUsageError"
        disable += "MissingTranslation"
        abortOnError = true
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.datasource.okhttp)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    implementation(libs.youtubedl.library)
    implementation(libs.youtubedl.ffmpeg)
    implementation(libs.jaudiotagger)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.junit)
}
