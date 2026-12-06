package com.example.domain.model

import kotlinx.serialization.Serializable

enum class PageSizePreset(val label: String, val widthPt: Float, val heightPt: Float) {
    A4("A4 (210×297 mm)", 595.28f, 841.89f),
    LETTER("US Letter (8.5×11 in)", 612f, 792f),
    LEGAL("US Legal (8.5×14 in)", 612f, 1008f),
    A5("A5 (148×210 mm)", 419.53f, 595.28f),
    FIT_IMAGE("Fit to Image", 0f, 0f)
}

enum class PageOrientation(val label: String) {
    PORTRAIT("Portrait"),
    LANDSCAPE("Landscape"),
    AUTO("Auto")
}

enum class CompressionLevel(val label: String, val jpegQuality: Int, val maxDpi: Int, val description: String) {
    LOW("Low Compression (High Quality)", 85, 220, "Minimal visual change, crisp images"),
    MEDIUM("Balanced (Recommended)", 65, 150, "Good balance of file size and readability"),
    HIGH("High Compression (Smallest)", 42, 100, "Maximum reduction for sharing"),
    CUSTOM("Custom Quality", 70, 150, "Set exact JPEG quality and max DPI")
}

enum class ImageExportFormat(val label: String, val ext: String, val mime: String) {
    PNG("PNG (Lossless)", "png", "image/png"),
    JPEG("JPEG (Compact)", "jpg", "image/jpeg"),
    WEBP("WebP (Modern)", "webp", "image/webp")
}

enum class ScannerFilter(val label: String) {
    ORIGINAL("Original"),
    ENHANCED_COLOR("Enhanced Color"),
    GRAYSCALE("Grayscale"),
    BLACK_AND_WHITE("Crisp B&W")
}

data class PdfDocumentMetadata(
    val filePath: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val pageCount: Int,
    val pdfVersion: String,
    val pageWidthPt: Float,
    val pageHeightPt: Float,
    val title: String,
    val author: String,
    val subject: String,
    val keywords: String,
    val creator: String,
    val producer: String,
    val creationDate: String,
    val modificationDate: String,
    val isEncrypted: Boolean,
    val hasDigitalSignatures: Boolean,
    val signatureCount: Int,
    val annotationCount: Int,
    val formFieldCount: Int,
    val attachmentNames: List<String>,
    val hasXmpMetadata: Boolean,
    val hasJavaScript: Boolean
)

data class PdfOutlineEntry(
    val title: String,
    val pageIndex: Int,
    val depth: Int
)

enum class SignatureTrustStatus(val label: String) {
    VALID_TRUSTED("Valid & Trusted"),
    VALID_UNTRUSTED("Integrity Valid · Untrusted Certificate"),
    EXPIRED("Certificate Expired"),
    INVALID_TAMPERED("Invalid · Document Modified After Signing"),
    UNVERIFIABLE("Unverifiable Offline / Unsupported Algorithm")
}

data class DigitalSignatureReport(
    val fieldName: String,
    val signerName: String,
    val organization: String,
    val signingTime: String,
    val reason: String,
    val location: String,
    val subFilter: String,
    val coversWholeDocument: Boolean,
    val contentIntact: Boolean,
    val certificateSubject: String,
    val certificateIssuer: String,
    val validFrom: String,
    val validUntil: String,
    val isExpired: Boolean,
    val isTrustedByDeviceCa: Boolean,
    val trustStatus: SignatureTrustStatus,
    val notes: List<String>
)

data class BlankPageAnalysis(
    val pageIndex: Int,
    val inkRatio: Float, // 0f = completely white, 1f = completely dark
    val charCount: Int,
    val classification: BlankClassification,
    val selectedForDeletion: Boolean
)

enum class BlankClassification(val label: String) {
    GENUINELY_BLANK("Blank Page"),
    FAINT_MARKS("Faint Marks / Minimal Content"),
    HAS_CONTENT("Has Content")
}

data class CompressionReport(
    val outputPath: String,
    val originalBytes: Long,
    val resultingBytes: Long,
    val imagesOptimized: Int,
    val textPreserved: Boolean,
    val note: String
) {
    val savedBytes: Long get() = originalBytes - resultingBytes
    val reductionPercent: Float
        get() = if (originalBytes > 0) ((originalBytes - resultingBytes).toFloat() / originalBytes * 100f) else 0f
}

