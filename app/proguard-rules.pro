# SENTRA Release R8 / ProGuard Optimization Rules

# Keep Retrofit / Moshi API interfaces and request/response DTOs intact
-keep interface com.example.data.remote.AwsApiService { *; }
-keep class com.example.data.remote.** { *; }
-keepclassmembers class com.example.data.remote.** { *; }

# Keep Room entities, DAOs, and database classes for runtime reflection
-keep class com.example.data.local.** { *; }

# Keep Android components instantiated by system/Firebase/WorkManager
-keep class com.example.SentraApplication { *; }
-keep class com.example.domain.SentraMessagingService { *; }
-keep class com.example.domain.SyncWorker { *; }

# Preserve line numbers for readable production crash stack traces
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations

# Strip verbose and debug logging from release builds (preserve warnings/errors)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
