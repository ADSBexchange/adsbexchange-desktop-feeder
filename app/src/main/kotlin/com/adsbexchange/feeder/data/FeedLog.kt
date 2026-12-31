package com.adsbexchange.feeder.data

import com.adsbexchange.feeder.data.FeederStatus.Reason
import com.adsbexchange.feeder.data.FeederStatus.State
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Whether this PC is feeding and, if not, why. A PC isn't a box that's always on: it sleeps, shuts
 * down and pauses on battery, and none of that is a fault ([isProblem]).
 */
enum class FeedCondition {
    FEEDING,
    /** The receiver runs, but isn't connected to ADS-B Exchange. */
    NO_CONNECTION,
    /** It should be feeding, but the receiver isn't running: no stick, no driver, or readsb keeps stopping. */
    NO_RECEIVER,
    /** On purpose: stopped by the user, paused on battery, or feeding is off in Settings. */
    PAUSED,
    /** The app wasn't running: the PC was off or asleep, or the user quit the app. */
    OFF;

    val isProblem get() = this == NO_CONNECTION || this == NO_RECEIVER

    companion object {
        /** @param feedingOn Settings > Feeding; [FeederStatus.feeding] only says so once readsb runs. */
        fun of(st: FeederStatus, feedingOn: Boolean): FeedCondition = when (st.state) {
            State.RUNNING -> when {
                !st.feeding -> PAUSED
                st.feedState == FeedState.CONNECTED -> FEEDING
                // The short runs of a crash loop: what's wrong is the receiver.
                st.sdrFailing -> NO_RECEIVER
                else -> NO_CONNECTION
            }
            State.STARTING -> if (!feedingOn || st.reason == Reason.ON_BATTERY) PAUSED else NO_RECEIVER
            State.STOPPED -> when (st.reason) {
                Reason.NONE, Reason.USER_STOPPED -> PAUSED
                else -> if (feedingOn) NO_RECEIVER else PAUSED
            }
        }
    }
}

/** A stretch of time without feeding. */
data class FeedGap(val startMs: Long, val endMs: Long, val condition: FeedCondition)

/**
 * When this PC wasn't feeding, from [sinceMs] (when it was first noted) to [untilMs] (the latest
 * check). Everything in between that isn't in [gaps] was feeding.
 */
data class FeedTimeline(val sinceMs: Long, val untilMs: Long, val gaps: List<FeedGap> = emptyList()) {
    /** One local calendar day: what's known of it, and its gaps cut to the day. */
    data class Day(val date: LocalDate, val startMs: Long, val endMs: Long, val knownFromMs: Long, val knownToMs: Long, val gaps: List<FeedGap>) {
        val known get() = knownToMs > knownFromMs
        val problemMs get() = gaps.filter { it.condition.isProblem }.sumOf { it.endMs - it.startMs }
    }

    /** The last [count] days, oldest first; the last is the day [nowMs] is in. */
    fun days(nowMs: Long, count: Int = 7, zone: ZoneId = ZoneId.systemDefault()): List<Day> {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return (count - 1 downTo 0).map { back ->
            val date = today.minusDays(back.toLong())
            // Not start + 24 h: a day can have 23 or 25.
            val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            Day(date, start, end, maxOf(start, sinceMs), minOf(end, untilMs), between(start, end))
        }
    }

    /**
     * Of the time from [fromMs] that this PC was meant to be feeding, the share it was connected, in
     * percent. Time off, asleep or paused doesn't count. Null before there's a minute to go by.
     */
    fun connectedPercent(fromMs: Long): Double? {
        val from = maxOf(fromMs, sinceMs)
        val gaps = between(from, untilMs)
        val away = gaps.filter { !it.condition.isProblem }.sumOf { it.endMs - it.startMs }
        val problem = gaps.filter { it.condition.isProblem }.sumOf { it.endMs - it.startMs }
        val meant = untilMs - from - away
        return if (meant < FeedLogRecorder.MIN_GAP_MS) null else 100.0 * (meant - problem) / meant
    }

    private fun between(fromMs: Long, toMs: Long): List<FeedGap> =
        gaps.filter { it.endMs > fromMs && it.startMs < toMs }
            .map { it.copy(startMs = maxOf(it.startMs, fromMs), endMs = minOf(it.endMs, toMs)) }

    fun toJson(): JSONObject = JSONObject().put("since", sinceMs).put("until", untilMs)
        .put("gaps", JSONArray(gaps.map { JSONArray(listOf(it.startMs, it.endMs, it.condition.name)) }))

