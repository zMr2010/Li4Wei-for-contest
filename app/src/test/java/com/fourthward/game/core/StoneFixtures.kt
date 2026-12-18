package com.fourthward.game.core

/** Minimal straight tracks exercise motion and contact independently of the shipped course. */
internal fun testTrack(jammed: Boolean = false): StoneCourse {
    val first = Bay(forward = 1)
    val second = Bay(forward = 2)
    val stones = if (jammed) listOf(first, second) else listOf(first)
    return StoneCourse("fixture", "Track", "", "", Bay(1, 0, 1), stones) {
        walk(first, "X")
        walk(Bay(), "F")
        rail(first, "F")
    }
}

internal fun trackLevel() = StoneCourses.levels().single().let { level ->
    val track = testTrack()
    level.copy(id = track.id, stone = track, world = track.initialWorld, goal = track.goal)
}
