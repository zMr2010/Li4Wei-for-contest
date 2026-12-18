package com.fourthward.game.vr

import com.fourthward.game.vr.OpeningSequence.Phase
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

class OpeningSequenceTest {
    @Test fun filmPositionSurvivesColdLaunchAndPauseWithoutWritingEveryFrame() {
        val writes = mutableListOf<Int>()
        val saved = OpeningProgress(0) { writes.add(it) }
        for (ms in 0..5900 step 100) saved.record(ms)
        assertEquals(listOf(2000, 4000), writes)
        saved.record(5950, force = true)
        saved.record(5950, force = true)
        saved.record(0, force = true)
        assertEquals(listOf(2000, 4000, 5950), writes)
        assertEquals(5950, OpeningProgress.start(true, null, 0, writes.last()))
        assertEquals(5950, OpeningProgress.start(true, Phase.WAITING.name, 0, writes.last()))
        assertEquals(6170, OpeningProgress.start(true, Phase.FILM.name, 6170, writes.last()))
        assertEquals(0, OpeningProgress.start(false, null, 0, writes.last()))
    }

    @Test fun filmCheckpointsCannotSeekTheVoiceAndCorruptOrEndOfFilePositionsAreSafe() {
        for (voice in Phase.entries.filter { it.voice != null }) {
            assertEquals(400, OpeningProgress.start(false, voice.name, 400, 58_000))
        }
        for (invalid in listOf(null, "bad", -1, Int.MAX_VALUE)) {
            assertEquals(0, OpeningProgress.start(true, null, 0, invalid))
        }
        assertEquals(89_000, OpeningProgress.start(true, Phase.FILM.name, 90_000, null))
        assertEquals(0, OpeningProgress.start(true, Phase.DONE.name, 0, 34_000))
    }

    private fun OpeningSequence.step(ready: Boolean = true, media: OpeningStatus = OpeningStatus.IDLE) =
        tick(.05, ready, media)

    private fun movie() = OpeningSequence(true).apply {
        repeat(30) { step() }
        assertEquals(Phase.FILM, phase)
    }

    @Test fun victoryAndReturningHeroUseSeparateClipsWithoutRepeatingOnFocusChanges() {
        val launch = OpeningSequence(false)
        launch.step()
        assertEquals("return.m4a", launch.phase.voice)
        launch.step(media = OpeningStatus.COMPLETED)
        launch.celebrate()
        assertEquals("hero_victory.m4a", launch.phase.voice)
        launch.step(ready = false, media = OpeningStatus.PAUSED)
        val restored = OpeningSequence(false, launch.checkpoint.name, heroAtLaunch = true)
        restored.step()
        assertEquals(Phase.VICTORY, restored.phase)
        restored.step(media = OpeningStatus.COMPLETED)
        repeat(3) { restored.step(false); restored.step() }
        assertEquals(Phase.DONE, restored.phase)

        for (firstVisit in listOf(false, true)) {
            val next = OpeningSequence(firstVisit, heroAtLaunch = true)
            next.step(false)
            assertEquals(Phase.WAITING, next.phase)
            next.step()
            assertEquals("hero_return.m4a", next.phase.voice)
            assertFalse(next.inCinema)
            next.step(media = OpeningStatus.ERROR)
            assertEquals(Phase.DONE, next.phase)
            val afterFocus = OpeningSequence(false, next.checkpoint.name, heroAtLaunch = true)
            afterFocus.step()
            assertEquals(Phase.DONE, afterFocus.phase)
        }
    }

    @Test fun legacySavesAndPendingFirstRunDiffer() {
        assertTrue(OpeningSequence.firstVisit(null, previousLaunch = false))
        assertFalse(OpeningSequence.firstVisit(null, previousLaunch = true))
        assertTrue(OpeningSequence.firstVisit(false, previousLaunch = true))
        assertFalse(OpeningSequence.firstVisit(true, previousLaunch = true))
    }

