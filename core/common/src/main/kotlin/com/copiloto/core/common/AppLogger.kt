package com.copiloto.core.common

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LogLevel(val severity: Int) {
    OFF(0),
    ERROR(1),
    WARN(2),
    INFO(3),
    DEBUG(4),
    TRACE(5),
}

/**
 * Evento de log estructurado. Se serializa como una línea JSON (JSON Lines).
 */
data class LogEvent(
    val ts: String,
    val monoMs: Long,
    val lvl: LogLevel,
    val mod: String,
    val state: String?,
    val cid: String?,
    val evt: String,
    val metrics: Map<String, Double>,
    val msg: String,
    val pii: Map<String, String> = emptyMap(),
    val labels: Map<String, String> = emptyMap(),
) {
    fun toJsonLine(): String {
        val sb = StringBuilder(192)
        sb.append('{')
        sb.append("\"ts\":\"").append(ts).append("\",")
        sb.append("\"monoMs\":").append(monoMs).append(',')
        sb.append("\"lvl\":\"").append(lvl.name).append("\",")
        sb.append("\"mod\":").append(jsonString(mod)).append(',')
        if (state != null) sb.append("\"state\":").append(jsonString(state)).append(',')
        if (cid != null) sb.append("\"cid\":").append(jsonString(cid)).append(',')
        sb.append("\"evt\":").append(jsonString(evt)).append(',')
        sb.append("\"metrics\":{")
        var first = true
        for ((k, v) in metrics) {
            if (!first) sb.append(',')
            first = false
            sb.append(jsonString(k)).append(':').append(formatMetric(v))
        }
        sb.append("},")
        if (labels.isNotEmpty()) {
            sb.append("\"labels\":{")
            var firstLabel = true
            for ((k, v) in labels) {
                if (!firstLabel) sb.append(',')
                firstLabel = false
                sb.append(jsonString(k)).append(':').append(jsonString(v))
            }
            sb.append("},")
        }
        if (pii.isNotEmpty()) {
            sb.append("\"pii\":{")
            var firstPii = true
            for ((k, v) in pii) {
                if (!firstPii) sb.append(',')
                firstPii = false
                sb.append(jsonString(k)).append(':').append(jsonString(v))
            }
            sb.append("},")
        }
        sb.append("\"msg\":").append(jsonString(msg))
        sb.append('}')
        return sb.toString()
    }

    /** Vista legible para la pantalla de Diagnóstico. */
    fun toHumanLine(): String {
        val statePart = state?.let { " [$it]" } ?: ""
        val cidPart = cid?.let { " ($it)" } ?: ""
        val metricsPart = if (metrics.isEmpty()) "" else {
            metrics.entries.joinToString(prefix = " {", postfix = "}", separator = ", ") { "${it.key}=${formatMetric(it.value)}" }
        }
        val labelsPart = if (labels.isEmpty()) "" else {
            labels.entries.joinToString(prefix = " {", postfix = "}", separator = ", ") { "${it.key}=${it.value}" }
        }
        val piiPart = if (pii.isEmpty()) "" else {
            pii.entries.joinToString(prefix = " pii(", postfix = ")", separator = ", ") { "${it.key}=${it.value}" }
        }
        return "$ts $monoMs ${lvl.name}/$mod$statePart$cidPart $evt$metricsPart$labelsPart: $msg$piiPart"
    }

    private fun formatMetric(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "null"
        val rounded = Math.round(value * 1000.0) / 1000.0
        return if (rounded == Math.floor(rounded) && kotlin.math.abs(rounded) < 1e15) {
            rounded.toLong().toString()
        } else {
            rounded.toString()
        }
    }

    private fun jsonString(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch < ' ') sb.append("\\u").append(ch.code.toString(16).padStart(4, '0')) else sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}

/**
 * Logger local 100 % sin dependencias externas.
 *
 * - Nivel configurable en caliente ([setLevel]).
 * - Búfer circular en RAM con los últimos [maxMemoryEvents] eventos (StateFlow para la UI).
 * - Rotación en disco: [maxFiles] archivos de hasta [maxFileBytes] en [logDir].
 * - Redacción obligatoria de PII mediante [PiiRedactor] antes de escribir.
 */
