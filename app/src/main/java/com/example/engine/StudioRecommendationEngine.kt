package com.example.engine

import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.ExpandedFileCategory
import com.example.domain.model.PdfToolId
import com.example.domain.model.StudioMediaCategory
import com.example.domain.model.StudioToolTarget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

data class StudioRecommendation(
    val id: String,
    val title: String,
    val reason: String,
    val actionLabel: String,
    val target: StudioToolTarget,
    val documentId: Long? = null
)

/**
 * Forge Studio 2.5 Deterministic Offline Contextual Productivity Assistant.
 * Uses strictly local file metadata, size thresholds, and format rules — zero cloud or LLM calls.
 * Every suggestion is non-intrusive, explainable, and individually dismissible.
 */
class StudioRecommendationEngine {

    private val _dismissedIds = MutableStateFlow<Set<String>>(emptySet())
    val dismissedIds: StateFlow<Set<String>> = _dismissedIds.asStateFlow()

    fun dismiss(recommendationId: String) {
        _dismissedIds.update { it + recommendationId }
    }

    fun resetDismissed() {
        _dismissedIds.value = emptySet()
    }

    fun recommendForWorkspace(
        recentDocs: List<WorkspaceDocumentEntity>,
        activeDoc: WorkspaceDocumentEntity? = recentDocs.firstOrNull(),
        activeProjectId: Long? = null,
        dismissed: Set<String> = _dismissedIds.value
    ): List<StudioRecommendation> {
        val candidates = mutableListOf<StudioRecommendation>()
        val targetDoc = activeDoc ?: recentDocs.firstOrNull()

        if (targetDoc != null) {
            val cat = ExpandedFileCategory.fromFileName(targetDoc.name)
            when (cat) {
                ExpandedFileCategory.PDF -> {
                    if (targetDoc.sizeBytes >= 2L * 1024L * 1024L) {
                        candidates += StudioRecommendation(
                            id = "rec_compress_pdf_${targetDoc.id}",
                            title = "Compress ${targetDoc.name}",
                            reason = "File is ${PdfValidationAndIo.formatBytes(targetDoc.sizeBytes)}. Local compression can shrink size for sharing.",
                            actionLabel = "Compress PDF",
                            target = StudioToolTarget.PdfTool(PdfToolId.COMPRESS_PDF),
                            documentId = targetDoc.id
                        )
                    } else if (targetDoc.pageCount > 1) {
                        candidates += StudioRecommendation(
                            id = "rec_organize_pdf_${targetDoc.id}",
                            title = "Organize or Sign ${targetDoc.name}",
                            reason = "${targetDoc.pageCount}-page PDF ready for page ordering, watermark, or signature.",
                            actionLabel = "Sign PDF",
                            target = StudioToolTarget.PdfTool(PdfToolId.SIGN_PDF),
                            documentId = targetDoc.id
                        )
                    }
                }

                ExpandedFileCategory.WORD_DOC,
                ExpandedFileCategory.PLAIN_TEXT_MARKDOWN -> {
                    candidates += StudioRecommendation(
                        id = "rec_edit_doc_${targetDoc.id}",
                        title = "Edit or Export ${targetDoc.name}",
                        reason = "Open in Document Studio to format rich text or export a clean PDF copy.",
                        actionLabel = "Open Doc Studio",
                        target = StudioToolTarget.DocumentStudio("RICH"),
                        documentId = targetDoc.id
                    )
                }

                ExpandedFileCategory.SPREADSHEET,
                ExpandedFileCategory.CSV_STRUCTURED -> {
                    candidates += StudioRecommendation(
                        id = "rec_sheet_${targetDoc.id}",
                        title = "Analyze ${targetDoc.name}",
                        reason = "Open in Spreadsheet Studio for formulas, named ranges, charts, or PDF report export.",
                        actionLabel = "Open Sheet",
                        target = StudioToolTarget.SpreadsheetStudio(),
                        documentId = targetDoc.id
                    )
                }

                ExpandedFileCategory.PRESENTATION -> {
                    candidates += StudioRecommendation(
                        id = "rec_deck_${targetDoc.id}",
                        title = "Polish ${targetDoc.name}",
                        reason = "Refine slide layout, alignment, or export to PDF/PNG deck locally.",
                        actionLabel = "Open Slides",
                        target = StudioToolTarget.PresentationStudio(),
                        documentId = targetDoc.id
                    )
                }

                ExpandedFileCategory.VIDEO -> {
                    candidates += StudioRecommendation(
                        id = "rec_video_audio_${targetDoc.id}",
                        title = "Extract Audio or Trim ${targetDoc.name}",
                        reason = "Open Video Studio to trim clips, overlay titles, or extract lossless M4A audio.",
                        actionLabel = "Open Video Studio",
                        target = StudioToolTarget.VideoStudio("TIMELINE"),
                        documentId = targetDoc.id
                    )
                }

                ExpandedFileCategory.AUDIO -> {
                    candidates += StudioRecommendation(
                        id = "rec_audio_mix_${targetDoc.id}",
                        title = "Enhance & Mix ${targetDoc.name}",
                        reason = "Apply local EQ, compression, volume automation, or mix multiple tracks.",
                        actionLabel = "Open Audio Studio",
                        target = StudioToolTarget.AudioStudio("MIX"),
                        documentId = targetDoc.id
                    )
                }

                ExpandedFileCategory.IMAGE -> {
                    if (targetDoc.sizeBytes >= 1_500_000L) {
                        candidates += StudioRecommendation(
                            id = "rec_img_opt_${targetDoc.id}",
                            title = "Optimize ${targetDoc.name}",
                            reason = "Image is ${PdfValidationAndIo.formatBytes(targetDoc.sizeBytes)}. Convert to WebP or resize locally.",
                            actionLabel = "Optimize Image",
                            target = StudioToolTarget.ImageStudio("OPTIMIZE"),
                            documentId = targetDoc.id
                        )
                    }
                }

                else -> Unit
            }
        }

        val largePdfs = recentDocs.filter {
            StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.PDF &&
                it.sizeBytes >= 1024L * 1024L &&
                it.id != targetDoc?.id
        }
        if (largePdfs.size >= 2) {
            candidates += StudioRecommendation(
                id = "rec_batch_compress_pdfs",
                title = "Batch Compress ${largePdfs.size} Large PDFs",
                reason = "Multiple PDFs over 1 MB found in your library. Compress and validate them in one batch run.",
                actionLabel = "Open Workflows",
                target = StudioToolTarget.WorkflowBuilder
            )
        }

        if (activeProjectId != null && recentDocs.size >= 3) {
            candidates += StudioRecommendation(
                id = "rec_zip_project_$activeProjectId",
                title = "Package Project Deliverables",
                reason = "Bundle related workspace outputs into a verified offline ZIP archive.",
                actionLabel = "Create ZIP",
                target = StudioToolTarget.FileUtilities("ZIP")
            )
        }

        return candidates.filterNot { it.id in dismissed }.take(3)
    }

