package com.fourthward.game.vr

import android.os.SystemClock
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.Vec3

/** A deterministic XR frame stream, isolated from the simulator's actual (cluttered) room.
 * Only the instrumented debug APK can supply this input. */
internal class AreaFlow(activity: OpenXrActivity) {
    private val game = VrGameBridge(activity,skipStartup=true,restoredOpening="DONE")
    private fun read(name:String) = game.javaClass.getDeclaredField(name).apply { isAccessible=true }.get(game)
    private val room = read("room") as RoomContour
    private val pose = floatArrayOf(0f,1.60f,0f,0f,0f,0f,1f,0f,0f,1f,1f)
    private val controls = FloatArray(24)
    private var floorOutline = 0

    private fun frame(hand:FloatArray?=null):VrRenderFrame {
        val result = game.frame(1f/72,pose,null,hand,controls)
        result.boundaryVertices?.let { floorOutline = it.size }
        return result
    }

    private fun dock(): VrTrackingMath.Pose {
        val head = read("lastHead") as VrTrackingMath.Pose
        return (game.javaClass.getDeclaredMethod("frontDock", head.javaClass).apply {
            isAccessible = true
        }.invoke(game, head) as VrHandControls.Panel).pose
    }

    /** Simulate a real fingertip approach / withdrawal, including a tangential component.
     * Every other joint is occluded. Nothing calls the confirm action directly. */
    private fun target(index:Int):Vec3 {
        val ui=read("ui") as VrUiRenderer
        val until=SystemClock.elapsedRealtime()+1500
        do {
            SystemClock.sleep(14)
            frame()
            check(SystemClock.elapsedRealtime()<until) { "Page never became interactive" }
        } while (!ui.interactionReady(read("navigationRevision") as Long))
        val dock=dock()
        val layout=PalmPanelLayout.boundarySetup
        val button=layout.buttons[index]
        return dock.position + dock.right*((button.left+button.right-1)*.5*layout.widthMeters) +
            dock.up*((1-button.top-button.bottom)*.5*layout.heightMeters)
    }

    private fun trigger(index:Int) {
        val hit=target(index)
        controls[1]=1f
        controls[16]=1f
        controls[17]=hit.x.toFloat()
        controls[18]=hit.y.toFloat()
        controls[19]=-.18f
        controls[22]=-1f
        frame()
        controls[5]=2f
        controls[23]=1f
        repeat(4) { frame() }
        controls[23]=0f
        controls[5]=0f
        frame()
        controls.fill(0f)
        frame()
    }

    private fun poke(index:Int) {
        val hit=target(index)
        val dock=dock()
        for (depth in listOf(.064,.038,.018,.005,-.003,.003,.018,.035,.059)) {
            val tip=hit+dock.normal*depth+dock.right*(depth*.48)
            val hand=FloatArray(239) { Float.NaN }
            hand[30]=tip.x.toFloat(); hand[31]=tip.y.toFloat(); hand[32]=tip.z.toFloat()
            SystemClock.sleep(14)
            frame(hand)
        }
        repeat(5) { frame() }
    }

    /** No palm, ring or little finger. Exercise the actual packed-joint bridge,
     * a temporary dropout, completion and the transition back into the game. */
    private fun drawByHand() {
        val eye=Vec3(.0,1.60,.0)
        fun point(angle:Double,down:Boolean) {
            val target=Vec3(.8*kotlin.math.sin(angle),.0,-.8*kotlin.math.cos(angle))
            val finger=eye+(target-eye)*.28
            val data=FloatArray(239) { Float.NaN }
            fun joint(n:Int,p:Vec3) {
                data[n*3]=p.x.toFloat()
                data[n*3+1]=p.y.toFloat()
                data[n*3+2]=p.z.toFloat()
            }
            joint(5,finger+Vec3(if(down) -.017 else -.080,.0,.0))
            joint(7,finger+Vec3(.0,-.065,.0))
            joint(10,finger)
            frame(data)
        }
        repeat(3) { point(.0,false) }
        for (i in 0..120) {
            if (i==30) repeat(8) { frame() }
            point(i*Math.PI/60,true)
            check(room.drawing && !room.ready)
            check(floorOutline>0)
        }
        point(.0,false)
        check(room.ready && read("areaPage")==null)
        check(room.clearance(eye) in .75.. .83)
        check(room.clearance(eye.copy(x=1.1))<.0) { "Out-of-bounds position accepted" }
    }

    private fun drawByController() {
        // Point the right controller at the floor. Let the actual frame path resolve
        // the floor hit, trigger ownership, contour closure and release.
        fun sample(angle: Double, down: Boolean) {
            controls[1] = 1f
            controls[16] = 1f
            controls[18] = 1.2f
            controls[20] = (.6 * kotlin.math.sin(angle)).toFloat()
            controls[21] = -.8f
            controls[22] = (-.6 * kotlin.math.cos(angle)).toFloat()
            controls[23] = if (down) 1f else 0f
            frame()
        }
        repeat(4) { sample(.0, false) }
        for (i in 0..90) sample(i * Math.PI / 45, true)
        check(room.drawing && !room.ready && floorOutline > 0)
        sample(.0, false)
        check(room.ready && read("areaPage") == null)
        check(room.clearance(Vec3.ZERO) in .86.. .92)
        controls.fill(0f)
    }

    fun verify(): String {
        try {
            game.setResumed(true)
            game.setXrFocused(true)
            game.javaClass.getDeclaredMethod("finishHandSetup").apply { isAccessible=true }.invoke(game)
            repeat(30) { frame() }
            check(read("areaPage")?.toString() == "SETUP" && !room.ready && floorOutline == 0)
            pose[10] = 0f
            poke(0)
            check(!room.drawing) { "Drew without passthrough" }
            pose[10] = 1f
            pose[9] = 0f
            poke(0)
            check(!room.drawing) { "Drew without floor" }
            pose[9] = 1f
            poke(0)
            check(room.drawing && !room.ready) { "Finger did not start manual drawing" }
            drawByHand()
            val fixed = room.clearance(Vec3.ZERO)
            pose[0] = .45f
            frame()
            check(fixed == room.clearance(Vec3.ZERO))
            pose[0] = 1.89f
            check(frame().calibrationPreview && read("wasOutside") == true)
            pose[0] = .0f
            frame()
            check(read("wasOutside") == false)
            game.setXrFocused(false)
            frame()
            game.setXrFocused(true)
            frame()
            check(room.ready && room.clearance(Vec3.ZERO) == fixed) { "Lost manual outline after pause" }
            game.playAreaSpaceChanged(null)
            check(!room.ready && read("areaPage")?.toString() == "SETUP")
            repeat(30) { frame() }
            trigger(0)
            check(room.drawing && !room.ready) { "Controller did not start drawing" }
            drawByController()
            return "manual=only hand=partial+dropout controller=draw passthrough+floor=required outside=paused focus=preserved recenter=reset"
        } finally { game.close() }
    }
}
