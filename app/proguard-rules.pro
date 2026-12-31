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

# Room v3 (entidades, DAOs, base de datos generada y migraciones)
-keep class com.copiloto.core.database.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class androidx.room.** { *; }
-dontwarn androidx.room.**
-dontwarn androidx.room.paging.**
-keep class androidx.sqlite.** { *; }
-dontwarn androidx.sqlite.**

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

# SQLCipher 4.21.0 y SQLite
-keep class net.zetetic.** { *; }
-dontwarn net.zetetic.**

# Modelos de configuración y rutas de navegación serializadas con kotlinx.serialization
-keep class com.copiloto.core.config.** { *; }
-keep class com.copiloto.*Route { *; }

# Componentes declarados en AndroidManifest (servicio FGS, accesibilidad, CDM, tile, NFC, NLS)
-keep class com.copiloto.CopilotoApp { *; }
-keep class com.copiloto.MainActivity { *; }
-keep class com.copiloto.service.** { *; }
-keep class com.copiloto.companion.** { *; }
-keep class com.copiloto.tile.** { *; }
-keep class com.copiloto.nfc.** { *; }
-keep class com.copiloto.notify.** { *; }
-keep class com.copiloto.core.platform.NotificationBufferService { *; }

# Enums serializados
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
