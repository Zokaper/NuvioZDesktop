package com.nuvio.app.features.whatsnew

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nuvio.app.controller.ControllerDirection
import com.nuvio.app.controller.ControllerEvent
import com.nuvio.app.controller.ControllerFocusEngine
import com.nuvio.app.controller.XboxButton
import com.nuvio.app.core.ui.DesktopEscapeShortcut
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The tour through the real dialog: its buttons, the arrow keys, a controller, and leaving it. */
class WhatsNewTourTest {
    @get:Rule
    val compose = createComposeRule()

    private val everywhere = ChangelogPlatform.entries.toSet()
    private val ship = ChangelogPlatform.entries.associateWith { ChangelogShip("1.0", 9, "2027-01-02") }

    private fun page(title: String, scene: ChangelogTourScene, on: Set<ChangelogPlatform> = everywhere) =
        ChangelogEntry(ChangelogCategory.FEATURE, on, title, "$title body", tour = ChangelogTourPage(scene, "$title how"))

    private val big = ChangelogEvent(
        9, ship,
        listOf(
            page("First", ChangelogTourScene.INTERNET_RECOVERY),
            page("Second", ChangelogTourScene.CALENDAR),
            ChangelogEntry(ChangelogCategory.FIX, everywhere, "A small fix"),
        ),
    )
    private val small = ChangelogEvent(8, ship, listOf(ChangelogEntry(ChangelogCategory.FIX, everywhere, "An older fix")))

    private var open by mutableStateOf(true)
    private var finished = 0

    private fun show(events: List<ChangelogEvent>, dismissible: Boolean = false) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NuvioTheme {
                if (open) {
                    WhatsNewScreen(
                        versionName = "1.0",
                        events = whatsNewEventsUi(events, ChangelogPlatform.DESKTOP),
                        onContinue = { finished++; open = false },
                        dismissible = dismissible,
                        showHistory = false,
                    )
                }
            }
        }
        settle()
    }

    /** The scenes never stop asking for frames, so waiting for idle would wait for the whole scene. */
    private fun settle() = compose.mainClock.advanceTimeBy(2_000)

    private fun press(event: ControllerEvent): Boolean {
        val used = compose.runOnUiThread { ControllerFocusEngine.handleEvent(event) }
        settle()
        return used
    }

    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())

    @Test
    fun nextWalksToTheListAndDoneFinishes() {
        show(listOf(big, small))
        compose.onNodeWithText("First body").assertIsDisplayed()
        compose.onNodeWithText("First how").assertIsDisplayed()
        button("Next").assertIsFocused().performClick()
        settle()
        compose.onNodeWithText("Second body").assertIsDisplayed()
        button("Next").performClick()
        settle()
        compose.onNodeWithText("A small fix").assertIsDisplayed()
        // Updates missed in between are listed too.
        compose.onNodeWithText("BUG FIXES (1)").assertExists()
        assertEquals(0, finished)
        button("Done").performClick()
        settle()
        assertEquals(1, finished)
    }

    @Test
    fun closeSkipAndEscapeAllLeaveOnce() {
        show(listOf(big))
        button("Skip").performClick()
        settle()
        compose.onNodeWithText("A small fix").assertIsDisplayed()
        compose.onNodeWithContentDescription("First").performClick()
        settle()
        compose.onNodeWithText("First body").assertIsDisplayed()
        compose.runOnUiThread { assertNotNull(DesktopEscapeShortcut.onBack).invoke() }
        settle()
        assertEquals(1, finished)
        compose.runOnUiThread { open = true }
        settle()
        compose.onNodeWithContentDescription("Close").performClick()
        settle()
        assertEquals(2, finished)
        // Nothing keeps listening once the tour is gone.
        assertNull(DesktopEscapeShortcut.onBack)
        assertFalse(ControllerFocusEngine.deferNavigationToCompose)
    }

    @Test
    fun arrowsAndBumpersTurnPages() {
        show(listOf(big))
        assertFalse(press(ControllerEvent.Navigate(ControllerDirection.Left)), "nothing before the first page")
        assertTrue(press(ControllerEvent.Navigate(ControllerDirection.Right)))
        compose.onNodeWithText("Second body").assertIsDisplayed()
        assertTrue(press(ControllerEvent.ButtonPressed(XboxButton.RB)))
        compose.onNodeWithText("A small fix").assertIsDisplayed()
        assertTrue(press(ControllerEvent.Navigate(ControllerDirection.Down)), "the list takes up and down")
        assertTrue(press(ControllerEvent.ButtonPressed(XboxButton.LB)))
        compose.onNodeWithText("Second body").assertIsDisplayed()
        assertFalse(press(ControllerEvent.ButtonPressed(XboxButton.A)), "A is left for the focused button")
        assertTrue(press(ControllerEvent.ButtonPressed(XboxButton.B)))
        assertEquals(1, finished)
    }

    @Test
    fun aSmallUpdateKeepsTheOrdinaryScreen() {
        show(listOf(small))
        compose.onNodeWithText("Skip").assertDoesNotExist()
        button("Done").assertIsDisplayed()
    }

    @Test
    fun settingsShowsTheListAndReplaysTheTour() {
        show(listOf(big, small), dismissible = true)
        compose.onNodeWithText("Skip").assertDoesNotExist()
        button("Show the tour").performClick()
        settle()
        compose.onNodeWithText("First body").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").performClick()
        settle()
        assertEquals(0, finished)
        button("Show the tour").assertIsDisplayed()
    }

    @Test
    fun everySceneHasItsPictures() {
        val folder = File("src/commonMain/composeResources/files/whatsnew")
        val used = ChangelogTourScene.entries.flatMap { it.spec.art + it.spec.thumbnail }.toSet()
        assertEquals(emptyList(), used.filterNot { File(folder, "tour-$it.webp").isFile })
        val shipped = folder.list().orEmpty().filter { it.startsWith("tour-") }.map { it.removePrefix("tour-").removeSuffix(".webp") }
        assertEquals(emptyList(), shipped - used, "unused pictures")
    }
}
