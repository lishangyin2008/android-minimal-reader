package com.quietreader.app

import android.content.Context
import android.graphics.RectF
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.*

/* Continuous cyclic Ferris-wheel groups. Cabins retain their book projection and remain upright.
 * Motion state is shared with chrome; book gestures are enabled only after the selected cabin lands.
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
    var chrome: ShelfChromeState? by mutableStateOf(null)
    private var motionState by mutableStateOf(false)
    val moving: Boolean get() = motionState
    internal fun updateMotion(moving: Boolean, candidateId: Long) {
        motionState = moving
        chrome?.moving = moving
        chrome?.candidateGroupId = candidateId
    }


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
    private fun live() = state.interactive && !state.moving && groupId == state.selectedGroupId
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

/** A continuous lane drives the cabins and dial; spacing opens only after the selected cabin lands. */
private class WheelControl(initial: Float) {
    var position by mutableFloatStateOf(initial)
    var held by mutableStateOf(false)
    val spread = Animatable(1f)
    var motion: Job? = null
    var gather: Job? = null
    var lastTick = initial.roundToInt()
    var hostSelection = Long.MIN_VALUE
}

@Composable
private fun ShelfPagerHost(
    colors: QuietColors, palette: Palette, state: ShelfPagerState,
    listener: ShelfView.Listener, groupListener: ShelfChromeListener,
) {
    val pages = state.groups
    val ids = pages.map { it.id }
    val selectedId = state.selectedGroupId
    val control = remember { WheelControl(ids.indexOf(selectedId).coerceAtLeast(0).toFloat()) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val currentListener by rememberUpdatedState(groupListener)
    val currentPages by rememberUpdatedState(pages)
    fun publish() {
        val index = ShelfOrbit.wrap(control.position.roundToInt(), currentPages.size)
        state.updateMotion(true, currentPages.getOrNull(index)?.id ?: selectedId)
        if (control.lastTick != control.position.roundToInt()) {
            control.lastTick = control.position.roundToInt()
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    fun begin() {
        if (!state.interactive || pages.size < 2 || state.chrome?.managing == true) return
        control.motion?.cancel()
        control.gather?.cancel()
        control.held = true
        publish()
        control.gather = scope.launch { control.spread.animateTo(0f, tween(160)) }
    }
    fun drag(delta: Float) {
        if (!control.held || !delta.isFinite()) return
        control.position += delta.coerceIn(-.8f, .8f)
        publish()
    }
    fun settle(target: Int, notify: Boolean = true, velocity: Float = 0f) {
        val expectedSelection = state.selectedGroupId
        control.motion?.cancel()
        control.gather?.cancel()
        control.held = false
        if (currentPages.isEmpty()) { state.updateMotion(false, selectedId); return }
        state.updateMotion(true, currentPages[ShelfOrbit.wrap(target, currentPages.size)].id)
        control.motion = scope.launch {
            control.spread.animateTo(0f, tween(90))
            val travel = Animatable(control.position)
            travel.animateTo(target.toFloat(), spring(dampingRatio = .88f, stiffness = 340f), initialVelocity = velocity) {
                control.position = value
                publish()
            }
            control.position = target.toFloat()
            publish()
            control.spread.animateTo(1f, tween(290, easing = FastOutSlowInEasing))
            val landed = currentPages.getOrNull(ShelfOrbit.wrap(target, currentPages.size)) ?: return@launch
            // Rebase only when invisible neighbours have scattered; unlimited cycles cannot accumulate drift.
            control.position = ShelfOrbit.wrap(target, currentPages.size).toFloat()
            control.lastTick = control.position.roundToInt()
            state.updateMotion(false, landed.id)
            // A reload/accessibility selection made during motion takes precedence over this landing.
            if (notify && state.selectedGroupId == expectedSelection && landed.id != state.selectedGroupId) {
                currentListener.onGroupSelected(landed.id)
            }
            if (landed.id == state.selectedGroupId) {
                val focused = state.getFocusedBookId(landed.id)
                if (focused >= 0L) listener.onFocus(focused)
            }
        }
    }
    fun finish(velocity: Float) {
        if (!control.held) return
        settle(ShelfOrbit.snap(control.position, velocity, currentPages.size), velocity = velocity)
    }
    val lastIds = remember { arrayOfNulls<List<Long>>(1) }
    LaunchedEffect(ids, selectedId, state.moving) {
        val target = ids.indexOf(selectedId).coerceAtLeast(0)
        val external = control.hostSelection != selectedId
        control.hostSelection = selectedId
        if (lastIds[0] != ids) {
            lastIds[0] = ids
            control.motion?.cancel(); control.gather?.cancel()
            control.held = false; control.position = target.toFloat()
            control.spread.snapTo(1f)
            state.updateMotion(false, selectedId)
        } else if ((external && state.moving) ||
            (!state.moving && ShelfOrbit.wrap(control.position.roundToInt(), pages.size) != target)) {
            settle(ShelfOrbit.nearest(control.position, target, pages.size).roundToInt(), notify = false)
        }
    }
    LaunchedEffect(state.interactive, state.chrome?.managing) {
        if (!state.interactive || state.chrome?.managing == true) {
            control.motion?.cancel(); control.gather?.cancel(); control.held = false
            control.position = ids.indexOf(state.selectedGroupId).coerceAtLeast(0).toFloat()
            control.spread.snapTo(1f)
            state.updateMotion(false, state.selectedGroupId)
        }
    }
    DisposableEffect(state) {
        onDispose {
            control.motion?.cancel(); control.gather?.cancel()
            state.updateMotion(false, state.selectedGroupId)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).clipToBounds()) {
        val density = LocalDensity.current
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val topPx = with(density) { ShelfLayout.topReserve().roundToPx() }
        val bottomPx = with(density) { ShelfLayout.bottomReserve(maxHeight).roundToPx() }
        val visible = pages.mapIndexed { index, page ->
            Triple(page, ShelfOrbit.nearest(control.position, index, pages.size) - control.position, index)
        }.sortedBy { abs(it.second) }.take(3).sortedByDescending { abs(it.second) }
        Box(Modifier.fillMaxSize().drawWithContent {
            clipRect(top = topPx.toFloat()) { this@drawWithContent.drawContent() }
        }) {
            visible.forEach { (page, relative, _) ->
                key(page.id) {
                    val distance = abs(relative)
                    val opacity = if (pages.size == 2) (1f - distance * .96f).coerceIn(0f, 1f)
                        else (1f - distance * .23f).coerceIn(.3f, 1f)
                    val scale = (1f - distance * .1f).coerceIn(.78f, 1f)
                    ShelfPageView(
                        page, palette, state, listener, topPx, bottomPx,
                        Modifier.fillMaxSize().graphicsLayer {
                            translationX = ShelfOrbit.offsetX(relative, control.spread.value, w, h)
                            translationY = ShelfOrbit.offsetY(relative, control.spread.value, w, h)
                            scaleX = scale; scaleY = scale
                            transformOrigin = TransformOrigin(.46f, .46f)
                            alpha = opacity
                        },
                    )
                }
            }
        }
        val beginNow by rememberUpdatedState(::begin)
        val dragNow by rememberUpdatedState(::drag)
        val finishNow by rememberUpdatedState(::finish)
        val zone = Modifier.wheelDrag(state.interactive && pages.size > 1,
            { beginNow() }, { dragNow(it) }, { finishNow(it) })
        // Group motion owns header whitespace; book gestures continue to select/open within a cabin.
        Box(Modifier.align(Alignment.TopStart).width((maxWidth - 176.dp).coerceAtLeast(0.dp))
            .height(ShelfLayout.HeaderHeight).then(zone))
        Box(Modifier.padding(top = ShelfLayout.HeaderHeight).fillMaxWidth()
            .height(ShelfLayout.StripHeight).then(zone))
        ShelfHeader(colors, state.moving)
        if (!state.moving) {
            val name = pages.firstOrNull { it.id == selectedId }?.name.orEmpty()
            Text(name, color = colors.muted.copy(alpha = .15f), fontSize = 48.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 22.dp, top = ShelfLayout.topReserve() + 4.dp, end = 24.dp))
        }
        if (pages.size > 1) {
            WheelDial(colors, control.position, control.held, pages.size,
                state.interactive && state.chrome?.managing != true, ::begin, ::drag, ::finish,
                { step -> settle(control.position.roundToInt() + step) },
                Modifier.align(Alignment.CenterEnd))
        }
    }
}

@Composable
private fun ShelfHeader(colors: QuietColors, moving: Boolean) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val prefs = remember(context) { context.getSharedPreferences("shelf_display", Context.MODE_PRIVATE) }
    var flat by remember { mutableStateOf(prefs.getBoolean("flat", false)) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
            if (name == "flat") flat = prefs.getBoolean("flat", false)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    Row(Modifier.fillMaxWidth().height(ShelfLayout.HeaderHeight).background(colors.background)
        .padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("书架", color = colors.ink, fontSize = 18.sp, modifier = Modifier.weight(1f))
        Row(Modifier.clip(RoundedCornerShape(24.dp)).background(colors.paper).padding(3.dp)) {
            listOf("立体", "平面").forEachIndexed { index, label ->
                val active = flat == (index == 1)
                Box(Modifier.clip(RoundedCornerShape(21.dp)).background(if (active) colors.selected else colors.paper)
                    .clickable(enabled = !moving) {
                        prefs.edit().putBoolean("flat", index == 1).apply()
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    .semantics { selected = active }.padding(horizontal = 21.dp, vertical = 10.dp)) {
                    Text(label, color = if (active) colors.accent else colors.ink, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun ShelfPageView(page: ShelfPage, palette: Palette, state: ShelfPagerState,
    listener: ShelfView.Listener, topPx: Int, bottomPx: Int, modifier: Modifier) {
    AndroidView(factory = { context ->
        ShelfView(context, palette, PageListener(page.id, state, listener)).also { view ->
            view.setCabinPresentation(true)
            view.tag = PageBinding().apply { request = state.focusRequestId() }
            state.register(page.id, view)
        }
    }, modifier = modifier, onRelease = { view ->
        val focused = view.focusedBookId()
        if (focused >= 0L) state.rememberFocus(page.id, focused)
        state.unregister(page.id, view)
    }, update = { view ->
        val binding = view.tag as PageBinding
        view.setContentInsets(topPx, bottomPx)
        val hint = if (page.id == ShelfGroup.UNGROUPED_ID) "书架还是空的 · 点 + 导入" else "「${page.name}」还没有书"
        if (binding.hint != hint) { binding.hint = hint; view.setEmptyHint(hint) }
        if (binding.books != page.books) {
            binding.books = page.books
            view.setBooks(page.books, state.rememberedFocus(page.id))
        }
        if (state.isFreshRequest(binding.request)) {
            binding.request = state.focusRequestId(); view.focusBook(state.requestedBook())
        }
        val live = page.id == state.selectedGroupId && !state.moving && state.interactive
        view.isEnabled = live
        view.importantForAccessibility = if (live) View.IMPORTANT_FOR_ACCESSIBILITY_YES
            else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    })
}

private fun Modifier.wheelDrag(enabled: Boolean, start: () -> Unit, drag: (Float) -> Unit,
    end: (Float) -> Unit): Modifier = pointerInput(enabled) {
    if (!enabled) return@pointerInput
    val tracker = VelocityTracker()
    val unit = size.width * .38f
    detectDragGestures(onDragStart = { tracker.resetTracking(); start() },
        onDragEnd = { val v = tracker.calculateVelocity(); end((-v.x + v.y) / unit.coerceAtLeast(1f)) },
        onDragCancel = { end(0f) }) { change, delta ->
        tracker.addPosition(change.uptimeMillis, change.position)
        drag((-delta.x + delta.y) / unit.coerceAtLeast(1f)); change.consume()
    }
}

@Composable
private fun WheelDial(colors: QuietColors, position: Float, held: Boolean, count: Int, enabled: Boolean,
    start: () -> Unit, drag: (Float) -> Unit, finish: (Float) -> Unit,
    step: (Int) -> Unit, modifier: Modifier) {
    val enlargement by animateFloatAsState(if (held) 1.10f else 1f, tween(140), label = "dialHold")
    val currentStart by rememberUpdatedState(start)
    val currentDrag by rememberUpdatedState(drag)
    val currentFinish by rememberUpdatedState(finish)
    val height = if (LocalConfiguration.current.screenHeightDp < 520) 124.dp else 166.dp
    Canvas(modifier.width(height / 2 + 8.dp).height(height)
        .graphicsLayer { scaleX = enlargement; scaleY = enlargement; transformOrigin = TransformOrigin(1f, .5f) }
        .semantics {
            contentDescription = "分组转盘，第 ${ShelfOrbit.wrap(position.roundToInt(), count) + 1} 组，共 $count 组"
            customActions = listOf(CustomAccessibilityAction("上一组") { if (enabled) step(-1); enabled },
                CustomAccessibilityAction("下一组") { if (enabled) step(1); enabled })
        }.pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val center = Offset(size.width.toFloat(), size.height / 2f)
                fun angle(p: Offset) = atan2(p.y - center.y, p.x - center.x)
                var previous = angle(down.position)
                var velocity = 0f
                var released = false
                var previousTime = down.uptimeMillis
                currentStart(); down.consume()
                try {
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            released = true
                            if (change.uptimeMillis - previousTime > 100L) velocity = 0f
                            break
                        }
                        if (event.changes.count { it.pressed } > 1) break
                        val next = angle(change.position)
                        var delta = next - previous
                        while (delta > PI) delta -= (2 * PI).toFloat()
                        while (delta < -PI) delta += (2 * PI).toFloat()
                        val laneDelta = -delta / .23f
                        val dt = (change.uptimeMillis - previousTime).coerceAtLeast(1L) / 1000f
                        velocity = velocity * .45f + (laneDelta / dt).coerceIn(-18f, 18f) * .55f
                        currentDrag(laneDelta)
                        previous = next; previousTime = change.uptimeMillis
                        change.consume()
                    } while (true)
                } finally { currentFinish(if (released) velocity else 0f) }
            }
        }) {
        val center = Offset(size.width + 1.dp.toPx(), size.height / 2)
        val radius = size.height / 2 - 3.dp.toPx()
        drawCircle(colors.paper.copy(alpha = .97f), radius, center)
        drawArc(colors.hairline, 90f, 180f, false,
            topLeft = Offset(center.x - radius, center.y - radius), size = Size(radius * 2, radius * 2),
            style = Stroke(1.dp.toPx()))
        val fraction = position - floor(position)
        for (tick in -8..8) {
            val angle = PI.toFloat() + (tick - fraction) * .23f
            if (angle < PI / 2 || angle > PI * 1.5) continue
            val strong = abs(tick - fraction) < .36f
            val inner = radius - if (strong) 17.dp.toPx() else 11.dp.toPx()
            val outer = radius - 5.dp.toPx()
            val direction = Offset(cos(angle), sin(angle))
            drawLine(if (strong) colors.accent else colors.muted.copy(alpha = .5f),
                center + direction * inner, center + direction * outer,
                strokeWidth = if (strong) 2.8.dp.toPx() else 1.3.dp.toPx(), cap = StrokeCap.Round)
        }
        drawCircle(colors.accent, 3.dp.toPx(), Offset(center.x - radius + 24.dp.toPx(), center.y))
    }
}
