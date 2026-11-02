package com.quietreader.app

import android.content.Context
import android.graphics.RectF
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * Multi-shelf pager. One complete ShelfView per group sits side by side in a HorizontalPager.
 *
 * Who owns which gesture (the pager itself has userScrollEnabled = false, so this is explicit):
 *  - Book area: the page's own ShelfView. Horizontal drags pick a book, vertical pulls close.
 *  - Header strip (left of the 立体/平面 switch, and the group-name row below it): drags move the pager.
 *  - A page without books: the whole page below the header moves the pager, there is nothing to pick.
 *  - Right-hand rail: tap or drag one notch per group, the pager follows and snaps.
 *
 * The host is told about a group change exactly once per user move, after the pager has landed
 * (ShelfChromeListener.onGroupSelected). Selection that comes from the host never calls back.
 *
 * Everything with a Palette or Book in its signature is internal: those Java classes are
 * package-private, and Kotlin forbids a public API from exposing them. Internal declarations
 * compile to public JVM classes with unmangled member names, so MainActivity.java uses them as is.
 */

/** One shelf: group id (0 = ungrouped), display name and the books on it. */
internal class ShelfPage(val id: Long, val name: String, val books: List<Book>)

/** Sizes the shelf pages and the Compose chrome agree on, so books and the info panel never overlap. */
internal object ShelfLayout {
    /** Header drawn by ShelfView (title and 立体/平面 switch). */
    val HeaderHeight = 76.dp
    /** Group-name row under the header. */
    val StripHeight = 44.dp
    /** Screens shorter than this (phones in landscape) get the compact info panel. */
    private val CompactBelow = 520.dp

    fun isCompact(height: Dp): Boolean = height < CompactBelow
    fun topReserve(): Dp = HeaderHeight + StripHeight
    /** Info panel height plus its bottom margin plus a little air. */
    fun bottomReserve(height: Dp): Dp = if (isCompact(height)) 104.dp else 178.dp
    fun infoBottomMargin(height: Dp): Dp = if (isCompact(height)) 12.dp else 26.dp
}

/**
 * What MainActivity feeds the pager. All setters and getters are UI-thread only.
 *
 * Typical use: build one [ShelfPage] per group, call [setGroups], [setSelectedGroupId] and
 * [setSelectedBookId]; read [getFocusedBookId] when the user lands on another group.
 */
internal class ShelfPagerState {
    private class FocusRequest(val bookId: Long)

    private val groupsState = mutableStateOf<List<ShelfPage>>(emptyList())
    private val selectedGroupState = mutableLongStateOf(0L)
    private val interactiveState = mutableStateOf(true)
    private val focusRequestState = mutableStateOf<FocusRequest?>(null)
    private val views = HashMap<Long, ShelfView>()
    /** Each page keeps its own centred book, also while the page is not composed. */
    private val focusByGroup = HashMap<Long, Long>()
    private var pendingFocus = -1L

    var groups: List<ShelfPage>
        get() = groupsState.value
        set(value) {
            groupsState.value = value
            if (pendingFocus >= 0L && assignFocus(pendingFocus)) pendingFocus = -1L
        }

    var selectedGroupId: Long
        get() = selectedGroupState.longValue
        set(value) { selectedGroupState.longValue = value }

    /** False while the shelf is sliding away: pages ignore touches. */
    var interactive: Boolean
        get() = interactiveState.value
        set(value) { interactiveState.value = value }

    /** Centres [bookId] on whichever page holds it, without calling the listener back. */
    fun setSelectedBookId(bookId: Long) {
        if (bookId < 0L) return
        focusRequestState.value = FocusRequest(bookId)
        if (!assignFocus(bookId)) pendingFocus = bookId
    }

    /** Book centred on that group's shelf, or -1 when the group is empty or unknown. */
    fun getFocusedBookId(groupId: Long): Long {
        val live = views[groupId]?.focusedBookId() ?: -1L
        if (live >= 0L) return live
        return focusByGroup[groupId] ?: -1L
    }

    /** Spine rectangle of a book in this host's coordinates; valid once its page has settled. */
    fun spineBounds(bookId: Long): RectF? {
        val owner = groups.firstOrNull { page -> page.books.any { it.id == bookId } } ?: return null
        return views[owner.id]?.spineBounds(bookId)
    }

