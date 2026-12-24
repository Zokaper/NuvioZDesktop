package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.PartyStatusBridgePerson
import com.nuvio.app.features.player.PartyStatusBridgeState
import com.nuvio.app.features.player.PlayerControlsState
import com.nuvio.app.features.player.PlayerControlsZState
import com.nuvio.app.features.player.WatchTogetherBridgeInvite
import com.nuvio.app.features.player.WatchTogetherBridgePerson
import com.nuvio.app.features.player.WatchTogetherBridgeState
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class NativePlayerControlsJsonTest {
    @Test
    fun watchTogetherStateAndTheTransportLockReachTheNativeControlsPayload() {
        val payload = Json.parseToJsonElement(
            PlayerControlsState(
                z = PlayerControlsZState(
                    watchTogether = WatchTogetherBridgeState(
                        open = true,
                        stateName = "active",
                        badge = "incoming",
                        title = "Mayday",
                        joinPolicy = 2,
                        people = listOf(WatchTogetherBridgePerson("You", "", "#111111", true, true, "Playing", "ready")),
                        inviteTargets = listOf(WatchTogetherBridgeInvite(0, "Seraph", "", state = "sent")),
                        incomingVisible = true,
                        incomingName = "Ahmed \"A\"",
                    ),
                    socialNotificationVisible = true,
                    partyTransportLocked = true,
                    partyHostName = "Seraph",
                ),
            ).toControlsJson(isFullscreen = false),
        ).jsonObject

        val wt = payload.getValue("watchTogether").jsonObject
        assertEquals(true, wt.getValue("open").jsonPrimitive.boolean)
        assertEquals("active", wt.getValue("state").jsonPrimitive.content)
        assertEquals("incoming", wt.getValue("badge").jsonPrimitive.content)
        assertEquals("Mayday", wt.getValue("title").jsonPrimitive.content)
        assertEquals(2, wt.getValue("joinPolicy").jsonPrimitive.int)
        assertEquals("Ahmed \"A\"", wt.getValue("incomingName").jsonPrimitive.content)
        assertEquals("You", wt.getValue("people").jsonArray.single().jsonObject.getValue("name").jsonPrimitive.content)
        assertEquals("sent", wt.getValue("inviteTargets").jsonArray.single().jsonObject.getValue("state").jsonPrimitive.content)
        assertEquals(true, payload.getValue("socialNotificationVisible").jsonPrimitive.boolean)
        assertEquals(true, payload.getValue("partyTransportLocked").jsonPrimitive.boolean)
        assertEquals("Seraph", payload.getValue("partyHostName").jsonPrimitive.content)
        // Gone with the header policy pill and the centred end-of-party modal.
        assertFalse("presenceJoinPolicyVisible" in payload)
        assertFalse("partyEndedChoiceVisible" in payload)
        assertFalse("partyRoom" in payload)
    }

    @Test
    fun thePartyStatusPillReplacesTheBannerFieldsInThePayload() {
        val payload = Json.parseToJsonElement(
            PlayerControlsState(
                z = PlayerControlsZState(
                    partyStatus = PartyStatusBridgeState(
                        visible = true,
                        kind = "WaitingForBuffering",
                        text = "Waiting for Ahmed \"A\" to buffer",
                        detail = "Playback carries on by itself",
                        tone = "waiting",
                        action = "wtDontWait",
                        actionLabel = "Don't wait",
                        people = listOf(PartyStatusBridgePerson("Ahmed", "", "#8E24AA")),
                    ),
                ),
            ).toControlsJson(isFullscreen = false),
        ).jsonObject

        val status = payload.getValue("partyStatus").jsonObject
        assertEquals(true, status.getValue("visible").jsonPrimitive.boolean)
        assertEquals("Waiting for Ahmed \"A\" to buffer", status.getValue("text").jsonPrimitive.content)
        assertEquals("Playback carries on by itself", status.getValue("detail").jsonPrimitive.content)
        assertEquals("waiting", status.getValue("tone").jsonPrimitive.content)
        assertEquals("wtDontWait", status.getValue("action").jsonPrimitive.content)
        assertEquals("", status.getValue("secondaryAction").jsonPrimitive.content)
        assertEquals("#8E24AA", status.getValue("people").jsonArray.single().jsonObject.getValue("colorHex").jsonPrimitive.content)
        assertFalse("partyBannerVisible" in payload)
        assertFalse("partyBannerText" in payload)
    }

    @Test
    fun openingScaleSurvivesTheActualControlsPayloadWhileProgressRemainsBounded() {
        for (scale in listOf(0.75f, 1f, 1.4186993f, 2f)) {
            val payload = Json.parseToJsonElement(
                PlayerControlsState(z = PlayerControlsZState(openingScale = scale), openingProgress = 1.5f)
                    .toControlsJson(isFullscreen = false),
            ).jsonObject
            assertEquals(scale, payload.getValue("openingScale").jsonPrimitive.float)
            assertEquals(1f, payload.getValue("openingProgress").jsonPrimitive.float)
        }
    }

    @Test
    fun invalidOpeningScalesUseTheDefaultWithoutProducingInvalidJson() {
        for (scale in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val payload = Json.parseToJsonElement(
                PlayerControlsState(z = PlayerControlsZState(openingScale = scale)).toControlsJson(isFullscreen = false),
            ).jsonObject
            assertEquals(1f, payload.getValue("openingScale").jsonPrimitive.float)
        }
    }

    @Test
    fun aBoostedVolumeReachesThePageUncapped() {
        val payload = Json.parseToJsonElement(
            PlayerControlsState(volumeLevel = 1.5f).toControlsJson(isFullscreen = false),
        ).jsonObject
        assertEquals(1.5f, payload.getValue("volumeLevel").jsonPrimitive.float)
        assertEquals(true, "unmutedVolumeLevel" in payload)
    }
}
