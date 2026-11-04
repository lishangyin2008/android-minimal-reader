package com.quietreader.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.quietreader.app.SourceClient.Chapter
import com.quietreader.app.SourceClient.SearchResult
import com.quietreader.app.SourceLibrary.NetBook
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

// =====================================================================================================
// Java bridge. Everything below this banner up to "Controller" is the surface MainActivity touches.
// =====================================================================================================

/**
 * Callbacks from the 书源 screen into MainActivity. Every method is invoked on a thread named in its
 * own comment. No Kotlin default methods: a Java class must implement all of them.
 */
interface SourceImportListener {
    /**
     * BACKGROUND (IO) thread, so file and SQLite work is fine here; do not touch views. A web book was
     * fetched and is ready for the shelf. Store [NetBookImport.text] as UTF-8 with [NetBookImport.title] /
     * [NetBookImport.author] and return the new local book id. Return `<= 0` if the shelf refused it (the
     * screen then offers a retry and records nothing). Return [SourceUi.DUPLICATE] when identical content
     * is already on the shelf: nothing is linked, so an existing book is never tied to a source silently.
     * The screen links the returned id to its source itself. Refresh the shelf with runOnUiThread afterwards.
     */
    fun onBookReady(book: NetBookImport): Long

    /**
     * BACKGROUND (IO) thread. New chapters for an existing network book ([NetBookUpdate.bookId]). Append
     * [NetBookUpdate.text] to that book's stored text and return true. Return false when it could not
     * be applied; the chapters are then NOT recorded as imported and can be fetched again.
     */
    fun onBookUpdate(update: NetBookUpdate): Boolean

    /**
     * BACKGROUND thread (must be thread-safe, no UI access). True while the local book still exists on
     * the shelf; the 追更 list hides books for which this returns false.
     */
    fun hasBook(bookId: Long): Boolean

    /** MAIN thread. True when [onPickSourceFile] is wired; the 从文件导入 button is hidden otherwise. */
    fun supportsFilePicker(): Boolean

    /**
     * MAIN thread. The user pressed 从文件导入. Open the system document picker, read the (UTF-8, at most
     * 256 KB) file off the main thread and pass its text to [SourceUi.importJson].
     */
    fun onPickSourceFile()
}

/** A web book ready for BookStore. Plain fields so Java reads them directly. */
class NetBookImport(
    @JvmField val title: String,
    @JvmField val author: String,
    /** Chapters in order; each is "title\nbody\n\n". Plain UTF-16 text, at most 5,000,000 chars. */
    @JvmField val text: String,
    @JvmField val sourceId: String,
    @JvmField val detailUrl: String,
    @JvmField val chapters: List<Chapter>,
)

/** New chapters for a book already on the shelf. */
class NetBookUpdate(
    @JvmField val bookId: Long,
    /** Append verbatim to the existing text. Starts with a blank line separator. */
    @JvmField val text: String,
    @JvmField val chapterTitles: List<String>,
)

/** Entry points for MainActivity (Java: `SourceUi.createView(...)`, `SourceUi.handleBack(view)`). */
object SourceUi {
    /** Return value of [SourceImportListener.onBookReady] for "identical content is already on the shelf". */
    const val DUPLICATE: Long = -2L

    /** Dark flag taken from the activity's current night mode. */
    @JvmStatic
    fun createView(activity: Activity, onClose: Runnable, listener: SourceImportListener): View {
        val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return createView(activity, night == Configuration.UI_MODE_NIGHT_YES, onClose, listener)
    }

    /**
     * Builds the whole 书源 screen. Add the returned view to the activity; call [onClose] is run when the
     * user taps 返回 on the root page or [handleBack] finds nothing left to pop. The screen cancels all
     * work when the view is detached from the window; never reuse a detached view, create a new one.
     * Call on the main thread.
     */
    @JvmStatic
    fun createView(activity: Activity, dark: Boolean, onClose: Runnable, listener: SourceImportListener): View {
        ensureTreeOwners(activity)
        val host = SourceHostView(activity)
        val controller = SourceController(activity.applicationContext, dark, onClose, listener)
        host.controller = controller
        controller.bindLoginPresenter { source -> host.showSourceLogin(source, controller.dark) }
        val compose = ComposeView(activity)
        compose.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
        compose.setContent { SourceRoot(controller) }
        host.addView(compose, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        host.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                controller.close()
            }
        })
        controller.start()
        return host
    }

    /** Call from the activity's back handling. True = consumed (a sub page was popped); false = nothing to pop, you decide. */
    @JvmStatic
    fun handleBack(view: View?): Boolean {
        val host = view as? SourceHostView ?: return false
        if (host.handleBack()) return true
        return host.controller?.back() ?: false
    }

    /** Feed JSON text (from a picked file) into the import flow. Main thread; the work runs in the background. */
    @JvmStatic
    fun importJson(view: View?, json: String?) {
        (view as? SourceHostView)?.controller?.importText(json ?: "")
    }

    /** Switch colours without recreating the view. */
    @JvmStatic
    fun setDark(view: View?, dark: Boolean) {
        (view as? SourceHostView)?.controller?.dark = dark
    }

    /** Stop all work of this screen now (also happens on detach). */
    @JvmStatic
    fun close(view: View?) {
        val host = view as? SourceHostView ?: return
        host.dismissSourceLogin(notify = false)
        host.controller?.close()
    }

    /** BACKGROUND thread. Forget the source link of a deleted local book. */
    @JvmStatic
    fun unlinkBook(context: Context, bookId: Long): Boolean = SourceLibrary(context).remove(bookId)

    /**
     * BACKGROUND thread. Optional manual link, e.g. for a migration; the normal path links inside the screen
     * after [SourceImportListener.onBookReady] returns an id.
     */
    @JvmStatic
    @Throws(SourceRuleException::class)
    fun linkBook(context: Context, bookId: Long, book: NetBookImport): NetBook =
        SourceLibrary(context).link(bookId, book.sourceId, book.detailUrl, book.title, book.author, book.chapters)

    /**
     * ComposeView needs lifecycle + saved-state owners on the window. A ComponentActivity already has them;
     * for a plain Activity a minimal always-RESUMED owner is installed on the decor view.
     */
    private fun ensureTreeOwners(activity: Activity) {
        val decor = activity.window.decorView
        if (decor.findViewTreeLifecycleOwner() != null && decor.findViewTreeSavedStateRegistryOwner() != null) return
        val owner = FallbackOwner()
        if (decor.findViewTreeLifecycleOwner() == null) decor.setViewTreeLifecycleOwner(owner)
        if (decor.findViewTreeSavedStateRegistryOwner() == null) decor.setViewTreeSavedStateRegistryOwner(owner)
    }
}

internal class SourceHostView(context: Context) : FrameLayout(context) {
    var controller: SourceController? = null
    private var loginView: SourceLoginView? = null

    fun showSourceLogin(source: BookSource, dark: Boolean) {
        val target = resolveSourceLoginTarget(source)
        dismissSourceLogin(notify = false)
        lateinit var view: SourceLoginView
        view = SourceLoginView(
            context = context,
            sourceName = source.name,
            target = target,
            dark = dark,
            onClose = { dismissSourceLogin(view, notify = true) },
        )
        loginView = view
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun handleBack(): Boolean {
        val login = loginView ?: return false
        return login.handleBack()
    }

    fun dismissSourceLogin(notify: Boolean) {
        val view = loginView ?: return
        dismissSourceLogin(view, notify)
    }

    private fun dismissSourceLogin(view: SourceLoginView, notify: Boolean) {
        if (loginView !== view) return
        loginView = null
        removeView(view)
        view.destroyLoginView()
        if (notify) controller?.onLoginClosed()
    }

    override fun onDetachedFromWindow() {
        dismissSourceLogin(notify = false)
        super.onDetachedFromWindow()
    }
}

private class FallbackOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)

    init {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
}

