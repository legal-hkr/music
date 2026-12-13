@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package sh.hnet.music.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import sh.hnet.music.R
import sh.hnet.music.library.Genre
import sh.hnet.music.library.GenreAlbum
import sh.hnet.music.library.TrackSort
import sh.hnet.music.library.Tracks
import sh.hnet.music.ui.components.LocalBottomOverlay
import sh.hnet.music.ui.components.TooltipIconButton
import sh.hnet.music.ui.components.TrackNavigation
import sh.hnet.music.ui.components.TrackRow
import sh.hnet.music.ui.components.formatCount

private const val TRACKS_SHOWN = 5

/**
 * A genre (SPEC-genres §5), laid out as an artist's page: header, Play / Shuffle / Add to playlist, Albums (those the
 * genre has at least half of), Also appears on (the rest), then the genre's tracks, most played first.
 */
@Composable
fun GenreScreen(
    viewModel: BrowseViewModel,
    key: String,
    navigation: TrackNavigation,
    onBack: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onShowAllAlbums: () -> Unit,
    onShowAllTracks: () -> Unit,
) {
    val genre by remember(key) { viewModel.genre(key) }.collectAsStateWithLifecycle(null)
    // Play and Shuffle play the genre's tracks in the order of its "Show all" page (§5.1)
    val ordered by remember(key) { viewModel.genreTracks(key) }.collectAsStateWithLifecycle(null)
    val current by viewModel.playState.collectAsStateWithLifecycle(null to false)
    val list = rememberLazyListState()
    val titleShown by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    val shown = genre

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                AnimatedVisibility(titleShown && shown != null, enter = fadeIn(), exit = fadeOut()) {
                    Text(shown?.let { genreName(it) }.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            navigationIcon = { TooltipIconButton(R.drawable.ic_arrow_back, stringResource(R.string.content_description_back), onBack) },
        )
        if (shown == null) return@Column
        // Most played first, then by title, as an artist's Tracks (§5.4)
        val counts by viewModel.playCounts.collectAsStateWithLifecycle()
        val byPlays = remember(shown, counts) { Tracks.sort(shown.tracks, TrackSort.MOST_PLAYED, Locale.getDefault(), counts).items }
        val name = genreName(shown)
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp + LocalBottomOverlay.current), modifier = Modifier.fillMaxSize()) {
            item(key = "header") { Header(shown, name) }
            item(key = "actions") {
                val playOrder = ordered?.items ?: shown.tracks
                val addToPlaylist = LocalAddToPlaylist.current
                PlayButtons(
                    onPlay = { viewModel.play(playOrder, shuffle = false) },
                    onShuffle = { viewModel.play(playOrder, shuffle = true) },
                    addLabel = stringResource(R.string.content_description_add_genre_to_playlist),
                    onAddToPlaylist = { addToPlaylist(AddRequest.Group(name, playOrder)) },
                )
            }
            val main = shown.mainAlbums
            if (main.isNotEmpty()) {
                item(key = "albumsTitle") { SectionTitle(stringResource(R.string.title_artist_albums)) }
                item(key = "albums") {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        // "Show all" only when the row has more than fit on the screen at once (§5.2)
                        val fit = ((maxWidth - 32.dp + SMALL_TILE_GAP) / (SMALL_TILE + SMALL_TILE_GAP)).toInt()
                        Column {
                            AlbumTiles(main, onOpenAlbum) { albumArtistText(it.album).ifEmpty { null } }
                            if (main.size > fit) {
                                TextButton(onClick = onShowAllAlbums, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp)) {
                                    Text(pluralStringResource(R.plurals.button_show_all_albums, main.size, formatCount(main.size)))
                                }
                            }
                        }
                    }
                }
            }
            val alsoOn = shown.alsoOn
            if (alsoOn.isNotEmpty()) {
                item(key = "alsoOnTitle") { SectionTitle(stringResource(R.string.title_genre_also_on)) }
                item(key = "alsoOn") {
                    AlbumTiles(alsoOn, onOpenAlbum) {
                        stringResource(R.string.label_album_tracks_of_total, formatCount(it.tracks), formatCount(it.album.tracks.size))
                    }
                }
            }
            item(key = "tracksTitle") { SectionTitle(stringResource(R.string.title_artist_tracks)) }
            byPlays.take(TRACKS_SHOWN).forEachIndexed { index, track ->
                item(key = "tracks:${track.documentUri}") {
                    TrackRow(
                        track = track,
                        supporting = trackLine(track),
                        state = BrowseViewModel.stateOf(track, current),
                        navigation = navigation,
                        onClick = { viewModel.playFrom(byPlays, index) },
                    )
                }
            }
            if (byPlays.size > TRACKS_SHOWN) {
                item(key = "showAll") {
                    TextButton(onClick = onShowAllTracks, modifier = Modifier.padding(horizontal = 4.dp)) {
                        Text(pluralStringResource(R.plurals.button_show_all_tracks, byPlays.size, formatCount(byPlays.size)))
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumTiles(albums: List<GenreAlbum>, onOpenAlbum: (String) -> Unit, second: @Composable (GenreAlbum) -> String?) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(SMALL_TILE_GAP)) {
        items(albums, key = { it.album.key }) { entry -> SmallAlbumTile(entry.album, second(entry)) { onOpenAlbum(entry.album.key) } }
    }
}

@Composable
private fun Header(genre: Genre, name: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        GenrePicture(genre, 136.dp)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            Text(
                name,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(genreCounts(genre), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A genre's name as shown: "No genre" from the resources. */
@Composable
fun genreName(genre: Genre): String = if (genre.isNone) stringResource(R.string.label_no_genre) else genre.name

/** "12 albums, 140 tracks" (every album with one of its tracks); "No genre": the tracks only (SPEC-genres §4.3, §4.4). */
@Composable
fun genreCounts(genre: Genre): String {
    val tracks = pluralStringResource(R.plurals.label_track_count, genre.tracks.size, formatCount(genre.tracks.size))
    if (genre.isNone) return tracks
    val albums = genre.albums.size
    return if (albums == 0) tracks else listOf(pluralStringResource(R.plurals.label_album_count, albums, formatCount(albums)), tracks).joinToString(", ")
}

/**
 * A genre's picture (SPEC-genres §4.3): the covers of the four albums with the most of its tracks, as a playlist's
 * mosaic; the placeholder with the genres icon without any; "No genre" its own tile with `label_off`.
 */
@Composable
fun GenrePicture(genre: Genre, size: Dp) {
    val covers = genre.coverTracks
    Box(Modifier.size(size).clip(pictureShape(size))) {
        when {
            genre.isNone -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_label_off), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(size * 0.43f))
            }
            covers.isNotEmpty() -> CoverMosaic(covers, size)
            else -> PicturePlaceholder(R.drawable.ic_genres, size)
        }
    }
}

/** A genre's tracks, all of them, with the Tracks view's sort (SPEC-genres §5.4 "Show all"). */
@Composable
fun GenreTracksScreen(viewModel: BrowseViewModel, key: String, navigation: TrackNavigation, onBack: () -> Unit) {
    val genre by remember(key) { viewModel.genre(key) }.collectAsStateWithLifecycle(null)
    val tracks by remember(key) { viewModel.genreTracks(key) }.collectAsStateWithLifecycle(null)
    val state = rememberLazyListState()
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(genre?.let { genreName(it) }.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { TooltipIconButton(R.drawable.ic_arrow_back, stringResource(R.string.content_description_back), onBack) },
        )
        tracks?.let { TrackList(viewModel, it, state, navigation) }
    }
}

/** The albums a genre has at least half of, with the Albums view's sort (SPEC-genres §5.2 "Show all"). */
@Composable
fun GenreAlbumsScreen(viewModel: BrowseViewModel, key: String, onBack: () -> Unit, onOpenAlbum: (String) -> Unit) {
    val genre by remember(key) { viewModel.genre(key) }.collectAsStateWithLifecycle(null)
    val albums by remember(key) { viewModel.genreAlbums(key) }.collectAsStateWithLifecycle(null)
    val state = rememberLazyGridState()
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(genre?.let { genreName(it) }.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { TooltipIconButton(R.drawable.ic_arrow_back, stringResource(R.string.content_description_back), onBack) },
        )
        albums?.let { AlbumGrid(viewModel, it, state, onOpenAlbum) }
    }
}