    /** Call when the shelf becomes visible again; stops stale flings on every page. */
    fun onShown() {
        views.values.forEach { it.onShown() }
    }

    private fun assignFocus(bookId: Long): Boolean {
        val owner = groups.firstOrNull { page -> page.books.any { it.id == bookId } } ?: return false
        focusByGroup[owner.id] = bookId
        return true
    }

    internal fun focusRequestId(): Any? = focusRequestState.value
    internal fun isFreshRequest(seen: Any?): Boolean = focusRequestState.value !== seen
    internal fun requestedBook(): Long = focusRequestState.value?.bookId ?: -1L
    internal fun rememberedFocus(groupId: Long): Long = focusByGroup[groupId] ?: -1L
    internal fun rememberFocus(groupId: Long, bookId: Long) { focusByGroup[groupId] = bookId }
    internal fun register(groupId: Long, view: ShelfView) { views[groupId] = view }
    internal fun unregister(groupId: Long, view: ShelfView) { if (views[groupId] === view) views.remove(groupId) }
}

internal object ShelfPagerFactory {
    /**
     * The pager view to add to the shelf layer in place of a single ShelfView.
     * [listener] receives open / close / focus from the visible page only; [groupListener]
     * receives [ShelfChromeListener.onGroupSelected] once per user-initiated group change.
     */
    @JvmStatic fun create(
        context: Context,
        palette: Palette,
        state: ShelfPagerState,
        listener: ShelfView.Listener,
        groupListener: ShelfChromeListener,
    ): View = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
        setContent {
            val colors = remember(palette) { QuietColors(palette) }
            QuietTheme(colors) { ShelfPagerHost(colors, palette, state, listener, groupListener) }
        }
    }
}

/** Forwards a page's events to the host, and only while that page is the selected group. */
private class PageListener(
    private val groupId: Long,
    private val state: ShelfPagerState,
    private val delegate: ShelfView.Listener,
) : ShelfView.Listener {
    private fun live() = state.interactive && groupId == state.selectedGroupId
    override fun onOpen(bookId: Long) { if (live()) delegate.onOpen(bookId) }
    override fun onClose() { if (live()) delegate.onClose() }
    override fun onFocus(bookId: Long) {
        state.rememberFocus(groupId, bookId)
        if (live()) delegate.onFocus(bookId)
    }
}

/** What was last pushed into one ShelfView, so unchanged data is never pushed twice. */
private class PageBinding {
    var books: List<Book>? = null
    var hint: String? = null
    var request: Any? = null
}

/** Touch bookkeeping shared by the drag zones and the rail. */
private class PagerControl {
    var job: Job? = null
    var dragging = false
}

private val FlingVelocity = 400.dp
private val RailWidth = 26.dp

