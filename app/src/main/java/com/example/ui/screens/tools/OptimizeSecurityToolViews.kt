package com.example.ui.screens.tools

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.*
import com.example.domain.model.*
import com.example.engine.PdfValidationAndIo
import com.example.ui.components.*
import com.example.ui.theme.DangerCrimson
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.theme.WarningAmber
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun CompressPdfToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())
    val saved = profiles.pdfCompress

    var level by remember(saved.level) {
        mutableStateOf(CompressionLevel.entries.firstOrNull { it.name == saved.level } ?: CompressionLevel.MEDIUM)
    }
    var customQuality by remember(saved.jpegQuality) { mutableFloatStateOf(saved.jpegQuality.toFloat()) }
    var customDpi by remember(saved.maxImageDpi) { mutableFloatStateOf(saved.maxImageDpi.toFloat()) }
    var stripMeta by remember(saved.stripMetadata) { mutableStateOf(saved.stripMetadata) }
    var isRunning by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (selectedDoc?.isSigned == true) SignedDocumentWarningBanner()

        StudioTonalPanel {
            Text("Compression Level", style = MaterialTheme.typography.titleSmall)
            CompressionLevel.entries.forEach { lvl ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { level = lvl },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = level == lvl, onClick = { level = lvl })
                    Column {
                        Text(lvl.label, style = MaterialTheme.typography.titleSmall)
                        Text(lvl.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (level == CompressionLevel.CUSTOM) {
                Text("JPEG Quality: ${customQuality.toInt()}% · Max Image DPI: ${customDpi.toInt()}", style = MonoLabelStyle)
                Slider(value = customQuality, onValueChange = { customQuality = it }, valueRange = 25f..92f)
                Slider(value = customDpi, onValueChange = { customDpi = it }, valueRange = 80f..240f)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = stripMeta, onCheckedChange = { stripMeta = it })
                Text("Remove redundant XMP metadata stream", style = MaterialTheme.typography.bodySmall)
            }
        }

        if (isRunning) StudioProcessingBanner("Optimizing PDF locally…", progress = progress)

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isRunning = true
                    progress = 0f
                    runCatching {
                        container.toolProfileStore.update(ToolProfileKeys.PDF_COMPRESS) {
                            it.copy(
                                pdfCompress = PdfCompressProfile(
                                    level = level.name,
                                    jpegQuality = customQuality.toInt(),
                                    maxImageDpi = customDpi.toInt(),
                                    stripMetadata = stripMeta
                                )
                            )
                        }
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_compressed", "pdf")
                        val rep = container.optSecEngine.compressPdf(src, staged, level, customQuality.toInt(), customDpi.toInt(), stripMeta) { progress = it }
                        val deltaLabel = if (rep.savedBytes > 0) {
                            "Saved ${PdfValidationAndIo.formatBytes(rep.savedBytes)} (${"%.1f".format(rep.reductionPercent)}% reduction). ${rep.note}"
                        } else {
                            "0% reduction (document already optimal). ${rep.note}"
                        }
                        host?.stageAndPresent(
                            toolId = PdfToolId.COMPRESS_PDF.name,
                            toolTitle = "Compress PDF",
                            summary = deltaLabel,
                            stagedFiles = listOf(staged),
                            originalFile = src,
                            sourceDocId = doc.id,
                            suggestedBaseName = "${src.nameWithoutExtension}_compressed",
                            extension = "pdf",
                            isDestructive = true
                        )
                    }.onFailure { Toast.makeText(context, it.message ?: "Compression failed", Toast.LENGTH_LONG).show() }
                    isRunning = false
                }
            },
            enabled = selectedDoc != null && !isRunning,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("compress_execute_btn")
        ) { Text(if (isRunning) "Optimizing…" else "Review & Compress PDF") }
    }
}

@Composable
fun FlattenPdfToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var flattenForms by remember { mutableStateOf(true) }
    var flattenAnns by remember { mutableStateOf(true) }
    var rasterizeAll by remember { mutableStateOf(false) }
    var isRunning by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = WarningAmber.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                "Flattening converts interactive form fields, comments, and markup into static non-editable content in a new copy while keeping your original untouched.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }

        StudioTonalPanel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = flattenForms, onCheckedChange = { flattenForms = it })
                Text("Flatten AcroForm interactive fields")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = flattenAnns, onCheckedChange = { flattenAnns = it })
                Text("Remove interactive annotation popups/markup")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = rasterizeAll, onCheckedChange = { rasterizeAll = it })
                Text("Full visual page raster flatten (locks all visual layers)")
            }
        }

        if (isRunning) StudioProcessingBanner("Flattening interactive layers…")

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isRunning = true
                    runCatching {
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_flattened", "pdf")
                        container.optSecEngine.flattenPdf(src, staged, flattenForms, flattenAnns, rasterizeAll)
                        host?.stageAndPresent(
                            toolId = PdfToolId.FLATTEN_PDF.name,
                            toolTitle = "Flatten PDF",
                            summary = "Interactive elements flattened cleanly into a static copy.",
                            stagedFiles = listOf(staged),
                            originalFile = src,
                            sourceDocId = doc.id,
                            suggestedBaseName = "${src.nameWithoutExtension}_flattened",
                            extension = "pdf",
                            isDestructive = true
                        )
                    }.onFailure { Toast.makeText(context, it.message ?: "Flatten failed", Toast.LENGTH_LONG).show() }
                    isRunning = false
                }
            },
            enabled = selectedDoc != null && !isRunning && (flattenForms || flattenAnns || rasterizeAll),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("flatten_execute_btn")
        ) { Text(if (isRunning) "Flattening…" else "Review & Flatten PDF") }
    }
}

