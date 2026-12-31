# Kitt Copiloto - reglas R8 para JNI, ONNX Runtime, Room, Koin y Serialization.

-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Metodos JNI (WhisperNative, SherpaTtsNative y sus Companion, NativeDsp, NativeLibraryLoader).
# JNI_OnLoad usa RegisterNatives con nombres/firmas exactos: R8 no puede renombrar clases,
# inner classes Companion ni metodos native.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.copiloto.core.mlnative.** { *; }
-keep class com.copiloto.core.mlnative.WhisperNative$Companion { *; }
-keep class com.copiloto.core.mlnative.SherpaTtsNative$Companion { *; }
-keepclassmembers class com.copiloto.core.mlnative.** {
    native <methods>;
}

# ONNX Runtime Java API (usa JNI y reflexion para tensores)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
-dontwarn org.slf4j.**

# Room (entidades y bases de datos generadas)
-keep class com.copiloto.core.database.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-dontwarn androidx.room.paging.**

# Koin
-keep class org.koin.** { *; }
-dontwarn org.koin.**

# kotlinx.serialization (reglas de consumidor reforzadas)
-keep class kotlinx.serialization.** { *; }
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
    static <1>$serializer serializer(...);
}
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    *** serializer(...);
}

# SQLCipher
-keep class net.zetetic.database.sqlcipher.** { *; }
-dontwarn net.zetetic.database.sqlcipher.**

# Enums serializados
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
