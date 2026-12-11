package com.fourthward.game.vr

import com.fourthward.game.core.HandContact
import com.fourthward.game.core.HandContactGesture
import com.fourthward.game.core.HandLandmarks
import com.fourthward.game.core.NormalizedButtonRect
import com.fourthward.game.core.LevelMapWindow
import com.fourthward.game.core.HandPanelGesture
import com.fourthward.game.core.HandPanelGestureConfig
import com.fourthward.game.core.HandSurface
import com.fourthward.game.core.HandSwipeRotation
import com.fourthward.game.core.HandSwipeRotationState
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.PalmPanelSpec
import com.fourthward.game.core.PalmPointerPosition
import com.fourthward.game.core.PalmPoke
import com.fourthward.game.core.Vec3
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

internal enum class HandInteractionMode { PINCH, POKE, DWELL }

data class VrPinchGuide(val origin: Vec3, val end: Vec3, val target: PalmAction? = null)

data class VrPanelHold(val pose: VrPose, val progress: Double)

internal const val PANEL_SUMMON_SECONDS = 1.5

private const val RAY_REACH_METERS = 1.5

/** Arbitrates tracked hands in stage space. The game applies the returned motion and UI actions. */
internal class VrHandControls {
    data class Panel(val pose: VrTrackingMath.Pose, val scale: Double = 1.0)

    enum class PullPhase { IDLE, READY, PULLING }

    data class Frame(
        val panel: Panel? = null,
        val opened: Boolean = false,
        val closed: Boolean = false,
        val pointer: PalmPointerPosition? = null,
        val hovered: PalmAction? = null,
        val pressed: PalmAction? = null,
        val action: PalmAction? = null,
        val clickedByPinch: Boolean = false,
        val clickedByDwell: Boolean = false,
        val dwellProgress: Double = 0.0,
        val mapDragRows: Int = 0,
        val rotation: HandSwipeRotationState = HandSwipeRotationState(),
        val forwardMeters: Double = 0.0,
        val pullPhase: PullPhase = PullPhase.IDLE,
        val aimOrigin: Vec3? = null,
        val pinchGuide: VrPinchGuide? = null,
        val leftPanelHold: VrPanelHold? = null,
        val rightPanelHold: VrPanelHold? = null,
    ) {
        val pulling get() = pullPhase == PullPhase.PULLING
        val clickedByPoke get() = action != null && !clickedByPinch && !clickedByDwell
    }

    private enum class Side { LEFT, RIGHT }

    private val leftGesture = HandContactGesture()
    private val rightGesture = HandContactGesture()
    private val leftOpener = PanelOpener()
    private val rightOpener = PanelOpener()
    private val leftPointer = PanelPointer()
    private val rightPointer = PanelPointer()
    private val swipe = HandSwipeRotation()
    private val pull = GrabPull()
    private var lastPlacement: Panel? = null
    private var handPanelVisible = false
    private val pinnedPanel get() = lastPlacement.takeIf { handPanelVisible }
    private var pointerOwner: Side? = null
    private var pointerMode: HandInteractionMode? = null
    private var pointerUsesMixedRay = false
    private var swiping = false
    private var pullingHand: Side? = null

    fun lessonPanel(defaultDock: Panel): Panel = lastPlacement ?: defaultDock

    fun resetPanelInput() {
        leftPointer.interruptPage()
        rightPointer.interruptPage()
        pointerOwner = null
    }

    fun resetMotion() {
        swipe.reset()
        swiping = false
        pull.reset()
        pullingHand = null
    }

    fun resetInput() {
        leftGesture.reset()
        rightGesture.reset()
        leftOpener.reset()
        rightOpener.reset()
        leftPointer.reset()
        rightPointer.reset()
        pointerOwner = null
        resetMotion()
    }

    fun resetForPage() {
        leftOpener.cancelPendingHold()
        rightOpener.cancelPendingHold()
        resetPanelInput()
    }

    fun resetForScene() {
        resetForPage()
        leftGesture.reset()
        rightGesture.reset()
        resetMotion()
        handPanelVisible = false
    }

