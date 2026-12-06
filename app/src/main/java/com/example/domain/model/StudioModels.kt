package com.example.domain.model

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.ui.theme.*
import kotlinx.serialization.Serializable

enum class StudioMediaCategory(
    val id: String,
    val label: String,
    val extensions: Set<String>,
    val mimePrefix: String
) {
    PDF("PDF", "PDFs", setOf("pdf"), "application/pdf"),
    IMAGE("IMAGE", "Images", setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif"), "image/"),
    VIDEO("VIDEO", "Videos", setOf("mp4", "mkv", "mov", "webm", "3gp", "m4v"), "video/"),
    AUDIO("AUDIO", "Audio", setOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "3ga"), "audio/"),
    DOCUMENT("DOCUMENT", "Documents", setOf("docx", "doc", "odt", "rtf", "txt", "md", "markdown", "json", "xml", "html", "log"), "text/"),
    SPREADSHEET("SPREADSHEET", "Spreadsheets", setOf("xlsx", "xls", "ods", "csv", "tsv"), "text/csv"),
    PRESENTATION("PRESENTATION", "Presentations", setOf("pptx", "ppt", "odp"), "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    ARCHIVE("ARCHIVE", "Archives", setOf("zip", "tar", "gz", "tgz"), "application/zip"),
    OTHER("OTHER", "Other", emptySet(), "*/*");

    companion object {
        fun fromId(id: String?): StudioMediaCategory =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: OTHER

        fun detect(fileName: String, mimeType: String? = null): StudioMediaCategory {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            if (ext.isNotEmpty()) {
                entries.firstOrNull { ext in it.extensions }?.let { return it }
            }
            val mime = mimeType?.lowercase().orEmpty()
            return when {
                mime == "application/pdf" -> PDF
                mime.startsWith("image/") -> IMAGE
                mime.startsWith("video/") -> VIDEO
                mime.startsWith("audio/") -> AUDIO
                mime.contains("spreadsheet") || mime.contains("excel") || mime.contains("csv") || mime.contains("tab-separated") -> SPREADSHEET
                mime.contains("presentation") || mime.contains("powerpoint") -> PRESENTATION
                mime.startsWith("text/") || mime.contains("wordprocessingml") || mime.contains("msword") || mime.contains("rtf") -> DOCUMENT
                mime.contains("zip") || mime.contains("tar") || mime.contains("gzip") -> ARCHIVE
                else -> OTHER
            }
        }

        fun mimeForExtension(ext: String): String = when (ext.lowercase()) {
            "pdf" -> "application/pdf"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "gif" -> "image/gif"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "wav" -> "audio/wav"
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "ogg" -> "audio/ogg"
            "txt", "log" -> "text/plain"
            "md", "markdown" -> "text/markdown"
            "csv" -> "text/csv"
            "tsv" -> "text/tab-separated-values"
            "json" -> "application/json"
            "xml" -> "application/xml"
            "rtf" -> "application/rtf"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "doc" -> "application/msword"
            "odt" -> "application/vnd.oasis.opendocument.text"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "xls" -> "application/vnd.ms-excel"
            "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "ppt" -> "application/vnd.ms-powerpoint"
            "odp" -> "application/vnd.oasis.opendocument.presentation"
            "zip" -> "application/zip"
            "tar" -> "application/x-tar"
            "gz", "tgz" -> "application/gzip"
            else -> "application/octet-stream"
        }
    }
}

enum class StudioSuiteCategory(
    val id: String,
    val title: String,
    val shortTitle: String,
    val accent: Color,
    val icon: ImageVector
) {
    PDF("pdf", "PDF Studio", "PDF", CatCreateConvert, Icons.Outlined.PictureAsPdf),
    DOCUMENT("document", "Document Studio", "Docs", CatBusinessReview, Icons.Outlined.Description),
    SPREADSHEET("spreadsheet", "Spreadsheet Studio", "Sheets", VerifiedEmerald, Icons.Outlined.TableChart),
    PRESENTATION("presentation", "Presentation Studio", "Slides", CatPageManage, Icons.Outlined.Slideshow),
    IMAGE("image", "Image Studio", "Image", CatSignPersonalize, Icons.Outlined.PhotoFilter),
    VIDEO("video", "Video Studio", "Video", CatSecurity, Icons.Outlined.Movie),
    AUDIO("audio", "Audio Studio", "Audio", CatReadEdit, Icons.Outlined.GraphicEq),
    FILES("files", "File Studio", "Files", CatOptimizeRepair, Icons.Outlined.FolderZip),
    WORKFLOWS("workflows", "Workflows", "Flows", CatPageManage, Icons.Outlined.AccountTree)
}

sealed interface StudioToolTarget {
    data class PdfTool(val toolId: PdfToolId) : StudioToolTarget
    data class ImageStudio(val mode: String = "ADJUST") : StudioToolTarget
    data class VideoStudio(val mode: String = "TRIM") : StudioToolTarget
    data class AudioStudio(val mode: String = "EDIT") : StudioToolTarget
    data class DocumentStudio(val mode: String = "RICH") : StudioToolTarget
    data class SpreadsheetStudio(val mode: String = "WORKBOOK") : StudioToolTarget
    data class PresentationStudio(val mode: String = "DECK") : StudioToolTarget
    data class FileUtilities(val mode: String = "ZIP") : StudioToolTarget
    data object WorkflowBuilder : StudioToolTarget
}

data class StudioToolEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val suite: StudioSuiteCategory,
    val icon: ImageVector,
    val target: StudioToolTarget,
    val inputFormats: String,
    val outputFormats: String,
    val keywords: List<String>,
    val limitationNote: String? = null
)

