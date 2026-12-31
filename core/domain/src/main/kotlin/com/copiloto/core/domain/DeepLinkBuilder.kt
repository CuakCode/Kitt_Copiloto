package com.copiloto.core.domain

import com.copiloto.core.config.AppPrioritiesConfig
import com.copiloto.core.config.NavigationTarget
import com.copiloto.core.config.YouTubeTarget
import java.net.URLEncoder

data class DeepLink(
    val uri: String,
    val packageName: String?,
)

/** Especificación pura del Intent usado para abrir una búsqueda de vídeo/música. */
data class MediaSearchIntentSpec(
    val action: String,
    val packageName: String,
    val componentClass: String? = null,
    val mimeType: String? = null,
    val extraText: String? = null,
    val uri: String? = null,
    val useSearchExtra: Boolean = false,
    val flags: Int = 0,
)

/** Plan de lanzamiento en frío de un fork NewPipe/PipePipe (lógica pura testeable). */
data class NewPipeLaunchPlan(
    val warmupWithLaunchIntent: Boolean,
    val useRouterSend: Boolean,
    val warmupFlags: Int,
    val routerFlags: Int,
    val warmupDelayMs: Long,
    val autoplayTimeoutMs: Long,
    val allowAccessibilityDelegate: Boolean,
)

/**
 * Construcción pura de URIs/URLs a partir de `app_priorities.json`. Sin dependencias Android,
 * por lo que se puede probar en JVM.
 */
object DeepLinkBuilder {

    const val ACTION_SEND = "android.intent.action.SEND"
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_SEARCH = "android.intent.action.SEARCH"
    const val NEWPIPE_ROUTER_ACTIVITY = "org.schabi.newpipe.RouterActivity"
    const val PACKAGE_PIPEPIPE = "InfinityLoop1309.NewPipeEnhanced"

    // Flags equivalentes a Intent.FLAG_ACTIVITY_* para mantener core:domain libre de Android.
    const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
    const val FLAG_ACTIVITY_CLEAR_TOP = 0x04000000
    const val FLAG_ACTIVITY_RESET_TASK_IF_NEEDED = 0x00200000

    /** Espera suficiente para cold start real de PipePipe (>= 12 s). */
    const val AUTOPLAY_TIMEOUT_MS = 20_000L
    const val MIN_COLD_START_TIMEOUT_MS = 12_000L
    const val COLD_START_WARMUP_DELAY_MS = 350L
    /** Espera máxima a que la ventana de PipePipe aparezca tras el warmup (mejor que delay ciego). */
    const val COLD_START_WINDOW_WAIT_MS = 1_400L

    fun newPipeWarmupFlags(): Int = FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_RESET_TASK_IF_NEEDED

    fun newPipeRouterFlags(): Int = FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TOP

    /**
     * En arranque en frío se despierta primero la app con su launch intent y se espera un
     * instante antes de enviar ACTION_SEND al RouterActivity. En caliente se va directo.
     * Si no hay RouterActivity o falla, se permite el fallback por launch intent/accesibilidad.
     */
    fun newPipeLaunchPlan(
        coldStartGuess: Boolean,
        routerAvailable: Boolean,
        accessibilityEnabled: Boolean,
    ): NewPipeLaunchPlan = NewPipeLaunchPlan(
        warmupWithLaunchIntent = coldStartGuess && routerAvailable,
        useRouterSend = routerAvailable,
        warmupFlags = newPipeWarmupFlags(),
        routerFlags = newPipeRouterFlags(),
        warmupDelayMs = if (coldStartGuess && routerAvailable) COLD_START_WARMUP_DELAY_MS else 0L,
        autoplayTimeoutMs = AUTOPLAY_TIMEOUT_MS,
        allowAccessibilityDelegate = accessibilityEnabled,
    )

    /** PipePipe y forks de NewPipe que exponen `org.schabi.newpipe.RouterActivity`. */
    fun isNewPipeFork(target: YouTubeTarget): Boolean {
        val pkg = target.packageName
        val display = SpanishPhoneticNormalizer.normalizeText(target.displayName)
        return pkg == PACKAGE_PIPEPIPE ||
            pkg == "org.schabi.newpipe" ||
            pkg.contains("newpipe", ignoreCase = true) ||
            display.contains("pipepipe") ||
            display.contains("newpipe")
    }

    /**
     * Ruta principal para un fork de NewPipe: `ACTION_SEND` + MIME `text/plain` +
     * `EXTRA_TEXT=query` dirigido explícitamente a `RouterActivity`. Devuelve `null` si el
     * fork no expone RouterActivity (el llamador debe lanzar la app y usar el fallback de
     * búsqueda por accesibilidad).
     */
    fun newPipeRouterLaunchSpec(
        target: YouTubeTarget,
        query: String,
        routerActivityAvailable: Boolean,
    ): MediaSearchIntentSpec? {
        if (!isNewPipeFork(target) || !routerActivityAvailable) return null
        return MediaSearchIntentSpec(
            action = ACTION_SEND,
            packageName = target.packageName,
            componentClass = NEWPIPE_ROUTER_ACTIVITY,
            mimeType = "text/plain",
            extraText = query,
            flags = newPipeRouterFlags(),
        )
    }

