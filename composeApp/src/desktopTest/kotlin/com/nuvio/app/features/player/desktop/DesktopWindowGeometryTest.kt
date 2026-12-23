package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopWindowGeometryTest {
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
