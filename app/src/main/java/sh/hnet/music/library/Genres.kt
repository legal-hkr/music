package sh.hnet.music.library

import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import sh.hnet.music.data.LibraryTrack

/**
 * A genre (SPEC-genres, GH #7): the tracks whose genre tag names it, as [Genres.split] reads the tags. [isNone] is
 * the "No genre" entry: the tracks without one. Not a data class: equality by identity, as a structural one walked
 * every track and album of the genre on each comparison (state flows, Compose) – a new index makes new genres anyway.
 */
class Genre(
    val key: String,
    /** The most common spelling in the library (the first one seen on a tie); empty for "No genre". */
    val name: String,
    /** In the library's order. */
    val tracks: List<LibraryTrack>,
    /** Every album with at least one of [tracks], most tracks in the genre first, then newest first. */
    val albums: List<GenreAlbum>,
) {
    val isNone: Boolean get() = key == Genres.NONE

    /** Albums the genre has at least half of (SPEC-genres §5.2). */
    val mainAlbums: List<GenreAlbum> get() = albums.filter { it.atLeastHalf }

    /** Albums the genre has less than half of: compilations and mixed albums (§5.3). */
    val alsoOn: List<GenreAlbum> get() = albums.filterNot { it.atLeastHalf }

    /**
     * The picture's covers (§4.3), as a playlist's: one track of each of the four albums with the most tracks in the
     * genre (its cover, else its first track, shown as a placeholder tile); fewer than four albums give the first one's.
     */
    val coverTracks: List<LibraryTrack> by lazy {
        val firsts = albums.take(MOSAIC).map { it.album.coverTrack ?: it.album.tracks.first() }
        if (firsts.size == MOSAIC) firsts else firsts.take(1)
    }

    private companion object {
        const val MOSAIC = 4
    }
}

/** An album as part of a genre: [tracks] of its tracks have the genre. */
class GenreAlbum(val album: Album, val tracks: Int) {
    /** The genre's share of the album is at least half. */
    val atLeastHalf: Boolean get() = tracks * 2 >= album.tracks.size
}

enum class GenreSort { NAME, TRACK_COUNT, MOST_PLAYED }

/** The genres of a library, with the way back from an album to its genres. */
class GenreIndex(
    /** Every genre but "No genre", in no particular order: [Genres.sort] orders them. */
    val genres: List<Genre>,
    /** "No genre", absent when every track has a genre. */
    val none: Genre?,
    private val albumGenres: Map<String, List<Genre>>,
) {
    private val byKey = genres.associateBy { it.key }

    /** A genre by its key; [Genres.NONE] gives "No genre". */
    fun genre(key: String): Genre? = if (key == Genres.NONE) none else byKey[key]

    /**
     * The genres an album's page names next to its year (SPEC-genres §6): those with at least half of its tracks,
     * most tracks first, at most two; when none has half, the one most of its tracks have.
     */
    fun ofAlbum(key: String): List<Genre> = albumGenres[key].orEmpty()
}

object Genres {
    /** The key of "No genre": no genre's key can be empty. */
    const val NONE = ""

    private const val ALBUM_LINE_MAX = 2

    /** One genre however a tag writes it: composed (NFC) – "Électro" may come decomposed – and lower case. */
    fun key(name: String): String = Normalizer.normalize(name.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT)

    private val SEPARATORS = Regex("[;,]")
    private val LEADING_AND = Regex("""^(?:&|and)(?:\s+|$)""", RegexOption.IGNORE_CASE)

    /**
     * A track's genres from its genre tag's values (SPEC-genres §2): each value is split at semicolons and commas, a
     * leading "&" or "and" a split leaves is dropped ("Folk, World, & Country" gives Folk, World, Country), a slash
     * doesn't split ("Hip-Hop/Rap"); trimmed, empty ones dropped, once each whatever the case.
     */
    fun split(values: List<String>): List<String> {
        val genres = ArrayList<String>()
        for (value in values) {
            value.split(SEPARATORS).forEachIndexed { index, part ->
                var name = part.trim()
                if (index > 0) name = name.replace(LEADING_AND, "").trim()
                if (name.isNotEmpty()) genres += name
            }
        }
        return genres.distinctBy(::key)
    }

