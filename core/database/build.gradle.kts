plugins {
    id("copiloto.android.library")
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.copiloto.core.database"
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    api(project(":core:common"))
    api(project(":core:config"))
    api(project(":core:domain"))
    api(libs.androidx.room.runtime)
    api(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.sqlcipher.android)
}
