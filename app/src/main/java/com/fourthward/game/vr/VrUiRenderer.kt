package com.fourthward.game.vr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.LevelMapWindow
import com.fourthward.game.core.LessonGesture
import com.fourthward.game.core.GeometryTopic
import com.fourthward.game.core.MotionTopic
import com.fourthward.game.core.ObjectiveNode
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.PalmPanelSpec
import com.fourthward.game.core.PalmPointerPosition
import com.fourthward.game.core.SwipeGuide
import com.fourthward.game.core.UiThemeMode
import com.fourthward.game.core.Vec3
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Orthonormal OpenXR world basis; normal is local+Z (front of the panel). */
data class VrPose(val position: Vec3, val right: Vec3, val up: Vec3, val normal: Vec3)

data class VrTutorialStatus(
    val title: String,
    val levelCode: String,
    val completed: Boolean,
    val keyboardMode: Boolean,
    val objectives: List<ObjectiveNode>,
    val manualHint: String? = null,
    val observationAngle: Int? = null,
)

data class VrGuideButton(
    val pose: VrPose,
    val open: Boolean,
    val attention: Boolean,
    val pointer: PalmPointerPosition?,
    val dwellProgress: Double,
    val keyboardMode: Boolean,
)

data class VrPanelState(
    val referenceVisible: Boolean = true,
    val hoveredAction: PalmAction? = null,
    val pressedAction: PalmAction? = null,
    val pointer: PalmPointerPosition? = null,
    val contextLabel: String = "重试",
    val debugMode: Boolean = false,
    val labels: List<String>? = null,
    val disabled: Set<PalmAction> = emptySet(),
    val header: String? = null,
    val layout: PalmPanelSpec = PalmPanelLayout.lesson,
    val levelItems: List<VrLevelItem> = emptyList(),
    val groupTitle: String? = null,
    val completedCount: Int = 0,
    val groupIndex: Int = 0,
    val groupCount: Int = 1,
    val referenceLabel: String = "参考平面",
    val referenceSelected: Boolean = referenceVisible,
    val chapterItems: List<VrChapterItem> = emptyList(),
    val map: VrLevelMapState? = null,
    val startLabel: String? = null,
    val dwellProgress: Double = 0.0,
    val theme: UiThemeMode = UiThemeMode.LIGHT,
    val areaInstruction: String? = null,
    val interactionHint: String = "捏合、戳按或指向停留",
    val handGuideTitle: String? = null,
    val handGuideInstructions: String? = null,
    val handGuideSkippable: Boolean = false,
    val handGuideReminder: Boolean = false,
) {
    /** Button actions identify visible rows, while each item retains its absolute level index. */
    fun levelItem(action: PalmAction): VrLevelItem? = PalmPanelLayout.levelActions.indexOf(action)
        .takeIf { it >= 0 }?.let(levelItems::getOrNull)
    fun chapterItem(action: PalmAction): VrChapterItem? = PalmPanelLayout.levelActions.indexOf(action)
        .takeIf { it >= 0 }?.let(chapterItems::getOrNull)
}

data class VrChapterItem(
    val index: Int, val title: String, val completedCount: Int, val totalLevels: Int,
    val unlocked: Boolean, val current: Boolean,
) { val completed: Boolean get() = completedCount == totalLevels }

data class VrLevelItem(
    val index: Int, val title: String, val unlocked: Boolean, val completed: Boolean, val current: Boolean,
    val hasIntroduction: Boolean = true,
    val code: String = (index + 1).toString(),
    val lockedReason: String = "先完成上一关",
)

data class VrMapNode(val index: Int, val row: Int, val column: Double, val completed: Boolean, val unlocked: Boolean, val width: Double = .27)
data class VrMapEdge(val fromIndex: Int, val toIndex: Int)
data class VrMapSegment(
    val fromIndex: Int, val toIndex: Int, val x1: Double, val y1: Double, val x2: Double, val y2: Double,
    val completed: Boolean, val available: Boolean,
)

/** Display geometry comes from the same dependency graph as progression, never from chapter order. */
data class VrLevelMapState(
    val nodes: List<VrMapNode>, val edges: List<VrMapEdge>, val firstRow: Int,
    val totalRows: Int, val totalCompleted: Int, val totalLevels: Int,
    val visibleRows: Int = LevelMapWindow.VISIBLE_ROWS,
) {
    fun centerY(row: Int): Double = LevelMapWindow.centerY(row, firstRow)
    val clipTop: Double get() = maxOf(TOP,
        centerY(firstRow + visibleRows - 1) - LevelMapWindow.NODE_HEIGHT / 2 - 8.0 / LevelMapWindow.HEIGHT_DP)

    /** Orthogonal routes clipped at the viewport, before conversion to world-space quads. */
    fun segments(): List<VrMapSegment> {
        val byIndex = nodes.associateBy { it.index }
        return edges.flatMap { edge ->
            val from = byIndex[edge.fromIndex] ?: return@flatMap emptyList()
            val to = byIndex[edge.toIndex] ?: return@flatMap emptyList()
            val startY = centerY(from.row) - LevelMapWindow.NODE_HEIGHT / 2
            val endY = centerY(to.row) + LevelMapWindow.NODE_HEIGHT / 2
            val middle = (startY + endY) * .5
            val points = if (abs(from.column - to.column) < .00001) listOf(from.column to startY, to.column to endY)
                else listOf(from.column to startY, from.column to middle, to.column to middle, to.column to endY)
            points.zipWithNext().mapNotNull { (a, b) ->
                val (x1, y1) = a; val (x2, y2) = b
                if (maxOf(y1, y2) < clipTop || minOf(y1, y2) > BOTTOM) return@mapNotNull null
                val clippedY1 = y1.coerceIn(clipTop, BOTTOM); val clippedY2 = y2.coerceIn(clipTop, BOTTOM)
                if (abs(x1 - x2) < .00001 && abs(clippedY1 - clippedY2) < .00001) return@mapNotNull null
                VrMapSegment(from.index, to.index, x1, clippedY1, x2, clippedY2,
                    from.completed && to.completed, from.completed && to.unlocked)
            }
        }
    }

    companion object { const val TOP = LevelMapWindow.CONTENT_TOP; const val BOTTOM = LevelMapWindow.CONTENT_BOTTOM }
}

data class VrLessonStatus(
    val stepIndex: Int, val stepCount: Int, val title: String, val narration: String,
    val animating: Boolean, val voiceLabel: String,
    val geometryTopic: GeometryTopic? = null,
    val anchorPose: VrPose? = null,
    val motionTopic: MotionTopic? = null,
    val gesture: LessonGesture? = null,
) {
    /** Comparison headings belong to the teaching model, never to the moving headset. */
    fun comparisonLabels(): List<VrComparisonLabel> {
        val anchor = anchorPose ?: return emptyList()
        if (geometryTopic == null && motionTopic == null) return emptyList()
        fun label(center: Vec3, title: String, subtitle: String): VrComparisonLabel {
            val local = center + Vec3(0.0, GeometryLessonLayout.TITLE_HEIGHT, 0.0)
            val pose = anchor.copy(position = anchor.position + anchor.right * local.x +
                anchor.up * local.y + anchor.normal * local.z)
            return VrComparisonLabel(pose, title, subtitle)
        }
        return listOf(
            label(GeometryLessonLayout.LEFT_CENTER, "二维观察三维", "完整三维物体 + 二维截面"),
            label(GeometryLessonLayout.RIGHT_CENTER, "三维观察四维", "只显示真实三维截面"),
        )
    }
}

data class VrComparisonLabel(val pose: VrPose, val title: String, val subtitle: String)

