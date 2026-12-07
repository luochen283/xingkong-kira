# Keep kotlinx.serialization generated serializers across kernel, capabilities, and shell bridge DTOs
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class dev.planetarium.sky.** {
    *** Companion;
}
-keepclasseswithmembers class dev.planetarium.sky.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.planetarium.sky.**$$serializer { *; }

# Google Tink cryptography & shaded protobuf reflection rules
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# SQLCipher Android JNI bindings
-keep class net.zetetic.database.** { *; }
-keepnames class net.zetetic.database.sqlcipher.** { *; }

# M4 Coil 3 + Lottie + AndroidSVG R8 rules
-dontwarn com.caverock.androidsvg.**
-dontwarn okio.**
-keep class com.airbnb.lottie.model.** { *; }

# M5 WorkManager CoroutineWorker class name stability across SQLite WorkSpec persistence & R8
-keepnames class * extends androidx.work.ListenableWorker
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

