package com.fourthward.game.core

import com.fourthward.game.core.FoldAction.*
import org.junit.Assert.*
import org.junit.Test

class FoldPuzzleTest {
    private val puzzles = FoldPuzzles.all
    private val controls = mapOf(
        'W' to FORWARD, 'A' to LEFT, 'S' to BACK, 'D' to RIGHT, 'F' to FLIP, 'Q' to TURN,
    )

    // Reference solutions including the new straight entrance to 2-4.
    private val solutions = listOf(
        "WAWWFDDQDFWAQDDSFSAA",
        "WFAWWDFQFDSSAFQFDD",
        "WFAWWFDDSSAFQDSDFAWAWWQAFDSSFSAA",
        "WFAWFSDFQDWFSAQFAWFSDFDWQAFDSQAFAWFSDFQDWFSAQFAWFSDFSSD",
    )

    private fun FoldRun.play(keys: String) {
        for (key in keys) {
            val action = controls.getValue(key)
            assertTrue("${puzzle.id} step ${steps + 1}, $at → $key", act(action))
        }
    }

    private data class Pose(val at: String, val yAxis: Boolean, val bits: Int)
    private fun FoldRun.pose() = Pose(at, yAxis, bits)

    @Test fun stableDefinitionsReproduceTheFourShortestWalkthroughs() {
        assertEquals(listOf("fold-borrow", "fold-bell", "fold-well", "fold-palindrome"), puzzles.map { it.id })
        assertEquals(listOf("借来的门", "钟的背面", "共振井", "回文机"), puzzles.map { it.title })
        for ((i, puzzle) in puzzles.withIndex()) {
            val run = FoldRun(puzzle)
            for ((step, key) in solutions[i].withIndex()) {
                assertEquals(step, run.steps)
                assertEquals(controls.getValue(key), run.nextAction())
                assertTrue(run.act(controls.getValue(key)))
            }
            assertTrue(run.completed)
            assertTrue(run.matches(puzzle.target))
            assertEquals(puzzle.exit, run.at)
            assertEquals(listOf(20, 18, 32, 55)[i], run.steps)
            assertEquals(listOf(3, 5, 6, 15)[i], run.flips)
            assertNull(run.nextAction())
            for (action in controls.values) {
                assertFalse(run.can(action))
                assertNull(run.destination(action))
                assertFalse(run.act(action))
            }
            assertTrue(run.undo())
            assertFalse(run.completed)
            assertTrue(run.act(requireNotNull(run.nextAction())))
            assertTrue(run.completed)
            run.reset()
            assertEquals(Pose(puzzle.start, false, 0), run.pose())
            assertFalse(run.undo())
            assertEquals(0, run.steps)
            assertEquals(0, run.flips)
            assertTrue(run.history.isEmpty())
            run.play(solutions[i])
            assertTrue(run.completed)
        }
    }

    @Test fun visibleAdjacentPadsNeedBridgesAndOnlyAnOpenBridgeAllowsMovement() {
        val run = FoldRun(puzzles.first())
        assertTrue(run.visible("e"))
        assertFalse(run.visible("P"))
        assertEquals("h", run.destination(FORWARD))
        assertNull(run.destination(LEFT))
        assertFalse(run.act(LEFT))
        assertFalse(run.act(FLIP))
        assertFalse(run.undo())
        run.play("WAWW")
        assertFalse(run.act(RIGHT))
        assertEquals("B", run.port)
        run.play("FDD")
        assertEquals("k", run.at)
        assertNull(run.destination(RIGHT))
        run.play("Q")
        assertTrue(run.visible("P"))
        assertFalse(run.visible("u"))
        assertEquals("P", run.destination(RIGHT))
        run.play("D")
        assertFalse(run.act(FORWARD))
        run.play("FWAQDDSSA")
        assertEquals("m", run.at)
        assertFalse(run.act(LEFT)) // Returning with both lamps lit is insufficient.
        assertTrue(run.matches("AB"))
        assertTrue(run.lit('b'))
        assertFalse(run.matches("Ab"))
        run.play("DWFSAA")
        assertTrue(run.completed)
        assertEquals(listOf("B", "A", "B"), run.history)
    }

    @Test fun bellAcceptsEitherOrderAtTheFarTowerButClosingTheOutwardBridgeIsReal() {
        val run = FoldRun(puzzles[1])
        run.play("WFAWWD")
        assertEquals("C", run.port)
        run.play("FAS")
        assertFalse(run.act(BACK))
        run.play("WDQ")
        assertEquals("B", run.port)
        assertEquals("B", run.portAt("T"))
        run.play("FDSSAFQFDD")
        assertTrue(run.completed)
        run.reset()
        run.play("WFAWWDQFQFQDSSAFQFDD")
        assertTrue(run.completed)
        assertEquals(listOf("A", "B", "C", "B", "A"), run.history)
    }

