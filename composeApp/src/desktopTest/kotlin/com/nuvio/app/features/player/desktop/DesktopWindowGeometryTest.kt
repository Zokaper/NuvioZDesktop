package com.nuvio.app.features.player.desktop

import java.awt.Insets
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopWindowGeometryTest {
    @Test
    fun primaryScreenUsesNativeMaximizeBounds() {
        assertNull(desktopMaximizedBounds(true, Rectangle(0, 0, 2327, 1309), Insets(0, 0, 44, 0)))
    }

    @Test
    fun secondaryScreenKeepsItsOwnTaskbarAndNegativeOrigin() {
        val screen = Rectangle(-1920, -120, 1920, 1080)
        val taskbar = Insets(0, 50, 0, 0)
        assertEquals(Rectangle(-1870, -120, 1870, 1080), desktopMaximizedBounds(false, screen, taskbar))
    }

    @Test
    fun `a sliver saved during teardown is never restored`() {
        assertFalse(DesktopWindowGeometry(-6f, 0f, 158f, 37f).isUsable)
        assertFalse(DesktopWindowGeometry(0f, 0f, 1280f, 37f).isUsable)
    }

    @Test
    fun `ordinary and small windows are kept`() {
        assertTrue(DesktopWindowGeometry(0f, 0f, 1280f, 800f).isUsable)
        assertTrue(DesktopWindowGeometry(0f, 0f, 400f, 300f).isUsable)
    }
}
