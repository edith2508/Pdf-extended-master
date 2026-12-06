package com.example.domain.model

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.ui.theme.*

enum class ToolCategory(
    val id: String,
    val title: String,
    val shortTitle: String,
    val accent: Color
) {
    CREATE_CONVERT("create_convert", "Create & Convert", "Create", CatCreateConvert),
    READ_EDIT("read_edit", "Read & Edit", "Read & Edit", CatReadEdit),
    PAGE_MANAGEMENT("page_management", "Page Management", "Pages", CatPageManage),
    OPTIMIZE_REPAIR("optimize_repair", "Optimization & Repair", "Optimize", CatOptimizeRepair),
    SECURITY("security", "Security & Verification", "Security", CatSecurity),
    SIGN_PERSONALIZE("sign_personalize", "Signing & Personalization", "Sign & Stamp", CatSignPersonalize),
    CLEANUP_EXTRACT("cleanup_extract", "Cleanup & Extraction", "Cleanup", CatCleanupExtract),
    REVIEW_BUSINESS("review_business", "Document Review & Business", "Business", CatBusinessReview)
}

enum class PdfToolId(
    val number: Int,
    val title: String,
    val shortDesc: String,
    val category: ToolCategory,
    val icon: ImageVector,
    val keywords: List<String>
) {
    // A. CREATE AND CONVERT (1..6)
    CREATE_PDF(
        1, "Create PDF", "Build PDFs from scans, images, or documents",
        ToolCategory.CREATE_CONVERT, Icons.Outlined.NoteAdd,
        listOf("new", "scan", "camera", "build", "make", "pdf")
    ),
    IMAGE_TO_PDF(
        2, "Image to PDF", "Combine, crop & rotate images into PDFs",
        ToolCategory.CREATE_CONVERT, Icons.Outlined.PhotoLibrary,
        listOf("jpg", "png", "photo", "picture", "convert", "gallery")
    ),
    PDF_TO_IMAGE(
        3, "PDF to Image", "Export PDF pages as high-res PNG/JPEG images",
        ToolCategory.CREATE_CONVERT, Icons.Outlined.BurstMode,
        listOf("png", "jpeg", "webp", "render", "export", "pictures")
    ),
    PDF_TO_WORD(
        4, "PDF to Word", "Convert PDFs & scans into editable DOCX files",
        ToolCategory.CREATE_CONVERT, Icons.Outlined.Description,
        listOf("docx", "doc", "word", "editable", "ocr", "convert")
    ),
    WORD_TO_PDF(
        5, "Word to PDF", "Convert DOCX/DOC documents to layout-safe PDF",
        ToolCategory.CREATE_CONVERT, Icons.Outlined.Article,
        listOf("docx", "doc", "word", "office", "convert")
    ),
    POWERPOINT_TO_PDF(
        6, "PowerPoint to PDF", "Convert PPTX presentations into PDF slides",
        ToolCategory.CREATE_CONVERT, Icons.Outlined.Slideshow,
        listOf("pptx", "ppt", "slides", "presentation", "deck")
    ),

    // B. READ AND EDIT (7..11)
    READ_PDF(
        7, "Read PDF", "Full reader with zoom, search, TOC, markup & forms",
        ToolCategory.READ_EDIT, Icons.Outlined.MenuBook,
        listOf("viewer", "open", "bookmarks", "annotate", "highlight", "forms")
    ),
    EDIT_PDF(
        8, "Edit PDF", "Edit text, add images, shapes, formatting & undo",
        ToolCategory.READ_EDIT, Icons.Outlined.EditNote,
        listOf("modify", "text", "shapes", "images", "editor", "markup")
    ),
    EXTRACT_TEXT(
        9, "Extract Text", "Extract selectable or OCR text to copy or TXT",
        ToolCategory.READ_EDIT, Icons.Outlined.TextSnippet,
        listOf("copy", "ocr", "txt", "plain text", "scan")
    ),
    DOCUMENT_INFO(
        10, "Document Info", "Inspect & edit metadata, dimensions, encryption",
        ToolCategory.READ_EDIT, Icons.Outlined.Info,
        listOf("metadata", "author", "title", "properties", "attachments")
    ),
    MAKE_FILLABLE(
        11, "Make Fillable", "Add real interactive AcroForm fields & test forms",
        ToolCategory.READ_EDIT, Icons.Outlined.DynamicForm,
        listOf("form", "checkbox", "radio", "dropdown", "date", "acroform")
    ),

    // C. PAGE MANAGEMENT (12..19)
    MERGE_PDF(
        12, "Merge PDF", "Combine multiple PDFs with page-level selection",
        ToolCategory.PAGE_MANAGEMENT, Icons.Outlined.CallMerge,
        listOf("combine", "join", "append", "bind")
    ),
    SPLIT_PDF(
        13, "Split PDF", "Split by ranges, intervals, groups, or every page",
        ToolCategory.PAGE_MANAGEMENT, Icons.Outlined.CallSplit,
        listOf("divide", "separate", "ranges", "chunks")
    ),
    DELETE_PAGES(
        14, "Delete Pages", "Visually select and remove unwanted pages",
        ToolCategory.PAGE_MANAGEMENT, Icons.Outlined.DeleteSweep,
        listOf("remove", "trim", "drop", "pages")
    ),
    REORDER_PAGES(
        15, "Reorder Pages", "Organize & rearrange page sequence with undo",
        ToolCategory.PAGE_MANAGEMENT, Icons.Outlined.SwapVert,
        listOf("sort", "arrange", "drag", "move", "order")
    ),
    EXTRACT_PAGES(
        16, "Extract Pages", "Export selected pages into a separate PDF",
        ToolCategory.PAGE_MANAGEMENT, Icons.Outlined.ContentCut,
        listOf("export", "subset", "slice", "copy pages")
    ),
    ROTATE_PAGES(
        17, "Rotate Pages", "Rotate individual or ranged pages 90°/180°/270°",
        ToolCategory.PAGE_MANAGEMENT, Icons.Outlined.RotateRight,
        listOf("turn", "orientation", "landscape", "portrait")
    ),
    CROP_PDF(
        18, "Crop", "Visual & numeric non-destructive page cropping",
        ToolCategory.PAGE_MANAGEMENT, Icons.Outlined.Crop,
        listOf("trim", "margins", "bounds", "cropbox")
    ),
    REMOVE_BLANK_PAGES(
        19, "Remove Blank Pages", "Detect blank & faint pages with sensitivity review",
        ToolCategory.PAGE_MANAGEMENT, Icons.Outlined.AutoFixHigh,
        listOf("empty", "white", "clean", "detect")
    ),

    // D. OPTIMIZATION AND REPAIR (20..23)
    COMPRESS_PDF(
        20, "Compress PDF", "Downsample & optimize size while keeping text",
        ToolCategory.OPTIMIZE_REPAIR, Icons.Outlined.Compress,
        listOf("shrink", "reduce", "optimize", "smaller", "size", "make pdf smaller")
    ),
    FLATTEN_PDF(
        21, "Flatten PDF", "Bake forms, annotations & markup into static pages",
        ToolCategory.OPTIMIZE_REPAIR, Icons.Outlined.LayersClear,
        listOf("bake", "static", "lock forms", "annotations")
    ),
    REPAIR_PDF(
        22, "Repair PDF", "Diagnose structure & salvage readable pages safely",
        ToolCategory.OPTIMIZE_REPAIR, Icons.Outlined.Build,
        listOf("fix", "corrupt", "damaged", "recover", "salvage")
    ),
    BATCH_PROCESSING(
        23, "Batch Processing", "Run queued operations across multiple files",
        ToolCategory.OPTIMIZE_REPAIR, Icons.Outlined.ChecklistRtl,
        listOf("bulk", "queue", "multiple", "automation")
    ),

    // E. SECURITY (24..26)
    PROTECT_PDF(
        24, "Protect PDF", "Encrypt with open password & permission controls",
        ToolCategory.SECURITY, Icons.Outlined.Lock,
        listOf("encrypt", "password", "aes", "restrict", "secure")
    ),
    UNLOCK_PDF(
        25, "Unlock PDF", "Remove encryption using the authorized password",
        ToolCategory.SECURITY, Icons.Outlined.LockOpen,
        listOf("decrypt", "unprotect", "password", "remove lock")
    ),
    VERIFY_SIGNATURES(
        26, "Verify PDF Signatures", "Inspect cryptographic signatures & certificates",
        ToolCategory.SECURITY, Icons.Outlined.VerifiedUser,
        listOf("digital signature", "certificate", "x509", "integrity", "trust")
    ),

    // F. SIGNING AND PERSONALIZATION (27..30)
    SIGN_PDF(
        27, "Sign PDF", "Draw, type, or import handwritten signatures",
        ToolCategory.SIGN_PERSONALIZE, Icons.Outlined.Draw,
        listOf("signature", "autograph", "handwritten", "initials")
    ),
    WATERMARK_PDF(
        28, "Watermark PDF", "Add text or image watermarks with opacity & tiling",
        ToolCategory.SIGN_PERSONALIZE, Icons.Outlined.BrandingWatermark,
        listOf("stamp", "confidential", "draft", "brand", "overlay")
    ),
    PAGE_NUMBERS(
        29, "Page Numbers", "Add styled numbering with offsets, prefixes & rules",
        ToolCategory.SIGN_PERSONALIZE, Icons.Outlined.FormatListNumbered,
        listOf("numbering", "folio", "roman", "pagination")
    ),
    HEADER_FOOTER(
        30, "Header & Footer", "Insert aligned headers, footers, dates & page tags",
        ToolCategory.SIGN_PERSONALIZE, Icons.Outlined.ViewDay,
        listOf("running head", "footer", "date", "margin")
    ),

    // G. CLEANUP AND EXTRACTION (31..34)
    REMOVE_HIDDEN_INFO(
        31, "Remove Hidden Info", "Audit & scrub metadata, XMP, attachments & scripts",
        ToolCategory.CLEANUP_EXTRACT, Icons.Outlined.CleaningServices,
        listOf("sanitize", "privacy", "metadata", "scrub", "hidden")
    ),
    REMOVE_COMMENTS(
        32, "Remove Comments", "Inspect & strip comments and markup annotations",
        ToolCategory.CLEANUP_EXTRACT, Icons.Outlined.CommentsDisabled,
        listOf("annotations", "notes", "markup", "strip")
    ),
    CLEAN_UP(
        33, "Clean Up", "Consolidated privacy & annotation cleanup wizard",
        ToolCategory.CLEANUP_EXTRACT, Icons.Outlined.AutoDelete,
        listOf("audit", "sanitize", "purge", "optimize")
    ),
    EXTRACT_IMAGES(
        34, "Extract Images", "Inspect & export all embedded images in original quality",
        ToolCategory.CLEANUP_EXTRACT, Icons.Outlined.ImageSearch,
        listOf("photos", "pictures", "assets", "rip", "export")
    ),

    // H. DOCUMENT REVIEW AND BUSINESS TOOLS (35..38)
    COMPARE_SUMMARY(
        35, "Compare Files", "Compare PDF, DOCX, XLSX, CSV, PPTX, images & text locally",
        ToolCategory.REVIEW_BUSINESS, Icons.Outlined.Compare,
        listOf("diff", "changes", "redline", "review", "compare", "docx", "xlsx", "pptx", "image", "text")
    ),
    INVOICE(
        36, "Invoice", "Create professional invoices with tax, logo & drafts",
        ToolCategory.REVIEW_BUSINESS, Icons.Outlined.ReceiptLong,
        listOf("billing", "business", "tax", "client", "payment")
    ),
    RECEIPT(
        37, "Receipt", "Generate payment receipts with signature & templates",
        ToolCategory.REVIEW_BUSINESS, Icons.Outlined.Receipt,
        listOf("payment", "paid", "acknowledgement", "business")
    ),
    QUOTE(
        38, "Quote", "Build itemized quotations with expiry & terms",
        ToolCategory.REVIEW_BUSINESS, Icons.Outlined.RequestQuote,
        listOf("estimate", "proposal", "quotation", "pricing")
    ),

    // I. ADVANCED PDF STUDIO UPGRADES (39..42)
    SECURE_REDACT(
        39, "Secure Redaction", "Permanently burn out sensitive regions via rasterization",
        ToolCategory.SECURITY, Icons.Outlined.HideSource,
        listOf("redact", "blackout", "censor", "privacy", "remove text", "pii", "mask")
    ),
    PDF_CSV_CONVERT(
        40, "PDF ↔ CSV Tables", "Extract structured tables to CSV or render CSV to PDF",
        ToolCategory.CREATE_CONVERT, Icons.Outlined.TableChart,
        listOf("csv", "excel", "spreadsheet", "table", "data", "rows", "columns")
    ),
    N_UP_LAYOUT(
        41, "N-Up & Booklet", "Combine 2-up or 4-up pages onto single printable sheets",
        ToolCategory.PAGE_MANAGEMENT, Icons.Outlined.GridView,
        listOf("nup", "2-up", "4-up", "booklet", "handout", "imposition", "sheets")
    ),
    ACCESSIBILITY_AUDIT(
        42, "Preflight & Accessibility", "Audit title, language, text layer, tags & print readiness",
        ToolCategory.REVIEW_BUSINESS, Icons.Outlined.FactCheck,
        listOf("accessibility", "preflight", "check", "audit", "tagged", "pdf/a", "compliance")
    );

    companion object {
        fun byId(name: String): PdfToolId = entries.firstOrNull { it.name == name } ?: READ_PDF

        fun search(query: String, category: ToolCategory? = null): List<PdfToolId> {
            val q = query.trim().lowercase()
            return entries.filter { tool ->
                val catMatch = category == null || tool.category == category
                val qMatch = q.isEmpty() ||
                    tool.title.lowercase().contains(q) ||
                    tool.shortDesc.lowercase().contains(q) ||
                    tool.category.title.lowercase().contains(q) ||
                    tool.keywords.any { it.contains(q) } ||
                    tool.number.toString() == q
                catMatch && qMatch
            }
        }
    }
}
