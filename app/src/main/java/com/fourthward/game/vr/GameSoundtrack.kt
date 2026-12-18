package com.fourthward.game.vr

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

enum class OpeningStatus { IDLE, PREPARING, PLAYING, PAUSED, COMPLETED, ERROR }

/** A single XR session owns both music and lesson audio focus. Prepare local assets off the render thread. */
class GameSoundtrack(context: Context, skipStartup: Boolean, private val allowSpeech: (Boolean) -> Unit) : AutoCloseable {
    private val assets = context.applicationContext.assets
    private val audio = context.getSystemService(AudioManager::class.java)
    private val thread = HandlerThread("Li4WeiMusic").apply { start() }
    private val handler = Handler(thread.looper)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private var request: AudioFocusRequest? = null
    private val closed = AtomicBoolean(false)
    @Volatile private var requestedActive = false
    private var hasFocus = false
    private var active = false
    private var speaking = false
    private var loaded = false
    private var intro: MediaPlayer? = null
    private var loop: MediaPlayer? = null
    @Volatile var startupPlayed = skipStartup
        private set
    @Volatile var openingStatus = OpeningStatus.IDLE
        private set
    @Volatile var openingPositionMs = 0
        private set
    @Volatile private var openingGeneration = 0L
    @Volatile private var openingPaused = false
    @Volatile private var openingRequested = false
    private var opening: Opening? = null
    private val openingHeld get() = openingRequested || opening != null

    /** The bridge owns the Surface. An empty clip holds silence during fades, null restores music. */
    @Synchronized
    fun setOpening(clip: String?, surface: Surface? = null, positionMs: Int = 0) {
        if (closed.get()) return
        val generation = ++openingGeneration
        val start = if (clip.isNullOrEmpty()) 0 else positionMs.coerceAtLeast(0)
        openingRequested = clip != null
        if (clip != null) startupPlayed = true
        openingPositionMs = start
        openingStatus = if (clip.isNullOrEmpty()) OpeningStatus.IDLE else OpeningStatus.PREPARING
        handler.post {
            if (closed.get() || generation != openingGeneration) return@post
            opening?.release()
            opening = if (clip.isNullOrEmpty()) null else Opening(generation, clip)
            updatePlayback()
            opening?.prepare(surface, start)
        }
    }

    fun setOpeningPaused(paused: Boolean) {
        if (closed.get() || paused == openingPaused) return
        openingPaused = paused
        handler.post { opening?.run() }
    }

    // Serialize the generation check and publication with setOpening. Never hold this lock for I/O.
    @Synchronized
    private fun publishOpening(generation: Long, status: OpeningStatus, position: Int) {
        if (closed.get() || generation != openingGeneration) return
        openingPositionMs = position
        openingStatus = status
    }

