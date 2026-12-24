package app.kultr.dl.core

import app.kultr.dl.core.util.Announcement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnnouncementTest {
    private val file = """
        {
          "announcements": [
            {
              "id": "kinema-2027",
              "title": " Try Kinema ",
              "body": "Films and series.\nFrom your Jellyfin server.",
              "link": "https://github.com/evropiani/Kinema",
              "button": "See Kinema",
              "apps": ["KTube", "kultrdl"],
              "platforms": ["android"],
              "versionBelow": "1.6.0"
            },
            { "id": "no-title" },
            { "title": "No id" },
            "not an object",
            { "id": 7, "title": "Hello", "link": "evropiani.com", "apps": [], "versionFrom": "2" }
          ]
        }
    """.trimIndent()

    @Test
    fun readsTheFileAndSkipsBrokenEntries() {
        val all = Announcement.parse(file)!!
        assertEquals(listOf("kinema-2027", "7"), all.map { it.id })
        val first = all[0]
        assertEquals("Try Kinema", first.title)
        assertEquals("Films and series.\nFrom your Jellyfin server.", first.body)
        assertEquals("https://github.com/evropiani/Kinema", first.link)
        assertEquals("See Kinema", first.button)
        assertEquals(listOf("KTube", "kultrdl"), first.apps)
        val second = all[1]
        assertNull(second.link, "a link without https:// is no link")
        assertNull(second.apps, "an empty list means every app")
        assertEquals("", second.body)
    }

    @Test
    fun brokenFilesShowNothing() {
        assertNull(Announcement.parse("{ \"announcements\": [ { \"id\": \"a\", } ] }"))
        assertNull(Announcement.parse("<html>Not found</html>"))
        assertEquals(emptyList<Announcement>(), Announcement.parse("{ \"announcements\": [] }"))
        assertEquals(emptyList<Announcement>(), Announcement.parse("{}"))
    }

    @Test
    fun fitsAppsPlatformsAndVersions() {
        val item = Announcement(id = "a", title = "A", apps = listOf("KultrDL"), platforms = listOf("Android"), versionFrom = "1.2", versionBelow = "1.6.0")
        assertTrue(item.fits("KultrDL", "android", "1.5.0"))
        assertTrue(item.fits("kultrdl", "android", "1.2.0"))
        assertFalse(item.fits("Kultr", "android", "1.5.0"))
        assertFalse(item.fits("KultrDL", "ios", "1.5.0"))
        assertFalse(item.fits("KultrDL", "android", "1.6.0"))
        assertFalse(item.fits("KultrDL", "android", "1.1.9"))
        assertTrue(Announcement(id = "b", title = "B").fits("Kultr", "android", "2.3.0"))
    }

    @Test
    fun comparesVersionsNumberByNumber() {
        assertEquals(-1, Announcement.compareVersions("1.5.2", "1.6"))
        assertEquals(1, Announcement.compareVersions("1.10.0", "1.9.9"))
        assertEquals(0, Announcement.compareVersions("2.0", "2.0.0"))
        assertEquals(0, Announcement.compareVersions("v2.3.0", "2.3"))
        assertEquals(-1, Announcement.compareVersions("2.2.2", "2.3.0"))
    }

    @Test
    fun readsEvropianiAndTheNextAddressWhenOneFails() {
        assertEquals(listOf("https://evropiani.com/announcements.json"), Announcement.ADDRESSES)
        val first = "https://one.example/announcements.json"
        val second = "https://two.example/announcements.json"

        fun ids(answers: Map<String, String?>): Pair<List<String>?, List<String>> {
            val asked = mutableListOf<String>()
            val all = Announcement.load(listOf(first, second)) { address -> asked += address; answers[address] }
            return all?.map { it.id } to asked
        }
        val good = "{ \"announcements\": [ { \"id\": \"a\", \"title\": \"A\" } ] }"
        val empty = "{ \"announcements\": [] }"
        assertEquals(listOf("a") to listOf(first), ids(mapOf(first to good, second to empty)))
        assertEquals(emptyList<String>() to listOf(first), ids(mapOf(first to empty, second to good)), "an empty file is an answer")
        assertEquals(listOf("a") to listOf(first, second), ids(mapOf(first to null, second to good)), "can't be reached")
        assertEquals(listOf("a") to listOf(first, second), ids(mapOf(first to "<html>Not found</html>", second to good)), "not JSON")
        assertEquals(null to listOf(first, second), ids(emptyMap()), "offline")
    }

    @Test
    fun leavesOutClosedOnes() {
        val all = listOf(Announcement(id = "a", title = "A"), Announcement(id = "b", title = "B"), Announcement(id = "c", title = "C", apps = listOf("KTube")))
        assertEquals(listOf("b"), Announcement.waiting(all, setOf("a"), "Kultr", "android", "2.3.0").map { it.id })
    }
}
