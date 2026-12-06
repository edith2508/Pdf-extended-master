package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.AppContainer
import com.example.domain.model.OcrPageResult
import com.example.domain.model.PdfToolId
import com.example.domain.model.ScannerFilter
import com.example.domain.model.StagedOutputResult
import com.example.engine.DocumentQuad
import com.example.engine.ImagePageInput
import com.example.ui.components.OfflinePrivacyBadge
import com.example.ui.components.ToolResultActionCard
import com.example.ui.components.UniversalOutputReviewDialog
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ScannedPageDraft(
    val id: String,
    val rawFile: File,
    val processedFile: File,
    val quad: DocumentQuad = DocumentQuad(),
    val rotation: Int = 0,
    val filter: ScannerFilter = ScannerFilter.ENHANCED_COLOR,
    val brightness: Float = 0f,
    val contrast: Float = 1.0f
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScannerOcrScreen(
    autoOcr: Boolean,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraPermissionDenied by remember { mutableStateOf(false) }
    var showCameraView by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        cameraPermissionDenied = !granted
        if (granted) {
            showCameraView = true
        }
    }

    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }

    var pages by remember { mutableStateOf<List<ScannedPageDraft>>(emptyList()) }
    var activePageIndex by remember { mutableIntStateOf(0) }
    var isProcessing by remember { mutableStateOf(false) }
    var outputPdf by remember { mutableStateOf<File?>(null) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }

    // OCR Review State
    var ocrResults by remember { mutableStateOf<List<OcrPageResult>>(emptyList()) }
    var editableOcrTexts by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var showOcrReview by remember { mutableStateOf(false) }

    fun ingestRawImage(rawFile: File) {
        scope.launch {
            isProcessing = true
            runCatching {
                val bmp = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(rawFile.absolutePath) }
                val quad = if (bmp != null) {
                    val q = container.scannerOcrEngine.detectDocumentEdges(bmp)
                    bmp.recycle()
                    q
                } else DocumentQuad()
                val settings = container.settingsStore.snapshot()
                val filter = settings.scannerFilter()
                val procFile = File(container.workspaceRepo.scansDir, "scan_${System.currentTimeMillis()}.jpg")
                container.scannerOcrEngine.processScannedImage(rawFile, procFile, quad, 0, filter)
                ScannedPageDraft(
                    id = "scan_${System.nanoTime()}",
                    rawFile = rawFile,
                    processedFile = procFile,
                    quad = quad,
                    filter = filter
                )
            }.onSuccess { draft ->
                pages = pages + draft
                activePageIndex = pages.lastIndex
                showCameraView = false
            }.onFailure {
                Toast.makeText(context, it.message ?: "Scan processing failed", Toast.LENGTH_LONG).show()
            }
            isProcessing = false
        }
    }

    fun reprocessActive(transform: (ScannedPageDraft) -> ScannedPageDraft) {
        val current = pages.getOrNull(activePageIndex) ?: return
        val updated = transform(current)
        scope.launch {
            isProcessing = true
            runCatching {
                val out = File(container.workspaceRepo.scansDir, "scan_${System.currentTimeMillis()}.jpg")
                container.scannerOcrEngine.processScannedImage(
                    updated.rawFile, out, updated.quad, updated.rotation,
                    updated.filter, updated.brightness, updated.contrast
                )
                updated.copy(processedFile = out)
            }.onSuccess { done ->
                pages = pages.toMutableList().also { it[activePageIndex] = done }
            }
            isProcessing = false
        }
    }

    val photoImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris ->
        uris.forEach { uri ->
            scope.launch {
                val temp = container.workspaceRepo.copyUriToTemp(uri, "jpg")
                ingestRawImage(temp)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("scanner_back_btn")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text("Document Scanner & OCR", style = MaterialTheme.typography.titleLarge)
                        Text("${pages.size} scanned page(s) · 100% On-Device", style = MonoLabelStyle)
                    }
                },
                actions = {
                    if (pages.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = {
                                scope.launch {
                                    isProcessing = true
                                    runCatching {
                                        val results = pages.mapIndexed { idx, draft ->
                                            val bmp = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(draft.processedFile.absolutePath) }
                                                ?: error("Missing processed image")
                                            val res = container.scannerOcrEngine.recognizeBitmap(bmp, idx, draft.processedFile.absolutePath)
                                            bmp.recycle()
                                            res
                                        }
                                        results
                                    }.onSuccess { results ->
                                        ocrResults = results
                                        editableOcrTexts = results.associate { it.pageIndex to it.extractedText }
                                        showOcrReview = true
                                    }.onFailure {
                                        Toast.makeText(context, it.message ?: "OCR failed", Toast.LENGTH_LONG).show()
                                    }
                                    isProcessing = false
                                }
                            },
                            enabled = !isProcessing,
                            modifier = Modifier.padding(end = 6.dp).testTag("scanner_run_ocr_btn")
                        ) { Text("OCR") }

                        Button(
                            onClick = {
                                scope.launch {
                                    isProcessing = true
                                    runCatching {
                                        val staged = container.sessionManager.createStagedFile("Scanned_Document", "pdf")
                                        container.pageEngine.imagesToPdf(
                                            images = pages.map { ImagePageInput(it.processedFile.absolutePath) },
                                            outputFilesProvider = { staged }
                                        )
                                        val validation = container.outputValidator.validateOutput(staged)
                                        StagedOutputResult(
                                            toolId = PdfToolId.CREATE_PDF.name,
                                            toolTitle = "Document Scanner",
                                            summary = "Created ${pages.size}-page scanned PDF ready for review",
                                            stagedFiles = listOf(staged),
                                            primaryFile = staged,
                                            suggestedBaseName = "Scanned_Document",
                                            extension = "pdf",
                                            mimeType = "application/pdf",
                                            validation = validation
                                        )
                                    }.onSuccess { staged -> pendingReview = staged }
                                        .onFailure { Toast.makeText(context, it.message ?: "Export failed", Toast.LENGTH_LONG).show() }
                                    isProcessing = false
                                }
                            },
                            enabled = !isProcessing,
                            modifier = Modifier.padding(end = 8.dp).testTag("scanner_save_pdf_btn")
                        ) { Text("Review PDF") }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            OfflinePrivacyBadge()

            outputPdf?.let { pdf ->
                ToolResultActionCard(
                    title = "Scanned PDF Created",
                    summary = "Validated multi-page document ready to read, export, share, or print.",
                    outputFile = pdf,
                    workspaceRepo = container.workspaceRepo,
                    onOpenInReader = onOpenReader
                )
            }

            // Capture / Import Buttons
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        if (hasCameraPermission) {
                            showCameraView = !showCameraView
                        } else {
                            permissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
                    modifier = Modifier.weight(1f).testTag("scanner_camera_btn")
                ) {
                    Icon(Icons.Outlined.CameraAlt, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (showCameraView) "Hide Camera" else "Camera Scan")
                }
                FilledTonalButton(
                    onClick = {
                        photoImportLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier.weight(1f).testTag("scanner_import_images_btn")
                ) {
                    Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import Photos")
                }
            }

            // CameraX Live Viewfinder
            if (showCameraView && hasCameraPermission) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black)
                ) {
                    AndroidView(
                        factory = { ctx ->
                            val previewView = PreviewView(ctx)
                            val providerFuture = ProcessCameraProvider.getInstance(ctx)
                            providerFuture.addListener({
                                runCatching {
                                    val cameraProvider = providerFuture.get()
                                    val preview = Preview.Builder().build().also {
                                        it.surfaceProvider = previewView.surfaceProvider
                                    }
                                    val capture = ImageCapture.Builder()
                                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                                        .build()
                                    imageCapture = capture
                                    cameraProvider.unbindAll()
                                    cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                                }
                            }, ContextCompat.getMainExecutor(ctx))
                            previewView
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Document framing guide
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val m = 42f
                        drawRect(
                            color = Color(0xFFF26557),
                            topLeft = Offset(m, m),
                            size = androidx.compose.ui.geometry.Size(size.width - m * 2, size.height - m * 2),
                            style = Stroke(width = 4f)
                        )
                    }

                    FloatingActionButton(
                        onClick = {
                            val cap = imageCapture ?: return@FloatingActionButton
                            val rawFile = File(container.workspaceRepo.scansDir, "raw_${System.currentTimeMillis()}.jpg")
                            val opts = ImageCapture.OutputFileOptions.Builder(rawFile).build()
                            cap.takePicture(
                                opts,
                                ContextCompat.getMainExecutor(context),
                                object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                        ingestRawImage(rawFile)
                                    }

                                    override fun onError(exception: ImageCaptureException) {
                                        Toast.makeText(context, "Capture error: ${exception.message}", Toast.LENGTH_LONG).show()
                                    }
                                }
                            )
                        },
                        shape = CircleShape,
                        containerColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp)
                            .testTag("scanner_shutter_btn")
                    ) {
                        Icon(Icons.Outlined.Camera, contentDescription = "Capture page", tint = Color.White)
                    }
                }
            } else if (!hasCameraPermission && cameraPermissionDenied) {
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.errorContainer) {
                    Text(
                        "Camera permission was denied. You can grant camera access or use 'Import Photos' to scan existing images locally.",
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (isProcessing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // Active Scanned Page Workbench: Draggable 4-corner manual edge adjust + filters + brightness/contrast
            val activeDraft = pages.getOrNull(activePageIndex)
            if (activeDraft != null) {
                var editEdgesMode by remember(activeDraft.id) { mutableStateOf(false) }
                var previewBmp by remember(activeDraft.processedFile.absolutePath, editEdgesMode) { mutableStateOf<android.graphics.Bitmap?>(null) }

                LaunchedEffect(activeDraft.processedFile.absolutePath, activeDraft.rawFile.absolutePath, editEdgesMode) {
                    previewBmp = withContext(Dispatchers.IO) {
                        BitmapFactory.decodeFile(if (editEdgesMode) activeDraft.rawFile.absolutePath else activeDraft.processedFile.absolutePath)
                    }
                }

                // Multi-page filmstrip & reordering
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(pages, key = { _, p -> p.id }) { idx, item ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                if (idx == activePageIndex) 2.dp else 1.dp,
                                if (idx == activePageIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier.clickable { activePageIndex = idx }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("Page ${idx + 1}", style = MonoLabelStyle)
                                if (idx > 0) {
                                    IconButton(onClick = {
                                        val m = pages.toMutableList()
                                        val tmp = m[idx]; m[idx] = m[idx - 1]; m[idx - 1] = tmp
                                        pages = m; activePageIndex = idx - 1
                                    }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Outlined.ChevronLeft, "Move left", Modifier.size(16.dp))
                                    }
                                }
                                IconButton(onClick = {
                                    pages = pages.filterIndexed { i, _ -> i != idx }
                                    activePageIndex = activePageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                                }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Outlined.Close, "Remove page", Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                // Preview + Optional Interactive 4-Corner Perspective Quad Editor
                var quadState by remember(activeDraft.id) { mutableStateOf(activeDraft.quad) }
                var boxSize by remember { mutableStateOf(IntSize(1, 1)) }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF1A1D22))
                        .onSizeChanged { boxSize = it }
                        .pointerInput(editEdgesMode, activeDraft.id) {
                            if (!editEdgesMode) return@pointerInput
                            detectDragGestures { change, _ ->
                                change.consume()
                                val nx = (change.position.x / boxSize.width.coerceAtLeast(1)).coerceIn(0.02f, 0.98f)
                                val ny = (change.position.y / boxSize.height.coerceAtLeast(1)).coerceIn(0.02f, 0.98f)
                                val corners = listOf(quadState.topLeft, quadState.topRight, quadState.bottomRight, quadState.bottomLeft)
                                val nearest = corners.indices.minByOrNull { i ->
                                    val dx = corners[i].first - nx
                                    val dy = corners[i].second - ny
                                    dx * dx + dy * dy
                                } ?: 0
                                quadState = when (nearest) {
                                    0 -> quadState.copy(topLeft = nx to ny)
                                    1 -> quadState.copy(topRight = nx to ny)
                                    2 -> quadState.copy(bottomRight = nx to ny)
                                    else -> quadState.copy(bottomLeft = nx to ny)
                                }
                            }
                        }
                ) {
                    previewBmp?.takeIf { !it.isRecycled }?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Scanned page preview",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (editEdgesMode) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val tl = Offset(quadState.topLeft.first * size.width, quadState.topLeft.second * size.height)
                            val tr = Offset(quadState.topRight.first * size.width, quadState.topRight.second * size.height)
                            val br = Offset(quadState.bottomRight.first * size.width, quadState.bottomRight.second * size.height)
                            val bl = Offset(quadState.bottomLeft.first * size.width, quadState.bottomLeft.second * size.height)
                            val p = Path().apply {
                                moveTo(tl.x, tl.y); lineTo(tr.x, tr.y); lineTo(br.x, br.y); lineTo(bl.x, bl.y); close()
                            }
                            drawPath(p, Color(0xFFF26557), style = Stroke(width = 4f))
                            listOf(tl, tr, br, bl).forEach { pt ->
                                drawCircle(Color(0xFFF26557), radius = 16f, center = pt)
                                drawCircle(Color.White, radius = 8f, center = pt)
                            }
                        }
                    }
                }

                // Controls: Perspective Crop + Rotate + Filters + Brightness/Contrast
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = {
                        if (editEdgesMode) {
                            reprocessActive { it.copy(quad = quadState) }
                        }
                        editEdgesMode = !editEdgesMode
                    }) {
                        Icon(Icons.Outlined.CropFree, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (editEdgesMode) "Apply Perspective" else "Adjust Corners")
                    }
                    OutlinedButton(onClick = { reprocessActive { it.copy(rotation = (it.rotation + 90) % 360) } }) {
                        Icon(Icons.Outlined.RotateRight, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Rotate 90°")
                    }
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ScannerFilter.entries.size) { idx ->
                        val f = ScannerFilter.entries[idx]
                        FilterChip(
                            selected = activeDraft.filter == f,
                            onClick = { reprocessActive { it.copy(filter = f) } },
                            label = { Text(f.label) }
                        )
                    }
                }

                Text("Brightness: ${activeDraft.brightness.toInt()}  ·  Contrast: ${"%.2f".format(activeDraft.contrast)}x", style = MonoLabelStyle)
                Slider(
                    value = activeDraft.brightness,
                    onValueChange = { b -> pages = pages.toMutableList().also { it[activePageIndex] = activeDraft.copy(brightness = b) } },
                    onValueChangeFinished = { reprocessActive { it } },
                    valueRange = -45f..45f
                )
                Slider(
                    value = activeDraft.contrast,
                    onValueChange = { c -> pages = pages.toMutableList().also { it[activePageIndex] = activeDraft.copy(contrast = c) } },
                    onValueChangeFinished = { reprocessActive { it } },
                    valueRange = 0.7f..1.7f
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Outlined.DocumentScanner, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("Offline Perspective Scanner & Searchable OCR", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Capture physical pages using CameraX or import photos. Automatic edge detection, 4-corner perspective warp, B&W enhancement, and bundled ML Kit OCR all execute locally with zero cloud upload.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    // OCR Review & Searchable PDF Creation Dialog
    if (showOcrReview) {
        AlertDialog(
            onDismissRequest = { showOcrReview = false },
            title = { Text("Offline OCR Review (Latin Script)") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "On-device Latin OCR runs completely offline. Review and correct any misread characters below before creating your Searchable PDF.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    ocrResults.forEach { res ->
                        Text("Page ${res.pageIndex + 1} · ${res.qualityLabel}", style = MonoLabelStyle)
                        OutlinedTextField(
                            value = editableOcrTexts[res.pageIndex] ?: res.extractedText,
                            onValueChange = { txt -> editableOcrTexts = editableOcrTexts + (res.pageIndex to txt) },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        isProcessing = true
                        showOcrReview = false
                        runCatching {
                            val corrected = ocrResults.map { res ->
                                val edited = editableOcrTexts[res.pageIndex] ?: res.extractedText
                                if (edited != res.extractedText) res.copy(extractedText = edited, blocks = emptyList()) else res
                            }
                            val staged = container.sessionManager.createStagedFile("Searchable_Scan", "pdf")
                            container.scannerOcrEngine.createSearchablePdf(corrected, staged)
                            val validation = container.outputValidator.validateOutput(staged)
                            StagedOutputResult(
                                toolId = "OCR_SEARCHABLE_PDF",
                                toolTitle = "Searchable OCR PDF",
                                summary = "Created ${corrected.size}-page searchable OCR PDF with preserved scan appearance",
                                stagedFiles = listOf(staged),
                                primaryFile = staged,
                                suggestedBaseName = "Searchable_Scan",
                                extension = "pdf",
                                mimeType = "application/pdf",
                                validation = validation
                            )
                        }.onSuccess { staged -> pendingReview = staged }
                            .onFailure { Toast.makeText(context, it.message ?: "Searchable PDF failed", Toast.LENGTH_LONG).show() }
                        isProcessing = false
                    }
                }) { Text("Create & Review PDF") }
            },
            dismissButton = { TextButton(onClick = { showOcrReview = false }) { Text("Close") } }
        )
    }

    pendingReview?.let { staged ->
        UniversalOutputReviewDialog(
            staged = staged,
            container = container,
            onBackToEdit = {
                container.sessionManager.dismissReviewAndCleanup(staged)
                pendingReview = null
            },
            onOpenPdfReader = { file ->
                outputPdf = file
                pendingReview = null
                onOpenReader(file)
            }
        )
    }
}