// =====================================================================================================
// Controller: all state, all background work.
// =====================================================================================================

internal const val MAX_IMPORT_CHAPTERS = 500
internal const val MAX_IMPORT_CHARS = 5_000_000
private const val SEARCH_PARALLELISM = 3
/** Reading-text headings are normalized independently of the original remote metadata. */
internal fun chapterHeading(title: String, number: Int): String =
    NetworkChapterHeading.format(title, number)

/** Screen colours come from the shared app chrome [Palette] so 书源 matches shelf, nav and menu. */
internal class Palette2(val dark: Boolean) {
    private val p = Palette(dark)
    val bg = Color(p.background)
    val ink = Color(p.ink)
    val muted = Color(p.muted)
    val panel = Color(p.paper)
    /** Fill of disabled buttons. */
    val rim = Color(p.field)
    val accent = Color(p.accent)
    val onAccent = Color(p.onAccent)
    val danger = Color(p.danger)
    /** Fill for the selected row or chip. */
    val selected = Color(p.selected)
}

internal sealed class Route {
    object Home : Route()
    class Detail(val state: DetailState) : Route()
    class Preview(val state: PreviewState) : Route()
    class Edit(val state: EditState) : Route()
    class Switch(val state: SwitchState) : Route()
}

internal class Banner(val text: String, val error: Boolean)

internal enum class Phase { Loading, Done, Failed }

internal class SrcStatus(val id: String, val name: String, val phase: Phase, val count: Int, val message: String)

internal class DetailState(val source: BookSource, val result: SearchResult) {
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var chapters by mutableStateOf<List<Chapter>>(emptyList())
    var cached by mutableStateOf<Set<String>>(emptySet())
    var linked by mutableStateOf<NetBook?>(null)
    var addCount by mutableStateOf(30)
    var add by mutableStateOf<AddProgress?>(null)
}

/** One 加入书架 run. Fetched chapters stay in memory so a retry resumes instead of restarting. */
internal class AddProgress(val plan: List<Chapter>) {
    val fetched = ArrayList<Chapter>()
    val text = StringBuilder()
    var done by mutableStateOf(0)
    var current by mutableStateOf("")
    var running by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var truncated by mutableStateOf(false)
    var finished by mutableStateOf(false)
    var job: Job? = null
}

internal class PreviewState(val source: BookSource, val chapters: List<Chapter>, index: Int) {
    var index by mutableStateOf(index)
    var loading by mutableStateOf(true)
    var text by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var fromCache by mutableStateOf(false)
    var job: Job? = null
}

internal class EditState(val isNew: Boolean, text: String) {
    var text by mutableStateOf(text)
    var keyword by mutableStateOf("我")
    var busy by mutableStateOf(false)
    var lines by mutableStateOf<List<Pair<Boolean, String>>>(emptyList())
    var error by mutableStateOf<String?>(null)
    var job: Job? = null
}

internal class UpdateState {
    var busy by mutableStateOf(false)
    var message by mutableStateOf("")
    var error by mutableStateOf(false)
    var pending by mutableStateOf<List<Chapter>>(emptyList())
    var done by mutableStateOf(0)
    var total by mutableStateOf(0)
    var job: Job? = null
}

internal class SwitchState(val book: NetBook) {
    var busy by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var candidates by mutableStateOf<List<SearchResult>>(emptyList())
    var failures by mutableStateOf<List<String>>(emptyList())
    var chosen by mutableStateOf<SearchResult?>(null)
    var toc by mutableStateOf<List<Chapter>>(emptyList())
    var plan by mutableStateOf<SourceLibrary.SwitchPlan?>(null)
    var job: Job? = null
}

