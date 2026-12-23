package com.nuvio.app.features.tray

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import co.touchlab.kermit.Logger
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.social.SocialArtRef
import com.nuvio.app.features.social.SocialNavigationTarget
import com.nuvio.app.features.social.SocialPopup
import com.nuvio.app.features.social.SocialPopupCard
import com.nuvio.app.features.social.SocialPopupHeight
import com.nuvio.app.features.social.SocialPopupKind
import com.nuvio.app.features.social.SocialPopupWidth
import com.nuvio.app.features.social.SocialProfileSummary
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The corner window the pop-ups slide into: undecorated, transparent, always on top, never focused, no
 * taskbar entry, bottom-right of the primary screen's work area.
 *
 * ## Why it is made once and never resized (2026-12-23)
 *
 * It used to be created for each pop-up and sized to the stack on every frame of the animation. In the
 * debug logs, creating it held the UI thread for 340-680 ms (a new Direct3D device each time) and each
 * resize for 130-340 ms (Skia redraws inside `setBounds`), against a 280 ms slide: nobody ever saw the
 * animation, and it froze whatever Nuvio was doing. So now:
 *
 * - One window, sized for a full stack, made ahead of time ([DesktopSocialPopupHost.warmUp]) and only shown
 *   and hidden after that, which takes a few milliseconds.
 * - Its **shape** is cut to the cards that are up, so the rest neither draws nor swallows clicks. The shape
 *   changes when a card arrives or has left, never during a slide.
 * - Cards move in `graphicsLayer` only: no layout per frame.
 * - A card waits for its picture (briefly) and for the window to be painting steadily before it slides in.
 *   [DesktopSocialPopups.onShown] starts its time then.
 * - On Windows it draws in **software**. Measured at 408x454: ~100 fps with no frame over 16 ms, ~100 MB
 *   less than Direct3D, and no graphics device kept awake by an app sitting in the tray.
 */
@Composable
internal fun ApplicationScope.DesktopSocialPopupWindow() {
    val host = remember { DesktopSocialPopupHost() }
    DisposableEffect(host) { onDispose(host::dispose) }
    LaunchedEffect(host) {
        delay(WarmUpDelayMs)
        host.warmUp()
    }
    LaunchedEffect(host) {
        DesktopSocialPopups.visible.collect { popups -> if (popups.isNotEmpty()) host.present() }
    }
}

/** Owns the window. Everything here runs on the AWT thread. */
private class DesktopSocialPopupHost {
    private val log = Logger.withTag("SocialPopups")
    private var window: ComposeWindow? = null
    private var screen: ScreenKey? = null
    private var warming by mutableStateOf(false)

    /** Makes the window and paints one card into it unseen, so the first real one finds everything loaded. */
    suspend fun warmUp() {
        if (window != null) return
        warming = true
        val started = System.nanoTime()
        val window = ensureWindow()
        window.isVisible = true
        val blockedMs = (System.nanoTime() - started) / 1_000_000
        delay(WarmUpPaintMs)
        warming = false
        // A real pop-up may have arrived meanwhile; its window stays.
        if (DesktopSocialPopups.visible.value.isEmpty()) hide()
        log.i { "pop-up window ready (ui thread ${blockedMs}ms, ${window.renderApi})" }
    }

    fun present() {
        val window = ensureWindow()
        if (!window.isVisible) {
            window.bounds = cornerBounds()
            window.isVisible = true
        }
    }

    private fun hide() {
        val window = window ?: return
        cut(window, rows = 0)
        window.isVisible = false
    }

    fun dispose() {
        window?.dispose()
        window = null
    }

    private fun ensureWindow(): ComposeWindow {
        val now = ScreenKey.current()
        window?.let { existing ->
            // A monitor swapped or rescaled: make a new one rather than trust the old one's surface. Never
            // while it is on screen.
            if (existing.isVisible || screen == now) return existing
            dispose()
        }
        screen = now
        return createWindow().also { window = it }
    }

    private fun createWindow(): ComposeWindow = withSoftwareRendering { ComposeWindow() }.apply {
        type = java.awt.Window.Type.UTILITY
        isUndecorated = true
        isTransparent = true
        isAlwaysOnTop = true
        focusableWindowState = false
        isAutoRequestFocus = false
        isResizable = false
        title = "Nuvio Z"
        val created = this
        setContent {
            NuvioTheme {
                val popups by DesktopSocialPopups.visible.collectAsState()
                if (warming) WarmUpCard()
                SocialPopupStack(
                    showing = popups,
                    onRows = { rows -> cut(created, rows) },
                    onEmpty = { if (!warming && DesktopSocialPopups.visible.value.isEmpty()) hide() },
                )
            }
        }
        bounds = cornerBounds()
        cut(this, rows = 0)
    }

