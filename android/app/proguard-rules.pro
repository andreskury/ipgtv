# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class ** { *** Companion; *; }
-keepclasseswithmembers class **$$serializer { *; }
# Ktor / netty-free CIO engine
-dontwarn org.slf4j.**
-dontwarn io.ktor.**
-keep class io.ktor.** { *; }
-dontwarn java.lang.management.**
# Media3 loads the FFmpeg audio renderer by reflection (DefaultRenderersFactory, extension mode ON).
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { <init>(...); }
