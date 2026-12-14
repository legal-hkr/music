package sh.hnet.music.library

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.music.data.LibraryTrack

class GenresTest {
    private val pl = Locale.forLanguageTag("pl")

    private fun track(path: String, album: String?, genres: List<String>, year: Int? = null, number: Int? = null) = LibraryTrack(
        documentUri = "doc:$path", folderUri = "tree", relativePath = path, title = path, artists = listOf("A"), album = album,
        albumArtists = listOf("A"), trackNumber = number, discNumber = null, year = year, durationMs = 1000, compilation = false,
        titleSort = null, artistSort = null, albumSort = null, albumArtistSort = null, lastModified = 0, size = 1,
        hasEmbeddedCover = false, genres = genres,
    )

    @Test
    fun `values split at semicolons and commas, never at a slash`() {
        assertEquals(listOf("Rock", "Pop", "Soul"), Genres.split(listOf("Rock; Pop, & Soul")))
        assertEquals(listOf("Folk", "World", "Country"), Genres.split(listOf("Folk, World, & Country")))
        assertEquals(listOf("Hip-Hop/Rap"), Genres.split(listOf("Hip-Hop/Rap")))
        assertEquals(listOf("Rock"), Genres.split(listOf("Rock, and", "Rock; &")))
        assertEquals(listOf("Drum and Bass", "Jungle"), Genres.split(listOf("Drum and Bass, and Jungle")))
        // "And" only goes after a split: a genre may start with it
        assertEquals(listOf("Andean"), Genres.split(listOf("Andean")))
        assertEquals(listOf("Electronic", "Rock"), Genres.split(listOf(" Electronic ", "", " ; ", "Rock", "rock")))
        // Composed and decomposed spellings are one genre
        assertEquals(Genres.key("\u00c9lectro"), Genres.key("E\u0301lectro"))
        assertEquals(listOf("\u00c9lectro"), Genres.split(listOf("\u00c9lectro", "E\u0301lectro")))
        assertEquals(emptyList<String>(), Genres.split(emptyList()))
    }

    @Test
    fun `case merges to the most common spelling, the first one on a tie`() {
        val tracks = listOf(
            track("1", "A", listOf("rock")),
            track("2", "A", listOf("Rock")),
            track("3", "B", listOf("Rock")),
            track("4", "B", listOf("jazz")),
            track("5", "C", listOf("Jazz")),
        )
        val index = Genres.build(tracks, Albums.group(tracks))
        assertEquals(setOf("Rock", "jazz"), index.genres.map { it.name }.toSet())
        assertEquals(3, index.genre("rock")!!.tracks.size)
        assertNull(index.none)
    }

    @Test
    fun `albums split at half into albums and also appears on, and No genre gets the rest`() {
        val tracks = listOf(
            // Album A: 2 of 4 tracks Metal (exactly half), 1 Jazz, 1 without a genre
            track("a1", "A", listOf("Metal"), 2019, 1),
            track("a2", "A", listOf("Metal"), 2019, 2),
            track("a3", "A", listOf("Jazz"), 2019, 3),
            track("a4", "A", emptyList(), 2019, 4),
            // Album B: 1 of 3 Metal, 2 Pop
            track("b1", "B", listOf("Metal"), 2020, 1),
            track("b2", "B", listOf("Pop"), 2020, 2),
            track("b3", "B", listOf("Pop"), 2020, 3),
        )
        val index = Genres.build(tracks, Albums.group(tracks))
        val metal = index.genre("metal")!!
        assertEquals(listOf("A"), metal.mainAlbums.map { it.album.title })
        assertEquals(listOf("B"), metal.alsoOn.map { it.album.title })
        assertEquals(1, metal.alsoOn.single().tracks)
        assertTrue(metal.albums.first().atLeastHalf)
        val none = index.none!!
        assertTrue(none.isNone)
        assertEquals(listOf("a4"), none.tracks.map { it.relativePath })
        assertEquals(index.none, index.genre(Genres.NONE))
        // No genre isn't among the genres
        assertFalse(index.genres.any { it.isNone })
    }

    @Test
    fun `an album's line names the genres with half its tracks, at most two, else the most common one`() {
        val tracks = listOf(
            track("a1", "A", listOf("Metal", "Progressive Metal"), number = 1),
            track("a2", "A", listOf("Metal", "Progressive Metal", "Rock"), number = 2),
            track("b1", "B", listOf("Pop"), number = 1),
            track("b2", "B", listOf("Jazz"), number = 2),
            track("b3", "B", listOf("Soul"), number = 3),
            track("b4", "B", listOf("Jazz"), number = 4),
            track("b5", "B", listOf("Rock"), number = 5),
            track("c1", "C", emptyList(), number = 1),
        )
        val albums = Albums.group(tracks)
        val index = Genres.build(tracks, albums)
        val key = { title: String -> albums.first { it.title == title }.key }
        assertEquals(listOf("Metal", "Progressive Metal"), index.ofAlbum(key("A")).map { it.name })
        assertEquals(listOf("Jazz"), index.ofAlbum(key("B")).map { it.name })
        assertEquals(emptyList<String>(), index.ofAlbum(key("C")).map { it.name })
    }

    @Test
    fun `sorted by name with letters, by tracks or plays without sections`() {
        val tracks = listOf(
            track("1", "A", listOf("Łatwa")),
            track("2", "B", listOf("Rock")),
            track("3", "B", listOf("Rock")),
            track("4", "C", listOf("Ambient")),
        )
        val genres = Genres.build(tracks, Albums.group(tracks)).genres
        val byName = Genres.sort(genres, GenreSort.NAME, pl)
        assertEquals(listOf("Ambient", "Łatwa", "Rock"), byName.items.map { it.name })
        assertEquals(listOf("A", "Ł", "R"), byName.sections)
        assertTrue(byName.headers)
        val byTracks = Genres.sort(genres, GenreSort.TRACK_COUNT, pl)
        assertEquals(listOf("Rock", "Ambient", "Łatwa"), byTracks.items.map { it.name })
        assertFalse(byTracks.headers)
        val byPlays = Genres.sort(genres, GenreSort.MOST_PLAYED, pl, mapOf("doc:4" to 3, "doc:2" to 1))
        assertEquals(listOf("Ambient", "Rock", "Łatwa"), byPlays.items.map { it.name })
        assertEquals(listOf("", "", ""), byPlays.sections)
    }

    @Test
    fun `the picture takes one cover from each of the four albums with most of the genre's tracks`() {
        val tracks = (1..5).flatMap { album -> (1..album).map { n -> track("$album/$n", "Album $album", listOf("Rock"), number = n) } }
        val rock = Genres.build(tracks, Albums.group(tracks)).genre("rock")!!
        assertEquals(listOf("Album 5", "Album 4", "Album 3", "Album 2"), rock.coverTracks.map { it.album })
        val few = tracks.filter { it.album == "Album 1" || it.album == "Album 2" }
        assertEquals(listOf("Album 2"), Genres.build(few, Albums.group(few)).genre("rock")!!.coverTracks.map { it.album })
    }
}
