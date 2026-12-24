package com.nuvio.app.features.settings

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.player.ExternalPlayerPlatform
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopExternalPlayerSettingsTest {
    @Test
    fun playerChoiceRequiresAnInstalledAppAndSurvivesReload() {
        val store = DesktopStorage.store("nuvio_player_settings")
        val keys = listOf("desktop_external_player_enabled", "desktop_external_player_id").map { ProfileScopedKey.of(it) }
        val original = keys.associateWith(store::getString)
        try {
            PlayerSettingsStorage.saveExternalPlayerEnabled(true)
            PlayerSettingsStorage.saveExternalPlayerId("uninstalled")
            PlayerSettingsRepository.onProfileChanged()
            assertFalse(PlayerSettingsRepository.uiState.value.externalPlayerEnabled)

            val player = ExternalPlayerPlatform.availablePlayers().lastOrNull() ?: return
            PlayerSettingsRepository.setExternalPlayerId(player.id)
            PlayerSettingsRepository.setExternalPlayerEnabled(true)
            store.clearInMemory()
            PlayerSettingsRepository.onProfileChanged()
            assertTrue(PlayerSettingsRepository.uiState.value.externalPlayerEnabled)
            assertEquals(player.id, PlayerSettingsRepository.uiState.value.externalPlayerId)
        } finally {
            original.forEach { (key, value) -> store.putString(key, value) }
            PlayerSettingsRepository.onProfileChanged()
        }
    }
}
