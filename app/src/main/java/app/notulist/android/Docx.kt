package app.notulist.android

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Stukje tekst binnen een regel, met opmaak. */
data class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false)

/** **vet** en *cursief* binnen een regel, voor het scherm en voor Word. */
fun runs(s: String): List<Run> {
    val out = ArrayList<Run>()
    val plain = StringBuilder()
    fun flush() { if (plain.isNotEmpty()) { out.add(Run(plain.toString())); plain.clear() } }
    var i = 0
    while (i < s.length) {
        val bold = if (s.startsWith("**", i)) s.indexOf("**", i + 2) else -1
        val italic = if (s[i] == '*' && i + 1 < s.length && s[i + 1] != ' ') s.indexOf('*', i + 1) else -1
        when {
            bold > i -> { flush(); out.add(Run(s.substring(i + 2, bold), bold = true)); i = bold + 2 }
            italic > i -> { flush(); out.add(Run(s.substring(i + 1, italic), italic = true)); i = italic + 1 }
            else -> { plain.append(s[i]); i++ }
        }
    }
    flush()
    return out
}

/**
 * Markdown (samenvatting of transcriptie) naar een Word-bestand: koppen, opsommingen, genummerde lijsten, tabellen,
 * citaten, vet en cursief. Zonder bibliotheek: een .docx is een zip met XML. Draait ook in een gewone JVM-test.
 */
object Docx {
    private const val NS = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
    private const val HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
    private const val WIDTH = 9070                    // tekstbreedte in twips: A4 met marges van 2,5 cm

    private val LIST = Regex("^(\\s*)([-*+]|\\d+\\.)\\s+(.*)$")
    private val RULE = Regex("^\\|?\\s*:?-{3,}[-:|\\s]*$")

