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
        game.foldRun?.let { run ->
            return run.puzzle.target.mapIndexed { index, c ->
                val label = "${c.uppercaseChar()} ${if (c.isUpperCase()) "亮" else "灭"}"
                ObjectiveNode(label, null, run.matches(c.toString()), parallelWithPrevious = index > 0)
            } + ObjectiveNode("到达旗帜", level.goalColorArgb, game.completed)
        }
        level.geometryTopic?.let { topic ->
            return GeometryExhibits.observations(topic).mapIndexed { index, observation ->
                ObjectiveNode("观察 ${observation.angleDegrees.toInt()}°", null, index < game.observationStep)
            }
        }
        game.stoneRun?.let { run ->
            return listOf(ObjectiveNode("已移石 ${run.pushes} 次", null, null),
                ObjectiveNode("走到金旗", level.goalColorArgb, game.completed))
        }

        val mission = level.expedition
        val reached = game.completedCheckpointIds
        val checkpoints = mission?.checkpoints.orEmpty().mapIndexed { index, checkpoint ->
            val label = when (checkpoint.id) {
                "amber-door" -> "金色门后标记"
                "connector" -> "金色连接处"
                "return-corridor" -> "青色回廊"
                else -> checkpoint.title
            }
            ObjectiveNode(label, checkpoint.colorArgb, checkpoint.id in reached,
                parallelWithPrevious = index > 0 && mission?.ordered == false)
        }
        // These passages are physical requirements. There is no separate checkpoint event for them.
        val extra = when (level.id) {
            "crossed-portals" -> "青色门廊"
            else -> null
        }?.let { ObjectiveNode(it, level.goalColorArgb, true.takeIf { game.completed }) }
        val goal = ObjectiveNode(if (level.id == "beacon-home") "返回白色旗帜" else "点亮旗帜",
            level.goalColorArgb, game.completed)
        return checkpoints + listOfNotNull(extra, goal)
    }
}
