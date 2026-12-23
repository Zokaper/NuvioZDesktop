package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class MpvLogRedactionTest {
    @Test
    fun urlsInMpvLogsKeepOnlyTheHost() {
        val line = "error:stream: Failed to open https://store-011.wnam.tb-cdn.io/dl/abc?token=secret."
        assertEquals("error:stream: Failed to open https://store-011.wnam.tb-cdn.io/…", line.redactUrls())
    }
}
