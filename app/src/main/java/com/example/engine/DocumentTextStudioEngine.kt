package com.example.engine

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.ceil
import kotlin.math.ln

data class TextStats(
    val characters: Int,
    val charactersNoSpaces: Int,
    val words: Int,
    val lines: Int,
    val paragraphs: Int,
    val sentences: Int,
    val estimatedReadMinutes: Int
)

enum class DiffLineKind { SAME, ADDED, REMOVED }

data class TextDiffLine(
    val kind: DiffLineKind,
    val text: String
)

data class TextDiffReport(
    val lines: List<TextDiffLine>,
    val addedCount: Int,
    val removedCount: Int,
    val unchangedCount: Int
)

data class LocalTextAnalysisReport(
    val summarySentences: List<String>,
    val topKeywords: List<String>,
    val emails: List<String>,
    val urls: List<String>,
    val phoneNumbers: List<String>,
    val dates: List<String>,
    val currencyAmounts: List<String>,
    val headings: List<String>
)

class DocumentTextStudioEngine {

    private val stopWords = setOf(
        "the", "and", "for", "that", "this", "with", "from", "your", "have", "were", "been",
        "will", "would", "could", "should", "about", "into", "their", "there", "which", "when",
        "where", "what", "while", "also", "more", "some", "than", "then", "them", "they", "only",
        "over", "such", "very", "just", "most", "other", "each", "made", "after", "before", "being"
    )

    fun computeStats(text: String): TextStats {
        val trimmed = text.trim()
        val words = if (trimmed.isEmpty()) 0 else trimmed.split(Regex("\\s+")).size
        val lines = if (text.isEmpty()) 0 else text.lines().size
        val paragraphs = if (trimmed.isEmpty()) 0 else trimmed.split(Regex("\\n\\s*\\n")).count { it.isNotBlank() }
        val sentences = if (trimmed.isEmpty()) 0 else trimmed.split(Regex("[.!?]+")).count { it.trim().isNotEmpty() }
        val readMin = if (words == 0) 0 else ceil(words / 200.0).toInt().coerceAtLeast(1)
        return TextStats(
            characters = text.length,
            charactersNoSpaces = text.count { !it.isWhitespace() },
            words = words,
            lines = lines,
            paragraphs = paragraphs,
            sentences = sentences,
            estimatedReadMinutes = readMin
        )
    }

    fun cleanText(
        raw: String,
        trimTrailingSpaces: Boolean = true,
        collapseBlankLines: Boolean = true,
        normalizeSmartQuotes: Boolean = true,
        removeDuplicateLines: Boolean = false,
        sortLines: Boolean = false
    ): String {
        var text = raw.replace("\r\n", "\n").replace("\r", "\n")
        if (normalizeSmartQuotes) {
            text = text
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace('\u201C', '"')
                .replace('\u201D', '"')
                .replace('\u2013', '-')
                .replace('\u2014', '-')
                .replace('\u00A0', ' ')
        }
        var lines = text.lines()
        if (trimTrailingSpaces) {
            lines = lines.map { it.trimEnd() }
        }
        if (removeDuplicateLines) {
            val seen = LinkedHashSet<String>()
            lines = lines.filter { line -> line.isBlank() || seen.add(line) }
        }
        if (sortLines) {
            lines = lines.filter { it.isNotBlank() }.sortedBy { it.lowercase() }
        }
        var result = lines.joinToString("\n")
        if (collapseBlankLines) {
            result = result.replace(Regex("\\n{3,}"), "\n\n")
        }
        return result.trimEnd()
    }

    fun formatMarkdown(raw: String): String {
        val cleaned = cleanText(raw, trimTrailingSpaces = true, collapseBlankLines = true, normalizeSmartQuotes = true)
        return cleaned.lines().joinToString("\n") { line ->
            val t = line.trimStart()
            when {
                t.startsWith("#") -> {
                    val hashes = t.takeWhile { it == '#' }
                    val rest = t.drop(hashes.length).trim()
                    if (rest.isNotEmpty()) "$hashes $rest" else line
                }
                t.startsWith("* ") || t.startsWith("• ") -> "- ${t.drop(2).trim()}"
                else -> line
            }
        }
    }

    /**
     * Pure Kotlin line-by-line LCS diff comparison.
     */
    fun computeTextDiff(originalText: String, revisedText: String): TextDiffReport {
        val a = originalText.replace("\r\n", "\n").lines()
        val b = revisedText.replace("\r\n", "\n").lines()
        val m = a.size
        val n = b.size

        // Guard against huge quadratic DP tables; fall back to set-based line diff if very large
        if (m * n > 400_000) {
            val setA = a.toSet()
            val setB = b.toSet()
            val out = mutableListOf<TextDiffLine>()
            a.forEach { if (it in setB) out += TextDiffLine(DiffLineKind.SAME, it) else out += TextDiffLine(DiffLineKind.REMOVED, it) }
            b.forEach { if (it !in setA) out += TextDiffLine(DiffLineKind.ADDED, it) }
            return TextDiffReport(
                lines = out,
                addedCount = out.count { it.kind == DiffLineKind.ADDED },
                removedCount = out.count { it.kind == DiffLineKind.REMOVED },
                unchangedCount = out.count { it.kind == DiffLineKind.SAME }
            )
        }

        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }

