package com.fourthward.game.core

/** Native rooms for the fold puzzles. X, Y and W are horizontal, Z is always vertical. */
object FoldWorld {
    const val SPACING = 3.2
    const val REACH = .90
    const val APERTURE = 1.10
    const val DOOR_HEIGHT = 2.38
    const val HALF_THICKNESS = .12
    const val CEILING = 2.80
    private const val HALF = SPACING / 2
    private const val FLOOR = -.05 // Clearance for the standing capsule above the physical slab.
    private const val LOW = FLOOR - HALF_THICKNESS
    private const val HIGH = CEILING + HALF_THICKNESS
    private const val OVERLAP = .015

    private fun cell(puzzle: FoldPuzzle, id: String): Vec4 {
        val start = puzzle.nodes.getValue(puzzle.start)
        val p = puzzle.nodes.getValue(id)
        return Vec4((p.x - start.x).toDouble(), (p.y - start.y).toDouble(), 0.0, (p.w - start.w).toDouble())
    }

    fun center(puzzle: FoldPuzzle, id: String): Vec4 = cell(puzzle, id) * SPACING
    fun goal(puzzle: FoldPuzzle) = Sphere4("goal", center(puzzle, puzzle.exit), .82)

    // Keep identical mesh inputs across frames. Only the built-in, bounded set of puzzles is retained.
    private val layouts by lazy { FoldPuzzles.all.map { it to Layout(it) } }

    fun build(puzzle: FoldPuzzle, bits: Int): World4 =
        (layouts.firstOrNull { it.first === puzzle }?.second ?: Layout(puzzle)).world(bits)

    private class Layout(private val puzzle: FoldPuzzle) {
        private val walls = mutableListOf<Box4>()
        private val shutters = mutableListOf<Pair<String, Box4>>()
        private val spheres = listOf(goal(puzzle))
        private val worlds = mutableMapOf<Int, World4>()
        private val circuitMask = puzzle.toggle(0, puzzle.circuits)

        init {
            val cells = puzzle.nodes.keys.associateWith { cell(puzzle, it) }
            val points = cells.values
            val min = Vec4(points.minOf { it.x }, points.minOf { it.y }, 0.0, points.minOf { it.w })
            val max = Vec4(points.maxOf { it.x }, points.maxOf { it.y }, 0.0, points.maxOf { it.w })
            val mid = (min + max) * HALF
            val extent = (max - min) * HALF + Vec4.X * (HALF + HALF_THICKNESS) +
                Vec4.Y * (HALF + HALF_THICKNESS) + Vec4.W * (HALF + HALF_THICKNESS) + Vec4.Z * HALF_THICKNESS
            walls += Box4("boundary-z-low", mid + Vec4.Z * (FLOOR - HALF_THICKNESS), extent,
                colorArgb = SectionPalette.FLOOR)
            walls += Box4("boundary-z-high", mid + Vec4.Z * (CEILING + HALF_THICKNESS), extent,
                colorArgb = SectionPalette.CEILING)

            // Each wall plane lies at a half-integer along its normal. The other two
            // horizontal coordinates identify one complete face, shared by both rooms.
            for ((normal, u, v) in listOf(
                Triple(Vec4.X, Vec4.Y, Vec4.W), Triple(Vec4.Y, Vec4.X, Vec4.W), Triple(Vec4.W, Vec4.X, Vec4.Y),
            )) {
                val planes = mutableMapOf<Int, MutableSet<Pair<Int, Int>>>()
                fun tile(p: Vec4) = p.dot(u).toInt() to p.dot(v).toInt()
                for (p in points) {
                    val depth = 2 * p.dot(normal).toInt()
                    planes.getOrPut(depth - 1) { linkedSetOf() }.add(tile(p))
                    planes.getOrPut(depth + 1) { linkedSetOf() }.add(tile(p))
                }
                for (path in puzzle.paths) {
                    val a = cells.getValue(path.a)
                    val b = cells.getValue(path.b)
                    if (a.dot(normal) == b.dot(normal)) continue
                    val depth = (a + b).dot(normal).toInt()
                    check(planes.getValue(depth).remove(tile(a)))
                    door(path, (a + b) * HALF, normal, u, v)
                }
                for ((depth, tiles) in planes) {
                    // Coalesce rectangular runs of coplanar solid faces. Never span a
                    // removed portal tile or a gap between disconnected parts of a room.
                    while (tiles.isNotEmpty()) {
                        val (left, bottom) = tiles.minWith(compareBy<Pair<Int, Int>> { it.second }.thenBy { it.first })
                        var right = left
                        while ((right + 1 to bottom) in tiles) right++
                        var top = bottom
                        while ((left..right).all { (it to top + 1) in tiles }) top++
                        for (x in left..right) for (y in bottom..top) tiles.remove(x to y)
                        val face = normal * (depth * HALF) + u * ((left + right) * HALF) + v * ((bottom + top) * HALF)
                        val half = normal * HALF_THICKNESS + u * ((right - left + 1) * HALF + OVERLAP) +
                            v * ((top - bottom + 1) * HALF + OVERLAP)
                        walls += slab("fold-wall-${walls.size}", face, half, SectionPalette.WALL)
                    }
                }
            }
        }

        private fun slab(id: String, foot: Vec4, half: Vec4, color: Int, low: Double = LOW, high: Double = HIGH) =
            Box4(id, foot + Vec4.Z * ((low + high) * .5), half + Vec4.Z * ((high - low) * .5), colorArgb = color)

        private fun door(path: FoldLink, at: Vec4, normal: Vec4, u: Vec4, v: Vec4) {
            val id = "${path.a}-${path.b}"
            val outer = HALF + OVERLAP
            val jamb = (outer - APERTURE) * .5
            val offset = APERTURE + jamb
            val depth = normal * HALF_THICKNESS
            val frameColor = SectionPalette.FRAME
            // Two pairs of uprights are needed even when only one pair is in the current slice.
            for (sign in listOf(-1, 1)) {
                walls += slab("fold-frame-$id-u$sign", at + u * (sign * offset),
                    depth + u * jamb + v * outer, frameColor)
                walls += slab("fold-frame-$id-v$sign", at + v * (sign * offset),
                    depth + u * APERTURE + v * jamb, frameColor)
            }
            val opening = (u + v) * APERTURE
            walls += slab("fold-lintel-$id", at, depth + opening,
                if (path.rule.isEmpty()) SectionPalette.LINTEL else SectionPalette.HEADER, low = DOOR_HEIGHT)
            if (path.rule.isNotEmpty()) {
                shutters += path.rule to slab("fold-gate-$id", at, normal * .09 + (u + v) * (APERTURE + OVERLAP),
                    SectionPalette.SHUTTER, high = DOOR_HEIGHT + OVERLAP)
            }
        }

        @Synchronized
        fun world(bits: Int): World4 = worlds.getOrPut(bits and circuitMask) {
            val closed = shutters.mapNotNull { (rule, gate) ->
                gate.takeUnless { puzzle.matches(bits, rule) }
            }
            World4(walls + closed, spheres)
        }
    }
}
