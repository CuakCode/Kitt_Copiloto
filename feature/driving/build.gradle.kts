plugins {
    id("copiloto.android.feature")
}

android {
    namespace = "com.copiloto.feature.driving"
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
}
