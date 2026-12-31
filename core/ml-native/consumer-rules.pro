# Reglas de consumidor para los wrappers JNI de core:ml-native.
# JNI_OnLoad registra los metodos native por nombre y firma exactos; R8 no debe
# ofuscar las clases, los companion objects ni los metodos native.
-keep class com.copiloto.core.mlnative.** { *; }
-keep class com.copiloto.core.mlnative.WhisperNative$Companion { *; }
-keep class com.copiloto.core.mlnative.SherpaTtsNative$Companion { *; }
-keepclassmembers class com.copiloto.core.mlnative.** {
    native <methods>;
}
