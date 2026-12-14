@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package sh.hnet.music.ui.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filter
import sh.hnet.music.R
import sh.hnet.music.library.Album
import sh.hnet.music.library.AlbumSort
import sh.hnet.music.library.SectionRow
import sh.hnet.music.library.Sorted
import sh.hnet.music.ui.components.Cover
import sh.hnet.music.ui.components.EmptyState
import sh.hnet.music.ui.components.FastScroller
import sh.hnet.music.ui.components.FilterToggleChip
import sh.hnet.music.ui.components.LocalBottomOverlay
import sh.hnet.music.ui.components.SortChip
import sh.hnet.music.ui.components.TrackNavigation
import sh.hnet.music.ui.components.formatCount
import sh.hnet.music.ui.settings.LibrarySummary

/** The library's views; an unselected one keeps its outlined icon, as the navigation bar's destinations (the owner, 1 Dec 2026; decisions-m3 item 8). */
enum class LibraryView(val label: Int, val icon: Int, val selectedIcon: Int) {
    // The default order of the switch (owner's decision); the default start view is Albums
    PLAYLISTS(R.string.label_view_playlists, R.drawable.ic_playlist_play_outlined, R.drawable.ic_playlist_play),
    ALBUMS(R.string.label_view_albums, R.drawable.ic_album_outlined, R.drawable.ic_album),
    ARTISTS(R.string.label_view_artists, R.drawable.ic_person_outlined, R.drawable.ic_person),
    TRACKS(R.string.label_view_tracks, R.drawable.ic_music_note_outlined, R.drawable.ic_music_note),

    /** Added last (SPEC-genres §3): new installs and saved orders alike get it at the end. */
    GENRES(R.string.label_view_genres, R.drawable.ic_genres_outlined, R.drawable.ic_genres);

    companion object {
        /**
         * The views in a saved order (names joined by commas): known names in their saved order,
         * once each, then any view the saved order lacks (one added in a later version) in its
         * default place – the end. All five always stay (SPEC-settings-v2 §4.1).
         */
        fun order(saved: String?): List<LibraryView> {
            val named = saved.orEmpty().split(',').mapNotNull { name -> entries.firstOrNull { it.name == name.trim() } }.distinct()
            return named + entries.filterNot { it in named }
        }

        fun save(order: List<LibraryView>): String = order.joinToString(",") { it.name }

        /** The hidden views from their saved names (GH #11); unknown names dropped. */
        fun hidden(saved: String?): Set<LibraryView> =
            saved.orEmpty().split(',').mapNotNullTo(LinkedHashSet()) { name -> entries.firstOrNull { it.name == name.trim() } }

        /** The views the Library shows, in [order]: never none – with every one hidden, the first stays. */
        fun visible(order: List<LibraryView>, hidden: Set<LibraryView>): List<LibraryView> =
            order.filterNot { it in hidden }.ifEmpty { order.take(1) }
    }
}