    @Test fun confirmAndFocusAreRequiredAndFadeIsMonotone() {
        val launch = OpeningSequence(true)
        repeat(100) { launch.step(ready = false) }
        assertEquals(Phase.WAITING, launch.phase)
        launch.step()
        assertEquals(Phase.FADE, launch.phase)
        assertEquals(0f, launch.opacity)
        repeat(13) { launch.step() }
        val halfway = launch.opacity
        assertTrue(halfway in .40f.. .60f)
        repeat(100) { launch.step(ready = false) }
        assertEquals(halfway, launch.opacity)
        repeat(16) {
            val prior = launch.opacity
            launch.step()
            assertTrue(launch.opacity in prior..1f)
        }
        assertEquals(Phase.FILM, launch.phase)
        assertEquals(1f, launch.opacity)
    }

    @Test fun actualCompletionStartsOneArrivalAndRevealsScene() {
        val launch = movie()
        repeat(1500) { launch.step(media = OpeningStatus.PLAYING) }
        repeat(50) { launch.step(ready = false, media = OpeningStatus.PAUSED) }
        assertTrue(launch.inCinema)
        assertFalse(launch.watched)
        launch.step(media = OpeningStatus.COMPLETED)
        assertTrue(launch.watched)
        assertEquals(Phase.ARRIVAL, launch.phase)
        assertEquals(1f, launch.sceneFade)
        repeat(18) { launch.step(media = OpeningStatus.PLAYING) }
        assertEquals(0f, launch.sceneFade)
        launch.step(media = OpeningStatus.COMPLETED)
        assertEquals(Phase.DONE, launch.phase)
        repeat(10) { launch.step(false); launch.step() }
        assertEquals(Phase.DONE, launch.phase)
    }

    @Test fun interruptedFilmCannotBecomeAWelcomeBackAndFailedFilmReleasesTheScreen() {
        val interrupted = movie()
        val resumed = OpeningSequence(true, interrupted.checkpoint.name)
        assertEquals(Phase.FILM, resumed.checkpoint)
        resumed.step(false)
        assertFalse(resumed.inCinema)
        repeat(30) { resumed.step() }
        assertEquals(Phase.FILM, resumed.phase)
        resumed.step(media = OpeningStatus.ERROR)
        assertFalse(resumed.inCinema)
        assertFalse(resumed.watched)
        assertEquals(0f, resumed.sceneFade)
        resumed.step(media = OpeningStatus.ERROR)
        assertEquals(Phase.DONE, resumed.phase)
    }

    @Test fun returnIsVoiceOnlyAndDoesNotRepeatOnRecalibrationOrRecreation() {
        val launch = OpeningSequence(false)
        launch.step(false)
        assertEquals(Phase.WAITING, launch.phase)
        launch.step()
        assertEquals(Phase.RETURN, launch.phase)
        assertFalse(launch.inCinema)
        launch.step(false, OpeningStatus.PAUSED)
        assertEquals(Phase.RETURN, launch.phase)
        launch.step(media = OpeningStatus.COMPLETED)
        launch.step(false)
        launch.step()
        assertEquals(Phase.DONE, launch.phase)
        val restored = OpeningSequence(false, launch.checkpoint.name)
        restored.step()
        assertEquals(Phase.DONE, restored.phase)
        val arrival = OpeningSequence(false, Phase.ARRIVAL.name)
        arrival.step()
        assertEquals(Phase.ARRIVAL, arrival.phase)
    }

    @Test fun screenStaysUprightInFrontOfEyesAfterLookingAtFloor() {
        val pose = VrTrackingMath.head(floatArrayOf(1f, 1.65f, -2f, -.62f, 0f, 0f, .78f))!!
        val m = OpeningSequence.screen(pose)
        assertEquals(16.0 / 9, hypot(m[0], m[2]).toDouble() / m[5], 1e-6)
        assertEquals(1f, m[12], 1e-5f)
        assertEquals(1.55f, m[13], 1e-5f)
        assertEquals(-5f, m[14], 1e-5f)
        assertEquals(0f, m[1])
        assertEquals(0f, m[9])
    }
}
