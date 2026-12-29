package com.nuvio.app.features.audiosync

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Not a test: runs the matching engine and the real decoder over films and subtitle files in the
 * folder AUDIO_SYNC_REAL, and writes what it decided, for comparing with the film's own subtitles.
 * Each film is <name>.json (dur, alang, optional url) with <name>.mka and a folder <name>.subs of <lang>_<id>.srt.
 */
class RealAudioSyncHarness {
    private class CountingReader(private val spotMs: Long) : AudioSyncSpotReader {
        @Volatile var finishedAt = 0L
        @Volatile var result: AudioSyncSpotResult? = null

        override fun isUnmetered() = true

        override fun read(request: AudioSyncSpotRequest, sink: AudioSyncSpotSink): AudioSyncSpotResult {
            val shortened = AudioSyncSpotRequest(
                request.url, request.headers, request.spotsMs, minOf(spotMs, request.spotMs),
                request.targetBytes, request.maxBytes, minOf(spotMs, request.minSpotMs), request.audioLanguage,
            )
            val paced = object : AudioSyncSpotSink by sink {
                override fun onSpotEnd() { sink.onSpotEnd(); if (System.getenv("AUDIO_SYNC_LIVE") != "1") Thread.sleep(2_500) }
            }
            return LibmpvSpotReader.read(shortened, paced).also { result = it; finishedAt = System.nanoTime() }
        }
    }

    @Test
    fun matchRealFilms() {
        val root = File(System.getenv("AUDIO_SYNC_REAL") ?: return)
        val out = File(root, System.getenv("AUDIO_SYNC_OUT") ?: "results.jsonl")
        val done = if (out.exists()) out.readLines().map { it.substringBefore(",\"key\"") }.toSet() else emptySet()
        val only = System.getenv("AUDIO_SYNC_ONLY")?.toRegex()
        val lengths = (System.getenv("AUDIO_SYNC_SPOTS") ?: "30000").split(',').map(String::toLong)
        val modes = (System.getenv("AUDIO_SYNC_MODES") ?: "single").split(',')
        val live = System.getenv("AUDIO_SYNC_LIVE") == "1"
        val threads = Executors.newFixedThreadPool((System.getenv("AUDIO_SYNC_THREADS") ?: "4").toInt())
        root.listFiles { f -> f.extension == "json" }!!.sorted().forEach { info ->
            val name = info.nameWithoutExtension
            val meta = Json.parseToJsonElement(info.readText()).jsonObject
            val durationMs = meta.getValue("dur").jsonPrimitive.content.toLong() * 1_000L
            val media = if (live) meta.getValue("url").jsonPrimitive.content else File(root, "$name.mka").absolutePath
            val subs = File(root, "$name.subs").listFiles { f -> f.extension == "srt" }.orEmpty().sorted()
            for (mode in modes) for (spotMs in lengths) for (sub in subs) {
                val id = "{\"id\":\"$name|$mode|$spotMs|${sub.name}\""
                if (id in done || only?.containsMatchIn("$name|$mode|$spotMs|${sub.name}") == false) continue
                threads.submit {
                    val line = runCatching { run(media, durationMs, meta["alang"]?.jsonPrimitive?.content, sub, subs, mode, spotMs) }
                        .getOrElse { ",\"key\":\"\",\"error\":\"${it.javaClass.simpleName} ${it.message?.filter { c -> c.isLetterOrDigit() || c == ' ' }}\"}" }
                    synchronized(out) { out.appendText("$id$line\n") }
                }
            }
        }
        threads.shutdown()
        threads.awaitTermination(3, TimeUnit.HOURS)
    }

    private fun run(
        media: String, durationMs: Long, audioLanguage: String?, chosen: File, all: List<File>, mode: String, spotMs: Long,
    ): String {
        val reader = CountingReader(spotMs)
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        var key = chosen.absolutePath
        lateinit var engine: SpotAudioSyncEngine
        fun cues(path: String) = SpotAudioSyncEngine.dialogueOf(File(path).readText(), "x.srt")
        engine = SpotAudioSyncEngine(
            reader = reader, recognizers = null, log = { notes += it }, onStatus = {},
            requestSwitch = { url -> key = url; engine.startSession(url, cues(url)) },
            downloadSubtitle = { File(it.url).readText() },
        )
        try {
            engine.audioLanguage = audioLanguage
            engine.setSource(media, emptyMap())
            if (mode == "pool") {
                engine.setReferenceSubtitles(all.map { AudioSyncReference(it.absolutePath, it.name.substringBefore('_'), emptyMap()) })
            }
            engine.startSession(key, cues(key))
            val start = System.nanoTime()
            var lockedAt = 0L
            while (true) {
                Thread.sleep(250)
                val now = System.nanoTime()
                engine.onPlaybackPosition((now - start) / 1_000_000L, durationMs)
                if (engine.isModelConfirmed) { if (lockedAt == 0L) lockedAt = now } else lockedAt = 0L
                if (lockedAt != 0L && now - lockedAt > 1_000_000_000L) break
                val finished = reader.finishedAt
                if (finished != 0L && now - finished > (if (mode == "pool") 30 else 10) * 1_000_000_000L) break
                if (now - start > 180_000_000_000L) break
            }
            val model = engine.currentModel()
            val segments = model?.segments.orEmpty().joinToString { "[${it.fromMediaMs},${it.scale},${it.shiftMs}]" }
            val seconds = ((if (lockedAt != 0L) lockedAt else System.nanoTime()) - start) / 1_000_000_000.0
            val how = notes.lastOrNull { "LOCK" in it }?.take(60)?.filter { it != '"' && it != '\\' }
            return ",\"key\":\"${File(key).name}\",\"confirmed\":${engine.isModelConfirmed},\"segments\":[$segments]," +
                "\"seconds\":$seconds,\"read\":${if (reader.finishedAt == 0L) -1.0 else (reader.finishedAt - start) / 1e9}," +
                "\"sampled\":${reader.result?.sampled ?: -1},\"mb\":${(reader.result?.bytes ?: 0) / 1_000_000}," +
                "\"failure\":\"${reader.result?.failure.orEmpty()}\",\"how\":\"$how\"}"
        } finally {
            engine.release()
        }
    }
}
