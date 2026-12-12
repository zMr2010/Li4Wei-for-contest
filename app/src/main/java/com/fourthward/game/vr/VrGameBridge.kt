package com.fourthward.game.vr

import android.content.Context
import android.util.Log
import android.view.KeyEvent
import androidx.annotation.Keep
import com.fourthward.game.core.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** JNI simulation bridge. Only frame() mutates game/gesture/render state; UI callbacks use InputState. */
@Keep
class VrGameBridge(context: Context, skipStartup: Boolean = false, restoredGuideSkippable: Boolean? = null) {
    private val room = RoomContour()
    private val stroke = BoundaryStroke(room)
    private val controllerPanelPointer = ControllerPanelPointer()
    private var systemOutline: List<Vec3>? = null

    @Keep @Synchronized
    fun systemBoundaryChanged(xyz: FloatArray?) {
        systemOutline = RoomContour.systemOutline(xyz)
        if (xyz != null && systemOutline == null) Log.w(TAG, "Discarded invalid system boundary: ${xyz.size / 3} points")
    }

    private fun systemOutlineClearance(position: Vec3): Double =
        systemOutline?.let { RoomContour.signedDistance(it, position) } ?: Double.POSITIVE_INFINITY

    private var floorLocated = false
    private var roomVisible = false
    private var wasOutside = false
    private val levels = TutorialLevels.all()
    private val catalog = LevelCatalog(levels)
    private val levelGraph = LevelDependencyGraph(levels)
    private val uiPreferences = context.applicationContext.getSharedPreferences("ui_preferences", Context.MODE_PRIVATE)
    private val progressStore = LevelProgressStore(context)
    private val progress = progressStore.loadLevels(levels)
    private val resume = progressStore.loadResume(levels, progress)
    private var theme: UiThemeMode
    private var handMode: HandInteractionMode?
    private var launchRecorded: Boolean
    internal val startupGuideSkippable: Boolean
    private var handSetup: HandSetup?

    init {
        val preferences = uiPreferences.all
        theme = if (preferences[DARK_MODE] == true) UiThemeMode.DARK else UiThemeMode.LIGHT
        val storedMode = preferences[HAND_MODE]
        handMode = HandSetup.startingMode(storedMode)
        launchRecorded = preferences[HAS_LAUNCHED] == true
        startupGuideSkippable = restoredGuideSkippable ?: HandSetup.maySkip(launchRecorded, resume.returning, storedMode)
        handSetup = HandSetup(startupGuideSkippable)
    }

    private val guideSkipInput = VrHandControls()
    private var handSettings = false
    private var handGuideDock: VrHandControls.Panel? = null
    private val handGuideVisible get() = handSetup != null || handSettings
    private val playArea = PlayArea()

