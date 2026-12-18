package com.fourthward.game.vr

import com.fourthward.game.core.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Player-drawn, session-local floor outline. All coordinates are metres in XR tracking space. */
internal class RoomContour {
    private var outline = emptyList<Vec3>()
    private val stroke = mutableListOf<Vec3>()
    private var repairPreview = emptyList<Vec3>()
    private var draftFloor = 0.0
    private var closedStroke = false
    var drawing = false
        private set
    var error: String? = null
        private set
    val ready get() = outline.isNotEmpty()
    val pointCount get() = stroke.size
    val hasRepairPreview get() = repairPreview.isNotEmpty()
    val draftClosed get() = closedStroke
    val draftNearStart get() = stroke.size >= 3 && (stroke.first() - stroke.last()).length() <= CLOSE_GAP

    val canResume get() = drawing && !draftNearStart && stroke.isNotEmpty() &&
        stroke.size < FloorInk.MAX_POINTS && !closedStroke && !hasRepairPreview

    fun canResumeAt(point: Vec3) = canResume && resumesNear(point)

    fun resumesNear(point: Vec3): Boolean = stroke.lastOrNull()?.let {
        (it - point.copy(y = draftFloor)).lengthSquared() <= RESUME_DISTANCE * RESUME_DISTANCE
    } == true

    private var revision = 0L
    private var uploadedRevision = -1L
    private var uploadedBand = -1
    private var uploadedCursor: Vec3? = null
    private var uploadedSystemOutline: List<Vec3>? = null

    fun begin(floorY: Double) {
        require(floorY.isFinite())
        draftFloor = floorY
        stroke.clear()
        repairPreview = emptyList()
        closedStroke = false
        error = null
        drawing = true
        revision++
    }

    fun add(point: Vec3): Boolean {
        if (!drawing || closedStroke || !point.finite()) return false
        val sample = point.copy(y = draftFloor)
        val closes = stroke.size >= 3 && (sample - stroke.first()).lengthSquared() <= FloorInk.SNAP * FloorInk.SNAP &&
            stroke.any { (it - stroke.first()).lengthSquared() >= .40 * .40 }
        if (!closes && stroke.lastOrNull()?.let { (sample - it).lengthSquared() < FloorInk.STEP * FloorInk.STEP } == true) return false
        if (stroke.size >= FloorInk.MAX_POINTS) {
            error = "轮廓过长，请重新画一个较小的区域。"
            return false
        }
        // Snap the final part of the stroke to the visible start ring. Keeping the trigger
        // down for another frame cannot accidentally draw a crossing across the start seam.
        closedStroke = closes
        stroke += if (closedStroke) stroke.first() else sample
        error = null
        revision++
        return true
    }

    fun finish(head: Vec3): Boolean {
        if (!drawing || !head.finite()) return false
        // The final sample often lies nearly on the first one. Snap only that last sample.
        val gap = if (stroke.size >= 3) (stroke.first() - stroke.last()).length() else Double.POSITIVE_INFINITY
        val closed = if (stroke.size >= 4 && gap < .09) stroke.dropLast(1) else stroke.toList()
        error = when {
            stroke.size >= FloorInk.MAX_POINTS -> "轮廓过长，请重新画一个较小的区域。"
            stroke.size < 3 -> "请沿空地轮廓画一圈。"
            gap > CLOSE_GAP -> "请将线画回起点，再结束绘制。"
            else -> {
                if (firstCrossing(closed) != null) {
                    repairPreview = containingLobe(closed, head).orEmpty()
                    revision++
                    if (hasRepairPreview) "已保留你所在一侧的轮廓，请检查后确认。"
                    else "轮廓有交叉，请沿边缘重新画一圈。"
                } else areaError(closed, head)
            }
        }
        if (error != null) return false
        outline = closed
        cancel()
        return true
    }

    fun confirmRepair(head: Vec3): Boolean {
        if (!drawing || !hasRepairPreview || !head.finite()) return false
        error = areaError(repairPreview, head)
        if (error != null) return false
        outline = repairPreview
        cancel()
        return true
    }

    private fun areaError(loop: List<Vec3>, head: Vec3): String? = when {
        abs(loop.indices.sumOf { i -> cross(loop[i], loop[(i + 1) % loop.size]) }) * .5 < .25 ->
            "圈内范围太小，请重新画出能站立的空地。"
        signedDistance(loop, head) <= 0.0 -> "请站在圈内，再确认安全区。"
        else -> null
    }

