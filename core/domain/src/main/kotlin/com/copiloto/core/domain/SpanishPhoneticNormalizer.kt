package com.copiloto.core.domain

import java.text.Normalizer
import kotlin.math.max

/**
 * Normalización de texto y clave fonética española determinista.
 * No usa diccionarios externos ni librerías de terceros.
 */
object SpanishPhoneticNormalizer {

    fun stripAccents(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        val out = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) out.append(ch)
        }
        return out.toString()
    }

    /** Minúsculas, sin acentos, solo letras/dígitos separados por un espacio. */
    fun normalizeText(input: String): String {
        val noAccents = stripAccents(input.lowercase())
        val out = StringBuilder(noAccents.length)
        var lastWasSpace = true
        for (ch in noAccents) {
            when {
                ch.isLetterOrDigit() -> {
                    out.append(ch)
                    lastWasSpace = false
                }
                else -> if (!lastWasSpace) {
                    out.append(' ')
                    lastWasSpace = true
                }
            }
        }
        return out.toString().trim()
    }

    fun tokens(input: String): List<String> = normalizeText(input).split(' ').filter { it.isNotEmpty() }

    /**
     * Clave fonética aproximada del español:
     * b/v/w -> b, c(e/i)/z -> s, c -> k, qu/k -> k, g(e/i)/j -> j, gu(e/i) -> g,
     * ll/y -> y, h muda, ñ -> n, x inicial -> s, x -> ks, dígrafos colapsados.
     */
    fun phoneticKey(rawWord: String): String {
        val word = normalizeText(rawWord).replace(" ", "")
        if (word.isEmpty()) return ""
        val result = StringBuilder(word.length)
        var i = 0
        while (i < word.length) {
            val ch = word[i]
            val next = if (i + 1 < word.length) word[i + 1] else null
            val next2 = if (i + 2 < word.length) word[i + 2] else null
            when {
                ch == 'c' && next == 'h' -> {
                    result.append('c')
                    i += 2
                }
                ch == 'q' && next == 'u' -> {
                    result.append('k')
                    i += 2
                }
                ch == 'q' -> {
                    result.append('k')
                    i += 1
                }
                ch == 'g' && next == 'u' && (next2 == 'e' || next2 == 'i') -> {
                    result.append('g')
                    i += 2
                }
                ch == 'g' && (next == 'e' || next == 'i') -> {
                    result.append('j')
                    i += 1
                }
                ch == 'c' && (next == 'e' || next == 'i') -> {
                    result.append('s')
                    i += 1
                }
                ch == 'c' -> {
                    result.append('k')
                    i += 1
                }
                ch == 'l' && next == 'l' -> {
                    result.append('y')
                    i += 2
                }
                ch == 'r' && next == 'r' -> {
                    result.append('r')
                    i += 2
                }
                ch == 'x' -> {
                    if (i == 0) result.append('s') else result.append("ks")
                    i += 1
                }
                ch == 'h' -> i += 1
                ch == 'v' || ch == 'w' -> {
                    result.append('b')
                    i += 1
                }
                ch == 'z' -> {
                    result.append('s')
                    i += 1
                }
                ch == 'k' -> {
                    result.append('k')
                    i += 1
                }
                ch == 'j' -> {
                    result.append('j')
                    i += 1
                }
                ch == 'y' -> {
                    result.append('y')
                    i += 1
                }
                ch == 'n' && next == null -> {
                    result.append('n')
                    i += 1
                }
                ch == 'ñ' -> {
                    result.append('n')
                    i += 1
                }
                ch == 'g' -> {
                    result.append('g')
                    i += 1
                }
                else -> {
                    result.append(ch)
                    i += 1
                }
            }
        }
        // Colapsa letras repetidas consecutivas (perro/pero, cc, etc.).
        val collapsed = StringBuilder(result.length)
        for (ch in result) {
            if (collapsed.isEmpty() || collapsed[collapsed.length - 1] != ch) collapsed.append(ch)
        }
        return collapsed.toString()
    }

    fun phoneticTokens(input: String): List<String> =
        tokens(input).map { phoneticKey(it) }.filter { it.isNotEmpty() }

    fun phoneticPhrase(input: String): String = phoneticTokens(input).joinToString(" ")

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                current[j] = minOf(
                    current[j - 1] + 1,
                    previous[j] + 1,
                    previous[j - 1] + cost,
                )
            }
            val tmp = previous
            previous = current
            current = tmp
        }
        return previous[b.length]
    }

    fun jaroWinkler(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val matchDistance = max(a.length, b.length) / 2 - 1
        val aMatched = BooleanArray(a.length)
        val bMatched = BooleanArray(b.length)
        var matches = 0
        for (i in a.indices) {
            val start = max(0, i - matchDistance)
            val end = minOf(i + matchDistance + 1, b.length)
            for (j in start until end) {
                if (bMatched[j] || a[i] != b[j]) continue
                aMatched[i] = true
                bMatched[j] = true
                matches++
                break
            }
        }
        if (matches == 0) return 0.0
        var k = 0
        var transpositions = 0
        for (i in a.indices) {
            if (!aMatched[i]) continue
            while (!bMatched[k]) k++
            if (a[i] != b[k]) transpositions++
            k++
        }
        val m = matches.toDouble()
        val jaro = (m / a.length + m / b.length + (m - transpositions / 2.0) / m) / 3.0
        var prefix = 0
        val maxPrefix = minOf(4, a.length, b.length)
        while (prefix < maxPrefix && a[prefix] == b[prefix]) prefix++
        return jaro + prefix * 0.1 * (1.0 - jaro)
    }

    /** Similitud combinada [0..1]: Jaro-Winkler sobre texto normalizado y sobre clave fonética. */
    fun similarity(a: String, b: String): Double {
        val na = normalizeText(a)
        val nb = normalizeText(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        val ka = phoneticPhrase(a)
        val kb = phoneticPhrase(b)
        val textScore = jaroWinkler(na, nb)
        val phoneticScore = if (ka == kb && ka.isNotEmpty()) 1.0 else jaroWinkler(ka, kb)
        val levA = levenshtein(na, nb)
        val levScore = 1.0 - levA.toDouble() / max(na.length, nb.length)
        return maxOf(textScore, phoneticScore, levScore * 0.95)
    }
}