    fun recommendAfterOutput(
        outputFile: File,
        toolId: String,
        dismissed: Set<String> = _dismissedIds.value
    ): StudioRecommendation? {
        val ext = outputFile.extension.lowercase()
        val rec = when {
            ext == "pdf" && !toolId.contains("COMPRESS", ignoreCase = true) && outputFile.length() >= 1024L * 1024L -> {
                StudioRecommendation(
                    id = "post_compress_${outputFile.name}",
                    title = "Shrink PDF for sharing",
                    reason = "Generated PDF is ${PdfValidationAndIo.formatBytes(outputFile.length())}.",
                    actionLabel = "Compress PDF",
                    target = StudioToolTarget.PdfTool(PdfToolId.COMPRESS_PDF)
                )
            }

            ext == "pdf" && !toolId.contains("PROTECT", ignoreCase = true) -> {
                StudioRecommendation(
                    id = "post_protect_${outputFile.name}",
                    title = "Protect or Sign PDF",
                    reason = "Add local encryption or signature before sharing.",
                    actionLabel = "Protect PDF",
                    target = StudioToolTarget.PdfTool(PdfToolId.PROTECT_PDF)
                )
            }

            ext in setOf("mp4", "mov", "mkv") -> {
                StudioRecommendation(
                    id = "post_video_audio_${outputFile.name}",
                    title = "Extract Soundtrack",
                    reason = "Pull the audio track into Audio Studio for mastering.",
                    actionLabel = "Extract Audio",
                    target = StudioToolTarget.VideoStudio("EXTRACT_AUDIO")
                )
            }

            ext in setOf("wav", "m4a") -> {
                StudioRecommendation(
                    id = "post_audio_zip_${outputFile.name}",
                    title = "Archive Audio Master",
                    reason = "Package your audio export into a checksummed ZIP archive.",
                    actionLabel = "Archive File",
                    target = StudioToolTarget.FileUtilities("ZIP")
                )
            }

            ext in setOf("docx", "xlsx", "pptx") -> {
                StudioRecommendation(
                    id = "post_office_zip_${outputFile.name}",
                    title = "Archive Office Export",
                    reason = "Create a verified backup ZIP for portable local delivery.",
                    actionLabel = "Archive",
                    target = StudioToolTarget.FileUtilities("ZIP")
                )
            }

            else -> null
        }
        return rec?.takeIf { it.id !in dismissed }
    }
}
