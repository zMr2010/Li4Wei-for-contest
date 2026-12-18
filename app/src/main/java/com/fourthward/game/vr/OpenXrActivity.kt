package com.fourthward.game.vr

import android.app.NativeActivity
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.annotation.Keep

@Keep
class OpenXrActivity : NativeActivity() {
    private lateinit var bridge: VrGameBridge
    @Volatile private var restarting = false
    override fun onCreate(savedInstanceState: Bundle?) {
        val afterReset = savedInstanceState?.getBoolean(USER_DATA_CLEARED) == true
        val state = savedInstanceState.takeUnless { afterReset }
        val guideSkippable = state?.takeIf { it.containsKey(GUIDE_SKIPPABLE) }?.getBoolean(GUIDE_SKIPPABLE)
        bridge = VrGameBridge(
            this, state?.getBoolean(STARTUP_PLAYED) == true, guideSkippable,
            state?.getString(OPENING_PHASE), state?.getInt(OPENING_POSITION) ?: 0,
        )
        super.onCreate(state)
        if (afterReset) Log.i(RESET_TAG, "fresh startup after reset")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (checkSelfPermission(PICO_HAND_TRACKING) != PackageManager.PERMISSION_GRANTED &&
            declares(PICO_HAND_TRACKING)
        ) {
            requestPermissions(arrayOf(PICO_HAND_TRACKING), 41)
        }
    }

    // Both vendors' permissions are declared in the release APK. Only PICO defines this one.
    @Suppress("DEPRECATION")
    private fun declares(permission:String): Boolean {
        try {
            packageManager.getPermissionInfo(permission, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return false
        }
        return permission in packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty()
    }

    @Keep
    fun getGameBridge(): VrGameBridge = bridge

    /** Called by the XR thread with the bridge lock held. Never wait for the UI thread
     * here. NativeActivity tears down the JNI bridge and OpenXR session on recreation. */
    internal fun clearUserDataAndRestart(): Boolean {
        if (restarting) return true
        val cleared = try {
            LevelProgressStore(this).clearUserData(uiPreferencesFor(this))
        } catch (_: RuntimeException) {
            false
        }
        if (!cleared) {
            Log.e(RESET_TAG, "user data reset failed")
            return false
        }
        restarting = true
        bridge.setResumed(false)
        Log.i(RESET_TAG, "user data cleared; recreating OpenXR")
        runOnUiThread {
            if (!isFinishing && !isDestroyed) recreate()
        }
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        bridge.setFocused(hasFocus)
    }

    override fun onPause() {
        bridge.setResumed(false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (!restarting) bridge.setResumed(true)
    }

    override fun onDestroy() {
        bridge.close()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (restarting) {
            outState.putBoolean(USER_DATA_CLEARED, true)
            return
        }
        outState.putBoolean(STARTUP_PLAYED, bridge.startupPlayed)
        outState.putBoolean(GUIDE_SKIPPABLE, bridge.startupGuideSkippable)
        val (phase, positionMs) = bridge.openingCheckpoint()
        outState.putString(OPENING_PHASE, phase)
        outState.putInt(OPENING_POSITION, positionMs)
    }

    private companion object {
        const val RESET_TAG = "FourthwardXR/Reset"
        const val USER_DATA_CLEARED = "user_data_cleared"
        const val PICO_HAND_TRACKING = "com.picovr.permission.HAND_TRACKING"
        const val STARTUP_PLAYED = "music_startup_played"
        const val OPENING_PHASE = "opening_phase"
        const val OPENING_POSITION = "opening_position_ms"
        const val GUIDE_SKIPPABLE = "startup_guide_skippable"
    }
}
