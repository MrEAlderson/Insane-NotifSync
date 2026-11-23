# R8 keep rules for InsaneNotifSync.
# Minification is still disabled in app/build.gradle.kts (isMinifyEnabled = false). These rules are
# the starting point for enabling it; verify a minified release build on a device before shipping.

# --- Xposed (libxposed) ---
# Loaded by name from META-INF/xposed/java_init.list inside system_server.
-keep class de.marcely.notifsyncer.xposed.XposedInit { *; }
-keep class de.marcely.notifsyncer.xposed.** { *; }
-dontwarn io.github.libxposed.**

# --- AIDL binder shared with the Xposed side ---
-keep class de.marcely.notifsyncer.ISystemService { *; }
-keep class de.marcely.notifsyncer.ISystemService$* { *; }

# --- Hidden API stubs (compileOnly) and Refine casts ---
-dontwarn android.**Hidden
-dontwarn android.**Hidden$*
-keep class dev.rikka.tools.refine.** { *; }

# --- kotlinx.serialization (protobuf wire format: class and field identity matter) ---
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class **$$serializer { *; }
-keep class de.marcely.notifsyncer.network.** { *; }

# --- Ktor / JmDNS ---
-dontwarn io.ktor.**
-dontwarn javax.jmdns.**
-dontwarn org.slf4j.**