    fun update(
        dt: Double,
        head: VrTrackingMath.Pose,
        left: HandLandmarks?,
        right: HandLandmarks?,
        lessonPanel: Panel?,
        layout: PalmPanelSpec,
        disabled: Set<PalmAction>,
        interactionReady: Boolean,
        allowMotion: Boolean,
        panelHoldDeltaSeconds: Double,
        allowMapDrag: Boolean = false,
        allowPanelDismiss: Boolean = true,
        allowPull: Boolean = true,
        fixedDock: Boolean = false,
        interactionMode: HandInteractionMode? = null,
        allowPanelRecall: Boolean = true,
        mixedRayPinch: Boolean = false,
    ): Frame {
        if (pointerMode != interactionMode || pointerUsesMixedRay != mixedRayPinch) {
            resetPanelInput()
            pointerMode = interactionMode
            pointerUsesMixedRay = mixedRayPinch
        }
        val allowPartial = interactionMode != null || mixedRayPinch
        val leftContact = leftGesture.update(left, dt, allowPartial)
        val rightContact = rightGesture.update(right, dt, allowPartial)
        val showPinchGuide = interactionMode == HandInteractionMode.PINCH || mixedRayPinch
        fun freeGuide() = if (showPinchGuide) freePinchGuide(rightContact) ?: freePinchGuide(leftContact) else null
        val existingPanel = if (fixedDock) lessonPanel else pinnedPanel ?: lessonPanel
        if (allowPanelDismiss && existingPanel != null) {
            val leftCloses = gripsPanel(leftContact, existingPanel, layout)
            val rightCloses = gripsPanel(rightContact, existingPanel, layout)
            if (leftCloses || rightCloses) {
                handPanelVisible = false
                leftOpener.suppressHeldPose(leftContact?.hand, head)
                rightOpener.suppressHeldPose(rightContact?.hand, head)
                resetMotion()
                resetPanelInput()
                return Frame(closed = true)
            }
        }

        val recallEnabled = allowPanelRecall && !fixedDock
        if (!recallEnabled) {
            leftOpener.cancelPendingHold()
            rightOpener.cancelPendingHold()
        }
        val leftPlacement = if (recallEnabled) leftOpener.update(leftContact?.hand, head, panelHoldDeltaSeconds) else null
        val rightPlacement = if (recallEnabled) rightOpener.update(rightContact?.hand, head, panelHoldDeltaSeconds) else null
        val leftHold = leftOpener.panelHold
        val rightHold = rightOpener.panelHold
        val placement = rightPlacement ?: leftPlacement
        if (placement != null) {
            lastPlacement = placement
            handPanelVisible = true
        }
        val panel = if (fixedDock) lessonPanel else pinnedPanel ?: lessonPanel
        if (panel != null) {
            resetMotion()
            // A newly revealed map row can have more cards. Its entrance gate applies to new presses.
            val continuingDrag = allowMapDrag && (leftPointer.dragging || rightPointer.dragging)
            if (placement != null || (!interactionReady && !continuingDrag)) {
                resetPanelInput()
                return Frame(panel = panel, opened = placement != null, pinchGuide = freeGuide(),
                    leftPanelHold = leftHold, rightPanelHold = rightHold)
            }
            // A captured pinch owns its release, even if the other hand pokes a button meanwhile.
            val wasLeft = leftPointer.captured
            val wasRight = rightPointer.captured
            val leftInput = if (wasRight) Frame(panel = panel)
                else leftPointer.update(leftContact, panel, layout, disabled, dt, allowMapDrag, interactionMode, mixedRayPinch)
            val rightInput = if (wasLeft) Frame(panel = panel)
                else rightPointer.update(rightContact, panel, layout, disabled, dt, allowMapDrag, interactionMode, mixedRayPinch)
            val useRight = when {
                wasLeft || wasRight -> wasRight
                leftPointer.captured != rightPointer.captured -> rightPointer.captured
                rightInput.priority() != leftInput.priority() -> rightInput.priority() > leftInput.priority()
                leftPointer.canDwell != rightPointer.canDwell -> rightPointer.canDwell
                else -> pointerOwner == Side.RIGHT
            }
            val owner = if (useRight) rightPointer else leftPointer
            val other = if (useRight) leftPointer else rightPointer
            pointerOwner = if (useRight) Side.RIGHT else Side.LEFT
            val chosen = if (useRight) rightInput else leftInput
            val input = when (interactionMode) {
                null -> owner.finishDwell(chosen, panelHoldDeltaSeconds, if (mixedRayPinch) 1.0 else 2.0)
                HandInteractionMode.DWELL -> owner.finishDwell(chosen, panelHoldDeltaSeconds, 1.0)
                HandInteractionMode.PINCH -> chosen.copy(
                    aimOrigin = if (chosen.pointer == null) null else (if (useRight) rightContact else leftContact)?.hand?.index?.tip,
                )
                HandInteractionMode.POKE -> chosen
            }
            val result = if (leftHold == null && rightHold == null) input
                else input.copy(leftPanelHold = leftHold, rightPanelHold = rightHold)
            if (owner.captured || result.action != null) other.interruptPage() else other.cancelDwell()
            if (!showPinchGuide) return result
            val primaryHand = if (useRight) rightContact else leftContact
            val alternateHand = if (useRight) leftContact else rightContact
            val pincher = primaryHand?.takeIf { it.pinching } ?: alternateHand?.takeIf { it.pinching } ?: return result
            val width = layout.widthMeters * panel.scale
            val height = layout.heightMeters * panel.scale
            val captured = pincher === primaryHand && owner.captured
            val point = if (captured) result.pointer else if (pincher.indexExtended) {
                VrTrackingMath.pointAtPanel(pincher.hand.index, panel.pose, width, height, RAY_REACH_METERS)
            } else null
            val guide = if (point != null && PalmPanelLayout.inPanel(point.x, point.y)) {
                val target = if (captured) result.pressed else layout.hitTest(point.x, point.y)?.takeUnless { it in disabled }
                val pose = panel.pose
                val end = pose.position + pose.right * ((point.x - .5) * width) +
                    pose.up * ((.5 - point.y) * height) + pose.normal * (.006 * panel.scale)
                VrPinchGuide(pincher.hand.index.tip, end, target)
            } else freePinchGuide(pincher)
            return result.copy(pinchGuide = guide)
        }

        resetPanelInput()
        val rightward = VrTrackingMath.horizontalRight(head)
        if (!allowMotion || rightward == null) {
            resetMotion()
            return Frame(pinchGuide = freeGuide(), leftPanelHold = leftHold, rightPanelHold = rightHold)
        }
        val forward = Vec3(rightward.z, 0.0, -rightward.x)
        fun reached(contact: HandContact) = (contact.hand.palm - head.position).dot(forward) >= FORWARD_REACH_METERS
        fun selectedHand() = when (pullingHand) {
            Side.LEFT -> leftContact
            Side.RIGHT -> rightContact
            null -> null
        }
        if (!allowPull || selectedHand()?.gripping != true) {
            pull.reset()
            pullingHand = when {
                !allowPull || swiping -> null
                rightContact?.gripStarted == true && reached(rightContact) -> Side.RIGHT
                leftContact?.gripStarted == true && reached(leftContact) -> Side.LEFT
                else -> null
            }
        }
        val grip = selectedHand()
        val distance = grip?.let { pull.update(it.hand.palm, head.position, forward, dt) } ?: 0.0
        // A completed stroke needs a new grip before it can move the player again.
        if (pull.phase == PullPhase.IDLE) pullingHand = null

        val hand = rightContact?.takeIf { pullingHand == null && (swiping || reached(it)) }?.hand
        val rotation = swipe.update(hand, head.position, rightward, dt)
        swiping = rotation.active
        return Frame(rotation = rotation, pullPhase = pull.phase, forwardMeters = distance, pinchGuide = freeGuide(),
            leftPanelHold = leftHold, rightPanelHold = rightHold)
    }

