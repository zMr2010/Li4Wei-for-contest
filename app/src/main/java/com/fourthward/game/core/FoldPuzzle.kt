package com.fourthward.game.core

import kotlin.math.abs

/** Room addresses in the walkable four-dimensional building. Height is the Z axis. */
data class FoldPoint(val x: Int, val y: Int, val w: Int)

/** Bidirectional doorway between neighboring rooms. A capital means lit, a lower-case letter means unlit. */
data class FoldLink(val a: String, val b: String, val rule: String = "")

data class FoldPuzzle(
    val id: String,
    val title: String,
    val story: String,
    val clue: String,
    val circuits: String,
    val target: String,
    val nodes: Map<String, FoldPoint>,
    val paths: List<FoldLink>,
    val ports: Map<String, Pair<String, String>>,
    val start: String = "s",
    val exit: String = "e",
) {
    private fun bit(c: Char) = 1 shl (c.uppercaseChar() - 'A')
    fun lit(bits: Int, c: Char) = bits and bit(c) != 0
    fun matches(bits: Int, rule: String) = rule.all { lit(bits, it) == it.isUpperCase() }
    fun toggle(bits: Int, port: String) = port.fold(bits) { mask, c -> mask xor bit(c) }

    init {
        require(id.isNotBlank() && title.isNotBlank())
        require(circuits.all { it in 'A'..'Z' } && circuits.toSet().size == circuits.length)
        fun validRule(rule: String) = rule.all { it in circuits || it in circuits.lowercase() } &&
            rule.uppercase().toSet().size == rule.length
        require(validRule(target))
        require(start in nodes && exit in nodes && nodes.values.toSet().size == nodes.size)
        val links = mutableSetOf<Set<String>>()
        for ((a, b, rule) in paths) {
            require(a in nodes && b in nodes && validRule(rule))
            require(links.add(setOf(a, b))) { "Duplicate bridge $a—$b" }
            val p = nodes.getValue(a)
            val q = nodes.getValue(b)
            require(abs(p.x - q.x) + abs(p.y - q.y) + abs(p.w - q.w) == 1) { "Non-unit bridge $a—$b" }
        }
        for ((node, faces) in ports) {
            require(node in nodes && (faces.first.isNotEmpty() || faces.second.isNotEmpty()))
            require(faces.toList().all { face -> validRule(face) && face.all { it in circuits } })
        }
    }
}

