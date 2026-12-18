package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame

/** A value snapshot for the lower HUD texture. Uppercase circuits are lit, lowercase are dark. */
data class FoldHud(
    val lamps: String,
    val target: String,
    val flips: Int,
    val history: String,
    val message: String,
    val contact: Contact? = null,
) {
    /** The two axes may select different contacts, or only one axis may be wired. */
    data class Contact(val x: String, val y: String, val active: String) {
        val label get() = if (active.isEmpty()) "未接通" else "接通 $active"
    }

    companion object {
        // The full shortest Ω sequence fits on a single line.
        internal const val HISTORY_LIMIT = 15

        fun from(game: FourthwardGame): FoldHud {
            val run = requireNotNull(game.foldRun)
            return FoldHud(
                lamps = buildString {
                    run.puzzle.circuits.forEach { append(if (run.lit(it)) it else it.lowercaseChar()) }
                },
                target = run.puzzle.target,
                flips = run.flips,
                history = run.history.takeLast(HISTORY_LIMIT).joinToString(" "),
                message = game.missionInstruction ?: run.puzzle.clue,
                contact = if (run.nearPad && !run.completed) {
                    val (x, y) = run.puzzle.ports.getValue(run.at)
                    Contact(x, y, run.port)
                } else null,
            )
        }
    }
}