internal class SourceController(
    private val appContext: Context,
    dark: Boolean,
    private val onClose: Runnable,
    private val listener: SourceImportListener,
) {
    private val repo = SourceRepository(appContext)
    private val client = SourceClient(appContext)
    private val library = SourceLibrary(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false

    var dark by mutableStateOf(dark)
    val ui: Palette2 get() = Palette2(dark)

    val stack = mutableStateListOf<Route>(Route.Home)
    var tab by mutableStateOf(0)
    var banner by mutableStateOf<Banner?>(null)

    var sources by mutableStateOf<List<BookSource>>(emptyList())
    var cacheBytes by mutableStateOf(0L)
    var netBooks by mutableStateOf<List<NetBook>>(emptyList())
    val updates = HashMap<Long, UpdateState>()
    var updateTick by mutableStateOf(0)

    // import panel
    var importOpen by mutableStateOf(false)
    var importJsonText by mutableStateOf("")
    var importUrlText by mutableStateOf("")
    var importBusy by mutableStateOf(false)
    var pendingDelete by mutableStateOf<String?>(null)
    var clearConfirm by mutableStateOf(false)

    // search
    var query by mutableStateOf("")
    var statuses by mutableStateOf<List<SrcStatus>>(emptyList())
    var results by mutableStateOf<List<SearchResult>>(emptyList())
    var searched by mutableStateOf(false)
    var diagnosticsOpen by mutableStateOf(false)
    var networkTrace by mutableStateOf("")
    private val perSource = HashMap<String, List<SearchResult>>()
    private var searchToken = 0
    private var searchJob: Job? = null
    private var searchOrder: List<BookSource> = emptyList()
    private var detailJob: Job? = null
    private var loginPresenter: ((BookSource) -> Unit)? = null

    fun bindLoginPresenter(presenter: (BookSource) -> Unit) {
        loginPresenter = presenter
    }

    fun requestLogin(source: BookSource) {
        val presenter = loginPresenter
        if (presenter == null) {
            say("无法打开登录页", true)
            return
        }
        try {
            presenter(source)
        } catch (e: SourceLoginException) {
            say("无法打开登录页：${e.message}", true)
        } catch (_: Throwable) {
            say("无法打开登录页（界面初始化失败）", true)
        }
    }

    fun onLoginClosed() {
        if (!closed) say("登录页已关闭。可点「重试」继续搜索。")
    }

    fun toggleDiagnostics() {
        diagnosticsOpen = !diagnosticsOpen
        if (diagnosticsOpen) refreshNetworkTrace()
    }

    fun refreshNetworkTrace() {
        networkTrace = client.lastNetworkTrace()
    }

    fun filePickerAvailable(): Boolean = try { listener.supportsFilePicker() } catch (t: Throwable) { false }

    fun requestFilePick() {
        try {
            listener.onPickSourceFile()
        } catch (t: Throwable) {
            say("无法打开文件选择器", true)
        }
    }

    fun start() {
        reloadSources()
        reloadNetBooks()
    }

    fun close() {
        if (closed) return
        closed = true
        scope.cancel()
    }

    /** Pops one page. False when already on the root page and on its default tab. */
    fun back(): Boolean {
        if (stack.size > 1) {
            pop()
            return true
        }
        if (importOpen) {
            importOpen = false
            return true
        }
        return false
    }

    fun requestClose() {
        if (!back()) {
            close()
            onClose.run()
        }
    }

    fun pop() {
        if (stack.size <= 1) return
        when (val top = stack.removeAt(stack.size - 1)) {
            is Route.Detail -> {
                detailJob?.cancel()
                top.state.add?.job?.cancel()
                top.state.add?.running = false
            }
            is Route.Preview -> top.state.job?.cancel()
            is Route.Edit -> top.state.job?.cancel()
            is Route.Switch -> top.state.job?.cancel()
            else -> {}
        }
    }

    fun say(text: String, error: Boolean = false) {
        banner = Banner(text, error)
    }

    /** Local disk / database work on an IO thread. Not interrupted when the coroutine is cancelled. */
    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    /**
     * Blocking HTTP on an IO thread. Cancelling the coroutine interrupts that thread, and SourceClient
     * aborts the request on interrupt (CancelledException). Per-call, so one source's cancel never
     * touches another's request; the shared client is never put into its permanent cancelled state.
     */
    private suspend fun <T> net(block: () -> T): T = try {
        runInterruptible(Dispatchers.IO) { block() }
    } catch (e: SourceClient.CancelledException) {
        // SourceClient reports an interrupt as an IOException; without this a cancel would surface as an
        // ordinary "网络问题" and callers would carry on (e.g. append a partial update).
        throw CancellationException(e.message).also { it.initCause(e) }
    }

    private fun describe(t: Throwable): String = when (t) {
        is SourceRuleException -> t.message ?: "书源规则有误"
        is IOException -> "网络问题：" + (t.message ?: "请求失败")
        else -> "意外错误：" + (t.message ?: t.javaClass.simpleName)
    }

    // ------------------------------------------------------------------------------- sources

    fun reloadSources() {
        scope.launch {
            val loaded = try {
                io { Triple(repo.list(), repo.lastWarning(), client.cacheSizeBytes()) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                say("读取书源失败：" + describe(t), true)
                return@launch
            }
            sources = loaded.first
            cacheBytes = loaded.third
            if (loaded.second.isNotEmpty()) say(loaded.second, true)
        }
    }

    fun reloadNetBooks() {
        scope.launch {
            val books = try {
                io { library.list().filter { listener.hasBook(it.bookId) } }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                emptyList()
            }
            netBooks = books
        }
    }

    fun importText(json: String) {
        if (importBusy) return
        importBusy = true
        scope.launch {
            try {
                val result = io { repo.importJson(json) }
                say("导入成功：$result")
                importJsonText = ""
                importOpen = false
                reloadSources()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                say("导入失败，已有书源没有改动。" + describe(t), true)
            } finally {
                importBusy = false
            }
        }
    }

    fun importLink(url: String) {
        if (importBusy) return
        val link = url.trim()
        if (link.isEmpty()) {
            say("请先填写 https:// 开头的书源链接", true)
            return
        }
        importBusy = true
        scope.launch {
            try {
                val result = net { repo.importJson(client.fetchSourceJson(link)) }
                say("导入成功：$result")
                importUrlText = ""
                importOpen = false
                reloadSources()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                say("链接导入失败，已有书源没有改动。" + describe(t), true)
            } finally {
                importBusy = false
            }
        }
    }

    fun toggle(source: BookSource) {
        scope.launch {
            val ok = try { io { repo.setEnabled(source.id, !source.enabled) } } catch (c: CancellationException) { throw c } catch (t: Throwable) { false }
            if (!ok) say("无法修改「${source.name}」的启用状态", true)
            reloadSources()
        }
    }

    fun delete(source: BookSource) {
        pendingDelete = null
        scope.launch {
            val ok = try {
                io {
                    val removed = repo.remove(source.id)
                    if (removed) client.clearCache(source.id)
                    removed
                }
            } catch (c: CancellationException) { throw c } catch (t: Throwable) { false }
            say(if (ok) "已删除「${source.name}」" else "删除失败", !ok)
            reloadSources()
        }
    }

    fun clearAllCache() {
        clearConfirm = false
        scope.launch {
            try { io { client.clearCache() } } catch (c: CancellationException) { throw c } catch (t: Throwable) {}
            say("缓存已清空")
            reloadSources()
            for (route in stack) {
                if (route is Route.Detail) route.state.cached = emptySet()
            }
        }
    }

    fun clearSourceCache(source: BookSource) {
        scope.launch {
            try { io { client.clearCache(source.id) } } catch (c: CancellationException) { throw c } catch (t: Throwable) {}
            say("已清除「${source.name}」的缓存")
            reloadSources()
        }
    }

    fun openEditor(source: BookSource?) {
        val text = if (source == null) NEW_SOURCE_TEMPLATE else try { source.toJson().toString(2) } catch (e: JSONException) { "" }
        stack.add(Route.Edit(EditState(source == null, text)))
    }

    fun saveEdit(state: EditState) {
        if (state.busy) return
        state.busy = true
        state.error = null
        scope.launch {
            try {
                val result = io { repo.importJson(state.text) }
                say("已保存：$result")
                reloadSources()
                pop()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                state.error = describe(t) + "（原有书源未改动）"
            } finally {
                state.busy = false
            }
        }
    }

    /** Runs search → toc → chapter on the edited, unsaved rules and reports every stage. */
    fun testEdit(state: EditState) {
        if (state.busy) return
        state.busy = true
        state.error = null
        state.lines = emptyList()
        fun line(ok: Boolean, text: String) {
            state.lines = state.lines + Pair(ok, text)
        }
        state.job?.cancel()
        state.job = scope.launch {
            try {
                val source = try {
                    val trimmed = state.text.trim()
                    if (!trimmed.startsWith("{")) throw SourceRuleException("测试需要单个书源对象（以 { 开头）")
                    BookSource.fromJson(JSONObject(trimmed), "书源").withEnabled(true)
                } catch (e: JSONException) {
                    line(false, "JSON 格式错误：" + (e.message ?: ""))
                    return@launch
                } catch (e: SourceRuleException) {
                    line(false, "规则检查未通过：" + e.message)
                    return@launch
                }
                line(true, "规则格式正确：${source.name}")
                val hits = try {
                    net { client.search(source, state.keyword) }
                } catch (c: CancellationException) { throw c } catch (t: Throwable) {
                    line(false, "搜索「${state.keyword}」失败：" + describe(t))
                    return@launch
                }
                val first = hits.first()
                line(true, "搜索成功：${hits.size} 条，第一条《${first.title}》${if (first.author.isEmpty()) "" else " · " + first.author}")
                val toc = try {
                    net { client.chapters(source, first, true) }
                } catch (c: CancellationException) { throw c } catch (t: Throwable) {
                    line(false, "读取目录失败：" + describe(t))
                    return@launch
                }
                line(true, "目录成功：${toc.size} 章，首章「${toc.first().title}」")
                val body = try {
                    net { client.readChapter(source, toc.first(), true) }
                } catch (c: CancellationException) { throw c } catch (t: Throwable) {
                    line(false, "读取正文失败：" + describe(t))
                    return@launch
                }
                line(true, "正文成功：${body.length} 字。开头：" + body.take(40).replace('\n', ' '))
            } finally {
                state.busy = false
            }
        }
    }

    // --------------------------------------------------------------------------------- search

    fun search() {
        val q = query.trim()
        if (q.isEmpty()) {
            say("请输入书名或作者", true)
            return
        }
        val enabled = sources.filter { it.enabled }
        if (enabled.isEmpty()) {
            say("没有启用的书源，请先到「书源」页导入或启用", true)
            return
        }
        searchJob?.cancel()
        val token = ++searchToken
        searched = true
        perSource.clear()
        results = emptyList()
        searchOrder = enabled
        statuses = enabled.map { SrcStatus(it.id, it.name, Phase.Loading, 0, "") }
        val gate = Semaphore(SEARCH_PARALLELISM)
        searchJob = scope.launch {
            for (source in enabled) {
                launch { gate.withPermit { searchOne(source, q, token) } }
            }
        }
    }

    fun retrySearch(id: String) {
        val source = searchOrder.firstOrNull { it.id == id } ?: return
        val q = query.trim()
        val token = searchToken
        statuses = statuses.map { if (it.id == id) SrcStatus(it.id, it.name, Phase.Loading, 0, "") else it }
        scope.launch { searchOne(source, q, token) }
    }

    private suspend fun searchOne(source: BookSource, q: String, token: Int) {
        var hits: List<SearchResult> = emptyList()
        var failure: String? = null
        try {
            hits = net { client.search(source, q) }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            failure = describe(t)
        } finally {
            if (!closed) refreshNetworkTrace()
        }
        if (token != searchToken) return // a newer query owns the screen now
        statuses = statuses.map {
            if (it.id != source.id) it
            else if (failure != null) SrcStatus(it.id, it.name, Phase.Failed, 0, failure)
            else SrcStatus(it.id, it.name, Phase.Done, hits.size, "")
        }
        if (failure == null) perSource[source.id] = hits else perSource.remove(source.id)
        results = searchOrder.flatMap { perSource[it.id].orEmpty() }
    }

    // --------------------------------------------------------------------------------- detail

    fun openDetail(result: SearchResult) {
        val source = sources.firstOrNull { it.id == result.sourceId }
        if (source == null) {
            say("这个结果的书源已不存在", true)
            return
        }
        val state = DetailState(source, result)
        stack.add(Route.Detail(state))
        loadToc(state, false)
    }

    fun openBookDetail(book: NetBook) {
        val source = sources.firstOrNull { it.id == book.sourceId }
        if (source == null) {
            say("这本书的书源已被删除，请重新导入或换源", true)
            return
        }
        val state = DetailState(source, book.asSearchResult())
        stack.add(Route.Detail(state))
        loadToc(state, false)
    }

    fun loadToc(state: DetailState, refresh: Boolean) {
        detailJob?.cancel()
        state.loading = true
        state.error = null
        detailJob = scope.launch {
            try {
                val loaded = net {
                    val toc = client.chapters(state.source, state.result, refresh)
                    val cached = HashSet<String>()
                    for (c in toc) if (client.hasCachedChapter(state.source, c)) cached.add(c.url)
                    Triple(toc, cached, library.find(state.source.id, state.result.detailUrl))
                }
                state.chapters = loaded.first
                state.cached = loaded.second
                state.linked = loaded.third
                state.loading = false
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                state.error = describe(t)
                state.loading = false
            }
        }
    }

    fun openPreview(state: DetailState, index: Int) {
        val preview = PreviewState(state.source, state.chapters, index)
        stack.add(Route.Preview(preview))
        loadPreview(preview, false, state)
    }

    fun loadPreview(state: PreviewState, refresh: Boolean, detail: DetailState? = null) {
        state.job?.cancel()
        state.loading = true
        state.error = null
        val chapter = state.chapters[state.index]
        state.job = scope.launch {
            try {
                val pair = net {
                    val was = client.hasCachedChapter(state.source, chapter)
                    Pair(client.readChapter(state.source, chapter, refresh), was && !refresh)
                }
                state.text = pair.first
                state.fromCache = pair.second
                state.loading = false
                val target = detail ?: (stack.firstOrNull { it is Route.Detail } as? Route.Detail)?.state
                if (target != null && target.source.id == state.source.id) target.cached = target.cached + chapter.url
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                state.text = ""
                state.error = describe(t)
                state.loading = false
            }
        }
    }

    fun step(state: PreviewState, delta: Int) {
        val next = state.index + delta
        if (next < 0 || next >= state.chapters.size) return
        state.index = next
        loadPreview(state, false)
    }

    // ----------------------------------------------------------------------------- add to shelf

    fun startAdd(state: DetailState) {
        if (state.chapters.isEmpty()) return
        val count = minOf(state.addCount, state.chapters.size, MAX_IMPORT_CHAPTERS)
        val progress = AddProgress(state.chapters.take(count))
        state.add = progress
        runAdd(state, progress)
    }

    fun retryAdd(state: DetailState) {
        val progress = state.add ?: return
        if (!progress.running && !progress.finished) runAdd(state, progress)
    }

    fun cancelAdd(state: DetailState) {
        state.add?.job?.cancel()
        state.add = null
    }

    private fun runAdd(state: DetailState, progress: AddProgress) {
        progress.error = null
        progress.running = true
        progress.job?.cancel()
        progress.job = scope.launch {
            while (progress.fetched.size < progress.plan.size && !progress.truncated) {
                val chapter = progress.plan[progress.fetched.size]
                progress.current = chapter.title
                val body = try {
                    net { client.readChapter(state.source, chapter, false) }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    progress.error = "第 ${progress.fetched.size + 1} 章「${chapter.title}」获取失败：" + describe(t)
                    progress.running = false
                    return@launch
                }
                val head = chapterHeading(chapter.title, progress.fetched.size + 1)
                val addition = head.length + body.length + 3
                if (progress.text.length + addition > MAX_IMPORT_CHARS) {
                    progress.truncated = true
                    break
                }
                progress.text.append(head).append('\n').append(body).append("\n\n")
                progress.fetched.add(chapter)
                progress.done = progress.fetched.size
                state.cached = state.cached + chapter.url
            }
            if (progress.fetched.isEmpty()) {
                progress.error = "第一章就超过内存上限，无法加入书架"
                progress.running = false
                return@launch
            }
            val title = state.result.title.ifEmpty { "未命名" }
            val book = NetBookImport(
                title, state.result.author, progress.text.toString(), state.source.id,
                state.result.detailUrl, progress.fetched.toList(),
            )
            // Store + link must not be cut in half by a cancel: a stored book without its link could not be updated.
            var duplicate = false
            var linkFailure: String? = null
            val id = withContext(NonCancellable + Dispatchers.IO) {
                val newId = try { listener.onBookReady(book) } catch (t: Throwable) { -1L }
                if (newId == SourceUi.DUPLICATE) {
                    duplicate = true
                } else if (newId > 0L) {
                    try {
                        val existing = library.get(newId)
                        if (existing != null && (existing.sourceId != book.sourceId || existing.detailUrl != book.detailUrl)) {
                            throw SourceRuleException("这本书已关联到另一个书源，未覆盖")
                        }
                        state.linked = library.link(newId, book.sourceId, book.detailUrl, book.title, book.author, book.chapters)
                    } catch (t: Throwable) {
                        linkFailure = describe(t)
                    }
                }
                newId
            }
            if (duplicate) {
                progress.error = "书架里已有内容完全相同的书，没有重复加入，也没有把它关联到这个书源。"
                progress.running = false
                progress.finished = false
                return@launch
            }
            if (id <= 0L) {
                progress.error = "书架没有接收这本书（已获取的 ${progress.fetched.size} 章仍保留，可重试）"
                progress.running = false
                return@launch
            }
            progress.running = false
            progress.finished = true
            val total = state.chapters.size
            val partial = progress.fetched.size < total
            say(
                "已加入书架：《$title》${progress.fetched.size} 章" +
                    (if (partial) "。这只是部分内容（${progress.fetched.size}/$total 章），其余 ${total - progress.fetched.size} 章请到「追更」页检查并获取" else "") +
                    (if (progress.truncated) "（受内容上限限制）" else "") +
                    (if (linkFailure != null) "。注意：追更记录保存失败：$linkFailure" else ""),
                linkFailure != null,
            )
            reloadNetBooks()
        }
    }

    // --------------------------------------------------------------------------------- 追更

    fun updateOf(book: NetBook): UpdateState = updates.getOrPut(book.bookId) { UpdateState() }

    fun checkUpdate(book: NetBook) {
        val state = updateOf(book)
        if (state.busy) return
        if (book.pending != null) {
            state.error = true
            state.message = "有 ${book.pending.chapters.size} 章的更新尚未完成，请先点「恢复更新」"
            updateTick++
            return
        }
        state.busy = true
        state.error = false
        state.message = "正在检查目录…"
        state.job = scope.launch {
            try {
                val source = sources.firstOrNull { it.id == book.sourceId }
                    ?: throw SourceRuleException("这本书的书源已被删除，请重新导入或换源")
                val toc = net { client.chapters(source, book.asSearchResult(), true) }
                val fresh = SourceLibrary.newChapters(book, toc)
                state.pending = fresh
                state.message = if (fresh.isEmpty()) "已是最新（共 ${toc.size} 章）"
                else "发现 ${fresh.size} 章未获取" + if (fresh.size > MAX_IMPORT_CHAPTERS) "，每次最多获取 $MAX_IMPORT_CHAPTERS 章，可分批更新" else ""
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                state.error = true
                state.message = describe(t)
            } finally {
                state.busy = false
                updateTick++
            }
        }
    }

    fun applyUpdate(book: NetBook) {
        val state = updateOf(book)
        if (state.busy || (state.pending.isEmpty() && book.pending == null)) return
        val source = sources.firstOrNull { it.id == book.sourceId }
        if (source == null && book.pending == null) {
            state.error = true
            state.message = "这本书的书源已被删除，请重新导入或换源"
            updateTick++
            return
        }
        val plan = state.pending.take(MAX_IMPORT_CHAPTERS)
        state.busy = true
        state.error = false
        state.done = 0
        state.total = book.pending?.chapters?.size ?: plan.size
        state.job = scope.launch {
            val got = ArrayList<Chapter>()
            val text = StringBuilder("\n\n")
            var failure: String? = null
            try {
                // The stored record is the truth: a batch journaled earlier must be replayed first, unchanged.
                val current = io { library.get(book.bookId) } ?: book
                val journaled = current.pending
                if (journaled == null && source == null) {
                    state.error = true
                    state.message = "这本书的书源已被删除，请重新导入或换源"
                    return@launch
                }
                if (journaled != null) {
                    state.message = "正在恢复上次未完成的更新（${journaled.chapters.size} 章）"
                    state.total = journaled.chapters.size
                }
                for (chapter in if (journaled != null) emptyList() else plan) {
                    if (source == null) break
                    state.message = "正在获取：${chapter.title}"
                    val body = try {
                        net { client.readChapter(source, chapter, false) }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        failure = "第 ${got.size + 1} 个新章节「${chapter.title}」获取失败：" + describe(t)
                        break
                    }
                    // Continue the numbering of the chapters already in the book text.
                    val head = chapterHeading(chapter.title, current.localCount + got.size + 1)
                    if (text.length + head.length + body.length + 3 > MAX_IMPORT_CHARS) {
                        failure = "已达单次更新的内容上限，剩余章节请再次更新"
                        break
                    }
                    text.append(head).append('\n').append(body).append("\n\n")
                    got.add(chapter)
                    state.done = got.size
                }
                if (journaled == null && got.isEmpty()) {
                    state.error = true
                    state.message = failure ?: "没有获取到新章节"
                    return@launch
                }
                // Three steps across two stores, which are NOT atomic together: (1) journal the exact batch in
                // the library, (2) append that text to the book (BookStore ignores an identical tail), (3) record
                // the chapters and clear the journal. The journal survives a failure after (1) or (2); the retry
                // replays the same text instead of a freshly built batch. A cancel must not cut this in half.
                var problem: String? = null
                var recorded: NetBook? = null
                var batch: List<Chapter> = journaled?.chapters ?: got
                withContext(NonCancellable + Dispatchers.IO) {
                    var staged = journaled != null
                    if (!staged) {
                        try {
                            library.beginPending(book.bookId, got, text.toString())
                            staged = true
                        } catch (t: Throwable) {
                            problem = "无法保存更新记录，正文没有追加，可重试：" + describe(t)
                        }
                    }
                    if (staged) {
                        val payload = try { library.get(book.bookId)?.pending } catch (t: Throwable) { null }
                        if (payload == null) {
                            problem = "读不到已保存的更新记录，没有追加正文，可重试"
                        } else {
                            batch = payload.chapters
                            val applied = try {
                                listener.onBookUpdate(NetBookUpdate(book.bookId, payload.text, payload.titles()))
                            } catch (t: Throwable) { false }
                            if (!applied) {
                                problem = "书架没有接收更新。这批 ${payload.chapters.size} 章已暂存，点「恢复更新」会用同样的内容重试"
                            } else {
                                try {
                                    recorded = library.commitPending(book.bookId)
                                } catch (t: Throwable) {
                                    problem = "正文已追加，但追更记录保存失败（${describe(t)}）。这批内容已暂存，点「恢复更新」会重放同一内容，不会重复追加"
                                }
                            }
                        }
                    }
                }
                if (recorded != null) {
                    val doneSet = batch.map { it.url }.toSet()
                    state.pending = state.pending.filter { it.url !in doneSet }
                }
                state.error = problem != null || failure != null
                state.message = if (problem != null) problem!! else
                    "已追加 ${batch.size} 章" +
                        (if (failure != null) "。$failure" else "") +
                        (if (failure == null && state.pending.isNotEmpty()) "。还有 ${state.pending.size} 章未获取，可继续更新" else "")
                reloadNetBooks()
            } finally {
                state.busy = false
                updateTick++
            }
        }
    }

    // ------------------------------------------------------------------------------ switch source

    fun openSwitch(book: NetBook) {
        if (book.pending != null) {
            say("这本书有未完成的更新，请先点「恢复更新」再换源", true)
            return
        }
        val state = SwitchState(book)
        stack.add(Route.Switch(state))
        state.job = scope.launch {
            try {
                val enabled = sources.filter { it.enabled }
                if (enabled.isEmpty()) throw SourceRuleException("没有启用的书源")
                val failures = ArrayList<SourceClient.SourceFailure>()
                val hits = net { client.searchAll(enabled, book.title, failures) }
                state.candidates = hits.filter { !(it.sourceId == book.sourceId && it.detailUrl == book.detailUrl) }
                state.failures = failures.map { it.toString() }
                if (state.candidates.isEmpty()) state.error = "没有在其他书源找到《${book.title}》"
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                state.error = describe(t)
            } finally {
                state.busy = false
            }
        }
    }

    fun chooseSwitch(state: SwitchState, candidate: SearchResult) {
        val source = sources.firstOrNull { it.id == candidate.sourceId } ?: return
        state.job?.cancel()
        state.busy = true
        state.error = null
        state.chosen = candidate
        state.plan = null
        state.job = scope.launch {
            try {
                val toc = net { client.chapters(source, candidate, true) }
                state.toc = toc
                state.plan = SourceLibrary.planSwitch(state.book, toc)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                state.error = describe(t)
                state.chosen = null
            } finally {
                state.busy = false
            }
        }
    }

    fun confirmSwitch(state: SwitchState) {
        val chosen = state.chosen ?: return
        val plan = state.plan ?: return
        if (!plan.ok || state.busy) return
        state.busy = true
        scope.launch {
            try {
                io { library.switchSource(state.book.bookId, chosen.sourceId, chosen.detailUrl, state.toc) }
                updates.remove(state.book.bookId)
                say("已换源，之后追更将从「${plan.anchorTitle}」之后继续")
                reloadNetBooks()
                pop()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                state.error = describe(t)
            } finally {
                state.busy = false
            }
        }
    }

    companion object {
        const val NEW_SOURCE_TEMPLATE = """{
  "schema": 1,
  "id": "my-source-1",
  "name": "我的书源",
  "baseUrl": "https://example.org",
  "search": {
    "url": "https://example.org/search?q={query}",
    "list": "div.result-item",
    "title": "h3 > a",
    "author": "p.author",
    "detailUrl": "h3 > a@href"
  },
  "detail": { "tocUrl": "" },
  "toc": { "list": "ul.chapter-list > li > a" },
  "content": { "text": "div#chapter-content" }
}"""
    }
}

// =====================================================================================================
// Compose UI. Foundation only: no Material dependency.
// =====================================================================================================

@Composable
private fun Label(
    text: String,
    color: Color,
    size: Int = 15,
    bold: Boolean = false,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    lineHeight: Int = 0,
) {
    BasicText(
        text = text,
        modifier = modifier,
        maxLines = maxLines,
        style = TextStyle(
            color = color,
            fontSize = size.sp,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
            lineHeight = if (lineHeight > 0) lineHeight.sp else (size * 1.4f).sp,
        ),
    )
}

@Composable
private fun Btn(
    text: String,
    ui: Palette2,
    onClick: () -> Unit,
    enabled: Boolean = true,
    filled: Boolean = false,
    danger: Boolean = false,
) {
    val tone = if (danger) ui.danger else ui.accent
    val bg = if (filled) tone else ui.panel
    val fg = if (filled) ui.onAccent else tone
    Box(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) bg else ui.rim)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, if (enabled) fg else ui.muted, 14, true)
    }
}

