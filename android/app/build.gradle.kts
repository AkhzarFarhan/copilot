plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Screenshots and whole-engine tests (Robolectric, ~160 MB of downloads) are only built with -Pscreenshots.
val screenshots = project.hasProperty("screenshots")

android {
    namespace = "com.copilot.amaze"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.copilot.amaze"
        minSdk = 26
        targetSdk = 34
        // GitHub builds number themselves from the workflow run, so each one
        // installs over the last; local builds stay 2 / "2.0".
        versionCode = System.getenv("COPILOT_VERSION_CODE")?.toIntOrNull() ?: 2
        versionName = System.getenv("COPILOT_VERSION_CODE")?.let { "2.0.$it" } ?: "2.0"
    }

    // Release signing comes from environment variables (the GitHub workflow fills
    // them from repository secrets). Without them a local release build stays
    // unsigned; on GitHub (CI set) it falls back to COPILOT_DEBUG_KEYSTORE or the debug key.
    val releaseKeystore = System.getenv("COPILOT_KEYSTORE_FILE")
    val ciDebugKeystore = System.getenv("COPILOT_DEBUG_KEYSTORE")
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("COPILOT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("COPILOT_KEY_ALIAS")
                keyPassword = System.getenv("COPILOT_KEY_PASSWORD")
            }
        }
        if (ciDebugKeystore != null) {
            create("ciDebug") {
                storeFile = file(ciDebugKeystore)
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            signingConfig = when {
                releaseKeystore != null -> signingConfigs.getByName("release")
                ciDebugKeystore != null -> signingConfigs.getByName("ciDebug")
                System.getenv("CI") != null -> signingConfigs.getByName("debug")
                else -> null
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        // The fast GitHub release job skips the release lint check (lintVital).
        checkReleaseBuilds = System.getenv("CI_FAST_RELEASE") == null
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }
    sourceSets {
        getByName("test") {
            if (screenshots) java.srcDir("src/screenshotTest/java")
        }
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation("com.github.mik3y:usb-serial-for-android:3.8.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
    if (screenshots) testImplementation("org.robolectric:robolectric:4.14.1")
}

// Screenshot tests render the real views with Robolectric; run with -Pscreenshots.
tasks.withType<Test>().configureEach {
    systemProperty("screenshots", if (screenshots) "1" else "")
    systemProperty("screenshotDir", layout.buildDirectory.dir("screenshots").get().asFile.absolutePath)
    maxHeapSize = "2g"
    // The picture classes are slow and independent of each other
    if (screenshots) maxParallelForks = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)
}
