package com.fourthward.game.core

/** Navigation only. The caller resets input on each page change and owns persistent data. */
class SettingsMenu {
    enum class Result { IGNORED, PAGE_CHANGED, DRAW_AREA, CLEAR_USER_DATA }

    var layout: PalmPanelSpec? = null
        private set
    val visible: Boolean get() = layout != null
    val confirming: Boolean get() = layout === PalmPanelLayout.confirmClearUserData

    private var focus = PalmAction.SETTINGS
    val initialSelection: Int get() = (layout ?: PalmPanelLayout.game).buttons.indexOfFirst { it.action == focus }

    fun close() {
        layout = null
        focus = PalmAction.SETTINGS
    }

    /** Accept distinct activation events only. A queued action from the previous page is inert. */
    fun handle(action: PalmAction): Result {
        val page = layout
        if (page == null) {
            if (action != PalmAction.SETTINGS) return Result.IGNORED
            layout = PalmPanelLayout.settings
            focus = PalmAction.DRAW_AREA
            return Result.PAGE_CHANGED
        }
        if (page.buttons.none { it.action == action }) return Result.IGNORED
        return when (action) {
            PalmAction.DRAW_AREA -> {
                focus = action
                Result.DRAW_AREA
            }
            PalmAction.CLEAR_USER_DATA -> {
                layout = PalmPanelLayout.confirmClearUserData
                focus = PalmAction.BACK
                Result.PAGE_CHANGED
            }
            PalmAction.BACK -> {
                if (confirming) {
                    layout = PalmPanelLayout.settings
                    focus = PalmAction.BACK
                } else close()
                Result.PAGE_CHANGED
            }
            PalmAction.CONFIRM_CLEAR_USER_DATA -> {
                // Consume the confirmation before reporting it, even if clearing later fails.
                close()
                Result.CLEAR_USER_DATA
            }
            else -> Result.IGNORED
        }
    }
}