object FoldPuzzles {
    val all: List<FoldPuzzle> = listOf(
        FoldPuzzle(
            id = "fold-borrow",
            title = "借来的门",
            story = "两座 B 灯台共用一盏灯。穿过第一道门需要点亮它，到出口又要熄灭它。",
            clue = "同字母的灯台共用一盏灯。在双弧标记处转动切片，寻找隐藏的门。",
            circuits = "AB",
            target = "Ab",
            nodes = mapOf(
                "s" to FoldPoint(-1, 0, 2), "h" to FoldPoint(-1, 0, 1), "a" to FoldPoint(-2, 0, 1),
                "l" to FoldPoint(-2, 0, 0), "L" to FoldPoint(-2, 0, -1), "u" to FoldPoint(-1, 0, -1),
                "k" to FoldPoint(0, 0, -1), "P" to FoldPoint(0, 1, -1), "t" to FoldPoint(0, 1, -2),
                "v" to FoldPoint(0, 0, -2), "w" to FoldPoint(1, 0, -2), "r" to FoldPoint(2, 0, -2),
                "R" to FoldPoint(2, 0, -1), "n" to FoldPoint(2, 0, 0), "m" to FoldPoint(1, 0, 0),
                "e" to FoldPoint(0, 0, 0),
            ),
            paths = listOf(
                FoldLink("s", "h"), FoldLink("h", "a"), FoldLink("a", "l"),
                FoldLink("l", "L"), FoldLink("L", "u", "B"), FoldLink("u", "k"),
                FoldLink("k", "P"), FoldLink("P", "t", "A"), FoldLink("t", "v"),
                FoldLink("v", "w"), FoldLink("w", "r"), FoldLink("r", "R"),
                FoldLink("R", "n"), FoldLink("n", "m"), FoldLink("m", "e", "Ab"),
            ),
            ports = mapOf(
                "L" to ("B" to "B"),
                "P" to ("A" to "A"),
                "R" to ("B" to "B"),
            ),
        ),
        FoldPuzzle(
            id = "fold-bell",
            title = "钟的背面",
            story = "先去双面灯台，再去远处点亮 C。我等你回来。",
            clue = "双面灯台在 0° 和 90° 接通不同的灯。先看门牌。",
            circuits = "ABC",
            target = "abC",
            nodes = mapOf(
                "s" to FoldPoint(0, 0, 1), "T" to FoldPoint(0, 0, 0), "i" to FoldPoint(-1, 0, 0),
                "j" to FoldPoint(-1, 0, -1), "k" to FoldPoint(-1, 0, -2), "J" to FoldPoint(0, 0, -2),
                "p" to FoldPoint(0, 1, -2), "q" to FoldPoint(0, 1, -1), "r" to FoldPoint(0, 1, 0),
                "d" to FoldPoint(1, 0, 0), "e" to FoldPoint(2, 0, 0),
            ),
            paths = listOf(
                FoldLink("s", "T"), FoldLink("T", "i"), FoldLink("i", "j", "Abc"),
                FoldLink("j", "k"), FoldLink("k", "J"), FoldLink("J", "p"),
                FoldLink("p", "q", "BC"), FoldLink("q", "r"), FoldLink("r", "T"),
                FoldLink("T", "d"), FoldLink("d", "e", "abC"),
            ),
            ports = mapOf(
                "T" to ("A" to "B"),
                "J" to ("C" to "B"),
            ),
        ),
        FoldPuzzle(
            id = "fold-well",
            title = "共振井",
            story = "先想办法点亮 D。出口要 A、B、D 亮，C 灭。",
            clue = "双联灯台同时反转两盏灯。一亮一灭，就会交换明暗。",
            circuits = "ABCD",
            target = "ABcD",
            nodes = mapOf(
                "s" to FoldPoint(0, 0, 1), "T" to FoldPoint(0, 0, 0), "l" to FoldPoint(-1, 0, 0),
                "u" to FoldPoint(-1, 0, -1), "L" to FoldPoint(-1, 0, -2), "v" to FoldPoint(0, 0, -2),
                "w" to FoldPoint(1, 0, -2), "r" to FoldPoint(1, 0, -1), "k" to FoldPoint(1, 0, 0),
                "f" to FoldPoint(0, 0, -1), "i" to FoldPoint(0, 1, 0), "j" to FoldPoint(0, 1, 1),
                "D" to FoldPoint(0, 2, 1), "z" to FoldPoint(-1, 0, 1), "e" to FoldPoint(-2, 0, 1),
            ),
            paths = listOf(
                FoldLink("s", "T"), FoldLink("T", "l"), FoldLink("l", "u", "AB"),
                FoldLink("u", "L"), FoldLink("L", "v"), FoldLink("v", "w"),
                FoldLink("w", "r", "AbC"), FoldLink("r", "k"), FoldLink("k", "T"),
                FoldLink("T", "f"), FoldLink("f", "v", "D"), FoldLink("T", "i", "aBC"),
                FoldLink("i", "j"), FoldLink("j", "D"), FoldLink("s", "z"),
                FoldLink("z", "e", "ABcD"),
            ),
            ports = mapOf(
                "T" to ("AB" to "AB"),
                "L" to ("BC" to "BC"),
                "D" to ("D" to "D"),
            ),
        ),
        FoldPuzzle(
            id = "fold-palindrome",
            title = "回文机",
            story = "去找 D 时，前三盏只亮 C 灯。回来只留 D 灯亮。",
            clue = "中央台 0°，C 台 90°。去 C 的门只看 A、B。",
            circuits = "ABCD",
            target = "abcD",
            nodes = mapOf(
                "s" to FoldPoint(0, 0, 1), "T" to FoldPoint(0, 0, 0), "b" to FoldPoint(-1, 0, 0),
                "B" to FoldPoint(-1, 0, -1), "c" to FoldPoint(0, 1, 0), "C" to FoldPoint(0, 1, -1),
                "j" to FoldPoint(1, 0, 0), "k" to FoldPoint(1, 0, -1), "D" to FoldPoint(1, -1, -1),
                "h" to FoldPoint(0, 0, 2), "e" to FoldPoint(1, 0, 2),
            ),
            paths = listOf(
                FoldLink("s", "T"), FoldLink("T", "b", "A"), FoldLink("b", "B"),
                FoldLink("T", "c", "aB"), FoldLink("c", "C"), FoldLink("T", "j", "abC"),
                FoldLink("j", "k"), FoldLink("k", "D"), FoldLink("s", "h"),
                FoldLink("h", "e", "abcD"),
            ),
            ports = mapOf(
                "T" to ("AB" to ""),
                "B" to ("BC" to "BC"),
                "C" to ("" to "C"),
                "D" to ("D" to "D"),
            ),
        ),
    )
}
