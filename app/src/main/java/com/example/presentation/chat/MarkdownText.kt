package com.example.presentation.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * Renderizador leve nativo em Compose para blocos Markdown comuns (títulos, listas, blocos de código e negrito inline).
 */
@Composable
fun MarkdownBlockText(
    markdown: String,
    modifier: Modifier = Modifier,
) {
    val lines = markdown.lines()
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        var idx = 0
        while (idx < lines.size) {
            val line = lines[idx]
            if (line.trimStart().startsWith("```")) {
                val codeLines = mutableListOf<String>()
                idx += 1
                while (idx < lines.size && !lines[idx].trimStart().startsWith("```")) {
                    codeLines.add(lines[idx])
                    idx += 1
                }
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = codeLines.joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(10.dp),
                    )
                }
                idx += 1
                continue
            }

            when {
                line.startsWith("### ") -> Text(
                    text = parseInlineStyles(line.removePrefix("### ")),
                    style = MaterialTheme.typography.titleSmall,
                )
                line.startsWith("## ") || line.startsWith("# ") -> Text(
                    text = parseInlineStyles(line.removePrefix("## ").removePrefix("# ")),
                    style = MaterialTheme.typography.titleMedium,
                )
                line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") -> Text(
                    text = parseInlineStyles("• " + line.trimStart().drop(2)),
                    style = MaterialTheme.typography.bodyLarge,
                )
                else -> Text(
                    text = parseInlineStyles(line),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            idx += 1
        }
    }
}

private fun parseInlineStyles(text: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        if (text.startsWith("**", i)) {
            val end = text.indexOf("**", i + 2)
            if (end > i + 2) {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(text.substring(i + 2, end))
                }
                i = end + 2
                continue
            }
        }
        if (text[i] == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) {
                    append(text.substring(i + 1, end))
                }
                i = end + 1
                continue
            }
        }
        append(text[i])
        i += 1
    }
}
