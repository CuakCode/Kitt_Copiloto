package com.copiloto.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.copiloto.core.common.AppLogger
import com.copiloto.core.platform.AutoplayBounds
import com.copiloto.core.platform.AutoplayDecision
import com.copiloto.core.platform.AutoplayNode
import com.copiloto.core.platform.AutoplaySelector
import com.copiloto.core.platform.OptionalAccessibilityAutomator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Módulo OPCIONAL y desactivado por defecto. Solo actúa si hay una petición vigente de
 * [OptionalAccessibilityAutomator] (15 s tras una orden de vídeo/música con autoPlay), en el
 * paquete objetivo. Con PipePipe/NewPipe `ACTION_SEND` ya abre resultados y pulsa el primer
 * vídeo; si la app abre en inicio sin resultados, entra al fallback de lupa + texto + enviar.
 */
class CopilotoAccessibilityService : AccessibilityService(), KoinComponent {

    private val logger: AppLogger by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var timeoutJob: Job? = null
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
                resetTracking()
                if (request != null) {
                    timeoutJob = launch {
                        val wait = (request.expiresAtMs - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                        delay(wait)
                        val current = OptionalAccessibilityAutomator.request.value
                        if (current != null && current.expiresAtMs == request.expiresAtMs) {
                            logTimeout(current)
                            OptionalAccessibilityAutomator.disarm()
                        }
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
        scope.cancel()
        super.onDestroy()
    }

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
        val request = OptionalAccessibilityAutomator.request.value ?: return
        val now = SystemClock.uptimeMillis()
        if (now > request.expiresAtMs) {
            logTimeout(request)
            OptionalAccessibilityAutomator.disarm()
            return
        }
        val pkg = event.packageName?.toString() ?: "desconocido"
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
                    ),
                )
            }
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
                labels = mapOf("windowPkg" to pkg, "className" to className),
            )
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && isDialogClass(className)) {
            logger.info(
                "ACCESS",
                "AUTOPLAY_DIALOG",
                "Diálogo de la app objetivo detectado durante el autoplay",
                labels = mapOf("targetPkg" to request.packageName, "windowPkg" to pkg, "className" to className),
            )
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) return
        if (now - lastScanAtMs < 250L) return
        lastScanAtMs = now
        val root = rootInActiveWindow
        if (root == null) {
            logger.info(
                "ACCESS",
                "AUTOPLAY_NODE_SCAN",
                "Sin ventana activa para escanear",
                metrics = mapOf("nodes" to 0.0, "candidates" to 0.0, "elapsedMs" to (now - request.armedAtMs).toDouble()),
                labels = mapOf("targetPkg" to request.packageName, "reason" to "sin_ventana"),
            )
            return
        }
        val metrics = resources.displayMetrics
        val screen = AutoplayBounds(0, 0, metrics.widthPixels, metrics.heightPixels)
        val adapter = AndroidAutoplayNode(root)
        val scan = AutoplaySelector.analyze(adapter, request.packageName, request.query, screen, now - request.armedAtMs)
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
            labels = mapOf("targetPkg" to request.packageName, "reason" to decision.reason),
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
                        ),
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
        request: com.copiloto.core.platform.AutoPlayRequest,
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
                ),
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
                    labels = mapOf("targetPkg" to request.packageName, "reason" to "edit_text"),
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
                labels = mapOf("targetPkg" to request.packageName, "reason" to decision.reason),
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
            ),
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