object UnifiedStudioCatalog {
    val nonPdfTools: List<StudioToolEntry> = listOf(
        // IMAGE STUDIO
        StudioToolEntry(
            id = "img_adjust",
            title = "Image Editor & Filters",
            subtitle = "Crop, rotate, straighten, resize, color grade, blur & sharpen",
            suite = StudioSuiteCategory.IMAGE,
            icon = Icons.Outlined.Tune,
            target = StudioToolTarget.ImageStudio("ADJUST"),
            inputFormats = "JPG, PNG, WebP, BMP",
            outputFormats = "JPG, PNG, WebP",
            keywords = listOf("photo", "edit image", "crop photo", "rotate image", "flip", "brightness", "contrast", "filter", "blur", "sharpen", "border", "frame")
        ),
        StudioToolEntry(
            id = "img_compress",
            title = "Image Compress & Convert",
            subtitle = "Shrink photos to exact target KB or convert JPG / PNG / WebP",
            suite = StudioSuiteCategory.IMAGE,
            icon = Icons.Outlined.Compress,
            target = StudioToolTarget.ImageStudio("OPTIMIZE"),
            inputFormats = "JPG, PNG, WebP, BMP",
            outputFormats = "JPG, PNG, WebP",
            keywords = listOf("make image smaller", "compress photo", "reduce image size", "target kb", "resize", "convert webp", "png to jpg", "jpg to png", "optimize photo")
        ),
        StudioToolEntry(
            id = "img_bg_remove",
            title = "Background Remove & Replace",
            subtitle = "Remove uniform backdrops to transparent PNG or solid color",
            suite = StudioSuiteCategory.IMAGE,
            icon = Icons.Outlined.AutoFixHigh,
            target = StudioToolTarget.ImageStudio("BACKGROUND"),
            inputFormats = "JPG, PNG, WebP",
            outputFormats = "PNG, JPG",
            keywords = listOf("remove background", "transparent png", "cutout", "backdrop", "white background", "replace background"),
            limitationNote = "Uses local edge color segmentation with adjustable tolerance (best for uniform or clean backdrops)."
        ),
        StudioToolEntry(
            id = "img_markup",
            title = "Image Watermark & Markup",
            subtitle = "Add text overlays, watermarks, shapes & freehand annotations",
            suite = StudioSuiteCategory.IMAGE,
            icon = Icons.Outlined.Brush,
            target = StudioToolTarget.ImageStudio("MARKUP"),
            inputFormats = "JPG, PNG, WebP",
            outputFormats = "PNG, JPG, WebP",
            keywords = listOf("watermark photo", "draw on image", "text on photo", "annotate image", "stamp image")
        ),
        StudioToolEntry(
            id = "img_exif",
            title = "EXIF Metadata & Privacy Strip",
            subtitle = "Inspect camera/GPS EXIF tags and scrub metadata in 1 tap",
            suite = StudioSuiteCategory.IMAGE,
            icon = Icons.Outlined.PrivacyTip,
            target = StudioToolTarget.ImageStudio("EXIF"),
            inputFormats = "JPG, PNG, WebP",
            outputFormats = "JPG, PNG",
            keywords = listOf("exif", "gps", "location", "strip metadata", "remove exif", "photo info", "camera info")
        ),

        // VIDEO STUDIO
        StudioToolEntry(
            id = "vid_trim",
            title = "Trim & Split Video",
            subtitle = "Lossless MP4 trimming & splitting at sync frames with live preview",
            suite = StudioSuiteCategory.VIDEO,
            icon = Icons.Outlined.ContentCut,
            target = StudioToolTarget.VideoStudio("TRIM"),
            inputFormats = "MP4, M4V, MOV, 3GP",
            outputFormats = "MP4",
            keywords = listOf("cut video", "trim video", "split video", "clip", "shorten video", "video editor"),
            limitationNote = "Lossless MediaMuxer cut snaps cleanly to nearest keyframe without quality loss."
        ),
        StudioToolEntry(
            id = "vid_mute_rotate",
            title = "Mute & Rotate Video",
            subtitle = "Strip audio track or rotate video orientation (90°/180°/270°) losslessly",
            suite = StudioSuiteCategory.VIDEO,
            icon = Icons.Outlined.VolumeOff,
            target = StudioToolTarget.VideoStudio("TRANSFORM"),
            inputFormats = "MP4, M4V, MOV",
            outputFormats = "MP4",
            keywords = listOf("mute video", "remove sound", "silent video", "rotate video", "flip orientation")
        ),
        StudioToolEntry(
            id = "vid_extract_audio",
            title = "Extract Audio from Video",
            subtitle = "Save the original audio track from a video clip as M4A",
            suite = StudioSuiteCategory.VIDEO,
            icon = Icons.Outlined.Audiotrack,
            target = StudioToolTarget.VideoStudio("AUDIO"),
            inputFormats = "MP4, M4V, MOV",
            outputFormats = "M4A",
            keywords = listOf("video to audio", "extract audio", "rip sound", "mp4 to m4a", "audio track")
        ),
        StudioToolEntry(
            id = "vid_frames",
            title = "Extract Video Frames",
            subtitle = "Capture exact timestamps or interval snapshots as crisp PNG/JPEG",
            suite = StudioSuiteCategory.VIDEO,
            icon = Icons.Outlined.BurstMode,
            target = StudioToolTarget.VideoStudio("FRAMES"),
            inputFormats = "MP4, MKV, MOV, WebM",
            outputFormats = "PNG, JPG",
            keywords = listOf("video to images", "screenshot video", "capture frame", "thumbnail", "extract frames")
        ),

        // AUDIO STUDIO
        StudioToolEntry(
            id = "aud_record",
            title = "Audio Recorder & Waveform",
            subtitle = "Record local voice memos & audio clips with real-time playback",
            suite = StudioSuiteCategory.AUDIO,
            icon = Icons.Outlined.Mic,
            target = StudioToolTarget.AudioStudio("RECORD"),
            inputFormats = "Microphone",
            outputFormats = "M4A, WAV",
            keywords = listOf("record audio", "voice recorder", "microphone", "memo", "dictate")
        ),
        StudioToolEntry(
            id = "aud_edit",
            title = "Trim, Split & Merge Audio",
            subtitle = "Waveform-guided trim, split, and multi-clip merge exported to WAV",
            suite = StudioSuiteCategory.AUDIO,
            icon = Icons.Outlined.ContentCut,
            target = StudioToolTarget.AudioStudio("EDIT"),
            inputFormats = "WAV, M4A, MP3, AAC, OGG",
            outputFormats = "WAV, M4A",
            keywords = listOf("cut audio", "trim audio", "split audio", "merge audio", "join songs", "waveform")
        ),
        StudioToolEntry(
            id = "aud_enhance",
            title = "Audio Gain, Normalize & Speed",
            subtitle = "Boost volume, peak-normalize, trim dead silence & adjust speed",
            suite = StudioSuiteCategory.AUDIO,
            icon = Icons.Outlined.GraphicEq,
            target = StudioToolTarget.AudioStudio("ENHANCE"),
            inputFormats = "WAV, M4A, MP3, AAC",
            outputFormats = "WAV",
            keywords = listOf("loudness", "volume boost", "normalize audio", "remove silence", "speed up audio", "slow down")
        ),
        StudioToolEntry(
            id = "aud_dictate",
            title = "On-Device Speech Dictation",
            subtitle = "Dictate notes via Android SpeechRecognizer into editable text",
            suite = StudioSuiteCategory.AUDIO,
            icon = Icons.Outlined.RecordVoiceOver,
            target = StudioToolTarget.AudioStudio("DICTATE"),
            inputFormats = "Microphone",
            outputFormats = "TXT",
            keywords = listOf("speech to text", "transcribe", "voice typing", "dictation"),
            limitationNote = "Relies on your device's installed Android offline speech recognition service."
        ),

        // DOCUMENT STUDIO
        StudioToolEntry(
            id = "doc_rich_editor",
            title = "Rich Document & DOCX Editor",
            subtitle = "Word (.docx), Markdown & TXT with typography, tables, TOC, footnotes, comments & templates",
            suite = StudioSuiteCategory.DOCUMENT,
            icon = Icons.Outlined.Article,
            target = StudioToolTarget.DocumentStudio("RICH"),
            inputFormats = "DOCX, MD, TXT",
            outputFormats = "DOCX, PDF, MD, TXT",
            keywords = listOf("word", "docx", "rich text", "document editor", "tables", "headers", "footers", "footnotes", "comments", "toc", "templates", "write document")
        ),
        StudioToolEntry(
            id = "doc_editor",
            title = "Markdown & Plain Text Studio",
            subtitle = "Clean, format, outline & convert TXT / Markdown to PDF or DOCX",
            suite = StudioSuiteCategory.DOCUMENT,
            icon = Icons.Outlined.Description,
            target = StudioToolTarget.DocumentStudio("EDITOR"),
            inputFormats = "TXT, MD, JSON",
            outputFormats = "TXT, MD, PDF, DOCX",
            keywords = listOf("markdown", "notes", "text editor", "clean text", "format text", "txt to pdf", "markdown to pdf", "md to docx")
        ),
        StudioToolEntry(
            id = "doc_diff",
            title = "Text Diff Compare",
            subtitle = "Compare two text or Markdown drafts line-by-line locally",
            suite = StudioSuiteCategory.DOCUMENT,
            icon = Icons.Outlined.Difference,
            target = StudioToolTarget.DocumentStudio("DIFF"),
            inputFormats = "TXT, MD, Code, CSV",
            outputFormats = "Diff Report",
            keywords = listOf("compare text", "text diff", "find differences", "redline text")
        ),
        StudioToolEntry(
            id = "doc_analyze",
            title = "Local Summary & Info Extractor",
            subtitle = "Offline extractive summary, key points, emails, URLs, dates & numbers",
            suite = StudioSuiteCategory.DOCUMENT,
            icon = Icons.Outlined.Summarize,
            target = StudioToolTarget.DocumentStudio("ANALYZE"),
            inputFormats = "TXT, MD, DOCX, PDF text",
            outputFormats = "TXT, MD",
            keywords = listOf("summarize text", "key points", "extract emails", "extract dates", "reading time", "local intelligence"),
            limitationNote = "Deterministic offline TF-IDF extractive scoring & pattern matching — not a generative cloud LLM."
        ),

        // SPREADSHEET STUDIO
        StudioToolEntry(
            id = "sheet_workbook",
            title = "Spreadsheet & XLSX Studio",
            subtitle = "Multi-sheet Excel (.xlsx) with 30+ formulas, conditional formatting, validation, charts & templates",
            suite = StudioSuiteCategory.SPREADSHEET,
            icon = Icons.Outlined.TableChart,
            target = StudioToolTarget.SpreadsheetStudio("WORKBOOK"),
            inputFormats = "XLSX, CSV, TSV",
            outputFormats = "XLSX, CSV, PDF",
            keywords = listOf("excel", "xlsx", "spreadsheet", "sheet", "formulas", "vlookup", "index", "match", "conditional", "validation", "chart", "budget", "grid", "templates")
        ),
        StudioToolEntry(
            id = "sheet_csv",
            title = "CSV & TSV Data Editor",
            subtitle = "Inspect, edit, filter, deduplicate, split & convert CSV/TSV datasets locally",
            suite = StudioSuiteCategory.SPREADSHEET,
            icon = Icons.Outlined.GridOn,
            target = StudioToolTarget.SpreadsheetStudio("CSV"),
            inputFormats = "CSV, TSV, XLSX",
            outputFormats = "CSV, XLSX, PDF",
            keywords = listOf("csv", "tsv", "comma separated", "data table", "deduplicate", "split columns", "csv to excel", "csv to xlsx", "csv to pdf")
        ),

        // PRESENTATION STUDIO
        StudioToolEntry(
            id = "slide_deck",
            title = "Presentation & PPTX Studio",
            subtitle = "PowerPoint (.pptx) editor with alignment guides, grouping, themes, transitions, notes & PDF/PNG export",
            suite = StudioSuiteCategory.PRESENTATION,
            icon = Icons.Outlined.Slideshow,
            target = StudioToolTarget.PresentationStudio("DECK"),
            inputFormats = "PPTX",
            outputFormats = "PPTX, PDF, PNG",
            keywords = listOf("powerpoint", "pptx", "slides", "presentation", "deck", "themes", "transitions", "grouping", "alignment", "speaker notes", "pptx to pdf")
        ),

        // FILE UTILITIES
        StudioToolEntry(
            id = "util_zip",
            title = "ZIP Archive Creator & Extractor",
            subtitle = "Pack multiple files into ZIP or safely inspect & extract archives",
            suite = StudioSuiteCategory.FILES,
            icon = Icons.Outlined.FolderZip,
            target = StudioToolTarget.FileUtilities("ZIP"),
            inputFormats = "Any Files / ZIP",
            outputFormats = "ZIP / Extracted Files",
            keywords = listOf("zip files", "unzip", "extract archive", "compress folder", "archive", "pack files")
        ),
        StudioToolEntry(
            id = "util_checksum",
            title = "SHA-256 & MD5 Checksum",
            subtitle = "Compute & verify cryptographic file integrity hashes locally",
            suite = StudioSuiteCategory.FILES,
            icon = Icons.Outlined.Fingerprint,
            target = StudioToolTarget.FileUtilities("CHECKSUM"),
            inputFormats = "Any File",
            outputFormats = "SHA-256 / MD5",
            keywords = listOf("hash", "checksum", "sha256", "md5", "verify file", "integrity")
        ),
        StudioToolEntry(
            id = "util_duplicates",
            title = "Duplicate & Storage Analyzer",
            subtitle = "Find exact byte-duplicate files by SHA-256 & clean temp cache",
            suite = StudioSuiteCategory.FILES,
            icon = Icons.Outlined.CleaningServices,
            target = StudioToolTarget.FileUtilities("STORAGE"),
            inputFormats = "Local Library",
            outputFormats = "Cleanup Report",
            keywords = listOf("duplicates", "storage", "disk space", "clean cache", "free space", "largest files")
        ),

        // WORKFLOWS
        StudioToolEntry(
            id = "workflow_builder",
            title = "Cross-Tool Workflow Builder",
            subtitle = "Chain PDF or Image steps into reusable 1-tap offline pipelines",
            suite = StudioSuiteCategory.WORKFLOWS,
            icon = Icons.Outlined.AccountTree,
            target = StudioToolTarget.WorkflowBuilder,
            inputFormats = "PDFs or Images",
            outputFormats = "PDF / Optimized Images",
            keywords = listOf("workflow", "pipeline", "chain tools", "automation", "preset", "macro", "image to pdf compress")
        )
    )

