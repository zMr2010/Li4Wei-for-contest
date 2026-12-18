package com.fourthward.game.vr

import com.fourthward.game.core.LessonLoop
import com.fourthward.game.core.LessonTutorials
import com.fourthward.game.core.Vec3
import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TutorialSandboxTest {
    @Test fun straightWalkReachesFlagAndRestartsAutomatically() {
        val tutorial = LessonLoop(LessonTutorials.lesson(0))
        val start = tutorial.scene.character
        tutorial.tick(1.7, active = true)
        assertNotEquals(start, tutorial.scene.character)
        assertNotEquals(0.0, tutorial.scene.walkSwing, 1e-6)
        assertEquals(0.0, tutorial.scene.angleRadians, 1e-6)
        assertFalse(tutorial.scene.goalReached)
        tutorial.tick(1.6, active = true)
        assertTrue(tutorial.scene.goalReached)
        assertEquals(tutorial.scene.goal, tutorial.scene.character)
        tutorial.tick(1.3, active = true)
        assertEquals(start, tutorial.scene.character)
        assertFalse(tutorial.scene.goalReached)
    }

    @Test fun rotationRevealsFlagBeforeWalking() {
        val tutorial = LessonLoop(LessonTutorials.lesson(1))
        val start = tutorial.scene.character
        assertFalse(tutorial.scene.goalInPlane)
        tutorial.tick(1.75, active = true)
        assertEquals(start, tutorial.scene.character)
        assertEquals(PI / 4, tutorial.scene.angleRadians, 1e-6)
        tutorial.tick(1.0, active = true)
        assertEquals(start, tutorial.scene.character)
        assertTrue(tutorial.scene.goalInPlane)
        tutorial.tick(2.3, active = true)
        assertTrue(tutorial.scene.goalReached)
    }

    @Test fun enclosedFlagNeedsSeveralRotationsAndWalks() {
        val tutorial = LessonLoop(LessonTutorials.lesson(2))
        tutorial.tick(2.5, active = true)
        assertTrue(tutorial.scene.blocked)
        val blocked = tutorial.scene.character
        tutorial.tick(1.0, active = true)
        assertEquals(blocked, tutorial.scene.character)
        assertTrue(tutorial.scene.angleRadians > 0.0)
        tutorial.tick(2.5, active = true)
        assertTrue(tutorial.scene.character.z > 0.0)
        tutorial.tick(tutorial.durationSeconds - 6.4, active = true)
        assertTrue(tutorial.scene.goalReached)
        assertEquals(tutorial.scene.goal, tutorial.scene.character)
        assertTrue(tutorial.scene.path.distinct().size >= 5)
    }

    @Test fun redrawMovesThePausedTableWithoutRewindingTheLesson() {
        val head = VrTrackingMath.head(floatArrayOf(0f, 1.6f, 0f, 0f, 0f, 0f, 1f))!!
        val table = checkNotNull(TutorialSandbox.open(0, head))
        table.tick(1.7, true)
        val before = table.vertices()
        assertFalse(table.tick(8.0, false))
        val moved = head.copy(position = head.position + Vec3(3.0, 0.0, -2.0))
        table.reanchor(moved)
        val after = table.vertices()
        assertEquals(before.size, after.size)
        for (i in before.indices step 7) {
            assertEquals(before[i] + 3f, after[i], 1e-5f)
            assertEquals(before[i + 1], after[i + 1], 1e-5f)
            assertEquals(before[i + 2] - 2f, after[i + 2], 1e-5f)
        }
    }

    @Test fun bothChaptersPlaceAStableTrackingSpaceMesh() {
        val head = VrTrackingMath.Pose(Vec3(1.3, 1.6, -.4), Vec3(0.0, 0.0, -1.0),
            Vec3(0.0, 1.0, 0.0), Vec3(1.0, 0.0, 0.0))
        for (level in 0..5) {
            val table = checkNotNull(TutorialSandbox.open(level, head))
            val anchor = table.anchor
            assertEquals(.05, anchor.position.x, 1e-6)
            assertEquals(1.37, anchor.position.y, 1e-6)
            assertEquals(-.4, anchor.position.z, 1e-6)
            val initialMesh = table.vertices()
            assertTrue(initialMesh.isNotEmpty())
            assertEquals(0, initialMesh.size % 21)
            assertTrue(initialMesh.all(Float::isFinite))
            assertFalse(table.tick(3.0, active = false))
            assertSame(initialMesh, table.vertices())
            assertTrue(table.tick(1.5, active = true))
            assertFalse(initialMesh.contentEquals(table.vertices()))
            assertEquals(anchor, table.anchor)
        }
        assertNull(TutorialSandbox.open(6, head))
    }
}
