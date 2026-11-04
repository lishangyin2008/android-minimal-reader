package com.quietreader.app

import android.content.Context
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import zed.rainxch.rikkaui.components.ui.button.Button
import zed.rainxch.rikkaui.components.ui.button.ButtonSize
import zed.rainxch.rikkaui.components.ui.button.ButtonVariant
import zed.rainxch.rikkaui.components.ui.separator.Separator

/** One entry on the group rail. `count` is the number of books on that group's shelf. */
class ShelfGroupItem(val id: Long, val name: String, val count: Int)

/**
 * What the bottom-left panel shows for the selected book. `percent` is -1 while the text has not
 * been scanned yet; `chapters` is 0 when the book has no detectable chapters.
 */
class ShelfBookInfo(
    val bookId: Long,
    val groupId: Long,
    val title: String,
    val author: String,
    val readingMillis: Long,
    val percent: Int,
    val chapter: Int,
    val chapters: Int,
)

/** Called by the Compose chrome and the shelf pager; every call arrives on the UI thread. Implement it in MainActivity. */
interface ShelfChromeListener {
    /** The user moved to another group (pager landed, rail, or accessibility action). Never echoes host-driven selection. */
    fun onGroupSelected(groupId: Long)
    fun onCreateGroup(name: String)
    fun onRenameGroup(groupId: Long, name: String)
    fun onDeleteGroup(groupId: Long)
    /**
     * New order of the user-created groups, first to last. The built-in 未分组 (id 0) is never
     * in the list: it always stays first. Feed it to ShelfGroup.planOrder together with the stored ids.
     */
    fun onReorderGroups(orderedGroupIds: List<Long>)
    /** Moves the book currently selected on the shelf. */
    fun onMoveBook(groupId: Long)
    /** Opens explicit book selection and batch moves. */
    fun onOpenGroupManager()
    /** The "书源" button. The host decides what opens. */
    fun onSources()
    fun onAddDemoShelves()
    fun onClearDemoShelves()
}

/** Plain observable holder so Java can push data without touching Compose types. */
class ShelfChromeState {
    private var groupsState = mutableStateOf<List<ShelfGroupItem>>(emptyList())
    private var selectedState = mutableLongStateOf(0L)
    private var infoState = mutableStateOf<ShelfBookInfo?>(null)
    private var managingState = mutableStateOf(false)
    var choosing: Boolean by mutableStateOf(false)
    var moving: Boolean by mutableStateOf(false)
    var candidateGroupId: Long by mutableLongStateOf(0L)
    /**
     * Set by the shelf pager while it is attached: a tab tap goes through it so the cabins lower the
     * book, glide, and only then report [ShelfChromeListener.onGroupSelected]. Null means no pager is
     * attached, and tabs fall back to calling the listener directly.
     */
    var requestGroup: ((Long) -> Unit)? = null

    var groups: List<ShelfGroupItem>
        get() = groupsState.value
        set(value) { groupsState.value = value }
    var selectedGroupId: Long
        get() = selectedState.longValue
        set(value) { selectedState.longValue = value }
    var info: ShelfBookInfo?
        get() = infoState.value
        set(value) { infoState.value = value }
    var managing: Boolean
        get() = managingState.value
        set(value) { managingState.value = value }
}

/** Internal: the factories take the package-private Java [Palette]. Java callers use them unchanged. */
internal object ShelfChromeFactory {
    /**
     * The group name is now drawn by each ShelfView behind its books, so this layer has nothing
     * left to show. Kept so older call sites still compile; an empty, untouchable view.
     */
    @Deprecated("The group name is drawn by ShelfView; stop adding this layer.")
    @JvmStatic fun backdrop(context: Context, palette: Palette, state: ShelfChromeState): View =
        View(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
        }

