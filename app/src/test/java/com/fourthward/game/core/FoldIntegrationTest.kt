package com.fourthward.game.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI

/** Replay the prototype's routes as actual continuous sweeps and pivot-preserving quarter turns. */
internal fun FourthwardGame.walkFoldRoute(keys: String, tracked: Boolean = false) {
    val run = requireNotNull(foldRun)
    if (tracked) assertFalse(updateTrackedHead(trackedHead).blocked)
    for (key in keys) {
        val where = "${level.id} ${run.at} $key at ${playerFootWorld()}"
        assertFalse(where, completed)
        when (key) {
            'Q' -> {
                val oldFeet = playerFootWorld()
                val oldY = run.yAxis
                assertTrue(where, rotate(if (oldY) -PI / 2 else PI / 2))
                assertFalse(where, lastMotionBlocked)
                assertEquals(!oldY, run.yAxis)
                assertTrue(run.aligned)
                assertEquals(0.0, (oldFeet - playerFootWorld()).length(), 1e-7)
            }
            'F' -> {
                assertTrue(where, activeFoldPort.isNotEmpty())
                assertTrue(where, flipFold())
            }
            else -> {
                val d = FoldWorld.SPACING
                val delta = when (key) {
                    'W' -> Vec3(0.0, 0.0, -d)
                    'S' -> Vec3(0.0, 0.0, d)
                    'A' -> Vec3(-d, 0.0, 0.0)
                    'D' -> Vec3(d, 0.0, 0.0)
                    else -> error("Unknown route key $key")
                }
                val expected = playerFootWorld() + frame.right * delta.x + frame.forward * delta.z
                val move = if (tracked) updateTrackedHead(trackedHead + delta) else movePlanar(delta)
                assertTrue(where, move.changed)
                assertFalse(where, move.blocked)
                // Artificial movement stops as soon as the capsule reaches the flag volume.
                if (!completed) assertEquals(where, 0.0, (expected - playerFootWorld()).length(), 1e-7)
            }
        }
    }
}

class FoldIntegrationTest {
    private val levels = TutorialLevels.all()
    private val catalog = LevelCatalog(levels)
    private val first = levels.indexOfFirst { it.fold != null }
    private val progress = LevelProgress.forLevels(levels, catalog.prerequisites(first))
    private val routes = listOf(
        "WAWWFDDQDFWAQDDSFSAA",
        "WFAWWDFQFDSSAFQFDD",
        "WFAWWFDDSSAFQDSDFAWAWWQAFDSSFSAA",
        "WFAWFSDFQDWFSAQFAWFSDFDWQAFDSQAFAWFSDFQDWFSAQFAWFSDFSSD",
    )

    private fun newGame(offset: Int = 0) = FourthwardGame(listOf(levels[first + offset]))

    @Test fun virtualWalkingAndTrackedReplayBothReachEveryFlagWithOneSavePerPuzzle() {
        val saves = mutableListOf<Set<String>>()
        val game = FourthwardGame(levels, progress) { saves += it.completedIds }
        val graph = LevelDependencyGraph(levels)
        val rooms = levels.indices.filter { levels[it].fold != null }
        for (tracked in listOf(false, true)) {
            rooms.forEachIndexed { i, index ->
                assertTrue(game.selectLevel(index))
                val run = requireNotNull(game.foldRun)
                assertFalse(game.locomotionLocked)
                assertFalse(game.completed)
                assertEquals(0, run.bits)
                assertEquals(0, run.flips)
                assertEquals(0, game.hintTier)
                game.walkFoldRoute(routes[i], tracked)
                assertTrue(game.completed)
                assertTrue(run.completed)
                assertEquals(run.puzzle.exit, run.at)
                assertTrue((game.playerFootWorld() - game.level.goal.center).length() <= game.level.goal.radius + 1e-8)
                assertTrue(game.goalReady)
                assertEquals(listOf(3, 5, 6, 15)[i], run.flips)
                assertTrue(ObjectiveFlow.forGame(game).all { it.completed == true })
                assertTrue(progress.isCompleted(index))
                assertTrue(game.level.id in saves[i])
                assertFalse(game.flipFold())
                assertFalse(game.requestHint())
                assertEquals(if (i == 0) null else rooms.getOrNull(i + 1),
                    graph.singleUnlockedSuccessor(index, progress))
            }
            assertEquals(4, saves.size)
        }
        assertTrue(game.selectLevel(catalog.nextInRoute(first)!!))
        assertNull(game.foldRun)
        assertFalse(game.flipFold())
        assertNotNull(game.stoneRun)
        assertFalse(game.locomotionLocked)
    }

