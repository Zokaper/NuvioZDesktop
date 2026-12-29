package com.nuvio.app.features.player.desktop

import androidx.compose.ui.graphics.Color
import co.touchlab.kermit.Logger
import com.nuvio.app.core.debug.isDebugBuild
import com.nuvio.app.features.player.PlayerControlAddonSubtitleItem
import com.nuvio.app.features.player.PlayerControlEpisodeItem
import com.nuvio.app.features.player.PlayerControlFilterItem
import com.nuvio.app.features.player.PlayerControlPartyState
import com.nuvio.app.features.player.PlayerControlSeasonItem
import com.nuvio.app.features.player.PlayerControlSourceItem
import com.nuvio.app.features.player.PlayerControlSubtitleCueItem
import com.nuvio.app.features.player.PlayerControlSubtitleLanguageItem
import com.nuvio.app.features.player.PlayerControlSubtitleOptionItem
import com.nuvio.app.features.player.AudioTrack
import com.nuvio.app.features.player.mpvGaveUpOnPicture
import com.nuvio.app.features.player.resolvePreferredAudioTrackIndex
import com.nuvio.app.features.player.ParentalWarning
import com.nuvio.app.features.player.PlayerControlsAction
import com.nuvio.app.features.player.PlayerControlsState
import com.nuvio.app.features.player.PlayerChapter
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.MpvErrorLog
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.PlayerEngineReadiness
import com.nuvio.app.features.player.PlayerExitDiagnostics
import com.nuvio.app.features.player.PlayerMediaInfo
import com.nuvio.app.features.player.mpvHttpStatusCode
import com.nuvio.app.features.player.mpvMediaInfo
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.player.PartyStatusBridgeState
import com.nuvio.app.features.player.WatchTogetherBridgeInvite
import com.nuvio.app.features.player.WatchTogetherBridgePerson
import com.nuvio.app.features.player.WatchTogetherBridgeState
import com.nuvio.app.features.player.PlayerOpeningFact
import com.nuvio.app.features.player.PlayerResizeMode
import com.nuvio.app.features.player.SUBTITLE_DELAY_MAX_MS
import com.nuvio.app.features.player.SUBTITLE_DELAY_MIN_MS
import com.nuvio.app.features.player.SubtitleColorSwatches
import com.nuvio.app.features.player.SubtitleFontResolver
import com.nuvio.app.features.player.SubtitleOutlineColorSwatches
import com.nuvio.app.features.player.SubtitleStyleState
import com.nuvio.app.features.player.mpvSubtitleFontSize
import com.nuvio.app.features.player.mpvSubtitleOutlineSize
import com.nuvio.app.features.player.mpvSubtitlePosition
import com.nuvio.app.features.player.SubtitleTrack
import com.nuvio.app.features.player.inferForcedSubtitleTrack
import com.nuvio.app.features.player.resumeStartFraction
import com.nuvio.app.features.player.subtitleFormatBadgeForCodec
import com.nuvio.app.features.player.toStorageHexString
import com.nuvio.app.features.player.PlayerSeekLog
import com.nuvio.app.features.player.PrematureEndOfStreamGuard
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.awt.Component
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import java.util.concurrent.CountDownLatch
import javax.swing.SwingUtilities
import kotlin.concurrent.Volatile
import kotlin.math.roundToInt

internal typealias NativePlayerCreate = (
    Long,
    String,
    Array<String>,
    String,
    Boolean,
    Long,
    Float,
    String,
    Int,
    Boolean,
    Boolean,
    NativePlayerEventSink,
) -> Long

/** The volume the viewer last chose. Muting does not change it. */
@Volatile
private var rememberedVolumeLevel: Float = DesktopPlayerVolumeStorage.loadVolumeLevel() ?: 1f

