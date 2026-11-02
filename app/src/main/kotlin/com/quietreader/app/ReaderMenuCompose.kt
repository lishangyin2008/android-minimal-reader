package com.quietreader.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.Text
import zed.rainxch.rikkaui.components.ui.button.Button
import zed.rainxch.rikkaui.components.ui.button.ButtonSize
import zed.rainxch.rikkaui.components.ui.button.ButtonVariant
import kotlin.math.roundToInt

/** What the reader menu asks of ReaderView. Mirrors ReaderMenu.Host so the Java side stays a thin adapter. */
interface ReaderMenuActions {
    fun dismiss()
    fun previous()
    fun next()
    fun seek(fraction: Float)
    fun chapterAt(fraction: Float): String
    fun directory()
    fun layout()
    fun theme()
    fun bookmark()
}

/** SAM for Java callers: receives each integer the settings slider settles on. */
fun interface IntChange {
    fun apply(value: Int)
}

/** Internal: it carries the package-private Java [Palette]. ReaderMenu.java uses it as before. */
internal class ReaderMenuState(
    palette: Palette,
    chapterLabel: String,
    fraction: Float,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
) {
    var palette: Palette by mutableStateOf(palette)
    var chapterLabel: String by mutableStateOf(chapterLabel)
    var fraction: Float by mutableFloatStateOf(fraction)
}

internal object ReaderMenuFactory {
    /** Home page of the reader menu: chapter, progress slider, previous/next, four actions. */
    @JvmStatic fun home(context: Context, state: ReaderMenuState, actions: ReaderMenuActions): ComposeView =
        ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
            setContent {
                val colors = remember(state.palette) { QuietColors(state.palette) }
                QuietTheme(colors) { MenuHome(colors, state, actions) }
            }
        }

    /** One labelled Miuix slider for the layout page. `onChange` fires on every integer step. */
    @JvmStatic fun slider(
        context: Context, palette: Palette, label: String, minimum: Int, maximum: Int,
        value: Int, unit: String, onChange: IntChange,
    ): ComposeView = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
        setContent {
            val colors = remember(palette) { QuietColors(palette) }
            QuietTheme(colors) {
                LabelledSlider(colors, label, minimum, maximum, value, unit, onChange)
            }
        }
    }
}

@Composable
private fun MenuHome(colors: QuietColors, state: ReaderMenuState, actions: ReaderMenuActions) {
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(state.fraction) }
    var startValue by remember { mutableFloatStateOf(state.fraction) }
    var dragLabel by remember { mutableStateOf(state.chapterLabel) }
    val shownFraction = if (dragging) dragValue else state.fraction
    val shownLabel = if (dragging) dragLabel else state.chapterLabel
    val percent = (shownFraction.coerceIn(0f, 1f) * 100).roundToInt()
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = shownLabel,
                color = colors.ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(text = "$percent%", color = colors.muted, fontSize = 13.sp, modifier = Modifier.padding(start = 12.dp))
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                text = "‹", onClick = { actions.previous() }, variant = ButtonVariant.Outline,
                size = ButtonSize.Sm, enabled = state.hasPrevious,
            )
            Slider(
                value = shownFraction.coerceIn(0f, 1f),
                onValueChange = { value ->
                    if (!dragging) { dragging = true; startValue = state.fraction }
                    dragValue = value
                    dragLabel = actions.chapterAt(value)
                },
                onValueChangeFinished = {
                    if (dragging) {
                        dragging = false
                        if (dragValue != startValue) actions.seek(dragValue)
                    }
                },
                colors = SliderDefaults.sliderColors(
                    foregroundColor = colors.accent,
                    backgroundColor = colors.hairline,
                    thumbColor = colors.accent,
                ),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = "阅读进度" },
            )
            Button(
                text = "›", onClick = { actions.next() }, variant = ButtonVariant.Outline,
                size = ButtonSize.Sm, enabled = state.hasNext,
            )
        }
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MenuAction("目录", "章节目录", Modifier.weight(1f)) { actions.directory() }
            MenuAction("排版", "字号与排版", Modifier.weight(1f)) { actions.layout() }
            MenuAction("主题", "阅读主题", Modifier.weight(1f)) { actions.theme() }
            MenuAction("书签", "书签", Modifier.weight(1f)) { actions.bookmark() }
        }
    }
}

@Composable
private fun MenuAction(label: String, description: String, modifier: Modifier, onClick: () -> Unit) {
    Button(
        text = label,
        onClick = onClick,
        variant = ButtonVariant.Secondary,
        modifier = modifier.semantics { contentDescription = description },
    )
}

@Composable
private fun LabelledSlider(
    colors: QuietColors, label: String, minimum: Int, maximum: Int, initial: Int, unit: String, onChange: IntChange,
) {
    var value by remember { mutableIntStateOf(initial.coerceIn(minimum, maximum)) }
    Column(Modifier.fillMaxWidth()) {
        Text(text = "$label  $value$unit", color = colors.ink, fontSize = 15.sp)
        Slider(
            value = value.toFloat(),
            onValueChange = { raw ->
                val next = raw.roundToInt().coerceIn(minimum, maximum)
                if (next != value) { value = next; onChange.apply(next) }
            },
            valueRange = minimum.toFloat()..maximum.toFloat(),
            steps = (maximum - minimum - 1).coerceAtLeast(0),
            colors = SliderDefaults.sliderColors(
                foregroundColor = colors.accent,
                backgroundColor = colors.hairline,
                thumbColor = colors.accent,
            ),
            modifier = Modifier.padding(top = 4.dp).semantics { contentDescription = label },
        )
    }
}