data class RepairReport(
    val outputPath: String?,
    val structuralIssuesFound: List<String>,
    val totalPagesDetected: Int,
    val recoveredPages: Int,
    val unrecoverablePages: List<Int>,
    val methodUsed: String,
    val summary: String
)

data class EmbeddedImageInfo(
    val id: String,
    val pageIndex: Int,
    val name: String,
    val width: Int,
    val height: Int,
    val colorSpace: String,
    val previewPath: String
)

data class PdfCommentInfo(
    val id: String,
    val pageIndex: Int,
    val annotationIndex: Int,
    val subtype: String,
    val author: String,
    val contents: String,
    val modifiedDate: String
)

enum class FormFieldType(val label: String) {
    TEXT("Text Field"),
    CHECKBOX("Checkbox"),
    RADIO("Radio Button"),
    DROPDOWN("Dropdown List"),
    DATE("Date Field"),
    SIGNATURE("Signature Field")
}

@Serializable
data class FormFieldSpec(
    val id: String,
    val name: String,
    val label: String,
    val type: String, // FormFieldType.name
    val pageIndex: Int,
    val xRatio: Float, // 0..1 from left
    val yRatio: Float, // 0..1 from top
    val widthRatio: Float,
    val heightRatio: Float,
    val required: Boolean = false,
    val defaultValue: String = "",
    val options: List<String> = emptyList(),
    val currentValue: String = "",
    val checked: Boolean = false
)

enum class AnnotationToolType(val label: String) {
    NONE("Browse"),
    HIGHLIGHT("Highlight"),
    UNDERLINE("Underline"),
    STRIKETHROUGH("Strikethrough"),
    FREEHAND("Draw"),
    NOTE("Sticky Note"),
    TEXT_BOX("Text Box"),
    RECTANGLE("Rectangle"),
    CIRCLE("Circle"),
    ARROW("Arrow"),
    STAMP("Stamp")
}

data class PageAnnotationOverlay(
    val id: String,
    val pageIndex: Int,
    val type: AnnotationToolType,
    val xRatio: Float,
    val yRatio: Float,
    val widthRatio: Float,
    val heightRatio: Float,
    val colorArgb: Long,
    val strokeWidthPt: Float = 2.5f,
    val text: String = "",
    val stampLabel: String = "APPROVED",
    val points: List<Pair<Float, Float>> = emptyList(), // normalized 0..1 for freehand/arrow
    val fontSizePt: Float = 13f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val alignment: Int = 0, // 0=left, 1=center, 2=right
    val imagePath: String? = null,
    val isRedactionReplace: Boolean = false
)

enum class NumberingStyle(val label: String) {
    ARABIC("1, 2, 3"),
    ROMAN_LOWER("i, ii, iii"),
    ROMAN_UPPER("I, II, III"),
    ALPHA_UPPER("A, B, C")
}

enum class StampPosition(val label: String) {
    TOP_LEFT("Top Left"),
    TOP_CENTER("Top Center"),
    TOP_RIGHT("Top Right"),
    BOTTOM_LEFT("Bottom Left"),
    BOTTOM_CENTER("Bottom Center"),
    BOTTOM_RIGHT("Bottom Right"),
    CENTER("Center"),
    TILED("Tiled / Repeated")
}

data class PageDiffItem(
    val pageNumber: Int,
    val addedLines: List<String>,
    val removedLines: List<String>,
    val changedPairs: List<Pair<String, String>>,
    val visualDiffPercent: Float,
    val status: String
)

data class PdfComparisonReport(
    val fileAName: String,
    val fileBName: String,
    val pagesA: Int,
    val pagesB: Int,
    val metadataDifferences: List<String>,
    val pageDiffs: List<PageDiffItem>,
    val totalAddedLines: Int,
    val totalRemovedLines: Int,
    val totalChangedLines: Int,
    val averageVisualDiffPercent: Float
)

data class OcrBlockInfo(
    val text: String,
    val leftRatio: Float,
    val topRatio: Float,
    val rightRatio: Float,
    val bottomRatio: Float,
    val confidenceHint: String
)

data class OcrPageResult(
    val pageIndex: Int,
    val imagePath: String,
    val extractedText: String,
    val blocks: List<OcrBlockInfo>,
    val qualityLabel: String
)

data class ConversionReport(
    val outputPath: String,
    val outputFileName: String,
    val pagesProcessed: Int,
    val previewText: String,
    val warnings: List<String>
)

