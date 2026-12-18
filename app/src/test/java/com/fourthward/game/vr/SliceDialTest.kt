package com.fourthward.game.vr

import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class SliceDialTest {
    private val turned = VrPose(Vec3(-1.0, 1.65, 3.0), Vec3(0.0, 0.0, -1.0),
        Vec3(0.0, 1.0, 0.0), Vec3(1.0, 0.0, 0.0))

    @Test fun dialStaysInwardOfTheOldStripAndAwayFromThePlayersPath() {
        val face = SliceDial.face(turned, false)
        val offset = face.position - turned.position
        val right = offset.dot(turned.right)
        val up = offset.dot(turned.up)
        assertTrue(right < .40 && up < .26)
        assertTrue(right - SliceDial.DIAMETER / 2 > .20 && up - SliceDial.DIAMETER / 2 > .10)
        assertEquals(-1.0, offset.dot(turned.normal), 1e-9)
        assertEquals(face, SliceDial.face(turned, true))
    }

    @Test fun positiveAnglesRunClockwiseWithoutRotatingTheReadingOrMovingThePivot() {
        val face = SliceDial.face(turned, false)
        for ((angle, expected) in listOf(0.0 to face.up, 90.0 to face.right,
                180.0 to face.up * -1.0, -90.0 to face.right * -1.0, 720.0 to face.up)) {
            val needle = SliceDial.needle(face, SliceDial.normalize(angle))
            assertEquals(face.position, needle.position)
            assertEquals(0.0, (expected - needle.up).length(), 1e-9)
            assertEquals(0.0, (needle.right.cross(needle.up) - face.normal).length(), 1e-9)
        }
    }

    @Test fun numericReadingWrapsAtZeroAndRetainsTenths() {
        for ((raw, expected) in listOf(-.01 to "0.0°", 359.96 to "0.0°", 360.0 to "0.0°",
                359.94 to "359.9°", -90.0 to "270.0°", 405.12 to "45.1°", Double.NaN to "0.0°")) {
            assertEquals(expected, SliceDial.reading(SliceDial.normalize(raw)))
        }
    }

    @Test fun neitherEyeLosesTheDialBehindTheRaisedFoldCard() {
        val hud = LookDownHud()
        for (degrees in 19..65) {
            val pitch = Math.toRadians(degrees.toDouble())
            val head = VrPose(Vec3.ZERO, Vec3(1.0, 0.0, 0.0),
                Vec3(0.0, cos(pitch), -sin(pitch)), Vec3(0.0, sin(pitch), cos(pitch)))
            val card = hud.update(VrTrackingMath.Pose(head.position, head.right, head.up, head.normal), .2)!!.forFold().card
            val dial = SliceDial.face(head, true)
            val left = dial.position.dot(head.right) - SliceDial.DIAMETER / 2
            val bottom = dial.position.dot(head.up) - SliceDial.DIAMETER / 2
            val top = bottom + SliceDial.DIAMETER
            for (eye in listOf(-.034, .034)) {
                val xs = mutableListOf<Double>()
                val ys = mutableListOf<Double>()
                for (side in listOf(-1, 1)) {
                    val corner = card.position + card.right * .435 + card.up * (side * .435 *
                        VrHudAtlas.tutorial.height / VrHudAtlas.tutorial.width)
                    val depth = -corner.dot(head.normal)
                    xs.add(eye + (corner.dot(head.right) - eye) / depth)
                    ys.add(corner.dot(head.up) / depth)
                }
                assertTrue("Pitch $degrees eye $eye", xs.max() < left || ys.max() < bottom || ys.min() > top)
            }
        }
    }
}
