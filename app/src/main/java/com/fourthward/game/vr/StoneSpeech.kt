package com.fourthward.game.vr

import com.fourthward.game.core.StoneRun

/**
 * One voice for the current situation. Poll only while playing so a paused menu,
 * lost focus or a lost pose cannot consume a prompt. Never queue intermediate rooms.
 */
internal class StoneSpeech {
    sealed interface Action {
        data class Play(val clip: String) : Action
        object Stop : Action
    }

    private var owner: StoneRun? = null
    private var tier = 0
    private var active: String? = null
    private var candidate: String? = null
    private var stable = 0.0
    private var lastSpoken: String? = null
    private val automatic = mutableSetOf<String>()

    fun reset() {
        owner = null
        active = null
        candidate = null
        stable = 0.0
        tier = 0
        lastSpoken = null
        automatic.clear()
    }

    fun update(run: StoneRun, hintTier: Int, clip: String?, dt: Double, finished: String?): Action? {
        if (owner !== run) {
            reset()
            owner = run
        }
        if (active == finished) active = null
        val changed = tier != hintTier
        if (changed) {
            tier = hintTier
            lastSpoken = null
        }
        if (candidate != clip || changed) {
            candidate = clip
            stable = 0.0
        }
        stable += dt.coerceIn(0.0, .1)
        val cancel = changed && active != null
        if (clip == null || clip == lastSpoken || tier == 0 && clip in automatic) {
            if (!cancel) return null
            active = null
            return Action.Stop
        }

        // A deliberate hint or completion replaces the old instruction right away.
        // Continuously changing head-relative advice must settle before it can interrupt.
        val immediate = changed || clip == DONE
        if (!immediate) {
            if (tier >= 2) {
                if (stable < .32) return null
            } else if (active != null || stable < .12 && !clip.endsWith("_enter")) return null
        }
        if (tier == 0) automatic += clip
        lastSpoken = clip
        active = clip
        return Action.Play(clip)
    }

    companion object {
        const val DONE = "stone_done"
    }
}
