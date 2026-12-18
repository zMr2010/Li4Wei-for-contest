package com.fourthward.game.vr

import android.os.SystemClock
import com.fourthward.game.core.FoldWorld
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.LevelCatalog
import com.fourthward.game.core.LevelMapWindow
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.Vec3
import com.fourthward.game.core.Passage
import com.fourthward.game.core.PalmAction
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sign

/** Called only from the fingerprint-guarded simulator instrumentation, never from a game APK. */
internal class PuzzleFlow(private val bridge: VrGameBridge) {
    private fun field(name: String) = bridge.javaClass.getDeclaredField(name).apply { isAccessible = true }
    private fun get(name: String) = field(name).get(bridge)
    private fun call(name: String, vararg args: Any?) {
        val method = bridge.javaClass.declaredMethods.single { it.name == name && it.parameterCount == args.size }
        method.isAccessible = true
        method.invoke(bridge, *args)
    }

    private val levels = TutorialLevels.all()
    private val game = get("game") as FourthwardGame

    private fun calibrate() = synchronized(bridge) {
        val room = get("room") as RoomContour
        val p = (get("lastHead") as VrTrackingMath.Pose).position.copy(y = 0.0)
        room.begin(0.0)
        for ((x, z) in listOf(-4 to -4, 4 to -4, 4 to 4, -4 to 4, -4 to -4)) {
            room.add(p + Vec3(x.toDouble(), 0.0, z.toDouble()))
        }
        check(room.finish(p))
        call("showAreaPage", null)
        field("handSetup").set(bridge, null)
    }

    fun verifyLegacyRoute(capture: (String) -> Unit): String {
        calibrate()
        SystemClock.sleep(1200)
        val catalog = LevelCatalog(levels)
        synchronized(bridge) {
            check(get("firstVisit") == false && bridge.startupGuideSkippable)
            check(game.progress.completedCount == 13 && !game.progress.allCompleted)
            check(game.level.id == "stone-flank" && !game.progress.isCompleted(game.levelIndex))
            check(game.progress.isUnlocked(game.levelIndex))
            val route = get("mapWindow") as LevelMapWindow
            val visible = route.nodes.map { catalog.levelCode(it.index) }
            check(visible.filter { it.startsWith("3-") } == listOf("3-1"))
            check("2-4" in visible && "2-Ω" in visible)
            check((get("home") as HomeNavigation).label(catalog.levelCode(game.levelIndex)) == "继续 3-1")
        }
        capture("resume")
        synchronized(bridge) { call("startFromHome") }
        SystemClock.sleep(900)
        synchronized(bridge) {
            check(game.level.id == "stone-flank" && game.stoneRun?.pushes == 0)
            check(get("mapExpanded") == true && get("mapPage")?.toString() == "HIDDEN")
            check(game.progress.completedCount == 13 && !game.completed)
        }
        capture("entry")
        return "1.6.0 old all-clear -> 13/14, resume 3-1, stone gate open and unsolved"
    }

    private fun prepare() = synchronized(bridge) {
        calibrate()
        // Unlock the prerequisites in the simulator, leaving the gate and the last fold unsolved.
        val catalog = LevelCatalog(levels)
        for (i in catalog.tutorialIndices) if (levels[i].stone == null) game.progress.recordCompletion(i)
        for (i in levels.indices.filter { levels[it].fold != null }.dropLast(1)) game.progress.recordCompletion(i)
    }

    private fun load(code: String) = synchronized(bridge) {
        val catalog = LevelCatalog(levels)
        check(game.selectLevel(levels.indices.single { catalog.levelCode(it) == code }))
        call("enterLevel", false)
    }

    private fun walk(x: Double, z: Double) = synchronized(bridge) {
        val motion = game.movePlanar(Vec3(x, .0, z))
        check(!motion.blocked || game.stoneRun?.slide != null) { "Blocked at ${game.playerFootWorld()}" }
    }

