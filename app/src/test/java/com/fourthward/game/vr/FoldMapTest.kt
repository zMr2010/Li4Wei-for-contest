package com.fourthward.game.vr

import com.fourthward.game.core.FoldPuzzles
import com.fourthward.game.core.FoldWorld
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.LevelProgress
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class FoldMapTest {
    private val levels = TutorialLevels.all()
    private val forward = Vec3(0.0, 0.0, -1.0)

    private fun game(id: String = "fold-borrow", at: String = "s", angle: Double = 0.0): FourthwardGame {
        val level = levels.single { it.id == id }
        val start = FoldWorld.center(checkNotNull(level.fold), at)
        return FourthwardGame(listOf(level.copy(start = start, startAngleRadians = angle)), LevelProgress(listOf(id)))
    }

    @Test fun mapIsOnlyAvailableInTheFoldBuilding() {
        assertNull(FoldMap.from(FourthwardGame(), forward))
        val map = checkNotNull(FoldMap.from(game(), forward, "2-4"))
        assertEquals("2-4  借来的门", map.title)
        assertTrue(map.xw.current)
        assertFalse(map.yw.current)
        assertEquals(0, map.xw.fixed)
        assertEquals(-1, map.yw.fixed)
        assertTrue(map.xw.rooms.getValue("s").start)
        assertTrue(map.xw.rooms.getValue("e").exit)
        assertFalse("P" in map.xw.rooms)
        assertFalse("e" in map.yw.rooms)
        assertEquals(0, map.xw.player.bearing)
    }

    @Test fun lookingDownOnlyCropsTheFooterAndKeepsBothPlansRegistered() {
        for (puzzle in FoldPuzzles.all) for (angle in listOf(0.0, PI / 4, PI / 2)) {
            val game = game(puzzle.id, puzzle.ports.keys.first(), angle)
            val full = requireNotNull(FoldMap.from(game, forward))
            val glance = requireNotNull(FoldMap.from(game, forward, compact = true))
            assertEquals(full.copy(compact = true), glance)
            assertTrue(glance.visibleHeightDp < full.visibleHeightDp)
            for (layer in listOf(glance.xw, glance.yw)) {
                assertTrue(layer.rooms.values.all { it.point.y + 23 < glance.visibleHeightDp })
            }
            val original = VrPanelState(layout = FoldMapPanel.layout, foldMap = full)
            val lowered = original.copy(foldMap = glance)
            assertTrue(lowered.onlyMapChanged(original))
            assertTrue(original.onlyMapChanged(lowered))
        }
    }

    @Test fun aDirectionalStationUsesTheActualContactToleranceNotTheMapsRoundedProjection() {
        for (axis in listOf(0, 90, 180, 270)) for (offset in listOf(-18.1, -18.0, 0.0, 10.0, 18.0, 18.1)) {
            val game = game("fold-bell", "T", Math.toRadians(axis + offset))
            val contact = requireNotNull(FoldHud.from(game).contact)
            val wire = if (axis % 180 == 0) "A" else "B"
            val aligned = abs(offset) <= 18.0
            assertEquals(if (aligned) wire else "", contact.active)
            assertEquals(if (aligned) "接通 $wire" else "未接通", contact.label)
            val arcs = SliceDial.arcs(contact)
            assertEquals(4, arcs.size)
            assertEquals(SliceDial.Arc(axis - 18f, 36f, aligned), arcs[axis / 90])
            assertEquals(if (aligned) 2 else 0, arcs.count { it.connected })
            if (offset != 0.0) {
                val map = requireNotNull(FoldMap.from(game, forward))
                assertFalse(map.xw.current || map.yw.current)
            }
        }
    }

    @Test fun dialMarksOnlyWiredFacesAndClearsOnLeavingTheStation() {
        fun dial(id: String, room: String, angle: Double) =
            requireNotNull(FoldHud.from(game(id, room, angle)).contact)
        val central = dial("fold-palindrome", "T", PI / 2)
        assertEquals("未接通", central.label)
        assertEquals(listOf(-18f, 162f), SliceDial.arcs(central).map { it.start })
        val far = dial("fold-palindrome", "C", PI * 1.5)
        assertEquals("接通 C", far.label)
        assertEquals(listOf(72f, 252f), SliceDial.arcs(far).map { it.start })
        val shared = dial("fold-well", "T", PI / 4)
        assertEquals("接通 AB", shared.label)
        assertEquals(listOf(SliceDial.Arc(0f, 360f, true)), SliceDial.arcs(shared))
        val game = game("fold-bell", "T")
        assertNotNull(FoldHud.from(game).contact)
        assertFalse(game.movePlanar(Vec3(0.0, 0.0, 1.0)).blocked)
        assertNull(FoldHud.from(game).contact)
    }

    @Test fun onlyMapMotionCanReuseTheRestOfTheUploadedAtlas() {
        val game = game()
        val panel = VrPanelState(layout = FoldMapPanel.layout, foldMap = FoldMap.from(game, forward))
        val moved = panel.copy(foldMap = FoldMap.from(game, Vec3(1.0, 0.0, 0.0)))
        assertTrue(moved.onlyMapChanged(panel))
        assertFalse(moved.onlyMapChanged(null))
        assertFalse(moved.onlyMapChanged(moved))
        assertFalse(moved.onlyMapChanged(panel.copy(foldMap = null)))
        assertFalse(moved.copy(theme = com.fourthward.game.core.UiThemeMode.DARK).onlyMapChanged(panel))
        assertFalse(moved.copy(controllerMode = true).onlyMapChanged(panel))
        assertEquals(0, VrUiAtlas.panel.x)
        assertEquals(FoldMap.HEIGHT_DP, FoldMapPanel.layout.heightDp)
        assertTrue(FoldMapPanel.layout.buttons.isEmpty())
    }

    @Test fun everyLayerIsAnInducedPlanWithNoStackedRoomsOrInventedDoors() {
        for (puzzle in FoldPuzzles.all) for ((id, room) in puzzle.nodes) {
            val map = checkNotNull(FoldMap.from(game(puzzle.id, id), forward))
            for (layer in listOf(map.xw, map.yw)) {
                val keys = puzzle.nodes.filterValues { if (layer.yAxis) it.x == room.x else it.y == room.y }.keys
                assertEquals(keys, layer.rooms.keys)
                assertEquals(keys.size, layer.rooms.values.map { it.point }.toSet().size)
                assertEquals(id, layer.rooms.values.single { it.occupied }.id)
                val player = layer.player.point
                assertEquals(layer.rooms.getValue(id).point, player)
                val inPlane = puzzle.paths.filter { it.a in keys && it.b in keys }
                assertEquals(inPlane.map { it.a to it.b }, layer.passages.map { it.a to it.b })
                for ((key, cell) in layer.rooms) {
                    val crosses = puzzle.paths.any {
                        (it.a == key && it.b !in keys) || (it.b == key && it.a !in keys)
                    }
                    assertEquals(crosses, cell.crossLayer)
                    assertTrue(cell.point.y in 103f..296f)
                    assertTrue(if (layer.yAxis) cell.point.x in 327f..567f else cell.point.x in 33f..273f)
                    if (cell.occupied) assertTrue(abs(cell.labelOffset(player)) >= 13f)
                }
            }
        }
    }

    @Test fun markerFollowsTheFeetBetweenCentresAndTheLayerChangesOnlyAcrossTheDoor() {
        val game = game()
        fun snapshot() = checkNotNull(FoldMap.from(game, forward))
        val start = snapshot()
        val first = start.xw.rooms.getValue("s").point
        val next = start.xw.rooms.getValue("h").point
        assertTrue(next.y < first.y)
        assertFalse(game.movePlanar(Vec3(0.0, 0.0, -FoldWorld.SPACING * .25)).blocked)
        val moving = snapshot()
        assertEquals(first.y + (next.y - first.y) * .25f, moving.xw.player.point.y, .25f)
        assertEquals(moving.xw.player.point.y, moving.yw.player.point.y, 0f)
        assertTrue(moving.xw.rooms.getValue("s").occupied)
        assertFalse(game.movePlanar(Vec3(0.0, 0.0, -FoldWorld.SPACING * .75)).blocked)
        assertFalse(game.movePlanar(Vec3(-FoldWorld.SPACING, 0.0, 0.0)).blocked)
        assertEquals(-2, snapshot().yw.fixed)
        assertEquals(-1, start.yw.fixed)
        assertEquals(first, start.xw.player.point)
    }

    @Test fun reverseSlicesReverseHorizontalGazeAndObliqueViewsAreExplicitlyProjections() {
        val right = Vec3(1.0, 0.0, 0.0)
        fun snapshot(angle: Double) = checkNotNull(FoldMap.from(game(angle = angle), right))
        assertEquals(90, snapshot(0.0).xw.player.bearing)
        assertNull(snapshot(0.0).yw.player.bearing)
        assertEquals(270, snapshot(PI).xw.player.bearing)
        assertEquals(90, snapshot(PI / 2).yw.player.bearing)
        assertEquals(270, snapshot(3 * PI / 2).yw.player.bearing)
        val tilted = snapshot(PI / 4)
        assertEquals(45, tilted.angle)
        assertFalse(tilted.xw.current || tilted.yw.current)
        assertEquals(90, tilted.xw.player.bearing)
        assertEquals(90, tilted.yw.player.bearing)
        assertNull(checkNotNull(FoldMap.from(game(), Vec3(0.0, -1.0, 0.0))).xw.player.bearing)
    }

    @Test fun aSwitchRefreshesTheLockAndLampButNeverEditsThePreviousSnapshot() {
        val game = game(at = "L")
        val before = checkNotNull(FoldMap.from(game, forward))
        assertTrue(game.flipFold())
        val after = checkNotNull(FoldMap.from(game, forward))
        fun door(map: FoldMap) = map.xw.passages.single { it.a == "L" && it.b == "u" }.gate
        assertEquals(FoldMap.Gate.CLOSED, door(before))
        assertEquals(FoldMap.Gate.OPEN, door(after))
        assertEquals("ab", before.lamps)
        assertEquals("aB", after.lamps)
        assertEquals("Ab", after.target)
        assertEquals(before.xw.rooms, after.xw.rooms)
    }

    @Test fun theTwoViewsOfTheSameStationShowOnlyTheirOwnContacts() {
        val bell = checkNotNull(FoldMap.from(game("fold-bell", "T"), forward))
        assertEquals("A", bell.xw.rooms.getValue("T").station)
        assertEquals("B", bell.yw.rooms.getValue("T").station)
        val omega = checkNotNull(FoldMap.from(game("fold-palindrome", "T"), forward))
        assertEquals("AB", omega.xw.rooms.getValue("T").station)
        assertEquals("", omega.yw.rooms.getValue("T").station)
        assertNull(omega.yw.rooms.getValue("s").station)
    }
}
