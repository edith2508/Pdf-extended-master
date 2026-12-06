package com.example.engine

import android.graphics.BitmapFactory
import com.example.domain.model.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

/**
 * Forge Studio 2.2 Universal Multi-Format Comparison Engine.
 * Selects the genuine format-specific comparison strategy for PDF, DOCX, XLSX/CSV, PPTX, Images,
 * and Plain Text/Markdown — never presenting extracted plain-text diff as complete document comparison.
 */
class UniversalComparisonEngine(
    private val pdfCompareEngine: PdfConvertCompareBusinessEngine,
    private val richDocEngine: RichDocumentEngine,
    private val spreadsheetEngine: SpreadsheetStudioEngine,
    private val presentationEngine: PresentationStudioEngine
) {

    suspend fun compareFiles(
        fileA: File,
        fileB: File,
        onProgress: (Float) -> Unit = {}
    ): Result<UniversalComparisonReport> = withContext(Dispatchers.IO) {
        runCatching {
            require(fileA.exists() && fileB.exists()) { "Both comparison files must exist locally." }
            val extA = fileA.extension.lowercase()
            val extB = fileB.extension.lowercase()
            val catA = ExpandedFileCategory.fromExtension(extA)
            val catB = ExpandedFileCategory.fromExtension(extB)

            when {
                extA == "pdf" && extB == "pdf" -> comparePdfFiles(fileA, fileB, onProgress)
                extA == "docx" && extB == "docx" -> {
                    onProgress(0.25f)
                    val a = richDocEngine.loadDocument(fileA).getOrThrow()
                    val b = richDocEngine.loadDocument(fileB).getOrThrow()
                    onProgress(0.75f)
                    compareRichDocuments(a, b, fileA.name, fileB.name).also { onProgress(1f) }
                }
                (catA == ExpandedFileCategory.SPREADSHEET || catA == ExpandedFileCategory.CSV_STRUCTURED) &&
                    (catB == ExpandedFileCategory.SPREADSHEET || catB == ExpandedFileCategory.CSV_STRUCTURED) -> {
                    onProgress(0.25f)
                    val a = spreadsheetEngine.loadWorkbook(fileA).getOrThrow()
                    val b = spreadsheetEngine.loadWorkbook(fileB).getOrThrow()
                    onProgress(0.75f)
                    compareWorkbooks(a, b, fileA.name, fileB.name).also { onProgress(1f) }
                }
                extA == "pptx" && extB == "pptx" -> {
                    onProgress(0.25f)
                    val a = presentationEngine.loadPresentation(fileA).getOrThrow()
                    val b = presentationEngine.loadPresentation(fileB).getOrThrow()
                    onProgress(0.75f)
                    comparePresentations(a, b, fileA.name, fileB.name).also { onProgress(1f) }
                }
                catA == ExpandedFileCategory.IMAGE && catB == ExpandedFileCategory.IMAGE -> {
                    compareImages(fileA, fileB, onProgress)
                }
                catA == ExpandedFileCategory.PLAIN_TEXT_MARKDOWN && catB == ExpandedFileCategory.PLAIN_TEXT_MARKDOWN -> {
                    comparePlainText(fileA.readText(), fileB.readText(), fileA.name, fileB.name).also { onProgress(1f) }
                }
                else -> UniversalComparisonReport(
                    strategy = ComparisonStrategy.UNSUPPORTED,
                    fileAName = fileA.name,
                    fileBName = fileB.name,
                    isPartialComparison = true,
                    scopeDisclosure = "Cannot perform structural comparison between .${extA.ifBlank { "unknown" }} and .${extB.ifBlank { "unknown" }}. Choose two compatible files (PDF, DOCX, XLSX/CSV, PPTX, Images, or Text/MD).",
                    addedCount = 0,
                    removedCount = 0,
                    modifiedCount = 0,
                    formattingChangeCount = 0,
                    structuralChangeCount = 0,
                    unchangedCount = 0,
                    items = emptyList()
                )
            }
        }
    }

    private suspend fun comparePdfFiles(
        fileA: File,
        fileB: File,
        onProgress: (Float) -> Unit
    ): UniversalComparisonReport {
        val rep = pdfCompareEngine.comparePdfs(fileA = fileA, fileB = fileB, onProgress = onProgress)
        val items = mutableListOf<ComparisonDiffItem>()
        var idx = 0

        rep.metadataDifferences.forEach { diff ->
            items += ComparisonDiffItem(
                id = "pdf_meta_${idx++}",
                location = "Document Metadata",
                kind = DiffKind.STRUCTURAL,
                scopeCategory = DiffScopeCategory.STRUCTURE,
                summary = diff
            )
        }

        rep.pageDiffs.forEach { p ->
            val loc = "Page ${p.pageNumber}"
            p.addedLines.forEach { line ->
                items += ComparisonDiffItem(
                    id = "pdf_add_${idx++}",
                    location = loc,
                    kind = DiffKind.ADDED,
                    scopeCategory = DiffScopeCategory.TEXT,
                    summary = "Line added",
                    afterDetail = line
                )
            }
            p.removedLines.forEach { line ->
                items += ComparisonDiffItem(
                    id = "pdf_rem_${idx++}",
                    location = loc,
                    kind = DiffKind.REMOVED,
                    scopeCategory = DiffScopeCategory.TEXT,
                    summary = "Line removed",
                    beforeDetail = line
                )
            }
            p.changedPairs.forEach { (old, new) ->
                items += ComparisonDiffItem(
                    id = "pdf_mod_${idx++}",
                    location = loc,
                    kind = DiffKind.MODIFIED,
                    scopeCategory = DiffScopeCategory.TEXT,
                    summary = "Text line modified",
                    beforeDetail = old,
                    afterDetail = new
                )
            }
            if (p.visualDiffPercent > 0.5f && p.addedLines.isEmpty() && p.removedLines.isEmpty() && p.changedPairs.isEmpty()) {
                items += ComparisonDiffItem(
                    id = "pdf_vis_${idx++}",
                    location = loc,
                    kind = DiffKind.MODIFIED,
                    scopeCategory = DiffScopeCategory.VISUAL_PIXEL,
                    summary = "Visual layout/graphic difference (${"%.1f".format(p.visualDiffPercent)}% pixels changed)"
                )
            }
        }

        val unchangedPages = rep.pageDiffs.count {
            it.addedLines.isEmpty() && it.removedLines.isEmpty() && it.changedPairs.isEmpty() && it.visualDiffPercent <= 0.5f
        }

        return UniversalComparisonReport(
            strategy = ComparisonStrategy.PDF,
            fileAName = rep.fileAName,
            fileBName = rep.fileBName,
            isPartialComparison = false,
            scopeDisclosure = "Compares per-page extracted text, rendered page pixels, page counts, and PDF document metadata. Review aid — not a certified legal/forensic tool.",
            addedCount = rep.totalAddedLines,
            removedCount = rep.totalRemovedLines,
            modifiedCount = rep.totalChangedLines,
            formattingChangeCount = 0,
            structuralChangeCount = rep.metadataDifferences.size,
            unchangedCount = unchangedPages,
            visualDiffPercent = rep.averageVisualDiffPercent,
            items = items
        )
    }

    /**
     * Genuine rich DOCX document comparison distinguishing text differences, formatting changes,
     * table/image/break structural changes, and page layout differences.
     */
    fun compareRichDocuments(
        docA: RichDocumentModel,
        docB: RichDocumentModel,
        nameA: String = docA.title,
        nameB: String = docB.title
    ): UniversalComparisonReport {
        val items = mutableListOf<ComparisonDiffItem>()
        var idSeq = 0

        // 1. Page layout differences
        if (docA.pageSettings != docB.pageSettings) {
            val psA = docA.pageSettings
            val psB = docB.pageSettings
            val changes = buildList {
                if (psA.pageSize != psB.pageSize) add("Page size: ${psA.pageSize.label} → ${psB.pageSize.label}")
                if (psA.landscape != psB.landscape) add("Orientation: ${if (psA.landscape) "Landscape" else "Portrait"} → ${if (psB.landscape) "Landscape" else "Portrait"}")
                if (psA.marginTopPt != psB.marginTopPt || psA.marginLeftPt != psB.marginLeftPt) add("Margins changed")
                if (psA.headerText != psB.headerText) add("Header: \"${psA.headerText}\" → \"${psB.headerText}\"")
                if (psA.footerText != psB.footerText) add("Footer: \"${psA.footerText}\" → \"${psB.footerText}\"")
                if (psA.showPageNumbers != psB.showPageNumbers) add("Page numbers: ${psA.showPageNumbers} → ${psB.showPageNumbers}")
                if (psA.differentFirstPage != psB.differentFirstPage) add("Different first page: ${psA.differentFirstPage} → ${psB.differentFirstPage}")
                if (psA.pageBorderEnabled != psB.pageBorderEnabled) add("Page border: ${psA.pageBorderEnabled} → ${psB.pageBorderEnabled}")
            }
            if (changes.isNotEmpty()) {
                items += ComparisonDiffItem(
                    id = "doc_ps_${idSeq++}",
                    location = "Page Layout",
                    kind = DiffKind.STRUCTURAL,
                    scopeCategory = DiffScopeCategory.PAGE_LAYOUT,
                    summary = changes.joinToString(" · ")
                )
            }
        }

        // 2. Block-by-block comparison across paragraphs, tables, images, page breaks
        val maxBlocks = maxOf(docA.blocks.size, docB.blocks.size)
        var unchanged = 0
        for (i in 0 until maxBlocks) {
            val bA = docA.blocks.getOrNull(i)
            val bB = docB.blocks.getOrNull(i)
            val loc = "Block ${i + 1}"

            when {
                bA == null && bB != null -> {
                    items += ComparisonDiffItem(
                        id = "doc_add_${idSeq++}",
                        location = loc,
                        kind = DiffKind.ADDED,
                        scopeCategory = if (bB is DocBlock.Paragraph) DiffScopeCategory.TEXT else DiffScopeCategory.STRUCTURE,
                        summary = "Added ${describeBlockKind(bB)}",
                        afterDetail = summarizeBlock(bB)
                    )
                }
                bA != null && bB == null -> {
                    items += ComparisonDiffItem(
                        id = "doc_rem_${idSeq++}",
                        location = loc,
                        kind = DiffKind.REMOVED,
                        scopeCategory = if (bA is DocBlock.Paragraph) DiffScopeCategory.TEXT else DiffScopeCategory.STRUCTURE,
                        summary = "Removed ${describeBlockKind(bA)}",
                        beforeDetail = summarizeBlock(bA)
                    )
                }
                bA != null && bB != null -> {
                    if (bA::class != bB::class) {
                        items += ComparisonDiffItem(
                            id = "doc_type_${idSeq++}",
                            location = loc,
                            kind = DiffKind.STRUCTURAL,
                            scopeCategory = DiffScopeCategory.STRUCTURE,
                            summary = "Changed block type: ${describeBlockKind(bA)} → ${describeBlockKind(bB)}",
                            beforeDetail = summarizeBlock(bA),
                            afterDetail = summarizeBlock(bB)
                        )
                    } else if (bA is DocBlock.Paragraph && bB is DocBlock.Paragraph) {
                        val txtA = bA.plainText()
                        val txtB = bB.plainText()
                        val fmtDiffs = detectParagraphFormattingDiffs(bA, bB)
                        if (txtA == txtB && fmtDiffs.isEmpty()) {
                            unchanged++
                        } else {
                            if (txtA != txtB) {
                                items += ComparisonDiffItem(
                                    id = "doc_txt_${idSeq++}",
                                    location = "$loc (Paragraph)",
                                    kind = DiffKind.MODIFIED,
                                    scopeCategory = DiffScopeCategory.TEXT,
                                    summary = "Paragraph text modified",
                                    beforeDetail = txtA.take(220),
                                    afterDetail = txtB.take(220)
                                )
                            }
                            if (fmtDiffs.isNotEmpty()) {
                                items += ComparisonDiffItem(
                                    id = "doc_fmt_${idSeq++}",
                                    location = "$loc (Formatting)",
                                    kind = DiffKind.FORMATTING_CHANGED,
                                    scopeCategory = DiffScopeCategory.FORMATTING,
                                    summary = fmtDiffs.joinToString(" · "),
                                    beforeDetail = txtA.take(120),
                                    afterDetail = txtB.take(120)
                                )
                            }
                        }
                    } else if (bA is DocBlock.Table && bB is DocBlock.Table) {
                        if (bA.rows == bB.rows && bA.headerRow == bB.headerRow) {
                            unchanged++
                        } else {
                            val dimA = "${bA.rows.size}×${bA.rows.maxOfOrNull { it.size } ?: 0}"
                            val dimB = "${bB.rows.size}×${bB.rows.maxOfOrNull { it.size } ?: 0}"
                            val changedCells = countTableCellDiffs(bA.rows, bB.rows)
                            items += ComparisonDiffItem(
                                id = "doc_tbl_${idSeq++}",
                                location = "$loc (Table)",
                                kind = if (dimA != dimB) DiffKind.STRUCTURAL else DiffKind.MODIFIED,
                                scopeCategory = DiffScopeCategory.STRUCTURE,
                                summary = if (dimA != dimB) "Table resized ($dimA → $dimB), $changedCells cell(s) changed"
                                else "Table updated ($changedCells cell(s) changed)",
                                beforeDetail = bA.rows.firstOrNull()?.joinToString(" | ").orEmpty(),
                                afterDetail = bB.rows.firstOrNull()?.joinToString(" | ").orEmpty()
                            )
                        }
                    } else if (bA is DocBlock.Image && bB is DocBlock.Image) {
                        if (bA.caption == bB.caption && bA.widthFraction == bB.widthFraction && bA.localFilePath == bB.localFilePath) {
                            unchanged++
                        } else {
                            items += ComparisonDiffItem(
                                id = "doc_img_${idSeq++}",
                                location = "$loc (Image)",
                                kind = DiffKind.MODIFIED,
                                scopeCategory = DiffScopeCategory.STRUCTURE,
                                summary = "Image properties or media updated",
                                beforeDetail = "Caption: ${bA.caption} · Width: ${(bA.widthFraction * 100).toInt()}%",
                                afterDetail = "Caption: ${bB.caption} · Width: ${(bB.widthFraction * 100).toInt()}%"
                            )
                        }
                    } else {
                        unchanged++
                    }
                }
            }
        }

        // Page-count structural difference
        val pagesA = docA.blocks.count { it is DocBlock.PageBreak } + 1
        val pagesB = docB.blocks.count { it is DocBlock.PageBreak } + 1
        if (pagesA != pagesB) {
            items += ComparisonDiffItem(
                id = "doc_pg_${idSeq++}",
                location = "Pagination",
                kind = DiffKind.STRUCTURAL,
                scopeCategory = DiffScopeCategory.PAGE_LAYOUT,
                summary = "Explicit page-break sections changed ($pagesA → $pagesB)"
            )
        }
        if (docA.footnotes != docB.footnotes) {
            items += ComparisonDiffItem(
                id = "doc_fn_${idSeq++}",
                location = "Footnotes / Endnotes",
                kind = DiffKind.MODIFIED,
                scopeCategory = DiffScopeCategory.TEXT,
                summary = "Notes changed (${docA.footnotes.size} → ${docB.footnotes.size})"
            )
        }
        if (docA.comments != docB.comments) {
            items += ComparisonDiffItem(
                id = "doc_cmt_${idSeq++}",
                location = "Review Comments",
                kind = DiffKind.MODIFIED,
                scopeCategory = DiffScopeCategory.TEXT,
                summary = "Review comments changed (${docA.comments.size} → ${docB.comments.size})"
            )
        }

        return UniversalComparisonReport(
            strategy = ComparisonStrategy.DOCX_RICH,
            fileAName = nameA,
            fileBName = nameB,
            isPartialComparison = false,
            scopeDisclosure = "Compares rich text content, run & paragraph formatting (bold/italic/underline/font/size/color/alignment/headings), tables, images, page breaks, and page layout settings.",
            addedCount = items.count { it.kind == DiffKind.ADDED },
            removedCount = items.count { it.kind == DiffKind.REMOVED },
            modifiedCount = items.count { it.kind == DiffKind.MODIFIED },
            formattingChangeCount = items.count { it.kind == DiffKind.FORMATTING_CHANGED },
            structuralChangeCount = items.count { it.kind == DiffKind.STRUCTURAL },
            unchangedCount = unchanged,
            items = items
        )
    }

    /**
     * Genuine multi-sheet spreadsheet comparison distinguishing cell values, formulas,
     * cell formatting, and worksheet structure (added/removed sheets & dimensions).
     */
    fun compareWorkbooks(
        wbA: SpreadsheetWorkbook,
        wbB: SpreadsheetWorkbook,
        nameA: String = wbA.title,
        nameB: String = wbB.title
    ): UniversalComparisonReport {
        val calcA = SpreadsheetFormulaEngine.recalculateWorkbook(wbA)
        val calcB = SpreadsheetFormulaEngine.recalculateWorkbook(wbB)
        val items = mutableListOf<ComparisonDiffItem>()
        var idSeq = 0
        var unchanged = 0

        val sheetsA = calcA.sheets.associateBy { it.name }
        val sheetsB = calcB.sheets.associateBy { it.name }
        val allNames = (calcA.sheets.map { it.name } + calcB.sheets.map { it.name }).distinct()

        for (sheetName in allNames) {
            val sA = sheetsA[sheetName]
            val sB = sheetsB[sheetName]
            when {
                sA == null && sB != null -> {
                    val (r, c) = sB.usedBounds()
                    items += ComparisonDiffItem(
                        id = "sh_add_${idSeq++}",
                        location = "Sheet \"$sheetName\"",
                        kind = DiffKind.ADDED,
                        scopeCategory = DiffScopeCategory.STRUCTURE,
                        summary = "Worksheet added ($r rows × $c cols)"
                    )
                }
                sA != null && sB == null -> {
                    val (r, c) = sA.usedBounds()
                    items += ComparisonDiffItem(
                        id = "sh_rem_${idSeq++}",
                        location = "Sheet \"$sheetName\"",
                        kind = DiffKind.REMOVED,
                        scopeCategory = DiffScopeCategory.STRUCTURE,
                        summary = "Worksheet removed ($r rows × $c cols)"
                    )
                }
                sA != null && sB != null -> {
                    val (rA, cA) = sA.usedBounds()
                    val (rB, cB) = sB.usedBounds()
                    if (rA != rB || cA != cB) {
                        items += ComparisonDiffItem(
                            id = "sh_dim_${idSeq++}",
                            location = "Sheet \"$sheetName\"",
                            kind = DiffKind.STRUCTURAL,
                            scopeCategory = DiffScopeCategory.STRUCTURE,
                            summary = "Used range changed (${rA}×${cA} → ${rB}×${cB})"
                        )
                    }
                    val allKeys = (sA.cells.keys + sB.cells.keys).sorted()
                    for (key in allKeys) {
                        val parts = key.split(":")
                        val r = parts.getOrNull(0)?.toIntOrNull() ?: continue
                        val c = parts.getOrNull(1)?.toIntOrNull() ?: continue
                        val cellRef = "$sheetName!${SpreadsheetWorkbook.cellRef(r, c)}"
                        val cellA = sA.cells[key] ?: CellData()
                        val cellB = sB.cells[key] ?: CellData()

                        val formulaChanged = cellA.isFormula != cellB.isFormula || (cellA.isFormula && cellA.rawInput != cellB.rawInput)
                        val valChanged = cellA.displayText != cellB.displayText
                        val fmtChanged = cellA.style != cellB.style

                        if (!formulaChanged && !valChanged && !fmtChanged) {
                            unchanged++
                        } else {
                            if (cellA.rawInput.isEmpty() && cellB.rawInput.isNotEmpty()) {
                                items += ComparisonDiffItem(
                                    id = "cell_add_${idSeq++}",
                                    location = cellRef,
                                    kind = DiffKind.ADDED,
                                    scopeCategory = if (cellB.isFormula) DiffScopeCategory.FORMULA else DiffScopeCategory.VALUE,
                                    summary = if (cellB.isFormula) "Formula cell added" else "Cell value added",
                                    afterDetail = if (cellB.isFormula) "${cellB.rawInput} → ${cellB.displayText}" else cellB.displayText
                                )
                            } else if (cellA.rawInput.isNotEmpty() && cellB.rawInput.isEmpty()) {
                                items += ComparisonDiffItem(
                                    id = "cell_rem_${idSeq++}",
                                    location = cellRef,
                                    kind = DiffKind.REMOVED,
                                    scopeCategory = if (cellA.isFormula) DiffScopeCategory.FORMULA else DiffScopeCategory.VALUE,
                                    summary = "Cell cleared",
                                    beforeDetail = if (cellA.isFormula) "${cellA.rawInput} → ${cellA.displayText}" else cellA.displayText
                                )
                            } else {
                                if (formulaChanged) {
                                    items += ComparisonDiffItem(
                                        id = "cell_frm_${idSeq++}",
                                        location = cellRef,
                                        kind = DiffKind.MODIFIED,
                                        scopeCategory = DiffScopeCategory.FORMULA,
                                        summary = "Formula modified",
                                        beforeDetail = "${cellA.rawInput} (= ${cellA.displayText})",
                                        afterDetail = "${cellB.rawInput} (= ${cellB.displayText})"
                                    )
                                } else if (valChanged) {
                                    items += ComparisonDiffItem(
                                        id = "cell_val_${idSeq++}",
                                        location = cellRef,
                                        kind = DiffKind.MODIFIED,
                                        scopeCategory = DiffScopeCategory.VALUE,
                                        summary = "Cell value modified",
                                        beforeDetail = cellA.displayText,
                                        afterDetail = cellB.displayText
                                    )
                                }
                                if (fmtChanged) {
                                    items += ComparisonDiffItem(
                                        id = "cell_fmt_${idSeq++}",
                                        location = cellRef,
                                        kind = DiffKind.FORMATTING_CHANGED,
                                        scopeCategory = DiffScopeCategory.FORMATTING,
                                        summary = "Cell style/number format changed",
                                        beforeDetail = "${cellA.style.numberFormat.label}, bold=${cellA.style.bold}",
                                        afterDetail = "${cellB.style.numberFormat.label}, bold=${cellB.style.bold}"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        return UniversalComparisonReport(
            strategy = ComparisonStrategy.SPREADSHEET,
            fileAName = nameA,
            fileBName = nameB,
            isPartialComparison = false,
            scopeDisclosure = "Compares worksheet names, dimensions, raw formulas, recalculated values, and cell formatting across all sheets.",
            addedCount = items.count { it.kind == DiffKind.ADDED },
            removedCount = items.count { it.kind == DiffKind.REMOVED },
            modifiedCount = items.count { it.kind == DiffKind.MODIFIED },
            formattingChangeCount = items.count { it.kind == DiffKind.FORMATTING_CHANGED },
            structuralChangeCount = items.count { it.kind == DiffKind.STRUCTURAL },
            unchangedCount = unchanged,
            items = items
        )
    }

    /**
     * Presentation slide-by-slide and object-level comparison.
     */
    fun comparePresentations(
        deckA: PresentationDeck,
        deckB: PresentationDeck,
        nameA: String = deckA.title,
        nameB: String = deckB.title
    ): UniversalComparisonReport {
        val items = mutableListOf<ComparisonDiffItem>()
        var idSeq = 0
        var unchanged = 0

        if (deckA.aspectRatio != deckB.aspectRatio) {
            items += ComparisonDiffItem(
                id = "ppt_ar_${idSeq++}",
                location = "Deck Dimensions",
                kind = DiffKind.STRUCTURAL,
                scopeCategory = DiffScopeCategory.STRUCTURE,
                summary = "Aspect ratio changed (${deckA.aspectRatio.label} → ${deckB.aspectRatio.label})"
            )
        }

        val maxSlides = maxOf(deckA.slides.size, deckB.slides.size)
        for (i in 0 until maxSlides) {
            val sA = deckA.slides.getOrNull(i)
            val sB = deckB.slides.getOrNull(i)
            val loc = "Slide ${i + 1}"
            when {
                sA == null && sB != null -> {
                    items += ComparisonDiffItem(
                        id = "sl_add_${idSeq++}",
                        location = loc,
                        kind = DiffKind.ADDED,
                        scopeCategory = DiffScopeCategory.STRUCTURE,
                        summary = "Slide added (${sB.titleSummary()}, ${sB.elements.size} object(s))"
                    )
                }
                sA != null && sB == null -> {
                    items += ComparisonDiffItem(
                        id = "sl_rem_${idSeq++}",
                        location = loc,
                        kind = DiffKind.REMOVED,
                        scopeCategory = DiffScopeCategory.STRUCTURE,
                        summary = "Slide removed (${sA.titleSummary()})"
                    )
                }
                sA != null && sB != null -> {
                    var slideChanged = false
                    if (sA.backgroundColorArgb != sB.backgroundColorArgb) {
                        slideChanged = true
                        items += ComparisonDiffItem(
                            id = "sl_bg_${idSeq++}",
                            location = loc,
                            kind = DiffKind.FORMATTING_CHANGED,
                            scopeCategory = DiffScopeCategory.FORMATTING,
                            summary = "Slide background color changed"
                        )
                    }
                    if (sA.speakerNotes.trim() != sB.speakerNotes.trim()) {
                        slideChanged = true
                        items += ComparisonDiffItem(
                            id = "sl_notes_${idSeq++}",
                            location = "$loc (Notes)",
                            kind = DiffKind.MODIFIED,
                            scopeCategory = DiffScopeCategory.TEXT,
                            summary = "Speaker notes updated",
                            beforeDetail = sA.speakerNotes.take(140),
                            afterDetail = sB.speakerNotes.take(140)
                        )
                    }
                    val textsA = sA.elements.filterIsInstance<SlideElement.TextBox>().map { it.text.trim() }
                    val textsB = sB.elements.filterIsInstance<SlideElement.TextBox>().map { it.text.trim() }
                    if (textsA != textsB) {
                        slideChanged = true
                        items += ComparisonDiffItem(
                            id = "sl_txt_${idSeq++}",
                            location = "$loc (Text Objects)",
                            kind = DiffKind.MODIFIED,
                            scopeCategory = DiffScopeCategory.SLIDE_OBJECT,
                            summary = "Slide text boxes changed",
                            beforeDetail = textsA.joinToString(" | ").take(160),
                            afterDetail = textsB.joinToString(" | ").take(160)
                        )
                    }
                    if (sA.elements.size != sB.elements.size) {
                        slideChanged = true
                        items += ComparisonDiffItem(
                            id = "sl_cnt_${idSeq++}",
                            location = "$loc (Objects)",
                            kind = DiffKind.STRUCTURAL,
                            scopeCategory = DiffScopeCategory.SLIDE_OBJECT,
                            summary = "Object count changed (${sA.elements.size} → ${sB.elements.size})"
                        )
                    }
                    if (!slideChanged) unchanged++
                }
            }
        }

        return UniversalComparisonReport(
            strategy = ComparisonStrategy.PRESENTATION,
            fileAName = nameA,
            fileBName = nameB,
            isPartialComparison = false,
            scopeDisclosure = "Compares slide structure, aspect ratio, backgrounds, text/shape/image objects, and speaker notes across both decks.",
            addedCount = items.count { it.kind == DiffKind.ADDED },
            removedCount = items.count { it.kind == DiffKind.REMOVED },
            modifiedCount = items.count { it.kind == DiffKind.MODIFIED },
            formattingChangeCount = items.count { it.kind == DiffKind.FORMATTING_CHANGED },
            structuralChangeCount = items.count { it.kind == DiffKind.STRUCTURAL },
            unchangedCount = unchanged,
            items = items
        )
    }

    private fun compareImages(
        fileA: File,
        fileB: File,
        onProgress: (Float) -> Unit
    ): UniversalComparisonReport {
        onProgress(0.2f)
        val bmpA = BitmapFactory.decodeFile(fileA.absolutePath)
        val bmpB = BitmapFactory.decodeFile(fileB.absolutePath)
        require(bmpA != null && bmpB != null) { "Unable to decode one or both image files." }

        val items = mutableListOf<ComparisonDiffItem>()
        if (bmpA.width != bmpB.width || bmpA.height != bmpB.height) {
            items += ComparisonDiffItem(
                id = "img_dim",
                location = "Image Dimensions",
                kind = DiffKind.STRUCTURAL,
                scopeCategory = DiffScopeCategory.STRUCTURE,
                summary = "Resolution changed (${bmpA.width}×${bmpA.height} → ${bmpB.width}×${bmpB.height})"
            )
        }

        // Sample a 128×128 comparison grid for fast, bounded-memory pixel comparison
        val gridW = 128
        val gridH = 128
        var diffPixels = 0
        val total = gridW * gridH
        for (gy in 0 until gridH) {
            val yA = (gy * bmpA.height / gridH).coerceIn(0, bmpA.height - 1)
            val yB = (gy * bmpB.height / gridH).coerceIn(0, bmpB.height - 1)
            for (gx in 0 until gridW) {
                val xA = (gx * bmpA.width / gridW).coerceIn(0, bmpA.width - 1)
                val xB = (gx * bmpB.width / gridW).coerceIn(0, bmpB.width - 1)
                val pA = bmpA.getPixel(xA, yA)
                val pB = bmpB.getPixel(xB, yB)
                val delta = abs(((pA shr 16) and 0xFF) - ((pB shr 16) and 0xFF)) +
                    abs(((pA shr 8) and 0xFF) - ((pB shr 8) and 0xFF)) +
                    abs((pA and 0xFF) - (pB and 0xFF))
                if (delta > 18) diffPixels++
            }
        }
        bmpA.recycle()
        bmpB.recycle()
        onProgress(1f)

        val pct = (diffPixels.toFloat() / total.toFloat()) * 100f
        if (diffPixels > 0) {
            items += ComparisonDiffItem(
                id = "img_pix",
                location = "Visual Canvas",
                kind = DiffKind.MODIFIED,
                scopeCategory = DiffScopeCategory.VISUAL_PIXEL,
                summary = "${"%.2f".format(pct)}% of sampled pixels differ significantly"
            )
        }

        return UniversalComparisonReport(
            strategy = ComparisonStrategy.IMAGE_VISUAL,
            fileAName = fileA.name,
            fileBName = fileB.name,
            isPartialComparison = false,
            scopeDisclosure = "Compares image dimensions and sampled RGB pixel luminance/color divergence across a 128×128 grid.",
            addedCount = 0,
            removedCount = 0,
            modifiedCount = if (diffPixels > 0) 1 else 0,
            formattingChangeCount = 0,
            structuralChangeCount = items.count { it.kind == DiffKind.STRUCTURAL },
            unchangedCount = if (diffPixels == 0 && items.isEmpty()) 1 else 0,
            visualDiffPercent = pct,
            items = items
        )
    }

    fun comparePlainText(
        textA: String,
        textB: String,
        nameA: String,
        nameB: String
    ): UniversalComparisonReport {
        val linesA = textA.lines()
        val linesB = textB.lines()
        val maxLines = maxOf(linesA.size, linesB.size)
        val items = mutableListOf<ComparisonDiffItem>()
        var unchanged = 0
        var idSeq = 0

        for (i in 0 until maxLines) {
            val lA = linesA.getOrNull(i)
            val lB = linesB.getOrNull(i)
            val loc = "Line ${i + 1}"
            when {
                lA == null && lB != null -> items += ComparisonDiffItem(
                    id = "txt_add_${idSeq++}", location = loc, kind = DiffKind.ADDED,
                    scopeCategory = DiffScopeCategory.TEXT, summary = "Line added", afterDetail = lB
                )
                lA != null && lB == null -> items += ComparisonDiffItem(
                    id = "txt_rem_${idSeq++}", location = loc, kind = DiffKind.REMOVED,
                    scopeCategory = DiffScopeCategory.TEXT, summary = "Line removed", beforeDetail = lA
                )
                lA != null && lB != null && lA != lB -> {
                    val charDelta = computeCharDeltaSummary(lA, lB)
                    items += ComparisonDiffItem(
                        id = "txt_mod_${idSeq++}", location = loc, kind = DiffKind.MODIFIED,
                        scopeCategory = DiffScopeCategory.TEXT, summary = "Line modified ($charDelta)",
                        beforeDetail = lA, afterDetail = lB
                    )
                }
                else -> unchanged++
            }
        }

        return UniversalComparisonReport(
            strategy = ComparisonStrategy.PLAIN_TEXT,
            fileAName = nameA,
            fileBName = nameB,
            isPartialComparison = false,
            scopeDisclosure = "Performs line-level and character-level difference analysis on plain text / Markdown.",
            addedCount = items.count { it.kind == DiffKind.ADDED },
            removedCount = items.count { it.kind == DiffKind.REMOVED },
            modifiedCount = items.count { it.kind == DiffKind.MODIFIED },
            formattingChangeCount = 0,
            structuralChangeCount = 0,
            unchangedCount = unchanged,
            items = items
        )
    }

    private fun computeCharDeltaSummary(a: String, b: String): String {
        val prefix = a.commonPrefixWith(b).length
        val suffix = a.drop(prefix).commonSuffixWith(b.drop(prefix)).length
        val removedChars = (a.length - prefix - suffix).coerceAtLeast(0)
        val addedChars = (b.length - prefix - suffix).coerceAtLeast(0)
        return "+$addedChars/-$removedChars chars at col ${prefix + 1}"
    }

    private fun describeBlockKind(block: DocBlock): String = when (block) {
        is DocBlock.Paragraph -> if (block.headingLevel > 0) "Heading ${block.headingLevel}" else "Paragraph"
        is DocBlock.Table -> "Table"
        is DocBlock.Image -> "Image"
        is DocBlock.TableOfContents -> "Table of Contents"
        is DocBlock.PageBreak -> "Page Break"
    }

    private fun summarizeBlock(block: DocBlock): String = when (block) {
        is DocBlock.Paragraph -> block.plainText().take(160)
        is DocBlock.Table -> "${block.rows.size}×${block.rows.maxOfOrNull { it.size } ?: 0} table"
        is DocBlock.Image -> block.caption.ifBlank { File(block.localFilePath).name }
        is DocBlock.TableOfContents -> "${block.title} (up to H${block.maxHeadingLevel})"
        is DocBlock.PageBreak -> "Explicit page break"
    }

    private fun detectParagraphFormattingDiffs(a: DocBlock.Paragraph, b: DocBlock.Paragraph): List<String> {
        val diffs = mutableListOf<String>()
        if (a.headingLevel != b.headingLevel) diffs += "Heading: H${a.headingLevel} → H${b.headingLevel}"
        if (a.alignment != b.alignment) diffs += "Align: ${a.alignment.label} → ${b.alignment.label}"
        if (a.listType != b.listType) diffs += "List: ${a.listType.label} → ${b.listType.label}"
        if (a.indentLevel != b.indentLevel) diffs += "Indent: ${a.indentLevel} → ${b.indentLevel}"
        if (a.lineSpacingMultiplier != b.lineSpacingMultiplier) diffs += "Line spacing: ${a.lineSpacingMultiplier} → ${b.lineSpacingMultiplier}"
        if (a.spaceBeforePt != b.spaceBeforePt || a.spaceAfterPt != b.spaceAfterPt) diffs += "Paragraph spacing changed"
        val rA = a.runs.firstOrNull()
        val rB = b.runs.firstOrNull()
        if (rA != null && rB != null) {
            if (rA.bold != rB.bold) diffs += "Bold: ${rA.bold} → ${rB.bold}"
            if (rA.italic != rB.italic) diffs += "Italic: ${rA.italic} → ${rB.italic}"
            if (rA.underline != rB.underline) diffs += "Underline: ${rA.underline} → ${rB.underline}"
            if (rA.superscript != rB.superscript || rA.subscript != rB.subscript) diffs += "Script position changed"
            if (rA.characterSpacingPt != rB.characterSpacingPt) diffs += "Character spacing changed"
            if (rA.fontFamily != rB.fontFamily) diffs += "Font: ${rA.fontFamily.label} → ${rB.fontFamily.label}"
            if (rA.fontSizePt != rB.fontSizePt) diffs += "Size: ${rA.fontSizePt}pt → ${rB.fontSizePt}pt"
            if (rA.textColorArgb != rB.textColorArgb) diffs += "Text color changed"
            if (rA.highlightColorArgb != rB.highlightColorArgb) diffs += "Highlight changed"
        }
        return diffs
    }

    private fun countTableCellDiffs(rowsA: List<List<String>>, rowsB: List<List<String>>): Int {
        val maxR = maxOf(rowsA.size, rowsB.size)
        var changed = 0
        for (r in 0 until maxR) {
            val rowA = rowsA.getOrNull(r) ?: emptyList()
            val rowB = rowsB.getOrNull(r) ?: emptyList()
            val maxC = maxOf(rowA.size, rowB.size)
            for (c in 0 until maxC) {
                if (rowA.getOrNull(c).orEmpty() != rowB.getOrNull(c).orEmpty()) changed++
            }
        }
        return changed
    }

    suspend fun exportReportToPdf(
        report: UniversalComparisonReport,
        outFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            outFile.parentFile?.mkdirs()
            val pageSize = PDRectangle.LETTER
            val margin = 44f
            val maxCharsPerLine = 88

            fun sanitize(s: String): String = s
                .replace("\r\n", " ")
                .replace("\n", " ")
                .replace("→", "->")
                .replace("·", "|")
                .replace("×", "x")
                .map { if (it.code in 32..126) it else ' ' }
                .joinToString("")

            fun wrap(text: String): List<String> {
                val clean = sanitize(text)
                if (clean.length <= maxCharsPerLine) return listOf(clean)
                val out = mutableListOf<String>()
                var idx = 0
                while (idx < clean.length) {
                    val end = (idx + maxCharsPerLine).coerceAtMost(clean.length)
                    out += clean.substring(idx, end)
                    idx = end
                }
                return out
            }

            PDDocument().use { doc ->
                var page = PDPage(pageSize).also { doc.addPage(it) }
                var cs = PDPageContentStream(doc, page)
                var y = pageSize.height - margin

                fun ensureSpace(needed: Float) {
                    if (y - needed < margin) {
                        cs.close()
                        page = PDPage(pageSize).also { doc.addPage(it) }
                        cs = PDPageContentStream(doc, page)
                        y = pageSize.height - margin
                    }
                }

                fun drawLine(text: String, font: PDType1Font, size: Float, r: Int, g: Int, b: Int, spacingAfter: Float = 14f) {
                    wrap(text).forEach { seg ->
                        ensureSpace(spacingAfter)
                        cs.beginText()
                        cs.setFont(font, size)
                        cs.setNonStrokingColor(r, g, b)
                        cs.newLineAtOffset(margin, y)
                        cs.showText(seg)
                        cs.endText()
                        y -= spacingAfter
                    }
                }

                drawLine("FORGE STUDIO 2.2 - UNIVERSAL COMPARISON REPORT", PDType1Font.HELVETICA_BOLD, 14f, 15, 23, 42, 20f)
                drawLine("Strategy: ${report.strategy.label}", PDType1Font.HELVETICA_BOLD, 10.5f, 37, 99, 235, 15f)
                drawLine("Version A: ${report.fileAName}", PDType1Font.HELVETICA, 10f, 30, 41, 59, 14f)
                drawLine("Version B: ${report.fileBName}", PDType1Font.HELVETICA, 10f, 30, 41, 59, 14f)
                drawLine("Scope: ${report.scopeDisclosure}", PDType1Font.HELVETICA_OBLIQUE, 9.5f, 71, 85, 105, 15f)
                drawLine(
                    "Summary: +${report.addedCount} added | -${report.removedCount} removed | ~${report.modifiedCount} modified | ${report.formattingChangeCount} formatting | ${report.structuralChangeCount} structural | ${report.unchangedCount} unchanged",
                    PDType1Font.HELVETICA_BOLD, 9.5f, 15, 23, 42, 18f
                )
                report.visualDiffPercent?.let { pct ->
                    drawLine("Visual Pixel Difference: ${"%.2f".format(pct)}%", PDType1Font.HELVETICA_BOLD, 9.5f, 180, 83, 9, 16f)
                }

                val diffItems = report.items.filter { it.kind != DiffKind.UNCHANGED }
                if (diffItems.isEmpty()) {
                    drawLine("No differences detected within the compared scope.", PDType1Font.HELVETICA, 10f, 22, 101, 52, 16f)
                } else {
                    diffItems.forEachIndexed { idx, item ->
                        ensureSpace(44f)
                        val (r, g, b) = when (item.kind) {
                            DiffKind.ADDED -> Triple(22, 101, 52)
                            DiffKind.REMOVED -> Triple(185, 28, 28)
                            DiffKind.MODIFIED -> Triple(180, 83, 9)
                            DiffKind.FORMATTING_CHANGED -> Triple(37, 99, 235)
                            DiffKind.STRUCTURAL -> Triple(100, 116, 139)
                            DiffKind.UNCHANGED -> Triple(71, 85, 105)
                        }
                        drawLine("${idx + 1}. [${item.kind.label} | ${item.scopeCategory.label}] ${item.location}", PDType1Font.HELVETICA_BOLD, 10f, r, g, b, 13f)
                        drawLine("   ${item.summary}", PDType1Font.HELVETICA, 9.5f, 30, 41, 59, 12.5f)
                        if (item.beforeDetail.isNotBlank()) {
                            drawLine("   Before: ${item.beforeDetail}", PDType1Font.HELVETICA, 9f, 153, 27, 27, 12f)
                        }
                        if (item.afterDetail.isNotBlank()) {
                            drawLine("   After:  ${item.afterDetail}", PDType1Font.HELVETICA, 9f, 22, 101, 52, 12f)
                        }
                        y -= 4f
                    }
                }
                cs.close()
                doc.documentInformation.title = "Comparison Report - ${report.fileAName} vs ${report.fileBName}"
                doc.save(outFile)
            }
            outFile
        }
    }
}
