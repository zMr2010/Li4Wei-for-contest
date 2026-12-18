package com.fourthward.game.vr

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.fourthward.game.core.LevelCatalog
import com.fourthward.game.core.LevelProgress
import com.fourthward.game.core.TutorialLevel

internal fun uiPreferencesFor(context: Context): SharedPreferences =
    context.applicationContext.getSharedPreferences("ui_preferences", Context.MODE_PRIVATE)

/** Stores clears and the most recently entered level by stable ID. */
class LevelProgressStore internal constructor(
    private val preferences: SharedPreferences,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE),
    )

    internal data class ResumeLevel(val index: Int, val showLesson: Boolean = true, val returning: Boolean = true)

    private fun savedIds(): Set<String> = try {
        if (preferences.getInt(KEY_SCHEMA, 0) == SCHEMA_VERSION) {
            preferences.getStringSet(KEY_COMPLETED, emptySet())?.toSet().orEmpty()
        } else emptySet()
    } catch (_: ClassCastException) {
        emptySet()
    }

    fun load(levelIds: List<String>): LevelProgress = LevelProgress(levelIds, savedIds())
    fun loadLevels(levels: List<TutorialLevel>): LevelProgress = LevelProgress.forLevels(levels, savedIds())

    internal fun loadResume(levels: List<TutorialLevel>, progress: LevelProgress): ResumeLevel {
        val savedId = try {
            preferences.getString(KEY_LAST_LEVEL, null)
        } catch (_: ClassCastException) {
            null
        }
        val savedIndex = levels.indexOfFirst { it.id == savedId }
        if (progress.isUnlocked(savedIndex)) {
            val showLesson = try {
                preferences.getBoolean(KEY_LAST_LEVEL_LESSON, true)
            } catch (_: ClassCastException) {
                true
            }
            return ResumeLevel(savedIndex, showLesson)
        }
        val tutorials = LevelCatalog(levels).tutorialIndices
        val index = tutorials.firstOrNull { progress.isUnlocked(it) && !progress.isCompleted(it) }
            ?: tutorials.lastOrNull(progress::isUnlocked) ?: 0
        return ResumeLevel(index, returning = progress.completedCount > 0)
    }

    fun save(progress: LevelProgress) {
        val saved = preferences.edit()
            .putInt(KEY_SCHEMA, SCHEMA_VERSION)
            .putStringSet(KEY_COMPLETED, progress.completedIds)
            .commit()
        if (!saved) Log.e(TAG, "Could not save level clears")
    }

    fun saveResume(levelId: String, showLesson: Boolean) {
        // Write the level and its phase together before entering the new scene.
        val saved = preferences.edit()
            .putString(KEY_LAST_LEVEL, levelId)
            .putBoolean(KEY_LAST_LEVEL_LESSON, showLesson)
            .commit()
        if (!saved) Log.e(TAG, "Could not save current level: $levelId")
    }

    /** Called on the serialized XR frame. Only restart once both files have reached disk. */
    internal fun clearUserData(ui: SharedPreferences): Boolean {
        val oldUi = ui.all
        val oldProgress = preferences.all
        // commit() updates the in-process cache even on a failed write. Restore both
        // snapshots on failure so the current session can still save and retry.
        if (!ui.commitContents()) {
            ui.commitContents(oldUi)
            return false
        }
        if (!preferences.commitContents()) {
            preferences.commitContents(oldProgress)
            ui.commitContents(oldUi)
            return false
        }
        return true
    }

    private fun SharedPreferences.commitContents(contents: Map<String, *>? = null): Boolean = try {
        val editor = edit().clear()
        if (contents != null) for ((key, value) in contents) when (value) {
            is String -> editor.putString(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
        }
        editor.commit()
    } catch (_: RuntimeException) {
        false
    }

    private companion object {
        const val TAG = "FourthwardXR/Progress"
        const val PREFERENCES_NAME = "level_progress"
        const val KEY_SCHEMA = "schema_version"
        const val KEY_COMPLETED = "completed_level_ids"
        const val KEY_LAST_LEVEL = "last_level_id"
        const val KEY_LAST_LEVEL_LESSON = "last_level_in_lesson"
        const val SCHEMA_VERSION = 1
    }
}
