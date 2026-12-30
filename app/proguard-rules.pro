# Keep kotlinx.serialization DTOs
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.chronos.ai.data.remote.dto.**$$serializer { *; }
-keepclassmembers class com.chronos.ai.data.remote.dto.** {
    *** Companion;
}

# Native entry points and the callbacks looked up by name from bridge.cpp.
-keep class com.chronos.ai.ai.local.NativeLlama { native <methods>; }
-keepclassmembers class com.chronos.ai.ai.local.InferenceEvents {
    boolean progress(int, int);
    boolean piece(byte[]);
}
