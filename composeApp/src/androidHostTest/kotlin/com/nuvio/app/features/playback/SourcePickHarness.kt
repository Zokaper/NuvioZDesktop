package com.nuvio.app.features.playback

import com.nuvio.app.features.debrid.DebridStreamMetadata
import com.nuvio.app.features.debrid.DebridStreamPreferences
import com.nuvio.app.features.downloads.AudioPreference
import com.nuvio.app.features.downloads.SourceFactsExtractor
import com.nuvio.app.features.streams.AioParsedFile
import com.nuvio.app.features.streams.AioStreamData
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Writes down everything the source picker says about 900 made-up sources, and how long it took, to
 * `composeApp/build/source-pick/`. Run it before and after a change to the picker and compare `answers.txt`.
 *
 * ```
 * ./gradlew :composeApp:testAndroidHostTest --rerun --tests "*SourcePickHarness"
 * ```
 */
class SourcePickHarness {
    private val random = Random(7)
    private fun pick(vararg of: String) = of[random.nextInt(of.size)]

    private fun name(episode: Boolean): String {
        val dot = pick(".", ".", ".", " ", "_")
        val title = if (episode) pick("Dexter Resurrection", "Dexter", "Dexter Resurrection", "Dexter New Blood") else
            pick("Spider-Man Brand New Day", "Spider-Man Brand New Day", "Spiderman Brand New Day", "Spider-Man No Way Home", "Spider-Man Ein neuer Tag", "The Amazing Spider-Man 2", "Camelot")
        val at = if (episode) pick("S01E10", "S01E10", "1x10", "S01E09", "S01", "S01E09-E10") else pick("2026", "2026", "(2026)", "2021", "", "1967-2026")
        val parts = listOf(
            title, at, pick("", "And Justice For All", "MULTi", "REPACK", "iNTERNAL"),
            pick("2160p", "2160p", "1080p", "1080p", "720p", "4K", "UHD", "480p", "1440p", "4320p", ""),
            pick("UHD BluRay REMUX", "BluRay", "WEB-DL", "WEBRip", "HDTV", "UHDRemux", "HDCAM", "TS", "CAMRip", "BDRip", ""),
            pick("", "DV", "HDR", "HDR10", "HDR10+", "DV HDR10Plus", "DoVi", "Dolby Vision", "HLG", "SDR", "HDR10P", "AI Upscale"),
            pick("", "TrueHD 7.1 Atmos", "DDP5.1", "DD+5.1 Atmos", "DTS-HD MA 5.1", "AAC2.0", "DTS-X 7.1", "FLAC 2.0", "x265.1", "DTS-HD.MA.6.1", "Opus 6ch", "AC3"),
            pick("", "ENG", "ITA.ENG", "FRENCH", "TRUEFRENCH", "VOSTFR", "LEGENDADO", "Hindi", "RUS.ENG", "Latin Spanish", "dual audio", "ENG.SUBS", "SUB.ITA", "ITA.SUB.ENG", "ESub", "MultiSubs", "EngSub ITA", "GERMAN DUBBED", "Ru Audio", "HC KOR", "JPN"),
            pick("x265", "H.265", "HEVC", "x264", "AV1", "AVC", ""),
        ).filter { it.isNotEmpty() }.joinToString(dot) { it.replace(" ", dot) }
        return parts + pick("-GROUP", "-FraMeSToR", "-x265", "", "[EZTVx.to]", "-TRiToN") + pick(".mkv", ".mp4", "", ".mkv")
    }

    private fun stream(at: Int, episode: Boolean): StreamItem {
        val file = name(episode)
        val size = random.nextLong(300_000_000L, 90_000_000_000L)
        val parsed = if (random.nextInt(3) == 0) null else AioParsedFile(
            resolution = pick("2160p", "1080p", "720p", ""), quality = pick("BluRay REMUX", "WEB-DL", "WEBRip", ""), codec = pick("HEVC", "AVC", ""),
            hdr = List(random.nextInt(3)) { pick("DV", "HDR10", "HDR", "HDR10+") }, languages = List(random.nextInt(3)) { pick("English", "Italian", "Latino", "fr", "Hindi", "pt-BR") },
            audio = List(random.nextInt(3)) { pick("Atmos", "DTS-HD MA", "DD+", "TrueHD", "AAC") }, title = if (random.nextBoolean()) file else null, size = size.takeIf { random.nextBoolean() },
        )
        return StreamItem(
            name = pick("[TB⚡] Comet 2160p", "[TB⏳] STorz 1080p", "[TB⚡] Meteor (Your Media) 4K", "Torrentio\n1080p", "AIO"),
            description = "🎬 " + pick(file, "") + "\n" + pick("💾 ${size / 1_000_000_000}.5 GB", "📦 700 MB", "") + " " + pick("🇬🇧 / 🇮🇹", "🇫🇷", "🇺🇸", "", "🇧🇷") + " " + pick("🔊 DD+ 5.1", "Atmos | TrueHD 7.1", "", "2.0"),
            url = "https://host/$at", addonName = "AIOStreams Z", addonId = "aio",
            behaviorHints = StreamBehaviorHints(filename = file.takeIf { random.nextInt(5) > 0 }, videoSize = size.takeIf { random.nextInt(5) > 0 }),
            streamData = AioStreamData(
                parsedFile = parsed, size = size, filename = file.takeIf { random.nextBoolean() }, debridService = pick("torbox", "").ifEmpty { null },
                debridCached = when (random.nextInt(4)) { 0 -> false; 1 -> null; else -> true },
            ),
        )
    }

