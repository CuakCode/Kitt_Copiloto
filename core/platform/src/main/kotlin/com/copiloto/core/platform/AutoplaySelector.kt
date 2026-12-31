package com.copiloto.core.platform

import com.copiloto.core.domain.SpanishPhoneticNormalizer

data class AutoplayBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

/** Vista mínima de un nodo de accesibilidad para mantener el selector puro y testeable. */
interface AutoplayNode {
    val className: String?
    val text: String?
    val contentDescription: String?
    val hintText: String?
    val viewIdResourceName: String?
    val packageName: String?
    val isClickable: Boolean
    val isEditable: Boolean
    val isEnabled: Boolean
    val isVisibleToUser: Boolean
    val bounds: AutoplayBounds
    val childCount: Int
    fun child(index: Int): AutoplayNode?
}

sealed interface AutoplayDecision {
    val reason: String

    data class Click(val node: AutoplayNode, override val reason: String) : AutoplayDecision
    data class SearchFallback(val node: AutoplayNode?, override val reason: String) : AutoplayDecision
    data class Wait(override val reason: String) : AutoplayDecision
}

data class AutoplayScan(
    val nodesScanned: Int,
    val candidates: Int,
    val decision: AutoplayDecision,
)

/**
 * Selector determinista del primer resultado de vídeo. Ignora barra superior, campos de
 * búsqueda, pestañas, chips, cabeceras y anuncios; prioriza filas cuyo texto contiene
 * tokens de la query cuando están presentes y, si no, elige la primera fila clickeable.
 * Solo propone el flujo de búsqueda si no hay resultados y se detecta un campo de texto
 * vacío o un acceso a búsqueda en pantalla de inicio.
 */
object AutoplaySelector {

    private val LIST_CLASSES = listOf("RecyclerView", "ListView", "AbsListView", "GridView")
    private val SEARCH_FIELD_CLASSES = listOf("EditText", "AutoCompleteTextView", "SearchView", "MultiAutoCompleteTextView")
    private val IGNORED_ID_TOKENS = listOf(
        "toolbar", "action_bar", "search", "buscar", "tab", "chip", "filter", "filtro",
        "header", "cabecera", "banner", "advert", "sponsored", "promoted", "publicidad",
        "patrocinado", "suggestion", "sugerencia",
    )
    private val SEARCH_HINT_TOKENS = listOf("buscar", "search", "lupa", "magnif", "query", "consulta")
    private val AD_TEXT_TOKENS = listOf("publicidad", "patrocinado", "sponsored", "advertisement", "anuncio")
    const val COLD_START_FALLBACK_GRACE_MS = 2_500L