    private fun freePinchGuide(contact: HandContact?): VrPinchGuide? {
        if (contact?.pinching != true) return null
        val index = contact.hand.index
        val direction = VrTrackingMath.indexRayDirection(index) ?: return null
        return VrPinchGuide(index.tip, index.tip + direction * RAY_REACH_METERS)
    }

    private fun gripsPanel(contact: HandContact?, panel: Panel, layout: PalmPanelSpec): Boolean {
        if (contact?.gripStarted != true) return false
        val hand = contact.hand
        val center = (hand.palm + hand.middle.tip) * .5
        val width = layout.widthMeters * panel.scale
        val height = layout.heightMeters * panel.scale
        val hit = VrTrackingMath.pointer(center, panel.pose, width, height)
        val edge = .02
        return hit.x in (-edge / width)..(1 + edge / width) && hit.y in (-edge / height)..(1 + edge / height) &&
            abs(hit.depthMeters) <= .10
    }

    private fun Frame.priority(): Int = when {
        action != null && clickedByPinch -> 5
        action != null -> 4
        pressed != null -> 3
        hovered != null -> 2
        pointer != null -> 1
        else -> 0
    }

    private companion object {
        const val FORWARD_REACH_METERS = .24
    }
}

private class PanelOpener {
    private val gesture = HandPanelGesture(HandPanelGestureConfig(
        showSeconds = PANEL_SUMMON_SECONDS, facingSurface = HandSurface.PALM, allowFacingUp = true,
    ))
    private enum class Hold { IDLE, TIMING, PLACED }
    private var hold = Hold.IDLE
    var panelHold: VrPanelHold? = null
        private set

