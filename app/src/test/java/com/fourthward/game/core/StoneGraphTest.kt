package com.fourthward.game.core

import org.junit.Assert.*
import org.junit.Test

/** Independent of the hint solver. Search all positions and labelled stone placements,
 * including the wrong turns, then replay each state's route against the contact code. */
class StoneGraphTest {
    private data class State(val feet: Bay, val stones: List<Bay>)
    private data class Edge(val from: State, val to: State, val direction: Passage) {
        val push get() = from.stones != to.stones
    }

    private fun graph(course: StoneCourse): Map<State, List<Edge>> {
        val start = State(Bay(), course.stones)
        val queue = ArrayDeque(listOf(start))
        val seen = mutableSetOf(start)
        val graph = mutableMapOf<State, List<Edge>>()
        while (queue.isNotEmpty()) {
            val s = queue.removeFirst()
            graph[s] = if (s.feet == course.exit) emptyList() else course.edges(s.feet).mapNotNull { dir ->
                val at = s.feet + dir
                val blocks = s.stones.toMutableList()
                val i = blocks.indexOf(at)
                if (i != -1) {
                    val next = at + dir
                    if (next in blocks || !course.onRail(at, dir)) return@mapNotNull null
                    blocks[i] = next
                }
                val successor = State(at, blocks)
                if (seen.add(successor)) queue.addLast(successor)
                Edge(s, successor, dir)
            }
        }
        return graph
    }

    private fun distance(graph: Map<State, List<Edge>>, exit: Bay, cost: (Edge) -> Int?): Map<State, Int> {
        val reversed = graph.values.flatten().groupBy { it.to }
        val result = graph.keys.filter { it.feet == exit }.associateWith { 0 }.toMutableMap()
        val q = ArrayDeque(result.keys)
        while (q.isNotEmpty()) {
            val s = q.removeFirst()
            for (edge in reversed[s].orEmpty()) {
                val delta = cost(edge) ?: continue
                val score = result.getValue(s) + delta
                if ((result[edge.from] ?: Int.MAX_VALUE) <= score) continue
                result[edge.from] = score
                if (delta == 0) q.addFirst(edge.from) else q.addLast(edge.from)
            }
        }
        return result
    }

    @Test fun everyBranchHasAnExitAndEverySolutionRequiresEachHorizontalAxisAndMovingStone() {
        for (course in StoneCourses.all) {
            val moves = graph(course)
            val start = State(Bay(), course.stones)
            val walk = distance(moves, course.exit) { 1 }
            val push = distance(moves, course.exit) { if (it.push) 1 else 0 }
            assertEquals(course.id, 11, moves.size)
            assertEquals(course.id, moves.keys, walk.keys)
            assertEquals(course.id, 6, walk.getValue(start))
            assertEquals(course.id, 1, push.getValue(start))
            for (axis in 0..2) {
                val reduced = distance(moves, course.exit) { if (it.direction.axis == axis) null else 1 }
                assertFalse("${course.id} can skip axis $axis", start in reduced)
            }
        }
    }

    @Test fun hintsLeadOutFromEveryReachablePlacementAndContactMatchesThePlan() {
        for (course in StoneCourses.all) {
            val moves = graph(course)
            val walk = distance(moves, course.exit) { 1 }
            val routes = mutableMapOf(State(Bay(), course.stones) to emptyList<Edge>())
            for ((state, edges) in moves) {
                val path = routes.getValue(state)
                for (edge in edges) routes.putIfAbsent(edge.to, if (edge.push) path + edge else path)
                val run = StoneRun(course)
                for (edge in path) {
                    val center = edge.to.feet.center
                    val n = edge.direction.unit
                    assertTrue(run.contact(center - n * 1.78, center - n * 1.74, .22))
                    repeat(8) { run.advance(.1) }
                }
                assertEquals(state.stones, run.stones)
                val hint = run.next(state.feet)
                if (state.feet == course.exit) {
                    assertNull(hint)
                    continue
                }
                val next = edges.single { it.direction == hint }
                assertEquals(walk.getValue(state) - 1, walk.getValue(next.to))
                for (d in course.edges(state.feet)) {
                    val dest = state.feet + d
                    if (dest in run.stones) {
                        assertEquals(edges.any { it.direction == d }, run.face(dest, d) == StoneRun.Face.FREE)
                    }
                }
            }
        }
    }
}