@Composable
private fun Field(
    value: String,
    onChange: (String) -> Unit,
    ui: Palette2,
    hint: String,
    singleLine: Boolean,
    onSearch: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ui.panel)
            .padding(12.dp),
    ) {
        if (value.isEmpty()) Label(hint, ui.muted, 15)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = singleLine,
            textStyle = TextStyle(color = ui.ink, fontSize = 15.sp, lineHeight = 21.sp),
            cursorBrush = SolidColor(ui.accent),
            keyboardOptions = KeyboardOptions(imeAction = if (onSearch != null) ImeAction.Search else ImeAction.Default),
            keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Card(ui: Palette2, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val base = Modifier
        .fillMaxWidth()
        .padding(vertical = 4.dp)
        .clip(RoundedCornerShape(16.dp))
        .background(ui.panel)
    Column(
        modifier = (if (onClick != null) base.clickable(onClick = onClick) else base).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
internal fun SourceRoot(c: SourceController) {
    val ui = c.ui
    val route = c.stack.last()
    Column(
        Modifier
            .fillMaxSize()
            .background(ui.bg)
            .safeDrawingPadding(),
    ) {
        val title = when (route) {
            is Route.Home -> "书源与网络书"
            is Route.Detail -> "书籍详情"
            is Route.Preview -> "章节预览"
            is Route.Edit -> if (route.state.isNew) "新建书源" else "编辑书源"
            is Route.Switch -> "换源"
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Btn("返回", ui, { c.requestClose() })
            Label(title, ui.ink, 19, true)
        }
        val note = c.banner
        if (note != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(ui.panel)
                    .clickable { c.banner = null }
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Label(note.text, if (note.error) ui.danger else ui.accent, 14, modifier = Modifier.weight(1f))
                Label("关闭", ui.muted, 13)
            }
        }
        Box(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            when (route) {
                is Route.Home -> HomePage(c, ui)
                is Route.Detail -> DetailPage(c, ui, route.state)
                is Route.Preview -> PreviewPage(c, ui, route.state)
                is Route.Edit -> EditPage(c, ui, route.state)
                is Route.Switch -> SwitchPage(c, ui, route.state)
            }
        }
    }
}

@Composable
private fun HomePage(c: SourceController, ui: Palette2) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val names = listOf("搜索", "书源", "追更")
            names.forEachIndexed { i, name ->
                Btn(name, ui, { c.tab = i }, filled = c.tab == i)
            }
        }
        when (c.tab) {
            0 -> SearchTab(c, ui)
            1 -> SourcesTab(c, ui)
            else -> ShelfTab(c, ui)
        }
    }
}

