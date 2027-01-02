package com.nuvio.app.features.setup

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import com.nuvio.app.promo.VirtualClockDispatcher
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.AppTheme
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.desktopUiScaleForWindow
import com.nuvio.app.features.player.SubtitleStyleState
import com.nuvio.app.features.player.skip.AutoSkipSegmentType
import com.nuvio.app.features.settings.DesktopNavigationLayout
import com.nuvio.app.features.settings.NavBarStyle
import com.nuvio.app.features.streams.StreamBackgroundMode
import com.nuvio.app.features.streams.StreamBadgePlacement
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * Renders the previews Settings and Device Setup draw beside their choices, and writes PNGs.
 *
 * The same contract as `SetupWizardRenderHarness`, and for the same reason: nothing else executes
 * this Compose code, and a layout defect is only visible by looking. Every scene must compose and
 * render without throwing (asserted); the PNGs are for reading.
 *
 * ```
 * ./gradlew :composeApp:desktopTest --tests "*AdvancedSetupRenderHarness"
 * # then read composeApp/build/advanced-setup-render/
 * ```
 *
 * - the previews on their own in every palette. The pages they sit on are `SetupWizardRenderHarness`'s
 *   and `SettingsRenderHarness`'s.
 *
 * ⚠ Artwork is missing (no network, Coil resolves nothing): judge layout here, artwork on a device.
 */
class AdvancedSetupRenderHarness {

    private val outputDir = File("build/advanced-setup-render")

    private fun platformDensityFor(widthDp: Int): Float = if (widthDp >= 2000) 1f else 2f

    @Test
    fun renderEveryPreview() {
        outputDir.mkdirs()
        val failures = mutableListOf<String>()

        for (theme in AppTheme.entries) {
            render("specimens-${theme.name.lowercase()}", 1280, 820, theme, failures) {
                AdvancedPreviewFrame(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Column {
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(300.dp)) {
                            SpecimenPlayerChrome(
                                legacyLayout = false, showLayoutChoice = true, pauseOverlay = true, loadingOverlay = true,
                                contentWarnings = true, desktop = false,
                            )
                        }
                        SpecimenSkipTimeline(
                            skipIntro = true, autoSkip = setOf(AutoSkipSegmentType.RECAP), showNextEpisode = true,
                            autoPlayNext = false, thresholdMode = com.nuvio.app.features.player.skip.NextEpisodeThresholdMode.PERCENTAGE,
                            thresholdPercent = 95f, thresholdMinutes = 2f,
                        )
                        SpecimenFriendActivity(socialEnabled = true, shareWatchingNow = true, shareWatched = false)
                    }
                }
            }
            render("specimens-b-${theme.name.lowercase()}", 1280, 820, theme, failures) {
                AdvancedPreviewFrame(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Column {
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(220.dp)) {
                            SpecimenSubtitles(
                                style = SubtitleStyleState(outlineEnabled = true, bold = true),
                                renderer = com.nuvio.app.features.player.SubtitleRenderer.ExoPlayer,
                                desktop = false,
                            )
                        }
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(260.dp)) {
                            SpecimenSourceList(
                                backgroundMode = StreamBackgroundMode.Cinematic, showSizeBadges = true,
                                badgePlacement = StreamBadgePlacement.TOP, showAddonLogo = true,
                            )
                        }
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(300.dp)) {
                            SpecimenMetadata(enriched = true, desktop = false)
                        }
                    }
                }
            }
            render("specimens-c-${theme.name.lowercase()}", 1280, 820, theme, failures) {
                AdvancedPreviewFrame(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Column {
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(300.dp)) {
                            SpecimenDesktopNavigation(
                                layout = DesktopNavigationLayout.Sidebar, style = NavBarStyle.EXPANDED,
                                heroEnabled = true, socialEnabled = true, glowEnabled = true,
                            )
                        }
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(300.dp)) {
                            SpecimenDesktopNavigation(
                                layout = DesktopNavigationLayout.TopBar, style = NavBarStyle.EXPANDED,
                                heroEnabled = false, socialEnabled = true, glowEnabled = true,
                            )
                        }
                        SpecimenIosTabBar(liquidGlass = true)
                        SpecimenTracking()
                    }
                }
            }
        }

        // Device Setup's borrowed player step, as the wizard draws its band on a phone.
        for ((w, h) in listOf(360 to 740, 420 to 900)) {
            render("device-player-android-${w}x$h", w, h, AppTheme.WHITE, failures) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(250.dp)) {
                    AdvancedPreviewFrame(Modifier.fillMaxSize(), interactive = true) {
                        SpecimenPlayerTouch(
                            legacyLayout = true, showLayoutChoice = true, gestures = true,
                            holdToSpeed = true, holdSpeed = 2f, interactive = true,
                        )
                    }
                }
            }
        }

        if (failures.isNotEmpty()) {
            fail("Previews failed to render:\n" + failures.joinToString("\n"))
        }
    }

    private fun render(
        name: String,
        widthDp: Int,
        heightDp: Int,
        theme: AppTheme,
        failures: MutableList<String>,
        /** Wall-clock time for network images to arrive before the frame that is kept. */
        imageWaitMs: Long = 0L,
        content: @Composable (windowWidth: androidx.compose.ui.unit.Dp) -> Unit,
    ) {
        val density = Density(platformDensityFor(widthDp))
        runCatching {
            val clock = VirtualClockDispatcher()
            val scene = ImageComposeScene(
                width = (widthDp * density.density).toInt(),
                height = (heightDp * density.density).toInt(),
                density = density,
                coroutineContext = clock,
            ) {
                NuvioTheme(
                    darkTheme = true,
                    appTheme = theme,
                    amoled = false,
                    desktopUiScale = desktopUiScaleForWindow(widthDp.toFloat(), heightDp.toFloat()),
                ) {
                    BoxWithConstraints(Modifier.fillMaxSize()) { content(maxWidth) }
                }
            }
            try {
                scene.render(0).close()
                if (imageWaitMs > 0) {
                    Thread.sleep(imageWaitMs)
                    scene.render(500_000_000L).close()
                }
                clock.advanceTo(1_000L)
                scene.render(1_000_000_000L).use { image ->
                    image.encodeToData(EncodedImageFormat.PNG).use { data ->
                        File(outputDir, "$name.png").writeBytes(
                            data?.bytes ?: error("encodeToData returned null"),
                        )
                    }
                }
            } finally {
                scene.close()
            }
        }.onFailure { error ->
            error.printStackTrace()
            failures += "$name: ${error::class.simpleName}: ${error.message}"
        }
    }
}
