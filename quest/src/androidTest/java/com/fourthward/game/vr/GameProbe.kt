package com.fourthward.game.vr

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.fourthward.game.core.TutorialLevels

/** Instrument the real native activity only in the PICO simulator's test APK. */
class GameProbe : Instrumentation() {
    private fun VrGameBridge.read(name:String)=javaClass.getDeclaredField(name).apply { isAccessible=true }.get(this)
    private var mode: String? = null
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        mode = arguments?.getString("mode")
        start()
    }
    override fun onStart() {
        val result=Bundle()
        try {
            check(Build.FINGERPRINT.contains("spaceos_emulator")) { "PICO simulator only" }
            check(targetContext.packageName == "com.fourthward.game.quest")
            if (mode == "legacyRoute") {
                // A synthetic 1.6 all-clear save in the disposable debug emulator only.
                val old = setOf("motion-normal", "motion-oblique", "motion-box", "motion-follow", "motion-drift", "motion-gates")
                val retained = TutorialLevels.all().filter { it.stone == null }.map { it.id }
                check(targetContext.getSharedPreferences("level_progress", 0).edit()
                    .putInt("schema_version", 1)
                    .putStringSet("completed_level_ids", old + retained)
                    .putString("last_level_id", "motion-gates")
                    .putBoolean("last_level_in_lesson", false).commit())
            }
            if (mode in setOf("legacyRoute", "gallery", "puzzles", "areaGallery", "stoneGallery", "voice", "demo", "mapDemo")) {
                uiPreferencesFor(targetContext).edit().putBoolean("opening_pv_watched",true)
                    .putBoolean("has_launched_vr",true).commit()
            }
            val monitor=addMonitor(OpenXrActivity::class.java.name,null,false)
            targetContext.startActivity(Intent(targetContext,OpenXrActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val activity=waitForMonitorWithTimeout(monitor,8000) as OpenXrActivity
            val bridge=activity.getGameBridge()
            Thread.sleep(3000)
            synchronized(bridge) {
                bridge.javaClass.getDeclaredMethod("finishHandSetup").apply { isAccessible=true }.invoke(bridge)
            }
            if (mode == "legacyRoute") {
                result.putString("legacyRoute", PuzzleFlow(bridge).verifyLegacyRoute { name ->
                    sendStatus(1, Bundle().apply { putString("capture", name) })
                    Thread.sleep(2200)
                })
                finish(Activity.RESULT_OK, result)
                return
            }
            if (mode == "voice") {
                result.putString("voice", PuzzleFlow(bridge).verifySpeech())
                finish(Activity.RESULT_OK, result)
                return
            }
            if (mode == "areaGallery") {
                fun capture(name:String) {
                    Thread.sleep(650)
                    sendStatus(1,Bundle().apply { putString("capture",name) })
                    Thread.sleep(2100)
                }
                check(bridge.read("areaPage")?.toString() == "SETUP")
                capture("setup")
                synchronized(bridge) {
                    val page=checkNotNull(bridge.read("areaPage")).javaClass
                    bridge.javaClass.getDeclaredMethod("showAreaPage",page).apply {
                        isAccessible=true
                    }.invoke(bridge,page.enumConstants!!.single { it.toString()=="DRAW" })
                }
                capture("guide")
                // Staged hand-drawn path on the tracked floor for visual verification.
                synchronized(bridge) {
                    val room=bridge.read("room") as RoomContour
                    val eye=(bridge.read("lastHead") as VrTrackingMath.Pose).position
                    for (i in 0..128) {
                        val angle = -1.94 + i * .027
                        val r = 1.37 + .06 * kotlin.math.cos(angle * 4.0)
                        room.add(eye + com.fourthward.game.core.Vec3(
                            r * kotlin.math.sin(angle), -eye.y, -r * kotlin.math.cos(angle)))
                    }
                }
                capture("trace")
                capture("origin")
                result.putString("areaGallery","ok")
                finish(Activity.RESULT_OK,result)
                return
            }
            if (mode == "stoneGallery") {
                PuzzleFlow(bridge).stoneGallery { name ->
                    sendStatus(1, Bundle().apply { putString("capture", name) })
                    Thread.sleep(1900)
                }
                result.putString("stoneGallery", "ok")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (mode == "demo" || mode == "mapDemo") {
                val flow = PuzzleFlow(bridge)
                val recorder: (String) -> Unit = { name ->
                    sendStatus(1, Bundle().apply { putString("record", name) })
                }
                if (mode == "demo") flow.demo(recorder) else flow.mapDemo(recorder)
                result.putString("demo", "ok")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (mode == "puzzles") {
                val run = VrGameBridge(activity, skipStartup = true, restoredOpening = "DONE")
                try {
                    result.putString("puzzles", PuzzleFlow(run).verify())
                } finally { run.close() }
                finish(Activity.RESULT_OK,result)
                return
            }
            if (mode == "gallery") {
                PuzzleFlow(bridge).gallery { name ->
                    sendStatus(1, Bundle().apply { putString("capture", name) })
                    Thread.sleep(2200)
                }
                result.putString("gallery","ok")
                finish(Activity.RESULT_OK,result)
                return
            }
            @Suppress("DEPRECATION")
            val permissions = targetContext.packageManager.getPackageInfo(
                targetContext.packageName, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
            check("com.picovr.permission.SPATIAL_DATA" !in permissions)
            check(bridge.javaClass.methods.none { it.name == "roomScanRequest" || it.name == "roomGeometry" })
            result.putString("flow", AreaFlow(activity).verify())
            finish(Activity.RESULT_OK,result)
        } catch (e:Throwable) {
            result.putString("error",e.stackTraceToString().take(950))
            finish(Activity.RESULT_CANCELED,result)
        }
    }
}
