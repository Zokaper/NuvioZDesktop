package com.nuvio.app.features.setup

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.AppTheme
import com.nuvio.app.features.details.MetaEpisodeCardStyle
import com.nuvio.app.features.details.MetaScreenBackgroundMode
import com.nuvio.app.features.downloads.DownloadMode
import com.nuvio.app.features.downloads.DownloadPolicy
import com.nuvio.app.features.playback.PlaybackMode
import com.nuvio.app.features.watchprogress.ContinueWatchingSectionStyle
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** A desktop's answers, as the setup pages receive them. */
internal fun desktopSetupValues(
    playbackMode: PlaybackMode = PlaybackMode.STREAMLINED,
    downloadMode: DownloadMode = DownloadMode.ASSISTED,
    sources: SetupSourcesState = SetupSourcesState(),
    sourcesStatus: SetupSourcesStatus = SetupSourcesStatus.None,
    existingSourceName: String? = null,
    social: SetupSocialValues = SetupSocialValues(),
) = SetupPageValues(
    playbackMode = playbackMode,
    downloadMode = downloadMode,
    downloadPolicy = DownloadPolicy(mode = downloadMode),
    sources = sources,
    sourcesStatus = sourcesStatus,
    existingSourceName = existingSourceName,
    social = social,
    selectedTheme = AppTheme.WHITE,
    isPhone = false,
)

internal fun desktopSetupPlan(values: SetupPageValues, run: SetupWizardRun = SetupWizardRun.Full) = SetupWizardPlan(
    playbackModeName = values.playbackMode.name,
    downloadModeName = values.downloadMode.name,
    isPhone = false,
    run = run,
    offerDeviceNavigation = true,
    offerDeviceNotifications = true,
    offerThisComputer = true,
)

internal val desktopDeviceLive = AdvancedSetupLive(
    AdvancedSetupFacts(isDesktop = true, playbackModeName = PlaybackMode.STREAMLINED.name, startupAvailable = true, alertsAvailable = true),
    AdvancedSetupValues(),
)

/**
 * One setup page in the real desktop frame with the real body, as `SetupWizardScreen` puts them
 * together. That screen keeps its step in saved state, with no way in from outside.
 */
@Composable
internal fun SetupDesktopFrame(
    step: SetupStep,
    values: SetupPageValues,
    plan: SetupWizardPlan = desktopSetupPlan(values),
    actions: SetupSourcesActions = SetupSourcesActions(),
    onSocialAnswer: (Boolean) -> Unit = {},
    onChange: (SetupStep) -> Unit = {},
    onBack: () -> Unit = {},
    onAdvance: () -> Unit = {},
) {
    val advance = setupAdvanceFor(step, values)
    SetupWizardDesktopLayout(
        step = step,
        chrome = SetupChrome(
            title = setupStepTitle(step, values, plan),
            subtitle = setupStepSubtitle(step, values, plan),
            position = setupStepPosition(step, plan),
            total = setupWizardSteps(plan).size,
            nextLabel = stringResource(
                when {
                    advance == SetupAdvance.Later -> Res.string.zsetup_later
                    step == SetupStep.Done ->
                        if (plan.run == SetupWizardRun.Full && values.sourceMissing) Res.string.zsetup_look_around else Res.string.setup_done_finish
                    else -> Res.string.setup_next
                },
            ),
            canGoBack = previousSetupStep(step, plan) != null || values.sources.mode != SetupSourcesMode.Choice,
            advance = advance,
        ),
        downloadModeName = values.downloadMode.name,
        specimen = if (step == SetupStep.Theme) SetupSpecimen.Theme else SetupSpecimen.Page,
        onClose = null,
        playbackMode = values.playbackMode,
        posterWidthDp = 126,
        posterCornerRadiusDp = 8,
        landscapeCards = false,
        showCardTitles = true,
        heroEnabled = true,
        continueWatchingStyle = ContinueWatchingSectionStyle.Card,
        useEpisodeThumbnails = true,
        blurNextUp = false,
        backgroundMode = MetaScreenBackgroundMode.Cinematic,
        episodeCardStyle = MetaEpisodeCardStyle.Horizontal,
        blurUnwatchedEpisodes = false,
        tabLayout = false,
        nextUpLabel = "Next episode",
        topInset = 0.dp,
        bottomInset = 0.dp,
        onBack = onBack,
        onAdvance = onAdvance,
        modifier = Modifier.fillMaxSize(),
        customSpecimen = when {
            step == SetupStep.Theme -> null
            step in DeviceSteps -> {
                {
                    AdvancedPreviewFrame(Modifier.fillMaxSize(), interactive = true) {
                        AdvancedPanelPreview(step.devicePanel, desktopDeviceLive.facts, desktopDeviceLive.values, desktop = true)
                    }
                }
            }
            else -> {
                { SetupPagePreview(step, values, large = true) }
            }
        },
    ) {
        SetupStepBody(
            step = step,
            plan = plan,
            goingForward = true,
            values = values,
            deviceLive = desktopDeviceLive,
            meteredCapHeight = null,
            sourcesActions = actions,
            onSocialAnswer = onSocialAnswer,
            onSocialDraftChange = {},
            onSaveSocialHandle = {},
            onChange = onChange,
            onReviewSetup = null,
        )
    }
}

internal val DeviceSteps = setOf(SetupStep.DeviceNavigation, SetupStep.DeviceNotifications, SetupStep.ThisComputer)
