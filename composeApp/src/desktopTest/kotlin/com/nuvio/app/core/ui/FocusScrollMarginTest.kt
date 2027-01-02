package com.nuvio.app.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import com.nuvio.app.controller.LocalIsControllerNavigationActive
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A 200 dp list of 40 dp rows: row 4 is the last one that is fully on the screen. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
class FocusScrollMarginTest {
    @get:Rule
    val compose = createComposeRule()
    private val scroll = ScrollState(0)
    private val requester = FocusRequester()
    private val clicked = mutableListOf<Int>()

    private fun show(navigating: Boolean) = compose.setContent {
        CompositionLocalProvider(LocalIsControllerNavigationActive provides navigating) {
            CompositionLocalProvider(LocalBringIntoViewSpec provides rememberFocusBringIntoViewSpec()) {
                Column(Modifier.size(200.dp).verticalScroll(scroll)) {
                    repeat(12) { row ->
                        Box(
                            Modifier.fillMaxWidth().height(40.dp).testTag("row $row")
                                .then(if (row == 4) Modifier.focusRequester(requester) else Modifier)
                                .clickable { clicked += row },
                        )
                    }
                }
            }
        }
    }

    @Test
    fun aSlowClickNearTheEdgeReachesItsRow() {
        show(navigating = false)
        compose.onNodeWithTag("row 4").performMouseInput { moveTo(center); press() }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        compose.onNodeWithTag("row 4").performMouseInput { release() }
        compose.runOnIdle {
            assertEquals(listOf(4), clicked)
            assertEquals(0, scroll.value)
        }
    }

    @Test
    fun aControllerStillSeesWhatComesNext() {
        show(navigating = true)
        compose.runOnIdle { requester.requestFocus() }
        compose.runOnIdle { assertTrue(scroll.value > 0) }
    }
}