    fun reset() {
        gesture.reset()
        hold = Hold.IDLE
        panelHold = null
    }

    fun cancelPendingHold() {
        if (hold == Hold.TIMING) reset()
    }

    fun suppressHeldPose(hand: HandLandmarks?, head: VrTrackingMath.Pose) {
        reset()
        // A second hand already open when the first closes the panel must release before recalling it.
        if (gesture.update(hand, head.position, 0.0).isPanelPose) hold = Hold.PLACED
    }

    fun update(hand: HandLandmarks?, head: VrTrackingMath.Pose, elapsedSeconds: Double): VrHandControls.Panel? {
        val open = gesture.update(hand, head.position, if (hold == Hold.IDLE) 0.0 else elapsedSeconds)
        val normal = open.palmNormal
        if (!open.isPanelPose || hand == null || normal == null) {
            reset()
            return null
        }
        if (hold == Hold.PLACED) return null
        hold = Hold.TIMING
        val pose = if (open.visible) VrTrackingMath.panelPose(hand.palm + normal * .04, head) else null
        if (pose == null) {
            panelHold = VrTrackingMath.palmProgressPose(hand, normal)?.let {
                VrPanelHold(it, gesture.showProgress)
            }
            return null
        }
        hold = Hold.PLACED
        panelHold = null
        return VrHandControls.Panel(pose)
    }
}

private class PanelPointer {
    private data class Aim(val point: PalmPointerPosition, val palm: Vec3, val fingerGap: Double)
    private data class Surface(val panel: VrHandControls.Panel, val layout: PalmPanelSpec) {
        val width = layout.widthMeters * panel.scale
        val height = layout.heightMeters * panel.scale
        fun aim(hand: HandContact, contact: PalmPointerPosition): PalmPointerPosition? {
            val projected = contact.takeIf { PalmPanelLayout.inPanel(it.x, it.y) && it.depthMeters in -.02.. .35 }
            if (projected != null && projected.depthMeters <= .12) return projected
            val ray = if (hand.indexExtended) VrTrackingMath.pointAtPanel(hand.hand.index, panel.pose, width, height) else null
            if (ray == null || projected == null) return ray ?: projected
            // Ease from perpendicular near touch to the pointing ray instead of jumping at a fixed depth.
            val mix = ((projected.depthMeters - .12) / .07).coerceIn(0.0, 1.0)
            return ray.copy(x = projected.x + (ray.x - projected.x) * mix, y = projected.y + (ray.y - projected.y) * mix)
        }
    }
    private data class DwellTarget(val surface: Surface, val button: NormalizedButtonRect) {
        fun near(point: PalmPointerPosition?): Boolean = point != null &&
            point.x in (button.left - .003 / surface.width)..(button.right + .003 / surface.width) &&
            point.y in (button.top - .003 / surface.height)..(button.bottom + .003 / surface.height)
    }
    private data class Pinch(
        val start: PalmPointerPosition,
        var anchor: Vec3,
        val action: PalmAction?,
        var lastPinchOffset: Vec3,
        var lastAnchor: Vec3 = anchor,
        var fingerTravel: Vec3 = Vec3.ZERO,
        var dragged: Boolean = false,
        var rows: Int = 0,
    )

