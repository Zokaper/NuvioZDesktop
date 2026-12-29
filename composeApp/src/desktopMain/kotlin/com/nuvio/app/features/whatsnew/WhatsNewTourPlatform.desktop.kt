package com.nuvio.app.features.whatsnew

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nuvio.app.controller.ControllerDirection
import com.nuvio.app.controller.ControllerEvent
import com.nuvio.app.controller.ControllerFocusEngine
import com.nuvio.app.controller.XboxButton
import com.nuvio.app.core.ui.ComposePopupFocus
import com.nuvio.app.core.ui.PlatformBackHandler

@Composable
internal actual fun WhatsNewTourDialog(input: WhatsNewTourInput, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = input.onBack,
        properties = DialogProperties(
            // Escape comes through PlatformBackHandler: the app's key dispatcher sees it before Compose.
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        TourInputBridge(input)
        content()
    }
}

/**
 * The arrow keys and the controller go through [ControllerFocusEngine], which would move the ring on
 * the Home behind the tour. While the tour is open it gets them first, and whatever it does not use
 * moves Compose focus inside this dialog.
 */
@Composable
internal fun TourInputBridge(input: WhatsNewTourInput) {
    val current by rememberUpdatedState(input)
    val focusManager = LocalFocusManager.current
    PlatformBackHandler(enabled = true) { current.onBack() }
    DisposableEffect(focusManager) {
        ComposePopupFocus.push(focusManager)
        val deferred = ControllerFocusEngine.deferNavigationToCompose
        ControllerFocusEngine.deferNavigationToCompose = true
        ControllerFocusEngine.clearFocus()
        ControllerFocusEngine.setPlayerEventHandler { event -> tourUses(event, current) }
        onDispose {
            ControllerFocusEngine.setPlayerEventHandler(null)
            ControllerFocusEngine.deferNavigationToCompose = deferred
            ComposePopupFocus.pop(focusManager)
        }
    }
}

internal fun tourUses(event: ControllerEvent, input: WhatsNewTourInput): Boolean = when (event) {
    is ControllerEvent.Navigate -> when (event.direction) {
        ControllerDirection.Left -> input.onPrevious()
        ControllerDirection.Right -> input.onNext()
        ControllerDirection.Up -> input.onScroll(-1f)
        ControllerDirection.Down -> input.onScroll(1f)
    }
    is ControllerEvent.ButtonPressed -> when (event.button) {
        XboxButton.LB -> input.onPrevious()
        XboxButton.RB -> input.onNext()
        // A presses the focused button and B closes; search, the menu and the rest stay behind the tour.
        XboxButton.A, XboxButton.B -> false
        else -> true
    }
    is ControllerEvent.AnalogScroll -> input.onScroll(event.dy * 0.25f)
    else -> false
}

/** Compose Desktop has no way to read the system's animation setting. */
@Composable
internal actual fun rememberReducedMotion(): Boolean = false
