# ProGuard rules of the release build (createReleaseDistributable,
# packageRelease*). Only shrinking: Compose does not obfuscate by default,
# and nothing here turns it on.

# ---------------------------------------------------------------- JNI
# The native libraries bind their functions by name (Java_<Class>_<method>):
# the classes with native methods keep their names and members.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class WfssNative { *; }
-keep class AudioEngine { *; }
-keep class NativeVault { *; }
-keep class NativeInput { *; }
-keep class WaylandNative { *; }
-keep class WinScreens { *; }

# ---------------------------------------------------------------- ZXing
# The QR code of the pairing window. ZXing reads its options with
# Enum.valueOf (ErrorCorrectionLevel): the shrinker must not unbox or
# remove its enums, or the QR code silently does not appear.
-keep class com.google.zxing.** { *; }

# ---------------------------------------------------------------- JavaCV / JavaCPP / FFmpeg
# JavaCPP loads its classes, fields and native libraries by reflection and
# from JNI: nothing of it may be removed or renamed.
-keep class org.bytedeco.** { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Optional integrations of JavaCPP and JavaCV that this program never uses
# and does not ship: Maven plugin, OSGi, SLF4J logging, OpenGL/OpenCL (JOGL),
# JavaFX, libGDX, Android, CPython and NumPy presets, OpenCV for Android.
-dontwarn org.apache.maven.**
-dontwarn org.osgi.annotation.**
-dontwarn org.slf4j.**
-dontwarn com.jogamp.**
-dontwarn javafx.**
-dontwarn com.badlogic.gdx.**
-dontwarn android.**
-dontwarn org.bytedeco.cpython.**
-dontwarn org.bytedeco.numpy.**
-dontwarn org.opencv.android.**
-dontwarn org.bytedeco.javacpp.tools.**
