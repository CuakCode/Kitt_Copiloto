package com.copiloto.core.platform

import android.Manifest
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.config.AppPrioritiesConfig
import com.copiloto.core.config.NavigationTarget
import com.copiloto.core.config.YouTubeTarget
import com.copiloto.core.domain.DeepLinkBuilder
import com.copiloto.core.domain.MediaAction
import com.copiloto.core.domain.NavApp
import com.copiloto.core.domain.SearchEngine
import com.copiloto.core.domain.SpanishPhoneticNormalizer

data class LaunchOutcome(
    val description: String,
    val packageName: String? = null,
    val fallbackUsed: Boolean = false,
    val autoPlayArmedFor: String? = null,
)

/**
 * Lanza Intents hacia apps de terceros priorizando paquetes instalados configurables.
 * Todas las acciones se comprueban contra el `PackageManager` y nunca lanzan excepciones
 * no controladas al orquestador.
 */
class IntentLauncher(
    context: Context,
    private val logger: AppLogger,
    private val prioritiesProvider: () -> AppPrioritiesConfig,
    private val accessibilityEnabledProvider: () -> Boolean = { false },
    private val clockMs: () -> Long = SystemClock::uptimeMillis,
) {
    private val appContext = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun isPackageInstalled(packageName: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getApplicationInfo(packageName, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (e: SecurityException) {
        logger.warn("EXEC", "PKG_VISIBILITY", "Visibilidad de paquetes denegada para $packageName: ${e.message}")
        false
    }

    fun launchNavigation(destination: String, app: NavApp): AppResult<LaunchOutcome> {
        val config = prioritiesProvider()
        val links = DeepLinkBuilder.navigationLinks(app, destination, config)
        if (links.isEmpty()) {
            return AppResult.Failure(AppError.Unsupported("No hay app de navegación configurada para $app"))
        }
        var attempted = 0
        for (link in links) {
            val pkg = link.packageName
            if (pkg != null && !isPackageInstalled(pkg)) continue
            attempted++
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link.uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (pkg != null) intent.setPackage(pkg)
            if (tryStart(intent, "NAV")) {
                val target = config.navigationTargets.firstOrNull { target -> target.uriTemplates.any { link.uri.startsWith(it.substringBefore("{q}")) } }
                val label = (target as NavigationTarget?)?.displayName ?: "GPS"
                return AppResult.Success(LaunchOutcome("Navegando con $label", pkg))
            }
        }
        logger.warn("EXEC", "NAV_FAILED", "No se pudo lanzar navegación", metrics = mapOf("attempted" to attempted.toDouble()))
        return AppResult.Failure(AppError.NotFound("No hay ninguna app de navegación instalada que pueda abrir esa ruta"))
    }

    fun searchYouTube(query: String, requestedApp: String? = null): AppResult<LaunchOutcome> {
        val config = prioritiesProvider()
        val requested = requestedApp?.let { SpanishPhoneticNormalizer.normalizeText(it) }
        if (requested == "spotify" && isPackageInstalled(SPOTIFY_PACKAGE)) {
            val spotifyIntent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${DeepLinkBuilder.encodeQuery(query)}")).apply {
                setPackage(SPOTIFY_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val spotifyInfo = tryStartTarget(spotifyIntent, "SPOTIFY_SEARCH", null)
            if (spotifyInfo != null) {
                logAutoplayTarget("com.spotify.music", spotifyInfo)
                return AppResult.Success(LaunchOutcome("Buscando en Spotify", SPOTIFY_PACKAGE))
            }
            val mediaIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage(SPOTIFY_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(SearchManager.QUERY, query)
            }
            val mediaInfo = tryStartTarget(mediaIntent, "SPOTIFY_MEDIA_SEARCH", null)
            if (mediaInfo != null) {
                logAutoplayTarget("com.spotify.music", mediaInfo)
                return AppResult.Success(LaunchOutcome("Buscando en Spotify", SPOTIFY_PACKAGE))
            }
            logger.warn("EXEC", "SPOTIFY_FAILED", "Spotify está instalado pero no aceptó la búsqueda; se prueba la prioridad de vídeo configurada")
        }
        val targets = DeepLinkBuilder.youtubeTargetsForApp(config, requestedApp, ::isPackageInstalled)
        for (target in targets) {
            val started = tryYouTubeTarget(target, query)
            if (started != null) {
                logAutoplayTarget(target.packageName, started)
                var armed: String? = null
                if (target.accessibilityAutoPlay && accessibilityEnabledProvider()) {
                    OptionalAccessibilityAutomator.arm(
                        packageName = target.packageName,
                        query = query,
                        nowMs = clockMs(),
                        timeoutMs = 15_000L,
                        targetActivity = started.activity,
                        intentAction = started.action,
                        mimeType = started.mimeType,
                    )
                    armed = target.packageName
                    logger.info(
                        "ACCESS",
                        "AUTOPLAY_ARMED",
                        "Pulsación del primer resultado armada para ${target.displayName}",
                        labels = mapOf(
                            "package" to target.packageName,
                            "activity" to started.activity,
                            "intentAction" to started.action,
                            "mimeType" to (started.mimeType ?: "none"),
                        ),
                    )
                }
                return AppResult.Success(
                    LaunchOutcome(
                        description = "Buscando en ${target.displayName}",
                        packageName = target.packageName,
                        autoPlayArmedFor = armed,
                    ),
                )
            }
            logger.warn("EXEC", "YT_TARGET_FAILED", "No se pudo abrir ${target.displayName}; se prueba el siguiente")
        }
        val fallback = DeepLinkBuilder.youtubeBrowserFallbackUrl(config, query)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(fallback)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStart(intent, "YT_BROWSER")) {
            return AppResult.Success(LaunchOutcome("Buscando en el navegador", null, fallbackUsed = true))
        }
        return AppResult.Failure(AppError.NotFound("No hay ninguna app de YouTube ni navegador disponible"))
    }

    private data class StartedTarget(val activity: String, val action: String, val mimeType: String?)

    private fun logAutoplayTarget(packageName: String, started: StartedTarget) {
        logger.info(
            "ACCESS",
            "AUTOPLAY_TARGET",
            "Destino de búsqueda seleccionado",
            labels = mapOf(
                "package" to packageName,
                "activity" to started.activity,
                "intentAction" to started.action,
                "mimeType" to (started.mimeType ?: "none"),
            ),
        )
    }

    private fun tryYouTubeTarget(target: YouTubeTarget, query: String): StartedTarget? {
        // PipePipe / forks de NewPipe: ACTION_SEND explícito a RouterActivity (texto plano).
        if (DeepLinkBuilder.isNewPipeFork(target)) {
            val routerAvailable = hasDeclaredActivity(target.packageName, DeepLinkBuilder.NEWPIPE_ROUTER_ACTIVITY)
            val spec = DeepLinkBuilder.newPipeRouterLaunchSpec(target, query, routerAvailable)
            val componentClass = spec?.componentClass
            val extraText = spec?.extraText
            if (spec != null && componentClass != null && extraText != null) {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = spec.mimeType ?: "text/plain"
                    putExtra(Intent.EXTRA_TEXT, extraText)
                    component = ComponentName(spec.packageName, componentClass)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                if (canResolve(sendIntent)) {
                    val info = tryStartTarget(sendIntent, "YT_SEND_ROUTER", spec.mimeType)
                    if (info != null) return info
                }
            }
            // Fallback: abrir la app y dejar que AccessibilityService haga lupa + texto + enviar.
            val launch = packageManager.getLaunchIntentForPackage(target.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launch != null) {
                val info = tryStartTarget(launch, "YT_LAUNCH_FALLBACK", null)
                if (info != null) return info
            }
            return null
        }

        // Clientes que soportan ACTION_SEARCH nativo (YouTube oficial, ReVanced, etc.).
        if (target.useSearchExtra) {
            val searchIntent = Intent(target.searchAction).apply {
                setPackage(target.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(SearchManager.QUERY, query)
                putExtra("query", query)
            }
            if (canResolve(searchIntent)) {
                val info = tryStartTarget(searchIntent, "YT_SEARCH", null)
                if (info != null) return info
            }
        }
        // ACTION_VIEW de resultados solo para clientes que lo soportan (no PipePipe/NewPipe).
        val uri = DeepLinkBuilder.youtubeSearchUrl(target, query)
        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
            setPackage(target.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (canResolve(viewIntent)) {
            val info = tryStartTarget(viewIntent, "YT_VIEW", null)
            if (info != null) return info
        }
        // Abrir la app si acepta el lanzamiento genérico.
        val launch = packageManager.getLaunchIntentForPackage(target.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launch != null) {
            val info = tryStartTarget(launch, "YT_LAUNCH", null)
            if (info != null) return info
        }
        return null
    }

    private fun hasDeclaredActivity(packageName: String, activityClass: String): Boolean = try {
        val component = ComponentName(packageName, activityClass)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getActivityInfo(component, PackageManager.ComponentInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getActivityInfo(component, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun tryStartTarget(intent: Intent, tag: String, mimeType: String?): StartedTarget? {
        val resolved = try {
            packageManager.resolveActivity(intent, 0)?.activityInfo?.name
        } catch (_: RuntimeException) {
            null
        }
        val activity = resolved ?: intent.component?.className ?: intent.`package`?.let { "$it/desconocida" } ?: "desconocida"
        if (!tryStart(intent, tag)) return null
        return StartedTarget(activity, intent.action ?: "", mimeType)
    }

    fun searchBrave(query: String, engine: SearchEngine?): AppResult<LaunchOutcome> {
        val config = prioritiesProvider()
        val url = DeepLinkBuilder.searchUrl(query, engine, config)
        if (url.isBlank()) return AppResult.Failure(AppError.Config("No hay motor de búsqueda configurado"))
        val useBrave = engine == null || engine == SearchEngine.BRAVE
        if (useBrave && isPackageInstalled(config.bravePackageName)) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage(config.bravePackageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStart(intent, "BRAVE")) {
                return AppResult.Success(LaunchOutcome("Buscando en Brave", config.bravePackageName))
            }
        }
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (tryStart(browserIntent, "BROWSER")) {
            AppResult.Success(LaunchOutcome("Buscando en el navegador", null, fallbackUsed = true))
        } else {
            AppResult.Failure(AppError.NotFound("No hay navegador disponible para buscar"))
        }
    }

    fun placeCall(phoneNumber: String): AppResult<LaunchOutcome> {
        if (!PermissionUtils.hasCallPhone(appContext)) {
            return AppResult.Failure(AppError.Permission(Manifest.permission.CALL_PHONE))
        }
        val intent = Intent(Intent.ACTION_CALL, Uri.fromParts("tel", phoneNumber, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            appContext.startActivity(intent)
            AppResult.Success(LaunchOutcome("Llamando", "tel"))
        } catch (e: SecurityException) {
            AppResult.Failure(AppError.Permission(Manifest.permission.CALL_PHONE))
        } catch (e: ActivityNotFoundException) {
            AppResult.Failure(AppError.NotFound("No hay app de teléfono para llamar"))
        }
    }

    fun controlMedia(action: MediaAction): AppResult<LaunchOutcome> = try {
        when (action) {
            MediaAction.PAUSE -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
                AppResult.Success(LaunchOutcome("Música en pausa"))
            }
            MediaAction.PLAY -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                AppResult.Success(LaunchOutcome("Música reanudada"))
            }
            MediaAction.NEXT -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                AppResult.Success(LaunchOutcome("Siguiente canción"))
            }
            MediaAction.REPEAT -> {
                // La tecla "anterior" reinicia la pista actual en la mayoría de reproductores.
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                AppResult.Success(LaunchOutcome("Repitiendo la canción"))
            }
            MediaAction.VOLUME_UP -> {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                AppResult.Success(LaunchOutcome("Volumen más alto"))
            }
            MediaAction.VOLUME_DOWN -> {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                AppResult.Success(LaunchOutcome("Volumen más bajo"))
            }
        }
    } catch (e: SecurityException) {
        AppResult.Failure(AppError.Permission(Manifest.permission.MODIFY_AUDIO_SETTINGS))
    } catch (e: RuntimeException) {
        AppResult.Failure(AppError.Audio("No se pudo controlar la reproducción: ${e.message}", e))
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun canResolve(intent: Intent): Boolean = try {
        intent.resolveActivity(packageManager) != null
    } catch (_: RuntimeException) {
        false
    }

    private fun tryStart(intent: Intent, tag: String): Boolean = try {
        appContext.startActivity(intent)
        logger.debug("EXEC", "INTENT_STARTED", "Intent lanzado", metrics = mapOf("tag" to tag.hashCode().toDouble()))
        true
    } catch (e: ActivityNotFoundException) {
        logger.debug("EXEC", "INTENT_NOT_FOUND", "Sin actividad para $tag")
        false
    } catch (e: SecurityException) {
        logger.warn("EXEC", "INTENT_SECURITY", "SecurityException lanzando $tag: ${e.message}")
        false
    }

    private companion object {
        const val SPOTIFY_PACKAGE = "com.spotify.music"
    }
}
