package com.fourthward.game.vr

import com.fourthward.game.core.LevelProgress

/** The launch save identifies a level. Only a live, unfinished visit has an attempt to resume. */
internal class HomeNavigation(
    launch: LevelProgressStore.ResumeLevel,
    private val progress: LevelProgress,
) {
    val heroAtLaunch = progress.allCompleted
    private var celebrated = heroAtLaunch
    val victoryPending get() = progress.allCompleted && !celebrated

    var index = launch.index
        private set
    var pausedAttempt = false
        private set
    private var returning = launch.returning

    fun label(code: String): String = when {
        pausedAttempt -> "继续 $code"
        progress.isCompleted(index) -> "重玩 $code"
        returning -> "继续 $code"
        else -> "开始游戏"
    }

    /** Only the first trip home after filling the last gap in the save gets the victory line. */
    fun returnFromLevel(currentIndex: Int, completed: Boolean): Boolean {
        index = currentIndex
        pausedAttempt = !completed
        returning = true
        if (!victoryPending) return false
        celebrated = true
        return true
    }
}
