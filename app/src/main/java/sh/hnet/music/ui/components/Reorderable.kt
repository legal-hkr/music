package sh.hnet.music.ui.components

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import sh.hnet.music.R

/**
 * Drag-to-reorder for a [LazyListState] (our own, no library): the dragged row follows the
 * finger, swaps with a neighbor once it passes the neighbor's middle, and the list scrolls when
 * the row reaches an edge. The caller reorders its own list on [onMove] while dragging and
 * commits once on [onDrop], so the player sees one move per drag.
 */
@Stable
class ReorderState internal constructor(
    val listState: LazyListState,
    private val edgePx: Float,
) {
    var draggedKey by mutableStateOf<Any?>(null)
        private set

    /** The row just dropped, gliding from where the finger left it to its place in the list. */
    var settlingKey by mutableStateOf<Any?>(null)
        private set

    /** Its offset from its place while gliding to 0 (rememberReorderState runs the glide). */
    private var glide by mutableFloatStateOf(0f)

    /**
     * The glide has started. Until then the dropped row stays where the finger left it: the layer reads these
     * states as soon as they change, a frame before the effect that starts the glide runs – starting from a
     * stale offset there drew the row at its place for a frame and back under the finger the next.
     */
    private var gliding by mutableStateOf(false)

    /** The row whose shadow shows – the dragged or settling one, or the one whose shadow is fading after it. */
    internal var liftKey by mutableStateOf<Any?>(null)

    /** How far its shadow is up, 0–1: rising when a row is picked up, fading after it has settled. */
    internal var lift by mutableFloatStateOf(0f)

    /** Raised on every drop, so the glide starts again for each. */
    internal var drops by mutableIntStateOf(0)
        private set

    /** Where the dragged row's top should be, in the list's viewport coordinates. */
    private var desiredTop by mutableFloatStateOf(0f)

    internal var onStart: (key: Any) -> Unit = {}
    internal var onMove: (fromKey: Any, toKey: Any) -> Unit = { _, _ -> }
    internal var onDrop: (key: Any) -> Unit = {}
    internal var canMove: (key: Any) -> Boolean = { true }

    private fun info(key: Any?): LazyListItemInfo? = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    /** How far the dragged (or just dropped) row is drawn from where the list placed it. */
    fun offsetOf(key: Any): Float = when {
        key == settlingKey && gliding -> glide
        key == draggedKey || key == settlingKey -> info(key)?.let { desiredTop - it.offset } ?: 0f
        else -> 0f
    }

    /** Lifted: being dragged or still gliding to its place. */
    fun isLifted(key: Any): Boolean = key == draggedKey || key == settlingKey

    internal fun start(key: Any) {
        // One row at a time: a second finger on another handle is ignored
        if (draggedKey != null && draggedKey != key) return
        val placed = info(key) ?: return
        // Picked up again while still gliding: from where it is drawn now
        val drawnAt = placed.offset + offsetOf(key)
        if (settlingKey == key) {
            settlingKey = null
            gliding = false
        }
        draggedKey = key
        liftKey = key
        desiredTop = drawnAt
        onStart(key)
    }

    internal fun drag(delta: Float) {
        val key = draggedKey ?: return
        // Never further than half a row past the list's edges: above or below them no row is under the dragged one to
        // swap with, while the edge scrolling went on and carried its own place out of the list, ending the drag
        val size = info(key)?.size ?: 0
        val start = listState.layoutInfo.viewportStartOffset - size / 2f
        val end = listState.layoutInfo.viewportEndOffset - size / 2f
        desiredTop = (desiredTop + delta).coerceIn(start, maxOf(start, end))
        swapIfNeeded()
    }

    internal fun swapIfNeeded() {
        val key = draggedKey ?: return
        val dragged = info(key) ?: return
        val middle = desiredTop + dragged.size / 2f
        val target = listState.layoutInfo.visibleItemsInfo.firstOrNull { other ->
            other.key != key && canMove(other.key) && middle > other.offset && middle < other.offset + other.size &&
                // Only once past the neighbor's middle, so rows don't flip back and forth
                (if (other.index > dragged.index) middle > other.offset + other.size / 2f else middle < other.offset + other.size / 2f)
        } ?: return
        // The list keeps its place by the first visible row's key: when that row is the dragged one or the one it
        // swaps with, the list would follow it – jumping when the row goes far, and pushing a row dragged up past
        // the top out of the list, which ends the drag. Kept by position instead for this change.
        val first = listState.firstVisibleItemIndex
        if (dragged.index == first || target.index == first) listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
        onMove(key, target.key)
    }

    /** The drag of [key] ended (its handle's gesture); a gesture on another row, ignored at its start, ends nothing. */
    internal fun end(key: Any) {
        if (key != draggedKey) return
        // Held where the finger left it (offsetOf) until the glide starts from the list's layout of that moment
        gliding = false
        settlingKey = key
        drops++
        draggedKey = null
        onDrop(key)
    }

    /** Glides the dropped row from where the finger left it – measured now, after the last swap – to its place. */
    internal suspend fun runSettle(spec: AnimationSpec<Float>) {
        val key = settlingKey ?: return
        val from = info(key)?.let { desiredTop - it.offset } ?: 0f
        glide = from
        gliding = true
        animate(from, 0f, animationSpec = spec) { value, _ -> glide = value }
        if (settlingKey == key) {
            settlingKey = null
            gliding = false
        }
    }

    /** Pixels per frame to scroll when the dragged row touches an edge; 0 otherwise. */
    internal fun autoScrollSpeed(): Float {
        val key = draggedKey ?: return 0f
        val dragged = info(key) ?: return 0f
        val viewportStart = listState.layoutInfo.viewportStartOffset.toFloat()
        val viewportEnd = listState.layoutInfo.viewportEndOffset.toFloat()
        val top = desiredTop
        val bottom = desiredTop + dragged.size
        return when {
            top < viewportStart + edgePx -> -((viewportStart + edgePx - top) / edgePx).coerceIn(0f, 1f) * 24f
            bottom > viewportEnd - edgePx -> ((bottom - (viewportEnd - edgePx)) / edgePx).coerceIn(0f, 1f) * 24f
            else -> 0f
        }
    }
}

