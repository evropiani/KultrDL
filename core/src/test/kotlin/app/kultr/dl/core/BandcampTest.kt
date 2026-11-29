package app.kultr.dl.core

import app.kultr.dl.core.model.Collection
import app.kultr.dl.core.model.LinkResult
import app.kultr.dl.core.model.Source
import app.kultr.dl.core.model.Track
import app.kultr.dl.core.net.Http
import app.kultr.dl.core.sources.Bandcamp
import app.kultr.dl.core.sources.BandcampBrowser
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Test

/** Bandcamp's pages and search, read as a browser sees them (the data is what Bandcamp's pages carry). */
class BandcampTest {
    private val trackPage = BandcampBrowser.Page(
        "https://youtube-dl.bandcamp.com/track/youtube-dl-test-song",
        TRACK,
        TRACK_EMBED,
    )
    private val albumPage = BandcampBrowser.Page("https://blazo.bandcamp.com/album/jazz-format-mixtape-vol-1", ALBUM, ALBUM_EMBED)

    @Test
    fun aTrackPageIsTheTrack() {
        val track = assertIs<Track>(Bandcamp.item(trackPage))
        assertEquals("bandcamp:1812978515", track.id)
        assertEquals(Source.BANDCAMP, track.source)
        assertEquals("youtube-dl test song \"'/\\ä↭", track.title)
        assertEquals("youtube-dl  \"'/\\ä↭", track.artist)
        assertEquals(9848L, track.durationMs)
        assertEquals(2012, track.year)
        assertEquals("https://f4.bcbits.com/img/a3216802731_10.jpg", track.artworkUrl)
        // It plays from its page: the stream link expires, the page doesn't.
        assertEquals("https://youtube-dl.bandcamp.com/track/youtube-dl-test-song", track.streamUrl)
        assertEquals("https://t4.bcbits.com/stream/abc/mp3-128/1812978515?p=0&ts=1796055165&t=x&token=1796055165_e", Bandcamp.streamIn(TRACK, track.id))
    }

    @Test
    fun anAlbumPageIsTheAlbumWithItsTracks() {
        val album = assertIs<Collection>(Bandcamp.item(albumPage))
        assertEquals("bandcamp:album:4200675537", album.id)
        assertEquals("Jazz Format Mixtape vol.1", album.title)
        assertEquals("Blazo", album.subtitle)
        assertEquals(2011, album.year)
        assertEquals(listOf("Intro", "Kero One - Keep It Alive (Blazo remix)", "Shinsight Trio - Heart"), album.tracks.map { it.title })
        assertEquals(listOf(1, 2, 3), album.tracks.map { it.trackNumber })
        val second = album.tracks[1]
        assertEquals("bandcamp:38097443", second.id)
        assertEquals("Blazo", second.artist)
        assertEquals("Jazz Format Mixtape vol.1", second.album)
        assertEquals("https://blazo.bandcamp.com/track/kero-one-keep-it-alive-blazo-remix", second.streamUrl)
        assertEquals(181467L, second.durationMs)
        // Each track's stream is found on the album page by its id.
        assertEquals("https://t4.bcbits.com/stream/abc/mp3-128/38097443?p=0&ts=1796055165&t=x&token=1796055165_e", Bandcamp.streamIn(ALBUM, second.id))
        assertEquals("https://t4.bcbits.com/stream/abc/mp3-128/1353101989?p=0&ts=1796055165&t=x&token=1796055165_e", Bandcamp.streamIn(ALBUM, null))
    }

    @Test
    fun aPageWithoutMusicIsNothing() {
        assertNull(Bandcamp.item(BandcampBrowser.Page("https://x.bandcamp.com/", "{\"item_type\":\"band\"}", null)))
        assertNull(Bandcamp.item(BandcampBrowser.Page("https://x.bandcamp.com/", "not json", null)))
        assertNull(Bandcamp.streamIn("{\"trackinfo\":[{\"id\":1,\"file\":null}]}", "bandcamp:1"))
    }

    private class FakeBrowser(val pages: Map<String, BandcampBrowser.Page> = emptyMap(), val answers: List<String>? = null) : BandcampBrowser {
        val searched = mutableListOf<String>()
        override suspend fun page(url: String) = pages[url]
        override suspend fun search(bodies: List<String>): List<String> {
            searched += bodies
            return answers ?: throw IOException("no browser")
        }
    }

