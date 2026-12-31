plugins {
    id("copiloto.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.copiloto.core.platform"
}

dependencies {
    api(project(":core:common"))
    api(project(":core:designsystem"))
    api(project(":core:config"))
    api(project(":core:domain"))
    api(project(":core:audio"))
    api(project(":core:database"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    api(libs.androidx.datastore.preferences)
}
