package com.fourthward.game.vr

import com.fourthward.game.core.*
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class MovementGuideTest {
    private val forward = Vec3(0.0, 0.0, -1.0)
    private val head = VrTrackingMath.Pose(Vec3(0.0, 1.6, 0.0), Vec3(1.0, 0.0, 0.0),
        Vec3(0.0, 1.0, 0.0), forward * -1.0)
    private fun game(id: String) = FourthwardGame(listOf(TutorialLevels.all().single { it.id == id }))

    @Test fun eitherSideAndEitherTurnGiveRecoveryNotCongratulations() {
        for (x in listOf(-4.0, -3.8, 3.8, 4.0)) for (sign in listOf(-1, 1)) {
            val g = game("around")
            val tutorial = InLevelTutorial(g)
            assertFalse(g.movePlanar(Vec3(x, 0.0, 0.0)).blocked)
            assertFalse(g.movePlanar(Vec3(0.0, 0.0, -4.2)).blocked)
            g.rotate(sign * PI / 2)
            assertTrue(g.sections().isEmpty() && g.visibleSpheres().isEmpty())
            val spoken = (0..30).mapNotNull { frame ->
                tutorial.update(.1, forward, head, null, if (frame == 0) sign * PI / 2 else 0.0, true)
            }
            assertEquals(listOf(TutorialCue.EMPTY_SLICE), spoken)
            val label = tutorial.caption(spoken.single(), false)!!
            assertTrue(label, "走约" in label && "掌握" !in label)
            val down = Vec3(0.0, -sin(Math.toRadians(33.0)), -cos(Math.toRadians(33.0)))
            repeat(6) { tutorial.update(.1, down, head, null, 0.0, true) }
            assertEquals(label, tutorial.caption(spoken.single(), true))
            assertEquals(label.substringAfter('\n'), tutorial.caption(null, true))
            assertTrue("1.2 米" in label)
            assertFalse(tutorial.finish())
            g.resetAngle()
            tutorial.update(.1, forward, head, null, -sign * PI / 2, false)
            assertTrue(tutorial.obsolete(TutorialCue.EMPTY_SLICE))
        }
    }

    @Test fun recoverFromMiddleEdgesOutsideAndBehindWithBothRotationDirections() {
        val starts = listOf(0.0 to 0.0, 2.85 to -1.4, -2.85 to -1.4,
            3.8 to -4.2, -3.8 to -4.2, 4.0 to -6.9, -4.0 to -6.9, .3 to -.5)
        val angles = listOf(0, 4, -34, 45, -90, 90, 176, 269)
        for ((x, z) in starts) for (angle in angles) for (tracked in listOf(false, true)) {
            val g = game("around")
            assertFalse(g.movePlanar(Vec3(x, 0.0, 0.0)).blocked)
            assertFalse(g.movePlanar(Vec3(0.0, 0.0, z)).blocked)
            g.rotate(Math.toRadians(angle.toDouble()))
            follow(g, "x=$x w=$z angle=$angle tracked=$tracked", tracked)
        }
    }

    /** Replay what can actually be read, including rounded distances and head-relative directions. */
    @Test fun roundedCaptionsBringAPlayerOutsideEitherSideBackToTheFlag() {
        for (x in listOf(-3.8, 3.8)) for (angle in listOf(-90, 90)) for (heading in listOf(0, 90, 180, 270)) {
            val g = game("around")
            g.movePlanar(Vec3(x, 0.0, 0.0))
            g.movePlanar(Vec3(0.0, 0.0, -4.2))
            g.rotate(Math.toRadians(angle.toDouble()))
            var yaw = heading
            val path = mutableListOf<String>()
            for (i in 0 until 40) {
                val radians = Math.toRadians(yaw.toDouble())
                val facing = Vec3(sin(radians), 0.0, -cos(radians))
                val step = MovementGuide.next(g) ?: break
                val text = step.text(facing, g.frame.angleRadians).substringAfter(" · ")
                path.add(text)
                when {
                    text.startsWith("把切片") -> {
                        val target = text.substringAfter("转到 ").removeSuffix("°").toDouble()
                        val turn = Math.IEEEremainder(target - g.rotationDegrees, 360.0)
                        assertTrue(path.toString(), g.rotate(Math.toRadians(turn)))
                    }
                    "转身" in text -> yaw += 180
                    "转头" in text -> yaw += if ("右" in text) 90 else -90
                    else -> {
                        val distance = if ("一小步" in text) .2 else text.substringAfter("约 ").substringBefore(" 米").toDouble()
                        val offset = when (text.substringAfter("向").substringBefore("走")) {
                            "左" -> -90
                            "左前" -> -45
                            "前" -> 0
                            "右前" -> 45
                            "右" -> 90
                            else -> error(text)
                        }
                        val direction = Math.toRadians((yaw + offset).toDouble())
                        val delta = Vec3(sin(direction), 0.0, -cos(direction)) * distance
                        assertFalse(path.toString(), g.movePlanar(delta).blocked)
                    }
                }
            }
            assertTrue("x=$x angle=$angle heading=$heading $path", g.completed)
        }
    }

    @Test fun walkingFirstOrOvershootingDoesNotForceTheOriginalNinetyDegrees() {
        for (id in listOf("walk", "turn")) for (angle in listOf(45, 90, -90, 180)) {
            val g = game(id)
            g.movePlanar(Vec3(.8, 0.0, -1.6))
            g.rotate(Math.toRadians(angle.toDouble()))
            follow(g, "$id $angle")
        }
    }

    private fun follow(g: FourthwardGame, label: String, tracked: Boolean = false) {
        if (tracked) assertFalse(g.updateTrackedHead(g.trackedHead).blocked)
        for (i in 0 until 250) {
            val step = MovementGuide.next(g) ?: break
            val where = "$label ${g.playerFootWorld()} $step"
            if (step.turn != 0.0) {
                // The second replay deliberately stops two degrees short of each large turn.
                val turn = if (tracked && abs(step.turn) in .06.. .14)
                    step.turn - sign(step.turn) * Math.toRadians(2.0) else step.turn.coerceIn(-.14, .14)
                assertTrue(where, g.rotate(turn))
            } else {
                val delta = Vec3(step.side, 0.0, step.depth)
                assertTrue(where, delta.length() > 0.0)
                val increment = delta * min(1.0, .12 / delta.length())
                val move = if (tracked) g.updateTrackedHead(g.trackedHead + increment) else g.movePlanar(increment)
                assertFalse(where, move.blocked)
            }
        }
        assertTrue(label, g.completed)
        assertNull(MovementGuide.next(g))
    }

    @Test fun facingAwayAsksForAHeadTurnNotBlindBackwardsMotion() {
        val g = game("walk")
        val step = checkNotNull(MovementGuide.next(g))
        assertTrue("转身" in step.text(forward * -1.0, 0.0))
        assertTrue("向前" in step.text(forward, 0.0))
        assertTrue("向左" in step.text(Vec3(1.0,0.0,0.0), 0.0))
        assertTrue("向右" in step.text(Vec3(-1.0,0.0,0.0), 0.0))
    }

    @Test fun controllerAndKeyboardDoNotGetHandInstructions() {
        for (id in listOf("walk", "turn")) {
            val g = game(id)
            val tutorial = InLevelTutorial(g)
            val cues = (0..24).mapNotNull {
                tutorial.update(.1, if (it < 10) forward else Vec3(1.0,0.0,0.0),
                    head, null, 0.0, true, hands = it > 15)
            }
            assertEquals(listOf(if (id == "walk") TutorialCue.WALK_DIRECT else TutorialCue.TURN_CONTROLS), cues)
        }
    }
}
