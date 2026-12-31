package com.copiloto.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.copiloto.core.common.AppLogger
import com.copiloto.core.platform.AccessibilityLaunchBridge
import com.copiloto.core.platform.AndroidScreenStateProvider
import com.copiloto.core.platform.AutoPlayRequest
import com.copiloto.core.platform.AutoplayBounds
import com.copiloto.core.platform.AutoplayDecision
import com.copiloto.core.platform.AutoplayNode
import com.copiloto.core.platform.AutoplaySelector
import com.copiloto.core.platform.OptionalAccessibilityAutomator
import com.copiloto.core.platform.ScreenStateProvider
import com.copiloto.core.platform.toLogLabels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Módulo OPCIONAL y desactivado por defecto. Solo actúa si hay una petición vigente de
 * [OptionalAccessibilityAutomator] (20 s tras una orden de vídeo/música con autoPlay), en el
 * paquete objetivo. Con PipePipe/NewPipe `ACTION_SEND` ya abre resultados y pulsa el primer
 * vídeo; si la app abre en inicio sin resultados, entra al fallback de lupa + texto + enviar.
 */
class CopilotoAccessibilityService : AccessibilityService(), KoinComponent {

    private val logger: AppLogger by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var timeoutJob: Job? = null
    private var scanLoopJob: Job? = null
    private val screenStateProvider: ScreenStateProvider by lazy { AndroidScreenStateProvider(this) }
    private var eventsSeen = 0
    private var lastWindowPkg: String = ""
    private var lastScanAtMs = 0L
    private var lastFallbackActionAtMs = 0L
    private var fallbackLogged = false
    private var searchTextSubmitted = false
    private val bounds = Rect()

    override fun onServiceConnected() {
        super.onServiceConnected()
        logger.info("ACCESS", "CONNECTED", "Servicio de accesibilidad opcional conectado")
        scope.launch {
            OptionalAccessibilityAutomator.request.collect { request ->
                timeoutJob?.cancel()
                timeoutJob = null
                scanLoopJob?.cancel()
                scanLoopJob = null
                resetTracking()
                if (request != null) {
                    timeoutJob = launch {
                        var lastTick = SystemClock.uptimeMillis()
                        while (isActive) {
                            delay(250L)
                            val current = OptionalAccessibilityAutomator.request.value ?: break
                            if (current.armedAtMs != request.armedAtMs || current.packageName != request.packageName) break
                            val now = SystemClock.uptimeMillis()
                            val elapsed = (now - lastTick).coerceAtLeast(0L)
                            lastTick = now
                            val screen = screenStateProvider.current()
                            if (!screen.isInteractive || screen.isDeviceLocked) {
                                // Pantalla apagada/bloqueo seguro: no consumir el timeout.
                                OptionalAccessibilityAutomator.extendTimeout(elapsed)
                            } else if (now >= current.expiresAtMs) {
                                logTimeout(current)
                                OptionalAccessibilityAutomator.disarm()
                                break
                            }
                        }
                    }
                    // Re-escaneo activo mientras AUTOPLAY_ARMED sigue vigente: algunos forks
                    // no reemiten contentChanged tras reanudar desde pantalla apagada.
                    scanLoopJob = launch {
                        while (isActive) {
                            delay(450L)
                            val current = OptionalAccessibilityAutomator.request.value ?: break
                            val screen = screenStateProvider.current()
                            if (!screen.isInteractive || screen.isDeviceLocked || screen.isKeyguardLocked) continue
                            if (SystemClock.uptimeMillis() >= current.expiresAtMs) continue
                            scanCurrentWindow(current, SystemClock.uptimeMillis())
                        }
                    }
                }
            }
        }
        // Fallback de BAL: el servicio de accesibilidad (si está activo) lanza el Intent delegado.
        scope.launch {
            AccessibilityLaunchBridge.request.collect { request ->
                if (request != null) {
                    val intent = Intent(request.action ?: Intent.ACTION_MAIN).apply {
                        addFlags(request.flags)
                        val pkg = request.packageName
                        val component = request.componentClass
                        if (pkg != null && component != null) {
                            setComponent(ComponentName(pkg, component))
                        } else if (pkg != null) {
                            setPackage(pkg)
                        }
                        request.mimeType?.let { type = it }
                        request.extraText?.let { putExtra(Intent.EXTRA_TEXT, it) }
                        request.uri?.let { data = Uri.parse(it) }
                    }
                    try {
                        startActivity(intent)
                        logger.info(
                            "ACCESS",
                            "LAUNCH_DELEGATED",
                            "Actividad lanzada desde el servicio de accesibilidad",
                            metrics = mapOf("flags" to request.flags.toDouble()),
                            labels = mapOf(
                                "targetPkg" to (request.packageName ?: "desconocido"),
                                "launchMethod" to "accessibility",
                                "tag" to request.tag,
                            ) + screenStateProvider.current().toLogLabels(),
                        )
                    } catch (t: Throwable) {
                        logger.warn(
                            "ACCESS",
                            "LAUNCH_FAILED",
                            "No se pudo lanzar la actividad delegada",
                            labels = mapOf(
                                "targetPkg" to (request.packageName ?: "desconocido"),
                                "launchError" to t.javaClass.simpleName,
                                "tag" to request.tag,
                            ) + screenStateProvider.current().toLogLabels(),
                        )
                    } finally {
                        AccessibilityLaunchBridge.consume(request.id)
                    }
                }
            }
        }
    }