@Composable
private fun SearchTab(c: SourceController, ui: Palette2) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(c.query, { c.query = it }, ui, "书名或作者", true, onSearch = { c.search() }, modifier = Modifier.weight(1f))
                Btn("搜索", ui, { c.search() }, filled = true)
            }
            Spacer(Modifier.height(6.dp))
            val enabled = c.sources.count { it.enabled }
            Label(
                if (c.sources.isEmpty()) "还没有书源，请到「书源」页导入。" else "将同时搜索 $enabled 个已启用的书源，单个失败不影响其他。",
                ui.muted, 13,
            )
            Spacer(Modifier.height(4.dp))
            Btn(if (c.diagnosticsOpen) "收起网络诊断" else "网络诊断", ui, { c.toggleDiagnostics() })
            if (c.diagnosticsOpen) {
                Spacer(Modifier.height(6.dp))
                Card(ui) {
                    Label("最近一次书源请求（已脱敏，包含失败与重定向）", ui.muted, 13)
                    Label(
                        c.networkTrace.ifEmpty { "目前还没有网络请求记录。" },
                        ui.ink,
                        12,
                        lineHeight = 18,
                    )
                    Btn("刷新诊断", ui, { c.refreshNetworkTrace() })
                }
            }
        }
        items(c.statuses, key = { "s" + it.id }) { status ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val text = when (status.phase) {
                    Phase.Loading -> "${status.name}：搜索中…"
                    Phase.Done -> "${status.name}：${status.count} 条结果"
                    Phase.Failed -> "${status.name}：${status.message}"
                }
                Label(text, if (status.phase == Phase.Failed) ui.danger else ui.muted, 13, modifier = Modifier.weight(1f))
                if (status.phase == Phase.Failed) {
                    val source = c.sources.firstOrNull { it.id == status.id }
                    if (source != null) Btn("登录", ui, { c.requestLogin(source) })
                    Btn("重试", ui, { c.retrySearch(status.id) })
                }
            }
        }
        if (c.searched && c.results.isEmpty() && c.statuses.none { it.phase == Phase.Loading }) {
            item { Label("没有可显示的结果。", ui.muted, 14, modifier = Modifier.padding(vertical = 10.dp)) }
        }
        items(c.results, key = { it.sourceId + "|" + it.detailUrl }) { hit ->
            val sourceName = c.sources.firstOrNull { it.id == hit.sourceId }?.name ?: hit.sourceId
            Card(ui, { c.openDetail(hit) }) {
                Label(hit.title, ui.ink, 16, true)
                Label((if (hit.author.isEmpty()) "作者未知" else hit.author) + " · 来源 " + sourceName, ui.muted, 13)
            }
        }
    }
}