enum class BatchOperationType(
    val label: String,
    val description: String,
    val compatibleCategory: StudioMediaCategory = StudioMediaCategory.PDF
) {
    COMPRESS("Compress PDFs", "Reduce size across all selected PDFs", StudioMediaCategory.PDF),
    PDF_TO_IMAGE("Export to Images", "Render pages of each PDF to PNG", StudioMediaCategory.PDF),
    PAGE_NUMBERS("Add Page Numbers", "Stamp sequential page numbers", StudioMediaCategory.PDF),
    WATERMARK("Apply Watermark", "Stamp text watermark on every PDF", StudioMediaCategory.PDF),
    HEADER_FOOTER("Add Header & Footer", "Apply running header/footer", StudioMediaCategory.PDF),
    CLEANUP_METADATA("Scrub PDF Metadata", "Strip hidden info & metadata", StudioMediaCategory.PDF),
    EXTRACT_IMAGES("Extract Embedded Images", "Export all embedded images", StudioMediaCategory.PDF),
    EXTRACT_TEXT("Extract Plain Text", "Export .txt for each PDF", StudioMediaCategory.PDF),
    SPLIT_EVERY_PAGE("Split Every Page", "Split each PDF into single-page PDFs", StudioMediaCategory.PDF),
    IMAGE_COMPRESS("Batch Optimize Images", "Resize & compress selected images to JPEG", StudioMediaCategory.IMAGE),
    IMAGE_CONVERT_PNG("Batch Convert to PNG", "Convert images to lossless PNG", StudioMediaCategory.IMAGE),
    IMAGE_CONVERT_WEBP("Batch Convert to WebP", "Convert images to compact WebP", StudioMediaCategory.IMAGE),
    IMAGE_WATERMARK("Batch Watermark Images", "Stamp text watermark on images", StudioMediaCategory.IMAGE),
    IMAGE_STRIP_EXIF("Batch Strip Image EXIF", "Remove camera & GPS EXIF metadata from photos", StudioMediaCategory.IMAGE),
    AUDIO_NORMALIZE("Batch Normalize Audio", "Peak-normalize audio files to WAV", StudioMediaCategory.AUDIO),
    AUDIO_TRIM_SILENCE("Batch Trim Audio Silence", "Strip leading/trailing silence to WAV", StudioMediaCategory.AUDIO),
    DOC_TO_PDF("Batch Docs to PDF", "Export DOCX, MD & TXT files to PDF", StudioMediaCategory.DOCUMENT),
    SHEET_TO_XLSX("Batch Sheets to XLSX", "Convert CSV/TSV files into XLSX workbooks", StudioMediaCategory.SPREADSHEET),
    SHEET_TO_PDF("Batch Sheets to PDF", "Export spreadsheets to PDF reports", StudioMediaCategory.SPREADSHEET),
    VIDEO_MUTE("Batch Mute Videos", "Losslessly strip audio tracks from MP4 clips", StudioMediaCategory.VIDEO),
    VIDEO_EXTRACT_AUDIO("Batch Extract Video Audio", "Extract native M4A audio from videos", StudioMediaCategory.VIDEO),
    RUN_WORKFLOW_PRESET("Run Saved Workflow", "Execute a multi-step saved workflow preset on every queued file", StudioMediaCategory.OTHER)
}

enum class BatchItemStatus { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED }

data class BatchQueueItem(
    val id: String,
    val sourcePath: String,
    val fileName: String,
    val operation: BatchOperationType,
    val status: BatchItemStatus = BatchItemStatus.QUEUED,
    val progress: Float = 0f,
    val outputPath: String? = null,
    val message: String = "Waiting in queue",
    val validated: Boolean = false,
    val validationSummary: String = "",
    val customSuffix: String = "",
    val workflowInputCategory: String = "",
    val workflowSteps: List<WorkflowStepConfig> = emptyList()
)

data class BatchSummaryReport(
    val totalCount: Int,
    val succeededValidatedCount: Int,
    val failedCount: Int,
    val cancelledCount: Int,
    val allSucceeded: Boolean
)

data class RedactionBox(
    val pageIndex: Int,
    val xRatio: Float,
    val yRatio: Float,
    val widthRatio: Float,
    val heightRatio: Float,
    val label: String = "REDACTED"
)

data class AccessibilityCheckItem(
    val title: String,
    val status: String,
    val detail: String
)

data class AccessibilityAuditReport(
    val fileName: String,
    val pageCount: Int,
    val scorePercent: Int,
    val checks: List<AccessibilityCheckItem>,
    val scannedPagesWithoutText: List<Int>
)