    override fun onInterrupt() {
        logger.debug("ACCESS", "INTERRUPTED", "Servicio de accesibilidad interrumpido por el sistema")
    }

    override fun onDestroy() {
        timeoutJob?.cancel()
        scanLoopJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun screenLabels(): Map<String, String> = screenStateProvider.current().toLogLabels()

    private fun resetTracking() {
        eventsSeen = 0
        lastWindowPkg = ""
        lastScanAtMs = 0L
        lastFallbackActionAtMs = 0L
        fallbackLogged = false
        searchTextSubmitted = false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val now = SystemClock.uptimeMillis()
        val observedPkg = event.packageName?.toString()
        if (!observedPkg.isNullOrBlank() &&
            observedPkg != "android" &&
            observedPkg != "com.android.intentresolver" &&
            observedPkg != "com.android.systemui"
        ) {
            OptionalAccessibilityAutomator.noteForegroundPackage(observedPkg, now)
        }
        val request = OptionalAccessibilityAutomator.request.value ?: return
        if (observedPkg == "com.android.systemui") return
        val screen = screenStateProvider.current()
        if (!screen.isInteractive || screen.isDeviceLocked) return
        val pkg = observedPkg ?: "desconocido"
        val className = event.className?.toString().orEmpty()
        if (pkg != request.packageName) {
            if (isDialogEvent(pkg, className, event)) {
                logger.info(
                    "ACCESS",
                    "AUTOPLAY_DIALOG",
                    "Diálogo intermedio detectado durante el autoplay",
                    labels = mapOf(
                        "targetPkg" to request.packageName,
                        "windowPkg" to pkg,
                        "className" to className,
                    ) + screenStateProvider.current().toLogLabels(),
                )
            }
            return
        }
        if (now > request.expiresAtMs) {
            logTimeout(request)
            OptionalAccessibilityAutomator.disarm()
            return
        }
        eventsSeen++
        lastWindowPkg = pkg
        if (eventsSeen <= 6 || (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && eventsSeen <= 20)) {
            logger.info(
                "ACCESS",
                "AUTOPLAY_EVENT",
                "Evento recibido mientras el autoplay está armado",
                metrics = mapOf("eventsSeen" to eventsSeen.toDouble(), "eventType" to event.eventType.toDouble()),
                labels = mapOf("windowPkg" to pkg, "className" to className) + screenLabels(),
            )
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && isDialogClass(className)) {
            logger.info(
                "ACCESS",
                "AUTOPLAY_DIALOG",
                "Diálogo de la app objetivo detectado durante el autoplay",
                labels = mapOf("targetPkg" to request.packageName, "windowPkg" to pkg, "className" to className) + screenLabels(),
            )
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) return
        scanCurrentWindow(request, now)
    }

    private fun scanCurrentWindow(request: AutoPlayRequest, now: Long) {
        if (now - lastScanAtMs < 250L) return
        lastScanAtMs = now
        val root = rootInActiveWindow
        if (root == null) {
            logger.info(
                "ACCESS",
                "AUTOPLAY_NODE_SCAN",
                "Sin ventana activa para escanear",
                metrics = mapOf("nodes" to 0.0, "candidates" to 0.0, "elapsedMs" to (now - request.armedAtMs).toDouble()),
                labels = mapOf("targetPkg" to request.packageName, "reason" to "sin_ventana") + screenLabels(),
            )
            return
        }
        val rootPkg = root.packageName?.toString()
        if (!rootPkg.isNullOrBlank() && rootPkg != request.packageName) return
        val metrics = resources.displayMetrics
        val screen = AutoplayBounds(0, 0, metrics.widthPixels, metrics.heightPixels)
        val adapter = AndroidAutoplayNode(root)
        val scan = AutoplaySelector.analyze(
            root = adapter,
            targetPackage = request.packageName,
            query = request.query,
            screen = screen,
            elapsedSinceArmMs = now - request.armedAtMs,
            coldStart = request.coldStartGuess,
        )
        val decision = scan.decision
        logger.info(
            "ACCESS",
            "AUTOPLAY_NODE_SCAN",
            "Escaneo de nodos de autoplay",
            metrics = mapOf(
                "nodes" to scan.nodesScanned.toDouble(),
                "candidates" to scan.candidates.toDouble(),
                "elapsedMs" to (now - request.armedAtMs).toDouble(),
            ),
            labels = mapOf("targetPkg" to request.packageName, "reason" to decision.reason) + screenLabels(),
        )
        when (decision) {
            is AutoplayDecision.Click -> {
                val raw = (decision.node as? AndroidAutoplayNode)?.raw ?: return
                if (raw.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    logger.info(
                        "ACCESS",
                        "AUTOPLAY_CLICKED",
                        "Primer resultado de vídeo pulsado una vez",
                        metrics = mapOf("elapsedMs" to (now - request.armedAtMs).toDouble()),
                        labels = mapOf(
                            "targetPkg" to request.packageName,
                            "nodeClass" to raw.className?.toString().orEmpty(),
                            "reason" to decision.reason,
                        ) + screenLabels(),
                    )
                    OptionalAccessibilityAutomator.disarm()
                    logger.info("ACCESS", "AUTOPLAY_DISARMED", "Autoplay desarmado tras la pulsación")
                }
            }
            is AutoplayDecision.SearchFallback -> handleSearchFallback(request, decision, root, now)
            is AutoplayDecision.Wait -> Unit
        }
    }

    private fun handleSearchFallback(
        request: AutoPlayRequest,
        decision: AutoplayDecision.SearchFallback,
        root: AccessibilityNodeInfo,
        now: Long,
    ) {
        if (now - request.armedAtMs < 600L) return
        if (!fallbackLogged) {
            fallbackLogged = true
            logger.info(
                "ACCESS",
                "AUTOPLAY_SEARCH_FALLBACK",
                "La app no mostró resultados; se inicia búsqueda por accesibilidad",
                labels = mapOf(
                    "targetPkg" to request.packageName,
                    "reason" to decision.reason,
                    "nodeClass" to (decision.node?.className?.toString() ?: "ninguno"),
                ) + screenLabels(),
            )
        }
        if (now - lastFallbackActionAtMs < 1000L) return
        lastFallbackActionAtMs = now
        val node = (decision.node as? AndroidAutoplayNode)?.raw ?: return
        val cls = node.className?.toString().orEmpty()
        if (node.isEditable || isSearchFieldClass(cls)) {
            if (!searchTextSubmitted && node.text.isNullOrBlank()) {
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, request.query)
                }
                val set = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                searchTextSubmitted = true
                val submit = findSearchSubmit(root)
                val clicked = submit?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
                logger.info(
                    "ACCESS",
                    "AUTOPLAY_SEARCH_FALLBACK",
                    "Texto de búsqueda introducido por accesibilidad",
                    metrics = mapOf(
                        "textSet" to if (set) 1.0 else 0.0,
                        "submitClicked" to if (clicked) 1.0 else 0.0,
                    ),
                    labels = mapOf("targetPkg" to request.packageName, "reason" to "edit_text") + screenLabels(),
                )
            } else {
                findSearchSubmit(root)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        } else {
            val clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            logger.info(
                "ACCESS",
                "AUTOPLAY_SEARCH_FALLBACK",
                "Pulsación del acceso de búsqueda para abrir el campo de texto",
                metrics = mapOf("clicked" to if (clicked) 1.0 else 0.0),
                labels = mapOf("targetPkg" to request.packageName, "reason" to decision.reason) + screenLabels(),
            )
        }
    }

