package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.PalmPoke
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class LookDownHudTest {
    private val hud = LookDownHud()

    private fun head(downDegrees: Double, yawDegrees: Double = 0.0): VrTrackingMath.Pose {
        val pitch = Math.toRadians(-downDegrees) / 2
        val yaw = Math.toRadians(yawDegrees) / 2
        return VrTrackingMath.head(floatArrayOf(0f, 1.65f, 0f,
            (sin(pitch) * cos(yaw)).toFloat(), (cos(pitch) * sin(yaw)).toFloat(),
            (-sin(pitch) * sin(yaw)).toFloat(), (cos(pitch) * cos(yaw)).toFloat()))!!
    }

    @Test fun aDeliberateGlanceRevealsTheHudAndLookingAheadImmediatelyClearsIt() {
        for (degrees in listOf(-35.0, 0.0, 12.0, 17.9)) assertNull(hud.update(head(degrees), .1))
        val entering = hud.update(head(18.1), .025)!!
        assertTrue(entering.opacity in .01.. .2)
        assertNull(entering.buttonDock())
        assertNotNull(hud.update(head(20.0), .1)!!.buttonDock())
        val retreating = hud.update(head(15.0), .01)!!
        assertTrue(retreating.opacity in .4.. .6)
        assertNull(retreating.buttonDock())
        assertNotNull(hud.update(head(18.1), .01)!!.buttonDock())
        assertNull(hud.update(head(11.9), .01))
        assertNull(hud.update(head(16.0), .1))
        hud.update(head(35.0), .1)
        assertNull(hud.update(head(0.0), .01))
    }

    @Test fun interruptionsClearBothTheAngleLatchAndTouchReadiness() {
        repeat(3) { hud.update(head(25.0), .05) }
        assertNull(hud.update(null, .01))
        assertNull(hud.update(head(17.0), .05))
        assertNull(hud.update(head(22.0), .01)!!.buttonDock())
    }

    @Test fun tutorialIgnoresFloorSweepsAndRevealsOnlyAfterOneContinuousGlance() {
        val walk = FourthwardGame()
        val down = head(25.0)
        for (interruption in listOf(head(17.0), null, head(0.0))) {
            repeat(5) { assertNull(hud.update(down, .05, walk)) }
            assertNull(hud.update(interruption, .01, walk))
        }
        repeat(5) { assertNull(hud.update(down, .05, walk)) }
        val entering = hud.update(down, .05, walk)!!
        assertTrue(entering.opacity in .01.. .15)
        assertNull(entering.buttonDock())
        val ready = hud.update(down, .1, walk)!!
        assertNotNull(ready.buttonDock())
        assertFalse(ready.compactTutorial)
        assertNull(hud.update(head(11.9), .01, walk))
        assertNull(hud.update(down, .1, walk))
        assertNotNull(hud.update(down, .12)!!.forFold().buttonDock())
    }

    private fun reveal(game: FourthwardGame, down: VrTrackingMath.Pose,
                       space: VrTrackingMath.LevelSpace = VrTrackingMath.levelSpace(down)): VrLowerHud {
        repeat(8) { hud.update(down, .05, game, space) }
        return hud.update(down, .05, game, space)!!
    }

    @Test fun bothEyesSeeTheBannerOnTheWalkAndAfterEnteringTheThirdLessonThroughTheOtherSlice() {
        val levels = TutorialLevels.all()
        for (index in listOf(0, 2)) for (height in listOf(1.45, 1.65, 1.85)) {
            for (distance in listOf(.70, .90, 1.0, 1.10, 1.20, 1.45)) {
                val game = FourthwardGame(listOf(levels[index]))
                game.restartLevel(Vec3(0.0, height, 0.0))
                val space = VrTrackingMath.levelSpace(head(0.0, 80.0))
                if (index == 2) {
                    assertTrue(game.rotate(Math.PI / 2))
                    assertFalse(game.movePlanar(Vec3(1.2, 0.0, 0.0)).blocked)
                    assertTrue(game.rotate(-Math.PI / 2))
                }
                assertFalse(game.movePlanar(Vec3(0.0, 0.0, game.level.goal.center.w + distance)).blocked)
                if (index == 2) {
                    hud.reset()
                    assertFalse(reveal(game, head(33.0, 80.0), space).compactTutorial)
                    assertTrue(game.rotate(Math.PI / 2))
                    assertFalse(game.movePlanar(Vec3(-1.2, 0.0, 0.0)).blocked)
                }
                assertFalse(game.completed)
                val center = game.frame.local(game.level.goal.center)
                assertEquals(-distance, center.z, 1e-6)
                for (yaw in listOf(80.0, 70.0, 60.0)) {
                    hud.reset()
                    val down = head(33.0, yaw).copy(position = Vec3(0.0, height, 0.0))
                    val view = reveal(game, down, space)
                    assertTrue(view.compactTutorial)
                    val dock = view.buttonDock()!!.pose
                    val layout = LookDownHud.buttonLayout(view.compactTutorial)
                    for (eye in listOf(-.036, .036)) {
                        val origin = down.position + down.right * eye
                        // Project the entire bounding box of VrSceneBuilder.addGoalAnnotation's banner.
                        val xs = mutableListOf<Double>()
                        for (x in listOf(.018, .338)) for (y in listOf(.848, 1.148)) for (z in listOf(-.009, .009)) {
                            val ray = space.trackingPosition(center + Vec3(x, y, z)) - origin
                            val t = (dock.position - origin).dot(dock.normal) / ray.dot(dock.normal)
                            xs += VrTrackingMath.pointer(origin + ray * t, dock, layout.widthMeters, layout.heightMeters).x
                        }
                        assertTrue("Banner at $distance, yaw $yaw, eye $eye", xs.min() > 1.0 || xs.max() < 0.0)
                    }
                }
            }
        }
    }

    @Test fun movingIntoRangeKeepsAnAimedTargetStableThenOffersTheSameActionOnTheSmallerButton() {
        val game = FourthwardGame()
        val down = head(33.0)
        val far = reveal(game, down)
        assertFalse(far.compactTutorial)
        game.movePlanar(Vec3(0.0, 0.0, -1.4))
        repeat(8) {
            hud.holdButton(true)
            val leaned = head(31.0, 4.0).copy(position = down.position + Vec3(.05, 0.0, -.06))
            assertEquals(far.button, hud.update(leaned, .05, game)!!.button)
        }
        val near = reveal(game, down)
        assertTrue(near.compactTutorial)
        assertEquals(.55, (near.button.position - down.position).length(), 1e-6)
        val button = VrGuideButton(false, false, null, compactTutorial = true)
        assertEquals("三维教程", button.label)
        assertEquals("收起教程", button.copy(open = true).label)
        assertEquals(PalmPanelLayout.tutorialButton.heightMeters, button.layout.heightMeters, 1e-9)
        assertEquals(.11, button.layout.widthMeters, 1e-9)
        for (yaw in 1..27) {
            val turned = hud.update(head(33.0, yaw.toDouble()), .016, game)!!
            assertEquals(near.button, turned.button)
            assertNotNull(turned.buttonDock())
        }
        assertTutorialHit(near, button)
        val away = reveal(game, head(33.0, 170.0), VrTrackingMath.levelSpace(down))
        assertFalse(away.compactTutorial)
        assertTutorialHit(away, button.copy(compactTutorial = false))
    }

    @Test fun turningToReadTheShortLabelThenSidesteppingDoesNotLeaveItInFrontOfTheFlag() {
        val game = FourthwardGame(listOf(TutorialLevels.all()[1]))
        val down = head(33.0)
        val space = VrTrackingMath.levelSpace(down)
        assertFalse(reveal(game, down, space).compactTutorial)
        assertTrue(game.rotate(Math.PI / 2))
        game.movePlanar(Vec3(1.8, 0.0, -.2))
        val first = reveal(game, down, space)
        assertTrue(first.compactTutorial)
        val turned = head(33.0, 27.0)
        assertEquals(first.button, hud.update(turned, .05, game, space)!!.button)
        game.movePlanar(Vec3(.69, 0.0, 0.0))
        val fading = hud.update(turned, .06, game, space)!!
        assertEquals(first.button, fading.button)
        assertNull(fading.buttonDock())
        val moved = reveal(game, turned, space)
        assertTrue(moved.compactTutorial)
        assertNotNull(moved.buttonDock())
        assertTrue((first.button.position - moved.button.position).length() > .20)
    }

    @Test fun walkingAndTurningCarryThePanelButPitchAndRollDoNotMoveItOutOfReach() {
        val base = hud.update(head(20.0), .1)!!
        val deeper = head(48.0)
        val tilted = deeper.copy(right = deeper.up, up = deeper.right * -1.0)
        val follow = hud.update(tilted, .1)!!
        assertEquals(base.button, follow.button)
        assertEquals(base.card, follow.card)
        val travel = Vec3(1.5, -.3, -2.0)
        val moved = hud.update(tilted.copy(position = tilted.position + travel), .1)!!
        for ((before, after) in listOf(base.button to moved.button, base.card to moved.card)) {
            assertEquals(0.0, (after.position - before.position - travel).length(), 1e-6)
        }
        val turned = head(30.0, 90.0)
        val view = hud.update(turned, .1)!!
        for (pose in listOf(view.button, view.card)) {
            val toEyes = turned.position - pose.position
            assertTrue(toEyes.x > 0.0 && toEyes.y > 0.0)
            assertEquals(0.0, toEyes.z, 1e-6)
            assertEquals(toEyes.length(), toEyes.dot(pose.normal), 1e-6)
            assertEquals(0.0, pose.right.y, 1e-6)
        }
        assertEquals(.55, (turned.position - view.button.position).length(), 1e-6)
        assertEquals(view.button.normal, view.card.normal)
        assertEquals(view.button, hud.update(head(90.0, 0.0), .1)!!.button)
    }

    @Test fun subtitlesKeepTheirOriginalPositionInForwardViewAndClearTheCardWhenLookingDown() {
        for (degrees in listOf(-30.0, 0.0, 8.0, 18.1, 24.0, 33.0, 45.0)) {
            val head = head(degrees, 45.0)
            val caption = LookDownHud.captionPose(VrPose(head.position, head.right, head.up, head.normal))
            val offset = caption.position - head.position
            val lower = hud.update(head, .1)
            if (degrees < 10.0) {
                assertNull(lower)
                assertEquals(-.275, offset.dot(head.up), 1e-6)
                assertEquals(-1.35, offset.dot(head.normal), 1e-6)
            } else {
                val bottom = offset - caption.up * (.88 * 56 / 640 / 2)
                val top = lower!!.card.position - head.position + lower.card.up * (.87 * 184 / 640 / 2)
                assertTrue(bottom.y / bottom.length() > top.y / top.length())
            }
        }
    }

    @Test fun fingertipAndControllerHitTheDrawnButtonOnlyWhileItIsVisible() {
        val down = head(30.0, 45.0)
        hud.update(down, .08)
        val view = hud.update(down, .08)!!
        assertTutorialHit(view, VrGuideButton(false, false, null))
    }

    private fun assertTutorialHit(view: VrLowerHud, button: VrGuideButton) {
        val layout = button.layout
        val dock = view.buttonDock()!!
        val tip = VrTrackingMath.pointer(view.button.position, dock.pose, layout.widthMeters, layout.heightMeters)
        assertEquals(PalmAction.SHOW_TUTORIAL, layout.hitTest(tip.x, tip.y))
        assertEquals(0.0, tip.depthMeters, 1e-9)
        val poke = PalmPoke()
        fun finger(depth: Double): PalmAction? {
            val at = view.button.position + view.button.normal * depth
            val sample = VrTrackingMath.pointer(at, dock.pose, layout.widthMeters, layout.heightMeters)
            return poke.update(sample.x, sample.y, sample.depthMeters, true, .016, layout).action
        }
        assertNull(finger(.05))
        assertNull(finger(.02))
        assertNull(finger(.005))
        assertNull(finger(.0))
        assertEquals(PalmAction.SHOW_TUTORIAL, finger(.04))
        val ray = ControllerPanelPointer()
        val packet = FloatArray(24)
        val origin = view.button.position + view.button.normal * .3
        val direction = view.button.normal * -1.0
        packet[16] = 1f
        listOf(origin.x, origin.y, origin.z, direction.x, direction.y, direction.z).forEachIndexed { i, n ->
            packet[17 + i] = n.toFloat()
        }
        assertEquals(PalmAction.SHOW_TUTORIAL, ray.update(packet, dock, layout, emptySet(), true).hover)
        packet[5] = 2f
        packet[23] = 1f
        assertEquals(PalmAction.SHOW_TUTORIAL, ray.update(packet, dock, layout, emptySet(), true).click)
        packet[5] = 0f
        packet[23] = 0f
        ray.update(packet, dock, layout, emptySet(), true)
        packet[5] = 2f
        packet[23] = 1f
        val hidden = hud.update(head(0.0), .01)
        val miss = ray.update(packet, hidden?.buttonDock(), layout, emptySet(), true)
        assertNull(miss.click)
        assertFalse(miss.consumesTrigger)
    }

    @Test fun mapMovesCloserToTheCenterWithoutShrinkingItsText() {
        for ((pitch, maxLeft, width) in listOf(Triple(0.0, 12.25, .49), Triple(33.0, .0, .69))) {
            val h = head(pitch, 45.0)
            val map = FoldMapPanel.placement(VrPose(h.position, h.right, h.up, h.normal))
            val ray = map.pose.position - h.position
            val left = Math.toDegrees(kotlin.math.atan2(-ray.dot(h.right), -ray.dot(h.normal)))
            assertTrue("Map center too far left at pitch $pitch: $left", left <= maxLeft + 1e-5)
            assertEquals(width, map.width, 1e-6)
        }
    }

    @Test fun mapTracksTheHeadAndEntersTheCentralFieldForBothEyes() {
        for (yaw in listOf(0.0, -45.0, 178.0, 90.0)) for (down in listOf(-15.0, 0.0, 18.0, 33.0, 85.0)) {
            val tracked = head(down, yaw)
            val level = VrPose(tracked.position, tracked.right, tracked.up, tracked.normal)
            val roll = level.copy(right = level.up, up = level.right * -1.0)
            for (pose in listOf(level, roll)) {
                val map = FoldMapPanel.placement(pose)
                val travel = Vec3(1.5, -.3, -2.0)
                val moved = FoldMapPanel.placement(pose.copy(position = pose.position + travel))
                assertEquals(0.0, (moved.pose.position - map.pose.position - travel).length(), 1e-6)
                assertEquals(0.0, (map.pose.right.cross(map.pose.up) - map.pose.normal).length(), 1e-6)
                assertEquals(1.0, map.pose.normal.dot(pose.position - map.pose.position), 1e-6)
                assertEquals(1.5, map.width / map.height, 1e-6)
                for (side in listOf(-.5, .5)) {
                    val edge = map.pose.position + map.pose.right * (side * map.width)
                    for (eye in listOf(-.036, .036)) {
                        val ray = edge - pose.position - pose.right * eye
                        val left = Math.toDegrees(kotlin.math.atan2(-ray.dot(pose.right), -ray.dot(pose.normal)))
                        // The relaxed map may cross centre slightly. Both edges of the
                        // focused plan straddle the line of sight at reading scale.
                        val visible = if (down <= 0.0) -8.0..30.0 else -22.0..22.0
                        assertTrue("Map edge $left at pitch $down", left in visible)
                    }
                }
            }
        }
    }

    @Test fun lookingDownAndRollingLeavesRoomForTheCardActionsMapAndDialInBothEyes() {
        for (down in 18..67) for (roll in -25..25 step 5) {
            val level = head(down.toDouble(), 45.0)
            val r = Math.toRadians(roll.toDouble())
            val h = level.copy(right = level.right * cos(r) + level.up * sin(r),
                up = level.up * cos(r) - level.right * sin(r))
            val pose = VrPose(h.position, h.right, h.up, h.normal)
            val map = FoldMapPanel.placement(pose)
            val dial = FoldMapPanel.dial(pose)
            val view = FoldMapPanel.readingHud(pose, hud.update(h, .12)!!.forFold())
            for (eye in listOf(-.036, .036)) {
                val origin = h.position + h.right * eye
                fun extent(pose: VrPose, width: Double, height: Double): List<Pair<Double,Double>> =
                    listOf(-.5, .5).flatMap { x -> listOf(-.5, .5).map { y ->
                        val d = pose.position + pose.right * (x * width) + pose.up * (y * height) - origin
                        val z = -d.dot(h.normal)
                        d.dot(level.right) / z to d.dot(level.up) / z
                    } }
                val plan = extent(map.pose, map.width, map.height)
                val clock = extent(dial, SliceDial.DIAMETER, SliceDial.DIAMETER)
                assertTrue("Map overlaps compass at $down, $roll", plan.maxOf { it.first } < clock.minOf { it.first })
                val card = extent(view.card, .87, .87 * 184 / 640)
                val actions = extent(view.button, .30, .30 * 88 / 360)
                assertTrue(actions.maxOf { it.second } < plan.minOf { it.second })
                assertTrue(card.minOf { it.second } > plan.maxOf { it.second })
                for (target in listOf(card, actions)) {
                    assertTrue("Map overlaps at $down, roll $roll, eye $eye",
                        target.minOf { it.first } > plan.maxOf { it.first } ||
                        target.minOf { it.second } > plan.maxOf { it.second } ||
                        target.maxOf { it.second } < plan.minOf { it.second })
                    assertTrue("Dial overlaps at $down, roll $roll, eye $eye",
                        target.maxOf { it.first } < clock.minOf { it.first } ||
                        target.maxOf { it.second } < clock.minOf { it.second } ||
                        target.minOf { it.second } > clock.maxOf { it.second })
                }
            }
        }
    }

    @Test fun foldMapStaysInReachWithOrWithoutAPortAndCannotTriggerTheSwitch() {
        val view = hud.update(head(33.0, 45.0), .12)!!.forFold()
        val dock = view.buttonDock()!!
        assertNull(view.copy(opacity = .79).buttonDock())
        for (port in listOf(null, "A", "BC")) {
            val button = VrGuideButton(false, false, null, port, fold = true)
            val layout = button.layout
            assertEquals("地图", button.mapLabel)
            assertEquals("收起地图", button.copy(open = true).mapLabel)
            assertSame(layout, button.copy(open = true).layout)
            assertNull(layout.hitTest(.5, .5))
            assertEquals(PalmAction.TOGGLE_REFERENCE, layout.hitTest(.235, .5))
            assertEquals(if (port == null) null else PalmAction.SHOW_TUTORIAL, layout.hitTest(.765, .5))
            for (rect in layout.buttons) {
                val tip = view.button.position + view.button.right * (((rect.left + rect.right) / 2 - .5) * layout.widthMeters)
                val origin = tip + view.button.normal * .20
                val dir = view.button.normal * -1.0
                val packet = FloatArray(24)
                packet[16] = 1f
                listOf(origin.x, origin.y, origin.z, dir.x, dir.y, dir.z).forEachIndexed { i, x ->
                    packet[17 + i] = x.toFloat()
                }
                val ray = ControllerPanelPointer()
                assertEquals(rect.action, ray.update(packet, dock, layout, emptySet(), true).hover)
                packet[5] = 2f
                packet[23] = 1f
                val down = ray.update(packet, dock, layout, emptySet(), true)
                assertEquals(rect.action, down.click)
                assertTrue(down.consumesTrigger)
                assertNull(ray.update(packet, dock, layout, emptySet(), true).click)
            }
        }
    }
}
