@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.music.ui.settings

import android.os.SystemClock
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sh.hnet.music.MusicApplication
import sh.hnet.music.R
import sh.hnet.music.ui.components.LazySettingsPage
import sh.hnet.music.ui.components.RowIcon
import sh.hnet.music.ui.components.RowIconCircle
import sh.hnet.music.ui.components.SETTINGS_GROUP_GAP
import sh.hnet.music.ui.components.SETTINGS_PAGE_PADDING
import sh.hnet.music.ui.components.SETTINGS_ROW_GAP
import sh.hnet.music.ui.components.SettingsGroup
import sh.hnet.music.ui.components.SettingsGroupHeader
import sh.hnet.music.ui.components.SettingsRadioRow
import sh.hnet.music.ui.components.dragHandle
import sh.hnet.music.ui.components.groupShapes
import sh.hnet.music.ui.components.moveActions
import sh.hnet.music.ui.components.rememberReorderState
import sh.hnet.music.ui.components.reorderableItem
import sh.hnet.music.ui.components.settingsRowColors
import sh.hnet.music.ui.library.BrowseViewModel
import sh.hnet.music.ui.library.LibraryView
import sh.hnet.music.ui.library.LibraryViewSwitch

/**
 * Settings › Library views (SPEC-settings-v2 §4, SPEC-genres §8): the views in one list reordered by dragging (the
 * queue's and playlists' own component) and saved on drop – the shown ones, then the Hidden header as a border and
 * the hidden ones (GH #11, owner's choice: a view is hidden by dragging it below the header, no switches); under a
 * preview of the switch with the shown views, then the view the Library opens on.
 */