    /** Ruta estándar para YouTube oficial/ReVanced u otros clientes con ACTION_VIEW. */
    fun standardYouTubeLaunchSpec(target: YouTubeTarget, query: String): MediaSearchIntentSpec =
        MediaSearchIntentSpec(
            action = ACTION_VIEW,
            packageName = target.packageName,
            mimeType = null,
            uri = youtubeSearchUrl(target, query),
            useSearchExtra = target.useSearchExtra,
        )

    fun encodeQuery(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    fun fillTemplate(template: String, query: String): String =
        template.replace("{q}", encodeQuery(query))

    fun navigationTargetId(navApp: NavApp): String? = when (navApp) {
        NavApp.MAPS -> "gmaps"
        NavApp.WAZE -> "waze"
        NavApp.RADARBOT -> "radarbot"
        NavApp.DEFAULT -> null
    }

    fun resolveNavigationTarget(navApp: NavApp, config: AppPrioritiesConfig): NavigationTarget? {
        val id = navigationTargetId(navApp) ?: config.defaultNavigationTargetId
        return config.navigationTargets.firstOrNull { it.id == id }
            ?: if (navApp == NavApp.DEFAULT) config.navigationTargets.firstOrNull { it.id == "defaultGps" } else null
    }

    /**
     * Devuelve los deep links en orden de intento. Para apps con varios paquetes (Radarbot)
     * se prueban todas las plantillas del primer paquete y luego las del siguiente.
     */
    fun navigationLinks(navApp: NavApp, destination: String, config: AppPrioritiesConfig): List<DeepLink> {
        val target = resolveNavigationTarget(navApp, config) ?: return emptyList()
        val packages: List<String?> = if (target.packageNames.isEmpty()) listOf(null) else target.packageNames
        val links = ArrayList<DeepLink>()
        for (pkg in packages) {
            for (template in target.uriTemplates) {
                links.add(DeepLink(fillTemplate(template, destination), pkg))
            }
        }
        return links
    }

    fun searchUrl(query: String, engine: SearchEngine?, config: AppPrioritiesConfig): String {
        val key = when (engine) {
            SearchEngine.BRAVE -> "brave"
            SearchEngine.DUCKDUCKGO -> "duckduckgo"
            SearchEngine.STARTPAGE -> "startpage"
            SearchEngine.SEARXNG -> "searxng"
            null -> config.defaultSearchEngine
        }
        val template = config.searchEngines[key] ?: config.searchEngines[config.defaultSearchEngine] ?: return ""
        return fillTemplate(template, query)
    }

    fun youtubeTargetsInPriorityOrder(config: AppPrioritiesConfig): List<YouTubeTarget> = config.youtubeTargets

    fun youtubeSearchUrl(target: YouTubeTarget, query: String): String =
        fillTemplate(target.searchUriTemplate, query)

    fun youtubeBrowserFallbackUrl(config: AppPrioritiesConfig, query: String): String =
        fillTemplate(config.youtubeBrowserFallbackUrl, query)

    /** Busca un paquete de navegación instalado según el orden configurado. */
    fun installedNavigationPackage(target: NavigationTarget, isInstalled: (String) -> Boolean): String? =
        target.packageNames.firstOrNull { isInstalled(it) }

    fun firstInstalledYouTubeTarget(config: AppPrioritiesConfig, isInstalled: (String) -> Boolean): YouTubeTarget? =
        config.youtubeTargets.firstOrNull { isInstalled(it.packageName) }

    /**
     * Objetivos de vídeo/música instalados en orden de prioridad. Si el usuario pidió una app
     * concreta (`pipepipe`, `newpipe`, `revanced`, `youtube`, `spotify`), se priorizan los
     * objetivos que coincidan por displayName/paquete; si no hay coincidencia instalada se
     * mantiene el resto de la lista para no fallar por mayúsculas/alias.
     */
    fun youtubeTargetsForApp(
        config: AppPrioritiesConfig,
        requestedApp: String?,
        isInstalled: (String) -> Boolean,
    ): List<YouTubeTarget> {
        val installed = config.youtubeTargets.filter { isInstalled(it.packageName) }
        val requested = requestedApp?.let { SpanishPhoneticNormalizer.normalizeText(it) }?.takeIf { it.isNotEmpty() }
            ?: return installed
        val canonical = when (requested) {
            "yt", "you tube", "yu tube", "yutub", "yutube" -> "youtube"
            "pipe pipe" -> "pipepipe"
            "new pipe" -> "newpipe"
            else -> requested
        }
        val matching = installed.filter { targetMatches(canonical, requested, it) }
        return matching.ifEmpty { installed }
    }

    private fun targetMatches(canonical: String, requested: String, target: YouTubeTarget): Boolean {
        val display = SpanishPhoneticNormalizer.normalizeText(target.displayName)
        val pkg = target.packageName.lowercase()
        return when (canonical) {
            "youtube" -> display.contains("youtube") || pkg.contains("youtube")
            "revanced" -> display.contains("revanced") || pkg.contains("revanced") || pkg.contains("rvx")
            "pipepipe" -> display.contains("pipepipe") || pkg.contains("pipepipe")
            "newpipe" -> display.contains("newpipe") || pkg == "org.schabi.newpipe"
            "spotify" -> pkg.contains("spotify")
            else -> display == canonical || display.contains(canonical) || pkg.contains(canonical) || pkg.contains(requested)
        }
    }
}