    private val poke = PalmPoke()
    private var pinch: Pinch? = null
    val captured get() = pinch != null
    val dragging get() = pinch?.dragged == true
    private var lastAim: Aim? = null
    private var previousFingerGap = Double.NaN
    private var aimAge = 0.0
    private var closingGap = Double.NaN
    private var openGap = 0.0
    private var candidate: DwellTarget? = null
    private var dwelling: DwellTarget? = null
    private var dwellTime = 0.0
    private var blocked: DwellTarget? = null
    private var blockedByDwell = false
    private var readyForPinch = false
    private var pokeConsumed = false
    private var missingPinchSeconds = 0.0

    val canDwell get() = candidate != null && blocked == null

    fun cancelDwell() {
        dwelling = null
        dwellTime = 0.0
    }

    fun interruptPage() {
        // Remember the old button in physical space, even if the next page has a different layout.
        if (blocked == null) blocked = dwelling ?: candidate
        reset()
    }

    fun finishDwell(frame: VrHandControls.Frame, elapsed: Double, requiredSeconds: Double): VrHandControls.Frame {
        val current = candidate
        if (frame.action != null) {
            cancelDwell()
            if (blocked != null && blockedByDwell) return frame.copy(action = null, clickedByPinch = false)
            blocked = current ?: blocked
            return frame
        }
        if (current == null || blocked != null || !elapsed.isFinite() || elapsed !in 0.0..PalmPoke.MAX_SAMPLE_GAP_SECONDS) {
            cancelDwell()
            return frame
        }
        if (dwelling?.button != current.button) dwellTime = 0.0 else dwellTime += elapsed
        dwelling = current
        if (dwellTime + 1e-9 < requiredSeconds) return frame.copy(dwellProgress = dwellTime / requiredSeconds)
        blocked = current
        blockedByDwell = true
        cancelDwell()
        return frame.copy(pressed = current.button.action, action = current.button.action, clickedByDwell = true, dwellProgress = 1.0)
    }

    fun reset() {
        cancelDwell()
        candidate = null
        poke.reset()
        pinch = null
        lastAim = null
        previousFingerGap = Double.NaN
        aimAge = 0.0
        closingGap = Double.NaN
        openGap = 0.0
        readyForPinch = false
        pokeConsumed = false
        missingPinchSeconds = 0.0
    }

