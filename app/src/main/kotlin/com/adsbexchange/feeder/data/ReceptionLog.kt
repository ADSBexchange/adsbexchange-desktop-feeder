package com.adsbexchange.feeder.data

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Locale

/** What the Graphs page draws over time; in this order in the files. */
enum class ReceptionField {
    AIRCRAFT, WITH_POSITION, MESSAGES,
    /** The furthest aircraft, nm: the highest over the time a point covers. The others are averages. */
    RANGE,
    SIGNAL, NOISE, GAIN,
}

/** One reading of readsb's figures, by [ReceptionField]; NaN for what it didn't say. */
class ReceptionSample(val statsNow: Double, private val values: DoubleArray) {
    operator fun get(field: ReceptionField) = values[field.ordinal]

    companion object {
        fun read(paths: FeederPaths): ReceptionSample? =
            runCatching { parse(JSONObject(paths.statsJson.readText())) }.getOrNull()

        /** From stats.json's last minute. Null in a run's first half minute, when there's too little to go by. */
        internal fun parse(o: JSONObject): ReceptionSample? {
            val now = o.optDoubleOrNull("now") ?: return null
            val minute = o.optJSONObject("last1min") ?: return null
            val seconds = (minute.optDoubleOrNull("end") ?: return null) - (minute.optDoubleOrNull("start") ?: return null)
            if (seconds < 30) return null
            val local = minute.optJSONObject("local")
            val withPosition = o.optDoubleOrNull("aircraft_with_pos")
            val values = DoubleArray(ReceptionField.entries.size) { Double.NaN }
            fun set(field: ReceptionField, value: Double?) { if (value != null) values[field.ordinal] = value }
            set(ReceptionField.WITH_POSITION, withPosition)
            set(ReceptionField.AIRCRAFT, o.optDoubleOrNull("aircraft_without_pos")?.let { withPosition?.plus(it) })
            set(ReceptionField.MESSAGES, minute.optDoubleOrNull("messages_valid")?.div(seconds))
            // Beyond 400 nm is a decoding error, not reception, as in the history.
            set(ReceptionField.RANGE, minute.optDoubleOrNull("max_distance")?.div(1852.0)
                ?.takeIf { it > 0 && it <= HistoryRecorder.MAX_PLAUSIBLE_NM })
            set(ReceptionField.SIGNAL, local?.optDoubleOrNull("signal"))
            set(ReceptionField.NOISE, local?.optDoubleOrNull("noise"))
            // The stick's own; there's none when reading another receiver over the network. Until the
            // stick is set, readsb says 99999.9, for "the most it has".
            set(ReceptionField.GAIN, o.optDoubleOrNull("gain_db")?.takeIf { local != null && it in 0.0..100.0 })
            return ReceptionSample(now, values)
        }
    }
}

/** Points for a graph, evenly spaced from [fromMs] to [toMs]; NaN where nothing was recorded. */
class ReceptionSeries(val fromMs: Long, val toMs: Long, val count: Int, private val values: Array<DoubleArray>) {
    operator fun get(field: ReceptionField): DoubleArray = values[field.ordinal]
    fun has(field: ReceptionField) = this[field].any { !it.isNaN() }
    /** The middle of the time point [i] covers. */
    fun timeAt(i: Int): Long = fromMs + ((i + 0.5) / count * (toMs - fromMs)).toLong()
}

/**
 * The receiver's figures over time, kept on this PC only: a line every 5 minutes, in one small file
 * a month (`graphs/reception-2026-12.csv`, about 400 kB). Lines are only ever added, so a crash or a
 * power cut costs the last one at most, and a file is easy to open in a spreadsheet. None of it says
 * where the receiver is.
 */
class ReceptionLog(private val dir: File) {
    private var slot: Long? = null
    private val sums = DoubleArray(FIELDS)
    private val counts = IntArray(FIELDS)
    private var lastStatsNow = 0.0