    val pdfTools: List<StudioToolEntry> = PdfToolId.entries.map { pdfTool ->
        StudioToolEntry(
            id = "pdf_${pdfTool.name}",
            title = pdfTool.title,
            subtitle = pdfTool.shortDesc,
            suite = StudioSuiteCategory.PDF,
            icon = pdfTool.icon,
            target = StudioToolTarget.PdfTool(pdfTool),
            inputFormats = when (pdfTool) {
                PdfToolId.IMAGE_TO_PDF -> "JPG, PNG, WebP"
                PdfToolId.WORD_TO_PDF -> "DOCX, TXT"
                PdfToolId.POWERPOINT_TO_PDF -> "PPTX"
                PdfToolId.CREATE_PDF -> "Camera / Images / Docs"
                PdfToolId.INVOICE, PdfToolId.RECEIPT, PdfToolId.QUOTE -> "Form / Saved Profiles"
                PdfToolId.COMPARE_SUMMARY -> "PDF, DOCX, XLSX, CSV, PPTX, Image, Text"
                else -> "PDF"
            },
            outputFormats = when (pdfTool) {
                PdfToolId.PDF_TO_IMAGE -> "PNG, JPG, WebP"
                PdfToolId.PDF_TO_WORD -> "DOCX"
                PdfToolId.EXTRACT_TEXT -> "TXT"
                PdfToolId.EXTRACT_IMAGES -> "PNG / JPG"
                PdfToolId.PDF_CSV_CONVERT -> "CSV / PDF"
                PdfToolId.VERIFY_SIGNATURES, PdfToolId.ACCESSIBILITY_AUDIT, PdfToolId.COMPARE_SUMMARY -> "Report"
                else -> "PDF"
            },
            keywords = pdfTool.keywords + listOf("pdf", pdfTool.category.title.lowercase()),
            limitationNote = when (pdfTool) {
                PdfToolId.SECURE_REDACT -> "Rasterizes redacted pages so underlying text is permanently destroyed."
                PdfToolId.PDF_TO_WORD -> "Extracts structured text & OCR into DOCX; complex multi-column magazine layouts may reflow."
                else -> null
            }
        )
    }