@Composable
fun LibraryViewsScreen(viewModel: BrowseViewModel, onBack: () -> Unit) {
    val preferences = (LocalContext.current.applicationContext as MusicApplication).preferences
    val scope = rememberCoroutineScope()
    val order by viewModel.viewOrder.collectAsStateWithLifecycle()
    val hidden by viewModel.hiddenViews.collectAsStateWithLifecycle()
    val startView by preferences.startView.collectAsStateWithLifecycle(LibraryView.ALBUMS)
    val list = rememberLazyListState()

    // Local rows while dragging (views and the border), filled at once so the first frame isn't empty; the saved
    // layout leads otherwise – once it has caught up with what was last saved here, so a drop doesn't snap back for
    // the frames the store takes (order and hidden views may even come in different frames)
    val rows = remember { mutableStateListOf<Any>().apply { addAll(layoutOf(viewModel.viewOrder.value, viewModel.hiddenViews.value)) } }
    var pending by remember { mutableStateOf<List<Any>?>(null) }
    var pendingSince by remember { mutableLongStateOf(0L) }
    fun save(layout: List<Any>) {
        val border = layout.indexOf(HIDDEN)
        pending = layout
        pendingSince = SystemClock.uptimeMillis()
        viewModel.setViewLayout(layout.filterIsInstance<LibraryView>(), layout.drop(border + 1).filterIsInstance<LibraryView>().toSet())
    }
    val reorder = rememberReorderState(
        listState = list,
        // A row passes views and the border: past the border a view is hidden or shown
        canMove = { key -> key is LibraryView || key == HIDDEN },
        onStart = {},
        onMove = { from, to ->
            val a = rows.indexOf(from)
            val b = rows.indexOf(to)
            // Never every view below the border: one always stays shown
            if (a >= 0 && b >= 0 && rows.toMutableList().apply { add(b, removeAt(a)) }.indexOf(HIDDEN) > 0) rows.add(b, rows.removeAt(a))
        },
        onDrop = { save(rows.toList()) },
    )
    LaunchedEffect(order, hidden, reorder.draggedKey) {
        if (reorder.draggedKey != null) return@LaunchedEffect
        val saved = layoutOf(order, hidden)
        if (pending != null && saved != pending) {
            // The saved layout restarts this effect sooner; past the wait the store leads whatever it says
            val left = PENDING_LAYOUT_MS - (SystemClock.uptimeMillis() - pendingSince)
            if (left > 0) delay(left)
        }
        pending = null
        if (rows.toList() != saved) {
            rows.clear()
            rows.addAll(saved)
        }
    }
    val border = rows.indexOf(HIDDEN)
    val shownRows = if (border < 0) emptyList() else rows.subList(0, border).filterIsInstance<LibraryView>()
    val hiddenRows = if (border < 0) emptyList() else rows.drop(border + 1).filterIsInstance<LibraryView>()

    // Order and Hidden are one list: they share a canvas as the preview's (owner), Opens on stays outside it. One shape
    // drawn behind the list from the Order header to the canvas's end item – their places, not the rows', so it stays
    // whole while rows move or the "No hidden views" row fades
    val canvas = MaterialTheme.colorScheme.surfaceContainerLowest
    val corners = MaterialTheme.shapes.large
    // LazySettingsPage clips it to the list: an end out of view is drawn beyond it, never over the top bar
    val canvasBehind: DrawScope.() -> Unit = {
        val info = list.layoutInfo
        val items = info.visibleItemsInfo
        val onCanvas = items.filter { it.key == ORDER_HEADER || it.key == CANVAS_END || it.key == HIDDEN || it.key == HINT || it.key is LibraryView }
        val shift = -info.viewportStartOffset
        // Scrolled past an end: that end lies out of view, a little beyond the list's edge so its corners don't show
        val top = (items.firstOrNull { it.key == ORDER_HEADER }?.offset ?: -size.height.toInt()) + shift
        val bottom = (items.firstOrNull { it.key == CANVAS_END }?.let { it.offset + it.size } ?: (2 * size.height).toInt()) + shift
        if (onCanvas.isNotEmpty()) {
            val side = SETTINGS_PAGE_PADDING.toPx()
            val outline = corners.createOutline(Size(size.width - 2 * side, (bottom - top).toFloat()), layoutDirection, this)
            translate(side, top.toFloat()) { drawOutline(outline, canvas) }
        }
    }

    LazySettingsPage(title = stringResource(R.string.title_library_views), onBack = onBack, state = list, listBackground = canvasBehind) {
        // A preview of the Library's tabs in the current order, on a canvas at the top (owner's decision)
        item(key = "preview", contentType = "preview") {
            Surface(
                shape = MaterialTheme.shapes.large,
                // Lowest, not the groups' surfaceContainer: the unselected tabs are surfaceContainer themselves
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                modifier = Modifier.fillMaxWidth().padding(bottom = SETTINGS_GROUP_GAP),
            ) {
                Column(Modifier.padding(top = 14.dp, bottom = 4.dp)) {
                    Text(
                        stringResource(R.string.label_views_preview),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    if (shownRows.isNotEmpty()) {
                        LibraryViewSwitch(
                            views = shownRows,
                            selected = startView?.takeIf { it in shownRows } ?: shownRows.first(),
                            onSelect = {},
                            // Only a picture: TalkBack reads the order from the list below, touches go nowhere
                            modifier = Modifier
                                .clearAndSetSemantics {}
                                .pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                    }
                                },
                        )
                    }
                }
            }
        }
        item(key = ORDER_HEADER, contentType = "header") {
            Box(Modifier.padding(start = CANVAS_INSET, end = CANVAS_INSET, top = 16.dp)) { SettingsGroupHeader(stringResource(R.string.title_views_order)) }
        }
        items(rows.toList(), key = { it }, contentType = { if (it == HIDDEN) "header" else "view" }) { row ->
            if (row == HIDDEN) {
                // The border: a group header rows can pass
                Box(Modifier.animateItem().padding(start = CANVAS_INSET, end = CANVAS_INSET, top = SETTINGS_GROUP_GAP)) {
                    SettingsGroupHeader(stringResource(R.string.title_views_hidden))
                }
                return@items
            }
            val view = row as LibraryView
            val isHidden = view in hiddenRows
            val group = if (isHidden) hiddenRows else shownRows
            val position = group.indexOf(view)
            val actions = viewActions(view, isHidden, position, group.size, shownRows.size) { layout -> save(layout(shownRows, hiddenRows)) }
            // The gap goes outside the lifted layer, so the shadow falls only under the row
            Box(
                Modifier
                    .then(if (reorder.isLifted(view)) Modifier else Modifier.animateItem())
                    .padding(start = CANVAS_INSET, end = CANVAS_INSET, bottom = if (position < group.lastIndex) SETTINGS_ROW_GAP else 0.dp)
                    .reorderableItem(reorder, view, liftedShape = LIFTED_SHAPE, liftedElevation = 1.dp),
            ) {
                ViewRow(
                    view, position, group.size, dragged = reorder.isLifted(view), hidden = isHidden, actions = actions,
                    handleModifier = Modifier.dragHandle(reorder, view),
                )
            }
        }
        // Nothing hidden: said as it is – the drag handles show that views move (owner: no instructions)
        if (hiddenRows.isEmpty()) {
            item(key = HINT, contentType = "hint") {
                // An empty state, not one more row (owner): an empty outlined container as M3's OutlinedCard – 1 dp
                // outlineVariant, no fill, the rows' corners – with smaller muted text in the middle, nothing to tap; as
                // tall as a row, so the canvas doesn't jump
                Box(
                    Modifier
                        .animateItem()
                        .padding(horizontal = CANVAS_INSET)
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, groupShapes(0, 1).shape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.label_views_none_hidden),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
        // The canvas's bottom margin, and where the shape behind the list ends
        item(key = CANVAS_END, contentType = "end") { Spacer(Modifier.height(CANVAS_INSET)) }
        item(key = "opens-on", contentType = "group") {
            Column(Modifier.padding(top = SETTINGS_GROUP_GAP).selectableGroup()) {
                SettingsGroup(stringResource(R.string.title_opens_on)) {
                    row { shapes ->
                        SettingsRadioRow(shapes, stringResource(R.string.label_last_used), selected = startView == null, onSelect = {
                            scope.launch { preferences.setStartView(null) }
                        })
                    }
                    // Only the shown views: a hidden one can't be opened on
                    shownRows.forEach { view ->
                        row { shapes ->
                            SettingsRadioRow(shapes, stringResource(view.label), selected = startView == view, onSelect = {
                                scope.launch { preferences.setStartView(view) }
                            })
                        }
                    }
                }
            }
        }
    }
}

/** The list's rows for a saved layout: the shown views, the border, the hidden ones (each in the saved order). */
private fun layoutOf(order: List<LibraryView>, hidden: Set<LibraryView>): List<Any> {
    val shown = LibraryView.visible(order, hidden)
    return shown + HIDDEN + order.filterNot { it in shown }
}

/**
 * Keys no view's can equal: the border between the shown and the hidden views, the row under an empty Hidden group,
 * the Order header and the canvas's end (the shape behind the list runs between those two).
 */
private const val HIDDEN = "\u0002hidden"
private const val HINT = "\u0002hidden-hint"
private const val ORDER_HEADER = "\u0002order-header"
private const val CANVAS_END = "\u0002canvas-end"

/** How long a dropped layout waits for the store to show it before the store leads again. */
private const val PENDING_LAYOUT_MS = 1_000L

/** The canvas's margin around its rows: the headers' text then lines up with the rows'. */
private val CANVAS_INSET = 8.dp

/**
 * TalkBack's actions on a view (dragging has no screen reader gesture): Move up/down within its group, and Hide
 * (not the last shown view) or Show (to the end of the shown ones). [apply] gets the new layout as a function of
 * the shown and hidden views.
 */
@Composable
private fun viewActions(
    view: LibraryView,
    hidden: Boolean,
    position: Int,
    count: Int,
    shownCount: Int,
    apply: (layout: (List<LibraryView>, List<LibraryView>) -> List<Any>) -> Unit,
): List<CustomAccessibilityAction> {
    val moves = moveActions(position, count) { to ->
        apply { shown, hiddenViews ->
            if (hidden) shown + HIDDEN + hiddenViews.toMutableList().apply { add(to, removeAt(position)) }
            else shown.toMutableList().apply { add(to, removeAt(position)) } + HIDDEN + hiddenViews
        }
    }
    val hideLabel = stringResource(R.string.label_hide_view)
    val showLabel = stringResource(R.string.label_show_view)
    val toggle = when {
        hidden -> CustomAccessibilityAction(showLabel) { apply { shown, hiddenViews -> shown + view + HIDDEN + (hiddenViews - view) }; true }
        shownCount > 1 -> CustomAccessibilityAction(hideLabel) { apply { shown, hiddenViews -> (shown - view) + HIDDEN + view + hiddenViews }; true }
        else -> null
    }
    return moves + listOfNotNull(toggle)
}

/** One view in the list: icon box, name, the drag handle; lifted while dragged (§4.1); a hidden one muted. */
@Composable
private fun ViewRow(
    view: LibraryView,
    position: Int,
    count: Int,
    dragged: Boolean,
    hidden: Boolean,
    actions: List<CustomAccessibilityAction>,
    modifier: Modifier = Modifier,
    handleModifier: Modifier = Modifier,
) {
    val name = stringResource(view.label)
    val lifted = LIFTED_SHAPE
    SegmentedListItem(
        onClick = {},
        shapes = if (dragged) {
            ListItemDefaults.shapes(shape = lifted, selectedShape = lifted, pressedShape = lifted, focusedShape = lifted, hoveredShape = lifted, draggedShape = lifted)
        } else groupShapes(position, count),
        colors = if (dragged) ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) else settingsRowColors(),
        leadingContent = {
            if (hidden) {
                RowIconCircle(muted = true) { Icon(painterResource(view.icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                RowIcon(view.icon)
            }
        },
        trailingContent = {
            Box(handleModifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_drag_indicator), contentDescription = stringResource(R.string.content_description_reorder, name))
            }
        },
        modifier = modifier.fillMaxWidth().semantics { customActions = actions },
    ) {
        Text(name, color = if (hidden) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified)
    }
}

/** A lifted row (§4.1): radius 16, elevation 1. */
private val LIFTED_SHAPE = RoundedCornerShape(16.dp)
