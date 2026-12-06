package com.example.domain.model

enum class ComparisonStrategy(val label: String) {
    PDF("PDF Page & Visual Diff"),
    DOCX_RICH("DOCX Text, Formatting & Structure Diff"),
    SPREADSHEET("Spreadsheet Cell, Formula & Structure Diff"),
    PRESENTATION("Presentation Slide & Object Diff"),
    IMAGE_VISUAL("Image Pixel & Dimension Diff"),
    PLAIN_TEXT("Line & Character Text Diff"),
    UNSUPPORTED("Unsupported Pair")
}

enum class DiffKind(val label: String) {
    ADDED("Added"),
    REMOVED("Removed"),
    MODIFIED("Modified"),
    FORMATTING_CHANGED("Formatting"),
    STRUCTURAL("Structure"),
    UNCHANGED("Unchanged")
}

enum class DiffScopeCategory(val label: String) {
    TEXT("Text"),
    FORMATTING("Formatting"),
    STRUCTURE("Structure"),
    FORMULA("Formula"),
    VALUE("Value"),
    SLIDE_OBJECT("Slide Object"),
    VISUAL_PIXEL("Visual"),
    PAGE_LAYOUT("Page Layout")
}

data class ComparisonDiffItem(
    val id: String,
    val location: String,
    val kind: DiffKind,
    val scopeCategory: DiffScopeCategory,
    val summary: String,
    val beforeDetail: String = "",
    val afterDetail: String = ""
)

data class UniversalComparisonReport(
    val strategy: ComparisonStrategy,
    val fileAName: String,
    val fileBName: String,
    val isPartialComparison: Boolean,
    val scopeDisclosure: String,
    val addedCount: Int,
    val removedCount: Int,
    val modifiedCount: Int,
    val formattingChangeCount: Int,
    val structuralChangeCount: Int,
    val unchangedCount: Int,
    val visualDiffPercent: Float? = null,
    val items: List<ComparisonDiffItem>
) {
    val totalDifferences: Int
        get() = items.count { it.kind != DiffKind.UNCHANGED }

    fun toPlainTextReport(): String = buildString {
        appendLine("FORGE STUDIO 2.2 — UNIVERSAL COMPARISON REPORT")
        appendLine("Strategy: ${strategy.label}")
        appendLine("File A: $fileAName")
        appendLine("File B: $fileBName")
        appendLine("Scope Notice: $scopeDisclosure")
        appendLine("Totals: +$addedCount added | -$removedCount removed | ~$modifiedCount modified | $formattingChangeCount formatting | $structuralChangeCount structural | $unchangedCount unchanged")
        visualDiffPercent?.let { appendLine("Visual Pixel Difference: ${"%.2f".format(it)}%") }
        appendLine()
        items.filter { it.kind != DiffKind.UNCHANGED }.forEachIndexed { idx, item ->
            appendLine("${idx + 1}. [${item.kind.label} · ${item.scopeCategory.label}] ${item.location}: ${item.summary}")
            if (item.beforeDetail.isNotBlank()) appendLine("   Before: ${item.beforeDetail}")
            if (item.afterDetail.isNotBlank()) appendLine("   After:  ${item.afterDetail}")
        }
    }
}