    companion object {
        /** Throws a JSONException if it isn't a timeline. */
        fun fromJson(o: JSONObject): FeedTimeline {
            val gaps = o.getJSONArray("gaps")
            return FeedTimeline(o.getLong("since"), o.getLong("until"), (0 until gaps.length()).mapNotNull { i ->
                val g = gaps.getJSONArray(i)
                // A kind from a later version isn't known here; its time then counts as feeding.
                val condition = FeedCondition.entries.firstOrNull { it.name == g.getString(2) } ?: return@mapNotNull null
                FeedGap(g.getLong(0), g.getLong(1), condition)
            })
        }
    }
}

/**
 * Notes when this PC isn't feeding, from the engine's regular checks ([onCheck]). No check for a
 * while means nothing was running: the PC was off or asleep, or the app was closed. Stretches under
 * [MIN_GAP_MS] are left out: a reconnect, or the seconds before feeding starts.
 */
class FeedLogRecorder(saved: FeedTimeline? = null) {
    private var sinceMs = saved?.sinceMs
    private var untilMs = saved?.untilMs
    private val gaps = ArrayList(saved?.gaps.orEmpty())
    /** Not feeding, but not for [MIN_GAP_MS] yet, so not in [gaps]. */
    private var pending: Pair<Long, FeedCondition>? = null

    val timeline: FeedTimeline? get() = sinceMs?.let { FeedTimeline(it, untilMs ?: it, gaps.toList()) }

    fun onCheck(condition: FeedCondition, nowMs: Long) {
        val last = untilMs
        if (sinceMs == null) sinceMs = nowMs
        when {
            last == null -> Unit
            nowMs < last -> clockSetBack(nowMs)
            nowMs - last > MAX_CHECK_GAP_MS -> note(FeedCondition.OFF, last, nowMs)
            else -> note(condition, last, nowMs)
        }
        untilMs = nowMs
        gaps.removeAll { it.endMs < nowMs - KEEP_MS }
        sinceMs = maxOf(sinceMs!!, nowMs - KEEP_MS)
    }

    private fun note(condition: FeedCondition, fromMs: Long, toMs: Long) {
        if (condition == FeedCondition.FEEDING) {
            pending = null
            return
        }
        // The gap this one carries on from, if feeding didn't come back in between.
        fun before(startMs: Long) = gaps.lastIndex.takeIf { it >= 0 && gaps[it].endMs == startMs }
        fun extend(i: Int, endMs: Long) { gaps[i] = gaps[i].copy(endMs = endMs) }

        var start = fromMs
        pending?.let { (pendingStart, pendingCondition) ->
            // A short piece of another kind isn't worth its own entry, but its time isn't lost: it
            // goes to the gap before it or, without one, to this one. Otherwise a feeder that keeps
            // switching between two kinds of trouble would look as if it was feeding.
            val i = if (pendingCondition != condition) before(pendingStart) else null
            if (i != null) extend(i, fromMs) else start = pendingStart
        }
        pending = null
        val i = before(start)
        when {
            i != null && gaps[i].condition == condition -> extend(i, toMs)
            toMs - start >= MIN_GAP_MS -> gaps += FeedGap(start, toMs, condition)
            else -> pending = start to condition
        }
    }

    /** The clock went back: what was noted after the new time hasn't happened yet. */
    private fun clockSetBack(nowMs: Long) {
        pending = null
        gaps.removeAll { it.startMs >= nowMs }
        gaps.replaceAll { if (it.endMs > nowMs) it.copy(endMs = nowMs) else it }
        sinceMs = minOf(sinceMs!!, nowMs)
    }

    companion object {
        const val MIN_GAP_MS = 60_000L
        /** The engine checks every 10 s; longer than this without one, and it wasn't running. */
        const val MAX_CHECK_GAP_MS = 60_000L
        /** As long as the graphs mark the gaps for. */
        const val KEEP_MS = 31 * 86_400_000L
    }
}

/** `feed-log.json`: the [FeedTimeline], rewritten in full; it stays small. */
class FeedLogStore(private val paths: FeederPaths, private val log: (String) -> Unit = {}) {
    /**
     * Null if there's none. Throws an IOException if it's there but can't be read (see
     * [readTextIfExists]), so the caller doesn't save over it. One that can't be understood is
     * copied aside.
     */
    fun load(): FeedTimeline? {
        val text = readTextIfExists(paths.feedLogFile) ?: return null
        return runCatching { FeedTimeline.fromJson(JSONObject(text)) }.getOrElse {
            keepUnreadableCopy(paths.feedLogFile)
            log("feed log: ${paths.feedLogFile.name} couldn't be understood; starting afresh")
            null
        }
    }

    fun save(timeline: FeedTimeline) = writeAtomically(paths.feedLogFile, timeline.toJson().toString())
}
