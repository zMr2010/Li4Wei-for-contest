package com.fourthward.game.core

/** 2-4 teaches the actual room the player occupies, including visits from the far side. */
enum class FoldCue(val text: String) {
    START("咱们借一盏灯开路。沿金色标记走，拐个弯找 B 灯台。"),
    APPROACH("走进 B 灯台的青色灯环。实心圆是亮，空心圆是灭。"),
    FIRST_NEAR("再靠近一点。灯台上看灯亮没亮，门牌上看开门条件。"),
    FIRST_SWITCH("这道门要 B 灯亮。低头点「反转 B」，咱们试试。"),
    FIRST_OPEN("开了！穿过这扇门，去找蓝色的双弧标记。"),
    CROSS("放心，离开灯台，灯也会保持原样。继续往双弧走。"),
    TURN_Y("先停一下。站在双弧中央，转到约 90°，找找暗门。"),
    FIND_A("找到了！沿通道走进 A 灯环。旋转不会改变灯态。"),
    A_NEAR("下一扇门得让 A 亮起来。再靠近 A 灯台一点。"),
    LIGHT_A("低头点「反转 A」。这回，看看哪扇门开了。"),
    PASS_A("好，让 A 亮着。穿过刚打开的门吧。"),
    RETURN("沿横向门廊继续走，咱们在下一处双弧换方向。"),
    TURN_X("现在，把切片转回约 0°，去找另一座 B 灯台。"),
    FIND_B("沿门廊找另一座 B 灯台。记住，出口要 A 亮、B 灭。"),
    SECOND_NEAR("看，两座 B 灯台管着同一盏灯。走进灯环吧。"),
    SECOND_SWITCH("低头再点「反转 B」。第一道门会关，出口就开了。"),
    SECOND_OPEN("好，B 灭了。让 A 亮着，穿过回廊去找金旗。"),
    GO_BACK("等等，B 还亮着。回第二座 B 灯台，把它熄灭吧。"),
    EXIT("出口的门开了。沿金色标记走，去找金旗吧。"),
    FLAG("就快到了。靠近金旗，看不见就转一下切片。"),
    REALIGN_X("先到房间中央，把切片转回约 0°，再找门。"),
    REALIGN_Y("先到房间中央，把切片转到约 90°，再找门。"),
    DONE("一亮一灭，咱们借到门了！");

    internal val prompt = FoldPrompt("fold_${name.lowercase()}", text)
}

/** The action and its recurring rule share a caption, but can be spoken separately. */
internal class FoldPrompt(val clip: String, val line: String, val rule: FoldPrompt? = null) {
    val text = line + rule?.line.orEmpty()
}

object FoldGuidance {
    private val complete = FoldPrompt("fold_complete", "你走到金旗旁了！好……我总算能松口气了。")

    // Static lines have matching audio. A live switch result is visual feedback only.
    private class Challenge(puzzle: FoldPuzzle) {
        private val prefix = puzzle.id.replace('-', '_')
        val story = FoldPrompt("${prefix}_story", puzzle.story)
        val clue = FoldPrompt("${prefix}_clue", puzzle.clue)
        val switches = puzzle.ports.values.flatMap { it.toList() }.filter { it.isNotEmpty() }.associateWith { port ->
            val instruction = when (port) {
                "A" -> "想切换 A 灯，就低头点「反转 A」。"
                "B" -> "想切换 B 灯，就低头点「反转 B」。"
                "C" -> "想切换 C 灯，就低头点「反转 C」。"
                "D" -> "想切换 D 灯，就低头点「反转 D」。"
                "AB" -> "「反转 AB」会同时切换两盏灯。"
                "BC" -> "「反转 BC」会同时切换两盏灯。"
                else -> error("Missing fold instruction for $port")
            }
            FoldPrompt("fold_flip_${port.lowercase()}", instruction, clue)
        }
        val alignment = puzzle.ports.filterValues { it.first != it.second }.mapValues { (_, faces) ->
            val (x, y) = faces
            when {
                x.isEmpty() -> FoldPrompt("fold_align_y", "这座灯台只在 Y 方向接通。试试转到约 90°。")
                y.isEmpty() -> FoldPrompt("fold_align_x", "这座灯台只在 X 方向接通。回到约 0° 再试试。")
                x == "A" && y == "B" -> FoldPrompt("fold_align_ab", "想好要改哪盏了吗？约 0° 接通 A，约 90° 接通 B。")
                x == "C" && y == "B" -> FoldPrompt("fold_align_cb", "留意这里的字母。约 0° 接通 C，约 90° 接通 B。")
                else -> error("Missing alignment instruction for $x/$y")
            }
        }
    }

    private val challenges = FoldPuzzles.all.associate { it.id to Challenge(it) }

    fun instruction(run: FoldExploration): String {
        val text = prompt(run).text
        if (run.puzzle.id == "fold-borrow" || !run.changedHere) return text
        val result = run.port.toList().joinToString("，") { if (run.lit(it)) "$it 已亮" else "$it 已灭" }
        return "$result。$text"
    }

    internal fun prompt(run: FoldExploration): FoldPrompt {
        if (run.puzzle.id == "fold-borrow") return tutorialCue(run).prompt
        if (run.completed) return complete
        val lines = challenges.getValue(run.puzzle.id)
        return when {
            !run.nearPad -> if (run.leftStart) lines.clue else lines.story
            run.port.isEmpty() -> lines.alignment.getValue(run.at)
            run.changedHere -> lines.clue
            else -> lines.switches.getValue(run.port)
        }
    }

    fun tutorialCue(run: FoldExploration): FoldCue = when {
        run.completed -> FoldCue.DONE
        run.at == run.puzzle.exit -> FoldCue.FLAG
        run.at == "k" -> if (run.yAxis && run.aligned) FoldCue.FIND_A else FoldCue.TURN_Y
        run.at == "v" -> if (!run.yAxis && run.aligned) FoldCue.FIND_B else FoldCue.TURN_X
        run.at == "L" && !run.lit('B') -> if (run.nearPad) FoldCue.FIRST_SWITCH else FoldCue.FIRST_NEAR
        run.at == "P" && !run.lit('A') -> if (run.nearPad) FoldCue.LIGHT_A else FoldCue.A_NEAR
        run.at == "R" && run.lit('B') -> if (run.nearPad) FoldCue.SECOND_SWITCH else FoldCue.SECOND_NEAR
        run.at == "P" || run.at == "t" -> when {
            !run.yAxis || !run.aligned -> FoldCue.REALIGN_Y
            run.at == "P" -> FoldCue.PASS_A
            else -> FoldCue.RETURN
        }
        run.yAxis || !run.aligned -> FoldCue.REALIGN_X
        else -> when (run.at) {
            "s", "h" -> FoldCue.START
            "a", "l" -> FoldCue.APPROACH
            "L" -> FoldCue.FIRST_OPEN
            "u" -> FoldCue.CROSS
            "w", "r" -> FoldCue.FIND_B
            "R" -> FoldCue.SECOND_OPEN
            "n", "m" -> if (run.lit('B')) FoldCue.GO_BACK else FoldCue.EXIT
            else -> error("Unknown teaching room ${run.at}")
        }
    }
}
