package com.fourthward.game.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sqrt

class FoldSectionTest {
    private fun close(a: Vec3, b: Vec3) = (a - b).lengthSquared() < 1e-16

    private fun compare(box: Box4, frame: SliceFrame) {
        val original = SliceGeometry.sliceCollisionBox(box, frame)
        val fast = FoldSection.slice(box, frame)
        if (original == null) {
            assertNull(box.id, fast)
            return
        }
        requireNotNull(fast) { "Missing ${box.id} at ${frame.angleRadians}, ${frame.origin}" }
        assertSame(box, fast.source)
        assertEquals(original.collisionBounds != null, fast.collisionBounds != null)
        assertEquals(original.vertices.size, fast.vertices.size)
        assertTrue(original.vertices.all { p -> fast.vertices.any { close(p, it) } })
        assertEquals(original.edges.size, fast.edges.size)
        for ((p, q) in original.edges) {
            assertTrue(fast.edges.any { (a, b) -> close(p, a) && close(q, b) || close(p, b) && close(q, a) })
        }
        val mesh = fast.mesh
        assertEquals(original.mesh.indices.size, mesh.indices.size)
        for (i in original.mesh.positions.indices) {
            assertTrue(mesh.positions.indices.any { j ->
                close(original.mesh.positions[i], mesh.positions[j]) && close(original.mesh.normals[i], mesh.normals[j])
            })
        }
        for (i in mesh.indices.indices step 3) {
            val j = mesh.indices[i]
            val a = mesh.positions[j]
            val b = mesh.positions[mesh.indices[i + 1]]
            val c = mesh.positions[mesh.indices[i + 2]]
            assertTrue((b - a).cross(c - a).dot(mesh.normals[j]) > 0.0)
        }
    }

    @Test fun nativeWorldCacheMatchesTheGeneralIntersectionAtCardinalAndObliqueAngles() {
        val angles = listOf(0.0, PI / 4, PI / 2, PI / 2 + 1e-11, 2.3, PI, 3.9, 1.5 * PI, -.31)
        for (level in TutorialLevels.all().filter { it.fold != null }) {
            val game = FourthwardGame(listOf(level))
            val native = game.renderSections()
            assertEquals(game.sections().map { it.source.id }, native.map { it.source.id })
            assertSame(native.first().mesh.normals, native.last().mesh.normals)
            assertSame(native.first().mesh.indices, native.last().mesh.indices)
            for ((i, angle) in angles.withIndex()) {
                val frame = SliceFrame(angle, if (i == 0) Vec4.ZERO else Vec4(.43, -.68, .09, -2.02))
                for (box in game.world.boxes) compare(box, frame)
            }
        }
    }

    @Test fun tangentFacesThinCutsAndRotatedBasesRetainTheReferenceTolerances() {
        val box = Box4("cube", Vec4.ZERO, Vec4(1.0, 1.0, 1.0, 1.0))
        for (d in listOf(-1e-5, -1e-8, 0.0, 1e-9, 1e-7)) {
            compare(box, SliceFrame(0.0, Vec4.Y * (1.0 + d)))
            compare(box, SliceFrame(PI / 4, Vec4(-1.0 - d, 1.0 + d, .37, .29)))
        }
        val tilt = 1.0 / sqrt(2.0)
        val rotated = box.copy(basis = listOf((Vec4.X + Vec4.Z) * tilt, Vec4.Y, (Vec4.Z - Vec4.X) * tilt, Vec4.W))
        compare(rotated, SliceFrame(.57, Vec4(.04, -.12, .3, -.5)))
        compare(box.copy(solid = false), SliceFrame(.88))
    }

    @Test fun boundsAndSweptCapsuleContactsMatchTheUncachedMesh() {
        val box = Box4("gate", Vec4(0.0, 0.0, 1.2, -1.6), Vec4(1.1, 1.1, 1.4, .09))
        for (angle in listOf(.0, .48, PI / 2, PI, -.7)) {
            val frame = SliceFrame(angle, Vec4(.31, -.14, -.12, .35))
            val original = requireNotNull(SliceGeometry.sliceBox(box, frame))
            val fast = requireNotNull(FoldSection.slice(box, frame))
            val edge = original.vertices.maxOf { it.x }
            for (x in listOf(.0, edge, edge + .22, edge + .2201, edge + 2.0)) {
                val start = Vec3(x, .0, .0)
                val mid = Vec3(x, .0, -1.95)
                val end = Vec3(x, .08, -3.2)
                assertEquals(SliceGeometry.intersectsCapsule(original, mid, .22, 1.77),
                    SliceGeometry.intersectsCapsule(fast, mid, .22, 1.77))
                assertEquals(SliceGeometry.intersectsSweptCapsule(original, start, end, .22, 1.7, 1.82),
                    SliceGeometry.intersectsSweptCapsule(fast, start, end, .22, 1.7, 1.82))
            }
        }
    }
}
