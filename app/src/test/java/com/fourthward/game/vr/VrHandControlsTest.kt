package com.fourthward.game.vr

import com.fourthward.game.core.FingerLandmarks
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.HandLandmarks
import com.fourthward.game.core.LevelDependencyGraph
import com.fourthward.game.core.LevelMapWindow
import com.fourthward.game.core.PalmPanelSpec
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test

class VrHandControlsTest {
    private val head = VrTrackingMath.Pose(Vec3(0.0, 1.65, 0.0), Vec3(1.0, 0.0, 0.0),
        Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
    private val reach = Vec3(0.0, 1.48, -.55)
    private val layout = PalmPanelLayout.game
    private val target = PalmAction.RESET_ANGLE

    @Test fun practiceAcceptsAnObliquePokeEvenWhenTheThumbDisappearsAndTheFingerFlexes() {
        for (left in listOf(true, false)) {
            val setup = HandSetup()
            val controls = VrHandControls()
            openPanel(controls, left)
            assertTrue(setup.apply(VrHandControls.Frame(opened = true)))
            controls.resetForPage()
            val panel = VrHandControls.Panel(head.copy(position = reach))
            val practice = setup.layout()
            fun sample(depth: Double, offset: Double, obscure: Boolean): VrHandControls.Frame {
                val hand = shift(pointingHand(panel, depth, left, PalmAction.CONTEXT, practice), head.right * offset)
                val pose = if (!obscure) hand else hand.copy(
                    thumb = hand.thumb.copy(tip = Vec3(Double.NaN, Double.NaN, Double.NaN)),
                    index = hand.index.copy(knuckle = hand.index.knuckle + head.up * .024))
                return controls.update(.016, head, pose.takeIf { left }, pose.takeUnless { left }, panel, practice,
                    emptySet(), true, false, .016, fixedDock = true, allowPanelDismiss = false)
            }
            assertFalse(setup.apply(sample(.045, -.060, false)))
            val down = sample(.005, .0, true)
            assertEquals(PalmAction.CONTEXT, down.pressed)
            assertFalse(setup.apply(down))
            assertFalse(setup.apply(sample(-.075, .060, true)))
            assertEquals(HandSetup.Step.POKE, setup.step)
            assertTrue(setup.apply(sample(.030, -.090, false)))
            assertEquals(HandSetup.Step.CLOSE, setup.step)
            assertNull(sample(.040, .0, false).action)
        }
    }

    // Rotate an articulated hand about the same contact point. Replay the native 26-joint
    // float stream so a classifier or adapter regression cannot hide behind a pointer mock.
    @Test fun syntheticHandsTouchAndWithdrawFromEveryDirection() {
        val panel = VrHandControls.Panel(checkNotNull(VrTrackingMath.panelPose(reach, head)))
        val pose = panel.pose
        val failures = mutableListOf<String>()
        for (left in listOf(true, false)) for (angle in 0..90 step 15) for (azimuth in 0..315 step 45)
            for (shape in listOf("open", "bent", "hiddenThumb", "tipOnly"))
                for (path in listOf("normal", "deep", "diagonal", "edge", "slowDiagonal")) {
                    val controls = VrHandControls()
                    val a = Math.toRadians(angle.toDouble())
                    val b = Math.toRadians(azimuth.toDouble())
                    val side = pose.right * kotlin.math.cos(b) + pose.up * kotlin.math.sin(b)
                    val along = pose.up * kotlin.math.cos(b) - pose.right * kotlin.math.sin(b)
                    val axis = along * kotlin.math.sin(a) - pose.normal * kotlin.math.cos(a)
                    val pad = along * kotlin.math.cos(a) + pose.normal * kotlin.math.sin(a)
                    val open = openHand(Vec3.ZERO, left)
                    val index = open.index
                    val hand = if (shape != "bent") open else open.copy(index = index.copy(
                        knuckle = index.base + Vec3(0.0, .030, .0),
                        distal = index.base + Vec3(.0, .036, .020),
                        tip = index.base + Vec3(.0, .028, .035)))
                    val origin = pointingHand(panel, 0.0, left).index.tip
                    fun sample(depth: Double, lateral: Double = .0): VrHandControls.Frame {
                        val tip = origin + pose.normal * depth + side * lateral
                        val joints = FloatArray(26 * 3) { Float.NaN }
                        fun put(i: Int, point: Vec3) {
                            if (shape == "tipOnly" && i != 10 || shape == "hiddenThumb" && i == 5) return
                            val v = point - hand.index.tip
                            val p = tip + side * v.x + axis * v.y + pad * v.z
                            joints[i * 3] = p.x.toFloat()
                            joints[i * 3 + 1] = p.y.toFloat()
                            joints[i * 3 + 2] = p.z.toFloat()
                        }
                        put(0, hand.palm)
                        put(1, hand.wrist)
                        listOf(hand.thumb, hand.index, hand.middle, hand.ring, hand.little).forEachIndexed { i, f ->
                            val base = 2 + i * 5
                            if (i > 0) put(base - 1, (hand.wrist + f.base) * .5)
                            put(base, f.base)
                            put(base + 1, f.knuckle)
                            put(base + 2, checkNotNull(f.distal))
                            put(base + 3, f.tip)
                        }
                        val tracked = VrTrackingMath.hand(joints, left, allowPartial = true)
                        return controls.update(.016, head, tracked.takeIf { left }, tracked.takeUnless { left },
                            panel, layout, emptySet(), true, false, .016, fixedDock = true)
                    }
                    val frames = listOf(sample(.040, if (path == "edge") -.065 else .0),
                        sample(.006), when (path) {
                            "deep" -> sample(-.085)
                            "slowDiagonal" -> sample(.010, .024)
                            else -> sample(.003)
                        },
                        sample(.029, if (path == "diagonal" || path == "slowDiagonal") .065 else .0), sample(.05))
                    if (frames[1].pressed != target || frames[2].pressed != target ||
                        frames.map { it.action } != listOf(null, null, null, target, null))
                        failures.add("$left/$angle/$azimuth/$shape/$path")
                }
        assertTrue("${failures.size} missed: ${failures.take(8)}", failures.isEmpty())
    }


    @Test fun eitherHandCanPushFromCloseToTheChestWithNoJumpAtTheThreshold() {
        for (left in listOf(false, true)) for (depth in listOf(.08, .13, .22)) {
            val controls = VrHandControls()
            val open = openHand(reach.copy(z = -depth), left)
            val closed = fist(open)
            fun feed(h: HandLandmarks) = update(controls, left = h.takeIf { left }, right = h.takeUnless { left })
            feed(open)
            assertEquals(VrHandControls.PullPhase.IDLE, feed(closed).pullPhase)
            var ready = false
            var distance = .0
            for (step in 1..14) {
                val frame = feed(shift(closed, Vec3(.001 * step, .003 * step, -.03 * step)))
                if (frame.pullPhase == VrHandControls.PullPhase.READY && !ready) {
                    assertEquals(Vec3.ZERO, frame.pullMovement)
                    ready = true
                }
                if (!ready) assertEquals(Vec3.ZERO, frame.pullMovement)
                assertTrue(frame.pullMovement.z in .0.. .075)
                distance += frame.pullMovement.z
            }
            assertTrue(ready && distance > .48)
        }
    }

    @Test fun closeGripRejectsRetractionTrackingJumpsStaleHoldsAndCarriedFists() {
        for (mode in listOf("walk", "jump", "release", "idle", "side", "reverse", "lost", "page")) {
            val controls = VrHandControls()
            val open = openHand(reach.copy(z = -.12), false)
            val closed = fist(open)
            fun feed(hand: HandLandmarks?, view: VrTrackingMath.Pose = head) =
                assertEquals(mode, Vec3.ZERO, update(controls, view = view, right = hand).pullMovement)
            feed(open)
            feed(closed)
            when (mode) {
                "jump" -> feed(shift(closed, Vec3(.0, .0, -.31)))
                "release" -> feed(open)
                "idle" -> repeat(35) { feed(closed) }
                "side" -> feed(shift(closed, Vec3(.12, .0, .0)))
                "lost" -> feed(null)
                "page" -> controls.resetMotion()
                "reverse" -> {
                    feed(shift(closed, Vec3(.0, .0, -.08)))
                    feed(shift(closed, Vec3(.0, .0, -.13)))
                    feed(shift(closed, Vec3(.0, .0, -.08)))
                }
            }
            for (step in 1..9) {
                val stride = Vec3(0.0, .0, -.04 * step)
                feed(shift(if (mode == "release") open else closed, stride), if (mode == "walk") head.copy(position = head.position + stride) else head)
            }
        }
    }

    @Test fun driftingAfterHoldingStillNeedsIntentButSmallQuickPullsStillWork() {
        for (wait in listOf(0, 10)) {
            val controls = VrHandControls()
            val open = openHand(reach, false)
            val closed = fist(open)
            fun sample(distance: Double) = update(controls, right = shift(closed, Vec3(.0, .0, distance)))
            update(controls, right = open)
            repeat(1 + wait) { sample(.0) }
            assertEquals(wait == 0, sample(.019).pulling)
            assertTrue(sample(.030).pulling)
        }
    }

    @Test fun reachingOutDiagonallyDoesNotStartASwipeBeforeGripping() {
        val controls = VrHandControls()
        val open = openHand(reach.copy(x = .15, z = -.23), false, forwardPalm = true)
        var hand = open
        for (i in 1..7) {
            hand = shift(open, Vec3(.026 * i, .0, -.030 * i))
            assertFalse(update(controls, right = hand).rotation.active)
        }
        assertFalse(update(controls, right = shift(hand, Vec3(.04, .0, .0))).rotation.active)
        val gripped = fist(hand)
        update(controls, right = gripped)
        assertTrue(update(controls, right = shift(gripped, Vec3(-.035, .0, .04))).pulling)
    }

    @Test fun passingOpenPalmMustSettleBeforeThePanelCanAppear() {
        val controls = VrHandControls()
        val palm = openHand(reach, false)
        repeat(64) { i ->
            val x = (.01 * (i % 32) - .16)
            assertFalse(update(controls, right = shift(palm, Vec3(x, .0, .0))).opened)
        }
        assertTrue((0..32).any { update(controls, right = palm).opened })
    }

    @Test fun forwardRequiresAFreshGripInFrontAndMeasuresOnlyNewRetraction() {
        val hand = openHand(reach, left = true)
        val closed = fist(hand)
        val controls = VrHandControls()
        assertFalse(update(controls, left = closed).pulling)
        assertEquals(Vec3.ZERO, update(controls, left = shift(closed, Vec3(0.0, 0.0, .05))).pullMovement)
        update(controls, left = hand)
        val grabbed = update(controls, left = closed)
        assertEquals(VrHandControls.PullPhase.READY, grabbed.pullPhase)
        assertFalse(grabbed.pulling)
        assertEquals(Vec3.ZERO, grabbed.pullMovement)
        fun pullTo(z: Double) = -update(controls, left = shift(closed, Vec3(0.0, 0.0, z))).pullMovement.z
        assertEquals(.045 * 2.4, pullTo(.05), 1e-9)
        assertEquals(.05 * 2.4, pullTo(.10), 1e-9)
        assertEquals(.05 * 2.4, pullTo(.15), 1e-9)
        assertEquals(0.0, pullTo(.05), 1e-9)
        assertEquals(0.0, pullTo(.15), 1e-9)
        assertEquals(0.0, pullTo(.18), 0.0) // reversing the stroke ended this grip
        assertFalse(update(controls, left = shift(hand, Vec3(0.0, 0.0, .18))).pulling)

        val near = openHand(reach.copy(z = -.15), left = false)
        update(controls, right = near)
        assertFalse(update(controls, right = fist(near)).pulling)
    }

    @Test fun pullStopsWhenTheGripPausesAndJitterCannotRestartIt() {
        val controls = VrHandControls()
        val open = openHand(reach, left = true)
        val closed = fist(open)
        fun sample(z: Double) = update(controls, left = shift(closed, Vec3(0.0, 0.0, z)))
        update(controls, left = open)
        assertEquals(VrHandControls.PullPhase.READY, sample(0.0).pullPhase)
        assertEquals(VrHandControls.PullPhase.READY, sample(.004).pullPhase)
        assertTrue(sample(.03).pulling)
        assertTrue(sample(.07).pulling)
        repeat(5) { sample(.07 + it % 2 * .001) }
        assertEquals(VrHandControls.PullPhase.IDLE, sample(.07).pullPhase)
        val resumed = sample(.12)
        assertFalse(resumed.pulling)
        assertEquals(Vec3.ZERO, resumed.pullMovement)
        update(controls, left = open)
        assertEquals(VrHandControls.PullPhase.READY, sample(0.0).pullPhase)
    }

    @Test fun pushingAndDraggingSidewaysOrDiagonallyWorksWithEitherFist() {
        for (left in listOf(true, false)) {
            val open = openHand(reach.copy(x = if (left) -.26 else .26, z = -.32), left)
            val closed = fist(open)
            for (delta in listOf(Vec3(0.0, 0.0, -.05), Vec3(.05, 0.0, 0.0), Vec3(-.05, 0.0, 0.0),
                    Vec3(.03, .02, .04), Vec3(-.04, -.02, -.03))) {
                val controls = VrHandControls()
                fun sample(hand: HandLandmarks) =
                    update(controls, left = hand.takeIf { left }, right = hand.takeUnless { left })
                sample(open)
                assertEquals(VrHandControls.PullPhase.READY, sample(closed).pullPhase)
                val frame = sample(shift(closed, delta))
                assertTrue("left=$left delta=$delta", frame.pulling)
                assertFalse(frame.rotation.active)
                val expected = delta.copy(y = 0.0) * (-.045 * 2.4 / .05)
                assertEquals(0.0, (frame.pullMovement - expected).length(), 1e-9)
                assertEquals(0.0, frame.pullMovement.y, 0.0)
                assertEquals(Vec3.ZERO, sample(open).pullMovement)
            }
        }
    }

    @Test fun aPullUsesTheOriginalTravelGainAtDifferentFrameRatesAndWithRepeatedSamples() {
        for (left in listOf(true, false)) for (hz in listOf(60, 72, 90, 120)) {
            // Same 24 cm stroke. At 72 Hz, 12 fresh samples mean a hand speed of 1.44 m/s.
            for ((samples, repeats) in listOf(48 to 1, 12 to 1, 12 to 3, 6 to 2)) {
                val controls = VrHandControls()
                val open = openHand(reach, left)
                val closed = fist(open)
                val dt = 1.0 / hz
                fun frame(hand: HandLandmarks) = controls.update(dt, head, hand.takeIf { left },
                    hand.takeUnless { left }, null, layout, emptySet(), true, true, dt)
                frame(open)
                frame(closed)
                var moved = Vec3.ZERO
                for (n in 1..samples) {
                    val retraction = .24 * n / samples
                    val sample = shift(closed, Vec3(0.0, 0.0, retraction))
                    moved += frame(sample).pullMovement
                    val expected = if (retraction < .014) 0.0 else (retraction - .005) * 2.4
                    assertEquals("Hz=$hz sample=$n/$samples repeats=$repeats", expected, -moved.z, 1e-9)
                    repeat(repeats - 1) { assertEquals(Vec3.ZERO, frame(sample).pullMovement) }
                }
                assertEquals(.564, moved.length(), 1e-9)
                assertEquals(Vec3.ZERO, frame(shift(open, Vec3(0.0, 0.0, .24))).pullMovement)
            }
        }
    }

    @Test fun aSidewaysHeadShiftCannotWeakenOrSteerAnOtherwiseStraightPull() {
        for (yaw in listOf(0.0, 45.0, 90.0)) {
            val angle = Math.toRadians(yaw)
            val right = Vec3(kotlin.math.cos(angle), 0.0, -kotlin.math.sin(angle))
            val back = Vec3(-right.z, 0.0, right.x)
            val facing = head.copy(right = right, normal = back)
            val controls = VrHandControls()
            val open = openHand(head.position - back * .50, left = true)
            val closed = fist(open)
            update(controls, view = facing, left = open)
            update(controls, view = facing, left = closed)
            var moved = Vec3.ZERO
            for (i in 1..10) {
                val sway = right * (.008 * i)
                val retraction = .005 * i
                val frame = update(controls, view = facing.copy(position = facing.position + sway),
                    left = shift(closed, back * retraction))
                moved += frame.pullMovement
                assertEquals(i >= 3, frame.pulling)
                assertEquals(0.0, moved.dot(right), 1e-9)
                assertEquals(if (i < 3) 0.0 else (retraction - .005) * 2.4, -moved.dot(back), 1e-9)
            }
        }
    }

    @Test fun aFastDiagonalScalesOnceWithoutResidualMovementAndRejectsTrackingJumps() {
        val controls = VrHandControls()
        val open = openHand(reach, left = false)
        val closed = fist(open)
        update(controls, right = open)
        update(controls, right = closed)
        val moved = shift(closed, Vec3(.024, .01, -.032))
        fun sample() = controls.update(.01, head, null, moved, null, layout, emptySet(), true, true, .01)
        val movement = sample().pullMovement
        assertEquals(.035 * 2.4, movement.length(), 1e-9)
        assertEquals(0.0, movement.y, 0.0)
        assertEquals(0.0, sample().pullMovement.length(), 0.0)
        val jump = update(controls, right = shift(moved, Vec3(.12, .0, -.12)))
        assertEquals(VrHandControls.PullPhase.IDLE, jump.pullPhase)
        assertEquals(Vec3.ZERO, jump.pullMovement)
    }

    @Test fun reversingPastTheGripInOneFrameCannotStartMovingTheOtherWay() {
        val controls = VrHandControls()
        val open = openHand(reach, left = false)
        val closed = fist(open)
        update(controls, right = open)
        update(controls, right = closed)
        assertTrue(update(controls, right = shift(closed, Vec3(.03, 0.0, 0.0))).pulling)
        val reversal = update(controls, right = shift(closed, Vec3(-.04, 0.0, 0.0)))
        assertEquals(VrHandControls.PullPhase.IDLE, reversal.pullPhase)
        assertEquals(Vec3.ZERO, reversal.pullMovement)
    }

    @Test fun walkingWithASteadyFistOrLeaningPastAStationaryFistAddsNoMovement() {
        val controls = VrHandControls()
        val open = openHand(reach, left = true)
        val closed = fist(open)
        update(controls, left = open)
        update(controls, left = closed)
        val stride = Vec3(.06, -.01, -.04)
        val walked = head.copy(position = head.position + stride)
        val carried = shift(closed, stride)
        assertEquals(Vec3.ZERO, update(controls, view = walked, left = carried).pullMovement)
        assertEquals(Vec3.ZERO, update(controls, view = head, left = carried).pullMovement)
    }

    @Test fun walkingWithASteadyFistDoesNotRequireExtraPullDistanceOnceStopped() {
        val controls = VrHandControls()
        val open = openHand(reach, left = true)
        val closed = fist(open)
        update(controls, left = open)
        update(controls, left = closed)
        val stride = Vec3(0.0, 0.0, -.08)
        val walked = head.copy(position = head.position + stride)
        val carried = shift(closed, stride)
        assertEquals(Vec3.ZERO, update(controls, view = walked, left = carried).pullMovement)
        val pulled = update(controls, view = walked, left = shift(carried, Vec3(0.0, 0.0, .03)))
        assertEquals(.025 * 2.4, -pulled.pullMovement.z, 1e-9)
    }

    @Test fun millimetreTrackingNoiseDuringRealWalkingCannotAccumulateIntoAPull() {
        val controls = VrHandControls()
        val open = openHand(reach, left = true)
        val closed = fist(open)
        update(controls, left = open)
        update(controls, left = closed)
        repeat(60) { i ->
            val walk = Vec3(.01 * i, 0.0, 0.0)
            val jitter = Vec3(if (i % 2 == 0) .001 else -.001, 0.0, 0.0)
            val frame = update(controls, view = head.copy(position = head.position + walk), left = shift(closed, walk + jitter))
            assertEquals(Vec3.ZERO, frame.pullMovement)
        }
    }

    @Test fun verticalHandMovementCannotTurnAnOffCenterGripIntoAPull() {
        for (offAxis in listOf(Vec3(.01, .08, 0.0), Vec3(0.0, -.08, .015))) {
            val controls = VrHandControls()
            val open = openHand(reach.copy(x = -.31), left = true)
            update(controls, left = open)
            val closed = fist(open)
            assertEquals(VrHandControls.PullPhase.READY, update(controls, left = closed).pullPhase)
            val slipped = update(controls, left = shift(closed, offAxis))
            assertEquals(VrHandControls.PullPhase.IDLE, slipped.pullPhase)
            assertEquals(Vec3.ZERO, slipped.pullMovement)
            assertFalse(update(controls, left = shift(closed, offAxis + Vec3(0.0, 0.0, .08))).pulling)
        }
    }

    @Test fun swipeAndPullCannotOwnMotionAtTheSameTime() {
        val controls = VrHandControls()
        val left = openHand(reach, left = true)
        val right = openHand(reach, left = false, forwardPalm = true)
        repeat(4) { update(controls, left = left, right = right) }
        val swiped = shift(right, Vec3(.05, 0.0, 0.0))
        assertTrue(update(controls, left = left, right = swiped).rotation.active)
        val attempt = update(controls, left = fist(left), right = swiped)
        assertTrue(attempt.rotation.active)
        assertEquals(VrHandControls.PullPhase.IDLE, attempt.pullPhase)
        controls.resetInput()
        update(controls, left = left, right = right)
        update(controls, left = fist(left), right = right)
        repeat(4) { i ->
            val frame = update(controls, left = shift(fist(left), Vec3(0.0, 0.0, .02 * (i + 1))),
                right = shift(right, Vec3(.035 * i, 0.0, 0.0)))
            assertTrue(frame.pulling)
            assertNull(frame.rotation.guide)
        }
    }

    @Test fun lookingUpAndTurningDuringAPullCannotSteerItOrLiftTheFeet() {
        val controls = VrHandControls()
        val open = openHand(reach, left = true)
        val closed = fist(open)
        val game = FourthwardGame()
        game.restartLevel(head.position)
        update(controls, left = open)
        update(controls, left = closed)
        val first = update(controls, left = shift(closed, Vec3(0.0, 0.0, .04)))
        game.move(first.pullMovement)
        assertEquals(-.035 * 2.4, game.playerFootWorld().w, 1e-9)
        val turned = head.copy(right = Vec3(0.0, 0.0, -1.0),
            up = Vec3(.6, .8, 0.0), normal = Vec3(.8, -.6, 0.0))
        val still = update(controls, view = turned, left = shift(closed, Vec3(0.0, 0.0, .04)))
        assertTrue(still.pulling)
        assertEquals(Vec3.ZERO, still.pullMovement)
        val second = update(controls, view = turned, left = shift(closed, Vec3(0.0, .03, .08)))
        game.move(second.pullMovement)
        assertEquals(0.0, game.playerFootWorld().x, 1e-9)
        assertEquals(0.0, game.playerFootWorld().z, 1e-9)
        assertEquals(-.075 * 2.4, game.playerFootWorld().w, 1e-9)
        assertEquals(0.0, game.rotationDegrees, 0.0)
        val translated = turned.copy(position = Vec3(0.0, 1.65, -.08))
        assertEquals(Vec3.ZERO, update(controls, view = translated, left = shift(closed, Vec3(0.0, .03, .08))).pullMovement)
        assertFalse(update(controls).pulling)
        assertFalse(update(controls, left = shift(closed, Vec3(0.0, 0.0, .20))).pulling)
    }

    @Test fun onlyTheExtendedRightHandWithPalmFacingForwardSwipesLikeQAndE() {
        val controls = VrHandControls()
        val left = openHand(reach, left = true, forwardPalm = true)
        repeat(5) { assertFalse(update(controls, left = left).rotation.active) }
        val close = openHand(reach.copy(z = -.16), left = false, forwardPalm = true)
        repeat(5) { assertFalse(update(controls, right = close).rotation.active) }
        val towardHead = openHand(reach, left = false)
        repeat(5) { assertFalse(update(controls, right = towardHead).rotation.active) }
        val right = openHand(reach, left = false, forwardPalm = true)
        repeat(4) { update(controls, right = right) }
        assertTrue(update(controls, right = shift(right, Vec3(.03, 0.0, 0.0))).rotation.active)
        val toRight = update(controls, right = shift(right, Vec3(.04, 0.0, 0.0)))
        val toLeft = update(controls, right = shift(right, Vec3(-.04, 0.0, 0.0)))
        assertTrue(toRight.rotation.active && toRight.rotation.deltaRadians > 0.0)
        assertTrue(toLeft.rotation.active && toLeft.rotation.deltaRadians < 0.0)
        assertNull(toRight.panel)
    }

    @Test fun eitherPalmFacingTheHeadOrUpOpensAtOneAndAHalfSecondsAndThePanelStaysPinned() {
        for (left in listOf(false, true)) {
            for (upward in listOf(false, true)) {
                val controls = VrHandControls()
                // A horizontal hand level with the head has no head-facing component.
                val at = if (upward) reach.copy(y = head.position.y) else reach
                fun orientedHand(palmForward: Boolean): HandLandmarks {
                    val hand = openHand(at, left, forwardPalm = palmForward)
                    fun tilt(v: Vec3) = Vec3(v.x, v.z, -v.y)
                    return if (upward) transform(hand, { at + tilt(it - at) }, ::tilt) else hand
                }
                fun sample(palm: HandLandmarks, elapsedSeconds: Double = .025) =
                    update(controls, left = palm.takeIf { left }, right = palm.takeUnless { left },
                        panelHoldDeltaSeconds = elapsedSeconds)
                val wrongSide = orientedHand(palmForward = true)
                repeat(90) {
                    val wrong = sample(wrongSide)
                    assertNull(wrong.panel)
                    assertNull(wrong.leftPanelHold)
                    assertNull(wrong.rightPanelHold)
                }
                val palm = orientedHand(palmForward = false)
                val palmNormal = checkNotNull(palm.palmNormal)
                // The simulated frame takes 50 ms, but real elapsed time advances by 25 ms.
                repeat(60) { i ->
                    val waiting = sample(palm)
                    assertNull(waiting.panel)
                    val hold = checkNotNull(if (left) waiting.leftPanelHold else waiting.rightPanelHold)
                    assertEquals(0.0, (hold.pose.position - palm.palm).cross(palmNormal).length(), 1e-9)
                    assertEquals(0.0, (palmNormal - hold.pose.normal).length(), 1e-9)
                    assertEquals(i * .025 / 1.5, hold.progress, 1e-9)
                    assertNull(if (left) waiting.rightPanelHold else waiting.leftPanelHold)
                }
                val almost = sample(palm, .015)
                assertNull(almost.panel)
                val almostHold = checkNotNull(if (left) almost.leftPanelHold else almost.rightPanelHold)
                assertEquals(1.49 / 1.5, almostHold.progress, 1e-9)
                val frame = sample(palm, .01)
                assertTrue(frame.opened)
                assertNull(frame.leftPanelHold)
                assertNull(frame.rightPanelHold)
                val panel = checkNotNull(frame.panel)
                val expected = at + palmNormal * (.04 / palmNormal.length())
                assertEquals(0.0, (panel.pose.position - expected).length(), 1e-9)

                val moved = head.copy(position = Vec3(.37, 1.60, -.2))
                assertEquals(panel, update(controls, view = moved).panel)
                controls.resetInput()
                assertEquals(panel, update(controls, view = moved).panel)
            }
        }
    }

    @Test fun newLessonUsesLastPlacementUntilASummonSetsANewPositionAndOrientation() {
        val controls = VrHandControls()
        val defaultDock = VrHandControls.Panel(checkNotNull(VrTrackingMath.startPanelPose(head)), scale = 1.6)
        assertEquals(defaultDock, controls.lessonPanel(defaultDock))
        val placed = openPanel(controls)
        controls.resetForScene()
        val movedHead = head.copy(position = head.position + Vec3(.30, -.03, .06))
        val movedHand = openHand(reach + Vec3(.19, .04, .05), left = false)
        assertNull(update(controls, view = movedHead).panel)
        fun sample(palm: HandLandmarks?) = controls.update(.05, movedHead, null, palm,
            controls.lessonPanel(defaultDock), PalmPanelLayout.lessonMenu, emptySet(),
            interactionReady = true, allowMotion = false, panelHoldDeltaSeconds = .05)
        assertEquals(placed, sample(null).panel)
        repeat(30) { i ->
            val waiting = sample(movedHand)
            assertEquals(placed, waiting.panel)
            assertEquals(i * .05 / 1.5, checkNotNull(waiting.rightPanelHold).progress, 1e-9)
        }
        val recalled = sample(movedHand)
        assertTrue(recalled.opened)
        val expected = VrTrackingMath.panelPose(movedHand.palm + checkNotNull(movedHand.palmNormal) * .04, movedHead)
        assertEquals(expected, recalled.panel?.pose)
        assertNotEquals(placed, recalled.panel)
        controls.resetForScene()
        assertEquals(recalled.panel, sample(null).panel)
        controls.resetForScene(forgetPlacement = true)
        assertEquals(defaultDock, sample(null).panel)
    }

    @Test fun heldSummonSurvivesPageAndMenuResetsUntilReleaseButTrackingLossRearmsIt() {
        val controls = VrHandControls()
        val palm = openHand(reach, left = true)
        val original = openAfterSummonHold { update(controls, left = palm) }.panel
        controls.resetForPage()
        repeat(80) {
            val frame = update(controls, left = palm)
            assertFalse(frame.opened)
            assertEquals(original, frame.panel)
        }
        controls.resetForScene()
        repeat(80) { assertNull(update(controls, left = palm).panel) }
        val away = openHand(reach, left = true, forwardPalm = true)
        assertNull(update(controls, left = away).panel)
        openAfterSummonHold { update(controls, left = palm) }
        controls.resetForScene()
        controls.resetInput()
        openAfterSummonHold { update(controls, left = palm) }
    }

    @Test fun switchingPagesOrScenesRestartsAPartialHoldAtZero() {
        for (changeScene in listOf(false, true)) {
            val controls = VrHandControls()
            val palm = openHand(reach, left = false)
            repeat(30) { assertNull(update(controls, right = palm).panel) }
            if (changeScene) controls.resetForScene() else controls.resetForPage()
            openAfterSummonHold { update(controls, right = palm) }
        }
    }

    @Test fun aNewPalmHoldRecallsAnAlreadyOpenPanelAndOneContinuousHoldPlacesItOnlyOnce() {
        for (recallWithLeft in listOf(false, true)) {
            val controls = VrHandControls()
            val hand = openHand(reach, left = false)
            val original = openAfterSummonHold { update(controls, right = hand) }.panel
            repeat(100) { i ->
                val moved = shift(hand, Vec3(.002 * i, 0.0, 0.0))
                val held = update(controls, right = moved)
                assertFalse(held.opened)
                assertEquals(original, held.panel)
            }
            assertEquals(original, update(controls).panel)
            // The old panel is behind the wearer. The summon needs no contact with it.
            val turned = head.copy(right = head.right * -1.0, normal = head.normal * -1.0)
            val palm = openHand(Vec3(.1, 1.4, .5), recallWithLeft, forwardPalm = true)
            fun sample(hand: HandLandmarks) = update(controls, view = turned,
                left = hand.takeIf { recallWithLeft }, right = hand.takeUnless { recallWithLeft })
            repeat(30) { assertEquals(original, sample(palm).panel) }
            val finalPalm = shift(palm, Vec3(.02, 0.0, 0.0))
            val recalled = sample(finalPalm)
            assertTrue(recalled.opened)
            assertNull(recalled.action)
            val expected = VrTrackingMath.panelPose(finalPalm.palm + checkNotNull(finalPalm.palmNormal) * .04, turned)
            assertEquals(expected, recalled.panel?.pose)
            assertEquals(recalled.panel, update(controls, view = turned).panel)
        }
    }

    @Test fun recallingAMapOnLiftDoesNotSelectTheOldCard() {
        val controls = VrHandControls()
        val dock = openPanel(controls)
        val map = LevelDependencyGraph(TutorialLevels.all()).window(0).layout
        val aim = pointingHand(dock, .08, action = PalmAction.LEVEL_1, layout = map)
        val touching = pointingHand(dock, .004, action = PalmAction.LEVEL_1, layout = map)
        val summon = openHand(reach + Vec3(.27, 0.0, 0.0), left = false)
        fun sample(pointer: HandLandmarks) = controls.update(.05, head, pointer, summon, null, map, emptySet(),
            interactionReady = true, allowMotion = false, panelHoldDeltaSeconds = .05, allowMapDrag = true)
        assertEquals(PalmAction.LEVEL_1, sample(aim).hovered)
        repeat(28) { assertNull(sample(aim).action) }
        assertEquals(PalmAction.LEVEL_1, sample(touching).pressed)
        val recalled = sample(aim)
        assertTrue(recalled.opened)
        assertNotEquals(dock, recalled.panel)
        assertNull(recalled.action)
        assertEquals(0, recalled.mapDragRows)
        assertNull(sample(aim).action)
    }

    @Test fun aSummonCanRelocateAVisibleDockThatCannotBeDismissed() {
        val controls = VrHandControls()
        val dock = VrHandControls.Panel(checkNotNull(VrTrackingMath.startPanelPose(head)))
        val palm = openHand(reach, left = false)
        fun sample(hand: HandLandmarks) = controls.update(.05, head, null, hand, dock, layout, emptySet(),
            interactionReady = true, allowMotion = false, panelHoldDeltaSeconds = .05, allowPanelDismiss = false)
        repeat(30) { assertEquals(dock, sample(palm).panel) }
        val recalled = sample(palm)
        assertTrue(recalled.opened)
        assertNotEquals(dock.pose, recalled.panel?.pose)
        val close = sample(fist(palm))
        assertFalse(close.closed)
        assertEquals(recalled.panel, close.panel)
    }

    @Test fun interruptingThePoseRestartsTheSummonHold() {
        val palm = openHand(reach, left = false)
        for (interruption in listOf(null, fist(palm), openHand(reach, left = false, forwardPalm = true))) {
            val controls = VrHandControls()
            repeat(30) { assertNull(update(controls, right = palm).panel) }
            assertNull(update(controls, right = interruption).panel)
            openAfterSummonHold { update(controls, right = palm) }
        }
    }

    @Test fun pendingSummonsTrackTheirOwnPalmAndDisappearWhenRecallIsUnavailable() {
        val controls = VrHandControls()
        val left = openHand(reach.copy(x = -.12), left = true)
        val right = openHand(reach.copy(x = .12), left = false)
        val dock = VrHandControls.Panel(checkNotNull(VrTrackingMath.startPanelPose(head)))
        fun sample(leftPalm: HandLandmarks?, rightPalm: HandLandmarks?, recall: Boolean = true,
                   ready: Boolean = true, elapsed: Double = .05) =
            controls.update(.05, head, leftPalm, rightPalm, dock, layout, emptySet(),
                interactionReady = ready, allowMotion = false, panelHoldDeltaSeconds = elapsed, allowPanelRecall = recall)

        repeat(9) { sample(null, right) }
        val waiting = sample(left, right, ready = false)
        val leftHold = checkNotNull(waiting.leftPanelHold)
        val rightHold = checkNotNull(waiting.rightPanelHold)
        assertEquals(0.0, (leftHold.pose.position - left.palm).cross(leftHold.pose.normal).length(), 1e-9)
        assertEquals(0.0, (rightHold.pose.position - right.palm).cross(rightHold.pose.normal).length(), 1e-9)
        assertEquals(0.0, leftHold.progress, 1e-9)
        assertEquals(.30, rightHold.progress, 1e-9)
        val translation = Vec3(.02, .01, 0.0)
        val moved = shift(right, translation)
        val oneHand = sample(null, moved)
        assertNull(oneHand.leftPanelHold)
        val movedHold = checkNotNull(oneHand.rightPanelHold)
        assertEquals(0.0, (movedHold.pose.position - rightHold.pose.position - translation).length(), 1e-9)
        assertEquals(1.0 / 3.0, movedHold.progress, 1e-9)
        val delayed = sample(null, moved, elapsed = .25)
        assertEquals(0.0, checkNotNull(delayed.rightPanelHold).progress, 1e-9)
        val disabled = sample(left, moved, recall = false)
        assertNull(disabled.leftPanelHold)
        assertNull(disabled.rightPanelHold)
        val retry = sample(left, moved)
        assertEquals(0.0, checkNotNull(retry.leftPanelHold).progress, 1e-9)
        assertEquals(0.0, checkNotNull(retry.rightPanelHold).progress, 1e-9)
    }

    @Test fun movingAnExistingFistIntoTheGuideDoesNotCloseItButOpeningThenGrippingThereWorks() {
        for (left in listOf(false, true)) {
            val guide = HandSetup()
            assertTrue(guide.apply(VrHandControls.Frame(opened = true)))
            val click = VrHandControls.Frame(action = PalmAction.CONTEXT)
            assertTrue(guide.apply(click))
            assertEquals(HandSetup.Step.CLOSE, guide.step)
            val panel = VrHandControls.Panel(head.copy(position = reach))
            val controls = VrHandControls()
            fun sample(hand: HandLandmarks): Boolean {
                val frame = controls.update(.025, head, hand.takeIf { left }, hand.takeUnless { left }, panel,
                    guide.layout(), emptySet(), true, false, .025, fixedDock = true,
                    allowPanelRecall = false)
                return guide.apply(frame)
            }
            val open = openHand(reach, left)
            val away = shift(open, Vec3(0.0, 0.0, .20))
            assertFalse(sample(away))
            assertFalse(sample(fist(away)))
            for (i in 3 downTo 0) assertFalse(sample(shift(fist(open), Vec3(0.0, 0.0, i * .05))))
            assertEquals(HandSetup.Step.CLOSE, guide.step)
            assertFalse(sample(open))
            assertTrue(sample(fist(open)))
            assertEquals(HandSetup.Step.PULL, guide.step)
        }
    }

    @Test fun closingSuppressesTheOtherHeldPalmAndRequiresAFreshFullHoldToReopenAtTheSameSpot() {
        val orientations = listOf<(Vec3) -> Vec3>(
            { it }, { Vec3(it.z, it.y, -it.x) }, { Vec3(-it.x, it.y, -it.z) },
            { Vec3(it.x, it.z, -it.y) }, { Vec3(it.x, -it.z, it.y) },
        )
        for (leftCloses in listOf(false, true)) for (orient in orientations) {
            val controls = VrHandControls()
            val panel = openPanel(controls, left = !leftCloses)
            val far = openHand(panel.pose.position + Vec3(.34, 0.0, 0.0), leftCloses)
            val heldOpen = openHand(reach, left = !leftCloses)
            fun use(closingHand: HandLandmarks) =
                if (leftCloses) update(controls, left = closingHand, right = heldOpen)
                else update(controls, left = heldOpen, right = closingHand)
            assertEquals(panel, use(far).panel)
            assertEquals(panel, use(fist(far)).panel)
            val at = panel.pose.position
            fun oriented(hand: HandLandmarks) = transform(hand, { at + orient(it - at) }, orient)
            val palm = openHand(at, leftCloses)
            val near = oriented(palm)
            use(near)
            use(near)
            val closed = use(oriented(fist(palm)))
            assertTrue(closed.closed)
            assertNull(closed.panel)
            repeat(65) { assertNull(use(oriented(fist(palm))).panel) }
            openAfterSummonHold { use(palm) }
        }
    }

    @Test fun aPartialPinchCanBecomeAFullGripAtThePanel() {
        val controls = VrHandControls()
        val panel = openPanel(controls)
        val open = openHand(panel.pose.position, left = false)
        update(controls, right = open)
        val pinched = pinch(open, gap = .018)
        assertEquals(panel, update(controls, right = pinched).panel)
        assertTrue(update(controls, right = fist(pinched)).closed)
    }

    @Test fun pointingIntoThePanelWorksEvenWithThePalmUpright() {
        val panel = VrHandControls.Panel(head.copy(position = reach))
        for (left in listOf(true, false)) {
            val controls = VrHandControls()
            fun sample(depth: Double): VrHandControls.Frame {
                val tip = pointingHand(panel, depth, left).index.tip
                val open = openHand(reach, left)
                val hand = fist(open).copy(thumb = open.thumb)
                val axis = panel.pose.normal * -.07
                val finger = hand.index.copy(knuckle = hand.index.base + axis * .45,
                    distal = hand.index.base + axis * .75, tip = hand.index.base + axis)
                val posed = shift(hand.copy(index = finger), tip - finger.tip)
                return controls.update(.016, head, posed.takeIf { left }, posed.takeUnless { left },
                    panel, layout, emptySet(), true, false, .016, allowPanelRecall = false)
            }
            assertEquals(target, sample(.040).hovered)
            assertEquals(target, sample(.010).pressed)
            assertNull(sample(-.032).action)
            assertNull(sample(.017).action)
            assertEquals(target, sample(.028).action)
            assertNull(sample(.040).action)
        }
    }

    @Test fun fingertipPokeRemainsAvailableWithoutDoubleFiringTheSameContact() {
        for (left in listOf(false, true)) {
            val controls = VrHandControls()
            val panel = openPanel(controls)
            val arm = pointingHand(panel, depth = .05, left = left)
            val contact = pointingHand(panel, depth = .004, left = left)
            fun use(hand: HandLandmarks) = if (left) update(controls, left = hand) else update(controls, right = hand)
            assertNull(use(arm).action)
            val down = use(contact)
            assertEquals(target, down.pressed)
            assertNull(down.action)
            assertFalse(down.clickedByPoke)
            repeat(10) { assertNull(use(contact).action) }
            val click = use(arm)
            assertEquals(target, click.action)
            assertTrue(click.clickedByPoke)
            repeat(10) { assertNull(use(contact).action) }
            assertNull(use(pinch(contact)).action)
            assertNull(use(arm).action)
            assertNull(use(pinch(arm)).action)
            assertNull(use(arm).action)
            assertNull(use(contact).action)
            assertEquals(target, use(arm).action)
        }
    }

    @Test fun disabledButtonsAndTrackingGapsNeverActivateAndLessonBlockingCancelsThePull() {
        val controls = VrHandControls()
        val panel = openPanel(controls)
        val left = pointingHand(panel, depth = .05)
        val touch = pointingHand(panel, depth = .005)
        update(controls, left = left, ready = false)
        assertNull(update(controls, left = touch).action)
        update(controls, left = left)
        assertNull(update(controls, left = touch, disabled = setOf(target)).pressed)
        assertNull(update(controls, left = left).action)
        update(controls)
        assertNull(update(controls, left = touch).action)

        controls.resetForScene()
        val reachHand = openHand(reach, left = true)
        update(controls, left = reachHand, allowMotion = false)
        assertFalse(update(controls, left = fist(reachHand), allowMotion = false).pulling)
        val displaced = shift(fist(reachHand), Vec3(0.0, 0.0, .05))
        assertEquals(Vec3.ZERO, update(controls, left = displaced).pullMovement)
    }

    @Test fun hoveringOrPinchingNeverClicksOrScrollsTheMapAndButtonsRequireContact() {
        for (spec in listOf(layout, PalmPanelLayout.settings, LevelDependencyGraph(TutorialLevels.all()).window(0).layout)) {
            val controls = VrHandControls()
            val dock = VrHandControls.Panel(head.copy(position = reach))
            val target = spec.buttons.first().action
            val arm = pointingHand(dock, .045, action = target, layout = spec)
            val touch = pointingHand(dock, .004, action = target, layout = spec)
            fun sample(hand: HandLandmarks) = controls.update(.05, head, hand, null, dock, spec, emptySet(),
                true, false, .05, allowMapDrag = target == PalmAction.LEVEL_1)
            for (hand in listOf(shift(arm, head.normal * .25), arm, pinch(arm), pinch(touch),
                shift(pinch(touch), head.up * .08), arm)) {
                repeat(50) {
                    val frame = sample(hand)
                    assertNull(frame.action)
                    assertNull(frame.pressed)
                    assertEquals(0, frame.mapDragRows)
                }
            }
        }
    }

    @Test fun lookDownMapAndSwitchAreDistinctPokeTargets() {
        val down = head.copy(normal = Vec3(0.0, .6, .8), up = Vec3(0.0, .8, -.6))
        val dock = LookDownHud().update(down, .12)!!.forFold().buttonDock()!!
        for (available in listOf(false, true)) {
            val layout = FoldActions.layout(available)
            for (rect in layout.buttons) {
                val controls = VrHandControls()
                fun sample(hand: HandLandmarks) = controls.update(.025, down, hand, null, dock, layout,
                    emptySet(), true, false, .025, allowPanelDismiss = false, fixedDock = true, allowPanelRecall = false)
                fun point(depth: Double) = pointingHand(dock, depth, action = rect.action, layout = layout)
                val arm = point(.05)
                assertEquals(rect.action, sample(arm).hovered)
                assertEquals(rect.action, sample(point(.004)).pressed)
                assertNull(sample(point(.004)).action)
                assertEquals(rect.action, sample(arm).action)
            }
        }
    }

    @Test fun shortMapTapAndFooterPokeBothConfirmOnClearWithdrawal() {
        for (side in listOf(false, true)) for (primary in listOf(PalmAction.BACK, PalmAction.CONTEXT)) {
            val controls = VrHandControls()
            val panel = VrHandControls.Panel(head.copy(position = reach))
            val map = LevelDependencyGraph(TutorialLevels.all()).window(0, primary).layout
            fun sample(depth: Double, action: PalmAction, jitter: Double = 0.0): VrHandControls.Frame {
                val hand = shift(pointingHand(panel, depth, side, action, map), panel.pose.up * jitter)
                return controls.update(.025, head, hand.takeIf { side }, hand.takeUnless { side }, panel, map,
                    emptySet(), true, false, .025, allowMapDrag = true)
            }
            val card = PalmAction.LEVEL_1
            assertNull(sample(.05, card).action)
            repeat(2) {
                val down = sample(.004, card)
                assertEquals(card, down.pressed)
                assertNull(down.action)
                assertNull(sample(.007, card, .003).action)
                assertNull(sample(.009, card, -.004).action)
                val lift = sample(.026, card, -.004)
                assertEquals(card, lift.action)
                assertTrue(lift.clickedByPoke)
                assertNull(sample(.021, card).action)
                assertNull(sample(.018, card).action)
                assertNull(sample(.05, card).action)
            }
            controls.resetForPage()
            // The jump from the first card to the footer exceeds the tracking discontinuity limit.
            assertNull(sample(.06, primary).action)
            assertNull(sample(.05, primary).action)
            assertEquals(primary, sample(.004, primary).pressed)
            assertEquals(primary, sample(.04, primary).action)
        }
    }

    @Test fun approachingFromTwentyCentimetresPreviewsButOnlyAnActualPokeClicks() {
        val controls = VrHandControls()
        val panel = openPanel(controls)
        fun at(depth: Double) = update(controls, left = pointingHand(panel, depth))
        assertNull(at(.21).hovered)
        repeat(45) {
            val preview = at(.19)
            assertEquals(target, preview.hovered)
            assertNull(preview.pressed)
            assertNull(preview.action)
        }
        assertNull(at(.10).action)
        assertEquals(target, at(.007).pressed)
        assertNull(at(.012).action)
        assertNull(at(.002).action)
        assertEquals(target, at(.032).action)
        assertEquals(target, at(.003).pressed)
        assertEquals(target, at(.04).action)
        assertNull(update(controls, left = pointingHand(panel, .14), disabled = setOf(target)).hovered)
    }

    @Test fun slowPokeWithJitterAndADiagonalWithdrawalStillChoosesTheCardFirstTouched() {
        val controls = VrHandControls()
        val panel = VrHandControls.Panel(head.copy(position = reach))
        val map = LevelDependencyGraph(TutorialLevels.all()).window(0).layout
        val card = PalmAction.LEVEL_1
        val halfWidth = map.buttons.first { it.action == card }.width * map.widthMeters / 2
        fun sample(depth: Double, fromEdge: Double): VrHandControls.Frame {
            val hand = pointingHand(panel, depth, action = card, layout = map)
            return controls.update(.025, head, shift(hand, panel.pose.right * (halfWidth + fromEdge)),
                null, panel, map, emptySet(), true, false, .025, allowMapDrag = true)
        }
        assertNull(sample(.05, -.002).action)
        assertEquals(card, sample(.004, -.002).pressed)
        repeat(40) {
            val frame = if (it % 2 == 0) sample(.006, .001) else sample(.003, -.003)
            assertNull(frame.action)
            assertEquals(0, frame.mapDragRows)
        }
        val release = sample(.025, .017)
        assertEquals(card, release.action)
        assertNull(release.pressed)
        assertNull(sample(.045, .018).action)
    }

    @Test fun aSwipeStillOwnsTheFullThreeCentimetreDepthBandOnceTheFingerMoves() {
        val controls = VrHandControls()
        val panel = VrHandControls.Panel(head.copy(position = reach))
        val map = LevelDependencyGraph(TutorialLevels.all()).window(0).layout
        val card = PalmAction.LEVEL_1
        val rowHeight = map.heightMeters * LevelMapWindow.ROW_SPACING
        fun sample(depth: Double, rows: Double): Int {
            val hand = pointingHand(panel, depth, action = card, layout = map)
            val frame = controls.update(.025, head, shift(hand, panel.pose.up * (-rows * rowHeight)),
                null, panel, map, emptySet(), true, false, .025, allowMapDrag = true)
            assertNull(frame.action)
            return frame.mapDragRows
        }
        sample(.05, 0.0)
        sample(.005, 0.0)
        assertEquals(0, sample(.013, .64))
        assertEquals(1, sample(.025, .66))
        assertEquals(-1, sample(.022, .30))
        assertEquals(0, sample(.045, 0.0))
    }

    @Test fun returningToTheSameSlotAfterDraggingLosingTrackingOrChangingPageNeverTapsIt() {
        val panel = VrHandControls.Panel(head.copy(position = reach))
        val layout = LevelDependencyGraph(TutorialLevels.all()).window(0).layout
        val target = PalmAction.LEVEL_1
        val arm = pointingHand(panel, .05, action = target, layout = layout)
        val touch = pointingHand(panel, .004, action = target, layout = layout)
        for (interrupt in 0..8) {
            val controls = VrHandControls()
            fun sample(hand: HandLandmarks?, disabled: Set<PalmAction> = emptySet()) =
                controls.update(.05, head, hand, null, panel, layout, disabled, true, false, .05,
                    allowMapDrag = true, detectMenuMotion = true).also { assertNull(it.action); assertFalse(it.closed) }
            sample(arm)
            assertEquals(target, sample(touch).pressed)
            when (interrupt) {
                0 -> sample(shift(touch, panel.pose.right * .025))
                1 -> sample(shift(touch, panel.pose.up * .022))
                2 -> sample(null)
                3 -> controls.resetForPage()
                4 -> controls.resetInput()
                5 -> sample(touch, setOf(target))
                6 -> sample(touch.copy(index = touch.index.copy(tip = Vec3(Double.NaN, .0, .0))))
                7 -> sample(pinch(touch))
                8 -> sample(touch.copy(sampleAgeSeconds = .20))
            }
            sample(touch)
            sample(arm)
        }
    }

    @Test fun capturedMapScrollFollowsTheFingerAcrossRowsAndReversesWithoutSelectingAChangedSlot() {
        val controls = VrHandControls()
        val panel = VrHandControls.Panel(checkNotNull(VrTrackingMath.panelPose(reach, head)))
        val graph = LevelDependencyGraph(TutorialLevels.all())
        var window = graph.window(0)
        val target = PalmAction.LEVEL_1
        val touch = pointingHand(panel, .004, action = target, layout = window.layout)
        val rowHeight = window.layout.heightMeters * LevelMapWindow.ROW_SPACING
        fun sample(rows: Double, lifted: Boolean = false, ready: Boolean = true): VrHandControls.Frame {
            val hand = shift(touch, panel.pose.up * (-rows * rowHeight) + panel.pose.normal * (if (lifted) .05 else 0.0))
            val disabled = if (window.firstRow == 0) setOf(PalmAction.PREVIOUS_GROUP) else emptySet()
            return controls.update(.025, head, hand, null, panel, window.layout, disabled,
                interactionReady = ready, allowMotion = false, panelHoldDeltaSeconds = .025, allowMapDrag = true,
                detectMenuMotion = true).also {
                assertNull(it.action)
                assertFalse(it.closed)
                window = graph.window(window.firstRow + it.mapDragRows)
            }
        }
        assertEquals(target, sample(0.0, lifted = true).hovered)
        assertEquals(target, sample(0.0).pressed)
        assertEquals(0, sample(.15).mapDragRows)
        assertEquals(1, sample(.8).mapDragRows)
        assertEquals(1, sample(1.85, ready = false).mapDragRows)
        assertEquals(2, window.firstRow)
        assertEquals(0, sample(1.80).mapDragRows)
        assertEquals(-1, sample(1.1).mapDragRows)
        assertEquals(-1, sample(.1).mapDragRows)
        assertEquals(0, window.firstRow)
        sample(0.0, lifted = true)
        assertEquals(target, sample(0.0).pressed)
        assertEquals(0, sample(-.9).mapDragRows)
        assertEquals(1, sample(-.1).mapDragRows)
        sample(-.1, lifted = true)
    }

    @Test fun mapDragsCanStartOnLockedNodesAndInEmptySpaceAndLossCannotBecomeARelease() {
        val panel = VrHandControls.Panel(checkNotNull(VrTrackingMath.panelPose(reach, head)))
        val map = LevelDependencyGraph(TutorialLevels.all()).window(0).layout
        val locked = PalmAction.LEVEL_2
        val aimed = pointingHand(panel, .05, action = locked, layout = map)
        val empty = shift(aimed, panel.pose.right * (.96 - map.buttons[1].let { (it.left + it.right) * .5 }) * map.widthMeters)
        for (open in listOf(aimed, empty)) {
            val controls = VrHandControls()
            fun sample(hand: HandLandmarks?) = controls.update(.025, head, null, hand, panel, map, setOf(locked),
                true, false, .025, allowMapDrag = true, allowPanelDismiss = false)
            assertNull(sample(open).hovered)
            val touch = shift(open, panel.pose.normal * -.046)
            assertNull(sample(touch).pressed)
            val dragged = shift(touch, panel.pose.up * -.075)
            assertEquals(1, sample(dragged).mapDragRows)
            assertNull(sample(null).action)
            assertEquals(0, sample(dragged).mapDragRows)
            val release = sample(open)
            assertEquals(0, release.mapDragRows)
            assertNull(release.action)
        }
    }

    @Test fun oneFingerOwnsADragEvenWhenTheOtherHandPokesTheFooterOrSwipes() {
        val panel = VrHandControls.Panel(head.copy(position = reach))
        val map = LevelDependencyGraph(TutorialLevels.all()).window(0).layout
        val controls = VrHandControls()
        fun point(depth: Double, card: Boolean) = pointingHand(panel, depth, left = card,
            action = if (card) PalmAction.LEVEL_2 else PalmAction.BACK, layout = map)
        fun sample(left: HandLandmarks, right: HandLandmarks) =
            controls.update(.05, head, left, right, panel, map, emptySet(), true, false, .05,
                allowMapDrag = true, detectMenuMotion = true).also { assertNull(it.action); assertFalse(it.closed) }
        sample(point(.05, true), point(.05, false))
        val touch = point(.004, true)
        sample(touch, point(.05, false))
        val drag = shift(touch, panel.pose.up * -.07)
        assertEquals(1, sample(drag, point(.004, false)).mapDragRows)
        val right = openHand(reach, left = false, forwardPalm = true)
        repeat(8) { sample(drag, shift(right, Vec3(.013 * it, 0.0, 0.0))) }
        sample(shift(drag, panel.pose.normal * .05), right)
    }

    @Test fun menuConsumesTheFirstPullAndRequiresARegripEvenAfterNavigationReset() {
        val controls = VrHandControls()
        val panel = VrHandControls.Panel(head.copy(position = reach))
        fun menu(hand: HandLandmarks) = controls.update(.05, head, hand, null, panel, layout,
            emptySet(), true, false, .05, detectMenuMotion = true)
        val palm = openHand(reach + Vec3(-.25, 0.0, 0.0), left = true)
        val grip = fist(palm)
        assertFalse(menu(palm).closed)
        assertFalse(menu(grip).closed)
        assertFalse(menu(shift(grip, Vec3(0.0, 0.0, .006))).closed)
        val close = menu(shift(grip, Vec3(0.0, 0.0, .025)))
        assertTrue(close.closed && close.motionDismissed)
        assertEquals(Vec3.ZERO, close.pullMovement)
        assertFalse(close.pulling)
        controls.resetMotion()
        controls.resetForPage()
        repeat(5) { assertEquals(Vec3.ZERO, update(controls, left = shift(grip, Vec3(0.0, 0.0, .03 * it))).pullMovement) }
        update(controls, left = palm)
        update(controls, left = grip)
        assertTrue(update(controls, left = shift(grip, Vec3(0.0, 0.0, .04))).pulling)
    }

    @Test fun menuAndInGameSettingsConsumeASwipeUntilReleaseButWelcomeAndTrainingDoNot() {
        for (type in 0..3) {
            val controls = VrHandControls()
            val panel = VrHandControls.Panel(head.copy(position = reach))
            val hand = openHand(reach, left = false, forwardPalm = true)
            fun moved(x: Double) = shift(hand, Vec3(x, 0.0, 0.0))
            val spec = if (type == 2) PalmPanelLayout.settings else layout
            fun menu(right: HandLandmarks) = controls.update(.05, head, null, right, panel, spec, emptySet(),
                true, false, .05, allowPanelDismiss = type != 1, fixedDock = type == 2, detectMenuMotion = type != 3)
            repeat(5) { assertFalse(menu(hand).closed) }
            val frame = menu(moved(.04))
            val inGame = type == 0 || type == 2
            assertEquals(inGame, frame.motionDismissed)
            assertEquals(inGame, frame.closed)
            assertFalse(frame.rotation.active)
            if (!inGame) continue
            controls.resetMotion()
            controls.resetForPage()
            repeat(8) { assertFalse(update(controls, right = moved(.04 + .012 * it)).rotation.active) }
            update(controls, right = fist(hand))
            repeat(5) { update(controls, right = hand) }
            assertTrue(update(controls, right = moved(.04)).rotation.active)
        }
    }

    private fun update(
        controls: VrHandControls, view: VrTrackingMath.Pose = head, left: HandLandmarks? = null, right: HandLandmarks? = null,
        ready: Boolean = true, disabled: Set<PalmAction> = emptySet(), allowMotion: Boolean = true,
        panelHoldDeltaSeconds: Double = .05,
    ) = controls.update(.05, view, left, right, null, layout, disabled, ready, allowMotion, panelHoldDeltaSeconds)

    private fun openAfterSummonHold(sample: () -> VrHandControls.Frame): VrHandControls.Frame {
        repeat(30) { assertNull(sample().panel) }
        return sample().also { assertTrue(it.opened) }
    }

    private fun openPanel(controls: VrHandControls, left: Boolean = false): VrHandControls.Panel {
        val palm = openHand(reach, left)
        val opened = openAfterSummonHold {
            if (left) update(controls, left = palm) else update(controls, right = palm)
        }
        val panel = checkNotNull(opened.panel)
        assertEquals(panel, update(controls).panel)
        return panel
    }

    private fun openHand(at: Vec3, left: Boolean, forwardPalm: Boolean = false): HandLandmarks {
        fun finger(base: Vec3, tip: Vec3) = FingerLandmarks(base, base + (tip - base) * .45, tip, base + (tip - base) * .75)
        val hand = HandLandmarks(Vec3.ZERO, Vec3(0.0, .035, 0.0),
            finger(Vec3(-.025, .014, 0.0), Vec3(-.078, .057, 0.0)),
            finger(Vec3(-.026, .065, 0.0), Vec3(-.026, .130, 0.0)),
            finger(Vec3(-.006, .070, 0.0), Vec3(-.006, .145, 0.0)),
            finger(Vec3(.014, .065, 0.0), Vec3(.019, .132, 0.0)),
            finger(Vec3(.032, .052, 0.0), Vec3(.044, .106, 0.0)), Vec3(0.0, 0.0, 1.0))
        // For a right palm toward the wearer (+Z), the upright thumb is on the wearer's right.
        fun rotate(point: Vec3) = Vec3(point.x * (if (left xor forwardPalm) 1 else -1),
            point.y, point.z * (if (forwardPalm) -1 else 1))
        return transform(hand, { at + rotate(it - hand.palm) }, ::rotate)
    }

    private fun fist(hand: HandLandmarks): HandLandmarks {
        val up = Vec3(0.0, 1.0, 0.0)
        val palmNormal = checkNotNull(hand.palmNormal)
        val inward = palmNormal * (1.0 / palmNormal.length())
        fun curl(f: FingerLandmarks) = f.copy(knuckle = f.base + up * .020 + inward * .015,
            distal = f.base + up * .005 + inward * .027, tip = f.base - up * .020 + inward * .015)
        return hand.copy(index = curl(hand.index), middle = curl(hand.middle), ring = curl(hand.ring), little = curl(hand.little))
    }

    private fun pointingHand(panel: VrHandControls.Panel, depth: Double, left: Boolean = true,
                             action: PalmAction = target, layout: PalmPanelSpec = this.layout): HandLandmarks {
        val pose = panel.pose
        val button = layout.buttons.first { it.action == action }
        val x = ((button.left + button.right) / 2 - .5) * layout.widthMeters * panel.scale
        val y = (.5 - (button.top + button.bottom) / 2) * layout.heightMeters * panel.scale
        val tip = pose.position + pose.right * x + pose.up * y + pose.normal * depth
        val open = openHand(Vec3.ZERO, left)
        val curled = fist(open)
        val hand = open.copy(middle = curled.middle, ring = curled.ring, little = curled.little)
        fun orient(v: Vec3) = pose.right * v.x - pose.normal * v.y + pose.up * v.z
        return transform(hand, { tip + orient(it - hand.index.tip) }, ::orient)
    }

    private fun pinch(hand: HandLandmarks, offset: Vec3 = Vec3.ZERO, gap: Double = .018): HandLandmarks {
        val tip = hand.index.tip + offset
        return hand.copy(index = hand.index.copy(tip = tip), thumb = hand.thumb.copy(tip = tip + Vec3(gap, 0.0, 0.0)))
    }

    private fun shift(hand: HandLandmarks, delta: Vec3) = transform(hand, { it + delta }, { it })

    private fun transform(hand: HandLandmarks, point: (Vec3) -> Vec3, vector: (Vec3) -> Vec3): HandLandmarks {
        fun finger(f: FingerLandmarks) = FingerLandmarks(point(f.base), point(f.knuckle), point(f.tip), f.distal?.let(point))
        return HandLandmarks(point(hand.wrist), point(hand.palm), finger(hand.thumb), finger(hand.index),
            finger(hand.middle), finger(hand.ring), finger(hand.little), hand.palmNormal?.let(vector))
    }
}
