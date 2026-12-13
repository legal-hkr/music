@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.music.ui.player

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.text.htmlEncode
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sh.hnet.music.R
import sh.hnet.music.data.LibraryTrack
import sh.hnet.music.playback.PlayerConnection
import sh.hnet.music.playback.QueueItem
import sh.hnet.music.playback.QueueSnapshot
import sh.hnet.music.ui.components.Cover
import sh.hnet.music.ui.components.DestructiveButton
import sh.hnet.music.ui.components.PlayingIndicator
import sh.hnet.music.ui.components.dragHandle
import sh.hnet.music.ui.components.durationText
import sh.hnet.music.ui.components.rememberReorderState
import sh.hnet.music.ui.components.reorderableItem

/** A row of the sheet: a queue item with a key that stays with it while rows move. */
private data class Row(val key: String, val item: QueueItem)

/** Keys unique even when a track is queued twice. */
private fun rowsOf(queue: QueueSnapshot): List<Row> {
    val seen = HashMap<String, Int>()
    return queue.items.map { item ->
        val n = seen.merge(item.mediaId, 1, Int::plus)!!
        Row("${item.mediaId}#$n", item)
    }
}

/**
 * The queue over now playing (SPEC §10), the whole of it in play order: one list with the current track as a
 * pointer, as a Winamp playlist (owner, 13.12.2026, GH #10) – every row, played, current or to come, moves by
 * drag anywhere, above the current track too (not while shuffled, when the order shown is the shuffle's), and
 * goes by a swipe with Undo – the current one too, which moves on as Next. Rows above the current track are
 * muted: played in this pass (tap plays one again). The sheet opens on the current track. Clear keeps the
 * current track, with Undo. Repeat one lists the current track only.
 */
