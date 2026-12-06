package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.*
import com.example.domain.model.*
import com.example.ui.components.*
import com.example.ui.screens.tools.*
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolWorkspaceScreen(
    toolIdStr: String,
    initialDocId: Long,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    favoriteToolIds: Set<String>,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenReader: (File) -> Unit,
    onOpenScanner: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val toolId = remember(toolIdStr) {
        PdfToolId.entries.firstOrNull { it.name == toolIdStr } ?: PdfToolId.CREATE_PDF
    }
    val settings by container.settingsStore.settingsFlow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(initialValue = ToolProfilesSnapshot())
    val sessionState by container.sessionManager.state.collectAsStateWithLifecycle()

    val usesStandardSinglePdfSelector = remember(toolId) {
        toolId !in setOf(
            PdfToolId.CREATE_PDF,
            PdfToolId.IMAGE_TO_PDF,
            PdfToolId.MERGE_PDF,
            PdfToolId.WORD_TO_PDF,
            PdfToolId.POWERPOINT_TO_PDF
        )
    }

    var selectedDoc by remember(initialDocId, toolId) {
        mutableStateOf(
            when {
                initialDocId > 0L -> workspaceDocs.firstOrNull { it.id == initialDocId }
                usesStandardSinglePdfSelector -> container.sessionManager.compatibleActiveDocumentFor(setOf(ExpandedFileCategory.PDF))
                else -> null
            }
        )
    }

    LaunchedEffect(initialDocId, toolId) {
        if (initialDocId > 0L && selectedDoc == null) {
            selectedDoc = container.workspaceRepo.getDocumentById(initialDocId)
        } else if (selectedDoc == null && usesStandardSinglePdfSelector) {
            selectedDoc = container.sessionManager.compatibleActiveDocumentFor(setOf(ExpandedFileCategory.PDF))
        }
        selectedDoc?.let { container.sessionManager.setActiveDocument(it) }
    }

    val modifiesPdf = remember(toolId) {
        toolId !in setOf(
            PdfToolId.CREATE_PDF,
            PdfToolId.IMAGE_TO_PDF,
            PdfToolId.PDF_TO_IMAGE,
            PdfToolId.PDF_TO_WORD,
            PdfToolId.WORD_TO_PDF,
            PdfToolId.POWERPOINT_TO_PDF,
            PdfToolId.EXTRACT_TEXT,
            PdfToolId.VERIFY_SIGNATURES,
            PdfToolId.EXTRACT_IMAGES
        )
    }

    val isFavorite = favoriteToolIds.contains(toolId.name)
    var inspectorOpen by remember { mutableStateOf(false) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }

    val profileKeyForTool = remember(toolId) {
        when (toolId) {
            PdfToolId.WATERMARK_PDF -> ToolProfileKeys.WATERMARK
            PdfToolId.HEADER_FOOTER -> ToolProfileKeys.HEADER_FOOTER
            PdfToolId.PAGE_NUMBERS -> ToolProfileKeys.PAGE_NUMBERS
            PdfToolId.DOCUMENT_INFO -> ToolProfileKeys.METADATA_DEFAULTS
            PdfToolId.COMPRESS_PDF -> ToolProfileKeys.PDF_COMPRESS
            PdfToolId.CREATE_PDF, PdfToolId.IMAGE_TO_PDF -> ToolProfileKeys.PDF_CREATE
            PdfToolId.PDF_TO_IMAGE -> ToolProfileKeys.PDF_TO_IMAGES
            PdfToolId.N_UP_LAYOUT -> ToolProfileKeys.PDF_NUP
            PdfToolId.SECURE_REDACT -> ToolProfileKeys.PDF_REDACTION
            else -> null
        }
    }

    val workspaceHost = remember(container) {
        ToolWorkspaceHost(
            container = container,
            onPresentReview = { staged -> pendingReview = staged },
            openInspector = { inspectorOpen = true }
        )
    }

    CompositionLocalProvider(LocalToolWorkspaceHost provides workspaceHost) {
        AdaptiveStudioWorkspace(
            title = toolId.title,
            subtitle = toolId.category.title,
            onBack = onBack,
            inspectorTitle = "Tool Options & Profiles",
            hasInspector = true,
            inspectorOpen = inspectorOpen,
            onToggleInspector = { inspectorOpen = it },
            topBarActions = {
                IconButton(
                    onClick = { scope.launch { container.workspaceRepo.toggleFavoriteTool(toolId) } },
                    modifier = Modifier.testTag("tool_workspace_fav_btn")
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                        contentDescription = if (isFavorite) "Remove from favorite tools" else "Pin to favorite tools",
                        tint = if (isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            inspectorContent = {
                PdfToolInspectorPanel(
                    toolId = toolId,
                    profileKey = profileKeyForTool,
                    profiles = profiles,
                    activeProjectName = sessionState.activeProjectName,
                    container = container
                )
            }
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 840.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = toolId.shortDesc,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (usesStandardSinglePdfSelector) {
                        CompactFileAttachmentBar(
                            label = "Attach Source PDF",
                            selectedDoc = selectedDoc,
                            allowedCategories = setOf(StudioMediaCategory.PDF),
                            workspaceDocs = workspaceDocs,
                            workspaceRepo = container.workspaceRepo,
                            onSelected = { doc ->
                                selectedDoc = doc
                                container.sessionManager.setActiveDocument(doc)
                            }
                        )
                    }

                    if (profileKeyForTool != null) {
                        val isSaved = profileKeyForTool in profiles.savedKeys
                        val profileLabel = ToolProfileKeys.allManagedProfiles
                            .firstOrNull { it.first == profileKeyForTool }?.second ?: "Reusable Settings"
                        ReusableProfileStrip(
                            profileLabel = profileLabel,
                            isSavedProfile = isSaved,
                            onOpenInspector = { inspectorOpen = true },
                            onReset = if (isSaved) {
                                { scope.launch { container.toolProfileStore.resetProfile(profileKeyForTool) } }
                            } else null
                        )
                    }

                    if (settings.warnOnSignedModification && modifiesPdf && selectedDoc?.isSigned == true) {
                        SignedDocumentWarningBanner()
                    }

                    when (toolId) {
                        PdfToolId.CREATE_PDF -> CreateAndImageToPdfView(
                            isCreateMode = true,
                            container = container,
                            onOpenScanner = onOpenScanner,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.IMAGE_TO_PDF -> CreateAndImageToPdfView(
                            isCreateMode = false,
                            container = container,
                            onOpenScanner = onOpenScanner,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.PDF_TO_IMAGE -> PdfToImageToolView(
                            selectedDoc = selectedDoc,
                            container = container
                        )

                        PdfToolId.PDF_TO_WORD,
                        PdfToolId.WORD_TO_PDF,
                        PdfToolId.POWERPOINT_TO_PDF -> OfficeConversionToolView(
                            toolId = toolId,
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.EXTRACT_TEXT -> ExtractTextToolView(
                            selectedDoc = selectedDoc,
                            container = container
                        )

                        PdfToolId.DOCUMENT_INFO -> DocumentInfoToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.MAKE_FILLABLE -> MakeFillableToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.MERGE_PDF -> MergePdfToolView(
                            workspaceDocs = workspaceDocs,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.SPLIT_PDF -> SplitPdfToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.DELETE_PAGES,
                        PdfToolId.REORDER_PAGES,
                        PdfToolId.EXTRACT_PAGES,
                        PdfToolId.ROTATE_PAGES -> VisualPageOperationsToolView(
                            toolId = toolId,
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.CROP_PDF -> CropPdfToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.REMOVE_BLANK_PAGES -> RemoveBlankPagesToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.COMPRESS_PDF -> CompressPdfToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.FLATTEN_PDF -> FlattenPdfToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.REPAIR_PDF -> RepairPdfToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.PROTECT_PDF -> ProtectPdfToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.UNLOCK_PDF -> UnlockPdfToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.VERIFY_SIGNATURES -> VerifySignaturesToolView(
                            selectedDoc = selectedDoc,
                            container = container
                        )

                        PdfToolId.SIGN_PDF -> SignPdfToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.WATERMARK_PDF -> WatermarkToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.PAGE_NUMBERS -> PageNumbersToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.HEADER_FOOTER -> HeaderFooterToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.REMOVE_HIDDEN_INFO,
                        PdfToolId.REMOVE_COMMENTS,
                        PdfToolId.CLEAN_UP -> CleanupAndCommentsToolView(
                            toolId = toolId,
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.EXTRACT_IMAGES -> ExtractImagesToolView(
                            selectedDoc = selectedDoc,
                            container = container
                        )

                        PdfToolId.SECURE_REDACT -> SecureRedactionToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.N_UP_LAYOUT -> NUpLayoutToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.PDF_CSV_CONVERT -> PdfCsvConvertToolView(
                            selectedDoc = selectedDoc,
                            container = container,
                            onOpenReader = onOpenReader
                        )

                        PdfToolId.ACCESSIBILITY_AUDIT -> AccessibilityAuditToolView(
                            selectedDoc = selectedDoc,
                            container = container
                        )

                        else -> {
                            StudioTonalPanel {
                                Text(
                                    text = "Use the dedicated screen for ${toolId.title}.",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }

    pendingReview?.let { staged ->
        UniversalOutputReviewDialog(
            staged = staged,
            container = container,
            onBackToEdit = { pendingReview = null },
            onOpenPdfReader = onOpenReader
        )
    }
}

@Composable
private fun PdfToolInspectorPanel(
    toolId: PdfToolId,
    profileKey: String?,
    profiles: ToolProfilesSnapshot,
    activeProjectName: String?,
    container: AppContainer
) {
    val scope = rememberCoroutineScope()
    var prefixText by remember(profiles.naming.defaultPrefix) { mutableStateOf(profiles.naming.defaultPrefix) }
    var suffixText by remember(profiles.naming.defaultSuffix) { mutableStateOf(profiles.naming.defaultSuffix) }

    Text("Output Naming Convention", style = MaterialTheme.typography.titleSmall)
    Text(
        "Applied automatically when creating new copies so original files remain untouched.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    OutlinedTextField(
        value = prefixText,
        onValueChange = { prefixText = it },
        label = { Text("Filename Prefix (optional)") },
        singleLine = true,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = suffixText,
        onValueChange = { suffixText = it },
        label = { Text("Filename Suffix (optional)") },
        singleLine = true,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(
            onClick = {
                scope.launch {
                    container.toolProfileStore.update(ToolProfileKeys.NAMING) {
                        it.copy(naming = it.naming.copy(defaultPrefix = prefixText, defaultSuffix = suffixText))
                    }
                }
            },
            modifier = Modifier.weight(1f)
        ) { Text("Save Naming") }
        OutlinedButton(
            onClick = {
                prefixText = ""
                suffixText = ""
                scope.launch { container.toolProfileStore.resetProfile(ToolProfileKeys.NAMING) }
            }
        ) { Text("Clear") }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    Text("Reusable Tool Profile", style = MaterialTheme.typography.titleSmall)
    when {
        toolId in setOf(PdfToolId.PROTECT_PDF, PdfToolId.UNLOCK_PDF, PdfToolId.SIGN_PDF) -> {
            Text(
                "Security Notice: Passwords and signing credentials are never cached or auto-reused for your safety.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        profileKey != null -> {
            val isSaved = profileKey in profiles.savedKeys
            Text(
                if (isSaved) "Your last configuration for ${toolId.title} is saved locally and automatically pre-filled."
                else "Run ${toolId.title} once to automatically remember your preferred settings for next time.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (isSaved) {
                OutlinedButton(
                    onClick = { scope.launch { container.toolProfileStore.resetProfile(profileKey) } },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.RestartAlt, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reset Saved ${toolId.title} Profile")
                }
            }
        }
        else -> {
            Text(
                "Output validation & non-destructive copy protection are active for ${toolId.title}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (!activeProjectName.isNullOrBlank()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Active Project Context", style = MaterialTheme.typography.titleSmall)
        Text(
            "Outputs saved during this session will default to linking with \"$activeProjectName\" in the Output Review screen.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(Icons.Outlined.VerifiedUser, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Text(
            "All processing runs 100% locally. Outputs are validated in temp storage before final approval.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
