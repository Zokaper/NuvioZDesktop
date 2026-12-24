package com.nuvio.app.core.storage

import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppVersionConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.Properties
import kotlin.io.path.exists

internal object DesktopStorage {
    private val json = Json { ignoreUnknownKeys = true }
    private val stores = mutableMapOf<String, Store>()

    val rootDir: Path by lazy {
        resolveAppDataDir().also { Files.createDirectories(it) }
    }

    val cacheDir: Path by lazy {
        runCatching { resolveCacheDir().also { Files.createDirectories(it) } }
            .getOrElse {
                Paths.get(System.getProperty("java.io.tmpdir")).resolve("nuvio-cache")
                    .also { Files.createDirectories(it) }
            }
    }

    fun store(name: String): Store = synchronized(stores) {
        stores.getOrPut(name) { Store(rootDir.resolve("$name.properties")) }
    }

    /**
     * Clears account, credential and cache stores while preserving installation preferences.
     * Only direct `*.properties` children are considered: downloads, logs, updater payloads and
     * the native-player directories also live under [rootDir] and are deliberately untouched.
     */
    fun wipeExceptDeviceLocal() {
        wipeExcept(rootDir)
    }

    internal fun wipeExcept(directory: Path) {
        if (!directory.exists()) return
        // Copies kept by [Store.keepCopy] can hold what is being wiped.
        Files.list(directory).use { stream ->
            stream.filter { path -> KEPT_COPY_SUFFIXES.any { path.fileName.toString().endsWith(it) } }.toList()
        }.forEach(Files::deleteIfExists)
        val files = Files.list(directory).use { stream ->
            stream
                .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(STORE_SUFFIX) }
                .toList()
        }
        files.forEach { file ->
            val name = file.fileName.toString().removeSuffix(STORE_SUFFIX)
            if (!LocalStoreRegistry.isWiped(name)) return@forEach

            val preservedKeys = LocalStoreRegistry.find(name)?.preservedKeys.orEmpty()
            if (preservedKeys.isEmpty()) {
                synchronized(stores) {
                    stores.remove(name)?.clearInMemory()
                }
                Files.deleteIfExists(file)
            } else {
                Store(file).retainOnly(preservedKeys)
                synchronized(stores) {
                    stores[name]?.clearInMemory()
                }
            }
        }
    }

    // Internal rather than private so the debug log writer lands beside the state it describes.
    // Two copies of this OS branching would drift the moment either one changed.
    internal fun resolveAppDataDir(): Path {
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val userHome = Paths.get(System.getProperty("user.home").orEmpty())
        // A debug-channel build installs beside the release app, so it must not read or write
        // the release app's state. Sharing it would let a build published to test a fix corrupt
        // the settings of the app it is being compared against - and every stored-state fault in
        // STATUS.md was found by comparing exactly those two.
        val directoryName = if (AppVersionConfig.DESKTOP_DEBUG_CHANNEL) "Nuvio Z Debug" else "Nuvio Z"
        val linuxDirectoryName = if (AppVersionConfig.DESKTOP_DEBUG_CHANNEL) "nuvio-z-debug" else "nuvio-z"
        return when {
            // Kept distinct from official Nuvio so both can be installed at once
            // without sharing, and corrupting, one another's stored state.
            osName.contains("mac") -> userHome.resolve("Library/Application Support/$directoryName")
            osName.contains("win") -> {
                val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
                (appData?.let(Paths::get) ?: userHome.resolve("AppData/Roaming")).resolve(directoryName)
            }
            else -> {
                val xdgConfig = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
                (xdgConfig?.let(Paths::get) ?: userHome.resolve(".config")).resolve(linuxDirectoryName)
            }
        }
    }

    private fun resolveCacheDir(): Path {
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val userHome = Paths.get(System.getProperty("user.home").orEmpty())
        // Same split as [resolveAppDataDir]: official Nuvio, Nuvio Z and its debug build each keep their own.
        val directoryName = if (AppVersionConfig.DESKTOP_DEBUG_CHANNEL) "Nuvio Z Debug" else "Nuvio Z"
        val linuxDirectoryName = if (AppVersionConfig.DESKTOP_DEBUG_CHANNEL) "nuvio-z-debug" else "nuvio-z"
        return when {
            osName.contains("mac") -> userHome.resolve("Library/Caches/$directoryName")
            osName.contains("win") -> {
                val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                (localAppData?.let(Paths::get) ?: userHome.resolve("AppData/Local")).resolve("$directoryName/Cache")
            }
            else -> {
                val xdgCache = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }
                (xdgCache?.let(Paths::get) ?: userHome.resolve(".cache")).resolve(linuxDirectoryName)
            }
        }
    }

    internal class Store(
        private val file: Path,
        private val open: (Path) -> InputStream = Files::newInputStream,
    ) {
        private val lock = Any()
        private val properties = Properties()
        private var loaded = false

        /** Changes made while the file could not be read, null for a removed key. Written once it can be. */
        private val unsaved = mutableMapOf<String, String?>()
        private var wasUnreadable = false

        fun contains(key: String): Boolean = synchronized(lock) {
            ensureLoaded()
            properties.containsKey(key)
        }

        fun getString(key: String): String? = synchronized(lock) {
            ensureLoaded()
            properties.getProperty(key)
        }

        fun putString(key: String, value: String?) = synchronized(lock) {
            ensureLoaded()
            val changed = if (value == null) {
                properties.remove(key) != null
            } else {
                properties.setProperty(key, value) != value
            }
            if (changed) persist(setOf(key))
        }

        fun getBoolean(key: String): Boolean? =
            getString(key)?.toBooleanStrictOrNull()

        fun putBoolean(key: String, value: Boolean) {
            putString(key, value.toString())
        }

        fun getInt(key: String): Int? =
            getString(key)?.toIntOrNull()

        fun putInt(key: String, value: Int) {
            putString(key, value.toString())
        }

        fun getFloat(key: String): Float? =
            getString(key)?.toFloatOrNull()

        fun putFloat(key: String, value: Float) {
            putString(key, value.toString())
        }

        fun getStringSet(key: String): Set<String>? =
            getString(key)?.let { payload ->
                runCatching { json.decodeFromString<List<String>>(payload).toSet() }.getOrNull()
            }

        fun putStringSet(key: String, values: Set<String>) {
            putString(key, json.encodeToString(values.toList()))
        }

        fun remove(key: String) = synchronized(lock) {
            ensureLoaded()
            if (properties.remove(key) != null || !loaded) persist(setOf(key))
        }

        /** Removes every key of this store. */
        fun clear() = synchronized(lock) {
            ensureLoaded()
            val keys = properties.stringPropertyNames()
            if (keys.isNotEmpty()) {
                properties.clear()
                persist(keys)
            }
        }

        fun removeAll(keys: Iterable<String>) = synchronized(lock) {
            ensureLoaded()
            var changed = false
            keys.forEach { key ->
                if (properties.remove(key) != null) changed = true
            }
            if (changed || !loaded) persist(keys.toSet())
        }

        fun retainOnly(keys: Set<String>) = synchronized(lock) {
            ensureLoaded()
            val removed = properties.stringPropertyNames().filterNot(keys::contains)
            removed.forEach(properties::remove)
            if (removed.isNotEmpty()) persist(removed.toSet())
        }

        fun clearInMemory() = synchronized(lock) {
            properties.clear()
            unsaved.clear()
            loaded = false
        }

        // Z: a file that cannot be read is not an empty one. Windows Defender, the indexer or a backup tool can hold
        // it for a moment; that used to load as nothing, and the next change then replaced the real file with that
        // one value. The downloads list lives in such a file and nothing else has a copy. So: wait for it, and while
        // it stays blocked keep changes aside instead of writing.
        private fun ensureLoaded() {
            if (loaded) return
            if (!file.exists()) {
                loaded = true
                return
            }
            val stored = read(attempts = if (wasUnreadable) 1 else READ_ATTEMPTS) ?: run {
                wasUnreadable = true
                return
            }
            properties.clear()
            properties.putAll(stored)
            loaded = true
            if (unsaved.isEmpty()) return
            // Another part of the app may have started from "nothing there", so what it replaces is kept.
            keepCopy("blocked")
            unsaved.forEach { (key, value) ->
                if (value == null) properties.remove(key) else properties.setProperty(key, value)
            }
            unsaved.clear()
            write()
        }

        private fun read(attempts: Int): Properties? {
            repeat(attempts) { attempt ->
                try {
                    return Properties().also { stored -> open(file).use(stored::load) }
                } catch (error: IllegalArgumentException) {
                    // Damaged rather than blocked: waiting will not help, but it is worth keeping.
                    log.e(error) { "${file.fileName} is damaged; keeping a copy and starting over" }
                    keepCopy("damaged")
                    return Properties()
                } catch (error: IOException) {
                    if (attempt == attempts - 1) log.e(error) { "Could not read ${file.fileName}; it will not be overwritten" }
                    else Thread.sleep(READ_RETRY_MS)
                }
            }
            return null
        }

        private fun keepCopy(reason: String) {
            runCatching {
                Files.copy(file, file.resolveSibling("${file.fileName}.$reason"), StandardCopyOption.REPLACE_EXISTING)
            }.onFailure { log.w(it) { "Could not keep a copy of ${file.fileName}" } }
        }

        private fun persist(keys: Set<String>) {
            if (loaded) return write()
            keys.forEach { key -> unsaved[key] = properties.getProperty(key) }
        }

        // Z: a failed write is logged, never thrown. Window geometry is saved on every resize event,
        // and Windows Defender or the search indexer can hold the file for a moment; the uncaught
        // IOException escaped the window's LaunchedEffect and closed the app. The value stays in
        // memory, and every write stores the whole file, so the next successful one catches up.
        // Writing a sibling and moving it over the original means a crash mid-write can no longer
        // leave a truncated store behind.
        private fun write() {
            try {
                Files.createDirectories(file.parent)
                val staging = file.resolveSibling("${file.fileName}.tmp")
                Files.newOutputStream(staging).use { output ->
                    properties.store(output, "Nuvio desktop preferences")
                }
                try {
                    Files.move(staging, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(staging, file, StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (error: IOException) {
                log.w(error) { "Could not save ${file.fileName}; keeping the change in memory" }
            }
        }
    }

    private val log = Logger.withTag("DesktopStorage")
    private const val STORE_SUFFIX = ".properties"
    private val KEPT_COPY_SUFFIXES = listOf("$STORE_SUFFIX.blocked", "$STORE_SUFFIX.damaged")
    private const val READ_ATTEMPTS = 10
    private const val READ_RETRY_MS = 200L
}
