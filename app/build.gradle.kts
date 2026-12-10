import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.gms.google.services)
    alias(libs.plugins.firebase.crashlytics)
}

// Release signing comes from keystore.properties in the project root (gitignored, never
// committed: the repo is public). Without that file, release builds are left unsigned.
val signingProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "network.lynx.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "network.lynx.app"
        minSdk = 24
        //noinspection OldTargetApi
        targetSdk = 36
        versionCode = 43
        versionName = "4.9"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    viewBinding{
        enable=true
    }
    buildFeatures {
        buildConfig = true
    }
    signingConfigs {
        if (signingProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // firebase-auth (up to at least 24.x) ships "-keep class com.google.android.gms.internal.** { *; }",
            // which blocks renaming of ~9,500 Play services / AdMob classes and dragged the Play Console
            // obfuscation score under 25%. Its rules are re-added, narrowed, in proguard-rules.pro.
            optimization {
                keepRules {
                    ignoreFrom("com.google.firebase:firebase-auth")
                }
            }
        }
        debug {
            isMinifyEnabled = false
            isDebuggable = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation("androidx.browser:browser:1.8.0")
    implementation("com.github.lelloman:android-identicons:v11")
    implementation("androidx.work:work-runtime-ktx:2.8.1")
    implementation ("androidx.core:core-ktx:1.13.0")
    // Android 12+ SplashScreen API (with backward-compat down to minSdk) — shows the
    // branded icon the instant the process starts, before any Activity inflates.
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation ("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation ("androidx.recyclerview:recyclerview:1.3.2")
    // Shimmer skeleton-loading placeholders shown while real data loads on each screen.
    implementation("com.facebook.shimmer:shimmer:0.5.0")
    // When using the BoM, you don't specify versions in Firebase library dependencies
    // Import the BoM for the Firebase platform
    implementation("com.github.bumptech.glide:glide:4.16.0")
    implementation("com.google.android.gms:play-services-auth:21.2.0")

    implementation("androidx.annotation:annotation:1.9.1")

    // Also add the dependency for the Google Play services library and specify its version
    implementation("com.google.android.gms:play-services-ads:25.5.0")
    // The adapter does not pull in the Unity Ads SDK itself; without it mediation throws
    // NoClassDefFoundError at runtime and R8 fails on missing com.unity3d.* classes.
    implementation("com.unity3d.ads:unity-ads:4.22.0")
    implementation("com.google.ads.mediation:unity:4.22.0.0")
    // Google UMP SDK for GDPR/EEA/UK consent (required before MobileAds.initialize())
    implementation("com.google.android.ump:user-messaging-platform:4.0.0")

    // Google Play In-App Updates & Reviews
    implementation("com.google.android.play:app-update:2.1.0")
    implementation("com.google.android.play:review:2.0.2")

    implementation(platform("com.google.firebase:firebase-bom:33.1.2"))

    implementation("com.google.firebase:firebase-database")
    implementation("com.google.firebase:firebase-functions")
    implementation("com.google.firebase:firebase-analytics")
    implementation("com.google.firebase:firebase-messaging")
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.firebase:firebase-config")
    implementation("com.google.firebase:firebase-crashlytics")
    implementation("com.google.firebase:firebase-appcheck")
    implementation("com.google.firebase:firebase-appcheck-playintegrity")
    implementation("com.google.firebase:firebase-appcheck-debug")
    implementation(libs.activity)
    implementation(libs.constraintlayout)
    implementation(libs.firebase.auth)
    implementation(libs.lifecycle.process)
    testImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
}