    private fun turn(by: Double) = synchronized(bridge) {
        check(game.rotate(Math.toRadians(by)) && !game.lastMotionBlocked)
    }

    /** The real XR loop and Android decoder must agree on the current spoken instruction. */
    fun verifySpeech(): String {
        prepare()
        val voice = get("narration") as LessonNarration
        fun expect(state: LessonNarration.Status, vararg clips: String) {
            val until = SystemClock.elapsedRealtime() + 6500
            while (voice.status != state || clips.isNotEmpty() && voice.currentStepId !in clips) {
                check(SystemClock.elapsedRealtime() < until) {
                    "Expected $state ${clips.toList()}, got ${voice.status} ${voice.currentStepId} ${voice.errorMessage}"
                }
                SystemClock.sleep(25)
            }
        }
        fun playing(vararg names: String) = expect(LessonNarration.Status.PLAYING, *names)
        load("3-1")
        val enter = "stone_flank_enter"
        playing(enter)
        SystemClock.sleep(300)
        synchronized(bridge) { call("toggleLevelMap") }
        SystemClock.sleep(220)
        check(voice.currentStepId == enter && voice.status == LessonNarration.Status.PLAYING)
        synchronized(bridge) { call("showLevelList", true) }
        expect(LessonNarration.Status.PAUSED, enter)
        SystemClock.sleep(350)
        synchronized(bridge) { call("showLevelList", false) }
        playing(enter)
        expect(LessonNarration.Status.COMPLETED, enter)
        SystemClock.sleep(450)
        check(voice.status == LessonNarration.Status.COMPLETED)
        walk(.0, -3.2)
        playing("stone_turn_hand", "stone_turn_stick")
        turn(90.0)
        playing("stone_side")
        synchronized(bridge) { field("debugVisible").set(bridge, true) }
        expect(LessonNarration.Status.PAUSED, "stone_side")
        synchronized(bridge) { call("execute", PalmAction.TOGGLE_REFERENCE) }
        playing("stone_flank_clue")
        check(get("debugVisible") == false && game.hintTier == 1)
        synchronized(bridge) { call("requestHint") }
        playing("stone_hint_right_walk")
        synchronized(bridge) { call("requestHint") }
        playing("stone_light_right_walk")
        synchronized(bridge) { call("requestHint") }
        expect(LessonNarration.Status.IDLE)
        check(game.hintTier == 0)
        synchronized(bridge) { call("retryLevel") }
        playing(enter)
        // Close after walking to a *new* junction while explicit advice was active.
        // The old turn lesson must not start in place of the cancelled voice.
        synchronized(bridge) { call("requestHint") }
        playing("stone_flank_clue")
        walk(.0, -3.2)
        synchronized(bridge) { call("requestHint") }
        playing("stone_hint_y")
        synchronized(bridge) { call("requestHint") }
        playing("stone_light_y")
        synchronized(bridge) { call("requestHint") }
        SystemClock.sleep(550)
        check(voice.status == LessonNarration.Status.IDLE) {
            "Closing hints started ${voice.currentStepId} at the new junction"
        }
        turn(90.0)
        playing("stone_side")
        load("2-4")
        SystemClock.sleep(300)
        load("3-1")
        playing(enter)
        return "real MediaPlayer: enter, map, pause, resume, end, turn, side, menu clue, direction, lights, stop, retry, switch"
    }

    fun stoneGallery(capture: (String) -> Unit) {
        prepare()
        load("3-1")
        SystemClock.sleep(800)
        capture("intro")
        capture("actions")
        capture("glance")
        capture("read")
        walk(.0, -3.2)
        turn(90.0)
        capture("passage")
        walk(3.2, .0)
        walk(.0, -3.2)
        capture("flank")
        walk(-1.84, .0)
        SystemClock.sleep(1200)
        check(game.stoneRun!!.pushes == 1)
        capture("pushed")
        load("3-1")
        SystemClock.sleep(500)
        synchronized(bridge) { call("requestHint") }
        capture("clue")
        synchronized(bridge) { call("execute", PalmAction.TOGGLE_THEME) }
        try {
            capture("otherTheme")
        } finally {
            synchronized(bridge) { call("execute", PalmAction.TOGGLE_THEME) }
        }
        synchronized(bridge) { call("requestHint") }
        capture("direction")
        synchronized(bridge) { call("requestHint") }
        capture("trail")
        synchronized(bridge) { call("requestHint") }
        check(game.hintTier == 0 && game.stoneRun!!.pushes == 0)
    }

