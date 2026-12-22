package br.local.central

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal sealed interface MarkBlock {
    data class Paragraph(val text: String) : MarkBlock
    data class Heading(val level: Int, val text: String) : MarkBlock
    data class Bullet(val depth: Int, val mark: String, val text: String) : MarkBlock
    data class Quote(val text: String) : MarkBlock
    data class Code(val language: String, val text: String) : MarkBlock
    data class Table(val rows: List<List<String>>) : MarkBlock
    data object Rule : MarkBlock
}

private val Fence = Regex("^\\s*(`{3,}|~{3,})\\s*([^`\\s]*).*$")
private val Header = Regex("^(#{1,6})\\s+(.*?)\\s*#*$")
private val Item = Regex("^(\\s*)([-*+]|\\d{1,4}[.)])\\s+(.*)$")
private val Divider = Regex("^\\s*([-*_])(?:\\s*\\1){2,}\\s*$")
private val TableRule = Regex("^\\s*\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$")

/** The subset agents write. Unclosed syntax is normal while an answer is still arriving. */
internal fun parseMarkdown(source: String): List<MarkBlock> {
    val blocks = ArrayList<MarkBlock>()
    val paragraph = StringBuilder()
    fun flush() {
        if (paragraph.isNotBlank()) blocks += MarkBlock.Paragraph(paragraph.toString().trim())
        paragraph.clear()
    }
    val lines = source.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val fence = Fence.find(line)
        if (fence != null) {
            flush()
            val end = fence.groupValues[1]
            val code = ArrayList<String>()
            i++
            while (i < lines.size && !(lines[i].trim().startsWith(end) && lines[i].trim().all { it == end[0] })) code += lines[i++]
            blocks += MarkBlock.Code(fence.groupValues[2], code.joinToString("\n"))
            i++
            continue
        }
        if ('|' in line && i + 1 < lines.size && '|' in lines[i + 1] && TableRule.matches(lines[i + 1])) {
            flush()
            val rows = arrayListOf(cells(line))
            i += 2
            while (i < lines.size && '|' in lines[i]) rows += cells(lines[i++])
            blocks += MarkBlock.Table(rows)
            continue
        }
        val header = Header.find(line)
        val item = Item.find(line)
        when {
            line.isBlank() -> flush()
            header != null -> { flush(); blocks += MarkBlock.Heading(header.groupValues[1].length, header.groupValues[2]) }
            Divider.matches(line) -> { flush(); blocks += MarkBlock.Rule }
            item != null -> {
                flush()
                val (space, mark, text) = item.destructured
                blocks += MarkBlock.Bullet((space.replace("\t", "  ").length / 2).coerceAtMost(4),
                    if (mark[0].isDigit()) mark else "•", text)
            }
            line.trimStart().startsWith(">") -> {
                flush()
                val text = line.trimStart().removePrefix(">").trim()
                val last = blocks.lastOrNull()
                if (last is MarkBlock.Quote) blocks[blocks.lastIndex] = MarkBlock.Quote("${last.text}\n$text") else blocks += MarkBlock.Quote(text)
            }
            else -> {
                val last = blocks.lastOrNull()
                // An indented line continues the list item above it.
                if (paragraph.isEmpty() && last is MarkBlock.Bullet && line.startsWith("  ") && lines[i - 1].isNotBlank())
                    blocks[blocks.lastIndex] = last.copy(text = "${last.text} ${line.trim()}")
                else paragraph.append(line.trimEnd()).append('\n')
            }
        }
        i++
    }
    flush()
    return blocks
}

private fun cells(line: String) = line.trim().removePrefix("|").removeSuffix("|").split(Regex("(?<!\\\\)\\|")).map(String::trim)

private val Inline = Regex("(`+)(.+?)\\1|\\[([^\\]\\n]+)]\\(<?([^)\\s>]+)>?(?:\\s+\"[^\"]*\")?\\)|(https?://[^\\s<>()\"]+[^\\s<>()\".,;:!?])" +
    "|\\*\\*(.+?)\\*\\*|__(.+?)__|~~(.+?)~~|(?<![\\w*])\\*([^*\\s][^*\\n]*?)\\*(?![\\w*])|(?<![\\w_])_([^_\\s][^_\\n]*?)_(?![\\w_])")

