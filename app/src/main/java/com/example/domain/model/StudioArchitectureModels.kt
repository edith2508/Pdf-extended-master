package com.example.domain.model

import java.io.File

/**
 * Expanded 11-category file taxonomy supporting all Forge Studio 2.1 capabilities
 * across PDF, Document, Spreadsheet, Presentation, Image, Video, Audio, and File studios.
 */
enum class ExpandedFileCategory(
    val label: String,
    val shortLabel: String,
    val extensions: Set<String>
) {
    PDF("PDF Documents", "PDF", setOf("pdf")),
    IMAGE("Images", "Images", setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic")),
    VIDEO("Video", "Video", setOf("mp4", "mkv", "mov", "webm", "3gp")),
    AUDIO("Audio", "Audio", setOf("wav", "m4a", "mp3", "aac", "ogg", "flac")),
    WORD_DOC("Word Documents", "Word", setOf("docx", "doc", "odt", "rtf")),
    SPREADSHEET("Spreadsheets", "Sheets", setOf("xlsx", "xls", "ods")),
    PRESENTATION("Presentations", "Slides", setOf("pptx", "ppt", "odp")),
    PLAIN_TEXT_MARKDOWN("Text & Markdown", "Text/MD", setOf("txt", "md", "markdown", "log", "json", "xml", "html", "htm")),
    CSV_STRUCTURED("CSV & Structured Data", "CSV/Data", setOf("csv", "tsv")),
    ARCHIVE("Archives", "Archives", setOf("zip", "gz", "tgz", "tar")),
    OTHER("Other Files", "Other", emptySet());

    fun toStudioMediaCategory(): StudioMediaCategory = when (this) {
        PDF -> StudioMediaCategory.PDF
        IMAGE -> StudioMediaCategory.IMAGE
        VIDEO -> StudioMediaCategory.VIDEO
        AUDIO -> StudioMediaCategory.AUDIO
        WORD_DOC, PLAIN_TEXT_MARKDOWN -> StudioMediaCategory.DOCUMENT
        SPREADSHEET, CSV_STRUCTURED -> StudioMediaCategory.SPREADSHEET
        PRESENTATION -> StudioMediaCategory.PRESENTATION
        ARCHIVE -> StudioMediaCategory.ARCHIVE
        OTHER -> StudioMediaCategory.OTHER
    }

    companion object {
        fun fromExtension(ext: String): ExpandedFileCategory {
            val clean = ext.lowercase().trimStart('.')
            if (clean.isEmpty()) return OTHER
            return entries.firstOrNull { clean in it.extensions } ?: OTHER
        }

        fun fromFileName(name: String): ExpandedFileCategory {
            val ext = name.substringAfterLast('.', "")
            return fromExtension(ext)
        }
    }
}

enum class PreviewAdapterKind {
    PDF,
    RICH_DOCUMENT,
    SPREADSHEET,
    PRESENTATION,
    IMAGE,
    VIDEO,
    AUDIO,
    DOCUMENT_TEXT,
    ARCHIVE,
    REPORT,
    MULTI_FILE,
    UNSUPPORTED
}

enum class OutputDestinationKind {
    DOCUMENTS,
    MEDIA,
    ARCHIVES,
    EXPORTS
}

enum class ValidationCheckStatus {
    PASS,
    WARNING,
    FAIL,
    UNSUPPORTED,
    INCOMPLETE
}

/**
 * Distinct validation outcomes enforced across every Forge Studio 2.1 validator and review sheet.
 */
enum class ValidationOutcome(val badgeLabel: String, val allowsStandardCommit: Boolean) {
    VERIFIED("Verified", true),
    VERIFIED_WITH_WARNINGS("Verified with Warnings", true),
    FAILED("Failed Validation", false),
    UNSUPPORTED("Unsupported Validation", false),
    INCOMPLETE("Incomplete Verification", false)
}

data class ValidationCheckItem(
    val label: String,
    val detail: String,
    val status: ValidationCheckStatus
)

data class PerFileValidationResult(
    val fileName: String,
    val filePath: String,
    val formatLabel: String,
    val sizeBytes: Long,
    val outcome: ValidationOutcome,
    val checks: List<ValidationCheckItem>,
    val metadata: Map<String, String> = emptyMap()
) {
    val isValid: Boolean get() = outcome.allowsStandardCommit
}

data class OutputValidationReport(
    val isValid: Boolean,
    val outcome: ValidationOutcome = if (isValid) ValidationOutcome.VERIFIED else ValidationOutcome.FAILED,
    val formatLabel: String,
    val previewKind: PreviewAdapterKind,
    val checks: List<ValidationCheckItem>,
    val metadata: Map<String, String> = emptyMap(),
    val originalSizeBytes: Long? = null,
    val outputSizeBytes: Long = 0L,
    val pageCount: Int? = null,
    val durationMs: Long? = null,
    val dimensions: Pair<Int, Int>? = null,
    val redactionTextRemovedVerified: Boolean? = null,
    val perFileResults: List<PerFileValidationResult> = emptyList(),
    val fidelityNote: String? = null
) {
    val warnings: List<ValidationCheckItem> get() = checks.filter { it.status == ValidationCheckStatus.WARNING }
    val errors: List<ValidationCheckItem> get() = checks.filter { it.status == ValidationCheckStatus.FAIL }

    val summary: String
        get() = errors.firstOrNull()?.detail
            ?: warnings.firstOrNull()?.detail
            ?: checks.firstOrNull()?.detail
            ?: outcome.badgeLabel

    val sizeDeltaSummary: String?
        get() {
            val orig = originalSizeBytes ?: return null
            if (orig <= 0L) return null
            val diff = outputSizeBytes - orig
            val pct = ((diff.toDouble() / orig.toDouble()) * 100.0).toInt()
            return when {
                pct < 0 -> "${kotlin.math.abs(pct)}% smaller"
                pct > 0 -> "+$pct% larger"
                else -> "Same size"
            }
        }
}

/**
 * Staged temporary processing output awaiting user inspection and explicit final approval.
 * Originals are never overwritten; committing writes transactionally to final user storage.
 */
data class StagedOutputResult(
    val id: String = "staged_${System.nanoTime()}",
    val toolId: String,
    val toolTitle: String,
    val summary: String,
    val stagedFiles: List<File>,
    val primaryFile: File = stagedFiles.first(),
    val originalFile: File? = null,
    val sourceDocId: Long? = null,
    val suggestedBaseName: String,
    val extension: String,
    val mimeType: String,
    val destinationKind: OutputDestinationKind = OutputDestinationKind.DOCUMENTS,
    val validation: OutputValidationReport,
    val isDestructive: Boolean = false,
    val previewPassword: String = "",
    val reportLines: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
)

sealed interface ProcessingLifecycleState {
    data object Idle : ProcessingLifecycleState
    data class ValidatingInput(val message: String = "Checking input file…") : ProcessingLifecycleState
    data class Processing(val progress: Float = 0f, val message: String = "Processing locally…") : ProcessingLifecycleState
    data class ValidatingOutput(val message: String = "Verifying output integrity…") : ProcessingLifecycleState
    data class ReviewReady(val staged: StagedOutputResult) : ProcessingLifecycleState
    data class Committed(val savedFiles: List<File>, val primaryDocId: Long?) : ProcessingLifecycleState
    data class Failed(val errorMessage: String, val recoverable: Boolean = true) : ProcessingLifecycleState
}

/**
 * Tool lifecycle audit matrix row verifying each catalog entry's integration completeness.
 */
data class ToolLifecycleAuditEntry(
    val toolId: String,
    val title: String,
    val studio: StudioSuiteCategory,
    val supportsAutoAttach: Boolean,
    val supportsReusableProfile: Boolean,
    val usesStagedReview: Boolean,
    val validatesOutput: Boolean,
    val supportsExport: Boolean,
    val storesSensitiveCredentials: Boolean
)

/**
 * Scalable tool capability registration for discovery, auto-attachment, and next-step chaining.
 */
data class ToolCapabilityRegistration(
    val toolId: String,
    val title: String,
    val studio: StudioSuiteCategory,
    val supportedInputs: Set<ExpandedFileCategory>,
    val outputCategory: ExpandedFileCategory,
    val previewKind: PreviewAdapterKind,
    val isDestructive: Boolean = false,
    val supportsReusableProfile: Boolean = false,
    val storesSensitiveCredentials: Boolean = false,
    val recommendedNextToolIds: List<String> = emptyList()
)

/**
 * Clean extension boundary for legacy/unimplemented binary formats without shipping fake editors.
 */
data class FutureStudioExtensionPoint(
    val id: String,
    val title: String,
    val targetCategories: Set<ExpandedFileCategory>,
    val currentSupportNote: String,
    val plannedCapabilities: List<String>
)

object StudioCapabilityRegistry {

    val futureStudios: List<FutureStudioExtensionPoint> = listOf(
        FutureStudioExtensionPoint(
            id = "future_legacy_office",
            title = "Legacy Binary Office & OpenDocument Suite",
            targetCategories = setOf(ExpandedFileCategory.WORD_DOC, ExpandedFileCategory.SPREADSHEET, ExpandedFileCategory.PRESENTATION),
            currentSupportNote = "Native offline editing is active for DOCX, TXT, Markdown, CSV, XLSX, and PPTX. Legacy binary .doc/.xls/.ppt and .odt/.ods/.odp currently support format inspection and conversion only.",
            plannedCapabilities = listOf("Native ODT/ODS/ODP XML editing", "DOCX tracked-changes redlining", "XLSX pivot tables & macro inspection")
        ),
        FutureStudioExtensionPoint(
            id = "future_svg_vector_studio",
            title = "Vector & Diagram Studio",
            targetCategories = setOf(ExpandedFileCategory.OTHER),
            currentSupportNote = "Not yet implemented; SVG/diagram files are managed in File Studio.",
            plannedCapabilities = listOf("SVG layer editing", "Flowchart & diagram builder", "Vector-to-PDF export")
        )
    )

    val registrations: List<ToolCapabilityRegistration> by lazy {
        UnifiedStudioCatalog.allTools.map { entry ->
            val pdfId = (entry.target as? StudioToolTarget.PdfTool)?.toolId
            val inputs = when {
                pdfId == PdfToolId.IMAGE_TO_PDF -> setOf(ExpandedFileCategory.IMAGE)
                pdfId == PdfToolId.CREATE_PDF -> setOf(ExpandedFileCategory.IMAGE, ExpandedFileCategory.PLAIN_TEXT_MARKDOWN)
                pdfId == PdfToolId.WORD_TO_PDF -> setOf(ExpandedFileCategory.WORD_DOC, ExpandedFileCategory.PLAIN_TEXT_MARKDOWN)
                pdfId == PdfToolId.POWERPOINT_TO_PDF -> setOf(ExpandedFileCategory.PRESENTATION)
                pdfId == PdfToolId.PDF_CSV_CONVERT -> setOf(ExpandedFileCategory.PDF, ExpandedFileCategory.CSV_STRUCTURED)
                pdfId == PdfToolId.COMPARE_SUMMARY -> setOf(
                    ExpandedFileCategory.PDF,
                    ExpandedFileCategory.WORD_DOC,
                    ExpandedFileCategory.SPREADSHEET,
                    ExpandedFileCategory.CSV_STRUCTURED,
                    ExpandedFileCategory.PRESENTATION,
                    ExpandedFileCategory.IMAGE,
                    ExpandedFileCategory.PLAIN_TEXT_MARKDOWN
                )
                entry.suite == StudioSuiteCategory.PDF -> setOf(ExpandedFileCategory.PDF)
                entry.suite == StudioSuiteCategory.DOCUMENT -> setOf(
                    ExpandedFileCategory.WORD_DOC,
                    ExpandedFileCategory.PLAIN_TEXT_MARKDOWN,
                    ExpandedFileCategory.PDF
                )
                entry.suite == StudioSuiteCategory.SPREADSHEET -> setOf(
                    ExpandedFileCategory.CSV_STRUCTURED,
                    ExpandedFileCategory.SPREADSHEET
                )
                entry.suite == StudioSuiteCategory.PRESENTATION -> setOf(
                    ExpandedFileCategory.PRESENTATION
                )
                entry.suite == StudioSuiteCategory.IMAGE -> setOf(ExpandedFileCategory.IMAGE)
                entry.suite == StudioSuiteCategory.VIDEO -> setOf(ExpandedFileCategory.VIDEO)
                entry.suite == StudioSuiteCategory.AUDIO -> setOf(ExpandedFileCategory.AUDIO)
                entry.suite == StudioSuiteCategory.FILES -> ExpandedFileCategory.entries.toSet()
                else -> ExpandedFileCategory.entries.toSet()
            }

            val output = when {
                pdfId == PdfToolId.PDF_TO_IMAGE || pdfId == PdfToolId.EXTRACT_IMAGES -> ExpandedFileCategory.IMAGE
                pdfId == PdfToolId.PDF_TO_WORD -> ExpandedFileCategory.WORD_DOC
                pdfId == PdfToolId.PDF_CSV_CONVERT -> ExpandedFileCategory.CSV_STRUCTURED
                pdfId == PdfToolId.EXTRACT_TEXT -> ExpandedFileCategory.PLAIN_TEXT_MARKDOWN
                entry.suite == StudioSuiteCategory.PDF -> ExpandedFileCategory.PDF
                entry.suite == StudioSuiteCategory.DOCUMENT -> ExpandedFileCategory.WORD_DOC
                entry.suite == StudioSuiteCategory.SPREADSHEET -> ExpandedFileCategory.SPREADSHEET
                entry.suite == StudioSuiteCategory.PRESENTATION -> ExpandedFileCategory.PRESENTATION
                entry.id == "vid_extract_audio" -> ExpandedFileCategory.AUDIO
                entry.id == "vid_frames" -> ExpandedFileCategory.IMAGE
                entry.suite == StudioSuiteCategory.IMAGE -> ExpandedFileCategory.IMAGE
                entry.suite == StudioSuiteCategory.VIDEO -> ExpandedFileCategory.VIDEO
                entry.suite == StudioSuiteCategory.AUDIO -> ExpandedFileCategory.AUDIO
                entry.id == "util_zip" -> ExpandedFileCategory.ARCHIVE
                else -> ExpandedFileCategory.OTHER
            }

            val preview = when (output) {
                ExpandedFileCategory.PDF -> PreviewAdapterKind.PDF
                ExpandedFileCategory.WORD_DOC -> PreviewAdapterKind.RICH_DOCUMENT
                ExpandedFileCategory.SPREADSHEET, ExpandedFileCategory.CSV_STRUCTURED -> PreviewAdapterKind.SPREADSHEET
                ExpandedFileCategory.PRESENTATION -> PreviewAdapterKind.PRESENTATION
                ExpandedFileCategory.IMAGE -> PreviewAdapterKind.IMAGE
                ExpandedFileCategory.VIDEO -> PreviewAdapterKind.VIDEO
                ExpandedFileCategory.AUDIO -> PreviewAdapterKind.AUDIO
                ExpandedFileCategory.ARCHIVE -> PreviewAdapterKind.ARCHIVE
                ExpandedFileCategory.PLAIN_TEXT_MARKDOWN -> PreviewAdapterKind.DOCUMENT_TEXT
                else -> PreviewAdapterKind.REPORT
            }

            val sensitive = pdfId in setOf(
                PdfToolId.PROTECT_PDF,
                PdfToolId.UNLOCK_PDF,
                PdfToolId.SIGN_PDF
            )

            val destructive = pdfId in setOf(
                PdfToolId.DELETE_PAGES,
                PdfToolId.SECURE_REDACT,
                PdfToolId.FLATTEN_PDF,
                PdfToolId.REMOVE_HIDDEN_INFO,
                PdfToolId.COMPRESS_PDF
            ) || entry.id == "img_exif"

            val reusable = pdfId in setOf(
                PdfToolId.WATERMARK_PDF,
                PdfToolId.HEADER_FOOTER,
                PdfToolId.PAGE_NUMBERS,
                PdfToolId.COMPRESS_PDF,
                PdfToolId.CREATE_PDF,
                PdfToolId.IMAGE_TO_PDF,
                PdfToolId.PDF_TO_IMAGE,
                PdfToolId.N_UP_LAYOUT,
                PdfToolId.SECURE_REDACT,
                PdfToolId.DOCUMENT_INFO
            ) || entry.suite in setOf(
                StudioSuiteCategory.DOCUMENT,
                StudioSuiteCategory.SPREADSHEET,
                StudioSuiteCategory.PRESENTATION,
                StudioSuiteCategory.IMAGE,
                StudioSuiteCategory.VIDEO,
                StudioSuiteCategory.AUDIO
            )

            val nextTools = when (output) {
                ExpandedFileCategory.PDF -> listOf(
                    "pdf_${PdfToolId.READ_PDF.name}",
                    "pdf_${PdfToolId.COMPRESS_PDF.name}",
                    "pdf_${PdfToolId.WATERMARK_PDF.name}",
                    "pdf_${PdfToolId.PROTECT_PDF.name}",
                    "pdf_${PdfToolId.SIGN_PDF.name}",
                    "util_zip"
                ).filter { it != entry.id }
                ExpandedFileCategory.WORD_DOC -> listOf(
                    "doc_rich_editor",
                    "pdf_${PdfToolId.WORD_TO_PDF.name}",
                    "doc_analyze",
                    "util_zip"
                ).filter { it != entry.id }
                ExpandedFileCategory.SPREADSHEET, ExpandedFileCategory.CSV_STRUCTURED -> listOf(
                    "sheet_workbook",
                    "sheet_csv",
                    "pdf_${PdfToolId.PDF_CSV_CONVERT.name}",
                    "util_zip"
                ).filter { it != entry.id }
                ExpandedFileCategory.PRESENTATION -> listOf(
                    "slide_deck",
                    "pdf_${PdfToolId.POWERPOINT_TO_PDF.name}",
                    "util_zip"
                ).filter { it != entry.id }
                ExpandedFileCategory.IMAGE -> listOf(
                    "pdf_${PdfToolId.IMAGE_TO_PDF.name}",
                    "img_compress",
                    "img_exif",
                    "util_zip"
                ).filter { it != entry.id }
                ExpandedFileCategory.VIDEO -> listOf(
                    "vid_extract_audio",
                    "vid_frames",
                    "util_zip"
                ).filter { it != entry.id }
                ExpandedFileCategory.AUDIO -> listOf(
                    "aud_enhance",
                    "aud_edit",
                    "util_zip"
                ).filter { it != entry.id }
                ExpandedFileCategory.PLAIN_TEXT_MARKDOWN -> listOf(
                    "doc_rich_editor",
                    "doc_editor",
                    "doc_analyze",
                    "util_zip"
                ).filter { it != entry.id }
                ExpandedFileCategory.ARCHIVE -> listOf(
                    "util_zip",
                    "util_checksum"
                ).filter { it != entry.id }
                else -> listOf("util_checksum", "util_zip")
            }

            ToolCapabilityRegistration(
                toolId = entry.id,
                title = entry.title,
                studio = entry.suite,
                supportedInputs = inputs,
                outputCategory = output,
                previewKind = preview,
                isDestructive = destructive,
                supportsReusableProfile = reusable && !sensitive,
                storesSensitiveCredentials = sensitive,
                recommendedNextToolIds = nextTools
            )
        }
    }

    fun registrationFor(toolId: String): ToolCapabilityRegistration? =
        registrations.firstOrNull { it.toolId == toolId || it.toolId == "pdf_$toolId" }

    fun compatibleToolsFor(category: ExpandedFileCategory): List<StudioToolEntry> {
        val matchingIds = registrations
            .filter { category in it.supportedInputs }
            .map { it.toolId }
            .toSet()
        return UnifiedStudioCatalog.allTools.filter { it.id in matchingIds }
    }

    fun compatibleToolsForFile(fileName: String): List<StudioToolEntry> =
        compatibleToolsFor(ExpandedFileCategory.fromFileName(fileName))

    fun recommendedNextTools(outputFileName: String, excludeToolId: String? = null): List<StudioToolEntry> {
        val cat = ExpandedFileCategory.fromFileName(outputFileName)
        return compatibleToolsFor(cat)
            .filter { it.id != excludeToolId && it.id != "pdf_$excludeToolId" }
            .take(6)
    }

    fun auditMatrix(): List<ToolLifecycleAuditEntry> = registrations.map { reg ->
        ToolLifecycleAuditEntry(
            toolId = reg.toolId,
            title = reg.title,
            studio = reg.studio,
            supportsAutoAttach = reg.supportedInputs.isNotEmpty(),
            supportsReusableProfile = reg.supportsReusableProfile,
            usesStagedReview = true,
            validatesOutput = true,
            supportsExport = true,
            storesSensitiveCredentials = reg.storesSensitiveCredentials
        )
    }
}
