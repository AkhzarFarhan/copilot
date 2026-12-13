plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.copilot.amaze"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.copilot.amaze"
        minSdk = 26
        targetSdk = 34
        // GitHub builds number themselves from the workflow run, so each one
        // installs over the last; local builds stay 1 / "1.0".
        versionCode = System.getenv("COPILOT_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("COPILOT_VERSION_CODE")?.let { "1.0.$it" } ?: "1.0"
    }

    // Release signing comes from environment variables (the GitHub workflow fills
    // them from repository secrets). Without them a local release build stays
    // unsigned; on GitHub (CI set) it falls back to the debug key so the APK installs.
    val releaseKeystore = System.getenv("COPILOT_KEYSTORE_FILE")
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("COPILOT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("COPILOT_KEY_ALIAS")
                keyPassword = System.getenv("COPILOT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = when {
                releaseKeystore != null -> signingConfigs.getByName("release")
                System.getenv("CI") != null -> signingConfigs.getByName("debug")
                else -> null
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            // ReplaySource is compiled only for debug builds.
            sourceSets.getByName("debug").java.srcDirs("src/debug/java")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        // The fast GitHub release job skips the release lint check (lintVital);
        // local and Android Studio release builds still run it.
        checkReleaseBuilds = System.getenv("CI_FAST_RELEASE") == null
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("com.github.mik3y:usb-serial-for-android:3.8.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