    @Test
    fun linksAndSearchGoThroughTheBrowser() = runTest {
        val browser = FakeBrowser(
            pages = mapOf(trackPage.url to trackPage, albumPage.url to albumPage),
            answers = listOf(
                """{"auto":{"results":[{"type":"t","id":1812978515,"name":"youtube-dl test song","band_name":"youtube-dl","item_url_path":"https://youtube-dl.bandcamp.com/track/youtube-dl-test-song"}]}}""",
                """{"auto":{"results":[{"type":"a","id":4200675537,"name":"Jazz Format Mixtape vol.1","band_name":"Blazo","item_url_path":"https://blazo.bandcamp.com/album/jazz-format-mixtape-vol-1"}]}}""",
            ),
        )
        val bandcamp = Bandcamp(Http(OkHttpClient()), browser)
        assertIs<LinkResult.Single>(bandcamp.open(trackPage.url))
        assertEquals(3, assertIs<LinkResult.Many>(bandcamp.open(albumPage.url)).collection.tracks.size)
        assertNull(bandcamp.open("https://nobody.bandcamp.com/track/nothing"))
        assertEquals("https://t4.bcbits.com/stream/abc/mp3-128/38097443?p=0&ts=1796055165&t=x&token=1796055165_e", bandcamp.stream(albumPage.url, "bandcamp:38097443"))

        val (tracks, albums) = bandcamp.search("youtube-dl")
        assertEquals(listOf("bandcamp:1812978515"), tracks.map { it.id })
        assertEquals(listOf("bandcamp:album:4200675537"), albums.map { it.id })
        // Tracks and albums are asked for in one go.
        assertEquals(2, browser.searched.size)
        assertEquals(true, browser.searched[0].contains("\"search_filter\":\"t\""))
        assertEquals(true, browser.searched[1].contains("\"search_filter\":\"a\""))
    }

    @Test
    fun withoutABrowserLinksAreLeftToYtDlp() = runTest {
        assertNull(Bandcamp(Http(OkHttpClient())).open(trackPage.url))
        assertNull(Bandcamp(Http(OkHttpClient())).stream(trackPage.url, null))
    }

    companion object {
        private val TRACK = """{"id": 1812978515, "item_type": "track", "url": "https://youtube-dl.bandcamp.com/track/youtube-dl-test-song", "art_id": 3216802731, "album_release_date": null, "current": {"title": "youtube-dl test song \"'/\\ä↭", "type": "track", "art_id": 3216802731, "release_date": "29 Nov 2012 21:22:07 GMT"}, "trackinfo": [{"id": 1812978515, "title": "youtube-dl  \"'/\\ä↭ - youtube-dl test song \"'/\\ä↭", "title_link": "/track/youtube-dl-test-song", "duration": 9.8485, "track_num": null, "artist": "youtube-dl  \"'/\\ä↭", "file": {"mp3-128": "https://t4.bcbits.com/stream/abc/mp3-128/1812978515?p=0&ts=1796055165&t=x&token=1796055165_e"}}]}"""
        private val TRACK_EMBED = """{"artist": "youtube-dl  \"'/\\ä↭", "art_id": 3216802731}"""
        private val ALBUM = """{"id": 4200675537, "item_type": "album", "url": "https://blazo.bandcamp.com/album/jazz-format-mixtape-vol-1", "art_id": 1721150828, "album_release_date": "27 Jul 2011 00:00:00 GMT", "current": {"title": "Jazz Format Mixtape vol.1", "type": "album", "art_id": 1721150828, "release_date": "27 Jul 2011 00:00:00 GMT"}, "trackinfo": [{"id": 1353101989, "title": "Intro", "title_link": "/track/intro", "duration": 19.335, "track_num": 1, "artist": null, "file": {"mp3-128": "https://t4.bcbits.com/stream/abc/mp3-128/1353101989?p=0&ts=1796055165&t=x&token=1796055165_e"}}, {"id": 38097443, "title": "Kero One - Keep It Alive (Blazo remix)", "title_link": "/track/kero-one-keep-it-alive-blazo-remix", "duration": 181.467, "track_num": 2, "artist": null, "file": {"mp3-128": "https://t4.bcbits.com/stream/abc/mp3-128/38097443?p=0&ts=1796055165&t=x&token=1796055165_e"}}, {"id": 3371307469, "title": "Shinsight Trio - Heart", "title_link": "/track/shinsight-trio-heart", "duration": 100.004, "track_num": 3, "artist": null, "file": {"mp3-128": "https://t4.bcbits.com/stream/abc/mp3-128/3371307469?p=0&ts=1796055165&t=x&token=1796055165_e"}}]}"""
        private val ALBUM_EMBED = """{"artist": "Blazo", "album_title": "Jazz Format Mixtape vol.1", "art_id": 1721150828}"""
    }
}
