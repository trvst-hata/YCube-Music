# Keep Android Manifest components & services
-keep public class com.ytmkmp.MainActivity { *; }
-keep public class com.ytmkmp.player.PlaybackService { *; }
-keep public class com.ytmkmp.player.SleepTimerReceiver { *; }

# Keep Kotlinx Serialization models & serializers
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.SerializationKt
-keep,includedescriptorclasses class com.ytmkmp.**$$serializer { *; }
-keepclassmembers class com.ytmkmp.** {
    *** Companion;
}
-keepclasseswithmembers class com.ytmkmp.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.ytmkmp.** { *; }

# Keep SQLDelight database classes & drivers
-keep class com.ytmkmp.db.** { *; }
-keep class app.cash.sqldelight.** { *; }

# Keep Compose runtime & UI resources
-keep class androidx.compose.runtime.** { *; }
-keep class org.jetbrains.compose.** { *; }

# Keep Media3 & ExoPlayer reflection targets
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Keep Ktor / OkHttp / Coroutines safely
-keep class io.ktor.** { *; }
-dontwarn io.ktor.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn kotlinx.coroutines.**
-dontwarn kotlinx.atomicfu.**
-dontwarn org.slf4j.**
-dontwarn sun.misc.**
-dontwarn java.lang.invoke.StringConcatFactory

# Keep Android WebView JavaScript interfaces & Webkit compat
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class androidx.webkit.** { *; }
-dontwarn androidx.webkit.**