    fun gallery(capture: (String) -> Unit) {
        prepare()
        fun show(code: String, name: String) {
            load(code)
            SystemClock.sleep(550)
            capture(name)
        }
        show("1-1", "first")
        show("1-2", "turn")
        show("1-3", "study")
        show("1-4", "portal")
        show("1-5", "field")
        show("1-6", "beacon")
        show("2-1", "second")
        capture("sphereRead")
        show("2-2", "slice")
        turn(45.0)
        capture("cubeRead")
        show("2-3", "path")
        turn(90.0)
        capture("pairRead")
        show("2-4", "fold4")
        show("2-5", "fold5")
        show("2-6", "fold6")
        show("2-Ω", "fold")
        show("3-1", "gate")
        walk(.0, -3.2)
        turn(90.0)
        capture("cross")
        walk(3.2, .0)
        walk(.0, -3.2)
        capture("side")
        walk(-2.0, .0)
        check(game.stoneRun!!.pushes == 1)
        SystemClock.sleep(1100)
        capture("open")
        walk(-game.playerFootWorld().y, .0)
        turn(-90.0)
        walk(.0, -2.95)
        capture("flag")
        load("2-Ω")
        SystemClock.sleep(800)
        capture("omega")
        capture("reading")
        synchronized(bridge) { approachLamp() }
        capture("lamp")
    }

    /** Inspect the two layers and ask for the first clue without completing the puzzle. */
    fun mapDemo(record: (String) -> Unit) {
        prepare()
        SystemClock.sleep(6000)
        record("map")
        SystemClock.sleep(650)
        load("3-1")
        SystemClock.sleep(3950)
        synchronized(bridge) { call("toggleLevelMap") }
        SystemClock.sleep(4000)
        synchronized(bridge) { call("toggleLevelMap") }
        SystemClock.sleep(400)
        interpolate(2750) { walk(.0, -3.2 * it) }
        SystemClock.sleep(2650)
        interpolate(1900) { turn(it * 90) }
        SystemClock.sleep(4350)
        SystemClock.sleep(2250)
        synchronized(bridge) { call("requestHint") }
        SystemClock.sleep(4500)
        check(game.hintTier == 1 && game.stoneRun!!.pushes == 0 && !game.completed)
    }

    /** Timed movement drives the real game in the simulator. */
    fun demo(record: (String) -> Unit) {
        prepare()
        load("3-1")
        SystemClock.sleep(950)
        record("walk")
        SystemClock.sleep(1800)
        fun travel(x: Double, z: Double, ms: Long) = interpolate(ms) { fraction ->
            walk(x * fraction, z * fraction)
        }
        travel(.0, -3.2, 2200L)
        interpolate(1700L) { turn(it * 90) }
        SystemClock.sleep(1300)
        travel(3.2, .0, 2200L)
        travel(.0, -3.2, 2200L)
        SystemClock.sleep(1700)
        travel(-1.84, .0, 1300L)
        SystemClock.sleep(1250)
        check(game.stoneRun!!.pushes == 1 && game.stoneRun!!.slide == null)
        travel(-game.playerFootWorld().y, .0, 1150L)
        interpolate(1700L) { turn(it * -90) }
        travel(.0, -3.2, 2200L)
        SystemClock.sleep(1450)
        travel(2.55, .0, 1700L)
        check(game.completed)
        SystemClock.sleep(2500)
    }