    /** Split proper crossings along the drawn edges. Never connect separate lobes across open floor. */
    private fun containingLobe(loop: List<Vec3>, head: Vec3): List<Vec3>? {
        val remaining = ArrayDeque<List<Vec3>>().apply { add(loop) }
        var candidate: List<Vec3>? = null
        var splits = 0
        while (remaining.isNotEmpty()) {
            val part = remaining.removeLast()
            val crossing = firstCrossing(part)
            if (crossing == null) {
                if (signedDistance(part, head) <= 0.0) continue
                if (candidate != null) return null
                candidate = part
                continue
            }
            // Touches, overlaps, and complex scribbles have no unambiguous repair.
            val cut = crossing.point ?: return null
            if (++splits > 12) return null
            val (i, j) = crossing
            remaining.add(listOf(cut) + part.subList(i + 1, j + 1))
            remaining.add(listOf(cut) + part.subList(j + 1, part.size) + part.subList(0, i + 1))
        }
        return candidate?.takeIf { areaError(it, head) == null }
    }

    private data class Crossing(val first: Int, val second: Int, val point: Vec3?)

    private fun firstCrossing(loop: List<Vec3>): Crossing? {
        for (i in loop.indices) {
            val a = loop[i]
            val b = loop[(i + 1) % loop.size]
            for (j in i + 2 until loop.size) {
                if (i == 0 && j == loop.lastIndex) continue
                val c = loop[j]
                val d = loop[(j + 1) % loop.size]
                if (!intersects(a, b, c, d)) continue
                val ab = b - a
                val cd = d - c
                val denominator = cross(ab, cd)
                if (abs(denominator) <= 1e-9) return Crossing(i, j, null)
                val along = cross(c - a, cd) / denominator
                val across = cross(c - a, ab) / denominator
                val point = if (along in 1e-6..(1.0 - 1e-6) && across in 1e-6..(1.0 - 1e-6)) a + ab * along else null
                return Crossing(i, j, point)
            }
        }
        return null
    }

    /** Discard the current draft; an earlier confirmed contour can still be used. */
    fun cancel() {
        drawing = false
        stroke.clear()
        repairPreview = emptyList()
        closedStroke = false
        error = null
        revision++
    }

    fun clear() {
        outline = emptyList()
        cancel()
    }

    fun rebase(previousOrigin: Vec3, right: Vec3, up: Vec3, back: Vec3) {
        cancel()
        if (!previousOrigin.finite() || !right.finite() || !up.finite() || !back.finite() || up.y < .999) {
            clear()
            return
        }
        outline = outline.map { point ->
            val offset = point - previousOrigin
            Vec3(offset.dot(right), offset.dot(up), offset.dot(back))
        }
    }

    /** Signed distance to the closest edge. Positive inside, negative anywhere outside. */
    fun clearance(head: Vec3): Double = if (ready && head.finite()) signedDistance(outline, head) else Double.POSITIVE_INFINITY

    /** Consume just those parts of the measured floor displacement that lay inside the contour.
     * In particular, moving tangentially outside earns no travel, even around a concave corner. */
    fun allowedMotion(from: Vec3, to: Vec3): Vec3 {
        if (!from.finite() || !to.finite()) return Vec3.ZERO
        val delta = (to - from).copy(y = 0.0)
        if (!ready || delta.lengthSquared() < 1e-16) return delta
        var crossings: MutableList<Double>? = null
        for (i in outline.indices) {
            val a = outline[i]
            val b = outline[(i + 1) % outline.size]
            val edgeX = b.x - a.x
            val edgeZ = b.z - a.z
            val determinant = delta.x * edgeZ - delta.z * edgeX
            if (abs(determinant) < 1e-12) continue
            val offsetX = a.x - from.x
            val offsetZ = a.z - from.z
            val t = (offsetX * edgeZ - offsetZ * edgeX) / determinant
            val u = (offsetX * delta.z - offsetZ * delta.x) / determinant
            if (t > 0.0 && t < 1.0 && u >= -1e-9 && u <= 1.0 + 1e-9) {
                val cuts = crossings ?: mutableListOf(0.0, 1.0).also { crossings = it }
                cuts += t
            }
        }
        val cuts = crossings ?: return if (signedDistance(outline, from + delta * .5) >= -1e-9) delta else Vec3.ZERO
        cuts.sort()
        var accepted = 0.0
        for (i in 1 until cuts.size) {
            val start = cuts[i - 1]
            val end = cuts[i]
            if (end > start && signedDistance(outline, from + delta * ((start + end) * .5)) >= -1e-9) {
                accepted += end - start
            }
        }
        return delta * accepted
    }

