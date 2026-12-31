plugins {
    id("copiloto.android.feature")
}

android {
    namespace = "com.copiloto.feature.diagnostics"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:config"))
    implementation(project(":core:domain"))
    implementation(project(":core:audio"))
    implementation(project(":core:ml"))
    implementation(project(":core:database"))
    implementation(project(":core:platform"))
}