    val allTools: List<StudioToolEntry> = nonPdfTools + pdfTools

    fun search(query: String, suite: StudioSuiteCategory? = null): List<StudioToolEntry> {
        val raw = query.trim().lowercase()
        val tokens = raw.split(Regex("\\s+")).filter { it.isNotBlank() }
        return allTools.filter { entry ->
            val suiteOk = suite == null || entry.suite == suite
            if (!suiteOk) return@filter false
            if (tokens.isEmpty()) return@filter true
            val haystack = buildString {
                append(entry.title.lowercase()).append(' ')
                append(entry.subtitle.lowercase()).append(' ')
                append(entry.suite.title.lowercase()).append(' ')
                append(entry.inputFormats.lowercase()).append(' ')
                append(entry.outputFormats.lowercase()).append(' ')
                entry.keywords.forEach { append(it.lowercase()).append(' ') }
            }
            // Match exact phrase OR all query tokens (handles natural language like "make image smaller")
            haystack.contains(raw) || tokens.all { token ->
                haystack.contains(token) || synonymHit(token, haystack)
            }
        }.sortedByDescending { entry ->
            if (raw.isEmpty()) 0
            else when {
                entry.title.lowercase() == raw -> 100
                entry.title.lowercase().contains(raw) -> 70
                entry.keywords.any { it.lowercase().contains(raw) } -> 55
                else -> 25
            }
        }
    }

