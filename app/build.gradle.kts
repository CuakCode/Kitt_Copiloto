import com.android.build.api.artifact.SingleArtifact
import java.io.File
import java.io.FileInputStream
import java.util.Properties
import java.util.zip.ZipException
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    id("copiloto.android.application")
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Firma release local opcional: nunca hardcodea rutas ni contraseñas.
// Si no existe keystore.properties ni las variables de entorno, el release se genera sin firmar.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.isFile) {
    FileInputStream(keystorePropertiesFile).use { keystoreProperties.load(it) }
}

fun releaseSigningValue(propertyName: String, envName: String): String? =
    keystoreProperties.getProperty(propertyName)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envName)?.takeIf { it.isNotBlank() }

val releaseStoreFilePath = releaseSigningValue("storeFile", "KITT_RELEASE_STORE_FILE")
val releaseStorePassword = releaseSigningValue("storePassword", "KITT_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = releaseSigningValue("keyAlias", "KITT_RELEASE_KEY_ALIAS")
val releaseKeyPassword = releaseSigningValue("keyPassword", "KITT_RELEASE_KEY_PASSWORD")
val releaseStoreFile = releaseStoreFilePath?.let { path ->
    val candidate = File(path)
    if (candidate.isAbsolute) candidate else rootProject.file(path)
}
val hasReleaseSigning = releaseStoreFile?.isFile == true &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

android {
    namespace = "com.copiloto"

    defaultConfig {
        applicationId = "com.copiloto"
        versionCode = 1
        versionName = "1.0.0"
        targetSdk = 36
        ndk {
            abiFilters += "arm64-v8a"
        }
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildFeatures {
        compose = true
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    lint {
        lintConfig = file("$rootDir/config/lint/lint.xml")
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable", "OldTargetApi")
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:config"))
    implementation(project(":core:database"))
    implementation(project(":core:audio"))
    implementation(project(":core:ml"))
    implementation(project(":core:ml-native"))
    implementation(project(":core:domain"))
    implementation(project(":core:platform"))
    implementation(project(":feature:driving"))
    implementation(project(":feature:enrollment"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:diagnostics"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(platform(libs.koin.bom))
    implementation(libs.koin.android)
    implementation(libs.koin.androidx.compose)
    implementation(libs.koin.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.sqlcipher.android)
    implementation(libs.onnxruntime.android)
}

// ---------------------------------------------------------------------------
// Auditoría anti-trackers / cero INTERNET sobre el manifiesto fusionado.
// ---------------------------------------------------------------------------
abstract class VerifyNoInternetPermissionTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mergedManifest: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val runtimeClasspath: ConfigurableFileCollection

    @TaskAction
    fun verify() {
        val manifest = mergedManifest.get().asFile.readText(Charsets.UTF_8)
        val violations = ArrayList<String>()

        val forbiddenPermissions = listOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE",
            "android.permission.CHANGE_NETWORK_STATE",
            "android.permission.CHANGE_WIFI_STATE",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.QUERY_ALL_PACKAGES",
        )
        for (permission in forbiddenPermissions) {
            if (Regex("""android:name\s*=\s*"${Regex.escape(permission)}"""").containsMatchIn(manifest)) {
                violations.add("Permiso prohibido en el manifiesto fusionado: $permission")
            }
        }
        if (Regex("""android:usesCleartextTraffic\s*=\s*"true"""").containsMatchIn(manifest)) {
            violations.add("android:usesCleartextTraffic=true está prohibido")
        }

        val forbiddenManifestTokens = listOf(
            "com.google.android.gms",
            "com.google.firebase",
            "com.google.android.gms.analytics",
            "com.crashlytics",
            "io.sentry",
            "com.appsflyer",
            "com.facebook.ads",
            "com.google.android.gms.ads",
        )
        for (token in forbiddenManifestTokens) {
            if (manifest.contains(token)) violations.add("Componente/SDK prohibido en el manifiesto: $token")
        }

        val forbiddenClassPrefixes = listOf(
            "com/google/android/gms/",
            "com/google/firebase/",
            "com/google/android/gms/analytics/",
            "io/sentry/",
            "com/crashlytics/",
            "okhttp3/",
            "retrofit2/",
            "com/facebook/ads/",
            "com/appsflyer/",
            "androidx/webkit/",
        )
        for (file in runtimeClasspath.files) {
            val name = file.name.lowercase()
            if (!name.endsWith(".jar") && !name.endsWith(".aar")) continue
            try {
                if (name.endsWith(".jar")) {
                    ZipFile(file).use { zip -> scanZip(zip, forbiddenClassPrefixes, violations) }
                } else {
                    ZipFile(file).use { aar ->
                        val classesEntry = aar.getEntry("classes.jar") ?: return@use
                        val tmp = File.createTempFile("verify-aar-", ".jar")
                        try {
                            aar.getInputStream(classesEntry).use { input ->
                                tmp.outputStream().use { output -> input.copyTo(output) }
                            }
                            ZipFile(tmp).use { inner -> scanZip(inner, forbiddenClassPrefixes, violations) }
                        } finally {
                            tmp.delete()
                        }
                    }
                }
            } catch (e: ZipException) {
                // Un artefacto no zip (p. ej. .so suelto) no contiene clases Java.
            }
        }

        if (violations.isNotEmpty()) {
            val unique = violations.distinct()
            throw org.gradle.api.GradleException(
                "verifyNoInternetPermission FALLÓ:\n" + unique.joinToString("\n") { " - $it" },
            )
        }
        logger.lifecycle("verifyNoInternetPermission: manifiesto y classpath libres de INTERNET y SDK prohibidos.")
    }

    private fun scanZip(zip: ZipFile, forbiddenPrefixes: List<String>, violations: MutableList<String>) {
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            val entryName = entry.name
            if (forbiddenPrefixes.any { entryName.startsWith(it) || entryName.contains("/$it") }) {
                violations.add("Clase de SDK prohibido en classpath: $entryName")
                if (violations.size > 50) return
            }
            if (entryName == "META-INF/MANIFEST.MF") continue
        }
    }
}

androidComponents {
    onVariants { variant ->
        val capitalized = variant.name.replaceFirstChar { it.uppercase() }
        val verifyTask = tasks.register<VerifyNoInternetPermissionTask>("verifyNoInternetPermission${capitalized}") {
            group = "verification"
            description = "Comprueba que el manifiesto fusionado ${variant.name} no declara INTERNET ni SDK prohibidos"
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            runtimeClasspath.from(
                variant.runtimeConfiguration.incoming.artifactView {
                    attributes.attribute(
                        org.gradle.api.attributes.Attribute.of("artifactType", String::class.java),
                        "android-classes-jar",
                    )
                    isLenient = true
                }.files,
            )
        }
        tasks.named("check") { dependsOn(verifyTask) }
        tasks.matching { it.name == "assemble$capitalized" }.configureEach { dependsOn(verifyTask) }
    }
}

tasks.register("verifyNoInternetPermission") {
    group = "verification"
    description = "Ejecuta la auditoría anti-trackers para todas las variantes"
    dependsOn(tasks.withType(VerifyNoInternetPermissionTask::class.java))
}