    /** Null retains the GPU buffer, empty clears it. Native draws this stream directly in tracking space. */
    fun mesh(head: Vec3?, cursor: Vec3? = null, closestEdge: Double = head?.let(::clearance) ?: Double.POSITIVE_INFINITY,
             nearerSystemOutline: List<Vec3>? = null): FloatArray? {
        val band = when {
            head == null || !head.finite() -> HIDDEN
            drawing -> DRAWING
            !ready -> HIDDEN
            closestEdge < 0.0 -> OUTSIDE
            closestEdge < .35 -> NEAR
            closestEdge < .60 -> APPROACHING
            else -> FLOOR
        }
        val tip = cursor?.takeIf { band == DRAWING && it.finite() }?.copy(y = draftFloor)
        if (uploadedRevision == revision && uploadedBand == band && uploadedSystemOutline === nearerSystemOutline &&
            (tip == uploadedCursor || (tip != null && uploadedCursor?.let { (it - tip).lengthSquared() < .004 * .004 } == true))
        ) return null
        uploadedRevision = revision
        uploadedBand = band
        uploadedCursor = tip
        uploadedSystemOutline = nearerSystemOutline
        if (band == HIDDEN) return FloatArray(0)
        val reviewing = drawing && hasRepairPreview
        val path = when {
            reviewing -> repairPreview
            drawing -> stroke
            else -> nearerSystemOutline ?: outline
        }
        val mesh = ContourMesh()
        var nextPost = 0.0
        var perimeter = 0.0
        val edges = if (drawing && !reviewing) (path.size - 1).coerceAtLeast(0) else path.size
        for (i in 0 until edges) {
            val a = path[i]
            val b = path[(i + 1) % path.size]
            val delta = b - a
            val length = hypot(delta.x, delta.z)
            if (length < 1e-6) continue
            val lift = Vec3(0.0, .035, 0.0)
            val side = Vec3(-delta.z / length, 0.0, delta.x / length)
            val alpha = if (band == FLOOR) .28f else .64f
            mesh.strip(a + lift, b + lift, side * .012, band, alpha)
            if (band >= APPROACHING) {
                val top = if (band == APPROACHING) .90 else 1.54
                val up = Vec3(0.0, top, 0.0)
                mesh.strip(a + up, b + up, Vec3(0.0, .009, 0.0), band, .40f)
                while (nextPost < perimeter + length) {
                    val base = a + delta * ((nextPost - perimeter) / length)
                    val halfWidth = delta * (.009 / length)
                    // Split posts leave the room visible, while their silhouette reads at eye height.
                    mesh.strip(base + Vec3(0.0, .04, 0.0), base + Vec3(0.0, .23, 0.0), halfWidth, band, .50f)
                    mesh.strip(base + up * .65, base + up, halfWidth, band, .55f)
                    nextPost += .38
                }
                perimeter += length
            }
        }
        if (drawing && !reviewing) {
            path.firstOrNull()?.let { mesh.ring(it, FloorInk.SNAP, DRAWING, .78f) }
            tip?.let { mesh.ring(it, .038, DRAWING, .88f) }
        }
        return mesh.result()
    }

    private class ContourMesh {
        private var data = FloatArray(512)
        private var index = 0
        fun strip(a: Vec3, b: Vec3, half: Vec3, band: Int, alpha: Float) {
            if (index + 42 > data.size) data = data.copyOf(data.size * 2)
            val near = band == NEAR || band == OUTSIDE
            for (p in arrayOf(a - half, a + half, b + half, a - half, b + half, b - half)) {
                data[index++] = p.x.toFloat()
                data[index++] = p.y.toFloat()
                data[index++] = p.z.toFloat()
                data[index++] = if (near) 1f else .60f
                data[index++] = if (near) .65f else .91f
                data[index++] = if (near) .53f else .96f
                data[index++] = alpha
            }
        }
        fun ring(center: Vec3, radius: Double, band: Int, alpha: Float) {
            val base = center + Vec3(0.0, .041, 0.0)
            for (i in 0 until 20) {
                val a = Math.PI * i / 10.0
                val b = Math.PI * (i + 1) / 10.0
                val mid = (a + b) * .5
                strip(base + Vec3(cos(a) * radius, 0.0, sin(a) * radius),
                    base + Vec3(cos(b) * radius, 0.0, sin(b) * radius),
                    Vec3(cos(mid) * .005, 0.0, sin(mid) * .005), band, alpha)
            }
        }
        fun result() = data.copyOf(index)
    }

