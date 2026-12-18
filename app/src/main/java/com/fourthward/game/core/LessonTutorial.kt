package com.fourthward.game.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** A real 3D box in the miniature 2D-in-3D analogy, in model-local coordinates. */
data class LessonBox(val id: String, val center: Vec3, val halfExtents: Vec3)

data class LessonKeyframe(val character: Vec3, val angleRadians: Double = 0.0)

enum class LessonGesture(val hint: String) {
    WALK("先张开手向前伸，再握拳。回拉前进，前推后退，斜拉反向斜走。"),
    ROTATE_RIGHT("张开右手向前伸，掌心向前。向右划出辅助线，沿线右移增大角度。"),
    ROTATE_LEFT("张开右手向前伸，掌心向前。向左划出辅助线，沿线左移减小角度。"),
    ROTATE("张开右手向前伸，掌心向前。横移后沿线旋转，放下手即可结束。"),
    ROTATE_THEN_WALK("右手张开，掌心朝前，沿线横移旋转。再张手前伸，握拳回拉前进。"),
    PANEL("掌心朝自己或朝上保持 1.5 秒。食指碰按钮，收回确认。贴近面板握拳收起。"),
}

data class LessonStep(
    val id: String,
    val title: String,
    val narration: String,
    val durationSeconds: Double,
    val from: LessonKeyframe,
    val to: LessonKeyframe = from,
    val pathBefore: List<Vec3> = emptyList(),
    val blockedAtEnd: Boolean = false,
    val goalReachedAtEnd: Boolean = false,
    val gesture: LessonGesture? = when {
        to.angleRadians > from.angleRadians -> LessonGesture.ROTATE_RIGHT
        to.angleRadians < from.angleRadians -> LessonGesture.ROTATE_LEFT
        to.character != from.character -> LessonGesture.WALK
        else -> null
    },
) {
    init {
        require(id.matches(Regex("[a-z][a-z0-9_]*")))
        require(title.isNotBlank() && narration.isNotBlank())
        require(durationSeconds.isFinite() && durationSeconds >= 0.0)
        // Each click demonstrates either a rotation about the character, or an in-plane walk.
        val displacement = to.character - from.character
        if (abs(to.angleRadians - from.angleRadians) > 1e-10) {
            require(displacement.lengthSquared() <= 1e-20) { "Plane rotation cannot move the character" }
        } else {
            val normal = Vec3(-sin(from.angleRadians), 0.0, cos(from.angleRadians))
            require(abs(displacement.dot(normal)) <= 1e-10) { "Character walks must remain in the plane" }
        }
    }
}

data class LessonDefinition(
    val levelIndex: Int,
    val title: String,
    val goal: Vec3,
    val walls: List<LessonBox>,
    val steps: List<LessonStep>,
    val geometryTopic: GeometryTopic? = null,
) {
    init { require(steps.isNotEmpty() && steps.map { it.id }.distinct().size == steps.size) }
}

/** The original lessons use an external 2D-in-3D analogy. A geometry topic instead selects
 * real 4D objects whose 3D sections are displayed in the miniature at angleRadians. */
data class LessonSnapshot(
    val character: Vec3,
    val goal: Vec3,
    val planeOrigin: Vec3,
    val angleRadians: Double,
    val walls: List<LessonBox>,
    val path: List<Vec3>,
    val blocked: Boolean,
    val goalReached: Boolean,
    val geometryTopic: GeometryTopic? = null,
    val walkSwing: Double = 0.0,
) {
    val planeRight: Vec3 get() = Vec3(cos(angleRadians), 0.0, sin(angleRadians))
    val planeNormal: Vec3 get() = Vec3(-sin(angleRadians), 0.0, cos(angleRadians))
    val goalInPlane: Boolean get() = abs((goal - planeOrigin).dot(planeNormal)) <= 0.045
}