    @Test fun bothOrdersOfRestoringTheWellAreShortestAndPreserveD() {
        val run = FoldRun(puzzles[2])
        run.play("WW")
        assertFalse(run.can(FORWARD)) // Middle bridge requires D even if the other gates open.
        for ((suffix, pair) in listOf(
            "WWQAFDSSFSAA" to listOf("BC", "AB"),
            "FQWWAFDSSSAA" to listOf("AB", "BC"),
        )) {
            run.reset()
            run.play("WFAWWFDDSSAFQDSDFAWA")
            assertEquals(Pose("T", true, 14), run.pose())
            assertTrue(run.matches("aBCD"))
            run.play(suffix)
            assertTrue(run.completed)
            assertTrue(run.matches("ABcD"))
            assertEquals(32, run.steps)
            assertEquals(6, run.flips)
            assertEquals(pair, run.history.takeLast(2))
        }
    }

    @Test fun palindromeRequiresTheActiveFaceAndOnlyChangesCInEachSevenFlipSequence() {
        val run = FoldRun(puzzles[3])
        run.play("WQ")
        assertEquals("", run.port)
        assertFalse(run.act(FLIP))
        assertNull(run.destination(RIGHT))
        run.play("QFAWFSDFQDW")
        assertEquals("C", run.port)
        run.play("Q")
        assertFalse(run.act(FLIP))
        run.play("QFSAQFAWFSDF")
        assertTrue(run.matches("abCd"))
        run.play("DWQAFDSQA")
        assertTrue(run.matches("abCD")) // D does not block returning along the C-only gate.
        run.play("FAWFSDFQDWFSAQFAWFSDFSSD")
        val seven = listOf("AB", "BC", "AB", "C", "AB", "BC", "AB")
        assertEquals(seven + "D" + seven, run.history)
        assertTrue(run.completed)
        assertTrue(run.matches("abcD"))
    }

    @Test fun undoRestoresFullHistoryBeyondFifteenAndLeavesOtherRunsUntouched() {
        val run = FoldRun(puzzles[1])
        val other = FoldRun(run.puzzle)
        run.play("WFQ" + "F".repeat(15))
        assertEquals(16, run.flips)
        assertEquals(List(15) { "B" }, run.history)
        assertTrue(run.undo())
        assertEquals(listOf("A") + List(14) { "B" }, run.history)
        repeat(14) { assertTrue(run.undo()) }
        assertEquals(Pose("T", true, 1), run.pose())
        assertTrue(run.undo())
        assertEquals(Pose("T", false, 1), run.pose())
        run.play("AWWDFQFDSSAFQFDD")
        assertTrue(run.completed)
        assertEquals(18, run.steps)
        assertEquals(Pose("s", false, 0), other.pose())
        assertFalse(other.undo())
    }

    @Test fun everyReachableStateHasAShortestRecoveryWithoutUndoOrRestart() {
        for ((i, puzzle) in puzzles.withIndex()) {
            val run = FoldRun(puzzle)
            val start = run.pose()
            val paths = mutableMapOf(start to "")
            val queue = ArrayDeque<Pose>()
            queue.addLast(start)
            val edges = mutableMapOf<Pose, MutableMap<FoldAction, Pose>>()
            val winners = mutableSetOf<Pose>()
            val hints = mutableMapOf<Pose, FoldAction?>()
            while (queue.isNotEmpty()) {
                val src = queue.removeFirst()
                run.reset()
                run.play(paths.getValue(src))
                if (run.completed) winners.add(src)
                hints[src] = run.nextAction()
                val out = mutableMapOf<FoldAction, Pose>()
                edges[src] = out
                for ((key, action) in controls) {
                    val allowed = run.can(action)
                    assertEquals(allowed, run.act(action))
                    if (allowed) {
                        val dst = run.pose()
                        out[action] = dst
                        if (dst !in paths) {
                            paths[dst] = paths.getValue(src) + key
                            queue.addLast(dst)
                        }
                        assertTrue(run.undo())
                    }
                    assertEquals(src, run.pose())
                    assertEquals(paths.getValue(src).length, run.steps)
                }
            }
            assertEquals(listOf(93, 161, 173, 157)[i], paths.size)
            assertEquals(1, winners.size)
            assertEquals(solutions[i], paths.getValue(winners.single()))
            assertEquals(puzzle.nodes.keys, paths.keys.map { it.at }.toSet())
            // Reverse distances are independent of the game's forward hint search.
            val distance = mutableMapOf(winners.single() to 0)
            queue.addLast(winners.single())
            while (queue.isNotEmpty()) {
                val dst = queue.removeFirst()
                for ((src, out) in edges) {
                    if (src !in distance && dst in out.values) {
                        distance[src] = distance.getValue(dst) + 1
                        queue.addLast(src)
                    }
                }
            }
            assertEquals(paths.keys, distance.keys)
            for ((src, hint) in hints) {
                if (src in winners) {
                    assertNull(hint)
                } else {
                    val dst = edges.getValue(src).getValue(requireNotNull(hint))
                    assertEquals(distance.getValue(src) - 1, distance.getValue(dst))
                }
            }
        }
    }
}