    private fun interpolate(ms: Long, step: (Double) -> Unit) {
        val start = SystemClock.elapsedRealtime()
        var fraction = .0
        while (fraction < 1.0) {
            SystemClock.sleep(13)
            val current = ((SystemClock.elapsedRealtime() - start).toDouble() / ms).coerceAtMost(1.0)
            step(current - fraction)
            fraction = current
        }
    }

    private fun approachLamp() {
        check(game.movePlanar(Vec3(0.0, 0.0, -FoldWorld.SPACING)).changed)
        check(game.activeFoldPort == "AB")
    }

    private val pose = floatArrayOf(0f, 1.60f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 1f)
    private var frameSeconds = 1f / 72
    private val controls = FloatArray(24)
    private fun frame(left: FloatArray? = null, right: FloatArray? = null): FloatArray {
        val r = bridge.frame(frameSeconds, pose, left, right, controls)
        r.uiBitmap?.recycle()
        r.hudBitmap?.recycle()
        return r.uiQuads
    }

    // Populate all 26 native OpenXR joints. Rotate the hand around the fingertip,
    // independently of the path by which the fingertip arrives at the panel.
    private fun hand(dock: VrPose, tip: Vec3, left: Boolean, degrees: Int): FloatArray {
        val data = FloatArray(239) { Float.NaN }
        val angle = Math.toRadians(degrees.toDouble())
        val along = dock.up * kotlin.math.sin(angle) - dock.normal * kotlin.math.cos(angle)
        val across = dock.right * (if (left) 1.0 else -1.0)
        val wrist = tip + across * .026 - along * .130
        fun put(j: Int, x: Double, y: Double) {
            val p = wrist + across * x + along * y
            data[j*3] = p.x.toFloat()
            data[j*3+1] = p.y.toFloat()
            data[j*3+2] = p.z.toFloat()
        }
        fun finger(i: Int, x: Double, y: Double, endX: Double, endY: Double) {
            if (i > 2) put(i-1, x*.5, y*.5)
            for ((k, t) in listOf(.0, .45, .75, 1.0).withIndex()) {
                put(i+k, x+(endX-x)*t, y+(endY-y)*t)
            }
        }
        put(0, .0, .035)
        put(1, .0, .0)
        finger(2, -.025, .014, -.078, .057)
        finger(7, -.026, .065, -.026, .130)
        finger(12, -.006, .070, -.006, .145)
        finger(17, .014, .065, .019, .132)
        finger(22, .032, .052, .044, .106)
        return data
    }

    private fun click(key: Pair<VrPose, Vec3>) {
        val (dock, hit) = key
        val origin = hit + dock.normal * .25
        val aim = dock.normal * -1.0
        controls[1] = 1f
        controls[16] = 1f
        for ((i, v) in listOf(origin.x, origin.y, origin.z, aim.x, aim.y, aim.z).withIndex()) {
            controls[17+i] = v.toFloat()
        }
        frame()
        controls[5] = 2f
        controls[23] = 1f
        repeat(4) { frame() }
        controls[5] = 0f
        controls[23] = 0f
        frame()
        controls.fill(0f)
        frame()
    }

    private fun pitch(degrees: Double, roll: Double = 0.0) {
        val a = Math.toRadians(-degrees * .5)
        val b = Math.toRadians(roll * .5)
        pose[3] = (kotlin.math.sin(a) * kotlin.math.cos(b)).toFloat()
        pose[4] = (-kotlin.math.sin(a) * kotlin.math.sin(b)).toFloat()
        pose[5] = (kotlin.math.cos(a) * kotlin.math.sin(b)).toFloat()
        pose[6] = (kotlin.math.cos(a) * kotlin.math.cos(b)).toFloat()
    }

