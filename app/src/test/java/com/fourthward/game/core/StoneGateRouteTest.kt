package com.fourthward.game.core

import org.junit.Assert.*
import org.junit.Test

class StoneGateRouteTest {
    private val levels = TutorialLevels.all()
    private val catalog = LevelCatalog(levels)
    private val graph = LevelDependencyGraph(levels)

    @Test fun stoneGateIsTheOnlyThirdChapterCardAndSharesTheBorrowedDoorBranch() {
        val gate = levels.indexOfFirst { it.id == "stone-flank" }
        assertEquals(listOf(6, 7, 1), catalog.groups.map { it.levelIndices.size })
        assertEquals(listOf(gate), catalog.groups.last().levelIndices)
        assertEquals("3-1", catalog.levelCode(gate))
        assertEquals("石门", levels[gate].title)
        assertEquals("2-4", catalog.levelCode(catalog.tutorialIndices.dropLast(1).last()))
        assertEquals(gate, catalog.tutorialIndices.last())
        assertEquals(listOf("2-4"), graph.edges.filter { it.toIndex == gate }.map { catalog.levelCode(it.fromIndex) })
        assertFalse(graph.edges.any { it.fromIndex == gate })
        assertEquals((1..6).map { "1-$it" } + (1..6).map { "2-$it" } + listOf("2-Ω", "3-1"),
            catalog.groups.flatMap { group -> group.levelIndices.map(catalog::levelCode) })
    }
}
