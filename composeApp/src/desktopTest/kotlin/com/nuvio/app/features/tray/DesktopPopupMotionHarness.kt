package com.nuvio.app.features.tray

import androidx.compose.ui.window.application
import com.nuvio.app.features.social.SocialArtRef
import com.nuvio.app.features.social.SocialNavigationTarget
import com.nuvio.app.features.social.SocialPopup
import com.nuvio.app.features.social.SocialPopupKind
import com.nuvio.app.features.social.SocialProfileSummary
import java.awt.Color
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Window
import javax.swing.JFrame
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.test.Test

/**
 * Watches the real pop-up window from outside, as a person sees it: photographs the corner of the screen as
 * fast as it can over a magenta backdrop and prints when each slot was occupied and where the card's left
 * edge was. On 2026-12-23 it showed what the logs could not: a cold start gave a 7 s card 1.6 s on screen,
 * and no card ever slid.
 *
 * Only with `NUVIO_POPUP_MOTION=1`: it needs a lit, unlocked screen and draws on it for half a minute.
 */
class DesktopPopupMotionHarness {
    private fun popup(key: String) = SocialPopup(
        key, SocialPopupKind.FriendWatching, SocialProfileSummary(profileId = key, handle = key, displayName = "Seraph"),
        "is watching", "Andor", "S1 E2", SocialArtRef("Andor", "series", "tt-$key", null), SocialNavigationTarget.Inbox,
    )

    @Test
    fun watchThePopups() {
        if (System.getenv("NUVIO_POPUP_MOTION") != "1") return
        application(exitProcessOnExit = false) {
            DesktopSocialPopupWindow()
            androidx.compose.runtime.LaunchedEffect(Unit) {
                thread {
                    try {
                        observe()
                    } finally {
                        SwingUtilities.invokeLater(::exitApplication)
                    }
                }
            }
        }
    }

    private fun observe() {
        val work = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        val area = Rectangle(work.x + work.width - Width, work.y + work.height - Height, Width, Height)
        lateinit var backdrop: JFrame
        SwingUtilities.invokeAndWait {
            backdrop = JFrame().apply {
                isUndecorated = true
                type = Window.Type.UTILITY
                contentPane.background = Color.MAGENTA
                bounds = area
                focusableWindowState = false
                isAlwaysOnTop = true
                isVisible = true
            }
        }
        Thread.sleep(6_500)
        phase("one card", 6_500, area) { DesktopSocialPopups.offerForTest(listOf(popup("a"))) }
        phase("five at once", 12_500, area) { DesktopSocialPopups.offerForTest(listOf("b", "c", "d", "e", "f").map(::popup)) }
        SwingUtilities.invokeAndWait { backdrop.dispose() }
    }

    private fun phase(name: String, forMs: Long, area: Rectangle, act: () -> Unit) {
        val robot = Robot()
        val start = System.nanoTime()
        fun elapsed() = (System.nanoTime() - start) / 1_000_000
        act()
        val frames = ArrayList<Pair<Long, List<Int>>>()
        while (elapsed() < forMs) {
            val image = robot.createScreenCapture(area)
            val at = elapsed()
            frames += at to List(3) { slot ->
                val y = Height - 14 - 66 - slot * 142
                (0 until Width).firstOrNull { x ->
                    val c = Color(image.getRGB(x, y))
                    c.red < 225 || c.green > 30 || c.blue < 225
                } ?: -1
            }
        }
        println("== $name (${frames.size} captures)")
        for (slot in 0 until 3) {
            val seen = frames.filter { it.second[slot] >= 0 }
            if (seen.isEmpty()) continue
            val steps = frames.map { it.first to it.second[slot] }.zipWithNext().filter { (a, b) -> a.second != b.second }.map { it.second }
            println("slot $slot: on screen ${seen.first().first}..${seen.last().first} ms, left edge ${steps.joinToString(" ") { "${it.first}:${it.second}" }}")
        }
    }

    private companion object {
        const val Width = 440
        const val Height = 490
    }
}