    /** Hit the position emitted to GL, so mismatches with the hand surface fail this test. */
    private fun quad(width: Double): List<Float> {
        val quads = frame().toList().chunked(21)
        return checkNotNull(quads.singleOrNull {
            val measured = kotlin.math.sqrt((0..2).sumOf { i -> it[i].toDouble() * it[i] })
            kotlin.math.abs(measured - width) < .0001
        }) { "Missing quad width $width in ${game.level.id} (quads=${quads.size}, pitch=${pose[3]})" }
    }

    private fun foldKey(flip: Boolean = false): Pair<VrPose, Vec3> {
        val q = quad(.30)
        fun vector(i: Int) = Vec3(q[i].toDouble(), q[i+1].toDouble(), q[i+2].toDouble())
        val right = vector(0)
        val up = vector(4)
        val panel = VrPose(vector(12), right * (1 / right.length()), up * (1 / up.length()), vector(8))
        return panel to panel.position + right * (if (flip) .265 else -.265)
    }

    /** Project the actual GL corners from each eye. A centre-only test can miss stereo overlap. */
    private fun verifyReadingSpace() {
        fun List<Float>.axis(i: Int) = Vec3(this[i].toDouble(), this[i+1].toDouble(), this[i+2].toDouble())
        for (down in listOf(18.0, 30.0, 65.0)) for (roll in listOf(-30.0, 0.0, 30.0)) {
            pitch(down, roll)
            repeat(14) { frame() }
            val h = checkNotNull(VrTrackingMath.head(pose))
            val map = quad(.69)
            val card = quad(.87)
            val buttons = quad(.30)
            val dial = quad(SliceDial.DIAMETER)
            val right = map.axis(0) * (1 / map.axis(0).length())
            val up = map.axis(4) * (1 / map.axis(4).length())
            check((map.axis(12) - h.position + h.normal).length() < .0001)
            for (offset in listOf(-.040, -.032, .032, .040)) {
                val eye = h.position + h.right * offset
                fun extent(q: List<Float>, axis: Vec3): ClosedFloatingPointRange<Double> {
                    val pts = listOf(-.5, .5).flatMap { x -> listOf(-.5, .5).map { y ->
                        val d = q.axis(12) + q.axis(0) * x + q.axis(4) * y - eye
                        d.dot(axis) / -d.dot(h.normal)
                    } }
                    return pts.min()..pts.max()
                }
                val body = extent(map, up)
                check(extent(card, up).start > body.endInclusive) { "Card over map at $down $roll $offset" }
                check(extent(buttons, up).endInclusive < body.start) { "Keys over map at $down $roll $offset" }
                check(extent(dial, right).start > extent(map, right).endInclusive) { "Dial over map" }
            }
        }
        pitch(22.0)
        repeat(14) { frame() }
    }

