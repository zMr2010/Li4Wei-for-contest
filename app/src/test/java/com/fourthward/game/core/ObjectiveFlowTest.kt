package com.fourthward.game.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI

class ObjectiveFlowTest {
    private fun game(id: String) = FourthwardGame(listOf(TutorialLevels.all().single { it.id == id }))

    @Test fun crossedPortalsShowsBothPhysicalDoorwaysAndTheFlag() {
        val game = game("crossed-portals")
        val initial = ObjectiveFlow.forGame(game)
        assertEquals(listOf("金色门后标记", "青色门廊", "点亮旗帜"), initial.map { it.label })
        assertEquals(listOf(false, null, false), initial.map { it.completed })
        assertTrue(initial.none { it.parallelWithPrevious })

        game.rotate(PI / 2)
        game.movePlanar(Vec3(1.4, 0.0, 0.0))
        game.movePlanar(Vec3(0.0, 0.0, -2.8))
        assertEquals(listOf(true, null, false), ObjectiveFlow.forGame(game).map { it.completed })
    }

    @Test fun aLaterUnorderedBeaconCanBeCompletedFirst() {
        val game = game("beacon-home")
        game.movePlanar(Vec3(-1.4, 0.0, 0.0))
        game.rotate(PI / 2)
        game.movePlanar(Vec3(1.4, 0.0, 0.0))
        game.movePlanar(Vec3(0.0, 0.0, -4.8))
        val nodes = ObjectiveFlow.forGame(game)
        assertEquals(listOf("金色信标", "青色信标", "返回白色旗帜"), nodes.map { it.label })
        assertEquals(listOf(false, true, false), nodes.map { it.completed })
        assertEquals(listOf(false, true, false), nodes.map { it.parallelWithPrevious })
        assertEquals(game.level.expedition!!.checkpoints.map { it.colorArgb }, nodes.take(2).map { it.colorArgb })
    }

    @Test fun anOpenPassageStillRequiresWalkingToTheFlag() {
        val game = game("stone-flank")
        assertEquals(listOf("已移石 0 次", "走到金旗"), ObjectiveFlow.forGame(game).map { it.label })
        assertEquals(false, ObjectiveFlow.forGame(game).last().completed)
        assertFalse(game.locomotionLocked)
    }
}
