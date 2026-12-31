plugins {
    id("copiloto.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.copiloto.core.config"
}

dependencies {
    api(project(":core:common"))
    api(libs.kotlinx.serialization.json)
}