private fun LessonStep.snapshot(definition: LessonDefinition, progress: Double, animateWalk: Boolean = false): LessonSnapshot {
    val eased = progress * progress * (3.0 - 2.0 * progress)
    val displacement = to.character - from.character
    val character = if (progress == 1.0) to.character else from.character + displacement * eased
    val angle = if (progress == 1.0) to.angleRadians else from.angleRadians + (to.angleRadians - from.angleRadians) * eased
    val path = pathBefore.toMutableList()
    val walking = displacement.lengthSquared() > 1e-12
    if (walking) {
        if (path.lastOrNull() != from.character) path += from.character
        if ((character - from.character).lengthSquared() > 1e-12) path += character
    }
    val swing = if (animateWalk && walking) {
        val envelope = min(progress, 1.0 - progress).times(8.0).coerceAtMost(1.0)
        sin(eased * displacement.length() * 46.0) * envelope
    } else 0.0
    // The origin slides within the same plane while walking, so its normal offset is fixed.
    return LessonSnapshot(character, definition.goal, character, angle, definition.walls,
        path, blockedAtEnd && progress == 1.0, goalReachedAtEnd && progress == 1.0,
        definition.geometryTopic, swing)
}

/** No timer starts the next step or enters the game. The caller explicitly handles the final button. */
class LessonPlayer(val levelIndex: Int) {
    val definition: LessonDefinition = LessonTutorials.lesson(levelIndex)
    var stepIndex: Int = 0; private set
    var elapsedSeconds: Double = 0.0; private set
    /** Changes on navigation/replay, including replaying the same narrated step. */
    var revision: Long = 0; private set
    val currentStep: LessonStep get() = definition.steps[stepIndex]
    val stepCount: Int get() = definition.steps.size
    val isLastStep: Boolean get() = stepIndex == definition.steps.lastIndex
    val isAnimating: Boolean get() = elapsedSeconds < currentStep.durationSeconds
    val progress: Double get() = if (currentStep.durationSeconds <= 0.0) 1.0
        else (elapsedSeconds / currentStep.durationSeconds).coerceIn(0.0, 1.0)

    val scene: LessonSnapshot get() = currentStep.snapshot(definition, progress)

    fun tick(deltaSeconds: Double, active: Boolean = true): Boolean {
        if (!active || !deltaSeconds.isFinite() || deltaSeconds <= 0.0 || !isAnimating) return false
        elapsedSeconds = (elapsedSeconds + deltaSeconds).coerceAtMost(currentStep.durationSeconds)
        return true
    }

    fun next(): Boolean {
        if (isAnimating || isLastStep) return false
        stepIndex++
        elapsedSeconds = 0.0
        revision++
        return true
    }

    fun previous(): Boolean {
        if (stepIndex == 0) return false
        stepIndex--
        elapsedSeconds = 0.0
        revision++
        return true
    }

    fun replay() { elapsedSeconds = 0.0; revision++ }
    fun restart() { stepIndex = 0; elapsedSeconds = 0.0; revision++ }
}

/** Plays the authored movement and rotation in sequence, with a short look at both ends. */
internal class LessonLoop(private val definition: LessonDefinition) {
    private val segments = definition.steps.filter { it.durationSeconds > 0.0 }
    val durationSeconds = OPENING_SECONDS + segments.sumOf { it.loopDuration } + ENDING_SECONDS
    private var elapsed = 0.0

    init { require(segments.isNotEmpty()) }

    val scene: LessonSnapshot get() {
        var remaining = elapsed - OPENING_SECONDS
        if (remaining < 0.0) return segments.first().snapshot(definition, 0.0)
        for (segment in segments) {
            if (remaining <= segment.loopDuration) {
                val progress = (remaining / segment.durationSeconds).coerceAtMost(1.0)
                return segment.snapshot(definition, progress, animateWalk = true)
            }
            remaining -= segment.loopDuration
        }
        return segments.last().snapshot(definition, 1.0)
    }

