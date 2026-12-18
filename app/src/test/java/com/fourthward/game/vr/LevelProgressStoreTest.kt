package com.fourthward.game.vr

import android.content.SharedPreferences
import com.fourthward.game.core.LevelProgress
import com.fourthward.game.core.TutorialLevels
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class LevelProgressStoreTest {
    private val ids = listOf("walk", "turn", "around")

    @Test fun aFreshInstallStartsAtTheFirstLessonWithoutFreeSelection() {
        val levels = TutorialLevels.all()
        val store = LevelProgressStore(MemoryPreferences().preferences)
        val progress = store.loadLevels(levels)
        assertEquals(0, progress.completedCount)
        assertEquals(listOf(0), levels.indices.filter(progress::isUnlocked))
        assertEquals(LevelProgressStore.ResumeLevel(0, returning = false), store.loadResume(levels, progress))
    }

    @Test fun saveAndReloadPreserveCompletedIdsWithoutRetainingLiveProgress() {
        val memory = MemoryPreferences()
        val store = LevelProgressStore(memory.preferences)
        assertEquals(0, store.load(ids).completedCount)
        val progress = LevelProgress(ids)
        progress.recordCompletion(0)
        store.save(progress)
        progress.recordCompletion(1)
        assertEquals(setOf("walk"), LevelProgressStore(memory.preferences).load(ids).completedIds)
        store.save(progress)
        assertEquals(setOf("walk", "turn"), store.load(ids).completedIds)
        assertTrue(store.load(ids).isUnlocked(2))
    }

    @Test fun aSaveFromBeforeHeroAudioAlsoWelcomesTheHeroWithoutReplayingVictory() {
        val levels = TutorialLevels.all()
        val memory = MemoryPreferences()
        memory.values["schema_version"] = 1
        memory.values["completed_level_ids"] = levels.map { it.id }.toSet()
        val store = LevelProgressStore(memory.preferences)
        val saved = store.loadLevels(levels)
        val home = HomeNavigation(store.loadResume(levels, saved), saved)
        assertTrue(home.heroAtLaunch)
        assertFalse(home.victoryPending)
        assertFalse(home.returnFromLevel(0, completed = true))
        assertTrue(store.clearUserData(MemoryPreferences().preferences))
        val empty = store.loadLevels(levels)
        assertFalse(HomeNavigation(store.loadResume(levels, empty), empty).heroAtLaunch)
    }

    @Test fun missingUnknownAndMalformedSchemasLoadFreshProgress() {
        val memory = MemoryPreferences()
        val store = LevelProgressStore(memory.preferences)
        memory.values["completed_level_ids"] = ids.toSet()
        for (schema in listOf(null, 0, 2, "invalid")) {
            memory.values["schema_version"] = schema
            assertEquals(0, store.load(ids).completedCount)
        }
        memory.values["schema_version"] = 1
        memory.values["completed_level_ids"] = "invalid"
        assertEquals(0, store.load(ids).completedCount)
    }

    @Test fun storedUnknownIdsAndGapsAreSanitizedWithoutModifyingPreferences() {
        val memory = MemoryPreferences()
        val savedIds = mutableSetOf("walk", "around", "removed-level")
        memory.values["schema_version"] = 1
        memory.values["completed_level_ids"] = savedIds
        val progress = LevelProgressStore(memory.preferences).load(ids)
        assertEquals(setOf("walk"), progress.completedIds)
        assertEquals(setOf("walk", "around", "removed-level"), savedIds)
        savedIds.clear()
        assertEquals(setOf("walk"), progress.completedIds)
    }

    @Test fun oldNineLevelSaveResumesAtTheNewLessonAndUnlocksBothRoutesWithoutLosingClears() {
        val memory = MemoryPreferences()
        val levels = TutorialLevels.all()
        val oldIds = levels.take(9).map { it.id }.toSet()
        memory.values["schema_version"] = 1
        memory.values["completed_level_ids"] = oldIds
        val store = LevelProgressStore(memory.preferences)
        val progress = store.loadLevels(levels)
        assertEquals(oldIds, progress.completedIds)
        assertEquals(LevelProgressStore.ResumeLevel(10), store.loadResume(levels, progress))
        store.saveResume("stone-flank", showLesson = false)
        assertEquals(LevelProgressStore.ResumeLevel(10), store.loadResume(levels, progress))
        assertFalse(progress.recordCompletion(9))
        assertFalse(progress.recordCompletion(11))
        assertTrue(progress.recordCompletion(10))
        assertTrue(progress.isUnlocked(9))
        assertTrue(progress.isUnlocked(11))
        assertFalse(progress.isUnlocked(12))
        assertTrue(progress.recordCompletion(9))
        store.save(progress)
        val loaded = store.loadLevels(levels)
        assertEquals(oldIds + setOf("fold-borrow", "stone-flank"), loaded.completedIds)
        assertEquals(LevelProgressStore.ResumeLevel(9, false), store.loadResume(levels, loaded))
        assertTrue(loaded.isUnlocked(11))
        assertFalse(loaded.isUnlocked(12))
    }

    @Test fun retiringOldLevelsPreservesTheOtherChaptersAndResumesAtTheFirstStone() {
        val levels = TutorialLevels.all()
        val retained = levels.filter { it.stone == null }.map { it.id }.toSet()
        val retired = setOf("motion-normal", "motion-oblique", "motion-box", "motion-follow", "motion-drift", "motion-gates",
            "press-wings", "press-sail", "press-window", "press-key", "press-lantern", "press-chord",
            "stone-elbow", "stone-brace", "stone-return", "stone-fork", "stone-axis")
        for (old in retired) {
            val memory = MemoryPreferences()
            memory.values["schema_version"] = 1
            memory.values["completed_level_ids"] = retained + retired
            val store = LevelProgressStore(memory.preferences)
            store.saveResume(old, showLesson = false)
            val loaded = store.loadLevels(levels)
            assertEquals(retained, loaded.completedIds)
            assertTrue(loaded.isUnlocked(9))
            assertFalse(loaded.isCompleted(9))
            assertEquals(LevelProgressStore.ResumeLevel(9), store.loadResume(levels, loaded))
            assertTrue(loaded.recordCompletion(9))
            store.save(loaded)
            assertEquals(retained + "stone-flank", store.loadLevels(levels).completedIds)
        }
    }

    @Test fun foldSavesUseStableIdsAndResumeTheSelectedBranchAcrossReopens() {
        val memory = MemoryPreferences()
        val levels = TutorialLevels.all()
        val store = LevelProgressStore(memory.preferences)
        val oldIds = levels.take(10).map { it.id }.toSet()
        store.save(LevelProgress.forLevels(levels, oldIds))
        var progress = store.loadLevels(levels)
        assertEquals(LevelProgressStore.ResumeLevel(10), store.loadResume(levels, progress))
        for (index in 10..13) {
            store.saveResume(levels[index].id, showLesson = false)
            val reopened = LevelProgressStore(memory.preferences)
            progress = reopened.loadLevels(levels)
            assertEquals(LevelProgressStore.ResumeLevel(index, false), reopened.loadResume(levels, progress))
            assertTrue(progress.recordCompletion(index))
            reopened.save(progress)
        }
        assertEquals(oldIds + setOf("fold-borrow", "fold-bell", "fold-well", "fold-palindrome"),
            store.loadLevels(levels).completedIds)
        assertEquals("fold-palindrome", memory.values["last_level_id"])
    }

    @Test fun lastEnteredLevelAndLessonPhaseAreCommittedAndSurviveRecreatingTheStore() {
        val memory = MemoryPreferences()
        val levels = TutorialLevels.all()
        val store = LevelProgressStore(memory.preferences)
        val cleared = setOf("walk", "turn", "around", "hypersphere", "tesseract", "ambiguity", "fold-borrow")
        store.save(LevelProgress.forLevels(levels, cleared))
        store.saveResume("stone-flank", showLesson = true)
        val reopened = LevelProgressStore(memory.preferences)
        val progress = reopened.loadLevels(levels)
        val index = levels.indexOfFirst { it.id == "stone-flank" }
        assertEquals(LevelProgressStore.ResumeLevel(index, true), reopened.loadResume(levels, progress))
        store.saveResume("stone-flank", showLesson = false)
        assertEquals(LevelProgressStore.ResumeLevel(index, false), reopened.loadResume(levels, progress))
        assertEquals(cleared, reopened.loadLevels(levels).completedIds)
        assertEquals(3, memory.commits)
    }

    @Test fun firstLaunchShowsStartAndEnteringTheFirstLevelCreatesAContinueTargetBeforeAnyClear() {
        val memory = MemoryPreferences()
        val levels = TutorialLevels.all()
        val store = LevelProgressStore(memory.preferences)
        val progress = store.loadLevels(levels)
        val fresh = store.loadResume(levels, progress)
        assertEquals(LevelProgressStore.ResumeLevel(0, showLesson = true, returning = false), fresh)
        assertEquals(0, memory.commits)

        store.saveResume(levels.first().id, showLesson = false)
        assertEquals(LevelProgressStore.ResumeLevel(0, showLesson = false, returning = true),
            LevelProgressStore(memory.preferences).loadResume(levels, progress))
        assertEquals(1, memory.commits)
    }

    @Test fun aLegacyOrInvalidResumeFallsBackToTheFirstIncompleteTutorial() {
        val memory = MemoryPreferences()
        val levels = TutorialLevels.all()
        val store = LevelProgressStore(memory.preferences)
        store.save(LevelProgress.forLevels(levels, setOf("walk", "turn", "around")))
        val progress = store.loadLevels(levels)
        val fallback = LevelProgressStore.ResumeLevel(levels.indexOfFirst { it.id == "hypersphere" })
        assertEquals(fallback, store.loadResume(levels, progress))
        store.saveResume("motion-gates", showLesson = false)
        assertEquals(fallback, store.loadResume(levels, progress))
        store.saveResume("removed", showLesson = false)
        assertEquals(fallback, store.loadResume(levels, progress))
    }

    @Test fun resetClearsBothStoresAndStartsWithRequiredPracticeAndFirstVisitFilm() {
        val progress = MemoryPreferences()
        val ui = MemoryPreferences()
        val levels = TutorialLevels.all()
        val store = LevelProgressStore(progress.preferences)
        store.save(LevelProgress.forLevels(levels, levels.map { it.id }.toSet()))
        store.saveResume("fold-palindrome", showLesson = false)
        ui.values.putAll(mapOf(
            "dark_mode" to true, "hand_mode" to HandSetup.CONTROLLER_MODE,
            "has_launched_vr" to true, "opening_pv_watched" to true, "opening_pv_position_ms" to 47_000, "obsolete" to 42,
        ))

        assertTrue(store.clearUserData(ui.preferences))
        assertTrue(progress.values.isEmpty())
        assertTrue(ui.values.isEmpty())
        assertEquals(3, progress.commits)
        assertEquals(1, ui.commits)
        val reopened = LevelProgressStore(progress.preferences)
        val fresh = reopened.loadLevels(levels)
        val resume = reopened.loadResume(levels, fresh)
        assertEquals(0, fresh.completedCount)
        assertEquals(LevelProgressStore.ResumeLevel(0, showLesson = true, returning = false), resume)
        val skippable = HandSetup.maySkip(ui.values["has_launched_vr"] == true, resume.returning, ui.values["hand_mode"])
        assertFalse(skippable)
        assertFalse(InputHints(ui.values["hand_mode"] == HandSetup.CONTROLLER_MODE).controllerMode)
        assertTrue(OpeningSequence.firstVisit(ui.values["opening_pv_watched"] as? Boolean, skippable))
    }

    @Test fun failedResetOfEitherStoreRestoresTheSessionAndCanBeRetried() {
        for (failUi in listOf(true, false)) {
            val progress = MemoryPreferences()
            val ui = MemoryPreferences()
            val store = LevelProgressStore(progress.preferences)
            store.save(LevelProgress(ids).apply { recordCompletion(0) })
            store.saveResume("turn", showLesson = false)
            ui.values.putAll(mapOf("hand_mode" to "POKE", "has_launched_vr" to true))
            val oldProgress = progress.values.toMap()
            val oldUi = ui.values.toMap()
            (if (failUi) ui else progress).failNextCommit = true

            assertFalse(store.clearUserData(ui.preferences))
            assertEquals(oldProgress, progress.values)
            assertEquals(oldUi, ui.values)
            assertTrue(store.clearUserData(ui.preferences))
            assertTrue(progress.values.isEmpty())
            assertTrue(ui.values.isEmpty())
        }
    }

    /** Interface-only fake: these JVM tests do not need an Android runtime or Mockito. */
    private class MemoryPreferences {
        val values = mutableMapOf<String, Any?>()
        var failNextCommit = false
        var commits = 0
            private set
        val preferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getAll" -> values.toMap()
                "getInt" -> values[args!![0] as String]?.let { it as Int } ?: args[1]
                "getStringSet" -> values[args!![0] as String]?.let { it as Set<*> } ?: args[1]
                "getString" -> values[args!![0] as String]?.let { it as String } ?: args[1]
                "getBoolean" -> values[args!![0] as String]?.let { it as Boolean } ?: args[1]
                "edit" -> editor()
                else -> error("Unexpected preference call: ${method.name}")
            }
        } as SharedPreferences

        private fun editor(): SharedPreferences.Editor {
            val pending = mutableMapOf<String, Any?>()
            var clear = false
            return Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java),
            ) { proxy, method, args ->
                when (method.name) {
                    "clear" -> {
                        clear = true
                        proxy
                    }
                    "putInt", "putStringSet", "putString", "putBoolean", "putLong", "putFloat" -> {
                        pending[args!![0] as String] = args[1]
                        proxy
                    }
                    "commit" -> {
                        if (clear) values.clear()
                        values.putAll(pending)
                        commits++
                        val ok = !failNextCommit
                        failNextCommit = false
                        ok
                    }
                    else -> error("Unexpected editor call: ${method.name}")
                }
            } as SharedPreferences.Editor
        }
    }
}
