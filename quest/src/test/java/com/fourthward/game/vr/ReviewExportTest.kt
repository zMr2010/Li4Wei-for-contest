package com.fourthward.game.vr

import com.fourthward.game.core.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import org.junit.Test

/** Freeze the exact production triangles for matched-camera comparisons in the spatial short. */
class ReviewExportTest {
    @Test fun exportReviewSlices() {
        val levels = TutorialLevels.all()
        val frames = mutableListOf<FloatArray>()
        val sections = mutableListOf<Int>()
        fun capture(id: String, start: Vec4 = Vec4.ZERO, angle: Double = 0.0) {
            val level = levels.single { it.id == id }.copy(start = start, startAngleRadians = angle)
            val game = FourthwardGame(listOf(level), LevelProgress(listOf(level.id)))
            val v = VrSceneBuilder.build(game, false)
            check(v.isNotEmpty() && v.size % 21 == 0 && v.all { it.isFinite() })
            frames.add(v)
            sections += VrSceneBuilder.buildReferences(game, false, UiThemeMode.LIGHT).planeFirstVertex +
                VrSceneBuilder.buildWorld(game).annotationFirstVertex
        }
        capture("walk")
        capture("crossed-portals", Vec4(0.0, .72, 0.0, -.12), PI/2)
        capture("fold-borrow")
        val fold = FoldPuzzles.all.single { it.id == "fold-borrow" }
        capture(fold.id, FoldWorld.center(fold,"L") + Vec4.W * 1.25)
        capture("tesseract", angle = PI/4)
        capture("beacon-home")
        frames.add(WelcomeEnvironment.build(UiThemeMode.LIGHT))
        sections += frames.last().size / 7
        // Also isolate the original flag, down to the bevels and the destination diamond.
        val mesh = VrSceneBuilder.buildWorld(FourthwardGame())
        val flag = mesh.vertices.copyOfRange(mesh.annotationFirstVertex * 7, mesh.vertices.size)
        for(i in flag.indices step 7) flag[i+2] += 2.4f
        frames += flag
        sections += 0
        val target = System.getenv("SIX_REVIEW_DIR") ?: return
        File(target, "gallery.snap").outputStream().buffered().use { stream ->
            frames.forEachIndexed { i, v ->
                val buf = ByteBuffer.allocate(8+v.size*4).order(ByteOrder.LITTLE_ENDIAN)
                buf.putInt(v.size/7).putInt(sections[i]).asFloatBuffer().put(v)
                stream.write(buf.array())
            }
        }
    }
}