    @Test fun closedBStopsTheBodyAndRetreatIntoTheRingOpensTheSamePassageImmediately() {
        val game = newGame()
        val run = requireNotNull(game.foldRun)
        assertFalse(game.flipFold())
        game.walkFoldRoute("WAWW", tracked = true)
        val pad = game.playerFootWorld()
        assertEquals("B", game.activeFoldPort)
        assertTrue(game.movePlanar(Vec3(3.2, 0.0, 0.0)).blocked)
        val stopped = game.playerFootWorld().x - pad.x
        assertTrue(stopped in 1.2..1.4)
        assertEquals("L", run.at)
        assertFalse(run.nearPad)
        assertFalse(game.flipFold())
        assertEquals(0, run.bits)
        val closed = game.world
        assertFalse(game.movePlanar(Vec3(-stopped, 0.0, 0.0)).blocked)
        assertTrue(game.flipFold())
        assertNotSame(closed, game.world)
        assertTrue(run.lit('B'))
        assertEquals(listOf("B"), run.history)
        game.walkFoldRoute("D")
        assertEquals("u", run.at)
        assertFalse(game.flipFold())
        assertFalse(game.retryAtCheckpoint())
        assertEquals(0.0, game.playerFootWorld().length(), 1e-8)
        assertEquals(0, game.foldRun!!.bits)
        assertTrue(game.foldRun!!.history.isEmpty())
        assertSame(closed, game.world)
        assertEquals(FoldCue.START.text, game.missionInstruction)
    }

    @Test fun realHeadTrackingAndSlantedSlicesPreserveSubRoomOffsetsWithoutSnappingOrCornerLeaks() {
        val game = newGame()
        val head = Vec3(.4, 1.65, -.6)
        game.restartLevel(head)
        assertFalse(game.updateTrackedHead(head + Vec3(.19, .08, -.27)).blocked)
        assertEquals(.19, game.playerFootWorld().x, 1e-8)
        assertEquals(-.27, game.playerFootWorld().w, 1e-8)
        assertFalse(game.movePlanar(Vec3(-.19, 0.0, .27)).blocked)
        assertTrue(game.rotate(PI / 4))
        assertEquals(45.0, game.rotationDegrees, 1e-8)
        assertFalse(game.foldRun!!.aligned)
        assertFalse(game.movePlanar(Vec3(-.45, 0.0, -.1)).blocked)
        val feet = game.playerFootWorld()
        assertTrue(feet.x < -.3 && feet.y < -.3)
        assertEquals(-.1, feet.w, 1e-8)
        val before = game.trackedHead
        assertTrue(game.updateTrackedHead(before + Vec3(-4.0, 0.0, 0.0)).blocked)
        assertTrue(game.physicalContact)
        assertEquals("s", game.foldRun!!.at)
        assertTrue(game.playerFootWorld().y > -1.6)
        val stopped = game.playerFootWorld()
        assertFalse(game.updateTrackedHead(game.trackedHead + Vec3(.1, 0.0, 0.0)).blocked)
        assertEquals(.1, (game.playerFootWorld() - stopped).length(), 1e-7)
    }

    @Test fun twoSidedContactsNeedBothProximityAndAlignmentAndPairedLampsFlipTogether() {
        val game = newGame(1)
        val run = requireNotNull(game.foldRun)
        assertFalse(game.movePlanar(Vec3(0.0, 0.0, -2.25)).blocked)
        assertEquals("T", run.at)
        assertFalse(game.flipFold())
        assertFalse(game.movePlanar(Vec3(0.0, 0.0, -.10)).blocked)
        assertEquals("A", game.activeFoldPort)
        assertTrue(game.flipFold())
        assertTrue(game.rotate(PI / 4))
        assertEquals("", game.activeFoldPort)
        assertFalse(game.flipFold())
        assertEquals(1, run.bits)
        assertTrue(game.rotate(PI / 4))
        assertEquals("B", game.activeFoldPort)
        assertTrue(game.flipFold())
        assertEquals(3, run.bits)
        assertEquals(listOf("A", "B"), run.history)

        val finale = newGame(3)
        finale.walkFoldRoute("WQ", tracked = true)
        assertTrue(finale.foldRun!!.nearPad)
        assertFalse(finale.flipFold())
        finale.walkFoldRoute("QF", tracked = true)
        assertEquals(listOf("AB"), finale.foldRun!!.history)
        assertTrue(finale.foldRun!!.matches("ABcd"))
    }

