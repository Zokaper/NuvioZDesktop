package com.nuvio.app.features.setup

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import com.nuvio.app.core.ui.AppTheme
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.desktopUiScaleForWindow
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Sources step drawn through the real desktop frame and the real `SetupStepBody`, with clicks
 * sent through the pointer pipeline. Also writes one PNG per state to
 * `build/setup-wizard-render/sources-*.png`, for the same reason `SetupWizardRenderHarness` exists.
 */
@OptIn(ExperimentalComposeUiApi::class)
class SetupSourcesStepUiTest {

    private val outputDir = File("build/setup-wizard-render").also { it.mkdirs() }

    @Test
    fun aFreshProfileIsOfferedFourWaysAndLater() {
        val chosen = mutableListOf<SetupSourcesMode>()
        var advanced = 0
        scene("question", SetupSourcesState(), actions = SetupSourcesActions(onChoose = { chosen += it }), onAdvance = { advanced++ }) { scene ->
            scene.node("Where should Nuvio Z play from?")
            assertTrue(scene.texts().none { it == "Next" }, "nothing is set up, so there is no Next to press unread")
            scene.click("I have a TorBox account")
            scene.click("Someone shares theirs with me")
            scene.click("I don't have TorBox")
            scene.click("I use another source")
            scene.click("Later")
            assertEquals(
                listOf(SetupSourcesMode.TorBoxAccount, SetupSourcesMode.SharedKey, SetupSourcesMode.NoTorBox, SetupSourcesMode.Manual),
                chosen,
            )
            assertEquals(1, advanced)
        }
    }

    @Test
    fun aSourceThatWorksIsKeptWithNext() {
        val chosen = mutableListOf<SetupSourcesMode>()
        var advanced = 0
        scene(
            "existing", SetupSourcesState(), existing = "Torrentio", status = SetupSourcesStatus.Custom,
            actions = SetupSourcesActions(onChoose = { chosen += it }), onAdvance = { advanced++ },
        ) { scene ->
            scene.node("Your source is ready")
            scene.node("Torrentio")
            scene.click("Use another source")
            scene.click("Next")
            assertEquals(listOf(SetupSourcesMode.Change), chosen)
            assertEquals(1, advanced)
            assertTrue(scene.texts().none { it == "Later" })
        }
        scene("recommended-active", SetupSourcesState(), existing = "Nuvio Z Recommended", status = SetupSourcesStatus.Recommended) { scene ->
            scene.node("Nuvio Z source")
        }
    }

    @Test
    fun aSourceThatDoesNotWorkSaysSo() {
        scene("attention", SetupSourcesState(), status = SetupSourcesStatus.NeedsAttention) { scene ->
            scene.node("Your source isn't working")
            scene.node("I have a TorBox account")
            scene.node("Later")
        }
        scene("checking", SetupSourcesState(), status = SetupSourcesStatus.Checking) { scene ->
            scene.node("Checking your sources…")
        }
    }

    @Test
    fun aComputerOpensTorBoxWithTheCodeAndCanPasteTheKeyInstead() {
        val chosen = mutableListOf<SetupSourcesMode>()
        scene(
            "account",
            SetupSourcesState(
                mode = SetupSourcesMode.TorBoxAccount,
                torBoxLink = TorBoxLinkState.Waiting(code = "AB12CD", address = "torbox.app/link", link = "https://torbox.app/link?code=AB12CD"),
            ),
            actions = SetupSourcesActions(onChoose = { chosen += it }),
        ) { scene ->
            scene.node("Approve it on TorBox")
            scene.node("Open TorBox")
            scene.node("If TorBox asks for a code, it is AB12CD.")
            scene.click("Paste the key instead")
            assertEquals(listOf(SetupSourcesMode.SharedKey), chosen)
        }
    }

    @Test
    fun aSharedKeyIsHiddenAndSetUpWithOneButton() {
        var setUp = 0
        scene(
            "shared-key",
            SetupSourcesState(mode = SetupSourcesMode.SharedKey, torBoxApiKey = "tb_SECRET"),
            actions = SetupSourcesActions(onSetUpWithKey = { setUp++ }),
        ) { scene ->
            assertTrue(scene.texts().none { it.contains("tb_SECRET") }, "the key field must be masked")
            scene.click("Set up")
            assertEquals(1, setUp)
        }
        scene(
            "shared-key-failed",
            SetupSourcesState(
                mode = SetupSourcesMode.SharedKey,
                recommendedFailure = RecommendedSourceFailure.Rejected,
                recommendedFailureDetail = "Invalid API key",
            ),
        ) { scene -> scene.node("Invalid API key") }
        scene("shared-key-busy", SetupSourcesState(mode = SetupSourcesMode.SharedKey, torBoxApiKey = "k", busy = true)) { scene ->
            scene.node("Setting up your sources. This can take up to a minute.")
        }
    }