    /** All media operations, callbacks and progress checks run on the soundtrack looper. */
    private inner class Opening(private val generation: Long, private val clip: String) : Runnable {
        private var player: MediaPlayer? = null
        private var ready = false
        private var rendered = clip != "pv.mp4"
        private var duration = 0
        private var deadline = 0L

        private fun current() = !closed.get() && generation == openingGeneration && opening === this

        fun prepare(surface: Surface?, position: Int) {
            if (!current()) return
            try {
                val media = MediaPlayer()
                player = media
                media.setAudioAttributes(attributes)
                if (clip == "pv.mp4") {
                    require(surface?.isValid == true) { "Missing video surface" }
                    media.setSurface(surface)
                    media.setOnInfoListener { _, what, _ ->
                        if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) rendered = true
                        false
                    }
                }
                media.setOnErrorListener { failed, what, extra ->
                    if (player === failed) fail("Media error $what/$extra")
                    true
                }
                media.setOnCompletionListener { if (player === it) finish(OpeningStatus.COMPLETED) }
                media.setOnPreparedListener {
                    if (!current() || player !== it) return@setOnPreparedListener
                    try {
                        duration = media.duration
                        if (duration > 0 && position >= duration) {
                            finish(OpeningStatus.COMPLETED)
                        } else if (position > 0) {
                            media.setOnSeekCompleteListener {
                                if (!current() || player !== it) return@setOnSeekCompleteListener
                                ready = true
                                run()
                            }
                            media.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST)
                        } else {
                            ready = true
                            run()
                        }
                    } catch (error: Exception) {
                        fail("Cannot restore playback", error)
                    }
                }
                assets.openFd("opening/$clip").use { file ->
                    media.setDataSource(file.fileDescriptor, file.startOffset, file.length)
                }
                media.prepareAsync()
                run()
            } catch (error: Exception) {
                fail("Cannot prepare", error)
            }
        }

        override fun run() {
            val media = player ?: return
            val previous = openingStatus
            if (!current()) return
            handler.removeCallbacks(this)
            val activeSession = requestedActive && !openingPaused
            val next = when {
                !ready -> OpeningStatus.PREPARING
                !activeSession || !hasFocus -> OpeningStatus.PAUSED
                else -> OpeningStatus.PLAYING
            }
            try {
                if (next != previous) {
                    if (previous == OpeningStatus.PLAYING) media.pause()
                    if (next == OpeningStatus.PLAYING) media.start()
                }
                val position = if (ready) media.currentPosition.coerceAtLeast(0) else openingPositionMs
                val now = SystemClock.uptimeMillis()
                // Only intentional XR pauses suspend the watchdog. Audio focus can be denied forever.
                if (!activeSession) deadline = 0L
                else if (deadline == 0L || previous != next || (rendered && position > openingPositionMs)) {
                    deadline = now + OPENING_TIMEOUT_MS
                } else if (now >= deadline) {
                    fail("Timed out in $next (focus=$hasFocus, rendered=$rendered)")
                    return
                }
                publishOpening(generation, next, position)
                if (activeSession) handler.postDelayed(this, 300L)
            } catch (error: Exception) {
                fail("Cannot update playback", error)
            }
        }

        private fun fail(reason: String, error: Exception? = null) {
            if (!current()) return
            Log.w(TAG, "$clip: $reason", error)
            finish(OpeningStatus.ERROR)
        }

        private fun finish(status: OpeningStatus) {
            if (!current()) return
            release()
            val position = if (status == OpeningStatus.COMPLETED && duration > 0) duration else openingPositionMs
            publishOpening(generation, status, position)
        }

        fun release() {
            handler.removeCallbacks(this)
            player?.release()
            player = null
        }
    }

    fun setActive(value: Boolean) {
        if (closed.get()) return
        requestedActive = value
        handler.post {
            if (closed.get()) return@post
            if (active != requestedActive) {
                active = requestedActive
                if (active) {
                    acquireFocus()
                } else {
                    request?.let { audio?.abandonAudioFocusRequest(it) }
                    request = null
                    hasFocus = false
                }
            }
            updatePlayback()
        }
    }

    fun setSpeaking(value: Boolean) {
        if (closed.get()) return
        handler.post {
            speaking = value
            updateLoopVolume()
        }
    }

    private fun acquireFocus() {
        val manager = audio
        if (manager == null) {
            hasFocus = true
            return
        }
        lateinit var current: AudioFocusRequest
        current = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change ->
                if (!closed.get() && request === current) {
                    hasFocus = change == AudioManager.AUDIOFOCUS_GAIN
                    updatePlayback()
                }
            }, handler)
            .build()
        request = current
        hasFocus = try {
            manager.requestAudioFocus(current) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not request audio focus", error)
            request = null
            false
        }
    }

    private fun prepare(path: String): MediaPlayer? {
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(attributes)
            assets.openFd("music/$path").use { file ->
                player.setDataSource(file.fileDescriptor, file.startOffset, file.length)
            }
            player.prepare()
            player.setOnErrorListener { failed, what, extra ->
                Log.w(TAG, "$path playback error $what/$extra")
                if (intro === failed || loop === failed) {
                    discard(failed)
                    updatePlayback()
                }
                true
            }
            return player
        } catch (error: Exception) {
            player.release()
            Log.w(TAG, "Could not prepare $path", error)
            return null
        }
    }

    private fun discard(player: MediaPlayer) {
        if (intro === player) intro = null
        if (loop === player) loop = null
        player.setOnErrorListener(null)
        player.setOnCompletionListener(null)
        player.release()
    }

    private fun load() {
        loaded = true
        loop = prepare("section_loop.ogg")?.apply { isLooping = true }
        updateLoopVolume()
        if (startupPlayed) return
        intro = prepare("Li4Wei_intro.wav")?.apply {
            setVolume(STARTUP_GAIN, STARTUP_GAIN)
            setOnCompletionListener { finished ->
                if (intro === finished) {
                    // The 24-bit PCM call and Vorbis loop need independent Android audio output tracks.
                    discard(finished)
                    Log.i(TAG, "Startup complete")
                    updatePlayback()
                }
            }
        }
    }

    private fun updatePlayback() {
        if (active && hasFocus && !loaded && !closed.get() && !openingHeld) load()
        if (openingHeld) {
            allowSpeech(false)
            intro?.let(::discard)
            loop?.let { if (it.isPlaying) it.pause() }
            opening?.run()
            return
        }
        // Preparing a file can span a focus change or teardown request on another thread.
        val playing = requestedActive && hasFocus && !closed.get()
        if (playing) {
            val player = intro ?: loop
            if (player != null && !player.isPlaying) {
                try {
                    player.start()
                } catch (error: IllegalStateException) {
                    Log.w(TAG, "Cannot start music clip", error)
                    discard(player)
                    updatePlayback()
                    return
                }
                if (player === intro) startupPlayed = true
                Log.i(TAG, if (player === intro) "Playing startup" else "Playing instrumental loop")
            }
        } else {
            intro?.let { if (it.isPlaying) it.pause() }
            loop?.let { if (it.isPlaying) it.pause() }
        }
        allowSpeech(playing && intro == null)
    }

    private fun updateLoopVolume() {
        val gain = if (speaking) MUSIC_UNDER_VOICE else MUSIC_GAIN
        loop?.setVolume(gain, gain)
    }

    @Synchronized
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        requestedActive = false
        ++openingGeneration
        openingRequested = false
        openingPositionMs = 0
        openingStatus = OpeningStatus.IDLE
        handler.post {
            opening?.release()
            opening = null
            intro?.let(::discard)
            loop?.let(::discard)
            request?.let { audio?.abandonAudioFocusRequest(it) }
            request = null
            thread.quitSafely()
        }
    }

    private companion object {
        const val TAG = "Li4WeiMusic"
        const val STARTUP_GAIN = 0.64f
        // Lower the instrumental loop by 3 dB both between lines and under speech.
        const val MUSIC_GAIN = 0.453f
        const val MUSIC_UNDER_VOICE = 0.156f
        const val OPENING_TIMEOUT_MS = 8_000L
    }
}
