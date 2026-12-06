# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Keep line numbers for Crashlytics stack traces while obfuscating source file names
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ==================== FIREBASE & GSON ====================
# Firebase, Google Play Services, AdMob, and mediation SDKs ship their own
# consumerProguardFiles inside their AARs. Do NOT add broad -keep rules for
# com.google.firebase.**, com.google.android.gms.**, or com.google.ads.** here,
# as doing so disables R8 shrinking and obfuscation across the entire SDK surface.
-keepattributes Signature
-keepattributes *Annotation*

-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ==================== FIREBASE AUTH (replaces the library's own rules) ====================
# build.gradle.kts ignores firebase-auth's bundled rules because they keep all of
# com.google.android.gms.internal.**. These are the same rules, scoped to the one package
# firebase-auth actually needs (its JSON response/proto classes are read by reflection).
# Re-check against the AAR's proguard.txt when upgrading firebase-auth.
-dontwarn com.google.appengine.api.**
-dontwarn okio.**
-dontwarn org.apache.**
-dontwarn retrofit.android.**
-dontwarn retrofit.appengine.**
-dontwarn retrofit.client.**
-dontwarn rx.**
-keepclasseswithmembernames interface * {
    @retrofit.http.* <methods>;
}
-keep class com.google.android.gms.internal.firebase-auth-api.** { *; }

# ==================== APP MODEL CLASSES ====================
# Keep only POJO model classes deserialized via Firebase RTDB / reflection
-keep class network.lynx.app.User { *; }
-keep class network.lynx.app.ReferralInfo { *; }
-keep class network.lynx.app.ReferralModel { *; }
-keep class network.lynx.app.CommissionInfo { *; }
-keep class network.lynx.app.NewsItem { *; }
-keep class network.lynx.app.Banner { *; }
-keep class network.lynx.app.FaqItem { *; }
-keep class network.lynx.app.LeaderBoardModel { *; }
-keep class network.lynx.app.NotificationInfo { *; }

# ==================== GENERAL OPTIMIZATION ====================
# Remove debug/verbose/info logging in release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Suppress harmless compile-time annotation & optional Unity mediation warnings
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn com.unity3d.**
