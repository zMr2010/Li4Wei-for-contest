package com.fourthward.game.core

import kotlin.math.abs
import kotlin.math.cos

/**
 * Tracks circuits, never a second player position. The nearest room is used only for
 * descriptions and map layers. Every passage and landing uses the native capsule and slice.
 */
class FoldExploration(val puzzle: FoldPuzzle) {
    private val centers = puzzle.nodes.keys.associateWith { FoldWorld.center(puzzle, it) }
    private val recent = ArrayDeque<String>()
    // Keep the result while standing at this lamp, even if the slice briefly leaves its active arc.
    private val changedContacts = mutableSetOf<String>()
    val history: List<String> get() = recent.toList()
    var flips = 0; private set
    var bits = 0; private set
    var at = puzzle.start; private set
    var yAxis = false; private set
    var aligned = true; private set
    var nearPad = false; private set
    var completed = false; internal set
    var leftStart = false; private set
    val port: String get() = if (nearPad && !completed) portAt(at) else ""
    internal val changedHere: Boolean get() = port in changedContacts

    fun lit(c: Char) = puzzle.lit(bits, c)
    fun matches(rule: String) = puzzle.matches(bits, rule)

    /** Either direction along a slice cuts the same face. A common contact works at any angle. */
    fun portAt(id: String): String {
        val faces = puzzle.ports[id] ?: return ""
        return when {
            faces.first == faces.second -> faces.first
            !aligned -> ""
            yAxis -> faces.second
            else -> faces.first
        }
    }

    internal fun observe(feet: Vec4, frame: SliceFrame) {
        val x = abs(frame.right.x)
        val y = abs(frame.right.y)
        yAxis = y > x
        aligned = maxOf(x, y) >= MIN_ALIGNMENT - 1e-9
        // In the interior of a room, no other center can be nearer. No snapping at the door.
        val previousRoom = at
        val offset = feet - centers.getValue(at)
        val half = FoldWorld.SPACING * .5
        if (abs(offset.x) > half || abs(offset.y) > half || abs(offset.w) > half) {
            at = centers.minBy { (_, center) -> (feet - center).lengthSquared() }.key
        }
        if (at != puzzle.start) leftStart = true
        nearPad = at in puzzle.ports && (feet - centers.getValue(at)).lengthSquared() <=
            FoldWorld.REACH * FoldWorld.REACH + 1e-9
        if (!nearPad || previousRoom != at) changedContacts.clear()
    }

    internal fun flip(): Boolean {
        val contact = port.ifEmpty { return false }
        bits = puzzle.toggle(bits, contact)
        changedContacts.add(contact)
        if (recent.size == 15) recent.removeFirst()
        recent.addLast(contact)
        flips++
        return true
    }

    companion object {
        internal const val CONTACT_TOLERANCE_DEGREES = 18.0
        private val MIN_ALIGNMENT = cos(Math.toRadians(CONTACT_TOLERANCE_DEGREES))
    }
}
