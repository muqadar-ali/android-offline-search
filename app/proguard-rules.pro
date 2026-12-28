# Offline Search — R8 rules (release minify currently disabled; keep this file ready)
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text** { *; }
-keep class com.tom_roush.** { *; }
-dontwarn com.tom_roush.**
-dontwarn com.google.mlkit.**
