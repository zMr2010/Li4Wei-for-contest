package com.fourthward.game.vr

import com.fourthward.game.core.FoldExploration
import com.fourthward.game.core.FourthwardGame

/** Brief eye-level directions. The complete message remains on the look-down card. */
internal class FoldCaption {
    private var run: FoldExploration? = null
    private var message: String? = null
    private var remaining = 0.0

    fun update(game: FourthwardGame, dt: Double, visible: Boolean): String? {
        val attempt = game.foldRun ?: return null
        val line = game.missionInstruction
        if (attempt !== run || line != message) {
            run = attempt
            message = line
            remaining = 6.0
        }
        if (!visible || remaining <= 1e-9) return null
        remaining -= dt.coerceIn(0.0, .1)
        return line
    }
}