@Composable
fun QueueSheet(
    queue: QueueSnapshot,
    shuffle: Boolean,
    /** Repeat one: only the current track is listed (it is the whole queue until switched off). */
    repeatMode: Int,
    isPlaying: Boolean,
    tracks: Map<String, LibraryTrack>,
    player: PlayerConnection,
    onDismiss: () -> Unit,
    /** The whole queue from its top, in the order the sheet shows it (owner, GH #10: as a .pls of Winamp's list). */
    onSaveAsPlaylist: (List<LibraryTrack>) -> Unit,
) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    // Played tracks are listed above the current one, which the sheet opens on (owner's decision)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = if (repeatMode == Player.REPEAT_MODE_ONE) 0 else queue.current.coerceAtLeast(0))
    // By key, not position: while a row is dragged the positions change but the current track doesn't
    val currentKey = remember(queue) { rowsOf(queue).getOrNull(queue.current)?.key }

    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    // The whole queue in play order: played tracks, the current one, what follows; playedCount is the
    // current track's place as the player last said it (the sheet scrolls there). Every row moves
    // anywhere; drag is off while shuffled, so a row's position is the player's index.
    val rows = remember { mutableStateListOf<Row>() }
    var playedCount by remember { mutableIntStateOf(0) }
    var dragFrom by remember { mutableIntStateOf(-1) }
    var pendingOrder by remember { mutableStateOf<List<String>?>(null) }
    var pendingSince by remember { mutableLongStateOf(0L) }
    var roomKept by remember { mutableStateOf(0.dp) }
    var headerMin by remember { mutableIntStateOf(0) }
    val reorder = rememberReorderState(
        listState = listState,
        // Every row passes every row (the list's other items – Clear, the room at the end – never)
        canMove = { key -> rows.any { it.key == key } },
        onStart = { key -> dragFrom = rows.indexOfFirst { it.key == key } },
        onMove = { from, to ->
            val a = rows.indexOfFirst { it.key == from }
            val b = rows.indexOfFirst { it.key == to }
            if (a >= 0 && b >= 0) rows.add(b, rows.removeAt(a))
        },
        onDrop = { key ->
            val to = rows.indexOfFirst { it.key == key }
            if (dragFrom >= 0 && to >= 0 && dragFrom != to) {
                // The rows stay as dropped until the player's queue says the same (or a moment has passed): rebuilt
                // from the queue before the move, they would flick back to the old order and then jump to the new
                pendingOrder = rows.map { it.key }
                pendingSince = SystemClock.uptimeMillis()
                player.move(dragFrom, to)
            }
            dragFrom = -1
        },
    )
    // The current track the sheet last scrolled to, by key: rows moved past it (or it moved) mustn't glide the list
    var shownCurrent by remember { mutableStateOf<String?>(null) }
    // The player leads, except while a row is being dragged or a drop waits for the player to take it
    LaunchedEffect(queue, repeatMode, reorder.draggedKey) {
        if (reorder.draggedKey == null) {
            val all = rowsOf(queue)
            val waiting = pendingOrder
            if (waiting != null) {
                // The matching queue restarts this effect sooner; past the wait the queue leads whatever it says
                val left = PENDING_MS - (SystemClock.uptimeMillis() - pendingSince)
                if (all.map { it.key } != waiting && left > 0) delay(left)
                pendingOrder = null
            }
            val currentBefore = shownCurrent
            val current = queue.current.coerceAtLeast(0)
            rows.clear()
            if (repeatMode == Player.REPEAT_MODE_ONE) {
                // Repeat one: the current track is all that plays; the rest comes back when it's off
                rows.addAll(all.drop(current).take(1))
                playedCount = 0
            } else {
                rows.addAll(all)
                playedCount = current
            }
            // A new current track (Next, the end of one, a played one tapped, the current one removed) comes to the top
            val currentNow = rows.getOrNull(playedCount)?.key
            if (currentNow != currentBefore) {
                shownCurrent = currentNow
                // After the next frame, when the room at the list's end is laid out too. On opening
                // the sheet is placed there at once; a later change of track glides there
                withFrameNanos { }
                if (currentBefore == null) listState.scrollToItem(playedCount) else listState.glideToItem(playedCount)
            }
        }
    }
    val removedText = stringResource(R.string.msg_removed_from_queue)
    val undo = stringResource(R.string.button_undo)
    val clearedText = stringResource(R.string.msg_queue_cleared)
    /** Clear queue: at once, with Undo (owner's decision, as ComfyChair), which brings it back exactly. */
    fun clearWithUndo() {
        player.clearAroundCurrent()
        scope.launch {
            snackbars.currentSnackbarData?.dismiss()
            if (snackbars.showSnackbar(clearedText, actionLabel = undo, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                player.undoClear()
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth()) {
                // Never lower while the sheet is open: a drop that changes the tracks left changes the summary, and
                // the button beside it wrapping under it (or back) moved the whole list under the finger
                Header(
                    queue, repeatMode, tracks,
                    Modifier
                        .heightIn(min = with(LocalDensity.current) { headerMin.toDp() })
                        .onSizeChanged { if (it.height > headerMin) headerMin = it.height },
                ) {
                    onSaveAsPlaylist(queue.items.mapNotNull { tracks[it.mediaId] })
                }
                // The list fills the sheet, and with played tracks above the current one it ends in
                // enough room for the current track to scroll to the top: the sheet opens halfway and
                // shows the list's top, so the current track must be able to stand there however few
                // tracks follow it. Rows are at least ROW_MIN tall, so the estimate of what follows
                // errs on the small side and the room on the large one.
                BoxWithConstraints(Modifier.fillMaxSize()) {
                val following = rows.size - playedCount
                val needed = if (playedCount == 0) 0.dp else (maxHeight - ROW_MIN * following - CLEAR_MIN).coerceAtLeast(0.dp)
                // Only grows while the sheet is open: shrinking under a list scrolled to its end (a row dropped above
                // the current track, one removed) would pull the whole list down
                val room = maxOf(roomKept, needed)
                SideEffect { roomKept = room }
                LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
                    // Where the current track stands now, while a drag moves rows past it too
                    val currentPosition = rows.indexOfFirst { it.key == currentKey }
                    val entry: @Composable LazyItemScope.(Int, Row) -> Unit = { position, row ->
                        val isCurrent = row.key == currentKey
                        // Above the current track: played in this pass (a row dragged below it is to come again)
                        val played = position < currentPosition
                        // Nothing to move with one row (Repeat one lists one); the only track isn't swiped away – the
                        // sheet would close with its Undo (Clear empties a queue)
                        val movable = !shuffle && rows.size > 1
                        val removable = rows.size > 1
                        val track = tracks[row.item.mediaId]
                        val title = track?.displayTitle ?: row.item.title.orEmpty()
                        val rowModifier = Modifier
                            .then(if (reorder.isLifted(row.key)) Modifier else Modifier.animateItem())
                            // Lifted, the current row's shadow takes its inset, rounded card – not the full row's rectangle
                            .reorderableItem(reorder, row.key, liftedShape = if (isCurrent) CURRENT_ROW_SHAPE else RectangleShape)
                        val content: @Composable () -> Unit = {
                            QueueRow(
                                row = row,
                                track = track,
                                isCurrent = isCurrent,
                                isPlaying = isPlaying,
                                played = played,
                                reorderable = movable,
                                onClick = { player.jumpTo(row.item.index) },
                                onMoveUp = if (movable && position > 0) ({ player.move(row.item.index, row.item.index - 1) }) else null,
                                onMoveDown = if (movable && position < rows.lastIndex) ({ player.move(row.item.index, row.item.index + 1) }) else null,
                                onRemove = if (removable) ({ removeWithUndo(player, row.item.index, track, title, removedText, undo, snackbars, scope) { sheetState.expand() } }) else null,
                                handleModifier = Modifier.dragHandle(reorder, row.key),
                            )
                        }
                        Box(rowModifier) {
                            // One structure for every row, swiping only switched off: replacing the
                            // row's content when a drag starts would drop the drag's own gesture
                            val swipeable = removable && reorder.draggedKey == null
                            val dismiss = rememberSwipeToDismissBoxState()
                            LaunchedEffect(dismiss.currentValue) {
                                if (dismiss.currentValue == SwipeToDismissBoxValue.EndToStart) {
                                    removeWithUndo(player, row.item.index, track, title, removedText, undo, snackbars, scope) { sheetState.expand() }
                                    // The state is saved per row key: left as dismissed, a row put back
                                    // by Undo (same key) would remove itself again at once. Last, as
                                    // the change restarts this effect.
                                    dismiss.snapTo(SwipeToDismissBoxValue.Settled)
                                }
                            }
                            SwipeToDismissBox(
                                state = dismiss,
                                enableDismissFromStartToEnd = false,
                                // The current track too: it moves on, as Next (owner)
                                enableDismissFromEndToStart = swipeable,
                                backgroundContent = {
                                    // Only while swiping; behind the current row, inset and rounded as it is
                                    if (dismiss.dismissDirection == SwipeToDismissBoxValue.EndToStart) Box(
                                        Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = if (isCurrent) 8.dp else 0.dp)
                                            .background(MaterialTheme.colorScheme.errorContainer, if (isCurrent) RoundedCornerShape(20.dp) else RectangleShape)
                                            .padding(end = 24.dp),
                                        contentAlignment = Alignment.CenterEnd,
                                    ) {
                                        Icon(painterResource(R.drawable.ic_delete), contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                                    }
                                },
                            ) { content() }
                        }
                    }
                    // The current track scrolls with the list (owner's decision; the sheet opens on it)
                    itemsIndexed(rows.toList(), key = { _, row -> row.key }) { position, row -> entry(position, row) }
                    if (rows.size > 1) {
                        item(key = "clear") {
                            DestructiveButton(
                                stringResource(R.string.button_clear_queue),
                                R.drawable.ic_clear_all,
                                { clearWithUndo() },
                                Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                            )
                        }
                    }
                    if (room > 0.dp) item(key = "room") { Spacer(Modifier.height(room)) }
                }
                }
            }
            SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter)) { data ->
                Snackbar(data, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.padding(horizontal = 12.dp))
            }
        }
    }

}

