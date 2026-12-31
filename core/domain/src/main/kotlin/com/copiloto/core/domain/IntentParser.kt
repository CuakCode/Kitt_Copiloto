package com.copiloto.core.domain

import com.copiloto.core.config.IntentGrammarConfig
import com.copiloto.core.config.PhoneticAliasesConfig

/**
 * Parser determinista guiado por `intent_grammar.json` y `phonetic_aliases.json`.
 * El texto se normaliza (minúsculas, sin acentos, sin puntuación), se reescriben los
 * alias fonéticos y se eliminan muletillas iniciales antes de aplicar los patrones.
 */
class IntentParser(
    grammar: IntentGrammarConfig,
    aliases: PhoneticAliasesConfig,
) {
    private val fillerPhrases: List<List<String>>
    private val cancelPhrases: List<List<String>>
    private val confirmPhrases: List<List<String>>
    private val denyPhrases: List<List<String>>
    private val numbers: Map<String, Int>
    private val shortcutMap: Map<String, String>
    private val appNameMap: Map<String, String>
    private val aliasRewriter: AliasRewriter
    private val rules: List<CompiledRule>

    init {
        val normalize = SpanishPhoneticNormalizer::normalizeText
        fillerPhrases = phraseLists(grammar.fillerWords, normalize)
        cancelPhrases = phraseLists(grammar.cancelWords, normalize)
        confirmPhrases = phraseLists(grammar.confirmWords, normalize)
        denyPhrases = phraseLists(grammar.denyWords, normalize)
        numbers = grammar.numbers.mapKeys { normalize(it.key) }
        shortcutMap = grammar.shortcuts.mapKeys { normalize(it.key) }
        appNameMap = aliases.appNames.mapKeys { normalize(it.key) }.mapValues { normalize(it.value) }
        aliasRewriter = AliasRewriter(
            aliases.aliases.mapKeys { normalize(it.key) }.mapValues { normalize(it.value).split(' ').filter { t -> t.isNotEmpty() } },
        )
        rules = grammar.commands.flatMap { command ->
            command.patterns.map { pattern -> CompiledRule(command.id, Regex(pattern)) }
        }
    }

    fun parse(transcript: String): ParseOutcome {
        val normalized = prepare(transcript)
        if (normalized.isEmpty()) return ParseOutcome.NoMatch(normalized)

        val tokens = normalized.split(' ').filter { it.isNotEmpty() }
        controlIntentExact(tokens)?.let { intent ->
            val command = when (intent) {
                ControlIntent.CANCEL -> Command.Cancel
                ControlIntent.CONFIRM -> Command.Confirm
                ControlIntent.DENY -> Command.Deny
            }
            return ParseOutcome.Matched(command, "CONTROL_${intent.name}", normalized)
        }

        for (rule in rules) {
            val match = rule.regex.matchEntire(normalized) ?: continue
            val slots = LinkedHashMap<String, String>()
            for (name in SLOT_NAMES) {
                val group = try {
                    match.groups[name]
                } catch (_: IllegalArgumentException) {
                    null
                }
                if (group != null) {
                    val value = group.value.trim()
                    if (value.isNotEmpty()) slots[name] = value
                }
            }
            val command = buildCommand(rule.id, slots, normalized) ?: continue
            return ParseOutcome.Matched(command, rule.id, normalized, slots)
        }
        // Fallback determinista para órdenes de reproducción/búsqueda en apps de vídeo/música,
        // independiente de comillas/puntuación y de pequeñas variantes de redacción.
        matchVideoFallback(normalized)?.let { return it }
        return ParseOutcome.NoMatch(normalized)
    }

    /** Interpreta una respuesta corta durante una ventana de confirmación/cancelación. */
    fun parseControlResponse(transcript: String): ControlIntent? {
        val normalized = prepare(transcript)
        if (normalized.isEmpty()) return null
        val tokens = normalized.split(' ').filter { it.isNotEmpty() }
        // Frases más largas primero para que "no gracias" gane a "no".
        val candidates = buildList {
            cancelPhrases.forEach { add(ControlIntent.CANCEL to it) }
            denyPhrases.forEach { add(ControlIntent.DENY to it) }
            confirmPhrases.forEach { add(ControlIntent.CONFIRM to it) }
        }.sortedByDescending { it.second.size }
        for ((intent, phrase) in candidates) {
            if (phrase.isNotEmpty() && startsWithTokens(tokens, phrase)) return intent
        }
        controlIntentExact(tokens)?.let { return it }
        return null
    }

    /** Expone el texto normalizado y con alias aplicados (útil para diagnóstico). */
    fun prepare(transcript: String): String {
        val normalized = SpanishPhoneticNormalizer.normalizeText(transcript)
        val rewritten = aliasRewriter.rewrite(normalized)
        return stripLeadingFillers(rewritten)
    }

    private fun controlIntentExact(tokens: List<String>): ControlIntent? {
        fun matches(phrases: List<List<String>>) = phrases.any { it.isNotEmpty() && it == tokens }
        return when {
            matches(cancelPhrases) -> ControlIntent.CANCEL
            matches(denyPhrases) -> ControlIntent.DENY
            matches(confirmPhrases) -> ControlIntent.CONFIRM
            else -> null
        }
    }

    private fun startsWithTokens(tokens: List<String>, phrase: List<String>): Boolean {
        if (phrase.size > tokens.size) return false
        for (i in phrase.indices) {
            if (tokens[i] != phrase[i]) return false
        }
        return true
    }

    private fun stripLeadingFillers(input: String): String {
        var tokens = input.split(' ').filter { it.isNotEmpty() }.toMutableList()
        var changed = true
        while (changed && tokens.isNotEmpty()) {
            changed = false
            // Interjecciones alargadas: "ehhh", "emmm", "mmm", "ahh".
            if (INTERJECTION_REGEX.matches(tokens.first())) {
                tokens.removeAt(0)
                changed = true
                continue
            }
            for (phrase in fillerPhrases.sortedByDescending { it.size }) {
                if (phrase.isNotEmpty() && tokens.size >= phrase.size && tokens.subList(0, phrase.size) == phrase) {
                    repeat(phrase.size) { tokens.removeAt(0) }
                    changed = true
                    break
                }
            }
        }
        // "por favor" al final también es muletilla.
        for (phrase in fillerPhrases) {
            if (phrase.isNotEmpty() && tokens.size > phrase.size && tokens.takeLast(phrase.size) == phrase) {
                repeat(phrase.size) { tokens.removeAt(tokens.size - 1) }
            }
        }
        return tokens.joinToString(" ")
    }

    private fun buildCommand(ruleId: String, slots: Map<String, String>, normalized: String): Command? {
        return when (ruleId) {
            "NAVIGATE_APP" -> {
                val destination = cleanSlot(slots["destination"]) ?: return null
                val appToken = SpanishPhoneticNormalizer.normalizeText(slots["app"].orEmpty())
                Command.Navigate(destination = expandShortcut(destination), app = mapNavApp(appToken))
            }
            "NAVIGATE_DEFAULT" -> {
                val destination = cleanSlot(slots["destination"]) ?: return null
                Command.Navigate(destination = expandShortcut(destination), app = NavApp.DEFAULT)
            }
            "PLAY_YOUTUBE" -> {
                val query = cleanSlot(slots["query"]) ?: return null
                val app = slots["app"]?.let { mapVideoApp(it) }
                Command.PlayYouTube(query, app)
            }
            "SEARCH_BRAVE" -> {
                val query = cleanSlot(slots["query"]) ?: return null
                val engineToken = slots["engine"]?.let { SpanishPhoneticNormalizer.normalizeText(it) }
                Command.SearchBrave(query, mapEngine(engineToken))
            }
            "READ_WHATSAPP" -> Command.ReadWhatsApp
            "READ_LAST_NOTIFICATION" -> Command.ReadLastNotification
            "CALL_CONTACT" -> {
                val contact = cleanSlot(slots["contact"]) ?: return null
                if (contact in CONTACT_STOPWORDS) return null
                Command.CallContact(contact)
            }
            "MEDIA_PAUSE" -> Command.MediaControl(MediaAction.PAUSE)
            "MEDIA_PLAY" -> Command.MediaControl(MediaAction.PLAY)
            "MEDIA_NEXT" -> Command.MediaControl(MediaAction.NEXT)
            "MEDIA_REPEAT" -> Command.MediaControl(MediaAction.REPEAT)
            "MEDIA_VOLUME_UP" -> Command.MediaControl(MediaAction.VOLUME_UP)
            "MEDIA_VOLUME_DOWN" -> Command.MediaControl(MediaAction.VOLUME_DOWN)
            "STATUS_TIME" -> Command.Status(StatusKind.TIME)
            "STATUS_BATTERY" -> Command.Status(StatusKind.BATTERY)
            "SILENCE_MINUTES" -> {
                val raw = slots["minutes"]
                val minutes = when {
                    raw == null -> null
                    raw.all { it.isDigit() } -> raw.toIntOrNull()
                    else -> numbers[raw]
                }
                Command.Silence(minutes?.coerceIn(1, 600))
            }
            else -> null
        }
    }

    private fun cleanSlot(raw: String?): String? {
        val cleaned = raw?.trim()?.trim('.', ',', ';', ':', '!', '?', '"', '\'', '«', '»', '“', '”', '‘', '’')?.trim()
        if (cleaned.isNullOrEmpty()) return null
        if (cleaned.length > MAX_SLOT_LENGTH) return null
        return cleaned
    }

    private fun mapVideoApp(raw: String): String? {
        val normalized = SpanishPhoneticNormalizer.normalizeText(raw)
        if (normalized.isEmpty()) return null
        val canonical = appNameMap[normalized] ?: normalized
        return when (canonical) {
            "youtube", "yt" -> "youtube"
            "newpipe", "pipepipe", "revanced", "spotify" -> canonical
            else -> canonical.takeIf { it in VIDEO_APPS }
        }
    }

    /**
     * Parser de respaldo por tokens para órdenes de vídeo/música. La tolerancia fonética
     * (Levenshtein acotada o fusiones de "pon en") SOLO se aplica si hay una app de medios
     * explícita reconocida y una query no vacía: nunca convierte frases sueltas en comandos.
     */
    private fun matchVideoFallback(normalized: String): ParseOutcome.Matched? {
        val tokens = normalized.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        fun appToken(token: String?): String? = token?.let { mapVideoApp(it) }?.takeIf { it in VIDEO_APPS }
        fun matched(queryTokens: List<String>, app: String?, fuzzy: Boolean): ParseOutcome.Matched? {
            val query = cleanSlot(queryTokens.joinToString(" ")) ?: return null
            val slots = LinkedHashMap<String, String>()
            if (app != null) slots["app"] = app
            slots["query"] = query
            return ParseOutcome.Matched(
                Command.PlayYouTube(query, app),
                "PLAY_YOUTUBE",
                normalized,
                slots,
                fuzzy = fuzzy,
            )
        }

        fun classifyVerb(token: String): Boolean? {
            if (token in EXACT_MEDIA_VERBS) return false
            if (token in FUSION_MEDIA_VERBS) return true
            val lev1 = listOf("pon", "pone", "ponme", "busca").any {
                SpanishPhoneticNormalizer.levenshtein(token, it) <= 1
            }
            val lev2 = SpanishPhoneticNormalizer.levenshtein(token, "reproduce") <= 2
            return if (lev1 || lev2) true else null
        }

        val openVerbs = setOf("abre", "abrir", "lanza", "lanzar")
        if (tokens[0] in openVerbs) {
            val app = appToken(tokens.getOrNull(1)) ?: return null
            if (tokens.getOrNull(2) == "y" && tokens.size >= 5) {
                val verbFuzzy = classifyVerb(tokens[3]) ?: return null
                return matched(tokens.drop(4), app, fuzzy = verbFuzzy)
            }
            return null
        }
        if (tokens[0] == "youtube" || tokens[0] == "yt") {
            if (tokens.size >= 2) return matched(tokens.drop(1), "youtube", fuzzy = false)
            return null
        }
        val verbFuzzy = classifyVerb(tokens[0]) ?: return null

        // Verbo + [conectores] + app + query (p. ej. "Bon en Youtube, wonderwall").
        var j = 1
        while (j < tokens.size && tokens[j] in MEDIA_CONNECTORS) j++
        if (j < tokens.size) {
            val app = appToken(tokens[j])
            if (app != null && j + 1 < tokens.size) {
                return matched(tokens.drop(j + 1), app, fuzzy = verbFuzzy)
            }
        }
        // Verbo + query + "en" + app (p. ej. "Pone wonderwall en PipePipe").
        if (tokens.size >= 4 && tokens[tokens.size - 2] == "en") {
            val app = appToken(tokens.last()) ?: return null
            val queryTokens = tokens.subList(1, tokens.size - 2)
            if (queryTokens.isNotEmpty()) return matched(queryTokens, app, fuzzy = verbFuzzy)
        }
        return null
    }

    private fun expandShortcut(destination: String): String {
        val normalized = SpanishPhoneticNormalizer.normalizeText(destination)
        return shortcutMap[normalized] ?: destination
    }

    private fun mapNavApp(token: String): NavApp {
        val canonical = appNameMap[token] ?: token
        return when (canonical) {
            "gmaps", "maps" -> NavApp.MAPS
            "waze" -> NavApp.WAZE
            "radarbot" -> NavApp.RADARBOT
            else -> NavApp.DEFAULT
        }
    }

    private fun mapEngine(token: String?): SearchEngine? = when (token) {
        null, "" -> null
        "brave" -> SearchEngine.BRAVE
        "duckduckgo", "duck duck go" -> SearchEngine.DUCKDUCKGO
        "startpage", "start page" -> SearchEngine.STARTPAGE
        "searxng", "searx" -> SearchEngine.SEARXNG
        else -> null
    }

    private data class CompiledRule(val id: String, val regex: Regex)

    private class AliasRewriter(private val aliases: Map<String, List<String>>) {
        private val maxKeyTokens: Int = aliases.keys.maxOfOrNull { it.split(' ').size } ?: 0

        init {
            // Ordena por longitud de tokens descendente para reescrituras ávidas.
        }

        fun rewrite(normalized: String): String {
            if (aliases.isEmpty() || normalized.isEmpty()) return normalized
            val input = normalized.split(' ').filter { it.isNotEmpty() }
            val out = ArrayList<String>(input.size)
            var i = 0
            while (i < input.size) {
                var matched = false
                val maxSize = minOf(maxKeyTokens, input.size - i)
                for (size in maxSize downTo 1) {
                    val key = input.subList(i, i + size).joinToString(" ")
                    val replacement = aliases[key]
                    if (replacement != null) {
                        out.addAll(replacement)
                        i += size
                        matched = true
                        break
                    }
                }
                if (!matched) {
                    out.add(input[i])
                    i++
                }
            }
            return out.joinToString(" ")
        }
    }

    private companion object {
        const val MAX_SLOT_LENGTH = 120
        val VIDEO_APPS = setOf("youtube", "newpipe", "pipepipe", "revanced", "spotify")
        val EXACT_MEDIA_VERBS = setOf("pon", "ponme", "pone", "ponen", "reproduce", "busca", "escucha", "mira", "play")
        val FUSION_MEDIA_VERBS = setOf("bon", "bone", "bonen", "von", "vone", "pom", "pomen", "con", "don")
        val MEDIA_CONNECTORS = setOf("en", "el", "la", "al", "a", "de", "e")
        val SLOT_NAMES = listOf("app", "destination", "query", "contact", "minutes", "engine", "shortcut")
        val CONTACT_STOPWORDS = setOf("a", "al", "el", "la", "los", "las", "de", "del", "con", "para", "por", "un", "una")
        val INTERJECTION_REGEX = Regex("^(?:eh+|em+|mmm+|ah+|este+|bueno)$")
        fun phraseLists(raw: List<String>, normalize: (String) -> String): List<List<String>> =
            raw.map { normalize(it) }.filter { it.isNotEmpty() }.map { it.split(' ') }
    }
}