    @Test
    fun writeDown() {
        val answers = StringBuilder()
        val times = StringBuilder()
        for (episode in listOf(false, true)) {
            val streams = List(900) { stream(it, episode) }
            fun contexts() = LanguageStrictness.entries.flatMap { strict ->
                listOf("en" to null, "fr" to "it").map { (first, second) ->
                    PlaybackSelectionContext(
                        runtimeMinutes = if (episode) 55 else 145, isEpisode = episode, preferredAudioLanguage = first, secondaryAudioLanguage = second,
                        preferredSubtitleLanguage = "en", languageStrictness = strict, audioPreference = if (second == null) AudioPreference.ANY else AudioPreference.PREFER_LOSSLESS,
                        identity = if (episode) RequestedContent(1, 10, 2025, listOf("Dexter: Resurrection"), "And Justice for All...") else RequestedContent(year = 2026, titles = listOf("Spider-Man: Brand New Day")),
                    )
                }
            }
            repeat(4) { round ->
                val copies = streams.map { it.copy(sourceName = "round $round") }
                val a = System.nanoTime()
                val debrid = copies.map { DebridStreamMetadata.facts(it, DebridStreamPreferences()) }
                val b = System.nanoTime()
                val candidates = copies.map { PlaybackSourceCandidate(it, SourceFactsExtractor.extract(it), 0) }
                val c = System.nanoTime()
                val built = contexts().map { it to PlaybackQualityOptions.build(candidates, it) }
                val d = System.nanoTime()
                val picked = built.map { (context, options) -> options.map { option -> PlaybackSourceSelector.selectWithLowerRows(option, options, context, unattended = true) } }
                val e = System.nanoTime()
                val short = built.map { (context, options) -> options.map { option -> PlaybackSourceSelector.selectWithLowerRows(option, options, context, unattended = true, limit = PLAYBACK_MAX_ATTEMPTS) } }
                val f = System.nanoTime()
                picked.flatten().zip(short.flatten()).forEach { (all, few) ->
                    assertEquals(all::class, few::class)
                    if (all is PlaybackSelectionResult.Play && few is PlaybackSelectionResult.Play) {
                        assertEquals(playbackChain(all.stream, all.fallbacks), playbackChain(few.stream, few.fallbacks))
                    } else {
                        assertEquals(all, few)
                    }
                }
                times.append("episode=$episode round=$round badges=${(b - a) / 1_000_000} facts=${(c - b) / 1_000_000} rows(${built.size})=${(d - c) / 1_000_000} pick(${built.size})=${(e - d) / 1_000_000} short(${built.size})=${(f - e) / 1_000_000} ms\n")
                if (round > 0) return@repeat
                debrid.forEach { answers.append(it).append('\n') }
                candidates.forEach { answers.append(it.facts).append('\n') }
                built.zip(picked).forEach { (row, results) ->
                    row.second.zip(results).forEach { (option, result) ->
                        answers.append(option.id).append(' ').append(option.requiredMbps).append(' ').append(option.candidates.map { it.stream.url!!.substringAfterLast('/') }).append('\n')
                        answers.append(
                            when (result) {
                                is PlaybackSelectionResult.Play -> (listOf(result.stream) + result.fallbacks).map { it.url!!.substringAfterLast('/') }.toString()
                                is PlaybackSelectionResult.AskUncached -> "ask " + result.stream.url
                                is PlaybackSelectionResult.NeedsManual -> result.reason
                            },
                        ).append('\n')
                    }
                }
            }
        }
        val out = File("build/source-pick").apply { mkdirs() }
        File(out, "answers.txt").writeText(answers.toString())
        File(out, "times.txt").writeText(times.toString())
    }
}