    private fun verifyMap(code: String) {
        pitch(0.0)
        load(code)
        // The old menu uses monotonic time for its exit, independent of simulation dt.
        repeat(22) { SystemClock.sleep(14); frame() }
        pitch(24.0)
        repeat(14) { frame() }
        check(get("mapExpanded") == true) { "Map must start open in $code" }
        quad(.69)
        click(foldKey())
        check(get("mapExpanded") == false)
        repeat(15) { frame() }
        click(foldKey())
        check(get("mapExpanded") == true)
        for (degrees in listOf(0.0, 9.0, 13.5, 18.0, 24.0, 42.0, 65.0, 22.0)) {
            pitch(degrees)
            repeat(12) { frame() }
            val head = checkNotNull(VrTrackingMath.head(pose))
            val reading = FoldMapPanel.placement(VrPose(head.position, head.right, head.up, head.normal))
            val q = quad(reading.width)
            val center = Vec3(q[12].toDouble(), q[13].toDouble(), q[14].toDouble())
            if (degrees >= 18.0) {
                check((center - head.position + head.normal).length() < .0001)
                check(q[11] == 0f && q[20] == 1f) { "pitch=$degrees soft=${q[11]} opacity=${q[20]} y=${head.normal.y}" }
            } else check(q[11] < 0f && q[20] < 1f)
        }
        verifyReadingSpace()
        if (game.stoneRun != null) {
            val before = game.playerFootWorld()
            val forward = game.frame
            val (bar, lead) = foldKey(flip = true)
            click(bar to bar.position)
            check(game.hintTier == 0 && get("mapExpanded") == true)
            click(bar to lead)
            check(game.hintTier == 1 && get("mapExpanded") == true)
            fun touch(rightKey: Boolean) {
                val (dock, hit) = foldKey(flip = rightKey)
                for (distance in listOf(.068, .042, .021, .007, -.005, .009, .022, .040, .07)) {
                    SystemClock.sleep(14)
                    frame(left = hand(dock, hit + dock.normal * distance, true, 52))
                }
                repeat(3) { frame() }
            }
            touch(true)
            check(game.hintTier == 2 && get("mapExpanded") == true) { "Hint button did not advance" }
            click(foldKey(flip = true))
            check(game.hintTier == 3 && get("mapExpanded") == true)
            click(foldKey(flip = true))
            check(game.hintTier == 0 && get("mapExpanded") == true)
            touch(false)
            check(get("mapExpanded") == false && game.hintTier == 0) { "Hand did not close map" }
            check(before == game.playerFootWorld() && forward == game.frame)
            check(game.stoneRun!!.pushes == 0 && !game.completed)
            pitch(0.0)
            return
        }
        approachLamp()
        repeat(12) { frame() }
        val (bar, flip) = foldKey(flip = true)
        click(bar to bar.position)
        check(get("mapExpanded") == true && game.foldRun?.flips == 0)
        click(bar to flip)
        check(get("mapExpanded") == true && game.foldRun?.flips == 1)
        val (dock, hit) = foldKey()
        for ((i, delta) in listOf(.065, .04, .02, .008, .002, -.004, .007, .025, .04, .07).withIndex()) {
            if (i >= 4) pitch(23.0)
            SystemClock.sleep(14)
            frame(left = hand(dock, hit + dock.normal * delta, true, 52))
        }
        check(get("mapExpanded") == false) { "Close did not survive a small nod" }
        check(game.foldRun?.flips == 1)
        pitch(0.0)
    }

    /** Use actual stick samples through the native frame path. No pose edits, direct moves,
     * shortcuts to the flag, or assumptions that a menu lets the simulation keep running. */
    private fun verifyWalking(): String {
        val path = "FYFyFX"
        val timings = mutableListOf<Long>()
        fun input(d: Double, rate: Double) = (sign(d) * (.18 + .82 * (abs(d) / rate).coerceAtMost(1.0))).toFloat()
        frameSeconds = .05f
        controls.fill(0f)
        controls[0] = 1f
        controls[1] = 1f
        var paused = false
        load("3-1")
        repeat(8) { frame() }
        val run = checkNotNull(game.stoneRun)
        for (mark in path) {
            val d = Passage.entries.first { it.mark == mark }
            val target = game.playerFootWorld() + d.unit * 3.2
            var n = 0
            if (d.axis != 2) {
                while (true) {
                    val angle = Math.IEEEremainder(d.axis * PI * .5 - game.frame.angleRadians, PI * 2)
                    if (abs(angle) < .00001) break
                    check(++n < 50) { "turn stalled ${game.level.id} ${game.rotationDegrees}" }
                    controls[4] = input(angle, .05)
                    val started = System.nanoTime()
                    frame()
                    timings.add(System.nanoTime() - started)
                }
                controls[4] = 0f
            }
            n = 0
            while (!game.completed) {
                val left = (target - game.playerFootWorld()).dot(d.unit)
                if (left < .00001) break
                check(++n < 90) { "movement stalled ${game.level.id} $mark ${game.playerFootWorld()} -> $target" }
                controls[2] = input(left * d.unit.dot(game.frame.right), .075)
                controls[3] = input(-left * d.unit.w, .075)
                frame()
                if (!paused && run.slide != null) {
                    val before = run.slide
                    controls[2] = 0f
                    controls[3] = 0f
                    call("showLevelList", true)
                    repeat(20) { frame() }
                    check(before == run.slide)
                    call("showLevelList", false)
                    repeat(3) { frame() }
                    paused = true
                }
            }
            controls[2] = 0f
            controls[3] = 0f
            check(run === game.stoneRun)
        }
        check(game.completed) { "missed exit ${game.level.id} ${game.playerFootWorld()}" }
        check(paused && run.pushes == 1 && get("mapExpanded") == false)
        timings.sort()
        return "stone gate, pushes=${run.pushes}, mid-slide pause ok, turn frames=${timings.size} " +
            "p50=${timings[timings.size / 2] / 1000}us p95=${timings[timings.size * 95 / 100] / 1000}us"
    }

