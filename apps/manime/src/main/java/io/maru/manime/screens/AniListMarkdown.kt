package io.maru.manime.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.CrossfadeImage
import io.maru.manime.CrunchyBorder
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.CrunchyCardBg
import io.maru.manime.CrunchyOrange
import io.maru.manime.CrunchySurface
import io.maru.manime.CrunchyTeal
import io.maru.manime.MaruTextMuted

sealed interface AniListMdBlock {
    data class Paragraph(val text: String, val centered: Boolean = false) : AniListMdBlock
    data class Heading(val level: Int, val text: String, val centered: Boolean = false) : AniListMdBlock
    data class Quote(val text: String) : AniListMdBlock
    data class CodeBlock(val code: String) : AniListMdBlock
    data class BulletItem(val marker: String, val text: String) : AniListMdBlock
    data class Spoiler(val innerMarkdown: String) : AniListMdBlock
    data class Image(
        val url: String,
        val widthPx: Int? = null,
        val widthPercent: Int? = null,
        val alt: String? = null,
        val centered: Boolean = false,
        val linkUrl: String? = null
    ) : AniListMdBlock
    data class YouTube(val videoId: String, val url: String, val centered: Boolean = false) : AniListMdBlock
    data class Webm(val url: String, val centered: Boolean = false) : AniListMdBlock
    data class CenterGroup(val children: List<AniListMdBlock>) : AniListMdBlock
    data object Divider : AniListMdBlock
}

sealed interface AniListInlineNode {
    data class Plain(val text: String) : AniListInlineNode
    data class Bold(val children: List<AniListInlineNode>) : AniListInlineNode
    data class Italic(val children: List<AniListInlineNode>) : AniListInlineNode
    data class Strike(val children: List<AniListInlineNode>) : AniListInlineNode
    data class Code(val text: String) : AniListInlineNode
    data class Link(val label: String, val url: String) : AniListInlineNode
    data class Mention(val username: String) : AniListInlineNode
    data class InlineSpoiler(val text: String) : AniListInlineNode
}

private val LINKED_IMG_TAG_REGEX = Regex("""(?i)^\[img(\d+)?(%?)\((https?://[^\s)]+)\)]\((https?://[^\s)]+)\)$""")
private val LINKED_MD_IMAGE_REGEX = Regex("""^\[!\[([^\]]*)]\((https?://[^\s)]+)\)]\((https?://[^\s)]+)\)$""")
private val IMG_TAG_REGEX = Regex("""(?i)^img(\d+)?(%?)\((https?://[^\s)]+)\)$""")
private val MD_IMAGE_REGEX = Regex("""^!\[([^\]]*)]\((https?://[^\s)]+)\)$""")
private val HTML_IMG_REGEX = Regex("""(?i)^<img\b[^>]*\bsrc=["'](https?://[^"']+)["'][^>]*/?>$""")
private val HTML_IMG_WIDTH_REGEX = Regex("""(?i)\bwidth=["']?(\d+)(%?)["']?""")
private val YOUTUBE_REGEX = Regex("""(?i)^youtube\(([^)\s]+)\)$""")
private val WEBM_REGEX = Regex("""(?i)^webm\((https?://[^\s)]+)\)$""")
private val HEADING_REGEX = Regex("""^(#{1,5})\s+(.+)$""")
private val HR_REGEX = Regex("""^(?:-{3,}|\*{3,}|_{3,}|<hr\s*/?>)$""", RegexOption.IGNORE_CASE)
private val UNORDERED_LIST_REGEX = Regex("""^[-*+]\s+(.+)$""")
private val ORDERED_LIST_REGEX = Regex("""^(\d+\.)\s+(.+)$""")

internal fun decodeAniListHtmlEntities(input: String): String {
    if (!input.contains('&')) return input
    return input
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&nbsp;", " ")
}

internal fun extractYouTubeVideoId(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val patterns = listOf(
        Regex("""(?:youtube\.com/watch\?.*?v=|youtu\.be/|youtube\.com/embed/|youtube\.com/shorts/)([A-Za-z0-9_-]{6,20})"""),
        Regex("""^([A-Za-z0-9_-]{6,20})$""")
    )
    for (p in patterns) {
        val m = p.find(trimmed)
        if (m != null) return m.groupValues[1]
    }
    return null
}