    fun tick(deltaSeconds: Double, active: Boolean): Boolean {
        if (!active || deltaSeconds <= 0.0 || !deltaSeconds.isFinite()) return false
        val next = (elapsed + deltaSeconds % durationSeconds) % durationSeconds
        if (next == elapsed) return false
        elapsed = next
        return true
    }

    private val LessonStep.loopDuration: Double get() = durationSeconds + if (blockedAtEnd) BLOCKED_SECONDS else 0.0

    private companion object {
        const val OPENING_SECONDS = .75
        const val ENDING_SECONDS = 1.15
        const val BLOCKED_SECONDS = .32
    }
}

/** Canonical Chinese scripts. Audio assets are named after these stable step IDs. */
object LessonTutorials {
    private val start = Vec3(-0.65, -0.10, 0.0)
    private val goal = Vec3(0.45, -0.10, 0.0)
    private val blocked = Vec3(-0.12, -0.10, 0.0)
    private val outside = Vec3(-0.12, -0.10, 0.35)
    private val aligned = Vec3(0.45, -0.10, 0.35)
    private val sideGoal = Vec3(-0.65, -0.10, 0.55)
    private val quarter = PI / 2.0
    private fun pose(position: Vec3, angle: Double = 0.0) = LessonKeyframe(position, angle)
    private val walls = listOf(
        LessonBox("left", Vec3(0.0, -0.10, 0.0), Vec3(0.045, 0.395, 0.10)),
        LessonBox("right", Vec3(0.90, -0.10, 0.0), Vec3(0.045, 0.395, 0.10)),
        LessonBox("bottom", Vec3(0.45, -0.45, 0.0), Vec3(0.495, 0.045, 0.10)),
        LessonBox("top", Vec3(0.45, 0.25, 0.0), Vec3(0.495, 0.045, 0.10)),
    )