@Composable
private fun SourcesTab(c: SourceController, ui: Palette2) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(if (c.importOpen) "收起导入" else "导入书源", ui, { c.importOpen = !c.importOpen }, filled = true)
                Btn("新建", ui, { c.openEditor(null) })
                if (c.filePickerAvailable()) Btn("从文件导入", ui, { listenerPick(c) })
            }
            if (c.importOpen) {
                Spacer(Modifier.height(8.dp))
                Label("粘贴书源 JSON（单个、数组或 {\"sources\":[…]}）", ui.muted, 13)
                Spacer(Modifier.height(4.dp))
                Field(c.importJsonText, { c.importJsonText = it }, ui, "{ \"baseUrl\": \"https://example.org\", … }", false, modifier = Modifier.heightIn(min = 120.dp))
                Spacer(Modifier.height(6.dp))
                Btn(if (c.importBusy) "导入中…" else "导入以上 JSON", ui, { c.importText(c.importJsonText) }, enabled = !c.importBusy, filled = true)
                Spacer(Modifier.height(10.dp))
                Label("或填写 HTTPS 链接，下载后再导入", ui.muted, 13)
                Spacer(Modifier.height(4.dp))
                Field(c.importUrlText, { c.importUrlText = it }, ui, "https://example.org/sources.json", true)
                Spacer(Modifier.height(6.dp))
                Btn(if (c.importBusy) "下载中…" else "从链接导入", ui, { c.importLink(c.importUrlText) }, enabled = !c.importBusy, filled = true)
                Spacer(Modifier.height(6.dp))
                Label(
                    "支持 Legado JSON 的简单 @css: 规则子集（搜索、目录、正文及详情页目录链接）。" +
                        "默认链式规则、脚本、XPath、JSONPath、自定义请求头与复杂请求暂不支持，" +
                        "导入时会指出具体字段和原因。搜索只取第一页，导入失败不会改动已有书源。",
                    ui.muted, 12,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("缓存 ${formatBytes(c.cacheBytes)}", ui.muted, 13, modifier = Modifier.weight(1f))
                if (c.clearConfirm) {
                    Btn("确认清空", ui, { c.clearAllCache() }, danger = true, filled = true)
                    Btn("取消", ui, { c.clearConfirm = false })
                } else {
                    Btn("清空缓存", ui, { c.clearConfirm = true }, enabled = c.cacheBytes > 0)
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        if (c.sources.isEmpty()) {
            item { Label("暂无书源。", ui.muted, 14, modifier = Modifier.padding(vertical = 10.dp)) }
        }
        items(c.sources, key = { it.id }) { source ->
            Card(ui) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(source.name, ui.ink, 16, true, modifier = Modifier.weight(1f))
                    Label(if (source.enabled) "已启用" else "已停用", if (source.enabled) ui.accent else ui.muted, 13)
                }
                Label(source.baseUrl, ui.muted, 12, maxLines = 1)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("登录", ui, { c.requestLogin(source) }, filled = true)
                    Btn(if (source.enabled) "停用" else "启用", ui, { c.toggle(source) })
                    Btn("编辑/测试", ui, { c.openEditor(source) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("清缓存", ui, { c.clearSourceCache(source) })
                }
                if (c.pendingDelete == source.id) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Label("删除此书源？", ui.danger, 14)
                        Btn("确认删除", ui, { c.delete(source) }, danger = true, filled = true)
                        Btn("取消", ui, { c.pendingDelete = null })
                    }
                } else {
                    Btn("删除", ui, { c.pendingDelete = source.id }, danger = true)
                }
            }
        }
    }
}

