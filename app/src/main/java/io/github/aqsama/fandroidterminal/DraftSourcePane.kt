// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.graphics.Paint
import android.graphics.Typeface
import android.text.format.Formatter
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// A page can split a long line. Count the immutable prefix once on entering that
// page, not on each caret move. Columns count Unicode code points, not UTF-16 units.
internal class PageOrigin(text: String, start: Int) {
    val line: Int
    val column: Int

    init {
        var breaks = 0
        var last = 0
        for (i in 0 until start) {
            if (text[i] == '\n' || (text[i] == '\r' && text.getOrNull(i + 1) != '\n')) {
                breaks++
                last = i + 1
            }
        }
        line = breaks + 1
        column = text.codePointCount(last, start) + 1
    }
}

@Composable
internal fun DraftSourcePane(
    value: TextFieldValue,
    edit: (TextFieldValue) -> Unit,
    readOnly: Boolean,
    origin: PageOrigin,
    filename: String,
    bytes: Int,
    showStatus: Boolean,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val text = value.text
    val lines = remember(text) {
        buildList<Int> {
            add(0)
            text.forEachIndexed { index, c ->
                if (c == '\n' || (c == '\r' && text.getOrNull(index + 1) != '\n')) add(index + 1)
            }
        }
    }
    val caret = value.selection.end
    val current = lines.indexOfLast { it <= caret }
    val column = (if (current == 0) origin.column else 1) + text.codePointCount(lines[current], caret)
    val label = stringResource(R.string.file_contents)
    val density = LocalDensity.current
    val numbers = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.RIGHT
            textSize = with(density) { 12.sp.toPx() }
        }
    }
    val gutter = with(density) {
        numbers.measureText((origin.line + lines.lastIndex).toString()).toDp() + 18.dp
    }.coerceAtLeast(34.dp)
    val syntax = remember(filename, colors.primary, colors.tertiary) {
        sourceAccents(filename, colors)
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val scroll = remember { ScrollState(0) }
    val inset = 12.dp
    // This viewport scrolls the text and gutter together. The field is measured
    // at its full page height, so its internal scroller never has a range.
    LaunchedEffect(caret, layout, scroll.viewportSize) {
        val result = layout ?: return@LaunchedEffect
        if (result.layoutInput.text.text != text || scroll.viewportSize == 0 || !value.selection.collapsed) return@LaunchedEffect
        val cursor = result.getCursorRect(caret)
        val bottom = cursor.bottom.toInt() + 2 * with(density) { inset.roundToPx() }
        when {
            cursor.top < scroll.value -> scroll.scrollTo(cursor.top.toInt())
            bottom > scroll.value + scroll.viewportSize -> scroll.scrollTo(bottom - scroll.viewportSize)
        }
    }
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerLow) {
        Column {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                BasicTextField(value, edit, readOnly = readOnly,
                    modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll)
                        .semantics { contentDescription = label }
                        .drawBehind {
                            val rail = gutter.toPx()
                            drawRect(colors.surfaceContainer, size = Size(rail, size.height))
                            val result = layout ?: return@drawBehind
                            if (result.layoutInput.text.text != text) return@drawBehind
                            val y = inset.roundToPx().toFloat()
                            val active = result.getLineForOffset(caret)
                            val top = y + result.getLineTop(active)
                            val height = result.getLineBottom(active) - result.getLineTop(active)
                            drawRect(colors.primary.copy(alpha = .09f), Offset(0f, top), Size(size.width, height))
                            drawRect(colors.primary, Offset(0f, top), Size(3.dp.toPx(), height))
                            // Use the real baselines, including soft wraps and fallback fonts.
                            // Line numbers are paint only; never part of selection or clipboard.
                            var previous = -1
                            lines.forEachIndexed { i, start ->
                                val row = result.getLineForOffset(start)
                                if (row != previous) {
                                    numbers.color = (if (i == current) colors.primary else colors.onSurfaceVariant).toArgb()
                                    drawContext.canvas.nativeCanvas.drawText((origin.line + i).toString(),
                                        rail - 8.dp.toPx(), y + result.getLineBaseline(row), numbers)
                                    previous = row
                                }
                            }
                        }
                        .padding(start = gutter + 10.dp, top = inset, end = 10.dp, bottom = inset),
                    onTextLayout = { layout = it },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr,
                        fontSize = 15.sp, lineHeight = 23.sp, color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    visualTransformation = syntax,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false))
            }
            if (showStatus) {
                Row(Modifier.fillMaxWidth().background(colors.surfaceContainerHigh)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.project_editor_position, origin.line + current, column),
                        color = colors.onSurface, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Text(ltr("UTF-8  ·  " + Formatter.formatShortFileSize(LocalContext.current, bytes.toLong()) + " / 1 MiB"),
                        Modifier.weight(1f), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// Lightweight lexical accents, not a parser. Only inspect this bounded page,
// cap span count for dense generated sources and never rewrite a code unit.
private val sourceTokens = Regex(
    """("[^"\r\n]*"|'[^'\r\n]*')|\b(?:fun|val|var|class|def|if|else|for|while|return|import|from|const|let|function|export|in|true|false|null)\b"""
)

private fun sourceAccents(filename: String, colors: ColorScheme): VisualTransformation {
    if (filename.substringAfterLast('.', "").lowercase() !in
        setOf("kt", "kts", "java", "js", "ts", "py", "sh", "bash", "c", "cpp", "h", "go", "rs", "json")
    ) return VisualTransformation.None
    return VisualTransformation { source ->
        val display = AnnotatedString.Builder(source)
        sourceTokens.findAll(source.text).take(256).forEach { match ->
            val color = if (match.value.first().isLetter()) colors.primary else colors.tertiary
            display.addStyle(SpanStyle(color), match.range.first, match.range.last + 1)
        }
        TransformedText(display.toAnnotatedString(), OffsetMapping.Identity)
    }
}
