package com.example.ui.screens.tools

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.*
import com.example.domain.model.*
import com.example.ui.components.*
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun SignPdfToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    val savedSignatures by container.workspaceRepo.savedSignatures.collectAsStateWithLifecycle(emptyList())

    var mode by remember { mutableIntStateOf(0) } // 0=Draw, 1=Type, 2=Import
    var strokes by remember { mutableStateOf<List<List<Offset>>>(emptyList()) }
    var typedName by remember { mutableStateOf("") }
    var importedSigPath by remember { mutableStateOf<String?>(null) }
    var inkColor by remember { mutableLongStateOf(0xFF16191DL) }
    var saveForReuse by remember { mutableStateOf(true) }
    var sigLabel by remember { mutableStateOf("") }
    var pageSpec by remember { mutableStateOf("1") }
    var posX by remember { mutableFloatStateOf(0.55f) }
    var posY by remember { mutableFloatStateOf(0.76f) }
    var widthRatio by remember { mutableFloatStateOf(0.30f) }
    var isProcessing by remember { mutableStateOf(false) }

    val sigImgPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val f = container.workspaceRepo.copyUriToTemp(uri, "png")
                importedSigPath = f.absolutePath
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)) {
            Text(
                "Visual Handwritten Signature: Places your drawn, typed, or imported signature onto selected pages. Handwritten signatures are visual graphics and differ from X.509 cryptographic certificates.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }

        if (savedSignatures.isNotEmpty()) {
            StudioTonalPanel {
                Text("Saved Reusable Signatures (Local Only)", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(savedSignatures, key = { it.id }) { s ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                if (importedSigPath == s.imagePath) 2.dp else 1.dp,
                                if (importedSigPath == s.imagePath) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier.clickable { importedSigPath = s.imagePath; mode = 2 }
                        ) {
                            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(s.label, style = MaterialTheme.typography.bodySmall)
                                IconButton(onClick = { scope.launch { container.workspaceRepo.deleteSignature(s) } }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Outlined.DeleteOutline, "Delete saved signature", Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = mode == 0, onClick = { mode = 0 }, label = { Text("Draw") })
            FilterChip(selected = mode == 1, onClick = { mode = 1 }, label = { Text("Type") })
            FilterChip(selected = mode == 2, onClick = { mode = 2 }, label = { Text("Import / Saved") })
        }

        when (mode) {
            0 -> {
                SignatureDrawPad(
                    strokes = strokes,
                    inkColor = Color(inkColor),
                    strokeWidth = 5.5f,
                    onAddStroke = { strokes = strokes + listOf(it) }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    ColorSwatchRow(selectedArgb = inkColor, onSelect = { inkColor = it })
                    TextButton(onClick = { strokes = emptyList() }) { Text("Clear Pad") }
                }
            }
            1 -> {
                OutlinedTextField(
                    value = typedName,
                    onValueChange = { typedName = it },
                    label = { Text("Type your signature") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                ColorSwatchRow(selectedArgb = inkColor, onSelect = { inkColor = it })
            }
            2 -> {
                FilledTonalButton(onClick = { sigImgPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    Text("Import Signature Image")
                }
                importedSigPath?.let { p -> Text("Active signature: ${File(p).name}", style = MonoLabelStyle) }
            }
        }

        StudioTonalPanel {
            Text("Placement & Reuse", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(value = pageSpec, onValueChange = { pageSpec = it }, label = { Text("Apply to Pages (e.g., 1 or all)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Text("X: ${(posX * 100).toInt()}% · Y: ${(posY * 100).toInt()}% · Size: ${(widthRatio * 100).toInt()}%", style = MonoLabelStyle)
            Slider(value = posX, onValueChange = { posX = it }, valueRange = 0.04f..0.80f)
            Slider(value = posY, onValueChange = { posY = it }, valueRange = 0.05f..0.88f)
            Slider(value = widthRatio, onValueChange = { widthRatio = it }, valueRange = 0.12f..0.65f)
            if (mode != 2) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = saveForReuse, onCheckedChange = { saveForReuse = it })
                    Text("Save signature locally for reuse", style = MaterialTheme.typography.bodySmall)
                }
                if (saveForReuse) {
                    OutlinedTextField(value = sigLabel, onValueChange = { sigLabel = it }, label = { Text("Signature Label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        if (isProcessing) StudioProcessingBanner("Embedding signature & validating PDF…")

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isProcessing = true
                    runCatching {
                        val sigFile = when (mode) {
                            0 -> {
                                require(strokes.isNotEmpty()) { "Draw a signature first." }
                                val f = File(container.workspaceRepo.signaturesDir, "sig_${System.currentTimeMillis()}.png")
                                renderSignatureStrokesToPng(strokes, inkColor = Color(inkColor), targetFile = f)
                            }
                            1 -> {
                                require(typedName.isNotBlank()) { "Type your name first." }
                                val f = File(container.workspaceRepo.signaturesDir, "sig_typed_${System.currentTimeMillis()}.png")
                                renderTypedSignatureToPng(typedName, inkColor = Color(inkColor), targetFile = f)
                            }
                            else -> File(importedSigPath ?: error("Select or import a signature image."))
                        }
                        if (mode != 2 && saveForReuse) {
                            container.workspaceRepo.saveSignature(sigLabel.ifBlank { "Signature" }, sigFile.absolutePath)
                        }
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_signed", "pdf")
                        container.signCleanEngine.applyHandwrittenSignature(src, staged, sigFile, pageSpec, posX, posY, widthRatio)
                        host?.stageAndPresent(
                            toolId = PdfToolId.SIGN_PDF.name,
                            toolTitle = "Sign PDF",
                            summary = "Embedded handwritten signature on page(s) $pageSpec.",
                            stagedFiles = listOf(staged),
                            originalFile = src,
                            sourceDocId = doc.id,
                            suggestedBaseName = "${src.nameWithoutExtension}_signed",
                            extension = "pdf"
                        )
                    }.onFailure { Toast.makeText(context, it.message ?: "Signing failed", Toast.LENGTH_LONG).show() }
                    isProcessing = false
                }
            },
            enabled = selectedDoc != null && !isProcessing,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("sign_execute_btn")
        ) { Text("Review & Sign PDF") }
    }
}

@Composable
fun WatermarkToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())
    val saved = profiles.watermark

    var useImage by remember { mutableStateOf(false) }
    var text by remember(saved.text) { mutableStateOf(saved.text) }
    var imgFile by remember { mutableStateOf<File?>(null) }
    var position by remember(saved.position) {
        mutableStateOf(StampPosition.entries.firstOrNull { it.name == saved.position } ?: StampPosition.CENTER)
    }
    var sizePt by remember(saved.fontSizePt) { mutableFloatStateOf(saved.fontSizePt) }
    var rotation by remember(saved.rotationDeg) { mutableFloatStateOf(saved.rotationDeg) }
    var opacity by remember(saved.opacity) { mutableFloatStateOf(saved.opacity) }
    var colorArgb by remember(saved.colorArgb) { mutableLongStateOf(saved.colorArgb) }
    var backgroundMode by remember(saved.placeInBackground) { mutableStateOf(saved.placeInBackground) }
    var pageSpec by remember { mutableStateOf("all") }
    var isProcessing by remember { mutableStateOf(false) }

    val wmImgPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { imgFile = container.workspaceRepo.copyUriToTemp(uri, "png") }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !useImage, onClick = { useImage = false }, label = { Text("Text Watermark") })
            FilterChip(selected = useImage, onClick = { useImage = true }, label = { Text("Image Watermark") })
        }

        StudioTonalPanel {
            if (!useImage) {
                OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Watermark Text") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                ColorSwatchRow(selectedArgb = colorArgb, onSelect = { colorArgb = it })
            } else {
                FilledTonalButton(onClick = { wmImgPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    Text(if (imgFile != null) "Image Selected ✓" else "Select Watermark Image")
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(StampPosition.entries) { p ->
                    FilterChip(selected = position == p, onClick = { position = p }, label = { Text(p.label) })
                }
            }
            Text("Size: ${sizePt.toInt()} · Rotation: ${rotation.toInt()}° · Opacity: ${(opacity * 100).toInt()}%", style = MonoLabelStyle)
            Slider(value = sizePt, onValueChange = { sizePt = it }, valueRange = 16f..86f)
            Slider(value = rotation, onValueChange = { rotation = it }, valueRange = -90f..90f)
            Slider(value = opacity, onValueChange = { opacity = it }, valueRange = 0.08f..0.95f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = backgroundMode, onCheckedChange = { backgroundMode = it })
                Text("Place behind page content (Background layer)", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(value = pageSpec, onValueChange = { pageSpec = it }, label = { Text("Pages (all or e.g. 1-5)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        }

        if (isProcessing) StudioProcessingBanner("Applying watermark & validating output…")

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isProcessing = true
                    runCatching {
                        container.toolProfileStore.update(ToolProfileKeys.WATERMARK) {
                            it.copy(
                                watermark = WatermarkToolProfile(
                                    text = text,
                                    opacity = opacity,
                                    rotationDeg = rotation,
                                    fontSizePt = sizePt,
                                    position = position.name,
                                    colorArgb = colorArgb,
                                    placeInBackground = backgroundMode
                                )
                            )
                        }
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_watermarked", "pdf")
                        container.signCleanEngine.applyWatermark(
                            src, staged, text, if (useImage) imgFile else null, position, sizePt, rotation, opacity, colorArgb, backgroundMode, pageSpec
                        )
                        host?.stageAndPresent(
                            toolId = PdfToolId.WATERMARK_PDF.name,
                            toolTitle = "Watermark PDF",
                            summary = if (useImage) "Applied image watermark across $pageSpec." else "Applied \"$text\" watermark across $pageSpec.",
                            stagedFiles = listOf(staged),
                            originalFile = src,
                            sourceDocId = doc.id,
                            suggestedBaseName = "${src.nameWithoutExtension}_watermarked",
                            extension = "pdf"
                        )
                    }.onFailure { Toast.makeText(context, it.message ?: "Watermark failed", Toast.LENGTH_LONG).show() }
                    isProcessing = false
                }
            },
            enabled = selectedDoc != null && !isProcessing && (if (useImage) imgFile != null else text.isNotBlank()),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("watermark_execute_btn")
        ) { Text("Review & Apply Watermark") }
    }
}

@Composable
fun PageNumbersToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())
    val saved = profiles.pageNumbers

    var position by remember(saved.position) {
        mutableStateOf(StampPosition.entries.firstOrNull { it.name == saved.position } ?: StampPosition.BOTTOM_CENTER)
    }
    var style by remember(saved.style) {
        mutableStateOf(NumberingStyle.entries.firstOrNull { it.name == saved.style } ?: NumberingStyle.ARABIC)
    }
    var startNum by remember { mutableStateOf("1") }
    var offsetPage by remember(saved.skipFirstPage) { mutableStateOf(if (saved.skipFirstPage) "1" else "0") }
    var prefix by remember(saved.prefix) { mutableStateOf(saved.prefix) }
    var suffix by remember(saved.suffix) { mutableStateOf(saved.suffix) }
    var excludeSpec by remember { mutableStateOf("") }
    var fontSize by remember(saved.fontSizePt) { mutableFloatStateOf(saved.fontSizePt) }
    var colorArgb by remember(saved.colorArgb) { mutableLongStateOf(saved.colorArgb) }
    var isProcessing by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StudioTonalPanel {
            Text("Preview: ${prefix}1${suffix.replace("{total}", "${selectedDoc?.pageCount ?: 10}")}", style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(listOf(StampPosition.BOTTOM_CENTER, StampPosition.BOTTOM_RIGHT, StampPosition.BOTTOM_LEFT, StampPosition.TOP_CENTER, StampPosition.TOP_RIGHT, StampPosition.TOP_LEFT)) { p ->
                    FilterChip(selected = position == p, onClick = { position = p }, label = { Text(p.label) })
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(NumberingStyle.entries) { s ->
                    FilterChip(selected = style == s, onClick = { style = s }, label = { Text(s.label) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = startNum, onValueChange = { startNum = it }, label = { Text("Start #") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = offsetPage, onValueChange = { offsetPage = it }, label = { Text("Skip First N Pages") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = prefix, onValueChange = { prefix = it }, label = { Text("Prefix") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = suffix, onValueChange = { suffix = it }, label = { Text("Suffix ({total})") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            OutlinedTextField(value = excludeSpec, onValueChange = { excludeSpec = it }, label = { Text("Exclude Pages (e.g., 1, 5)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Text("Font Size: ${fontSize.toInt()} pt", style = MonoLabelStyle)
            Slider(value = fontSize, onValueChange = { fontSize = it }, valueRange = 8f..20f)
            ColorSwatchRow(selectedArgb = colorArgb, onSelect = { colorArgb = it })
        }

        if (isProcessing) StudioProcessingBanner("Numbering pages & validating PDF…")

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isProcessing = true
                    runCatching {
                        container.toolProfileStore.update(ToolProfileKeys.PAGE_NUMBERS) {
                            it.copy(
                                pageNumbers = PageNumbersToolProfile(
                                    prefix = prefix,
                                    suffix = suffix,
                                    style = style.name,
                                    position = position.name,
                                    fontSizePt = fontSize,
                                    colorArgb = colorArgb,
                                    skipFirstPage = (offsetPage.toIntOrNull() ?: 0) > 0
                                )
                            )
                        }
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_numbered", "pdf")
                        container.signCleanEngine.addPageNumbers(
                            src, staged, position, style, startNum.toIntOrNull() ?: 1, offsetPage.toIntOrNull() ?: 0,
                            prefix, suffix, excludeSpec, fontSize, colorArgb
                        )
                        host?.stageAndPresent(
                            toolId = PdfToolId.PAGE_NUMBERS.name,
                            toolTitle = "Page Numbers",
                            summary = "Added ${style.label} page numbers (${position.label}).",
                            stagedFiles = listOf(staged),
                            originalFile = src,
                            sourceDocId = doc.id,
                            suggestedBaseName = "${src.nameWithoutExtension}_numbered",
                            extension = "pdf"
                        )
                    }.onFailure { Toast.makeText(context, it.message ?: "Failed", Toast.LENGTH_LONG).show() }
                    isProcessing = false
                }
            },
            enabled = selectedDoc != null && !isProcessing,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("pagenums_execute_btn")
        ) { Text("Review & Add Page Numbers") }
    }
}

@Composable
fun HeaderFooterToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())
    val saved = profiles.headerFooter

    var header by remember(saved.headerText) { mutableStateOf(saved.headerText) }
    var footer by remember(saved.footerText) { mutableStateOf(saved.footerText) }
    var align by remember(saved.alignment) { mutableIntStateOf(saved.alignment) }
    var fontSize by remember(saved.fontSizePt) { mutableFloatStateOf(saved.fontSizePt) }
    var marginPt by remember(saved.marginPt) { mutableFloatStateOf(saved.marginPt) }
    var skipFirst by remember(saved.skipFirstPage) { mutableStateOf(saved.skipFirstPage) }
    var pageSpec by remember { mutableStateOf("all") }
    var isProcessing by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StudioTonalPanel {
            Text("Tokens supported: {page}, {total}, {date}", style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
            OutlinedTextField(value = header, onValueChange = { header = it }, label = { Text("Header Text") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(value = footer, onValueChange = { footer = it }, label = { Text("Footer Text") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = align == 0, onClick = { align = 0 }, label = { Text("Left") })
                FilterChip(selected = align == 1, onClick = { align = 1 }, label = { Text("Center") })
                FilterChip(selected = align == 2, onClick = { align = 2 }, label = { Text("Right") })
            }
            Text("Font: ${fontSize.toInt()} pt · Margin: ${marginPt.toInt()} pt", style = MonoLabelStyle)
            Slider(value = fontSize, onValueChange = { fontSize = it }, valueRange = 8f..18f)
            Slider(value = marginPt, onValueChange = { marginPt = it }, valueRange = 14f..56f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = skipFirst, onCheckedChange = { skipFirst = it })
                Text("Skip first page (cover page exception)", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(value = pageSpec, onValueChange = { pageSpec = it }, label = { Text("Page Range") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        }

        if (isProcessing) StudioProcessingBanner("Applying header & footer…")

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isProcessing = true
                    runCatching {
                        container.toolProfileStore.update(ToolProfileKeys.HEADER_FOOTER) {
                            it.copy(
                                headerFooter = HeaderFooterToolProfile(
                                    headerText = header,
                                    footerText = footer,
                                    alignment = align,
                                    fontSizePt = fontSize,
                                    marginPt = marginPt,
                                    skipFirstPage = skipFirst
                                )
                            )
                        }
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_hf", "pdf")
                        container.signCleanEngine.applyHeaderFooter(src, staged, header, footer, align, fontSize, marginPt, skipFirst, pageSpec)
                        host?.stageAndPresent(
                            toolId = PdfToolId.HEADER_FOOTER.name,
                            toolTitle = "Header & Footer",
                            summary = "Applied running header/footer across $pageSpec.",
                            stagedFiles = listOf(staged),
                            originalFile = src,
                            sourceDocId = doc.id,
                            suggestedBaseName = "${src.nameWithoutExtension}_hf",
                            extension = "pdf"
                        )
                    }.onFailure { Toast.makeText(context, it.message ?: "Failed", Toast.LENGTH_LONG).show() }
                    isProcessing = false
                }
            },
            enabled = selectedDoc != null && !isProcessing && (header.isNotBlank() || footer.isNotBlank()),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("hf_execute_btn")
        ) { Text("Review & Apply Header/Footer") }
    }
}

@Composable
fun CleanupAndCommentsToolView(
    toolId: PdfToolId, // REMOVE_HIDDEN_INFO, REMOVE_COMMENTS, CLEAN_UP
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var meta by remember { mutableStateOf<PdfDocumentMetadata?>(null) }
    var comments by remember { mutableStateOf<List<PdfCommentInfo>>(emptyList()) }
    var selectedCommentIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    var rmMeta by remember { mutableStateOf(true) }
    var rmXmp by remember { mutableStateOf(true) }
    var rmAnns by remember { mutableStateOf(true) }
    var rmAttachments by remember { mutableStateOf(true) }
    var rmJs by remember { mutableStateOf(true) }
    var isProcessing by remember { mutableStateOf(false) }

    LaunchedEffect(selectedDoc?.filePath) {
        val doc = selectedDoc ?: return@LaunchedEffect
        val f = File(doc.filePath)
        meta = runCatching { container.editFormEngine.readDocumentInfo(f) }.getOrNull()
        val found = runCatching { container.signCleanEngine.listComments(f) }.getOrDefault(emptyList())
        comments = found
        selectedCommentIds = found.map { it.id }.toSet()
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (meta?.hasDigitalSignatures == true) SignedDocumentWarningBanner()

        if (toolId == PdfToolId.REMOVE_COMMENTS) {
            StudioTonalPanel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Detected Comments & Annotations (${comments.size})", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = {
                        selectedCommentIds = if (selectedCommentIds.size == comments.size) emptySet() else comments.map { it.id }.toSet()
                    }) { Text(if (selectedCommentIds.size == comments.size) "None" else "Select All") }
                }
                if (comments.isEmpty()) {
                    Text("No comments or markup annotations detected in this PDF.", style = MaterialTheme.typography.bodySmall)
                } else {
                    comments.forEach { c ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(
                                checked = c.id in selectedCommentIds,
                                onCheckedChange = { ch -> selectedCommentIds = if (ch) selectedCommentIds + c.id else selectedCommentIds - c.id }
                            )
                            Column {
                                Text("Page ${c.pageIndex + 1} · ${c.subtype} (${c.author})", style = MaterialTheme.typography.titleSmall)
                                Text(c.contents.take(90), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            if (isProcessing) StudioProcessingBanner("Removing selected comments…")
            Button(
                onClick = {
                    val doc = selectedDoc ?: return@Button
                    scope.launch {
                        isProcessing = true
                        runCatching {
                            val src = File(doc.filePath)
                            val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_no_comments", "pdf")
                            container.signCleanEngine.removeSelectedComments(src, staged, selectedCommentIds)
                            host?.stageAndPresent(
                                toolId = toolId.name,
                                toolTitle = "Remove Comments",
                                summary = "Removed ${selectedCommentIds.size} selected comment(s) from new copy.",
                                stagedFiles = listOf(staged),
                                originalFile = src,
                                sourceDocId = doc.id,
                                suggestedBaseName = "${src.nameWithoutExtension}_no_comments",
                                extension = "pdf",
                                isDestructive = true
                            )
                        }.onFailure { Toast.makeText(context, it.message ?: "Failed", Toast.LENGTH_LONG).show() }
                        isProcessing = false
                    }
                },
                enabled = selectedDoc != null && selectedCommentIds.isNotEmpty() && !isProcessing,
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("remove_comments_btn")
            ) { Text("Review & Remove ${selectedCommentIds.size} Comment(s)") }
        } else {
            meta?.let { m ->
                StudioTonalPanel {
                    Text("Inspected Items Ready for Cleanup", style = MaterialTheme.typography.titleSmall)
                    Text("Only the inspected categories you check below will be removed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(rmMeta, { rmMeta = it })
                        Text("Document Metadata (Author: ${m.author.ifBlank { "none" }}, Title: ${m.title.ifBlank { "none" }})", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(rmXmp, { rmXmp = it })
                        Text("Embedded XMP Metadata Stream (${if (m.hasXmpMetadata) "Present" else "Not found"})", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(rmAnns, { rmAnns = it })
                        Text("Comments & Markup Annotations (${comments.size} found)", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(rmAttachments, { rmAttachments = it })
                        Text("Embedded Attachments (${m.attachmentNames.size} found)", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(rmJs, { rmJs = it })
                        Text("Document JavaScript / OpenAction (${if (m.hasJavaScript) "Detected" else "None"})", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (isProcessing) StudioProcessingBanner("Scrubbing hidden document data…")
            Button(
                onClick = {
                    val doc = selectedDoc ?: return@Button
                    scope.launch {
                        isProcessing = true
                        runCatching {
                            val src = File(doc.filePath)
                            val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_cleaned", "pdf")
                            val (_, actions) = container.signCleanEngine.cleanDocument(src, staged, rmMeta, rmXmp, rmAnns, rmAttachments, rmJs)
                            host?.stageAndPresent(
                                toolId = toolId.name,
                                toolTitle = toolId.title,
                                summary = "Cleaned ${actions.size} hidden metadata/data categories into a fresh copy.",
                                stagedFiles = listOf(staged),
                                originalFile = src,
                                sourceDocId = doc.id,
                                suggestedBaseName = "${src.nameWithoutExtension}_cleaned",
                                extension = "pdf",
                                isDestructive = true,
                                reportLines = actions
                            )
                        }.onFailure { Toast.makeText(context, it.message ?: "Cleanup failed", Toast.LENGTH_LONG).show() }
                        isProcessing = false
                    }
                },
                enabled = selectedDoc != null && !isProcessing,
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("cleanup_execute_btn")
            ) { Text("Review & Clean Selected Items") }
        }
    }
}

@Composable
fun ExtractImagesToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var images by remember { mutableStateOf<List<EmbeddedImageInfo>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var format by remember { mutableStateOf(ImageExportFormat.PNG) }
    var isScanning by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isScanning = true
                    runCatching {
                        val previewDir = File(container.workspaceRepo.tempDir, "img_preview_${System.currentTimeMillis()}")
                        container.signCleanEngine.inspectEmbeddedImages(File(doc.filePath), previewDir)
                    }.onSuccess { found ->
                        images = found
                        selectedIds = found.map { it.id }.toSet()
                        if (found.isEmpty()) Toast.makeText(context, "No embedded raster images found in this PDF.", Toast.LENGTH_SHORT).show()
                    }.onFailure { Toast.makeText(context, it.message ?: "Scan failed", Toast.LENGTH_LONG).show() }
                    isScanning = false
                }
            },
            enabled = selectedDoc != null && !isScanning,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("extract_imgs_scan_btn")
        ) { Text(if (isScanning) "Scanning Embedded XObjects…" else "Inspect Embedded Images") }

        if (images.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ImageExportFormat.entries.forEach { f ->
                    FilterChip(selected = format == f, onClick = { format = f }, label = { Text(f.ext.uppercase()) })
                }
            }
            images.forEach { img ->
                val bmp = remember(img.previewPath) { BitmapFactory.decodeFile(img.previewPath) }
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Checkbox(
                            checked = img.id in selectedIds,
                            onCheckedChange = { ch -> selectedIds = if (ch) selectedIds + img.id else selectedIds - img.id }
                        )
                        bmp?.let {
                            Image(bitmap = it.asImageBitmap(), contentDescription = img.name, contentScale = ContentScale.Crop, modifier = Modifier.size(56.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(img.name, style = MaterialTheme.typography.titleSmall)
                            Text("${img.width}×${img.height} px · ${img.colorSpace}", style = MonoLabelStyle)
                        }
                    }
                }
            }
            Button(
                onClick = {
                    val doc = selectedDoc ?: return@Button
                    scope.launch {
                        val chosen = images.filter { it.id in selectedIds }
                        val base = doc.name.substringBeforeLast('.')
                        val outDir = File(container.sessionManager.stagedTempDir, "${base}_images_${System.currentTimeMillis()}").apply { mkdirs() }
                        val staged = container.signCleanEngine.exportSelectedImages(chosen, outDir, base, format)
                        if (staged.isNotEmpty()) {
                            host?.stageAndPresent(
                                toolId = PdfToolId.EXTRACT_IMAGES.name,
                                toolTitle = "Extract Images",
                                summary = "Extracted ${staged.size} embedded image(s) as ${format.ext.uppercase()}.",
                                stagedFiles = staged,
                                originalFile = File(doc.filePath),
                                sourceDocId = doc.id,
                                suggestedBaseName = "${base}_img",
                                extension = format.ext,
                                destinationKind = OutputDestinationKind.MEDIA
                            )
                        }
                    }
                },
                enabled = selectedIds.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("extract_imgs_export_btn")
            ) { Text("Review & Export ${selectedIds.size} Image(s)") }
        }
    }
}
