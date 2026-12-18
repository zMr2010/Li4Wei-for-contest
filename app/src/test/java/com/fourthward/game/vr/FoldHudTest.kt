package com.fourthward.game.vr

import com.fourthward.game.core.FoldWorld
import com.fourthward.game.core.FoldGuidance
import com.fourthward.game.core.walkFoldRoute
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.LevelProgress
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.SliceFrame
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class FoldHudTest {
    private fun play(id: String): FourthwardGame {
        val levels = TutorialLevels.all()
        val progress = LevelProgress.forLevels(levels, levels.map { it.id }.toSet())
        return FourthwardGame(levels, progress).also { game ->
            assertTrue(game.selectLevel(levels.indexOfFirst { it.id == id }))
        }
    }

    @Test fun cardShowsEachExitAndTheLiveCueWithoutTextHintTiers() {
        for ((id, rule) in mapOf("fold-borrow" to "Ab", "fold-bell" to "abC",
                "fold-well" to "ABcD", "fold-palindrome" to "abcD")) {
            val game = play(id)
            val start = FoldHud.from(game)
            assertEquals(rule.lowercase(), start.lamps)
            assertEquals(rule, start.target)
            assertEquals(game.missionInstruction, start.message)
            assertEquals("", start.history)
            assertFalse(game.requestHint())
            assertEquals(start, FoldHud.from(game))
        }
    }

    @Test fun walkingToTheBellMakesTheFlipAvailableAndSnapshotsSurviveRestart() {
        val game = play("fold-bell")
        val start = FoldHud.from(game)
        assertEquals("", game.activeFoldPort)
        game.move(Vec3(0.0, 0.0, -FoldWorld.SPACING))
        assertEquals("A", game.activeFoldPort)
        assertTrue(game.flipFold())
        val flipped = FoldHud.from(game)
        game.restartLevel()
        assertEquals(start, FoldHud.from(game))
        assertEquals("Abc", flipped.lamps)
        assertEquals("A", flipped.history)
        assertEquals(1, flipped.flips)
        assertEquals("abC", flipped.target)
    }

    @Test fun aSuccessfulFlipReplacesTheOrderOnBothSurfacesAndLeavesTheButtonUsable() {
        for (tracked in listOf(false, true)) {
            val game = play("fold-bell")
            val run = checkNotNull(game.foldRun)
            val caption = FoldCaption()
            val speech = FoldSpeech()
            game.walkFoldRoute("W", tracked)
            val order = FoldGuidance.prompt(run)
            assertTrue(order.text.contains("反转 A"))
            assertSame(order, speech.next(order, null))
            speech.started(order)
            game.walkFoldRoute("F", tracked)
            val result = FoldHud.from(game).message
            assertTrue(result.startsWith("A 已亮。"))
            assertFalse(result.contains("反转 A"))
            assertNull(caption.update(game, .1, false))
            assertEquals(result, caption.update(game, .1, true))
            assertSame(order.rule, speech.next(FoldGuidance.prompt(run), order.clip))
            val rule = requireNotNull(order.rule)
            speech.started(rule)
            assertNull(speech.next(FoldGuidance.prompt(run), rule.clip))
            assertEquals("A", game.activeFoldPort)
            game.walkFoldRoute("F", tracked)
            assertTrue(FoldHud.from(game).message.startsWith("A 已灭。"))
            game.walkFoldRoute("Q", tracked)
            assertTrue(FoldHud.from(game).message.contains("反转 B"))
            game.walkFoldRoute("FQ", tracked)
            assertTrue(FoldHud.from(game).message.startsWith("A 已灭。"))
            game.walkFoldRoute("SW", tracked)
            assertEquals(order.text, game.missionInstruction)
            assertNull(speech.next(FoldGuidance.prompt(run), null))
        }
    }

    @Test fun pairedContactsReportEachNewStateWithoutGivingAwayTheNextMove() {
        val game = play("fold-well")
        game.walkFoldRoute("WFAWWF")
        assertTrue(FoldHud.from(game).message.startsWith("B 已灭，C 已亮。"))
        assertEquals("BC", game.activeFoldPort)
        game.walkFoldRoute("F")
        assertTrue(FoldHud.from(game).message.startsWith("B 已亮，C 已灭。"))
        val finale = play("fold-palindrome")
        finale.walkFoldRoute("WF")
        assertTrue(FoldHud.from(finale).message.startsWith("A 已亮，B 已亮。"))
        finale.walkFoldRoute("Q")
        assertFalse(FoldHud.from(finale).message.contains("已亮"))
        assertFalse(finale.flipFold())
    }

    @Test fun omegaKeepsTheWholePalindromeThenScrollsByOneContact() {
        val game = play("fold-palindrome")
        val run = checkNotNull(game.foldRun)
        // Sample the HUD at the fifteen contacts, independent of travel between them.
        fun visit(room: String) {
            val center = FoldWorld.center(run.puzzle, room)
            run.observe(center, SliceFrame(if (room == "C") PI / 2 else 0.0, center))
            assertTrue(run.flip())
        }
        val half = listOf("T", "B", "T", "C", "T", "B", "T")
        (half + "D" + half).forEach(::visit)
        val palindrome = FoldHud.from(game)
        assertEquals(15, palindrome.flips)
        assertEquals("AB BC AB C AB BC AB D AB BC AB C AB BC AB", palindrome.history)
        assertEquals(palindrome.target, palindrome.lamps)
        visit("B")
        val next = FoldHud.from(game)
        assertEquals(16, next.flips)
        assertEquals(palindrome.history.substringAfter(' ') + " BC", next.history)
    }

    @Test fun lookingDownPausesTheSixSecondCaptionAndRetryReplaysIt() {
        val game = play("fold-borrow")
        val caption = FoldCaption()
        val line = game.missionInstruction!!
        repeat(30) { assertEquals(line, caption.update(game, .1, true)) }
        repeat(100) { assertNull(caption.update(game, .1, false)) }
        repeat(30) { assertEquals(line, caption.update(game, .1, true)) }
        assertNull(caption.update(game, .1, true))
        assertEquals(line, FoldHud.from(game).message)
        game.restartLevel()
        assertEquals(line, caption.update(game, .1, true))
        assertFalse(game.requestHint())
        assertEquals(line, FoldHud.from(game).message)
    }

    @Test fun portNamedButtonAndTutorialKeepSeparateLabels() {
        val guide = VrGuideButton(false, false, null)
        assertEquals("显示三维教程", guide.label)
        assertEquals("收起三维教程", guide.copy(open = true).label)
        val flip = guide.copy(flip = "B")
        assertEquals("反转 B", flip.label)
        assertEquals("反转 AB", flip.copy(flip = "AB").label)
    }

    @Test fun subtitleCardAndTouchableButtonRemainSeparateInTheView() {
        val layout = PalmPanelLayout.tutorialButton
        for (degrees in listOf(18.1, 24.0, 33.0, 45.0)) {
            val pitch = Math.toRadians(-degrees) / 2
            val head = VrTrackingMath.head(floatArrayOf(0f, 1.65f, 0f,
                sin(pitch).toFloat(), 0f, 0f, cos(pitch).toFloat()))!!
            val view = LookDownHud().update(head, .12)!!.forFold()
            val caption = LookDownHud.captionPose(VrPose(head.position, head.right, head.up, head.normal))
            fun elevation(point: Vec3) = (point - head.position).let { it.y / it.length() }
            val bottom = caption.position - caption.up * (.88 * 56 / 640 / 2)
            val cardHalf = .87 * VrHudAtlas.tutorial.height / VrHudAtlas.tutorial.width / 2
            val buttonTop = view.button.position + view.button.up * (layout.heightMeters / 2)
            assertTrue(elevation(bottom) > elevation(view.card.position + view.card.up * cardHalf))
            // Include the card's downward entrance offset.
            assertTrue(elevation(view.card.position - view.card.up * (cardHalf + .009)) > elevation(buttonTop))
            val dock = view.buttonDock()!!
            val tip = VrTrackingMath.pointer(view.button.position, dock.pose, layout.widthMeters, layout.heightMeters)
            assertEquals(.5, tip.x, 1e-9)
            assertEquals(.5, tip.y, 1e-9)
            assertEquals(0.0, tip.depthMeters, 1e-9)
            assertEquals(PalmAction.SHOW_TUTORIAL, layout.hitTest(tip.x, tip.y))
            assertNull(view.copy(opacity = .79).buttonDock())
        }
    }
}