    private fun synonymHit(token: String, haystack: String): Boolean = when (token) {
        "smaller", "shrink", "lighter", "kb", "mb" -> haystack.contains("compress") || haystack.contains("reduce") || haystack.contains("smaller")
        "cut", "shorten", "clip" -> haystack.contains("trim") || haystack.contains("split") || haystack.contains("cut")
        "photo", "pic", "picture", "jpg", "png" -> haystack.contains("image") || haystack.contains("photo")
        "sound", "voice", "music", "mp3" -> haystack.contains("audio") || haystack.contains("voice") || haystack.contains("sound")
        "movie", "mp4" -> haystack.contains("video")
        "pack", "unzip", "archive" -> haystack.contains("zip")
        "hide", "censor", "blackout" -> haystack.contains("redact") || haystack.contains("privacy")
        "make", "to", "a", "my", "the", "from", "in", "file", "files" -> true // Stopwords for natural phrasing
        else -> false
    }

    fun compatibleNextToolsFor(category: StudioMediaCategory): List<StudioToolEntry> = when (category) {
        StudioMediaCategory.PDF -> listOf(
            PdfToolId.COMPRESS_PDF,
            PdfToolId.PROTECT_PDF,
            PdfToolId.SIGN_PDF,
            PdfToolId.WATERMARK_PDF,
            PdfToolId.SECURE_REDACT,
            PdfToolId.PDF_TO_IMAGE
        ).mapNotNull { id -> pdfTools.firstOrNull { it.id == "pdf_${id.name}" } }
        StudioMediaCategory.IMAGE -> listOf("img_adjust", "img_compress", "img_bg_remove", "img_exif", "pdf_IMAGE_TO_PDF")
            .mapNotNull { id -> allTools.firstOrNull { it.id == id } }
        StudioMediaCategory.VIDEO -> listOf("vid_trim", "vid_mute_rotate", "vid_extract_audio", "vid_frames", "util_zip")
            .mapNotNull { id -> allTools.firstOrNull { it.id == id } }
        StudioMediaCategory.AUDIO -> listOf("aud_edit", "aud_enhance", "util_checksum", "util_zip")
            .mapNotNull { id -> allTools.firstOrNull { it.id == id } }
        StudioMediaCategory.DOCUMENT -> listOf("doc_rich_editor", "doc_editor", "doc_diff", "doc_analyze", "pdf_WORD_TO_PDF", "util_zip")
            .mapNotNull { id -> allTools.firstOrNull { it.id == id } }
        StudioMediaCategory.SPREADSHEET -> listOf("sheet_workbook", "sheet_csv", "util_checksum", "util_zip")
            .mapNotNull { id -> allTools.firstOrNull { it.id == id } }
        StudioMediaCategory.PRESENTATION -> listOf("slide_deck", "pdf_POWERPOINT_TO_PDF", "util_zip")
            .mapNotNull { id -> allTools.firstOrNull { it.id == id } }
        StudioMediaCategory.ARCHIVE -> listOf("util_zip", "util_checksum")
            .mapNotNull { id -> allTools.firstOrNull { it.id == id } }
        StudioMediaCategory.OTHER -> listOf("util_checksum", "util_zip")
            .mapNotNull { id -> allTools.firstOrNull { it.id == id } }
    }
}

