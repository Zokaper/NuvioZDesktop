package com.nuvio.app.features.setup

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Going on is always the footer: Next once something can play, a quiet "Later" until then. People press a
 * big Next without reading, and on Sources that leaves them with an app that plays nothing.
 */
class SetupAdvanceTest {
    @Test fun nothingWorkingYetOffersLaterNotNext() {
        listOf(SetupSourcesStatus.None, SetupSourcesStatus.NeedsAttention, SetupSourcesStatus.Checking).forEach { status ->
            assertEquals(SetupAdvance.Later, setupAdvanceFor(SetupStep.Sources, desktopSetupValues(sourcesStatus = status)), "$status")
        }
    }

    @Test fun workingSourcesGoOnWithNext() {
        listOf(SetupSourcesStatus.Recommended, SetupSourcesStatus.Custom).forEach { status ->
            assertEquals(SetupAdvance.Shown, setupAdvanceFor(SetupStep.Sources, desktopSetupValues(sourcesStatus = status)), "$status")
        }
    }

    @Test fun aSourceSetUpDuringThisVisitIsEnough() {
        val state = SetupSourcesState(configuredName = "AIOStreams Z")
        assertEquals(SetupAdvance.Shown, setupAdvanceFor(SetupStep.Sources, desktopSetupValues(sources = state)))
    }

    @Test fun everyOtherStepKeepsNext() {
        SetupStep.entries.filter { it != SetupStep.Sources }.forEach { step ->
            assertEquals(SetupAdvance.Shown, setupAdvanceFor(step, desktopSetupValues()))
        }
    }
}
