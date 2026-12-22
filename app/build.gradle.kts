plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Google Home control is built in only when Google's Home APIs SDK is in home-sdk/ (see home-sdk/README.md).
val homeSdk = rootProject.file("home-sdk/com/google/android/gms/play-services-home").exists()

android {
    namespace = "com.solarwidget.sunsynk"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.solarwidget.sunsynk"
        minSdk = 26
        targetSdk = 35
        // Each GitHub build gets the next number, which the in-app update check compares.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "2.2 (build $build)"
    }

    // Release signing: GitHub decrypts app/release.jks.enc with the SIGNING_PASSPHRASE secret
    // and passes the file and passphrase in. Builds without them are signed with a debug key.
    val keystorePath = System.getenv("SIGNING_KEYSTORE")
    val keystorePass = System.getenv("SIGNING_PASSPHRASE")
    signingConfigs {
        if (keystorePath != null && keystorePass != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = keystorePass
                keyAlias = "solarwidget"
                keyPassword = keystorePass
            }
        }
    }

    sourceSets["main"].java.srcDir(if (homeSdk) "src/home/java" else "src/nohome/java")

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.window:window:1.3.0")   // foldables: where the hinge is, and table-top posture
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // Sends readings to the Solar Widget watch app (Wear OS)
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")   // spring motion
    // Google Home: switch devices the user shares (Android 10 and newer only; the app checks before using it).
    // Google's SDK isn't on a public Maven server, so it's only built in when home-sdk/ holds it.
    if (homeSdk) {
        implementation("com.google.android.gms:play-services-home:17.12.0")
        implementation("com.google.android.gms:play-services-home-types:17.12.0")
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
