package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.*
import com.example.domain.model.CompressionLevel
import com.example.domain.model.PageSizePreset
import com.example.domain.model.ScannerFilter
import com.example.domain.model.UnifiedStudioCatalog
import com.example.engine.PdfValidationAndIo
import com.example.ui.components.OfflinePrivacyBadge
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.ThemePreference
import com.example.ui.theme.VerifiedEmerald
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    container: AppContainer,
    onBack: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settingsStore.settingsFlow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(initialValue = ToolProfilesSnapshot())

    var storageUsage by remember { mutableStateOf<StorageUsageInfo?>(null) }
    var stagedBytes by remember { mutableLongStateOf(0L) }
    var storageRefreshTick by remember { mutableIntStateOf(0) }
    var expandedFaqIndex by remember { mutableIntStateOf(-1) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    var namingPrefix by remember(profiles.naming.defaultPrefix) { mutableStateOf(profiles.naming.defaultPrefix) }
    var namingSuffix by remember(profiles.naming.defaultSuffix) { mutableStateOf(profiles.naming.defaultSuffix) }
    var newNamedProfileName by remember { mutableStateOf("") }

    LaunchedEffect(storageRefreshTick) {
        storageUsage = container.workspaceRepo.computeStorageUsage()
        stagedBytes = container.sessionManager.stagedStorageBytes()
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val backupJson = container.workspaceRepo.createLocalBackupJson()
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(backupJson.toByteArray(Charsets.UTF_8))
                        } ?: error("Could not write backup file.")
                    }
                }.onSuccess {
                    statusMessage = "Local workspace backup (settings, projects, workflows & drafts) exported."
                    Toast.makeText(context, "Backup JSON exported.", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, it.message ?: "Backup export failed", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val raw = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
                        } ?: error("Unable to read selected backup file.")
                    }
                    container.workspaceRepo.restoreFromBackupJson(raw).getOrThrow()
                }.onSuccess { summary ->
                    statusMessage = summary
                    storageRefreshTick++
                    Toast.makeText(context, "Workspace restored locally.", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, it.message ?: "Restore failed", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val faqItems = remember {
        listOf(
            "Does Forge Studio upload my files or use cloud AI?" to
                "No. Every PDF, Image, Video, Audio, Document, File Utility, and Workflow operation runs 100% locally on your device. There are zero cloud uploads, zero remote AI endpoints, and zero user accounts.",
            "How does Output Review protect my original files?" to
                "Every tool writes processed results to isolated temporary staging storage, runs real format integrity checks, and shows an interactive preview before you explicitly tap Confirm & Save Copy. Original files are never silently overwritten.",
            "Are passwords or encryption keys saved in Reusable Tool Profiles?" to
                "Never. Tool profiles remember non-sensitive preferences like watermark styling, compression presets, and file naming rules. Passwords for Protect PDF, Unlock PDF, and Sign PDF are strictly excluded from caching.",
            "How does Secure Redaction remove sensitive text permanently?" to
                "Forge Studio's Secure Redaction rasterizes redacted pages at 200 DPI with burned opaque rectangles and verifies zero selectable text remains on redacted pages during output validation.",
            "How does Video Studio trim without losing quality?" to
                "Video Studio uses Android's native MediaExtractor and MediaMuxer to remux tracks losslessly at sync keyframes for fast speed and zero generational quality loss."
        )
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 900.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                        }
                    }
                    Column {
                        Text("Settings & Privacy", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Reusable tool profiles, local engines, storage & backups",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                OfflinePrivacyBadge()
            }

            if (statusMessage != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = statusMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // 1. Saved Reusable Tool Profiles ("Enter once, reuse everywhere")
            SettingsSectionCard(title = "Saved Tool Profiles & Naming") {
                Text(
                    "Non-sensitive preferences remembered automatically across studios. Passwords and signing credentials are never stored.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // File Naming Convention quick editor
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = namingPrefix,
                        onValueChange = { namingPrefix = it },
                        label = { Text("Output Prefix") },
                        placeholder = { Text("e.g. Client") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = namingSuffix,
                        onValueChange = { namingSuffix = it },
                        label = { Text("Output Suffix") },
                        placeholder = { Text("e.g. final") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val sample = container.toolProfileStore.applyNamingConvention(
                        "Report",
                        NamingConventionProfile(namingPrefix, namingSuffix)
                    )
                    Text("Preview: $sample.pdf", style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                container.toolProfileStore.update(ToolProfileKeys.NAMING) { snap ->
                                    snap.copy(naming = snap.naming.copy(defaultPrefix = namingPrefix.trim(), defaultSuffix = namingSuffix.trim()))
                                }
                                statusMessage = "Saved default output naming convention."
                            }
                        }
                    ) { Text("Save Naming") }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Named Reusable Profiles (Forge Studio 2.8)
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().testTag("settings_named_profiles_section")
                ) {
                    Text("Named Workspace Profiles", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Save your current naming, export, and studio defaults as reusable presets.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = newNamedProfileName,
                            onValueChange = { newNamedProfileName = it },
                            label = { Text("Preset Name") },
                            placeholder = { Text("e.g. Client Delivery") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("settings_named_profile_input")
                        )
                        FilledTonalButton(
                            enabled = newNamedProfileName.isNotBlank(),
                            onClick = {
                                scope.launch {
                                    runCatching {
                                        val payload = container.toolProfileStore.exportJson()
                                        container.toolProfileStore.saveNamedProfile(
                                            toolKey = "workspace_preset",
                                            name = newNamedProfileName.trim(),
                                            payloadJson = payload
                                        )
                                    }.onSuccess { saved ->
                                        newNamedProfileName = ""
                                        statusMessage = "Saved named profile \"${saved.name}\"."
                                    }.onFailure { err ->
                                        statusMessage = err.message ?: "Could not save profile."
                                    }
                                }
                            },
                            modifier = Modifier.testTag("settings_save_named_profile_btn")
                        ) { Text("Save Preset") }
                    }
                    if (profiles.namedProfiles.isEmpty()) {
                        Text(
                            "No named presets saved yet.",
                            style = MonoLabelStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        profiles.namedProfiles.forEach { np ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(np.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                        Text(np.toolKey, style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    TextButton(onClick = {
                                        scope.launch {
                                            container.toolProfileStore.applyNamedProfile(np.id)
                                                .onSuccess { statusMessage = "Applied profile \"$it\"." }
                                                .onFailure { statusMessage = it.message ?: "Apply failed." }
                                        }
                                    }) { Text("Apply") }
                                    IconButton(onClick = {
                                        scope.launch {
                                            container.toolProfileStore.duplicateNamedProfile(np.id)?.let { copy ->
                                                statusMessage = "Duplicated as \"${copy.name}\"."
                                            }
                                        }
                                    }) { Icon(Icons.Outlined.ContentCopy, contentDescription = "Duplicate profile", modifier = Modifier.size(18.dp)) }
                                    IconButton(onClick = {
                                        scope.launch {
                                            container.toolProfileStore.deleteNamedProfile(np.id)
                                            statusMessage = "Deleted profile \"${np.name}\"."
                                        }
                                    }) { Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete profile", modifier = Modifier.size(18.dp)) }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ToolProfileKeys.allManagedProfiles.forEach { (key, label) ->
                        val isSaved = key in profiles.savedKeys
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    if (isSaved) "Custom profile active" else "Using built-in default",
                                    style = MonoLabelStyle,
                                    color = if (isSaved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isSaved) {
                                TextButton(onClick = {
                                    scope.launch {
                                        container.toolProfileStore.resetProfile(key)
                                        statusMessage = "Reset \"$label\" to default."
                                    }
                                }) { Text("Reset") }
                            }
                        }
                    }
                }

                if (profiles.savedKeys.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                container.toolProfileStore.resetAll()
                                statusMessage = "All reusable tool profiles reset to defaults."
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("settings_reset_all_profiles_btn")
                    ) {
                        Icon(Icons.Outlined.RestartAlt, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Reset All Saved Profiles (${profiles.savedKeys.size})")
                    }
                }
            }

            // 2. Local On-Device Engines Transparency Card
            SettingsSectionCard(title = "Local On-Device Engines") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Memory, null, tint = VerifiedEmerald, modifier = Modifier.size(18.dp))
                    Text(
                        "All processing runs offline inside this device. Zero cloud uploads.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                EngineStatusRow("PDF Engine (PDFBox + PdfRenderer)", "Bundled · Ready")
                EngineStatusRow("Document Studio (OOXML DOCX / Markdown / PDF)", "Bundled · Ready")
                EngineStatusRow("Spreadsheet Engine (XLSX / CSV / 30+ Formulas)", "Bundled · Ready")
                EngineStatusRow("Presentation Engine (OOXML PPTX / Slides / PDF)", "Bundled · Ready")
                EngineStatusRow("Offline OCR (ML Kit Latin On-Device)", "Bundled · Ready")
                EngineStatusRow("Image Studio (Multi-Layer / Masks / Curves / EXIF)", "Native · Ready")
                EngineStatusRow("Video Studio (MediaCodec / Surface Timeline / Muxer)", "Native · Ready")
                EngineStatusRow("Audio Studio (Multi-Track PCM DAW / DSP / WAV)", "Native · Ready")
                EngineStatusRow("Workflow Recovery & Output Integrity Validator", "Active · Ready")
                EngineStatusRow("On-Device Speech Dictation", "Device Speech Pack")
            }

            // 3. Appearance
            SettingsSectionCard(title = "Appearance") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val modes = listOf(
                        ThemePreference.SYSTEM to "System",
                        ThemePreference.LIGHT to "Light",
                        ThemePreference.DARK to "Dark"
                    )
                    modes.forEachIndexed { index, (pref, label) ->
                        SegmentedButton(
                            selected = settings.themePreference() == pref,
                            onClick = {
                                scope.launch {
                                    container.settingsStore.updateSettings { it.copy(themeMode = pref.name) }
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                            modifier = Modifier.testTag("theme_${pref.name.lowercase()}_btn")
                        ) {
                            Text(label)
                        }
                    }
                }
            }

            // 4. Document, Export & Scanner Defaults
            SettingsSectionCard(title = "Document & Scanner Defaults") {
                Text("Default Page Size", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(PageSizePreset.entries) { preset ->
                        FilterChip(
                            selected = settings.pageSizePreset() == preset,
                            onClick = {
                                scope.launch {
                                    container.settingsStore.updateSettings { it.copy(defaultPageSize = preset.name) }
                                }
                            },
                            label = { Text(preset.label) }
                        )
                    }
                }

                Text("Default Compression Level", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(CompressionLevel.entries) { level ->
                        FilterChip(
                            selected = settings.compressionLevel() == level,
                            onClick = {
                                scope.launch {
                                    container.settingsStore.updateSettings { it.copy(defaultCompression = level.name) }
                                }
                            },
                            label = { Text(level.label) }
                        )
                    }
                }

                Text("Default PDF-to-Image Export DPI", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(72, 150, 200, 300).forEach { dpi ->
                        FilterChip(
                            selected = settings.defaultImageExportDpi == dpi,
                            onClick = {
                                scope.launch {
                                    container.settingsStore.updateSettings { it.copy(defaultImageExportDpi = dpi) }
                                }
                            },
                            label = { Text("$dpi DPI") }
                        )
                    }
                }

                Column {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Default JPEG Image Quality", style = MaterialTheme.typography.labelMedium)
                        Text("${settings.defaultImageQuality}%", style = MonoLabelStyle)
                    }
                    Slider(
                        value = settings.defaultImageQuality.toFloat(),
                        onValueChange = { v ->
                            scope.launch {
                                container.settingsStore.updateSettings {
                                    it.copy(defaultImageQuality = v.roundToInt().coerceIn(50, 100))
                                }
                            }
                        },
                        valueRange = 50f..100f
                    )
                }

                Text("Default Scanner Filter", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ScannerFilter.entries) { filter ->
                        FilterChip(
                            selected = settings.scannerFilter() == filter,
                            onClick = {
                                scope.launch {
                                    container.settingsStore.updateSettings { it.copy(defaultScannerFilter = filter.name) }
                                }
                            },
                            label = { Text(filter.label) }
                        )
                    }
                }

                SettingSwitchRow(
                    title = "Auto-suggest OCR after scanning",
                    subtitle = "Engine: ${settings.ocrLanguageLabel}",
                    checked = settings.ocrAutoSuggestOnScan,
                    onCheckedChange = { checked ->
                        scope.launch {
                            container.settingsStore.updateSettings { it.copy(ocrAutoSuggestOnScan = checked) }
                        }
                    }
                )
            }

            // 5. Privacy & Safety
            SettingsSectionCard(title = "Privacy & File Safety") {
                SettingSwitchRow(
                    title = "Preserve originals on every edit",
                    subtitle = "Write processed results to new copies by default across all studios.",
                    checked = settings.preserveOriginalsAlways,
                    onCheckedChange = { checked ->
                        scope.launch {
                            container.settingsStore.updateSettings { it.copy(preserveOriginalsAlways = checked) }
                        }
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingSwitchRow(
                    title = "Warn before modifying signed PDFs",
                    subtitle = "Alert when editing a file carrying an embedded cryptographic signature.",
                    checked = settings.warnOnSignedModification,
                    onCheckedChange = { checked ->
                        scope.launch {
                            container.settingsStore.updateSettings { it.copy(warnOnSignedModification = checked) }
                        }
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingSwitchRow(
                    title = "Strip metadata on cleanup by default",
                    subtitle = "Clear author, producer, and XMP properties automatically in cleanup flows.",
                    checked = settings.stripMetadataByDefault,
                    onCheckedChange = { checked ->
                        scope.launch {
                            container.settingsStore.updateSettings { it.copy(stripMetadataByDefault = checked) }
                        }
                    }
                )
            }

            // 6. Local Storage & Backup/Restore
            SettingsSectionCard(title = "Local Storage & Workspace Backup") {
                val info = storageUsage
                if (info != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            StorageRow("Documents & PDFs", info.documentsBytes)
                            StorageRow("Images, Video & Audio", info.mediaBytes)
                            StorageRow("ZIP Archives", info.archivesBytes)
                            StorageRow("Exports & Batch Output", info.exportsBytes)
                            StorageRow("Scanned Pages", info.scansBytes)
                            StorageRow("Staged Review Temp Files", stagedBytes)
                            StorageRow("Total Temporary Cache", info.tempCacheBytes)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            StorageRow("Total Local Storage (${info.documentFileCount} files)", info.totalBytes, bold = true)
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                container.sessionManager.cleanupStaleStagedFiles(forceAll = true)
                                val freed = container.workspaceRepo.clearTempCache()
                                storageRefreshTick++
                                statusMessage = "Cleared ${PdfValidationAndIo.formatBytes(freed)} from temporary & staged cache."
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("settings_clear_cache_btn")
                    ) {
                        Icon(Icons.Outlined.CleaningServices, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Clear Temp Cache")
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                container.workspaceRepo.clearHistory()
                                statusMessage = "Processing activity logs cleared."
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.DeleteSweep, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Clear Activity")
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { exportBackupLauncher.launch("forge_studio_workspace_backup.json") },
                        modifier = Modifier.weight(1f).testTag("settings_export_backup_btn")
                    ) {
                        Icon(Icons.Outlined.Download, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Backup JSON")
                    }
                    FilledTonalButton(
                        onClick = { restoreBackupLauncher.launch(arrayOf("application/json", "text/plain")) },
                        modifier = Modifier.weight(1f).testTag("settings_restore_backup_btn")
                    ) {
                        Icon(Icons.Outlined.Restore, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Restore JSON")
                    }
                }
            }

            // 7. Help & Troubleshooting
            SettingsSectionCard(title = "Help & Privacy FAQ") {
                faqItems.forEachIndexed { idx, (q, a) ->
                    val expanded = expandedFaqIndex == idx
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandedFaqIndex = if (expanded) -1 else idx }
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(text = q, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                Icon(
                                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                    contentDescription = if (expanded) "Collapse answer" else "Expand answer"
                                )
                            }
                            if (expanded) {
                                Text(text = a, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            // 8. About Card
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Forge Studio", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Version 2.8.0 · ${UnifiedStudioCatalog.allTools.size} Local Tools · Zero Cloud Dependency",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.Outlined.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun EngineStatusRow(name: String, status: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(status, style = MonoLabelStyle, color = VerifiedEmerald)
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun StorageRow(label: String, bytes: Long, bold: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal)
        Text(text = PdfValidationAndIo.formatBytes(bytes), style = MonoLabelStyle, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
    }
}
