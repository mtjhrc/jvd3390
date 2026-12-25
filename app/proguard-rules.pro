# Shrink unused code without the AGP 9.5 optimization pipeline that caused
# the Android 15 startup crash. Keep names for framework/reflection entry points.
-dontoptimize
-dontobfuscate

# Activities, widget receivers, and callbacks are instantiated by Android/Glance.
-keep class dev.hrica.jvd3390.** { *; }

# WorkManager and Room initialize during application startup and use generated
# implementations plus reflection. Keep their runtime graph intact.
-keep class androidx.work.** { *; }
-keep class androidx.room.** { *; }
-keep class androidx.sqlite.** { *; }
-keep class androidx.startup.** { *; }

# Glance constructs widget RemoteViews through generated classes and callbacks.
-keep class androidx.glance.** { *; }
