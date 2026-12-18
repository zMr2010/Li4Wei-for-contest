package com.fourthward.game.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class FoldWorldTest {
    private val axes = listOf(Vec4.X, Vec4.Y, Vec4.W)
    private val spacing = 3.2
    private val half = spacing * .5

    private fun Box4.covers(point: Vec4, extent: Vec4 = Vec4.ZERO): Boolean =
        solid && (0..3).all { abs(center[it] - point[it]) + extent[it] <= halfExtents[it] + 1e-8 }

    private fun World4.blocked(frame: SliceFrame, to: Vec4): Boolean {
        val end = frame.local(to)
        return boxes.any { box ->
            val section = SliceGeometry.sliceCollisionBox(box, frame) ?: return@any false
            SliceGeometry.intersectsSweptCapsule(section, Vec3.ZERO, end, .22, 1.77)
        }
    }

    @Test fun trueWorldCoordinatesUseTheStartAsOriginAndPreserveTheExistingRoomGraph() {
        assertEquals(spacing, FoldWorld.SPACING, 0.0)
        assertEquals(.90, FoldWorld.REACH, 0.0)
        for (puzzle in FoldPuzzles.all) {
            val world = FoldWorld.build(puzzle, 0)
            val spawn = puzzle.nodes.getValue(puzzle.start)
            assertEquals(Vec4.ZERO, FoldWorld.center(puzzle, puzzle.start))
            val goal = Sphere4("goal", FoldWorld.center(puzzle, puzzle.exit), .82)
            assertEquals(goal, FoldWorld.goal(puzzle))
            assertEquals(listOf(goal), world.spheres)
            assertTrue(world.boxes.all { it.solid && it.colorArgb != null })
            assertEquals(world.boxes.size, world.boxes.map { it.id }.toSet().size)
            for ((id, p) in puzzle.nodes) {
                val at = FoldWorld.center(puzzle, id)
                assertEquals(Vec4((p.x - spawn.x) * spacing, (p.y - spawn.y) * spacing,
                    0.0, (p.w - spawn.w) * spacing), at)
                // No auxiliary collider in the entire interaction zone, even when every door is shut.
                val reach = FoldWorld.REACH + .22
                assertFalse(world.boxes.any { box ->
                    box.center.z + box.halfExtents.z >= 0 && box.center.z - box.halfExtents.z <= 1.77 &&
                        listOf(0, 1, 3).all { abs(at[it] - box.center[it]) <= box.halfExtents[it] + reach }
                })
                val footprint = Vec4(half, half, 0.0, half)
                assertTrue(world.boxes.any { it.covers(at - Vec4.Z * .05, footprint) })
                assertTrue(world.boxes.any { it.covers(at + Vec4.Z * 2.8, footprint) })
            }
        }
    }

    @Test fun allSixFacesOfEveryRoomAreCoveredExceptTheExactOpeningsForEveryLampCombination() {
        val cuts = listOf(-half, -1.1, 1.1, half).zipWithNext()
        for (puzzle in FoldPuzzles.all) {
            val centers = puzzle.nodes.keys.associateWith { FoldWorld.center(puzzle, it) }
            for (bits in 0 until (1 shl puzzle.circuits.length)) {
                val world = FoldWorld.build(puzzle, bits)
                val openings = puzzle.paths.filter { puzzle.matches(bits, it.rule) }.map {
                    (centers.getValue(it.a) + centers.getValue(it.b)) * .5
                }
                for ((id, center) in centers) for (axis in axes) for (sign in listOf(-1, 1)) {
                    val face = center + axis * (sign * half)
                    val open = openings.any { (it - face).lengthSquared() < 1e-12 }
                    val (u, v) = axes.filter { it != axis }
                    val message = "${puzzle.id} $id bits=$bits face=$face"
                    // A whole rectangular patch fits a single convex box, including its
                    // corners and the ceiling seam. Testing only the centre would miss holes.
                    for ((x0, x1) in cuts) for ((y0, y1) in cuts) {
                        val aperture = x0 == -1.1 && y0 == -1.1
                        val low = if (aperture) 2.38 else -.05
                        val at = face + u * ((x0 + x1) * .5) + v * ((y0 + y1) * .5)
                        val footprint = u * ((x1 - x0) * .5) + v * ((y1 - y0) * .5)
                        assertTrue(message, world.boxes.any { it.covers(at + Vec4.Z * ((low + 2.8) * .5),
                            footprint + Vec4.Z * ((2.8 - low) * .5)) })
                    }
                    if (open) {
                        // The interior must be empty right down to ground level across the wall thickness.
                        val at = face + Vec4.Z * 1.1895
                        val footprint = (u + v) * 1.099 + Vec4.Z * 1.1895 + axis * .12
                        assertFalse(message, world.boxes.any { box ->
                            (0..3).all { abs(at[it] - box.center[it]) <= box.halfExtents[it] + footprint[it] }
                        })
                    } else {
                        assertTrue(message, world.boxes.any {
                            it.covers(face + Vec4.Z * 1.165, (u + v) * 1.1 + Vec4.Z * 1.215)
                        })
                    }
                }
            }
        }
    }

    @Test fun doorwaySweepsRespectEachGateInBothDirectionsWithRoomForImperfectAlignment() {
        for (puzzle in FoldPuzzles.all) for (path in puzzle.paths) {
            val a = FoldWorld.center(puzzle, path.a)
            val b = FoldWorld.center(puzzle, path.b)
            val openBits = puzzle.toggle(0, path.rule.filter { it.isUpperCase() })
            val world = FoldWorld.build(puzzle, openBits)
            val angles = when {
                a.x != b.x -> listOf(0.0)
                a.y != b.y -> listOf(PI * .5)
                else -> listOf(0.0, PI * .5)
            }
            assertTrue(world.boxes.none { it.id == "fold-gate-${path.a}-${path.b}" })
            for (angle in angles) {
                val offset = if (a.w == b.w) Vec4.W * .8 else SliceFrame(angle).right * .8
                assertFalse(world.blocked(SliceFrame(angle, a), b))
                assertFalse(world.blocked(SliceFrame(angle, b + offset), a + offset))
                if (path.rule.isNotEmpty()) {
                    val shut = FoldWorld.build(puzzle, puzzle.toggle(openBits, path.rule.take(1)))
                    assertTrue(shut.boxes.any { it.id == "fold-gate-${path.a}-${path.b}" && it.solid })
                    assertTrue(shut.blocked(SliceFrame(angle, a), b))
                    assertTrue(shut.blocked(SliceFrame(angle, b + offset), a + offset))
                }
            }
        }
    }

    @Test fun obliqueAndVerticalSweepsCannotLeakThroughRoomCornersOrAcrossLevels() {
        for (puzzle in FoldPuzzles.all) {
            val world = FoldWorld.build(puzzle, 0)
            val at = FoldWorld.center(puzzle, puzzle.start)
            for (angle in listOf(PI * .25, PI * .75, PI * 1.25, PI * 1.75)) {
                val frame = SliceFrame(angle, at)
                assertTrue(world.blocked(frame, at + frame.right * 3.0))
                assertTrue(world.blocked(frame, at + Vec4.Z * 2.0))
                assertTrue(world.blocked(frame, at - Vec4.Z * .5))
            }
            for (angle in listOf(0.0, PI * .5, PI, PI * 1.5)) {
                val frame = SliceFrame(angle, at)
                for (sign in listOf(-1.0, 1.0)) {
                    assertTrue(world.blocked(frame, at + (frame.right + Vec4.W * sign) * 2.2))
                }
            }
        }
    }

    @Test fun flippingOnlyChangesTheShuttersAndReturningToAStateReusesTheSameWorld() {
        for (puzzle in FoldPuzzles.all) {
            val initial = FoldWorld.build(puzzle, 0)
            val changed = FoldWorld.build(puzzle, 1)
            assertSame(initial, FoldWorld.build(puzzle, 0))
            assertNotSame(initial, changed)
            val byId = changed.boxes.associateBy { it.id }
            for (part in initial.boxes.filterNot { it.id.startsWith("fold-gate-") })
                assertSame(part, byId[part.id])
        }
    }
}
