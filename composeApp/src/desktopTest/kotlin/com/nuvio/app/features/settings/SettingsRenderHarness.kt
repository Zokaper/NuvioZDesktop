package com.nuvio.app.features.settings

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.nuvio.app.core.ui.AppTheme
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.desktopUiScaleForWindow
import com.nuvio.app.promo.VirtualClockDispatcher
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * Every page of Settings as the desktop app shows it, as PNGs in `composeApp/build/settings-render/`:
 * the menu with the page beside it, and the narrow window's one page at a time. Asserts only that each
 * one draws; the pictures are for reading. No network here, so artwork is missing.
 */
class SettingsRenderHarness {
    @Test
    fun renderEveryPage() {
        val out = File("build/settings-render").also { it.mkdirs() }
        val failures = mutableListOf<String>()
        // Tall, so that a page is seen whole instead of its first screen.
        for ((width, height) in listOf(1280 to 820, 1280 to 2400, 420 to 2400)) {
            for (page in SettingsPage.entries) runCatching {
                val clock = VirtualClockDispatcher()
                val scene = ImageComposeScene(width, height, Density(1f), clock) {
                    NuvioTheme(
                        darkTheme = true, appTheme = AppTheme.WHITE, amoled = false,
                        desktopUiScale = if (height > 1000) 1f else desktopUiScaleForWindow(width.toFloat(), height.toFloat()),
                    ) { SettingsScreen(requestedPageName = page.name) }
                }
                try {
                    scene.render(0).close()
                    clock.pump()
                    for (ms in listOf(100L, 400L, 1_000L)) {
                        clock.advanceTo(ms)
                        scene.render(ms * 1_000_000L).close()
                    }
                    clock.pump()
                    scene.render(1_500_000_000L).use { image ->
                        image.encodeToData(EncodedImageFormat.PNG)!!.use { File(out, "${width}x$height-${page.name}.png").writeBytes(it.bytes) }
                    }
                } finally {
                    // Taking a whole scene down now and then fails inside Compose ("LayoutNode not found in RectList"). The picture is made by then.
                    runCatching { scene.close() }
                }
            }.onFailure {
                it.printStackTrace()
                failures += "$width ${page.name}: $it"
            }
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }
}
