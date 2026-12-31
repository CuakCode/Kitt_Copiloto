package com.copiloto.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

private fun Project.libs() = extensions.getByType<VersionCatalogsExtension>().named("libs")

private fun Project.configureKotlin() {
    // AGP 9 integra Kotlin (built-in Kotlin): no se aplica org.jetbrains.kotlin.android.
    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            freeCompilerArgs.addAll(
                "-opt-in=kotlin.RequiresOptIn",
            )
        }
    }
}

private fun Project.configureAndroidCommon(extension: CommonExtension) {
    extension.compileSdk = 36
    extension.buildToolsVersion = "36.1.0"
    extension.ndkVersion = "30.0.16248370"
    extension.defaultConfig.minSdk = 29

    extension.compileOptions.sourceCompatibility = JavaVersion.VERSION_17
    extension.compileOptions.targetCompatibility = JavaVersion.VERSION_17

    extension.buildFeatures.buildConfig = true

    // API 36: librerias nativas alineadas a 16 KB y sin extraccion legacy.
    extension.packaging.jniLibs.useLegacyPackaging = false
    extension.packaging.resources.excludes.addAll(
        setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/DEPENDENCIES",
            "/META-INF/INDEX.LIST",
            "META-INF/*.kotlin_module",
        ),
    )

    extension.testOptions.unitTests.all { test ->
        test.jvmArgs("-Djava.io.tmpdir=/var/tmp")
    }
}

private fun Project.addCoreTestDependencies() {
    val catalog = libs()
    dependencies {
        add("testImplementation", catalog.findLibrary("junit").get())
        add("testImplementation", catalog.findLibrary("kotlinx-coroutines-test").get())
    }
}

class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")
        configureAndroidCommon(extensions.getByType<LibraryExtension>())
        configureKotlin()
        addCoreTestDependencies()
    }
}

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")
        configureAndroidCommon(extensions.getByType<ApplicationExtension>())
        configureKotlin()
        addCoreTestDependencies()
    }
}

class AndroidFeatureConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
        val library = extensions.getByType<LibraryExtension>()
        configureAndroidCommon(library)
        library.buildFeatures.compose = true
        configureKotlin()
        addCoreTestDependencies()
        val catalog = libs()
        dependencies {
            add("implementation", platform(catalog.findLibrary("androidx-compose-bom").get()))
            add("implementation", catalog.findLibrary("androidx-activity-compose").get())
            add("implementation", catalog.findLibrary("androidx-lifecycle-runtime-compose").get())
            add("implementation", catalog.findLibrary("androidx-lifecycle-viewmodel-compose").get())
            add("implementation", catalog.findLibrary("androidx-lifecycle-viewmodel-ktx").get())
            add("implementation", catalog.findLibrary("androidx-compose-ui").get())
            add("implementation", catalog.findLibrary("androidx-compose-ui-graphics").get())
            add("implementation", catalog.findLibrary("androidx-compose-foundation").get())
            add("implementation", catalog.findLibrary("androidx-compose-material3").get())
            add("implementation", catalog.findLibrary("androidx-compose-runtime").get())
            add("implementation", catalog.findLibrary("androidx-compose-ui-tooling-preview").get())
            add("debugImplementation", catalog.findLibrary("androidx-compose-ui-tooling").get())
            add("implementation", platform(catalog.findLibrary("koin-bom").get()))
            add("implementation", catalog.findLibrary("koin-android").get())
            add("implementation", catalog.findLibrary("koin-androidx-compose").get())
            add("implementation", catalog.findLibrary("koin-core").get())
            add("implementation", catalog.findLibrary("kotlinx-coroutines-android").get())
        }
    }
}

class JvmLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.jvm")
        val catalog = libs()
        dependencies {
            add("testImplementation", catalog.findLibrary("junit").get())
            add("testImplementation", catalog.findLibrary("kotlinx-coroutines-test").get())
        }
    }
}
