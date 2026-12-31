plugins {
    id("copiloto.android.feature")
}

android {
    namespace = "com.copiloto.feature.settings"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:config"))
    implementation(project(":core:domain"))
    implementation(project(":core:database"))
    implementation(project(":core:ml"))
    implementation(project(":core:platform"))
    implementation(libs.kotlinx.serialization.json)
}
