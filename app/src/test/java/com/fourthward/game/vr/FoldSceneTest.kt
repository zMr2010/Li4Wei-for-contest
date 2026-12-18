package com.fourthward.game.vr

import com.fourthward.game.core.FoldPuzzle
import com.fourthward.game.core.FoldPuzzles
import com.fourthward.game.core.FoldWorld
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.LevelProgress
import com.fourthward.game.core.SliceFrame
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.Vec3
import com.fourthward.game.core.Vec4
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

class FoldSceneTest {
    private val tutorial = FoldPuzzles.all.single { it.id == "fold-borrow" }

    private fun game(puzzle: FoldPuzzle = tutorial, angle: Double = 0.0, start: Vec4 = Vec4.ZERO): FourthwardGame {
        val level = TutorialLevels.all().single { it.id == puzzle.id }.copy(fold = puzzle, start = start,
            startAngleRadians = angle, world = FoldWorld.build(puzzle, 0))
        return FourthwardGame(listOf(level), LevelProgress(listOf(level.id)))
    }

    @Test fun allAnglesShareTheNativeWorldAndAnnotationPass() {
        for (puzzle in FoldPuzzles.all) for (angle in listOf(0.0, .42, PI / 2, PI)) {
            val game = game(puzzle, angle)
            val mesh = VrSceneBuilder.buildWorld(game)
            val v = mesh.vertices
            assertEquals(0, v.size % 21)
            assertTrue(mesh.annotationFirstVertex in 1 until v.size / 7)
            assertTrue(v.size / 7 < 90_000)
            // Unmodified four-dimensional collision sections still lead the opaque draw call.
            val solid = game.renderSections().first()
            val vertex = solid.mesh.positions[solid.mesh.indices.first()]
            assertEquals(vertex.x.toFloat(), v[0], 0f)
            assertEquals(vertex.y.toFloat(), v[1], 0f)
            assertEquals(vertex.z.toFloat(), v[2], 0f)
            for (i in v.indices step 7) {
                assertTrue(v[i].isFinite() && v[i + 1].isFinite() && v[i + 2].isFinite())
                assertTrue(v[i + 3] in 0f..1f && v[i + 4] in 0f..1f && v[i + 5] in 0f..1f)
                assertEquals(1f, v[i + 6], 0f)
            }
        }
    }

    @Test fun aHiddenStationOnlyAcquiresItsLetterInAnIntersectingSlice() {
        val altered = tutorial.copy(ports = tutorial.ports + ("P" to ("B" to "B")))
        val pivot = FoldWorld.center(tutorial, "k")
        fun scene(puzzle: FoldPuzzle, angle: Double) = VrSceneBuilder.buildWorld(game(puzzle, angle, pivot)).vertices
        assertArrayEquals(scene(tutorial, 0.0), scene(altered, 0.0), 0f)
        assertFalse(scene(tutorial, PI / 2).contentEquals(scene(altered, PI / 2)))
    }

    @Test fun entranceArrowsPointForwardAndBothWingsMeetAtTheTip() {
        val game = game()
        val mesh = PaintedMesh()
        FoldScene.paint(game, game.renderSections(), mesh)
        val arrows = mesh.positions.filter { p ->
            abs(p.x) < .2 && p.y in .003.. .005 && p.z in -1.40.. -0.95
        }
        assertEquals(16, arrows.size)
        // Two arrows, each assembled from two quads sharing two centreline vertices.
        assertEquals(4, arrows.groupingBy { it }.eachCount().count { it.value == 2 })
        val tip = arrows.minBy { it.z }
        assertEquals(0.0, tip.x, 1e-6)
        assertEquals(2, arrows.count { it == tip })
    }

    @Test fun theTurnMarkerIsCentredAndLargeEnoughToStraddle() {
        val game = game(start = FoldWorld.center(tutorial, "k"))
        val mesh = PaintedMesh()
        FoldScene.paint(game, game.renderSections(), mesh)
        val ring = mesh.positions.filter { p -> abs(p.x) < .90 && abs(p.z) < .90 && p.y in .010.. .025 }
        assertTrue(ring.any { abs(it.x) < .01 && abs(it.z) < .01 })
        assertTrue(ring.maxOf { it.x } > .80 && ring.minOf { it.x } < -.80)
        assertTrue(ring.maxOf { it.z } > .80 && ring.minOf { it.z } < -.80)
    }

    @Test fun theBannerHasAVisibleFaceOnBothSidesOfTheLateralApproach() {
        for (puzzle in FoldPuzzles.all) {
            val game = game(puzzle, start = FoldWorld.center(puzzle, puzzle.exit))
            val mesh = VrSceneBuilder.buildWorld(game)
            val v = mesh.vertices
            for (side in listOf(1, -1)) {
                assertTrue((mesh.annotationFirstVertex * 7 until v.size step 7).any { i ->
                    v[i] * side in .006f.. .01f && v[i + 1] in .85f..1.16f && v[i + 2] in -.36f.. -.26f
                })
            }
        }
    }