@Serializable
enum class WorkflowStepType(
    val label: String,
    val description: String,
    val acceptsCategory: String, // "PDF", "IMAGE", "VIDEO", "AUDIO", "DOCUMENT", "SPREADSHEET", "PRESENTATION", or "ANY"
    val outputsCategory: String  // "PDF", "IMAGE", "VIDEO", "AUDIO", "DOCUMENT", "SPREADSHEET", "PRESENTATION", or "ARCHIVE"
) {
    // Image steps
    IMG_STRIP_EXIF("Strip EXIF Metadata", "Remove camera & GPS metadata", "IMAGE", "IMAGE"),
    IMG_RESIZE("Resize Image", "Scale max width to target pixels", "IMAGE", "IMAGE"),
    IMG_FILTER("Apply Filter", "Grayscale, Vivid, Warm, or Crisp B&W", "IMAGE", "IMAGE"),
    IMG_COMPRESS("Compress Image", "Export optimized JPEG/WebP", "IMAGE", "IMAGE"),
    IMG_CONVERT("Convert Image Format", "Convert image to PNG, JPEG, or WebP", "IMAGE", "IMAGE"),
    IMG_TO_PDF("Convert to PDF", "Convert processed image(s) into a PDF", "IMAGE", "PDF"),
    IMG_TO_DOCX("Embed Image in DOCX", "Create a structured DOCX containing the image", "IMAGE", "DOCUMENT"),

    // PDF steps
    PDF_REMOVE_BLANKS("Remove Blank Pages", "Auto-strip blank scanned pages", "PDF", "PDF"),
    PDF_ROTATE("Rotate All Pages", "Rotate pages 90°, 180°, or 270°", "PDF", "PDF"),
    PDF_WATERMARK("Add Watermark", "Stamp diagonal text watermark", "PDF", "PDF"),
    PDF_PAGE_NUMBERS("Add Page Numbers", "Stamp bottom-center page numbers", "PDF", "PDF"),
    PDF_SCRUB_METADATA("Remove Hidden Info", "Scrub metadata, XMP & hidden info", "PDF", "PDF"),
    PDF_COMPRESS("Compress PDF", "Downsample images while keeping text", "PDF", "PDF"),
    PDF_PROTECT("Password Protect", "Encrypt output PDF with password", "PDF", "PDF"),
    PDF_TO_CSV("Extract PDF Tables to CSV", "Extract tabular lines from PDF into CSV", "PDF", "SPREADSHEET"),

    // Video steps
    VID_TRIM("Trim Video Clip", "Losslessly trim start–end seconds", "VIDEO", "VIDEO"),
    VID_MUTE("Mute Video Audio", "Remove audio track losslessly", "VIDEO", "VIDEO"),
    VID_ROTATE("Rotate Video", "Set orientation 90°, 180°, or 270° losslessly", "VIDEO", "VIDEO"),
    VID_EXTRACT_AUDIO("Extract Audio Track", "Extract M4A audio stream from video", "VIDEO", "AUDIO"),

    // Audio steps
    AUD_TRIM("Trim Audio Range", "Trim audio start–end seconds to WAV", "AUDIO", "AUDIO"),
    AUD_TRIM_SILENCE("Trim Dead Silence", "Trim quiet leading & trailing silence", "AUDIO", "AUDIO"),
    AUD_FADE("Apply Audio Fades", "Apply smooth fade-in and fade-out (ms)", "AUDIO", "AUDIO"),
    AUD_EQ_VOICE("Voice Clarity EQ & Gate", "Noise gate, 3-band voice EQ & compression", "AUDIO", "AUDIO"),
    AUD_NORMALIZE("Normalize Volume", "Peak-normalize audio waveform to WAV", "AUDIO", "AUDIO"),
    AUD_SPEED("Adjust Audio Speed", "Speed up or slow down playback (0.5x–2.0x)", "AUDIO", "AUDIO"),

    // Document & Text steps
    DOC_CLEAN_TEXT("Clean & Deduplicate Text", "Trim spaces, smart quotes & blank lines", "DOCUMENT", "DOCUMENT"),
    DOC_FORMAT_MD("Format Markdown", "Normalize headings & bullet lists", "DOCUMENT", "DOCUMENT"),
    DOC_TO_PDF("Export Document to PDF", "Render DOCX, TXT or Markdown cleanly to PDF", "DOCUMENT", "PDF"),
    DOC_TO_DOCX("Export Document to DOCX", "Package TXT/Markdown into structured DOCX", "DOCUMENT", "DOCUMENT"),

    // Spreadsheet steps
    SHEET_FILTER_DEDUP("Deduplicate Sheet Rows", "Remove duplicate rows & blank entries cleanly", "SPREADSHEET", "SPREADSHEET"),
    SHEET_CSV_TO_XLSX("Convert CSV to XLSX", "Package CSV/TSV dataset into a multi-sheet XLSX workbook", "SPREADSHEET", "SPREADSHEET"),
    SHEET_XLSX_TO_CSV("Export Sheet to CSV", "Export active worksheet with evaluated formula values to CSV", "SPREADSHEET", "SPREADSHEET"),
    SHEET_TO_PDF("Export Spreadsheet to PDF", "Render formatted spreadsheet tables into a PDF report", "SPREADSHEET", "PDF"),

    // Presentation steps
    SLIDE_PPTX_TO_PDF("Export Presentation to PDF", "Render PPTX slides visually into a multi-page PDF deck", "PRESENTATION", "PDF"),

    // Universal Archive step
    ANY_TO_ZIP("Package into ZIP Archive", "Compress output file safely into a ZIP", "ANY", "ARCHIVE")
}