    @Test fun mapReplacesTextHintsWithoutChangingTheTutorialOrTheSwitches() {
        repeat(4) { index ->
            val game = newGame(index)
            val instruction = game.missionInstruction
            assertFalse(game.requestHint())
            assertNull(game.missionHint)
            assertEquals(0, game.hintTier)
            assertEquals(instruction, game.missionInstruction)
            assertEquals(0, game.foldRun!!.flips)
        }
    }

    @Test fun allLiveTutorialCuesOccurDuringOnePhysicalWalkWithDetoursAndReturnVisits() {
        val game = newGame()
        val run = requireNotNull(game.foldRun)
        val seen = mutableSetOf<FoldCue>()
        fun cue(expected: FoldCue) {
            assertEquals(expected, FoldGuidance.tutorialCue(run))
            assertEquals(expected.text, game.missionInstruction)
            seen += expected
        }
        fun go(route: String, expected: FoldCue) {
            game.walkFoldRoute(route, tracked = true)
            cue(expected)
        }
        fun step(direction: Vec3, expected: FoldCue) {
            assertFalse(game.updateTrackedHead(game.trackedHead + direction).blocked)
            cue(expected)
        }
        cue(FoldCue.START)
        go("Q", FoldCue.REALIGN_X)
        go("QWAW", FoldCue.APPROACH)
        step(Vec3(0.0, 0.0, -2.0), FoldCue.FIRST_NEAR)
        step(Vec3(0.0, 0.0, -1.2), FoldCue.FIRST_SWITCH)
        go("F", FoldCue.FIRST_OPEN)
        go("D", FoldCue.CROSS)
        go("D", FoldCue.TURN_Y)
        go("Q", FoldCue.FIND_A)
        step(Vec3(2.0, 0.0, 0.0), FoldCue.A_NEAR)
        step(Vec3(1.2, 0.0, 0.0), FoldCue.LIGHT_A)
        go("F", FoldCue.PASS_A)
        go("Q", FoldCue.REALIGN_Y)
        go("QW", FoldCue.RETURN)
        go("A", FoldCue.TURN_X)
        go("QDD", FoldCue.FIND_B)
        step(Vec3(0.0, 0.0, 2.0), FoldCue.SECOND_NEAR)
        step(Vec3(0.0, 0.0, 1.2), FoldCue.SECOND_SWITCH)
        go("S", FoldCue.GO_BACK)
        go("WF", FoldCue.SECOND_OPEN)
        go("SA", FoldCue.EXIT)
        step(Vec3(-2.0, 0.0, 0.0), FoldCue.FLAG)
        step(Vec3(-1.2, 0.0, 0.0), FoldCue.DONE)
        assertEquals(FoldCue.entries.toSet(), seen)
    }

    @Test fun aTriggerPressFlipsOnceWhileMovementAndRotationStayContinuous() {
        val game = newGame()
        game.walkFoldRoute("WAWW")
        val run = requireNotNull(game.foldRun)
        val input = InputState().apply { setEnabled(true) }
        val moving = InputControllerState(leftConnected = true, leftX = -1.0, rightConnected = true, rightX = 1.0)
        var now = 0L
        fun frame(pressed: Boolean): InputFrame {
            now += 40_000_000L
            input.controller(moving.copy(activate = pressed), now)
            val frame = input.frame(.04, now)
            for (command in frame.commands) {
                assertEquals(InputCommand.ACTIVATE_CONTROL, command)
                assertTrue(game.flipFold())
            }
            return frame
        }
        assertEquals(listOf(InputCommand.ACTIVATE_CONTROL), frame(true).commands)
        repeat(2) {
            val held = frame(true)
            assertTrue(held.moveRightMeters < 0.0 && held.thetaRadians > 0.0)
            assertTrue(held.commands.isEmpty())
        }
        assertEquals(1, run.flips)
        assertTrue(run.lit('B'))
        assertTrue(frame(false).commands.isEmpty())
        assertEquals(listOf(InputCommand.ACTIVATE_CONTROL), frame(true).commands)
        assertEquals(2, run.flips)
        assertFalse(run.lit('B'))
        input.clearForPageChange()
        assertTrue(frame(true).commands.isEmpty())
        assertEquals(2, run.flips)
    }
}
