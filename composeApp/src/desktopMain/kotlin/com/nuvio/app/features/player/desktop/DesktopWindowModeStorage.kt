package com.nuvio.app.features.player.desktop

import com.nuvio.app.core.storage.DesktopStorage

/**
 * Persists desktop window mode/geometry across launches:
 * - whether the app was last closed in fullscreen mode
 * - the last windowed (non-fullscreen) position and size
 *
 * This is intentionally a global (non profile-scoped) preference: it reflects
 * the state of the OS window itself rather than per-user app data.
 */
internal data class DesktopWindowGeometry(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) {
    /**
     * ⚠ A window caught mid-teardown reports a sliver (158 x 37 was saved on 2026-11-05), and
     * restoring it leaves an app that opens every time but cannot be seen or used.
     */
    val isUsable: Boolean get() = width >= MIN_USABLE_WIDTH && height >= MIN_USABLE_HEIGHT

    private companion object {
        const val MIN_USABLE_WIDTH = 320f
        const val MIN_USABLE_HEIGHT = 240f
    }
}

internal object DesktopWindowModeStorage {
    private const val WasFullscreenKey = "was_fullscreen"
    private const val WasMaximizedKey = "was_maximized"
    private const val WindowXKey = "window_x"
    private const val WindowYKey = "window_y"
    private const val WindowWidthKey = "window_width"
    private const val WindowHeightKey = "window_height"
    private val store = DesktopStorage.store("nuvio_window_state")

    fun loadWasFullscreen(): Boolean =
        store.getBoolean(WasFullscreenKey) ?: false

    fun saveWasFullscreen(fullscreen: Boolean) {
        store.putBoolean(WasFullscreenKey, fullscreen)
    }

    fun loadWasMaximized(): Boolean? =
        store.getBoolean(WasMaximizedKey)

    fun saveWasMaximized(maximized: Boolean) {
        store.putBoolean(WasMaximizedKey, maximized)
    }

    fun loadWindowedGeometry(): DesktopWindowGeometry? {
        val x = store.getFloat(WindowXKey) ?: return null
        val y = store.getFloat(WindowYKey) ?: return null
        val width = store.getFloat(WindowWidthKey) ?: return null
        val height = store.getFloat(WindowHeightKey) ?: return null
        val geometry = DesktopWindowGeometry(x = x, y = y, width = width, height = height)
        if (!geometry.isUsable) return null
        val onScreen = runCatching {
            java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any { device ->
                val bounds = device.defaultConfiguration.bounds
                val centerX = x + width / 2
                val centerY = y + height / 2
                centerX >= bounds.x && centerX < bounds.x + bounds.width &&
                    centerY >= bounds.y && centerY < bounds.y + bounds.height
            }
        }.getOrDefault(true)
        if (!onScreen) return null
        return geometry
    }

    fun saveWindowedGeometry(geometry: DesktopWindowGeometry) {
        if (!geometry.isUsable) return
        store.putFloat(WindowXKey, geometry.x)
        store.putFloat(WindowYKey, geometry.y)
        store.putFloat(WindowWidthKey, geometry.width)
        store.putFloat(WindowHeightKey, geometry.height)
    }
}
