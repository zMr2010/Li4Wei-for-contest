package com.fourthward.game.vr

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import com.fourthward.game.core.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** JNI simulation bridge. Only frame() mutates game/gesture/render state; UI callbacks use InputState. */
@Keep
class VrGameBridge(
    context: Context,
    skipStartup: Boolean = false,
    restoredGuideSkippable: Boolean? = null,
    restoredOpening: String? = null,
    openingPositionMs: Int = 0,
) {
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
    private val activity = context as? OpenXrActivity
    private val uiPreferences = uiPreferencesFor(context)
    private val settings = SettingsMenu()
    private var resetFailed = false
    private var mapExpanded = false
    private val foldButtonHold = FoldButtonHold()
    private var settingsDock: VrHandControls.Panel? = null
    private val progressStore = LevelProgressStore(context)
    private val progress = progressStore.loadLevels(levels)
    private val resume = progressStore.loadResume(levels, progress)
    private val home = HomeNavigation(resume, progress)
    private var theme: UiThemeMode
    private var launchRecorded: Boolean
    private val firstVisit: Boolean
    internal val startupGuideSkippable: Boolean
    private var handSetup: HandSetup?
    private val setupLabel get() = if (!room.ready) "设置活动区" else null

    init {
        val preferences = uiPreferences.all
        theme = if (preferences[DARK_MODE] == true) UiThemeMode.DARK else UiThemeMode.LIGHT
        val storedMode = preferences[HAND_MODE]
        launchRecorded = preferences[HAS_LAUNCHED] == true
        val previousLaunch = HandSetup.maySkip(launchRecorded, resume.returning, storedMode)
        firstVisit = OpeningSequence.firstVisit(preferences[PV_WATCHED] as? Boolean, previousLaunch)
        startupGuideSkippable = restoredGuideSkippable ?: previousLaunch
        handSetup = HandSetup(startupGuideSkippable)
    }

    private val guideSkipInput = VrHandControls()
    private var handGuideDock: VrHandControls.Panel? = null
    private val handGuideVisible get() = handSetup != null
    private val playArea = PlayArea()

    /** Rebase only the room anchor when the runtime changes the origin of its tracking space. */
    @Keep @Synchronized
    fun playAreaSpaceChanged(previousPose: FloatArray?) {
        opening.recenter()
        val pose = VrTrackingMath.head(previousPose)
        systemOutline = null
        stroke.reset()
        if (pose == null) room.clear() else room.rebase(pose.position, pose.right, pose.up, pose.normal)
        if (handSetup == null && (!room.ready || areaPage == AreaPage.DRAW)) {
            showAreaPage(AreaPage.SETUP)
        }
    }
    private val game = FourthwardGame(levels, progress, progressStore::save).apply {
        if (resume.index != levelIndex) selectLevel(resume.index)
    }
    private enum class AreaPage { SETUP, DRAW }
    private var areaPage: AreaPage? = null
    private val canReturnHome get() = !handGuideVisible && areaPage == null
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
    private val inputHints = InputHints(uiPreferences.all[HAND_MODE] == HandSetup.CONTROLLER_MODE)
    private val menuMotion = MenuMotion()
    private var motionNotice = 0.0
    private val focusReset = AtomicBoolean(true)
    @Volatile private var focused = false
    private var ui = VrUiRenderer()
    private var worldDirty = true
    private val gameplayMeshCache = GameplayWorldMeshCache()
    private val worldGeometryOffset = FloatArray(3)

    /** Called only by the separate material build on its XR thread after frame(). */
    @Keep
    fun reviewSurface(): FloatArray {
        val frame = game.frame
        val origin = frame.origin
        val strength = if (theme == UiThemeMode.LIGHT && (welcomeVisible || lesson == null)) 1f else 0f
        return if (welcomeVisible) floatArrayOf(0f, 1.45f, 0f, strength)
        else floatArrayOf(origin.dot(frame.right).toFloat(), origin.z.toFloat(), origin.w.toFloat(), strength)
    }
    private var referenceVisible = true
    private var debugVisible = false
    private var navigationRevision = 0L
    private var feedbackRevision = 0L
    private var effectsSceneRevision = 0L
    private val worldEffects = VrWorldEffects()
    private var selectedControl = 0
    private var clickFeedback = 0.0
    private var blockedFeedback = 0.0
    private var completionRemainingSeconds: Double? = null
    private var lastHead = VrTrackingMath.Pose(Vec3(0.0, 1.65, 0.0), Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
    private var gameplaySpace: VrTrackingMath.LevelSpace? = null
    private val stoneCaption = StoneCaption()
    private val stoneSpeech = StoneSpeech()
    private val stoneSwipe = StoneSwipe()
    private val puzzleActive get() = (game.foldRun != null || game.stoneRun != null) && lesson == null &&
        !levelListVisible && areaPage == null && !handGuideVisible
    private val mapAvailable get() = game.level.hasMap && !game.completed && inLevelHudAvailable()
    private val readingMap get() = mapAvailable && mapExpanded && tutorialSandbox == null
    private val foldActive get() = puzzleActive && game.foldRun != null
    private var flippedThisFrame = false
    private val foldCaption = FoldCaption()
    private val foldSpeech = FoldSpeech()
    private var puzzleRecapClip: String? = null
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
    private var pressedAction: PalmAction? = null
    private var contextualTutorial: InLevelTutorial? = null
    private var tutorialSandbox: TutorialSandbox? = null
    private var sandboxMeshUploaded = false
    private val lookDownHud = LookDownHud()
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
    private val opening = VrOpening(
        soundtrack, firstVisit, home.heroAtLaunch, restoredOpening,
        OpeningProgress.start(firstVisit, restoredOpening, openingPositionMs, uiPreferences.all[PV_POSITION]),
        saveFilmPosition = { ms -> uiPreferences.edit().putInt(PV_POSITION, ms).apply() },
    ) {
        uiPreferences.edit().putBoolean(PV_WATCHED, true).remove(PV_POSITION).apply()
    }
    val startupPlayed get() = soundtrack.startupPlayed

    @Synchronized
    internal fun openingCheckpoint() = opening.checkpoint to opening.positionMs

    @Keep @Synchronized
    fun setCinemaTexture(textureId: Int) = opening.setTexture(textureId)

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
        if (focused && !state.active) {
            opening.saveOnPause()
        }
        if (state.clearTransient) focusReset.set(true)
        if (focused != state.active) Log.i(TAG, "focus resumed=${state.resumed} xr=${state.xrFocused} active=${state.active}")
        focused = state.active
        soundtrack.setActive(focused)
        narration.setActive(focused && !levelListVisible && areaPage == null && !handGuideVisible &&
            (lesson != null || activeCue != null && tutorialSandbox == null ||
                puzzleActive && inLevelHudAvailable() && !wasOutside))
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
            closeSettings()
            controllerPanelPointer.reset()
            motionNotice = 0.0
            lookDownHud.reset()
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
        val tracked = VrTrackingMath.head(head)
        // A closed stroke can be accepted before ordinary gameplay tracking runs.
        val previousRawHead = lastHead.position
        if (tracked != null) lastHead = tracked
        if (!launchRecorded && focused && tracked != null) {
            // Record pending film and first tracked launch together. An interrupted setup
            // may unlock guide skipping next launch without losing the film.
            uiPreferences.edit().putBoolean(HAS_LAUNCHED, true).putBoolean(PV_WATCHED, !firstVisit).apply()
            launchRecorded = true
        }
        floorLocated = head?.getOrNull(9) == 1f
        roomVisible = head?.getOrNull(10) == 1f
        val left = VrTrackingMath.hand(leftHand, true, allowPartial = true)
        val right = VrTrackingMath.hand(rightHand, false, allowPartial = true)
        val wasDrawing = areaPage == AreaPage.DRAW
        val drawPanelAim = if (wasDrawing) {
            val dock = tracked?.takeIf { focused && !stroke.captured }?.let(::frontDock)
            // Off-panel presses here draw the floor contour instead of activating a control.
            controllerPanelPointer.update(controls, dock, activePanelLayout(), disabledPanelActions(),
                ui.interactionReady(navigationRevision), reserveActivation = false)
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
            if (outside) closeSettings()
            resetHandTracking()
            input.clearForPageChange()
            Log.i(TAG, "outside-play-area=$outside")
        }
        wasOutside = outside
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

        val calibrated = room.ready && areaPage == null && !handGuideVisible
        val wasInCinema = opening.inCinema
        opening.update(clockStep, calibrated && focused && !outside, tracked)
        if (wasInCinema != opening.inCinema) {
            input.clearForPageChange()
            controllerPanelPointer.reset()
            resetHands()
            welcomeDock = null
            welcomeModel = null
            worldDirty = true
        }
        if (opening.inCinema && calibrated && !outside) {
            // Consume controller edges without firing actions in the hidden menu.
            input.controller(controllerState(controls), now)
            input.frame(dt, now)
            return VrRenderFrame(
                cinemaOpacity = opening.opacity,
                cinemaModel = opening.model,
                cinemaUv = opening.uv,
                boundaryVertices = room.mesh(tracked?.position?.takeIf { focused && warningDistance < .60 },
                    closestEdge = warningDistance, nearerSystemOutline = nearerSystemOutline),
                physicalWarning = physicalWarning,
                controllerPulseMs = if (boundaryPulse) pullHaptics.boundaryPulse() else 0,
            )
        }
        if (!wasDrawing && focused && tracked != null && room.ready && !outside && lesson == null &&
            !levelListVisible && areaPage == null && !handGuideVisible && !settings.visible && panelPose == null && !debugVisible) {
            completionRemainingSeconds?.let { seconds ->
                val remaining = seconds - clockStep
                val hearingCompletion = activeCue == TutorialCue.THROUGH && cueAge < 8.0 && panelPose == null && !debugVisible
                if (!hearingCompletion) {
                    // The normal 0.9 s transition is shorter than a first-time spoken recap.
                    // Keep the original timing on repeats and cap the wait if audio is unavailable.
                    val waitForVoice = puzzleRecapClip != null && puzzleRecapClip != finishedClip() && remaining > -5.0
                    if (remaining <= 0.0 && !waitForVoice) advanceAfterCompletion(tracked)
                    else completionRemainingSeconds = remaining
                }
            }
        }
        if (home.victoryPending && game.completed && focused && tracked != null && !outside &&
            canReturnHome && (panelPose != null || debugVisible)) returnHome()
        flippedThisFrame = false
        val pushesBefore = game.stoneRun?.pushes
        val beforeFrame = game.frame
        val beforeCompleted = game.completed
        val beforeMissionRevision = game.missionRevision
        val beforeCheckpoints = game.completedCheckpointIds
        val beforeObservation = game.observationStep
        val startedInLesson = lesson != null
        val startedInLevelList = levelListVisible || areaPage != null || handGuideVisible || settings.visible
        if (tracked != null) {
            if (focused && !welcomeVisible && lesson != null && lessonAnchor == null && areaPage == null) {
                val right = VrTrackingMath.horizontalRight(tracked) ?: Vec3(1.0, 0.0, 0.0)
                val normal = Vec3(-right.z, 0.0, right.x)
                val position = tracked.position - normal * 1.25
                lessonAnchor = VrPose(position.copy(y = maxOf(0.80, position.y - 0.10)), right, Vec3(0.0, 1.0, 0.0), normal)
                worldDirty = true
                Log.i(TAG, "lesson-anchor=$lessonAnchor")
            }
            if (focused && !outside && !wasDrawing && areaPage == null && lesson == null && !welcomeVisible) {
                val space = gameplaySpace
                if (space == null) {
                    restartGameplay(tracked)
                    logState("initial-rebased-head")
                } else {
                    val allowed = if (game.stoneRun != null && !inLevelHudAvailable()) Vec3.ZERO
                        else space.localVector(room.allowedMotion(space.trackingPosition(game.trackedHead), tracked.position))
                    val result = game.updateTrackedHead(space.localPosition(tracked.position), allowed)
                    if (result.blocked) blockedFeedback = 0.8
                }
                if ((tracked.position - previousRawHead).lengthSquared() > 1e-8) motionSinceLog = true
            }
        }
        val hudHead = tracked?.takeIf { focused && !outside && !wasDrawing && inLevelHudAvailable() }
        val baseHud = lookDownHud.update(hudHead,
            clockStep, tutorial = game.takeIf { contextualTutorial != null && !it.completed }, space = gameplaySpace)
            ?.let { if (game.level.hasMap) it.forFold() else it }
        val readingHud = foldButtonHold.update(baseHud?.takeIf { readingMap }
            ?.let { FoldMapPanel.readingHud(lastHead.renderPose(), it) }, clockStep)
        val lowerHud = readingHud ?: baseHud
        val tutorialDock = lowerHud?.takeIf { tutorialButtonAvailable() }?.buttonDock()
        val hudLayout = when {
            game.level.hasMap -> FoldActions.layout(game.foldRun == null || game.activeFoldPort.isNotEmpty())
            else -> LookDownHud.buttonLayout(lowerHud?.compactTutorial == true)
        }
        val aimDock = if (!focused || outside || tracked == null || wasDrawing) null else when {
            handGuideVisible -> handGuideDock(tracked)
            areaPage != null -> frontDock(tracked)
            settings.visible -> currentSettingsDock(tracked)
            welcomeVisible || completionMapDock != null || panelPose != null ->
                panelPose?.let { VrHandControls.Panel(it, lessonPanelScale) } ?: activeDock(tracked)
            else -> null
        }
        val aimingAtTutorial = aimDock == null && tutorialDock != null
        val aim = drawPanelAim ?: controllerPanelPointer.update(controls, aimDock ?: tutorialDock,
            if (aimingAtTutorial) hudLayout else activePanelLayout(),
            if (aimDock == null) emptySet() else disabledPanelActions(),
            aimingAtTutorial || ui.interactionReady(navigationRevision),
            // Reserve the ray even on a miss or lost aim.
            reserveActivation = aimDock != null || panelPose != null || debugVisible || startedInLevelList ||
                tutorialDock != null)
        val inputController = controllerState(controls)
        if (focused) inputHints.controller(inputController, aim.click != null)
        input.controller(inputController?.let {
            if (wasDrawing || aim.consumesTrigger) it.copy(activate = false, selectNext = false) else it
        }, now)
        val rawActions = input.frame(dt, now)
        val commandPage = navigationRevision
        val menuBeforeInput = playingMenuOpen()
        val canDismiss = focused && tracked != null && !outside && !wasDrawing && !game.completed
        val dismissByStick = menuMotion.update(inputController, menuBeforeInput, canDismiss)
        val walkingAway = menuMotion.walkedAway(tracked, panelPose?.position?.takeIf { menuBeforeInput && canDismiss })
        val dismissMenu = dismissByStick || walkingAway
        // The new stick push and a simultaneous trigger must not activate a hidden selection.
        if (dismissMenu) dismissForMotion(fromHand = false)
        val actions = if (dismissMenu) InputFrame() else rawActions
        aim.click?.takeUnless { dismissMenu || reviewChanged || completedStroke }?.let { action ->
            if (aimingAtTutorial) activateHudButton(action)
            else {
                panelControlFocused = true
                selectedControl = activePanelLayout().buttons.indexOfFirst { it.action == action }
                clickFeedback = .18
                execute(action)
            }
        }
        for (command in actions.commands) {
            if (navigationRevision != commandPage || completedStroke || reviewChanged || (outside && command != InputCommand.TOGGLE_DEBUG_PANEL)) break
            if ((foldActive || game.stoneRun != null) && (!focused || tracked == null || !room.ready && areaPage==null)) break
            command(command, aim.hover)
            // Do not apply the old page's remaining queued clicks to its replacement.
            if (navigationRevision != commandPage) break
        }
        if (focused && tracked != null && navigationRevision == commandPage && ui.interactionReady(commandPage)) {
            val setup = handSetup
            val step = setup?.step
            if (setup?.apply(actions) == true) {
                if (step == HandSetup.Step.CONTROLLER_ROTATE) {
                    saveHandMode(controller = true)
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
            dismissMenu || outside || wasDrawing && areaPage == null -> VrHandControls.Frame()
            else -> updateHands(handDt, elapsedSeconds, tracked,
                left.takeUnless { wasDrawing && stroke.captured || aim.consumesTrigger },
                right.takeUnless { wasDrawing && stroke.captured || aim.consumesTrigger })
        }
        if (!aimingAtTutorial && aim.cursor != null && !reviewChanged && navigationRevision == commandPage && (hand.pointer == null || aim.consumesTrigger)) {
            pointer = aim.cursor
            hoveredAction = aim.hover
            pressedAction = aim.click
        }
        val tutorialContact = if (focused && !outside && tracked != null && tutorialDock != null &&
            tutorialButtonAvailable() && !aim.consumesTrigger && !hand.pulling && !hand.rotation.active) {
            tutorialButtonInput.update(handDt, tracked, left, right, tutorialDock,
                hudLayout, emptySet(), interactionReady = true, allowMotion = false,
                panelHoldDeltaSeconds = elapsedSeconds, allowPanelDismiss = false, fixedDock = true,
                allowPanelRecall = false)
        } else {
            tutorialButtonInput.resetInput()
            VrHandControls.Frame()
        }
        lookDownHud.holdButton((aimingAtTutorial && aim.cursor != null) || tutorialContact.pointer != null)
        foldButtonHold.aim(readingHud, (aimingAtTutorial && aim.hover != null) ||
            tutorialContact.hovered != null || tutorialContact.pressed != null)
        if (tutorialContact.action != null && navigationRevision == commandPage) {
            inputHints.hand()
            activateHudButton(tutorialContact.action)
        }
        fun canSimulate() = room.ready && !outside && !completedStroke && focused && tracked != null && navigationRevision == commandPage &&
            lesson == null && !startedInLesson && !levelListVisible && !startedInLevelList &&
            areaPage == null && !handGuideVisible && !settings.visible && !menuBeforeInput && panelPose == null && !debugVisible
        // A stick already deflected when the player opened the panel is also quarantined.
        if (!menuBeforeInput && playingMenuOpen()) menuMotion.update(inputController, true, false)
        val stickTurn = !menuMotion.waitingForRelease && abs(actions.thetaRadians) > 1e-12
        val theta = if (game.stoneRun != null && canSimulate() && !stickTurn) {
            stoneSwipe.step(game.frame.angleRadians, hand.rotation, handDt)
        } else {
            stoneSwipe.reset()
            if (stickTurn) actions.thetaRadians else hand.rotation.deltaRadians
        }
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
            game.advanceStones(clockStep)
            val movingWithController = !menuMotion.waitingForRelease &&
                (actions.moveRightMeters != 0.0 || actions.moveForwardMeters != 0.0)
            // A grab already measures movement in tracking space. Never project it onto the gaze ray.
            val rawMovement = if (movingWithController) {
                VrTrackingMath.locomotion(tracked!!, actions.moveRightMeters, actions.moveForwardMeters)
            } else hand.pullMovement
            if (rawMovement.lengthSquared() > 1e-16) {
                val result = game.movePlanar(checkNotNull(gameplaySpace).localVector(rawMovement))
                motionSinceLog = motionSinceLog || result.changed
                if (result.blocked) blockedFeedback = 0.8
            }
            pullGlow = hand.pulling && !movingWithController && !game.locomotionLocked
        }
        if (!wasDrawing && areaPage == null && !settings.visible && !welcomeVisible && lesson == null &&
            !startedInLesson && game.tickObservation(clockStep, canSimulate())) {
            worldDirty = true
            logState("observation=${game.observationStep}/${game.observationCount}")
        }
        worldDirty = worldDirty || game.frame !== beforeFrame || beforeCompleted != game.completed ||
            beforeMissionRevision != game.missionRevision
        if (beforeCheckpoints != game.completedCheckpointIds) logState("checkpoint")
        if (!beforeCompleted && game.completed) {
            mapExpanded = false
            logState("completed")
            if (home.victoryPending && (levelListVisible || panelPose != null || debugVisible || settings.visible)) {
                // A physical step into the goal may coincide with summoning a menu.
                returnHome()
            } else if (lesson == null && !startedInLesson && !levelListVisible) {
                // Leave time to read the final sentence about the shared lamp in 2-4.
                completionRemainingSeconds = when {
                    foldActive && game.level.isTutorial -> FOLD_RECAP_SECONDS
                    else -> COMPLETION_FEEDBACK_SECONDS
                }
            }
        }
        if (beforeCheckpoints != game.completedCheckpointIds || beforeCompleted != game.completed ||
            beforeObservation != game.observationStep) feedbackRevision++
        lesson?.let { player ->
            val lessonActive = focused && !outside && tracked != null && !levelListVisible &&
                !wasDrawing && areaPage == null && !handGuideVisible && !settings.visible
            if (player.tick(clockStep, lessonActive)) worldDirty = true
            val key = player.levelIndex to player.revision
            if (lessonAnchor != null && lessonActive && key != narratedRevision) {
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
        // Manual repair confirmation occurs later than an ordinary closed stroke.
        // Keep passthrough for this frame so the menu cannot flash before the fade.
        if (wasDrawing && !completedStroke && areaPage == null && !calibrated) {
            return VrRenderFrame(calibrationPreview = true, boundaryVertices = room.mesh(null))
        }
        val playing = canSimulate()
        if (game.completed) tutorialSandbox = null
        updateContextualTutorial(clockStep, elapsedSeconds, playing, tracked, right, rotated)
        if (foldActive && playing) {
            val prompt = FoldGuidance.prompt(checkNotNull(game.foldRun))
            foldSpeech.next(prompt, finishedClip(), recap = game.completed)?.let { line ->
                if (game.completed) puzzleRecapClip = line.clip
                narration.play(line.clip, LessonNarration.Track.FOLD) { foldSpeech.started(line) }
            }
        }
        val sandboxVisible = tutorialSandbox != null && focused && tracked != null && !outside && !wasDrawing &&
            !levelListVisible && areaPage == null && !handGuideVisible && !settings.visible && !game.completed
        val sandboxChanged = tutorialSandbox?.tick(clockStep, sandboxVisible) == true
        val sandboxVertices = when {
            sandboxVisible && (!sandboxMeshUploaded || sandboxChanged) -> tutorialSandbox?.vertices()
            !sandboxVisible && sandboxMeshUploaded -> EMPTY_SANDBOX
            else -> null
        }
        sandboxMeshUploaded = sandboxVisible
        // Keep the label in the atlas even while looking ahead. Revealing it needs no texture upload.
        val button = if (tutorialButtonAvailable()) {
            VrGuideButton(if (puzzleActive) mapExpanded else tutorialSandbox != null,
                contextualTutorial?.needsAttention == true && tutorialSandbox == null,
                aim.cursor.takeIf { aimingAtTutorial } ?: tutorialContact.pointer,
                flip = game.activeFoldPort.ifEmpty { null },
                fold = foldActive, compactTutorial = lowerHud?.compactTutorial == true,
                stoneHintTier = game.hintTier.takeIf { game.stoneRun != null },
                sectionMapOpen = readingMap.takeIf { game.level.geometryTopic != null })
        } else null
        val layout = activePanelLayout()
        val selected = layout.buttons.getOrNull(selectedControl)?.action
        val activeLesson = lesson.takeUnless { welcomeVisible }
        val setupStep = handSetup?.step
        val showMap = levelListVisible && areaPage == null && !handGuideVisible && !settings.visible
        val disabled = disabledPanelActions()
        val showFocus = panelControlFocused && panelPose != null
        val lockedPreview = if (showMap) mapWindow.lockedPreview(pointer, disabled) else null
        // Menus temporarily own the atlas. The map resumes once the hand panel closes.
        val viewForward = gameplaySpace?.localVector(lastHead.normal * -1.0) ?: Vec3(0.0, 0.0, -1.0)
        val showLevelMap = readingMap && focused && tracked != null && !outside
        val panel = VrPanelState(referenceVisible,
            resetFailed = resetFailed,
            foldMap = when {
                !showLevelMap -> null
                game.level.geometryTopic != null -> SectionMap.from(game, catalog.levelCode(game.levelIndex))
                game.stoneRun != null -> StoneMap.from(game, viewForward, catalog.levelCode(game.levelIndex))
                else -> FoldMap.from(game, viewForward, catalog.levelCode(game.levelIndex))
            },
            theme = theme,
            interactionHint = inputHints.panelHint(),
            controllerMode = inputHints.controllerMode,
            handGuideTitle = handSetup?.title,
            handGuideInstructions = setupStep?.instructions,
            handGuideSkippable = handSetup?.canSkip == true,
            handGuideReminder = handSetup?.showReminder == true,
            areaInstruction = when {
                areaPage == null -> null
                !floorLocated -> "请在头显系统中校准地面，完成后回来绘制。"
                !roomVisible -> "等待房间透视就绪。"
                areaPage == AreaPage.SETUP -> "站在空地中央，画出可以安全走动的范围。"
                stroke.message != null -> stroke.message
                stroke.phase == BoundaryStroke.Phase.CLOSED -> "轮廓已闭合，松手即可确认。"
                stroke.captured -> "让地面光点回到画线起点，再松开。"
                else -> "让地面光点沿空地边缘移动。\n用手势时，请捏合拇指和食指。"
            },
            hoveredAction = hoveredAction ?: lockedPreview ?: selected?.takeIf { showFocus && (pointer == null || inputHints.controllerMode) },
            pressedAction = pressedAction ?: if (clickFeedback > 0.0) {
                if (activeLesson != null) lessonFeedbackAction else if (showFocus) selected else null
            } else null,
            pointer = pointer?.takeUnless {
                areaPage!=null && layout.buttons.none { button -> button.contains(it.x,it.y) }
            },
            contextLabel = when {
                setupStep?.controllerPractice == true -> "改用手势教程"
                setupStep == HandSetup.Step.POKE && pressedAction == PalmAction.CONTEXT -> "收回手指"
                setupStep != null -> "练习按钮"
                else -> contextLabel()
            },
            referenceLabel = when {
                foldActive -> if (mapExpanded) "收起地图" else "地图"
                game.level.expedition != null || game.stoneRun != null -> "提示"
                else -> "参考平面"
            },
            referenceSelected = game.level.expedition == null && game.stoneRun == null && !foldActive && referenceVisible,
            labels = if (handGuideVisible || levelListVisible || areaPage != null) null else activeLesson?.let { listOf("上一步", "重播本步", if (it.isAnimating) "演示中" else if (it.isLastStep) "开始探索" else "下一步") },
            disabled = disabled,
            header = if (showMap) setupLabel?.let { "可先浏览路线。进入关卡前，请点「$it」。" }
            else if (handGuideVisible) null else activeLesson?.let {
                val buttons = inputHints.panelHint()
                "讲解 ${it.stepIndex + 1} / ${it.stepCount} · $buttons"
            },
            layout = if (showLevelMap) FoldMapPanel.layout else layout,
            levelItems = if (showMap) mapWindow.nodes.map { node ->
                val index = node.index
                VrLevelItem(index, levels[index].title, game.progress.isUnlocked(index), game.progress.isCompleted(index), index == game.levelIndex,
                    hasIntroduction = catalog.isTutorial(index), code = catalog.levelCode(index),
                    lockedReason = lockedReason(index), returnsToAttempt = game.returnsToAttempt(index, welcomeVisible && !home.pausedAttempt))
            } else emptyList(),
            groupTitle = if (showMap) "关卡路线" else null,
            startLabel = if (welcomeVisible && showMap) setupLabel ?: home.label(catalog.levelCode(home.index)) else null,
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
            LessonNarration.Status.UNAVAILABLE -> "字幕讲解 · 可点重播"
            else -> "讲解已结束 · 可继续观察"
        }
        val lessonStatus = activeLesson?.let { VrLessonStatus(it.stepIndex, it.stepCount, it.currentStep.title,
            it.currentStep.narration, it.isAnimating, voiceLabel,
            geometryTopic = it.definition.geometryTopic, anchorPose = lessonAnchor,
            gestureHint = it.currentStep.gesture?.let(inputHints::lessonHint)) }
        val handFeedbackCurrent = navigationRevision == commandPage && !aim.consumesTrigger
        val motionTip = when {
            !playing || game.completed -> null
            menuMotion.waitingForRelease && inputHints.controllerMode &&
                (inputController?.leftConnected == true || inputController?.rightConnected == true) ->
                if (game.locomotionLocked) "菜单已收起。松开摇杆，再推右摇杆转动切片。"
                else "菜单已收起。松开摇杆，再推即可移动或转动。"
            motionNotice > 0.0 -> if (game.locomotionLocked) "菜单已收起。张开右手向前伸，再横移转动切片。"
                else "菜单已收起。重新握拳拉动，或张开右手横移。"
            else -> null
        }
        motionNotice = if (hand.pulling || hand.rotation.active) 0.0 else (motionNotice - clockStep).coerceAtLeast(0.0)
        val caption = when {
            game.stoneRun != null -> motionTip?.takeIf { game.hintTier == 0 } ?:
                stoneCaption.update(game, clockStep, playing, viewForward, inputHints.controllerMode)
            foldActive -> motionTip ?: foldCaption.update(game, clockStep, playing && lowerHud == null)
            !playing || tutorialSandbox != null -> null
            motionTip != null -> motionTip
            contextualTutorial != null -> contextualTutorial?.caption(activeCue, lowerHud != null)
            else -> activeCue?.text
        }
        if (playing && game.stoneRun != null) {
            val line = when {
                game.completed -> StoneSpeech.DONE
                else -> caption?.let(narration::stoneClip)
            }
            when (val action = stoneSpeech.update(checkNotNull(game.stoneRun), game.hintTier, line, clockStep, finishedClip())) {
                is StoneSpeech.Action.Play -> {
                    if (game.completed) puzzleRecapClip = action.clip
                    narration.play(action.clip, LessonNarration.Track.STONE)
                }
                StoneSpeech.Action.Stop -> narration.stop()
                null -> Unit
            }
        }
        // A map button can change the active layout during this very frame.
        val displayedHud = if (showLevelMap && baseHud != null)
            readingHud ?: FoldMapPanel.readingHud(lastHead.renderPose(), baseHud) else baseHud
        val uiFrame = ui.render(VrUiState(activeLesson?.let { Math.toDegrees(it.scene.angleRadians) } ?: game.rotationDegrees, tutorialStatus(caption), panel,
            panelPose = if (focused) panelPose?.renderPose() else null, headPose = lastHead.renderPose(),
            lesson = lessonStatus, panelScale = lessonPanelScale,
            active = focused && tracked != null, outsideArea = outside, pageRevision = navigationRevision,
            feedbackRevision = feedbackRevision,
            practiceSwipe = hand.rotation.guide.takeIf { setupStep == HandSetup.Step.ROTATE },
            leftPanelHold = hand.leftPanelHold.takeIf { handFeedbackCurrent },
            rightPanelHold = hand.rightPanelHold.takeIf { handFeedbackCurrent },
            lowerHud = displayedHud.takeIf { playing }, guideButton = button, cueCaption = caption), now)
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
            else -> worldEffects.frame(game, clockStep, canSimulate(),
                visible = activeLesson == null && !levelListVisible, sceneRevision = effectsSceneRevision,
                showGuidance = playing && contextualTutorial == null && !foldActive &&
                    (game.stoneRun != null || !catalog.isTutorial(game.levelIndex)),
                viewForward = viewForward,
                swipeOrigin = swipe?.let { levelSpace?.localPosition(it.origin) },
                swipeDirection = swipe?.let { levelSpace?.localVector(it.direction) })
        }
        if (playing && activeCue == TutorialCue.STALLED_ROTATE && !worldEffects.rotationHintVisible) stopCue()
        if (!welcomeVisible && worldEffects.rotationHintStarted && playing && contextualTutorial == null &&
            !puzzleActive && activeCue == null) {
            playCue(TutorialCue.STALLED_ROTATE)
        }
        exhibitUploaded = exhibitVisible
        return VrRenderFrame(vertices, uiFrame.uiBitmap, uiFrame.uiQuads, effects,
            hudBitmap = uiFrame.hudBitmap, uiBitmapY = uiFrame.uiBitmapY,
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
            calibrationPreview = areaPage != null || outside || (welcomeVisible && !handGuideVisible && !room.ready),
            sceneFade = if (outside || areaPage != null) 0f else opening.sceneFade,
            boundaryVertices = room.mesh(tracked?.position?.takeIf {
                focused && (areaPage==null || floorLocated && roomVisible)
            }, stroke.cursor.takeIf { areaPage == AreaPage.DRAW },
                warningDistance, nearerSystemOutline),
            controllerPulseMs = when {
                boundaryPulse -> pullHaptics.boundaryPulse()
                playing && pushesBefore != null && game.stoneRun?.pushes?.let { it > pushesBefore } == true -> 55
                playing -> pullHaptics.transition(previousPullPhase, hand.pullPhase)
                else -> 0
            },
            pullGlow = playing && pullGlow || setupStep == HandSetup.Step.PULL && hand.pulling,
            physicalWarning = physicalWarning,
            showTrackedHands = focused && tracked != null,
            sandboxVertices = sandboxVertices)
    }

    private fun activePanelLayout(): PalmPanelSpec = when {
        handSetup != null -> checkNotNull(handSetup).layout()
        areaPage == AreaPage.SETUP -> PalmPanelLayout.boundarySetup
        areaPage == AreaPage.DRAW -> if (stroke.canConfirm) PalmPanelLayout.reviewBoundary else PalmPanelLayout.drawBoundary
        settings.visible -> checkNotNull(settings.layout)
        levelListVisible -> mapWindow.layout
        lesson != null -> PalmPanelLayout.lessonMenu
        else -> PalmPanelLayout.game
    }

    private fun disabledPanelActions(): Set<PalmAction> = if (handGuideVisible) {
        if (handSetup?.canSkip == false) setOf(PalmAction.BACK) else emptySet()
    } else if (areaPage != null) buildSet {
        if (areaPage == AreaPage.SETUP && !room.ready) add(PalmAction.BACK)
        if (!floorLocated || !roomVisible) {
            add(PalmAction.DRAW_AREA)
            add(PalmAction.CONFIRM_AREA)
        }
    } else if (settings.visible) emptySet() else if (levelListVisible) buildSet {
        levelActions.forEachIndexed { row, action ->
            val index = mapWindow.nodes.getOrNull(row)?.index
            if (setupLabel != null || index == null || !game.progress.isUnlocked(index)) add(action)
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

    private fun currentSettingsDock(head: VrTrackingMath.Pose): VrHandControls.Panel =
        settingsDock ?: frontDock(head).also { settingsDock = it }

    private fun closeSettings() {
        if (!settings.visible) return
        settings.close()
        resetFailed = false
        settingsDock = null
        selectedControl = 0
        resetNavigationPage()
    }

    private fun toggleLevelMap() {
        // Opening a tutorial hides its map temporarily. The map key brings the map back.
        if (!game.level.hasMap || game.completed || !focused || wasOutside || settings.visible ||
            levelListVisible || handGuideVisible || areaPage != null || lesson != null) return
        mapExpanded = !mapExpanded || tutorialSandbox != null
        tutorialSandbox = null
        dismissPuzzleMenu()
        logState("level-diagram=$mapExpanded")
    }

    // A palm request should immediately reveal the puzzle and resume its narration.
    // A HUD button press alone must never reset movement or re-arm the same press.
    private fun dismissPuzzleMenu() {
        if (panelPose != null || debugVisible) {
            selectedControl = 0
            debugVisible = false
            resetHands()
            resetNavigationPage()
        }
    }

    private fun handleSettings(action: PalmAction) {
        if (!focused || wasOutside) return
        // Confirmation must be a fresh event on the fully rendered page.
        if (action == PalmAction.CONFIRM_CLEAR_USER_DATA &&
            (!settings.confirming || !ui.interactionReady(navigationRevision) || panelPose == null)) return
        resetFailed = false
        when (settings.handle(action)) {
            SettingsMenu.Result.IGNORED -> return
            SettingsMenu.Result.DRAW_AREA -> return showAreaPage(AreaPage.DRAW)
            SettingsMenu.Result.CLEAR_USER_DATA -> {
                resetNavigationPage()
                if (activity?.clearUserDataAndRestart() == true) return
                settings.handle(PalmAction.SETTINGS)
                resetFailed = true
            }
            SettingsMenu.Result.PAGE_CHANGED -> Unit
        }
        if (!settings.visible) settingsDock = null
        selectedControl = if (settings.visible) settings.initialSelection else
            activePanelLayout().buttons.indexOfFirst { it.action == PalmAction.SETTINGS }.coerceAtLeast(0)
        resetNavigationPage()
        Log.i(TAG, "settings=${settings.visible} confirming=${settings.confirming}")
    }

    private fun showAreaPage(next: AreaPage?) {
        narration.setActive(focused && next == null && !levelListVisible && !settings.visible &&
            (lesson != null || activeCue != null))
        if (areaPage == null) {
            returnControl = activePanelLayout().buttons.indexOfFirst { it.action == PalmAction.DRAW_AREA }.coerceAtLeast(0)
        }
        if (next == null) {
            // Keep the level, slice and progress. Reposition only the physical scene and
            // its tracking-space panels, even if the player moved while drawing.
            gameplaySpace = gameplaySpace?.reanchored(lastHead.position, game.trackedHead)
            settingsDock = null
            welcomeDock = null
            welcomeModel = null
            lessonAnchor = null
            if (mapPage == MapPage.IN_GAME) completionMapDock = frontDock(lastHead)
            tutorialSandbox?.reanchor(lastHead)
            sandboxMeshUploaded = false
            debugVisible = false
            panelControlFocused = false
            resetHands(forgetPlacement = true)
            lookDownHud.reset()
            tutorialButtonInput.resetInput()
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

    private fun saveHandMode(controller: Boolean) {
        val saved = if (controller) HandSetup.CONTROLLER_MODE else HandSetup.POKE_MODE
        uiPreferences.edit().putString(HAND_MODE, saved).apply()
    }

    /** Only a live game's menus can be dismissed by motion. Never skip setup, the film or a lesson. */
    private fun playingMenuOpen(): Boolean =
        room.ready && !welcomeVisible && areaPage == null && !handGuideVisible && lesson == null &&
            (settings.visible || levelListVisible || panelPose != null || debugVisible)

    private fun dismissForMotion(fromHand: Boolean) {
        settings.close()
        settingsDock = null
        resetFailed = false
        debugVisible = false
        panelControlFocused = false
        selectedControl = 0
        motionNotice = if (fromHand) 1.7 else 0.0
        if (levelListVisible) backFromList() else resetNavigationPage()
        // Preserve the hand release latch on gesture dismissal. A stick must also unpin the palm.
        if (fromHand) clearHandFrame() else resetHands()
        Log.i(TAG, "menu-dismissed-by-motion hand=$fromHand")
    }

    private fun confirmDrawnArea() {
        // Cancel returns to Settings. Accepting the contour must leave its modal input gate.
        settings.close()
        playArea.resetPulse()
        showAreaPage(null)
        if (welcomeVisible) selectedControl = mapWindow.layout.buttons.indexOfFirst { it.action == PalmAction.CONTEXT }
        Log.i(TAG, "play-area-confirmed=drawn")
    }

    /** Leave the current view, not the attempt. Recreate the exhibition in front of the player. */
    private fun returnHome() {
        if (!canReturnHome) return
        val celebrate = !welcomeVisible && home.returnFromLevel(game.levelIndex, game.completed)
        closeSettings()
        narration.setActive(false)
        if (game.completed) {
            narration.stop()
            puzzleRecapClip = null
            activeCue = null
        }
        tutorialSandbox = null
        lookDownHud.reset()
        tutorialButtonInput.resetInput()
        lessonAnchor = null
        completionRemainingSeconds = null
        completionMapDock = null
        mapPage = MapPage.WELCOME
        mapWindow = levelGraph.windowForLevel(home.index, PalmAction.CONTEXT)
        selectedControl = mapWindow.layout.buttons.indexOfFirst { it.action == PalmAction.CONTEXT }
        debugVisible = false
        panelControlFocused = inputHints.controllerMode
        motionNotice = 0.0
        blockedFeedback = 0.0
        welcomeDock = null
        welcomeModel = null
        resetHands(forgetPlacement = true)
        resetNavigationPage()
        panelPose = activeDock(lastHead)?.pose
        worldDirty = true
        if (celebrate) opening.celebrate()
        logState("home")
    }

    private fun startFromHome() {
        when {
            !room.ready -> showAreaPage(AreaPage.SETUP)
            home.pausedAttempt -> resumeFromHome()
            progress.isCompleted(home.index) -> chooseLevel(home.index)
            else -> enterLevel(showLesson = resume.showLesson)
        }
    }

    private fun resumeFromHome() {
        mapPage = MapPage.HIDDEN
        welcomeDock = null
        welcomeModel = null
        // Walking around the exhibition is never movement within the paused level.
        gameplaySpace = gameplaySpace?.reanchored(lastHead.position, game.trackedHead)
        selectedControl = if (lesson != null) 2 else 0
        panelControlFocused = false
        resetHands(forgetPlacement = true)
        resetNavigationPage()
        worldDirty = true
        narration.setActive(focused && (lesson != null || activeCue != null || puzzleActive))
        logState("resume-from-home")
    }

    private fun showLevelList(visible: Boolean) {
        if (welcomeVisible || levelListVisible == visible) return
        mapPage = if (visible) MapPage.IN_GAME else MapPage.HIDDEN
        completionRemainingSeconds = null
        if (!visible) completionMapDock = null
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
        selectedControl = mapWindow.focusAfterScroll(direction, levelGraph.maxFirstRow)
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
        if (!levelListVisible || setupLabel != null) return
        when (game.chooseRouteCard(index, welcomeVisible && !home.pausedAttempt)) {
            RouteChoice.RETURN -> {
                if (welcomeVisible) return resumeFromHome()
                debugVisible = false
                panelControlFocused = false
                backFromList()
                resetHands()
            }
            RouteChoice.LOCKED -> {
                // Keep locked entries inspectable without entering them.
                selectedControl = mapWindow.nodes.indexOfFirst { it.index == index }.coerceAtLeast(0)
                panelControlFocused = true
                Log.i(TAG, "level-selection-denied=${index + 1}")
            }
            RouteChoice.ENTER -> {
                enterLevel()
                logState("level-selected")
            }
        }
    }

    private fun selectControl() {
        panelControlFocused = true
        if (!settings.visible && !handGuideVisible && areaPage == null && lesson == null &&
            !levelListVisible && !debugVisible && panelPose == null) {
            debugVisible = true
            resetHands()
        }
        selectedControl = activePanelLayout().nextFocus(selectedControl, disabledPanelActions())
    }

    private fun command(command: InputCommand, aimed: PalmAction?) {
        if (home.victoryPending && game.completed && canReturnHome) return returnHome()
        // Controller focus and ray/touch clicks share the same validation on the current page.
        when (command) {
            InputCommand.SELECT_NEXT_CONTROL -> { selectControl(); return }
            InputCommand.ACTIVATE_CONTROL -> {
                if (handGuideVisible || areaPage != null || settings.visible || levelListVisible ||
                    debugVisible || panelPose != null) {
                    val action = activePanelLayout().buttons.getOrNull(selectedControl)?.action ?: return
                    if (!canActivateFocus(action, hoveredAction, aimed)) return
                    panelControlFocused = true
                    clickFeedback = .18
                    execute(action)
                } else if (foldActive) flipCircuit()
                return
            }
            InputCommand.TOGGLE_DEBUG_PANEL -> {
                when {
                    handGuideVisible -> return
                    areaPage != null || settings.visible -> execute(PalmAction.BACK)
                    welcomeVisible -> return
                    else -> {
                        val openingPanel = !levelListVisible && !debugVisible && panelPose == null
                        if (levelListVisible) showLevelList(false) else resetNavigationPage()
                        debugVisible = openingPanel
                        panelControlFocused = openingPanel
                        selectedControl = if (lesson != null) 2 else 0
                        resetHands()
                    }
                }
                return
            }
            else -> Unit
        }
        if (levelListVisible || handGuideVisible || areaPage != null || settings.visible) return
        val activeLesson = lesson
        if (activeLesson != null) {
            when (command) {
                InputCommand.NEXT_LEVEL -> lessonAction(PalmAction.CONTEXT)
                InputCommand.RESET_ANGLE, InputCommand.TOGGLE_REFERENCE -> lessonAction(PalmAction.TOGGLE_REFERENCE)
                InputCommand.RESTART_LEVEL -> {
                    activeLesson.restart()
                    worldDirty = true
                    resetHands()
                    selectedControl = 2
                }
                else -> Unit
            }
            return
        }
        if (panelPose != null || debugVisible) return
        when (command) {
            InputCommand.RESET_ANGLE -> execute(PalmAction.RESET_ANGLE)
            InputCommand.TOGGLE_REFERENCE -> if (game.level.hasMap) toggleLevelMap() else execute(PalmAction.TOGGLE_REFERENCE)
            InputCommand.RESTART_LEVEL -> retryLevel()
            InputCommand.NEXT_LEVEL -> advanceAfterCompletion()
            else -> Unit
        }
    }

    private fun execute(action: PalmAction) {
        if (action in disabledPanelActions()) return
        if (action == PalmAction.HOME) {
            if (focused && !wasOutside && activePanelLayout().buttons.any { it.action == action }) returnHome()
            return
        }
        if (home.victoryPending && game.completed && canReturnHome) return returnHome()
        if (handGuideVisible) {
            val setup = handSetup
            when {
                action == PalmAction.BACK -> finishHandSetup()
                action == PalmAction.SELECT_CONTROLLER && setup != null && !setup.step.controllerPractice -> {
                    setup.begin(controller = true)
                    resetHandSetupPage()
                }
                action == PalmAction.CONTEXT && setup?.step?.controllerPractice == true -> {
                    setup.begin(controller = false)
                    resetHandSetupPage()
                }
            }
            return
        }
        if (areaPage == null && (settings.visible || action == PalmAction.SETTINGS)) {
            handleSettings(action)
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
        if (action == PalmAction.LEVEL_LIST) { showLevelList(true); return }
        if (levelListVisible) {
            when (action) {
                PalmAction.CONTEXT -> if (welcomeVisible) {
                    startFromHome()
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
            PalmAction.TOGGLE_REFERENCE -> if (game.level.expedition != null || game.stoneRun != null || foldActive) requestHint() else referenceVisible = !referenceVisible
            PalmAction.CONTEXT -> if (game.completed && !progress.allCompleted) advanceAfterCompletion() else retryLevel()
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
            settings.visible -> currentSettingsDock(head)
            else -> debugDock ?: activeDock(head)
        }
        val layout = activePanelLayout()
        val disabled = disabledPanelActions()
        val interactionReady = ui.interactionReady(navigationRevision)
        val detectMenuMotion = playingMenuOpen() && !game.completed
        val handFrame = handControls.update(dt, head, left, right, dock, layout, disabled,
            interactionReady = interactionReady,
            allowMotion = trainingMotion || !settings.visible && !handGuideVisible && areaPage == null && lesson == null && !levelListVisible,
            allowPull = detectMenuMotion || step == HandSetup.Step.PULL ||
                !handGuideVisible && !game.locomotionLocked && !game.completed,
            fixedDock = areaPage != null || settings.visible || guideDock != null && step != HandSetup.Step.SUMMON,
            allowPanelDismiss = step == HandSetup.Step.CLOSE || !handGuideVisible && !welcomeVisible && areaPage == null,
            allowPanelRecall = step == HandSetup.Step.SUMMON || !handGuideVisible,
            allowMapDrag = levelListVisible && areaPage == null && !handGuideVisible && !settings.visible,
            detectMenuMotion = detectMenuMotion,
            panelHoldDeltaSeconds = elapsedSeconds)
        // Switching devices must work even when the current exercise gesture cannot be performed.
        // Motion exercises keep their sensor undocked while these actions use the guide panel.
        val frame = if (trainingMotion) {
            val skip = guideSkipInput.update(dt, head, left, right, guideDock, layout, disabled,
                interactionReady = interactionReady, allowMotion = false,
                panelHoldDeltaSeconds = elapsedSeconds, allowPanelDismiss = false,
                fixedDock = true, allowPanelRecall = false)
            skip.copy(rotation = handFrame.rotation, pullPhase = handFrame.pullPhase, pullMovement = handFrame.pullMovement)
        } else handFrame
        // Merely tracking a resting hand must never steal controller focus.
        if (frame.pressed != null || frame.action != null || frame.opened || frame.closed || frame.mapDragRows != 0 ||
            frame.pulling || frame.rotation.active) {
            inputHints.hand()
            panelControlFocused = false
        }
        if (rotationActive != frame.rotation.active) Log.i(TAG, "right-hand-swipe=${frame.rotation.active}")
        if (lastPullPhase != frame.pullPhase) Log.i(TAG, "hand-pull=${frame.pullPhase}")
        rotationActive = frame.rotation.active
        lastPullPhase = frame.pullPhase
        panelPose = guideDock?.pose ?: frame.panel?.pose
        lessonPanelScale = frame.panel?.scale ?: 1.0
        pointer = frame.pointer
        hoveredAction = frame.hovered
        pressedAction = frame.pressed
        if (frame.opened) Log.i(TAG, "hand-panel=opened at=${panelPose?.position}")
        if (frame.action != PalmAction.BACK && frame.action != PalmAction.SELECT_CONTROLLER && setup?.apply(frame) == true) {
            if (setup.complete) {
                saveHandMode(controller = false)
                finishHandSetup()
            } else resetHandSetupPage()
            return frame
        }
        if (frame.motionDismissed) {
            dismissForMotion(fromHand = true)
            return frame
        }
        if (frame.closed && !handGuideVisible) {
            debugVisible = false
            lessonDockDismissed = lesson != null
            if (settings.visible) closeSettings() else if (levelListVisible) backFromList()
            Log.i(TAG, "hand-panel=closed")
        }
        if (frame.mapDragRows != 0) changeGroup(frame.mapDragRows, dragging = true)
        frame.action?.let { action ->
            execute(action)
            Log.i(TAG, "hand-index-poke=$action")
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
            Log.i(TAG, "start-map anchor=${pose.position} level=${catalog.levelCode(home.index)} paused=${home.pausedAttempt} firstRow=$mapFirstRow theme=$theme")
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
        val geometryLesson = definition.geometryTopic != null
        val x = if (geometryLesson) 0.0 else .35
        val y = if (geometryLesson) GeometryLessonLayout.CONTROL_HEIGHT else -.23
        return VrHandControls.Panel(VrTrackingMath.Pose(anchor.position + anchor.right * x + anchor.normal * .60 +
            anchor.up * y, anchor.right, anchor.up, anchor.normal), scale = 1.6)
    }

    private fun clearPanelFeedback() {
        pointer = null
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

    private fun resetHands(forgetPlacement: Boolean = false) {
        stoneSwipe.reset()
        handControls.resetForScene(forgetPlacement)
        guideSkipInput.resetForScene()
        clearHandFrame()
        lessonDockDismissed = false
    }

    private fun enterLevel(showLesson: Boolean = true) {
        closeSettings()
        mapExpanded = game.level.hasMap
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
        motionNotice = 0.0
        gameplaySpace = null
        resetHands()
        worldDirty = true
        input.clearForPageChange()
        foldSpeech.leaveLevel()
        stoneSpeech.reset()
        puzzleRecapClip = null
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

    private fun flipCircuit() {
        if (!foldActive || flippedThisFrame || !inLevelHudAvailable() || !focused || wasOutside) return
        if (game.flipFold()) {
            flippedThisFrame = true
            if (foldSpeech.cancelPendingSwitch()) narration.stop()
            feedbackRevision++
            val run = checkNotNull(game.foldRun)
            logState("flip=${run.at} lamps=${run.bits} changes=${run.flips}")
        }
    }

    private fun activateHudButton(action: PalmAction) {
        if (!tutorialButtonAvailable()) return
        when (action) {
            PalmAction.TOGGLE_REFERENCE -> if (game.level.hasMap) toggleLevelMap()
            PalmAction.SHOW_TUTORIAL -> when {
                foldActive -> flipCircuit()
                game.stoneRun != null -> requestHint()
                else -> toggleTutorialSandbox()
            }
            else -> Unit
        }
    }

    private fun inLevelHudAvailable(): Boolean = !settings.visible && room.ready && areaPage == null && !handGuideVisible &&
        !levelListVisible && lesson == null && panelPose == null && !debugVisible

    private fun tutorialButtonAvailable(): Boolean = inLevelHudAvailable() && !game.completed &&
        (contextualTutorial != null || puzzleActive)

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

    private fun finishedClip(): String? = when (narration.status) {
        LessonNarration.Status.COMPLETED, LessonNarration.Status.UNAVAILABLE -> narration.currentStepId
        else -> null
    }

    private fun playCue(cue: TutorialCue) {
        activeCue = cue
        cueAge = 0.0
        narration.setActive(true)
        narration.play(cue.clip, LessonNarration.Track.GUIDE)
        Log.i(TAG, "tutorial-cue=${cue.clip}")
    }

    private fun stopCue() {
        if (activeCue == null) return
        activeCue = null
        narration.stop()
    }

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
        if (!game.completed) {
            val hands = !inputHints.controllerMode
            val cue = tutorial.update(dt, forward, tracked, right, rotated, activeCue == null, hands)
            if (activeCue?.let { tutorial.obsolete(it, hands) } == true) stopCue()
            cue?.let(::playCue)
        } else if (activeCue != TutorialCue.THROUGH) {
            stopCue()
            if (tutorial.finish()) playCue(TutorialCue.THROUGH)
        }
    }

    private fun contextLabel(): String = when {
        game.completed && progress.allCompleted -> "重玩本关"
        game.completed && nextCompletionLevel() != null -> "下一课"
        game.completed -> "关卡路线"
        game.hasCheckpoint && !game.completed -> "返回路标"
        else -> "重试"
    }

    private fun nextCompletionLevel(): Int? = levelGraph.singleUnlockedSuccessor(game.levelIndex, game.progress)

    private fun advanceAfterCompletion(head: VrTrackingMath.Pose = lastHead) {
        completionRemainingSeconds = null
        if (!game.completed) return
        if (progress.allCompleted) return returnHome()
        val next = nextCompletionLevel()
        if (next != null && game.selectLevel(next)) {
            enterLevel()
            logState("next")
        } else {
            resetHands()
            completionMapDock = frontDock(head)
            showLevelList(true)
        }
    }

    private fun retryLevel() {
        completionRemainingSeconds = null
        mapExpanded = game.level.hasMap
        val restored = game.retryAtCheckpoint(gameplaySpace?.localPosition(lastHead.position))
        if (!restored) gameplaySpace = VrTrackingMath.levelSpace(lastHead, game.trackedHead)
        navigationRevision++
        effectsSceneRevision++
        input.clearForPageChange()
        resetHands()
        worldDirty = true
        blockedFeedback = 0.0
        resetContextualTutorial()
        logState(if (restored) "checkpoint-retry" else "restart")
    }

    private fun resetContextualTutorial() {
        if (game.foldRun != null || game.stoneRun != null) {
            foldSpeech.leaveLevel()
            stoneSpeech.reset()
            puzzleRecapClip = null
            narration.stop()
        }
        if (contextualTutorial != null) contextualTutorial = InLevelTutorial(game)
        tutorialSandbox = null
        stopCue()
    }

    private fun requestHint() {
        if (foldActive) {
            toggleLevelMap()
        } else if (game.requestHint()) {
            if (game.stoneRun != null) dismissPuzzleMenu()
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
    fun close() {
        opening.saveOnPause()
        narration.close()
        soundtrack.close()
        opening.close()
        ui.close()
        worldEffects.reset()
        resetHands()
        input.setEnabled(false)
    }

    private fun tutorialStatus(caption: String?): VrTutorialStatus {
        val nextObservation = game.level.geometryTopic?.let { topic ->
            GeometryExhibits.observations(topic).getOrNull(game.observationStep)?.angleDegrees?.toInt()
        }
        return VrTutorialStatus(game.level.title, catalog.levelCode(game.levelIndex), game.completed,
            objectives = if (contextualTutorial == null) ObjectiveFlow.forGame(game) else emptyList(),
            // Keep the card and voice in the same reference frame when the player turns their head.
            manualHint = if (game.stoneRun == null) game.missionHint else caption ?: stoneCaption.requestedHint(game),
            observationAngle = nextObservation,
            fold = if (foldActive) FoldHud.from(game) else null, stone = game.stoneRun != null)
    }

    private fun VrTrackingMath.Pose.renderPose() = VrPose(position, right, up, normal)
    private fun logState(reason: String) {
        val forward = lastHead.normal * -1.0
        Log.i(TAG, "$reason rawHead=${lastHead.position} viewForward=$forward levelForward=${gameplaySpace?.localVector(forward)} " +
            "playerHead4=${game.playerWorld()} playerFeet4=${game.playerFootWorld()} theta=${game.rotationDegrees} " +
            "level=${game.levelIndex + 1} completed=${game.completed} origin=${game.frame.origin} " +
            "checkpoints=${game.completedCheckpointIds} hint=${game.hintTier} chapter=${catalog.levelCode(game.levelIndex)} " +
            "observation=${game.observationStep}/${game.observationCount} pushes=${game.stoneRun?.pushes ?: 0}")
    }
    private companion object {
        const val TAG = "FourthwardXR/Game"
        const val DARK_MODE = "dark_mode"
        const val HAND_MODE = "hand_mode"
        const val HAS_LAUNCHED = "has_launched_vr"
        const val PV_WATCHED = "opening_pv_watched"
        const val PV_POSITION = "opening_pv_position_ms"
        const val FOLD_RECAP_SECONDS = 3.6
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