@Composable
fun rememberReorderState(
    listState: LazyListState,
    canMove: (key: Any) -> Boolean,
    onStart: (key: Any) -> Unit,
    onMove: (fromKey: Any, toKey: Any) -> Unit,
    onDrop: (key: Any) -> Unit,
): ReorderState {
    val edgePx = with(LocalDensity.current) { 64.dp.toPx() }
    val state = remember(listState) { ReorderState(listState, edgePx) }
    val settleSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    // A dropped row glides to its place with the theme's motion
    LaunchedEffect(state, state.drops) { state.runSettle(settleSpec) }
    // The shadow rises from the touch and fades from the drop (owner: not when the row starts or stops moving),
    // quickly, instead of switching; the dropped row stays above the others until it has settled (isLifted)
    val liftSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val lifted = state.draggedKey != null
    LaunchedEffect(state, lifted) {
        animate(state.lift, if (lifted) 1f else 0f, animationSpec = liftSpec) { value, _ -> state.lift = value }
        if (!lifted) state.liftKey = null
    }
    val move by rememberUpdatedState(onMove)
    val drop by rememberUpdatedState(onDrop)
    val can by rememberUpdatedState(canMove)
    val begin by rememberUpdatedState(onStart)
    state.onStart = { begin(it) }
    state.onMove = { a, b -> move(a, b) }
    state.onDrop = { drop(it) }
    state.canMove = { can(it) }
    // Scrolls while the dragged row is held at an edge, swapping as rows pass under it
    LaunchedEffect(state, state.draggedKey) {
        while (state.draggedKey != null) {
            val speed = state.autoScrollSpeed()
            if (speed != 0f) {
                listState.scrollBy(speed)
                state.swapIfNeeded()
            }
            delay(16)
        }
    }
    return state
}

/**
 * The row's own modifier: lifted above the others and drawn where the finger is while dragged.
 * The shadow takes [liftedShape] (the lifted row's own shape) and [liftedElevation]; it falls
 * exactly under the row only when nothing (a gap, padding) sits between this modifier and it.
 */
fun Modifier.reorderableItem(
    state: ReorderState,
    key: Any,
    liftedShape: Shape = RectangleShape,
    liftedElevation: Dp = 6.dp,
): Modifier = this
    .zIndex(if (state.isLifted(key) || key == state.liftKey) 1f else 0f)
    .graphicsLayer {
        translationY = state.offsetOf(key)
        if (key == state.liftKey) {
            shadowElevation = liftedElevation.toPx() * state.lift
            shape = liftedShape
        }
    }

/**
 * A drag handle: the drag starts on touch, without waiting for the touch slop. Waiting would race
 * the list's scrolling and the bottom sheet's own drag for the same movement, and lose to them
 * when the sheet is fully expanded; owning the gesture from the first touch can't lose.
 */
fun Modifier.dragHandle(state: ReorderState, key: Any): Modifier = pointerInput(state, key) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        down.consume()
        state.start(key)
        try {
            drag(down.id) { change ->
                if (state.draggedKey == key) state.drag(change.positionChange().y)
                change.consume()
            }
        } finally {
            state.end(key)
        }
    }
}

/**
 * Move up / Move down (and, with [toEnds], Move to top / bottom) for TalkBack on a reorderable row
 * at [position] of [count]; [move] takes the new position.
 */
@Composable
fun moveActions(position: Int, count: Int, toEnds: Boolean = false, move: (Int) -> Unit): List<CustomAccessibilityAction> {
    val up = stringResource(R.string.label_move_up)
    val down = stringResource(R.string.label_move_down)
    val top = stringResource(R.string.label_move_to_top)
    val bottom = stringResource(R.string.label_move_to_bottom)
    return buildList {
        if (position > 0) {
            add(CustomAccessibilityAction(up) { move(position - 1); true })
            if (toEnds) add(CustomAccessibilityAction(top) { move(0); true })
        }
        if (position < count - 1) {
            add(CustomAccessibilityAction(down) { move(position + 1); true })
            if (toEnds) add(CustomAccessibilityAction(bottom) { move(count - 1); true })
        }
    }
}