    /**
     * Group-name row with the "分组" and "书源" buttons, the bottom-left info panel and the group
     * manager. Transparent and touch-transparent wherever it has nothing to show, so the shelf
     * pager underneath keeps every touch outside the buttons, the panel and the open manager.
     */
    @JvmStatic fun chrome(
        context: Context, palette: Palette, state: ShelfChromeState, listener: ShelfChromeListener,
    ): ComposeView = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
        setContent {
            val colors = remember(palette) { QuietColors(palette) }
            QuietTheme(colors) { ShelfChrome(colors, state, listener) }
        }
    }
}

@Composable
private fun ShelfChrome(colors: QuietColors, state: ShelfChromeState, listener: ShelfChromeListener) {
    val groups = state.groups
    val shownId = if (state.moving) state.candidateGroupId else state.selectedGroupId
    val selectedIndex = groups.indexOfFirst { it.id == shownId }.takeIf { it >= 0 }
        ?: groups.indexOfFirst { it.id == state.selectedGroupId }.coerceAtLeast(0)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = ShelfLayout.isCompact(maxHeight)
        GroupStrip(colors, state, groups, selectedIndex, listener)
        // Header and strip whitespace stay touch-transparent: the pager underneath owns the vertical drag there.
        val info = state.info
        if (info != null && !state.moving) {
            InfoPanel(
                colors, info, compact,
                Modifier.align(Alignment.BottomStart)
                    .padding(start = 22.dp, bottom = ShelfLayout.infoBottomMargin(maxHeight)),
            )
        }
        if (state.choosing) GroupChooser(colors, state, listener)
        if (state.managing) ManageSheet(colors, state, listener)
    }
}

/**
 * Group tabs under the header: one horizontally scrollable row of group names. A tap selects that
 * group directly (through the pager when attached). The tab row is only as wide as its tabs, so
 * the space after a short row and the whole header above stay touch-transparent and the pager
 * underneath receives the vertical group drag there. A row wider than the screen scrolls
 * horizontally and keeps its own touches.
 */
@Composable
private fun GroupStrip(
    colors: QuietColors,
    state: ShelfChromeState,
    groups: List<ShelfGroupItem>,
    selectedIndex: Int,
    listener: ShelfChromeListener,
) {
    val scroll = rememberScrollState()
    // Tab spans (start, width) inside the scrolled row, filled in by layout; read only to centre a tab.
    val spans = remember { mutableStateMapOf<Long, Pair<Int, Int>>() }
    var viewport by remember { mutableIntStateOf(0) }
    val shownId = groups.getOrNull(selectedIndex)?.id
    // Keep the highlighted tab centred as the candidate changes; a newer target cancels the older scroll.
    LaunchedEffect(shownId, groups.size, viewport, shownId?.let { spans[it] }) {
        val span = shownId?.let { spans[it] } ?: return@LaunchedEffect
        scroll.animateScrollTo(tabCentreScroll(span.first, span.second, viewport, scroll.maxValue))
    }
    val select: (Long) -> Unit = { id ->
        if (!state.managing) {
            val route = state.requestGroup
            if (route != null) route(id) else listener.onGroupSelected(id)
        }
    }
    Row(
        Modifier
            .padding(top = ShelfLayout.HeaderHeight)
            .fillMaxWidth()
            .height(ShelfLayout.StripHeight)
            .background(colors.background)
            .padding(start = 22.dp, end = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The scrolling row below is only as wide as its tabs (horizontalScroll sizes to content), so the
        // space after the last tab has no pointer node and the pager underneath still gets vertical drags.
        // Groups are few, so a plain scrolled Row is enough and avoids lazy-list measuring while the wheel turns.
        Box(Modifier.weight(1f).onSizeChanged { viewport = it.width }) {
            Row(
                Modifier
                    .horizontalScroll(scroll)
                    .semantics {
                        contentDescription = "分组标签，共 ${groups.size} 组"
                        if (groups.size > 1) customActions = listOf(
                            CustomAccessibilityAction("上一组") {
                                select(groups[ShelfOrbit.wrap(selectedIndex - 1, groups.size)].id); true
                            },
                            CustomAccessibilityAction("下一组") {
                                select(groups[ShelfOrbit.wrap(selectedIndex + 1, groups.size)].id); true
                            },
                        )
                    }
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                groups.forEachIndexed { index, group ->
                    GroupTab(
                        colors, group, index == selectedIndex,
                        Modifier.onGloballyPositioned {
                            val span = it.positionInParent().x.toInt() to it.size.width
                            if (spans[group.id] != span) spans[group.id] = span
                        },
                    ) { select(group.id) }
                }
            }
        }
        Button(text = "全部", onClick = { state.choosing = true }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
        Button(text = "分组", onClick = { state.managing = true }, variant = ButtonVariant.Outline, size = ButtonSize.Sm)
        Button(text = "书源", onClick = { listener.onSources() }, variant = ButtonVariant.Outline, size = ButtonSize.Sm)
    }
}

/**
 * One group tab. The touch target spans the whole strip height; the visible pill is smaller. Long names
 * end in an ellipsis (the selected tab gets more room) and are still read in full by screen readers.
 */
@Composable
private fun GroupTab(colors: QuietColors, group: ShelfGroupItem, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(ShelfLayout.StripHeight)
            .widthIn(min = 48.dp)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(if (selected) colors.selected else Color.Transparent)
                .padding(horizontal = 13.dp, vertical = 5.dp),
        ) {
            Text(
                text = group.name,
                color = if (selected) colors.accent else colors.ink,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = if (selected) 220.dp else 150.dp),
            )
        }
    }
}

