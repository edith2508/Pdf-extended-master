package com.example.ui.screens.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.MetadataDefaultsProfile
import com.example.data.local.PdfCreateProfile
import com.example.data.local.PdfToImagesProfile
import com.example.data.local.ToolProfileKeys
import com.example.data.local.ToolProfilesSnapshot
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.ImagePageInput
import com.example.engine.PdfValidationAndIo
import com.example.ui.components.LocalToolWorkspaceHost
import com.example.ui.components.SignedDocumentWarningBanner
import com.example.ui.components.StudioProcessingBanner
import com.example.ui.components.StudioTonalPanel
import com.example.ui.components.ToolResultActionCard
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun CreateAndImageToPdfView(
    isCreateMode: Boolean,
    container: AppContainer,
    onOpenScanner: () -> Unit,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())

    var sourceMode by remember { mutableIntStateOf(0) } // 0 = Images, 1 = Text/Markdown
    var images by remember { mutableStateOf<List<ImagePageInput>>(emptyList()) }
    var docTitle by remember { mutableStateOf("") }
    var bodyText by remember { mutableStateOf("") }
    var pageSize by remember { mutableStateOf(PageSizePreset.A4) }
    var orientation by remember { mutableStateOf(PageOrientation.AUTO) }
    var marginPt by remember { mutableFloatStateOf(24f) }
    var jpegQuality by remember { mutableFloatStateOf(85f) }
    var separatePdfs by remember { mutableStateOf(false) }
    var rememberPreset by remember { mutableStateOf(true) }
    var hydrated by remember { mutableStateOf(false) }
    var isRunning by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var fallbackFiles by remember { mutableStateOf<List<File>>(emptyList()) }

    LaunchedEffect(profiles.pdfCreate) {
        if (!hydrated && ToolProfileKeys.PDF_CREATE in profiles.savedKeys) {
            val p = profiles.pdfCreate
            pageSize = PageSizePreset.entries.find { it.name == p.pageSize } ?: PageSizePreset.A4
            orientation = if (p.landscape) PageOrientation.LANDSCAPE else PageOrientation.AUTO
            marginPt = p.marginPt
            jpegQuality = p.jpegQuality.toFloat()
            hydrated = true
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(30)
    ) { uris ->
        scope.launch {
            val added = uris.mapNotNull { uri ->
                runCatching { container.workspaceRepo.copyUriToTemp(uri, "jpg") }.getOrNull()
                    ?.let { ImagePageInput(it.absolutePath) }
            }
            images = images + added
        }
    }

    val textFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val temp = container.workspaceRepo.copyUriToTemp(uri, "txt")
                    docTitle = (container.workspaceRepo.resolveDisplayName(uri) ?: "Document").substringBeforeLast('.')
                    bodyText = temp.readText().take(80_000)
                }.onFailure { Toast.makeText(context, it.message ?: "Failed to read file", Toast.LENGTH_LONG).show() }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (isCreateMode) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = sourceMode == 0, onClick = { sourceMode = 0 }, label = { Text("From Images") })
                FilterChip(selected = sourceMode == 1, onClick = { sourceMode = 1 }, label = { Text("From Text / File") })
                FilledTonalButton(onClick = onOpenScanner) {
                    Icon(Icons.Outlined.DocumentScanner, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Scan")
                }
            }
        }

        if (sourceMode == 0 || !isCreateMode) {
            StudioTonalPanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Selected Images (${images.size})", style = MaterialTheme.typography.titleSmall)
                    Button(
                        onClick = { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        modifier = Modifier.testTag("img2pdf_add_images_btn")
                    ) {
                        Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add Images")
                    }
                }

                images.forEachIndexed { idx, img ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("#${idx + 1}", style = MonoLabelStyle)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(File(img.filePath).name, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                Text("Rot: ${img.rotationDegrees}° · Crop: ${if (img.cropLeftRatio > 0f) "Trimmed" else "Full"}", style = MonoLabelStyle)
                            }
                            IconButton(onClick = {
                                images = images.mapIndexed { i, it -> if (i == idx) it.copy(rotationDegrees = (it.rotationDegrees + 90) % 360) else it }
                            }) { Icon(Icons.Outlined.RotateRight, "Rotate 90°") }
                            IconButton(onClick = {
                                images = images.mapIndexed { i, it ->
                                    if (i == idx) {
                                        val inset = if (it.cropLeftRatio > 0f) 0f else 0.08f
                                        it.copy(cropLeftRatio = inset, cropTopRatio = inset, cropRightRatio = 1f - inset, cropBottomRatio = 1f - inset)
                                    } else it
                                }
                            }) { Icon(Icons.Outlined.Crop, "Toggle 8% edge crop") }
                            if (idx > 0) {
                                IconButton(onClick = {
                                    val m = images.toMutableList()
                                    val t = m[idx]; m[idx] = m[idx - 1]; m[idx - 1] = t
                                    images = m
                                }) { Icon(Icons.Outlined.ArrowUpward, "Move up") }
                            }
                            IconButton(onClick = { images = images.filterIndexed { i, _ -> i != idx } }) {
                                Icon(Icons.Outlined.Close, "Remove")
                            }
                        }
                    }
                }
            }
        } else {
            StudioTonalPanel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Text / Document Source", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(onClick = { textFilePicker.launch(arrayOf("text/*")) }) { Text("Load .txt / .md") }
                }
                OutlinedTextField(
                    value = docTitle,
                    onValueChange = { docTitle = it },
                    label = { Text("Document Title") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = bodyText,
                    onValueChange = { bodyText = it },
                    label = { Text("Body Content") },
                    minLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        StudioTonalPanel {
            Text("Page & Layout", style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(PageSizePreset.entries) { p ->
                    FilterChip(selected = pageSize == p, onClick = { pageSize = p }, label = { Text(p.label.substringBefore(" ")) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PageOrientation.entries.forEach { o ->
                    FilterChip(selected = orientation == o, onClick = { orientation = o }, label = { Text(o.label) })
                }
            }
            Text("Margins: ${marginPt.toInt()} pt · Image Quality: ${jpegQuality.toInt()}%", style = MonoLabelStyle)
            Slider(value = marginPt, onValueChange = { marginPt = it }, valueRange = 0f..72f)
            if (sourceMode == 0 || !isCreateMode) {
                Slider(value = jpegQuality, onValueChange = { jpegQuality = it }, valueRange = 35f..100f)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = separatePdfs, onCheckedChange = { separatePdfs = it })
                    Text("Create a separate PDF for each image", style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = rememberPreset, onCheckedChange = { rememberPreset = it })
                Text("Remember page size & margins for next time", style = MaterialTheme.typography.bodySmall)
            }
        }

        if (isRunning) StudioProcessingBanner("Generating & validating PDF…", progress = progress)

        Button(
            onClick = {
                scope.launch {
                    isRunning = true
                    progress = 0f
                    runCatching {
                        if (rememberPreset) {
                            container.toolProfileStore.update(ToolProfileKeys.PDF_CREATE) { snap ->
                                snap.copy(
                                    pdfCreate = PdfCreateProfile(
                                        pageSize = pageSize.name,
                                        landscape = orientation == PageOrientation.LANDSCAPE,
                                        marginPt = marginPt,
                                        jpegQuality = jpegQuality.toInt()
                                    )
                                )
                            }
                        }
                        val safeTitle = docTitle.ifBlank { if (sourceMode == 1) "Document" else "Images_PDF" }
                        val tool = if (isCreateMode) PdfToolId.CREATE_PDF else PdfToolId.IMAGE_TO_PDF
                        if (sourceMode == 1 && isCreateMode) {
                            val staged = container.sessionManager.createStagedFile(safeTitle, "pdf")
                            container.pageEngine.textToPdf(docTitle, bodyText, staged, pageSize, marginPt.coerceAtLeast(24f))
                            listOf(staged) to tool
                        } else {
                            val outs = container.pageEngine.imagesToPdf(
                                images = images,
                                outputFilesProvider = { i ->
                                    val suffix = if (separatePdfs) "_${i + 1}" else ""
                                    container.sessionManager.createStagedFile("${safeTitle}$suffix", "pdf")
                                },
                                pageSize = pageSize,
                                orientation = orientation,
                                marginPt = marginPt,
                                jpegQuality = jpegQuality.toInt(),
                                separatePdfs = separatePdfs,
                                onProgress = { progress = it }
                            )
                            outs to tool
                        }
                    }.onSuccess { (files, tool) ->
                        val baseName = docTitle.ifBlank { if (sourceMode == 1) "Document" else "Images_PDF" }
                        if (host != null) {
                            host.stageAndPresent(
                                toolId = tool.name,
                                toolTitle = tool.title,
                                summary = "Generated ${files.size} validated PDF file(s) (${pageSize.label.substringBefore(" ")})",
                                stagedFiles = files,
                                suggestedBaseName = baseName,
                                extension = "pdf",
                                destinationKind = OutputDestinationKind.DOCUMENTS
                            )
                        } else {
                            val saved = files.map { f ->
                                val dst = container.workspaceRepo.uniqueOutputFile(baseName)
                                f.copyTo(dst, overwrite = true)
                                container.workspaceRepo.registerFileInWorkspace(dst, sourceTool = tool.name)
                                dst
                            }
                            fallbackFiles = saved
                        }
                    }.onFailure {
                        Toast.makeText(context, it.message ?: "PDF creation failed", Toast.LENGTH_LONG).show()
                    }
                    isRunning = false
                }
            },
            enabled = !isRunning && ((sourceMode == 1 && isCreateMode && bodyText.isNotBlank()) || images.isNotEmpty()),
            modifier = Modifier.fillMaxWidth().testTag("create_pdf_execute_btn")
        ) {
            Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (isRunning) "Creating PDF…" else "Generate & Review PDF")
        }

        fallbackFiles.forEach { file ->
            ToolResultActionCard(
                title = "PDF Created & Validated",
                summary = "Saved privately in your local workspace.",
                outputFile = file,
                workspaceRepo = container.workspaceRepo,
                onOpenInReader = onOpenReader
            )
        }
    }
}

@Composable
fun PdfToImageToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())

    var pageSpec by remember { mutableStateOf("all") }
    var format by remember { mutableStateOf(ImageExportFormat.PNG) }
    var dpi by remember { mutableIntStateOf(150) }
    var quality by remember { mutableFloatStateOf(90f) }
    var rememberPreset by remember { mutableStateOf(true) }
    var hydrated by remember { mutableStateOf(false) }
    var isRunning by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var fallbackFiles by remember { mutableStateOf<List<File>>(emptyList()) }

    LaunchedEffect(profiles.pdfToImages) {
        if (!hydrated && ToolProfileKeys.PDF_TO_IMAGES in profiles.savedKeys) {
            val p = profiles.pdfToImages
            format = ImageExportFormat.entries.find { it.name == p.format } ?: ImageExportFormat.PNG
            dpi = p.dpi
            quality = p.quality.toFloat()
            hydrated = true
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StudioTonalPanel {
            Text("Render & Image Export", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = pageSpec,
                onValueChange = { pageSpec = it },
                label = { Text("Pages (e.g., all, 1-3, 5)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ImageExportFormat.entries.forEach { f ->
                    FilterChip(selected = format == f, onClick = { format = f }, label = { Text(f.ext.uppercase()) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(72, 150, 200, 300).forEach { d ->
                    FilterChip(selected = dpi == d, onClick = { dpi = d }, label = { Text("$d DPI") })
                }
            }
            if (format != ImageExportFormat.PNG) {
                Text("Compression Quality: ${quality.toInt()}%", style = MonoLabelStyle)
                Slider(value = quality, onValueChange = { quality = it }, valueRange = 40f..100f)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = rememberPreset, onCheckedChange = { rememberPreset = it })
                Text("Remember format & DPI settings", style = MaterialTheme.typography.bodySmall)
            }
        }

        if (isRunning) StudioProcessingBanner("Rendering PDF pages to ${format.ext.uppercase()}…", progress = progress)

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isRunning = true
                    progress = 0f
                    runCatching {
                        if (rememberPreset) {
                            container.toolProfileStore.update(ToolProfileKeys.PDF_TO_IMAGES) { snap ->
                                snap.copy(pdfToImages = PdfToImagesProfile(format = format.name, dpi = dpi, quality = quality.toInt()))
                            }
                        }
                        val stagingDir = File(container.workspaceRepo.tempDir, "staged_pdf2img_${System.currentTimeMillis()}").apply { mkdirs() }
                        container.pageEngine.pdfToImages(File(doc.filePath), stagingDir, pageSpec, format, dpi, quality.toInt()) { progress = it }
                    }.onSuccess { files ->
                        if (host != null && files.isNotEmpty()) {
                            host.stageAndPresent(
                                toolId = PdfToolId.PDF_TO_IMAGE.name,
                                toolTitle = "PDF to Image",
                                summary = "Rendered ${files.size} ${format.ext.uppercase()} image(s) at $dpi DPI",
                                stagedFiles = files,
                                originalFile = File(doc.filePath),
                                sourceDocId = doc.id,
                                suggestedBaseName = "${File(doc.filePath).nameWithoutExtension}_page",
                                extension = format.ext,
                                destinationKind = OutputDestinationKind.EXPORTS
                            )
                        } else {
                            fallbackFiles = files
                        }
                    }.onFailure { Toast.makeText(context, it.message ?: "Export failed", Toast.LENGTH_LONG).show() }
                    isRunning = false
                }
            },
            enabled = selectedDoc != null && !isRunning,
            modifier = Modifier.fillMaxWidth().testTag("pdf2img_run_btn")
        ) {
            Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (isRunning) "Rendering Pages…" else "Render & Review Images")
        }

        fallbackFiles.take(8).forEach { imgFile ->
            ToolResultActionCard(
                title = imgFile.name,
                summary = "Exported locally at $dpi DPI (${format.label}).",
                outputFile = imgFile,
                mimeType = format.mime,
                workspaceRepo = container.workspaceRepo
            )
        }
    }
}

@Composable
fun OfficeConversionToolView(
    toolId: PdfToolId,
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current

    var pickedOfficeFile by remember { mutableStateOf<File?>(null) }
    var pickedOfficeName by remember { mutableStateOf("") }
    var useOcr by remember { mutableStateOf(true) }
    var includeImages by remember { mutableStateOf(true) }
    var pageSize by remember { mutableStateOf(PageSizePreset.A4) }
    var landscape by remember { mutableStateOf(toolId == PdfToolId.POWERPOINT_TO_PDF) }
    var slideSpec by remember { mutableStateOf("all") }
    var isRunning by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var report by remember { mutableStateOf<ConversionReport?>(null) }

    val officePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val name = container.workspaceRepo.resolveDisplayName(uri) ?: "document"
                    val ext = name.substringAfterLast('.', if (toolId == PdfToolId.POWERPOINT_TO_PDF) "pptx" else "docx")
                    val temp = container.workspaceRepo.copyUriToTemp(uri, ext)
                    pickedOfficeName = name
                    pickedOfficeFile = temp
                }.onFailure { Toast.makeText(context, it.message ?: "Cannot read file", Toast.LENGTH_LONG).show() }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (toolId != PdfToolId.PDF_TO_WORD) {
            StudioTonalPanel {
                Text(
                    if (toolId == PdfToolId.WORD_TO_PDF) "Select Word File (.docx / .doc)" else "Select PowerPoint File (.pptx)",
                    style = MaterialTheme.typography.titleSmall
                )
                Button(onClick = {
                    val mimes = if (toolId == PdfToolId.WORD_TO_PDF) {
                        arrayOf(
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            "application/msword",
                            "*/*"
                        )
                    } else {
                        arrayOf(
                            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                            "*/*"
                        )
                    }
                    officePicker.launch(mimes)
                }) {
                    Icon(Icons.Outlined.UploadFile, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Choose File from Device")
                }
                if (pickedOfficeName.isNotBlank()) {
                    Text("Selected: $pickedOfficeName", style = MonoLabelStyle)
                }
            }
        }

        StudioTonalPanel {
            Text("Conversion Options", style = MaterialTheme.typography.titleSmall)
            when (toolId) {
                PdfToolId.PDF_TO_WORD -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = useOcr, onCheckedChange = { useOcr = it })
                        Text("Run offline OCR on scanned pages", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = includeImages, onCheckedChange = { includeImages = it })
                        Text("Preserve embedded images inside DOCX", style = MaterialTheme.typography.bodySmall)
                    }
                }
                PdfToolId.WORD_TO_PDF -> {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(listOf(PageSizePreset.A4, PageSizePreset.LETTER, PageSizePreset.LEGAL)) { p ->
                            FilterChip(selected = pageSize == p, onClick = { pageSize = p }, label = { Text(p.label.substringBefore(" ")) })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = landscape, onCheckedChange = { landscape = it })
                        Text("Landscape page layout", style = MaterialTheme.typography.bodySmall)
                    }
                }
                else -> {
                    OutlinedTextField(
                        value = slideSpec,
                        onValueChange = { slideSpec = it },
                        label = { Text("Slides to convert (e.g., all, 1-5)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = landscape, onCheckedChange = { landscape = it })
                        Text("Widescreen Landscape slides", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        if (isRunning) StudioProcessingBanner("Converting locally…", progress = progress)

        Button(
            onClick = {
                scope.launch {
                    isRunning = true
                    progress = 0f
                    runCatching {
                        when (toolId) {
                            PdfToolId.PDF_TO_WORD -> {
                                val doc = selectedDoc ?: error("Select a source PDF first.")
                                val staged = container.sessionManager.createStagedFile(
                                    "${File(doc.filePath).nameWithoutExtension}_converted",
                                    "docx"
                                )
                                container.convertCompareBusinessEngine.pdfToWord(
                                    File(doc.filePath), staged, useOcr, includeImages
                                ) { progress = it }
                            }
                            PdfToolId.WORD_TO_PDF -> {
                                val src = pickedOfficeFile ?: error("Select a DOCX or DOC file first.")
                                val staged = container.sessionManager.createStagedFile(
                                    pickedOfficeName.substringBeforeLast('.'),
                                    "pdf"
                                )
                                container.convertCompareBusinessEngine.wordToPdf(
                                    src, staged, pageSize, if (landscape) PageOrientation.LANDSCAPE else PageOrientation.PORTRAIT
                                )
                            }
                            else -> {
                                val src = pickedOfficeFile ?: error("Select a PPTX presentation first.")
                                val staged = container.sessionManager.createStagedFile(
                                    pickedOfficeName.substringBeforeLast('.'),
                                    "pdf"
                                )
                                container.convertCompareBusinessEngine.powerPointToPdf(src, staged, slideSpec, landscape)
                            }
                        }
                    }.onSuccess { rep ->
                        report = rep
                        val outFile = File(rep.outputPath)
                        val ext = outFile.extension.ifBlank { "pdf" }
                        if (host != null && outFile.exists()) {
                            host.stageAndPresent(
                                toolId = toolId.name,
                                toolTitle = toolId.title,
                                summary = "Converted ${rep.pagesProcessed} page(s) locally${if (rep.warnings.isNotEmpty()) " · ${rep.warnings.size} fidelity note(s)" else ""}",
                                stagedFiles = listOf(outFile),
                                originalFile = selectedDoc?.let { File(it.filePath) } ?: pickedOfficeFile,
                                sourceDocId = selectedDoc?.id,
                                suggestedBaseName = (selectedDoc?.name ?: pickedOfficeName).substringBeforeLast('.') + "_converted",
                                extension = ext,
                                destinationKind = if (ext.equals("docx", true)) OutputDestinationKind.EXPORTS else OutputDestinationKind.DOCUMENTS,
                                reportLines = rep.warnings
                            )
                        }
                    }.onFailure { Toast.makeText(context, it.message ?: "Conversion failed", Toast.LENGTH_LONG).show() }
                    isRunning = false
                }
            },
            enabled = !isRunning && (if (toolId == PdfToolId.PDF_TO_WORD) selectedDoc != null else pickedOfficeFile != null),
            modifier = Modifier.fillMaxWidth().testTag("convert_execute_btn")
        ) {
            Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (isRunning) "Converting Locally…" else "Convert & Review Output")
        }

        report?.let { rep ->
            if (rep.warnings.isNotEmpty()) {
                StudioTonalPanel {
                    Text("Conversion Fidelity Disclosure", style = MaterialTheme.typography.titleSmall)
                    rep.warnings.forEach { w -> Text("• $w", style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (host == null) {
                val outFile = File(rep.outputPath)
                ToolResultActionCard(
                    title = "Conversion Complete",
                    summary = "Processed ${rep.pagesProcessed} page(s) completely offline.",
                    outputFile = outFile,
                    mimeType = if (outFile.extension.equals("docx", true))
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" else "application/pdf",
                    workspaceRepo = container.workspaceRepo,
                    onOpenInReader = if (outFile.extension.equals("pdf", true)) onOpenReader else null
                )
            }
        }
    }
}

@Composable
fun ExtractTextToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var pageSpec by remember { mutableStateOf("all") }
    var useOcr by remember { mutableStateOf(false) }
    var extracted by remember { mutableStateOf("") }
    var isRunning by remember { mutableStateOf(false) }
    var fallbackTxt by remember { mutableStateOf<File?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StudioTonalPanel {
            OutlinedTextField(
                value = pageSpec,
                onValueChange = { pageSpec = it },
                label = { Text("Pages (e.g., all, 1-3, 5)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = useOcr, onCheckedChange = { useOcr = it })
                Text("Force Offline OCR (for scanned / image-based PDFs)", style = MaterialTheme.typography.bodySmall)
            }
        }

        if (isRunning) StudioProcessingBanner("Extracting document text locally…")

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isRunning = true
                    runCatching {
                        val file = File(doc.filePath)
                        if (useOcr) {
                            val ocrPages = container.scannerOcrEngine.ocrPdfPages(file, pageSpec)
                            ocrPages.joinToString("\n\n") { "--- Page ${it.pageIndex + 1} (${it.qualityLabel}) ---\n${it.extractedText}" }
                        } else {
                            val map = container.editFormEngine.extractText(file, pageSpec)
                            map.entries.joinToString("\n\n") { (p, txt) -> "--- Page ${p + 1} ---\n$txt" }
                        }
                    }.onSuccess { txt -> extracted = txt }
                        .onFailure { Toast.makeText(context, it.message ?: "Extraction failed", Toast.LENGTH_LONG).show() }
                    isRunning = false
                }
            },
            enabled = selectedDoc != null && !isRunning,
            modifier = Modifier.fillMaxWidth().testTag("extract_text_run_btn")
        ) { Text(if (isRunning) "Extracting…" else "Extract Text") }

        if (extracted.isNotBlank()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Extracted PDF Text", extracted))
                    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                }) { Text("Copy Text") }
                Button(onClick = {
                    scope.launch {
                        val base = selectedDoc?.name?.substringBeforeLast('.') ?: "Extracted"
                        val staged = container.sessionManager.createStagedFile("${base}_text", "txt")
                        staged.writeText(extracted)
                        if (host != null) {
                            host.stageAndPresent(
                                toolId = PdfToolId.EXTRACT_TEXT.name,
                                toolTitle = "Extract Text",
                                summary = "Extracted ${extracted.length} characters from ${selectedDoc?.name ?: "PDF"}",
                                stagedFiles = listOf(staged),
                                originalFile = selectedDoc?.let { File(it.filePath) },
                                sourceDocId = selectedDoc?.id,
                                suggestedBaseName = "${base}_text",
                                extension = "txt",
                                destinationKind = OutputDestinationKind.EXPORTS
                            )
                        } else {
                            fallbackTxt = staged
                        }
                    }
                }) { Text("Review & Export .TXT") }
            }
            StudioTonalPanel {
                SelectionContainer {
                    Text(extracted.take(8000), style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        fallbackTxt?.let { f ->
            ToolResultActionCard(
                title = "Plain Text Saved",
                summary = "Exported extracted text locally.",
                outputFile = f,
                mimeType = "text/plain",
                workspaceRepo = container.workspaceRepo
            )
        }
    }
}

@Composable
fun DocumentInfoToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())

    var info by remember { mutableStateOf<PdfDocumentMetadata?>(null) }
    var title by remember { mutableStateOf("") }
    var author by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf("") }
    var keywords by remember { mutableStateOf("") }
    var creator by remember { mutableStateOf("") }
    var rememberAuthorDefaults by remember { mutableStateOf(true) }
    var fallbackPdf by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(selectedDoc?.filePath) {
        val doc = selectedDoc ?: return@LaunchedEffect
        runCatching { container.editFormEngine.readDocumentInfo(File(doc.filePath)) }
            .onSuccess { m ->
                info = m
                title = m.title
                author = m.author.ifBlank { profiles.metadataDefaults.defaultAuthor }
                subject = m.subject
                keywords = m.keywords.ifBlank { profiles.metadataDefaults.defaultKeywords }
                creator = m.creator.ifBlank { profiles.metadataDefaults.defaultCreator }
            }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        info?.let { m ->
            if (m.hasDigitalSignatures) SignedDocumentWarningBanner()

            StudioTonalPanel {
                Text("Technical Properties", style = MaterialTheme.typography.titleSmall)
                Text("PDF Version: ${m.pdfVersion}", style = MonoLabelStyle)
                Text("Pages: ${m.pageCount} · Size: ${PdfValidationAndIo.formatBytes(m.fileSizeBytes)}", style = MonoLabelStyle)
                Text("Dimensions: ${m.pageWidthPt.toInt()}×${m.pageHeightPt.toInt()} pt (${(m.pageWidthPt * 0.3528f).toInt()}×${(m.pageHeightPt * 0.3528f).toInt()} mm)", style = MonoLabelStyle)
                Text("Producer: ${m.producer.ifBlank { "—" }}", style = MaterialTheme.typography.bodySmall)
                Text("Created: ${m.creationDate} · Modified: ${m.modificationDate}", style = MaterialTheme.typography.bodySmall)
                Text("Encrypted: ${if (m.isEncrypted) "Yes" else "No"} · Digital Signatures: ${m.signatureCount}", style = MaterialTheme.typography.bodySmall)
                Text("Form Fields: ${m.formFieldCount} · Annotations: ${m.annotationCount} · Attachments: ${m.attachmentNames.size}", style = MaterialTheme.typography.bodySmall)
            }

            StudioTonalPanel {
                Text("Edit Metadata", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(value = author, onValueChange = { author = it }, label = { Text("Author") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(value = subject, onValueChange = { subject = it }, label = { Text("Subject") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(value = keywords, onValueChange = { keywords = it }, label = { Text("Keywords") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(value = creator, onValueChange = { creator = it }, label = { Text("Creator") }, modifier = Modifier.fillMaxWidth(), singleLine = true)

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rememberAuthorDefaults, onCheckedChange = { rememberAuthorDefaults = it })
                    Text("Remember Author / Creator / Keywords as reusable defaults", style = MaterialTheme.typography.bodySmall)
                }

                Button(
                    onClick = {
                        val srcDoc = selectedDoc ?: return@Button
                        val src = File(srcDoc.filePath)
                        scope.launch {
                            runCatching {
                                if (rememberAuthorDefaults) {
                                    container.toolProfileStore.update(ToolProfileKeys.METADATA_DEFAULTS) { snap ->
                                        snap.copy(
                                            metadataDefaults = MetadataDefaultsProfile(
                                                defaultAuthor = author,
                                                defaultCreator = creator.ifBlank { "Forge Studio" },
                                                defaultKeywords = keywords
                                            )
                                        )
                                    }
                                }
                                val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_meta", "pdf")
                                container.editFormEngine.updateDocumentMetadata(src, staged, title, author, subject, keywords, creator)
                                staged
                            }.onSuccess { staged ->
                                if (host != null) {
                                    host.stageAndPresent(
                                        toolId = PdfToolId.DOCUMENT_INFO.name,
                                        toolTitle = "Document Info",
                                        summary = "Updated metadata properties on a new non-destructive copy",
                                        stagedFiles = listOf(staged),
                                        originalFile = src,
                                        sourceDocId = srcDoc.id,
                                        suggestedBaseName = "${src.nameWithoutExtension}_meta"
                                    )
                                } else {
                                    fallbackPdf = staged
                                }
                            }.onFailure { Toast.makeText(context, it.message ?: "Update failed", Toast.LENGTH_LONG).show() }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("docinfo_save_btn")
                ) {
                    Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Update & Review Copy")
                }
            }
        }

        fallbackPdf?.let { pdf ->
            ToolResultActionCard(
                title = "Metadata Updated",
                summary = "Saved safely to a new PDF copy.",
                outputFile = pdf,
                workspaceRepo = container.workspaceRepo,
                onOpenInReader = onOpenReader
            )
        }
    }
}

@Composable
fun MakeFillableToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var fields by remember { mutableStateOf<List<FormFieldSpec>>(emptyList()) }
    var newLabel by remember { mutableStateOf("") }
    var newType by remember { mutableStateOf(FormFieldType.TEXT) }
    var newPage by remember { mutableIntStateOf(0) }
    var newRequired by remember { mutableStateOf(true) }
    var newOptionsCsv by remember { mutableStateOf("") }
    var newX by remember { mutableFloatStateOf(0.14f) }
    var newY by remember { mutableFloatStateOf(0.22f) }
    var newW by remember { mutableFloatStateOf(0.50f) }
    var fallbackPdf by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(selectedDoc?.filePath) {
        val doc = selectedDoc ?: return@LaunchedEffect
        fields = runCatching { container.editFormEngine.readFormFields(File(doc.filePath)) }.getOrDefault(emptyList())
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)) {
            Text(
                "Creates real PDF AcroForm fields (Text, Checkbox, Radio, Dropdown, Date & Signature) compatible with Forge Studio and standard PDF viewers.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = {
                    val doc = selectedDoc ?: return@FilledTonalButton
                    scope.launch {
                        val detected = container.editFormEngine.suggestFormFields(File(doc.filePath), newPage)
                        if (detected.isEmpty()) {
                            Toast.makeText(context, "No automatic blank form lines detected on page ${newPage + 1}. Add fields manually below.", Toast.LENGTH_SHORT).show()
                        } else {
                            fields = fields + detected
                            Toast.makeText(context, "Auto-detected ${detected.size} likely field(s)", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                enabled = selectedDoc != null
            ) {
                Icon(Icons.Outlined.AutoFixHigh, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Auto-Detect Fields")
            }
        }

        StudioTonalPanel {
            Text("Add Functional Form Field", style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(FormFieldType.entries) { t ->
                    FilterChip(selected = newType == t, onClick = { newType = t }, label = { Text(t.label) })
                }
            }
            OutlinedTextField(value = newLabel, onValueChange = { newLabel = it }, label = { Text("Field Label / Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            if (newType == FormFieldType.DROPDOWN || newType == FormFieldType.RADIO) {
                OutlinedTextField(value = newOptionsCsv, onValueChange = { newOptionsCsv = it }, label = { Text("Options (comma-separated)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            }
            Text("Position X: ${(newX * 100).toInt()}% · Y: ${(newY * 100).toInt()}% · Width: ${(newW * 100).toInt()}%", style = MonoLabelStyle)
            Slider(value = newX, onValueChange = { newX = it }, valueRange = 0.04f..0.80f)
            Slider(value = newY, onValueChange = { newY = it }, valueRange = 0.04f..0.88f)
            Slider(value = newW, onValueChange = { newW = it }, valueRange = 0.10f..0.88f)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = newRequired, onCheckedChange = { newRequired = it })
                    Text("Required field", style = MaterialTheme.typography.bodySmall)
                }
                FilledTonalButton(onClick = {
                    val spec = FormFieldSpec(
                        id = "f_${System.nanoTime()}",
                        name = newLabel.lowercase().replace(Regex("[^a-z0-9]+"), "_").ifBlank { "field_${fields.size + 1}" },
                        label = newLabel.ifBlank { "Field ${fields.size + 1}" },
                        type = newType.name,
                        pageIndex = newPage,
                        xRatio = newX,
                        yRatio = newY,
                        widthRatio = if (newType == FormFieldType.CHECKBOX) 0.05f else newW,
                        heightRatio = if (newType == FormFieldType.SIGNATURE) 0.07f else 0.042f,
                        required = newRequired,
                        options = newOptionsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    )
                    fields = fields + spec
                    newY = (newY + 0.08f).coerceAtMost(0.86f)
                }) { Text("+ Add Field") }
            }
        }

        if (fields.isNotEmpty()) {
            StudioTonalPanel {
                Text("Form Fields Queue (${fields.size})", style = MaterialTheme.typography.titleSmall)
                fields.forEach { f ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${f.label}${if (f.required) " *" else ""}", style = MaterialTheme.typography.bodyMedium)
                            Text("${f.type} · Page ${f.pageIndex + 1} · (${(f.xRatio * 100).toInt()}%, ${(f.yRatio * 100).toInt()}%)", style = MonoLabelStyle)
                        }
                        IconButton(onClick = { fields = fields.filterNot { it.id == f.id } }) {
                            Icon(Icons.Outlined.DeleteOutline, "Remove field")
                        }
                    }
                }
            }
        }

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    runCatching {
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_fillable", "pdf")
                        container.editFormEngine.saveFillableFormPdf(src, staged, fields)
                        staged
                    }.onSuccess { staged ->
                        if (host != null) {
                            host.stageAndPresent(
                                toolId = PdfToolId.MAKE_FILLABLE.name,
                                toolTitle = "Make Fillable",
                                summary = "Embedded ${fields.size} interactive AcroForm field(s)",
                                stagedFiles = listOf(staged),
                                originalFile = File(doc.filePath),
                                sourceDocId = doc.id,
                                suggestedBaseName = "${File(doc.filePath).nameWithoutExtension}_fillable"
                            )
                        } else {
                            fallbackPdf = staged
                        }
                    }.onFailure { Toast.makeText(context, it.message ?: "Failed to save form", Toast.LENGTH_LONG).show() }
                }
            },
            enabled = selectedDoc != null && fields.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().testTag("make_fillable_save_btn")
        ) {
            Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Generate & Review Fillable PDF")
        }

        fallbackPdf?.let { f ->
            ToolResultActionCard(
                title = "Fillable PDF Saved",
                summary = "Open in Reader to test and fill interactive form fields.",
                outputFile = f,
                workspaceRepo = container.workspaceRepo,
                onOpenInReader = onOpenReader
            )
        }
    }
}