data class VrUiState(
    val angleDegrees: Double,
    val tutorial: VrTutorialStatus,
    val panel: VrPanelState,
    val panelPose: VrPose?,
    val headPose: VrPose,
    val lesson: VrLessonStatus? = null,
    val panelScale: Double = 1.0,
    val active: Boolean = true,
    val pageRevision: Long = 0L,
    val feedbackRevision: Long = 0L,
    val theme: UiThemeMode = panel.theme,
    val outsideArea: Boolean = false,
    val aimOrigin: Vec3? = null,
    val pinchGuide: VrPinchGuide? = null,
    val practiceSwipe: SwipeGuide? = null,
    val leftPanelHold: VrPanelHold? = null,
    val rightPanelHold: VrPanelHold? = null,
    val guideButton: VrGuideButton? = null,
    val cueCaption: String? = null,
)

internal data class VrAtlasRegion(val x: Int, val y: Int, val width: Int, val height: Int)
private typealias Region = VrAtlasRegion

// Enlarge the captions in tracking space so even paragraphs fitted to their tile
// retain their line breaks and get the same increase in apparent type size.
private const val CAPTION_SCALE = 1.5

/** Tiles start on 8-texel boundaries and have a full gutter texel at the coarsest mip (level 3). */
internal object VrUiAtlas {
    const val width = 2048
    const val height = 1024
    val comparisons = listOf(Region(320, 0, 340, 72), Region(672, 0, 340, 72))
    val startTitle = Region(656, 88, 600, 180)
    val outsideWarning = Region(1280, 168, 480, 64)
    val panel = Region(0, 280, LevelMapWindow.WIDTH_DP, LevelMapWindow.HEIGHT_DP)
    val buttons = List(12) { Region(616 + (it % 4) * 352, 280 + (it / 4) * 152, 340, 140) } +
        listOf(Region(1552, 768, 340, 140), Region(1576, 16, 340, 140))
    val pointer = Region(1496, 0, 64, 64)
    val lesson = Region(616, 768, 900, 240)
    // A one-texel swatch gives all four quad corners the same texel-center UV.
    // Bevels and subpixel route lines therefore always sample their exact solid color.
    private fun swatch(x: Int, y: Int) = Region(x, y, 1, 1)
    val yellow = swatch(1040, 0)
    val white = swatch(1056, 0)
    val mint = swatch(1072, 0)
    val base = swatch(1040, 16)
    val bevel = swatch(1056, 16)
    val graphite = swatch(1072, 16)
    val availableRoute = swatch(1088, 24)
    val scan = Region(1104, 0, 128, 16)
    val glow = Region(1272, 0, 96, 96)
    val mintGlow = Region(1376, 0, 96, 96)
    val all = listOf(startTitle, outsideWarning, panel, pointer, lesson, yellow, white, mint, base, bevel, graphite, availableRoute, scan, glow, mintGlow) + comparisons + buttons
}

/** Frequently changing HUD text uses the same tile resolution in a smaller texture. */
internal object VrHudAtlas {
    const val width = 1024
    const val height = 256
    val angle = Region(656, 0, 300, 72)
    val tutorial = Region(0, 0, 640, 184)
    val guideButton = Region(656, 88, 360, 88)
    val caption = Region(0, 200, 640, 56)
    val all = listOf(angle, tutorial, guideButton, caption)
}

/** Cached Android textures and separate real 3D button quads. */
class VrUiRenderer {
    private val angleRegion = VrHudAtlas.angle
    private val comparisonRegions = VrUiAtlas.comparisons
    private val tutorialRegion = VrHudAtlas.tutorial
    private val panelRegion = VrUiAtlas.panel
    private val buttonRegions = VrUiAtlas.buttons
    private val pointerRegion = VrUiAtlas.pointer
    private val lessonRegion = VrUiAtlas.lesson
    private val motion = UiMotionState()
    private val buttonMotion = mutableMapOf<PalmAction, UiButtonMotion>()
    private var focusMotion = UiFocusMotion()
    private val angleTrail = UiAngleTrail()
    private var displayedPanel: VrPanelState? = null
    private var displayedPose: VrPose? = null
    private var displayedScale = 1.0
    private var displayedPageKey: String? = null
    private var desiredPageKey = ""
    private var desiredPageRevision = 0L
    private var lastKey: Any? = null
    private var lastHudKey: Any? = null
    private var theme = UiThemeMode.LIGHT
    private var lastUpload = Double.NEGATIVE_INFINITY
    private var lastHudUpload = Double.NEGATIVE_INFINITY
    private var uploadedPage: String? = null
    private var uploadedHudPage: String? = null
    private var uploadedMapRow: Int? = null
    private var captionKey: Any? = null
    private var captionAt = 0.0
    private var completionKey: Any? = null
    private var completedAt = Double.NEGATIVE_INFINITY
    private val yellowRegion = VrUiAtlas.yellow
    private val whiteRegion = VrUiAtlas.white
    private val mintRegion = VrUiAtlas.mint
    private val baseRegion = VrUiAtlas.base
    private val bevelRegion = VrUiAtlas.bevel
    private val scanRegion = VrUiAtlas.scan
    private val glowRegion = VrUiAtlas.glow
    private val mintGlowRegion = VrUiAtlas.mintGlow

    /** Gate hand contacts only; debug keyboard commands can interrupt any transition. */
    fun interactionReady(pageRevision: Long): Boolean = pageRevision == desiredPageRevision && motion.interactionReady(desiredPageKey)

    // Dragging scrolls within the existing map. Button/keyboard page changes increment pageRevision.
    private fun pageKey(state: VrUiState): String = if (state.panel.map != null) "map|${state.pageRevision}"
        else listOf(state.pageRevision, state.panel.layout, state.panel.groupTitle, state.panel.groupIndex).joinToString("|")

