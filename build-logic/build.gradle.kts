plugins {
    `kotlin-dsl`
}

group = "com.copiloto.buildlogic"

dependencies {
    implementation(libs.android.gradlePlugin)
    implementation(libs.kotlin.gradlePlugin)
    implementation(libs.compose.gradlePlugin)
    implementation(libs.serialization.gradlePlugin)
    implementation(libs.ksp.gradlePlugin)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "copiloto.android.application"
            implementationClass = "com.copiloto.buildlogic.AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "copiloto.android.library"
            implementationClass = "com.copiloto.buildlogic.AndroidLibraryConventionPlugin"
        }
        register("androidFeature") {
            id = "copiloto.android.feature"
            implementationClass = "com.copiloto.buildlogic.AndroidFeatureConventionPlugin"
        }
        register("jvmLibrary") {
            id = "copiloto.jvm.library"
            implementationClass = "com.copiloto.buildlogic.JvmLibraryConventionPlugin"
        }
    }
}