    private fun verifySections() {
        for (code in listOf("2-1", "2-2", "2-3")) {
            pitch(0.0)
            load(code)
            repeat(22) { SystemClock.sleep(14); frame() }
            check(get("mapExpanded") == true)
            quad(.36)
            pitch(24.0)
            // Observation lessons wait through the same 280 ms glance delay as other tutorials.
            repeat(34) { frame() }
            quad(.69)
            click(foldKey(flip = true))
            check(get("tutorialSandbox") != null)
            repeat(15) { frame() }
            click(foldKey())
            check(get("mapExpanded") == true && get("tutorialSandbox") == null)
            quad(.69)
            click(foldKey())
            check(get("mapExpanded") == false)
            call("retryLevel")
            repeat(34) { frame() }
            check(get("mapExpanded") == true)
            quad(.69)
        }
    }

    private fun verifyMapLifecycle() {
        pitch(0.0)
        load("1-1")
        repeat(12) { frame() }
        check(get("mapExpanded") == false)
        for (code in listOf("2-4", "2-5", "2-6", "2-Ω", "3-1")) {
            load(code)
            repeat(14) { frame() }
            check(get("mapExpanded") == true)
            quad(.49)
        }
        fun checkVisible(visible: Boolean) {
            repeat(16) { frame() }
            val drawn = frame().toList().chunked(21).any { q ->
                abs(kotlin.math.sqrt((0..2).sumOf { i -> q[i].toDouble() * q[i] }) - .49) < .0001
            }
            check(drawn == visible) { "Expected map visible=$visible in ${game.level.id}" }
        }
        call("showLevelList", true)
        checkVisible(false)
        call("showLevelList", false)
        checkVisible(true)
        bridge.setXrFocused(false)
        checkVisible(false)
        bridge.setXrFocused(true)
        checkVisible(true)
        pose[0] = 5f
        checkVisible(false)
        check(get("wasOutside") == true)
        pose[0] = 0f
        checkVisible(true)
        call("toggleLevelMap")
        call("returnHome")
        check(get("mapPage")?.toString() == "WELCOME")
        call("startFromHome")
        checkVisible(false)
        check(get("mapExpanded") == false)
        call("retryLevel")
        checkVisible(true)
    }

    fun verify(): String {
        bridge.setResumed(true)
        bridge.setXrFocused(true)
        repeat(4) { frame() }
        prepare()
        verifyMapLifecycle()
        verifySections()
        verifyMap("2-Ω")
        verifyMap("3-1")
        load("3-1")
        repeat(16) { frame() }
        val run = checkNotNull(game.stoneRun)
        for (mask in listOf(128, 2, 8, 8, 8, 8)) {
            controls[0] = 1f
            controls[1] = 1f
            controls[5] = mask.toFloat()
            frame()
            controls[5] = 0f
            frame()
        }
        check(run.pushes == 0 && game.playerFootWorld().length() < .001 && !game.completed)
        return "all chapter 2/3 maps, menu/focus/boundary/home/retry, exhibit tutorials, fold+stone 16 pitches + 72 eye projections + lamp gap + flip + nod close + stone hints 0-1-2-3-0, stationary controls cannot progress, " + verifyWalking()
    }
}