private fun listenerPick(c: SourceController) {
    c.requestFilePick()
}

@Composable
private fun ShelfTab(c: SourceController, ui: Palette2) {
    c.updateTick // read so the list recomposes after update state changes
    LazyColumn(Modifier.fillMaxSize()) {
        if (c.netBooks.isEmpty()) {
            item {
                Label("书架上还没有网络书。在「搜索」页打开一本书并点击加入书架。", ui.muted, 14, modifier = Modifier.padding(vertical = 10.dp))
            }
        }
        items(c.netBooks, key = { it.bookId }) { book ->
            val state = c.updateOf(book)
            val sourceName = c.sources.firstOrNull { it.id == book.sourceId }?.name ?: "书源已删除"
            Card(ui) {
                Label(book.title, ui.ink, 16, true)
                Label((if (book.author.isEmpty()) "作者未知" else book.author) + " · $sourceName · 已导入 ${book.localCount} 章", ui.muted, 13)
                if (book.pending != null) {
                    Label("有 ${book.pending.chapters.size} 章的更新未完成（已暂存），请点「恢复更新」。完成前不能换源。", ui.danger, 13)
                }
                if (state.message.isNotEmpty()) {
                    Label(state.message, if (state.error) ui.danger else ui.accent, 13)
                }
                if (state.busy && state.total > 0) Label("进度 ${state.done}/${state.total}", ui.muted, 13)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn(if (state.busy) "处理中…" else "检查更新", ui, { c.checkUpdate(book) }, enabled = !state.busy)
                    if (book.pending != null) {
                        Btn("恢复更新", ui, { c.applyUpdate(book) }, enabled = !state.busy, filled = true)
                    } else if (state.pending.isNotEmpty()) {
                        Btn(if (state.error) "重试更新" else "更新 ${state.pending.size} 章", ui, { c.applyUpdate(book) }, enabled = !state.busy, filled = true)
                    }
                    Btn("换源", ui, { c.openSwitch(book) }, enabled = !state.busy && book.pending == null)
                    Btn("目录", ui, { c.openBookDetail(book) })
                }
            }
        }
    }
}

