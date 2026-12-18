package com.fourthward.game.vr

import com.fourthward.game.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.PI

class FoldSpeechTest {
    private val first = FoldCue.START.prompt
    private val second = FoldCue.APPROACH.prompt
    private val speech = FoldSpeech()

    @Test fun onlyNewLaunchReplaysTheSameWords() {
        assertSame(first, speech.next(first, null))
        repeat(20) { assertNull(speech.next(first, null)) }
        speech.started(first)
        assertNull(speech.next(first, first.clip))
        assertSame(second, speech.next(second, null))
        speech.started(second)
        assertNull(speech.next(first, second.clip))
        speech.leaveLevel()
        assertNull(speech.next(first, null))
        assertNull(speech.next(FoldPrompt("another_id", second.line), null))
        assertSame(first, FoldSpeech().next(first, null))
    }

    @Test fun quickMovementFinishesTheLineThenChecksOnlyTheCurrentRoom() {
        assertSame(first, speech.next(first, null))
        speech.started(first)
        assertNull(speech.next(second, null))
        val lamp = FoldCue.FIRST_SWITCH.prompt
        assertSame(lamp, speech.next(lamp, first.clip))
        speech.started(lamp)
        assertNull(speech.next(lamp, lamp.clip))
        assertSame(second, speech.next(second, null))
        speech.started(second)
        val done = FoldCue.DONE.prompt
        assertSame(done, speech.next(done, null, recap = true))
        speech.started(done)
        assertNull(speech.next(done, done.clip, recap = true))
    }

    @Test fun changedPortDoesNotRepeatTheClueAndSharedActionsAreSpokenOnceAcrossLevels() {
        val rule = FoldPrompt("rule", "提示。")
        val a = FoldPrompt("a", "反转 A。", rule)
        val b = FoldPrompt("b", "反转 B。", rule)
        assertEquals("反转 A。提示。", a.text)
        assertSame(a, speech.next(a, null))
        speech.started(a)
        assertSame(rule, speech.next(a, "a"))
        speech.started(rule)
        assertNull(speech.next(rule, null))
        assertSame(b, speech.next(b, "rule"))
        speech.started(b)
        assertNull(speech.next(b, "b"))
        speech.leaveLevel()
        val nextRule = FoldPrompt("next", "下一关。")
        assertSame(nextRule, speech.next(FoldPrompt("a", a.line, nextRule), null))
    }

    @Test fun quickFlipCancelsOnlyTheUnstartedOrderAndPreservesRuleAndReplayPolicy() {
        val run = FoldExploration(FoldPuzzles.all.single { it.id == "fold-bell" })
        val center = FoldWorld.center(run.puzzle, "T")
        run.observe(center, SliceFrame(0.0, center))
        val order = FoldGuidance.prompt(run)
        assertSame(order, speech.next(order, null))
        assertTrue(run.flip())
        assertTrue(speech.cancelPendingSwitch())
        assertFalse(speech.cancelPendingSwitch())
        val rule = requireNotNull(order.rule)
        assertSame(rule, speech.next(FoldGuidance.prompt(run), null))
        assertFalse(speech.cancelPendingSwitch())
        speech.started(rule)
        assertSame(order, speech.next(order, rule.clip))
        speech.started(order)
        assertFalse(speech.cancelPendingSwitch())
        assertNull(speech.next(FoldGuidance.prompt(run), order.clip))
        assertNull(speech.next(order, null))
    }

    @Test fun interruptedPreparationOrMissingClipDoesNotConsumeFuturePlaybackOrRetryEachFrame() {
        assertSame(first, speech.next(first, null))
        speech.leaveLevel()
        assertSame(first, speech.next(first, null))
        repeat(60) { assertNull(speech.next(first, first.clip)) }
        speech.leaveLevel()
        assertSame(first, speech.next(first, null))
    }

    @Test fun everyPromptHasMatchingOfflineAudioIncludingBothFacesAndUnalignedStations() {
        val lines = mutableMapOf<String, String>()
        fun checkLine(line: FoldPrompt) {
            val prior = lines.put(line.clip, line.line)
            if (prior != null) assertEquals(prior, line.line)
            line.rule?.let(::checkLine)
        }
        FoldCue.entries.forEach { checkLine(it.prompt) }
        for (puzzle in FoldPuzzles.all.drop(1)) {
            val run = FoldExploration(puzzle)
            fun record() = checkLine(FoldGuidance.prompt(run))
            record()
            for (id in puzzle.nodes.keys) for (angle in listOf(0.0, PI / 4, PI / 2)) {
                val center = FoldWorld.center(puzzle, id)
                run.observe(center, SliceFrame(angle, center))
                record()
            }
            run.completed = true
            record()
        }
        val folder = listOf("src/main", "../app/src/main", "app/src/main").map { File(it, "assets/fold_voice") }
            .first { it.isDirectory }
        val manifest = File(folder, "manifest.json").readText()
        assertEquals(40, lines.size)
        assertEquals(lines.keys, folder.listFiles()!!.filter { it.extension == "m4a" }.map { it.nameWithoutExtension }.toSet())
        for ((id, text) in lines) {
            val clip = manifest.substringAfter("\"id\": \"$id\"", "").substringBefore('}')
            assertTrue(id, clip.contains("\"text\": \"$text\""))
            assertTrue(id, File(folder, "$id.m4a").length() > 4096)
        }
    }
}