@Composable
fun RepairPdfToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var isRunning by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var report by remember { mutableStateOf<RepairReport?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)) {
            Text(
                "Repair inspects header offsets, EOF trailers, and cross-reference tables, rebuilding recoverable pages into a fresh copy without touching the damaged original.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }

        if (isRunning) StudioProcessingBanner("Diagnosing & salvaging pages…", progress = progress)

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isRunning = true
                    progress = 0f
                    runCatching {
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_repaired", "pdf")
                        val rep = container.optSecEngine.repairPdf(src, staged) { progress = it }
                        report = rep
                        if (rep.outputPath != null && File(rep.outputPath).exists()) {
                            host?.stageAndPresent(
                                toolId = PdfToolId.REPAIR_PDF.name,
                                toolTitle = "Repair PDF",
                                summary = "${rep.summary} (${rep.recoveredPages}/${rep.totalPagesDetected} pages via ${rep.methodUsed})",
                                stagedFiles = listOf(File(rep.outputPath)),
                                originalFile = src,
                                sourceDocId = doc.id,
                                suggestedBaseName = "${src.nameWithoutExtension}_repaired",
                                extension = "pdf",
                                reportLines = rep.structuralIssuesFound
                            )
                        }
                    }.onFailure { Toast.makeText(context, it.message ?: "Repair failed", Toast.LENGTH_LONG).show() }
                    isRunning = false
                }
            },
            enabled = selectedDoc != null && !isRunning,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("repair_execute_btn")
        ) { Text(if (isRunning) "Diagnosing & Salvaging…" else "Inspect & Repair PDF") }

        report?.let { rep ->
            StudioTonalPanel {
                Text("Recovery Diagnostics Report", style = MaterialTheme.typography.titleSmall)
                Text("Method: ${rep.methodUsed} · Recovered: ${rep.recoveredPages}/${rep.totalPagesDetected} page(s)", style = MonoLabelStyle)
                if (rep.unrecoverablePages.isNotEmpty()) {
                    Text("Unrecoverable pages: ${rep.unrecoverablePages.joinToString()}", style = MonoLabelStyle, color = DangerCrimson)
                }
                Text(rep.summary, style = MaterialTheme.typography.bodySmall)
                rep.structuralIssuesFound.forEach { issue -> Text("• $issue", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
fun ProtectPdfToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var openPwd by remember { mutableStateOf("") }
    var confirmPwd by remember { mutableStateOf("") }
    var ownerPwd by remember { mutableStateOf("") }
    var allowPrint by remember { mutableStateOf(true) }
    var allowCopy by remember { mutableStateOf(false) }
    var allowModify by remember { mutableStateOf(false) }
    var allowAnnotate by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isProcessing by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)) {
            Text(
                "Opening Password encrypts the PDF with AES-128 so nobody can view it without the password. Passwords are NEVER stored or cached in reusable tool profiles.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }

        StudioTonalPanel {
            OutlinedTextField(
                value = openPwd,
                onValueChange = { openPwd = it; errorMsg = null },
                label = { Text("Opening Password (User)") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = confirmPwd,
                onValueChange = { confirmPwd = it; errorMsg = null },
                label = { Text("Confirm Opening Password") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = ownerPwd,
                onValueChange = { ownerPwd = it },
                label = { Text("Permissions Owner Password (optional)") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Text("Allowed Permissions", style = MaterialTheme.typography.titleSmall)
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(allowPrint, { allowPrint = it }); Text("Allow Printing") }
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(allowCopy, { allowCopy = it }); Text("Allow Text/Image Copying") }
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(allowModify, { allowModify = it }); Text("Allow Editing & Assembly") }
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(allowAnnotate, { allowAnnotate = it }); Text("Allow Form Filling & Annotations") }
            errorMsg?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }

        if (isProcessing) StudioProcessingBanner("Encrypting PDF with AES-128…")

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                if (openPwd != confirmPwd) {
                    errorMsg = "Opening password and confirmation do not match."
                    return@Button
                }
                val pwdSnapshot = openPwd
                val ownerSnapshot = ownerPwd
                scope.launch {
                    isProcessing = true
                    runCatching {
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_protected", "pdf")
                        container.optSecEngine.protectPdf(src, staged, pwdSnapshot, ownerSnapshot, allowPrint, allowCopy, allowModify, allowAnnotate)
                        openPwd = ""; confirmPwd = ""; ownerPwd = ""
                        host?.stageAndPresent(
                            toolId = PdfToolId.PROTECT_PDF.name,
                            toolTitle = "Protect PDF",
                            summary = "Verified AES-128 encryption and password enforcement on the new copy.",
                            stagedFiles = listOf(staged),
                            originalFile = src,
                            sourceDocId = doc.id,
                            suggestedBaseName = "${src.nameWithoutExtension}_protected",
                            extension = "pdf",
                            previewPassword = pwdSnapshot.ifEmpty { ownerSnapshot }
                        )
                    }.onFailure { errorMsg = it.message ?: "Protection failed" }
                    isProcessing = false
                }
            },
            enabled = selectedDoc != null && !isProcessing && (openPwd.isNotEmpty() || ownerPwd.isNotEmpty()),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("protect_execute_btn")
        ) { Text("Review & Encrypt Protected PDF") }
    }
}

