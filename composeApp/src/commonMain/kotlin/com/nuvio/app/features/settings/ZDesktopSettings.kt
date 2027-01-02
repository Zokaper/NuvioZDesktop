package com.nuvio.app.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.controller.audio.ControllerSoundSettings
import com.nuvio.app.controller.controllerInputEnabled
import com.nuvio.app.core.ui.AnimatedArtworkMode
import com.nuvio.app.core.ui.NuvioSegment
import com.nuvio.app.core.ui.NuvioSegmentedChoice
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.features.details.MetaScreenBackgroundMode
import com.nuvio.app.features.player.ExternalPlayerPlatform
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsUiState
import com.nuvio.app.features.player.formatPlaybackSpeedLabel
import com.nuvio.app.features.setup.SetupQuestion
import com.nuvio.app.isDesktop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * Nuvio Z: the rows of Settings that only the computer has, for the pages in `ZSettingsPages.kt` and
 * `ZSettingsAdvanced.kt`. Those two are shared with the phone's repository apart from the calls to these;
 * this file is not in it, because what it reads does not exist there.
 */

@Composable
internal fun ZDesktopHoldToSpeedRows(player: PlayerSettingsUiState) {
    var picking by remember { mutableStateOf(false) }
    val ours = !player.externalPlayerEnabled
    ZRows(
        {
            SettingsSwitchRow(
                title = stringResource(Res.string.settings_playback_hold_to_speed),
                description = stringResource(Res.string.settings_playback_hold_to_speed_description),
                checked = player.holdToSpeedEnabled,
                enabled = ours,
                isTablet = false,
                onCheckedChange = PlayerSettingsRepository::setHoldToSpeedEnabled,
            )
        },
        if (player.holdToSpeedEnabled && ours) {
            {
                ZNavRow(
                    stringResource(Res.string.settings_playback_hold_speed),
                    formatPlaybackSpeedLabel(player.holdToSpeedValue),
                ) { picking = true }
            }
        } else {
            null
        },
    )
    if (picking) {
        HoldToSpeedValueDialog(
            selectedSpeed = player.holdToSpeedValue,
            onSpeedSelected = {
                PlayerSettingsRepository.setHoldToSpeedValue(it)
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
internal fun ZDesktopAnimatedArtworkRow() {
    SetupQuestion(title = stringResource(Res.string.settings_poster_animated_artwork)) {
        NuvioSegmentedChoice(
            segments = listOf(
                NuvioSegment(stringResource(Res.string.settings_poster_animated_artwork_always), AnimatedArtworkMode.Always),
                NuvioSegment(stringResource(Res.string.settings_poster_animated_artwork_on_hover), AnimatedArtworkMode.OnHover),
                NuvioSegment(stringResource(Res.string.settings_poster_animated_artwork_off), AnimatedArtworkMode.Off),
            ),
            selected = rememberPosterCardStyleUiState().animatedArtworkMode,
            onSelected = PosterCardStyleRepository::setAnimatedArtworkMode,
        )
    }
}

@Composable
internal fun ZDesktopHomeBackgroundRow() {
    SetupQuestion(
        title = stringResource(Res.string.settings_meta_background_mode),
        detail = stringResource(Res.string.settings_homescreen_background_mode_description),
    ) {
        NuvioSegmentedChoice(
            segments = MetaScreenBackgroundMode.entries.map { NuvioSegment(stringResource(it.labelRes), it) },
            selected = rememberPosterCardStyleUiState().homeBackgroundMode,
            onSelected = PosterCardStyleRepository::setHomeBackgroundMode,
        )
    }
}

/** About the game controller plugged into this computer, so on its own page rather than a technical one. */
internal fun zControllerRows(): Array<(@Composable () -> Unit)?> = if (!ControllerSoundSettings.isSupported) {
    emptyArray()
} else {
    arrayOf(
        if (isDesktop) {
            {
                var input by remember { mutableStateOf(controllerInputEnabled) }
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_advanced_controller_input),
                    description = stringResource(Res.string.settings_advanced_controller_input_description),
                    checked = input,
                    isTablet = false,
                    onCheckedChange = {
                        controllerInputEnabled = it
                        input = it
                    },
                )
            }
        } else {
            null
        },
        {
            val sounds by remember {
                ControllerSoundSettings.ensureLoaded()
                ControllerSoundSettings.enabled
            }.collectAsStateWithLifecycle()
            SettingsSwitchRow(
                title = stringResource(Res.string.settings_advanced_controller_sounds),
                description = stringResource(Res.string.settings_advanced_controller_sounds_description),
                checked = sounds,
                isTablet = false,
                onCheckedChange = ControllerSoundSettings::setEnabled,
            )
        },
    )
}

/** Upstream's desktop rules (`PlaybackSettingsPage.kt`): any installed player, or one picked from disk. */
@Composable
internal fun ZDesktopExternalPlayerRows(player: PlayerSettingsUiState) {
    var pickingPlayer by remember { mutableStateOf(false) }
    var pickingApp by remember { mutableStateOf(false) }
    var apps by remember(pickingPlayer, pickingApp) { mutableStateOf(ExternalPlayerPlatform.availablePlayers()) }
    LaunchedEffect(pickingPlayer, pickingApp) {
        // Looks for installed players on disk, so off the UI thread.
        if (pickingPlayer || pickingApp) {
            apps = withContext(Dispatchers.Default) { ExternalPlayerPlatform.availablePlayers(refresh = true) }
        }
    }
    val external = player.externalPlayerEnabled
    val chosen = apps.firstOrNull { it.id == player.externalPlayerId }
    SettingsSection(title = stringResource(Res.string.zset_external_player), isTablet = false) {
        ZRows(
            {
                ZNavRow(
                    stringResource(Res.string.settings_playback_player_preference),
                    stringResource(
                        if (external) {
                            Res.string.settings_playback_player_preference_external
                        } else {
                            Res.string.settings_playback_player_preference_internal
                        },
                    ),
                ) { pickingPlayer = true }
            },
            {
                ZNavRow(
                    stringResource(Res.string.settings_playback_external_player_app),
                    chosen?.name ?: stringResource(
                        if (apps.isEmpty()) Res.string.settings_playback_external_player_custom else Res.string.settings_playback_not_set,
                    ),
                ) { pickingApp = true }
            },
            if (chosen?.supportsPlaybackOptions == true) {
                {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_playback_external_player_forward_subtitles),
                        description = stringResource(Res.string.settings_playback_external_player_forward_subtitles_description),
                        checked = player.externalPlayerForwardSubtitles,
                        isTablet = false,
                        onCheckedChange = PlayerSettingsRepository::setExternalPlayerForwardSubtitles,
                    )
                }
            } else {
                null
            },
        )
    }
    if (pickingPlayer) {
        PlayerPreferenceDialog(
            isExternal = external,
            canUseExternal = apps.isNotEmpty(),
            onPreferenceSelected = {
                if (it && chosen == null) PlayerSettingsRepository.setExternalPlayerId(apps.firstOrNull()?.id)
                PlayerSettingsRepository.setExternalPlayerEnabled(it)
                pickingPlayer = false
            },
            onDismiss = { pickingPlayer = false },
        )
    }
    if (pickingApp) {
        ExternalPlayerSelectionDialog(
            players = apps,
            selectedPlayerId = player.externalPlayerId,
            onPlayerSelected = {
                PlayerSettingsRepository.setExternalPlayerId(it)
                pickingApp = false
            },
            onDismiss = { pickingApp = false },
        )
    }
}