/** Scroll offset that puts a tab spanning [start, start + width) in the middle of the viewport. */
internal fun tabCentreScroll(start: Int, width: Int, viewport: Int, maxScroll: Int): Int =
    (start + width / 2 - viewport / 2).coerceIn(0, maxScroll.coerceAtLeast(0))

/** Fixed bottom-left readout for the selected book. The compact form keeps landscape phones usable. */
@Composable
private fun InfoPanel(colors: QuietColors, info: ShelfBookInfo, compact: Boolean, modifier: Modifier) {
    val fraction = if (info.percent < 0) 0f else info.percent / 100f
    Column(
        modifier
            .width(if (compact) 210.dp else 236.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.background.copy(alpha = .96f))
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Text(
            text = info.title,
            color = colors.ink,
            fontSize = if (compact) 18.sp else 26.sp,
            fontWeight = FontWeight.Bold,
            maxLines = if (compact) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = if (compact) 22.sp else 31.sp,
        )
        if (info.author.isNotEmpty()) {
            Text(
                text = info.author, color = colors.muted, fontSize = if (compact) 14.sp else 18.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = if (compact) 1.dp else 3.dp),
            )
        }
        if (!compact) {
            Text(
                text = "累计 ${formatDuration(info.readingMillis)}",
                color = colors.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (compact) {
            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("累计 ${formatDuration(info.readingMillis)}", color = colors.muted, fontSize = 11.sp)
                Text(if (info.percent < 0) "进度 …" else "进度 ${info.percent}%", color = colors.ink, fontSize = 11.sp)
            }
        }
        Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!compact) {
                Text(
                    text = if (info.percent < 0) "进度 …" else "进度 ${info.percent}%",
                    color = colors.ink, fontSize = 12.sp,
                )
            }
            Text(
                text = if (info.chapters > 0) "第 ${info.chapter}/${info.chapters} 章" else "章节 —",
                color = colors.ink, fontSize = 12.sp,
            )
        }
        Box(
            Modifier.padding(top = if (compact) 5.dp else 8.dp).fillMaxWidth().height(3.dp)
                .clip(RoundedCornerShape(2.dp)).background(colors.hairline)
                .semantics { contentDescription = "阅读进度 ${if (info.percent < 0) 0 else info.percent}%" },
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(colors.accent))
        }
    }
}

internal fun formatDuration(millis: Long): String {
    if (millis <= 0L) return "0 分钟"
    val minutes = millis / 60_000L
    if (minutes < 1L) return "不足 1 分钟"
    val hours = minutes / 60L
    return if (hours == 0L) "$minutes 分钟" else "$hours 小时 ${minutes % 60L} 分钟"
}