private fun normalizeAniListHtml(raw: String): String {
    var s = raw.replace("\r\n", "\n").replace("\r", "\n")
    s = s.replace(Regex("""(?i)<br\s*/?>"""), "\n")
    s = s.replace(Regex("""(?i)</?p\b[^>]*>"""), "\n")
    s = s.replace(Regex("""(?i)<(b|strong)\b[^>]*>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL), "**$2**")
    s = s.replace(Regex("""(?i)<(i|em)\b[^>]*>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL), "*$2*")
    s = s.replace(Regex("""(?i)<(del|s|strike)\b[^>]*>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL), "~~$2~~")
    s = s.replace(Regex("""(?i)<code\b[^>]*>(.*?)</code>""", RegexOption.DOT_MATCHES_ALL), "`$1`")
    s = s.replace(
        Regex("""(?i)<a\b[^>]*href=["'](https?://[^"']+)["'][^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL),
        "[$2]($1)"
    )
    s = s.replace(Regex("""(?i)<h([1-5])\b[^>]*>(.*?)</h\1>""", RegexOption.DOT_MATCHES_ALL)) { mr ->
        val hashes = "#".repeat(mr.groupValues[1].toIntOrNull()?.coerceIn(1, 5) ?: 2)
        "\n$hashes ${mr.groupValues[2].trim()}\n"
    }
    s = s.replace(Regex("""(?i)<blockquote\b[^>]*>(.*?)</blockquote>""", RegexOption.DOT_MATCHES_ALL)) { mr ->
        "\n" + mr.groupValues[1].trim().lines().joinToString("\n") { "> $it" } + "\n"
    }
    s = s.replace(Regex("""(?i)<center\b[^>]*>(.*?)</center>""", RegexOption.DOT_MATCHES_ALL)) { mr ->
        "\n~~~\n${mr.groupValues[1].trim()}\n~~~\n"
    }
    s = s.replace(Regex("""(?i)</?(?:div|span|font|u|sup|sub)\b[^>]*>"""), "")
    return decodeAniListHtmlEntities(s)
}

internal fun parseAniListMarkdown(raw: String): List<AniListMdBlock> {
    val normalized = normalizeAniListHtml(raw).trim()
    if (normalized.isEmpty()) return emptyList()
    return parseBlocks(normalized, centered = false)
}

private fun parseBlocks(text: String, centered: Boolean): List<AniListMdBlock> {
    val blocks = mutableListOf<AniListMdBlock>()
    val lines = text.split('\n')
    var idx = 0

    fun flushParagraph(buf: MutableList<String>) {
        val joined = buf.joinToString("\n").trim()
        buf.clear()
        if (joined.isEmpty()) return
        emitTextWithEmbeddedMedia(joined, centered, blocks)
    }

    val paragraphBuf = mutableListOf<String>()

    while (idx < lines.size) {
        val line = lines[idx]
        val trimmed = line.trim()

        if (trimmed.isEmpty()) {
            flushParagraph(paragraphBuf)
            idx++
            continue
        }

        // Fenced code block ```...```
        if (trimmed.startsWith("```")) {
            flushParagraph(paragraphBuf)
            val codeLines = mutableListOf<String>()
            idx++
            while (idx < lines.size && !lines[idx].trim().startsWith("```")) {
                codeLines.add(lines[idx])
                idx++
            }
            if (idx < lines.size) idx++
            blocks.add(AniListMdBlock.CodeBlock(codeLines.joinToString("\n").trimEnd()))
            continue
        }

        // Center block ~~~ ... ~~~
        if (trimmed.startsWith("~~~")) {
            flushParagraph(paragraphBuf)
            if (trimmed.length > 6 && trimmed.endsWith("~~~")) {
                val inner = trimmed.removePrefix("~~~").removeSuffix("~~~").trim()
                if (inner.isNotEmpty()) {
                    blocks.add(AniListMdBlock.CenterGroup(parseBlocks(inner, centered = true)))
                }
                idx++
                continue
            }
            val innerLines = mutableListOf<String>()
            val afterOpen = trimmed.removePrefix("~~~").trim()
            if (afterOpen.isNotEmpty()) innerLines.add(afterOpen)
            idx++
            while (idx < lines.size) {
                val cur = lines[idx]
                val curTrim = cur.trim()
                if (curTrim == "~~~") {
                    idx++
                    break
                } else if (curTrim.endsWith("~~~")) {
                    val beforeClose = curTrim.removeSuffix("~~~").trim()
                    if (beforeClose.isNotEmpty()) innerLines.add(beforeClose)
                    idx++
                    break
                }
                innerLines.add(cur)
                idx++
            }
            val innerJoined = innerLines.joinToString("\n").trim()
            if (innerJoined.isNotEmpty()) {
                blocks.add(AniListMdBlock.CenterGroup(parseBlocks(innerJoined, centered = true)))
            }
            continue
        }

        // Multi-line or standalone spoiler block ~! ... !~
        if (trimmed.startsWith("~!")) {
            flushParagraph(paragraphBuf)
            if (trimmed.length >= 4 && trimmed.endsWith("!~")) {
                val inner = trimmed.removePrefix("~!").removeSuffix("!~").trim()
                if (inner.isNotEmpty()) blocks.add(AniListMdBlock.Spoiler(inner))
                idx++
                continue
            }
            val spoilerLines = mutableListOf<String>()
            val afterOpen = trimmed.removePrefix("~!").trim()
            if (afterOpen.isNotEmpty()) spoilerLines.add(afterOpen)
            idx++
            var closed = false
            while (idx < lines.size) {
                val cur = lines[idx]
                val endPos = cur.indexOf("!~")
                if (endPos >= 0) {
                    val before = cur.substring(0, endPos).trimEnd()
                    if (before.isNotEmpty()) spoilerLines.add(before)
                    val trailing = cur.substring(endPos + 2).trim()
                    idx++
                    closed = true
                    blocks.add(AniListMdBlock.Spoiler(spoilerLines.joinToString("\n").trim()))
                    if (trailing.isNotEmpty()) paragraphBuf.add(trailing)
                    break
                }
                spoilerLines.add(cur)
                idx++
            }
            if (!closed && spoilerLines.isNotEmpty()) {
                blocks.add(AniListMdBlock.Spoiler(spoilerLines.joinToString("\n").trim()))
            }
            continue
        }

        // Divider
        if (HR_REGEX.matches(trimmed)) {
            flushParagraph(paragraphBuf)
            blocks.add(AniListMdBlock.Divider)
            idx++
            continue
        }

        // Heading
        val headingMatch = HEADING_REGEX.matchEntire(trimmed)
        if (headingMatch != null) {
            flushParagraph(paragraphBuf)
            blocks.add(
                AniListMdBlock.Heading(
                    level = headingMatch.groupValues[1].length,
                    text = headingMatch.groupValues[2].trim(),
                    centered = centered
                )
            )
            idx++
            continue
        }

        // Blockquote
        if (trimmed.startsWith(">")) {
            flushParagraph(paragraphBuf)
            val quoteLines = mutableListOf<String>()
            while (idx < lines.size && lines[idx].trim().startsWith(">")) {
                quoteLines.add(lines[idx].trim().removePrefix(">").trimStart())
                idx++
            }
            val quoteText = quoteLines.joinToString("\n").trim()
            if (quoteText.isNotEmpty()) blocks.add(AniListMdBlock.Quote(quoteText))
            continue
        }

        // Standalone media block (img / ![alt](url) / <img> / youtube / webm)
        val standaloneMedia = parseStandaloneMedia(trimmed, centered)
        if (standaloneMedia != null) {
            flushParagraph(paragraphBuf)
            blocks.add(standaloneMedia)
            idx++
            continue
        }

        // Unordered or ordered list item
        val ulMatch = UNORDERED_LIST_REGEX.matchEntire(trimmed)
        if (ulMatch != null) {
            flushParagraph(paragraphBuf)
            blocks.add(AniListMdBlock.BulletItem("•", ulMatch.groupValues[1].trim()))
            idx++
            continue
        }
        val olMatch = ORDERED_LIST_REGEX.matchEntire(trimmed)
        if (olMatch != null) {
            flushParagraph(paragraphBuf)
            blocks.add(AniListMdBlock.BulletItem(olMatch.groupValues[1], olMatch.groupValues[2].trim()))
            idx++
            continue
        }

        paragraphBuf.add(trimmed)
        idx++
    }

    flushParagraph(paragraphBuf)
    return blocks
}

private fun parseStandaloneMedia(trimmed: String, centered: Boolean): AniListMdBlock? {
    LINKED_IMG_TAG_REGEX.matchEntire(trimmed)?.let { m ->
        val num = m.groupValues[1].toIntOrNull()
        val isPercent = m.groupValues[2] == "%"
        return AniListMdBlock.Image(
            url = m.groupValues[3],
            widthPx = if (!isPercent) num else null,
            widthPercent = if (isPercent) num else null,
            centered = centered,
            linkUrl = m.groupValues[4]
        )
    }
    LINKED_MD_IMAGE_REGEX.matchEntire(trimmed)?.let { m ->
        return AniListMdBlock.Image(
            url = m.groupValues[2],
            alt = m.groupValues[1].takeIf { it.isNotBlank() },
            centered = centered,
            linkUrl = m.groupValues[3]
        )
    }
    IMG_TAG_REGEX.matchEntire(trimmed)?.let { m ->
        val num = m.groupValues[1].toIntOrNull()
        val isPercent = m.groupValues[2] == "%"
        return AniListMdBlock.Image(
            url = m.groupValues[3],
            widthPx = if (!isPercent) num else null,
            widthPercent = if (isPercent) num else null,
            centered = centered
        )
    }
    MD_IMAGE_REGEX.matchEntire(trimmed)?.let { m ->
        return AniListMdBlock.Image(
            url = m.groupValues[2],
            alt = m.groupValues[1].takeIf { it.isNotBlank() },
            centered = centered
        )
    }
    HTML_IMG_REGEX.matchEntire(trimmed)?.let { m ->
        val widthMatch = HTML_IMG_WIDTH_REGEX.find(trimmed)
        val num = widthMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
        val isPercent = widthMatch?.groupValues?.getOrNull(2) == "%"
        return AniListMdBlock.Image(
            url = m.groupValues[1],
            widthPx = if (!isPercent) num else null,
            widthPercent = if (isPercent) num else null,
            centered = centered
        )
    }
    YOUTUBE_REGEX.matchEntire(trimmed)?.let { m ->
        val raw = m.groupValues[1]
        val vid = extractYouTubeVideoId(raw) ?: return null
        return AniListMdBlock.YouTube(
            videoId = vid,
            url = "https://www.youtube.com/watch?v=$vid",
            centered = centered
        )
    }
    WEBM_REGEX.matchEntire(trimmed)?.let { m ->
        return AniListMdBlock.Webm(url = m.groupValues[1], centered = centered)
    }
    return null
}

private fun emitTextWithEmbeddedMedia(
    text: String,
    centered: Boolean,
    out: MutableList<AniListMdBlock>
) {
    val combined = Regex(
        """(?i)(?:\[img\d*%?\(https?://[^\s)]+\)]\(https?://[^\s)]+\)|\[!\[[^\]]*]\(https?://[^\s)]+\)]\(https?://[^\s)]+\)|img\d*%?\(https?://[^\s)]+\)|!\[[^\]]*]\(https?://[^\s)]+\)|youtube\([^)\s]+\)|webm\(https?://[^\s)]+\))"""
    )
    var cursor = 0
    for (match in combined.findAll(text)) {
        val before = text.substring(cursor, match.range.first).trim()
        if (before.isNotEmpty()) out.add(AniListMdBlock.Paragraph(before, centered = centered))
        val media = parseStandaloneMedia(match.value.trim(), centered)
        if (media != null) out.add(media) else out.add(AniListMdBlock.Paragraph(match.value, centered = centered))
        cursor = match.range.last + 1
    }
    val tail = text.substring(cursor).trim()
    if (tail.isNotEmpty()) out.add(AniListMdBlock.Paragraph(tail, centered = centered))
}

internal fun parseAniListInline(input: String): List<AniListInlineNode> {
    if (input.isEmpty()) return emptyList()
    val nodes = mutableListOf<AniListInlineNode>()
    val plain = StringBuilder()
    var i = 0

    fun flushPlain() {
        if (plain.isNotEmpty()) {
            nodes.add(AniListInlineNode.Plain(plain.toString()))
            plain.clear()
        }
    }

    while (i < input.length) {
        // Inline spoiler ~! ... !~
        if (input.startsWith("~!", i)) {
            val end = input.indexOf("!~", i + 2)
            if (end > i + 2) {
                flushPlain()
                nodes.add(AniListInlineNode.InlineSpoiler(input.substring(i + 2, end)))
                i = end + 2
                continue
            }
        }

        // Inline code `...`
        if (input[i] == '`') {
            val end = input.indexOf('`', i + 1)
            if (end > i + 1) {
                flushPlain()
                nodes.add(AniListInlineNode.Code(input.substring(i + 1, end)))
                i = end + 1
                continue
            }
        }

        // Markdown link [label](https://...)
        if (input[i] == '[') {
            val closeBracket = input.indexOf("](", i + 1)
            if (closeBracket > i + 1) {
                val closeParen = input.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    val url = input.substring(closeBracket + 2, closeParen).trim()
                    if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                        flushPlain()
                        val label = input.substring(i + 1, closeBracket).ifBlank { url }
                        nodes.add(AniListInlineNode.Link(label, url))
                        i = closeParen + 1
                        continue
                    }
                }
            }
        }

        // Bold + Italic ***text***
        if (input.startsWith("***", i)) {
            val end = input.indexOf("***", i + 3)
            if (end > i + 3) {
                flushPlain()
                nodes.add(
                    AniListInlineNode.Bold(
                        listOf(AniListInlineNode.Italic(parseAniListInline(input.substring(i + 3, end))))
                    )
                )
                i = end + 3
                continue
            }
        }

        // Bold **text** or __text__
        if (input.startsWith("**", i) || input.startsWith("__", i)) {
            val delim = input.substring(i, i + 2)
            val end = input.indexOf(delim, i + 2)
            if (end > i + 2) {
                flushPlain()
                nodes.add(AniListInlineNode.Bold(parseAniListInline(input.substring(i + 2, end))))
                i = end + 2
                continue
            }
        }

        // Strikethrough ~~text~~
        if (input.startsWith("~~", i)) {
            val end = input.indexOf("~~", i + 2)
            if (end > i + 2) {
                flushPlain()
                nodes.add(AniListInlineNode.Strike(parseAniListInline(input.substring(i + 2, end))))
                i = end + 2
                continue
            }
        }

        // Italic *text* or _text_ (avoid splitting snake_case words)
        if ((input[i] == '*' || input[i] == '_') &&
            (input[i] == '*' || i == 0 || !input[i - 1].isLetterOrDigit())
        ) {
            val delim = input[i]
            val end = findClosingSingleDelimiter(input, i + 1, delim)
            if (end > i + 1) {
                flushPlain()
                nodes.add(AniListInlineNode.Italic(parseAniListInline(input.substring(i + 1, end))))
                i = end + 1
                continue
            }
        }

        // Bare URL https://... or http://...
        if (input.startsWith("https://", i) || input.startsWith("http://", i)) {
            var end = i
            while (end < input.length && !input[end].isWhitespace() && input[end] != ')' && input[end] != ']') {
                end++
            }
            var url = input.substring(i, end)
            while (url.isNotEmpty() && url.last() in charArrayOf('.', ',', ';', '!', '?')) {
                url = url.dropLast(1)
                end--
            }
            if (url.length > 8) {
                flushPlain()
                nodes.add(AniListInlineNode.Link(url, url))
                i = end
                continue
            }
        }

        // @username mention
        if (input[i] == '@' && (i == 0 || !input[i - 1].isLetterOrDigit())) {
            var end = i + 1
            while (end < input.length && (input[end].isLetterOrDigit() || input[end] == '_' || input[end] == '-')) {
                end++
            }
            if (end > i + 2) {
                flushPlain()
                nodes.add(AniListInlineNode.Mention(input.substring(i + 1, end)))
                i = end
                continue
            }
        }

        plain.append(input[i])
        i++
    }

    flushPlain()
    return nodes
}

