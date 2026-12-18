package com.fourthward.game.vr

import com.fourthward.game.core.*
import com.fourthward.game.vr.StoneSpeech.Action.Play
import com.fourthward.game.vr.StoneSpeech.Action.Stop
import java.io.File
import kotlin.math.PI
import org.junit.Assert.*
import org.junit.Test

class StoneSpeechTest {
    private val speech = StoneSpeech()
    private var run = StoneRun(StoneCourses.all.first())
    private val entry = "stone_flank_enter"
    private fun tick(id: String?, tier: Int = 0, finished: String? = null) =
        speech.update(run, tier, id, .1, finished)

    @Test fun onlyTheCurrentRoomCanSpeakWhenAnAutomaticLineEnds() {
        assertEquals(Play(entry), tick(entry))
        repeat(5) { assertNull(tick("stone_turn_hand")) }
        assertNull(tick("stone_side", finished = entry))
        assertEquals(Play("stone_side"), tick("stone_side"))
        repeat(100) { assertNull(tick("stone_side", finished = "stone_side")) }
        assertNull(tick(null))
        assertNull(tick(entry))
        assertNull(tick("stone_turn_hand"))
        assertEquals(Play("stone_turn_hand"), tick("stone_turn_hand"))
        assertEquals(Play(StoneSpeech.DONE), tick(StoneSpeech.DONE))
        assertNull(tick(StoneSpeech.DONE, finished = StoneSpeech.DONE))
        run = StoneRun(run.course)
        assertEquals(Play(entry), tick(entry))
    }

    @Test fun explicitHintsTakePriorityButNoisyChangesOfHeadingDoNotInterrupt() {
        val clue = "stone_flank_clue"
        val first = "stone_hint_forward_walk"
        val turn = "stone_hint_left_walk"
        assertEquals(Play(entry), tick(entry))
        assertEquals(Play(clue), tick(clue, 1))
        assertEquals(Play(first), tick(first, 2))
        repeat(12) {
            assertNull(tick(turn, 2))
            assertNull(tick(first, 2))
        }
        repeat(3) { assertNull(tick(turn, 2)) }
        assertEquals(Play(turn), tick(turn, 2))
        assertEquals(Play("stone_light_left_walk"), tick("stone_light_left_walk", 3))
        assertSame(Stop, tick(entry, 0))
        assertNull(tick(entry))
        assertEquals(Play(clue), tick(clue, 1))
        assertSame(Stop, tick(null, 2))
        repeat(8) { assertNull(tick(null, 2)) }
        speech.reset()
        assertEquals(Play(entry), tick(entry))
    }

    @Test fun closingAdviceAtANewJunctionIsQuietUntilTheNextLessonButPushingStillGetsFeedback() {
        val game = FourthwardGame(StoneCourses.levels())
        val caption = StoneCaption()
        val ahead = Vec3(.0, .0, -1.0)
        fun read() = caption.update(game, .1, true, ahead)
        assertNotNull(read())
        game.requestHint()
        assertEquals(StoneCourses.all.first().clue, read())
        game.movePlanar(ahead * 3.2)
        game.requestHint()
        assertTrue(read()!!.contains("90°"))
        game.requestHint()
        assertTrue(read()!!.contains("光点"))
        game.requestHint()
        assertEquals(0, game.hintTier)
        repeat(20) { assertNull(read()) }
        assertNull(caption.requestedHint(game))
        game.rotate(PI / 2)
        assertTrue(read()!!.contains("侧廊出现"))
        game.movePlanar(Vec3(3.2, .0, .0))
        game.movePlanar(ahead * 3.2)
        game.requestHint()
        assertNotNull(read())
        game.movePlanar(Vec3(-1.84, .0, .0))
        assertEquals(0, game.hintTier)
        assertTrue(read()!!.contains("移开"))
        game.restartLevel()
        assertEquals(StoneCourses.all.first().arrival, read())
    }

