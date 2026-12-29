package com.nuvio.app.features.report

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.window.DialogWindow
import com.nuvio.app.AppEnvironment
import java.awt.Dialog
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent
import java.io.File
import kotlin.concurrent.thread

/** The computer's side of "Report a problem": start-up, crashes, the shortcut and the form's own window. */
internal object DesktopProblemReports {
    /** After Sentry and the debug log, whose crash handlers ours then calls. */
    fun start(appData: File) {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            ProblemReports.noteCrash(error)
            // Unlike on a phone, most errors on a background thread do not end the app. Still here in a
            // moment: it was not a crash, and the next start must not say so.
            thread(isDaemon = true, name = "report-survived") {
                Thread.sleep(SURVIVED_MS)
                ProblemReports.forgetCrash()
            }
            before?.uncaughtException(thread, error)
        }
        ReportPlatform.picture = WindowPicture::of
        ProblemReports.start(
            directory = appData.resolve("report").path,
            device = listOf("os.name", "os.version", "os.arch").joinToString(" ") { System.getProperty(it).orEmpty() },
            platformCrash = ::javaCrashFile,
        )
    }

    /**
     * Java leaves an `hs_err_pid` file when native code (the player, a graphics driver) takes it down: in the
     * folder it was started from or, when it may not write there, in the temporary one.
     */
    private fun javaCrashFile(store: ReportStore): String? {
        val seen = store.remembered(LAST_START)?.toLongOrNull()
        store.remember(LAST_START, System.currentTimeMillis().toString())
        if (seen == null) return null
        return listOf(System.getProperty("user.dir"), System.getProperty("java.io.tmpdir")).filterNotNull().distinct()
            .flatMap { File(it).listFiles { file -> file.name.startsWith("hs_err_pid") && file.lastModified() > seen }.orEmpty().toList() }
            .sortedByDescending(File::lastModified)
            // Other Java programs leave theirs in the same place.
            .map { it.readText() }.firstOrNull { "nuvio" in it.take(20_000).lowercase() }
            ?.take(8_000)
    }

    fun installShortcut(): () -> Unit {
        val dispatcher = KeyEventDispatcher { event ->
            val pressed = event.id == KeyEvent.KEY_PRESSED && event.keyCode == KeyEvent.VK_B && event.isShiftDown && (event.isControlDown || event.isMetaDown)
            if (pressed) ProblemReports.open(ReportOrigin.Shortcut)
            pressed
        }
        val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        focus.addKeyEventDispatcher(dispatcher)
        return { focus.removeKeyEventDispatcher(dispatcher) }
    }

    private const val SURVIVED_MS = 10_000L
    private const val LAST_START = "last-start"
}

/**
 * The form over [owner]. Its own see-through window, because the player's picture is a native one that
 * nothing Compose draws in the main window can cover. Owned, so it moves, hides and closes with the app.
 */
@Composable
internal fun DesktopReportHost(owner: Window) {
    val state by ProblemReports.state.collectAsState()
    if (state.step == null) return
    DialogWindow(
        visible = true,
        onPreviewKeyEvent = { event ->
            (event.key == Key.Escape).also { if (it && event.type == KeyEventType.KeyDown) ProblemReports.back() }
        },
        create = {
            ComposeDialog(owner, Dialog.ModalityType.MODELESS).apply {
                isUndecorated = true
                isTransparent = true
                isResizable = false
                title = "Nuvio Z"
                owner.contentOnScreen()?.let { bounds = it }
            }
        },
        dispose = ComposeDialog::dispose,
    ) {
        DisposableEffect(window) {
            val follow = object : ComponentAdapter() {
                override fun componentMoved(e: ComponentEvent?) = place()
                override fun componentResized(e: ComponentEvent?) = place()
                private fun place() { owner.contentOnScreen()?.let { window.bounds = it } }
            }
            owner.addComponentListener(follow)
            window.toFront()
            window.requestFocus()
            onDispose {
                owner.removeComponentListener(follow)
                owner.requestFocus()
            }
        }
        AppEnvironment { ReportSurface(state, ReportActions.live) }
    }
}
