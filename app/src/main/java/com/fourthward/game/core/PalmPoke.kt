package com.fourthward.game.core

enum class PalmAction {
    RESET_ANGLE, TOGGLE_REFERENCE, CONTEXT, LEVEL_LIST, BACK,
    /** Visible map slots; the viewport maps them to stable absolute level indices. */
    LEVEL_1, LEVEL_2, LEVEL_3, LEVEL_4, LEVEL_5, LEVEL_6, LEVEL_7, LEVEL_8, LEVEL_9,
    PREVIOUS_GROUP, NEXT_GROUP, TOGGLE_THEME, DRAW_AREA, CONFIRM_AREA,
    SELECT_CONTROLLER, SHOW_TUTORIAL,
    SETTINGS, CLEAR_USER_DATA, CONFIRM_CLEAR_USER_DATA, HOME,
}

/** Normalized panel coordinates with positive depth in front of the panel. */
data class PalmPointerPosition(val x: Double, val y: Double, val depthMeters: Double)

/** The UI and physical contact detector consume these same panel-local rectangles. */
data class NormalizedButtonRect(
    val action: PalmAction,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite())
        require(left >= 0.0 && top >= 0.0 && right <= 1.0 && bottom <= 1.0)
        require(right > left && bottom > top)
    }

    val width: Double get() = right - left
    val height: Double get() = bottom - top
    fun contains(x: Double, y: Double) = x.isFinite() && y.isFinite() && x in left..right && y in top..bottom
}

/** One layout drives both the rendered surface and physical poke coordinates. */
data class PalmPanelSpec(
    val widthDp: Int,
    val heightDp: Int,
    val widthMeters: Double,
    val buttons: List<NormalizedButtonRect>,
) {
    init {
        require(widthDp > 0 && heightDp > 0)
        require(widthMeters.isFinite() && widthMeters > 0.0)
        require(buttons.map { it.action }.distinct().size == buttons.size)
    }
    val heightMeters: Double get() = widthMeters * heightDp / widthDp
    fun hitTest(x: Double, y: Double): PalmAction? = buttons.firstOrNull { it.contains(x, y) }?.action

    // Preserve authored row order (the route climbs upwards), reading each row left to right.
    private val focusOrder = buttons.indices.groupBy { buttons[it].top }.values.flatMap { row ->
        row.sortedBy { buttons[it].left }
    }

    fun nextFocus(current: Int, disabled: Set<PalmAction>): Int {
        val start = focusOrder.indexOf(current)
        for (offset in 1..focusOrder.size) {
            val index = focusOrder[(start + offset) % focusOrder.size]
            if (buttons[index].action !in disabled) return index
        }
        return current
    }
}

object PalmPanelLayout {
    const val WIDTH_DP = 400
    const val HEIGHT_DP = 220
    const val WIDTH_METERS = 0.18
    const val HEIGHT_METERS = WIDTH_METERS * HEIGHT_DP / WIDTH_DP

    val buttons: List<NormalizedButtonRect> = listOf(
        NormalizedButtonRect(PalmAction.RESET_ANGLE, 0.04, 0.20, 0.32, 0.86),
        NormalizedButtonRect(PalmAction.TOGGLE_REFERENCE, 0.36, 0.20, 0.64, 0.86),
        NormalizedButtonRect(PalmAction.CONTEXT, 0.68, 0.20, 0.96, 0.86),
    )