@Serializable
enum class WorkflowErrorPolicy(val label: String) {
    STOP_ON_ERROR("Stop Immediately on Failure"),
    RETRY_ONCE("Retry Failed Step Once, Then Stop")
}

@Serializable
enum class WorkflowCondition(val label: String, val shortLabel: String) {
    ALWAYS("Always run step", "Always"),
    IF_SIZE_OVER_1MB("Only if file > 1 MB", "> 1 MB"),
    IF_SIZE_OVER_5MB("Only if file > 5 MB", "> 5 MB"),
    IF_MULTI_PAGE("Only if PDF > 1 page", "Multi-page")
}

@Serializable
data class WorkflowStepConfig(
    val id: String,
    val type: WorkflowStepType,
    val param1: String = "",
    val param2: String = "",
    val condition: WorkflowCondition = WorkflowCondition.ALWAYS
)

data class BuiltInWorkflowTemplate(
    val id: String,
    val name: String,
    val description: String,
    val inputCategory: String,
    val steps: List<WorkflowStepConfig>
)

object BuiltInWorkflowTemplates {
    val catalog: List<BuiltInWorkflowTemplate> = listOf(
        BuiltInWorkflowTemplate(
            id = "tpl_pdf_clean_compress",
            name = "Clean & Compress PDF",
            description = "Strip hidden metadata, remove blank pages & optimize file size",
            inputCategory = "PDF",
            steps = listOf(
                WorkflowStepConfig("b1", WorkflowStepType.PDF_SCRUB_METADATA),
                WorkflowStepConfig("b2", WorkflowStepType.PDF_REMOVE_BLANKS, condition = WorkflowCondition.IF_MULTI_PAGE),
                WorkflowStepConfig("b3", WorkflowStepType.PDF_COMPRESS, param1 = "MEDIUM")
            )
        ),
        BuiltInWorkflowTemplate(
            id = "tpl_doc_print_pdf",
            name = "Document to Print-Ready PDF",
            description = "Export DOCX/Markdown/TXT to PDF, add page numbers & compress",
            inputCategory = "DOCUMENT",
            steps = listOf(
                WorkflowStepConfig("b1", WorkflowStepType.DOC_TO_PDF),
                WorkflowStepConfig("b2", WorkflowStepType.PDF_PAGE_NUMBERS),
                WorkflowStepConfig("b3", WorkflowStepType.PDF_COMPRESS, param1 = "MEDIUM")
            )
        ),
        BuiltInWorkflowTemplate(
            id = "tpl_img_web_ready",
            name = "Web-Ready Image Prep",
            description = "Strip private EXIF GPS tags, resize to 1600px & export optimized WebP",
            inputCategory = "IMAGE",
            steps = listOf(
                WorkflowStepConfig("b1", WorkflowStepType.IMG_STRIP_EXIF),
                WorkflowStepConfig("b2", WorkflowStepType.IMG_RESIZE, param1 = "1600"),
                WorkflowStepConfig("b3", WorkflowStepType.IMG_COMPRESS, param1 = "WEBP", param2 = "82")
            )
        ),
        BuiltInWorkflowTemplate(
            id = "tpl_img_scan_pdf",
            name = "Scan Photo to Clean PDF",
            description = "Strip EXIF, enhance crisp document contrast & package as compressed PDF",
            inputCategory = "IMAGE",
            steps = listOf(
                WorkflowStepConfig("b1", WorkflowStepType.IMG_STRIP_EXIF),
                WorkflowStepConfig("b2", WorkflowStepType.IMG_FILTER, param1 = "CRISP_DOC"),
                WorkflowStepConfig("b3", WorkflowStepType.IMG_TO_PDF),
                WorkflowStepConfig("b4", WorkflowStepType.PDF_COMPRESS, param1 = "MEDIUM")
            )
        ),
        BuiltInWorkflowTemplate(
            id = "tpl_sheet_clean_report",
            name = "Clean Sheet to PDF Report",
            description = "Deduplicate blank/repeat rows, package XLSX & export PDF report",
            inputCategory = "SPREADSHEET",
            steps = listOf(
                WorkflowStepConfig("b1", WorkflowStepType.SHEET_FILTER_DEDUP),
                WorkflowStepConfig("b2", WorkflowStepType.SHEET_CSV_TO_XLSX),
                WorkflowStepConfig("b3", WorkflowStepType.SHEET_TO_PDF)
            )
        ),
        BuiltInWorkflowTemplate(
            id = "tpl_audio_voice_cleanup",
            name = "Voice Recording Cleanup",
            description = "Trim dead silence, apply voice clarity EQ/gate & smooth fades",
            inputCategory = "AUDIO",
            steps = listOf(
                WorkflowStepConfig("b1", WorkflowStepType.AUD_TRIM_SILENCE),
                WorkflowStepConfig("b2", WorkflowStepType.AUD_EQ_VOICE),
                WorkflowStepConfig("b3", WorkflowStepType.AUD_FADE, param1 = "200", param2 = "350")
            )
        ),
        BuiltInWorkflowTemplate(
            id = "tpl_video_audio_clean",
            name = "Video to Clean Voice Audio",
            description = "Extract native audio from MP4 and normalize with voice clarity chain",
            inputCategory = "VIDEO",
            steps = listOf(
                WorkflowStepConfig("b1", WorkflowStepType.VID_EXTRACT_AUDIO),
                WorkflowStepConfig("b2", WorkflowStepType.AUD_EQ_VOICE)
            )
        ),
        BuiltInWorkflowTemplate(
            id = "tpl_pdf_archive_bundle",
            name = "Watermark & Archive PDF",
            description = "Stamp watermark, scrub metadata & package into a verified ZIP archive",
            inputCategory = "PDF",
            steps = listOf(
                WorkflowStepConfig("b1", WorkflowStepType.PDF_SCRUB_METADATA),
                WorkflowStepConfig("b2", WorkflowStepType.PDF_WATERMARK, param1 = "CONFIDENTIAL"),
                WorkflowStepConfig("b3", WorkflowStepType.ANY_TO_ZIP)
            )
        )
    )
}

