package com.nuvio.app.features.settings

import androidx.compose.ui.ImageComposeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The reorganised Settings hub on desktop (setup + settings pass): search lands where the rows now
 * are. Desktop's own copy of `ZSettingsHubTest` - that one runs in the mobile repository's Android
 * host suite, which this repository cannot build - with desktop's navigation rows.
 */
class ZSettingsHubDesktopTest {

    private fun entries(runSetupAgain: Boolean = true): List<SettingsSearchEntry> {
        var result: List<SettingsSearchEntry> = emptyList()
        val scene = ImageComposeScene(width = 100, height = 100) {
            result = settingsSearchEntries(
                isTablet = true,
                pluginsEnabled = false,
                downloadsEnabled = true,
                notificationsEnabled = false,
                externalPlayerSupported = true,
                supportersContributorsPageEnabled = true,
                accountDeletionEnabled = false,
                personalMediaAddonCopyEnabled = false,
                liquidGlassNativeTabBarSupported = false,
                switchProfileAvailable = true,
                checkForUpdatesAvailable = true,
                runSetupAgainAvailable = runSetupAgain,
            )
        }
        try {
            scene.render()
        } finally {
            scene.close()
        }
        return result
    }

    private fun List<SettingsSearchEntry>.byKey(key: String): SettingsSearchEntry =
        assertNotNull(firstOrNull { it.key == key }, "no search entry '$key'")

    @Test
    fun whatIsGoneIsNotFound() {
        val keys = entries().map { it.key }
        // Android's glow, iOS's Liquid Glass and the iPhone's re-signing would be dead ends here.
        listOf("advanced-setup", "show-advanced-settings", "nav-bar-glow", "liquid-glass", "page-KeepNuvioWorking").forEach {
            assertFalse(it in keys, it)
        }
        assertFalse(entries(runSetupAgain = false).any { it.key == "run-setup-again" })
    }

    @Test
    fun whatOnlyAComputerHasIsFoundOnThePageItIsOn() {
        val all = entries()
        mapOf(
            "navigation" to SettingsPage.Navigation,
            "desktop-navigation" to SettingsPage.Navigation,
            "nav-bar-style" to SettingsPage.Navigation,
            "playback-decoder-priority" to SettingsPage.PlayerEngine,
            "playback-stream-mode" to SettingsPage.ChoosingFiles,
            "playback-preferred-audio" to SettingsPage.Language,
            "playback-auto-play-next" to SettingsPage.SkippingAndControls,
            "page-About" to SettingsPage.About,
        ).forEach { (key, page) -> assertEquals(SettingsSearchTarget.Page(page), all.byKey(key).target, key) }
        assertEquals("Go through setup again", all.byKey("run-setup-again").title)
        assertEquals("About and updates", all.byKey("check-updates").page)
    }

    @Test
    fun noRowIsLeftOnAPageThatWasTakenApart() {
        // Each row of these pages moved by name. One that upstream adds lands here until it has a home.
        val strays = entries().filter { zSearchHome(it.key) == null && (it.key.startsWith("playback-") || it.target == Technical && it.key != "advanced") }
        assertEquals(emptyList(), strays.map { it.key })
    }

    @Test
    fun aKeyIsUsedOnce() {
        val keys = entries().map { it.key }
        assertEquals(emptyList(), keys.groupBy { it }.filterValues { it.size > 1 }.keys.toList())
    }

    @Test
    fun aTitleIsListedOnceOnAPage() {
        // The page "Playback mode" and the question of that name on it are both worth finding.
        val twice = entries().filter { it.key != "playback" }.groupBy { it.title to it.page }.filterValues { it.size > 1 }
        assertEquals(emptyMap(), twice.mapValues { (_, same) -> same.map { it.key } })
    }

    @Test
    fun everyPageIsReachable() {
        assertEquals(SettingsPage.Integrations, SettingsPage.TraktAuthentication.parentPage)
        SettingsPage.entries.forEach { page ->
            var current: SettingsPage? = page
            var steps = 0
            while (current != null && current != SettingsPage.Root && steps < 8) {
                current = current.previousPage()
                steps++
            }
            assertTrue(page == SettingsPage.Root || current == SettingsPage.Root, "$page is not under Root")
        }
    }

    @Test
    fun ourPagesComeAfterUpstreams() {
        assertEquals(
            listOf(
                "Navigation", "About", "Downloads", "Language", "SkippingAndControls", "ThisDevice",
                "HomeRows", "PageParts", "ChoosingFiles", "PlayerEngine", "Buffering", "SoundOutput", "SubtitleLoading",
                "SkipTimes", "TmdbAndRatings", "PostersAndBadges", "MoreConnections", "CrashReports",
            ),
            SettingsPage.entries.dropWhile { it != SettingsPage.Navigation }.map { it.name },
        )
    }

    private companion object {
        /** Advanced settings is a list of pages now; no row is on it. */
        val Technical = SettingsSearchTarget.Page(SettingsPage.Advanced)
    }
}
