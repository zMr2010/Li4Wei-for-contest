package com.fourthward.game.vr

import com.fourthward.game.core.ExpeditionLevels
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.SliceFrame
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.Vec3
import com.fourthward.game.core.Vec4
import com.fourthward.game.core.World4
import org.junit.Assert.*
import org.junit.Test

class GameplayWorldMeshCacheTest {
    @Test fun sidewaysVerticalAndForwardMovementReuseTheWorldInItsNewCoordinates() {
        val game = FourthwardGame()
        val cache = GameplayWorldMeshCache()
        game.rotate(.37)
        val first = checkNotNull(cache.update(game).mesh)
        val movement = Vec3(.16, .12, -.45)
        assertFalse(game.move(movement).blocked)
        val reused = cache.update(game)
        assertNull(reused.mesh)
        assertEquals(-movement.x, reused.translation.x, 1e-12)
        assertEquals(-movement.y, reused.translation.y, 1e-12)
        assertEquals(-movement.z, reused.translation.z, 1e-12)

        val fresh = VrSceneBuilder.buildWorld(game)
        assertEquals(first.annotationFirstVertex, fresh.annotationFirstVertex)
        assertEquals(first.vertices.size, fresh.vertices.size)
        for (index in first.vertices.indices step 7) {
            assertEquals(first.vertices[index] + reused.translation.x, fresh.vertices[index].toDouble(), 2e-6)
            assertEquals(first.vertices[index + 1] + reused.translation.y, fresh.vertices[index + 1].toDouble(), 2e-6)
            assertEquals(first.vertices[index + 2] + reused.translation.z, fresh.vertices[index + 2].toDouble(), 2e-6)
            for (channel in 3..6) assertEquals(first.vertices[index + channel], fresh.vertices[index + channel], 0f)
        }
    }

    @Test fun aDifferentAngleOrGenuineHiddenDirectionTravelRebuildsTheMesh() {
        val old = SliceFrame(.53, Vec4(.5, -.8, 0.0, 0.0))
        val world = World4(emptyList(), emptyList())
        assertNotNull(GameplayWorldMeshCache.translationFrom(old, old.movedPlanar(.4, -.15), world))
        assertNull(GameplayWorldMeshCache.translationFrom(old, SliceFrame(.54, old.origin), world))
        val shiftedPlane = SliceFrame(old.angleRadians, old.origin + old.normal * 1e-12)
        assertNull(GameplayWorldMeshCache.translationFrom(old, shiftedPlane, world))
        assertNull(GameplayWorldMeshCache.translationFrom(old, old.movedPlanar(0.0, -5.0), world))
    }

    @Test fun completionAndGpuInvalidationRebuildEvenOnTheSameSlicePlane() {
        val game = FourthwardGame()
        val cache = GameplayWorldMeshCache()
        val original = checkNotNull(cache.update(game).mesh)
        assertNull(cache.update(game).mesh)
        game.move(Vec3(0.0, 0.0, -2.2))
        assertTrue(game.completed)
        val completed = cache.update(game)
        assertEquals(Vec3.ZERO, completed.translation)
        assertTrue(checkNotNull(completed.mesh).vertices.size > original.vertices.size)
        cache.clear()
        assertNotNull(cache.update(game).mesh)
    }

    @Test fun reachingAnIntermediateCheckpointRefreshesItsMarkerBeforeTheGoalBecomesReady() {
        val game = FourthwardGame(listOf(ExpeditionLevels.all().last()))
        val cache = GameplayWorldMeshCache()
        assertFalse(game.move(Vec3(1.4, 0.0, 0.0)).blocked)
        assertFalse(game.move(Vec3(0.0, 0.0, -4.0)).blocked)
        assertTrue(game.completedCheckpointIds.isEmpty())
        assertFalse(game.goalReady)
        val original = checkNotNull(cache.update(game).mesh)

        assertFalse(game.move(Vec3(0.0, 0.0, -.8)).blocked)
        assertEquals(setOf("amber-beacon"), game.completedCheckpointIds)
        assertFalse(game.goalReady)
        val updated = cache.update(game)
        assertEquals(Vec3.ZERO, updated.translation)
        assertTrue(checkNotNull(updated.mesh).vertices.size > original.vertices.size)
    }

    @Test fun changingAnimatedWorldRegeneratesTheVisibleSection() {
        val animated = TutorialLevels.all().first { it.motionTopic != null }
        val game = FourthwardGame(listOf(animated))
        val cache = GameplayWorldMeshCache()
        assertNotNull(cache.update(game).mesh)
        assertNull(cache.update(game).mesh)
        assertTrue(game.tickWorld(.1))
        assertNotNull(cache.update(game).mesh)
    }
}
