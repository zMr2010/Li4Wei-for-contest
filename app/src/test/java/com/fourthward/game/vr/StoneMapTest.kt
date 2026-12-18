package com.fourthward.game.vr

import com.fourthward.game.core.*
import kotlin.math.PI
import org.junit.Assert.*
import org.junit.Test

class StoneMapTest {
    private val ahead = Vec3(.0, .0, -1.0)
    private fun map(game: FourthwardGame, view: Vec3 = ahead) = StoneMap.from(game, view, "3")
    private fun key(bay: Bay) = listOf(bay.x, bay.y, bay.forward).joinToString(",")

    @Test fun everyWalkableBayShowsOnlyRealDoorsRailsAndStonesInItsTwoSlices() {
        for (level in StoneCourses.levels()) {
            val course = checkNotNull(level.stone)
            for (here in course.bays - course.stones.toSet()) {
                val game = FourthwardGame(listOf(level.copy(start = here.center)))
                val state = map(game)
                assertTrue(state.stone)
                assertEquals(state.xw.player.point.y, state.yw.player.point.y, .25f)
                for (layer in listOf(state.xw, state.yw)) {
                    fun fixed(b: Bay) = if (layer.yAxis) b.x else b.y
                    val visible = course.bays.filter { fixed(it) == fixed(here) }
                    assertEquals(fixed(here), layer.fixed)
                    assertEquals(visible.map(::key).toSet(), layer.rooms.keys)
                    assertEquals(visible.size, layer.rooms.values.map { it.point }.distinct().size)
                    assertEquals(key(here), layer.rooms.values.single { it.occupied }.id)
                    val expected = mutableSetOf<Pair<Set<String>, Boolean>>()
                    for (bay in visible) {
                        val room = layer.rooms.getValue(key(bay))
                        assertTrue(room.point.y in 84f..315f)
                        assertTrue(room.point.x in if (layer.yAxis) 308f..586f else 14f..292f)
                        assertEquals(bay == Bay(), room.start)
                        assertEquals(bay == course.exit, room.exit)
                        assertEquals(course.edges(bay).any { bay + it !in visible }, room.crossLayer)
                        for (edge in course.edges(bay)) if (bay + edge in visible) {
                            expected += setOf(key(bay), key(bay + edge)) to course.onRail(bay, edge)
                        }
                    }
                    assertEquals(expected.size, layer.passages.size)
                    assertEquals(expected, layer.passages.map { setOf(it.a, it.b) to it.rail }.toSet())
                    assertEquals(course.stones.filter { it in visible }.size, layer.blocks.size)
                    for (block in layer.blocks) {
                        val bay = course.stones[block.number - 1]
                        assertEquals(layer.rooms.getValue(key(bay)).point, block.point)
                        assertFalse(block.moving)
                    }
                }
                assertEquals(.0, (here.center - game.playerFootWorld()).length(), 1e-8)
                assertEquals(0, game.stoneRun!!.pushes)
                assertEquals(0, game.hintTier)
            }
        }
    }

    @Test fun mapsStayAlignedThroughMirrorsObliqueViewsAndLookingStraightDown() {
        val level = StoneCourses.levels().last()
        val right = Vec3(1.0, .0, .0)
        val start = map(FourthwardGame(listOf(level)))
        for (degrees in listOf(0, 45, 90, 135, 180, 225, 270, 315)) {
            val g = FourthwardGame(listOf(level.copy(startAngleRadians = Math.toRadians(degrees.toDouble()))))
            val m = map(g, right)
            assertEquals(degrees, m.angle)
            assertEquals(degrees % 180 == 0, m.xw.current)
            assertEquals(degrees % 180 == 90, m.yw.current)
            assertEquals(start.xw.rooms, m.xw.rooms)
            assertEquals(start.yw.rooms, m.yw.rooms)
            assertEquals(when (degrees) { 90, 270 -> null; 135, 180, 225 -> 270; else -> 90 }, m.xw.player.bearing)
            assertEquals(when (degrees) { 0, 180 -> null; 225, 270, 315 -> 270; else -> 90 }, m.yw.player.bearing)
            val down = map(g, Vec3(.0, -1.0, .0))
            assertNull(down.xw.player.bearing)
            assertNull(down.yw.player.bearing)
        }
    }

    @Test fun movingStoneFollowsTheEasedWorldPositionFreezesAndRestarts() {
        val game = FourthwardGame(listOf(trackLevel()))
        val first = map(game)
        val source = first.xw.blocks.single().point
        val destination = first.xw.rooms.getValue("0,0,2").point
        game.movePlanar(ahead * 1.9)
        val run = checkNotNull(game.stoneRun)
        assertEquals(1, run.pushes)
        repeat(7) {
            assertTrue(game.advanceStones(.1))
            val m = map(game)
            val moving = m.xw.blocks.single()
            assertTrue(moving.moving)
            val w = checkNotNull(run.slide).center.w / -StoneWorld.SPAN
            assertEquals(source.y + (w - 1.0) * (destination.y - source.y), moving.point.y.toDouble(), .0001)
            assertEquals(moving.point.y, m.yw.blocks.single().point.y, .001f)
            assertFalse(game.advanceStones(3.0, active = false))
            assertEquals(m, map(game))
        }
        assertTrue(game.advanceStones(.1))
        assertEquals(FoldMap.Block(1, destination, false), map(game).xw.blocks.single())
        game.restartLevel()
        assertEquals(first, map(game))
    }

    @Test fun walkingAroundTheStoneChangesTheFixedLayerWithoutLeavingAGhost() {
        val game = FourthwardGame(StoneCourses.levels())
        game.movePlanar(ahead * 3.2)
        game.rotate(PI / 2)
        game.movePlanar(Vec3(3.2, .0, .0))
        game.movePlanar(ahead * 3.2)
        val side = map(game)
        assertEquals(1, side.xw.fixed)
        assertTrue(side.xw.blocks.isEmpty())
        assertEquals(1, side.yw.blocks.size)
        game.movePlanar(Vec3(-1.84, .0, .0))
        repeat(8) { game.advanceStones(.1) }
        val after = map(game)
        assertTrue(after.xw.blocks.isEmpty())
        assertEquals(after.yw.rooms.getValue("0,-1,2").point, after.yw.blocks.single().point)
        game.movePlanar(Vec3(-game.playerFootWorld().y, .0, .0))
        assertEquals(0, map(game).xw.fixed)
        assertTrue(map(game).xw.blocks.isEmpty())
        assertEquals(1, game.stoneRun!!.pushes)
    }
}