/** The Library destination: the view switch in the top bar and the chosen view (SPEC §3.2). */
@Composable
fun LibraryScreen(
    viewModel: BrowseViewModel,
    summary: LibrarySummary,
    navigation: TrackNavigation,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onFolderPicked: (Uri) -> Unit,
    onSeeSkippedFiles: () -> Unit,
    snackbars: SnackbarHostState,
    /** Outlives this screen, for snackbars whose Undo must survive leaving it. */
    messageScope: CoroutineScope,
    onOpenPlaylist: (Long) -> Unit,
    onOpenGenre: (String) -> Unit,
) {
    val hasTracks by viewModel.hasTracks.collectAsStateWithLifecycle()
    // Switching views is a step in history: Back returns to the previous view
    val current by viewModel.view.collectAsStateWithLifecycle()
    // The shown views only; the switch stays even with one of them (owner: it says what is shown)
    val order by viewModel.visibleViews.collectAsStateWithLifecycle()
    val albumsGrid = rememberLazyGridState()
    val artistsList = rememberLazyListState()
    val tracksList = rememberLazyListState()
    val playlistsList = rememberLazyListState()
    val genresList = rememberLazyListState()

    BackHandler(enabled = current != null && viewModel.viewHistory.isNotEmpty()) { viewModel.previousView() }
    val view = current

    when {
        hasTracks == null || view == null -> Unit
        // SPEC §12: no folder; folders being read; folders with nothing playable
        hasTracks == false && summary.folders == 0 -> {
            val playlists by viewModel.playlists.collectAsStateWithLifecycle()
            NoFoldersState(playlists.orEmpty().count { it.missing > 0 }, onFolderPicked)
        }
        // Not in SPEC: every folder with tracks lost access, so "nothing playable" would be untrue
        hasTracks == false && summary.unavailable > 0 -> LostAccessState(onSeeSkippedFiles)
        hasTracks == false && summary.scanning > 0 -> EmptyState(R.drawable.ic_library_music, stringResource(R.string.msg_library_filling), Modifier.statusBarsPadding())
        hasTracks == false -> NothingPlayableState(onSeeSkippedFiles)
        else -> Column(Modifier.fillMaxSize()) {
            // The views side by side (owner, 13.12.2026): swiped between, and a tap in the switch slides there too,
            // through the views between – as M3's tabs; in the user's order of the shown views, no wrapping
            // Not saved with the screen: the model's view is the truth (a restore, a view hidden or reordered
            // meanwhile, a new process on its start view); a page saved by the screen would override it
            val pager = remember { PagerState(order.indexOf(view).coerceAtLeast(0)) { order.size } }
            val pagerSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
            val orderNow by rememberUpdatedState(order)
            var lastOrder by remember { mutableStateOf(order) }
            // The model leads: a tap, Back, a view hidden or reordered in Settings
            LaunchedEffect(view, order) {
                val newOrder = order != lastOrder
                lastOrder = order
                val target = order.indexOf(view)
                if (target < 0 || target >= pager.pageCount) return@LaunchedEffect
                // A new order of views jumps (the page under the view changed places); a new view slides. A fling still
                // settling holds the pager at user-input priority and would cancel the slide, then report its own page:
                // it is stopped first, so a tap or Back during a fling isn't lost (its offset isn't 0, so it reports nothing)
                if (newOrder) {
                    pager.stopScroll(MutatePriority.UserInput)
                    pager.scrollToPage(target)
                } else if (pager.currentPage != target || pager.currentPageOffsetFraction != 0f) {
                    pager.stopScroll(MutatePriority.UserInput)
                    pager.animateScrollToPage(target, animationSpec = pagerSpec)
                }
            }
            // A swipe coming to rest on a view makes it the model's (a step in its history) – only at a true rest:
            // settledPage also moves between a drag and its fling, or when a slide is cut short by a tap or Back
            LaunchedEffect(pager) {
                snapshotFlow { pager.isScrollInProgress }.filter { !it }.collect {
                    if (pager.currentPageOffsetFraction == 0f) {
                        orderNow.getOrNull(pager.currentPage)?.let { if (it != viewModel.view.value) viewModel.showView(it) }
                    }
                }
            }
            // The switch follows the page a swipe or a slide is heading for
            LibraryViewSwitch(order, order.getOrNull(pager.targetPage) ?: view, viewModel::showView, Modifier.statusBarsPadding())
            HorizontalPager(state = pager, key = { order.getOrNull(it) ?: it }, modifier = Modifier.fillMaxSize()) { page ->
                when (order.getOrElse(page) { view }) {
                    LibraryView.ALBUMS -> AlbumsView(viewModel, albumsGrid, onOpenAlbum)
                    LibraryView.ARTISTS -> ArtistsView(viewModel, artistsList, onOpenArtist)
                    LibraryView.TRACKS -> {
                        val tracks by viewModel.tracks.collectAsStateWithLifecycle()
                        tracks?.let { TrackList(viewModel, it, tracksList, navigation, headers = true) }
                    }
                    LibraryView.PLAYLISTS -> PlaylistsView(viewModel, playlistsList, snackbars, messageScope, onOpenPlaylist)
                    LibraryView.GENRES -> GenresView(viewModel, genresList, onOpenGenre)
                }
            }
        }
    }
}

/**
 * The view switch (SPEC-playlists §3.2): connected toggle buttons, an icon on each, the label only on
 * the selected one, which takes the remaining width; switching animates the widths. In the user's
 * order (Settings › Library views, which also shows it as a preview).
 */