        val lines = mutableListOf<TextDiffLine>()
        var i = 0
        var j = 0
        while (i < m && j < n) {
            when {
                a[i] == b[j] -> {
                    lines += TextDiffLine(DiffLineKind.SAME, a[i])
                    i++; j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    lines += TextDiffLine(DiffLineKind.REMOVED, a[i])
                    i++
                }
                else -> {
                    lines += TextDiffLine(DiffLineKind.ADDED, b[j])
                    j++
                }
            }
        }
        while (i < m) { lines += TextDiffLine(DiffLineKind.REMOVED, a[i++]) }
        while (j < n) { lines += TextDiffLine(DiffLineKind.ADDED, b[j++]) }

        return TextDiffReport(
            lines = lines,
            addedCount = lines.count { it.kind == DiffLineKind.ADDED },
            removedCount = lines.count { it.kind == DiffLineKind.REMOVED },
            unchangedCount = lines.count { it.kind == DiffLineKind.SAME }
        )
    }

    /**
     * 100% offline deterministic TF-IDF extractive summarizer + regex structured entity extractor.
     * Transparently non-generative: selects the highest-signal existing sentences directly from the text.
     */
    fun analyzeAndSummarizeLocally(text: String, maxSentences: Int = 4): LocalTextAnalysisReport {
        val normalized = text.replace("\r\n", "\n").trim()
        val rawSentences = normalized
            .split(Regex("(?<=[.!?])\\s+|\\n+"))
            .map { it.trim().removePrefix("#").trim() }
            .filter { it.length >= 20 }

        val wordFreq = mutableMapOf<String, Int>()
        val sentenceTokens = rawSentences.map { sentence ->
            val words = Regex("[A-Za-z][A-Za-z0-9'-]{2,}")
                .findAll(sentence.lowercase())
                .map { it.value }
                .filter { it !in stopWords }
                .toList()
            words.forEach { wordFreq[it] = (wordFreq[it] ?: 0) + 1 }
            words
        }

        val docCount = rawSentences.size.coerceAtLeast(1)
        val df = mutableMapOf<String, Int>()
        sentenceTokens.forEach { tokens ->
            tokens.distinct().forEach { t -> df[t] = (df[t] ?: 0) + 1 }
        }

        val scored = rawSentences.mapIndexed { idx, sentence ->
            val tokens = sentenceTokens[idx]
            val score = if (tokens.isEmpty()) 0.0 else {
                val sumTfIdf = tokens.sumOf { w ->
                    val tf = (wordFreq[w] ?: 1).toDouble()
                    val idf = ln((docCount + 1.0) / ((df[w] ?: 1).toDouble() + 0.5)) + 1.0
                    tf * idf
                }
                val positionBonus = if (idx == 0) 1.25 else 1.0
                (sumTfIdf / tokens.size.coerceAtLeast(1)) * positionBonus
            }
            Triple(idx, sentence, score)
        }

        val topSummary = scored
            .sortedByDescending { it.third }
            .take(maxSentences.coerceIn(1, 8))
            .sortedBy { it.first }
            .map { it.second }

        val topKeywords = wordFreq.entries
            .sortedByDescending { it.value }
            .take(10)
            .map { it.key }

        val emails = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
            .findAll(normalized).map { it.value }.distinct().toList()
        val urls = Regex("https?://[^\\s)>,\"']+")
            .findAll(normalized).map { it.value }.distinct().toList()
        val phones = Regex("(?:\\+?\\d{1,3}[\\s.-]?)?(?:\\(\\d{3}\\)|\\d{3})[\\s.-]\\d{3}[\\s.-]\\d{4}")
            .findAll(normalized).map { it.value.trim() }.distinct().toList()
        val dates = Regex("\\b(?:\\d{4}-\\d{2}-\\d{2}|\\d{1,2}/\\d{1,2}/\\d{2,4}|(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\\s+\\d{1,2},?\\s+\\d{4})\\b", RegexOption.IGNORE_CASE)
            .findAll(normalized).map { it.value }.distinct().toList()
        val currencies = Regex("(?:[$€£₹]\\s?\\d[\\d,]*(?:\\.\\d{1,2})?|\\b\\d[\\d,]*(?:\\.\\d{2})\\s?(?:USD|EUR|GBP|INR)\\b)")
            .findAll(normalized).map { it.value }.distinct().toList()
        val headings = normalized.lines()
            .map { it.trim() }
            .filter { it.startsWith("#") }
            .map { it.trimStart('#').trim() }
            .filter { it.isNotBlank() }

        return LocalTextAnalysisReport(
            summarySentences = topSummary,
            topKeywords = topKeywords,
            emails = emails,
            urls = urls,
            phoneNumbers = phones,
            dates = dates,
            currencyAmounts = currencies,
            headings = headings
        )
    }

    suspend fun exportTextToPdf(
        text: String,
        outputPdf: File,
        title: String = "Document"
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val margin = 46f
            val pageW = PDRectangle.A4.width
            val pageH = PDRectangle.A4.height
            val usableW = pageW - margin * 2
            val fontSize = 10.5f
            val leading = 15f

            val rawLines = text.replace("\r\n", "\n").lines()
            val renderRows = mutableListOf<Pair<Boolean, String>>() // isHeading, text
            if (title.isNotBlank()) {
                renderRows += true to title
                renderRows += false to ""
            }
            rawLines.forEach { raw ->
                val trimmed = raw.trimStart()
                val isHeading = trimmed.startsWith("#")
                val cleanLine = sanitizeAscii(if (isHeading) trimmed.trimStart('#').trim() else raw)
                if (cleanLine.isEmpty()) {
                    renderRows += false to ""
                } else {
                    val maxChars = if (isHeading) 58 else 86
                    wrapLine(cleanLine, maxChars).forEach { wrapped ->
                        renderRows += isHeading to wrapped
                    }
                }
            }

            var pages = 0
            PDDocument().use { doc ->
                var idx = 0
                while (idx < renderRows.size || pages == 0) {
                    val page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    pages++
                    PDPageContentStream(doc, page).use { cs ->
                        var y = pageH - margin
                        while (idx < renderRows.size && y > margin) {
                            val (isHeading, lineText) = renderRows[idx]
                            if (lineText.isNotEmpty()) {
                                cs.beginText()
                                cs.setFont(
                                    if (isHeading) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA,
                                    if (isHeading) 14f else fontSize
                                )
                                if (isHeading) cs.setNonStrokingColor(16, 42, 67) else cs.setNonStrokingColor(30, 41, 59)
                                cs.newLineAtOffset(margin, y)
                                cs.showText(lineText)
                                cs.endText()
                            }
                            y -= if (isHeading) 20f else leading
                            idx++
                        }
                    }
                    if (renderRows.isEmpty()) break
                }
                PdfValidationAndIo.saveAndValidate(doc, outputPdf)
            }
            pages
        }
    }

    suspend fun exportTextToDocx(
        text: String,
        outputDocx: File,
        title: String = "Document"
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val paragraphs = buildString {
                if (title.isNotBlank()) {
                    append("<w:p><w:r><w:rPr><w:b/><w:sz w:val=\"32\"/></w:rPr><w:t>")
                    append(xmlEscape(title))
                    append("</w:t></w:r></w:p>")
                }
                text.replace("\r\n", "\n").lines().forEach { line ->
                    val trimmed = line.trimStart()
                    val isHeading = trimmed.startsWith("#")
                    val content = if (isHeading) trimmed.trimStart('#').trim() else line
                    append("<w:p><w:r>")
                    if (isHeading) append("<w:rPr><w:b/><w:sz w:val=\"26\"/></w:rPr>")
                    append("<w:t xml:space=\"preserve\">")
                    append(xmlEscape(content))
                    append("</w:t></w:r></w:p>")
                }
            }

            val contentTypes = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""

            val rootRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

            val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>$paragraphs</w:body>
</w:document>"""

            ZipOutputStream(FileOutputStream(outputDocx)).use { zos ->
                fun put(name: String, content: String) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                put("[Content_Types].xml", contentTypes)
                put("_rels/.rels", rootRels)
                put("word/document.xml", docXml)
            }
            outputDocx
        }
    }

    private fun wrapLine(line: String, maxChars: Int): List<String> {
        if (line.length <= maxChars) return listOf(line)
        val out = mutableListOf<String>()
        var remaining = line
        while (remaining.length > maxChars) {
            val splitAt = remaining.lastIndexOf(' ', maxChars).let { if (it <= 10) maxChars else it }
            out += remaining.substring(0, splitAt).trimEnd()
            remaining = remaining.substring(splitAt).trimStart()
        }
        if (remaining.isNotEmpty()) out += remaining
        return out
    }

    private fun sanitizeAscii(s: String): String =
        s.replace('\t', ' ').replace(Regex("[^\\x20-\\x7E]"), " ")

    private fun xmlEscape(s: String): String =
        s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
}
