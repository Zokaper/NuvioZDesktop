package com.nuvio.app.features.playback

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.nuvio.app.core.ui.AppTheme
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.debrid.TorboxState
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Draws the error screen at four sizes into `build/playback-problem-render`. Look at the pictures. */
class PlaybackProblemRenderHarness {
    private val outputDir = File("build/playback-problem-render")

    private val problems = mapOf(
        "none" to PlaybackProblem(PlaybackProblemKind.NoneWouldPlay, triedCount = 3),
        "single" to PlaybackProblem(PlaybackProblemKind.NoneWouldPlay, triedCount = 1),
        "stopped" to PlaybackProblem(PlaybackProblemKind.StoppedWorking, minutesIn = 12, hasNextSource = true),
        "start" to PlaybackProblem(PlaybackProblemKind.DidNotStart, hasNextSource = true),
        "decode" to PlaybackProblem(PlaybackProblemKind.CannotDecode, hasNextSource = true),
        "download" to PlaybackProblem(PlaybackProblemKind.DamagedDownload),
        "torbox-trouble" to PlaybackProblem(PlaybackProblemKind.NoneWouldPlay, triedCount = 3, fromTorbox = true),
        "torbox-fine" to PlaybackProblem(PlaybackProblemKind.StoppedWorking, minutesIn = 12, hasNextSource = true, fromTorbox = true),
        "torbox-silent" to PlaybackProblem(PlaybackProblemKind.DidNotStart, fromTorbox = true),
        "not-out-yet" to PlaybackProblem(PlaybackProblemKind.NotOutYet, releaseDate = "18 December 2026"),
        "other-titles" to PlaybackProblem(PlaybackProblemKind.OnlyOtherTitles),
    )

    @Test
    fun renderEveryProblem() {
        outputDir.mkdirs()
        for ((name, problem) in problems) {
            for ((width, height) in listOf(412 to 915, 915 to 412, 1180 to 820, 1600 to 900)) {
                val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
                    NuvioTheme(darkTheme = true, appTheme = AppTheme.WHITE, amoled = false) {
                        PlaybackProblemScreen(
                            problem = problem,
                            onAction = {},
                            title = "Baki",
                            episodeCode = "S1 E1",
                            sourceLabel = "1080p · WEB-DL · TorBox",
                            onCopyDetails = {},
                            onReport = {},
                            torbox = when (name) {
                                "torbox-trouble" -> TorboxState.Trouble
                                "torbox-fine" -> TorboxState.Fine
                                else -> TorboxState.Unknown
                            },
                        )
                    }
                }
                try {
                    scene.render(0L)
                    val file = File(outputDir, "$name-${width}x$height.png")
                    file.writeBytes(scene.render(500_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
                    assertTrue(file.length() > 0)
                } finally {
                    scene.close()
                }
            }
        }
    }
}
