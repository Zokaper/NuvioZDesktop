package com.nuvio.app.features.report

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import com.nuvio.app.core.ui.AppTheme
import com.nuvio.app.core.ui.NuvioTheme
import org.jetbrains.skia.EncodedImageFormat
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

/** Draws every page of "Report a problem" at four sizes into `build/report-render`. Look at the pictures. */
class ReportRenderHarness {
    private val outputDir = File("build/report-render")

    @Test
    fun renderEveryPage() {
        outputDir.mkdirs()
        val log = (1..60).joinToString("\n") { "12:41:${it % 60} I/PlaybackStartup: source $it of 60 answered from https://tb-cdn.io/….mkv" }
        for ((width, height) in listOf(412 to 915, 915 to 412, 1180 to 820, 1600 to 900)) {
            val picture = picture(width, height)
            val written = "It froze after I skipped the intro, and the sound kept going."
            val pages = mapOf(
                "shake" to ReportUiState(ReportStep.ShakePrompt, ReportOrigin.Shake),
                "crash" to ReportUiState(ReportStep.CrashPrompt, ReportOrigin.Crash),
                "form" to ReportUiState(ReportStep.Form, ReportOrigin.Shake, written, picture),
                "form-empty" to ReportUiState(ReportStep.Form, ReportOrigin.Settings),
                "form-error" to ReportUiState(ReportStep.Form, ReportOrigin.PlaybackError, screenshot = picture),
                "form-failed" to ReportUiState(ReportStep.Form, ReportOrigin.Shake, written, picture, failed = true),
                "sending" to ReportUiState(ReportStep.Form, ReportOrigin.Shake, written, picture, sending = true),
                "whats-sent" to ReportUiState(ReportStep.WhatsSent),
                "log" to ReportUiState(ReportStep.Log, log = log),
                "sent" to ReportUiState(ReportStep.Sent),
                "saved" to ReportUiState(ReportStep.Saved),
            )
            for ((name, state) in pages) {
                val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
                    NuvioTheme(darkTheme = true, appTheme = AppTheme.WHITE, amoled = false) {
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF27506B), Color(0xFF0B0B0D))))) {
                            ReportSurface(state, ReportActions())
                        }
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

    private fun picture(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply {
            paint = GradientPaint(0f, 0f, java.awt.Color(0x3A7CA5), 0f, height.toFloat(), java.awt.Color(0x101820))
            fillRect(0, 0, width, height)
            dispose()
        }
        return ByteArrayOutputStream().also { ImageIO.write(image, "jpeg", it) }.toByteArray()
    }
}
