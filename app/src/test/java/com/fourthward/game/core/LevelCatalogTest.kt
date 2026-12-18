package com.fourthward.game.core

import org.junit.Assert.*
import org.junit.Test

class LevelCatalogTest {
    private val levels = TutorialLevels.all()
    private val catalog = LevelCatalog(levels)

    @Test fun chaptersUseLocalNumbersWithoutReorderingSavedLevelIds() {
        assertEquals(listOf("移动", "辨认", "移山"), catalog.groups.map { it.title })
        assertEquals(listOf(0, 1, 2, 6, 7, 8), catalog.groups[0].levelIndices)
        assertEquals(listOf(3, 4, 5, 10, 11, 12, 13), catalog.groups[1].levelIndices)
        assertEquals(listOf(9), catalog.groups[2].levelIndices)
        assertEquals("1-4", catalog.levelCode(6))
        assertEquals("2-1", catalog.levelCode(3))
        assertEquals("3-1", catalog.levelCode(9))
        assertEquals(6, catalog.groups[0].levelAtRow(3))
        assertEquals(8, catalog.groups[0].levelAtRow(5))
        assertNull(catalog.groups[0].levelAtRow(6))
        assertEquals(listOf("2-4", "2-5", "2-6", "2-Ω"), (10..13).map(catalog::levelCode))
        for (index in 10..13) {
            assertEquals(1, catalog.groupForLevel(index))
            assertEquals(index - 6, catalog.localNumber(index))
            assertEquals(index, catalog.groups[1].levelAtRow(index - 7))
        }
        assertNull(catalog.groups[1].levelAtRow(7))
        assertNull(catalog.groups[0].levelAtRow(-1))
    }

    @Test fun chapterLookupRemainsPresentationOrderWithoutControllingTheMainline() {
        assertEquals(6, catalog.nextWithinChapter(2))
        assertEquals(4, catalog.nextWithinChapter(3))
        assertNull(catalog.nextWithinChapter(8))
        assertEquals(10, catalog.nextWithinChapter(5))
        assertEquals(11, catalog.nextWithinChapter(10))
        assertEquals(12, catalog.nextWithinChapter(11))
        assertEquals(13, catalog.nextWithinChapter(12))
        assertNull(catalog.nextWithinChapter(13))
        assertNull(catalog.nextWithinChapter(9))
    }

    @Test fun tutorialRouteSkipsOptionalMissionsWithoutChangingChapterNumbers() {
        val tutorials = listOf(0, 1, 2, 3, 4, 5, 10, 9)
        assertEquals(tutorials, catalog.tutorialIndices)
        tutorials.zipWithNext().forEach { (from, to) -> assertEquals(to, catalog.nextInRoute(from)) }
        listOf(6, 7, 8, 11, 12, 13).forEach {
            assertFalse(catalog.isTutorial(it))
            assertNull(catalog.nextInRoute(it))
        }
        assertNull(catalog.nextInRoute(9))
        assertEquals(listOf(0, 1, 2), catalog.requiredTutorialIndices(6))
        assertEquals(listOf(0, 1, 2), catalog.requiredTutorialIndices(3))
        assertEquals(tutorials.take(6), catalog.requiredTutorialIndices(10))
        assertEquals(tutorials.take(7), catalog.requiredTutorialIndices(9))
        (11..13).forEach { assertEquals(tutorials.take(7), catalog.requiredTutorialIndices(it)) }
    }

    @Test fun oldClearsKeepTheirIdentityAndOptionalChallengesNeverGateTheMainline() {
        val oldIds = listOf("walk", "turn", "around", "hypersphere", "tesseract", "ambiguity",
            "crossed-portals", "hidden-gallery", "beacon-home", "motion-normal", "motion-oblique",
            "motion-box", "motion-follow", "motion-drift", "motion-gates")
        assertEquals(oldIds.take(9), levels.take(9).map { it.id })
        assertEquals(StoneCourses.all, levels.mapNotNull { it.stone })
        assertTrue(levels.none { it.id in oldIds.drop(9) })
        val progress = LevelProgress.forLevels(levels, oldIds.toSet())
        assertTrue(catalog.chapterComplete(0, progress))
        assertFalse(catalog.chapterComplete(1, progress))
        assertFalse(catalog.chapterComplete(2, progress))
        assertEquals(oldIds.take(9).toSet(), progress.completedIds)
        for (index in 10..13) {
            assertFalse(catalog.chapterComplete(1, progress))
            assertTrue(progress.recordCompletion(index))
        }
        assertTrue(catalog.chapterComplete(1, progress))
    }
}
