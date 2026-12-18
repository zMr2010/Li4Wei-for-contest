package com.fourthward.game.vr

import com.fourthward.game.core.Vec3

/** A cold launch may resume the film, never the welcome voice or an obsolete Android state. */
internal class OpeningProgress(private var savedMs: Int, private val save: (Int) -> Unit) {
    fun record(positionMs: Int, force: Boolean = false) {
        val ms = positionMs.coerceAtMost(LAST_SEEK_MS)
        if (ms <= savedMs || !force && ms - savedMs < 2_000) return
        savedMs = ms
        save(ms)
    }

    companion object {
        // Leave one second of the 90-second film so the decoder can deliver a frame before EOF.
        private const val LAST_SEEK_MS = 89_000

        fun start(firstVisit: Boolean, phase: String?, restoredMs: Int, stored: Any?): Int = when {
            OpeningSequence.Phase.entries.any { it.name == phase && it.voice != null } -> restoredMs.coerceAtLeast(0)
            !firstVisit || phase == "DONE" -> 0
            else -> maxOf(restoredMs, (stored as? Int)?.takeIf { it in 0..90_000 } ?: 0)
                .coerceIn(0, LAST_SEEK_MS)
        }
    }
}

/** One launch, including interruptions for calibration, the system menu and tracking loss. */
internal class OpeningSequence(
    private val firstVisit: Boolean,
    restored: String? = null,
    private val heroAtLaunch: Boolean = false,
) {
    enum class Phase(val voice: String? = null) {
        WAITING, FADE, FILM, ARRIVAL("arrival.m4a"), RETURN("return.m4a"),
        HERO_RETURN("hero_return.m4a"), VICTORY("hero_victory.m4a"), DONE
    }

    private val resume = Phase.entries.firstOrNull { it.name == restored }
    var phase = if (resume == Phase.DONE) Phase.DONE else Phase.WAITING
        private set
    private var elapsed = 0.0
    var watched = false
        private set

    val inCinema get() = phase == Phase.FADE || phase == Phase.FILM
    val checkpoint get() = if (phase == Phase.WAITING) resume ?: phase else phase
    val opacity get() = when (phase) {
        Phase.FADE -> smooth(elapsed / 1.35)
        Phase.FILM -> 1f
        else -> -1f
    }
    val sceneFade get() = if (phase == Phase.ARRIVAL && watched) 1f - smooth(elapsed / .85) else 0f

    /** The last new clear can arrive while the launch greeting is still playing. */
    fun celebrate() {
        elapsed = 0.0
        phase = Phase.VICTORY
    }

    /** A missing or failed movie must never count as viewed, nor strand the player in the dark. */
    fun tick(seconds: Double, ready: Boolean, status: OpeningStatus) {
        if (!ready || phase == Phase.DONE) return
        elapsed += seconds.coerceIn(0.0, .1)
        val finished = status == OpeningStatus.COMPLETED || status == OpeningStatus.ERROR
        val next = when (phase) {
            Phase.WAITING -> when {
                resume?.voice != null -> resume
                heroAtLaunch -> Phase.HERO_RETURN
                firstVisit -> Phase.FADE
                else -> Phase.RETURN
            }
            Phase.FADE -> if (elapsed >= 1.35) Phase.FILM else return
            Phase.FILM -> {
                if (!finished) return
                watched = status == OpeningStatus.COMPLETED
                Phase.ARRIVAL
            }
            Phase.ARRIVAL, Phase.RETURN, Phase.HERO_RETURN, Phase.VICTORY -> if (finished) Phase.DONE else return
            Phase.DONE -> return
        }
        elapsed = 0.0
        phase = next
    }

    private fun smooth(ratio: Double): Float {
        val t = ratio.coerceIn(0.0, 1.0)
        return (t * t * (3.0 - 2.0 * t)).toFloat()
    }

    companion object {
        /** Old installations already had a startup flag. A pending first visit overrides it. */
        fun firstVisit(watched: Boolean?, previousLaunch: Boolean) = !(watched ?: previousLaunch)

        // A fixed, level 16:9 screen spanning 66° at 3 m. Looking down to finish a stroke
        // must not pin the screen to the floor or make it follow every head movement.
        fun screen(head: VrTrackingMath.Pose): FloatArray {
            val right = VrTrackingMath.horizontalRight(head) ?: Vec3(1.0, 0.0, 0.0)
            val back = Vec3(-right.z, 0.0, right.x)
            val center = head.position - back * 3.0 - Vec3(0.0, .10, 0.0)
            val width = 3.90f
            return floatArrayOf(
                right.x.toFloat() * width, 0f, right.z.toFloat() * width, 0f,
                0f, width * 9 / 16, 0f, 0f,
                back.x.toFloat(), 0f, back.z.toFloat(), 0f,
                center.x.toFloat(), center.y.toFloat(), center.z.toFloat(), 1f,
            )
        }
    }
}
