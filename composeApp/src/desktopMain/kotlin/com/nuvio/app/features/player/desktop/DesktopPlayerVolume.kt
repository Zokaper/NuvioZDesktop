package com.nuvio.app.features.player.desktop

internal const val DESKTOP_PLAYER_MAX_VOLUME_LEVEL = 2f

internal fun Float.coerceDesktopPlayerVolumeLevel(): Float =
    coerceIn(0f, DESKTOP_PLAYER_MAX_VOLUME_LEVEL)

internal fun resolveDesktopPlayerVolumeLevel(
    requestedLevel: Float?,
    currentLevel: Float?,
    rememberedLevel: Float,
): Float =
    (requestedLevel ?: currentLevel ?: rememberedLevel).coerceDesktopPlayerVolumeLevel()

/**
 * The level a newly created native player starts at. Reopening a source, switching it and the next
 * episode each make a new one inside the same player screen, and muting is not saved, so without this
 * the sound came back at full volume.
 */
internal fun startingDesktopPlayerVolumeLevel(currentLevel: Float, rememberedLevel: Float): Float =
    if (currentLevel <= 0f) 0f else rememberedLevel.coerceDesktopPlayerVolumeLevel()
