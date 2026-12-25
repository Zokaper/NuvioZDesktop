package com.nuvio.app.core.debug

import kotlin.test.Test
import kotlin.test.assertEquals

class StallBreakdownTest {
    @Test
    fun countsEachSampleOnceForItsInnermostNuvioFrame() {
        val loading = arrayOf(
            frame("java.lang.ClassLoader", "loadClass"),
            frame("com.nuvio.app.MainAppContentKt", "MainAppContent"),
            frame("com.nuvio.app.AppGateKt", "AppGate"),
        )
        val drawing = arrayOf(
            frame("com.nuvio.app.AppGateKt", "AppGate"),
            frame("com.nuvio.app.core.ui.WindowsTouchEventQueue", "dispatchEvent"),
        )
        val outside = arrayOf(
            frame("sun.awt.windows.WComponentPeer", "beginValidate"),
            frame("com.nuvio.app.core.ui.WindowsTouchEventQueue", "dispatchEvent"),
        )

        val lines = stallBreakdown(listOf(loading, loading, drawing, outside), maxLines = 2)

        assertEquals("breakdown: 4 samples, class loading 50%", lines[0])
        assertEquals("  50% com.nuvio.app.MainAppContentKt.MainAppContent(Test.kt:1)", lines[1])
        assertEquals(3, lines.size)
    }

    @Test
    fun saysNothingWithoutSamples() {
        assertEquals(emptyList(), stallBreakdown(emptyList(), maxLines = 8))
    }

    private fun frame(owner: String, method: String) = StackTraceElement(owner, method, "Test.kt", 1)
}
