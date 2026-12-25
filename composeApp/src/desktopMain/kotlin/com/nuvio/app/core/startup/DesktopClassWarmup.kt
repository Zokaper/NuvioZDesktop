package com.nuvio.app.core.startup

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.jar.JarFile
import kotlin.io.path.toPath

/**
 * Loads the classes of the next screens on a background thread while the first one is on show.
 *
 * Java reads and verifies a class the first time it is needed, and Compose needs a whole screen's
 * worth in one go, on the UI thread. Opening a profile froze Nuvio for about a second in nearly
 * every desktop debug log for that reason, and opening the player for the first time for half a second.
 *
 * Nothing is run early: the classes are loaded and verified, never initialised, so no repository
 * starts and the order of startup does not change.
 */
internal object DesktopClassWarmup {
    /** The first screen is still being drawn when its window appears; it goes first. */
    private const val START_DELAY_MS = 1_000L

    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        Thread({ runCatching { warmUp() } }, "nuvio-class-warmup").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    private fun warmUp() {
        Thread.sleep(START_DELAY_MS)
        val jar = applicationJar() ?: return
        val entries = JarFile(jar.toFile()).use { file -> file.stream().map { it.name }.toList() }
        val loader = DesktopClassWarmup::class.java.classLoader
        warmupClassNames(entries).forEach { name ->
            try {
                // `false`: do not initialise. Asking for the methods is what makes Java verify the
                // class now, which is a good part of the cost, instead of on first use.
                Class.forName(name, false, loader).declaredMethods
            } catch (_: LinkageError) {
                // An optional dependency that is not shipped. The screen that needs it will say so.
            } catch (_: ClassNotFoundException) {
            }
        }
    }

    /** Null when running from a build directory, where there is no jar to list. */
    private fun applicationJar(): Path? =
        DesktopClassWarmup::class.java.protectionDomain?.codeSource?.location?.toURI()?.toPath()
            ?.takeIf { Files.isRegularFile(it) }
}

/** In the order they are needed: the main screen and Home, then a title, its sources and the player. */
private val WARMUP_PACKAGES = listOf(
    "com/nuvio/app/",
    "com/nuvio/app/navigation/",
    "com/nuvio/app/core/ui/",
    "com/nuvio/app/features/home/",
    "com/nuvio/app/features/watchparty/",
    "com/nuvio/app/features/social/",
    "com/nuvio/app/features/details/",
    "com/nuvio/app/features/streams/",
    "com/nuvio/app/features/player/",
)

/** The classes to load from a jar's [entries]. The app's own package counts without its subpackages. */
internal fun warmupClassNames(entries: List<String>): List<String> {
    val classes = entries.filter { it.endsWith(".class") }
    return WARMUP_PACKAGES.flatMap { prefix ->
        classes.filter { entry ->
            entry.startsWith(prefix) &&
                (prefix != WARMUP_PACKAGES.first() || entry.indexOf('/', startIndex = prefix.length) < 0)
        }
    }.map { it.removeSuffix(".class").replace('/', '.') }
}