    companion object {
        private const val CLOSE_GAP = .25
        private const val RESUME_DISTANCE = FloorInk.RESUME
        private const val HIDDEN = 0
        private const val DRAWING = 1
        private const val FLOOR = 2
        private const val APPROACHING = 3
        private const val NEAR = 4
        private const val OUTSIDE = 5

        /** Validate one ordered PICO OUTER_CONTOUR result in the same base space as the head. */
        fun systemOutline(xyz: FloatArray?): List<Vec3>? {
            if (xyz == null || xyz.size !in 9..6144 || xyz.size % 3 != 0) return null
            val points = ArrayList<Vec3>(xyz.size / 3)
            val floor = xyz[1].toDouble()
            if (floor !in -100.0..100.0) return null
            for (i in xyz.indices step 3) {
                val x = xyz[i].toDouble()
                val y = xyz[i+1].toDouble()
                val z = xyz[i+2].toDouble()
                if (!y.isFinite() || abs(y - floor) > .10 || x !in -100.0..100.0 || z !in -100.0..100.0) return null
                val point = Vec3(x, floor, z)
                val previous = points.lastOrNull()
                if (previous == null || (point - previous).lengthSquared() > 1e-6) points += point
            }
            if (points.size > 1 && (points.last() - points.first()).lengthSquared() <= 1e-6) points.removeAt(points.lastIndex)
            if (points.size < 3) return null
            var areaTwice = 0.0
            var perimeter = 0.0
            for (i in points.indices) {
                val a = points[i]
                val b = points[(i + 1) % points.size]
                areaTwice += cross(a, b)
                perimeter += (b - a).length()
                for (j in i + 2 until points.size) {
                    if (i == 0 && j == points.lastIndex) continue
                    if (intersects(a, b, points[j], points[(j + 1) % points.size])) return null
                }
            }
            return points.takeIf { abs(areaTwice) >= .08 && perimeter <= 400.0 }
        }

        /** Intersect the pointing ray with the real floor. A nearly horizontal ray is too imprecise. */
        fun floorTarget(origin: Vec3, direction: Vec3, floorY: Double): Vec3? {
            if (!origin.finite() || !direction.finite() || !floorY.isFinite()) return null
            val length = direction.length()
            if (length < 1e-8 || direction.y / length >= -.10) return null
            val t = (floorY - origin.y) / direction.y
            return if (t >= 0.0 && t * length <= 6.0) (origin + direction * t).copy(y = floorY) else null
        }

        private fun Vec3.finite() = x.isFinite() && y.isFinite() && z.isFinite()
        private fun cross(a: Vec3, b: Vec3) = a.x * b.z - a.z * b.x
        fun signedDistance(loop: List<Vec3>, p: Vec3): Double {
            var inside = false
            var nearestSquared = Double.POSITIVE_INFINITY
            for (i in loop.indices) {
                val a = loop[i]
                val b = loop[(i + 1) % loop.size]
                val dx = b.x - a.x
                val dz = b.z - a.z
                val t = (((p.x - a.x) * dx + (p.z - a.z) * dz) / (dx * dx + dz * dz)).coerceIn(0.0, 1.0)
                val ex = a.x + t * dx - p.x
                val ez = a.z + t * dz - p.z
                nearestSquared = min(nearestSquared, ex * ex + ez * ez)
                if ((a.z > p.z) != (b.z > p.z) && p.x < a.x + dx * (p.z - a.z) / dz) inside = !inside
            }
            val distance = kotlin.math.sqrt(nearestSquared)
            return if (inside) distance else -distance
        }

        private fun intersects(a: Vec3, b: Vec3, c: Vec3, d: Vec3): Boolean {
            if (maxOf(a.x, b.x) < minOf(c.x, d.x) || maxOf(c.x, d.x) < minOf(a.x, b.x) ||
                maxOf(a.z, b.z) < minOf(c.z, d.z) || maxOf(c.z, d.z) < minOf(a.z, b.z)) return false
            return cross(b - a, c - a) * cross(b - a, d - a) <= 0.0 &&
                cross(d - c, a - c) * cross(d - c, b - c) <= 0.0
        }
    }
}
