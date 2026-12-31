plugins {
    id("copiloto.android.library")
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.copiloto.core.designsystem"
    buildFeatures {
        compose = true
    }
}

dependencies {
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.ui.graphics)
    api(libs.androidx.compose.foundation)
    api(libs.androidx.compose.material3)
    api(libs.androidx.compose.runtime)
}
