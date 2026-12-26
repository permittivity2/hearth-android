package hearth.android.feature.notes

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * A small Markdown renderer for reading a note on a phone: headings, bullet and numbered lists, quotes, fenced code,
 * `code`, **bold**, *italic*, ~~struck~~, [[wiki links]] and [links](url) as text. The notes app's full rendering
 * (tables, html, wiki format) stays on the web; this is enough to read.
 */
object Markdown {
    fun render(source: String, baseSize: TextUnit = 15.sp, linkColor: Color = Color(0xFFC0C0C0), codeColor: Color = Color(0xFFE8E8E8)): AnnotatedString = buildAnnotatedString {
        var inCode = false
        val lines = source.lines()
        var first = true
        fun newline() { if (!first) append('\n'); first = false }
        for (raw in lines) {
            val line = raw.trimEnd()
            if (line.trimStart().startsWith("```")) { inCode = !inCode; continue }
            newline()
            if (inCode) {
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = baseSize * 0.9f, color = codeColor)) { append(raw) }
                continue
            }
            val heading = Regex("^(#{1,6})\\s+(.*)$").find(line)
            val task = Regex("^\\s*[-*+]\\s+\\[([ xX])\\]\\s+(.*)$").find(line)
            val bullet = Regex("^(\\s*)[-*+]\\s+(.*)$").find(line)
            val numbered = Regex("^\\s*(\\d+)[.)]\\s+(.*)$").find(line)
            when {
                heading != null -> {
                    val level = heading.groupValues[1].length
                    val size = when (level) { 1 -> baseSize * 1.5f; 2 -> baseSize * 1.3f; 3 -> baseSize * 1.15f; else -> baseSize * 1.05f }
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = size)) { inline(heading.groupValues[2], baseSize, linkColor, codeColor) }
                }
                task != null -> {
                    val done = task.groupValues[1] != " "
                    append(if (done) "\u2611 " else "\u2610 ")
                    withStyle(SpanStyle(textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None)) { inline(task.groupValues[2], baseSize, linkColor, codeColor) }
                }
                bullet != null -> {
                    append("  ".repeat(bullet.groupValues[1].length / 2)); append("\u2022 ")
                    inline(bullet.groupValues[2], baseSize, linkColor, codeColor)
                }
                numbered != null -> { append("${numbered.groupValues[1]}. "); inline(numbered.groupValues[2], baseSize, linkColor, codeColor) }
                line.startsWith(">") -> withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = linkColor)) { append("\u258e "); inline(line.removePrefix(">").trim(), baseSize, linkColor, codeColor) }
                isRule(line) -> withStyle(SpanStyle(color = linkColor)) { append("\u2500".repeat(12)) }
                else -> inline(line, baseSize, linkColor, codeColor)
            }
        }
    }

    private val rule = Regex("^\\s*(?:(?:-\\s*){3,}|(?:\\*\\s*){3,}|(?:_\\s*){3,})$")
    /** A horizontal rule: three or more of -, * or _ on a line of their own. */
    fun isRule(line: String): Boolean = line.isNotBlank() && rule.matches(line)

    private val inlinePattern = Regex("(`[^`]+`)|(\\*\\*[^*]+\\*\\*)|(__[^_]+__)|(\\*[^*\\s][^*]*\\*)|(_[^_\\s][^_]*_)|(~~[^~]+~~)|(\\[\\[[^\\]]+\\]\\])|(\\[[^\\]]+\\]\\([^)]+\\))|(https?://\\S+)")

    private fun androidx.compose.ui.text.AnnotatedString.Builder.inline(text: String, baseSize: TextUnit, linkColor: Color, codeColor: Color) {
        var last = 0
        for (m in inlinePattern.findAll(text)) {
            append(text.substring(last, m.range.first))
            val t = m.value
            when {
                t.startsWith("`") -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = baseSize * 0.9f, color = codeColor)) { append(t.trim('`')) }
                t.startsWith("**") || t.startsWith("__") -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { inline(t.substring(2, t.length - 2), baseSize, linkColor, codeColor) }
                t.startsWith("~~") -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(t.substring(2, t.length - 2)) }
                t.startsWith("[[") -> withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) { append(t.substring(2, t.length - 2).substringBefore('|')) }
                t.startsWith("[") -> {
                    val label = t.substring(1, t.indexOf(']'))
                    val url = t.substringAfter("](").removeSuffix(")")
                    pushStringAnnotation("URL", url)
                    withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) { append(label) }
                    pop()
                }
                t.startsWith("http") -> { pushStringAnnotation("URL", t); withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) { append(t) }; pop() }
                else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(t.substring(1, t.length - 1)) }
            }
            last = m.range.last + 1
        }
        append(text.substring(last))
    }
}
