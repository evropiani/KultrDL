package app.kultr.dl.core

import app.kultr.dl.core.discover.ArtistRef
import app.kultr.dl.core.discover.FollowedArtist
import app.kultr.dl.core.discover.Following
import app.kultr.dl.core.discover.Keys
import app.kultr.dl.core.discover.ReleaseCheck
import app.kultr.dl.core.discover.Rules
import app.kultr.dl.core.model.Collection
import app.kultr.dl.core.model.CollectionKind
import app.kultr.dl.core.model.Source
import app.kultr.dl.core.taste.ArtistBlocks
import app.kultr.dl.core.util.Format
import app.kultr.dl.core.util.LenientJson
import java.io.IOException
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Test

/** The same cases as KultrDL for iOS's FollowingTests. */
class FollowingTest {
    private val today = LocalDate.of(2026, 12, 22)
    private val daftPunk = FollowedArtist("deezer:27", "Daft Punk", "p", at = 5)
    private val justice = FollowedArtist("deezer:70", "Justice", at = 6)

    private fun release(title: String, date: String?, type: String = "album", by: String? = null, id: String = "deezer:album:$title") =
        Collection(id, Source.DEEZER, CollectionKind.ALBUM, title, subtitle = by, releaseDate = date, recordType = type)

    @Test
    fun checksKeepOnlyWhatIsRecentAndLeaveFailuresOut() = runTest {
        val checked = Following.check(listOf(daftPunk, justice), now = 99, today = today) { artist ->
            if (artist.id == "deezer:70") throw IOException("offline")
            listOf(release("Tomorrow", "2026-12-23"), release("New", "2026-12-01"), release("Edge", "2026-09-13"), release("Old", "2026-09-12"), release("No date", null))
        }
        assertEquals(99, checked["deezer:27"]?.at)
        assertEquals(listOf("Tomorrow", "New", "Edge"), checked["deezer:27"]?.releases?.map { it.title })
        assertNull(checked["deezer:70"], "an artist that couldn't be asked about is tried again")
    }

    @Test
    fun newReleasesAreNewestFirstAndEachOnce() {
        val checked = mapOf(
            "deezer:27" to ReleaseCheck(
                1,
                listOf(
                    release("Upcoming", "2027-01-15"),
                    release("Album", "2026-12-10"),
                    release("Album (Deluxe Edition)", "2026-12-10", id = "deezer:album:2"),
                    release("Too old", "2026-11-01"),
                ),
            ),
            "deezer:70" to ReleaseCheck(1, listOf(release("Song", "2026-12-20", "single"), release("Together", "2026-12-15", "ep", by = "Justice"))),
            "deezer:99" to ReleaseCheck(1, listOf(release("Not followed any more", "2026-12-21"))),
        )
        val picks = Following.newReleases(listOf(daftPunk, justice), checked, 30, today = today)
        assertEquals(listOf("Song", "Together", "Album"), picks.map { it.collection.title })
        assertEquals(listOf("Single", "EP", "Album"), picks.map { it.reason })
        assertEquals(listOf("Justice", "Justice", "Daft Punk"), picks.map { it.artist })
        assertEquals("Justice", picks[0].collection.subtitle, "the artist fills in for a release that doesn't name one")
        assertEquals(Keys.album("Daft Punk", "Album"), picks[2].key)
        assertEquals(listOf("Album", "Too old"), Following.newReleases(listOf(daftPunk), checked, 90, today = today).map { it.collection.title })
    }

    /** Deezer lists "Our Time" (album 771455261) under each of its three artists, without naming any. */
    @Test
    fun aReleaseByThreeArtistsFollowedComesOnce() {
        val guetta = FollowedArtist("deezer:542", "David Guetta", at = 1)
        val garrix = FollowedArtist("deezer:3968561", "Martin Garrix", at = 2)
        val afrojack = FollowedArtist("deezer:232463", "Afrojack", at = 3)
        val all = listOf(guetta, garrix, afrojack)
        val song = release("Our Time", "2026-12-18", "single", id = "deezer:album:771455261")
        val checked = mapOf(
            guetta.id to ReleaseCheck(1, listOf(song)),
            garrix.id to ReleaseCheck(1, listOf(song, release("Solo", "2026-12-04", "single"))),
            afrojack.id to ReleaseCheck(1, listOf(song)),
        )
        val picks = Following.newReleases(all, checked, 30, today = today)
        assertEquals(listOf("Our Time", "Solo"), picks.map { it.collection.title })
        assertEquals(listOf("David Guetta, Martin Garrix, Afrojack", "Martin Garrix"), picks.map { it.credit })
        assertEquals("David Guetta", picks[0].artist)
        assertTrue(Keys.album("Afrojack", "Our Time") in picks[0].marks)
        // "Not interested" under one artist, as until 1.7.2, or by the release itself: it's gone under all of them.
        for (dismissed in listOf(Keys.album("Martin Garrix", "Our Time"), song.id)) {
            assertEquals(listOf("Solo"), Following.newReleases(all, checked, 30, Rules(dismissed = setOf(dismissed)), today).map { it.collection.title })
        }
        // Following only one of them still shows it.
        assertEquals(listOf("Afrojack"), Following.newReleases(listOf(afrojack), checked, 30, today = today).map { it.credit })
    }

