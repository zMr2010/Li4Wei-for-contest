package com.fourthward.game.vr

import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.LevelDependencyGraph
import com.fourthward.game.core.PalmPoke
import com.fourthward.game.core.TutorialLevels
import org.junit.Assert.*
import org.junit.Test

class VrPanelStateTest {
    @Test fun controllerCanCycleToHomeAndPastDisabledCardsWithoutChangingDefaultFocus() {
        val graph = LevelDependencyGraph(TutorialLevels.all())
        val pages = listOf(PalmPanelLayout.game, PalmPanelLayout.lessonMenu, PalmPanelLayout.settings,
            PalmPanelLayout.confirmClearUserData) +
            (0..graph.maxFirstRow).map { graph.window(it).layout }
        for (page in pages) {
            val disabled = PalmPanelLayout.levelActions.toSet() + PalmAction.PREVIOUS_GROUP
            val enabled = page.buttons.indices.filter { page.buttons[it].action !in disabled }
            for (initial in page.buttons.indices) {
                var focus = initial
                val seen = mutableSetOf<Int>()
                repeat(enabled.size) {
                    focus = page.nextFocus(focus, disabled)
                    assertTrue(seen.add(focus))
                }
                assertEquals(enabled.toSet(), seen)
                assertTrue(seen.any { page.buttons[it].action == PalmAction.HOME })
            }
        }
        val settings = PalmPanelLayout.settings
        assertEquals(PalmAction.HOME, settings.buttons[settings.nextFocus(0, emptySet())].action)
        assertEquals(PalmAction.BACK, PalmPanelLayout.confirmClearUserData.buttons.first().action)
    }

    @Test fun homeIsReachableByPokeOnEveryExitPageAndNeverSharesAnotherHitTarget() {
        val graph = LevelDependencyGraph(TutorialLevels.all())
        val pages = listOf(PalmPanelLayout.game, PalmPanelLayout.lessonMenu, PalmPanelLayout.settings,
            PalmPanelLayout.confirmClearUserData) +
            (0..graph.maxFirstRow).map { graph.window(it).layout }
        val welcome = graph.window(0, PalmAction.CONTEXT).layout
        for (page in pages) {
            val home = page.buttons.single { it.action == PalmAction.HOME }
            assertTrue(page.buttons.size <= VrUiAtlas.buttons.size)
            assertTrue(home.width * page.widthMeters >= .05)
            assertTrue(home.height * page.heightMeters >= .027)
            for (other in page.buttons.filter { it != home }) {
                assertTrue("HOME overlaps $other", home.left > other.right || home.right < other.left ||
                    home.top > other.bottom || home.bottom < other.top)
            }
            val x = (home.left + home.right) / 2
            val y = (home.top + home.bottom) / 2
            val poke = PalmPoke()
            assertNull(poke.update(x, y, .04, true, .016, page).action)
            assertNull(poke.update(x, y, .004, true, .016, page).action)
            assertEquals(PalmAction.HOME, poke.update(x, y, .05, true, .016, page).action)
            // A previous exit must never activate the control behind it on the replacement page.
            assertNull(poke.update(x, y, .004, true, .016, welcome).action)
        }
    }

    @Test fun boundaryPagesHaveNoHomeTargetAndFocusOnlyCyclesThroughTheRemainingButtons() {
        val setup = PalmPanelLayout.boundarySetup
        assertEquals(listOf(PalmAction.DRAW_AREA), setup.buttons.map { it.action })
        assertEquals(listOf(PalmAction.BACK), PalmPanelLayout.drawBoundary.buttons.map { it.action })
        assertEquals(listOf(PalmAction.BACK, PalmAction.CONFIRM_AREA),
            PalmPanelLayout.reviewBoundary.buttons.map { it.action })
        assertNull(setup.hitTest(.74, .75))
        assertNull(PalmPanelLayout.drawBoundary.hitTest(.74, .83))
        assertNull(PalmPanelLayout.reviewBoundary.hitTest(.50, .83))
        assertEquals(0, PalmPanelLayout.reviewBoundary.nextFocus(1, setOf(PalmAction.CONFIRM_AREA)))
        for (layout in listOf(setup, PalmPanelLayout.drawBoundary, PalmPanelLayout.reviewBoundary)) {
            assertTrue(layout.buttons.size <= VrUiAtlas.buttons.size)
            assertTrue(layout.widthDp <= VrUiAtlas.panel.width && layout.heightDp <= VrUiAtlas.panel.height)
            for (index in layout.buttons.indices) {
                assertEquals((index + 1) % layout.buttons.size, layout.nextFocus(index, emptySet()))
            }
            for (a in layout.buttons) {
                assertEquals(a.action, layout.hitTest((a.left + a.right) * .5, (a.top + a.bottom) * .5))
                assertTrue(layout.buttons.filter { it != a }.none { b ->
                    a.left <= b.right && a.right >= b.left && a.top <= b.bottom && a.bottom >= b.top
                })
            }
        }
    }

