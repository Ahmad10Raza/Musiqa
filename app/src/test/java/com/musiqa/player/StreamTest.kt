package com.musiqa.player

import com.musiqa.player.online.MusiqaNewPipeDownloader
import okhttp3.OkHttpClient
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo

class StreamTest {
    @Test
    fun testExtraction() {
        val client = OkHttpClient.Builder().build()
        NewPipe.init(MusiqaNewPipeDownloader(client))
        val videoId = "kJQP7kiw5Fk"
        try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            println("StreamInfo title: " + info.name)
            val audioStreams = info.audioStreams
            println("Audio streams count: " + (audioStreams?.size ?: 0))
            audioStreams?.forEach { a ->
                println("Format: " + a.format + ", Bitrate: " + a.averageBitrate + ", Content: " + a.content?.take(70))
            }
        } catch (e: Throwable) {
            println("Extraction threw exception: " + e.javaClass.name + ": " + e.message)
            e.printStackTrace()
        }
    }

    @Test
    fun testSearchOriginalAndResolve() {
        kotlinx.coroutines.runBlocking {
            val results = com.musiqa.player.online.YouTubeMusicEngine.search("ek din wo jarur ayegey")
            println("Search results count: ${results.size}")
            results.take(5).forEachIndexed { idx, t ->
                println("[$idx] ${t.title} | ${t.artist} | ${t.durationLabel} | id=${t.id}")
            }
            org.junit.Assert.assertTrue("Expected non-empty search results", results.isNotEmpty())
            val firstUrl = com.musiqa.player.online.YouTubeMusicEngine.resolveStreamUrl(results.first().id)
            println("Resolved first stream url: ${firstUrl?.take(80)}")
            org.junit.Assert.assertNotNull("Expected resolved stream URL", firstUrl)
        }
    }
}
