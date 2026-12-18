package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.GeometryTopic
import com.fourthward.game.core.LevelCatalog
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class SectionMapTest {
    private val levels = TutorialLevels.all()
    private val catalog = LevelCatalog(levels)
    private fun exhibit(topic: GeometryTopic) =
        FourthwardGame(listOf(levels.single { it.geometryTopic == topic }))

    @Test fun allAndOnlyTheLastTwoChaptersHaveMaps() {
        assertEquals(14, levels.size)
        for ((index, level) in levels.withIndex()) {
            val code = catalog.levelCode(index)
            assertEquals(code, code.startsWith("2-") || code.startsWith("3-"), level.hasMap)
        }
    }

    @Test fun sphereTracksTheActualSectionAndTheThreeCompletedHolds() {
        val game = exhibit(GeometryTopic.HYPERSPHERE)
        fun read() = SectionMap.from(game, "2-1")
        val first = read()
        assertEquals(listOf(0, 45, 135), first.targets)
        assertEquals(0, first.observed)
        val small = first.shapes.single()
        assertTrue(small.round && small.width == small.height)
        repeat(7) { game.tickObservation(.1) }
        assertEquals(first, read())
        game.tickObservation(.1)
        assertEquals(1, read().observed)
        assertTrue(game.rotate(Math.toRadians(45.0)))
        val middle = read()
        assertEquals(45, middle.angle)
        assertTrue(middle.shapes.single().width > small.width * 2)
        repeat(8) { game.tickObservation(.1) }
        assertEquals(2, read().observed)
        assertTrue(game.rotate(Math.toRadians(90.0)))
        assertEquals(135, read().angle)
        assertTrue(read().shapes.isEmpty())
        repeat(8) { game.tickObservation(.1) }
        assertEquals(3, read().observed)
        assertTrue(game.completed)
    }

    @Test fun tesseractWidensAtFortyFiveAndReturnsToASquare() {
        val game = exhibit(GeometryTopic.TESSERACT)
        fun read() = SectionMap.from(game, "2-2").shapes.single()
        val square = read()
        assertFalse(square.round)
        assertEquals(square.width, square.height)
        game.rotate(Math.toRadians(45.0))
        assertTrue(read().width > square.width * 1.4)
        assertEquals(square.height, read().height)
        game.rotate(Math.toRadians(45.0))
        assertEquals(square, read())
    }

    @Test fun ambiguousExhibitKeepsBothObjectsInTheRightOrder() {
        val game = exhibit(GeometryTopic.AMBIGUOUS_SECTION)
        fun read() = SectionMap.from(game, "2-3").shapes.sortedBy { it.y }
        val (top, bottom) = read()
        assertTrue(top.y < 0 && bottom.y > 0)
        assertEquals(top.width, bottom.width)
        game.rotate(Math.toRadians(90.0))
        val (long, short) = read()
        assertTrue(long.width > top.width && short.width < bottom.width)
        assertEquals(top.height, long.height)
        assertEquals(bottom.height, short.height)
    }

    @Test fun sectionStaysInsideItsPaneOverTheWholeTurnAndOnlyInvalidatesTheMap() {
        for (topic in GeometryTopic.entries) {
            val game = exhibit(topic)
            fun panel() = VrPanelState(layout = FoldMapPanel.layout, foldMap = SectionMap.from(game, "2"))
            val original = panel()
            repeat(360) {
                game.rotate(Math.toRadians(1.0))
                for (s in SectionMap.from(game, "2").shapes) {
                    assertTrue(abs(s.x) + s.width / 2.0 <= 134)
                    assertTrue(abs(s.y) + s.height / 2.0 <= 95)
                }
                if (it == 0) assertTrue(panel().onlyMapChanged(original))
            }
            assertEquals(original, panel())
        }
    }

    @Test fun mapAndTutorialActionsHaveIndependentLabelsAndADeliberateGap() {
        val reading = VrGuideButton(false, false, null, sectionMapOpen = true)
        assertEquals("收起地图", reading.mapLabel)
        assertEquals("三维教程", reading.label)
        val teaching = reading.copy(open = true, sectionMapOpen = false)
        assertEquals("地图", teaching.mapLabel)
        assertEquals("收起教程", teaching.label)
        assertEquals(PalmAction.TOGGLE_REFERENCE, teaching.layout.hitTest(.235, .5))
        assertNull(teaching.layout.hitTest(.5, .5))
        assertEquals(PalmAction.SHOW_TUTORIAL, teaching.layout.hitTest(.765, .5))
    }

    @Test fun exhibitLeavesCentreClearThenFillsTheNormalReadingSurface() {
        fun head(degrees: Double): VrPose {
            val a = Math.toRadians(degrees)
            return VrPose(Vec3(0.0, 1.6, 0.0), Vec3(1.0, 0.0, 0.0),
                Vec3(0.0, cos(a), -sin(a)), Vec3(0.0, sin(a), cos(a)))
        }
        val side = FoldMapPanel.placement(head(0.0), exhibit = true)
        assertEquals(.36, side.width, 1e-8)
        assertTrue(side.pose.position.x + side.width / 2 < -.24)
        assertEquals(.70, side.opacity, 1e-8)
        for (down in listOf(18.0, 30.0, 65.0)) {
            val eye = head(down)
            assertEquals(FoldMapPanel.placement(eye), FoldMapPanel.placement(eye, exhibit = true))
        }
    }
}
