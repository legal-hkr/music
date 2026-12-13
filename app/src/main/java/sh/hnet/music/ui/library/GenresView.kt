@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.music.ui.library

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import sh.hnet.music.R
import sh.hnet.music.library.Genre
import sh.hnet.music.library.GenreSort
import sh.hnet.music.library.SectionRow
import sh.hnet.music.ui.components.EmptyState
import sh.hnet.music.ui.components.FastScroller
import sh.hnet.music.ui.components.LocalBottomOverlay
import sh.hnet.music.ui.components.MenuItem
import sh.hnet.music.ui.components.SortChip
import sh.hnet.music.ui.components.TooltipIconButton
import sh.hnet.music.ui.components.formatCount

fun GenreSort.label(): Int = when (this) {
    GenreSort.NAME -> R.string.label_sort_name
    GenreSort.TRACK_COUNT -> R.string.label_sort_track_count
    GenreSort.MOST_PLAYED -> R.string.label_sort_most_played
}

/** The key of the "No genre" row: no genre's key (lower-case name) nor a header's can equal it. */
private const val NO_GENRE_KEY = "\u0002no-genre"

/**
 * The fifth Library view (SPEC-genres §4): count and sort chip, the genres (letter headers by name only), "No genre"
 * last whatever the sort; one sentence when no track has a genre.
 */
@Composable
fun GenresView(viewModel: BrowseViewModel, state: LazyListState, onOpenGenre: (String) -> Unit) {
    val genres by viewModel.genres.collectAsStateWithLifecycle()
    val sort by viewModel.genreSort.collectAsStateWithLifecycle()
    val (sorted, none) = genres ?: return
    if (sorted.items.isEmpty()) {
        EmptyState(R.drawable.ic_genres, stringResource(R.string.msg_no_genres))
        return
    }
    // "No genre" after the last section: no header of its own, no bubble while the thumb is on it
    val labels = scrollerLabels(sorted.rows) + if (none != null) listOf("") else emptyList()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 24.dp + LocalBottomOverlay.current), modifier = Modifier.fillMaxSize()) {
            item(key = LIST_HEADER_KEY, contentType = "header") {
                ListHeader(
                    pluralStringResource(R.plurals.label_genre_count, sorted.items.size, formatCount(sorted.items.size)),
                    Modifier.padding(horizontal = 16.dp),
                ) {
                    SortChip(GenreSort.entries, sort, { stringResource(it.label()) }, viewModel::setGenreSort)
                }
            }
            items(
                sorted.rows,
                key = { row -> if (row is SectionRow.Item) row.item.key else (row as SectionRow.Header).key() },
                contentType = { row -> if (row is SectionRow.Item) "genre" else "section" },
            ) { row ->
                when (row) {
                    is SectionRow.Header -> SectionHeader(row.label, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp))
                    is SectionRow.Item -> GenreRow(row.item, viewModel) { onOpenGenre(row.item.key) }
                }
            }
            if (none != null) item(key = NO_GENRE_KEY, contentType = "genre") { GenreRow(none, viewModel) { onOpenGenre(none.key) } }
        }
        FastScroller(state, labels, firstItem = 1, modifier = Modifier.align(Alignment.TopEnd), snapToSections = sorted.headers)
    }
}

/** A genre's row (§4.3): mosaic, name, counts, and the menu acting on its tracks in their "Show all" order (§4.5). */
@Composable
fun GenreRow(genre: Genre, viewModel: BrowseViewModel, onClick: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    val name = genreName(genre)
    ListItem(
        colors = ListItemDefaults.colors(
            containerColor = if (menuOpen) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
        ),
        onClick = onClick,
        leadingContent = { GenrePicture(genre, 56.dp) },
        supportingContent = { Text(genreCounts(genre), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            Box {
                TooltipIconButton(R.drawable.ic_more_vert, stringResource(R.string.content_description_more_for, name), { menuOpen = true })
                GenreMenu(menuOpen, genre, name, viewModel) { menuOpen = false }
            }
        },
    ) {
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Play, Shuffle | Add to queue, Add to playlist (SPEC-genres §4.5, owner's choice). */
@Composable
private fun GenreMenu(expanded: Boolean, genre: Genre, name: String, viewModel: BrowseViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val addedToQueue = stringResource(R.string.msg_added_to_queue)
    val addToPlaylist = LocalAddToPlaylist.current
    DropdownMenuPopup(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, 2)) {
            MenuItem(stringResource(R.string.menu_play), R.drawable.ic_play_arrow, 0, 2) { onDismiss(); viewModel.withGenreOrder(genre) { viewModel.play(it, shuffle = false) } }
            MenuItem(stringResource(R.string.menu_shuffle), R.drawable.ic_shuffle, 1, 2) { onDismiss(); viewModel.withGenreOrder(genre) { viewModel.play(it, shuffle = true) } }
        }
        Spacer(Modifier.height(MenuDefaults.GroupSpacing))
        DropdownMenuGroup(shapes = MenuDefaults.groupShape(1, 2)) {
            MenuItem(stringResource(R.string.menu_add_to_queue), R.drawable.ic_queue_music, 0, 2) {
                onDismiss(); viewModel.withGenreOrder(genre, viewModel::addToQueue); Toast.makeText(context, addedToQueue, Toast.LENGTH_SHORT).show()
            }
            MenuItem(stringResource(R.string.menu_add_to_playlist), R.drawable.ic_playlist_add, 1, 2) {
                onDismiss(); viewModel.withGenreOrder(genre) { addToPlaylist(AddRequest.Group(name, it)) }
            }
        }
    }
}