/**
 * Glides the row to the list's top. Not animateScrollToItem: while that runs the list leaves its
 * item animator out of every layout (Compose 1.12), so the rows' remembered places go stale, and the
 * next scroll "corrects" them with placement animations – rows trailing behind and covering others.
 * A plain animated scroll keeps the animator informed.
 */
private suspend fun LazyListState.glideToItem(index: Int) {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
    if (item == null) scrollToItem(index) else animateScrollBy(item.offset.toFloat())
}

/** Removes at once and offers Undo, which puts the track back where it was. */
private fun removeWithUndo(
    player: PlayerConnection,
    index: Int,
    track: LibraryTrack?,
    title: String,
    template: String,
    undo: String,
    snackbars: SnackbarHostState,
    scope: CoroutineScope,
    /** Brings the sheet's bottom, where the snackbar shows, onto the screen. */
    reveal: suspend () -> Unit,
) {
    if (!player.remove(index)) return
    scope.launch {
        snackbars.currentSnackbarData?.dismiss()
        reveal()
        val message = AnnotatedString.fromHtml(template.format(title.htmlEncode())).text
        // A track no longer in the library can't be queued again, so it gets no Undo
        val result = snackbars.showSnackbar(message, actionLabel = track?.let { undo }, duration = SnackbarDuration.Short)
        if (result == SnackbarResult.ActionPerformed && track != null) player.insert(index, track)
    }
}