    @Test
    fun theSameTitleByTwoArtistsStaysTwoReleases() {
        val checked = mapOf(
            daftPunk.id to ReleaseCheck(1, listOf(release("Home", "2026-12-18", "single", id = "deezer:album:1"))),
            justice.id to ReleaseCheck(1, listOf(release("Home", "2026-12-18", "single", id = "deezer:album:2"))),
        )
        val picks = Following.newReleases(listOf(daftPunk, justice), checked, 30, today = today)
        assertEquals(listOf("Daft Punk", "Justice"), picks.map { it.credit })
    }

    /** As with "Thank You (Not So Bad)": Dimitri Vegas & Like Mike have it twice, Tiësto only the second one. */
    @Test
    fun anExplicitAndACleanVersionByTwoArtistsAreOneRelease() {
        val one = release("Thank You", "2026-12-18", "single", id = "deezer:album:571241571")
        val two = release("Thank You", "2026-12-18", "single", id = "deezer:album:513421571")
        val checked = mapOf(daftPunk.id to ReleaseCheck(1, listOf(two)), justice.id to ReleaseCheck(1, listOf(one, two)))
        for (order in listOf(listOf(daftPunk, justice), listOf(justice, daftPunk))) {
            val picks = Following.newReleases(order, checked, 30, today = today)
            assertEquals(listOf(order.joinToString(", ") { it.name }), picks.map { it.credit })
        }
    }

    @Test
    fun dismissedAlbumsAndBlockedArtistsAreLeftOut() {
        val checked = mapOf(
            "deezer:70" to ReleaseCheck(
                1,
                listOf(release("Song", "2026-12-20", "single"), release("With someone", "2026-12-19", "single", by = "Justice, Drake"), release("Kept", "2026-12-18")),
            ),
        )
        val rules = Rules(ArtistBlocks(listOf("Drake")), setOf(Keys.album("Justice", "Song")), listOf("Electro"))
        assertEquals(listOf("Kept"), Following.newReleases(listOf(justice), checked, 30, rules, today).map { it.collection.title })
    }

    @Test
    fun theSameArtistInBothCatalogues() {
        assertTrue(daftPunk.isSame(ArtistRef("deezer:27", "Daft Punk (renamed)")))
        assertTrue(daftPunk.isSame(ArtistRef("apple:5468295", "DAFT PUNK")))
        assertFalse(daftPunk.isSame(ArtistRef("deezer:999", "Daft Punk")), "another artist of the same name")
        assertFalse(daftPunk.isSame(ArtistRef("apple:1", "Justice")))
    }

    @Test
    fun discographyShowsAnAlbumListedTwiceOnce() {
        val page = Following.discography(
            listOf(
                release("Homework", "1997-01-20", id = "a"),
                release("Discovery", "2001-03-12", id = "b"),
                release("Discovery", "2001-03-12", id = "b-clean"),
                release("One More Time", "2000-11-13", "single", id = "c"),
                release("Alive", "1997-05-01", "ep", id = "d"),
                release("Musique", "2006-03-29", "compile", id = "e"),
            ),
        )
        assertEquals(listOf("b", "a"), page.albums.map { it.id })
        assertEquals(listOf("c", "d"), page.singles.map { it.id })
        assertEquals(listOf("e"), page.compilations.map { it.id })
    }

    @Test
    fun artistsWorthShowingForASearch() {
        val found = listOf(
            ArtistRef("deezer:27", "Daft Punk", 4_500_000),
            ArtistRef("deezer:1", "One More Time", 12),
            ArtistRef("deezer:2", "Daft Punk Tribute Band", 3),
            ArtistRef("deezer:3", "Punk", 40),
        )
        assertEquals(listOf("deezer:27"), Following.matching(found, "daft p").map { it.id })
        assertEquals(listOf("deezer:27"), Following.matching(found, "Daft Punk one more time").map { it.id })
        assertEquals(listOf("deezer:1"), Following.matching(found, "one more time").map { it.id }, "an exact name always shows")
        assertEquals(emptyList(), Following.matching(found, "get lucky"))
        assertEquals(listOf("apple:5"), Following.matching(listOf(ArtistRef("apple:5", "Daft Punk")), "daft").map { it.id }, "Apple Music doesn't count fans")
        assertEquals(emptyList(), Following.matching(found, "  "))
    }

    @Test
    fun followedArtistsMoveBetweenThePhones() {
        val list = ListSerializer(FollowedArtist.serializer())
        val iphone = """[{"id":"deezer:27","name":"Daft Punk","pictureUrl":"p","at":5},{"id":"apple:1","name":"Air"}]"""
        val read = LenientJson.decodeFromString(list, iphone)
        assertEquals(listOf(daftPunk, FollowedArtist("apple:1", "Air")), read)
        assertEquals(read, LenientJson.decodeFromString(list, LenientJson.encodeToString(list, read)))
    }

    @Test
    fun howManyFans() {
        assertEquals(listOf("0", "950", "1K", "12.3K", "123K", "4.5M"), listOf(0L, 950, 1000, 12_345, 123_456, 4_500_000).map(Format::short))
    }
}