internal class NativePlayerController(
    private val host: NativePlayerHost,
    private val nativeCreate: NativePlayerCreate = { hostViewPtr, source, headers, lavfOptions, playWhenReady, positionMs, fraction, controlsUrl, decoder, rtx, rtxHdr, sink ->
        NativePlayerBridge.ensureLoaded()
        NativePlayerBridge.create(hostViewPtr, source, headers, lavfOptions, playWhenReady, positionMs, fraction, controlsUrl, decoder, rtx, rtxHdr, sink)
    },
    private val nativeDispose: (Long) -> Unit = NativePlayerBridge::dispose,
    private val nativeSeekTo: (Long, Long) -> Unit = NativePlayerBridge::seekTo,
    private val nativePromoteOpeningContainer: (Long) -> Unit = { handle ->
        if (DesktopHostOs.current == DesktopHostOs.WINDOWS) {
            NativePlayerBridge.promoteOpeningContainer(handle)
        }
    },
    private val nativeSetPaused: (Long, Boolean) -> Unit = NativePlayerBridge::setPaused,
    private val nativeHasFirstFrame: (Long) -> Boolean = NativePlayerBridge::hasFirstFrame,
    private val isHostDisplayable: () -> Boolean = { host.isDisplayable },
    private val resolveHostView: () -> Long = { AwtNativeViewResolver.resolveNativeViewPointer(host) },
    private val createWaitTimeoutMs: Long = 5_000L,
    private val releaseTimeoutMs: Long = 10_000L,
    private val onCreateWaitCompleted: () -> Unit = {},
    // Lifecycle adapters may supply synthetic handles and own native configuration themselves.
    private val configureCreatedPlayer: (() -> Unit) -> Unit = { configure -> configure() },
) : PlayerEngineController {
    private companion object {
        /**
         * Decoded backdrops, shared across every controller instance and kept for the process.
         *
         * Bounded by how many distinct titles are opened in one session, and each entry is one
         * already-downsized poster/backdrop, so this is small. Being shared is what makes the
         * *second* play of anything pay nothing at all for the hand-over paint.
         */
        val openingBackdropCache = ConcurrentHashMap<String, BufferedImage>()

        val json = Json { ignoreUnknownKeys = true }
        val log = Logger.withTag("NativePlayerControls")
        val mpvLog = Logger.withTag("mpv")

        /** An error inside the controls page (`reportPageError` in controls.js), 2026-10-22. */
        const val PAGE_ERROR_EVENT_PREFIX = "pageError:"
        val pageLog = Logger.withTag("PlayerPage")
        /** The file ended without an error (Windows). Errors arrive as [MPV_END_FILE_ERROR_EVENTS]. */
        const val MPV_END_FILE_EVENT_PREFIX = "mpvEndFile:"

        /** mpv could not open the file, or it failed while playing; the value is mpv's error code. */
        val MPV_END_FILE_ERROR_EVENTS = setOf("mpvEndFileError", "mpvEndFileAudioError")

        // A dying connection can warn in a tight loop, so the log takes this many lines per window.
        const val MPV_LOG_WINDOW_MS = 10_000L
        const val MPV_LOG_LINES_PER_WINDOW = 40

        /** Cap on waiting for the previous player's teardown so a hung one cannot block playback. */
        const val TEARDOWN_WAIT_MS = 5_000L

        /**
         * Cleared for the process the first time the readiness export turns out to be missing.
         *
         * Per-process rather than per-controller because it is a fact about the loaded library, and
         * because the next source opening a new controller would otherwise pay the same throw again.
         */
        @Volatile
        var engineReadinessExportPresent: Boolean = true

        @Volatile
        var rememberedResizeMode: PlayerResizeMode = PlayerResizeMode.Fit
    }

    private data class ReleaseCallback(
        val onReleased: () -> Unit,
        val onFailed: (String) -> Unit,
    )

    private val lifecycleLock = Any()
    private val stateReadLock = Any()
    private var currentNowPlayingTitle: String = ""
    private var currentNowPlayingSubtitle: String = ""
    private var currentArtworkUrl: String = ""

    @Volatile
    private var handle: Long = 0L

    /**
     * The handle [snapshot] has already reported a bridge failure for, so it reports each once.
     *
     * ⚠ **The watchdog polls [snapshot] once a second, so an unguarded log would be sixty lines
     * a minute of the same failure** - and the one line that matters is the first, because it
     * carries the throwable from before the state went bad.
     */
    @Volatile
    private var snapshotFailureReportedFor: Long = 0L

    /**
     * When the native window for the current source was created, for the `didPaintOpening`
     * measurement below. Zero until the first attach of this controller.
     */
    @Volatile
    private var openingAttachedAtMs: Long = 0L

    /** The artwork currently decoded or decoding for the hand-over paint. */
    private var openingBackdropUrl: String? = null

    /** Native teardown of the previous player, if one is still running. */
    @Volatile
    private var disposeInFlight: Thread? = null

    @Volatile
    private var pendingSource: PendingSource? = null

    /** Z: play or pause asked for while the player is still opening. Used to be dropped, and the film stayed as it opened. */
    private var pausedWhileOpening: Boolean? = null
    @Volatile
    private var fallbackUserAgentHostToRemember: String? = null
    @Volatile
    private var releaseRequested: Boolean = false
    @Volatile
    private var nativeSurfacePromoted: Boolean = false
    val isReleasing: Boolean
        get() = releaseRequested
    private val createsInFlight = mutableSetOf<Thread>()
    private var createWaitInFlight: Thread? = null
    private val releaseCallbacks = mutableListOf<ReleaseCallback>()
    private var releaseInFlight: Thread? = null
    private var releaseTimedOut: Boolean = false
    private var terminalReleaseFailure: String? = null
    private var controlsState = PlayerControlsState()
    private var pictureInPictureActive = false
    @Volatile
    private var currentVolumeLevel = rememberedVolumeLevel.coerceDesktopPlayerVolumeLevel()
    private var pendingSubtitleDelayMs: Int? = null
    private var pendingSubtitleStyle: SubtitleStyleState? = null
    private var pendingUseLibass: Boolean = false
    private var lastSentControlsStructureKey: NativeControlsStructureKey? = null
    private var onAction: (PlayerControlsAction) -> Boolean = { false }
    private var onEvent: (String, Double) -> Boolean = { _, _ -> false }
    private var onScrubChange: (Long) -> Boolean = { false }
    private var onScrubFinished: (Long) -> Boolean = { false }
    private fun eventSinkFor(source: PendingSource): NativePlayerEventSink {
        val errorLog = MpvErrorLog()
        return object : NativePlayerEventSink {
            private var logWindowStartMs = 0L
            private var logLinesInWindow = 0

            override fun onPlayerEvent(type: String, value: Double) {
                val logLine = errorLog.logLine()
                val errorMessage = if (type in MPV_END_FILE_ERROR_EVENTS) {
                    mpvEndFileErrorMessage(value.toInt(), logLine).also { message ->
                        log.w { "mpv_error code=${value.toInt()} source=${source.sourceUrl.toPlaybackLogKey()} message=${message.replace('\n', ' ')}" }
                    }
                } else {
                    null
                }
        SwingUtilities.invokeLater {
                    if (errorMessage != null) {
                        if (!releaseRequested && pendingSource === source &&
                            !retryWithOtherUserAgent(source, mpvHttpStatusCode(logLine))
                        ) {
                            source.onError(errorMessage)
                        }
                    } else {
            handlePlayerEvent(type, value)
        }
    }
            }

            override fun onPlayerLog(prefix: String, level: Int, text: String) {
                mpvDiagnosticLogLine(prefix, level, text)?.let { line ->
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - logWindowStartMs > MPV_LOG_WINDOW_MS) {
                        logWindowStartMs = nowMs
                        logLinesInWindow = 0
                    }
                    if (++logLinesInWindow <= MPV_LOG_LINES_PER_WINDOW) mpvLog.w { "handle=$handle $line" }
                }
                errorLog.onLog(prefix, level, text)
            }
        }
    }

    var onSurfacePromotedChanged: ((Boolean) -> Unit)? = null

    init {
        host.onHostResized = { _, _ ->
            if (nativeSurfacePromoted && handle != 0L) {
                nativePromoteOpeningContainer(handle)
            }
        }
    }

    fun promoteNativeSurface() {
        val current = handle
        if (current == 0L || releaseRequested) return
        if (nativeSurfacePromoted) return
        nativeSurfacePromoted = true
        log.i { "nativeSurface=PROMOTED handle=$current" }
        nativePromoteOpeningContainer(current)
        val showAction = Runnable {
            if (!releaseRequested && handle == current) {
                host.isVisible = true
                host.repaint()
                requestKeyboardFocus()
                onSurfacePromotedChanged?.invoke(true)
            }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            showAction.run()
        } else {
            SwingUtilities.invokeLater(showAction)
        }
    }

    fun isNativeSurfacePromoted(): Boolean = nativeSurfacePromoted
    fun hasFirstFrame(): Boolean = runCatching { nativeHasFirstFrame(handle) }.getOrDefault(false)

    fun attach(
        sourceUrl: String,
        sourceHeaders: Map<String, String>,
        // libmpv `demuxer-lavf-o` value (ClearKey keys), empty for clear streams.
        lavfOptions: String = "",
        playWhenReady: Boolean,
        initialPositionMs: Long,
        initialProgressFraction: Float? = null,
        decoderPriority: Int,
        nvidiaRtxSuperResolutionEnabled: Boolean,
        nvidiaRtxHdrEnabled: Boolean = false,
        disableAudio: Boolean = false,
        sourceAudioUrl: String? = null,
        onError: (String?) -> Unit,
    ) {
        val requestedHeaders = DesktopPlaybackUserAgent.withDefaultUserAgent(sourceHeaders)
        val fallbackFromHostCache = DesktopPlaybackUserAgent.usesFallbackForHost(sourceUrl, requestedHeaders)
        val sentHeaders = if (fallbackFromHostCache) {
            DesktopPlaybackUserAgent.withFallbackUserAgent(requestedHeaders)
        } else {
            requestedHeaders
        }
        fallbackUserAgentHostToRemember = null
        attachSource(
            PendingSource(
            sourceUrl = sourceUrl,
                sourceAudioUrl = sourceAudioUrl,
                headerLines = sentHeaders.toHeaderLines(),
                lavfOptions = lavfOptions,
                requestedHeaders = requestedHeaders,
                fallbackFromHostCache = fallbackFromHostCache,
                userAgentRetried = false,
            playWhenReady = playWhenReady,
            initialPositionMs = initialPositionMs.coerceAtLeast(0L),
                initialProgressFraction = initialProgressFraction,
            decoderPriority = decoderPriority,
            nvidiaRtxSuperResolutionEnabled = nvidiaRtxSuperResolutionEnabled,
                nvidiaRtxHdrEnabled = nvidiaRtxHdrEnabled,
                disableAudio = disableAudio,
            onError = onError,
        )
        )
    }

    private fun retryWithOtherUserAgent(source: PendingSource, httpStatus: Int?): Boolean {
        val retryHeaders = DesktopPlaybackUserAgent.retryHeaders(
            httpStatus = httpStatus,
            sentHeaders = source.headerLines.toHeaderMap(),
            requestedHeaders = source.requestedHeaders,
            fallbackFromHostCache = source.fallbackFromHostCache,
            alreadyRetried = source.userAgentRetried,
        ) ?: return false
        if (source.fallbackFromHostCache) {
            DesktopPlaybackUserAgent.forgetFallbackUserAgentHost(source.sourceUrl)
        }
        val positionMs = handle.takeIf { it != 0L }
            ?.let { current -> runCatching { NativePlayerBridge.positionMs(current) }.getOrNull() }
            ?.takeIf { it > 0L }
            ?: source.initialPositionMs
        log.w {
            "retrying source=${source.sourceUrl.toPlaybackLogKey()} with " +
                "${if (source.fallbackFromHostCache) "browser" else "fallback"} User-Agent after HTTP $httpStatus"
        }
        fallbackUserAgentHostToRemember = source.sourceUrl.takeIf { !source.fallbackFromHostCache }
        attachSource(
            source.copy(
                headerLines = retryHeaders.toHeaderLines(),
                fallbackFromHostCache = false,
                userAgentRetried = true,
                initialPositionMs = positionMs,
            )
        )
        return true
    }

    private fun attachSource(pending: PendingSource) {
        // Also on a User-Agent retry: the replacement player has its own surface to promote.
        nativeSurfacePromoted = false
        val concealAction = Runnable {
            host.isVisible = false
            onSurfacePromotedChanged?.invoke(false)
        }
        if (SwingUtilities.isEventDispatchThread()) concealAction.run() else SwingUtilities.invokeLater(concealAction)
        log.i { "nativeSurface=CONCEALED source=${pending.sourceUrl.toPlaybackLogKey()}" }
        var terminalFailure: String? = null
        val accepted = synchronized(lifecycleLock) {
            when {
                releaseRequested -> false
                terminalReleaseFailure != null -> {
                    terminalFailure = terminalReleaseFailure
                    false
                }
                else -> {
                    pendingSource = pending
                    pausedWhileOpening = null
                    true
                }
            }
        }
        if (!accepted) {
            terminalFailure?.let { message -> SwingUtilities.invokeLater { pending.onError(message) } }
            return
        }
        log.d {
            "attach requested source=${pending.sourceUrl.toPlaybackLogKey()} headers=${pending.headerLines.size} " +
                "playWhenReady=${pending.playWhenReady} initialPositionMs=${pending.initialPositionMs} " +
                "decoderPriority=${pending.decoderPriority}"
        }
        host.onPeerReady = { attachPending() }
        if (isHostDisplayable()) {
            attachPending()
        }
    }

    private fun attachPending() {
        val pending = pendingSource ?: return
        SwingUtilities.invokeLater {
            val terminalFailure = synchronized(lifecycleLock) { terminalReleaseFailure }
            if (terminalFailure != null) {
                if (!releaseRequested && pendingSource === pending) pending.onError(terminalFailure)
                return@invokeLater
            }
            if (
                releaseRequested ||
                pendingSource !== pending ||
                !isHostDisplayable()
            ) {
                return@invokeLater
            }
            if (deferAttachUntilCreatesComplete()) return@invokeLater
            disposePlayerHandle()
            val teardown = disposeInFlight
            if (teardown == null || !teardown.isAlive) {
                createPlayer(pending)
                return@invokeLater
            }
            // The previous player is still tearing down natively. It owns child windows of this
            // same host, so creating the next one on top of it races its teardown and can leave the
            // new player wedged (controls never resized, playback never starts). Wait for it, but
            // off the EDT, because the teardown itself needs the EDT to keep pumping messages.
            Thread({
                runCatching { teardown.join(TEARDOWN_WAIT_MS) }
                val teardownCompleted = !teardown.isAlive
                SwingUtilities.invokeLater {
                    val terminalFailure = synchronized(lifecycleLock) { terminalReleaseFailure }
                    if (terminalFailure != null) {
                        if (!releaseRequested && pendingSource === pending) pending.onError(terminalFailure)
                        return@invokeLater
                    }
                    if (!releaseRequested && isHostDisplayable() && pendingSource === pending) {
                        if (teardownCompleted) {
                            createPlayer(pending)
                        } else {
                            log.w { "attach aborted because previous native teardown exceeded ${TEARDOWN_WAIT_MS}ms" }
                            if (!releaseRequested && pendingSource === pending) {
                                pending.onError("Previous player is still shutting down. Please try again.")
                            }
                        }
                    }
                }
            }, "nuvio-player-attach").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun deferAttachUntilCreatesComplete(): Boolean = synchronized(lifecycleLock) {
        createsInFlight.removeAll { worker -> !worker.isAlive }
        if (createsInFlight.isEmpty()) return@synchronized false
        if (createWaitInFlight?.isAlive == true) return@synchronized true
        val workers = createsInFlight.toList()
        val pendingAtWaitStart = pendingSource
        val worker = Thread({
            val deadlineNanos = System.nanoTime() + createWaitTimeoutMs * 1_000_000L
            var interrupted = false
            workers.forEach { create ->
                while (create.isAlive) {
                    val remainingNanos = deadlineNanos - System.nanoTime()
                    if (remainingNanos <= 0L) break
                    try {
                        val millis = (remainingNanos / 1_000_000L).coerceAtLeast(1L)
                        create.join(millis)
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
            synchronized(lifecycleLock) {
                if (createWaitInFlight === Thread.currentThread()) createWaitInFlight = null
            }
            runCatching { onCreateWaitCompleted() }
            SwingUtilities.invokeLater {
                if (releaseRequested || !runCatching { isHostDisplayable() }.getOrDefault(false)) {
                    return@invokeLater
                }
                val (current, terminalFailure) = synchronized(lifecycleLock) {
                    createsInFlight.removeAll { create -> !create.isAlive }
                    pendingSource to terminalReleaseFailure
                }
                if (terminalFailure != null) {
                    current?.onError(terminalFailure)
                    return@invokeLater
                }
                val capturedCreatesRemain = workers.any { create -> create.isAlive }
                when {
                    current == null -> Unit
                    !capturedCreatesRemain -> attachPending()
                    current !== pendingAtWaitStart -> attachPending()
                    else -> current.onError("Previous player is still starting. Please try again.")
                }
            }
        }, "nuvio-player-create-wait").apply { isDaemon = true }
        createWaitInFlight = worker
        worker.start()
        true
    }

    private fun createPlayer(pending: PendingSource) {
        val terminalFailure = synchronized(lifecycleLock) { terminalReleaseFailure }
        if (terminalFailure != null) {
            if (!releaseRequested && pendingSource === pending) pending.onError(terminalFailure)
            return
        }
        // Resolving the AWT peer must happen on the EDT; everything after it must not.
        val hostViewPtr = runCatching { resolveHostView() }
            .getOrElse { error ->
                log.w(error) { "attach failed to resolve host source=${pending.sourceUrl.toPlaybackLogKey()}" }
                if (!releaseRequested && pendingSource === pending) pending.onError(error.message)
                return
            }
        val resolvedSource = mpvPlaybackSource(pending.sourceUrl, pending.sourceAudioUrl)

        // Native create blocks until the player's own UI thread finishes initialising, and that
        // thread creates child windows of the AWT host, which needs the EDT to keep pumping
        // messages. Creating on the EDT is therefore the same circular wait that the teardown had:
        // the app stops responding and Windows closes it as "stopped interacting" (Hang 1002).
        // Create off the EDT and come back to it for the parts that touch Swing state.
        val createWorker = Thread({
            try {
                runCatching {
                    nativeCreate(
                        hostViewPtr,
                        resolvedSource,
                        pending.headerLines.toTypedArray(),
                        pending.lavfOptions,
                        pending.playWhenReady,
                        pending.initialPositionMs,
                        pending.initialProgressFraction.resumeStartFraction(pending.initialPositionMs) ?: 0f,
                        NativePlayerBridge.controlsPageUrl,
                        pending.decoderPriority,
                        pending.nvidiaRtxSuperResolutionEnabled,
                        pending.nvidiaRtxHdrEnabled,
                        eventSinkFor(pending),
                    ).also { if (it == 0L) error("Native player did not return a handle.") }
                }.onSuccess { created ->
                    val accepted = synchronized(lifecycleLock) {
                        if (!releaseRequested && terminalReleaseFailure == null && pendingSource === pending) {
                            handle = created
                            pausedWhileOpening?.let { paused -> runCatching { nativeSetPaused(created, paused) } }
                            pausedWhileOpening = null
                            if (pending.disableAudio) {
                                runCatching { NativePlayerBridge.selectAudioTrack(created, -1) }
                            }
                            true
                        } else {
                            false
                        }
                    }
                    if (!accepted) {
                        runCatching { nativeDispose(created) }
                            .onFailure { error -> recordTerminalDisposeFailure(error, "superseded create", created) }
                        return@onSuccess
                    }
                    SwingUtilities.invokeLater {
                        val shouldConfigure = synchronized(lifecycleLock) {
                            when {
                                handle != created -> false
                                pendingSource !== pending || !isHostDisplayable() -> {
                                    handle = 0L
                                    lastSentControlsStructureKey = null
                                    startTrackedDisposeLocked(created)
                                    false
                                }
                                else -> true
                            }
                        }
                        if (!shouldConfigure) return@invokeLater
                        // After the handle is accepted, so the harness never sees a published
                        // controller with a dead handle. No-op outside a debug build.
                        NativePlayerDiagnosticsRegistry.publish(this@NativePlayerController)
                        openingAttachedAtMs = System.currentTimeMillis()
                        log.d {
                            "attach created handle=$created source=${resolvedSource.toPlaybackLogKey()} " +
                                "initialPositionMs=${pending.initialPositionMs}"
                        }
                        DesktopPlayerPictureInPicture.onSurfaceCreated(this)
                        configureCreatedPlayer {
                            applyRememberedVolume()
                            updateControls(controlsState)
                            setResizeMode(rememberedResizeMode)
                            if (currentNowPlayingTitle.isNotEmpty() || currentArtworkUrl.isNotEmpty()) {
                                setNowPlayingMetadata(currentNowPlayingTitle, currentNowPlayingSubtitle, currentArtworkUrl)
                            }
                            applyPendingSubtitleSettings()
                        }
                    }
                }.onFailure { error ->
                    log.w(error) { "attach failed source=${pending.sourceUrl.toPlaybackLogKey()}" }
                    SwingUtilities.invokeLater {
                        if (!releaseRequested && pendingSource === pending) pending.onError(error.message)
                    }
                }
            } finally {
                synchronized(lifecycleLock) {
                    createsInFlight.remove(Thread.currentThread())
                }
            }
        }, "nuvio-player-create").apply { isDaemon = true }
        var admissionFailure: String? = null
        val admitted = synchronized(lifecycleLock) {
            when {
                releaseRequested || pendingSource !== pending -> false
                terminalReleaseFailure != null -> {
                    admissionFailure = terminalReleaseFailure
                    false
                }
                else -> {
                    createsInFlight += createWorker
                    log.i { "nativeSurface=PRIMING source=${pending.sourceUrl.toPlaybackLogKey()}" }
                    createWorker.start()
                    true
                }
            }
        }
        if (!admitted) {
            admissionFailure?.let { message ->
                SwingUtilities.invokeLater {
                    if (!releaseRequested && pendingSource === pending) pending.onError(message)
                }
            }
            return
        }
    }

    fun setControlCallbacks(
        onAction: (PlayerControlsAction) -> Boolean,
        onEvent: (String, Double) -> Boolean,
        onScrubChange: (Long) -> Boolean,
        onScrubFinished: (Long) -> Boolean,
    ) {
        this.onAction = onAction
        this.onEvent = onEvent
        this.onScrubChange = onScrubChange
        this.onScrubFinished = onScrubFinished
        log.d { "control callbacks attached handle=$handle" }
        host.onCursorActivity = {
            this.onEvent("cursorActivity", 0.0)
        }
    }

    // The embedded controls WebView can lose keyboard focus when the desktop
    // window is reactivated (for example after alt-tab). Re-apply native focus
    // whenever the host window gains focus. Returns the uninstaller; null until
    // the host is inside a window (the ancestor does not exist before first paint).
    fun installWindowFocusForwarding(): (() -> Unit)? {
        val window = SwingUtilities.getWindowAncestor(host) ?: return null
        val listener = object : WindowAdapter() {
            override fun windowGainedFocus(event: WindowEvent) {
                requestKeyboardFocus()
            }
        }
        window.addWindowFocusListener(listener)
        return { window.removeWindowFocusListener(listener) }
    }

    @Synchronized
    fun updateControls(state: PlayerControlsState) {
        host.setControlsVisible(state.controlsVisible)
        // Deliberately above the handle check below: the first controls state arrives while the
        // handle is still 0, which is *before* attach, and that is the whole point - the decode
        // has to be finished by the time the panel is promoted. See `NativePlayerHost.backdropImage`.
        prepareOpeningBackdrop(state.openingArtwork.takeIf { state.showOpeningOverlay })
        val currentHandle = handle
        val current = currentHandle.takeIf { it != 0L } ?: run {
            controlsState = state
            return
        }
        val stateWithVolume = state.copy(
            volumeLevel = resolveDesktopPlayerVolumeLevel(
                requestedLevel = state.volumeLevel,
                currentLevel = currentVolumeLevel,
                rememberedLevel = rememberedVolumeLevel,
            ),
        )
        currentVolumeLevel = stateWithVolume.volumeLevel ?: currentVolumeLevel
        controlsState = stateWithVolume
        val isFullscreen = isDesktopAppFullscreen(SwingUtilities.getWindowAncestor(host))
        val structureKey = NativeControlsStructureKey(
            state = stateWithVolume.nativeControlsStructureKey(),
            isFullscreen = isFullscreen,
            isInPip = DesktopPlayerPictureInPicture.isEnabled,
        )
        if (structureKey == lastSentControlsStructureKey) return
        lastSentControlsStructureKey = structureKey
        log.d {
            "updateControls handle=$current openingScale=${stateWithVolume.z.openingScale} " +
                "title=${stateWithVolume.title.take(40)} " +
                "pos=${stateWithVolume.positionMs} duration=${stateWithVolume.durationMs} " +
                "speed=${stateWithVolume.playbackSpeedLabel} audioLabel=${stateWithVolume.audioLabel} " +
                "subsLabel=${stateWithVolume.subtitlesLabel} fullscreen=$isFullscreen"
        }
        NativePlayerBridge.updateControls(current, stateWithVolume.toControlsJson(isFullscreen, ::refreshControlsForImage))
    }

    private fun refreshControlsForImage() {
        SwingUtilities.invokeLater {
            if (releaseRequested) return@invokeLater
            lastSentControlsStructureKey = null
            updateControls(controlsState)
        }
    }

    fun onDesktopFullscreenChanged() {
        lastSentControlsStructureKey = null
        updateControls(controlsState)
        requestKeyboardFocus()
    }

    fun reparentSurface(host: Component): Boolean {
        val current = handle.takeIf { it != 0L } ?: return false
        if (!host.isDisplayable) return false
        val pointer = runCatching { AwtNativeViewResolver.resolveNativeViewPointer(host) }
            .onFailure { error -> log.w(error) { "failed to resolve PiP native host ${host.javaClass.name}" } }
            .getOrNull() ?: return false
        return NativePlayerBridge.reparentSurface(current, pointer)
    }

    fun layoutNativeSubviews() {
        val current = handle.takeIf { it != 0L } ?: return
        NativePlayerBridge.layoutNativeSubviews(current)
    }

    fun requestKeyboardFocus() {
        SwingUtilities.invokeLater {
            val current = handle.takeIf { it != 0L } ?: return@invokeLater
            if (DesktopPlayerPictureInPicture.isEnabled) {
                DesktopPlayerPictureInPicture.pipWindow?.videoHolderPanel?.requestFocusInWindow()
                NativePlayerBridge.requestFocus(current)
                return@invokeLater
            }
            if (!isHostDisplayable()) return@invokeLater
            host.requestFocusInWindow()
            NativePlayerBridge.requestFocus(current)
        }
    }

    fun setNowPlayingMetadata(title: String?, subtitle: String?, artworkUrl: String?) {
        if (DesktopHostOs.current != DesktopHostOs.MACOS) return
        currentNowPlayingTitle = title.orEmpty()
        currentNowPlayingSubtitle = subtitle.orEmpty()
        currentArtworkUrl = artworkUrl.orEmpty()
        handle.takeIf { it != 0L }?.let { current ->
            NativePlayerBridge.setNowPlayingMetadata(
                current,
                currentNowPlayingTitle,
                currentNowPlayingSubtitle,
                currentArtworkUrl,
            )
        }
    }

    fun isPausedForMediaControls(): Boolean = readState(true) { current ->
        NativePlayerBridge.isPaused(current) || NativePlayerBridge.isEnded(current)
    }

    fun dispatchMediaPlayback(play: Boolean?) {
        SwingUtilities.invokeLater {
            if (handle == 0L || releaseRequested) return@invokeLater
            val paused = runCatching { NativePlayerBridge.isPaused(handle) }.getOrDefault(true)
            if (play == null || play == paused) {
                handlePlayerEvent("keyboardToggle", 0.0)
            }
        }
    }

    @Synchronized
    fun setResizeMode(mode: PlayerResizeMode) {
        rememberedResizeMode = mode
        applyResizeMode()
    }

    @Synchronized
    fun setPictureInPictureActive(active: Boolean) {
        pictureInPictureActive = active
        applyResizeMode()
    }

    private fun applyResizeMode() {
        val mode = desktopEffectiveResizeMode(rememberedResizeMode, pictureInPictureActive)
        handle.takeIf { it != 0L }?.let { current ->
            NativePlayerBridge.setResizeMode(
                handle = current,
                mode = when (mode) {
                    PlayerResizeMode.Fit -> 0
                    PlayerResizeMode.Fill -> 1
                    PlayerResizeMode.Zoom -> 2
                    PlayerResizeMode.Stretch -> 3
                },
            )
        }
    }

    /**
     * Decodes the loading screen's backdrop for [NativePlayerHost] to paint during the hand-over.
     *
     * Off the EDT, never blocking, and cached by URL so that only the first play of a title pays
     * for it at all. A failure is not reported anywhere on purpose: the fallback is the flat fill,
     * which is exactly the behaviour that existed before this, so there is nothing to recover from
     * and nothing the user could do about it.
     */
    private fun prepareOpeningBackdrop(url: String?) {
        val wanted = url?.trim()?.takeIf { it.isNotEmpty() }
        if (wanted == openingBackdropUrl) return
        openingBackdropUrl = wanted
        if (wanted == null) {
            // Genuinely nothing to show, as opposed to the cache miss below. The distinction is
            // load-bearing; see `NativePlayerHost.backdropPending`.
            host.backdropPending = false
            host.backdropImage = null
            return
        }
        openingBackdropCache[wanted]?.let {
            host.backdropPending = false
            host.backdropImage = it
            return
        }
        // ⚠ **Set before the null, and cleared only when the decode has finished one way or the
        // other.** This is what tells the canvas that its artwork is coming, so promotion waits for
        // it instead of covering the loading screen with a flat fill.
        host.backdropPending = true
        host.backdropImage = null
        Thread(
            {
                val decoded = runCatching {
                    URI(wanted).toURL().openStream().use(ImageIO::read)
                }.getOrNull()
                if (decoded != null) {
                    openingBackdropCache[wanted] = decoded
                    // The play may already have moved on to another title while this decoded.
                    synchronized(this) {
                        if (openingBackdropUrl == wanted) host.backdropImage = decoded
                    }
                }
                // Always, including the failure path: a decode that never produces an image must
                // release the gate rather than leave it to the caller's deadline.
                synchronized(this) {
                    if (openingBackdropUrl == wanted) host.backdropPending = false
                }
            },
            "nuvio-opening-backdrop",
        ).apply { isDaemon = true }.start()
    }

    private fun handlePlayerEvent(type: String, value: Double) {
        if (type.startsWith(PAGE_ERROR_EVENT_PREFIX)) {
            pageLog.e { "handle=$handle ${type.removePrefix(PAGE_ERROR_EVENT_PREFIX).redactUrls()}" }
            return
        }
        if (type.startsWith(MPV_END_FILE_EVENT_PREFIX)) {
            log.d { "mpv end-file handle=$handle reason=${type.removePrefix(MPV_END_FILE_EVENT_PREFIX)}" }
            return
        }
        if (type.shouldLogNativeControlEvent()) {
            log.d { "event received handle=$handle type=$type value=$value" }
        }
        when (type) {
            "cursorActivity" -> host.noteCursorActivity()
            "firstFrame" -> {
                log.i { "firstFrame event received handle=$handle" }
                promoteNativeSurface()
            }
            // The controls page has presented its first frame of the opening overlay. Until it
            // does, the promoted native canvas is covering the Compose loading surface with a
            // flat fill, so this figure *is* the length of the desktop hand-over gap - the only
            // part of the "choose a source, then a black screen" report that no log could
            // previously account for.
            "didPaintOpening" -> {
                val attachedAt = openingAttachedAtMs
                val elapsed = if (attachedAt > 0L) {
                    System.currentTimeMillis() - attachedAt
                } else {
                    -1L
                }
                log.i { "opening overlay painted handle=$handle afterAttachMs=$elapsed" }
            }
            "scrubChange" -> {
                val handled = onScrubChange(value.toLong())
                log.d { "scrubChange positionMs=${value.toLong()} handled=$handled handle=$handle" }
                if (!handled) {
                    updateLocalProgress(value.toLong())
                }
            }
            "scrubFinish" -> {
                val scrubHandled = onScrubFinished(value.toLong())
                log.d { "scrubFinish positionMs=${value.toLong()} handled=$scrubHandled handle=$handle" }
                if (!scrubHandled) {
                    seekTo(value.toLong())
                }
            }
            "toggleFullscreen" -> {
                if (onEvent(type, value)) 
                    return
                if (DesktopPlayerPictureInPicture.isEnabled) {
                    DesktopPlayerPictureInPicture.toggle()
                } else {
                    toggleDesktopAppFullscreen(SwingUtilities.getWindowAncestor(host))
                    onDesktopFullscreenChanged()
                }
            }
            "dragWindow" -> NativePlayerBridge.beginWindowDrag(handle)
            "volumeChange" -> setFallbackVolume(value.toFloat())
            "volumeChangeTemporary" -> setTemporaryVolume(value.toFloat())
            "setPlaybackSpeed" -> {
                if (onEvent(type, value)) return
                setPlaybackSpeed(value.toFloat())
            }
            else -> {
                val eventHandled = onEvent(type, value)
                if (type.shouldLogNativeControlEvent()) {
                    log.d { "event delegated type=$type handled=$eventHandled handle=$handle" }
                }
                if (eventHandled) return
                val action = type.toPlayerControlsAction()
                if (action == null) return
                val actionHandled = onAction(action)
                log.d { "action delegated action=$action handled=$actionHandled handle=$handle" }
                if (!actionHandled) {
                    handleFallbackAction(action)
                }
            }
        }
    }

    @Synchronized
    private fun updateLocalProgress(positionMs: Long) {
        controlsState = controlsState.copy(positionMs = positionMs)
        updateControls(controlsState)
    }

    private fun handleFallbackAction(action: PlayerControlsAction) {
        log.d { "fallback action=$action handle=$handle" }
        when (action) {
            PlayerControlsAction.TogglePlayback,
            PlayerControlsAction.KeyboardTogglePlayback -> {
                val current = handle
                if (current == 0L) return
                val isEnded = NativePlayerBridge.isEnded(current)
                val isPaused = NativePlayerBridge.isPaused(current)
                val durationMs = NativePlayerBridge.durationMs(current)
                // Only a real end restarts from zero; see PrematureEndOfStreamGuard.
                val isRealEnd = isEnded && (
                    durationMs <= 0L ||
                        NativePlayerBridge.positionMs(current) >= durationMs * PrematureEndOfStreamGuard.COMPLETION_FRACTION
                    )
                if (isRealEnd) {
                    NativePlayerBridge.seekTo(current, 0L)
                    NativePlayerBridge.setPaused(current, false)
                } else {
                    NativePlayerBridge.setPaused(current, !isPaused)
                }
            }
            PlayerControlsAction.SeekBack,
            PlayerControlsAction.KeyboardSeekBack -> fallbackSeekBy(-10_000L)
            PlayerControlsAction.SeekForward,
            PlayerControlsAction.KeyboardSeekForward -> fallbackSeekBy(10_000L)
            PlayerControlsAction.KeyboardVolumeDown -> adjustFallbackVolume(-10f)
            PlayerControlsAction.KeyboardVolumeUp -> adjustFallbackVolume(10f)
            PlayerControlsAction.PictureInPicture -> togglePictureInPictureFromShortcut()
            PlayerControlsAction.Speed -> cycleFallbackSpeed()
            else -> Unit
        }
    }

    fun togglePictureInPictureFromShortcut() {
        DesktopPlayerPictureInPicture.toggle()
    }

    override fun adjustVolumeBy(deltaFraction: Float): Boolean {
        adjustFallbackVolume(deltaFraction * 100f)
        return true
    }

    @Synchronized
    private fun adjustFallbackVolume(delta: Float) {
        val current = handle
        if (current != 0L) {
            val currentLevel = resolveDesktopPlayerVolumeLevel(
                requestedLevel = null,
                currentLevel = currentVolumeLevel,
                rememberedLevel = rememberedVolumeLevel,
            )
            val nextLevel = (currentLevel + (delta / 100f)).coerceDesktopPlayerVolumeLevel()
            setFallbackVolume(nextLevel)
        }
    }

    @Synchronized
    private fun setFallbackVolume(level: Float) {
        val current = handle
        if (current != 0L) {
            val nextLevel = level.coerceDesktopPlayerVolumeLevel()
            rememberedVolumeLevel = nextLevel
            currentVolumeLevel = nextLevel
            DesktopPlayerVolumeStorage.saveVolumeLevel(nextLevel)
            NativePlayerBridge.setVolume(current, nextLevel)
            controlsState = controlsState.copy(volumeLevel = nextLevel)
            updateControls(controlsState)
        }
    }

    @Synchronized
    private fun setTemporaryVolume(level: Float) {
        val current = handle
        if (current != 0L) {
            val nextLevel = level.coerceDesktopPlayerVolumeLevel()
            currentVolumeLevel = nextLevel
            NativePlayerBridge.setVolume(current, nextLevel)
            controlsState = controlsState.copy(volumeLevel = nextLevel)
            updateControls(controlsState)
        }
    }

    @Synchronized
    private fun applyRememberedVolume() {
        val current = handle
        if (current == 0L) return
        val level = startingDesktopPlayerVolumeLevel(currentVolumeLevel, rememberedVolumeLevel)
        currentVolumeLevel = level
        NativePlayerBridge.setVolume(current, level)
        controlsState = controlsState.copy(volumeLevel = level)
        log.d { "applied remembered volume level=$level handle=$current" }
    }

    private fun fallbackSeekBy(offsetMs: Long) {
        val current = handle
        if (current != 0L) {
            NativePlayerBridge.seekBy(current, offsetMs)
        }
    }

    private fun cycleFallbackSpeed() {
        val current = handle
        if (current == 0L) return
        val speeds = listOf(1f, 1.25f, 1.5f, 2f)
        val currentSpeed = NativePlayerBridge.speed(current)
        val next = speeds.firstOrNull { it > currentSpeed + 0.01f } ?: speeds.first()
        NativePlayerBridge.setSpeed(current, next)
    }

    /**
     * mpv's readiness, or [PlayerEngineReadiness.Unknown] if this bridge cannot answer.
     *
     * ⚠ **A stale local DLL is the expected failure here, not a broken one.** The Gradle task that
     * compiles `player_bridge.cpp` skips itself whenever a DLL is already in `build/native/windows`,
     * so a Kotlin-only session on a machine with no MSVC toolchain runs a bridge from before this
     * export existed. Letting the `UnsatisfiedLinkError` reach [snapshot]'s `runCatching` would turn
     * every poll into an all-loading snapshot and break playback outright, which is a far worse
     * outcome than the party falling back to buffer occupancy - so it is caught here, once, and the
     * export is not called again for the life of the process.
     */
    private fun readEngineReadiness(handle: Long, durationMs: Long): PlayerEngineReadiness {
        if (!engineReadinessExportPresent) return PlayerEngineReadiness.Unknown
        return try {
            mpvEngineReadinessFromFlags(NativePlayerBridge.engineReadinessFlags(handle), durationMs)
        } catch (error: UnsatisfiedLinkError) {
            engineReadinessExportPresent = false
            log.w(error) {
                "engineReadinessFlags is missing from this player_bridge; Watch Together falls back " +
                    "to buffer occupancy. Delete composeApp/build/native to rebuild the bridge."
            }
            PlayerEngineReadiness.Unknown
        }
    }

    fun snapshot(): PlayerPlaybackSnapshot = readState(
        fallback = PlayerPlaybackSnapshot(isLoading = true, engineName = "Desktop-mpv"),
        onFailure = ::reportSnapshotFailure,
    ) { current ->
            val isLoading = NativePlayerBridge.isLoading(current)
            val isEnded = NativePlayerBridge.isEnded(current)
            val durationMs = NativePlayerBridge.durationMs(current)
        val videoSize = desktopMpvVideoSize { name -> NativePlayerBridge.stringProperty(current, name) }
        fallbackUserAgentHostToRemember?.let { url ->
            if (!isLoading && videoSize.width > 0) {
                fallbackUserAgentHostToRemember = null
                DesktopPlaybackUserAgent.rememberFallbackUserAgentHost(url)
            }
        }
            PlayerPlaybackSnapshot(
                isLoading = isLoading,
                isPlaying = !NativePlayerBridge.isPaused(current) && !isLoading && !isEnded,
                isEnded = isEnded,
                durationMs = durationMs,
                positionMs = NativePlayerBridge.positionMs(current),
                bufferedPositionMs = NativePlayerBridge.bufferedPositionMs(current),
                playbackSpeed = NativePlayerBridge.speed(current),
            videoWidth = videoSize.width,
            videoHeight = videoSize.height,
                engineName = "Desktop-mpv",
                engineReadiness = readEngineReadiness(current, durationMs),
            )
    }

    private fun reportSnapshotFailure(failedHandle: Long, error: Throwable) {
        // ⚠ **A throwing bridge used to be indistinguishable from a source that never
        // starts.** The fallback is an all-zeros snapshot, so `PlaybackStartupWatchdog`
        // sees position 0, buffer 0 and duration 0 either way and abandons at
        // `NO_PROGRESS_DEADLINE_MS` with `NeverStarted` - the same verdict a genuinely dead
        // source earns. A 2026-09-05 report of three healthy 4K sources abandoned in a row,
        // fixed by restarting the app, could not be told apart from three slow ones for
        // exactly this reason: the duration went from real on the first attempt to zero on
        // the next two, which is what a failing bridge call looks like from out here and
        // what a cold CDN looks like too. Saying so costs one line and settles it.
        if (snapshotFailureReportedFor != failedHandle) {
            snapshotFailureReportedFor = failedHandle
            log.w(error) { "snapshot failed handle=$failedHandle; reporting an empty loading snapshot" }
        }
    }

    /**
     * mpv's own view of the stream, for the debug self-test harness.
     *
     * Kept outside [snapshot] because the shipped polling loop does not need the additional
     * native property reads used by diagnostics.
     */
    internal fun mpvDiagnostics(): NativeMpvDiagnostics? {
        if (!isDebugBuild) return null
        val current = handle
        if (current == 0L) return null
        return runCatching { NativeMpvDiagnostics.parse(NativePlayerBridge.diagnosticsJson(current)) }.getOrNull()
    }

    /** See [NativePlayerDiagnosticsRegistry.writeFrame], which is what should be called instead. */
    internal fun requestMpvScreenshot(path: String, includeSubtitles: Boolean): Boolean {
        if (!isDebugBuild) return false
        val current = handle
        if (current == 0L) return false
        return runCatching { NativePlayerBridge.screenshotToFile(current, path, includeSubtitles) }
            .getOrDefault(false)
    }

    private inline fun <T> readState(
        fallback: T,
        onFailure: (Long, Throwable) -> Unit = { _, _ -> },
        read: (Long) -> T,
    ): T = synchronized(stateReadLock) {
        val current = handle
        if (current == 0L) return@synchronized fallback
        runCatching { read(current) }.getOrElse { error ->
            onFailure(current, error)
            fallback
        }
    }

    private fun awaitStateReads() = synchronized(stateReadLock) {}

    fun releaseBeforeNavigation(onReleased: () -> Unit) {
        releaseBeforeNavigation(onReleased, onReleaseFailed = {})
    }

    override fun releaseBeforeNavigation(
        onReleased: () -> Unit,
        onReleaseFailed: (String) -> Unit,
    ) {
        synchronized(lifecycleLock) {
            releaseRequested = true
        }
        val currentHandle = handle
        if (currentHandle != 0L) {
            runCatching { nativeSetPaused(currentHandle, true) }
        }
        val concealAction = Runnable {
            nativeSurfacePromoted = false
            host.concealInteropAirspaceForExit()
            onSurfacePromotedChanged?.invoke(false)
            PlayerExitDiagnostics.recordT3("releaseBeforeNavigation conceal (post-T2)")
            log.i { "nativeSurface=CONCEALED reason=releaseBeforeNavigation(post-T2)" }
        }
        val deferredConceal = PlayerExitDiagnostics.runAfterPreviousDraw {
            SwingUtilities.invokeLater(concealAction)
        }
        if (!deferredConceal) {
            if (SwingUtilities.isEventDispatchThread()) {
                concealAction.run()
            } else {
                SwingUtilities.invokeLater(concealAction)
            }
        }
        host.resetCursorVisibility()
        invalidateForRelease()
        val callback = ReleaseCallback(onReleased, onReleaseFailed)
        var shouldStart = false
        var immediateFailure: String? = null
        val worker = synchronized(lifecycleLock) {
            // A teardown deferred behind T2 is still active while its thread is NEW.
            val active = releaseInFlight?.takeIf { it.state != Thread.State.TERMINATED }
            when {
                terminalReleaseFailure != null -> {
                    immediateFailure = terminalReleaseFailure
                    active ?: Thread.currentThread()
                }
                active != null && releaseTimedOut -> {
                    immediateFailure = "Native player is still shutting down. Please retry or quit Nuvio."
                    active
                }
                else -> {
                    active ?: Thread({
                        awaitThreadCompletion(disposeInFlight, "native teardown")
                        awaitInFlightCreates()
                        // A create worker publishes/configures its result on the EDT before leaving
                        // createsInFlight. Release must drain those already-queued callbacks before
                        // taking the final disposal snapshot: a stale publication can reject its
                        // handle and start a tracked disposal after the create thread has exited.
                        awaitSwingCallbacksQueuedByCreates()
                        awaitThreadCompletion(disposeInFlight, "native teardown queued by create")
                        var failureMessage = synchronized(lifecycleLock) { terminalReleaseFailure }
                        val current = if (failureMessage == null) detachPlayerHandle() else 0L
                        if (current != 0L) {
                            log.d { "pre-navigation dispose started handle=$current" }
                        awaitStateReads()
                            runCatching { nativeDispose(current) }
                                .onSuccess { log.d { "pre-navigation dispose completed handle=$current" } }
                                .onFailure { error ->
                                    failureMessage = "Native player shutdown failed. Quit Nuvio before removing the player."
                                    log.w(error) { "pre-navigation dispose failed handle=$current" }
                                }
                        }
                        PlayerExitDiagnostics.recordT4(current)
                        synchronized(lifecycleLock) {
                            releaseInFlight = null
                            releaseTimedOut = false
                            if (failureMessage != null) terminalReleaseFailure = failureMessage
                        }
                    }, "nuvio-player-release").apply {
                        isDaemon = true
                        releaseInFlight = this
                        releaseTimedOut = false
                        shouldStart = true
                    }
                }
            }
        }
        if (immediateFailure != null) {
            val invoke = Runnable {
                runCatching { callback.onFailed(immediateFailure) }
                    .onFailure { error -> log.w(error) { "immediate release failure callback failed" } }
            }
            if (SwingUtilities.isEventDispatchThread()) invoke.run() else SwingUtilities.invokeLater(invoke)
            return
        }
        if (shouldStart) {
            val deferred = PlayerExitDiagnostics.runAfterPreviousDraw {
                // T2 is recorded from inside Compose's draw. One queued EDT turn lets that frame
                // present before Win32/MPV destruction starts; this is a readiness barrier, not a
                // time-based delay.
                SwingUtilities.invokeLater { worker.start() }
            }
            if (!deferred) worker.start()
        }
        val notifyReleased = Runnable {
            runCatching(callback.onReleased)
                .onFailure { error -> log.w(error) { "release callback failed" } }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            notifyReleased.run()
        } else {
            SwingUtilities.invokeLater(notifyReleased)
        }
    }

    private fun startReleaseWatchdog(worker: Thread) {
        Thread({
            try {
                Thread.sleep(releaseTimeoutMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return@Thread
            }
            val callbacks = synchronized(lifecycleLock) {
                if (releaseInFlight !== worker || !worker.isAlive) return@synchronized emptyList()
                releaseTimedOut = true
                releaseCallbacks.toList().also { releaseCallbacks.clear() }
            }
            if (callbacks.isEmpty()) return@Thread
            SwingUtilities.invokeLater {
                callbacks.forEach { pending ->
                    runCatching {
                        pending.onFailed("Native player shutdown timed out. Please retry or quit Nuvio.")
                    }.onFailure { error -> log.w(error) { "release timeout callback failed" } }
                }
            }
        }, "nuvio-player-release-watchdog").apply {
            isDaemon = true
            start()
        }
    }

    fun dispose() {
        nativeSurfacePromoted = false
        val concealAction = Runnable {
            host.isVisible = false
            onSurfacePromotedChanged?.invoke(false)
            log.i { "nativeSurface=CONCEALED reason=dispose" }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            concealAction.run()
        } else {
            SwingUtilities.invokeLater(concealAction)
        }
        host.resetCursorVisibility()
        NativePlayerDiagnosticsRegistry.clear(this)
        val accepted = synchronized(lifecycleLock) {
            if (releaseRequested) {
                false
            } else {
                pendingSource = null
                true
            }
        }
        if (!accepted) return
        host.onPeerReady = null
        disposePlayerHandle()
    }

    private fun cancelPendingAttachment() {
        synchronized(lifecycleLock) {
            pendingSource = null
        }
        host.onPeerReady = null
    }

    private fun invalidateForRelease() {
        cancelPendingAttachment()
        host.onCursorActivity = null
        onAction = { false }
        onEvent = { _, _ -> false }
        onScrubChange = { false }
        onScrubFinished = { false }
    }

    private fun awaitInFlightCreates() {
        while (true) {
            val workers = synchronized(lifecycleLock) {
                createsInFlight.removeAll { worker -> !worker.isAlive }
                createsInFlight.toList()
            }
            if (workers.isEmpty()) return
            workers.forEach { worker -> awaitThreadCompletion(worker, "native create") }
        }
    }

    private fun awaitSwingCallbacksQueuedByCreates() {
        val completed = CountDownLatch(1)
        SwingUtilities.invokeLater { completed.countDown() }
        var interrupted = false
        while (true) {
            try {
                completed.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
            log.w { "interrupted while awaiting queued native create callbacks; completion was preserved" }
        }
    }

    private fun awaitThreadCompletion(thread: Thread?, operation: String) {
        if (thread == null || thread === Thread.currentThread()) return
        var interrupted = false
        while (thread.isAlive) {
            try {
                thread.join()
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
            log.w { "interrupted while awaiting $operation; completion was preserved" }
        }
    }

    private fun detachPlayerHandle(): Long = synchronized(lifecycleLock) {
        val current = handle
        handle = 0L
        lastSentControlsStructureKey = null
        current
    }

    private fun recordTerminalDisposeFailure(error: Throwable, operation: String, nativeHandle: Long) {
        synchronized(lifecycleLock) {
            terminalReleaseFailure = "Native player shutdown failed. Quit Nuvio before removing the player."
        }
        log.w(error) { "$operation dispose failed handle=$nativeHandle" }
    }

    /** Must be called while holding [lifecycleLock]. */
    private fun startTrackedDisposeLocked(current: Long) {
        val prior = disposeInFlight?.takeIf { it.isAlive }
        disposeInFlight = Thread(
            {
                awaitThreadCompletion(prior, "prior native teardown")
                awaitStateReads()
                runCatching { nativeDispose(current) }
                    .onFailure { error -> recordTerminalDisposeFailure(error, "native", current) }
            },
            "nuvio-player-dispose",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun disposePlayerHandle() {
        synchronized(lifecycleLock) {
            if (releaseRequested) return
            val current = handle
            if (current == 0L) return
            handle = 0L
            lastSentControlsStructureKey = null
            // Register and start teardown atomically so terminal release cannot sample an empty
            // worker slot between detaching the handle and starting native disposal.
            startTrackedDisposeLocked(current)
        }
    }

    override fun play() {
        log.d { "play handle=$handle" }
        setPausedOrRemember(false)
    }

    override fun pause() {
        log.d { "pause handle=$handle" }
        setPausedOrRemember(true)
    }

    private fun setPausedOrRemember(paused: Boolean) {
        val current = synchronized(lifecycleLock) { handle.also { if (it == 0L) pausedWhileOpening = paused } }
        if (current != 0L) nativeSetPaused(current, paused)
    }

    /**
     * The same read [snapshot] makes, without waiting for the 500ms loop that calls it.
     *
     * Deliberately not logged: Watch Together calls this twice a second for the whole film.
     */
    override fun samplePositionMs(): Long? {
        val current = handle
        if (current == 0L) return null
        return runCatching { NativePlayerBridge.positionMs(current) }.getOrNull()
    }

    override val seekLog = PlayerSeekLog()

    override fun seekTo(positionMs: Long) {
        seekLog.note(positionMs)
        log.d { "seekTo positionMs=$positionMs handle=$handle" }
        handle.takeIf { it != 0L }?.let { nativeSeekTo(it, positionMs) }
    }

    override fun trySeekTo(positionMs: Long): Boolean {
        val current = handle.takeIf { it != 0L } ?: return false
        seekLog.note(positionMs)
        log.d { "trySeekTo positionMs=$positionMs handle=$current" }
        nativeSeekTo(current, positionMs)
        return true
    }

    /**
     * The seek that lands where it was asked to, for Watch Together.
     *
     * [seekTo] is a keyframe seek under `hr-seek=no`, so it lands on the nearest *earlier* keyframe -
     * eight or nine seconds early on a long-GOP release. That is invisible for a scrub and fatal for
     * a party, whose whole correction is measured against where the guest actually landed.
     *
     * **The bridge may not have this entry point.** `player_bridge.dll` is built by a separate C++
     * toolchain from the one that builds this file, so a machine without MSVC runs whatever DLL it
     * last obtained - and against a bridge from before `seekToExact` existed, the JNI lookup throws
     * `UnsatisfiedLinkError` from inside a party barrier. That surfaced as a modal error dialog over
     * the film, once per correction, on a party that was otherwise playing perfectly in sync. A
     * missing refinement is not a reason to stop: fall back to the keyframe seek, which is what the
     * party did before this method existed, and say so once.
     */
    override fun seekToExact(positionMs: Long) {
        log.d { "seekToExact positionMs=$positionMs handle=$handle" }
        val current = handle.takeIf { it != 0L } ?: return
        if (exactSeekUnsupported) return seekTo(positionMs)
        seekLog.note(positionMs)
        try {
            NativePlayerBridge.seekToExact(current, positionMs)
        } catch (missing: UnsatisfiedLinkError) {
            exactSeekUnsupported = true
            log.w(missing) {
                "this player_bridge has no seekToExact - falling back to keyframe seeks, so party " +
                    "corrections will land on the nearest earlier keyframe"
            }
            seekTo(positionMs)
        }
    }

    /** Latched on the first miss: the lookup fails identically every time, and it is not free. */
    private var exactSeekUnsupported = false

    override fun seekBy(offsetMs: Long) {
        log.d { "seekBy offsetMs=$offsetMs handle=$handle" }
        handle.takeIf { it != 0L }?.let { current ->
            seekLog.noteBy(offsetMs, samplePositionMs())
            NativePlayerBridge.seekBy(current, offsetMs)
        }
    }

    override fun playWithoutAudio() {
        val pending = pendingSource ?: return
        val positionMs = handle.takeIf { it != 0L }
            ?.let { current -> runCatching { NativePlayerBridge.positionMs(current) }.getOrNull() }
            ?: pending.initialPositionMs
        attach(
            sourceUrl = pending.sourceUrl,
            sourceHeaders = pending.headerLines.toHeaderMap(),
            lavfOptions = pending.lavfOptions,
            playWhenReady = pending.playWhenReady,
            initialPositionMs = positionMs.coerceAtLeast(0L),
            initialProgressFraction = pending.initialProgressFraction,
            decoderPriority = pending.decoderPriority,
            nvidiaRtxSuperResolutionEnabled = pending.nvidiaRtxSuperResolutionEnabled,
            nvidiaRtxHdrEnabled = pending.nvidiaRtxHdrEnabled,
            disableAudio = true,
            onError = pending.onError,
        )
    }

    override fun retry() {
        val pending = pendingSource ?: return
        attach(
            sourceUrl = pending.sourceUrl,
            sourceAudioUrl = pending.sourceAudioUrl,
            sourceHeaders = pending.requestedHeaders,
            lavfOptions = pending.lavfOptions,
            playWhenReady = pending.playWhenReady,
            initialPositionMs = pending.initialPositionMs,
            initialProgressFraction = pending.initialProgressFraction,
            decoderPriority = pending.decoderPriority,
            nvidiaRtxSuperResolutionEnabled = pending.nvidiaRtxSuperResolutionEnabled,
            nvidiaRtxHdrEnabled = pending.nvidiaRtxHdrEnabled,
            onError = pending.onError,
        )
    }

    override fun reopen(positionMs: Long, playWhenReady: Boolean) {
        val pending = pendingSource ?: return
        attach(
            sourceUrl = pending.sourceUrl,
            sourceHeaders = pending.headerLines.toHeaderMap(),
            lavfOptions = pending.lavfOptions,
            playWhenReady = playWhenReady,
            initialPositionMs = positionMs,
            decoderPriority = pending.decoderPriority,
            nvidiaRtxSuperResolutionEnabled = pending.nvidiaRtxSuperResolutionEnabled,
            nvidiaRtxHdrEnabled = pending.nvidiaRtxHdrEnabled,
            disableAudio = pending.disableAudio,
            onError = pending.onError,
        )
    }

    override fun setPlaybackSpeed(speed: Float) {
        log.d { "setPlaybackSpeed speed=$speed handle=$handle" }
        handle.takeIf { it != 0L }?.let { NativePlayerBridge.setSpeed(it, speed) }
    }

    override fun getAudioTracks(): List<AudioTrack> =
        decodeTracks { NativePlayerBridge.audioTracksJson(it) }.map { track ->
            AudioTrack(
                index = track.index,
                id = track.id,
                label = track.label,
                language = track.language.takeUnless(String::isBlank),
                isSelected = track.selected,
            )
        }

    override suspend fun getChapters(): List<PlayerChapter> {
        if (!PlayerSettingsRepository.uiState.value.androidExoChaptersEnabled) return emptyList()
        val current = handle.takeIf { it != 0L } ?: return emptyList()
        val count = NativePlayerBridge.stringProperty(current, "chapter-list/count").toIntOrNull() ?: return emptyList()
        return (0 until count).mapNotNull { index ->
            val seconds = NativePlayerBridge.stringProperty(current, "chapter-list/$index/time").toDoubleOrNull()
                ?: return@mapNotNull null
            PlayerChapter(
                startMs = (seconds * 1000.0).toLong(),
                title = NativePlayerBridge.stringProperty(current, "chapter-list/$index/title").takeIf { it.isNotBlank() },
            )
        }
    }

    override suspend fun getMediaInfo(): PlayerMediaInfo {
        val current = handle.takeIf { it != 0L } ?: return PlayerMediaInfo()
        return mpvMediaInfo { name -> NativePlayerBridge.stringProperty(current, name).takeIf { it.isNotBlank() } }
    }

    override suspend fun hasGivenUpOnPicture(): Boolean {
        val current = handle.takeIf { it != 0L && !isReleasing } ?: return false
        return mpvGaveUpOnPicture { name -> NativePlayerBridge.stringProperty(current, name).takeIf { it.isNotBlank() } }
    }

    override fun getSubtitleTracks(): List<SubtitleTrack> {
        val externalTrackIds = externalSubtitleTrackIds()
        return decodeTracks { NativePlayerBridge.subtitleTracksJson(it) }
            .filterNot { it.id in externalTrackIds }
            .map { track ->
            SubtitleTrack(
                index = track.index,
                id = track.id,
                    label = track.label.takeUnless { it.equals(track.language, ignoreCase = true) }.orEmpty(),
                language = track.language.takeUnless(String::isBlank),
                isSelected = track.selected,
                isForced = track.forced || inferForcedSubtitleTrack(
                    label = track.label,
                    language = track.language,
                    trackId = track.id,
                ),
                isExternal = track.external == true,
                isDefault = track.default,
                isOriginKnown = track.external != null,
                    formatBadge = subtitleFormatBadgeForCodec(track.codec),
            )
        }
    }

    private fun externalSubtitleTrackIds(): Set<String> {
        val current = handle.takeIf { it != 0L } ?: return emptySet()
        val count = NativePlayerBridge.stringProperty(current, "track-list/count").toIntOrNull() ?: return emptySet()
        return (0 until count)
            .filter { index ->
                NativePlayerBridge.stringProperty(current, "track-list/$index/type") == "sub" &&
                    NativePlayerBridge.stringProperty(current, "track-list/$index/external") == "yes"
            }
            .map { index -> NativePlayerBridge.stringProperty(current, "track-list/$index/id") }
            .toSet()
    }

    override fun applyAudioLanguagePreferences(languages: List<String>) {
        if (languages.isEmpty()) return
        val current = handle.takeIf { it != 0L } ?: return
        val tracks = getAudioTracks()
        val track = tracks.getOrNull(resolvePreferredAudioTrackIndex(tracks, languages)) ?: return
        val trackId = track.id.toIntOrNull() ?: return
        log.d { "applyAudioLanguagePreferences trackId=$trackId language=${track.language} preferences=$languages" }
        NativePlayerBridge.selectAudioTrack(current, trackId)
    }

    override fun selectAudioTrack(index: Int) {
        val current = handle.takeIf { it != 0L } ?: return
        val tracks = decodeTracks { NativePlayerBridge.audioTracksJson(it) }
        val trackId = resolveTrackId(index, tracks) ?: run {
            log.w { "selectAudioTrack missing track index=$index count=${tracks.size} handle=$current" }
            return
        }
        log.d { "selectAudioTrack index=$index trackId=$trackId count=${tracks.size} handle=$current" }
        NativePlayerBridge.selectAudioTrack(current, trackId)
    }

    override fun selectSubtitleTrack(index: Int) {
        val current = handle.takeIf { it != 0L } ?: return
        if (index < 0) {
            log.d { "selectSubtitleTrack off handle=$current" }
            NativePlayerBridge.selectSubtitleTrack(current, -1)
            return
        }
        val tracks = decodeTracks { NativePlayerBridge.subtitleTracksJson(it) }
        val trackId = resolveTrackId(index, tracks) ?: run {
            log.w { "selectSubtitleTrack missing track index=$index count=${tracks.size} handle=$current" }
            return
        }
        log.d { "selectSubtitleTrack index=$index trackId=$trackId count=${tracks.size} handle=$current" }
        NativePlayerBridge.selectSubtitleTrack(current, trackId)
        applyPendingSubtitleSettings()
    }

    override fun setSubtitleUri(url: String) {
        log.d { "setSubtitleUri ${url.toPlaybackLogKey()} handle=$handle" }
        handle.takeIf { it != 0L }?.let { current ->
            NativePlayerBridge.clearExternalSubtitles(current)
            NativePlayerBridge.addSubtitleUrl(current, url)
        }
    }

    override fun clearExternalSubtitle() {
        log.d { "clearExternalSubtitle handle=$handle" }
        handle.takeIf { it != 0L }?.let(NativePlayerBridge::clearExternalSubtitles)
    }

    override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
        val current = handle.takeIf { it != 0L } ?: return
        val trackId = if (trackIndex < 0) {
            -1
        } else {
            val tracks = decodeTracks { NativePlayerBridge.subtitleTracksJson(it) }
            resolveTrackId(trackIndex, tracks) ?: run {
                log.w { "clearExternalSubtitleAndSelect missing track index=$trackIndex count=${tracks.size} handle=$current" }
                return
            }
        }
        log.d { "clearExternalSubtitleAndSelect trackIndex=$trackIndex trackId=$trackId handle=$current" }
        NativePlayerBridge.clearExternalSubtitlesAndSelect(current, trackId)
        applyPendingSubtitleSettings()
    }

    override fun setSubtitleVisible(visible: Boolean) {
        handle.takeIf { it != 0L }?.let { NativePlayerBridge.setSubtitleVisible(it, visible) }
    }

    override fun setSubtitleDelayMs(delayMs: Int) {
        val clamped = delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
        pendingSubtitleDelayMs = clamped
        handle.takeIf { it != 0L }?.let { current ->
            NativePlayerBridge.setSubtitleDelayMs(current, clamped)
        }
    }

    override val supportsAssStyleCustomization = true

    override val rendersAssNatively = true

    override fun applySubtitleStyle(style: SubtitleStyleState, useLibass: Boolean) {
        pendingSubtitleStyle = style
        pendingUseLibass = !style.appearance.customizeAss
        handle.takeIf { it != 0L }?.let { current ->
            applySubtitleStyle(current, style, !style.appearance.customizeAss)
        }
    }

    private fun applyPendingSubtitleSettings() {
        val current = handle.takeIf { it != 0L } ?: return
        pendingSubtitleDelayMs?.let { delayMs ->
            NativePlayerBridge.setSubtitleDelayMs(current, delayMs)
        }
        pendingSubtitleStyle?.let { style ->
            applySubtitleStyle(current, style, pendingUseLibass)
        }
    }

    private fun applySubtitleStyle(handle: Long, style: SubtitleStyleState, useLibass: Boolean) {
        val shadow = style.toMpvSubtitleShadow()
        NativePlayerBridge.applySubtitleStyle(
            handle = handle,
            textColor = style.textColor.toMpvColorString(),
            backgroundColor = style.backgroundColor.toMpvColorString(),
            outlineColor = shadow.outlineColor,
            outlineSize = shadow.outlineSize,
            bold = style.bold,
            fontSize = style.toMpvSubtitleFontSize(),
            subPos = style.toMpvSubtitlePosition(),
            useLibass = useLibass,
            stripSdh = style.stripSdh,
        )
        NativePlayerBridge.setSubtitleAppearance(
            handle = handle,
            font = SubtitleFontResolver.mpvFontName(style.appearance.fontId),
            fontsDir = SubtitleFontResolver.fontsDir(),
            shadowColor = shadow.color,
            shadowOffset = shadow.offset,
            shadowBlur = shadow.blur,
        )
    }

    private fun decodeTracks(readJson: (Long) -> String): List<NativeMpvTrack> {
        val current = handle.takeIf { it != 0L } ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<NativeMpvTrack>>(readJson(current))
        }.getOrDefault(emptyList())
    }
}

private fun String.toPlaybackLogKey(): String {
    val scheme = substringBefore(':', missingDelimiterValue = "unknown")
        .takeIf { it.isNotBlank() }
        ?: "unknown"
    return "scheme=$scheme length=$length hash=${hashCode()}"
}

private val logUrlPattern = Regex("""(https?)://([^/\s"']+)[^\s"']*""", RegexOption.IGNORE_CASE)

/**
 * Keeps scheme and host, drops path and query. mpv quotes the URL it failed on, and debrid and
 * addon URLs carry credentials in exactly those parts - these logs are sent in by users.
 */
internal fun String.redactUrls(): String = logUrlPattern.replace(this) { match ->
    "${match.groupValues[1]}://${match.groupValues[2]}/…"
}

private fun String.shouldLogNativeControlEvent(): Boolean {
    val normalized = lowercase()
    return normalized.contains("audio") ||
        normalized.contains("subtitle") ||
        normalized.contains("speed") ||
        normalized.contains("scrub") ||
        normalized.contains("seek") ||
        normalized.contains("episode") ||
        normalized == "resize" ||
        normalized == "toggle"
}

@Serializable
private data class NativeMpvTrack(
    val index: Int = 0,
    val id: String = "",
    val label: String = "",
    val language: String = "",
    val codec: String = "",
    val selected: Boolean = false,
    val forced: Boolean = false,
    /**
     * mpv `track-list/N/external`. Null from a bridge built before it was added, which must read as
     * "origin unknown" - never as "inside the file".
     */
    val external: Boolean? = null,
    /** mpv `track-list/N/default` - the container's own default-track flag. */
    val default: Boolean = false,
)

private fun resolveTrackId(index: Int, tracks: List<NativeMpvTrack>): Int? =
    tracks.firstNotNullOfOrNull { track ->
        if (track.index == index) {
            track.id.toIntOrNull()
        } else {
            null
        }
    } ?: tracks.getOrNull(index)?.id?.toIntOrNull()

private fun Color.toMpvColorString(): String {
    val alphaInt = (alpha * 255f).toInt().coerceIn(0, 255)
    val redInt = (red * 255f).toInt().coerceIn(0, 255)
    val greenInt = (green * 255f).toInt().coerceIn(0, 255)
    val blueInt = (blue * 255f).toInt().coerceIn(0, 255)
    return buildString {
        append('#')
        append(alphaInt.toHexByte())
        append(redInt.toHexByte())
        append(greenInt.toHexByte())
        append(blueInt.toHexByte())
    }
}

// Nuvio Z: the mapping lives in `SubtitleRenderGeometry.kt`, shared with Advanced Setup's preview.
private fun SubtitleStyleState.toMpvSubtitlePosition(): Int = mpvSubtitlePosition(bottomOffset)

private const val OUTLINED_SHADOW_OPACITY_SCALE = 0.47f

private data class MpvSubtitleShadow(
    val color: String,
    val offset: Float,
    val blur: Float,
    val outlineColor: String,
    val outlineSize: Float,
)

private fun SubtitleStyleState.toMpvSubtitleShadow(): MpvSubtitleShadow {
    val outlineSize = mpvSubtitleOutlineSize(outlineEnabled, outlineWidth)
    val outlineColor = outlineColor.toMpvColorString()
    if (!appearance.shadowEnabled) {
        return MpvSubtitleShadow(
            color = "#00000000",
            offset = 0f,
            blur = 0f,
            outlineColor = outlineColor,
            outlineSize = outlineSize,
        )
    }
    val softened = backgroundColor.alpha == 0f
    val needsGlyphGuard = softened && outlineSize == 0f
    val opacityScale = if (softened && !needsGlyphGuard) OUTLINED_SHADOW_OPACITY_SCALE else 1f
    val shadowAlpha = (appearance.shadowOpacity * 255 / 100 * opacityScale).roundToInt().coerceIn(0, 255)
    return MpvSubtitleShadow(
        color = "#" + shadowAlpha.toHexByte() + "000000",
        offset = appearance.shadowSize.toFloat(),
        blur = if (softened) (appearance.shadowSize * 0.5f + 1f).coerceIn(1.5f, 4f) else 0f,
        outlineColor = if (needsGlyphGuard) "#00000000" else outlineColor,
        outlineSize = if (needsGlyphGuard) 1f else outlineSize,
    )
}

private fun SubtitleStyleState.toMpvSubtitleFontSize(): Float = mpvSubtitleFontSize(fontSizeSp)

private fun Int.toHexByte(): String {
    val digits = "0123456789ABCDEF"
    val value = coerceIn(0, 255)
    return buildString {
        append(digits[value / 16])
        append(digits[value % 16])
    }
}

private data class PendingSource(
    val sourceUrl: String,
    val sourceAudioUrl: String?,
    val headerLines: List<String>,
    val requestedHeaders: Map<String, String>,
    val fallbackFromHostCache: Boolean,
    val userAgentRetried: Boolean,
    val lavfOptions: String,
    val playWhenReady: Boolean,
    val initialPositionMs: Long,
    val initialProgressFraction: Float?,
    val decoderPriority: Int,
    val nvidiaRtxSuperResolutionEnabled: Boolean,
    val nvidiaRtxHdrEnabled: Boolean,
    val disableAudio: Boolean = false,
    val onError: (String?) -> Unit,
)

private fun Map<String, String>.toHeaderLines(): List<String> =
    entries.mapNotNull { (key, value) ->
        val cleanKey = key.trim()
        val cleanValue = value.trim()
        if (cleanKey.isBlank() || cleanValue.isBlank()) {
            null
        } else {
            "$cleanKey: $cleanValue"
        }
    }

private fun List<String>.toHeaderMap(): Map<String, String> =
    mapNotNull { line ->
        val separator = line.indexOf(':')
        if (separator <= 0) return@mapNotNull null
        line.substring(0, separator).trim() to line.substring(separator + 1).trim()
    }.toMap()

private fun String.toPlayerControlsAction(): PlayerControlsAction? =
    when (this) {
        "toggleChrome" -> PlayerControlsAction.ToggleChrome
        "back" -> PlayerControlsAction.Back
        "chooseManually" -> PlayerControlsAction.ChooseManually
        "toggle" -> PlayerControlsAction.TogglePlayback
        "keyboardToggle" -> PlayerControlsAction.KeyboardTogglePlayback
        "seekBack" -> PlayerControlsAction.SeekBack
        "keyboardSeekBack" -> PlayerControlsAction.KeyboardSeekBack
        "seekForward" -> PlayerControlsAction.SeekForward
        "keyboardSeekForward" -> PlayerControlsAction.KeyboardSeekForward
        "keyboardVolumeDown" -> PlayerControlsAction.KeyboardVolumeDown
        "keyboardVolumeUp" -> PlayerControlsAction.KeyboardVolumeUp
        "pictureInPicture", "pip" -> PlayerControlsAction.PictureInPicture
        "resize" -> PlayerControlsAction.ResizeMode
        "speed" -> PlayerControlsAction.Speed
        "subtitles" -> PlayerControlsAction.Subtitles
        "audio" -> PlayerControlsAction.Audio
        "sources" -> PlayerControlsAction.Sources
        "episodes" -> PlayerControlsAction.Episodes
        "nextEpisode" -> PlayerControlsAction.NextEpisode
        "external" -> PlayerControlsAction.OpenExternalPlayer
        "submitIntro" -> PlayerControlsAction.SubmitIntro
        "watchTogether" -> PlayerControlsAction.WatchTogether
        "videoSettings" -> PlayerControlsAction.VideoSettings
        else -> null
    }

private data class NativeControlsStructureKey(
    val state: PlayerControlsState,
    val isFullscreen: Boolean,
    val isInPip: Boolean,
)

internal fun PlayerControlsState.toControlsJson(isFullscreen: Boolean, onImageReady: () -> Unit = {}): String =
    buildString {
        append('{')
        appendJsonField("title", title)
        append(',')
        appendJsonField("episodeText", episodeText)
        append(',')
        appendJsonField("streamTitle", streamTitle)
        append(',')
        appendJsonField("providerName", providerName)
        append(',')
        appendJsonField("pauseOverlayEnabled", pauseOverlayEnabled)
        append(',')
        appendJsonField("pauseOverlayWatchingLabel", pauseOverlayWatchingLabel)
        append(',')
        appendJsonField("pauseOverlayLogo", pauseOverlayLogo.orEmpty())
        append(',')
        appendJsonField("pauseOverlayEpisodeInfo", pauseOverlayEpisodeInfo)
        append(',')
        appendJsonField("pauseOverlayEpisodeTitle", pauseOverlayEpisodeTitle)
        append(',')
        appendJsonField("pauseOverlayDescription", pauseOverlayDescription)
        append(',')
        appendJsonField("resizeModeLabel", resizeModeLabel)
        append(',')
        appendJsonField("playbackSpeedLabel", playbackSpeedLabel)
        append(',')
        appendJsonField("holdToSpeedEnabled", holdToSpeedEnabled)
        append(',')
        appendJsonField("holdToSpeedValue", holdToSpeedValue)
        append(',')
        appendJsonField("isFullscreen", isFullscreen)
        append(',')
        appendJsonField("volumeLevel", volumeLevel)
        append(',')
        appendJsonField("unmutedVolumeLevel", rememberedVolumeLevel)
        append(',')
        appendJsonField("subtitlesLabel", subtitlesLabel)
        append(',')
        appendJsonField("audioLabel", audioLabel)
        append(',')
        appendJsonField("sourcesLabel", sourcesLabel)
        append(',')
        appendJsonField("episodesLabel", episodesLabel)
        append(',')
        appendJsonField("nextEpisodeLabel", nextEpisodeLabel)
        append(',')
        appendJsonField("externalPlayerLabel", externalPlayerLabel)
        append(',')
        appendJsonField("playLabel", playLabel)
        append(',')
        appendJsonField("pauseLabel", pauseLabel)
        append(',')
        appendJsonField("closeLabel", closeLabel)
        append(',')
        appendJsonField("mutedLabel", mutedLabel)
        append(',')
        appendJsonField("muteLabel", muteLabel)
        append(',')
        appendJsonField("unmuteLabel", unmuteLabel)
        append(',')
        appendJsonField("showRemainingTimeLabel", showRemainingTimeLabel)
        append(',')
        appendJsonField("showElapsedTimeLabel", showElapsedTimeLabel)
        append(',')
        appendJsonField("volumeLevelLabelFormat", volumeLevelLabelFormat)
        append(',')
        appendJsonField("submitIntroLabel", submitIntroLabel)
        append(',')
        appendJsonField("videoSettingsLabel", videoSettingsLabel)
        append(',')
        appendJsonField("watchTogetherLabel", z.watchTogetherLabel)
        append(',')
        appendJsonField("playbackErrorTitle", playbackErrorTitle)
        append(',')
        appendJsonField("playbackErrorMessage", playbackErrorMessage)
        append(',')
        appendJsonField("playbackErrorActionLabel", playbackErrorActionLabel)
        append(',')
        appendJsonArrayField("playbackErrorActions", playbackErrorActions) { action ->
            append('{')
            appendJsonField("id", action.id)
            append(',')
            appendJsonField("label", action.label)
            append('}')
        }
        append(',')
        appendJsonField("sourcesPanelTitle", sourcesPanelTitle)
        append(',')
        appendJsonField("episodesPanelTitle", episodesPanelTitle)
        append(',')
        appendJsonField("streamsPanelTitle", streamsPanelTitle)
        append(',')
        appendJsonField("allFilterLabel", allFilterLabel)
        append(',')
        appendJsonField("reloadLabel", reloadLabel)
        append(',')
        appendJsonField("backLabel", backLabel)
        append(',')
        appendJsonField("panelCloseLabel", panelCloseLabel)
        append(',')
        appendJsonField("cancelLabel", cancelLabel)
        append(',')
        appendJsonField("playingLabel", playingLabel)
        append(',')
        appendJsonField("noStreamsLabel", noStreamsLabel)
        append(',')
        appendJsonField("noEpisodesLabel", noEpisodesLabel)
        append(',')
        appendJsonField("submitIntroPanelTitle", submitIntroPanelTitle)
        append(',')
        appendJsonField("submitIntroSegmentTypeLabel", submitIntroSegmentTypeLabel)
        append(',')
        appendJsonField("submitIntroSegmentIntroLabel", submitIntroSegmentIntroLabel)
        append(',')
        appendJsonField("submitIntroSegmentRecapLabel", submitIntroSegmentRecapLabel)
        append(',')
        appendJsonField("submitIntroSegmentOutroLabel", submitIntroSegmentOutroLabel)
        append(',')
        appendJsonField("submitIntroStartTimeLabel", submitIntroStartTimeLabel)
        append(',')
        appendJsonField("submitIntroEndTimeLabel", submitIntroEndTimeLabel)
        append(',')
        appendJsonField("submitIntroCaptureLabel", submitIntroCaptureLabel)
        append(',')
        appendJsonField("submitIntroSubmitLabel", submitIntroSubmitLabel)
        append(',')
        appendJsonField("p2pConsentTitle", p2pConsentTitle)
        append(',')
        appendJsonField("p2pConsentBody", p2pConsentBody)
        append(',')
        appendJsonField("p2pConsentEnableLabel", p2pConsentEnableLabel)
        append(',')
        appendJsonField("p2pConsentCancelLabel", p2pConsentCancelLabel)
        append(',')
        appendJsonField("speedPanelTitle", speedPanelTitle)
        append(',')
        appendJsonField("audioTracksPanelTitle", audioTracksPanelTitle)
        append(',')
        appendJsonField("noAudioTracksLabel", noAudioTracksLabel)
        append(',')
        appendJsonField("subtitlesPanelTitle", subtitlesPanelTitle)
        append(',')
        appendJsonField("subtitleLanguagesLabel", subtitleLanguagesLabel)
        append(',')
        appendJsonField("subtitleBuiltInTabLabel", subtitleBuiltInTabLabel)
        append(',')
        appendJsonField("subtitleAddonsTabLabel", subtitleAddonsTabLabel)
        append(',')
        appendJsonField("subtitleStyleTabLabel", subtitleStyleTabLabel)
        append(',')
        appendJsonField("customSubtitleStyleLabel", customSubtitleStyleLabel)
        append(',')
        appendJsonField("forcedLabel", forcedLabel)
        append(',')
        appendJsonField("noneLabel", noneLabel)
        append(',')
        appendJsonField("noSubtitlesLabel", noSubtitlesLabel)
        append(',')
        appendJsonField("subtitleDelayLabel", subtitleDelayLabel)
        append(',')
        appendJsonField("resetLabel", resetLabel)
        append(',')
        appendJsonField("autoSyncLabel", autoSyncLabel)
        append(',')
        appendJsonField("reloadSmallLabel", reloadSmallLabel)
        append(',')
        appendJsonField("captureLineLabel", captureLineLabel)
        append(',')
        appendJsonField("selectAddonSubtitleFirstLabel", selectAddonSubtitleFirstLabel)
        append(',')
        appendJsonField("loadingSubtitleLinesLabel", loadingSubtitleLinesLabel)
        append(',')
        appendJsonField("fontSizeLabel", fontSizeLabel)
        append(',')
        appendJsonField("outlineLabel", outlineLabel)
        append(',')
        appendJsonField("boldLabel", boldLabel)
        append(',')
        appendJsonField("bottomOffsetLabel", bottomOffsetLabel)
        append(',')
        appendJsonField("colorLabel", colorLabel)
        append(',')
        appendJsonField("textOpacityLabel", textOpacityLabel)
        append(',')
        appendJsonField("outlineColorLabel", outlineColorLabel)
        append(',')
        appendJsonField("fontLabel", fontLabel)
        append(',')
        appendJsonField("backgroundColorLabel", backgroundColorLabel)
        append(',')
        appendJsonField("backgroundOpacityLabel", backgroundOpacityLabel)
        append(',')
        appendJsonField("fontImportLabel", fontImportLabel)
        append(',')
        appendJsonField("fontImportHint", fontImportHint)
        append(',')
        appendJsonField("fontImportError", fontImportError)
        append(',')
        appendJsonField("doneLabel", doneLabel)
        append(',')
        appendJsonField("fontRemoveLabel", fontRemoveLabel)
        append(',')
        appendJsonField("subtitleFontImportFailed", subtitleFontImportFailed)
        append(',')
        appendJsonField("shadowLabel", shadowLabel)
        append(',')
        appendJsonField("shadowOpacityLabel", shadowOpacityLabel)
        append(',')
        appendJsonField("shadowSizeLabel", shadowSizeLabel)
        append(',')
        appendJsonArrayField("subtitleFonts", subtitleFonts) {
            append("{\"id\":").append(it.id.toJsonString())
            append(",\"label\":").append(it.label.toJsonString())
            append('}')
        }
        append(',')
        appendJsonField("noSubtitleLinesFoundLabel", noSubtitleLinesFoundLabel)
        append(',')
        appendJsonField("resetDefaultsLabel", resetDefaultsLabel)
        append(',')
        appendJsonField("onLabel", onLabel)
        append(',')
        appendJsonField("offLabel", offLabel)
        append(',')
        appendJsonField("themeAccentColor", themeAccentColor)
        append(',')
        appendJsonArrayField("themeAccentGradientColors", themeAccentGradientColors) { append(it.toJsonString()) }
        append(',')
        appendJsonField("themeAccentStrongColor", themeAccentStrongColor)
        append(',')
        appendJsonField("themeOnAccentColor", themeOnAccentColor)
        append(',')
        appendJsonField("themeFocusColor", themeFocusColor)
        append(',')
        appendJsonField("themeSelectedSurfaceColor", themeSelectedSurfaceColor)
        append(',')
        appendJsonField("themeSelectedSurfaceHoverColor", themeSelectedSurfaceHoverColor)
        append(',')
        appendJsonField("themeSelectedRingColor", themeSelectedRingColor)
        append(',')
        appendJsonField("themeTimelineFillColor", themeTimelineFillColor)
        append(',')
        appendJsonField("themeTimelineTrackColor", themeTimelineTrackColor)
        append(',')
        appendJsonField("themeBufferingColor", themeBufferingColor)
        append(',')
        appendJsonField("themeBufferingTrackColor", themeBufferingTrackColor)
        append(',')
        appendJsonField("themeControlForegroundColor", themeControlForegroundColor)
        append(',')
        appendJsonField("themeSurfaceElevatedColor", themeSurfaceElevatedColor)
        append(',')
        appendJsonField("themeSurfaceCardColor", themeSurfaceCardColor)
        append(',')
        appendJsonField("themeSurfacePopoverColor", themeSurfacePopoverColor)
        append(',')
        appendJsonField("themeTextPrimaryColor", themeTextPrimaryColor)
        append(',')
        appendJsonField("themeTextSecondaryColor", themeTextSecondaryColor)
        append(',')
        appendJsonField("themeTextMutedColor", themeTextMutedColor)
        append(',')
        appendJsonField("themeBorderDefaultColor", themeBorderDefaultColor)
        append(',')
        appendJsonField("themeDangerColor", themeDangerColor)
        append(',')
        appendJsonField("isPlaying", isPlaying)
        append(',')
        appendJsonField("isLoading", isLoading)
        append(',')
        appendJsonField(
            "pipLabel",
            if (DesktopHostOs.current == DesktopHostOs.WINDOWS ||
                DesktopHostOs.current == DesktopHostOs.MACOS
            ) {
                pipLabel
            } else {
                ""
            },
        )
        append(',')
        appendJsonField("lockLabel", lockLabel)
        append(',')
        appendJsonField("unlockLabel", unlockLabel)
        append(',')
        appendJsonField("isInPip", DesktopPlayerPictureInPicture.isEnabled)
        append(',')
        appendJsonField("controlsVisible", controlsVisible)
        append(',')
        appendJsonArrayField("parentalWarnings", parentalWarnings) { appendParentalWarningJson(it) }
        append(',')
        appendJsonField("showParentalGuide", showParentalGuide)
        append(',')
        appendJsonField("showOpeningOverlay", showOpeningOverlay)
        append(',')
        appendJsonField("openingArtwork", openingArtwork.orEmpty())
        append(',')
        appendJsonField("openingLogo", openingLogo.orEmpty())
        append(',')
        appendJsonField("openingTitle", openingTitle)
        append(',')
        appendJsonField("openingMessage", openingMessage.orEmpty())
        append(',')
        appendJsonField("openingProgress", openingProgress)
        append(',')
        // Scale is not a progress fraction: the nullable-float writer clamps values to 0..1.
        append("\"openingScale\":").append(z.openingScale.takeIf { it.isFinite() && it > 0f } ?: 1f)
        append(',')
        appendJsonField("openingStageLabel", z.openingStageLabel)
        append(',')
        appendJsonField("openingDetail", z.openingDetail)
        append(',')
        appendJsonField("openingPlayNowLabel", z.openingPlayNowLabel)
        append(',')
        appendJsonField("openingAttemptLabel", z.openingAttemptLabel)
        append(',')
        appendJsonArrayField("openingFacts", z.openingFacts) { appendOpeningFactJson(it) }
        append(',')
        appendJsonField("openingOffersManualEscape", z.openingOffersManualEscape)
        append(',')
        appendJsonField("openingManualEscapeLabel", z.openingManualEscapeLabel)
        append(',')
        appendJsonField("openingProviderLine", z.openingProviderLine)
        append(',')
        appendJsonField("openingReleaseName", z.openingReleaseName)
        append(',')
        appendPartyStatusJson(z.partyStatus)
        append(',')
        appendWatchTogetherJson(z.watchTogether)
        append(',')
        appendJsonField("partyTransportLocked", z.partyTransportLocked)
        append(',')
        appendJsonField("partyHostName", z.partyHostName)
        append(',')
        appendJsonField("socialNotificationVisible", z.socialNotificationVisible)
        append(',')
        appendJsonField("socialNotificationActor", z.socialNotificationActor)
        append(',')
        appendJsonField("socialNotificationMessage", z.socialNotificationMessage)
        append(',')
        appendJsonArrayField("socialNotificationActions", z.socialNotificationActions) { append(it.toJsonString()) }
        append(',')
        appendJsonField("skipPromptVisible", skipPromptVisible)
        append(',')
        appendJsonField("skipPromptLabel", skipPromptLabel)
        append(',')
        appendJsonField("skipPromptStartMs", skipPromptStartMs)
        append(',')
        appendJsonField("skipPromptEndMs", skipPromptEndMs)
        append(',')
        appendJsonField("skipPromptDismissed", skipPromptDismissed)
        append(',')
        appendJsonField("nextEpisodeVisible", nextEpisodeVisible)
        append(',')
        appendJsonField("nextEpisodeHeaderLabel", nextEpisodeHeaderLabel)
        append(',')
        appendJsonField("nextEpisodeTitle", nextEpisodeTitle)
        append(',')
        appendJsonField("nextEpisodeThumbnail", nextEpisodeThumbnail)
        append(',')
        appendJsonField("nextEpisodeThumbnailBlurred", nextEpisodeThumbnailBlurred)
        append(',')
        appendJsonField("nextEpisodeStatus", nextEpisodeStatus)
        append(',')
        appendJsonField("nextEpisodeActionLabel", nextEpisodeActionLabel)
        append(',')
        appendJsonField("nextEpisodePlayable", nextEpisodePlayable)
        append(',')
        appendJsonField("nextEpisodeExitLabel", nextEpisodeExitLabel)
        append(',')
        appendJsonField("showSubmitIntro", showSubmitIntro)
        append(',')
        appendJsonField("showVideoSettings", showVideoSettings)
        append(',')
        appendJsonField("showWatchTogether", z.showWatchTogether)
        append(',')
        appendJsonField("playbackErrorStatusShown", z.playbackErrorStatusShown)
        append(',')
        appendJsonField("playbackErrorStatusTrouble", z.playbackErrorStatusTrouble)
        append(',')
        appendJsonField("playbackErrorStatusText", z.playbackErrorStatusText)
        append(',')
        appendJsonField("playbackErrorStatusLink", z.playbackErrorStatusLink)
        append(',')
        appendJsonField("playbackErrorReport", z.playbackErrorReport)
        append(',')
        appendJsonField("showSources", showSources)
        append(',')
        appendJsonField("showEpisodes", showEpisodes)
        append(',')
        appendJsonField("showNextEpisode", showNextEpisode)
        append(',')
        appendJsonField("showExternalPlayer", showExternalPlayer)
        append(',')
        appendJsonField("durationMs", durationMs)
        append(',')
        appendJsonField("positionMs", positionMs)
        append(',')
        appendJsonField("bufferedPositionMs", bufferedPositionMs)
        append(',')
        appendJsonField("sourceIsLoading", sourceIsLoading)
        append(',')
        appendJsonArrayField("sourceFilters", sourceFilters) { appendFilterItemJson(it) }
        append(',')
        appendJsonArrayField("sourceItems", sourceItems) { appendSourceItemJson(it) }
        append(',')
        appendJsonArrayField("episodeItems", episodeItems) { appendEpisodeItemJson(it) }
        append(',')
        appendJsonArrayField("episodeSeasons", episodeSeasons) { appendSeasonItemJson(it) }
        append(',')
        appendJsonField("episodeStreamsVisible", episodeStreamsVisible)
        append(',')
        appendJsonField("episodeStreamsIsLoading", episodeStreamsIsLoading)
        append(',')
        appendJsonField("selectedEpisodeLabel", selectedEpisodeLabel)
        append(',')
        appendJsonArrayField("episodeStreamFilters", episodeStreamFilters) { appendFilterItemJson(it) }
        append(',')
        appendJsonArrayField("episodeStreamItems", episodeStreamItems) { appendSourceItemJson(it) }
        append(',')
        appendJsonField("blurUnwatchedEpisodes", blurUnwatchedEpisodes)
        append(',')
        appendJsonField("submitIntroSegmentType", submitIntroSegmentType)
        append(',')
        appendJsonField("submitIntroContentKey", submitIntroContentKey)
        append(',')
        appendJsonField("submitIntroStartTime", submitIntroStartTime)
        append(',')
        appendJsonField("submitIntroEndTime", submitIntroEndTime)
        append(',')
        appendJsonField("isSubmitIntroSubmitting", isSubmitIntroSubmitting)
        append(',')
        appendJsonField("submitIntroStatusMessage", submitIntroStatusMessage)
        append(',')
        appendJsonField("showP2pConsent", showP2pConsent)
        append(',')
        appendJsonField("subtitleActiveTab", subtitleActiveTab)
        append(',')
        appendJsonArrayField("subtitleLanguageItems", subtitleLanguageItems) { appendSubtitleLanguageItemJson(it) }
        append(',')
        appendJsonArrayField("subtitleOptionItems", subtitleOptionItems) { appendSubtitleOptionItemJson(it) }
        append(',')
        appendJsonField("selectedSubtitleLanguageKey", selectedSubtitleLanguageKey)
        append(',')
        appendJsonField("selectedSubtitleOptionId", selectedSubtitleOptionId)
        append(',')
        appendJsonArrayField("addonSubtitleItems", addonSubtitleItems) { appendAddonSubtitleItemJson(it) }
        append(',')
        appendJsonField("isLoadingAddonSubtitles", isLoadingAddonSubtitles)
        append(',')
        appendJsonField("selectedAddonSubtitleId", selectedAddonSubtitleId)
        append(',')
        appendJsonField("useCustomSubtitles", useCustomSubtitles)
        append(',')
        appendJsonField("showCustomSubtitleStyleToggle", showCustomSubtitleStyleToggle)
        append(',')
        appendJsonField("customSubtitleStylingEnabled", customSubtitleStylingEnabled)
        append(',')
        appendJsonField("subtitleDelayMs", subtitleDelayMs)
        append(',')
        appendJsonField("hasSelectedAddonSubtitle", hasSelectedAddonSubtitle)
        append(',')
        appendJsonField("subtitleAutoSyncCapturedPositionMs", subtitleAutoSyncCapturedPositionMs)
        append(',')
        appendJsonArrayField("subtitleAutoSyncCues", subtitleAutoSyncCues) { appendSubtitleCueItemJson(it) }
        append(',')
        appendJsonField("subtitleAutoSyncIsLoading", subtitleAutoSyncIsLoading)
        append(',')
        appendJsonField("subtitleAutoSyncErrorMessage", subtitleAutoSyncErrorMessage)
        append(',')
        appendJsonField("subtitleStyle", subtitleStyle)
        append(',')
        appendJsonArrayField("subtitleColorSwatches", SubtitleColorSwatches.map { it.toStorageHexString() }) { append(it.toJsonString()) }
        append(',')
        appendJsonArrayField("subtitleOutlineColorSwatches", SubtitleOutlineColorSwatches.map { it.toStorageHexString() }) { append(it.toJsonString()) }
        append(',')
        appendJsonField("closeModalsToken", closeModalsToken)
        append(',')
        appendJsonField("submitIntroSuccessToken", submitIntroSuccessToken)
        append(',')
        appendJsonField("notificationMessage", notificationMessage)
        append(',')
        appendJsonField("notificationToken", notificationToken)
        append(',')
        appendJsonArrayField("badges", badges) {
            append("{\"name\":").append(it.name.toJsonString())
            append(",\"imageUrl\":").append(it.imageURL.toJsonString())
            append(",\"tagColor\":").append(it.tagColor.toJsonString())
            append(",\"tagStyle\":").append(it.tagStyle.toJsonString())
            append(",\"borderColor\":").append(it.borderColor.toJsonString())
            append('}')
        }
        append(',')
        appendJsonArrayField("chapters", chapters) {
            append("{\"startMs\":").append(it.startMs)
            append(",\"title\":").append(it.title.toJsonString())
            append('}')
        }
        append(',')
        appendJsonField("chapterTitleEnabled", chapterTitleEnabled)
        append(',')
        appendJsonField("chaptersLabel", chaptersLabel)
        append(',')
        appendJsonField("chaptersPanelTitle", chaptersPanelTitle)
        append(',')
        appendJsonField("chapterRemainingTemplate", chapterRemainingTemplate)
        append(',')
        appendJsonField("autoSyncedLabel", autoSyncedLabel)
        append(',')
        appendJsonField("subtitleSyncState", subtitleSyncState)
        append(',')
        appendJsonField("subtitleSyncStateLabel", subtitleSyncStateLabel)
        append(',')
        appendJsonField("subtitleSyncStatusTitle", subtitleSyncStatusTitle)
        append(',')
        appendJsonField("streamInfoLabel", streamInfoLabel)
        append(',')
        appendJsonArrayField("streamInfoSections", streamInfoSections) { section ->
            append("{\"title\":").append(section.title.toJsonString())
            append(",\"logo\":").append((section.logo ?: "").toJsonString())
            append(",\"name\":").append((section.name ?: "").toJsonString())
            append(",\"subtitle\":").append((section.subtitle ?: "").toJsonString())
            append(",\"description\":").append((section.description ?: "").toJsonString())
            append(",\"items\":[")
            section.items.forEachIndexed { index, item ->
                if (index > 0) append(',')
                append("{\"label\":").append(item.label.toJsonString())
                append(",\"value\":").append(item.value.toJsonString())
                append('}')
            }
            append("]}")
        }
        append(",\"party\":")
        append(partyJson.encodeToString(PlayerControlPartyState.serializer(), party.withWebviewImages(onImageReady)))
        append('}')
    }

private val partyJson = Json { encodeDefaults = true }

private fun PlayerControlPartyState.withWebviewImages(onImageReady: () -> Unit): PlayerControlPartyState =
    copy(profile = profile.copy(imageUrl = if (active) "" else WebviewImages.resolve(profile.imageUrl, onImageReady)))

private fun PlayerControlsState.nativeControlsStructureKey(): PlayerControlsState =
    copy(
        isPlaying = false,
        isLoading = false,
        durationMs = 0L,
        positionMs = 0L,
        bufferedPositionMs = 0L,
    )

private fun StringBuilder.appendJsonField(name: String, value: String) {
    append('"').append(name).append("\":")
    append(value.toJsonString())
}

private fun StringBuilder.appendJsonField(name: String, value: Boolean) {
    append('"').append(name).append("\":").append(value)
}

private fun StringBuilder.appendJsonField(name: String, value: Long) {
    append('"').append(name).append("\":").append(value)
}

private fun StringBuilder.appendJsonField(name: String, value: Float?) {
    append('"').append(name).append("\":")
    if (value == null || value.isNaN() || value.isInfinite()) {
        append("null")
    } else if (name == "holdToSpeedValue") {
        append(value.coerceIn(1f, 4f))
    } else if (name == "volumeLevel" || name == "unmutedVolumeLevel") {
        append(value.coerceDesktopPlayerVolumeLevel())
    } else {
        append(value.coerceIn(0f, 1f))
    }
}

private fun StringBuilder.appendJsonField(name: String, value: Int) {
    append('"').append(name).append("\":").append(value)
}

private fun StringBuilder.appendJsonField(name: String, value: SubtitleStyleState) {
    append('"').append(name).append("\":")
    appendSubtitleStyleJson(value)
}

private inline fun <T> StringBuilder.appendJsonArrayField(
    name: String,
    values: List<T>,
    appendValue: StringBuilder.(T) -> Unit,
) {
    append('"').append(name).append("\":[")
    values.forEachIndexed { index, value ->
        if (index > 0) append(',')
        appendValue(value)
    }
    append(']')
}

private fun StringBuilder.appendFilterItemJson(item: PlayerControlFilterItem) {
    append('{')
    appendJsonField("id", item.id)
    append(',')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("isSelected", item.isSelected)
    append(',')
    appendJsonField("isLoading", item.isLoading)
    append(',')
    appendJsonField("hasError", item.hasError)
    append('}')
}

private fun StringBuilder.appendSeasonItemJson(item: PlayerControlSeasonItem) {
    append('{')
    appendJsonField("season", item.season)
    append(',')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("isSelected", item.isSelected)
    append('}')
}

private fun StringBuilder.appendOpeningFactJson(item: PlayerOpeningFact) {
    append('{')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("value", item.value)
    append('}')
}

private fun StringBuilder.appendWatchTogetherPersonJson(item: WatchTogetherBridgePerson) {
    append('{')
    appendJsonField("name", item.name); append(',')
    appendJsonField("avatarUrl", item.avatarUrl); append(',')
    appendJsonField("colorHex", item.colorHex); append(',')
    appendJsonField("isHost", item.isHost); append(',')
    appendJsonField("isSelf", item.isSelf); append(',')
    appendJsonField("status", item.status); append(',')
    appendJsonField("tone", item.tone)
    append('}')
}

private fun StringBuilder.appendPartyStatusJson(status: PartyStatusBridgeState) {
    append("\"partyStatus\":{")
    appendJsonField("visible", status.visible); append(',')
    appendJsonField("kind", status.kind); append(',')
    appendJsonField("text", status.text); append(',')
    appendJsonField("detail", status.detail); append(',')
    appendJsonField("tone", status.tone); append(',')
    appendJsonField("action", status.action); append(',')
    appendJsonField("actionLabel", status.actionLabel); append(',')
    appendJsonField("secondaryAction", status.secondaryAction); append(',')
    appendJsonField("secondaryActionLabel", status.secondaryActionLabel); append(',')
    appendJsonArrayField("people", status.people) { person ->
        append('{')
        appendJsonField("name", person.name); append(',')
        appendJsonField("avatarUrl", person.avatarUrl); append(',')
        appendJsonField("colorHex", person.colorHex)
        append('}')
    }
    append('}')
}

private fun StringBuilder.appendWatchTogetherInviteJson(item: WatchTogetherBridgeInvite) {
    append('{')
    appendJsonField("index", item.index); append(',')
    appendJsonField("name", item.name); append(',')
    appendJsonField("avatarUrl", item.avatarUrl); append(',')
    appendJsonField("state", item.state); append(',')
    appendJsonField("watching", item.watching.orEmpty())
    append('}')
}

private fun StringBuilder.appendWatchTogetherJson(wt: WatchTogetherBridgeState) {
    append("\"watchTogether\":{")
    appendJsonField("open", wt.open); append(',')
    appendJsonField("state", wt.stateName); append(',')
    appendJsonField("badge", wt.badge); append(',')
    appendJsonField("memberCount", wt.memberCount); append(',')
    appendJsonField("buttonLabel", wt.buttonLabel); append(',')
    appendJsonField("title", wt.title); append(',')
    appendJsonField("subline", wt.subline); append(',')
    appendJsonField("message", wt.message); append(',')
    appendJsonField("offersOpenExisting", wt.offersOpenExisting); append(',')
    appendJsonField("isHost", wt.isHost); append(',')
    appendJsonField("connection", wt.connection); append(',')
    appendJsonField("connectionLabel", wt.connectionLabel); append(',')
    appendJsonField("connectionTooltip", wt.connectionTooltip); append(',')
    appendJsonArrayField("people", wt.people) { appendWatchTogetherPersonJson(it) }; append(',')
    appendJsonField("incomingVisible", wt.incomingVisible); append(',')
    appendJsonField("incomingName", wt.incomingName); append(',')
    appendJsonField("incomingAvatarUrl", wt.incomingAvatarUrl); append(',')
    appendJsonField("incomingColorHex", wt.incomingColorHex); append(',')
    appendJsonField("incomingExpiresAtMs", wt.incomingExpiresAtMs); append(',')
    appendJsonField("guestsControl", wt.guestsControl); append(',')
    appendJsonField("pauseWhenBuffers", wt.pauseWhenBuffers); append(',')
    appendJsonField("pauseForAway", wt.pauseForAway); append(',')
    appendJsonField("joinPolicyVisible", wt.joinPolicyVisible); append(',')
    appendJsonField("joinPolicy", wt.joinPolicy); append(',')
    appendJsonField("joinPolicyExplanation", wt.joinPolicyExplanation); append(',')
    appendJsonField("joinPolicySaving", wt.joinPolicySaving); append(',')
    appendJsonField("joinPolicyError", wt.joinPolicyError); append(',')
    appendJsonField("leaveHelper", wt.leaveHelper); append(',')
    appendJsonField("errorMessage", wt.errorMessage); append(',')
    appendJsonField("syncDetails", wt.syncDetails); append(',')
    appendJsonArrayField("inviteTargets", wt.inviteTargets) { appendWatchTogetherInviteJson(it) }; append(',')
    appendJsonField("inviteCode", wt.inviteCode); append(',')
    appendJsonField("endConfirm", wt.endConfirm); append(',')
    appendJsonField("outgoingVisible", wt.outgoingVisible); append(',')
    appendJsonField("outgoingPhase", wt.outgoingPhase); append(',')
    appendJsonField("outgoingName", wt.outgoingName); append(',')
    appendJsonField("outgoingAvatarUrl", wt.outgoingAvatarUrl); append(',')
    appendJsonField("outgoingColorHex", wt.outgoingColorHex); append(',')
    appendJsonField("outgoingExpiresAtMs", wt.outgoingExpiresAtMs)
    append('}')
}

private fun StringBuilder.appendSourceItemJson(item: PlayerControlSourceItem) {
    append('{')
    appendJsonField("index", item.index)
    append(',')
    appendJsonField("filterId", item.filterId)
    append(',')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("subtitle", item.subtitle)
    append(',')
    appendJsonField("addonName", item.addonName)
    append(',')
    appendJsonField("addonLogo", item.addonLogo)
    append(',')
    appendJsonField("showAddonLogo", item.showAddonLogo)
    append(',')
    appendJsonField("isCurrent", item.isCurrent)
    append(',')
    appendJsonField("isEnabled", item.isEnabled)
    append(',')
    appendJsonField("formattedSize", item.formattedSize)
    append(',')
    appendJsonField("badgePlacement", item.badgePlacement)
    append(',')
    appendJsonField("keepOpen", item.keepOpen)
    append(',')
    appendJsonArrayField("badges", item.badges) { badge ->
        append('{')
        appendJsonField("name", badge.name)
        append(',')
        appendJsonField("imageURL", badge.imageURL)
        append(',')
        appendJsonField("tagColor", badge.tagColor)
        append(',')
        appendJsonField("tagStyle", badge.tagStyle)
        append(',')
        appendJsonField("borderColor", badge.borderColor)
        append('}')
    }
    append('}')
}

private fun StringBuilder.appendEpisodeItemJson(item: PlayerControlEpisodeItem) {
    append('{')
    appendJsonField("index", item.index)
    append(',')
    appendJsonField("id", item.id)
    append(',')
    appendJsonField("title", item.title)
    append(',')
    appendJsonField("code", item.code)
    append(',')
    appendJsonField("overview", item.overview)
    append(',')
    appendJsonField("thumbnail", item.thumbnail)
    append(',')
    appendJsonField("released", item.released)
    append(',')
    appendJsonField("season", item.season)
    append(',')
    appendJsonField("episode", item.episode)
    append(',')
    appendJsonField("isCurrent", item.isCurrent)
    append(',')
    appendJsonField("isWatched", item.isWatched)
    append('}')
}

private fun StringBuilder.appendAddonSubtitleItemJson(item: PlayerControlAddonSubtitleItem) {
    append('{')
    appendJsonField("index", item.index)
    append(',')
    appendJsonField("id", item.id)
    append(',')
    appendJsonField("display", item.display)
    append(',')
    appendJsonField("language", item.language)
    append(',')
    appendJsonField("languageLabel", item.languageLabel)
    append(',')
    appendJsonField("addonName", item.addonName)
    append(',')
    appendJsonField("isSelected", item.isSelected)
    append('}')
}

private fun StringBuilder.appendSubtitleLanguageItemJson(item: PlayerControlSubtitleLanguageItem) {
    append('{')
    appendJsonField("key", item.key)
    append(',')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("count", item.count)
    append(',')
    appendJsonField("isSelected", item.isSelected)
    append('}')
}

private fun StringBuilder.appendSubtitleOptionItemJson(item: PlayerControlSubtitleOptionItem) {
    append('{')
    appendJsonField("id", item.id)
    append(',')
    appendJsonField("languageKey", item.languageKey)
    append(',')
    appendJsonField("kind", item.kind)
    append(',')
    appendJsonField("index", item.index)
    append(',')
    appendJsonField("sourceLabel", item.sourceLabel)
    append(',')
    appendJsonField("title", item.title)
    append(',')
    appendJsonField("metadata", item.metadata)
    append(',')
    appendJsonField("formatBadge", item.formatBadge)
    append(',')
    appendJsonField("isSelected", item.isSelected)
    append(',')
    appendJsonField("isAutoSynced", item.isAutoSynced)
    append('}')
}

private fun StringBuilder.appendSubtitleCueItemJson(item: PlayerControlSubtitleCueItem) {
    append('{')
    appendJsonField("index", item.index)
    append(',')
    appendJsonField("timeMs", item.timeMs)
    append(',')
    appendJsonField("timeLabel", item.timeLabel)
    append(',')
    appendJsonField("text", item.text)
    append('}')
}

private fun StringBuilder.appendParentalWarningJson(item: ParentalWarning) {
    append('{')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("severity", item.severity)
    append('}')
}

private fun StringBuilder.appendSubtitleStyleJson(style: SubtitleStyleState) {
    append('{')
    appendJsonField("textColor", style.textColor.toStorageHexString())
    append(',')
    appendJsonField("outlineColor", style.outlineColor.toStorageHexString())
    append(',')
    appendJsonField("backgroundColor", style.backgroundColor.toStorageHexString())
    append(',')
    appendJsonField("outlineEnabled", style.outlineEnabled)
    append(',')
    appendJsonField("bold", style.bold)
    append(',')
    appendJsonField("fontSizeSp", style.fontSizeSp)
    append(',')
    appendJsonField("bottomOffset", style.bottomOffset)
    append(',')
    appendJsonField("fontId", style.appearance.fontId)
    append(',')
    appendJsonField("shadowEnabled", style.appearance.shadowEnabled)
    append(',')
    appendJsonField("shadowOpacity", style.appearance.shadowOpacity)
    append(',')
    appendJsonField("shadowSize", style.appearance.shadowSize)
    append('}')
}

private fun String.toJsonString(): String =
    buildString(length + 2) {
        append('"')
        for (char in this@toJsonString) {
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (char.code < 0x20) {
                        append("\\u")
                        append(char.code.toString(16).padStart(4, '0'))
                    } else {
                        append(char)
                    }
                }
            }
        }
        append('"')
    }
