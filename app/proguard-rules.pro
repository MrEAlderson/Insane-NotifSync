# R8 keep rules for InsaneNotifSync.
# Used by the minified release build (isMinifyEnabled = true in app/build.gradle.kts).

# Unused code is still removed and the rest optimized, but names stay readable (in stack traces too).
-dontobfuscate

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

# --- Tink (pulled in by security-crypto for the one-time legacy pairing migration) ---
# Compile-time-only annotations referenced by Tink; not needed at runtime.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# --- Speech recognition: native code looks these up by name ---
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class ai.onnxruntime.** { *; }

# --- Logging ---
# Strip verbose/debug/info logging from release builds: it runs for every notification and would
# otherwise write message content to logcat. Warnings and errors are kept.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