    @Test
    fun withoutTorBoxItSaysWhatToGet() {
        scene("no-torbox", SetupSourcesState(mode = SetupSourcesMode.NoTorBox)) { scene ->
            scene.node("You need TorBox first")
            scene.node("I have a plan now")
        }
    }

    @Test
    fun theirOwnAddonKeepsTheAddressField() {
        var installs = 0
        scene(
            "manual",
            SetupSourcesState(mode = SetupSourcesMode.Manual, manualUrl = "https://addon.example/manifest.json"),
            actions = SetupSourcesActions(onInstallManual = { installs++ }),
        ) { scene ->
            scene.node("https://addon.example/manifest.json")
            scene.click("Add source")
            assertEquals(1, installs)
        }
    }

    @Test
    fun recoveryDetailsStayHiddenUntilAsked() {
        scene(
            "configured",
            SetupSourcesState(
                configuredName = "Nuvio Z Recommended",
                recovery = AioStreamsRecovery("https://aio.example/stremio/configure", "uuid-1", "generated-password"),
            ),
            existing = "Nuvio Z Recommended",
        ) { scene ->
            assertTrue(scene.texts().none { it == "generated-password" })
            scene.click("Show AIOStreams recovery details")
            scene.node("generated-password")
            scene.node("uuid-1")
        }
    }

    // --- scene plumbing ----------------------------------------------------------------------

    private var clockMs = 0L

    private fun scene(
        name: String,
        state: SetupSourcesState,
        existing: String? = null,
        actions: SetupSourcesActions = SetupSourcesActions(),
        status: SetupSourcesStatus = if (existing != null) SetupSourcesStatus.Custom else SetupSourcesStatus.None,
        onAdvance: () -> Unit = {},
        block: (ImageComposeScene) -> Unit,
    ) {
        run {
            val (widthDp, heightDp) = 1280 to 820
            clockMs = 0L
            val density = Density(1f)
            val scene = ImageComposeScene(width = widthDp, height = heightDp, density = density) {
                NuvioTheme(
                    darkTheme = true,
                    appTheme = AppTheme.WHITE,
                    amoled = false,
                    desktopUiScale = desktopUiScaleForWindow(widthDp.toFloat(), heightDp.toFloat()),
                ) {
                    SetupDesktopFrame(
                        step = SetupStep.Sources,
                        values = desktopSetupValues(sources = state, sourcesStatus = status, existingSourceName = existing),
                        actions = actions,
                        onAdvance = onAdvance,
                    )
                }
            }
            try {
                scene.advance(0)
                scene.advance(1_000)
                val image = scene.render(clockMs * 1_000_000L)
                image.encodeToData(EncodedImageFormat.PNG)?.let {
                    File(outputDir, "sources-$name-${widthDp}x$heightDp.png").writeBytes(it.bytes)
                }
                block(scene)
            } finally {
                scene.close()
            }
        }
    }

    private fun ImageComposeScene.advance(ms: Long) {
        clockMs += ms
        render(clockMs * 1_000_000L)
    }

    private fun ImageComposeScene.click(text: String) {
        val at = node(text).boundsInRoot.center
        sendPointerEvent(PointerEventType.Move, at, timeMillis = clockMs)
        advance(8)
        sendPointerEvent(
            PointerEventType.Press, at, timeMillis = clockMs,
            buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary,
        )
        advance(8)
        sendPointerEvent(
            PointerEventType.Release, at, timeMillis = clockMs,
            buttons = PointerButtons(), button = PointerButton.Primary,
        )
        advance(250)
    }

    private fun ImageComposeScene.allNodes(): List<SemanticsNode> =
        semanticsOwners.flatMap { owner -> owner.rootSemanticsNode.flatten() }

    private fun ImageComposeScene.texts(): List<String> = allNodes().flatMap { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    private fun ImageComposeScene.node(text: String): SemanticsNode = allNodes().firstOrNull { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true ||
            node.config.getOrNull(SemanticsProperties.EditableText)?.text == text
    } ?: error("no node reads \"$text\"; saw ${texts()}")

    private fun SemanticsNode.flatten(): List<SemanticsNode> = listOf(this) + children.flatMap { it.flatten() }
}