@Composable
fun LibraryViewSwitch(views: List<LibraryView>, selected: LibraryView, onSelect: (LibraryView) -> Unit, modifier: Modifier = Modifier) {
    val groupLabel = stringResource(R.string.content_description_library_view)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val gap = ButtonGroupDefaults.ConnectedSpaceBetween
        // 48 dp since the fifth view (SPEC-genres §3: at 56 the selected one had no room for its label on a 360 dp phone)
        val compact = 48.dp
        val wide = maxWidth - (compact + gap) * (views.size - 1)
        val widthSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Dp>()
        Row(
            modifier = Modifier.selectableGroup().semantics { contentDescription = groupLabel },
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            views.forEachIndexed { index, item ->
                val isSelected = item == selected
                val label = stringResource(item.label)
                val width by animateDpAsState(if (isSelected) wide else compact, widthSpec, label = "viewWidth")
                TooltipBox(
                    positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
                    tooltip = { PlainTooltip { Text(label) } },
                    state = rememberTooltipState(),
                ) {
                    ToggleButton(
                        checked = isSelected,
                        onCheckedChange = { if (it) onSelect(item) },
                        shapes = when {
                            // One view shown: a lone toggle button as M3 draws it (round; a rounded square when checked – M3's
                            // own behaviour, kept by the owner)
                            views.size == 1 -> ToggleButtonDefaults.shapesFor(ButtonDefaults.MinHeight)
                            index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            index == views.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        // Selected: secondary container, fully round; the shape morph is the toggle's own
                        colors = ToggleButtonDefaults.colors(
                            checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .width(width)
                            .heightIn(min = 40.dp)
                            .semantics {
                                role = Role.RadioButton
                                contentDescription = label
                            },
                    ) {
                        Icon(painterResource(if (isSelected) item.selectedIcon else item.icon), contentDescription = null, modifier = Modifier.size(20.dp))
                        if (isSelected) {
                            Spacer(Modifier.width(8.dp))
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumsView(viewModel: BrowseViewModel, state: LazyGridState, onOpenAlbum: (String) -> Unit) {
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    AlbumGrid(viewModel, albums ?: return, state, onOpenAlbum)
}

/** Albums with count, sort chip and fast scroller: the Albums view and a genre's "Show all" page (no section headers there). */
@Composable
fun AlbumGrid(viewModel: BrowseViewModel, sorted: Sorted<Album>, state: LazyGridState, onOpenAlbum: (String) -> Unit) {
    val sort by viewModel.albumSort.collectAsStateWithLifecycle()
    val list = sorted.items
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(160.dp),
            state = state,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp + LocalBottomOverlay.current),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = LIST_HEADER_KEY, span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                // Without section headers the first tiles keep the gap a header would have given them
                ListHeader(
                    pluralStringResource(R.plurals.label_album_count, list.size, formatCount(list.size)),
                    if (sorted.headers) Modifier else Modifier.padding(bottom = 8.dp),
                ) {
                    SortChip(AlbumSort.entries, sort, { stringResource(it.label()) }, viewModel::setAlbumSort)
                }
            }
            // A section header takes a whole row; the gaps are the tiles' own 16 dp below, so a header
            // sits 16 dp under the group before it and 8 dp over its own, as in the lists
            gridItems(
                sorted.rows,
                key = { row -> if (row is SectionRow.Item) row.item.key else (row as SectionRow.Header).key() },
                span = { row -> GridItemSpan(if (row is SectionRow.Header) maxLineSpan else 1) },
                contentType = { row -> if (row is SectionRow.Item) "album" else "section" },
            ) { row ->
                when (row) {
                    is SectionRow.Header -> SectionHeader(
                        row.label,
                        Modifier.animateItem().padding(top = if (row.start == 0) 16.dp else 0.dp, bottom = 8.dp),
                    )
                    is SectionRow.Item -> AlbumTile(row.item, Modifier.animateItem().padding(bottom = 16.dp)) { onOpenAlbum(row.item.key) }
                }
            }
        }
        FastScroller(state, scrollerLabels(sorted.rows), firstItem = 1, modifier = Modifier.align(Alignment.TopEnd), snapToSections = sorted.headers)
    }
}

@Composable
private fun ArtistsView(viewModel: BrowseViewModel, state: LazyListState, onOpenArtist: (String) -> Unit) {
    val artists by viewModel.artists.collectAsStateWithLifecycle()
    val withAlbumsOnly by viewModel.artistsWithAlbumsOnly.collectAsStateWithLifecycle()
    val sorted = artists ?: return
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 24.dp + LocalBottomOverlay.current), modifier = Modifier.fillMaxSize()) {
            item(key = LIST_HEADER_KEY, contentType = "header") {
                ListHeader(
                    pluralStringResource(R.plurals.label_artist_count, sorted.items.size, formatCount(sorted.items.size)),
                    Modifier.padding(horizontal = 16.dp),
                ) {
                    // All artists: off by default, showing album artists only (the stored setting, inverted)
                    FilterToggleChip(stringResource(R.string.label_filter_all_artists), !withAlbumsOnly) {
                        viewModel.setArtistsWithAlbumsOnly(!withAlbumsOnly)
                    }
                }
            }
            items(
                sorted.rows,
                key = { row -> if (row is SectionRow.Item) row.item.key else (row as SectionRow.Header).key() },
                contentType = { row -> if (row is SectionRow.Item) "artist" else "section" },
            ) { row ->
                when (row) {
                    is SectionRow.Header -> SectionHeader(row.label, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp))
                    is SectionRow.Item -> ArtistRow(row.item) { onOpenArtist(row.item.name) }
                }
            }
        }
        FastScroller(state, scrollerLabels(sorted.rows), firstItem = 1, modifier = Modifier.align(Alignment.TopEnd), snapToSections = true)
    }
}

fun AlbumSort.label(): Int = when (this) {
    AlbumSort.ALBUM_ARTIST -> R.string.label_sort_album_artist
    AlbumSort.TITLE -> R.string.label_sort_title
    AlbumSort.YEAR -> R.string.label_sort_year
    AlbumSort.RECENTLY_ADDED -> R.string.label_sort_recently_added
}

@Composable
private fun AlbumTile(album: Album, modifier: Modifier, onClick: () -> Unit) {
    val artist = albumArtistText(album)
    val description = stringResource(R.string.content_description_album, album.title, artist)
    Column(
        modifier
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description },
    ) {
        Cover(album.coverTrack, RoundedCornerShape(12.dp), Modifier.fillMaxWidth().aspectRatio(1f))
        Spacer(Modifier.height(8.dp))
        Text(album.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (artist.isNotEmpty()) {
            Text(artist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The album artists joined, or "Various artists" for a compilation without them (SPEC §4.1). */
@Composable
fun albumArtistText(album: Album): String =
    if (album.isVarious) stringResource(R.string.label_various_artists) else album.shownArtists.joinToString(", ")