    private fun findSearchSubmit(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        fun walk(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (depth > 18) return null
            val cls = node.className?.toString().orEmpty()
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val desc = node.contentDescription?.toString().orEmpty().lowercase()
            val text = node.text?.toString().orEmpty().lowercase()
            val editable = node.isEditable || cls.contains("EditText") || cls.contains("SearchView")
            if (!editable && node.isClickable && node.isEnabled) {
                val hint = (id + " " + desc + " " + text)
                if (listOf("search", "buscar", "lupa", "magnif", "enviar", "submit", "search_button").any { hint.contains(it) }) {
                    return node
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child, depth + 1)?.let { return it }
            }
            return null
        }
        return walk(root, 0)
    }

    private fun isSearchFieldClass(cls: String): Boolean =
        listOf("EditText", "AutoCompleteTextView", "SearchView", "MultiAutoCompleteTextView").any { cls.contains(it) }

    private fun isDialogClass(cls: String): Boolean =
        listOf("Dialog", "Popup", "Alert").any { cls.contains(it, ignoreCase = true) }

    private fun isDialogEvent(pkg: String, cls: String, event: AccessibilityEvent): Boolean {
        if (isDialogClass(cls)) return true
        if (pkg == "android" || pkg == "com.android.intentresolver") {
            return event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                listOf("Resolver", "Chooser", "Dialog").any { cls.contains(it, ignoreCase = true) }
        }
        return false
    }

