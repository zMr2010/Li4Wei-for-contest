package com.fourthward.game.core

/** World coordinates for the passage network. The player never snaps to a bay or a rail.
 * A forward step is -W, height stays Z. X and Y project onto the same screen axis. */
data class Bay(val x: Int = 0, val y: Int = 0, val forward: Int = 0) {
    operator fun plus(d: Passage) = Bay(x + d.dx, y + d.dy, forward + d.df)
    val center get() = Vec4(x.toDouble(), y.toDouble(), 0.0, -forward.toDouble()) * StoneWorld.SPAN
}

enum class Passage(val mark: Char, val dx: Int, val dy: Int, val df: Int) {
    EAST('X', 1, 0, 0), WEST('x', -1, 0, 0),
    OUT('Y', 0, 1, 0), IN('y', 0, -1, 0),
    FAR('F', 0, 0, 1), NEAR('B', 0, 0, -1);
    val reverse get() = entries[ordinal xor 1]
    val axis get() = ordinal / 2
    val unit = Vec4(dx.toDouble(), dy.toDouble(), 0.0, -df.toDouble())
}

class StoneCourse internal constructor(
    val id: String, val title: String, val arrival: String, val clue: String,
    val exit: Bay, val stones: List<Bay>,
    build: Routes.() -> Unit,
) {
    // Only the passages marked as tracks have channels that a full stone can slide along.
    class Routes {
        internal val paths = linkedMapOf<Bay, MutableSet<Passage>>()
        internal val tracks = mutableSetOf<Pair<Bay, Passage>>()
        fun walk(start: Bay, route: String) = connect(start, route, false)
        fun rail(start: Bay, route: String) = connect(start, route, true)
        private fun connect(start: Bay, route: String, track: Boolean) {
            var bay = start
            for (mark in route) {
                val direction = Passage.entries.single { it.mark == mark }
                val end = bay + direction
                paths.getOrPut(bay) { linkedSetOf() }.add(direction)
                paths.getOrPut(end) { linkedSetOf() }.add(direction.reverse)
                if (track) {
                    tracks.add(bay to direction)
                    tracks.add(end to direction.reverse)
                }
                bay = end
            }
        }
    }

    private val routes = Routes().apply(build)
    val bays: Set<Bay> get() = routes.paths.keys
    fun edges(from: Bay): Set<Passage> = routes.paths[from].orEmpty()
    fun onRail(from: Bay, direction: Passage) = (from to direction) in routes.tracks

    init {
        require(stones.isNotEmpty() && stones.distinct() == stones)
        require(exit in bays && Bay() in bays && exit != Bay())
        require(stones.all { it in bays && it != exit && it != Bay() && edges(it).any { d -> onRail(it, d) } })
        require(edges(exit).none { onRail(exit, it) })
    }

    val goal = Sphere4("goal", exit.center, .84)
    internal val architecture by lazy { StoneWorld.build(this) }
    val initialWorld by lazy { architecture.world(stones.map { it.center }) }
}

object StoneCourses {
    private val start = Bay()
    private val a = Bay(forward = 1)
    private val b = Bay(forward = 2)
    // X/x are opposite in a 0-degree cut, Y/y in a 90-degree cut. F/B work in both.
    val all = listOf(
        StoneCourse("stone-flank", "石门", "走近石门，转动切片，找通往石头侧面的路。",
            "正面没有轨道。同一块石头的其他面呢？",
            Bay(1, 0, 3), listOf(b)) {
            walk(start, "FFFX")
            walk(a, "YFy")
            rail(b, "y")
        },
    )

    fun levels() = all.map { course ->
        TutorialLevel(course.id, course.title, course.arrival, course.clue, course.goal,
            0xffffca5c.toInt(), course.initialWorld, groupId = "stone", groupTitle = "移山",
            stone = course, isTutorial = true)
    }
}
