# Keep gomobile Go engine bridge classes intact for JNI/gobind callbacks
-keep class com.kiwacapture.engine.** { *; }
-keep class go.** { *; }
-keep class * extends go.Seq$GoObject { *; }
-keepclassmembers class * {
    @go.Seq$Ref *;
}

# FFmpegKit calls native code through JNI and loads bundled FFmpeg libraries.
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class com.arthenica.smartexception.** { *; }
