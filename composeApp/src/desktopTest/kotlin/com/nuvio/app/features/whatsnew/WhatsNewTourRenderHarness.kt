package com.nuvio.app.features.whatsnew

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.nuvio.app.core.ui.AppTheme
import com.nuvio.app.core.ui.NuvioTheme
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assume.assumeTrue
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.test.Test
import kotlin.test.fail

/**
 * The What's New tour as it ships, from the real `changelog.json`, at chosen moments of every scene.
 *
 * ```
 * ./gradlew :composeApp:desktopTest --tests "*WhatsNewTourRenderHarness" --rerun
 * # PNGs land in timestamped subfolders of composeApp/build/whatsnew-tour-render/
 * ```
 */
class WhatsNewTourRenderHarness {
    private val outputDir = File("build/whatsnew-tour-render", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")))
    private val withTour = ChangelogCatalog.parse(File("src/commonMain/composeResources/files/changelog.json").readText())
        .firstOrNull { event -> event.entries.any { it.tour != null } }
    private val event get() = checkNotNull(withTour)

    /** The moments worth a look, in ms on the scene's own clock. */
    private val moments = mapOf(
        ChangelogTourScene.INTERNET_RECOVERY to listOf(3_000f),
        ChangelogTourScene.SOURCE_SWITCH to listOf(2_500f, 6_000f),
        ChangelogTourScene.SUBTITLE_SYNC to listOf(1_200f, 6_000f),
        ChangelogTourScene.CALENDAR to listOf(0f, 1_000f, 1_300f, 5_000f),
        ChangelogTourScene.CONTROLLER to listOf(2_360f, 3_200f),
    )

    @Test
    fun renderTheTour() {
        // A release may have only the plain list: then there is nothing to draw.
        assumeTrue("No tour in changelog.json", withTour != null)
        outputDir.mkdirs()
        val failures = mutableListOf<String>()
        render("window-1600x1000", 1600, 1000, 1f, ChangelogPlatform.DESKTOP, failures)
        render("window-1040x680", 1040, 680, 1f, ChangelogPlatform.DESKTOP, failures)
        render("phone-412x915", 412, 915, 2f, ChangelogPlatform.ANDROID, failures)
        render("small-phone-360x640", 360, 640, 2f, ChangelogPlatform.ANDROID, failures)
        render("large-text-390x844", 390, 844, 2f, ChangelogPlatform.IOS, failures, fontScale = 1.5f)
        render("phone-on-its-side-844x390", 844, 390, 2f, ChangelogPlatform.IOS, failures)
        render("tablet-820x1180", 820, 1180, 1f, ChangelogPlatform.IOS, failures)
        renderSettingsList(failures)
        renderUpdateList("update-list-window", 1000, 900, 1f, failures)
        renderUpdateList("update-list-phone", 412, 915, 2f, failures)
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    /** Settings -> What's New: the list, with the button that plays the tour again. */
    private fun renderSettingsList(failures: MutableList<String>) = runCatching {
        val scene = ImageComposeScene(1000, 900, Density(1f)) {
            NuvioTheme(darkTheme = true, appTheme = AppTheme.WHITE, amoled = false, desktopUiScale = 1f) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
                    WhatsNewContent("1.1.0-z1", whatsNewEventsUi(listOf(event), ChangelogPlatform.DESKTOP), onContinue = {}, showHistory = false, onShowTour = {})
                }
            }
        }
        try {
            repeat(20) { scene.render(it * 16_000_000L); Thread.sleep(50) }
            File(outputDir, "settings-list.png").writeBytes(scene.render(400_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }.onFailure { failures += "settings-list: ${it.message}" }

    /** After an update without a tour: the plain list, with the new-settings card on top. */
    private fun renderUpdateList(name: String, width: Int, height: Int, density: Float, failures: MutableList<String>) = runCatching {
        val small = event.copy(image = null, summary = null, entries = event.entries.filter { it.tour == null }.map { it.copy(action = null) })
        val scene = ImageComposeScene((width * density).toInt(), (height * density).toInt(), Density(density)) {
            NuvioTheme(darkTheme = true, appTheme = AppTheme.WHITE, amoled = false, desktopUiScale = 1f) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
                    WhatsNewContent("1.1.1-z1", whatsNewEventsUi(listOf(small), ChangelogPlatform.DESKTOP), onContinue = {}, showHistory = false, onReviewSettings = {})
                }
            }
        }
        try {
            repeat(20) { scene.render(it * 16_000_000L); Thread.sleep(50) }
            File(outputDir, "$name.png").writeBytes(scene.render(400_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }.onFailure { failures += "$name: ${it.message}" }

    private fun render(name: String, width: Int, height: Int, density: Float, platform: ChangelogPlatform, failures: MutableList<String>, fontScale: Float = 1f) {
        val ui = whatsNewEventsUi(listOf(event), platform).single()
        val state = WhatsNewTourState(ui.tour.size)
        val art = TourArt()
        runBlocking { ui.scenes.forEach { art.load(it.spec.art + it.spec.thumbnail) } }
        runCatching {
            val scene = ImageComposeScene((width * density).toInt(), (height * density).toInt(), Density(density)) {
                NuvioTheme(darkTheme = true, appTheme = AppTheme.WHITE, amoled = false, desktopUiScale = 1f) {
                    CompositionLocalProvider(
                        LocalDensity provides Density(LocalDensity.current.density, fontScale),
                        LocalContentColor provides MaterialTheme.colorScheme.onBackground,
                    ) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
                            WhatsNewTourContent(
                                versionName = "1.1.0-z1", event = ui, state = state, onFinish = {},
                                panel = platform == ChangelogPlatform.DESKTOP, playing = false, art = art, onReviewSettings = {},
                            )
                        }
                    }
                }
            }
            var now = 0L
            fun run(ms: Int) = repeat(ms / 16) { now += 16_000_000L; scene.render(now) }
            fun save(shot: String) {
                now += 16_000_000L
                val data = scene.render(now).encodeToData(EncodedImageFormat.PNG) ?: error("encodeToData returned null")
                File(outputDir, "$name-$shot.png").writeBytes(data.bytes)
            }
            try {
                // The strings load on another thread, in real time.
                repeat(10) { run(16); Thread.sleep(50) }
                ui.tour.forEachIndexed { index, item ->
                    val key = item.tour!!.scene
                    if (index > 0) {
                        state.goTo(index)
                        if (index == 1) { run(250); save("$index-turning"); }
                    }
                    run(2_000)
                    moments.getValue(key).forEach { at ->
                        state.clocks[index].floatValue = at
                        save("${index + 1}-${key.key}-${at.toInt()}")
                    }
                }
                state.goTo(ui.tour.size)
                run(2_000)
                save("list")
            } finally {
                scene.close()
            }
        }.onFailure { failures += "$name: ${it::class.simpleName}: ${it.message}" }
    }
}
