plugins {
    id("copiloto.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.copiloto.core.domain"
}

dependencies {
    api(project(":core:common"))
    api(project(":core:config"))
    api(libs.kotlinx.coroutines.core)
}
