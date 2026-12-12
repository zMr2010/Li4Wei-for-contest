package com.fourthward.game.core

data class ObjectiveNode(
    val label: String,
    val colorArgb: Int?,
    val completed: Boolean?,
    val parallelWithPrevious: Boolean = false,
)

/** Compact objectives reflect the level rules and the current run's recorded progress. */
object ObjectiveFlow {
    fun forGame(game: FourthwardGame): List<ObjectiveNode> {
        val level = game.level
        level.geometryTopic?.let { topic ->
            return GeometryExhibits.observations(topic).mapIndexed { index, observation ->
                ObjectiveNode("观察 ${observation.angleDegrees.toInt()}°", null, index < game.observationStep)
            }
        }
        if (level.motionTopic != null) {
            return listOf("观察物体进入", "比较切面变化", "观察物体离开").mapIndexed { index, label ->
                ObjectiveNode(label, null, index < game.observationStep)
            }
        }

        val mission = level.expedition
        val reached = game.completedCheckpointIds
        val checkpoints = mission?.checkpoints.orEmpty().mapIndexed { index, checkpoint ->
            val label = when (checkpoint.id) {
                "connector" -> "金色连接处"
                "return-corridor" -> "青色回廊"
                "light-amber" -> "跟光到金色门"
                "gates-middle" -> "穿过金色门"
                "gates-far" -> "穿过青色门"
                else -> checkpoint.title
            }
            ObjectiveNode(label, checkpoint.colorArgb, checkpoint.id in reached,
                parallelWithPrevious = index > 0 && mission?.ordered == false)
        }
        // These passages are physical requirements. There is no separate checkpoint event for them.
        val extra = when (level.id) {
            "crossed-portals" -> "青色门廊"
            "motion-follow" -> "跟光穿过青色门"
            "motion-drift" -> "等开口通行"
            else -> null
        }?.let { ObjectiveNode(it, level.goalColorArgb, true.takeIf { game.completed }) }
        val goal = ObjectiveNode(if (level.id == "beacon-home") "返回白色旗帜" else "点亮旗帜",
            level.goalColorArgb, game.completed)
        return checkpoints + listOfNotNull(extra, goal)
    }
}
