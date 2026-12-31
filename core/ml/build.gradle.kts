plugins {
    id("copiloto.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.copiloto.core.ml"
}

dependencies {
    api(project(":core:common"))
    api(project(":core:config"))
    api(project(":core:audio"))
    api(project(":core:ml-native"))
    implementation(libs.onnxruntime.android)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.onnxruntime.jvm)
    testImplementation(project(":core:domain"))
}
