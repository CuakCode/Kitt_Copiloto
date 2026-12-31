plugins {
    id("copiloto.android.library")
}

android {
    namespace = "com.copiloto.core.audio"
}

dependencies {
    api(project(":core:common"))
    api(project(":core:config"))
    api(libs.kotlinx.coroutines.core)
}
