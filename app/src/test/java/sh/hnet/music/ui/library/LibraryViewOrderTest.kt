package sh.hnet.music.ui.library

import org.junit.Assert.assertEquals
import org.junit.Test
import sh.hnet.music.ui.library.LibraryView.ALBUMS
import sh.hnet.music.ui.library.LibraryView.ARTISTS
import sh.hnet.music.ui.library.LibraryView.GENRES
import sh.hnet.music.ui.library.LibraryView.PLAYLISTS
import sh.hnet.music.ui.library.LibraryView.TRACKS

class LibraryViewOrderTest {
    @Test
    fun `nothing saved gives the default order`() {
        assertEquals(listOf(PLAYLISTS, ALBUMS, ARTISTS, TRACKS, GENRES), LibraryView.order(null))
        assertEquals(listOf(PLAYLISTS, ALBUMS, ARTISTS, TRACKS, GENRES), LibraryView.order(""))
    }

    @Test
    fun `a saved order round-trips`() {
        val order = listOf(TRACKS, GENRES, ARTISTS, ALBUMS, PLAYLISTS)
        assertEquals(order, LibraryView.order(LibraryView.save(order)))
    }

    @Test
    fun `unknown and repeated names are dropped and missing views appended`() {
        assertEquals(listOf(TRACKS, PLAYLISTS, ALBUMS, ARTISTS, GENRES), LibraryView.order("TRACKS,FOLDERS,TRACKS"))
    }

    @Test
    fun `an order saved before genres keeps itself and gets Genres last`() {
        assertEquals(listOf(TRACKS, ARTISTS, ALBUMS, PLAYLISTS, GENRES), LibraryView.order("TRACKS,ARTISTS,ALBUMS,PLAYLISTS"))
    }

    @Test
    fun `hidden views are read by name and the shown ones never run out`() {
        assertEquals(setOf(ARTISTS, GENRES), LibraryView.hidden("ARTISTS,FOLDERS,GENRES,ARTISTS"))
        assertEquals(emptySet<LibraryView>(), LibraryView.hidden(null))
        val order = listOf(TRACKS, PLAYLISTS, ALBUMS, ARTISTS, GENRES)
        assertEquals(listOf(TRACKS, PLAYLISTS), LibraryView.visible(order, setOf(ALBUMS, ARTISTS, GENRES)))
        // Every one hidden (a hand-edited or damaged store): the first stays
        assertEquals(listOf(TRACKS), LibraryView.visible(order, order.toSet()))
    }
}
