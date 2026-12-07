package app.notulist.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** Eenvoudige markdown: koppen (#), opsommingen (- * 1.), **vet**, *cursief*, tabellen (als regels). */
@Composable
fun MarkdownView(md: String, modifier: Modifier = Modifier) {
    SelectionContainer(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (raw in md.lines()) {
                val line = raw.trimEnd()
                when {
                    line.isBlank() -> Text("", style = MaterialTheme.typography.bodySmall)
                    line.startsWith("#") -> {
                        val level = line.takeWhile { it == '#' }.length
                        val style = when (level) {
                            1 -> MaterialTheme.typography.headlineSmall
                            2 -> MaterialTheme.typography.titleLarge
                            else -> MaterialTheme.typography.titleMedium
                        }
                        Text(inline(line.drop(level).trim()), style = style, modifier = Modifier.padding(top = 8.dp))
                    }
                    line.trimStart().matches(Regex("^\\|?\\s*:?-{3,}.*")) -> Unit     // scheidingsregel van een tabel
                    line.trimStart().startsWith("|") -> {
                        val cells = line.trim().trim('|').split("|").map { it.trim() }
                        Text(inline(cells.joinToString("  ·  ")), style = MaterialTheme.typography.bodyMedium)
                    }
                    Regex("^\\s*([-*+]|\\d+\\.)\\s+").containsMatchIn(line) -> {
                        val m = Regex("^(\\s*)([-*+]|\\d+\\.)\\s+").find(line)!!
                        val indent = (m.groupValues[1].length / 2) * 16
                        val bullet = if (m.groupValues[2].endsWith(".")) m.groupValues[2] else "•"
                        Row(Modifier.padding(start = (indent + 4).dp)) {
                            Text("$bullet ", style = MaterialTheme.typography.bodyLarge)
                            Text(inline(line.substring(m.range.last + 1)), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    else -> Text(inline(line), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/** **vet** en *cursief* binnen een regel. */
fun inline(s: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < s.length) {
        when {
            s.startsWith("**", i) && s.indexOf("**", i + 2) > i -> {
                val end = s.indexOf("**", i + 2)
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(s.substring(i + 2, end)) }
                i = end + 2
            }
            s[i] == '*' && i + 1 < s.length && s[i + 1] != ' ' && s.indexOf('*', i + 1) > i -> {
                val end = s.indexOf('*', i + 1)
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(s.substring(i + 1, end)) }
                i = end + 1
            }
            else -> { append(s[i]); i++ }
        }
    }
}
