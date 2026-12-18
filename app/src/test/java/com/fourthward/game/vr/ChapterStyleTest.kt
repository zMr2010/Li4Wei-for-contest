package com.fourthward.game.vr

import com.fourthward.game.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI

class ChapterStyleTest {
    private fun contains(mesh: VrSceneBuilder.WorldMesh, ink: Tint): Boolean {
        val rgb = SceneMaterials.toSrgb(ink.color())
        return (mesh.annotationFirstVertex * 7 until mesh.vertices.size step 7).any { index ->
            (0..2).all { mesh.vertices[index + 3 + it] == rgb[it] }
        }
    }

    @Test fun everyChapterHasTheSameGroundForEachThemeAndNoNewPivotInMovementOrStone() {
        val levels = TutorialLevels.all()
        assertEquals(14, levels.size)
        for (theme in listOf(UiThemeMode.LIGHT,UiThemeMode.DARK)) {
            val samples = levels.map { level ->
                val game = FourthwardGame(listOf(level))
                val ref = VrSceneBuilder.buildReferences(game,false,theme)
                assertTrue(ref.planeFirstVertex>0)
                assertEquals(ref.planeFirstVertex*7,ref.vertices.size)
                ref.vertices
            }
            for (ground in samples.drop(1)) assertArrayEquals(samples.first(),ground,.0f)
        }
        var observedTurn = false
        for (level in levels) for (angle in listOf(.0,PI/4,PI/2)) {
            val game=FourthwardGame(listOf(level.copy(startAngleRadians=angle)))
            val mesh=VrSceneBuilder.buildWorld(game)
            assertTrue(mesh.vertices.all { it.isFinite() })
            if (level.fold!=null) observedTurn=observedTurn || contains(mesh,AXIS_BLUE)
            else assertFalse("Unsolicited rotation mark in "+level.id, contains(mesh,AXIS_BLUE))
        }
        assertTrue("The authored chapter two turn signs remain",observedTurn)
    }

    @Test fun sidePassageHasNoMarkerInTheStartingSectionButCanBeFoundByTurning() {
        val game=FourthwardGame(StoneCourses.levels())
        val here=Vec3(.0,.0,-3.2)
        game.movePlanar(here)
        val before=VrSceneBuilder.buildWorld(game)
        assertFalse(contains(before,AXIS_BLUE))
        assertFalse(contains(before,MINT))
        val player=game.playerFootWorld()
        game.rotate(PI/2)
        val after=VrSceneBuilder.buildWorld(game)
        assertEquals(player,game.playerFootWorld())
        assertTrue(contains(after,MINT))
        assertFalse(contains(after,AXIS_BLUE))
        assertEquals(0,game.stoneRun!!.pushes)
    }
}