    fun update(hand: HandContact?, panel: VrHandControls.Panel, layout: PalmPanelSpec, disabled: Set<PalmAction>,
               dt: Double, allowMapDrag: Boolean, interactionMode: HandInteractionMode?,
               mixedRayPinch: Boolean): VrHandControls.Frame {
        val pinchOnly = interactionMode == HandInteractionMode.PINCH
        val rayPinch = pinchOnly || mixedRayPinch
        // Poke and dwell still select cards. A pinch in either mode captures only the map drag.
        val scrollOnlyPinch = allowMapDrag &&
            (interactionMode == HandInteractionMode.POKE || interactionMode == HandInteractionMode.DWELL)
        val usesRay = rayPinch || scrollOnlyPinch
        val heldBeforeSample = pinch
        if (hand == null && usesRay && heldBeforeSample != null && dt in 0.0..PalmPoke.MAX_SAMPLE_GAP_SECONDS) {
            missingPinchSeconds += dt
            if (missingPinchSeconds <= PalmPoke.MAX_SAMPLE_GAP_SECONDS) {
                val action = heldBeforeSample.action?.takeUnless { heldBeforeSample.dragged || it in disabled }
                return VrHandControls.Frame(panel = panel, pointer = heldBeforeSample.start, hovered = action, pressed = action)
            }
        }
        if (hand == null || hand.gripping) {
            reset()
            return VrHandControls.Frame(panel = panel)
        }
        val index = hand.hand.index
        // The MCP is present whenever the index can drive a ray, even if other palm joints drop out.
        val anchor = if (usesRay) index.base else hand.hand.palm
        candidate = null
        val surface = Surface(panel, layout)
        val width = surface.width
        val height = surface.height
        val contact = VrTrackingMath.pointer(index.tip, panel.pose, width, height)
        fun target(point: PalmPointerPosition?) = point?.let { layout.hitTest(it.x, it.y) }?.takeUnless { it in disabled }
        fun pokeFrame(): VrHandControls.Frame {
            if (!hand.indexExtended || hand.pinching) {
                poke.reset()
                return VrHandControls.Frame(panel = panel)
            }
            val pointer = contact.takeIf { PalmPanelLayout.inPanel(it.x, it.y) && it.depthMeters in -.02.. .20 }
            val tap = poke.update(contact.x, contact.y, contact.depthMeters, valid = true, dt = dt, layout = layout, disabled = disabled)
            if (scrollOnlyPinch && tap.action != null) pokeConsumed = true
            return VrHandControls.Frame(panel = panel, pointer = pointer, hovered = tap.hoveredAction ?: target(pointer),
                pressed = tap.pressedAction, action = tap.action)
        }
        if (interactionMode == HandInteractionMode.POKE && !scrollOnlyPinch) return pokeFrame()
        val ray = if (usesRay && hand.indexExtended) {
            VrTrackingMath.pointAtPanel(index, panel.pose, width, height, maxDistance = RAY_REACH_METERS)
        } else null
        val aim = when {
            pinchOnly -> ray
            scrollOnlyPinch && interactionMode == HandInteractionMode.DWELL -> surface.aim(hand, contact)
            else -> ray ?: surface.aim(hand, contact)
        }
        val nextAim = if (rayPinch) ray else ray ?: aim
        // Dropping a hand or briefly curling the finger does not count as leaving a fired button.
        val latch = blocked
        if (latch != null && hand.indexExtended && (!hand.pinching || interactionMode == HandInteractionMode.DWELL)) {
            val prior = latch.surface
            val priorAim = if (prior == surface) aim else prior.aim(hand,
                VrTrackingMath.pointer(index.tip, prior.panel.pose, prior.width, prior.height))
            if (!latch.near(priorAim)) {
                blocked = null
                blockedByDwell = false
            }
        }
        fun dwellButton(point: PalmPointerPosition?): NormalizedButtonRect? {
            val directTarget = target(point)
            val priorButton = dwelling?.button?.takeIf { it.action !in disabled && dwelling?.near(point) == true }
            return layout.buttons.firstOrNull { it.action == directTarget } ?: priorButton.takeIf {
                point != null && layout.hitTest(point.x, point.y) == null
            }
        }
        fun dwellFrame(): VrHandControls.Frame {
            val button = if (hand.indexExtended && !hand.pinching) dwellButton(aim) else null
            if (button != null) candidate = DwellTarget(surface, button)
            return VrHandControls.Frame(panel = panel, pointer = aim, hovered = button?.action)
        }
        if (interactionMode == HandInteractionMode.DWELL && !scrollOnlyPinch) return dwellFrame()
        // Use cumulative closing distance. A slow pinch can move less than a millimetre per frame.
        val fingerGap = (hand.hand.thumb.tip - index.tip).length()
        aimAge += dt
        openGap = maxOf(openGap, fingerGap)
        val closing = fingerGap < previousFingerGap - .0003 || (openGap - fingerGap >= .002 &&
            (!closingGap.isFinite() || fingerGap < closingGap + .004))
        if (closing && (!closingGap.isFinite() || fingerGap < closingGap - .0008)) {
            closingGap = fingerGap
            aimAge = 0.0
        }
        val recent = lastAim?.takeIf { aimAge <= .7 && (it.palm - anchor).lengthSquared() <= .055 * .055 }
        val gapChange = abs(fingerGap - previousFingerGap)
        previousFingerGap = fingerGap
        val pinchOffset = (hand.hand.thumb.tip + index.tip) * .5 - anchor

        if (hand.pinching && hand.pinchStarted && readyForPinch && !pokeConsumed) {
            val start = recent?.point ?: nextAim.takeUnless { rayPinch }
            val action = if (scrollOnlyPinch) null else target(start)
            if (start != null && (allowMapDrag || action != null)) pinch = Pinch(start, anchor, action, pinchOffset)
        }
        if (missingPinchSeconds > 0.0) {
            missingPinchSeconds = 0.0
            // Lost tracking cannot generate a click or add artificial drag distance.
            if (hand.pinching && heldBeforeSample != null) {
                heldBeforeSample.anchor += anchor - heldBeforeSample.lastAnchor
                heldBeforeSample.lastPinchOffset = pinchOffset
            } else {
                pinch = null
            }
        }
        val held = pinch
        if (held != null) {
            poke.reset()
            // Wrist rotation moves the pinch around the palm. If the aperture also changes,
            // discount only midpoint motion along the thumb/index axis caused by closing.
            if (hand.pinching) {
                val step = pinchOffset - held.lastPinchOffset
                if (step.lengthSquared() > .08 * .08) {
                    reset()
                    return VrHandControls.Frame(panel = panel)
                }
                val apertureAxis = if (fingerGap > .001) (hand.hand.thumb.tip - index.tip) * (1.0 / fingerGap) else Vec3.ZERO
                val curlMotion = if (gapChange > .003) step.dot(apertureAxis).coerceIn(-gapChange * .5, gapChange * .5) else 0.0
                held.fingerTravel += step - apertureAxis * curlMotion
            }
            held.lastPinchOffset = pinchOffset
            held.lastAnchor = anchor
            val travel = anchor - held.anchor + held.fingerTravel
            val across = travel.dot(panel.pose.right)
            val down = -travel.dot(panel.pose.up)
            val rowHeight = height * LevelMapWindow.ROW_SPACING
            val remainingRows = down / rowHeight - held.rows
            // In ray mode, a map drag must be able to advance a row. Sideways drift and
            // a small upward or downward motion should leave the captured button armed.
            val crossedDragThreshold = if (usesRay) {
                allowMapDrag && abs(remainingRows) >= .65 && abs(down) >= abs(across) * .65
            } else {
                hypot(across, down) >= (if (allowMapDrag) .025 else .045) || abs(travel.dot(panel.pose.normal)) >= .09
            }
            if (crossedDragThreshold) held.dragged = true
            val rows = if (allowMapDrag && held.dragged && abs(remainingRows) >= .65) remainingRows.roundToInt() else 0
            held.rows += rows
            val action = held.action?.takeUnless { held.dragged || it in disabled }
            val pointer = if (held.dragged) held.start.copy(x = held.start.x + across / width, y = held.start.y + down / height)
                else held.start
            val clicked = action.takeUnless { hand.pinching }
            if (!hand.pinching) {
                reset()
                val endedOver = if (held.dragged) target(aim) else action
                val button = layout.buttons.firstOrNull { it.action == endedOver }
                if (button != null) {
                    candidate = DwellTarget(surface, button)
                    if (held.dragged) blocked = candidate
                }
                readyForPinch = true
                lastAim = nextAim?.let { Aim(it, anchor, fingerGap) }
                previousFingerGap = fingerGap
            }
            return VrHandControls.Frame(panel = panel, pointer = pointer, hovered = action,
                pressed = action.takeIf { hand.pinching }, action = clicked, clickedByPinch = clicked != null, mapDragRows = rows)
        }

        if (hand.pinching) {
            poke.reset()
            readyForPinch = false
            pokeConsumed = false
            return VrHandControls.Frame(panel = panel, pointer = aim)
        }
        readyForPinch = true
        val preserveAim = recent != null && (!hand.indexExtended || closing)
        val hover = if (preserveAim) recent?.point else aim
        if (!preserveAim) {
            if (closingGap.isFinite() || recent == null || target(aim) != target(recent.point)) openGap = fingerGap
            closingGap = Double.NaN
            lastAim = nextAim?.let { Aim(it, anchor, fingerGap) }
            aimAge = 0.0
        }
        if (pinchOnly) return VrHandControls.Frame(panel = panel, pointer = hover, hovered = target(hover))
        if (contact.depthMeters > PalmPoke.REARM_DEPTH_METERS) pokeConsumed = false
        if (interactionMode == HandInteractionMode.POKE) return pokeFrame()
        if (interactionMode == HandInteractionMode.DWELL) return dwellFrame()
        if (!hand.indexExtended || (closing && recent != null && recent.fingerGap - fingerGap > .008)) {
            poke.reset()
            return VrHandControls.Frame(panel = panel, pointer = hover, hovered = target(hover))
        }
        val button = dwellButton(hover)
        // Small variations in finger spacing are common while holding a point. A stored
        // pinch aim can never earn dwell time unless this frame also points at the button.
        if (button != null && (!preserveAim || target(aim) == button.action) &&
            (!closing || openGap - fingerGap < .006)) candidate = DwellTarget(surface, button)
        val tap = poke.update(contact.x, contact.y, contact.depthMeters, valid = true, dt = dt, layout = layout, disabled = disabled)
        if (tap.action != null) pokeConsumed = true
        val physicalPress = tap.pressedAction != null || tap.action != null
        val hovered = if (mixedRayPinch && !physicalPress) button?.action ?: tap.hoveredAction
            else tap.hoveredAction ?: button?.action
        return VrHandControls.Frame(panel = panel, pointer = if (mixedRayPinch && physicalPress) contact else hover, hovered = hovered,
            pressed = tap.pressedAction, action = tap.action)
    }
}

