package com.nuvio.app.features.playback

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object PlaybackRecoveryStorage {
    private const val payloadKey = "playback_recovery_payload"
    private val store = DesktopStorage.store("nuvio_playback_recovery")

    actual fun loadPayload(): String? =
        store.getString(ProfileScopedKey.of(payloadKey))

    actual fun savePayload(payload: String) {
        store.putString(ProfileScopedKey.of(payloadKey), payload)
    }
}