/** A reversible cursor for exhaustively traversing the hint graph in tests only. */
private class FoldRun(val puzzle: FoldPuzzle) {
    private val route = FoldRoute(puzzle)
    private val initial = FoldRoute.State(puzzle.start, false, 0)
    private val trail = mutableListOf(initial)
    private val toggles = mutableListOf<String>()
    private val current get() = trail.last()

    val at: String get() = current.at
    val yAxis: Boolean get() = current.yAxis
    val bits: Int get() = current.bits
    val steps: Int get() = trail.lastIndex
    val flips: Int get() = toggles.size
    val completed: Boolean get() = route.won(current)
    val port: String get() = portAt(at)
    val history: List<String> get() = toggles.takeLast(15)

    fun visible(id: String): Boolean {
        val p = puzzle.nodes.getValue(at)
        val q = puzzle.nodes[id] ?: return false
        return if (yAxis) p.x == q.x else p.y == q.y
    }

    fun lit(c: Char): Boolean = puzzle.lit(bits, c)
    fun matches(rule: String): Boolean = puzzle.matches(bits, rule)
    fun portAt(id: String): String = route.portAt(id, yAxis)
    fun destination(action: FoldAction): String? = if (completed) null else route.destination(current, action)
    fun can(action: FoldAction) = !completed && route.advance(current, action) != null
    fun nextAction(): FoldAction? = route.nextAction(at, yAxis, bits)

    fun undo(): Boolean {
        if (steps == 0) return false
        val removed = trail.removeAt(trail.lastIndex)
        if (removed.bits != bits) toggles.removeAt(toggles.lastIndex)
        return true
    }

    fun act(action: FoldAction): Boolean {
        if (completed) return false
        val next = route.advance(current, action) ?: return false
        if (action == FoldAction.FLIP) toggles.add(port)
        trail.add(next)
        return true
    }

    fun reset() {
        trail.clear()
        trail.add(initial)
        toggles.clear()
    }
}

// Reference graph retained only for checking reachability and shortest solutions.
internal enum class FoldAction { LEFT, RIGHT, FORWARD, BACK, TURN, FLIP }

/** Find the first doorway, turn or contact to suggest from the player's actual room. */
internal class FoldRoute(private val puzzle: FoldPuzzle) {
    data class State(val at: String, val yAxis: Boolean, val bits: Int)
    private val suggestions = mutableMapOf<State, FoldAction?>()

    fun won(s: State) = s.at == puzzle.exit && puzzle.matches(s.bits, puzzle.target)

    fun portAt(id: String, y: Boolean): String {
        val faces = puzzle.ports[id] ?: return ""
        return if (y) faces.second else faces.first
    }

    fun destination(s: State, action: FoldAction): String? {
        val p = puzzle.nodes.getValue(s.at)
        for (link in puzzle.paths) {
            val id = when (s.at) {
                link.a -> link.b
                link.b -> link.a
                else -> continue
            }
            val q = puzzle.nodes.getValue(id)
            // Unit links guarantee that moving along one coordinate preserves both others.
            val aligned = when (action) {
                FoldAction.FORWARD -> q.w < p.w
                FoldAction.BACK -> q.w > p.w
                FoldAction.LEFT -> if (s.yAxis) q.y < p.y else q.x < p.x
                FoldAction.RIGHT -> if (s.yAxis) q.y > p.y else q.x > p.x
                else -> return null
            }
            if (aligned && puzzle.matches(s.bits, link.rule)) return id
        }
        return null
    }

    fun advance(s: State, action: FoldAction): State? = when (action) {
        FoldAction.TURN -> s.copy(yAxis = !s.yAxis)
        FoldAction.FLIP -> {
            val face = portAt(s.at, s.yAxis)
            if (face.isEmpty()) null else s.copy(bits = puzzle.toggle(s.bits, face))
        }
        else -> destination(s, action)?.let { s.copy(at = it) }
    }

    fun nextAction(at: String, yAxis: Boolean, bits: Int): FoldAction? {
        val start = State(at, yAxis, bits)
        if (won(start)) return null
        if (start !in suggestions) suggestions[start] = shortestFirstStep(start)
        return suggestions[start]
    }

    private fun shortestFirstStep(start: State): FoldAction? {
        val queue = ArrayDeque<State>()
        val first = mutableMapOf<State, FoldAction?>(start to null)
        queue.addLast(start)
        while (queue.isNotEmpty()) {
            val s = queue.removeFirst()
            for (action in searchOrder) {
                val next = advance(s, action) ?: continue
                if (next in first) continue
                val move = first.getValue(s) ?: action
                if (won(next)) return move
                first[next] = move
                queue.addLast(next)
            }
        }
        return null
    }

    private companion object {
        val searchOrder = listOf(
            FoldAction.FORWARD, FoldAction.LEFT, FoldAction.BACK, FoldAction.RIGHT,
            FoldAction.FLIP, FoldAction.TURN,
        )
    }
}