@Composable
private fun ShelfPagerHost(
    colors: QuietColors,
    palette: Palette,
    state: ShelfPagerState,
    listener: ShelfView.Listener,
    groupListener: ShelfChromeListener,
) {
    val pages = state.groups
    val ids = pages.map { it.id }
    val selectedId = state.selectedGroupId
    val pagerState = rememberPagerState(initialPage = ids.indexOf(selectedId).coerceAtLeast(0)) { state.groups.size }
    val scope = rememberCoroutineScope()
    val control = remember { PagerControl() }
    val currentGroupListener by rememberUpdatedState(groupListener)
    val haptic = LocalHapticFeedback.current

    /**
     * The only place that animates the pager, so a new move or a finger always cancels the old one.
     * [notify] is true for user moves: when the animation finishes uninterrupted, the host hears
     * about the landing group once (and only if it differs from what the host already shows).
     */
    fun move(index: Int, notify: Boolean) {
        control.job?.cancel()
        control.job = scope.launch {
            val target = index.coerceIn(0, (state.groups.size - 1).coerceAtLeast(0))
            pagerState.animateScrollToPage(target)
            if (!notify) return@launch
            val landed = state.groups.getOrNull(pagerState.currentPage)?.id ?: return@launch
            if (landed != state.selectedGroupId) currentGroupListener.onGroupSelected(landed)
        }
    }
    fun settle(index: Int) = move(index, true)

    // Selection that comes from the host: jump when the group list itself changed, glide otherwise.
    val lastIds = remember { arrayOfNulls<List<Long>>(1) }
    LaunchedEffect(selectedId, ids) {
        val target = ids.indexOf(selectedId)
        val structural = lastIds[0] != ids
        lastIds[0] = ids
        if (target < 0 || target >= pagerState.pageCount || control.dragging) return@LaunchedEffect
        val aligned = pagerState.currentPageOffsetFraction == 0f
        if (structural) {
            control.job?.cancel()
            if (pagerState.currentPage != target || !aligned) pagerState.scrollToPage(target)
        } else if (pagerState.targetPage != target || !aligned) {
            move(target, false)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val heightDp = maxHeight
        val topPx = with(density) { ShelfLayout.topReserve().roundToPx() }
        val bottomPx = with(density) { ShelfLayout.bottomReserve(heightDp).roundToPx() }
        val flingPx = with(density) { FlingVelocity.toPx() }
        val zoneModifier = Modifier.pagerDrag(pagerState, control, flingPx, ::settle)

        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = false,
            beyondViewportPageCount = 1,
            key = { index -> pages.getOrNull(index)?.id ?: (-1L - index) },
        ) { index ->
            val page = pages.getOrNull(index)
            if (page != null) ShelfPageView(page, index, palette, state, listener, pagerState, topPx, bottomPx)
        }

        // Header, left of the 立体/平面 switch (ShelfView keeps the switch itself).
        Box(
            Modifier.align(Alignment.TopStart)
                .width((maxWidth - 176.dp).coerceAtLeast(0.dp))
                .height(ShelfLayout.HeaderHeight)
                .then(zoneModifier),
        )
        // Group-name row. The "分组" and "书源" buttons of the chrome sit above this and keep their taps.
        Box(
            Modifier.align(Alignment.TopStart)
                .padding(top = ShelfLayout.HeaderHeight)
                .fillMaxWidth()
                .height(ShelfLayout.StripHeight)
                .then(zoneModifier),
        )
        // An empty page has no books to pick, so the whole page below the strip moves the pager.
        if (pages.getOrNull(pagerState.currentPage)?.books?.isEmpty() == true) {
            Box(
                Modifier.align(Alignment.TopStart)
                    .padding(top = ShelfLayout.topReserve(), end = RailWidth + 12.dp)
                    .fillMaxSize()
                    .then(zoneModifier),
            )
        }

        if (pages.size > 1) {
            GroupRail(
                colors, pagerState, pages.size,
                onTick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                onStart = { control.dragging = true },
                onPick = { index -> settle(index) },
                onEnd = { control.dragging = false },
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp),
            )
        }
    }
}

@Composable
private fun ShelfPageView(
    page: ShelfPage,
    index: Int,
    palette: Palette,
    state: ShelfPagerState,
    listener: ShelfView.Listener,
    pagerState: PagerState,
    topPx: Int,
    bottomPx: Int,
) {
    AndroidView(
        factory = { context ->
            ShelfView(context, palette, PageListener(page.id, state, listener)).also { view ->
                // A page created later must not replay a request the host made long ago.
                view.tag = PageBinding().apply { request = state.focusRequestId() }
                state.register(page.id, view)
            }
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { view -> state.unregister(page.id, view) },
        update = { view ->
            val binding = view.tag as PageBinding
            view.setContentInsets(topPx, bottomPx)
            view.setGroupTitle(page.name)
            val hint = if (page.id == ShelfGroup.UNGROUPED_ID) "书架还是空的 · 点 + 导入" else "「${page.name}」还没有书"
            if (binding.hint != hint) { binding.hint = hint; view.setEmptyHint(hint) }
            if (binding.books != page.books) {
                binding.books = page.books
                view.setBooks(page.books, state.rememberedFocus(page.id))
            }
            if (state.isFreshRequest(binding.request)) {
                binding.request = state.focusRequestId()
                view.focusBook(state.requestedBook())
            }
            val current = index == pagerState.currentPage
            view.isEnabled = state.interactive && current && !pagerState.isScrollInProgress
            view.importantForAccessibility =
                if (current) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        },
    )
}

/**
 * Horizontal drag that moves the pager under the finger, then settles on the nearest page, or
 * the neighbour in the fling direction. A cancelled or short drag falls back to the page it started on.
 */
private fun Modifier.pagerDrag(
    pagerState: PagerState,
    control: PagerControl,
    flingPx: Float,
    settle: (Int) -> Unit,
): Modifier = pointerInput(pagerState) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // A tap on a moving pager freezes it; the settle below finishes the move.
        val interrupted = control.job?.isActive == true
        control.job?.cancel()
        val start = (pagerState.currentPage + pagerState.currentPageOffsetFraction).roundToInt()
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var moved = false
        val slop = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
            change.consume()
            control.dragging = true
            moved = true
            tracker.addPosition(change.uptimeMillis, change.position)
            pagerState.dispatchRawDelta(-over)
        }
        if (slop != null) {
            horizontalDrag(slop.id) { change ->
                tracker.addPosition(change.uptimeMillis, change.position)
                pagerState.dispatchRawDelta(-change.positionChange().x)
                change.consume()
            }
        }
        val velocity = if (moved) tracker.calculateVelocity().x else 0f
        control.dragging = false
        if (moved || interrupted) {
            val position = pagerState.currentPage + pagerState.currentPageOffsetFraction
            val target = when {
                velocity < -flingPx -> start + 1
                velocity > flingPx -> start - 1
                else -> position.roundToInt()
            }.coerceIn(start - 1, start + 1).coerceIn(0, (pagerState.pageCount - 1).coerceAtLeast(0))
            settle(target)
        }
    }
}