    /**
     * Only the bottom [rows] card slots exist as far as Windows is concerned; with none, one pixel in the
     * screen's corner. Not an empty shape: AWT turns that into no shape at all, which is the whole window.
     */
    private fun cut(window: ComposeWindow, rows: Int) {
        val height = WindowMargin + rows * SlotHeight
        runCatching {
            window.shape = if (rows == 0) Rectangle(WindowWidth - 1, WindowHeight - 1, 1, 1)
            else Rectangle(0, WindowHeight - height, WindowWidth, height)
        }.onFailure { log.w(it) { "could not shape the pop-up window" } }
    }

    /** Not `bounds()`: inside `ComposeWindow.apply` that is AWT's own, and quietly changes nothing. */
    private fun cornerBounds(): Rectangle {
        val area = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        return Rectangle(area.x + area.width - WindowWidth, area.y + area.height - WindowHeight, WindowWidth, WindowHeight)
    }

    /** Skiko reads the renderer once, while the window is constructed; the app's own choice is put back. */
    private fun <T> withSoftwareRendering(create: () -> T): T {
        if (DesktopHostOs.current != DesktopHostOs.WINDOWS) return create()
        val before = System.getProperty(RenderApiProperty)
        System.setProperty(RenderApiProperty, "SOFTWARE")
        try {
            return create()
        } finally {
            if (before == null) System.clearProperty(RenderApiProperty) else System.setProperty(RenderApiProperty, before)
        }
    }

    private data class ScreenKey(val device: String, val bounds: Rectangle, val scale: Double) {
        companion object {
            fun current(): ScreenKey? = runCatching {
                val configuration: GraphicsConfiguration =
                    GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
                ScreenKey(configuration.device.iDstring, configuration.bounds, configuration.defaultTransform.scaleX)
            }.getOrNull()
        }
    }

    private companion object {
        const val RenderApiProperty = "skiko.renderApi"
        const val WarmUpPaintMs = 700L
    }
}

/** One card on its way in, up, or on its way out. */
private class PopupEntry(val popup: SocialPopup) {
    /** 1 is off the screen's edge, 0 is in place. */
    val away = Animatable(1f)

    /** Slots up from the bottom; fractional while the stack closes up. */
    val slot = Animatable(0f)
    var targetSlot by mutableStateOf(0)

    /** It has started to slide in: it takes a slot from now on. */
    var entered by mutableStateOf(false)
}

/**
 * The stack, newest at the bottom. A card takes its slot only when it is ready to slide in, so the ones
 * already up never move for something that is not there yet.
 */
