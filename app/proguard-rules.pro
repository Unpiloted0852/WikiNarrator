-dontobfuscate

-dontwarn com.google.re2j.Matcher
-dontwarn com.google.re2j.Pattern

# TODO: remove after reading challenge widget is removed
-keep class * implements androidx.glance.appwidget.action.ActionCallback { public <init>(); }


# JNI reads these fields and methods by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Phonon is called through JNA, which finds its functions, callbacks and structures by reflection.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class * extends com.sun.jna.Structure { *; }
-dontwarn java.awt.**
