# =====================================================================
# UNIVERSAL OPTIMIZED PROGUARD/R8 RULES
# =====================================================================
# Designed for maximum code shrinking, obfuscation, and safety.
# Works across standard Android apps, Retrofit, Firebase, Room, OkHttp, 
# Kotlin Serialization, and Moshi without unnecessary APK bloat.

# Broadens visibility modifiers for better inlining and optimization
-allowaccessmodification

# Obfuscates code by flattening package structures into the root package.
# This significantly reduces APK size and hides class structures.
-repackageclasses ''

# =====================================================================
# CORE ANDROID KEEP RULES
# =====================================================================
# Keeps entry points which are instantiated via reflection by the Android OS.
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
-keep public class * extends android.app.backup.BackupAgentHelper
-keep public class * extends android.preference.Preference

# =====================================================================
# REFLECTION & SERIALIZATION SAFEGUARDS
# =====================================================================
# Keep Generic Signatures, Annotations, and Metadata required by Kotlin Serialization, Moshi, & Retrofit
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Metadata

# Keep any classes and members marked with @Keep (like data classes/models)
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep <fields>;
    @androidx.annotation.Keep <methods>;
}

# =====================================================================
# KOTLIN SERIALIZATION SUPPORT
# =====================================================================
# Keep Kotlin Serialization auto-generated companion serializers and properties
-keepclassmembers class * {
    @kotlinx.serialization.Serializable *;
    *** Companion;
}
-keep class * implements kotlinx.serialization.KSerializer { *; }

# =====================================================================
# MOSHI & DATA MODELS SUPPORT
# =====================================================================
# Keep Moshi-specific classes and generated adapters
-keep class com.squareup.moshi.** { *; }
-dontwarn com.squareup.moshi.**
-keep class *JsonAdapter { *; }
-keep class * implements com.squareup.moshi.JsonAdapter { *; }
-keep class * extends com.squareup.moshi.JsonAdapter { *; }
-keepclassmembers class * {
    @com.squareup.moshi.ToJson <methods>;
    @com.squareup.moshi.FromJson <methods>;
}

# =====================================================================
# RETROFIT & HTTP SUPPORT (HIGHLY OPTIMIZED)
# =====================================================================
# Instead of keeping all Retrofit classes, we keep only Retrofit annotations 
# and method signatures so R8 can shrink Retrofit itself aggressively.
-keepclassmembers class * {
    @retrofit2.http.** <methods>;
}
-dontwarn retrofit2.**

# =====================================================================
# ROOM DATABASE SUPPORT
# =====================================================================
# Keep classes extending RoomDatabase
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.**

# =====================================================================
# GLOBAL WARNING SUPPRESSION & IPC
# =====================================================================
# Suppresses missing classes warnings globally to prevent R8 compilation crashes.
-dontwarn **

# Keep all classes that extend Binder (like AIDL Stubs)
-keep class * extends android.os.Binder { *; }

# Keep all classes that implement IInterface (like AIDL interfaces)
-keep interface * extends android.os.IInterface { *; }

# =====================================================================
# SHIZUKU API SUPPORT
# =====================================================================
-keep class rikka.shizuku.** { *; }
-keep interface rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# =====================================================================
# ACCESSIBILITY SERVICES & CORE APP COMPONENTS
# =====================================================================
-keep public class * extends android.accessibilityservice.AccessibilityService { *; }
-keepclassmembers class * extends android.accessibilityservice.AccessibilityService { *; }
-keep class com.example.service.** { *; }
-keepnames class com.example.service.** { *; }
-keep class com.example.shizuku.** { *; }
-keepnames class com.example.shizuku.** { *; }
-keep class com.example.database.** { *; }
-keepnames class com.example.database.** { *; }
-keep class com.example.MainActivity { *; }

# =====================================================================
# WEBVIEW JAVASCRIPT INTERFACE BRIDGE
# =====================================================================
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.example.bridge.NativeJsBridge { *; }

# =====================================================================
# MEDIA3 & NEXTLIB FFMPEG DECODERS (JNI SAFETY)
# =====================================================================
-keep class io.github.anilbeesetti.nextlib.** { *; }
-keep class androidx.media3.decoder.** { *; }