    fun analyze(
        root: AutoplayNode?,
        targetPackage: String,
        query: String,
        screen: AutoplayBounds,
        elapsedSinceArmMs: Long = Long.MAX_VALUE,
        coldStart: Boolean = false,
    ): AutoplayScan {
        if (root == null) {
            return AutoplayScan(0, 0, AutoplayDecision.Wait("sin_ventana"))
        }
        var nodes = 0
        val inListCandidates = ArrayList<Candidate>()
        val looseCandidates = ArrayList<Candidate>()
        var searchField: AutoplayNode? = null
        var searchFieldEmpty: AutoplayNode? = null
        var searchTrigger: AutoplayNode? = null
        var hasList = false
        var order = 0

        fun classOf(node: AutoplayNode): String = node.className.orEmpty()
        fun matchesToken(haystack: String, token: String): Boolean = haystack.contains(token)

        fun walk(node: AutoplayNode, inList: Boolean, depth: Int) {
            if (depth > 24) return
            val pkg = node.packageName
            if (pkg != null && pkg != targetPackage) return
            nodes++
            val cls = classOf(node)
            val id = node.viewIdResourceName.orEmpty().lowercase()
            val desc = node.contentDescription.orEmpty().lowercase()
            val text = node.text.orEmpty().lowercase()
            val hint = node.hintText.orEmpty().lowercase()
            val ownText = listOf(text, desc, hint).filter { it.isNotBlank() }.joinToString(" ")

            val isEditable = node.isEditable || SEARCH_FIELD_CLASSES.any { cls.contains(it) }
            val isList = LIST_CLASSES.any { cls.contains(it) }
            val listContext = inList || isList
            if (isList) hasList = true

            if (isEditable) {
                if (searchField == null) searchField = node
                if (node.text.isNullOrBlank() && searchFieldEmpty == null) searchFieldEmpty = node
            } else if (node.isClickable && node.isEnabled &&
                (SEARCH_HINT_TOKENS.any { matchesToken(desc, it) || matchesToken(id, it) || matchesToken(text, it) })
            ) {
                if (searchTrigger == null) searchTrigger = node
            }

            val bounds = node.bounds
            val inScreen = node.isVisibleToUser && bounds.width > 0 && bounds.height > 0 &&
                bounds.top >= screen.top + (screen.height * 0.06f).toInt() &&
                bounds.bottom <= screen.bottom + 4 &&
                bounds.left >= screen.left - 4 &&
                bounds.right <= screen.right + 4
            val bigEnough = bounds.width >= (screen.width * 0.55f).toInt() &&
                bounds.height >= (screen.height * 0.08f).toInt() &&
                bounds.height <= (screen.height * 0.95f).toInt()
            if (node.isClickable && node.isEnabled && inScreen && bigEnough) {
                val agg = SpanishPhoneticNormalizer.normalizeText(aggregateText(node))
                val ignored = isNonResultNode(cls, id, desc, agg)
                if (!ignored && agg.isNotBlank()) {
                    val candidate = Candidate(node, agg, order++)
                    if (listContext) inListCandidates.add(candidate) else looseCandidates.add(candidate)
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.child(i) ?: continue
                walk(child, listContext, depth + 1)
            }
        }
        walk(root, false, 0)

        val ordered = if (inListCandidates.isNotEmpty()) inListCandidates else looseCandidates
        val tokens = SpanishPhoneticNormalizer.normalizeText(query)
            .split(' ')
            .filter { it.length >= 2 }
            .distinct()
        var best: Candidate? = null
        var bestOverlap = 0
        if (tokens.isNotEmpty()) {
            for (candidate in ordered) {
                val overlap = tokens.count { candidate.text.contains(it) }
                if (overlap > bestOverlap) {
                    bestOverlap = overlap
                    best = candidate
                }
            }
        }
        if (best != null) {
            return AutoplayScan(nodes, ordered.size, AutoplayDecision.Click(best.node, "query_match"))
        }
        // En arranque en frío, si aún no hay coincidencia de query, dar tiempo a que la app
        // pinte los resultados reales antes de pulsar una tarjeta de feed o lanzar fallback.
        if (coldStart && elapsedSinceArmMs < COLD_START_FALLBACK_GRACE_MS) {
            return AutoplayScan(nodes, ordered.size, AutoplayDecision.Wait("cold_start_esperando_resultados"))
        }
        // Un campo de búsqueda vacío indica pantalla de inicio/carga sin consulta: no pulsar
        // tarjetas del feed doméstico; entrar al flujo de búsqueda por accesibilidad.
        val emptyField = searchFieldEmpty
        val coldStartWaiting = coldStart && elapsedSinceArmMs < COLD_START_FALLBACK_GRACE_MS
        if (emptyField != null) {
            if (coldStartWaiting) {
                return AutoplayScan(nodes, ordered.size, AutoplayDecision.Wait("cold_start_esperando_resultados"))
            }
            return AutoplayScan(nodes, ordered.size, AutoplayDecision.SearchFallback(emptyField, "edit_text_vacio"))
        }
        // Si hay lupa de búsqueda y ningún campo de texto visible, estamos en inicio:
        // no pulsar tarjetas del feed doméstico sin coincidencia con la query.
        if (searchTrigger != null && searchField == null) {
            if (coldStartWaiting) {
                return AutoplayScan(nodes, ordered.size, AutoplayDecision.Wait("cold_start_esperando_resultados"))
            }
            return AutoplayScan(nodes, ordered.size, AutoplayDecision.SearchFallback(searchTrigger, "pantalla_inicio"))
        }
        if (ordered.isNotEmpty()) {
            return AutoplayScan(nodes, ordered.size, AutoplayDecision.Click(ordered.first().node, "first_result"))
        }
        if (searchField != null) {
            return AutoplayScan(nodes, 0, AutoplayDecision.Wait("edit_text_con_texto"))
        }
        if (searchTrigger != null) {
            return AutoplayScan(nodes, 0, AutoplayDecision.SearchFallback(searchTrigger, "pantalla_inicio"))
        }
        return AutoplayScan(nodes, 0, AutoplayDecision.Wait(if (hasList) "cargando_resultados" else "sin_resultados"))
    }

    private data class Candidate(val node: AutoplayNode, val text: String, val order: Int)

    private fun aggregateText(root: AutoplayNode): String {
        val out = StringBuilder()
        fun collect(node: AutoplayNode, depth: Int) {
            if (depth > 6 || out.length > 300) return
            node.text?.takeIf { it.isNotBlank() }?.let { if (out.isNotEmpty()) out.append(' '); out.append(it) }
            node.contentDescription?.takeIf { it.isNotBlank() }?.let { if (out.isNotEmpty()) out.append(' '); out.append(it) }
            for (i in 0 until node.childCount) {
                node.child(i)?.let { collect(it, depth + 1) }
            }
        }
        collect(root, 0)
        return out.toString()
    }

    private fun isNonResultNode(cls: String, id: String, desc: String, aggregatedText: String): Boolean {
        if (SEARCH_FIELD_CLASSES.any { cls.contains(it) }) return true
        if (IGNORED_ID_TOKENS.any { id.contains(it) }) return true
        if (SEARCH_HINT_TOKENS.any { desc.contains(it) }) return true
        val lowerCls = cls.lowercase()
        if (lowerCls.contains("toolbar") || lowerCls.contains("tablayout") || lowerCls.contains("chip")) return true
        val firstPart = aggregatedText.take(80)
        if (AD_TEXT_TOKENS.any { firstPart.contains(it) }) return true
        if (aggregatedText.length < 3) return true
        return false
    }
}