@Composable
private fun SocialPopupStack(showing: List<SocialPopup>, onRows: (Int) -> Unit, onEmpty: () -> Unit) {
    val entries = remember { mutableStateListOf<PopupEntry>() }
    val keys = showing.map { it.key }
    LaunchedEffect(keys) {
        showing.forEach { popup -> if (entries.none { it.popup.key == popup.key }) entries += PopupEntry(popup) }
        if (keys.isEmpty()) {
            snapshotFlow { entries.isEmpty() }.first { it }
            onEmpty()
        }
    }
    val placed = entries.filter { it.entered && it.popup.key in keys }
    placed.forEachIndexed { index, entry -> SideEffect { entry.targetSlot = placed.size - 1 - index } }

    val rows by remember {
        derivedStateOf {
            entries.filter { it.entered }.maxOfOrNull { ceil(max(it.slot.value, it.targetSlot.toFloat())).toInt() + 1 } ?: 0
        }
    }
    SideEffect { onRows(rows.coerceAtMost(DesktopSocialPopups.MaxVisible)) }

    Box(Modifier.fillMaxSize().holdWhilePointed()) {
        entries.forEach { entry ->
            key(entry.popup.key) {
                PopupSlot(entry, active = entry.popup.key in keys, onGone = { entries.remove(entry) })
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.PopupSlot(entry: PopupEntry, active: Boolean, onGone: () -> Unit) {
    var artSettled by remember { mutableStateOf(false) }
    LaunchedEffect(entry) {
        withTimeoutOrNull(ArtWaitMs) { snapshotFlow { artSettled }.first { it } }
        awaitSteadyFrames()
        entry.entered = true
        DesktopSocialPopups.onShown(entry.popup.key)
        var last = System.nanoTime()
        var worst = 0L
        entry.away.animateTo(0f, tween(PopupEnterMs, easing = EnterEasing)) {
            val now = System.nanoTime()
            worst = max(worst, now - last)
            last = now
        }
        motionLog.i { "slid in, worst frame ${worst / 1_000_000}ms" }
    }
    LaunchedEffect(active) {
        if (active) return@LaunchedEffect
        // Takes over from the slide in, from wherever that had got to.
        if (entry.entered) entry.away.animateTo(1f, tween(PopupExitMs, easing = ExitEasing))
        onGone()
    }
    LaunchedEffect(entry.targetSlot) {
        entry.slot.animateTo(entry.targetSlot.toFloat(), tween(PopupEnterMs, easing = EnterEasing))
    }
    SocialPopupCard(
        entry.popup,
        Modifier
            .align(Alignment.BottomEnd)
            .padding(end = WindowMargin.dp, bottom = WindowMargin.dp)
            .graphicsLayer {
                val away = entry.away.value
                translationX = (away * (SocialPopupWidth + WindowMargin.dp).toPx()).roundToInt().toFloat()
                translationY = -(entry.slot.value * SlotHeight.dp.toPx()).roundToInt().toFloat()
                alpha = if (entry.entered) 1f - away * 0.6f else 0f
            }
            .clickable(enabled = active && entry.entered) { DesktopSocialPopups.onClick(entry.popup) },
        onArtSettled = { artSettled = true },
    )
}

/** Drawn into the uncut-out window while nothing is up: loads the fonts, classes and glyphs a card needs. */
@Composable
private fun WarmUpCard() {
    SocialPopupCard(
        SocialPopup(
            key = "warm-up",
            kind = SocialPopupKind.FriendWatching,
            person = SocialProfileSummary(profileId = "warm-up", handle = "nuvio", displayName = "Nuvio"),
            line = "is watching",
            title = "Nuvio Z",
            meta = "S1 E2",
            art = SocialArtRef("Nuvio Z", null, null, null),
            target = SocialNavigationTarget.Inbox,
        ),
    )
}

/**
 * Holds the stack while someone is pointing at it. Only once the pointer has **moved** over it: a window
 * that appears under a resting pointer also gets an enter, and would otherwise stay up for good.
 */
private fun Modifier.holdWhilePointed(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        var from: Offset? = null
        while (true) {
            val event = awaitPointerEvent()
            val position = event.changes.firstOrNull()?.position ?: continue
            when (event.type) {
                PointerEventType.Exit -> {
                    from = null
                    DesktopSocialPopups.setHovered(false)
                }
                PointerEventType.Enter -> from = position
                PointerEventType.Move -> {
                    val start = from
                    if (start == null) from = position
                    else if ((position - start).getDistance() > PointerSlop) DesktopSocialPopups.setHovered(true)
                }
                else -> Unit
            }
        }
    }
}

/** Until two frames in a row arrive on time, so the slide does not start inside a hitch. Never for long. */
private suspend fun awaitSteadyFrames() {
    var last = withFrameNanos { it }
    var steady = 0
    repeat(MaxSettleFrames) {
        val now = withFrameNanos { it }
        steady = if (now - last <= SteadyFrameNanos) steady + 1 else 0
        last = now
        if (steady >= 2) return
    }
}

private val motionLog = Logger.withTag("SocialPopups")

internal const val PopupExitMs = 240
private const val PopupEnterMs = 360
private const val ArtWaitMs = 1_000L
private const val WarmUpDelayMs = 4_000L
private const val MaxSettleFrames = 30
private const val SteadyFrameNanos = 34_000_000L
private const val PointerSlop = 3f

/** Window units are dp here: the theme's desktop scale is 1 in this window. */
private const val WindowMargin = 14
private const val CardGap = 10
private val SlotHeight = SocialPopupHeight.value.toInt() + CardGap
private val WindowWidth = SocialPopupWidth.value.toInt() + WindowMargin * 2
private val WindowHeight = WindowMargin + SlotHeight * DesktopSocialPopups.MaxVisible

/** Quick off the edge, soft into place; and out the way it came. */
private val EnterEasing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private val ExitEasing = CubicBezierEasing(0.5f, 0f, 0.9f, 0.4f)
