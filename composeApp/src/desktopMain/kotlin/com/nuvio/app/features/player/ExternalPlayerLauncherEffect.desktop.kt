package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.external_player_failed
import org.jetbrains.compose.resources.getString

@Composable
actual fun rememberExternalPlayerLauncher(
    onResult: (ExternalPlaybackResult?) -> Unit,
): (ExternalPlayerIntentResult.Success) -> Boolean {
    val scope = rememberCoroutineScope()
    val currentResult by rememberUpdatedState(onResult)
    return { intentResult ->
        val startedAt = System.nanoTime()
        val process = launchExternalPlayer(intentResult.intent) { result ->
            if (closedWithoutPlaying(intentResult.intent, result, (System.nanoTime() - startedAt) / 1_000_000L)) {
                NuvioToastController.show(getString(Res.string.external_player_failed))
            }
            if (scope.isActive) {
                currentResult(result)
            } else if (result != null) {
                recordExternalPlaybackProgress(result, null)
            }
        }
        process?.onExit()?.thenAccept { finished ->
            scope.launch {
                if (finished.exitValue() in 1..4) {
                    NuvioToastController.show(getString(Res.string.external_player_failed))
                }
            }
        }
        process != null
    }
}

/**
 * VLC and mpv leave with a success code when a link is dead, so the player used to close and nothing was said.
 * Only for players we follow: others may hand the link to a window that is already open and leave at once.
 */
internal fun closedWithoutPlaying(intent: Any, result: ExternalPlaybackResult?, ranForMs: Long): Boolean =
    result == null && ranForMs < 15_000L && (intent as? DesktopPlayerIntent)?.let {
        it.protocol != null && it.request.playbackSession != null
    } == true