    fun render(state: VrUiState, nowNanos: Long): VrRenderFrame {
        desiredPageKey = pageKey(state)
        desiredPageRevision = state.pageRevision
        val movement = motion.update(nowNanos, state.active, state.panelPose != null, desiredPageKey, state.panel.layout.buttons.size)
        val time = movement.clock
        val pinchGuide = state.pinchGuide?.takeIf { state.active && !state.outsideArea }
        if (displayedPageKey != movement.pageKey) {
            // The old layer has reached zero alpha; upload the new page on this same frame.
            displayedPageKey = movement.pageKey
            displayedPanel = state.panel
            displayedPose = state.panelPose ?: displayedPose
            displayedScale = state.panelScale
            buttonMotion.clear()
            focusMotion = UiFocusMotion()
        } else if (movement.pageKey == desiredPageKey) {
            displayedPanel = state.panel
            if (state.panelPose != null) displayedPose = state.panelPose
            displayedScale = state.panelScale
        }
        val panel = displayedPanel ?: state.panel
        val focusedAction = if (pinchGuide != null && movement.pageKey == desiredPageKey) pinchGuide.target else panel.hoveredAction
        val visible = movement.panelOpacity > .001
        val layout = panel.layout
        require(layout.widthDp <= panelRegion.width && layout.heightDp <= panelRegion.height && layout.buttons.size <= buttonRegions.size)
        val backing = panelRegion.copy(width = layout.widthDp, height = layout.heightDp)
        val angle = normalized(state.angleDegrees)
        val trail = angleTrail.update(angle, time)
        val comparisonLabels = state.lesson?.comparisonLabels().orEmpty()
        val nextCaptionKey = listOf(state.tutorial.levelCode, state.tutorial.title, state.lesson?.stepIndex, state.lesson?.title,
            state.tutorial.completed, state.tutorial.objectives)
        val captionChanged = captionKey != nextCaptionKey
        if (captionChanged) { captionKey = nextCaptionKey; captionAt = time }
        val nextCompletion = Triple(state.tutorial.levelCode, state.tutorial.title, state.tutorial.completed)
        if (completionKey != nextCompletion) {
            if (state.tutorial.completed) completedAt = time
            completionKey = nextCompletion
        }
        // Position and dwell are live quads. Only the pointer's ink (contact or hover radius)
        // affects the atlas; a steady hand with submillimetre jitter should not rebuild 8 MB.
        val cursorInk = validPointer(panel)?.let {
            val depth = abs(it.depthMeters)
            val radiusStep = if (depth <= .008) 0.0 else kotlin.math.ceil((depth.coerceAtMost(.08) / .004)) * .004
            PalmPointerPosition(.5, .5, radiusStep)
        }
        val themeChanged = theme != state.theme
        theme = state.theme
        val inkPanel = panel.copy(pointer = cursorInk, dwellProgress = 0.0, theme = state.theme)
        val lessonControls = state.lesson?.let { state.tutorial.keyboardMode to state.panel.interactionHint }
        val key = listOf(state.lesson, lessonControls, inkPanel)
        val texture = if (key != lastKey && (lastKey == null || themeChanged || captionChanged || uploadedPage != movement.pageKey ||
                uploadedMapRow != panel.map?.firstRow || time - lastUpload >= .10)) {
            val bitmap = Bitmap.createBitmap(VrUiAtlas.width, VrUiAtlas.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            comparisonLabels.forEachIndexed { index, label ->
                inRegion(canvas, comparisonRegions[index]) { drawComparisonLabel(it, label) }
            }
            // Bake once per atlas. Crossing or reentering can toggle the quad immediately.
            inRegion(canvas, VrUiAtlas.outsideWarning) {
                val p = theme.palette
                Ink.card(it, 480f, 64f, p)
                Ink.box(it, 2f, 5f, 8f, 59f, p.warning)
                Ink.center(it, "已离开活动区，请退回圈内", 240f, 32f, Ink.paint(26f, p.ink, true))
            }
            if (panel.startLabel != null) inRegion(canvas, VrUiAtlas.startTitle) { WelcomeRouteArt.title(it, theme) }
            inRegion(canvas, backing) { drawPanel(it, inkPanel) }
            layout.buttons.forEachIndexed { index, button ->
                val region = buttonRegions[index]
                inRegion(canvas, region) {
                    val width = (button.width * layout.widthDp).toFloat()
                    val height = (button.height * layout.heightDp).toFloat()
                    it.scale(region.width / width, region.height / height)
                    drawButton(it, button.action, inkPanel, width, height)
                }
            }
            inRegion(canvas, pointerRegion) { drawPointer(it, inkPanel) }
            state.lesson?.let { lesson -> inRegion(canvas, lessonRegion) {
                drawLesson(it, lesson, state.tutorial.keyboardMode, state.panel.interactionHint)
            } }
            drawMotionAssets(canvas)
            inRegion(canvas, VrUiAtlas.availableRoute) {
                it.drawColor(if (theme == UiThemeMode.LIGHT) 0xff7b5700.toInt() else theme.palette.accent)
            }
            lastKey = key; lastUpload = time; uploadedPage = movement.pageKey; uploadedMapRow = panel.map?.firstRow
            bitmap
        } else null
        val hudTexture = if (lastHudKey == null || themeChanged || captionChanged ||
                uploadedHudPage != movement.pageKey || time - lastHudUpload >= .10) {
            val textAngle = String.format(Locale.ROOT, "%.1f°", if (angle >= 359.95) 0.0 else angle)
            val buttonInk = state.guideButton?.let { Triple(it.open, it.pointer != null, it.keyboardMode) }
            val hudKey = listOf(textAngle, state.tutorial, state.lesson != null, theme, buttonInk, state.cueCaption)
            if (hudKey == lastHudKey) null else {
                val bitmap = Bitmap.createBitmap(VrHudAtlas.width, VrHudAtlas.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                inRegion(canvas, angleRegion) { drawAngle(it, textAngle, state.lesson != null, state.tutorial.observationAngle) }
                inRegion(canvas, tutorialRegion) { drawObjectives(it, state.tutorial) }
                state.guideButton?.let { button ->
                    inRegion(canvas, VrHudAtlas.guideButton) { drawGuideButton(it, button) }
                }
                state.cueCaption?.let { caption ->
                    inRegion(canvas, VrHudAtlas.caption) { drawCueCaption(it, caption) }
                }
                lastHudKey = hudKey
                lastHudUpload = time
                uploadedHudPage = movement.pageKey
                bitmap
            }
        } else null
        val quads = ArrayList<Float>(21 * 80)
        fun add(region: Region, pose: VrPose, width: Double, height: Double, opacity: Double = 1.0,
                hud: Boolean = false, ringProgress: Double? = null) {
            if (opacity <= .001 || width <= .000001 || height <= .000001) return
            val r = pose.right * width; val u = pose.up * height; val n = pose.normal; val p = pose.position
            // The shader uses the U sign to select the texture and samples its absolute value.
            val uWidth = if (hud) -VrHudAtlas.width.toFloat() else VrUiAtlas.width.toFloat()
            val vHeight = if (hud) VrHudAtlas.height.toFloat() else VrUiAtlas.height.toFloat()
            // All quad vertices have local Z=0. The unused fourth element of that axis
            // distinguishes a procedural ring and carries its progress without a new buffer.
            val ring = ringProgress?.let { 1f + it.toFloat() } ?: 0f
            quads.addAll(listOf(r.x.toFloat(), r.y.toFloat(), r.z.toFloat(), 0f,
                u.x.toFloat(), u.y.toFloat(), u.z.toFloat(), 0f,
                n.x.toFloat(), n.y.toFloat(), n.z.toFloat(), ring,
                p.x.toFloat(), p.y.toFloat(), p.z.toFloat(), 1f,
                (region.x + .5f) / uWidth, (region.y + .5f) / vHeight,
                (region.x + region.width - .5f) / uWidth, (region.y + region.height - .5f) / vHeight,
                opacity.coerceIn(0.0, 1.0).toFloat()))
        }
        fun line(pose: VrPose, x1: Double, y1: Double, x2: Double, y2: Double,
                 thickness: Double, region: Region = yellowRegion, opacity: Double = 1.0) {
            val dx = x2 - x1; val dy = y2 - y1
            val length = kotlin.math.sqrt(dx * dx + dy * dy)
            if (length < .00001) return
            val at = offset(pose, (x1 + x2) * .5, (y1 + y2) * .5, .00035)
            add(region, at.copy(right = pose.right * (dx / length) + pose.up * (dy / length),
                up = pose.right * (-dy / length) + pose.up * (dx / length)), length, thickness, opacity)
        }
        fun corners(pose: VrPose, width: Double, height: Double, reach: Double, opacity: Double,
                    region: Region = yellowRegion) {
            for (sx in listOf(-1.0, 1.0)) for (sy in listOf(-1.0, 1.0)) {
                val x = sx * width / 2; val y = sy * height / 2
                line(pose, x, y, x - sx * reach, y, .00065, region, opacity)
                line(pose, x, y, x, y - sy * reach, .00065, region, opacity)
            }
        }

        fun trackingLine(from: Vec3, to: Vec3, width: Double, region: Region, opacity: Double) {
            val delta = to - from
            val length = delta.length()
            if (!length.isFinite() || length < .015) return
            val right = delta * (1.0 / length)
            val center = (from + to) * .5
            val facing = state.headPose.position - center
            val across = facing.cross(right)
            val span = across.length()
            if (span < 1e-6) return
            val up = across * (1.0 / span)
            add(region, VrPose(center, right, up, right.cross(up)), length, width, opacity)
        }

        // The numeric reading is atlas-cached; the actual bar and its soft trail update at XR frequency.
        val setupPanel = state.panel.areaInstruction != null || state.panel.handGuideTitle != null
        if (state.panel.map == null && !setupPanel) {
            val anglePose = offset(state.headPose, .40, .26, -1.0)
            val angleWidth = .24
            val angleHeight = angleWidth * 72 / 300
            add(angleRegion, anglePose, angleWidth, angleHeight, hud = true)
            val barY = (.5 - 43.0 / 72) * angleHeight
            val barLeft = (14.0 / 300 - .5) * angleWidth
            val barWidth = 272.0 / 300 * angleWidth
            line(anglePose, barLeft, barY, barLeft + barWidth * angle / 360, barY, .0010, yellowRegion, .9)
            if (abs(trail - angle) < 45) line(anglePose, barLeft + barWidth * trail / 360, barY,
                barLeft + barWidth * angle / 360, barY, .0021, yellowRegion, .18)
            val activity = (abs(trail - angle) / 4.0).coerceIn(0.0, 1.0)
            add(glowRegion, offset(anglePose, barLeft + barWidth * angle / 360, barY, .0005), .012, .012, .16 + .35 * activity)
        }

        val captionAlpha = UiMotionTokens.smooth((time - captionAt) / .28)
        val captionOffset = -.009 * (1.0 - UiMotionTokens.out((time - captionAt) / .28))
        if (state.panel.groupTitle == null && !setupPanel) {
            if (state.lesson == null) {
                val width = .58 * CAPTION_SCALE
                val height = width * tutorialRegion.height / tutorialRegion.width
                val at = offset(state.headPose, 0.0, -.415 + captionOffset, -1.35)
                if (state.tutorial.objectives.isNotEmpty() || state.tutorial.completed) {
                    add(tutorialRegion, at, width, height, captionAlpha, hud = true)
                }
                val age = time - completedAt
                if (age in 0.0..1.6 && state.tutorial.completed) {
                    val reveal = UiMotionTokens.out(age / .38)
                    val fade = (1.0 - ((age - .75) / .85).coerceIn(0.0, 1.0))
                    corners(offset(at, 0.0, 0.0, .001), width + .018 * reveal,
                        height + .012 * reveal, .022 * reveal, fade * .85, mintRegion)
                    // Two fine traces meet in the centre, then settle; the world and camera stay still.
                    val y = height / 2 + .009
                    val reach = width / 3
                    line(at, -reach, y, -reach + reach * reveal, y, .0012, mintRegion, fade)
                    line(at, reach, y, reach - reach * reveal, y, .0012, mintRegion, fade)
                }
            } else {
                val modelAnchor = state.lesson.anchorPose?.takeIf { state.lesson.geometryTopic != null || state.lesson.motionTopic != null }
                val width = .75 * CAPTION_SCALE
                val height = width * lessonRegion.height / lessonRegion.width
                // Keep the top edge below the models. The first three lessons have controls on the right.
                val at = if (modelAnchor != null) offset(modelAnchor, 0.0, -.21 - height / 2 + captionOffset, 0.0)
                    else offset(state.headPose, -.17, -.24 - height / 2 + captionOffset, -1.35)
                add(lessonRegion, at, width, height, captionAlpha)
                val sweep = ((time - captionAt) / .65).coerceIn(0.0, 1.0)
                if (sweep < 1.0) {
                    val left = -.48 * width
                    val y = height / 2 - .002
                    line(at, left, y, left + width * .96 * UiMotionTokens.out(sweep), y, .0007, yellowRegion, (1.0 - sweep) * .7)
                }
            }
            comparisonLabels.forEachIndexed { index, label ->
                val alpha = UiMotionTokens.smooth((time - captionAt - index * .06) / .30)
                add(comparisonRegions[index], label.pose, .44, .44 * 72 / 340, alpha)
            }
        }
        if (state.active && !state.outsideArea) {
            state.guideButton?.let { button ->
                val layout = PalmPanelLayout.tutorialButton
                val width = layout.widthMeters
                val height = layout.heightMeters
                add(VrHudAtlas.guideButton, button.pose, width, height, hud = true)
                if (button.attention) {
                    val pulse = .30 + .62 * (.5 + .5 * sin(time * 2.0 * PI / 1.45))
                    corners(offset(button.pose, 0.0, 0.0, .001), width + .005, height + .005, .016, pulse)
                }
                button.pointer?.let { contact ->
                    val point = offset(button.pose, (contact.x - .5) * width, (.5 - contact.y) * height, .004)
                    add(whiteRegion, point, .004, .004, .85, ringProgress = 1.0)
                    button.dwellProgress.takeIf { it > .0 }?.let {
                        add(yellowRegion, point, .015, .015, ringProgress = it)
                    }
                }
            }
            if (state.cueCaption != null) {
                val width = .88
                val at = offset(state.headPose, 0.0, -.275, -1.35)
                add(VrHudAtlas.caption, at, width, width * 56.0 / 640, hud = true)
            }
        }
        if (visible) displayedPose?.let { pose ->
            val scale = displayedScale.coerceIn(1.0, 2.0)
            val width = layout.widthMeters * scale * movement.panelScale
            val height = layout.heightMeters * scale * movement.panelScale
            val panelPose = offset(pose, 0.0, movement.panelOffsetY, movement.panelOffsetNormal)
            val opacity = movement.panelOpacity
            if (panel.startLabel != null) {
                val title = VrUiAtlas.startTitle
                val titleHeight = width * title.height / title.width
                add(title, offset(panelPose, 0.0, (height + titleHeight) / 2 + .011, -.004),
                    width, titleHeight, opacity)
                // Plate thickness is visible when the player leans to either side.
                val depth = .009
                val side = offset(panelPose, 0.0, 0.0, -.0015 * scale - depth / 2)
                for (sign in listOf(-1.0, 1.0)) {
                    val vertical = offset(side, sign * width / 2, 0.0, 0.0)
                    add(VrUiAtlas.graphite, vertical.copy(right = pose.normal, normal = pose.right * sign),
                        depth, height, opacity)
                    val horizontal = offset(side, 0.0, sign * height / 2, 0.0)
                    add(bevelRegion, horizontal.copy(up = pose.normal, normal = pose.up * sign),
                        width, depth, opacity)
                }
            }
            add(backing, offset(panelPose, 0.0, 0.0, -.0015 * scale), width, height, opacity)
            // A quiet aperture forms before the content, echoing the reference HUD's layered reveal.
            if (panel.startLabel == null) corners(offset(panelPose, 0.0, 0.0, -.0012 * scale), width - .001, height - .001,
                .012 * UiMotionTokens.out(movement.entryAge / .3), opacity * .50)
            layout.buttons.forEachIndexed { index, button ->
                val enabled = button.action !in panel.disabled && panel.levelItem(button.action)?.unlocked != false && panel.chapterItem(button.action)?.unlocked != false
                val response = buttonMotion.getOrPut(button.action) { UiButtonMotion() }.update(time,
                    focusedAction == button.action, panel.pressedAction == button.action, enabled, state.feedbackRevision)
                val alpha = movement.cardOpacity(index)
                val buttonAnchor = offset(panelPose,
                    ((button.left + button.right) / 2.0 - .5) * width,
                    (.5 - (button.top + button.bottom) / 2.0) * height + movement.cardOffsetY(index),
                    movement.cardOffsetNormal(index))
                val buttonPose = offset(buttonAnchor, 0.0, 0.0, response.liftMeters)
                val faceScale = 1.0 - .02 * response.press
                val bw = button.width * width * faceScale; val bh = button.height * height * faceScale
                val baseDepth = -.0011 * scale
                val baseWidth = button.width * width + .0012 * scale
                val baseHeight = button.height * height + .0012 * scale
                add(baseRegion, offset(buttonAnchor, 0.0, 0.0, baseDepth), baseWidth, baseHeight, alpha * .75)
                // These four strips are real side planes, joining a stationary recessed base
                // to the lifted face. Their changing parallax is visible when viewed obliquely.
                val rise = response.liftMeters - baseDepth
                val insetX = (baseWidth - bw) / 2.0
                val insetY = (baseHeight - bh) / 2.0
                fun bevel(centerX: Double, centerY: Double, along: Vec3, across: Vec3, length: Double, shade: Double) {
                    val depth = across.length()
                    val vertical = across * (1.0 / depth)
                    val center = offset(buttonAnchor, centerX, centerY, (baseDepth + response.liftMeters) / 2.0)
                    val sidePose = center.copy(right = along, up = vertical, normal = along.cross(vertical))
                    add(bevelRegion, sidePose, length, depth, alpha * shade)
                }
                for (side in listOf(-1.0, 1.0)) {
                    bevel(side * (bw / 2 + insetX / 2), 0.0, panelPose.up,
                        panelPose.normal * rise - panelPose.right * (side * insetX), bh, .46)
                    bevel(0.0, side * (bh / 2 + insetY / 2), panelPose.right,
                        panelPose.normal * rise - panelPose.up * (side * insetY), bw, if (side > 0) .64 else .34)
                }
                add(buttonRegions[index], buttonPose, bw, bh, alpha)
                if (response.hover > .001) {
                    line(buttonPose, -bw * .46, bh * .5 - .001, bw * .46, bh * .5 - .001,
                        .0007 * scale, yellowRegion, response.hover * alpha * .8)
                    // Concentrated glow under the raised face communicates its physical depth.
                    add(glowRegion, offset(panelPose,
                        ((button.left + button.right) / 2 - .5) * width,
                        (.5 - button.bottom) * height, -.0010 * scale), bw * .65, .014 * scale,
                        response.hover * alpha * .20)
                }
                if (response.sweep < 1.0) {
                    val progress = UiMotionTokens.out(response.sweep)
                    val sweepWidth = bw * .22
                    val x = -bw * .5 + sweepWidth * .5 + (bw - sweepWidth) * progress
                    add(scanRegion, offset(buttonPose, x, 0.0, .0006), sweepWidth, bh * .86,
                        alpha * .30 * kotlin.math.sin(kotlin.math.PI * response.sweep))
                }
            }
            val focusButton = layout.buttons.firstOrNull { it.action == focusedAction &&
                it.action !in panel.disabled && panel.levelItem(it.action)?.unlocked != false && panel.chapterItem(it.action)?.unlocked != false }
            val focus = focusMotion.update(time, focusButton?.let { listOf(it.left, it.top, it.right, it.bottom) })
            if (focus[4] > .001 && movement.entryAge > .20) {
                val at = offset(panelPose, ((focus[0] + focus[2]) / 2 - .5) * width,
                    (.5 - (focus[1] + focus[3]) / 2) * height, .0052 * scale)
                corners(at, (focus[2] - focus[0]) * width + .003 * scale,
                    (focus[3] - focus[1]) * height + .003 * scale, .006 * scale,
                    opacity * focus[4] * .9)
            }
            panel.map?.let { map ->
                val segments = map.segments()
                fun routeInk(segment: VrMapSegment) = when {
                    segment.completed -> mintRegion
                    segment.available -> VrUiAtlas.availableRoute
                    else -> whiteRegion
                }
                segments.forEachIndexed { index, segment ->
                    val progress = UiMotionTokens.out((movement.entryAge - .10 - index * .012) / .38)
                    val tint = routeInk(segment)
                    val strength = opacity * when { segment.completed -> .90; segment.available -> 1.0; else -> .65 }
                    fun route(a: Double, b: Double) {
                        val x1 = segment.x1 + (segment.x2 - segment.x1) * a
                        val y1 = segment.y1 + (segment.y2 - segment.y1) * a
                        val x2 = segment.x1 + (segment.x2 - segment.x1) * b
                        val y2 = segment.y1 + (segment.y2 - segment.y1) * b
                        line(panelPose, (x1 - .5) * width, (.5 - y1) * height,
                            (x2 - .5) * width, (.5 - y2) * height, .00085 * scale, tint, strength)
                    }
                    if (segment.completed || segment.available) route(0.0, progress)
                    else {
                        val length = kotlin.math.sqrt(((segment.x2 - segment.x1) * width).let { it * it } +
                            ((segment.y2 - segment.y1) * height).let { it * it })
                        val count = maxOf(1, (length / (.004 * scale)).toInt())
                        repeat(count) { dash ->
                            val start = dash.toDouble() / count
                            val end = minOf((dash + .48) / count, progress)
                            if (end > start) route(start, end)
                        }
                    }
                    if (progress > .99) {
                        // Tiny square junctions give the wiring a deliberate mechanical termination.
                        add(tint, offset(panelPose, (segment.x2 - .5) * width, (.5 - segment.y2) * height, .0005),
                            .0012 * scale, .0012 * scale, strength)
                    }
                }
                // At clipped routes the chevron indicates which direction continues beyond the window.
                segments.filter { it.y1 == VrLevelMapState.BOTTOM || it.y2 == map.clipTop }.forEach { segment ->
                    val x = if (segment.y2 == map.clipTop) segment.x2 else segment.x1
                    val y = if (segment.y2 == map.clipTop) map.clipTop + .008 else VrLevelMapState.BOTTOM - .008
                    val tint = routeInk(segment)
                    val a = opacity * movement.branchProgress * .55
                    line(panelPose, (x - .5 - .006) * width, (.5 - y - .006) * height,
                        (x - .5) * width, (.5 - y) * height, .0005 * scale, tint, a)
                    line(panelPose, (x - .5 + .006) * width, (.5 - y - .006) * height,
                        (x - .5) * width, (.5 - y) * height, .0005 * scale, tint, a)
                }
            }
            validPointer(panel)?.takeIf { pinchGuide == null }?.let { pointer ->
                // The physical finger/contact coordinates never inherit the reveal transform.
                val contactWidth = layout.widthMeters * scale
                val contactHeight = layout.heightMeters * scale
                val markerWidth = 64.0 * contactWidth / layout.widthDp
                val cursor = offset(pose, (pointer.x - .5) * contactWidth, (.5 - pointer.y) * contactHeight, .006 * scale)
                if (movement.pageKey == desiredPageKey) state.aimOrigin?.let { origin ->
                    trackingLine(origin, cursor.position, .0014, whiteRegion, opacity * .48)
                }
                add(pointerRegion, cursor, markerWidth, markerWidth, opacity)
                if (panel.dwellProgress > 0.0) {
                    val half = markerWidth * .25
                    val y = -markerWidth * .37
                    line(cursor, -half, y, half, y, markerWidth * .065, baseRegion, opacity)
                    line(cursor, -half, y, (2 * panel.dwellProgress - 1) * half, y, markerWidth * .04, yellowRegion, opacity)
                }
            }
        }
        pinchGuide?.let { guide ->
            val hasTarget = guide.target != null
            val ink = if (hasTarget) yellowRegion else whiteRegion
            val opacity = if (hasTarget) .92 else .68
            trackingLine(guide.origin, guide.end, .0018, ink, opacity)
            val marker = VrPose(guide.end, state.headPose.right, state.headPose.up, state.headPose.normal)
            corners(marker, .009, .009, .0028, opacity, ink)
        }
        state.practiceSwipe?.let { guide ->
            for (i in -4..4) {
                val start = guide.origin + guide.direction * (i * .028)
                trackingLine(start, start + guide.direction * .018, .0025, mintRegion, .85)
            }
        }
        if (state.active && !state.outsideArea) {
            fun drawPanelHold(hold: VrPanelHold?) {
                if (hold == null) return
                val toHead = state.headPose.position - hold.pose.position
                if (toHead.dot(hold.pose.normal) <= 0.0) return
                add(yellowRegion, hold.pose, .072, .072, ringProgress = hold.progress)
            }
            drawPanelHold(state.leftPanelHold)
            drawPanelHold(state.rightPanelHold)
        }
        if (state.active && state.outsideArea) {
            // Last quad stays visible in the welcome hall, lessons, game, and modal pages.
            add(VrUiAtlas.outsideWarning, offset(state.headPose, 0.0, .22, -.90), .42, .056)
        }
        return VrRenderFrame(uiBitmap = texture, hudBitmap = hudTexture, uiQuads = quads.toFloatArray())
    }

    /** No retained Bitmap: the caller/native uploader owns each non-null frame bitmap. */
    fun close() {
        lastKey = null
        lastHudKey = null
        uploadedPage = null
        uploadedHudPage = null
        buttonMotion.clear()
        displayedPanel = null
        displayedPose = null
    }

    private fun drawMotionAssets(c: Canvas) {
        fun solid(region: Region, color: Int) = inRegion(c, region) { it.drawColor(color) }
        val inks = theme.palette
        solid(yellowRegion, inks.accent)
        solid(whiteRegion, inks.muted)
        solid(mintRegion, inks.success)
        solid(baseRegion, Ink.alpha(inks.onAccent, 224))
        solid(bevelRegion, inks.line)
        solid(VrUiAtlas.graphite, inks.selected)
        inRegion(c, scanRegion) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = android.graphics.LinearGradient(0f, 0f, 128f, 0f,
                    intArrayOf(Color.TRANSPARENT, Ink.alpha(inks.accent, 150), Color.TRANSPARENT),
                    floatArrayOf(0f, .5f, 1f), android.graphics.Shader.TileMode.CLAMP)
            }
            val band = android.graphics.Path().apply {
                moveTo(25f, 0f); lineTo(55f, 0f); lineTo(103f, 16f); lineTo(73f, 16f); close()
            }
            it.drawPath(band, p)
        }
        for ((region, color) in listOf(glowRegion to inks.accent, mintGlowRegion to inks.success)) inRegion(c, region) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = android.graphics.RadialGradient(48f, 48f, 46f,
                    intArrayOf(color, Color.argb(90, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT),
                    floatArrayOf(0f, .18f, 1f), android.graphics.Shader.TileMode.CLAMP)
            }
            it.drawCircle(48f, 48f, 46f, p)
        }
    }

    private fun offset(pose: VrPose, x: Double, y: Double, z: Double) =
        pose.copy(position = pose.position + pose.right * x + pose.up * y + pose.normal * z)

    private fun inRegion(canvas: Canvas, region: Region, draw: (Canvas) -> Unit) {
        canvas.save()
        canvas.clipRect(region.x, region.y, region.x + region.width, region.y + region.height)
        canvas.translate(region.x.toFloat(), region.y.toFloat())
        draw(canvas)
        canvas.restore()
    }

    private fun normalized(value: Double) = if (value.isFinite()) ((value % 360.0) + 360.0) % 360.0 else 0.0

    private fun drawAngle(c: Canvas, formatted: String, lesson: Boolean, observationAngle: Int?) {
        val p = theme.palette
        Ink.card(c, 300f, 72f, p)
        Ink.box(c, 14f, 7f, 48f, 35f, p.accent)
        Ink.center(c, "θ", 31f, 21f, Ink.paint(24f, p.onAccent, true))
        val label = when {
            lesson -> "示意角"
            observationAngle != null -> "观察 ${observationAngle}°"
            else -> "切片角"
        }
        Ink.text(c, label, 58f, 28f, Ink.paint(18f, p.muted, true))
        val number = Ink.paint(31f, p.ink, true, true)
        Ink.text(c, formatted, 286f - number.measureText(formatted), 33f, number)

        // The live indicator overlays this rail at y=43. Dark backing keeps the yellow trace visible.
        Ink.box(c, 14f, 40f, 286f, 46f, p.onAccent)
        for (i in 0..4) {
            val x = 14f + 68f * i
            Ink.box(c, x - .7f, 46f, x + .7f, if (i % 2 == 0) 51f else 49f, p.line)
        }
        val scale = Ink.paint(14f, p.muted, mono = true)
        Ink.text(c, "0°", 14f, 66f, scale)
        Ink.text(c, "180°", 150f - scale.measureText("180°") / 2, 66f, scale)
        Ink.text(c, "360°", 286f - scale.measureText("360°"), 66f, scale)
    }

    private fun drawLesson(c: Canvas, status: VrLessonStatus, keyboardMode: Boolean, interactionHint: String) {
        val p = theme.palette
        Ink.card(c, 900f, 240f, p)
        val badgeEdge = Ink.badge(c, "讲解 ${status.stepIndex + 1} / ${status.stepCount}", 19f, 8f, p.selected, p.onSelected)
        val voice = Ink.paint(18f, p.muted)
        val voiceX = 880f - voice.measureText(status.voiceLabel)
        Ink.text(c, status.title, badgeEdge + 15f, 34f, Ink.paint(29f, p.ink, true), voiceX - badgeEdge - 33f)
        Ink.text(c, status.voiceLabel, voiceX, 33f, voice)
        Ink.line(c, 20f, 47f, 880f, p.line)
        Ink.paragraph(c, status.narration, 20f, 57f, 860, 110, Ink.paint(28f, p.ink))

        Ink.footer(c, 900f, 240f, 171f, p)
        val next = if (status.stepIndex == status.stepCount - 1) "开始探索" else "下一步"
        val hint = status.gesture?.hint ?: if (status.animating) "演示结束后可点「$next」" else "可绕着模型观察，准备好后点「$next」"
        Ink.text(c, hint, 22f, 200f, Ink.paint(21f, p.ink, true), 856f)
        val controls = if (keyboardMode) "N $next    B 上一步    R 重播" else interactionHint
        Ink.text(c, controls, 22f, 227f, Ink.paint(18f, p.muted), 856f)
    }

    private fun drawComparisonLabel(c: Canvas, label: VrComparisonLabel) {
        val p = theme.palette
        Ink.card(c, 340f, 72f, p)
        Ink.box(c, 1f, 14f, 6f, 58f, p.accent)
        Ink.center(c, label.title, 170f, 23f, Ink.paint(27f, p.ink, true), 312f)
        Ink.center(c, label.subtitle, 170f, 54f, Ink.paint(19f, p.muted), 312f)
    }

    private fun drawObjectives(c: Canvas, status: VrTutorialStatus) {
        val p = theme.palette
        val nodes = status.objectives
        if (status.completed) {
            Ink.card(c, 640f, 126f, p)
            Ink.center(c, "已完成", 320f, 63f, Ink.paint(32f, p.success, true))
            return
        }
        if (nodes.isEmpty()) return
        val header = "${status.levelCode}  ${status.title}"
        val footer = status.manualHint
        Ink.card(c, 640f, if (footer == null) 126f else 184f, p)
        Ink.fitLine(c, header, 20f, 31f, 600f, Ink.paint(22f, p.muted, true))
        val connectorWidth = 26f
        val nodeWidth = (604f - (nodes.size - 1) * connectorWidth) / nodes.size
        nodes.forEachIndexed { index, node ->
            val x = 18f + index * (nodeWidth + connectorWidth)
            val accent = node.colorArgb ?: if (node.completed == true) p.success else p.accent
            val fill = if (node.completed == true) p.inset else p.raised
            Ink.box(c, x, 44f, x + nodeWidth, 115f, fill)
            Ink.box(c, x, 44f, x + nodeWidth, 48f, accent)
            Ink.center(c, node.label, x + nodeWidth / 2, 80f,
                Ink.paint(21f, if (node.completed == true) p.muted else p.ink, true), nodeWidth - 15f)
            if (node.completed == true) {
                Ink.center(c, "✓", x + nodeWidth - 14f, 106f, Ink.paint(15f, p.success, true))
            }
            if (index > 0) {
                Ink.center(c, if (node.parallelWithPrevious) "+" else "→",
                    x - connectorWidth / 2, 80f, Ink.paint(20f, p.muted, true))
            }
        }
        if (footer != null) Ink.paragraph(c, footer, 20f, 127f, 600, 51, Ink.paint(18f, p.ink))
    }

    private fun drawGuideButton(c: Canvas, button: VrGuideButton) {
        val p = theme.palette
        val hovered = button.pointer != null
        Ink.button(c, 360f, 88f, if (hovered) p.selected else p.raised,
            if (hovered) p.ink else p.line, hovered)
        Ink.box(c, 4f, 17f, 9f, 71f, p.accent)
        val label = if (button.open) "收起三维教程" else "显示三维教程"
        val ink = if (hovered) p.onSelected else p.ink
        Ink.center(c, label, if (button.keyboardMode) 166f else 183f, 44f, Ink.paint(32f, ink, true))
        if (button.keyboardMode) Ink.center(c, "H", 319f, 44f, Ink.paint(23f, ink, true, mono = true))
    }

    private fun drawCueCaption(c: Canvas, caption: String) {
        val ink = Ink.paint(19f, Color.WHITE, true)
        ink.setShadowLayer(2.5f, 0f, 1f, Color.BLACK)
        val lines = StaticLayout.Builder.obtain(caption, 0, caption.length, ink, 630)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
        c.save()
        c.translate(5f, (56 - lines.height) * .5f)
        lines.draw(c)
        c.restore()
    }

    private fun drawPanel(c: Canvas, state: VrPanelState) {
        state.map?.let {
            WelcomeRouteArt.board(c, state, it)
            return
        }
        val p = state.theme.palette
        val width = state.layout.widthDp.toFloat()
        val height = state.layout.heightDp.toFloat()
        Ink.card(c, width, height, p)
        state.handGuideTitle?.let { title ->
            Ink.box(c, 1f, 13f, 6f, 46f, p.accent)
            Ink.fitLine(c, title, 19f, 43f, width - 38f, Ink.paint(31f, p.ink, true))
            if (state.handGuideReminder) {
                val red = if (state.theme == UiThemeMode.DARK) 0xffff8387.toInt() else 0xffa9262d.toInt()
                Ink.fitLine(c, "如果是第一次游玩，务必参与这个教程。", 19f, 72f, width - 38f,
                    Ink.paint(22f, red, true))
            }
            val top = if (state.handGuideReminder) 86f else 66f
            Ink.paragraph(c, state.handGuideInstructions.orEmpty(), 19f, top, width.toInt() - 38,
                (164f - top).toInt(), Ink.paint(25f, p.ink))
            return
        }
        if (state.areaInstruction != null) {
            val review = state.layout === PalmPanelLayout.reviewBoundary
            val drawing = state.layout !== PalmPanelLayout.boundarySetup
            Ink.box(c, 1f, 13f, 6f, 42f, p.accent)
            Ink.fitLine(c, if (review) "检查活动区" else if (drawing) "绘制活动区" else "设置活动区",
                18f, 37f, width - 36f, Ink.paint(28f, p.ink, true))
            if (drawing) {
                Ink.fitLine(c, if (review) "查看地面轮廓，确认后用于本次游戏。" else "指向地面，按住扳机或捏合，沿空地边缘画一圈后松开。",
                    18f, 75f, width - 36f, Ink.paint(20f, p.ink))
                Ink.paragraph(c, state.areaInstruction, 18f, 91f, width.toInt() - 36, 76, Ink.paint(21f, p.ink, true))
            } else {
                Ink.fitLine(c, state.areaInstruction,
                    18f, 76f, width - 36f, Ink.paint(21f, p.ink))
            }
            return
        }
        val hint = if (state.debugMode) "Tab 选择 · Enter 确认 · M 收起" else state.interactionHint
        if (state.groupTitle != null || state.chapterItems.isNotEmpty()) {
            val title = state.groupTitle?.let { "第 ${state.groupIndex + 1} 章 · $it" } ?: "关卡路线"
            val counter = if (state.groupTitle != null) "${state.completedCount} / ${state.levelItems.size} 已完成" else ""
            val small = Ink.paint(18f, p.muted)
            val countX = width - 20f - small.measureText(counter)
            Ink.text(c, title, 20f, 37f, Ink.paint(29f, p.ink, true), countX - 32f)
            Ink.text(c, counter, countX, 35f, small)
            Ink.line(c, 20f, 56f, width - 20f, p.line)
            Ink.text(c, if (state.debugMode) "数字键选择 · Esc 返回 · Tab / Enter 确认" else hint,
                20f, height - 9f, Ink.paint(16f, p.muted), width - 40f)
        } else {
            // These short panels are held at arm’s length. Keep the guidance in a single high-contrast header.
            val header = if (state.hoveredAction == PalmAction.DRAW_AREA) "重新绘制本次游戏的活动区"
                else state.header?.takeUnless { state.debugMode } ?: hint
            Ink.box(c, 1f, 11f, 6f, 34f, p.accent)
            val headerWidth = if (state.layout === PalmPanelLayout.game) width * .64f else width - 30f
            Ink.fitLine(c, header, 16f, 32f, headerWidth, Ink.paint(19f, p.ink, true))
        }
    }

    private fun drawButton(c: Canvas, action: PalmAction, state: VrPanelState, width: Float, height: Float) {
        if (state.map != null) {
            WelcomeRouteArt.button(c, action, state, width, height)
            return
        }
        val p = state.theme.palette
        val item = state.levelItem(action)
        val chapter = state.chapterItem(action)
        val disabled = action in state.disabled || item?.unlocked == false || chapter?.unlocked == false
        val pressed = !disabled && state.pressedAction == action
        val selected = !disabled && (state.hoveredAction == action ||
            (state.labels == null && action == PalmAction.TOGGLE_REFERENCE && state.referenceSelected))
        val fill = when {
            disabled -> p.inset
            pressed -> p.accent
            selected -> p.selected
            else -> p.raised
        }
        val foreground = when {
            disabled -> p.muted
            pressed -> p.onAccent
            selected -> p.onSelected
            else -> p.ink
        }
        Ink.button(c, width, height, fill, if (selected || pressed) p.ink else p.line, selected || pressed)
        if (chapter != null) {
            Ink.text(c, "${chapter.index + 1}   ${chapter.title}", 14f, 32f, Ink.paint(27f, foreground, true), width - 28f)
            val status = when { chapter.completed -> "已完成"; chapter.unlocked -> "可探索"; else -> "待解锁" }
            Ink.text(c, "${chapter.completedCount} / ${chapter.totalLevels} 关 · $status", 14f, 58f,
                Ink.paint(18f, foreground), width - 28f)
            if (!chapter.unlocked) Ink.text(c, "完成「移动」后解锁", 14f, height - 10f, Ink.paint(16f, foreground), width - 28f)
            return
        }
        if (item != null) {
            val status = when { item.completed -> "已完成"; !item.unlocked -> "未解锁"; else -> "可挑战" }
            Ink.text(c, "${item.code} · ${if (item.hasIntroduction) "教程" else "挑战"}", 12f, 21f,
                Ink.paint(17f, foreground, true), width - 86f)
            val statusPaint = Ink.paint(15f, foreground)
            Ink.text(c, status, width - statusPaint.measureText(status) - 12f, 21f, statusPaint)
            Ink.text(c, item.title.substringAfter(" · ", item.title), 12f, 47f,
                Ink.paint(23f, foreground, true), width - 24f)
            val detail = when {
                !item.unlocked -> item.lockedReason
                item.current && item.completed -> "当前关卡 · 可重玩"
                item.current -> "当前关卡"
                item.completed -> "可重新挑战"
                item.hasIntroduction -> "立体讲解 · 实际观察"
                else -> "进入探索"
            }
            Ink.text(c, detail, 12f, height - 8f, Ink.paint(15f, foreground), width - 24f)
            return
        }
        val label = state.labels?.getOrNull(state.layout.buttons.indexOfFirst { it.action == action }) ?: when (action) {
            PalmAction.RESET_ANGLE -> "θ 归零"
            PalmAction.TOGGLE_REFERENCE -> state.referenceLabel
            PalmAction.DRAW_AREA -> "绘制活动区"
            PalmAction.CONFIRM_AREA -> "确认活动区"
            PalmAction.HAND_SETTINGS -> "手势设置"
            PalmAction.SELECT_PINCH -> "射线捏合"
            PalmAction.SELECT_POKE -> "直接戳按"
            PalmAction.SELECT_DWELL -> "悬停选择"
            PalmAction.SELECT_CONTROLLER -> "手柄或键盘"
            PalmAction.TOGGLE_THEME -> return Ink.themeSwitch(c, state.theme, foreground, width, height)
            PalmAction.CONTEXT -> state.contextLabel
            PalmAction.LEVEL_LIST -> "关卡路线"
            PalmAction.BACK -> when {
                state.handGuideSkippable -> "跳过引导"
                state.layout == PalmPanelLayout.reviewBoundary -> "重新绘制"
                else -> "返回"
            }
            PalmAction.PREVIOUS_GROUP -> "前序"
            PalmAction.NEXT_GROUP -> "后续"
            else -> "第 ${PalmPanelLayout.levelActions.indexOf(action) + 1} 关"
        }
        val type = Ink.paint(if (width < 140f) 25f else 27f, foreground, true)
        Ink.center(c, label, width * .5f, height * .5f, type, width - 14f)
    }

    private fun validPointer(state: VrPanelState) = state.pointer?.takeIf {
        PalmPanelLayout.inPanel(it.x, it.y) && it.depthMeters.isFinite() && abs(it.depthMeters) <= .35
    }

    private fun drawPointer(c: Canvas, state: VrPanelState) {
        val pointer = validPointer(state) ?: return
        val distance = abs(pointer.depthMeters)
        val radius = (7.0 + 11.0 * (distance / .08).coerceIn(0.0, 1.0)).toFloat()
        val x = 32f
        val y = 32f
        val color = if (distance <= .008) theme.palette.accent else Color.rgb(250, 250, 245)
        c.drawCircle(x, y, radius + 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = theme.palette.onAccent; style = Paint.Style.STROKE; strokeWidth = 5f })
        c.drawCircle(x, y, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = 2f })
        c.drawCircle(x, y, if (distance <= .008) 5f else 2.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
    }
}

