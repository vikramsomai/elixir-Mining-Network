import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.gms.google.services)
    alias(libs.plugins.firebase.crashlytics)
}

// Load secrets (e.g. CPX_SECURITY_HASH) from local.properties so they never
// land in source control. local.properties is gitignored.
val cpxLocalProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val cpxSecurityHash: String = cpxLocalProps.getProperty("CPX_SECURITY_HASH", "")

android {
    namespace = "network.lynx.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "network.lynx.app"
        minSdk = 24
        //noinspection OldTargetApi
        targetSdk = 36
        versionCode = 34
        versionName = "4.7"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // CPX Research secure hash injected from local.properties (never committed).
        buildConfigField("String", "CPX_SECURITY_HASH", "\"$cpxSecurityHash\"")
    }

    viewBinding{
        enable=true
    }
    buildFeatures {
        buildConfig = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    implementation ("com.squareup.retrofit2:retrofit:2.9.0")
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
    implementation ("com.squareup.retrofit2:converter-gson:2.9.0")
    // Import the BoM for the Firebase platform
    implementation("com.github.bumptech.glide:glide:4.16.0")
    implementation("com.google.android.gms:play-services-auth:21.2.0")

    implementation("androidx.annotation:annotation:1.0.0")

    // Also add the dependency for the Google Play services library and specify its version
    implementation("com.google.android.gms:play-services-ads:25.5.0")
    // Google UMP SDK for GDPR/EEA/UK consent (required before MobileAds.initialize())
    implementation("com.google.android.ump:user-messaging-platform:4.0.0")

    // Google Play In-App Updates & Reviews
    implementation("com.google.android.play:app-update:2.1.0")
    implementation("com.google.android.play:review:2.0.2")

    // CPX Research survey monetization SDK (JitPack).
    // 1.5.9 targets compileSdk <= 36 (1.8.x requires compileSdk 37 / AGP 9.1).
    implementation("com.github.MakeOpinionGmbH:cpx-research-SDK-Android:1.5.9")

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
    implementation("com.google.android.play:integrity:1.3.0")
    implementation(libs.activity)
    implementation(libs.constraintlayout)
    implementation(libs.firebase.auth)
    implementation(libs.kotlin.reflect)
    implementation ("com.airbnb.android:lottie:6.1.0")
    implementation(libs.lifecycle.process)
    testImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
}