/**
 * Notched vertical rail. Every group has a notch; the marker follows the pager continuously
 * (also while the pager is dragged from the header) and a tap or drag picks one notch at a time.
 */
@Composable
private fun GroupRail(
    colors: QuietColors,
    pagerState: PagerState,
    count: Int,
    onTick: () -> Unit,
    onStart: () -> Unit,
    onPick: (Int) -> Unit,
    onEnd: () -> Unit,
    modifier: Modifier,
) {
    val height = (count * 30).coerceIn(90, 260).dp
    val shape = RoundedCornerShape(RailWidth / 2)
    val pick by rememberUpdatedState(onPick)
    val tick by rememberUpdatedState(onTick)
    val begin by rememberUpdatedState(onStart)
    val finish by rememberUpdatedState(onEnd)
    val total by rememberUpdatedState(count)
    fun PointerInputScope.indexAt(y: Float): Int = ((y / size.height) * total).toInt().coerceIn(0, total - 1)
    Box(
        modifier
            .width(RailWidth)
            .height(height)
            .clip(shape)
            .background(colors.paper)
            .border(1.dp, colors.hairline, shape)
            .semantics {
                contentDescription = "分组滑轨，当前第 ${pagerState.currentPage + 1} 组，共 $count 组"
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val target = indexAt(offset.y)
                    if (target != pagerState.currentPage) { tick(); pick(target) }
                }
            }
            .pointerInput(Unit) {
                var last = -1
                detectVerticalDragGestures(
                    onDragStart = { offset -> begin(); last = indexAt(offset.y); if (last != pagerState.currentPage) { tick(); pick(last) } },
                    onDragEnd = { last = -1; finish() },
                    onDragCancel = { last = -1; finish() },
                ) { change, _ ->
                    val target = indexAt(change.position.y)
                    if (target != last) {
                        last = target
                        tick()
                        pick(target)
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val step = size.height / count
            for (index in 0 until count) {
                val y = step * (index + .5f)
                drawLine(
                    color = colors.muted.copy(alpha = .55f),
                    start = Offset(size.width / 2 - size.width * .16f, y),
                    end = Offset(size.width / 2 + size.width * .16f, y),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            // Marker: slides with the pager, so a drag in the header moves it too.
            val position = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                .coerceIn(0f, (count - 1).toFloat())
            val markerHeight = 3.dp.toPx()
            val markerWidth = size.width * .64f
            drawRoundRect(
                color = colors.accent,
                topLeft = Offset((size.width - markerWidth) / 2, step * (position + .5f) - markerHeight / 2),
                size = Size(markerWidth, markerHeight),
                cornerRadius = CornerRadius(markerHeight / 2),
            )
        }
    }
}