/** Measures a single grip's horizontal retraction relative to the head. */
private class GrabPull {
    private data class Sample(val palm: Vec3, val relative: Vec3)
    private var previous: Sample? = null
    private var startRelative = Vec3.ZERO
    private var pullAxis = Vec3.ZERO
    private var travel = 0.0
    private var emitted = 0.0
    private var progressMark = 0.0
    private var pausedSeconds = 0.0
    var phase = VrHandControls.PullPhase.IDLE
        private set

    fun reset() {
        previous = null
        travel = 0.0
        emitted = 0.0
        progressMark = 0.0
        pausedSeconds = 0.0
        phase = VrHandControls.PullPhase.IDLE
    }

    fun update(palm: Vec3, head: Vec3, forward: Vec3, dt: Double): Double {
        val current = Sample(palm, palm - head)
        val last = previous
        previous = current
        if (last == null) {
            startRelative = current.relative
            pullAxis = forward
            phase = VrHandControls.PullPhase.READY
            return 0.0
        }
        if ((current.relative - last.relative).lengthSquared() > .15 * .15) {
            reset()
            return 0.0
        }
        // Lock the fore-aft axis at the grip. A hand sweeping in from the side gets
        // closer to the head but has not pulled back. Head motion alone also contributes zero.
        val relativeTravel = (last.relative - current.relative).dot(pullAxis)
        val palmTravel = (last.palm - current.palm).dot(pullAxis)
        if (relativeTravel * palmTravel > 0.0) travel += sign(relativeTravel) * min(abs(relativeTravel), abs(palmTravel))
        if (phase == VrHandControls.PullPhase.READY) {
            val fromGrip = current.relative - startRelative
            val across = (fromGrip - pullAxis * fromGrip.dot(pullAxis)).length()
            if (across > .020 + maxOf(0.0, travel) * .85) {
                reset()
                return 0.0
            }
            if (travel < START_TRAVEL_METERS) return 0.0
            phase = VrHandControls.PullPhase.PULLING
        }

        // Measure forward-axis progress against a high-water mark. Optical jitter at
        // the peak cannot keep a stroke alive, but slow consecutive samples accumulate.
        if (travel >= progressMark + PROGRESS_METERS) {
            progressMark = travel
            pausedSeconds = 0.0
        } else {
            pausedSeconds += dt
            if (pausedSeconds >= STOP_SECONDS || travel < progressMark - REVERSE_METERS) {
                reset()
                return 0.0
            }
        }
        val step = travel - emitted - .005
        if (step <= 1e-9) return 0.0
        emitted += step
        return step * 2.4
    }

    private companion object {
        const val START_TRAVEL_METERS = .014
        const val PROGRESS_METERS = .003
        const val REVERSE_METERS = .014
        const val STOP_SECONDS = .16
    }
}