    @Test fun goalOrbLeavesTheOriginalClearanceAndFloorRingShowsTheActualReach() {
        for (puzzle in FoldPuzzles.all) {
            val center = FoldWorld.center(puzzle, puzzle.exit)
            for ((angle, d) in listOf(0.0 to 0.0, .42 to .4, PI / 2 to .72, PI to .815,
                    .42 to .81999, 0.0 to .83)) {
                val game = game(puzzle, angle, center + SliceFrame(angle).normal * d)
                val mesh = VrSceneBuilder.buildWorld(game)
                val v = mesh.vertices
                val first = game.renderSections().sumOf { it.mesh.indices.size }
                val orb = first * 7 until mesh.annotationFirstVertex * 7 step 7
                val markings = mesh.annotationFirstVertex * 7 until v.size step 7
                val banner = markings.filter { i ->
                    abs(v[i]) in .006f.. .01f && v[i + 1] in .80f..1.16f && v[i + 2] in -.36f.. -.26f
                }
                val ring = markings.filter { i ->
                    abs(v[i + 1] - .005f) < .0001f && hypot(v[i], v[i + 2]) < .85f
                }
                if (d > .82) {
                    assertTrue(orb.isEmpty() && banner.isEmpty() && ring.isEmpty())
                    continue
                }
                val reach = sqrt(.82 * .82 - d * d)
                assertEquals(reach, game.visibleSpheres().single().radius, 1e-6)
                val top = orb.maxOf { v[it + 1] }
                assertEquals(.40 * reach / .82, top.toDouble(), 1e-6)
                assertTrue(banner.minOf { v[it + 1] } - top > .44f)
                if (reach >= .09) {
                    assertEquals(reach, ring.maxOf { hypot(v[it], v[it + 2]) }.toDouble(), 1e-6)
                } else {
                    assertTrue(ring.isEmpty())
                }
            }
        }
    }

    @Test fun ringTracksTheActualOperatingVolumeEvenWhenTheSliceMissesItsCentre() {
        val center = FoldWorld.center(tutorial, "L")
        for (d in listOf(0.0, .54)) {
            val game = game(start = center + Vec4.Y * d)
            val mesh = VrSceneBuilder.buildWorld(game)
            val v = mesh.vertices
            var radiusSquared = 0.0
            for (i in mesh.annotationFirstVertex * 7 until v.size step 7) {
                if (v[i + 1] !in .005f.. .009f) continue
                val r2 = v[i] * v[i] + v[i + 2] * v[i + 2]
                if (r2 < .95 * .95) radiusSquared = maxOf(radiusSquared, r2.toDouble())
            }
            assertEquals(sqrt(FoldWorld.REACH * FoldWorld.REACH - d * d), sqrt(radiusSquared), 1e-5)
        }
    }

    @Test fun flippingChangesTheEyeLevelShutterAndKeepsTheOverheadRequirement() {
        val game = game(start = FoldWorld.center(tutorial, "L"))
        val cache = GameplayWorldMeshCache()
        fun hasDoorLight(mesh: VrSceneBuilder.WorldMesh, y: Float, red: Float): Boolean {
            val v = mesh.vertices
            return (mesh.annotationFirstVertex * 7 until v.size step 7).any { i ->
                v[i] in 1.4f..1.8f && abs(v[i + 1] - y) < .25f && abs(v[i + 2]) < .5f &&
                    abs(v[i + 3] - red) < .001f
            }
        }
        val closed = checkNotNull(cache.update(game).mesh)
        assertTrue(hasDoorLight(closed, 1.45f, 1f))
        assertTrue(game.flipFold())
        val open = checkNotNull(cache.update(game).mesh)
        assertFalse(hasDoorLight(open, 1.45f, 1f))
        assertTrue(hasDoorLight(open, 2.59f, 0x61 / 255f))
        assertTrue(game.flipFold())
        assertArrayEquals(closed.vertices, checkNotNull(cache.update(game).mesh).vertices, 0f)
    }

    @Test fun movingFromTheEntranceIntoALampOnlyTranslatesCachedArtwork() {
        val game = game(FoldPuzzles.all.single { it.id == "fold-bell" })
        val cache = GameplayWorldMeshCache()
        val before = checkNotNull(cache.update(game).mesh)
        assertFalse(game.movePlanar(Vec3(0.0, 0.0, -FoldWorld.SPACING)).blocked)
        assertEquals("T", game.foldRun?.at)
        val shifted = cache.update(game)
        assertNull(shifted.mesh)
        val after = VrSceneBuilder.buildWorld(game)
        assertEquals(before.vertices.size, after.vertices.size)
        for (i in before.annotationFirstVertex * 7 until before.vertices.size step 7) {
            assertEquals(before.vertices[i], after.vertices[i], 2e-6f)
            assertEquals(before.vertices[i + 1], after.vertices[i + 1], 2e-6f)
            assertEquals(before.vertices[i + 2] + shifted.translation.z, after.vertices[i + 2].toDouble(), 2e-6)
            for (channel in 3..6) assertEquals(before.vertices[i + channel], after.vertices[i + channel], 0f)
        }
    }
}
