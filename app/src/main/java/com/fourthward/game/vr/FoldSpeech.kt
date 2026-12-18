package com.fourthward.game.vr

import com.fourthward.game.core.FoldPrompt

/** One per game launch. A restart discards the pending sentence, never the heard set. */
internal class FoldSpeech {
    private val heard = mutableSetOf<String>()
    private var current: FoldPrompt? = null
    private var requested: FoldPrompt? = null
    private val failed = mutableSetOf<FoldPrompt>()

    fun leaveLevel() {
        current = null
        requested = null
        failed.clear()
    }

    /** MediaPlayer calls back on the main thread. A cancelled prepare is still unheard. */
    @Synchronized fun started(prompt: FoldPrompt) {
        heard.add(prompt.line)
    }

    /** A fast flip can beat MediaPlayer preparation. Finish started lines, but never
     * start a stale switch order after success. A cancelled order remains unheard. */
    @Synchronized fun cancelPendingSwitch(): Boolean {
        val pending = requested ?: return false
        if (pending.rule == null || pending.line in heard) return false
        requested = null
        return true
    }

    /** Finish a sentence before speaking the latest visible cue. Do not build up a queue
     * of directions for rooms already passed. Only the final recap takes priority. */
    @Synchronized fun next(prompt: FoldPrompt, finishedClip: String?, recap: Boolean = false): FoldPrompt? {
        if (current !== prompt) {
            current = prompt
            failed.clear()
        }
        requested?.let { playing ->
            if (finishedClip == playing.clip) {
                if (playing.line !in heard) failed.add(playing)
            } else if (!recap || playing === prompt) return null
            requested = null
        }
        val next = if (prompt.line !in heard && prompt !in failed) prompt else prompt.rule ?: return null
        if (next in failed || next.line in heard) return null
        requested = next
        return next
    }
}