private fun findClosingSingleDelimiter(input: String, startIndex: Int, delim: Char): Int {
    var pos = startIndex
    while (pos < input.length) {
        if (input[pos] == delim) {
            val prevIsSpace = pos > startIndex && input[pos - 1].isWhitespace()
            val nextIsWord = delim == '_' && pos + 1 < input.length && input[pos + 1].isLetterOrDigit()
            if (!prevIsSpace && !nextIsWord) return pos
        }
        pos++
    }
    return -1
}

@Composable
fun AniListMarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 13.5.sp,
    lineHeight: TextUnit = 19.5.sp,
    color: Color = Color.White,
    centered: Boolean = false,
    onUserClick: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val blocks = remember(markdown) { parseAniListMarkdown(markdown) }
    val openUrl: (String) -> Unit = remember(context) {
        { url ->
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }
    }

    if (blocks.isEmpty()) return

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start
    ) {
        blocks.forEachIndexed { idx, block ->
            RenderAniListMdBlock(
                block = block,
                fontSize = fontSize,
                lineHeight = lineHeight,
                color = color,
                inheritedCenter = centered,
                onUserClick = onUserClick,
                onOpenUrl = openUrl
            )
        }
    }
}

@Composable
private fun RenderAniListMdBlock(
    block: AniListMdBlock,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    color: Color,
    inheritedCenter: Boolean,
    onUserClick: ((String) -> Unit)?,
    onOpenUrl: (String) -> Unit
) {
    when (block) {
        is AniListMdBlock.Paragraph -> {
            val isCentered = block.centered || inheritedCenter
            RenderInlineText(
                text = block.text,
                fontSize = fontSize,
                lineHeight = lineHeight,
                color = color,
                textAlign = if (isCentered) TextAlign.Center else TextAlign.Start,
                onUserClick = onUserClick,
                onOpenUrl = onOpenUrl
            )
        }

        is AniListMdBlock.Heading -> {
            val isCentered = block.centered || inheritedCenter
            val headingSize = when (block.level) {
                1 -> (fontSize.value + 5f).sp
                2 -> (fontSize.value + 3.5f).sp
                3 -> (fontSize.value + 2f).sp
                else -> (fontSize.value + 1f).sp
            }
            RenderInlineText(
                text = block.text,
                fontSize = headingSize,
                lineHeight = (headingSize.value + 5f).sp,
                color = Color.White,
                baseWeight = FontWeight.ExtraBold,
                textAlign = if (isCentered) TextAlign.Center else TextAlign.Start,
                onUserClick = onUserClick,
                onOpenUrl = onOpenUrl
            )
        }

        is AniListMdBlock.Quote -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(CrunchySurface.copy(alpha = 0.7f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .heightIn(min = 20.dp)
                        .background(CrunchyOrange, RoundedCornerShape(2.dp))
                )
                Box(modifier = Modifier.weight(1f)) {
                    RenderInlineText(
                        text = block.text,
                        fontSize = (fontSize.value - 0.5f).sp,
                        lineHeight = lineHeight,
                        color = Color(0xFFD6DBE6),
                        baseStyle = FontStyle.Italic,
                        onUserClick = onUserClick,
                        onOpenUrl = onOpenUrl
                    )
                }
            }
        }

        is AniListMdBlock.CodeBlock -> {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color(0xFF0E1117),
                border = BorderStroke(1.dp, CrunchyBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = block.code,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = Color(0xFFE6EDF3),
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        is AniListMdBlock.BulletItem -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = block.marker,
                    fontSize = fontSize,
                    fontWeight = FontWeight.Bold,
                    color = CrunchyOrange
                )
                Box(modifier = Modifier.weight(1f)) {
                    RenderInlineText(
                        text = block.text,
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        color = color,
                        onUserClick = onUserClick,
                        onOpenUrl = onOpenUrl
                    )
                }
            }
        }

        is AniListMdBlock.Spoiler -> {
            var revealed by remember(block.innerMarkdown) { mutableStateOf(false) }
            Surface(
                onClick = { revealed = !revealed },
                shape = RoundedCornerShape(6.dp),
                color = if (revealed) CrunchySurface else Color(0xFF1A1E28),
                border = BorderStroke(1.dp, if (revealed) CrunchyTeal.copy(alpha = 0.55f) else CrunchyBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = null,
                            tint = if (revealed) CrunchyTeal else CrunchyOrange,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = if (revealed) "Hide Spoiler" else "Spoiler · Tap to reveal",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (revealed) CrunchyTeal else CrunchyOrange
                        )
                    }
                    AnimatedVisibility(visible = revealed, enter = fadeIn(), exit = fadeOut()) {
                        AniListMarkdownText(
                            markdown = block.innerMarkdown,
                            fontSize = fontSize,
                            lineHeight = lineHeight,
                            color = color,
                            onUserClick = onUserClick
                        )
                    }
                }
            }
        }

        is AniListMdBlock.Image -> {
            val isCentered = block.centered || inheritedCenter
            val isGif = remember(block.url) {
                block.url.substringBefore('?').endsWith(".gif", ignoreCase = true)
            }
            var showLightbox by remember(block.url) { mutableStateOf(false) }
            val imgModifier = when {
                block.widthPx != null -> Modifier.widthIn(max = block.widthPx.coerceIn(72, 360).dp)
                block.widthPercent != null -> Modifier.fillMaxWidth((block.widthPercent.coerceIn(20, 100) / 100f))
                else -> Modifier.fillMaxWidth()
            }
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = if (isCentered) Alignment.Center else Alignment.CenterStart
            ) {
                Box(
                    modifier = imgModifier
                        .clip(RoundedCornerShape(8.dp))
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                        .background(CrunchyCardBg)
                        .clickable { showLightbox = true }
                ) {
                    CrossfadeImage(
                        model = block.url,
                        contentDescription = block.alt ?: "AniList image",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 80.dp, max = 320.dp)
                    )
                    if (isGif) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xCC0B0C0F),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(6.dp)
                        ) {
                            Text(
                                text = "GIF",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = CrunchyTeal,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
            if (showLightbox) {
                AniListPhotoLightboxDialog(
                    imageUrl = block.url,
                    linkUrl = block.linkUrl,
                    onOpenUrl = onOpenUrl,
                    onDismiss = { showLightbox = false }
                )
            }
        }

        is AniListMdBlock.YouTube -> {
            Surface(
                onClick = { onOpenUrl(block.url) },
                shape = RoundedCornerShape(8.dp),
                color = CrunchyCardBg,
                border = BorderStroke(1.dp, CrunchyBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                ) {
                    CrossfadeImage(
                        model = "https://img.youtube.com/vi/${block.videoId}/hqdefault.jpg",
                        contentDescription = "YouTube video",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0x55000000)),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFFE52D27),
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = "Watch on YouTube",
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xCC0B0C0F),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(8.dp)
                    ) {
                        Text(
                            text = "YouTube · Tap to watch",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }

        is AniListMdBlock.Webm -> {
            Surface(
                onClick = { onOpenUrl(block.url) },
                shape = RoundedCornerShape(6.dp),
                color = CrunchySurface,
                border = BorderStroke(1.dp, CrunchyBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(shape = CircleShape, color = CrunchyOrange, modifier = Modifier.size(30.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Video Clip (WebM)", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text(block.url, fontSize = 11.sp, color = MaruTextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        is AniListMdBlock.CenterGroup -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                block.children.forEach { child ->
                    RenderAniListMdBlock(
                        block = child,
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        color = color,
                        inheritedCenter = true,
                        onUserClick = onUserClick,
                        onOpenUrl = onOpenUrl
                    )
                }
            }
        }

        AniListMdBlock.Divider -> {
            HorizontalDivider(
                color = CrunchyBorder,
                thickness = 1.dp,
                modifier = Modifier.padding(vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun RenderInlineText(
    text: String,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    color: Color,
    baseWeight: FontWeight = FontWeight.Normal,
    baseStyle: FontStyle = FontStyle.Normal,
    textAlign: TextAlign = TextAlign.Start,
    onUserClick: ((String) -> Unit)?,
    onOpenUrl: (String) -> Unit
) {
    val nodes = remember(text) { parseAniListInline(text) }
    var revealedSpoilers by remember(text) { mutableStateOf<Set<Int>>(emptySet()) }

    val annotated = remember(nodes, revealedSpoilers, color) {
        buildAnnotatedString {
            var spoilerIdx = 0
            fun appendNodes(list: List<AniListInlineNode>) {
                for (node in list) {
                    when (node) {
                        is AniListInlineNode.Plain -> append(node.text)
                        is AniListInlineNode.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold)) {
                            appendNodes(node.children)
                        }
                        is AniListInlineNode.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                            appendNodes(node.children)
                        }
                        is AniListInlineNode.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                            appendNodes(node.children)
                        }
                        is AniListInlineNode.Code -> withStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                background = Color(0xFF1C212B),
                                color = CrunchyTeal
                            )
                        ) {
                            append(" ${node.text} ")
                        }
                        is AniListInlineNode.Link -> {
                            withLink(
                                LinkAnnotation.Clickable(
                                    tag = "url",
                                    styles = TextLinkStyles(
                                        style = SpanStyle(
                                            color = CrunchyTeal,
                                            fontWeight = FontWeight.SemiBold,
                                            textDecoration = TextDecoration.Underline
                                        )
                                    ),
                                    linkInteractionListener = { onOpenUrl(node.url) }
                                )
                            ) {
                                append(node.label)
                            }
                        }
                        is AniListInlineNode.Mention -> {
                            if (onUserClick != null) {
                                withLink(
                                    LinkAnnotation.Clickable(
                                        tag = "mention",
                                        styles = TextLinkStyles(
                                            style = SpanStyle(
                                                color = CrunchyOrange,
                                                fontWeight = FontWeight.Bold
                                            )
                                        ),
                                        linkInteractionListener = { onUserClick(node.username) }
                                    )
                                ) {
                                    append("@${node.username}")
                                }
                            } else {
                                withStyle(SpanStyle(color = CrunchyOrange, fontWeight = FontWeight.Bold)) {
                                    append("@${node.username}")
                                }
                            }
                        }
                        is AniListInlineNode.InlineSpoiler -> {
                            val myIdx = spoilerIdx++
                            val isShown = myIdx in revealedSpoilers
                            withLink(
                                LinkAnnotation.Clickable(
                                    tag = "spoiler_$myIdx",
                                    styles = TextLinkStyles(
                                        style = if (isShown) {
                                            SpanStyle(
                                                color = color,
                                                background = Color(0xFF1E2633)
                                            )
                                        } else {
                                            SpanStyle(
                                                color = CrunchyOrange,
                                                background = Color(0xFF232734),
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    ),
                                    linkInteractionListener = {
                                        revealedSpoilers = if (myIdx in revealedSpoilers) {
                                            revealedSpoilers - myIdx
                                        } else {
                                            revealedSpoilers + myIdx
                                        }
                                    }
                                )
                            ) {
                                append(if (isShown) " ${node.text} " else " [Spoiler · Tap] ")
                            }
                        }
                    }
                }
            }
            appendNodes(nodes)
        }
    }

    Text(
        text = annotated,
        fontSize = fontSize,
        lineHeight = lineHeight,
        color = color,
        fontWeight = baseWeight,
        fontStyle = baseStyle,
        textAlign = textAlign,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun AniListPhotoLightboxDialog(
    imageUrl: String,
    linkUrl: String?,
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var scale by remember(imageUrl) { mutableFloatStateOf(1f) }
    var offset by remember(imageUrl) { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xF5050608))
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(imageUrl) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 4f)
                            scale = nextScale
                            offset = if (nextScale <= 1.01f) Offset.Zero else offset + pan
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                CrossfadeImage(
                    model = imageUrl,
                    contentDescription = "Full size image",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offset.x,
                            translationY = offset.y
                        )
                )
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 24.dp)
                    .background(Color(0xAA14161C), CircleShape)
            ) {
                Icon(Icons.Default.Close, contentDescription = "Close photo", tint = Color.White)
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!linkUrl.isNullOrBlank()) {
                    Surface(
                        onClick = { onOpenUrl(linkUrl) },
                        shape = RoundedCornerShape(20.dp),
                        color = CrunchyOrange,
                        modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 20.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = Color.Black, modifier = Modifier.size(15.dp))
                            Text("Open Link", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = Color.Black)
                        }
                    }
                }
                Surface(
                    onClick = { onOpenUrl(imageUrl) },
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xCC16181F),
                    border = BorderStroke(1.dp, CrunchyBorder),
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                        Text("Open Image", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }
    }
}
