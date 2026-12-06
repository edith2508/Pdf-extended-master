package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.model.EditingVersionSnapshot
import com.example.domain.model.StudioTemplateRecord
import com.example.domain.model.TemplateCategory
import com.example.engine.UniversalTemplateStore
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared Universal Template Library dialog for Document, Spreadsheet, and Presentation studios.
 * Supports applying built-in/user templates, duplicating, renaming, deleting, and saving the
 * current active editable structure as a reusable local template.
 */
@Composable
fun UniversalTemplateLibraryDialog(
    category: TemplateCategory,
    templateStore: UniversalTemplateStore,
    currentPayloadJson: String,
    currentDefaultName: String,
    onDismiss: () -> Unit,
    onApplyTemplate: (StudioTemplateRecord) -> Unit
) {
    val scope = rememberCoroutineScope()
    val userTemplates by templateStore.userTemplates.collectAsStateWithLifecycle()
    val templates = remember(userTemplates, category) { templateStore.allTemplatesFor(category) }

    var showSaveCurrentDialog by remember { mutableStateOf(false) }
    var newTplName by remember(currentDefaultName) { mutableStateOf(currentDefaultName) }
    var newTplDesc by remember { mutableStateOf("") }
    var renamingTemplate by remember { mutableStateOf<StudioTemplateRecord?>(null) }
    var renameText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${category.label} Templates")
                FilledTonalButton(
                    onClick = { showSaveCurrentDialog = true },
                    modifier = Modifier.testTag("template_save_current_btn")
                ) {
                    Icon(Icons.Outlined.BookmarkAdd, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save Current")
                }
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(templates, key = { it.id }) { tpl ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            tpl.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (tpl.isBuiltIn) MaterialTheme.colorScheme.secondaryContainer
                                            else MaterialTheme.colorScheme.primaryContainer
                                        ) {
                                            Text(
                                                if (tpl.isBuiltIn) "Built-in" else "Custom",
                                                style = MonoLabelStyle,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    if (tpl.description.isNotBlank()) {
                                        Text(
                                            tpl.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = {
                                        onApplyTemplate(tpl)
                                        onDismiss()
                                    },
                                    modifier = Modifier.testTag("template_apply_${tpl.id}")
                                ) { Text("Use Template") }
                                OutlinedButton(
                                    onClick = { scope.launch { templateStore.duplicateTemplate(tpl) } }
                                ) { Text("Duplicate") }
                                if (!tpl.isBuiltIn) {
                                    IconButton(onClick = {
                                        renamingTemplate = tpl
                                        renameText = tpl.name
                                    }) {
                                        Icon(Icons.Outlined.Edit, contentDescription = "Rename template", Modifier.size(18.dp))
                                    }
                                    IconButton(onClick = {
                                        scope.launch { templateStore.deleteUserTemplate(tpl.id) }
                                    }) {
                                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete template", Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )

    if (showSaveCurrentDialog) {
        AlertDialog(
            onDismissRequest = { showSaveCurrentDialog = false },
            title = { Text("Save Current as Template") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newTplName,
                        onValueChange = { newTplName = it },
                        label = { Text("Template Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newTplDesc,
                        onValueChange = { newTplDesc = it },
                        label = { Text("Description (optional)") },
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = newTplName.isNotBlank(),
                    onClick = {
                        scope.launch {
                            templateStore.saveUserTemplate(
                                name = newTplName,
                                category = category,
                                description = newTplDesc,
                                payloadJson = currentPayloadJson
                            )
                            showSaveCurrentDialog = false
                            newTplDesc = ""
                        }
                    }
                ) { Text("Save Template") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveCurrentDialog = false }) { Text("Cancel") }
            }
        )
    }

    renamingTemplate?.let { tpl ->
        AlertDialog(
            onDismissRequest = { renamingTemplate = null },
            title = { Text("Rename Template") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Template Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameText.isNotBlank(),
                    onClick = {
                        scope.launch {
                            templateStore.renameUserTemplate(tpl.id, renameText)
                            renamingTemplate = null
                        }
                    }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renamingTemplate = null }) { Text("Cancel") } }
        )
    }
}

/**
 * Shared Universal Version History dialog supporting manual named snapshots, automatic checkpoints,
 * snapshot renaming, safe non-destructive restoration, and optional diff comparison against current state.
 */
@Composable
fun UniversalVersionHistoryDialog(
    snapshots: List<EditingVersionSnapshot>,
    onDismiss: () -> Unit,
    onCreateNamedSnapshot: (label: String) -> Unit,
    onRestoreSnapshot: (EditingVersionSnapshot) -> Unit,
    onRenameSnapshot: ((snapshotId: String, newLabel: String) -> Unit)? = null,
    onDeleteSnapshot: ((snapshotId: String) -> Unit)? = null,
    onCompareSnapshot: ((EditingVersionSnapshot) -> Unit)? = null
) {
    val fmt = remember { SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US) }
    var newVersionName by remember { mutableStateOf("Milestone ${snapshots.size + 1}") }
    var renameTarget by remember { mutableStateOf<EditingVersionSnapshot?>(null) }
    var renameInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Version History (${snapshots.size})") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newVersionName,
                        onValueChange = { newVersionName = it },
                        label = { Text("Checkpoint Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        enabled = newVersionName.isNotBlank(),
                        onClick = {
                            onCreateNamedSnapshot(newVersionName.trim())
                            newVersionName = "Milestone ${snapshots.size + 2}"
                        },
                        modifier = Modifier.testTag("version_history_create_btn")
                    ) { Text("Save") }
                }

                if (snapshots.isEmpty()) {
                    Text(
                        "No checkpoints yet. Save a named checkpoint above or keep editing to create automatic recovery checkpoints.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(snapshots, key = { it.snapshotId }) { snap ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            snap.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            if (snap.isAutoCheckpoint) "Auto" else "Manual",
                                            style = MonoLabelStyle,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Text(
                                        "${fmt.format(Date(snap.timestampMs))} · ${snap.summary}",
                                        style = MonoLabelStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        FilledTonalButton(onClick = {
                                            onRestoreSnapshot(snap)
                                            onDismiss()
                                        }) { Text("Restore") }
                                        if (onCompareSnapshot != null) {
                                            OutlinedButton(onClick = { onCompareSnapshot(snap) }) {
                                                Text("Compare")
                                            }
                                        }
                                        if (onRenameSnapshot != null) {
                                            IconButton(onClick = {
                                                renameTarget = snap
                                                renameInput = snap.label
                                            }) {
                                                Icon(Icons.Outlined.DriveFileRenameOutline, "Rename version", Modifier.size(18.dp))
                                            }
                                        }
                                        if (onDeleteSnapshot != null) {
                                            IconButton(onClick = { onDeleteSnapshot(snap.snapshotId) }) {
                                                Icon(Icons.Outlined.DeleteOutline, "Delete version", Modifier.size(18.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )

    renameTarget?.let { snap ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Version") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("Version Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameInput.isNotBlank(),
                    onClick = {
                        onRenameSnapshot?.invoke(snap.snapshotId, renameInput.trim())
                        renameTarget = null
                    }
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }
}

/**
 * Multi-state recovery chooser dialog shown when multiple drafts, backup files,
 * or checkpoints exist for a document or studio session. Never silently overwrites newer work.
 */
@Composable
fun SessionRecoveryDialog(
    candidates: List<com.example.engine.RecoverableSessionCandidate>,
    onRecover: (com.example.engine.RecoverableSessionCandidate) -> Unit,
    onDiscardSession: ((sessionId: String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val fmt = remember { SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("session_recovery_dialog"),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Outlined.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("Recover Editing State (${candidates.size})")
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Multiple saved states were found locally. Choose which version to resume — newer drafts are listed first and will never be replaced automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyColumn(
                    modifier = Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(candidates, key = { it.candidateId }) { candidate ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (candidate.isNewest) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                            else MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(
                                1.dp,
                                if (candidate.isNewest) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        candidate.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (candidate.isNewest) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.secondaryContainer
                                    ) {
                                        Text(
                                            if (candidate.isNewest) "NEWEST" else candidate.source.label,
                                            style = MonoLabelStyle,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    "${candidate.source.label} · ${fmt.format(Date(candidate.timestampMs))} · ${candidate.summary}",
                                    style = MonoLabelStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { onRecover(candidate) },
                                        modifier = Modifier.testTag("recover_candidate_${candidate.candidateId}")
                                    ) {
                                        Text("Resume This State")
                                    }
                                    if (onDiscardSession != null && candidate.source == com.example.engine.RecoveryCandidateSource.WORKING_DRAFT) {
                                        OutlinedButton(onClick = { onDiscardSession(candidate.sessionId) }) {
                                            Text("Discard")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Keep Current") }
        }
    )
}