private enum class InputMode { None, Create, Rename }

/** Group manager and "move this book" sheet. Solid card on a flat scrim. */
@Composable
private fun ManageSheet(colors: QuietColors, state: ShelfChromeState, listener: ShelfChromeListener) {
    var mode by remember { mutableStateOf(InputMode.None) }
    var targetId by remember { mutableLongStateOf(0L) }
    var draft by remember { mutableStateOf("") }
    var armedDelete by remember { mutableLongStateOf(-1L) }
    val groups = state.groups
    val info = state.info
    val stored = groups.filter { it.id != 0L }
    val hasUngrouped = groups.any { it.id == 0L }
    /** Swaps one user group with its neighbour and reports the whole new order. */
    fun move(index: Int, delta: Int) {
        val other = index + delta
        if (index !in stored.indices || other !in stored.indices) return
        val ids = stored.map { it.id }.toMutableList()
        val moved = ids.removeAt(index)
        ids.add(other, moved)
        armedDelete = -1L
        listener.onReorderGroups(ids)
    }
    Box(
        Modifier.fillMaxSize().background(colors.scrim)
            .clickable(interactionSource = null, indication = null) { state.managing = false },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .widthIn(max = 560.dp)
                .heightIn(max = (LocalConfiguration.current.screenHeightDp - 80).coerceAtLeast(120).dp)
                .clip(RoundedCornerShape(18.dp))
                .background(colors.paper)
                .border(1.dp, colors.hairline, RoundedCornerShape(18.dp))
                .clickable(interactionSource = null, indication = null) { }
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "分组管理", color = colors.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Button(text = "完成", onClick = { state.managing = false }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
            }
            Separator(Modifier.padding(vertical = 10.dp), color = colors.hairline)
            Button(text = "选择书籍 / 批量移动", onClick = {
                state.managing = false
                listener.onOpenGroupManager()
            }, variant = ButtonVariant.Outline, size = ButtonSize.Sm)
            if (info != null) {
                Text("把《${info.title}》移到", color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LazyColumn(Modifier.heightIn(max = 140.dp).padding(top = 6.dp)) {
                    items(groups, key = { it.id }) { group ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${group.name}（${group.count}）", color = colors.ink, fontSize = 14.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            )
                            if (group.id == info.groupId) {
                                Text("当前", color = colors.muted, fontSize = 12.sp)
                            } else {
                                Button(
                                    text = "移到这里", onClick = { listener.onMoveBook(group.id) },
                                    variant = ButtonVariant.Outline, size = ButtonSize.Sm,
                                )
                            }
                        }
                    }
                }
                Separator(Modifier.padding(vertical = 10.dp), color = colors.hairline)
            }
            Text("管理分组", color = colors.muted, fontSize = 12.sp)
            if (hasUngrouped) {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        ShelfGroup.UNGROUPED_NAME, color = colors.ink, fontSize = 14.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Text("固定在首位", color = colors.muted, fontSize = 12.sp)
                }
            }
            if (stored.isEmpty()) {
                Text("还没有自建分组", color = colors.muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 6.dp))
            }
            LazyColumn(Modifier.heightIn(max = 168.dp).padding(top = 4.dp)) {
                items(stored, key = { it.id }) { group ->
                    val index = stored.indexOf(group)
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            group.name, color = colors.ink, fontSize = 14.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { move(index, -1) }, label = "上移 ${group.name}",
                            variant = ButtonVariant.Ghost, size = ButtonSize.Sm, enabled = index > 0,
                        ) { Text("↑", color = if (index > 0) colors.ink else colors.muted, fontSize = 14.sp) }
                        Button(
                            onClick = { move(index, 1) }, label = "下移 ${group.name}",
                            variant = ButtonVariant.Ghost, size = ButtonSize.Sm, enabled = index < stored.lastIndex,
                        ) { Text("↓", color = if (index < stored.lastIndex) colors.ink else colors.muted, fontSize = 14.sp) }
                        Button(
                            text = "重命名",
                            onClick = { mode = InputMode.Rename; targetId = group.id; draft = group.name; armedDelete = -1L },
                            variant = ButtonVariant.Ghost, size = ButtonSize.Sm,
                        )
                        Button(
                            text = if (armedDelete == group.id) "确认删除" else "删除",
                            onClick = {
                                if (armedDelete == group.id) { armedDelete = -1L; listener.onDeleteGroup(group.id) }
                                else armedDelete = group.id
                            },
                            variant = if (armedDelete == group.id) ButtonVariant.Destructive else ButtonVariant.Ghost,
                            size = ButtonSize.Sm,
                        )
                    }
                }
            }
            if (armedDelete >= 0L) {
                Text("删除分组不会删除书，书会回到「未分组」", color = colors.muted, fontSize = 12.sp)
            }
            Separator(Modifier.padding(vertical = 10.dp), color = colors.hairline)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(text = "添加演示书架", onClick = { listener.onAddDemoShelves() },
                    variant = ButtonVariant.Outline, size = ButtonSize.Sm)
                Button(text = "清除演示数据", onClick = { listener.onClearDemoShelves() },
                    variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
            }
            Text("5 组原创演示书，每组 12 本；清除只移除演示数据。", color = colors.muted,
                fontSize = 11.sp, modifier = Modifier.padding(vertical = 6.dp))
            if (mode == InputMode.None) {
                Button(
                    text = "新建分组",
                    onClick = { mode = InputMode.Create; draft = ""; armedDelete = -1L },
                    variant = ButtonVariant.Default, size = ButtonSize.Sm,
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                            .border(1.dp, colors.hairline, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        if (draft.isEmpty()) {
                            Text(if (mode == InputMode.Create) "分组名称" else "新名称", color = colors.muted, fontSize = 14.sp)
                        }
                        BasicTextField(
                            value = draft,
                            onValueChange = { draft = it.take(ShelfGroup.MAX_NAME_LENGTH) },
                            singleLine = true,
                            textStyle = TextStyle(color = colors.ink, fontSize = 14.sp),
                            cursorBrush = SolidColor(colors.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Button(
                        text = "确定",
                        onClick = {
                            val name = draft.trim()
                            if (name.isNotEmpty()) {
                                if (mode == InputMode.Create) listener.onCreateGroup(name)
                                else listener.onRenameGroup(targetId, name)
                                mode = InputMode.None; draft = ""
                            }
                        },
                        variant = ButtonVariant.Default, size = ButtonSize.Sm,
                    )
                    Button(
                        text = "取消", onClick = { mode = InputMode.None; draft = "" },
                        variant = ButtonVariant.Ghost, size = ButtonSize.Sm,
                    )
                }
            }
        }
    }
}

/** Full names remain reachable even with many groups or large system text. */
@Composable
private fun GroupChooser(colors: QuietColors, state: ShelfChromeState, listener: ShelfChromeListener) {
    androidx.compose.ui.window.Dialog(onDismissRequest = { state.choosing = false }) {
        Column(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp - 100).coerceAtLeast(160).dp)
            .clip(RoundedCornerShape(18.dp)).background(colors.paper).padding(18.dp)) {
            Text("选择分组", color = colors.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(state.groups, key = { it.id }) { group ->
                    Row(Modifier.fillMaxWidth().selectable(
                        selected = group.id == state.selectedGroupId, role = Role.RadioButton,
                        onClick = {
                            state.choosing = false
                            val route = state.requestGroup
                            if (route != null) route(group.id) else listener.onGroupSelected(group.id)
                        }).padding(vertical = 14.dp)) {
                        Text(group.name, color = if (group.id == state.selectedGroupId) colors.accent else colors.ink,
                            fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Text("${group.count} 本", color = colors.muted, fontSize = 13.sp)
                    }
                }
            }
            Button(text = "关闭", onClick = { state.choosing = false }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
        }
    }
}