@Composable
private fun DetailPage(c: SourceController, ui: Palette2, st: DetailState) {
    val add = st.add
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Label(st.result.title.ifEmpty { "未命名" }, ui.ink, 22, true)
            Spacer(Modifier.height(4.dp))
            Label((if (st.result.author.isEmpty()) "作者未知" else st.result.author) + " · 来源 " + st.source.name, ui.muted, 14)
            Spacer(Modifier.height(10.dp))
            if (st.loading) Label("正在读取目录…", ui.muted, 14)
            val error = st.error
            if (error != null) {
                Label(error, ui.danger, 14)
                Spacer(Modifier.height(6.dp))
                Btn("重试", ui, { c.loadToc(st, false) }, filled = true)
            }
            if (!st.loading && error == null) {
                Label("共 ${st.chapters.size} 章，已缓存 ${st.cached.size} 章", ui.muted, 13)
                Spacer(Modifier.height(8.dp))
                val linked = st.linked
                if (linked != null) {
                    val have = linked.chapters.map { it.url }.toSet()
                    val missing = st.chapters.count { it.url !in have }
                    Label("已在书架（已导入 ${linked.localCount} 章）。", ui.accent, 14)
                    if (missing > 0) {
                        Label(
                            "这是部分内容：目录共 ${st.chapters.size} 章，还有 $missing 章没有获取。到「追更」页点「检查更新」，再点更新继续获取（每次最多 $MAX_IMPORT_CHAPTERS 章）。",
                            ui.danger, 13,
                        )
                    }
                } else if (add == null) {
                    Label("加入书架的章节数", ui.muted, 13)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val full = minOf(st.chapters.size, MAX_IMPORT_CHAPTERS)
                        for (n in listOf(30, 100, full).distinct().filter { it <= full }) {
                            val label = when {
                                n == st.chapters.size -> "全部 $n 章"
                                n == full && n > 100 -> "前 $n 章（上限）"
                                else -> "前 $n 章"
                            }
                            Btn(label, ui, { st.addCount = n }, filled = st.addCount == n)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    val planned = minOf(st.addCount, st.chapters.size, MAX_IMPORT_CHAPTERS)
                    if (planned < st.chapters.size) {
                        Label(
                            "将先导入前 $planned 章，共 ${st.chapters.size} 章。这是部分内容，其余 ${st.chapters.size - planned} 章加入后可在「追更」页继续获取。",
                            ui.danger, 13,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    Btn("加入书架", ui, { c.startAdd(st) }, filled = true)
                    Spacer(Modifier.height(4.dp))
                    Label("会逐章下载并保存为纯文本，单次最多 $MAX_IMPORT_CHAPTERS 章。章节标题会写成「第N章 原标题」。目录页没有简介，不显示简介。", ui.muted, 12)
                }
                if (add != null && !add.finished) AddPanel(c, ui, st, add)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("刷新目录", ui, { c.loadToc(st, true) })
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        items(st.chapters.size, key = { st.chapters[it].url }) { index ->
            val chapter = st.chapters[index]
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { c.openPreview(st, index) }
                    .padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Label(chapter.title, ui.ink, 15, modifier = Modifier.weight(1f))
                Label(if (chapter.url in st.cached) "已缓存" else "未缓存", if (chapter.url in st.cached) ui.accent else ui.muted, 12)
            }
        }
    }
}

@Composable
private fun AddPanel(c: SourceController, ui: Palette2, st: DetailState, add: AddProgress) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label("正在获取 ${add.done}/${add.plan.size}" + if (add.current.isNotEmpty()) "：${add.current}" else "", ui.ink, 14)
        val error = add.error
        if (error != null) Label(error, ui.danger, 14)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (error != null || !add.running) Btn("重试", ui, { c.retryAdd(st) }, filled = true)
            Btn(if (add.running) "取消" else "放弃", ui, { c.cancelAdd(st) })
        }
    }
}

@Composable
private fun PreviewPage(c: SourceController, ui: Palette2, st: PreviewState) {
    val chapter = st.chapters[st.index]
    Column(Modifier.fillMaxSize()) {
        Label(chapter.title, ui.ink, 18, true)
        Spacer(Modifier.height(2.dp))
        Label(
            "第 ${st.index + 1}/${st.chapters.size} 章" + when {
                st.loading -> " · 加载中…"
                st.error != null -> ""
                st.fromCache -> " · 来自缓存"
                else -> " · 刚刚下载，已缓存"
            },
            ui.muted, 13,
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("上一章", ui, { c.step(st, -1) }, enabled = st.index > 0)
            Btn("下一章", ui, { c.step(st, 1) }, enabled = st.index < st.chapters.size - 1)
            Btn("重新下载", ui, { c.loadPreview(st, true) }, enabled = !st.loading)
        }
        Spacer(Modifier.height(8.dp))
        val error = st.error
        if (error != null) {
            Label(error, ui.danger, 14)
            Spacer(Modifier.height(6.dp))
            Btn("重试", ui, { c.loadPreview(st, false) }, filled = true)
        } else if (!st.loading) {
            val paragraphs = st.text.split('\n')
            LazyColumn(Modifier.fillMaxSize()) {
                items(paragraphs.size, key = { it }) { i ->
                    Label(paragraphs[i], ui.ink, 17, lineHeight = 27, modifier = Modifier.padding(vertical = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun EditPage(c: SourceController, ui: Palette2, st: EditState) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Label("规则 JSON（保存时会完整校验，失败不会改动已有书源）", ui.muted, 13)
        Label(
            "登录地址 loginUrl 可选，必须是 HTTPS；留空时使用 baseUrl。字符集 charset 可填 auto、UTF-8、GBK 或 GB18030。可直接编辑下方 JSON。",
            ui.muted,
            12,
        )
        Spacer(Modifier.height(4.dp))
        Field(st.text, { st.text = it }, ui, "书源 JSON", false, modifier = Modifier.heightIn(min = 240.dp))
        Spacer(Modifier.height(8.dp))
        val error = st.error
        if (error != null) {
            Label(error, ui.danger, 14)
            Spacer(Modifier.height(6.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(if (st.busy) "处理中…" else "保存", ui, { c.saveEdit(st) }, enabled = !st.busy, filled = true)
            Btn("取消", ui, { c.pop() })
        }
        Spacer(Modifier.height(14.dp))
        Label("规则测试（使用上方未保存的规则，依次访问搜索、目录、正文）", ui.muted, 13)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(st.keyword, { st.keyword = it }, ui, "测试关键词", true, modifier = Modifier.weight(1f))
            Btn(if (st.busy) "测试中…" else "开始测试", ui, { c.testEdit(st) }, enabled = !st.busy)
        }
        Spacer(Modifier.height(6.dp))
        for ((ok, text) in st.lines) {
            Label((if (ok) "✓ " else "✗ ") + text, if (ok) ui.accent else ui.danger, 14, modifier = Modifier.padding(vertical = 3.dp))
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SwitchPage(c: SourceController, ui: Palette2, st: SwitchState) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Label("《${st.book.title}》换源", ui.ink, 18, true)
            Spacer(Modifier.height(4.dp))
            Label("在其他书源搜索同名书，以本地最后一章「${st.book.lastLocalTitle}」（共 ${st.book.localCount} 章）为锚点，在新书源中必须找到唯一同名章节，否则拒绝换源。已有正文不会改动。", ui.muted, 13)
            Spacer(Modifier.height(8.dp))
            if (st.busy) Label("处理中…", ui.muted, 14)
            val error = st.error
            if (error != null) Label(error, ui.danger, 14)
            for (failure in st.failures) Label(failure, ui.muted, 12)
            val plan = st.plan
            val chosen = st.chosen
            if (plan != null && chosen != null) {
                Card(ui) {
                    if (plan.ok) {
                        Label("新书源：${c.sources.firstOrNull { it.id == chosen.sourceId }?.name ?: chosen.sourceId}", ui.ink, 15, true)
                        Label("已导入章节名匹配 ${plan.matchedCount}/${plan.importedCount}，对应到「${plan.anchorTitle}」", ui.ink, 14)
                        Label("之后可追更 ${plan.pending.size} 章", ui.ink, 14)
                        if (plan.matchedCount * 2 < plan.importedCount) {
                            Label("匹配率偏低，两个书源的章节命名可能不同，请确认后再换。", ui.danger, 13)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Btn("确认换源", ui, { c.confirmSwitch(st) }, enabled = !st.busy, filled = true)
                            Btn("重选", ui, { st.chosen = null; st.plan = null })
                        }
                    } else {
                        Label(plan.message, ui.danger, 14)
                        Btn("重选", ui, { st.chosen = null; st.plan = null })
                    }
                }
            }
        }
        if (st.plan == null) {
            items(st.candidates, key = { it.sourceId + "|" + it.detailUrl }) { hit ->
                val sourceName = c.sources.firstOrNull { it.id == hit.sourceId }?.name ?: hit.sourceId
                Card(ui, { if (!st.busy) c.chooseSwitch(st, hit) }) {
                    Label(hit.title, ui.ink, 16, true)
                    Label((if (hit.author.isEmpty()) "作者未知" else hit.author) + " · 来源 " + sourceName, ui.muted, 13)
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0)
}
