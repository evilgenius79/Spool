import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing is read from keystore.properties (kept out of version control).
// Without that file, release builds are left unsigned and debug builds still work.
val keystoreFile = rootProject.file("keystore.properties")
val keystore = Properties().apply {
    if (keystoreFile.exists()) keystoreFile.inputStream().use { load(it) }
}

android {
    namespace = "io.github.evilgenius79.spool"
    // Compiled against 37 because current AndroidX needs it; targetSdk stays at 36 (Android 16),
    // whose runtime behaviour this app was written for.
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.evilgenius79.spool"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "1.6.0"
    }

    signingConfigs {
        if (keystoreFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystore.getProperty("storeFile"))
                storePassword = keystore.getProperty("storePassword")
                keyAlias = keystore.getProperty("keyAlias")
                keyPassword = keystore.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        // targetSdk 36 is deliberate (see compileSdk above).
        disable += "OldTargetApi"
        // Lint asks to rename mipmap-anydpi-v26 to mipmap-anydpi; aapt2 then fails to
        // link the adaptive icon (tried with AGP 9.5.3), so the folder keeps its qualifier.
        disable += "ObsoleteSdkInt"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.activity:activity-ktx:1.13.1")
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("com.google.android.material:material:1.14.0")

    // Casting: the Google Cast sender SDK (needs Google Play services on the phone) and
    // the device-picker dialogs. 23.0.0 is built with a newer Kotlin than the one inside
    // Android Gradle plugin 9.5.3 and fails to compile against, hence 22.3.1.
    implementation("com.google.android.gms:play-services-cast-framework:22.3.1")
    implementation("androidx.mediarouter:mediarouter:1.9.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
}
