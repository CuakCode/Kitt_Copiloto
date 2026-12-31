plugins {
    id("copiloto.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.copiloto.core.common"
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
}