    private val newestFirst = compareBy<GenreAlbum, Int?>(nullsLast(reverseOrder())) { it.album.year }.thenByDescending { it.album.addedAt }

    fun build(tracks: List<LibraryTrack>, albums: List<Album>): GenreIndex {
        // Spellings by how often they come, in the order first seen (a tie goes to the first)
        val spellings = HashMap<String, LinkedHashMap<String, Int>>()
        val byGenre = LinkedHashMap<String, MutableList<LibraryTrack>>()
        val none = ArrayList<LibraryTrack>()
        val genresOf = HashMap<String, List<String>>()
        for (track in tracks) {
            val names = split(track.genres)
            if (names.isEmpty()) {
                none += track
                continue
            }
            val keys = names.map { name ->
                val k = key(name)
                spellings.getOrPut(k) { LinkedHashMap() }.merge(name, 1, Int::plus)
                byGenre.getOrPut(k) { ArrayList() } += track
                k
            }
            genresOf[track.documentUri] = keys
        }
        // Per album: how many of its tracks each genre has, in the order first seen on the album
        val albumCounts = HashMap<String, LinkedHashMap<String, Int>>()
        val albumsOfGenre = HashMap<String, MutableList<GenreAlbum>>()
        val noneAlbums = ArrayList<GenreAlbum>()
        for (album in albums) {
            val counts = LinkedHashMap<String, Int>()
            var withoutGenre = 0
            for (track in album.tracks) {
                val keys = genresOf[track.documentUri]
                if (keys == null) withoutGenre++ else keys.forEach { counts.merge(it, 1, Int::plus) }
            }
            albumCounts[album.key] = counts
            counts.forEach { (k, n) -> albumsOfGenre.getOrPut(k) { ArrayList() } += GenreAlbum(album, n) }
            if (withoutGenre > 0) noneAlbums += GenreAlbum(album, withoutGenre)
        }
        val albumOrder = compareByDescending<GenreAlbum> { it.tracks }.then(newestFirst)
        val genres = byGenre.map { (k, list) ->
            val name = spellings.getValue(k).maxBy { it.value }.key
            Genre(k, name, list, albumsOfGenre[k].orEmpty().sortedWith(albumOrder))
        }
        val byKey = genres.associateBy { it.key }
        val albumGenres = albums.associate { album ->
            // Stable: a tie keeps the order the album's tracks name them in
            val ordered = albumCounts.getValue(album.key).entries.sortedByDescending { it.value }
            val half = ordered.filter { it.value * 2 >= album.tracks.size }.take(ALBUM_LINE_MAX)
            album.key to half.ifEmpty { ordered.take(1) }.mapNotNull { byKey[it.key] }
        }
        return GenreIndex(genres, if (none.isEmpty()) null else Genre(NONE, "", none, noneAlbums.sortedWith(albumOrder)), albumGenres)
    }

    /**
     * SPEC-genres §4.2: by name (letter sections), by number of tracks or by plays (rankings: no sections, no
     * bubble, as the Tracks view's Most played), ties by name. "No genre" is never here: the view puts it last.
     */
    fun sort(genres: List<Genre>, order: GenreSort, locale: Locale, playCounts: Map<String, Int> = emptyMap()): Sorted<Genre> {
        val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        // By the genre's key: a Genre's own hash would go through all its tracks on every comparison
        val keys = genres.associate { it.key to collator.getCollationKey(it.name) }
        val byName = compareBy<Genre> { keys.getValue(it.key) }
        val comparator = when (order) {
            GenreSort.NAME -> byName
            GenreSort.TRACK_COUNT -> compareByDescending<Genre> { it.tracks.size }.then(byName)
            GenreSort.MOST_PLAYED -> {
                // Summed once per genre, not on every comparison
                val plays = genres.associate { genre -> genre.key to genre.tracks.sumOf { playCounts[it.documentUri] ?: 0 } }
                compareByDescending<Genre> { plays.getValue(it.key) }.then(byName)
            }
        }
        val sorted = genres.sortedWith(comparator)
        val sections = if (order == GenreSort.NAME) sorted.map { Sections.letter(it.name, locale) } else sorted.map { "" }
        return Sorted(sorted, sections, headers = order == GenreSort.NAME)
    }
}