    private fun logTimeout(request: com.copiloto.core.platform.AutoPlayRequest) {
        val elapsed = (SystemClock.uptimeMillis() - request.armedAtMs).coerceAtLeast(0L)
        logger.warn(
            "ACCESS",
            "AUTOPLAY_TIMEOUT",
            "Autoplay agotó el tiempo sin completar la pulsación",
            metrics = mapOf("armedMs" to elapsed.toDouble(), "eventsSeen" to eventsSeen.toDouble()),
            labels = mapOf(
                "targetPkg" to request.packageName,
                "lastWindowPkg" to lastWindowPkg.ifBlank { "ninguno" },
                "coldStartGuess" to request.coldStartGuess.toString(),
            ) + screenLabels(),
        )
    }

    private class AndroidAutoplayNode(val raw: AccessibilityNodeInfo) : AutoplayNode {
        override val className: String? get() = raw.className?.toString()
        override val text: String? get() = raw.text?.toString()
        override val contentDescription: String? get() = raw.contentDescription?.toString()
        override val hintText: String? get() = try { raw.hintText?.toString() } catch (_: RuntimeException) { null }
        override val viewIdResourceName: String? get() = raw.viewIdResourceName
        override val packageName: String? get() = raw.packageName?.toString()
        override val isClickable: Boolean get() = raw.isClickable
        override val isEditable: Boolean get() = raw.isEditable
        override val isEnabled: Boolean get() = raw.isEnabled
        override val isVisibleToUser: Boolean get() = raw.isVisibleToUser
        override val bounds: AutoplayBounds
            get() {
                raw.getBoundsInScreen(rect)
                return AutoplayBounds(rect.left, rect.top, rect.right, rect.bottom)
            }
        override val childCount: Int get() = raw.childCount
        override fun child(index: Int): AutoplayNode? = raw.getChild(index)?.let(::AndroidAutoplayNode)

        private val rect = Rect()
    }
}