    /** Adds a reading; writes the last 5 minutes' line when the next ones begin. May throw an IOException. */
    fun add(sample: ReceptionSample, nowMs: Long) {
        if (sample.statsNow == lastStatsNow) return // readsb hasn't written since
        lastStatsNow = sample.statsNow
        val s = nowMs / SLOT_MS
        if (slot != null && slot != s) flush()
        slot = s
        for (field in ReceptionField.entries) {
            val v = sample[field]
            if (v.isNaN()) continue
            val i = field.ordinal
            sums[i] = if (field == ReceptionField.RANGE) maxOf(sums[i], v) else sums[i] + v
            counts[i]++
        }
    }

    /** Writes what's been added so far, e.g. when the app quits. */
    fun flush() {
        val s = slot ?: return
        val line = ReceptionField.entries.joinToString(",", prefix = "${s * SLOT_MS / 1000},", postfix = "\n") { f ->
            val n = counts[f.ordinal]
            if (n == 0) "" else "%.1f".format(Locale.US, if (f == ReceptionField.RANGE) sums[f.ordinal] else sums[f.ordinal] / n)
        }
        // Forgotten before it's written: a write that fails loses 5 minutes, not everything after it.
        slot = null
        sums.fill(0.0)
        counts.fill(0)
        dir.mkdirs()
        val file = File(dir, fileName(monthOf(s * SLOT_MS)))
        if (!file.exists()) deleteOld(monthOf(s * SLOT_MS))
        val whole = endsWithNewline(file)
        FileOutputStream(file, true).use { it.write(((if (whole) "" else "\n") + line).toByteArray()) }
    }

    private fun endsWithNewline(file: File): Boolean {
        if (file.length() == 0L) return true
        return RandomAccessFile(file, "r").use { it.seek(it.length() - 1); it.read() == '\n'.code }
    }

    private fun deleteOld(current: YearMonth) {
        val oldest = fileName(current.minusMonths(KEEP_MONTHS))
        dir.listFiles { f -> FILE_NAME.matches(f.name) && f.name < oldest }?.forEach { it.delete() }
    }

    companion object {
        const val SLOT_MS = 5 * 60_000L
        private const val KEEP_MONTHS = 24L
        private val FIELDS = ReceptionField.entries.size
        private val FILE_NAME = Regex("""reception-\d{4}-\d{2}\.csv""")

        private fun monthOf(ms: Long) = YearMonth.from(Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC))
        private fun fileName(month: YearMonth) = "reception-$month.csv"

        /** [count] points from [fromMs] to [toMs]. Reads files, so not on the UI thread. */
        fun read(dir: File, fromMs: Long, toMs: Long, count: Int): ReceptionSeries {
            val sums = Array(FIELDS) { DoubleArray(count) }
            val counts = Array(FIELDS) { IntArray(count) }
            val range = ReceptionField.RANGE.ordinal
            var month = monthOf(fromMs)
            while (month <= monthOf(toMs)) {
                val file = File(dir, fileName(month))
                month = month.plusMonths(1)
                if (!file.exists()) continue
                runCatching {
                    file.forEachLine { line ->
                        val cells = line.split(',')
                        // A line cut short by a power cut has too few.
                        if (cells.size != FIELDS + 1) return@forEachLine
                        val ms = (cells[0].toLongOrNull() ?: return@forEachLine) * 1000 + SLOT_MS / 2
                        if (ms < fromMs || ms >= toMs) return@forEachLine
                        val point = ((ms - fromMs).toDouble() / (toMs - fromMs) * count).toInt().coerceIn(0, count - 1)
                        for (i in 0 until FIELDS) {
                            val v = cells[i + 1].toDoubleOrNull() ?: continue
                            sums[i][point] = if (i == range) maxOf(sums[i][point], v) else sums[i][point] + v
                            counts[i][point]++
                        }
                    }
                }
            }
            return ReceptionSeries(fromMs, toMs, count, Array(FIELDS) { i ->
                DoubleArray(count) { p ->
                    val n = counts[i][p]
                    if (n == 0) Double.NaN else if (i == range) sums[i][p] else sums[i][p] / n
                }
            })
        }
    }
}
