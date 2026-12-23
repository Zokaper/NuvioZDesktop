package com.nuvio.app.features.tray

import com.nuvio.app.features.social.SocialPopup

/**
 * Which desktop pop-ups are on screen, which are waiting, and when each one goes. Pure: the caller
 * passes the time and acts on [nextDueAtMs].
 *
 * - At most [maxVisible] at once, oldest on top. A burst beyond that **waits** and takes the next free
 *   slot. Until 2026-10-18 a fourth pop-up pushed the oldest off screen, and since the ledger had already
 *   marked it seen it was never shown again.
 * - A card's time starts when it is **seen** ([shown]), not when it is offered. Until 2026-12-23 it ran from
 *   the offer, so whatever the window cost to put up came out of the card's time: on a cold start a card
 *   meant for 7 s was measured on screen for 1.6 s. One that is never reported seen still goes, after
 *   [unseenGraceMs] more, so a window that failed to paint cannot hold a slot for ever.
 * - While the pointer is over the stack nothing goes ([hold]). On [release] every card gets the time it had
 *   left, and at least [afterHoverMs], so moving away is not met by everything vanishing at once. An empty
 *   stack is never held: the pointer that dismissed the last card is not holding the next one.
 */
internal class SocialPopupQueue(
    private val maxVisible: Int = 3,
    private val visibleMs: Long = 4_760L,
    private val afterHoverMs: Long = 1_000L,
    private val unseenGraceMs: Long = 6_000L,
) {
    private class Shown(val popup: SocialPopup, val sinceMs: Long, var dueAtMs: Long?, var remainingMs: Long, var seen: Boolean = false)

    private val shown = mutableListOf<Shown>()
    private val waiting = ArrayDeque<SocialPopup>()

    var isHeld: Boolean = false
        private set

    /** On screen, oldest first. */
    val visible: List<SocialPopup> get() = shown.map { it.popup }

    val waitingCount: Int get() = waiting.size

    fun offer(popup: SocialPopup, nowMs: Long) {
        if (shown.any { it.popup.key == popup.key } || waiting.any { it.key == popup.key }) return
        waiting.addLast(popup)
        promote(nowMs)
    }

    /**
     * The card is on screen from now: its time starts. Returns how long it took to get there, or null when
     * it is gone or was already reported.
     */
    fun shown(key: String, nowMs: Long): Long? {
        val card = shown.firstOrNull { it.popup.key == key && !it.seen } ?: return null
        card.seen = true
        card.remainingMs = visibleMs
        card.dueAtMs = if (isHeld) null else nowMs + visibleMs
        return nowMs - card.sinceMs
    }

    fun dismiss(key: String, nowMs: Long) {
        shown.removeAll { it.popup.key == key }
        waiting.removeAll { it.key == key }
        promote(nowMs)
        if (shown.isEmpty()) isHeld = false
    }

    fun hold(nowMs: Long) {
        if (isHeld || shown.isEmpty()) return
        isHeld = true
        shown.forEach { card ->
            card.remainingMs = ((card.dueAtMs ?: nowMs) - nowMs).coerceAtLeast(0L)
            card.dueAtMs = null
        }
    }

    fun release(nowMs: Long) {
        if (!isHeld) return
        isHeld = false
        shown.forEach { card -> card.dueAtMs = nowMs + maxOf(card.remainingMs, afterHoverMs) }
    }

    /** Drops every card whose time is up and fills the freed slots. True when anything changed. */
    fun expire(nowMs: Long): Boolean {
        if (isHeld) return false
        val gone = shown.removeAll { card -> card.dueAtMs?.let { it <= nowMs } == true }
        val before = shown.size
        promote(nowMs)
        return gone || shown.size != before
    }

    /** When the next card is due to go; null while held or empty. */
    fun nextDueAtMs(): Long? = if (isHeld) null else shown.mapNotNull { it.dueAtMs }.minOrNull()

    fun clear() {
        shown.clear()
        waiting.clear()
        isHeld = false
    }

    private fun promote(nowMs: Long) {
        while (shown.size < maxVisible && waiting.isNotEmpty()) {
            val popup = waiting.removeFirst()
            val untilUnseen = unseenGraceMs + visibleMs
            shown += Shown(popup, sinceMs = nowMs, dueAtMs = if (isHeld) null else nowMs + untilUnseen, remainingMs = untilUnseen)
        }
    }
}
