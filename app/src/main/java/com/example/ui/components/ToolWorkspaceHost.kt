package com.example.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import com.example.AppContainer
import com.example.domain.model.OutputDestinationKind
import com.example.domain.model.StagedOutputResult
import com.example.domain.model.StudioMediaCategory
import java.io.File

/**
 * Shared coordinator provided inside tool workspaces so any tool can stage temporary output,
 * trigger real format-specific validation, and launch UniversalOutputReviewDialog before
 * final user approval.
 */
class ToolWorkspaceHost(
    private val container: AppContainer,
    private val onPresentReview: (StagedOutputResult) -> Unit,
    val openInspector: () -> Unit
) {
    suspend fun stageAndPresent(
        toolId: String,
        toolTitle: String,
        summary: String,
        stagedFiles: List<File>,
        originalFile: File? = null,
        sourceDocId: Long? = null,
        suggestedBaseName: String,
        extension: String = stagedFiles.firstOrNull()?.extension?.ifBlank { "pdf" } ?: "pdf",
        destinationKind: OutputDestinationKind = OutputDestinationKind.DOCUMENTS,
        isDestructive: Boolean = false,
        previewPassword: String = "",
        verifyRedactionPages: Set<Int> = emptySet(),
        reportLines: List<String> = emptyList()
    ) {
        val validation = if (stagedFiles.size > 1) {
            container.outputValidator.validateMultiFileOutputs(stagedFiles, originalFile)
        } else {
            container.outputValidator.validateOutput(
                outputFile = stagedFiles.first(),
                originalFile = originalFile,
                password = previewPassword,
                verifyRedactionRasterizedPages = verifyRedactionPages
            )
        }
        val staged = StagedOutputResult(
            toolId = toolId,
            toolTitle = toolTitle,
            summary = summary,
            stagedFiles = stagedFiles,
            primaryFile = stagedFiles.first(),
            originalFile = originalFile,
            sourceDocId = sourceDocId,
            suggestedBaseName = suggestedBaseName,
            extension = extension.trimStart('.'),
            mimeType = StudioMediaCategory.mimeForExtension(extension),
            destinationKind = destinationKind,
            validation = validation,
            isDestructive = isDestructive,
            previewPassword = previewPassword,
            reportLines = reportLines
        )
        onPresentReview(staged)
    }
}

val LocalToolWorkspaceHost = staticCompositionLocalOf<ToolWorkspaceHost?> { null }
