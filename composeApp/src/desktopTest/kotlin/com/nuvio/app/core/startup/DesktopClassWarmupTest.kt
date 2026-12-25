package com.nuvio.app.core.startup

import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopClassWarmupTest {
    @Test
    fun picksTheNextScreensInTheOrderTheyOpen() {
        val names = warmupClassNames(
            listOf(
                "com/nuvio/app/features/player/PlayerScreenKt.class",
                "com/nuvio/app/features/trakt/TraktClient.class",
                "com/nuvio/app/features/home/HomeScreenKt\u0024HomeScreen\u00241.class",
                "com/nuvio/app/MainAppContentKt.class",
                "com/nuvio/app/icon.png",
                "META-INF/MANIFEST.MF",
            ),
        )

        assertEquals(
            listOf(
                "com.nuvio.app.MainAppContentKt",
                "com.nuvio.app.features.home.HomeScreenKt\u0024HomeScreen\u00241",
                "com.nuvio.app.features.player.PlayerScreenKt",
            ),
            names,
        )
    }
}