    /** Tekens die XML 1.0 niet toelaat, weglaten; de rest veilig maken. */
    private fun esc(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s.codePointAt(i)
            i += Character.charCount(c)
            when {
                c == '&'.code -> sb.append("&amp;")
                c == '<'.code -> sb.append("&lt;")
                c == '>'.code -> sb.append("&gt;")
                c == '"'.code -> sb.append("&quot;")
                c == 9 || c in 0x20..0xD7FF || c in 0xE000..0xFFFD || c >= 0x10000 -> sb.appendCodePoint(c)
            }
        }
        return sb.toString()
    }

    private fun runXml(s: String, bold: Boolean = false): String = runs(s).joinToString("") { r ->
        val pr = (if (r.bold || bold) "<w:b/>" else "") + (if (r.italic) "<w:i/>" else "")
        "<w:r>" + (if (pr != "") "<w:rPr>$pr</w:rPr>" else "") + "<w:t xml:space=\"preserve\">${esc(r.text)}</w:t></w:r>"
    }

    private fun para(s: String, style: String? = null, extra: String = ""): String {
        val pr = (style?.let { "<w:pStyle w:val=\"$it\"/>" } ?: "") + extra
        return "<w:p>" + (if (pr != "") "<w:pPr>$pr</w:pPr>" else "") + runXml(s) + "</w:p>"
    }

    private fun table(rows: List<List<String>>): String {
        val cols = rows.maxOf { it.size }
        val w = WIDTH / cols
        val sb = StringBuilder("<w:tbl><w:tblPr><w:tblW w:w=\"${w * cols}\" w:type=\"dxa\"/><w:tblBorders>")
        for (b in listOf("top", "left", "bottom", "right", "insideH", "insideV"))
            sb.append("<w:$b w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>")
        sb.append("</w:tblBorders><w:tblLayout w:type=\"fixed\"/>" +
            "<w:tblCellMar><w:left w:w=\"100\" w:type=\"dxa\"/><w:right w:w=\"100\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr><w:tblGrid>")
        repeat(cols) { sb.append("<w:gridCol w:w=\"$w\"/>") }
        sb.append("</w:tblGrid>")
        rows.forEachIndexed { i, r ->
            sb.append("<w:tr>").append(if (i == 0) "<w:trPr><w:tblHeader/></w:trPr>" else "")
            for (c in 0 until cols)
                sb.append("<w:tc><w:tcPr><w:tcW w:w=\"$w\" w:type=\"dxa\"/></w:tcPr><w:p><w:pPr><w:spacing w:before=\"40\" w:after=\"40\"/></w:pPr>${runXml(r.getOrElse(c) { "" }, i == 0)}</w:p></w:tc>")
            sb.append("</w:tr>")
        }
        return sb.append("</w:tbl><w:p/>").toString()
    }

    /** @param title kop bovenaan, of null als de markdown zelf al met een titel begint */
    fun build(markdown: String, title: String? = null, subtitle: String? = null): ByteArray {
        val body = StringBuilder()
        title?.let { body.append(para(it.replace("*", ""), "Title")) }
        subtitle?.let { body.append(para(it.replace("*", ""), "Subtitle")) }
        var numbered = 0                              // elke genummerde lijst begint opnieuw bij 1
        var inNumbered = false
        val lines = markdown.replace("\r", "").split('\n')
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trimEnd()
            val t = line.trimStart()
            if (t.startsWith("|")) {
                val rows = ArrayList<List<String>>()
                while (i < lines.size && lines[i].trimStart().startsWith("|")) {
                    val r = lines[i].trim()
                    if (!RULE.matches(r)) rows.add(r.removePrefix("|").removeSuffix("|").split("|").map { it.trim() })
                    i++
                }
                if (rows.isNotEmpty()) body.append(table(rows))
                inNumbered = false
                continue
            }
            i++
            val item = LIST.find(line)
            when {
                t == "" -> continue                   // witruimte komt van de stijlen; een lijst mag erover doorlopen
                item != null && !Regex("^([-*_]\\s*){3,}$").matches(t) -> {
                    val level = (item.groupValues[1].replace("\t", "    ").length / 2).coerceAtMost(3)
                    val ordered = item.groupValues[2].endsWith(".")
                    if (ordered && !inNumbered) numbered++
                    if (ordered) inNumbered = true else if (level == 0) inNumbered = false
                    val num = if (ordered) numbered + 1 else 1
                    body.append(para(item.groupValues[3], "ListParagraph", "<w:numPr><w:ilvl w:val=\"$level\"/><w:numId w:val=\"$num\"/></w:numPr>"))
                    continue
                }
                Regex("^([-*_]\\s*){3,}$").matches(t) -> { }
                t.startsWith("#") -> {
                    val level = t.takeWhile { it == '#' }.length
                    val text = t.drop(level).trim().replace("**", "")
                    body.append(para(text, if (level == 1 && title == null) "Title" else "Heading${(level - 1).coerceIn(1, 3)}"))
                }
                t.startsWith(">") -> body.append(para(t.drop(1).trim(), "Quote"))
                else -> body.append(para(t))
            }
            inNumbered = false
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write((HEAD + xml).toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            add("[Content_Types].xml", CONTENT_TYPES)
            add("_rels/.rels", RELS)
            add(
                "word/document.xml",
                "<w:document $NS><w:body>$body<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
                    "<w:pgMar w:top=\"1418\" w:right=\"1418\" w:bottom=\"1418\" w:left=\"1418\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>" +
                    "</w:sectPr></w:body></w:document>",
            )
            add("word/_rels/document.xml.rels", DOC_RELS)
            add("word/styles.xml", styles())
            add("word/numbering.xml", numbering(numbered))
        }
        return out.toByteArray()
    }

    /** Bestandsnaam zonder tekens die Windows of Android weigert. */
    fun fileName(title: String): String =
        title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "-").trim().trim('.').take(80).trim().ifEmpty { "Vergadering" }

    private fun numbering(count: Int): String {
        fun levels(bullet: Boolean) = (0..3).joinToString("") { l ->
            "<w:lvl w:ilvl=\"$l\"><w:start w:val=\"1\"/><w:numFmt w:val=\"${if (bullet) "bullet" else "decimal"}\"/>" +
                "<w:lvlText w:val=\"${if (bullet) "•" else "%${l + 1}."}\"/><w:lvlJc w:val=\"left\"/>" +
                "<w:pPr><w:ind w:left=\"${(l + 1) * 425}\" w:hanging=\"425\"/></w:pPr></w:lvl>"
        }
        val nums = (1..count).joinToString("") { n ->
            "<w:num w:numId=\"${n + 1}\"><w:abstractNumId w:val=\"1\"/>" +
                "<w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"1\"/></w:lvlOverride></w:num>"
        }
        return "<w:numbering $NS>" +
            "<w:abstractNum w:abstractNumId=\"0\"><w:multiLevelType w:val=\"hybridMultilevel\"/>${levels(true)}</w:abstractNum>" +
            "<w:abstractNum w:abstractNumId=\"1\"><w:multiLevelType w:val=\"hybridMultilevel\"/>${levels(false)}</w:abstractNum>" +
            "<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num>$nums</w:numbering>"
    }

    private fun styles(): String {
        fun style(id: String, name: String, ppr: String, rpr: String, next: String = "Normal") =
            "<w:style w:type=\"paragraph\" w:styleId=\"$id\"><w:name w:val=\"$name\"/><w:basedOn w:val=\"Normal\"/>" +
                "<w:next w:val=\"$next\"/><w:qFormat/><w:pPr>$ppr</w:pPr><w:rPr>$rpr</w:rPr></w:style>"
        fun heading(n: Int, size: Int, before: Int) = style(
            "Heading$n", "heading $n", "<w:keepNext/><w:spacing w:before=\"$before\" w:after=\"80\"/><w:outlineLvl w:val=\"${n - 1}\"/>",
            "<w:b/><w:color w:val=\"1F4E79\"/><w:sz w:val=\"$size\"/>",
        )
        return "<w:styles $NS><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Calibri\"/>" +
            "<w:sz w:val=\"22\"/><w:lang w:val=\"nl-BE\"/></w:rPr></w:rPrDefault>" +
            "<w:pPrDefault><w:pPr><w:spacing w:after=\"120\" w:line=\"264\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
            "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
            style("Title", "Title", "<w:keepNext/><w:spacing w:after=\"80\"/>", "<w:b/><w:color w:val=\"1F4E79\"/><w:sz w:val=\"40\"/>") +
            style("Subtitle", "Subtitle", "<w:spacing w:after=\"240\"/>", "<w:color w:val=\"595959\"/>") +
            heading(1, 30, 320) + heading(2, 26, 280) + heading(3, 23, 200) +
            style("ListParagraph", "List Paragraph", "<w:spacing w:after=\"60\"/>", "", "ListParagraph") +
            style("Quote", "Quote", "<w:ind w:left=\"425\"/>", "<w:color w:val=\"595959\"/>") +
            "</w:styles>"
    }

    private const val CONTENT_TYPES = "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
        "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
        "<Override PartName=\"/word/numbering.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml\"/></Types>"
    private const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val RELS = "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"$REL/officeDocument\" Target=\"word/document.xml\"/></Relationships>"
    private const val DOC_RELS = "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"$REL/styles\" Target=\"styles.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"$REL/numbering\" Target=\"numbering.xml\"/></Relationships>"
}
