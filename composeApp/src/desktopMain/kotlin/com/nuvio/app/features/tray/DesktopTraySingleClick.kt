package com.nuvio.app.features.tray

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.nuvio.app.features.player.desktop.DesktopHostOs
import java.awt.SystemTray
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent

/**
 * One left click on the tray icon opens Nuvio, as in Steam and Discord. Compose's `Tray` offers only AWT's
 * action event, which on Windows is a **double** click, so a single one did nothing at all.
 *
 * Call it right after `Tray`, which owns the icon. Windows only: a click on a macOS menu-bar icon opens its
 * menu, and Linux desktops differ. The second click of a double still arrives as the action; opening twice
 * is the same as opening once.
 */
@Composable
internal fun DesktopTraySingleClick(onClick: () -> Unit) {
    if (DesktopHostOs.current != DesktopHostOs.WINDOWS) return
    val open by rememberUpdatedState(onClick)
    DisposableEffect(Unit) {
        val icon = runCatching { SystemTray.getSystemTray().trayIcons.lastOrNull() }.getOrNull()
        val listener = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.button == MouseEvent.BUTTON1) open()
            }
        }
        icon?.addMouseListener(listener)
        onDispose { icon?.removeMouseListener(listener) }
    }
}