@Composable
private fun Header(queue: QueueSnapshot, repeatMode: Int, tracks: Map<String, LibraryTrack>, modifier: Modifier = Modifier, onSaveAsPlaylist: () -> Unit) {
    val following = if (queue.current < 0) emptyList() else queue.items.drop(queue.current + 1)
    // The button sits beside the title, or under it when the two don't fit (Polish at 1.3)
    FlowRow(
        modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
    Column {
        Text(stringResource(R.string.title_queue), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        val summary = if (repeatMode == Player.REPEAT_MODE_ONE) {
            stringResource(R.string.label_queue_repeat_one)
        } else if (following.isEmpty()) {
            stringResource(R.string.label_queue_none_remaining)
        } else {
            val duration = following.sumOf { tracks[it.mediaId]?.durationMs ?: 0L }
            pluralStringResource(R.plurals.label_queue_remaining, following.size, following.size, durationText(duration))
        }
        Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (queue.items.isNotEmpty()) {
        // "Save" alone (owner): the longer label wrapped under the summary whenever its length changed; the icon
        // says where to, TalkBack hears the whole of it
        val saveDescription = stringResource(R.string.title_save_as_playlist)
        FilledTonalButton(
            onClick = onSaveAsPlaylist,
            contentPadding = ButtonDefaults.SmallContentPadding,
            modifier = Modifier.heightIn(min = 40.dp).semantics { contentDescription = saveDescription },
        ) {
            Icon(painterResource(R.drawable.ic_playlist_add), contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.button_save), modifier = Modifier.padding(start = 8.dp))
        }
    }
    }
}

@Composable
private fun QueueRow(
    row: Row,
    track: LibraryTrack?,
    isCurrent: Boolean,
    /** The player is playing (the current row's bars move) or paused (they stand). */
    isPlaying: Boolean,
    /** Above the current track: its text muted (played in this pass; tap plays it again). */
    played: Boolean,
    reorderable: Boolean,
    onClick: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    /** The row's own modifier (only the handle drags – owner's decision). */
    modifier: Modifier = Modifier,
    /** The handle's drag. */
    handleModifier: Modifier = Modifier,
) {
    val title = track?.displayTitle ?: row.item.title.orEmpty()
    val artists = track?.artists?.joinToString(", ") ?: row.item.artists.orEmpty()
    val upLabel = stringResource(R.string.label_move_up)
    val downLabel = stringResource(R.string.label_move_down)
    val removeLabel = stringResource(R.string.label_remove_from_queue)
    val reorderLabel = stringResource(R.string.content_description_reorder, title)
    // Played rows on the sheet's own background, only their text muted – title and artists in outline, the role a
    // step further from the text's than onSurfaceVariant (owner: that one was hardly told from the rest)
    val container = if (isCurrent) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
    val content = when {
        isCurrent -> MaterialTheme.colorScheme.onSecondaryContainer
        played -> MaterialTheme.colorScheme.outline
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        color = container,
        contentColor = content,
        shape = if (isCurrent) RoundedCornerShape(20.dp) else RoundedCornerShape(0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (isCurrent) 8.dp else 0.dp)
            .then(modifier)
            .semantics {
                customActions = listOfNotNull(
                    onMoveUp?.let { CustomAccessibilityAction(upLabel) { it(); true } },
                    onMoveDown?.let { CustomAccessibilityAction(downLabel) { it(); true } },
                    onRemove?.let { CustomAccessibilityAction(removeLabel) { it(); true } },
                )
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable(onClick = onClick)
                .heightIn(min = 64.dp)
                .padding(start = if (isCurrent) 8.dp else 16.dp, end = if (isCurrent) 0.dp else 4.dp),
        ) {
            if (isCurrent) {
                Box(
                    Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    PlayingIndicator(isPlaying, MaterialTheme.colorScheme.onPrimaryContainer)
                }
            } else {
                Cover(track, RoundedCornerShape(12.dp), Modifier.size(40.dp))
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (artists.isNotEmpty()) {
                    Text(
                        artists,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isCurrent || played) content else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (reorderable) {
                Box(
                    Modifier
                        // The current row is inset 8 dp: its handle stands where the others' do
                        .offset(x = if (isCurrent) 4.dp else 0.dp)
                        .size(48.dp)
                        .then(handleModifier)
                        .semantics { contentDescription = reorderLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_drag_indicator), contentDescription = null)
                }
            }
        }
    }
}

/** The current row's card within its full-width slot: inset 8 dp at each side, 20 dp corners (QueueRow). */
private val CURRENT_ROW_SHAPE = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val inset = 8.dp.toPx()
        Outline.Rounded(RoundRect(inset, 0f, size.width - inset, size.height, CornerRadius(20.dp.toPx())))
    }
}

/** How long dropped rows wait for the player's queue to show the move before the queue leads again. */
private const val PENDING_MS = 1_000L

/** The least height of a queue row and of the Clear queue button with its padding (QueueRow, the clear item). */
private val ROW_MIN = 64.dp
private val CLEAR_MIN = 72.dp