    val lesson = PalmPanelSpec(WIDTH_DP, HEIGHT_DP, WIDTH_METERS, buttons)
    val lessonMenu = PalmPanelSpec(400, 280, 0.18, listOf(
        NormalizedButtonRect(PalmAction.RESET_ANGLE, .04, .18, .32, .70),
        NormalizedButtonRect(PalmAction.TOGGLE_REFERENCE, .36, .18, .64, .70),
        NormalizedButtonRect(PalmAction.CONTEXT, .68, .18, .96, .70),
        NormalizedButtonRect(PalmAction.LEVEL_LIST, .04, .73, .32, .95),
        NormalizedButtonRect(PalmAction.TOGGLE_THEME, .36, .73, .64, .95),
        NormalizedButtonRect(PalmAction.HOME, .68, .73, .96, .95),
    ))
    private const val MENU_HEIGHT = 340
    val game = PalmPanelSpec(400, MENU_HEIGHT, WIDTH_METERS, listOf(
        NormalizedButtonRect(PalmAction.RESET_ANGLE, .04, .20, .48, .46),
        NormalizedButtonRect(PalmAction.TOGGLE_REFERENCE, .52, .20, .96, .46),
        NormalizedButtonRect(PalmAction.CONTEXT, .04, .50, .48, .74),
        NormalizedButtonRect(PalmAction.LEVEL_LIST, .52, .50, .96, .74),
        NormalizedButtonRect(PalmAction.TOGGLE_THEME, .04, .78, .32, .98),
        NormalizedButtonRect(PalmAction.SETTINGS, .68, .78, .96, .98),
        NormalizedButtonRect(PalmAction.HOME, .36, .78, .64, .98),
    ))
    // Keep all three pages at the same physical size. The opening gesture lands on
    // the safe side of the next page: Settings -> Back, Clear user data -> Cancel.
    val settings = PalmPanelSpec(400, MENU_HEIGHT, WIDTH_METERS, listOf(
        NormalizedButtonRect(PalmAction.DRAW_AREA, .04, .21, .48, .52),
        NormalizedButtonRect(PalmAction.CLEAR_USER_DATA, .04, .62, .46, .94),
        NormalizedButtonRect(PalmAction.BACK, .54, .62, .96, .94),
        NormalizedButtonRect(PalmAction.HOME, .52, .21, .96, .52),
    ))
    val confirmClearUserData = PalmPanelSpec(400, MENU_HEIGHT, WIDTH_METERS, listOf(
        NormalizedButtonRect(PalmAction.BACK, .04, .62, .46, .94),
        NormalizedButtonRect(PalmAction.CONFIRM_CLEAR_USER_DATA, .54, .62, .96, .94),
        NormalizedButtonRect(PalmAction.HOME, .60, .02, .96, .29),
    ))
    val tutorialButton = PalmPanelSpec(360, 88, .22, listOf(
        NormalizedButtonRect(PalmAction.SHOW_TUTORIAL, .0, .0, 1.0, 1.0),
    ))
    val boundarySetup = PalmPanelSpec(560, 172, .38, listOf(
        NormalizedButtonRect(PalmAction.DRAW_AREA, .28, .57, .72, .93),
    ))
    val drawBoundary = PalmPanelSpec(560, 244, .34, listOf(
        NormalizedButtonRect(PalmAction.BACK, .28, .72, .72, .95),
    ))
    val reviewBoundary = PalmPanelSpec(560, 244, .34, listOf(
        NormalizedButtonRect(PalmAction.BACK, .04, .72, .48, .95),
        NormalizedButtonRect(PalmAction.CONFIRM_AREA, .52, .72, .96, .95),
    ))

