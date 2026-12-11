# =======================================================================
# TextDisplay - Release Obfuscation & R8/ProGuard Rules
# =======================================================================

# -----------------------------------------------------------------------
# 1. SAFE COMPACTION & OBFUSCATION (Compatible with all OEMs & Android 7-15+)
# -----------------------------------------------------------------------
-optimizationpasses 3
-renamesourcefileattribute "SourceFile"

# Retain essential runtime annotations (e.g., JavascriptInterface, InnerClasses)
-keepattributes *Annotation*,Signature,Exceptions,InnerClasses
-dontskipnonpubliclibraryclasses
-dontskipnonpubliclibraryclassmembers

# -----------------------------------------------------------------------
# 2. ELIMINATE SENSITIVE LOGGING CALLS FROM BYTECODE
# -----------------------------------------------------------------------
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
}

-assumenosideeffects class java.io.PrintStream {
    public void println(...);
    public void print(...);
}

# -----------------------------------------------------------------------
# 3. WEBVIEW BRIDGE PROTECTION (Obfuscate class name, keep @JavascriptInterface methods)
# -----------------------------------------------------------------------
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

-keep,allowobfuscation class com.noor.textdisplay.WebAppBridge {
    public <init>(...);
    @android.webkit.JavascriptInterface <methods>;
}

# -----------------------------------------------------------------------
# 4. ANDROID SYSTEM COMPONENTS (Required for OS binding)
# -----------------------------------------------------------------------
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
-keep public class * extends android.accessibilityservice.AccessibilityService
-keep public class * extends android.service.notification.NotificationListenerService
-keep public class * extends android.preference.Preference

-keepclassmembers class * extends android.app.Activity {
    public void *(android.view.View);
}

# Keep enum methods required by runtime
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep Parcelable and Serializable implementations
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# -----------------------------------------------------------------------
# 5. OKHTTP & NETWORK CLIENT PROTECTION
# -----------------------------------------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# -----------------------------------------------------------------------
# 6. GSON & JSON SERIALIZATION
# -----------------------------------------------------------------------
-keepattributes *Annotation*
-dontwarn com.google.gson.**
-keep class com.google.gson.** { *; }

# -----------------------------------------------------------------------
# 7. COROUTINES & ANDROIDX RUNTIME
# -----------------------------------------------------------------------
-dontwarn kotlinx.coroutines.**
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# -----------------------------------------------------------------------
# 8. INTERNAL SECURITY & CRYPTO (Obfuscate completely!)
# -----------------------------------------------------------------------
# Force maximum obfuscation on internal helper classes
-keep,allowobfuscation,allowoptimization class com.noor.textdisplay.AppSecurity { *; }
-keep,allowobfuscation,allowoptimization class com.noor.textdisplay.RenderApiClient { *; }
-keep,allowobfuscation,allowoptimization class com.noor.textdisplay.DecisionLogStore { *; }
-keep,allowobfuscation,allowoptimization class com.noor.textdisplay.S { *; }

# -----------------------------------------------------------------------
# 9. SHIZUKU NON-ROOT SHELL SERVICE & AIDL PROTECTION
# -----------------------------------------------------------------------
-keep class rikka.shizuku.** { *; }
-keep class com.noor.textdisplay.ShellInputUserService {
    <init>(...);
    public <init>();
}
-keep class * implements android.os.IInterface { *; }
-keep class * extends android.os.Binder { *; }
-keep class **$Stub { *; }
-keep class **$Stub$Proxy { *; }