    /** Rebase only the room anchor when the runtime changes the origin of its tracking space. */
    @Keep @Synchronized
    fun playAreaSpaceChanged(previousPose: FloatArray?) {
        val pose = VrTrackingMath.head(previousPose)
        systemOutline = null
        stroke.reset()
        if (pose == null) room.clear() else room.rebase(pose.position, pose.right, pose.up, pose.normal)
        if (handSetup == null && (!room.ready || areaPage == AreaPage.DRAW)) {
            showHandSettings(false)
            showAreaPage(AreaPage.SETUP)
        }
    }
    private val game = FourthwardGame(levels, progress, progressStore::save).apply {
        if (resume.index != levelIndex) selectLevel(resume.index)
    }
    private enum class AreaPage { SETUP, DRAW }
    private var areaPage: AreaPage? = null
    private var returnControl = 0
    private enum class MapPage { WELCOME, IN_GAME, HIDDEN }
    private var mapPage = MapPage.WELCOME
    private val welcomeVisible get() = mapPage == MapPage.WELCOME
    private val levelListVisible get() = mapPage != MapPage.HIDDEN
    private var mapWindow = levelGraph.windowForLevel(resume.index, PalmAction.CONTEXT)
    private val mapFirstRow get() = mapWindow.firstRow
    private var welcomeDock: VrHandControls.Panel? = null
    private var completionMapDock: VrHandControls.Panel? = null
    private var welcomeModel: FloatArray? = null
    private val welcomeTesseract = WelcomeTesseract()
    private var exhibitUploaded = false
    private val input = InputState()
    private val focusPolicy = VrFocusPolicy(input)
    private val keyboardMode = AtomicBoolean(false)
    private val focusReset = AtomicBoolean(true)
    @Volatile private var focused = false
    private var ui = VrUiRenderer()
    private var worldDirty = true
    private val gameplayMeshCache = GameplayWorldMeshCache()
    private val worldGeometryOffset = FloatArray(3)
    private var referenceVisible = true
    private var debugVisible = false
    private var navigationRevision = 0L
    private var feedbackRevision = 0L
    private var effectsSceneRevision = 0L
    private val worldEffects = VrWorldEffects()
    private var selectedControl = 0
    private var clickFeedback = 0.0
    private var blockedFeedback = 0.0
    private var deathFeedback = 0.0
    private var completionRemainingSeconds: Double? = null
    private var lastHead = VrTrackingMath.Pose(Vec3(0.0, 1.65, 0.0), Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
    private var gameplaySpace: VrTrackingMath.LevelSpace? = null
    private var diagnosticsElapsed = 0.0
    private var motionSinceLog = false
    private var referenceHeadPosition: Vec3? = null
    private val handControls = VrHandControls()
    private var rotationActive = false
    private val pullHaptics = PullHaptics(context)
    private var lastPullPhase = VrHandControls.PullPhase.IDLE
    private var lastFrameNanos = 0L
    private var panelPose: VrTrackingMath.Pose? = null
    private var debugAnchor: Vec3? = null
    private var pointer: PalmPointerPosition? = null
    private var hoveredAction: PalmAction? = null
    private var dwellProgress = 0.0
    private var pressedAction: PalmAction? = null
    private var contextualTutorial: InLevelTutorial? = null
    private var tutorialSandbox: TutorialSandbox? = null
    private var sandboxMeshUploaded = false
    private val tutorialButtonInput = VrHandControls()
    private var activeCue: TutorialCue? = null
    private var cueAge = 0.0
    private var lesson: LessonPlayer? = null
    private var lessonAnchor: VrPose? = null
    private var lessonPanelScale = 1.0
    private var lessonDockDismissed = false
    private var narratedRevision: Pair<Int, Long>? = null
    private var wasLessonAnimating = false
    private var panelControlFocused = false
    private var lessonFeedbackAction: PalmAction? = null
    private val soundtrack: GameSoundtrack = GameSoundtrack(context, skipStartup) { narration.setAudioAllowed(it) }
    private val narration: LessonNarration = LessonNarration(context, soundtrack::setSpeaking)
    val startupPlayed get() = soundtrack.startupPlayed

    @Keep
    @Synchronized
    fun setFocused(value: Boolean) {
        // An immersive runtime may own focus instead of the Android host window. Losing this
        // window clears transient input, but cannot override the OpenXR session's authority.
        updateFocus(focusPolicy.windowFocus(value))
    }

    @Keep
    @Synchronized
    fun setResumed(value: Boolean) {
        updateFocus(focusPolicy.resumed(value))
    }

    @Keep
    @Synchronized
    fun setXrFocused(value: Boolean) {
        updateFocus(focusPolicy.xrFocused(value))
    }

    private fun updateFocus(state: VrFocusPolicy.Change) {
        if (state.clearTransient) focusReset.set(true)
        if (focused != state.active) Log.i(TAG, "focus resumed=${state.resumed} xr=${state.xrFocused} active=${state.active}")
        focused = state.active
        soundtrack.setActive(focused)
        narration.setActive(focused && !levelListVisible && areaPage == null && !handGuideVisible &&
            (lesson != null || activeCue != null && tutorialSandbox == null))
    }

    @Keep
    fun onKeyEvent(event: KeyEvent): Boolean {
        val key = when (event.keyCode) {
            KeyEvent.KEYCODE_W -> InputKey.FORWARD
            KeyEvent.KEYCODE_S -> InputKey.BACKWARD
            KeyEvent.KEYCODE_A -> InputKey.LEFT
            KeyEvent.KEYCODE_D -> InputKey.RIGHT
            KeyEvent.KEYCODE_SPACE -> InputKey.ASCEND
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> InputKey.DESCEND
            KeyEvent.KEYCODE_Q -> InputKey.ROTATE_LEFT
            KeyEvent.KEYCODE_E -> InputKey.ROTATE_RIGHT
            KeyEvent.KEYCODE_M -> InputKey.MENU
            KeyEvent.KEYCODE_F2 -> InputKey.THEME
            KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_P -> InputKey.RESET
            KeyEvent.KEYCODE_V -> InputKey.REFERENCE
            KeyEvent.KEYCODE_T -> InputKey.RESTART
            KeyEvent.KEYCODE_N -> InputKey.NEXT_LEVEL
            KeyEvent.KEYCODE_B -> InputKey.PREVIOUS_STEP
            KeyEvent.KEYCODE_H -> InputKey.LESSON
            KeyEvent.KEYCODE_L -> InputKey.LEVEL_LIST
            KeyEvent.KEYCODE_ESCAPE -> InputKey.BACK
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> InputKey.LEVEL_1
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> InputKey.LEVEL_2
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> InputKey.LEVEL_3
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> InputKey.LEVEL_4
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> InputKey.LEVEL_5
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> InputKey.LEVEL_6
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> InputKey.LEVEL_7
            KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> InputKey.LEVEL_8
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> InputKey.LEVEL_9
            KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_DOWN -> InputKey.PREVIOUS_GROUP
            KeyEvent.KEYCODE_RIGHT_BRACKET, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_UP -> InputKey.NEXT_GROUP
            KeyEvent.KEYCODE_TAB -> InputKey.SELECT
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> InputKey.ACTIVATE
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_UP) {
            input.key(key, false)
            return focused
        }
        if (event.action != KeyEvent.ACTION_DOWN || !focused) return false
        keyboardMode.set(true)
        input.key(key, true, event.repeatCount > 0, event.isShiftPressed)
        if (event.repeatCount == 0) Log.d(TAG, "key=$key")
        return true
    }

    /** Head XYZ + xyzw. Hands contain 26 joint positions and an optional palm quaternion, or null on tracking loss. */
    @Keep
    @Synchronized
    fun frame(deltaSeconds: Float, head: FloatArray?, leftHand: FloatArray?, rightHand: FloatArray?, controls: FloatArray): VrRenderFrame {
        val dt = deltaSeconds.toDouble().let { if (it.isFinite() && it >= 0.0) it else 0.0 }
        val clockStep = dt.coerceAtMost(0.1)
        val now = System.nanoTime()
        val elapsedSeconds = if (lastFrameNanos == 0L) 0.0 else (now - lastFrameNanos) / 1e9
        val handDt = maxOf(dt, elapsedSeconds)
        lastFrameNanos = now
        val reviewBefore = stroke.canConfirm
        if (focusReset.getAndSet(false)) {
            controllerPanelPointer.reset()
            tutorialButtonInput.resetInput()
            playArea.resetPulse()
            if (areaPage == AreaPage.DRAW) stroke.interrupt()
            handGuideDock = null
            welcomeDock = null
            welcomeModel = null
            exhibitUploaded = false
            resetHandTracking()
            worldDirty = true
        }
        clickFeedback = (clickFeedback - clockStep).coerceAtLeast(0.0)
        blockedFeedback = (blockedFeedback - clockStep).coerceAtLeast(0.0)
        deathFeedback = (deathFeedback - clockStep).coerceAtLeast(0.0)
        val tracked = VrTrackingMath.head(head)
        if (!launchRecorded && focused && tracked != null) {
            uiPreferences.edit().putBoolean(HAS_LAUNCHED, true).apply()
            launchRecorded = true
        }
        floorLocated = head?.getOrNull(9) == 1f
        roomVisible = head?.getOrNull(10) == 1f
        val left = VrTrackingMath.hand(leftHand, true, allowPartial = true)
        val right = VrTrackingMath.hand(rightHand, false, allowPartial = true)
        val wasDrawing = areaPage == AreaPage.DRAW
        val drawPanelAim = if (wasDrawing) {
            val dock = tracked?.takeIf { focused && !stroke.captured }?.let(::frontDock)
            controllerPanelPointer.update(controls, dock, activePanelLayout(), disabledPanelActions(), ui.interactionReady(navigationRevision))
        } else null
        var completedStroke = false
        if (wasDrawing && tracked != null && focused && roomVisible && floorLocated && drawPanelAim?.consumesTrigger != true) {
            val inputs = listOf(stroke.controller(controls, 1, 0.0), stroke.pointer(right, 1, tracked.position, handDt, 0.0),
                stroke.controller(controls, 0, 0.0), stroke.pointer(left, 0, tracked.position, handDt, 0.0))
            completedStroke = stroke.update(inputs, tracked.position, 0.0, elapsedSeconds = handDt)
            if (completedStroke) confirmDrawnArea()
        } else if (wasDrawing && stroke.captured) stroke.interrupt(handDt)
        val reviewChanged = areaPage == AreaPage.DRAW && reviewBefore != stroke.canConfirm
        if (reviewChanged) {
            selectedControl = if (stroke.canConfirm) 1 else 0
            resetNavigationPage()
        }
        val clearance = tracked?.position?.let(room::clearance) ?: Double.POSITIVE_INFINITY
        // A smaller player-drawn zone can supplement the actual PICO perimeter.
        val checkSystemOutline = systemOutline != null && areaPage == null
        var closestSystemEdge = if (checkSystemOutline && tracked != null) systemOutlineClearance(tracked.position)
            else Double.POSITIVE_INFINITY
        val outside = room.ready && minOf(clearance, closestSystemEdge) < 0.0 && areaPage == null
        if ((outside || wasOutside) && tracked != null && !welcomeVisible && lesson == null) {
            gameplaySpace = gameplaySpace?.reanchored(tracked.position, game.trackedHead)
        }
        if (outside != wasOutside) {
            resetHandTracking()
            input.clearForPageChange()
            Log.i(TAG, "outside-play-area=$outside")
        }
        wasOutside = outside
        if (focused && tracked != null && room.ready && !outside && lesson == null &&
            !levelListVisible && areaPage == null && !handGuideVisible) {
            completionRemainingSeconds?.let { seconds ->
                val remaining = seconds - clockStep
                val hearingCompletion = activeCue == TutorialCue.THROUGH && cueAge < 8.0 && panelPose == null && !debugVisible
                if (!hearingCompletion) {
                    if (remaining <= 0.0) advanceAfterCompletion(tracked) else completionRemainingSeconds = remaining
                }
            }
        }
        val beforeFrame = game.frame
        val beforeCompleted = game.completed
        val beforeDeaths = game.deathCount
        val beforeMissionRevision = game.missionRevision
        val beforeCheckpoints = game.completedCheckpointIds
        val beforeObservation = game.observationStep
        val previousRawHead = lastHead.position
        val startedInLesson = lesson != null
        val startedInLevelList = levelListVisible || areaPage != null || handGuideVisible
        if (tracked != null) {
            lastHead = tracked
            if (focused && lesson != null && lessonAnchor == null) {
                val right = VrTrackingMath.horizontalRight(tracked) ?: Vec3(1.0, 0.0, 0.0)
                val normal = Vec3(-right.z, 0.0, right.x)
                val position = tracked.position - normal * 1.25
                lessonAnchor = VrPose(position.copy(y = maxOf(0.80, position.y - 0.10)), right, Vec3(0.0, 1.0, 0.0), normal)
                worldDirty = true
                Log.i(TAG, "lesson-anchor=$lessonAnchor")
            }
            if (focused && !outside && areaPage == null && lesson == null && !welcomeVisible) {
                val space = gameplaySpace
                if (space == null) {
                    restartGameplay(tracked)
                    logState("initial-rebased-head")
                } else {
                    val allowed = space.localVector(room.allowedMotion(space.trackingPosition(game.trackedHead), tracked.position))
                    val result = game.updateTrackedHead(space.localPosition(tracked.position), allowed)
                    if (result.blocked) blockedFeedback = 0.8
                }
                if ((tracked.position - previousRawHead).lengthSquared() > 1e-8) motionSinceLog = true
            }
        }
        val tutorialDock = tracked?.takeIf { focused && !outside && tutorialButtonAvailable() }
            ?.let(::tutorialButtonDock)
        val aimDock = if (!focused || outside || tracked == null || wasDrawing) null else when {
            handGuideVisible -> handGuideDock(tracked)
            areaPage != null -> frontDock(tracked)
            welcomeVisible || completionMapDock != null ->
                panelPose?.let { VrHandControls.Panel(it, lessonPanelScale) } ?: activeDock(tracked)
            else -> null
        }
        val aimingAtTutorial = aimDock == null && tutorialDock != null
        val aim = drawPanelAim ?: controllerPanelPointer.update(controls, aimDock ?: tutorialDock,
            if (aimingAtTutorial) PalmPanelLayout.tutorialButton else activePanelLayout(),
            if (aimDock == null) emptySet() else disabledPanelActions(),
            aimingAtTutorial || ui.interactionReady(navigationRevision))
        val actions = if (game.deathCount == beforeDeaths) {
            input.controller(controllerState(controls)?.let {
                if (wasDrawing || aim.consumesTrigger) it.copy(activate = false, selectNext = false) else it
            }, now)
            input.frame(dt, now)
        } else InputFrame()
        val commandPage = navigationRevision
        aim.click?.takeUnless { reviewChanged || completedStroke }?.let { action ->
            if (aimingAtTutorial) toggleTutorialSandbox()
            else {
                panelControlFocused = true
                selectedControl = activePanelLayout().buttons.indexOfFirst { it.action == action }
                clickFeedback = .18
                execute(action)
            }
        }
        for (command in actions.commands) {
            if (navigationRevision != commandPage || completedStroke || reviewChanged || (outside && command != InputCommand.TOGGLE_DEBUG_PANEL)) break
            command(command)
            // Do not apply the old page's remaining queued clicks to its replacement.
            if (navigationRevision != commandPage || game.deathCount != beforeDeaths) break
        }
        if (focused && tracked != null && navigationRevision == commandPage && ui.interactionReady(commandPage)) {
            val setup = handSetup
            val step = setup?.step
            if (setup?.apply(actions) == true) {
                if (step == HandSetup.Step.CONTROLLER_ROTATE) {
                    saveHandMode(null)
                    finishHandSetup()
                } else resetHandSetupPage()
            }
        }
        val previousPullPhase = lastPullPhase
        val hand = when {
            !focused || tracked == null -> {
                resetHandTracking()
                VrHandControls.Frame()
            }
            outside || completedStroke || game.deathCount != beforeDeaths -> VrHandControls.Frame()
            else -> updateHands(handDt, elapsedSeconds, tracked,
                left.takeUnless { wasDrawing && stroke.captured || aim.consumesTrigger },
                right.takeUnless { wasDrawing && stroke.captured || aim.consumesTrigger })
        }
        if (!aimingAtTutorial && aim.cursor != null && !reviewChanged && navigationRevision == commandPage && (hand.pointer == null || aim.consumesTrigger)) {
            pointer = aim.cursor
            hoveredAction = aim.hover
            pressedAction = aim.click
            dwellProgress = 0.0
        }
        val tutorialContact = if (focused && !outside && tracked != null && tutorialDock != null &&
            tutorialButtonAvailable() && !aim.consumesTrigger && !hand.pulling && !hand.rotation.active) {
            tutorialButtonInput.update(handDt, tracked, left, right, tutorialDock,
                PalmPanelLayout.tutorialButton, emptySet(), interactionReady = true, allowMotion = false,
                panelHoldDeltaSeconds = elapsedSeconds, allowPanelDismiss = false, fixedDock = true,
                interactionMode = handMode, allowPanelRecall = false, mixedRayPinch = handMode == null)
        } else {
            tutorialButtonInput.resetInput()
            VrHandControls.Frame()
        }
        if (tutorialContact.action != null) toggleTutorialSandbox()
        fun canSimulate() = room.ready && !outside && !completedStroke && focused && tracked != null && navigationRevision == commandPage &&
            game.deathCount == beforeDeaths && lesson == null && !startedInLesson && !levelListVisible && !startedInLevelList &&
            areaPage == null && !handGuideVisible
        val theta = if (abs(actions.thetaRadians) > 1e-12) actions.thetaRadians
            else hand.rotation.deltaRadians
        var rotated = 0.0
        if (canSimulate() && abs(theta) > 1e-12) {
            val angleBefore = game.frame.angleRadians
            if (game.rotate(theta)) {
                rotated = Math.IEEEremainder(game.frame.angleRadians - angleBefore, Math.PI * 2.0)
                motionSinceLog = true
            }
            if (game.lastMotionBlocked) blockedFeedback = 0.8
        }
        var pullGlow = false
        if (canSimulate()) {
            val movingWithKeysOrController = actions.moveRightMeters != 0.0 ||
                actions.moveForwardMeters != 0.0 || actions.moveUpMeters != 0.0
            val rawMovement = if (movingWithKeysOrController) {
                VrTrackingMath.locomotion(tracked!!, actions.moveRightMeters, actions.moveForwardMeters, actions.moveUpMeters)
            } else VrTrackingMath.pullMovement(tracked!!, hand.forwardMeters)
            if (rawMovement.lengthSquared() > 1e-16) {
                val result = game.move(checkNotNull(gameplaySpace).localVector(rawMovement))
                motionSinceLog = motionSinceLog || result.changed
                if (result.blocked) blockedFeedback = 0.8
            }
            pullGlow = hand.pulling && !movingWithKeysOrController && !game.locomotionLocked
        }
        if (canSimulate() && game.tickWorld(clockStep)) {
            worldDirty = true
            motionSinceLog = true
        }
        if (!welcomeVisible && lesson == null && !startedInLesson && game.tickObservation(clockStep, canSimulate())) {
            worldDirty = true
            logState("observation=${game.observationStep}/${game.observationCount}")
        }
        if (game.deathCount != beforeDeaths) respawn()
        worldDirty = worldDirty || game.frame !== beforeFrame || beforeCompleted != game.completed ||
            beforeMissionRevision != game.missionRevision
        if (beforeCheckpoints != game.completedCheckpointIds) logState("checkpoint")
        if (!beforeCompleted && game.completed) {
            logState("completed")
            if (lesson == null && !startedInLesson && !levelListVisible) {
                completionRemainingSeconds = COMPLETION_FEEDBACK_SECONDS
            }
        }
        if (beforeCheckpoints != game.completedCheckpointIds || beforeCompleted != game.completed ||
            beforeObservation != game.observationStep) feedbackRevision++
        lesson?.let { player ->
            if (player.tick(clockStep, focused && !outside && tracked != null && !levelListVisible && areaPage == null && !handGuideVisible)) worldDirty = true
            val key = player.levelIndex to player.revision
            if (lessonAnchor != null && focused && !levelListVisible && key != narratedRevision) {
                narratedRevision = key
                narration.setActive(true)
                narration.play(player.currentStep.id)
                Log.i(TAG, "lesson-step level=${player.levelIndex + 1} step=${player.stepIndex + 1}/${player.stepCount} id=${player.currentStep.id} revision=${player.revision}")
            }
            if (wasLessonAnimating && !player.isAnimating) Log.i(TAG, "lesson-held step=${player.currentStep.id}")
            wasLessonAnimating = player.isAnimating
        }
        diagnosticsElapsed += clockStep
        if (diagnosticsElapsed >= 1.0 && motionSinceLog) {
            diagnosticsElapsed = 0.0
            motionSinceLog = false
            logState("motion")
        }
        val playing = canSimulate() && panelPose == null && !debugVisible
        if (game.completed) tutorialSandbox = null
        updateContextualTutorial(clockStep, elapsedSeconds, playing, tracked, right, rotated)
        val sandboxVisible = tutorialSandbox != null && focused && tracked != null && !outside &&
            !levelListVisible && areaPage == null && !handGuideVisible && !game.completed
        val sandboxChanged = tutorialSandbox?.tick(clockStep, sandboxVisible) == true
        val sandboxVertices = when {
            sandboxVisible && (!sandboxMeshUploaded || sandboxChanged) -> tutorialSandbox?.vertices()
            !sandboxVisible && sandboxMeshUploaded -> EMPTY_SANDBOX
            else -> null
        }
        sandboxMeshUploaded = sandboxVisible
        val button = tutorialDock?.takeIf { tutorialButtonAvailable() }?.let { dock ->
            VrGuideButton(dock.pose.renderPose(), tutorialSandbox != null,
                contextualTutorial?.needsAttention == true && tutorialSandbox == null,
                aim.cursor.takeIf { aimingAtTutorial } ?: tutorialContact.pointer,
                tutorialContact.dwellProgress, keyboardMode.get())
        }
        val layout = activePanelLayout()
        val selected = layout.buttons.getOrNull(selectedControl)?.action
        val activeLesson = lesson
        val setupStep = handSetup?.step
        val showMap = levelListVisible && areaPage == null && !handGuideVisible
        val disabled = disabledPanelActions()
        val usingButtons = keyboardMode.get() || panelControlFocused
        val keyboardFocus = usingButtons && (handGuideVisible || areaPage != null || debugVisible || welcomeVisible || activeLesson != null)
        val panel = VrPanelState(referenceVisible,
            theme = theme,
            interactionHint = handMode.panelHint,
            handGuideTitle = handSetup?.title
                ?: "面板手势设置".takeIf { handSettings },
            handGuideInstructions = when (setupStep) {
                HandSetup.Step.SUMMON, HandSetup.Step.CHOICE -> "${handModeDescription()}。${setupStep.instructions}"
                null -> "${handModeDescription()}。选择一种常用操作。".takeIf { handSettings }
                else -> setupStep.instructions
            },
            handGuideSkippable = handSetup?.canSkip == true,
            handGuideReminder = setupStep != null,
            areaInstruction = when {
                areaPage == null -> null
                !floorLocated -> "请在头显系统中校准地面，完成后回来绘制。"
                !roomVisible -> "等待房间透视就绪。"
                areaPage == AreaPage.SETUP -> "站在空地中央，画出可以安全走动的范围。"
                stroke.message != null -> stroke.message
                stroke.phase == BoundaryStroke.Phase.CLOSED -> "轮廓已闭合，松手即可确认。"
                stroke.captured -> "回到起点后松开，确认活动区。"
                else -> "站在圈内，用地面光点围出空地。"
            },
            hoveredAction = hoveredAction ?: selected?.takeIf { pointer == null && keyboardFocus },
            pressedAction = pressedAction ?: if (clickFeedback > 0.0) {
                if (activeLesson != null) lessonFeedbackAction else if (debugVisible && usingButtons) selected else null
            } else null,
            pointer = pointer,
            dwellProgress = dwellProgress,
            contextLabel = when {
                setupStep?.controllerPractice == true -> "改用手势教程"
                setupStep != null -> "练习按钮"
                else -> contextLabel()
            },
            referenceLabel = if (game.level.expedition != null) "提示" else "参考平面",
            referenceSelected = game.level.expedition == null && referenceVisible,
            debugMode = usingButtons && (debugVisible || welcomeVisible),
            labels = if (handGuideVisible || levelListVisible || areaPage != null) null else activeLesson?.let { listOf("上一步", "重播本步", if (it.isAnimating) "演示中" else if (it.isLastStep) "开始探索" else "下一步") },
            disabled = disabled,
            header = if (levelListVisible || handGuideVisible) null else activeLesson?.let {
                val buttons = if (keyboardMode.get()) "Tab 选择 · Enter 确认" else handMode.panelHint
                "讲解 ${it.stepIndex + 1} / ${it.stepCount} · $buttons"
            },
            layout = layout,
            levelItems = if (showMap) mapWindow.nodes.map { node ->
                val index = node.index
                VrLevelItem(index, levels[index].title, game.progress.isUnlocked(index), game.progress.isCompleted(index), index == game.levelIndex,
                    hasIntroduction = LessonTutorials.hasLesson(index), code = catalog.levelCode(index),
                    lockedReason = lockedReason(index))
            } else emptyList(),
            groupTitle = if (showMap) "关卡路线" else null,
            startLabel = if (!welcomeVisible || areaPage != null || handGuideVisible) null else if (resume.returning) "继续 ${catalog.levelCode(resume.index)}" else "开始游戏",
            completedCount = game.progress.completedCount,
            map = if (showMap) VrLevelMapState(
                levelGraph.nodes.map { VrMapNode(it.index, it.row, it.column, game.progress.isCompleted(it.index), game.progress.isUnlocked(it.index), it.width) },
                mapWindow.edges.map { VrMapEdge(it.fromIndex, it.toIndex) },
                mapFirstRow, levelGraph.totalRows, game.progress.completedCount, levels.size,
                mapWindow.visibleRows,
            ) else null)
        val voiceLabel = when (narration.status) {
            LessonNarration.Status.PLAYING -> "语音讲解中"
            LessonNarration.Status.PAUSED -> "语音已暂停"
            LessonNarration.Status.PREPARING -> "准备语音"
            LessonNarration.Status.UNAVAILABLE -> if (keyboardMode.get()) "字幕讲解 · R 重试语音" else "字幕讲解 · 可点重播"
            else -> "讲解已结束 · 可继续观察"
        }
        val lessonStatus = activeLesson?.let { VrLessonStatus(it.stepIndex, it.stepCount, it.currentStep.title,
            it.currentStep.narration, it.isAnimating, voiceLabel,
            geometryTopic = it.definition.geometryTopic, anchorPose = lessonAnchor, motionTopic = it.definition.motionTopic,
            gesture = it.currentStep.gesture) }
        val handFeedbackCurrent = navigationRevision == commandPage && !aim.consumesTrigger
        val uiFrame = ui.render(VrUiState(activeLesson?.let { Math.toDegrees(it.scene.angleRadians) } ?: game.rotationDegrees, tutorialStatus(), panel,
            panelPose = if (focused) panelPose?.renderPose() else null, headPose = lastHead.renderPose(),
            lesson = lessonStatus, panelScale = lessonPanelScale,
            active = focused && tracked != null, outsideArea = outside, pageRevision = navigationRevision,
            feedbackRevision = feedbackRevision,
            aimOrigin = hand.aimOrigin?.takeIf { handFeedbackCurrent && pointer == hand.pointer },
            pinchGuide = hand.pinchGuide?.takeIf { handFeedbackCurrent },
            practiceSwipe = hand.rotation.guide.takeIf { setupStep == HandSetup.Step.ROTATE },
            leftPanelHold = hand.leftPanelHold.takeIf { handFeedbackCurrent },
            rightPanelHold = hand.rightPanelHold.takeIf { handFeedbackCurrent },
            guideButton = button, cueCaption = cueCaption().takeIf { playing }), now)
        val gameplayScene = !welcomeVisible && activeLesson == null && gameplaySpace != null
        val geometry = if (gameplayScene) gameplayMeshCache.update(game) else {
            gameplayMeshCache.clear()
            null
        }
        val worldMesh = geometry?.mesh
        val referenceOrigin = referenceHeadPosition
        val referencesMoved = referenceOrigin == null ||
            (game.trackedHead - referenceOrigin).lengthSquared() >= 0.002 * 0.002
        val references = if (gameplayScene && (worldDirty || referencesMoved)) {
            referenceHeadPosition = game.trackedHead
            VrSceneBuilder.buildReferences(game, referenceVisible, theme)
        } else null
        if (!gameplayScene) referenceHeadPosition = null
        val vertices = when {
            gameplayScene -> worldMesh?.vertices
            !worldDirty -> null
            welcomeVisible -> if (welcomeModel != null) WelcomeEnvironment.build(theme) else floatArrayOf()
            activeLesson != null && lessonAnchor != null -> LessonSceneBuilder.build(activeLesson.scene, lessonAnchor!!)
            else -> floatArrayOf()
        }
        if (gameplayScene || vertices != null) worldDirty = false
        val exhibitVisible = welcomeVisible && welcomeModel != null
        val projection = if (exhibitVisible) welcomeTesseract.projection(
            if (focused && tracked != null) clockStep else 0.0) else null
        val levelSpace = gameplaySpace
        val swipe = hand.rotation.guide.takeIf { playing }
        val effects = when {
            exhibitVisible -> if (exhibitUploaded) null else WelcomeTesseract.vertices
            welcomeVisible -> floatArrayOf()
            else -> worldEffects.frame(game, clockStep, focused && tracked != null,
                visible = activeLesson == null && !levelListVisible, sceneRevision = effectsSceneRevision,
                showGuidance = playing && contextualTutorial == null && !catalog.isTutorial(game.levelIndex),
                viewForward = levelSpace?.localVector(lastHead.normal * -1.0) ?: Vec3(0.0, 0.0, -1.0),
                swipeOrigin = swipe?.let { levelSpace?.localPosition(it.origin) },
                swipeDirection = swipe?.let { levelSpace?.localVector(it.direction) })
        }
        if (!welcomeVisible && worldEffects.rotationHintStarted && playing && contextualTutorial == null && activeCue == null) {
            playCue(TutorialCue.STALLED_ROTATE)
        }
        var closestEdge = clearance
        if (focused && areaPage == null && tracked != null && room.ready) {
            // A reaching hand can approach a physical obstacle while the head is still safely inside.
            val leftReach = left?.index?.tip ?: ControllerAim.read(controls, 0)?.origin
            val rightReach = right?.index?.tip ?: ControllerAim.read(controls, 1)?.origin
            for (point in listOfNotNull(leftReach, rightReach)) {
                closestEdge = minOf(closestEdge, room.clearance(point))
                if (checkSystemOutline) closestSystemEdge = minOf(closestSystemEdge, systemOutlineClearance(point))
            }
        }
        val nearerSystemOutline = systemOutline.takeIf { closestSystemEdge < minOf(.60, closestEdge) }
        val warningDistance = minOf(closestEdge, closestSystemEdge)
        val boundary = playArea.feedback(warningDistance.takeIf { focused && areaPage == null && tracked != null })
        val physicalWarning = boundary.strength
        val boundaryPulse = boundary.pulse
        exhibitUploaded = exhibitVisible
        return VrRenderFrame(vertices, uiFrame.uiBitmap, uiFrame.uiQuads, effects,
            hudBitmap = uiFrame.hudBitmap,
            worldModel = if (welcomeVisible) welcomeModel else if (activeLesson == null) gameplaySpace?.worldModel else null,
            worldGeometryOffset = geometry?.translation?.takeUnless { it == Vec3.ZERO }?.let {
                worldGeometryOffset[0] = it.x.toFloat()
                worldGeometryOffset[1] = it.y.toFloat()
                worldGeometryOffset[2] = it.z.toFloat()
                worldGeometryOffset
            },
            referenceVertices = references?.vertices ?: if (vertices != null && !gameplayScene) floatArrayOf() else null,
            referencePlaneFirstVertex = references?.planeFirstVertex ?: 0,
            worldAnnotationFirstVertex = worldMesh?.annotationFirstVertex ?: ((vertices?.size ?: 0) / 7),
            exhibitProjection = projection, lightEnvironment = theme == UiThemeMode.LIGHT,
            calibrationPreview = areaPage != null || outside,
            boundaryVertices = room.mesh(tracked?.position?.takeIf { focused }, stroke.cursor.takeIf { areaPage == AreaPage.DRAW },
                warningDistance, nearerSystemOutline),
            controllerPulseMs = when {
                boundaryPulse -> pullHaptics.boundaryPulse()
                playing -> pullHaptics.transition(previousPullPhase, hand.pullPhase)
                else -> 0
            },
            pullGlow = playing && pullGlow || setupStep == HandSetup.Step.PULL && hand.pulling,
            physicalWarning = physicalWarning,
            showTrackedHands = focused && tracked != null,
            sandboxVertices = sandboxVertices)
    }

    private fun controllerState(values: FloatArray): InputControllerState? {
        if (values.size < 6 || values.take(6).any { !it.isFinite() }) return null
        val bits = values[5].toInt().takeIf { it in 0..127 } ?: 0
        return InputControllerState(values[0] > 0.5f, values[1] > 0.5f,
            values[2].toDouble(), values[3].toDouble(), values[4].toDouble(),
            menu = bits and 1 != 0, activate = bits and 2 != 0, reset = bits and 4 != 0,
            reference = bits and 8 != 0, restart = bits and 16 != 0, nextLevel = bits and 32 != 0,
            selectNext = bits and 64 != 0)
    }

    private fun activePanelLayout(): PalmPanelSpec = when {
        handSetup != null -> checkNotNull(handSetup).layout()
        handSettings -> HandSetup.settings
        areaPage == AreaPage.SETUP -> PalmPanelLayout.boundarySetup
        areaPage == AreaPage.DRAW -> if (stroke.canConfirm) PalmPanelLayout.reviewBoundary else PalmPanelLayout.drawBoundary
        levelListVisible -> mapWindow.layout
        lesson != null -> PalmPanelLayout.lessonMenu
        else -> PalmPanelLayout.game
    }

    private fun disabledPanelActions(): Set<PalmAction> = if (handGuideVisible) {
        if (handSetup?.canSkip == false) setOf(PalmAction.BACK) else emptySet()
    } else if (areaPage != null) buildSet {
        if (areaPage == AreaPage.SETUP && !room.ready) add(PalmAction.BACK)
        if (!floorLocated || !roomVisible) add(PalmAction.DRAW_AREA)
        if (!floorLocated || !roomVisible) add(PalmAction.CONFIRM_AREA)
    } else if (levelListVisible) buildSet {
        levelActions.forEachIndexed { row, action ->
            val index = mapWindow.nodes.getOrNull(row)?.index
            if (index == null || !game.progress.isUnlocked(index)) add(action)
        }
        if (mapFirstRow == 0) add(PalmAction.PREVIOUS_GROUP)
        if (mapFirstRow == levelGraph.maxFirstRow) add(PalmAction.NEXT_GROUP)
    } else lesson?.let { player -> buildSet {
        if (player.stepIndex == 0) add(PalmAction.RESET_ANGLE)
        if (player.isAnimating) add(PalmAction.CONTEXT)
    } } ?: emptySet()

    private fun resetNavigationPage() {
        navigationRevision++
        clickFeedback = 0.0
        lessonFeedbackAction = null
        resetPanelInput()
        handControls.resetMotion()
        lastPullPhase = VrHandControls.PullPhase.IDLE
        rotationActive = false
        input.clearForPageChange()
    }

    private fun showAreaPage(next: AreaPage?) {
        narration.setActive(focused && next == null && (lesson != null || activeCue != null))
        if (areaPage == null) {
            returnControl = activePanelLayout().buttons.indexOfFirst { it.action == PalmAction.DRAW_AREA }.coerceAtLeast(0)
        }
        if (next == null && !welcomeVisible && lesson == null) {
            // The user may have physically moved during calibration. Preserve the virtual position.
            gameplaySpace = gameplaySpace?.reanchored(lastHead.position, game.trackedHead)
            worldDirty = true
        }
        if (areaPage == AreaPage.DRAW || next == AreaPage.DRAW) stroke.reset()
        if (next == AreaPage.DRAW) room.begin(0.0)
        areaPage = next
        selectedControl = if (next == null) returnControl else 0
        resetNavigationPage()
        Log.i(TAG, "play-area-page=${next ?: "closed"}")
    }

    private fun finishHandSetup() {
        handSetup = null
        handGuideDock = null
        resetHands()
        showAreaPage(AreaPage.SETUP)
    }

    private fun resetHandSetupPage() {
        resetNavigationPage()
        handControls.resetForScene()
        handGuideDock = null
        selectedControl = 0
        Log.i(TAG, "hand-setup-step=${handSetup?.step?.name}")
    }

    private fun handModeDescription(): String =
        "当前使用${handMode?.let { "「${HandSetup.selectionLabel(it)}」" } ?: "手柄或键盘"}"

    private fun saveHandMode(mode: HandInteractionMode?) {
        handMode = mode
        val saved = mode?.name ?: HandSetup.CONTROLLER_MODE
        uiPreferences.edit().putString(HAND_MODE, saved).apply()
        Log.i(TAG, "hand-mode=$saved")
    }

    private fun showHandSettings(visible: Boolean) {
        if (handSettings == visible) return
        handSettings = visible
        handGuideDock = null
        selectedControl = 0
        resetNavigationPage()
    }

    private fun confirmDrawnArea() {
        playArea.resetPulse()
        showAreaPage(null)
        if (welcomeVisible) selectedControl = mapWindow.layout.buttons.indexOfFirst { it.action == PalmAction.CONTEXT }
        Log.i(TAG, "play-area-confirmed=drawn")
    }

    private fun showLevelList(visible: Boolean, keyboard: Boolean = false) {
        if (welcomeVisible || levelListVisible == visible) return
        mapPage = if (visible) MapPage.IN_GAME else MapPage.HIDDEN
        completionRemainingSeconds = null
        if (!visible) completionMapDock = null
        if (keyboard) {
            debugVisible = true
            panelControlFocused = true
        }
        if (visible) mapWindow = levelGraph.windowForLevel(game.levelIndex)
        selectedControl = if (visible) mapWindow.nodes.indexOfFirst { it.index == game.levelIndex }.coerceAtLeast(0)
            else if (lesson != null) 2 else 0
        resetNavigationPage()
        narration.setActive(focused && lesson != null && !visible)
        Log.i(TAG, "level-map=$visible firstRow=$mapFirstRow slots=${mapWindow.nodes.map { catalog.levelCode(it.index) }} completedIds=${game.progress.completedIds}")
        logState("level-map=$visible")
    }

    private fun backFromList() {
        showLevelList(false)
    }

    private fun changeGroup(direction: Int, dragging: Boolean = false) {
        if (!levelListVisible) return
        val next = (mapFirstRow + direction).coerceIn(0, levelGraph.maxFirstRow)
        if (next == mapFirstRow) return
        mapWindow = levelGraph.window(next, if (welcomeVisible) PalmAction.CONTEXT else PalmAction.BACK)
        val action = if (direction > 0) PalmAction.NEXT_GROUP else PalmAction.PREVIOUS_GROUP
        selectedControl = mapWindow.layout.buttons.indexOfFirst { it.action == action }
        if (!dragging) resetNavigationPage()
        Log.i(TAG, "map-row=$mapFirstRow slots=${mapWindow.nodes.map { catalog.levelCode(it.index) }}")
    }

    private fun chooseSlot(slot: Int) {
        if (!levelListVisible) return
        mapWindow.nodes.getOrNull(slot)?.index?.let(::chooseLevel)
    }

    private fun lockedReason(index: Int): String {
        val missing = levelGraph.prerequisiteIndices(index).filterNot(game.progress::isCompleted)
            .sortedBy { levelGraph.nodes.first { node -> node.index == it }.row }
        return if (missing.isEmpty()) "可进入" else "需完成 " + missing.joinToString("、") { catalog.levelCode(it) }
    }

    private fun chooseLevel(index: Int) {
        if (!levelListVisible) return
        if (!game.selectLevel(index)) {
            Log.i(TAG, "level-selection-denied=${index + 1}")
            return
        }
        enterLevel()
        logState("level-selected")
    }

    private fun selectControl(direction: Int) {
        panelControlFocused = true
        if (!handGuideVisible && areaPage == null && lesson == null && !welcomeVisible && !debugVisible) { debugVisible = true; resetHands() }
        val buttons = activePanelLayout().buttons
        val disabled = disabledPanelActions()
        repeat(buttons.size) {
            selectedControl = (selectedControl + direction + buttons.size) % buttons.size
            if (buttons[selectedControl].action !in disabled) return
        }
    }

    private fun command(command: InputCommand) {
        if (handGuideVisible) {
            when (command) {
                InputCommand.SELECT_NEXT_CONTROL -> selectControl(1)
                InputCommand.SELECT_PREVIOUS_CONTROL -> selectControl(-1)
                InputCommand.ACTIVATE_CONTROL -> activePanelLayout().buttons.getOrNull(selectedControl)?.let { execute(it.action) }
                InputCommand.BACK -> execute(PalmAction.BACK)
                else -> Unit
            }
            return
        }
        if (areaPage != null) {
            when (command) {
                InputCommand.SELECT_NEXT_CONTROL -> selectControl(1)
                InputCommand.SELECT_PREVIOUS_CONTROL -> selectControl(-1)
                InputCommand.ACTIVATE_CONTROL -> execute(activePanelLayout().buttons[selectedControl].action)
                InputCommand.BACK, InputCommand.TOGGLE_DEBUG_PANEL, InputCommand.TOGGLE_LEVEL_LIST -> execute(PalmAction.BACK)
                else -> Unit
            }
            return
        }
        when (command) {
            InputCommand.TOGGLE_THEME -> { execute(PalmAction.TOGGLE_THEME); return }
            InputCommand.TOGGLE_LEVEL_LIST -> { showLevelList(!levelListVisible, keyboard = true); return }
            InputCommand.BACK -> {
                if (levelListVisible) backFromList()
                else if (debugVisible) { debugVisible = false; resetHands() }
                else if (tutorialSandbox != null) toggleTutorialSandbox()
                return
            }
            InputCommand.CHOOSE_LEVEL_1 -> { chooseSlot(0); return }
            InputCommand.CHOOSE_LEVEL_2 -> { chooseSlot(1); return }
            InputCommand.CHOOSE_LEVEL_3 -> { chooseSlot(2); return }
            InputCommand.CHOOSE_LEVEL_4 -> { chooseSlot(3); return }
            InputCommand.CHOOSE_LEVEL_5 -> { chooseSlot(4); return }
            InputCommand.CHOOSE_LEVEL_6 -> { chooseSlot(5); return }
            InputCommand.CHOOSE_LEVEL_7 -> { chooseSlot(6); return }
            InputCommand.CHOOSE_LEVEL_8 -> { chooseSlot(7); return }
            InputCommand.CHOOSE_LEVEL_9 -> { chooseSlot(8); return }
            InputCommand.PREVIOUS_GROUP -> { changeGroup(-1); return }
            InputCommand.NEXT_GROUP -> { changeGroup(1); return }
            InputCommand.TOGGLE_DEBUG_PANEL -> {
                if (levelListVisible) { showLevelList(false); debugVisible = false }
                else debugVisible = !debugVisible
                panelControlFocused = debugVisible
                resetHands(); logState("debug-panel=$debugVisible"); return
            }
            InputCommand.SELECT_NEXT_CONTROL -> { selectControl(1); return }
            InputCommand.SELECT_PREVIOUS_CONTROL -> { selectControl(-1); return }
            InputCommand.ACTIVATE_CONTROL -> {
                if (welcomeVisible || debugVisible || panelPose != null) {
                    panelControlFocused = true
                    clickFeedback = 0.18
                    execute(activePanelLayout().buttons[selectedControl].action)
                }
                return
            }
            else -> Unit
        }
        // A selector is modal for artificial movement and commands. Physical tracking stays live.
        if (levelListVisible) return
        val activeLesson = lesson
        if (activeLesson != null) {
            when (command) {
                InputCommand.NEXT_LEVEL -> lessonAction(PalmAction.CONTEXT)
                InputCommand.PREVIOUS_LESSON_STEP -> lessonAction(PalmAction.RESET_ANGLE)
                InputCommand.RESET_ANGLE, InputCommand.TOGGLE_REFERENCE -> lessonAction(PalmAction.TOGGLE_REFERENCE)
                InputCommand.RESTART_LEVEL, InputCommand.OPEN_LESSON -> {
                    activeLesson.restart(); worldDirty = true; resetHands(); selectedControl = 2
                }
                else -> Unit
            }
            return
        }
        when (command) {
            InputCommand.RESET_ANGLE -> execute(PalmAction.RESET_ANGLE)
            InputCommand.TOGGLE_REFERENCE -> execute(PalmAction.TOGGLE_REFERENCE)
            InputCommand.RESTART_LEVEL -> retryLevel()
            InputCommand.NEXT_LEVEL -> advanceAfterCompletion()
            InputCommand.OPEN_LESSON -> when {
                contextualTutorial != null -> toggleTutorialSandbox()
                game.level.expedition != null -> requestHint()
                LessonTutorials.hasLesson(game.levelIndex) -> enterLevel()
            }
            else -> Unit
        }
    }

    private fun execute(action: PalmAction) {
        if (action in disabledPanelActions()) return
        if (handGuideVisible) {
            val mode = HandSetup.selection(action)
            val setup = handSetup
            when {
                handSettings && action == PalmAction.BACK -> showHandSettings(false)
                handSettings && mode != null -> {
                    saveHandMode(mode)
                    showHandSettings(false)
                }
                action == PalmAction.BACK -> finishHandSetup()
                action == PalmAction.SELECT_CONTROLLER && setup?.step == HandSetup.Step.SUMMON -> {
                    setup.begin(controller = true)
                    resetHandSetupPage()
                }
                action == PalmAction.CONTEXT && setup?.step?.controllerPractice == true -> {
                    setup.begin(controller = false)
                    resetHandSetupPage()
                }
                setup?.step == HandSetup.Step.CHOICE && mode != null -> {
                    saveHandMode(mode)
                    finishHandSetup()
                }
            }
            return
        }
        if (action == PalmAction.DRAW_AREA && focused) {
            showAreaPage(AreaPage.DRAW)
            return
        }
        if (areaPage != null) {
            if (!focused) return
            when (action) {
                PalmAction.BACK -> showAreaPage(when {
                    areaPage == AreaPage.DRAW && stroke.canConfirm -> AreaPage.DRAW
                    room.ready -> null
                    else -> AreaPage.SETUP
                })
                PalmAction.CONFIRM_AREA -> if (stroke.confirm(lastHead.position)) confirmDrawnArea()
                else -> return
            }
            feedbackRevision++
            return
        }
        if (action == PalmAction.TOGGLE_THEME) {
            theme = theme.toggled()
            uiPreferences.edit().putBoolean(DARK_MODE, theme == UiThemeMode.DARK).apply()
            worldDirty = true
            Log.i(TAG, "theme=$theme")
            return
        }
        if (action == PalmAction.HAND_SETTINGS) { showHandSettings(true); return }
        if (action == PalmAction.LEVEL_LIST) { showLevelList(true); return }
        if (levelListVisible) {
            when (action) {
                PalmAction.CONTEXT -> if (welcomeVisible) {
                    enterLevel(showLesson = resume.showLesson)
                    logState("start-selected")
                }
                PalmAction.BACK -> backFromList()
                PalmAction.PREVIOUS_GROUP -> changeGroup(-1)
                PalmAction.NEXT_GROUP -> changeGroup(1)
                else -> levelActions.indexOf(action).takeIf { it >= 0 }?.let(::chooseSlot)
            }
            return
        }
        if (lesson != null) { lessonAction(action); return }
        when (action) {
            PalmAction.SHOW_TUTORIAL -> toggleTutorialSandbox()
            PalmAction.RESET_ANGLE -> game.resetAngle()
            PalmAction.TOGGLE_REFERENCE -> if (game.level.expedition != null) requestHint() else referenceVisible = !referenceVisible
            PalmAction.CONTEXT -> if (game.completed) advanceAfterCompletion() else retryLevel()
            else -> return
        }
        worldDirty = true
        blockedFeedback = 0.0
        logState("action=$action")
    }

    private fun updateHands(
        dt: Double, elapsedSeconds: Double, head: VrTrackingMath.Pose, left: HandLandmarks?, right: HandLandmarks?,
    ): VrHandControls.Frame {
        val setup = handSetup
        val step = setup?.step
        val trainingMotion = step == HandSetup.Step.PULL || step == HandSetup.Step.ROTATE
        val guideDock = if (handGuideVisible) handGuideDock(head) else null
        val debugDock = if (!handGuideVisible && debugVisible && !welcomeVisible && completionMapDock == null) {
            val anchor = debugAnchor ?: (head.position - head.normal * .65 - head.up * .08).also { debugAnchor = it }
            VrTrackingMath.panelPose(anchor, head)?.let { VrHandControls.Panel(it) }
        } else {
            debugAnchor = null
            null
        }
        val dock = when {
            trainingMotion -> null
            guideDock != null -> guideDock
            areaPage != null -> frontDock(head)
            else -> debugDock ?: activeDock(head)
        }
        val layout = activePanelLayout()
        val disabled = disabledPanelActions()
        val interactionReady = ui.interactionReady(navigationRevision)
        val interactionMode = if (handSettings || step == HandSetup.Step.CHOICE) null else step?.mode ?: handMode
        val mixedRayPinch = interactionMode == null
        val handFrame = handControls.update(dt, head, left, right, dock, layout, disabled,
            interactionReady = interactionReady,
            allowMotion = trainingMotion || !handGuideVisible && areaPage == null && lesson == null && !levelListVisible,
            allowPull = step == HandSetup.Step.PULL || !handGuideVisible && !game.locomotionLocked && (!game.completed || game.level.motionTopic != null),
            fixedDock = areaPage != null || guideDock != null && step != HandSetup.Step.SUMMON,
            allowPanelDismiss = step == HandSetup.Step.CLOSE || !handGuideVisible && !welcomeVisible && areaPage == null,
            allowPanelRecall = step == HandSetup.Step.SUMMON || !handGuideVisible,
            allowMapDrag = levelListVisible && areaPage == null && !handGuideVisible,
            interactionMode = interactionMode,
            mixedRayPinch = mixedRayPinch,
            panelHoldDeltaSeconds = elapsedSeconds)
        // The skip can use the saved mode even during another gesture's exercise.
        // Motion exercises also need the skip separate from the undocked motion detector.
        val frame = if (setup?.canSkip == true && (trainingMotion || step?.mode != null && step.mode != handMode)) {
            val skipLayout = if (trainingMotion) layout else HandSetup.skipFromPractice
            val skip = guideSkipInput.update(dt, head, left, right, guideDock, skipLayout, disabled,
                interactionReady = interactionReady,
                allowMotion = false,
                panelHoldDeltaSeconds = elapsedSeconds,
                allowPanelDismiss = false,
                fixedDock = true,
                interactionMode = handMode,
                allowPanelRecall = false,
                mixedRayPinch = handMode == null)
            if (trainingMotion || skip.action == PalmAction.BACK ||
                handFrame.action == null && (skip.pressed == PalmAction.BACK || skip.hovered == PalmAction.BACK)) {
                skip.copy(rotation = handFrame.rotation, pullPhase = handFrame.pullPhase, forwardMeters = handFrame.forwardMeters)
            } else handFrame
        } else handFrame
        // A keyboard shortcut may be used while wearing a headset. Switch the hints back
        // on an intentional hand action so merely tracking a resting hand never steals focus.
        if (frame.action != null || frame.opened || frame.closed || frame.mapDragRows != 0 ||
            frame.pulling || frame.rotation.active) {
            keyboardMode.set(false)
            panelControlFocused = false
        }
        if (rotationActive != frame.rotation.active) Log.i(TAG, "right-hand-swipe=${frame.rotation.active}")
        if (lastPullPhase != frame.pullPhase) Log.i(TAG, "hand-pull=${frame.pullPhase}")
        rotationActive = frame.rotation.active
        lastPullPhase = frame.pullPhase
        panelPose = guideDock?.pose ?: frame.panel?.pose
        lessonPanelScale = frame.panel?.scale ?: 1.0
        pointer = frame.pointer
        dwellProgress = frame.dwellProgress
        hoveredAction = frame.hovered
        pressedAction = frame.pressed
        if (frame.opened) Log.i(TAG, "hand-panel=opened at=${panelPose?.position}")
        if (frame.action != PalmAction.BACK && setup?.apply(frame) == true) {
            resetHandSetupPage()
            return frame
        }
        if (frame.closed && !handGuideVisible) {
            debugVisible = false
            lessonDockDismissed = lesson != null
            if (levelListVisible) backFromList()
            Log.i(TAG, "hand-panel=closed")
        }
        if (frame.mapDragRows != 0) changeGroup(frame.mapDragRows, dragging = true)
        frame.action?.let { action ->
            execute(action)
            val gesture = when {
                frame.clickedByDwell -> "hand-dwell"
                frame.clickedByPinch -> "hand-pinch"
                else -> "hand-index-poke"
            }
            Log.i(TAG, "$gesture=$action")
        }
        return frame
    }

    private fun handGuideDock(head: VrTrackingMath.Pose): VrHandControls.Panel = handGuideDock ?: run {
        val right = VrTrackingMath.horizontalRight(head) ?: head.right
        val normal = Vec3(-right.z, 0.0, right.x)
        val position = head.position - normal * .49 - Vec3(0.0, .085, 0.0)
        VrHandControls.Panel(VrTrackingMath.Pose(position, right, Vec3(0.0, 1.0, 0.0), normal))
            .also { handGuideDock = it }
    }

    private fun activeDock(head: VrTrackingMath.Pose): VrHandControls.Panel? {
        completionMapDock?.let { return it }
        if (!welcomeVisible) return lessonDock()?.let(handControls::lessonPanel)
        welcomeDock?.let { return it }
        val pose = VrTrackingMath.startPanelPose(head) ?: return null
        return VrHandControls.Panel(pose).also {
            welcomeDock = it
            welcomeModel = VrTrackingMath.levelSpace(head).worldModel.apply { this[13] = head.position.y.toFloat() }
            worldDirty = true
            Log.i(TAG, "start-map anchor=${pose.position} level=${catalog.levelCode(resume.index)} lesson=${resume.showLesson} returning=${resume.returning} firstRow=$mapFirstRow theme=$theme")
        }
    }

    private fun frontDock(head: VrTrackingMath.Pose): VrHandControls.Panel {
        val right = VrTrackingMath.horizontalRight(head) ?: head.right
        val normal = Vec3(-right.z, 0.0, right.x)
        val pos = head.position - normal * .56 - Vec3(0.0, .065, 0.0)
        return VrHandControls.Panel(VrTrackingMath.Pose(pos, right, Vec3(0.0, 1.0, 0.0), normal))
    }

    private fun lessonDock(): VrHandControls.Panel? {
        val definition = lesson?.definition ?: return null
        val anchor = lessonAnchor ?: return null
        if (lessonDockDismissed) return null
        val geometryLesson = definition.geometryTopic != null || definition.motionTopic != null
        val x = if (geometryLesson) 0.0 else .35
        val y = if (geometryLesson) GeometryLessonLayout.CONTROL_HEIGHT else -.23
        return VrHandControls.Panel(VrTrackingMath.Pose(anchor.position + anchor.right * x + anchor.normal * .60 +
            anchor.up * y, anchor.right, anchor.up, anchor.normal), scale = 1.6)
    }

    private fun clearPanelFeedback() {
        pointer = null
        dwellProgress = 0.0
        hoveredAction = null
        pressedAction = null
    }

    private fun resetPanelInput() {
        handControls.resetForPage()
        guideSkipInput.resetForPage()
        clearPanelFeedback()
    }

    private fun resetHandTracking() {
        handControls.resetInput()
        guideSkipInput.resetInput()
        clearHandFrame()
    }

    private fun clearHandFrame() {
        clearPanelFeedback()
        rotationActive = false
        lastPullPhase = VrHandControls.PullPhase.IDLE
        panelPose = null
        debugAnchor = null
    }

    private fun resetHands() {
        handControls.resetForScene()
        guideSkipInput.resetForScene()
        clearHandFrame()
        lessonDockDismissed = false
    }

    private fun enterLevel(showLesson: Boolean = true) {
        navigationRevision++
        effectsSceneRevision++
        mapPage = MapPage.HIDDEN
        completionMapDock = null
        completionRemainingSeconds = null
        welcomeDock = null
        welcomeModel = null
        val contextual = TutorialSandbox.supports(game.levelIndex)
        contextualTutorial = if (contextual) InLevelTutorial(game) else null
        tutorialSandbox = null
        activeCue = null
        lesson = if (!contextual && showLesson && LessonTutorials.hasLesson(game.levelIndex)) LessonPlayer(game.levelIndex) else null
        lessonAnchor = null
        narratedRevision = null
        wasLessonAnimating = false
        panelControlFocused = false
        lessonFeedbackAction = null
        selectedControl = if (lesson != null) 2 else 0
        debugVisible = false
        blockedFeedback = 0.0
        deathFeedback = 0.0
        gameplaySpace = null
        resetHands()
        worldDirty = true
        input.clearForPageChange()
        narration.stop()
        narration.setActive(focused && lesson != null)
        progressStore.saveResume(game.level.id, showLesson = lesson != null)
        // Exploration is rebased on the next valid tracked pose, including after startup tracking loss.
    }

    private fun restartGameplay(head: VrTrackingMath.Pose) {
        val space = VrTrackingMath.levelSpace(head)
        gameplaySpace = space
        worldDirty = true
        game.restartLevel(space.localPosition(head.position))
    }

    private fun tutorialButtonAvailable(): Boolean = contextualTutorial != null && room.ready && areaPage == null &&
        !handGuideVisible && !levelListVisible && !game.completed && panelPose == null && !debugVisible

    private fun tutorialButtonDock(head: VrTrackingMath.Pose): VrHandControls.Panel {
        val right = VrTrackingMath.horizontalRight(head) ?: Vec3(1.0, 0.0, 0.0)
        val normal = Vec3(-right.z, 0.0, right.x)
        val position = head.position - normal * .50 - Vec3(0.0, .23, 0.0)
        val pose = VrTrackingMath.panelPose(position, head) ?: VrTrackingMath.Pose(position, right, Vec3(0.0, 1.0, 0.0), normal)
        return VrHandControls.Panel(pose)
    }

    private fun toggleTutorialSandbox() {
        val tutorial = contextualTutorial ?: return
        if (!focused || game.completed || levelListVisible || areaPage != null || handGuideVisible) return
        if (tutorialSandbox != null) {
            tutorialSandbox = null
        } else {
            tutorialSandbox = TutorialSandbox.open(game.levelIndex, lastHead, game.level.goalColorArgb)
            tutorial.viewedSandbox()
            stopCue()
        }
        Log.i(TAG, "tutorial-sandbox=${tutorialSandbox != null}")
    }

    private fun playCue(cue: TutorialCue) {
        activeCue = cue
        cueAge = 0.0
        narration.setActive(true)
        narration.play(cue.clip, guidance = true)
        Log.i(TAG, "tutorial-cue=${cue.clip}")
    }

    private fun stopCue() {
        if (activeCue == null) return
        activeCue = null
        narration.stop()
    }

    private fun cueCaption(): String? = activeCue?.text

    private fun updateContextualTutorial(dt: Double, elapsedSeconds: Double, playing: Boolean,
                                         tracked: VrTrackingMath.Pose?, right: HandLandmarks?, rotated: Double) {
        if (lesson != null) return
        narration.setActive(playing && tutorialSandbox == null)
        if (!playing || tracked == null || tutorialSandbox != null) {
            contextualTutorial?.interruptTracking()
            return
        }
        activeCue?.let { cue ->
            cueAge += dt
            val state = narration.status.takeIf { narration.currentStepId == cue.clip }
            val captionSeconds = (cue.text.length * .16).coerceIn(2.1, 10.0)
            if (state == LessonNarration.Status.COMPLETED ||
                state == LessonNarration.Status.UNAVAILABLE && cueAge >= captionSeconds || cueAge > 20.0) stopCue()
        }
        val space = gameplaySpace ?: return
        val forward = space.localVector(tracked.normal * -1.0)
        // Discontinuous poses cannot supply evidence of a lateral hand gesture or a glance.
        if (elapsedSeconds > .20) contextualTutorial?.interruptTracking()
        val tutorial = contextualTutorial ?: return
        if (!game.completed) tutorial.update(dt, forward, tracked, right, rotated, activeCue == null)?.let(::playCue)
        else if (game.level.id == "around" && tutorial.finish()) {
            stopCue()
            playCue(TutorialCue.THROUGH)
        }
    }

    private fun respawn() {
        // The collision already restored the level. Align it in front of the user's live pose.
        gameplaySpace = VrTrackingMath.levelSpace(lastHead, game.trackedHead)
        effectsSceneRevision++
        debugVisible = false
        mapPage = MapPage.HIDDEN
        completionMapDock = null
        completionRemainingSeconds = null
        selectedControl = 0
        resetNavigationPage()
        resetHands()
        blockedFeedback = 0.0
        deathFeedback = 2.0
        worldDirty = true
        resetContextualTutorial()
        logState("respawn")
    }

    private fun contextLabel(): String = when {
        game.completed && nextCompletionLevel() != null -> "下一课"
        game.completed -> "关卡路线"
        game.hasCheckpoint && !game.completed -> "返回路标"
        else -> "重试"
    }

    private fun nextCompletionLevel(): Int? = levelGraph.singleUnlockedSuccessor(game.levelIndex, game.progress)

    private fun advanceAfterCompletion(head: VrTrackingMath.Pose = lastHead) {
        completionRemainingSeconds = null
        if (!game.completed) return
        val next = nextCompletionLevel()
        if (next != null && game.selectLevel(next)) {
            enterLevel()
            logState("next")
        } else {
            resetHands()
            completionMapDock = frontDock(head)
            showLevelList(true, keyboard = keyboardMode.get())
        }
    }

    private fun retryLevel() {
        completionRemainingSeconds = null
        val restored = game.retryAtCheckpoint(gameplaySpace?.localPosition(lastHead.position))
        if (!restored) gameplaySpace = VrTrackingMath.levelSpace(lastHead, game.trackedHead)
        navigationRevision++
        effectsSceneRevision++
        input.clearForPageChange()
        resetHands()
        worldDirty = true
        blockedFeedback = 0.0
        deathFeedback = 0.0
        resetContextualTutorial()
        logState(if (restored) "checkpoint-retry" else "restart")
    }

    private fun resetContextualTutorial() {
        if (contextualTutorial != null) contextualTutorial = InLevelTutorial(game)
        tutorialSandbox = null
        stopCue()
    }

    private fun requestHint() {
        if (game.requestHint()) {
            worldDirty = true
            logState("hint=${game.hintTier}")
        }
    }

    private fun lessonAction(action: PalmAction) {
        val player = lesson ?: return
        when (action) {
            PalmAction.RESET_ANGLE -> if (!player.previous()) return
            PalmAction.TOGGLE_REFERENCE -> player.replay()
            PalmAction.CONTEXT -> {
                if (player.isAnimating) return
                if (player.isLastStep) {
                    lesson = null
                    navigationRevision++
                    effectsSceneRevision++
                    narration.stop()
                    narration.setActive(false)
                    // Observation can involve unrestricted room-scale walking. Start the actual
                    // level under the current head, never credit tutorial walking as game progress.
                    progressStore.saveResume(game.level.id, showLesson = false)
                    restartGameplay(lastHead)
                    input.clearForPageChange()
                    debugVisible = false
                    resetHands()
                    selectedControl = 0
                    worldDirty = true
                    logState("lesson-finished")
                    return
                }
                if (!player.next()) return
            }
            else -> return
        }
        selectedControl = 2
        navigationRevision++
        lessonFeedbackAction = action
        clickFeedback = 0.18
        resetPanelInput()
        worldDirty = true
    }

    @Keep
    @Synchronized
    fun close() { narration.close(); soundtrack.close(); ui.close(); worldEffects.reset(); resetHands(); input.setEnabled(false) }

    private fun tutorialStatus(): VrTutorialStatus {
        val nextObservation = game.level.geometryTopic?.let { topic ->
            GeometryExhibits.observations(topic).getOrNull(game.observationStep)?.angleDegrees?.toInt()
        }
        return VrTutorialStatus(game.level.title, catalog.levelCode(game.levelIndex), game.completed, keyboardMode.get(),
            objectives = if (contextualTutorial == null) ObjectiveFlow.forGame(game) else emptyList(),
            manualHint = game.missionHint, observationAngle = nextObservation)
    }

    private fun VrTrackingMath.Pose.renderPose() = VrPose(position, right, up, normal)
    private fun logState(reason: String) {
        val forward = lastHead.normal * -1.0
        Log.i(TAG, "$reason rawHead=${lastHead.position} viewForward=$forward levelForward=${gameplaySpace?.localVector(forward)} " +
            "playerHead4=${game.playerWorld()} playerFeet4=${game.playerFootWorld()} theta=${game.rotationDegrees} " +
            "level=${game.levelIndex + 1} completed=${game.completed} origin=${game.frame.origin} " +
            "checkpoints=${game.completedCheckpointIds} hint=${game.hintTier} chapter=${catalog.levelCode(game.levelIndex)} " +
            "motionTime=${game.motionTimeSeconds} observation=${game.observationStep}/${game.observationCount} deaths=${game.deathCount}")
    }
    private companion object {
        const val TAG = "FourthwardXR/Game"
        const val DARK_MODE = "dark_mode"
        const val HAND_MODE = "hand_mode"
        const val HAS_LAUNCHED = "has_launched_vr"
        const val COMPLETION_FEEDBACK_SECONDS = .9
        val EMPTY_SANDBOX = floatArrayOf()
        val levelActions = PalmPanelLayout.levelActions
    }
}

/** Pure focus policy shared by both callback paths; window focus is not XR session authority. */
internal class VrFocusPolicy(private val input: InputState) {
    data class Change(val active: Boolean, val clearTransient: Boolean, val resumed: Boolean, val xrFocused: Boolean)
    private var resumed = false
    private var xrFocused = false
    private var active = false

    @Synchronized fun resumed(value: Boolean): Change { resumed = value; return reconcile() }
    @Synchronized fun xrFocused(value: Boolean): Change { xrFocused = value; return reconcile() }
    @Synchronized fun windowFocus(value: Boolean): Change {
        if (!value) { input.setEnabled(false); input.setEnabled(active) }
        return Change(active, !value, resumed, xrFocused)
    }
    private fun reconcile(): Change {
        val next = resumed && xrFocused
        val clear = active != next || !next
        active = next
        input.setEnabled(active)
        return Change(active, clear, resumed, xrFocused)
    }
}