internal object Ink {
    fun alpha(color: Int, alpha: Int): Int = Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    fun cutShape(width: Float, height: Float, cut: Float = 6f): Path = Path().apply {
        moveTo(cut, .5f); lineTo(width - .5f, .5f); lineTo(width - .5f, height - cut)
        lineTo(width - cut, height - .5f); lineTo(.5f, height - .5f); lineTo(.5f, cut); close()
    }
    fun box(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, tint: Int) =
        c.drawRect(left, top, right, bottom, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint })

    fun card(c: Canvas, width: Float, height: Float, palette: UiPalette) {
        val shape = cutShape(width, height, if (width >= 400f) 8f else 5f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = alpha(palette.surface, 247)
        c.drawPath(shape, paint)
        paint.color = palette.line
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f
        c.drawPath(shape, paint)
    }

    fun badge(c: Canvas, label: String, x: Float, y: Float, fill: Int, foreground: Int): Float {
        val type = paint(19f, foreground, true, true)
        val right = x + type.measureText(label) + 18f
        box(c, x, y, right, y + 29f, fill)
        center(c, label, (x + right) * .5f, y + 14.5f, type)
        return right
    }

    fun footer(c: Canvas, width: Float, height: Float, top: Float, palette: UiPalette) {
        c.save()
        c.clipPath(cutShape(width - 1f, height - 1f, 8f))
        box(c, 1f, top, width - 1f, height - 1f, palette.inset)
        box(c, 2f, top + 1f, 6f, height - 2f, palette.accent)
        c.restore()
    }

    fun button(c: Canvas, width: Float, height: Float, fill: Int, border: Int, active: Boolean) {
        val shape = cutShape(width, height, 5f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = fill
        c.drawPath(shape, paint)
        paint.color = border
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = if (active) 2.5f else 1.5f
        c.drawPath(shape, paint)
    }

    fun themeSwitch(c: Canvas, current: UiThemeMode, ink: Int, width: Float, height: Float) {
        val type = paint(minOf(width / 8f, height * .52f).coerceIn(16f, 26f), ink, true)
        val scale = type.textSize / 18f
        val iconWidth = 26f * scale
        val label = current.switchLabel
        val left = (width - iconWidth - type.measureText(label)) / 2f
        val mid = height / 2f
        text(c, label, left + iconWidth, mid - (type.ascent() + type.descent()) / 2, type)
        c.save()
        c.translate(left + 9f * scale, mid)
        c.scale(scale, scale)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        if (current == UiThemeMode.LIGHT) {
            val crescent = Path().apply {
                moveTo(2f, -8f)
                cubicTo(-8f, -10f, -11f, 5f, -2f, 8f)
                cubicTo(2f, 10f, 7f, 7f, 8f, 3f)
                cubicTo(0f, 5f, -3f, -2f, 2f, -8f)
                close()
            }
            c.drawPath(crescent, stroke)
        } else {
            c.drawCircle(0f, 0f, 4.6f, stroke)
            for (i in 0 until 8) {
                val a = i * PI / 4
                val dx = cos(a).toFloat()
                val dy = sin(a).toFloat()
                c.drawLine(7f * dx, 7f * dy, 9f * dx, 9f * dy, stroke)
            }
        }
        c.restore()
    }

    /** Small vector symbols remain crisp in the atlas and do not depend on emoji fonts. */
    fun status(c: Canvas, x: Float, y: Float, size: Float, state: Int, color: Int) {
        val r = size * .5f
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = 1.4f; strokeJoin = Paint.Join.MITER }
        when (state) {
            2 -> {
                c.drawRect(x - r, y - r, x + r, y + r, p)
                c.drawPath(Path().apply { moveTo(x - r * .6f, y); lineTo(x - r * .05f, y + r * .5f); lineTo(x + r * .7f, y - r * .6f) }, p)
            }
            1 -> c.drawPath(Path().apply { moveTo(x, y - r); lineTo(x + r, y); lineTo(x, y + r); lineTo(x - r, y); close() }, p)
            else -> {
                c.drawRect(x - r * .8f, y - r * .05f, x + r * .8f, y + r, p)
                c.drawArc(RectF(x - r * .55f, y - r, x + r * .55f, y + r * .6f), 180f, 180f, false, p)
                c.drawLine(x, y + r * .25f, x, y + r * .65f, p)
            }
        }
    }
    fun chevron(c: Canvas, x: Float, y: Float, size: Float, direction: Float, color: Int) {
        c.drawPath(Path().apply { moveTo(x - size, y - direction * size * .4f); lineTo(x, y + direction * size * .6f); lineTo(x + size, y - direction * size * .4f) },
            Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = 1.5f })
    }
    fun paint(size: Float, color: Int, bold: Boolean = false, mono: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size; this.color = color
        typeface = Typeface.create(if (mono) "monospace" else "sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }
    fun text(c: Canvas, text: String, x: Float, baseline: Float, p: TextPaint, width: Float = Float.POSITIVE_INFINITY) {
        val fitted = if (width.isFinite()) TextUtils.ellipsize(text, p, width.coerceAtLeast(0f), TextUtils.TruncateAt.END).toString() else text
        c.drawText(fitted, x, baseline, p)
    }
    fun center(c: Canvas, label: String, cx: Float, cy: Float, p: TextPaint, width: Float = Float.POSITIVE_INFINITY) {
        val measured = p.measureText(label)
        if (measured > width) p.textSize = (p.textSize * width / measured).coerceAtLeast(16f)
        val occupied = minOf(width, p.measureText(label))
        text(c, label, cx - occupied / 2, cy - (p.ascent() + p.descent()) / 2, p, width)
    }

    fun fitLine(c: Canvas, label: String, x: Float, baseline: Float, width: Float, p: TextPaint) {
        val measured = p.measureText(label)
        if (measured > width) p.textSize = (p.textSize * width / measured).coerceAtLeast(14f)
        text(c, label, x, baseline, p, width)
    }

    /** Keep all authored lines, including longer CJK instructions, inside their own text block. */
    fun paragraph(c: Canvas, text: String, x: Float, top: Float, width: Int, height: Int, p: TextPaint) {
        if (text.isEmpty()) return
        fun layout() = StaticLayout.Builder.obtain(text, 0, text.length, p, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE).build()
        var block = layout()
        while (block.height > height && p.textSize > 15f) {
            p.textSize -= 1f
            block = layout()
        }
        c.save()
        c.translate(x, top)
        c.clipRect(0, 0, width, height)
        block.draw(c)
        c.restore()
    }
    fun line(c: Canvas, x: Float, y: Float, end: Float, color: Int) {
        c.drawLine(x, y, end, y, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; strokeWidth = 2f })
    }
}
