# Keep Kotlinx Serialization models & serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keep,includedescriptorclasses class com.ytmkmp.**$$serializer { *; }
-keepclassmembers class com.ytmkmp.** {
    *** Companion;
}
-keepclasseswithmembers class com.ytmkmp.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep SQLDelight database classes
-keep class com.ytmkmp.db.** { *; }

# Keep Media3 & ExoPlayer reflection targets
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Keep Ktor / OkHttp / Coroutines safely
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn kotlinx.coroutines.**

# Keep Android WebView JavaScript interfaces if used
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
