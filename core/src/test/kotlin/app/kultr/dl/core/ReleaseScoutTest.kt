package app.kultr.dl.core

import app.kultr.dl.core.discover.ArtistRef
import app.kultr.dl.core.discover.Following
import app.kultr.dl.core.discover.Pick
import app.kultr.dl.core.discover.ReleaseCheck
import app.kultr.dl.core.discover.ReleaseScout
import app.kultr.dl.core.discover.without
import app.kultr.dl.core.model.Collection
import app.kultr.dl.core.model.CollectionKind
import app.kultr.dl.core.model.Source
import app.kultr.dl.core.taste.ArtistScore
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The same cases as KultrDL for iOS's ReleaseScoutTests. */
class ReleaseScoutTest {
    private val hour = 3_600_000L
    private val now = 1_790_000_000_000L

    private fun artists(n: Int) = List(n) { ArtistScore("a$it", "A$it", (n - it).toDouble(), emptyList()) }

    private fun release(id: String, title: String, date: String) = Collection(id, Source.DEEZER, CollectionKind.ALBUM, title, releaseDate = date)

    @Test
    fun everyoneIsAskedAboutTheFirstTime() {
        assertEquals(List(120) { "a$it" }, ReleaseScout.due(artists(120), emptyMap(), now).map { it.key })
        assertEquals(ReleaseScout.MOST, ReleaseScout.due(artists(500), emptyMap(), now).size)
    }

    @Test
    fun theMostPlayedDailyAndTheOthersEveryThreeDays() {
        val all = artists(80)
        fun asked(hoursAgo: Int) = all.associate { it.key to now - hoursAgo * hour }
        assertEquals(List(ReleaseScout.DAILY) { "a$it" }, ReleaseScout.due(all, asked(21), now).map { it.key })
        assertEquals(80, ReleaseScout.due(all, asked(70), now).size)
        assertTrue(ReleaseScout.due(all, asked(1), now).isEmpty())
    }

    @Test
    fun amongTheOthersWhoeverWaitedLongestComesFirst() {
        val all = artists(53)
        val asked = all.associate { it.key to now } + mapOf("a50" to now - 70 * hour, "a51" to now - 90 * hour) - "a52"
        assertEquals(listOf("a52", "a51", "a50"), ReleaseScout.due(all, asked, now).map { it.key })
    }

    @Test
    fun askingAnswersPerArtist() = runTest {
        val lookups = AtomicInteger()
        val answer = ReleaseScout.ask(
            artists(5),
            refs = mapOf("a0" to ArtistRef("deezer:0", "A0")),
            now = now,
            today = LocalDate.of(2026, 12, 22),
            find = { name ->
                lookups.incrementAndGet()
                when (name) {
                    "A1" -> null
                    "A2" -> throw IOException("offline")
                    else -> ArtistRef("deezer:${name.drop(1)}", name)
                }
            },
            releases = { ref ->
                if (ref.id == "deezer:3") throw IOException("offline")
                listOf(release("n", "New", "2026-12-20"), release("o", "Old", "2025-12-20"))
            },
        )
        assertEquals(4, lookups.get(), "who is known already isn't looked up")
        assertEquals(listOf("a1"), answer.unknown)
        assertEquals(setOf("a0", "a3", "a4"), answer.refs.keys)
        assertEquals(setOf("a0", "a4"), answer.checked.keys, "what failed is asked again")
        assertEquals(ReleaseCheck(now, listOf(release("n", "New", "2026-12-20"))), answer.checked["a0"])
    }

    @Test
    fun mergingKeepsTheNewestAndEachOnce() {
        fun pick(title: String, date: String) = Following.pick(release(title + date, title, date), "A")
        val merged = ReleaseScout.merge(
            listOf(pick("X", "2026-12-20"), pick("Y", "2026-12-01")),
            listOf(pick("Z", "2026-12-21"), pick("X (Deluxe Edition)", "2026-12-20")),
        )
        assertEquals(listOf("Z", "X", "Y"), merged.map { it.collection.title })
        assertEquals(listOf("Z", "X"), ReleaseScout.merge(emptyList(), merged, limit = 2).map { it.collection.title })
    }

    @Test
    fun aReleaseFoundUnderAnotherOfItsArtistsLaterStaysOne() {
        val song = release("771455261", "Our Time", "2026-12-20")
        var page = emptyList<Pick>()
        for (artist in listOf("David Guetta", "Martin Garrix", "Afrojack", "Martin Garrix")) {
            page = ReleaseScout.merge(page, listOf(Following.pick(song, artist)))
        }
        assertEquals(listOf("David Guetta, Martin Garrix, Afrojack"), page.map { it.credit })
        // Shown in one section, it isn't repeated in the next.
        val others = listOf(Following.pick(song, "Afrojack"), Following.pick(release("2", "Another", "2026-12-20"), "Afrojack"))
        assertEquals(listOf("Another"), others.without(page).map { it.collection.title })
    }
}
