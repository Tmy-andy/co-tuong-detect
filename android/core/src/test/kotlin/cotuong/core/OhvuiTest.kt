package cotuong.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import javax.imageio.ImageIO

// Line check, board mapping and screenshot reading for the ohvui replay; screenshots live in sample/ohvui (local, not in git)
class OhvuiTest {
    private fun mv(s: String) = Board.Move(s[0] - 'a', 9 - (s[1] - '0'), s[2] - 'a', 9 - (s[3] - '0'))

    private fun game(vararg iccs: String): Pair<List<MoveTracker.Snapshot>, List<MoveTracker.MoveRecord>> {
        var cur = Board.INITIAL
        val tl = arrayListOf(MoveTracker.Snapshot(0.0, cur, -1, false))
        val moves = ArrayList<MoveTracker.MoveRecord>()
        iccs.forEachIndexed { i, s ->
            val m = mv(s)
            moves += MoveTracker.MoveRecord(i + 1.0, Board.sideOf(Board.at(cur, m.f1, m.r1)), m, "")
            cur = Board.apply(cur, m)
            tl += MoveTracker.Snapshot(i + 1.0, cur, i, false)
        }
        return tl to moves
    }

    private fun play(vararg iccs: String) = iccs.fold(Board.INITIAL) { s, m -> Board.apply(s, mv(m)) }

    private val dir = File("../../sample/ohvui")

    private fun shot(name: String): Ohvui.Shot {
        val f = File(dir, "$name.png")
        assumeTrue(f.exists(), "missing ${f.path}")
        val img = ImageIO.read(f)
        return Ohvui.Shot(img.getRGB(0, 0, img.width, img.height, null, 0, img.width), img.width, img.height)
    }

    @Test fun plainGameIsPlayable() {
        val (tl, moves) = game("h2e2", "h9g7", "h0g2")
        val l = Ohvui.line(tl, moves) as Ohvui.Line.Playable
        assertEquals(listOf("h2e2", "h9g7", "h0g2"), l.moves.map { it.iccs })
        assertEquals(false, l.blackFirst)
    }

    @Test fun takebackDropsUndoneMoves() {
        val (g, moves) = game("b2e2", "h9g7", "h0g2")
        val tl = g + MoveTracker.Snapshot(4.0, g[1].state, -1, true, 1) +
            MoveTracker.Snapshot(5.0, Board.apply(g[1].state, mv("b9c7")), 3, false)
        val l = Ohvui.line(tl, moves + MoveTracker.MoveRecord(5.0, Board.BLACK, mv("b9c7"), "")) as Ohvui.Line.Playable
        assertEquals(listOf("b2e2", "b9c7"), l.moves.map { it.iccs })
    }

    @Test fun rereadNeedsFix() {
        val (g, moves) = game("h2e2", "h9g7")
        val tl = g + MoveTracker.Snapshot(3.0, play("h2e2", "h9g7", "h0g2", "i9h9"), -1, true)
        assertEquals(Ohvui.Line.NeedsFix(3, "App nhận lại thế cờ (resync)"), Ohvui.line(tl, moves))
    }

    @Test fun midGameStartIsNotSupported() {
        val tl = listOf(MoveTracker.Snapshot(0.0, play("h2e2"), -1, false))
        assertEquals(Ohvui.Line.NotFromStart, Ohvui.line(tl, emptyList()))
    }

    @Test fun blackOpening() {
        val (tl, moves) = game("h9g7", "h2e2")
        assertEquals(true, (Ohvui.line(tl, moves) as Ohvui.Line.Playable).blackFirst)
    }

    @Test fun boardSideFollowsVideoAndFlip() {
        assertEquals(false, Ohvui.blackBottom(Ohvui.Settings(), true))
        assertEquals(true, Ohvui.blackBottom(Ohvui.Settings(), false))
        assertEquals(false, Ohvui.blackBottom(Ohvui.Settings(), null))
        assertEquals(false, Ohvui.blackBottom(Ohvui.Settings(side = Ohvui.Side.BLACK, flipBoard = true), true))
        assertEquals(8 to 9, Ohvui.screenCell(0, 0, true))
        assertEquals(0 to 0, Ohvui.screenCell(0, 0, false))
    }