    private val lessons: List<LessonDefinition> = listOf(
        LessonDefinition(0, "先理解：在切片内移动", goal, emptyList(), listOf(
            LessonStep(
                id = "l1_plane",
                title = "它生活在一个平面里",
                gesture = LessonGesture.PANEL,
                narration = "看这张竖着的平面，它就是小人的整个世界。你可以走到侧面看一看。想打开面板，张开任一只手，掌心朝向自己或朝上。也可以用食指轻轻戳一下。",
                durationSeconds = 0.0, from = pose(start),
            ),
            LessonStep(
                id = "l1_walk",
                title = "沿着平面走到终点",
                narration = "终点和小人在同一个平面里，顺着这个方向走就能到达。进入游戏后，你也可以这样直走。面向目标，向前伸手，抓住，再把手向胸前拉回来。回拉越远，就走得越远。回拉时转头，就能转向。",
                durationSeconds = 2.4, from = pose(start), to = pose(goal), goalReachedAtEnd = true,
            ),
            LessonStep(
                id = "l1_ready",
                title = "轮到你在三维切片中移动",
                gesture = LessonGesture.WALK,
                narration = "准备好了，就点开始探索。进入游戏后，你会站在四维世界的一张三维切片里。试着面向青色旗帜，抓握回拉，走到旗帜旁。想关闭面板，把任一只手伸到面板前，握一下拳就行。",
                durationSeconds = 0.0, from = pose(goal), pathBefore = listOf(start, goal), goalReachedAtEnd = true,
            ),
        )),
        LessonDefinition(1, "先理解：旋转改变截面", sideGoal, emptyList(), listOf(
            LessonStep(
                id = "l2_hidden",
                title = "终点在平面之外",
                narration = "这次，终点在平面外面。我们能看到它，小人却看不到。只有跟平面相交的部分，才会出现在它的世界里。该怎么把终点找出来呢？",
                durationSeconds = 0.0, from = pose(start),
            ),
            LessonStep(
                id = "l2_rotate",
                title = "只增加一个旋转角度",
                narration = "小人站在原地，平面绕着穿过它的竖直线转动。看，终点出现了。你要转动切片时，向前伸出右手，张开手掌，掌心向前，手背朝自己。保持这个姿势，手向左平移，角度就会减小。向右平移，角度就会增大。",
                durationSeconds = 2.0, from = pose(start), to = pose(start, quarter),
            ),
            LessonStep(
                id = "l2_walk",
                title = "在新的平面里继续走",
                narration = "现在顺着新的平面走，就能到达终点了。记住这个区别：旋转，让你找到新的方向；走动，才会真正改变你的位置。",
                durationSeconds = 2.2, from = pose(start, quarter), to = pose(sideGoal, quarter), goalReachedAtEnd = true,
            ),
            LessonStep(
                id = "l2_ready",
                title = "用一个角度探索第四维",
                gesture = LessonGesture.ROTATE_THEN_WALK,
                narration = "你的三维切片，也只有这一个旋转角度。第二关试着转动切片，找到金色旗帜，再走过去。转头只是四处看看，转动切片要用手势，或者键盘上的 Q 和 E。",
                durationSeconds = 0.0, from = pose(sideGoal, quarter), pathBefore = listOf(start, sideGoal), goalReachedAtEnd = true,
            ),
        )),
        LessonDefinition(2, "先理解：从高维绕过封闭墙", goal, walls, listOf(
            LessonStep(
                id = "l3_closed",
                title = "二维里没有入口",
                narration = "看，终点就在四面墙里面。小人只能在这个平面里走，对它来说，四周都没有入口。先别急着找门。如果把它所在的平面转一下，会发生什么？",
                durationSeconds = 0.0, from = pose(start),
            ),
            LessonStep(
                id = "l3_blocked",
                title = "直接走会被墙挡住",
                narration = "看，走到这里就被挡住了。墙上没有门，小人也不能穿过去。我们先停下来，试着换一个方向。",
                durationSeconds = 1.6, from = pose(start), to = pose(blocked), blockedAtEnd = true,
            ),
            LessonStep(
                id = "l3_rotate_out",
                title = "绕角色转动平面",
                narration = "让小人站着不动，把它所在的平面转九十度。现在，它多了一条原来走不了的路。注意，刚才的旋转并没有把它挪走。",
                durationSeconds = 2.0, from = pose(blocked), to = pose(blocked, quarter), pathBefore = listOf(start, blocked),
            ),
            LessonStep(
                id = "l3_leave",
                title = "走出墙体的厚度",
                narration = "沿着这个方向走一小段，就能走到墙的厚度之外。你从侧面看会更清楚。小人一直待在自己的平面里，只是这个平面已经换了方向。",
                durationSeconds = 1.8, from = pose(blocked, quarter), to = pose(outside, quarter), pathBefore = listOf(start, blocked),
            ),
            LessonStep(
                id = "l3_rotate_parallel",
                title = "转到墙外的一张平面",
                narration = "再绕着小人，把平面转回原来的方向。方向一样了，位置却不同。现在整张平面都在墙外，墙也就不会出现在它的世界里。",
                durationSeconds = 2.0, from = pose(outside, quarter), to = pose(outside), pathBefore = listOf(start, blocked, outside),
            ),
            LessonStep(
                id = "l3_align",
                title = "从墙外绕到终点旁",
                narration = "这条路没有墙，我们可以走到终点旁边。从我们这边看，小人正在绕过围墙。对它自己来说，仍然只是在平面里往前走。",
                durationSeconds = 2.0, from = pose(outside), to = pose(aligned), pathBefore = listOf(start, blocked, outside),
            ),
            LessonStep(
                id = "l3_rotate_back",
                title = "让终点重新进入平面",
                narration = "在这里，再把平面转九十度。看，终点又出现了！现在小人和终点在同一个平面上，它们之间已经没有墙了。你可以走到模型侧面，看看这条路。",
                durationSeconds = 2.0, from = pose(aligned), to = pose(aligned, quarter), pathBefore = listOf(start, blocked, outside, aligned),
            ),
            LessonStep(
                id = "l3_return",
                title = "从另一维绕进围墙",
                narration = "看，小人从围墙外绕进去了。它走到了终点，一面墙也没穿过。原来在二维里四面封闭的地方，借助第三个方向，就有了进去的路。",
                durationSeconds = 1.8, from = pose(aligned, quarter), to = pose(goal, quarter), pathBefore = listOf(start, blocked, outside, aligned), goalReachedAtEnd = true,
            ),
            LessonStep(
                id = "l3_ready",
                title = "三维中的封闭，也可以从四维绕过",
                gesture = LessonGesture.ROTATE_THEN_WALK,
                narration = "接下来，换你来试。你站在盒子外面，绿旗在里面。最初的三维切片里，六面墙把绿旗围得严严实实。转动切片，沿第四个方向走出墙体的厚度，再绕进去找绿旗。",
                durationSeconds = 0.0, from = pose(goal, quarter), pathBefore = listOf(start, blocked, outside, aligned, goal), goalReachedAtEnd = true,
            ),
        )),
        LessonDefinition(3, "先理解：超球的三维截面", Vec3.ZERO, emptyList(), listOf(
            LessonStep(
                id = "l4_small", title = "先看左边：二维世界中的圆片",
                narration = "先看左边。线框是一个完整的三维球，竖直的格子平面是小人的二维世界。小人只能接触平面里亮起的圆片。再看右边：我们看到的球体，也只是四维球被三维空间切出的部分。",
                durationSeconds = 0.0, from = pose(Vec3.ZERO),
            ),
            LessonStep(
                id = "l4_center", title = "圆片变大，对应球体截面变大",
                narration = "两边一起转到四十五度。左边，平面切过球心，圆片变得最大。右边同样如此，三维切片经过四维球的中心，球体截面也变得最大。两个完整的物体都没有变大。",
                durationSeconds = 2.5, from = pose(Vec3.ZERO), to = pose(Vec3.ZERO, PI / 4),
            ),
            LessonStep(
                id = "l4_absent", title = "平面错过球，截面就消失",
                narration = "继续转。左边的圆片先变小，最后消失，但线框球还在那里。二维小人看不见平面外的球。右边也是一样：四维球并没有消失，只是我们的三维切片不再经过它。",
                durationSeconds = 3.2, from = pose(Vec3.ZERO, PI / 4), to = pose(Vec3.ZERO, 3 * PI / 4),
            ),
            LessonStep(
                id = "l4_return", title = "同一个物体，可以有不同截面",
                narration = "转回来，左边的圆片和右边的球体又出现了。你可以走到侧面，看看左边的圆片确实贴在平面里。就像小人只能接触二维截面，我们也只能看到四维物体的三维截面。",
                durationSeconds = 3.0, from = pose(Vec3.ZERO, 3 * PI / 4), to = pose(Vec3.ZERO, PI / 4),
            ),
            LessonStep(
                id = "l4_ready", title = "寻找超球的不同截面",
                gesture = LessonGesture.ROTATE,
                narration = "现在由你来试试。依次把切片转到零度、四十五度和一百三十五度，每个方向停下来看看。把眼前球体的变化，和刚才左边圆片的变化对应起来：切片经过的位置，决定了你能看到的截面。",
                durationSeconds = 0.0, from = pose(Vec3.ZERO, PI / 4),
            ),
        ), geometryTopic = GeometryTopic.HYPERSPHERE),
        LessonDefinition(4, "先理解：超立方体的三维截面", Vec3.ZERO, emptyList(), listOf(
            LessonStep(
                id = "l5_cube", title = "正方形之于立方体，立方体之于超立方体",
                narration = "先看左边。完整的立方体是线框，二维平面切过它，得到一个亮起的正方形。右边多了一个维度：我们看到的立方体，是四维超立方体的三维截面。左边的正方形，对应右边的立方体。",
                durationSeconds = 0.0, from = pose(Vec3.ZERO),
            ),
            LessonStep(
                id = "l5_diagonal", title = "斜着切，两个截面一起变宽",
                narration = "两边一起转到四十五度。左边，平面斜着穿过立方体，正方形变成更宽的长方形。右边也变宽了，立方体截面变成长方体。它们没有被拉伸，只是切入的方向改变了。",
                durationSeconds = 2.8, from = pose(Vec3.ZERO), to = pose(Vec3.ZERO, PI / 4),
            ),
            LessonStep(
                id = "l5_quarter", title = "转过直角，截面恢复原来的形状",
                narration = "转到九十度，左边又切出正方形，右边也回到立方体。你可以绕着模型观察：左边亮起的图形始终在二维平面内，右边的截面则有宽、高和前后深度。",
                durationSeconds = 2.8, from = pose(Vec3.ZERO, PI / 4), to = pose(Vec3.ZERO, PI / 2),
            ),
            LessonStep(
                id = "l5_ready", title = "用三个方向认识同一个物体",
                gesture = LessonGesture.ROTATE,
                narration = "轮到你了。依次观察零度、四十五度和九十度。先记住截面的宽、高和前后深度，再比较旋转后哪些长度变了。想一想，左边长方形变宽的原因，能不能解释眼前长方体的变化？",
                durationSeconds = 0.0, from = pose(Vec3.ZERO, PI / 2),
            ),
        ), geometryTopic = GeometryTopic.TESSERACT),
        LessonDefinition(5, "先理解：相同截面，不同物体", Vec3.ZERO, emptyList(), listOf(
            LessonStep(
                id = "l6_same", title = "相同的截面，能代表相同的整体吗",
                narration = "看左边两个线框盒子，上面在平面外更长，下面更短，但现在切出的两个正方形一样大。二维小人只看这一张截面，分不出差别。右边两个相同的立方体截面，也可能来自不同的四维物体。",
                durationSeconds = 0.0, from = pose(Vec3.ZERO),
            ),
            LessonStep(
                id = "l6_diagonal", title = "换一个方向，隐藏的差别出现了",
                narration = "两边一起转到四十五度。左边两个长方形的宽度开始不同，因为盒子在原来看不到的方向上长短不同。右边的两个三维截面也分出了宽窄，揭示出四维物体隐藏方向上的差别。",
                durationSeconds = 2.8, from = pose(Vec3.ZERO), to = pose(Vec3.ZERO, PI / 4),
            ),
            LessonStep(
                id = "l6_quarter", title = "更多截面，带来更多线索",
                narration = "到了九十度，左边清楚地切出了两个盒子的长短。右边也一样，上面的截面更宽，下面更窄。一次观察相同，不代表完整物体相同。换几个方向，才能得到更多线索。",
                durationSeconds = 2.8, from = pose(Vec3.ZERO, PI / 4), to = pose(Vec3.ZERO, PI / 2),
            ),
            LessonStep(
                id = "l6_ready", title = "比较截面，找出隐藏的差别",
                gesture = LessonGesture.ROTATE,
                narration = "现在比较眼前的两个物体。零度时，先记住它们相同的截面。转到四十五度，再转到九十度，看看差别从哪里出现。试着根据这些不同方向的截面，判断它们在原来看不见的方向上有什么不同。",
                durationSeconds = 0.0, from = pose(Vec3.ZERO, PI / 2),
            ),
        ), geometryTopic = GeometryTopic.AMBIGUOUS_SECTION),
    )

    fun lesson(levelIndex: Int): LessonDefinition {
        return lessons.firstOrNull { it.levelIndex == levelIndex }
            ?: error("No introduction for level index $levelIndex")
    }

    fun hasLesson(levelIndex: Int): Boolean = lessons.any { it.levelIndex == levelIndex }

    fun all(): List<LessonDefinition> = lessons
}
