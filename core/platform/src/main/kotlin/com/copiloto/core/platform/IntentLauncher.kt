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
import android.provider.Settings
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
    private val screenStateProvider: ScreenStateProvider? = null,
    private val sleeper: (Long) -> Unit = { ms ->
        if (ms > 0) {
            try {
                Thread.sleep(ms)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    },
) {
    private val appContext = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val screenState: ScreenStateProvider = screenStateProvider ?: AndroidScreenStateProvider(appContext)

    private fun screenLabels(): Map<String, String> = screenState.current().toLogLabels()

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
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link.uri)).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
            if (pkg != null) intent.setPackage(pkg)
            val scheme = link.uri.substringBefore(':', "unknown")
            val started = tryStart(intent, "NAV")
            logger.info(
                "EXEC",
                "NAV_LAUNCH",
                if (started.ok) "Navegación lanzada" else "Fallo lanzando navegación",
                metrics = mapOf("flags" to intent.flags.toDouble()),
                labels = mapOf(
                    "targetPkg" to (pkg ?: "default"),
                    "uriScheme" to scheme,
                    "launchMethod" to "service",
                    "error" to (started.errorClass ?: "none"),
                ) + screenLabels(),
            )
            if (started.ok) {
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
                logAutoplayTarget("com.spotify.music", spotifyInfo, coldStartGuess = false)
                return AppResult.Success(LaunchOutcome("Buscando en Spotify", SPOTIFY_PACKAGE))
            }
            val mediaIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage(SPOTIFY_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(SearchManager.QUERY, query)
            }
            val mediaInfo = tryStartTarget(mediaIntent, "SPOTIFY_MEDIA_SEARCH", null)
            if (mediaInfo != null) {
                logAutoplayTarget("com.spotify.music", mediaInfo, coldStartGuess = false)
                return AppResult.Success(LaunchOutcome("Buscando en Spotify", SPOTIFY_PACKAGE))
            }
            logger.warn("EXEC", "SPOTIFY_FAILED", "Spotify está instalado pero no aceptó la búsqueda; se prueba la prioridad de vídeo configurada")
        }
        val targets = DeepLinkBuilder.youtubeTargetsForApp(config, requestedApp, ::isPackageInstalled)
        for (target in targets) {
            val coldStartGuess = !OptionalAccessibilityAutomator.isPackageWarm(target.packageName, clockMs())
            val autoPlayEnabled = target.accessibilityAutoPlay && accessibilityEnabledProvider()
            var armedForTarget: String? = null
            val armBeforeStart: (StartedTarget) -> Unit = { started ->
                if (autoPlayEnabled) {
                    OptionalAccessibilityAutomator.arm(
                        packageName = target.packageName,
                        query = query,
                        nowMs = clockMs(),
                        timeoutMs = DeepLinkBuilder.AUTOPLAY_TIMEOUT_MS,
                        targetActivity = started.activity,
                        intentAction = started.action,
                        mimeType = started.mimeType,
                        coldStartGuess = coldStartGuess,
                    )
                    if (armedForTarget == null) {
                        armedForTarget = target.packageName
                        logger.info(
                            "ACCESS",
                            "AUTOPLAY_ARMED",
                            "Pulsación del primer resultado armada para ${target.displayName}",
                            metrics = mapOf("timeoutMs" to DeepLinkBuilder.AUTOPLAY_TIMEOUT_MS.toDouble()),
                            labels = mapOf(
                                "package" to target.packageName,
                                "targetPkg" to target.packageName,
                                "activity" to started.activity,
                                "intentAction" to started.action,
                                "mimeType" to (started.mimeType ?: "none"),
                                "coldStartGuess" to coldStartGuess.toString(),
                                "launchMethod" to started.launchMethod,
                            ) + screenLabels(),
                        )
                    }
                }
            }
            val started = tryYouTubeTarget(target, query, coldStartGuess, armBeforeStart)
            if (started != null) {
                logAutoplayTarget(target.packageName, started, coldStartGuess)
                return AppResult.Success(
                    LaunchOutcome(
                        description = "Buscando en ${target.displayName}",
                        packageName = target.packageName,
                        autoPlayArmedFor = armedForTarget,
                    ),
                )
            }
            if (armedForTarget != null) OptionalAccessibilityAutomator.disarm()
            logger.warn(
                "EXEC",
                "YT_TARGET_FAILED",
                "No se pudo abrir ${target.displayName}; se prueba el siguiente",
                labels = mapOf(
                    "targetPkg" to target.packageName,
                    "coldStartGuess" to coldStartGuess.toString(),
                    "overlayGranted" to canDrawOverlays().toString(),
                ) + screenLabels(),
            )
        }
        val fallback = DeepLinkBuilder.youtubeBrowserFallbackUrl(config, query)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(fallback)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStart(intent, "YT_BROWSER").ok) {
            return AppResult.Success(LaunchOutcome("Buscando en el navegador", null, fallbackUsed = true))
        }
        return AppResult.Failure(AppError.NotFound("No hay ninguna app de YouTube ni navegador disponible"))
    }

    private data class StartedTarget(
        val activity: String,
        val action: String,
        val mimeType: String?,
        val flags: Int = 0,
        val launchMethod: String = "service",
        val coldStartGuess: Boolean = false,
        val getActivityInfoOk: Boolean = true,
    )

    private data class StartResult(val ok: Boolean, val errorClass: String? = null)

    private fun logAutoplayTarget(packageName: String, started: StartedTarget, coldStartGuess: Boolean) {
        logger.info(
            "ACCESS",
            "AUTOPLAY_TARGET",
            "Destino de búsqueda seleccionado",
            metrics = mapOf(
                "flags" to started.flags.toDouble(),
                "coldStartGuess" to if (coldStartGuess) 1.0 else 0.0,
            ),
            labels = mapOf(
                "package" to packageName,
                "targetPkg" to packageName,
                "activity" to started.activity,
                "intentAction" to started.action,
                "mimeType" to (started.mimeType ?: "none"),
                "launchMethod" to started.launchMethod,
                "getActivityInfoOk" to started.getActivityInfoOk.toString(),
            ) + screenLabels(),
        )
    }

    private fun tryYouTubeTarget(
        target: YouTubeTarget,
        query: String,
        coldStartGuess: Boolean,
        onBeforeStart: (StartedTarget) -> Unit,
    ): StartedTarget? {
        // PipePipe / forks de NewPipe: ACTION_SEND explícito a RouterActivity (texto plano).
        if (DeepLinkBuilder.isNewPipeFork(target)) {
            val routerAvailable = hasDeclaredActivity(target.packageName, DeepLinkBuilder.NEWPIPE_ROUTER_ACTIVITY)
            val plan = DeepLinkBuilder.newPipeLaunchPlan(
                coldStartGuess = coldStartGuess,
                routerAvailable = routerAvailable,
                accessibilityEnabled = accessibilityEnabledProvider(),
            )
            logger.info(
                "EXEC",
                "YT_LAUNCH_PLAN",
                "Plan de arranque para ${target.displayName}",
                metrics = mapOf(
                    "coldStartGuess" to if (coldStartGuess) 1.0 else 0.0,
                    "routerAvailable" to if (routerAvailable) 1.0 else 0.0,
                    "delayMs" to plan.warmupDelayMs.toDouble(),
                    "timeoutMs" to plan.autoplayTimeoutMs.toDouble(),
                ),
                labels = mapOf(
                    "targetPkg" to target.packageName,
                    "overlayGranted" to canDrawOverlays().toString(),
                ) + screenLabels(),
            )
            if (plan.warmupWithLaunchIntent) {
                val warmup = packageManager.getLaunchIntentForPackage(target.packageName)?.apply {
                    addFlags(plan.warmupFlags)
                }
                if (warmup != null) {
                    val warmInfo = tryStartTarget(
                        intent = warmup,
                        tag = "YT_COLD_START_WARMUP",
                        mimeType = null,
                        launchMethod = "service",
                        coldStartGuess = true,
                        getActivityInfoOk = routerAvailable,
                        targetPkg = target.packageName,
                        onBeforeStart = null,
                        allowAccessibilityDelegate = false,
                    )
                    if (warmInfo != null) {
                        var waitedMs = 0L
                        if (accessibilityEnabledProvider()) {
                            val maxWait = DeepLinkBuilder.COLD_START_WINDOW_WAIT_MS
                            while (waitedMs < maxWait &&
                                !OptionalAccessibilityAutomator.isPackageWarm(target.packageName, clockMs())
                            ) {
                                val step = minOf(50L, maxWait - waitedMs)
                                sleeper(step)
                                waitedMs += step
                            }
                        } else {
                            sleeper(plan.warmupDelayMs)
                            waitedMs = plan.warmupDelayMs
                        }
                        logger.info(
                            "EXEC",
                            "YT_COLD_START_WAIT",
                            "Espera tras abrir la app en frío",
                            metrics = mapOf(
                                "delayMs" to plan.warmupDelayMs.toDouble(),
                                "waitMs" to waitedMs.toDouble(),
                                "windowReady" to if (OptionalAccessibilityAutomator.isPackageWarm(target.packageName, clockMs())) 1.0 else 0.0,
                            ),
                            labels = mapOf("targetPkg" to target.packageName) + screenLabels(),
                        )
                    }
                }
            }
            val spec = DeepLinkBuilder.newPipeRouterLaunchSpec(target, query, plan.useRouterSend)
            val componentClass = spec?.componentClass
            val extraText = spec?.extraText
            if (spec != null && componentClass != null && extraText != null) {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = spec.mimeType ?: "text/plain"
                    putExtra(Intent.EXTRA_TEXT, extraText)
                    component = ComponentName(spec.packageName, componentClass)
                    addFlags(plan.routerFlags)
                }
                val info = tryStartTarget(
                    intent = sendIntent,
                    tag = "YT_SEND_ROUTER",
                    mimeType = spec.mimeType,
                    launchMethod = "service",
                    coldStartGuess = coldStartGuess,
                    getActivityInfoOk = routerAvailable,
                    targetPkg = target.packageName,
                    onBeforeStart = onBeforeStart,
                    allowAccessibilityDelegate = plan.allowAccessibilityDelegate,
                )
                if (info != null) return info
                logger.warn(
                    "EXEC",
                    "YT_ROUTER_FAILED",
                    "RouterActivity no pudo abrirse; se intenta fallback",
                    labels = mapOf("targetPkg" to target.packageName, "launchMethod" to "fallback"),
                )
            }
            // Fallback controlado: abrir la app y dejar que AccessibilityService haga búsqueda.
            val launch = packageManager.getLaunchIntentForPackage(target.packageName)?.apply {
                addFlags(plan.warmupFlags)
            }
            if (launch != null) {
                val info = tryStartTarget(
                    intent = launch,
                    tag = "YT_LAUNCH_FALLBACK",
                    mimeType = null,
                    launchMethod = "fallback",
                    coldStartGuess = coldStartGuess,
                    getActivityInfoOk = routerAvailable,
                    targetPkg = target.packageName,
                    onBeforeStart = onBeforeStart,
                    allowAccessibilityDelegate = plan.allowAccessibilityDelegate,
                )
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
                val info = tryStartTarget(
                    intent = searchIntent,
                    tag = "YT_SEARCH",
                    mimeType = null,
                    launchMethod = "service",
                    coldStartGuess = coldStartGuess,
                    getActivityInfoOk = true,
                    targetPkg = target.packageName,
                    onBeforeStart = onBeforeStart,
                    allowAccessibilityDelegate = accessibilityEnabledProvider(),
                )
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
            val info = tryStartTarget(
                intent = viewIntent,
                tag = "YT_VIEW",
                mimeType = null,
                launchMethod = "service",
                coldStartGuess = coldStartGuess,
                getActivityInfoOk = true,
                targetPkg = target.packageName,
                onBeforeStart = onBeforeStart,
                allowAccessibilityDelegate = accessibilityEnabledProvider(),
            )
            if (info != null) return info
        }
        // Abrir la app si acepta el lanzamiento genérico.
        val launch = packageManager.getLaunchIntentForPackage(target.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launch != null) {
            val info = tryStartTarget(
                intent = launch,
                tag = "YT_LAUNCH",
                mimeType = null,
                launchMethod = "fallback",
                coldStartGuess = coldStartGuess,
                getActivityInfoOk = true,
                targetPkg = target.packageName,
                onBeforeStart = onBeforeStart,
                allowAccessibilityDelegate = accessibilityEnabledProvider(),
            )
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

    private fun tryStartTarget(
        intent: Intent,
        tag: String,
        mimeType: String?,
        launchMethod: String = "service",
        coldStartGuess: Boolean = false,
        getActivityInfoOk: Boolean = true,
        targetPkg: String? = null,
        onBeforeStart: ((StartedTarget) -> Unit)? = null,
        allowAccessibilityDelegate: Boolean = false,
    ): StartedTarget? {
        val resolved = try {
            packageManager.resolveActivity(intent, 0)?.activityInfo?.name
        } catch (_: RuntimeException) {
            null
        }
        val activity = resolved ?: intent.component?.className ?: intent.`package`?.let { "$it/desconocida" } ?: "desconocida"
        val targetPackage = targetPkg ?: intent.component?.packageName ?: intent.`package`
        val started = StartedTarget(
            activity = activity,
            action = intent.action ?: "",
            mimeType = mimeType,
            flags = intent.flags,
            launchMethod = launchMethod,
            coldStartGuess = coldStartGuess,
            getActivityInfoOk = getActivityInfoOk,
        )
        onBeforeStart?.invoke(started)
        val result = tryStart(intent, tag)
        if (result.ok) {
            logIntentLaunch(started, targetPackage, tag, null)
            return started
        }
        if (allowAccessibilityDelegate && accessibilityEnabledProvider()) {
            AccessibilityLaunchBridge.delegate(
                packageName = targetPackage,
                action = intent.action,
                componentClass = intent.component?.className,
                mimeType = intent.type,
                extraText = intent.getStringExtra(Intent.EXTRA_TEXT),
                uri = intent.data?.toString(),
                flags = intent.flags,
                tag = tag,
            )
            val delegated = started.copy(launchMethod = "accessibility")
            logIntentLaunch(delegated, targetPackage, tag, result.errorClass)
            return delegated
        }
        logIntentLaunch(started, targetPackage, tag, result.errorClass)
        return null
    }

    private fun logIntentLaunch(
        started: StartedTarget,
        targetPackage: String?,
        tag: String,
        launchError: String?,
    ) {
        logger.info(
            "EXEC",
            "INTENT_LAUNCH",
            if (started.launchMethod == "service") "Actividad lanzada" else "Actividad lanzada por ${started.launchMethod}",
            metrics = mapOf(
                "flags" to started.flags.toDouble(),
                "coldStartGuess" to if (started.coldStartGuess) 1.0 else 0.0,
            ),
            labels = mapOf(
                "targetPkg" to (targetPackage ?: "desconocido"),
                "activity" to started.activity,
                "intentAction" to started.action,
                "mimeType" to (started.mimeType ?: "none"),
                "launchMethod" to started.launchMethod,
                "launchError" to (launchError ?: "none"),
                "getActivityInfoOk" to started.getActivityInfoOk.toString(),
                "tag" to tag,
            ) + screenLabels(),
        )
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
            if (tryStart(intent, "BRAVE").ok) {
                return AppResult.Success(LaunchOutcome("Buscando en Brave", config.bravePackageName))
            }
        }
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (tryStart(browserIntent, "BROWSER").ok) {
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

    private fun tryStart(intent: Intent, tag: String): StartResult = try {
        appContext.startActivity(intent)
        logger.debug("EXEC", "INTENT_STARTED", "Intent lanzado", metrics = mapOf("tag" to tag.hashCode().toDouble()))
        StartResult(true)
    } catch (e: ActivityNotFoundException) {
        logger.debug("EXEC", "INTENT_NOT_FOUND", "Sin actividad para $tag")
        StartResult(false, "ActivityNotFoundException")
    } catch (e: SecurityException) {
        logger.warn("EXEC", "INTENT_SECURITY", "SecurityException lanzando $tag: ${e.message}")
        StartResult(false, "SecurityException")
    } catch (e: RuntimeException) {
        logger.warn("EXEC", "INTENT_FAILED", "Fallo lanzando $tag", labels = mapOf("error" to e.javaClass.simpleName))
        StartResult(false, e.javaClass.simpleName)
    }

    private fun canDrawOverlays(): Boolean = try {
        Settings.canDrawOverlays(appContext)
    } catch (_: RuntimeException) {
        false
    }

    private companion object {
        const val SPOTIFY_PACKAGE = "com.spotify.music"
    }
}