private fun AnnotatedString.Builder.inline(text: String, code: SpanStyle) {
    var at = 0
    for (match in Inline.findAll(text)) {
        append(text, at, match.range.first)
        val group = match.groups
        fun styled(style: SpanStyle, index: Int) = withStyle(style) { inline(group[index]!!.value, code) }
        when {
            group[2] != null -> withStyle(code) { append(group[2]!!.value) }
            group[3] != null -> link(group[4]!!.value) { inline(group[3]!!.value, code) }
            group[5] != null -> link(group[5]!!.value) { append(group[5]!!.value) }
            group[6] != null -> styled(SpanStyle(fontWeight = FontWeight.Bold), 6)
            group[7] != null -> styled(SpanStyle(fontWeight = FontWeight.Bold), 7)
            group[8] != null -> styled(SpanStyle(textDecoration = TextDecoration.LineThrough), 8)
            group[9] != null -> styled(SpanStyle(fontStyle = FontStyle.Italic), 9)
            group[10] != null -> styled(SpanStyle(fontStyle = FontStyle.Italic), 10)
        }
        at = match.range.last + 1
    }
    append(text, at, text.length)
}

/** Agent text can only open web pages. File paths stay readable but are not links on the phone. */
private inline fun AnnotatedString.Builder.link(url: String, content: AnnotatedString.Builder.() -> Unit) {
    val underline = SpanStyle(textDecoration = TextDecoration.Underline)
    if (url.startsWith("https://") || url.startsWith("http://")) withLink(LinkAnnotation.Url(url, TextLinkStyles(underline))) { content() }
    else withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { content() }
}

internal fun markdownInline(text: String, code: SpanStyle): AnnotatedString = buildAnnotatedString { inline(text, code) }

@Composable
internal fun WorkMarkdown(source: String, modifier: Modifier = Modifier) {
    val blocks = remember(source) { parseMarkdown(source) }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val code = SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.9.em(), background = colors.surfaceContainerHigh)
    Column(modifier) {
        blocks.forEachIndexed { index, block ->
            key(index) {
                val previous = blocks.getOrNull(index - 1)
                val gap = when {
                    previous == null -> 0.dp
                    block is MarkBlock.Heading -> 18.dp
                    block is MarkBlock.Bullet && previous is MarkBlock.Bullet -> 5.dp
                    else -> 10.dp
                }
                Box(Modifier.padding(top = gap)) {
                    when (block) {
                        is MarkBlock.Paragraph -> Inline(block.text, code)
                        is MarkBlock.Heading -> Text(remember(block) { markdownInline(block.text, code) }, fontWeight = FontWeight.Bold,
                            style = if (block.level <= 1) type.titleLarge else if (block.level == 2) type.titleMedium else type.titleSmall)
                        is MarkBlock.Bullet -> Row(Modifier.padding(start = (block.depth * 16).dp)) {
                            Text(block.mark, Modifier.widthIn(min = 20.dp).padding(end = 6.dp), style = type.bodyLarge, color = colors.onSurfaceVariant)
                            Inline(block.text, code)
                        }
                        is MarkBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                            Box(Modifier.width(3.dp).fillMaxHeight().background(colors.outline, RoundedCornerShape(2.dp)))
                            Box(Modifier.padding(start = 12.dp)) { Inline(block.text, code, colors.onSurfaceVariant) }
                        }
                        is MarkBlock.Code -> CodeBlock(block.text)
                        is MarkBlock.Table -> MarkTable(block, code)
                        MarkBlock.Rule -> HorizontalDivider()
                    }
                }
            }
        }
    }
}

private fun Double.em() = androidx.compose.ui.unit.TextUnit(toFloat(), androidx.compose.ui.unit.TextUnitType.Em)

@Composable
private fun Inline(text: String, code: SpanStyle, color: Color = Color.Unspecified) =
    Text(remember(text, code) { markdownInline(text, code) }, style = MaterialTheme.typography.bodyLarge, color = color)

@Composable
internal fun CodeBlock(text: String, modifier: Modifier = Modifier, wrap: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Box(modifier.fillMaxWidth().background(colors.surface, shape).border(1.dp, colors.outlineVariant, shape)
        .then(if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState())).padding(12.dp)) {
        Text(text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp, softWrap = wrap)
    }
}

@Composable
private fun MarkTable(table: MarkBlock.Table, code: SpanStyle) {
    val colors = MaterialTheme.colorScheme
    val columns = table.rows.maxOf { it.size }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        for (column in 0 until columns) {
            Column(Modifier.width(IntrinsicSize.Max).widthIn(max = 260.dp)) {
                table.rows.forEachIndexed { row, values ->
                    Text(remember(values) { markdownInline(values.getOrElse(column) { "" }, code) }, maxLines = 1,
                        modifier = Modifier.padding(end = 18.dp, top = 7.dp, bottom = 7.dp), style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (row == 0) FontWeight.Bold else FontWeight.Normal)
                    HorizontalDivider(Modifier.fillMaxWidth(), color = colors.outlineVariant)
                }
            }
        }
    }
}