    @Test fun secondGroupRowsResolveToAbsoluteLevelsFourThroughSix() {
        val items = (3..5).map { VrLevelItem(it, "Level ${it + 1}", unlocked = it == 3, completed = false, current = false) }
        val panel = VrPanelState(levelItems = items, groupIndex = 1, groupCount = 2)
        assertEquals(3, panel.levelItem(PalmAction.LEVEL_1)?.index)
        assertEquals(4, panel.levelItem(PalmAction.LEVEL_2)?.index)
        assertEquals(5, panel.levelItem(PalmAction.LEVEL_3)?.index)
        assertTrue(panel.levelItem(PalmAction.LEVEL_1)!!.unlocked)
        assertFalse(panel.levelItem(PalmAction.LEVEL_2)!!.unlocked)
        assertNull(panel.levelItem(PalmAction.NEXT_GROUP))
        assertNull(panel.levelItem(PalmAction.BACK))
    }

    @Test fun absentRowDoesNotResolveToAnotherGroupsLevel() {
        val panel = VrPanelState(levelItems = listOf(VrLevelItem(3, "Fourth", true, false, true)))
        assertEquals(3, panel.levelItem(PalmAction.LEVEL_1)?.index)
        assertNull(panel.levelItem(PalmAction.LEVEL_2))
        assertNull(panel.levelItem(PalmAction.LEVEL_3))
    }

    @Test fun expeditionRowsRetainGlobalIndicesAndTheirDirectEntryType() {
        val items = (6..8).map {
            VrLevelItem(it, "Expedition ${it + 1}", unlocked = it == 6, completed = false,
                current = it == 6, hasIntroduction = false)
        }
        val panel = VrPanelState(levelItems = items, groupIndex = 2, groupCount = 3)
        listOf(PalmAction.LEVEL_1, PalmAction.LEVEL_2, PalmAction.LEVEL_3).forEachIndexed { row, action ->
            val item = requireNotNull(panel.levelItem(action))
            assertEquals(row + 6, item.index)
            assertFalse(item.hasIntroduction)
            assertEquals(row == 0, item.unlocked)
        }
    }
    @Test fun sixChapterSlotsKeepCodesAndTreeSlotsNeverResolveToLevels() {
        val indices = listOf(0, 1, 2, 6, 7, 8)
        val panel = VrPanelState(levelItems = indices.mapIndexed { row, index ->
            VrLevelItem(index, "Level", true, false, false, code = "1-${row + 1}")
        })
        assertEquals(8, panel.levelItem(PalmAction.LEVEL_6)?.index)
        assertEquals("1-6", panel.levelItem(PalmAction.LEVEL_6)?.code)
        val tree = VrPanelState(chapterItems = listOf(
            VrChapterItem(0, "移动", 3, 6, true, true),
            VrChapterItem(1, "辨认", 0, 7, false, false),
            VrChapterItem(2, "移山", 0, 1, false, false)))
        assertEquals("移山", tree.chapterItem(PalmAction.LEVEL_3)?.title)
        assertNull(tree.levelItem(PalmAction.LEVEL_1))
        assertNull(tree.chapterItem(PalmAction.LEVEL_4))
        assertNull(tree.chapterItem(PalmAction.BACK))
    }
    @Test fun nineVisibleSlotsRetainAbsoluteIdentityAcrossMapWindows() {
        val indices = listOf(2, 6, 7, 8, 3, 9, 4, 10, 5)
        val panel = VrPanelState(levelItems = indices.map { VrLevelItem(it, "Level $it", true, false, false) })
        assertEquals(4, panel.levelItem(PalmAction.LEVEL_7)?.index)
        assertEquals(10, panel.levelItem(PalmAction.LEVEL_8)?.index)
        assertEquals(5, panel.levelItem(PalmAction.LEVEL_9)?.index)
        assertNull(panel.levelItem(PalmAction.PREVIOUS_GROUP))
        assertNull(panel.levelItem(PalmAction.BACK))
        assertNull(panel.copy(levelItems = panel.levelItems.take(3)).levelItem(PalmAction.LEVEL_7))
    }

}