    val levelActions = listOf(PalmAction.LEVEL_1, PalmAction.LEVEL_2, PalmAction.LEVEL_3,
        PalmAction.LEVEL_4, PalmAction.LEVEL_5, PalmAction.LEVEL_6,
        PalmAction.LEVEL_7, PalmAction.LEVEL_8, PalmAction.LEVEL_9)
    val chapters = PalmPanelSpec(600, 460, .30, listOf(
        NormalizedButtonRect(PalmAction.LEVEL_1, .28, .19, .72, .40),
        NormalizedButtonRect(PalmAction.LEVEL_2, .04, .57, .48, .78),
        NormalizedButtonRect(PalmAction.LEVEL_3, .52, .57, .96, .78),
        NormalizedButtonRect(PalmAction.BACK, .30, .85, .70, .95),
    ))
    private val chapterLayouts = (1..7).associateWith { count ->
        PalmPanelSpec(600, 460, .30, (0 until count).map { slot ->
            val column = if (count <= 3) 0 else slot % 2
            val row = if (count <= 3) slot else slot / 2
            val left = if (count <= 3) .04 else .04 + column * .48
            val right = if (count <= 3) .96 else left + .44
            val top = .20 + row * if (count == 7) .16 else .21
            val height = if (count == 7) .135 else .17
            NormalizedButtonRect(levelActions[slot], left, top, right, top + height)
        } + NormalizedButtonRect(PalmAction.BACK, .30, .85, .70, .95))
    }
    val levels: PalmPanelSpec = chapterLayouts.getValue(6)
    fun chapterLevels(count: Int): PalmPanelSpec = chapterLayouts.getValue(count)

    fun inPanel(x: Double, y: Double) = x.isFinite() && y.isFinite() && x in 0.0..1.0 && y in 0.0..1.0
    fun hitTest(x: Double, y: Double): PalmAction? = buttons.firstOrNull { it.contains(x, y) }?.action
}

data class PalmPokeResult(
    val hoveredAction: PalmAction? = null,
    val pressedAction: PalmAction? = null,
    /** Exactly one confirmation on withdrawal, never on the inward stroke. */
    val action: PalmAction? = null,
    /** A locked card or a gap may start a scroll, but cannot become a click. */
    val contactStarted: Boolean = false,
)

/** Panel-local, single-finger contact. Distances are physical metres, including on scaled panels. */
class PalmPoke {
    private var previous: PalmPointerPosition? = null
    private var needsLift = false
    private var start: PalmPointerPosition? = null
    private var dragOrigin: PalmPointerPosition? = null
    private var target: PalmAction? = null
    private var activeLayout: PalmPanelSpec? = null
    private var activeScale = 1.0
    private var disabledActions: Set<PalmAction> = emptySet()
    // Keep the marker on the actual button while the fingertip travels through the panel.
    val contactPoint get() = start?.takeIf { target != null }
    val captured get() = start != null
    var dragging = false
        private set

    fun reset() {
        previous = null
        needsLift = false
        start = null
        dragOrigin = null
        target = null
        dragging = false
        activeLayout = null
        disabledActions = emptySet()
    }