@Composable
fun UnlockPdfToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var password by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isProcessing by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)) {
            Text(
                "Authorized Decryption Only: Enter the valid password to remove encryption into a new unprotected copy. Passwords are never cached.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }

        OutlinedTextField(
            value = password,
            onValueChange = { password = it; errorMsg = null },
            label = { Text("Authorized Document Password") },
            visualTransformation = PasswordVisualTransformation(),
            isError = errorMsg != null,
            supportingText = errorMsg?.let { { Text(it) } },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        if (isProcessing) StudioProcessingBanner("Decrypting & validating copy…")

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                val pwdSnapshot = password
                scope.launch {
                    isProcessing = true
                    runCatching {
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_unlocked", "pdf")
                        container.optSecEngine.unlockPdf(src, staged, pwdSnapshot)
                        password = ""
                        host?.stageAndPresent(
                            toolId = PdfToolId.UNLOCK_PDF.name,
                            toolTitle = "Unlock PDF",
                            summary = "Decrypted PDF into a fresh unprotected copy; original remains encrypted.",
                            stagedFiles = listOf(staged),
                            originalFile = src,
                            sourceDocId = doc.id,
                            suggestedBaseName = "${src.nameWithoutExtension}_unlocked",
                            extension = "pdf"
                        )
                    }.onFailure { errorMsg = it.message ?: "Unlock failed" }
                    isProcessing = false
                }
            },
            enabled = selectedDoc != null && !isProcessing && password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("unlock_execute_btn")
        ) { Text("Review & Unlock PDF") }
    }
}

@Composable
fun VerifySignaturesToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reports by remember { mutableStateOf<List<DigitalSignatureReport>?>(null) }
    var isChecking by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)) {
            Text(
                "Cryptographic Signature Verification inspects embedded PKCS#7/CMS digital signatures, ByteRange tamper integrity, and X.509 certificates against your device trust store.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isChecking = true
                    runCatching { container.optSecEngine.verifySignatures(File(doc.filePath)) }
                        .onSuccess { reports = it }
                        .onFailure { Toast.makeText(context, it.message ?: "Verification failed", Toast.LENGTH_LONG).show() }
                    isChecking = false
                }
            },
            enabled = selectedDoc != null && !isChecking,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("verify_sig_run_btn")
        ) { Text(if (isChecking) "Inspecting Certificates…" else "Verify Digital Signatures") }

        reports?.let { list ->
            if (list.isEmpty()) {
                StudioTonalPanel {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("No cryptographic digital signatures were found in this PDF.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            } else {
                list.forEach { rep ->
                    val statusColor = when (rep.trustStatus) {
                        SignatureTrustStatus.VALID_TRUSTED -> VerifiedEmerald
                        SignatureTrustStatus.VALID_UNTRUSTED, SignatureTrustStatus.UNVERIFIABLE -> WarningAmber
                        SignatureTrustStatus.EXPIRED, SignatureTrustStatus.INVALID_TAMPERED -> DangerCrimson
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = statusColor.copy(alpha = 0.09f),
                        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(rep.trustStatus.label, style = MaterialTheme.typography.titleMedium, color = statusColor)
                            Text("Field: ${rep.fieldName} · Signer: ${rep.signerName}", style = MaterialTheme.typography.titleSmall)
                            Text("Organization: ${rep.organization}", style = MaterialTheme.typography.bodySmall)
                            Text("Signed At: ${rep.signingTime}", style = MonoLabelStyle)
                            Text("Content Intact: ${if (rep.contentIntact) "YES" else "NO"} · Whole File Covered: ${if (rep.coversWholeDocument) "YES" else "NO"}", style = MonoLabelStyle)
                            Text("Certificate Valid: ${rep.validFrom} → ${rep.validUntil}", style = MaterialTheme.typography.bodySmall)
                            Text("Issuer: ${rep.certificateIssuer}", style = MaterialTheme.typography.bodySmall)
                            Text("Trusted by AndroidCAStore: ${if (rep.isTrustedByDeviceCa) "Yes" else "No (Self-Signed / Unrecognized CA)"}", style = MaterialTheme.typography.bodySmall)
                            rep.notes.forEach { n -> Text("• $n", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }
    }
}
