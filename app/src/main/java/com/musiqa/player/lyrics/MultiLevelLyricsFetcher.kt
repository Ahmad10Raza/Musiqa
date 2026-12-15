package com.musiqa.player.lyrics

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 5-Tier Multi-Level Lyrics Pipeline:
 * 1. Local .lrc file
 * 2. LRCLIB Strict + smart title variants
 * 3. YouTube Music native Lyrics tab (MPLYt browseId)
 * 4. LRCLIB Relaxed title-only fuzzy match (handles record-label uploaders & live durations)
 * 5. Web fallbacks (KuGou LRC API + lyrics.ovh)
 */
object MultiLevelLyricsFetcher {
    private const val TAG = "MultiLevelLyrics"

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private val cache = ConcurrentHashMap<String, List<LyricLine>>()

    fun generateTitleVariants(rawTitle: String): List<String> {
        val variants = mutableListOf<String>()
        val strippedNoise = rawTitle
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
            .replace(Regex("(?i)\\b(official|video|audio|lyric|lyrics|lyrical|song|full|hd|4k|8k|hq|remix|lofi|slowed|reverb|coke studio|season \\d+|osa|emi pakistan|t-series|cover|unplugged|live|version|original)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (strippedNoise.isNotBlank()) variants.add(strippedNoise)

        // Split on common YouTube title separators (|, -, :, /, ~) and take primary segments
        val splitParts = rawTitle.split(Regex("[|:\\-/~]"))
            .map {
                it.replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
                    .replace(Regex("(?i)\\b(official|video|audio|lyric|lyrics|song|full|hd|4k|original|live|coke studio|osa)\\b"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            }
            .filter { it.length >= 2 }

        splitParts.forEach { part ->
            if (part !in variants) variants.add(part)
        }

        // Also try first 3-4 words if title is very long (common for Qawwali / Hindi movie titles)
        val words = strippedNoise.split(" ").filter { it.isNotBlank() }
        if (words.size > 4) {
            variants.add(words.take(4).joinToString(" "))
            variants.add(words.take(3).joinToString(" "))
        }

        return variants.distinct().filter { it.length >= 2 }
    }

    fun cleanArtistTokens(artistName: String): List<String> {
        return artistName
            .split(Regex("[,&|•/]|\\band\\b|\\bfeat\\.?\\b|\\bft\\.?\\b", RegexOption.IGNORE_CASE))
            .map {
                it.replace(Regex("(?i)\\b(additional|vocals|singer|music|composer|by|official|topic|vevo|youtube music)\\b"), "")
                    .replace(":", "")
                    .replace("-", "")
                    .trim()
            }
            .filter { it.length >= 2 }
            .distinct()
    }

    suspend fun fetchLyrics(
        songPath: String,
        trackTitle: String,
        artistName: String,
        durationSec: Long = 0L,
        videoId: String? = null
    ): List<LyricLine> = withContext(Dispatchers.IO) {
        // Tier 1: Local .lrc file
        val localLrc = LrcParser.findLrcForSong(songPath)
        if (!localLrc.isNullOrEmpty()) return@withContext localLrc

        val cacheKey = "${trackTitle.lowercase().trim()}|${artistName.lowercase().trim()}|${videoId.orEmpty()}"
        cache[cacheKey]?.let { if (it.isNotEmpty()) return@withContext it }

        val titleVariants = generateTitleVariants(trackTitle)
        val artistTokens = cleanArtistTokens(artistName)

        // Tier 2: LRCLIB Strict (exact get + artist-filtered search across title variants)
        for (titleVar in titleVariants.take(3)) {
            val strict = queryLrcLibStrict(titleVar, artistTokens, durationSec)
            if (!strict.isNullOrBlank()) {
                val parsed = LrcParser.parse(strict)
                if (parsed.isNotEmpty()) {
                    cache[cacheKey] = parsed
                    return@withContext parsed
                }
            }
        }

        // Tier 3: YouTube Music Native Lyrics (FEmusic_lyrics via next -> browse)
        val resolvedVideoId = videoId?.takeIf { it.isNotBlank() }
            ?: if (songPath.startsWith("online://")) songPath.removePrefix("online://") else null
        if (!resolvedVideoId.isNullOrBlank()) {
            val ytLyrics = fetchYouTubeMusicLyrics(resolvedVideoId)
            if (!ytLyrics.isNullOrBlank()) {
                val parsed = LrcParser.parse(ytLyrics)
                if (parsed.isNotEmpty()) {
                    cache[cacheKey] = parsed
                    return@withContext parsed
                }
            }
        }

        // Tier 4: LRCLIB Relaxed Search (handles rare/live tracks or label uploaders)
        for (titleVar in titleVariants.take(3)) {
            val relaxed = queryLrcLibRelaxed(titleVar)
            if (!relaxed.isNullOrBlank()) {
                val parsed = LrcParser.parse(relaxed)
                if (parsed.isNotEmpty()) {
                    cache[cacheKey] = parsed
                    return@withContext parsed
                }
            }
        }

        // Tier 5a: KuGou Lyrics Search (great for international & Asian catalog)
        val primaryArtist = artistTokens.firstOrNull().orEmpty()
        for (titleVar in titleVariants.take(2)) {
            val kugou = fetchKuGouLyrics(titleVar, primaryArtist, durationSec)
            if (!kugou.isNullOrBlank()) {
                val parsed = LrcParser.parse(kugou)
                if (parsed.isNotEmpty()) {
                    cache[cacheKey] = parsed
                    return@withContext parsed
                }
            }
        }

        // Tier 5b: lyrics.ovh plain lyrics fallback
        if (primaryArtist.isNotBlank()) {
            for (titleVar in titleVariants.take(2)) {
                val ovh = fetchLyricsOvh(primaryArtist, titleVar)
                if (!ovh.isNullOrBlank()) {
                    val parsed = LrcParser.parse(ovh)
                    if (parsed.isNotEmpty()) {
                        cache[cacheKey] = parsed
                        return@withContext parsed
                    }
                }
            }
        }

        emptyList()
    }

    private fun queryLrcLibStrict(title: String, artistTokens: List<String>, durationSec: Long): String? {
        for (artistTok in artistTokens.take(2)) {
            try {
                val url = "https://lrclib.net/api/get?track_name=${URLEncoder.encode(title, "UTF-8")}&artist_name=${URLEncoder.encode(artistTok, "UTF-8")}"
                val req = Request.Builder().url(url).addHeader("User-Agent", "MusiqaPlayer/1.2").build()
                val res = client.newCall(req).execute()
                if (res.isSuccessful) {
                    val json = JSONObject(res.body?.string() ?: "")
                    val candDur = json.optDouble("duration", 0.0)
                    if (durationSec <= 0L || candDur <= 0.0 || abs(candDur - durationSec) <= 90.0) {
                        val synced = json.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
                        if (synced != null) return synced
                        val plain = json.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
                        if (plain != null) return plain
                    }
                }
            } catch (_: Exception) {
            }
        }

        val q = if (artistTokens.isNotEmpty()) "$title ${artistTokens.first()}" else title
        return searchLrcLib(q, title, artistTokens, strict = true, durationSec = durationSec)
    }

    private fun queryLrcLibRelaxed(title: String): String? {
        return searchLrcLib(title, title, emptyList(), strict = false, durationSec = 0L)
    }

    private fun searchLrcLib(
        query: String,
        targetTitle: String,
        artistTokens: List<String>,
        strict: Boolean,
        durationSec: Long
    ): String? {
        try {
            val url = "https://lrclib.net/api/search?q=${URLEncoder.encode(query, "UTF-8")}"
            val req = Request.Builder().url(url).addHeader("User-Agent", "MusiqaPlayer/1.2").build()
            val res = client.newCall(req).execute()
            if (!res.isSuccessful) return null
            val array = JSONArray(res.body?.string() ?: "[]")
            var bestPlain: String? = null
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val candTrack = item.optString("trackName", "")
                val candArtist = item.optString("artistName", "")
                val candDur = item.optDouble("duration", 0.0)

                if (!isFuzzyTitleMatch(targetTitle, candTrack)) continue
                if (strict && artistTokens.isNotEmpty()) {
                    val artistOk = artistTokens.any { tok ->
                        candArtist.contains(tok, true) || tok.contains(candArtist, true)
                    }
                    if (!artistOk) continue
                    if (durationSec > 0L && candDur > 0.0 && abs(candDur - durationSec) > 90.0) continue
                }

                val synced = item.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
                if (synced != null) return synced
                if (bestPlain == null) {
                    bestPlain = item.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
                }
            }
            return bestPlain
        } catch (_: Exception) {
            return null
        }
    }

    private fun fetchYouTubeMusicLyrics(videoId: String): String? {
        return try {
            val nextBody = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20240101.01.00")
                        put("hl", "en")
                        put("gl", "IN")
                    })
                })
                put("videoId", videoId)
            }
            val nextReq = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/next")
                .addHeader("Content-Type", "application/json")
                .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .addHeader("Referer", "https://music.youtube.com/")
                .post(nextBody.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val nextJson = client.newCall(nextReq).execute().body?.string() ?: return null
            val tabs = JSONObject(nextJson)
                .optJSONObject("contents")
                ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
                ?.optJSONObject("tabbedRenderer")
                ?.optJSONObject("watchNextTabbedResultsRenderer")
                ?.optJSONArray("tabs") ?: return null

            var lyricsBrowseId: String? = null
            for (i in 0 until tabs.length()) {
                val tabRenderer = tabs.optJSONObject(i)?.optJSONObject("tabRenderer") ?: continue
                val tabTitle = tabRenderer.optString("title", "")
                val browseId = tabRenderer.optJSONObject("endpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                if (tabTitle.equals("Lyrics", ignoreCase = true) && !browseId.isNullOrBlank()) {
                    lyricsBrowseId = browseId
                    break
                }
            }
            if (lyricsBrowseId.isNullOrBlank()) return null

            val browseBody = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20240101.01.00")
                        put("hl", "en")
                        put("gl", "IN")
                    })
                })
                put("browseId", lyricsBrowseId)
            }
            val browseReq = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/browse")
                .addHeader("Content-Type", "application/json")
                .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .addHeader("Referer", "https://music.youtube.com/")
                .post(browseBody.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val browseJson = client.newCall(browseReq).execute().body?.string() ?: return null
            val secContents = JSONObject(browseJson)
                .optJSONObject("contents")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents") ?: return null

            for (i in 0 until secContents.length()) {
                val descShelf = secContents.optJSONObject(i)?.optJSONObject("musicDescriptionShelfRenderer") ?: continue
                val runs = descShelf.optJSONObject("description")?.optJSONArray("runs") ?: continue
                val sb = StringBuilder()
                for (r in 0 until runs.length()) {
                    sb.append(runs.optJSONObject(r)?.optString("text", "") ?: "")
                }
                val text = sb.toString().trim()
                if (text.length >= 20) return text
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "YouTube Music native lyrics failed for $videoId: ${e.message}")
            null
        }
    }

    private fun fetchKuGouLyrics(title: String, artist: String, durationSec: Long): String? {
        return try {
            val keyword = if (artist.isNotBlank()) "$artist - $title" else title
            val searchUrl = "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=${URLEncoder.encode(keyword, "UTF-8")}&duration=${durationSec * 1000}"
            val searchReq = Request.Builder().url(searchUrl).build()
            val searchRes = client.newCall(searchReq).execute()
            if (!searchRes.isSuccessful) return null
            val candidates = JSONObject(searchRes.body?.string() ?: "{}").optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null
            val first = candidates.getJSONObject(0)
            val id = first.optString("id")
            val accesskey = first.optString("accesskey")
            if (id.isBlank() || accesskey.isBlank()) return null

            val dlUrl = "https://lyrics.kugou.com/download?ver=1&client=pc&id=$id&accesskey=$accesskey&fmt=lrc&charset=utf8"
            val dlRes = client.newCall(Request.Builder().url(dlUrl).build()).execute()
            if (!dlRes.isSuccessful) return null
            val contentB64 = JSONObject(dlRes.body?.string() ?: "{}").optString("content")
            if (contentB64.isBlank()) return null
            String(Base64.decode(contentB64, Base64.DEFAULT), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchLyricsOvh(artist: String, title: String): String? {
        return try {
            val a = URLEncoder.encode(artist, "UTF-8").replace("+", "%20")
            val t = URLEncoder.encode(title, "UTF-8").replace("+", "%20")
            val req = Request.Builder().url("https://api.lyrics.ovh/v1/$a/$t").build()
            val res = client.newCall(req).execute()
            if (!res.isSuccessful) return null
            JSONObject(res.body?.string() ?: "{}").optString("lyrics").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun isFuzzyTitleMatch(target: String, candidate: String): Boolean {
        val c1 = target.lowercase().replace(Regex("[^a-z0-9\\s]"), " ").trim()
        val c2 = candidate.lowercase().replace(Regex("[^a-z0-9\\s]"), " ").trim()
        if (c1 == c2 || c2.contains(c1) || c1.contains(c2)) return true
        val t1 = c1.split(Regex("\\s+")).filter { it.length >= 3 }
        val t2 = c2.split(Regex("\\s+")).filter { it.length >= 3 }.toSet()
        if (t1.isEmpty() || t2.isEmpty()) return false
        return t1.count { it in t2 } >= (t1.size / 2).coerceAtLeast(1)
    }
}