    @Test fun everyCaptionVariantHasOneDistinctPackagedRecording() {
        val lines = mutableMapOf<String, String>()
        fun record(id: String, text: String?) {
            val old = lines.put("stone_$id", checkNotNull(text) { id })
            if (old != null) assertEquals(old, text)
        }
        for (course in StoneCourses.all) {
            val suffix = course.id.removePrefix("stone-")
            record("${suffix}_enter", course.arrival)
            record("${suffix}_clue", StoneRun(course).hint(1, Vec4.ZERO, SliceFrame()))
        }
        val levels = StoneCourses.levels()
        val game = FourthwardGame(levels)
        val caption = StoneCaption()
        val ahead = Vec3(.0, .0, -1.0)
        fun read(key: String, stick: Boolean = false) = record(key, caption.update(game, .1, true, ahead, stick))
        game.movePlanar(ahead * 3.2)
        read("turn_hand")
        read("turn_stick", true)
        game.rotate(PI / 2)
        read("side")
        game.movePlanar(Vec3(3.2, .0, .0))
        read("around")
        game.movePlanar(ahead * 3.2)
        read("push")
        game.movePlanar(Vec3(-2.0, .0, .0))
        read("moved")
        repeat(20) { game.advanceStones(.1) }
        read("back")
        game.movePlanar(Vec3(-game.playerFootWorld().y, .0, .0))
        read("onward")
        game.movePlanar(ahead * 2.95)
        read("find_flag")
        game.rotate(-PI / 2)
        read("flag")
        record("done", "到达金旗。")

        fun touch(course: StoneCourse, bay: Bay, direction: Passage, side: Double = .0): StoneRun {
            val other = StoneRun(course)
            val from = bay.center + Vec4.X * side
            other.contact(from, from + direction.unit * StoneWorld.SPAN, game.playerRadius)
            return other
        }
        record("fixed", touch(run.course, Bay(forward = 1), Passage.FAR).contact)
        record("center", touch(run.course, Bay(forward = 1), Passage.FAR, 1.15).contact)
        record("jammed", touch(testTrack(jammed = true), Bay(), Passage.FAR).contact)
        val moving = touch(testTrack(), Bay(), Passage.FAR)
        // At a distance from the contact the separate slide and adjustment captions apply.
        val remote = FourthwardGame(listOf(levels[0].copy(start = Bay(forward = 1).center)))
        remote.stoneRun!!.contact(Bay(0, 1, 2).center, Bay(forward = 2).center, remote.playerRadius)
        record("sliding", caption.update(remote, .1, true, ahead))
        val past = FourthwardGame(listOf(levels[0].copy(start = Bay(forward = 1).center + Vec4.W * -1.06)))
        record("adjust", caption.update(past, .1, true, ahead))

        fun help(key: String, text: String?) {
            record("hint_$key", text)
            record("light_$key", "看脚边的光点。$text")
        }
        help("wait", moving.hint(2, Vec4.ZERO, SliceFrame()))
        help("y", run.hint(2, Bay(forward = 1).center, SliceFrame()))
        help("x", run.hint(2, Vec4.X * -.91, SliceFrame(PI / 2)))
        for ((direction, view) in listOf("forward" to ahead, "left" to Vec3(1.0, .0, .0),
                "right" to Vec3(-1.0, .0, .0), "back" to (ahead * -1.0))) {
            help("${direction}_walk", run.hint(2, Vec4.ZERO, SliceFrame(), view))
            help("${direction}_push", StoneRun(testTrack()).hint(2, Vec4.ZERO, SliceFrame(), view))
            help("${direction}_exit", run.hint(2, run.course.exit.center + Vec4.W, SliceFrame(), view))
            help("${direction}_center", run.hint(2, Bay(forward = 1).center + Vec4.W, SliceFrame(), view))
        }
        val folder = listOf("src/main", "../app/src/main", "app/src/main").map { File(it, "assets/stone_voice") }
            .first { it.isDirectory }
        val manifest = File(folder, "manifest.json").readText()
        assertEquals(56, lines.size)
        assertEquals(lines.keys, folder.listFiles()!!.filter { it.extension == "m4a" }.map { it.nameWithoutExtension }.toSet())
        for ((id, text) in lines) {
            val clip = manifest.substringAfter("\"id\": \"$id\"", "").substringBefore('}')
            assertTrue("$id $text", clip.contains("\"text\": \"$text\""))
            assertTrue(id, File(folder, "$id.m4a").length() > 4096)
        }
        assertEquals(lines.size, lines.values.distinct().size)
    }
}
