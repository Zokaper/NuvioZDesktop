package com.nuvio.app.features.tray

import com.nuvio.app.features.social.SocialInboxEvent
import com.nuvio.app.features.social.SocialInboxPayload
import com.nuvio.app.features.social.SocialPlaybackState
import com.nuvio.app.features.social.SocialPopup
import com.nuvio.app.features.social.SocialProfileSummary
import com.nuvio.app.features.social.SocialUiState
import com.nuvio.app.features.social.WatchingNowItem
import com.nuvio.app.features.social.parseSocialTimestampMs
import com.nuvio.app.features.social.toRecommendationPopup
import com.nuvio.app.features.social.toSocialPopup
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StaleWatchingPopupTest {
    private val friend = SocialProfileSummary("f", "friend", "Friend")
    private val started = parseSocialTimestampMs("2026-12-23T13:00:00Z")!!
    private val minute = 60_000L

    private fun event(kind: String = SocialInboxEvent.FriendWatching) = SocialInboxEvent(
        id = "e",
        kind = kind,
        actor = friend,
        createdAt = "2026-12-23T13:00:00Z",
        payload = SocialInboxPayload(contentId = "tt-andor", title = "Andor"),
    )

    private fun live(contentId: String) = WatchingNowItem(
        profile = friend,
        contentId = contentId,
        contentType = "series",
        videoId = "$contentId:1:2",
        title = "Andor",
        positionMs = 0L,
        durationMs = 1L,
        state = SocialPlaybackState.playing,
        heartbeatAt = "2026-12-23T15:00:00Z",
    )

    private fun popup(): SocialPopup = event().toSocialPopup(emptyList())

    @Test fun aFreshOnePopsEvenBeforeWatchingNowCatchesUp() {
        assertFalse(isStaleWatching(popup(), SocialUiState(inbox = listOf(event())), started + 10 * minute))
    }

    @Test fun anOldOneIsLeftToTheInbox() {
        assertTrue(isStaleWatching(popup(), SocialUiState(inbox = listOf(event())), started + 11 * minute))
        val movedOn = SocialUiState(inbox = listOf(event()), watchingNow = listOf(live("tt-other")))
        assertTrue(isStaleWatching(popup(), movedOn, started + 11 * minute))
    }

    @Test fun anOldOneStillPopsWhileTheyAreStillWatchingIt() {
        val state = SocialUiState(inbox = listOf(event()), watchingNow = listOf(live("tt-andor")))
        assertFalse(isStaleWatching(popup(), state, started + 120 * minute))
    }

    @Test fun onlyWatchingGoesStale() {
        val recommended = event(SocialInboxEvent.Recommendation)
        assertFalse(isStaleWatching(recommended.toRecommendationPopup(), SocialUiState(inbox = listOf(recommended)), started + 300 * minute))
    }
}