class AppLogger(
    initialLevel: LogLevel = LogLevel.INFO,
    private val logDir: File? = null,
    private val maxMemoryEvents: Int = 1000,
    private val maxFileBytes: Long = 2L * 1024 * 1024,
    private val maxFiles: Int = 3,
    private val redactor: PiiRedactor = PiiRedactor(),
    private val epochMillis: () -> Long = System::currentTimeMillis,
    private val monoMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) : AutoCloseable {

    @Volatile
    private var level: LogLevel = initialLevel

    private val lock = Any()
    private val buffer = ArrayDeque<LogEvent>(maxMemoryEvents.coerceAtMost(1024))
    private val _events = MutableStateFlow<List<LogEvent>>(emptyList())
    val events: StateFlow<List<LogEvent>> = _events.asStateFlow()

    private val cidCounter = AtomicLong(0)
    private var writer: BufferedWriter? = null
    private var currentFile: File? = null
    private var currentBytes: Long = 0
    private var closed = false

    init {
        require(maxMemoryEvents > 0) { "maxMemoryEvents debe ser > 0" }
        require(maxFiles >= 1) { "maxFiles debe ser >= 1" }
        require(maxFileBytes > 0) { "maxFileBytes debe ser > 0" }
        if (logDir != null) {
            synchronized(lock) { openCurrentFileLocked() }
        }
    }

    fun setLevel(newLevel: LogLevel) {
        level = newLevel
    }

    fun level(): LogLevel = level

    fun newCid(): String = "cmd_${cidCounter.incrementAndGet()}"

    fun log(
        lvl: LogLevel,
        mod: String,
        evt: String,
        msg: String,
        state: String? = null,
        cid: String? = null,
        metrics: Map<String, Double> = emptyMap(),
        pii: Map<String, String> = emptyMap(),
        labels: Map<String, String> = emptyMap(),
    ) {
        if (lvl == LogLevel.OFF || lvl.severity > level.severity) return
        val now = epochMillis()
        val event = LogEvent(
            ts = TS_FORMAT.format(Instant.ofEpochMilli(now)),
            monoMs = monoMillis(),
            lvl = lvl,
            mod = mod,
            state = state,
            cid = cid,
            evt = evt,
            metrics = metrics,
            msg = redactor.redactText(msg),
            pii = redactor.redactFields(pii),
            labels = labels,
        )
        append(event)
    }

    fun error(mod: String, evt: String, msg: String, state: String? = null, cid: String? = null, metrics: Map<String, Double> = emptyMap(), pii: Map<String, String> = emptyMap(), labels: Map<String, String> = emptyMap()) =
        log(LogLevel.ERROR, mod, evt, msg, state, cid, metrics, pii, labels)

    fun warn(mod: String, evt: String, msg: String, state: String? = null, cid: String? = null, metrics: Map<String, Double> = emptyMap(), pii: Map<String, String> = emptyMap(), labels: Map<String, String> = emptyMap()) =
        log(LogLevel.WARN, mod, evt, msg, state, cid, metrics, pii, labels)

    fun info(mod: String, evt: String, msg: String, state: String? = null, cid: String? = null, metrics: Map<String, Double> = emptyMap(), pii: Map<String, String> = emptyMap(), labels: Map<String, String> = emptyMap()) =
        log(LogLevel.INFO, mod, evt, msg, state, cid, metrics, pii, labels)

    fun debug(mod: String, evt: String, msg: String, state: String? = null, cid: String? = null, metrics: Map<String, Double> = emptyMap(), pii: Map<String, String> = emptyMap(), labels: Map<String, String> = emptyMap()) =
        log(LogLevel.DEBUG, mod, evt, msg, state, cid, metrics, pii, labels)

    fun trace(mod: String, evt: String, msg: String, state: String? = null, cid: String? = null, metrics: Map<String, Double> = emptyMap(), pii: Map<String, String> = emptyMap(), labels: Map<String, String> = emptyMap()) =
        log(LogLevel.TRACE, mod, evt, msg, state, cid, metrics, pii, labels)

    private fun append(event: LogEvent) {
        synchronized(lock) {
            if (closed) return
            if (buffer.size >= maxMemoryEvents) buffer.removeFirst()
            buffer.addLast(event)
            _events.value = buffer.toList()
            val w = writer
            if (w != null && logDir != null) {
                val line = event.toJsonLine()
                val bytes = line.toByteArray(Charsets.UTF_8).size + 1
                if (currentBytes + bytes > maxFileBytes) {
                    rotateLocked()
                }
                writer?.apply {
                    write(line)
                    newLine()
                    flush()
                }
                currentBytes += bytes
            }
        }
    }

    private fun openCurrentFileLocked() {
        val dir = logDir ?: return
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, CURRENT_FILE)
        currentFile = file
        currentBytes = if (file.exists()) file.length() else 0L
        writer = BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8))
    }

    private fun rotateLocked() {
        val dir = logDir ?: return
        runCatching { writer?.flush(); writer?.close() }
        writer = null
        val base = File(dir, CURRENT_FILE)
        // Borrar el archivo más antiguo y desplazar el resto.
        val oldest = File(dir, "$ROTATED_PREFIX${maxFiles - 1}.jsonl")
        if (oldest.exists()) oldest.delete()
        for (i in maxFiles - 2 downTo 1) {
            val src = File(dir, "$ROTATED_PREFIX$i.jsonl")
            if (src.exists()) src.renameTo(File(dir, "$ROTATED_PREFIX${i + 1}.jsonl"))
        }
        if (maxFiles >= 2 && base.exists()) {
            base.renameTo(File(dir, "${ROTATED_PREFIX}1.jsonl"))
        } else if (maxFiles == 1 && base.exists()) {
            base.delete()
        }
        currentBytes = 0
        writer = BufferedWriter(OutputStreamWriter(FileOutputStream(base, false), Charsets.UTF_8))
        currentFile = base
    }

    fun snapshot(): List<LogEvent> = synchronized(lock) { buffer.toList() }

    /** Exporta los archivos de log (del más antiguo al actual) o el búfer RAM si no hay disco. */
    fun exportTo(out: OutputStream) {
        synchronized(lock) {
            val dir = logDir
            if (dir == null) {
                for (event in buffer) {
                    out.write((event.toJsonLine() + "\n").toByteArray(Charsets.UTF_8))
                }
            } else {
                runCatching { writer?.flush() }
                for (i in maxFiles - 1 downTo 1) {
                    val f = File(dir, "$ROTATED_PREFIX$i.jsonl")
                    if (f.exists()) f.inputStream().use { it.copyTo(out) }
                }
                val cur = File(dir, CURRENT_FILE)
                if (cur.exists()) cur.inputStream().use { it.copyTo(out) }
            }
            out.flush()
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { writer?.flush() }
            runCatching { writer?.close() }
            writer = null
        }
    }

    companion object {
        const val CURRENT_FILE = "copiloto-current.jsonl"
        const val ROTATED_PREFIX = "copiloto-"
        private val TS_FORMAT: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT
    }
}
