package com.fourthward.game.vr

import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class FoldFocusTest {
    private fun head(pitch:Int,roll:Int=0,yaw:Int=0):VrPose {
        val a=Math.toRadians(pitch.toDouble())
        val b=Math.toRadians(yaw.toDouble())
        val t=Math.toRadians(roll.toDouble())
        val right=Vec3(cos(b),.0,sin(b))
        val n=Vec3(-sin(b)*cos(a),sin(a),cos(b)*cos(a))
        val up=n.cross(right)
        return VrPose(Vec3(-1.8,1.62,3.4),right*cos(t)+up*sin(t),up*cos(t)-right*sin(t),n)
    }

    @Test fun focusedMapAlwaysOnActualViewingRayAndAtLeastThirtyPercentLarger() {
        for(p in 18..89 step 3) for(r in -30..30 step 10) for(y in -180..180 step 45) {
            val h=head(p,r,y)
            val m=FoldMapPanel.placement(h)
            val d=m.pose.position-h.position
            assertEquals(.0,d.dot(h.right),1e-6)
            assertEquals(.0,d.dot(h.up),1e-6)
            assertEquals(-1.0,d.dot(h.normal),1e-6)
            assertTrue(m.width>=.49*1.30)
        }
    }

    @Test fun levelMapAtLeastOneQuarterCloserInBothAngularAndProjectedDistance() {
        val old=Math.toRadians(18.5)
        val distance=hypot(sin(old),.07)/cos(old)
        val h=head(0)
        val m=FoldMapPanel.placement(h)
        val d=m.pose.position-h.position
        val new=hypot(d.dot(h.right),d.dot(h.up))/-d.dot(h.normal)
        assertTrue("Old "+distance+" new "+new,new/distance<=.75 && atan(new)/atan(distance)<=.75)
        assertEquals(.49,m.width,.0001)
    }

    @Test fun focusIsContinuousMonotonicAndDoesNotRequireRollOrAController() {
        var last=0.0
        for(degrees in -45..90) {
            val m=FoldMapPanel.placement(head(degrees))
            assertTrue(m.focus>=last && m.focus-last<.19)
            if(degrees<=9) {
                assertEquals(.70,m.opacity,1e-6)
                assertTrue(m.softness>0)
                assertEquals(.49,m.width,.0001)
            }
            if(degrees>=18) {
                assertEquals(1.0,m.opacity,1e-6)
                assertEquals(.0,m.softness,1e-6)
            }
            last=m.focus
        }
    }

    @Test fun fingertipCanWithdrawFromAStationaryKeyWhileTheReadingRayKeepsFollowingTheEyes() {
        val hold = FoldButtonHold()
        fun at(pitch: Int): VrLowerHud {
            val h = head(pitch)
            return FoldMapPanel.readingHud(h, VrLowerHud(h, h, 1.0))
        }
        val original = at(22)
        hold.aim(original, true)
        assertEquals(original.button, hold.update(at(23), .014)!!.button)
        assertEquals(at(23).card, hold.update(at(23), .014)!!.card)
        assertEquals(at(23).button, hold.update(at(23), .18)!!.button)
        hold.aim(original, true)
        assertEquals(at(36).button, hold.update(at(36), .014)!!.button)
        hold.aim(original, true)
        assertNull(hold.update(null, .014))
        assertEquals(at(23).button, hold.update(at(23), .014)!!.button)
    }

    @Test fun nativeFloatQuaternionsSettleAtExactReadAndRestStops() {
        for (angle in listOf(9, 18)) {
            val a = Math.toRadians(-angle / 2.0)
            val h = checkNotNull(VrTrackingMath.head(floatArrayOf(0f, 1.6f, 0f, sin(a).toFloat(), 0f, 0f, cos(a).toFloat())))
            val map = FoldMapPanel.placement(VrPose(h.position, h.right, h.up, h.normal))
            if (angle == 18) {
                assertEquals(0.0, map.softness, 0.0)
                assertNotNull(LookDownHud().update(h, .12)?.buttonDock())
            } else assertEquals(0.0, map.focus, 0.0)
        }
    }
}
