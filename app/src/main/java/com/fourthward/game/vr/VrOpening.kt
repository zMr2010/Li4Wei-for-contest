package com.fourthward.game.vr

import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.fourthward.game.vr.OpeningSequence.Phase
import java.util.concurrent.atomic.AtomicBoolean

/** Operated by the XR thread. Android's decoder writes directly into the two eyes' shared texture. */
internal class VrOpening(
    private val audio: GameSoundtrack,
    firstVisit: Boolean,
    heroAtLaunch: Boolean,
    restoredPhase: String?,
    private var resumeMs: Int,
    saveFilmPosition: (Int) -> Unit,
    private val markWatched: () -> Unit,
) : AutoCloseable {
    private val sequence = OpeningSequence(firstVisit, restoredPhase, heroAtLaunch)
    private val progress = OpeningProgress(resumeMs, saveFilmPosition)
    private var textureId = 0
    private var decoder: SurfaceTexture? = null
    private var surface: Surface? = null
    private val newFrame = AtomicBoolean()
    private val matrix = FloatArray(16)
    private var failed = false
    private var paused = false
    private var closed = false
    private var frameReady = false
    private var noFrameSeconds = 0.0

    val checkpoint get() = sequence.checkpoint.name
    val positionMs get() = if (surface != null || sequence.phase.voice != null)
        audio.openingPositionMs else resumeMs
    val inCinema get() = sequence.inCinema
    val opacity get() = sequence.opacity
    val sceneFade get() = sequence.sceneFade
    var model: FloatArray? = null
        private set
    val uv get() = matrix.takeIf { frameReady }

    fun recenter() { model = null }

    fun celebrate() {
        if (closed) return
        sequence.celebrate()
        audio.setOpening(sequence.phase.voice)
        Log.i(TAG, "opening=${sequence.phase}")
    }

    fun saveOnPause() {
        if (sequence.phase == Phase.FILM && frameReady) progress.record(positionMs, force = true)
    }

    fun setTexture(id: Int) {
        if (closed) return
        if (decoder != null) {
            saveOnPause()
            resumeMs = audio.openingPositionMs
            audio.setOpening("")
            releaseScreen()
        }
        textureId = id
    }

    fun update(dt: Double, ready: Boolean, head: VrTrackingMath.Pose?) {
        if (closed || sequence.phase == Phase.DONE) return
        val previous = sequence.phase
        val active = ready && head != null
        if (previous != Phase.WAITING && paused != !active) {
            paused = !active
            audio.setOpeningPaused(paused)
            if (paused) {
                saveOnPause()
                recenter()
            }
        }
        if (!active) return
        val status = when {
            failed -> OpeningStatus.ERROR
            previous == Phase.FILM && audio.openingStatus == OpeningStatus.COMPLETED && !frameReady ->
                OpeningStatus.ERROR
            else -> audio.openingStatus
        }
        sequence.tick(dt, true, status)
        val phase = sequence.phase
        if (phase != previous) {
            Log.i(TAG, "opening=$phase from=$previous media=$status")
            when (phase) {
                Phase.FADE -> audio.setOpening("")
                Phase.FILM -> Unit
                Phase.ARRIVAL -> {
                    if (sequence.watched) markWatched()
                    failed = false
                    audio.setOpening(phase.voice, positionMs = if (previous == Phase.FILM) 0 else resumeMs)
                    releaseScreen()
                }
                Phase.RETURN, Phase.HERO_RETURN, Phase.VICTORY -> audio.setOpening(phase.voice, positionMs = resumeMs)
                Phase.DONE -> audio.setOpening(null)
                Phase.WAITING -> Unit
            }
        }
        if (phase != Phase.FILM) return
        try {
            if (model == null) model = OpeningSequence.screen(checkNotNull(head))
            if (decoder == null) {
                check(textureId != 0) { "No external video texture" }
                val stream = SurfaceTexture(textureId)
                decoder = stream
                stream.setOnFrameAvailableListener({ newFrame.set(true) }, Handler(Looper.getMainLooper()))
                surface = Surface(stream)
                audio.setOpening("pv.mp4", surface, resumeMs)
            }
            // Acquire once, before either eye draws. Keep the last image between 24 Hz samples.
            if (newFrame.getAndSet(false)) {
                val stream = checkNotNull(decoder)
                stream.updateTexImage()
                stream.getTransformMatrix(matrix)
                if (!frameReady) Log.i(TAG, "First frame on XR screen")
                frameReady = true
                noFrameSeconds = 0.0
                progress.record(positionMs)
            } else if (audio.openingStatus == OpeningStatus.PLAYING) {
                noFrameSeconds += dt
                check(noFrameSeconds < 5.0) { "Video texture stalled" }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot display film, continuing to the welcome scene", e)
            failed = true
        }
    }

    private fun releaseScreen() {
        surface?.release()
        surface = null
        decoder?.release()
        decoder = null
        model = null
        frameReady = false
        noFrameSeconds = 0.0
        newFrame.set(false)
    }

    override fun close() {
        closed = true
        releaseScreen()
    }

    private companion object {
        const val TAG = "Li4WeiOpening"
    }
}
