package app.kultr.dl.core.discover

import app.kultr.dl.core.model.Collection
import app.kultr.dl.core.taste.ArtistScore
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * New releases by everyone the user plays, not only the couple of dozen
 * artists the suggestions grow from: hundreds of artists, asked about in
 * turn. The most played every day, the others every three days.
 */
object ReleaseScout {
    /** How many artists are kept an eye on, most liked first. */
    const val MOST = 400

    /** This many of them are asked about every day. */
    const val DAILY = 50

    /** Asked about at a time, so that new releases show up as they are found. */
    const val BATCH = 40
    private const val HOUR = 3_600_000L

    /** Whose turn it is: the most liked first, then those waiting longest. [asked]: when each was, by artist key. */
    fun due(artists: List<ArtistScore>, asked: Map<String, Long>, now: Long, most: Int = MOST): List<ArtistScore> {
        class Turn(val rank: Int, val at: Long, val artist: ArtistScore)
        return artists.take(most)
            .mapIndexed { rank, artist -> Turn(rank, asked[artist.key] ?: 0, artist) }
            .filter { now - it.at >= (if (it.rank < DAILY) 20 else 68) * HOUR }
            .sortedWith(compareBy<Turn> { it.rank >= DAILY }.thenBy { it.at }.thenBy { it.rank })
            .map { it.artist }
    }

    /** What came of asking, by artist key ([ArtistScore.key]). Failures are in none of the three, and asked again. */
    class Answer(
        /** Who they are in the catalogue. */
        val refs: Map<String, ArtistRef>,
        /** Not in the catalogue. */
        val unknown: List<String>,
        /** Their recent releases. */
        val checked: Map<String, ReleaseCheck>,
    )

    /** Looks [artists] up (unless [refs] has them) and asks for their releases, a few at a time. */
    suspend fun ask(
        artists: List<ArtistScore>,
        refs: Map<String, ArtistRef>,
        now: Long,
        today: LocalDate = LocalDate.now(),
        log: (String) -> Unit = {},
        find: suspend (String) -> ArtistRef?,
        releases: suspend (ArtistRef) -> List<Collection>,
    ): Answer = coroutineScope {
        val from = today.minusDays(Following.KEEP_DAYS.toLong())
        val gate = Semaphore(4)
        val answers = artists.map { artist ->
            async {
                gate.withPermit {
                    var ref = refs[artist.key]
                    try {
                        val found = ref ?: find(artist.name)
                        ref = found
                        val check = found?.let { r -> ReleaseCheck(now, releases(r).filter { c -> Following.day(c)?.let { it >= from } == true }) }
                        Triple(artist.key, found, check)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log("${artist.name}: ${e.message}")
                        // Known but not answered about: worth remembering who they are.
                        ref?.let { Triple(artist.key, it, null) }
                    }
                }
            }
        }.awaitAll().filterNotNull()
        Answer(
            refs = answers.mapNotNull { (key, ref, _) -> ref?.let { key to it } }.toMap(),
            unknown = answers.filter { it.second == null }.map { it.first },
            checked = answers.mapNotNull { (key, _, check) -> check?.let { key to it } }.toMap(),
        )
    }

    /** More new releases joined with those already found: newest first, each once. */
    fun merge(found: List<Pick>, more: List<Pick>, limit: Int = Discovery.MOST_RELEASES): List<Pick> =
        (found + more).sortedByDescending { it.collection.releaseDate.orEmpty() }.distinctBy { it.key }.take(limit)
}
