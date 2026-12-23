package com.nuvio.app.features.tray

import co.touchlab.kermit.Logger
import com.nuvio.app.features.social.SocialFeaturePreferencesRepository
import com.nuvio.app.features.social.SocialNavigation
import com.nuvio.app.features.social.SocialPopup
import com.nuvio.app.features.social.SocialPopupKind
import com.nuvio.app.features.social.SocialPopupLedger
import com.nuvio.app.features.social.SocialRepository
import com.nuvio.app.features.social.SocialStorage
import com.nuvio.app.features.social.SocialUiState
import com.nuvio.app.features.social.parseSocialTimestampMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Steam-style Social pop-ups on the desktop (Social V2, 2026-10-16).
 *
 * ## What pops
 *
 * What [socialPopupCandidates][com.nuvio.app.features.social.socialPopupCandidates] offers, once each
 * ([SocialPopupLedger], shared with the phone's banners), filtered by the tray settings. Something older
 * than [FreshnessMs] is not popped at all; it is history, and the Inbox holds it. "Is watching" ages far
 * faster than a request does: see [isStaleWatching].
 *
 * ## Where it pops
 *
 * Always in the same place, like Steam's: bottom-right above the taskbar, in a small always-on-top
 * window that never takes focus and has no taskbar entry - whether Nuvio is in front, behind something
 * or hidden in the tray. (Until 2026-10-17 the card was drawn inside Nuvio's window when it was in
 * front; the maintainer found the switch odd, and during playback the mpv surface and WebView2 controls
 * covered it.) Over another fullscreen game or app only when the user allowed it; Nuvio's own fullscreen
 * player never holds one back.
 *
 * [DesktopSocialPopupWindow] draws them. Each is on screen about five seconds in all and leaves by itself
 * (maintainer, 2026-12-23: "like Steam ... doesn't overstay its welcome").
 *
 * A click opens Nuvio on the relevant place ([SocialNavigation]) and dismisses the card - except while
 * a video is on screen, where it only dismisses, because opening Social would end what is playing.
 * No buttons.
 */
internal object DesktopSocialPopups {
    private val log = Logger.withTag("SocialPopups")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // Same store and keys as before the ledger was shared: SocialStorage's desktop actual reads them.
    private val ledger = SocialPopupLedger(SocialStorage::loadPopupSeen, SocialStorage::savePopupSeen, FreshnessMs)

    private val _visible = MutableStateFlow<List<SocialPopup>>(emptyList())
    val visible: StateFlow<List<SocialPopup>> = _visible.asStateFlow()

    private val _windowFocused = MutableStateFlow(false)

    /** The player's video is on screen: a click must not navigate away from it. */
    private val _playerOnScreen = MutableStateFlow(false)

    private val queue = SocialPopupQueue(maxVisible = MaxVisible, visibleMs = VisibleMs)
    private var expiryJob: Job? = null
    private var started = false

    private val _pausedUntilMs = MutableStateFlow<Long?>(null)

    /** Paused from the tray menu until then; null when not. Not kept: a restart un-pauses. */
    val pausedUntilMs: StateFlow<Long?> = _pausedUntilMs.asStateFlow()
    private var pauseJob: Job? = null

    fun start() {
        if (started) return
        started = true
        scope.launch {
            SocialRepository.uiState.collect { state -> onState(state) }
        }
    }

    /** Nuvio's own window gained or lost focus (or went away with the tray). */
    fun setWindowFocused(focused: Boolean) {
        _windowFocused.value = focused
    }

    /** The native player surface was promoted (true) or concealed (false). */
    fun setPlayerOnScreen(onScreen: Boolean) {
        _playerOnScreen.value = onScreen
    }

    fun onClick(popup: SocialPopup) {
        dismiss(popup.key)
        // During playback a click still raises the window - Nuvio may be behind another app with
        // the film paused - but leaves the player where it is rather than navigating out of it.
        if (!_playerOnScreen.value) SocialNavigation.open(popup.target)
        DesktopTrayController.show()
        DesktopTrayController.bringToFront()
    }

    fun dismiss(key: String) = mutate { queue.dismiss(key, it) }

    /** The card has painted and starts to slide in now; its time runs from here. */
    fun onShown(key: String) = mutate { now ->
        queue.shown(key, now)?.let { waited -> log.i { "on screen ${waited}ms after it was offered" } }
    }

    /** Nothing pops for [durationMs], and what is up goes. What arrives meanwhile is only in the Inbox. */
    @Synchronized
    fun pause(durationMs: Long = PauseMs) {
        val until = System.currentTimeMillis() + durationMs
        _pausedUntilMs.value = until
        pauseJob?.cancel()
        pauseJob = scope.launch {
            // Wall clock, in steps: a machine that slept through the hour is not still paused.
            while (System.currentTimeMillis() < until) delay((until - System.currentTimeMillis()).coerceIn(1L, 30_000L))
            _pausedUntilMs.value = null
        }
        mutate { queue.clear() }
    }

    @Synchronized
    fun resume() {
        pauseJob?.cancel()
        _pausedUntilMs.value = null
    }

    /** The pointer is over the stack: nothing goes until it leaves. */
    fun setHovered(hovered: Boolean) = mutate { now -> if (hovered) queue.hold(now) else queue.release(now) }

    /** Straight to the queue, past the ledger and the settings: for `DesktopPopupMotionHarness`. */
    internal fun offerForTest(popups: List<SocialPopup>) = mutate { now -> popups.forEach { queue.offer(it, now) } }

    /** Every change goes through here: publish what is on screen, then wait for the next card's time. */
    @Synchronized
    private fun mutate(change: (nowMs: Long) -> Unit) {
        change(System.currentTimeMillis())
        _visible.value = queue.visible
        expiryJob?.cancel()
        val due = queue.nextDueAtMs() ?: return
        expiryJob = scope.launch {
            delay((due - System.currentTimeMillis()).coerceAtLeast(0L))
            mutate { now -> queue.expire(now) }
        }
    }

    @Synchronized
    private fun onState(state: SocialUiState) {
        if (!SocialFeaturePreferencesRepository.isEnabledNow) return
        val nowMs = System.currentTimeMillis()
        // Taken even while paused, so nothing that arrives meanwhile pops late when the pause ends.
        val fresh = ledger.take(state, nowMs)
        if (fresh.isEmpty()) return
        val prefs = DesktopTrayPreferences.current
        if (_pausedUntilMs.value?.let { nowMs < it } == true) {
            log.i { "paused: ${fresh.size} left to the Inbox" }
            return
        }
        val allowed = fresh.filter { prefs.allows(it.kind) && !isStaleWatching(it, state, nowMs) }
        if (allowed.isEmpty()) return
        // Nuvio in front means any fullscreen is Nuvio's own player, which never holds a pop-up back.
        // Activation as well as focus: with keyboard focus inside the player's native child windows, AWT
        // can report the frame as unfocused while it is still the window in front.
        val front = DesktopTrayController.windowVisible.value &&
            (_windowFocused.value || DesktopTrayController.mainWindow?.isActive == true)
        val kinds = allowed.joinToString { it.kind.name }
        if (!front && !prefs.popupsOverFullscreen && WindowsNotificationState.isFullscreenBusy()) {
            log.i { "held $kinds: another app is fullscreen" }
            return
        }
        log.i { "popped $kinds (nuvio in front=$front, video on screen=${_playerOnScreen.value})" }
        mutate { now -> allowed.forEach { queue.offer(it, now) } }
    }

    private fun DesktopTrayPreferencesState.allows(kind: SocialPopupKind): Boolean = popupsEnabled && when (kind) {
        SocialPopupKind.FriendRequest -> popupFriendRequests
        SocialPopupKind.PartyInvite, SocialPopupKind.JoinRequest -> popupParties
        SocialPopupKind.FriendWatching -> popupFriendWatching
        SocialPopupKind.Recommendation -> popupRecommendations
    }

    private const val FreshnessMs = 6L * 60L * 60L * 1000L
    /** From the start of the slide in to the start of the slide out: with the way out, five seconds. */
    private const val VisibleMs = 5_000L - PopupExitMs
    private const val PauseMs = 60L * 60L * 1000L
    internal const val MaxVisible = 3
}

/**
 * "X is watching" is only worth a card while it is true. After a sign-in or a reconnect the Inbox can hand
 * over one from hours ago; past [WatchingStaleMs] it pops only if that friend is still on that title.
 */
internal fun isStaleWatching(popup: SocialPopup, state: SocialUiState, nowMs: Long): Boolean {
    if (popup.kind != SocialPopupKind.FriendWatching) return false
    val event = state.inbox.firstOrNull { "inbox:${it.id}" == popup.key } ?: return false
    val startedAt = parseSocialTimestampMs(event.createdAt) ?: return false
    if (nowMs - startedAt <= WatchingStaleMs) return false
    return state.watchingNow.none { live ->
        live.profile.profileId == popup.person.profileId && live.contentId == event.payload.contentId
    }
}

private const val WatchingStaleMs = 10L * 60L * 1000L