    @Test fun screensAreRecognized() {
        for ((name, want) in listOf(
            "hd_main" to Ohvui.Screen.MAIN, "fhd_main" to Ohvui.Screen.MAIN, "redmi_main" to Ohvui.Screen.MAIN,
            "hd_newgame_red" to Ohvui.Screen.NEW_GAME, "fhd_newgame_red" to Ohvui.Screen.NEW_GAME, "redmi_newgame_red" to Ohvui.Screen.NEW_GAME,
            "hd_confirm" to Ohvui.Screen.CONFIRM, "fhd_confirm" to Ohvui.Screen.CONFIRM, "fhd_confirm_undimmed" to Ohvui.Screen.CONFIRM,
            "hd_board_red" to Ohvui.Screen.OTHER, "fhd_board_red" to Ohvui.Screen.OTHER,
        )) {
            val s = shot(name)
            assertEquals(want, Ohvui.screenOf(s, Ohvui.Layout(s.w, s.h)), name)
        }
    }

    @Test fun firstMoverLabel() {
        for ((name, want) in listOf(
            "hd_newgame_red" to Ohvui.First.RED, "fhd_newgame_red" to Ohvui.First.RED, "redmi_newgame_red" to Ohvui.First.RED,
            "fhd_newgame_first_black" to Ohvui.First.BLACK, "fhd_newgame_first_auto" to Ohvui.First.AUTO,
        )) {
            val s = shot(name)
            assertEquals(want, Ohvui.firstOf(s, Ohvui.Layout(s.w, s.h)), name)
        }
    }

    @Test fun boardIsReadOnBothScreenSizes() {
        for ((name, state, blackBottom) in listOf(
            Triple("hd_board_red", Board.INITIAL, false), Triple("fhd_board_red", Board.INITIAL, false),
            Triple("hd_board_h2e2_h9g7", play("h2e2", "h9g7"), false),
            Triple("hd_board_black", Board.INITIAL, true), Triple("hd_board_black_b2e2", play("b2e2"), true),
        )) {
            val s = shot(name)
            val got = Ohvui.readCells(s, Ohvui.Layout(s.w, s.h).grid)
            assertEquals(Ohvui.expectedCells(state, blackBottom), got, name)
        }
    }

    // The service reads screenshots downscaled to 720 px wide
    @Test fun downscaledShotReadsTheSame() {
        val f = File(dir, "fhd_board_red.png")
        assumeTrue(f.exists())
        val img = ImageIO.read(f)
        val w = 720; val h = img.height * w / img.width
        val small = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        small.createGraphics().apply {
            setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(img, 0, 0, w, h, null); dispose()
        }
        val s = Ohvui.Shot(small.getRGB(0, 0, w, h, null, 0, w), w, h, w.toFloat() / img.width)
        val l = Ohvui.Layout(img.width, img.height)
        assertEquals(Ohvui.expectedCells(Board.INITIAL, false), Ohvui.readCells(s, l.grid))
        assertEquals(Ohvui.Screen.MAIN, shot("fhd_main").let { m -> Ohvui.screenOf(m, Ohvui.Layout(m.w, m.h)) })
    }

    @Test fun gridFitRecoversShiftedGuess() {
        val s = shot("fhd_board_red")
        val g = Ohvui.Layout(s.w, s.h).grid
        val off = g.copy(x0 = g.x0 + g.dx * 0.5f, y0 = g.y0 - g.dy * 0.5f)
        val exp = Ohvui.expectedCells(Board.INITIAL, false)
        assertTrue(Ohvui.mismatches(Ohvui.readCells(s, off), exp) > 0)
        val (fit, miss) = Ohvui.fitGrid(s, off, exp)
        assertEquals(0, miss)
        assertTrue(kotlin.math.abs(fit.x0 - g.x0) < g.dx * 0.12f && kotlin.math.abs(fit.y0 - g.y0) < g.dy * 0.12f, "$fit vs $g")
    }
}
