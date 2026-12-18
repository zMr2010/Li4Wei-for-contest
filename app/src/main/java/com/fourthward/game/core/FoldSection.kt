package com.fourthward.game.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Axis-aligned fold architecture always cuts to a rectangular solid in (s, Z, W). */
internal object FoldSection {
    // Corner bits 1, 2, 4 select the upper s, Z, W coordinates. Quads wind outwards.
    private val faces = intArrayOf(
        5, 1, 3, 7,  0, 4, 6, 2,
        2, 6, 7, 3,  4, 0, 1, 5,
        6, 4, 5, 7,  0, 2, 3, 1,
    )
    private val normals = listOf(
        Vec3(1.0, 0.0, 0.0), Vec3(-1.0, 0.0, 0.0),
        Vec3(0.0, 1.0, 0.0), Vec3(0.0, -1.0, 0.0),
        Vec3(0.0, 0.0, 1.0), Vec3(0.0, 0.0, -1.0),
    ).flatMap { normal -> List(4) { normal } }
    private val quad = intArrayOf(0, 1, 2, 0, 2, 3)
    private val triangles = IntArray(36) { it / 6 * 4 + quad[it % 6] }
    private val ends = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7,  0, 2, 1, 3, 4, 6, 5, 7,  0, 4, 1, 5, 2, 6, 3, 7)

    // Collision and solid rendering never need edge pairs. Share the corners without copying.
    private class Edges(val corners: List<Vec3>) : AbstractList<Pair<Vec3, Vec3>>() {
        override val size get() = 12
        override fun get(index: Int) = corners[ends[2 * index]] to corners[ends[2 * index + 1]]
    }

    private class Positions(val corners: List<Vec3>) : AbstractList<Vec3>(), RandomAccess {
        override val size get() = faces.size
        override fun get(index: Int) = corners[faces[index]]
    }

    fun slice(box: Box4, frame: SliceFrame): BoxSection? {
        val basis = box.basis
        if (!box.solid || basis[0] != Vec4.X || basis[1] != Vec4.Y || basis[2] != Vec4.Z || basis[3] != Vec4.W)
            return SliceGeometry.sliceCollisionBox(box, frame)
        val h = box.halfExtents
        val epsilon = 1e-8 * maxOf(1.0, max(h.x, h.y), max(h.z, h.w))
        var lo = Double.NEGATIVE_INFINITY
        var hi = Double.POSITIVE_INFINITY
        for (axis in 0..1) {
            val d = frame.right[axis]
            val c = box.center[axis] - frame.origin[axis]
            if (abs(d) < 1e-10) {
                if (abs(c) - h[axis] > epsilon) return null
                continue
            }
            val a = (c - h[axis]) / d
            val b = (c + h[axis]) / d
            lo = max(lo, min(a, b))
            hi = min(hi, max(a, b))
            if (lo >= hi) return null
        }
        // Let the reference algorithm decide near-tangent volume and vertex merging.
        if (minOf(hi - lo, 2 * h.z, 2 * h.w) <= 16 * epsilon)
            return SliceGeometry.sliceCollisionBox(box, frame)
        val z = box.center.z - frame.origin.z
        val w = box.center.w - frame.origin.w
        val corners = listOf(
            Vec3(lo, z - h.z, w - h.w), Vec3(hi, z - h.z, w - h.w),
            Vec3(lo, z + h.z, w - h.w), Vec3(hi, z + h.z, w - h.w),
            Vec3(lo, z - h.z, w + h.w), Vec3(hi, z - h.z, w + h.w),
            Vec3(lo, z + h.z, w + h.w), Vec3(hi, z + h.z, w + h.w),
        )
        return BoxSection(box, corners, Edges(corners), MeshData(Positions(corners), normals, triangles),
            SectionCollisionBounds(corners[0], corners[7]))
    }
}