    fun update(
        normalizedX: Double,
        normalizedY: Double,
        signedDepthMeters: Double,
        valid: Boolean,
        dt: Double,
        layout: PalmPanelSpec = PalmPanelLayout.lesson,
        disabled: Set<PalmAction> = emptySet(),
        scale: Double = 1.0,
        scrollable: Boolean = false,
    ): PalmPokeResult {
        if (!valid || !dt.isFinite() || dt <= 0.0 || dt > MAX_SAMPLE_GAP_SECONDS ||
            !normalizedX.isFinite() || !normalizedY.isFinite() || !signedDepthMeters.isFinite() ||
            !scale.isFinite() || scale <= 0.0) return resetResult()

        // Row contents can change under an established drag. Never transfer a pending click.
        val sameSurface = activeScale == scale && activeLayout?.widthMeters == layout.widthMeters &&
            activeLayout?.heightMeters == layout.heightMeters
        if (!sameSurface || (!(scrollable && dragging) && (activeLayout != layout || disabledActions != disabled))) {
            reset()
        }
        activeScale = scale
        activeLayout = layout
        if (disabledActions != disabled) disabledActions = disabled.toSet()

        val point = PalmPointerPosition(normalizedX, normalizedY, signedDepthMeters)
        val inPanel = PalmPanelLayout.inPanel(point.x, point.y)
        val width = layout.widthMeters * scale
        val height = layout.heightMeters * scale
        val last = previous
        previous = point
        val hover = if (inPanel && signedDepthMeters in MIN_CONTACT_DEPTH_METERS..MAX_HOVER_DEPTH_METERS)
            layout.hitTest(point.x, point.y)?.takeUnless { it in disabled } else null
        // A new page or restored tracking can appear around an already touching finger.
        // Do not turn a small depth wobble on that page into a second press.
        if (last == null && signedDepthMeters <= CONTACT_DEPTH_METERS) needsLift = true
        if (signedDepthMeters >= RELEASE_DEPTH_METERS) needsLift = false
        if (last == null || needsLift) return PalmPokeResult(hover)

        val dx = (point.x - last.x) * width
        val dy = (point.y - last.y) * height
        val dz = point.depthMeters - last.depthMeters
        if (dx * dx + dy * dy + dz * dz > MAX_SAMPLE_MOTION_METERS * MAX_SAMPLE_MOTION_METERS) return resetResult()

        val down = start
        if (down == null) {
            // Require a real approach, but a short poke starting just above the surface is valid.
            if (last.depthMeters <= CONTACT_DEPTH_METERS || point.depthMeters > CONTACT_DEPTH_METERS)
                return PalmPokeResult(hover)
            val fraction = (CONTACT_DEPTH_METERS - last.depthMeters) / dz
            // Use the first intersection, including approaches starting outside the panel.
            // A fast oblique poke can already be behind a different button at the next sample.
            val x = last.x + (point.x - last.x) * fraction
            val y = last.y + (point.y - last.y) * fraction
            if (!PalmPanelLayout.inPanel(x, y)) return PalmPokeResult(hover)
            start = PalmPointerPosition(x, y, CONTACT_DEPTH_METERS)
            dragOrigin = point
            target = layout.hitTest(x, y)?.takeUnless { it in disabled }
            return PalmPokeResult(target, target, contactStarted = true)
        }

        // Only travel along the surface constitutes a swipe. Neither penetration nor
        // lateral movement on withdrawal changes the button captured at first contact.
        val surfaceLimit = if (scrollable) RELEASE_DEPTH_METERS else CONTACT_DEPTH_METERS
        if (point.depthMeters < -SURFACE_BAND_METERS || last.depthMeters < -SURFACE_BAND_METERS ||
            !scrollable && kotlin.math.abs(dz) > DEPTH_JITTER_METERS) dragOrigin = point
        val origin = dragOrigin ?: down
        val x = (point.x - origin.x) * width
        val y = (point.y - origin.y) * height
        if (point.depthMeters < surfaceLimit && x * x + y * y > DRAG_METERS * DRAG_METERS) {
            dragging = true
            target = null
        }

        // A scroll stays captured across small bobbles as the hand follows the list.
        val lift = if (dragging && scrollable) SCROLL_RELEASE_METERS else RELEASE_DEPTH_METERS
        if (point.depthMeters >= lift) {
            val action = target
            start = null
            dragOrigin = null
            target = null
            dragging = false
            return PalmPokeResult(action ?: hover, action = action)
        }
        return PalmPokeResult(if (point.depthMeters < MIN_CONTACT_DEPTH_METERS) null else target ?: hover, target)
    }

    private fun resetResult(): PalmPokeResult {
        reset()
        return PalmPokeResult()
    }

    companion object {
        const val CONTACT_DEPTH_METERS = .012
        const val RELEASE_DEPTH_METERS = .024
        const val DRAG_METERS = .015
        private const val SCROLL_RELEASE_METERS = .030
        private const val DEPTH_JITTER_METERS = .002
        private const val SURFACE_BAND_METERS = .015
        const val MIN_CONTACT_DEPTH_METERS = -.055
        const val MAX_HOVER_DEPTH_METERS = .08
        const val MAX_SAMPLE_GAP_SECONDS = .12
        const val MAX_SAMPLE_MOTION_METERS = .20
    }
}
