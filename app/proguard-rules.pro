# EngineX ProGuard/R8 rules.
# Goal: shrink + obfuscate release code, keep only what Android and the native
# license bridge need. Native layer (libexguard.so) holds the Pro public key
# and the expected APK signing-cert digest; no secrets live in Java/Kotlin.

# --- Obfuscation tuning -----------------------------------------------------
-repackageclasses 'e'
-allowaccessmodification
-renamesourcefileattribute SourceFile
-obfuscationdictionary proguard-dictionary.txt
-classobfuscationdictionary proguard-dictionary.txt
-optimizationpasses 5

# --- Strip Android logging in release ---------------------------------------
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
    public static *** i(...);
    public static *** w(...);
    public static *** e(...);
    public static *** wtf(...);
    public static *** println(...);
}
-assumenosideeffects class java.io.PrintStream {
    public void println(...);
    public void print(...);
}

# --- EngineX Pro: JNI bridge must keep its names -----------------------------
# JNI resolves Java_com_subq_enginex_Pro_nativeVerifyLicense by exact class and
# method name. Keep ONLY the class name + native method: R8 should strip and
# rename everything else in Pro (no plaintext format strings left in dex).
-keepclasseswithmembernames,includedescriptorclasses class com.subq.enginex.Pro {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# AudioFx.load() restores preset by enum name (Enum.valueOf via SharedPreferences).
-keep enum com.subq.enginex.AudioFx$Preset { *; }

# --- NewPipeExtractor (full flavor only): reflection/service loading ---------
-keep class org.schabi.newpipe.extractor.** { *; }
-keep interface org.schabi.newpipe.extractor.** { *; }
# Rhino (JS engine inside NewPipeExtractor, full flavor only) references desktop APIs absent on Android.
-dontwarn java.beans.**
-dontwarn javax.script.**

-dontwarn org.schabi.newpipe.extractor.**

# --- Android Auto / media3 / VLC keep their own consumer rules --------------
-keep class com.subq.enginex.EngineXCarAppService { *; }
-keep class com.subq.enginex.EngineXVideoProjectionService { *; }
-keep class com.subq.enginex.PlaybackService { *; }

# AndroidX Car App: head-unit host instantiates Session by reflection
# (public no-arg ctor) and screens are restored by class name (saved state).
# Without these keeps R8 renames EngineXCarSession and strips its ctor
# -> NoSuchMethodException in CarActivityHostImpl on launch.
-keep class com.subq.enginex.EngineXCarSession { *; }
-keep class com.subq.enginex.CategoryScreen { *; }
-keep class com.subq.enginex.FolderScreen { *; }
-keep class com.subq.enginex.NowPlayingCarScreen { *; }
-keep class * extends androidx.car.app.Session { public <init>(); }
-keep class * extends androidx.car.app.Screen { *; }

# Old Android Auto SDK: CarActivityHostImpl instantiates EngineXVideoCarActivity
# by reflection (Class.getConstructor) — it is NOT in the manifest, so R8 does not
# keep it by default: crash "Exception while instantiating class e.aeq /
# NoSuchMethodException <init>" on video launch in AA/DHU (v120).
-keep class com.subq.enginex.EngineXVideoCarActivity { *; }
-keep class * extends com.google.android.apps.auto.sdk.CarActivity { *; }

# WebView JS bridge (NavBridge on the browser start page) resolves by method name.
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
