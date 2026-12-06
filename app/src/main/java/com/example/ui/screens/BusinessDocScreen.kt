package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.BusinessDocumentEntity
import com.example.data.local.SavedProfileEntity
import com.example.domain.model.*
import com.example.ui.components.SignatureDrawPad
import com.example.ui.components.ToolResultActionCard
import com.example.ui.components.UniversalOutputReviewDialog
import com.example.ui.components.renderSignatureStrokesToPng
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BusinessDocScreen(
    docTypeArg: String,
    draftId: Long,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val json = remember { Json { ignoreUnknownKeys = true } }
    val docType = remember(docTypeArg) {
        BusinessDocType.entries.firstOrNull { it.name == docTypeArg } ?: BusinessDocType.INVOICE
    }

    val savedDrafts by container.workspaceRepo.observeBusinessDocs(docType.name).collectAsStateWithLifecycle(emptyList())
    val businessProfiles by container.workspaceRepo.observeProfiles("BUSINESS").collectAsStateWithLifecycle(emptyList())
    val customerProfiles by container.workspaceRepo.observeProfiles("CUSTOMER").collectAsStateWithLifecycle(emptyList())

    val today = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) }
    var activeDraftId by remember { mutableLongStateOf(draftId.coerceAtLeast(0L)) }
    var data by remember(docType) {
        mutableStateOf(
            BusinessDocumentData(
                docType = docType,
                documentNumber = "${docType.numberPrefix}${(1001..9999).random()}",
                issueDate = today,
                secondaryDate = today
            )
        )
    }

    var showDraftsDialog by remember { mutableStateOf(false) }
    var showSignatureDialog by remember { mutableStateOf(false) }
    var sigStrokes by remember { mutableStateOf<List<List<Offset>>>(emptyList()) }
    var generatedPdf by remember { mutableStateOf<File?>(null) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }
    var isExporting by remember { mutableStateOf(false) }

    LaunchedEffect(draftId) {
        if (draftId > 0) {
            container.workspaceRepo.getBusinessDoc(draftId)?.let { entity ->
                runCatching { json.decodeFromString<BusinessDocumentData>(entity.jsonPayload) }
                    .onSuccess { loaded ->
                        data = loaded
                        activeDraftId = entity.id
                    }
            }
        }
    }

    val logoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val logoFile = container.workspaceRepo.copyUriToTemp(uri, "png")
                val persisted = File(container.workspaceRepo.signaturesDir, "logo_${System.currentTimeMillis()}.png")
                logoFile.copyTo(persisted, overwrite = true)
                data = data.copy(logoPath = persisted.absolutePath)
            }
        }
    }

    fun persistDraft(pdfPath: String? = null) {
        scope.launch {
            val entity = BusinessDocumentEntity(
                id = activeDraftId,
                docType = docType.name,
                documentNumber = data.documentNumber,
                customerName = data.customerName.ifBlank { "Unnamed Client" },
                totalFormatted = data.formatMoney(data.grandTotal()),
                jsonPayload = json.encodeToString(data),
                exportedPdfPath = pdfPath,
                updatedAt = System.currentTimeMillis()
            )
            activeDraftId = container.workspaceRepo.saveBusinessDoc(entity)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("business_back_btn")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text("${docType.title} Studio", style = MaterialTheme.typography.titleLarge)
                        Text("${savedDrafts.size} saved local draft(s)", style = MonoLabelStyle)
                    }
                },
                actions = {
                    TextButton(onClick = { showDraftsDialog = true }) { Text("Drafts (${savedDrafts.size})") }
                    Button(
                        onClick = {
                            scope.launch {
                                isExporting = true
                                runCatching {
                                    val baseName = "${docType.title}_${data.documentNumber}"
                                    val staged = container.sessionManager.createStagedFile(baseName, "pdf")
                                    container.convertCompareBusinessEngine.generateBusinessDocumentPdf(data, staged)
                                    persistDraft()
                                    val validation = container.outputValidator.validateOutput(staged)
                                    StagedOutputResult(
                                        toolId = docType.name,
                                        toolTitle = "${docType.title} Studio",
                                        summary = "${docType.title} #${data.documentNumber} · Total ${data.formatMoney(data.grandTotal())}",
                                        stagedFiles = listOf(staged),
                                        primaryFile = staged,
                                        suggestedBaseName = baseName,
                                        extension = "pdf",
                                        mimeType = "application/pdf",
                                        validation = validation
                                    )
                                }.onSuccess { staged ->
                                    pendingReview = staged
                                }.onFailure {
                                    Toast.makeText(context, it.message ?: "PDF export failed", Toast.LENGTH_LONG).show()
                                }
                                isExporting = false
                            }
                        },
                        enabled = !isExporting,
                        modifier = Modifier.padding(end = 8.dp).testTag("business_export_pdf_btn")
                    ) { Text(if (isExporting) "Building…" else "Review PDF") }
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
            generatedPdf?.let { pdf ->
                ToolResultActionCard(
                    title = "${docType.title} PDF Ready",
                    summary = "Saved editable draft locally and validated generated PDF.",
                    outputFile = pdf,
                    workspaceRepo = container.workspaceRepo,
                    onOpenInReader = onOpenReader
                )
            }

            // Template & Currency Selector
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Template & Document Header", style = MaterialTheme.typography.titleMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(BusinessTemplateStyle.entries) { style ->
                            FilterChip(
                                selected = data.template == style,
                                onClick = { data = data.copy(template = style) },
                                label = { Text(style.label) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = data.documentNumber,
                            onValueChange = { data = data.copy(documentNumber = it) },
                            label = { Text("${docType.title} #") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = data.currencySymbol,
                            onValueChange = { data = data.copy(currencySymbol = it.take(3)) },
                            label = { Text("Symbol") },
                            modifier = Modifier.width(86.dp),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = data.currencyCode,
                            onValueChange = { data = data.copy(currencyCode = it.uppercase().take(4)) },
                            label = { Text("Code") },
                            modifier = Modifier.width(90.dp),
                            singleLine = true
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = data.issueDate,
                            onValueChange = { data = data.copy(issueDate = it) },
                            label = { Text("Issue Date") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        if (docType != BusinessDocType.RECEIPT) {
                            OutlinedTextField(
                                value = data.secondaryDate,
                                onValueChange = { data = data.copy(secondaryDate = it) },
                                label = { Text(if (docType == BusinessDocType.INVOICE) "Due Date" else "Expiry Date") },
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                        } else {
                            OutlinedTextField(
                                value = data.paymentMethod,
                                onValueChange = { data = data.copy(paymentMethod = it) },
                                label = { Text("Payment Method") },
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                        }
                    }
                }
            }

            // Business Details + Reusable Profiles + Logo
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Your Business Info", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = {
                                logoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }) { Text(if (data.logoPath != null) "Logo ✓" else "+ Logo") }
                            TextButton(onClick = {
                                if (data.businessName.isNotBlank()) {
                                    scope.launch {
                                        container.workspaceRepo.saveProfile(
                                            SavedProfileEntity(
                                                role = "BUSINESS",
                                                name = data.businessName,
                                                address = data.businessAddress,
                                                email = data.businessEmail,
                                                phone = data.businessPhone,
                                                taxId = data.businessTaxId,
                                                logoPath = data.logoPath
                                            )
                                        )
                                        Toast.makeText(context, "Saved business profile locally", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) { Text("Save Profile") }
                        }
                    }
                    if (businessProfiles.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(businessProfiles, key = { it.id }) { prof ->
                                AssistChip(
                                    onClick = {
                                        data = data.copy(
                                            businessName = prof.name,
                                            businessAddress = prof.address,
                                            businessEmail = prof.email,
                                            businessPhone = prof.phone,
                                            businessTaxId = prof.taxId,
                                            logoPath = prof.logoPath ?: data.logoPath
                                        )
                                    },
                                    label = { Text(prof.name) }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = data.businessName,
                        onValueChange = { data = data.copy(businessName = it) },
                        label = { Text("Business Name") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = data.businessAddress,
                        onValueChange = { data = data.copy(businessAddress = it) },
                        label = { Text("Address") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = data.businessEmail,
                            onValueChange = { data = data.copy(businessEmail = it) },
                            label = { Text("Email") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = data.businessPhone,
                            onValueChange = { data = data.copy(businessPhone = it) },
                            label = { Text("Phone / Tax ID") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                    }
                }
            }

            // Customer Info + Reusable Clients
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Customer Details", style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = {
                            if (data.customerName.isNotBlank()) {
                                scope.launch {
                                    container.workspaceRepo.saveProfile(
                                        SavedProfileEntity(
                                            role = "CUSTOMER",
                                            name = data.customerName,
                                            address = data.customerAddress,
                                            email = data.customerEmail,
                                            phone = data.customerPhone
                                        )
                                    )
                                    Toast.makeText(context, "Saved customer locally", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }) { Text("Save Customer") }
                    }
                    if (customerProfiles.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(customerProfiles, key = { it.id }) { prof ->
                                AssistChip(
                                    onClick = {
                                        data = data.copy(
                                            customerName = prof.name,
                                            customerAddress = prof.address,
                                            customerEmail = prof.email,
                                            customerPhone = prof.phone
                                        )
                                    },
                                    label = { Text(prof.name) }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = data.customerName,
                        onValueChange = { data = data.copy(customerName = it) },
                        label = { Text("Customer / Company Name") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = data.customerAddress,
                        onValueChange = { data = data.copy(customerAddress = it) },
                        label = { Text("Customer Address") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = data.customerEmail,
                        onValueChange = { data = data.copy(customerEmail = it) },
                        label = { Text("Customer Email") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }

            // Line Items & Accurate BigDecimal Totals
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Line Items (${data.items.size})", style = MaterialTheme.typography.titleMedium)
                        FilledTonalButton(
                            onClick = {
                                data = data.copy(
                                    items = data.items + BusinessLineItem(id = "item_${System.nanoTime()}", description = "", quantity = "1", unitPrice = "0.00")
                                )
                            },
                            modifier = Modifier.testTag("business_add_line_btn")
                        ) { Text("+ Add Item") }
                    }

                    data.items.forEachIndexed { idx, item ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = item.description,
                                        onValueChange = { v ->
                                            data = data.copy(items = data.items.mapIndexed { i, it -> if (i == idx) it.copy(description = v) else it })
                                        },
                                        label = { Text("Description") },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                    if (data.items.size > 1) {
                                        IconButton(onClick = {
                                            data = data.copy(items = data.items.filterIndexed { i, _ -> i != idx })
                                        }) { Icon(Icons.Outlined.DeleteOutline, "Remove item") }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = item.quantity,
                                        onValueChange = { v ->
                                            data = data.copy(items = data.items.mapIndexed { i, it -> if (i == idx) it.copy(quantity = v) else it })
                                        },
                                        label = { Text("Qty") },
                                        modifier = Modifier.weight(0.7f),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = item.unitPrice,
                                        onValueChange = { v ->
                                            data = data.copy(items = data.items.mapIndexed { i, it -> if (i == idx) it.copy(unitPrice = v) else it })
                                        },
                                        label = { Text("Unit Price") },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                    Text(
                                        text = data.formatMoney(item.lineTotal()),
                                        style = MonoLabelStyle,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = data.discountPercent,
                            onValueChange = { data = data.copy(discountPercent = it) },
                            label = { Text("Discount %") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = data.taxPercent,
                            onValueChange = { data = data.copy(taxPercent = it) },
                            label = { Text("Tax %") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                    }

                    if (docType == BusinessDocType.RECEIPT) {
                        OutlinedTextField(
                            value = data.amountPaid,
                            onValueChange = { data = data.copy(amountPaid = it) },
                            label = { Text("Amount Paid (blank = full total)") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }

                    HorizontalDivider()
                    SummaryLine("Subtotal", data.formatMoney(data.subtotal()))
                    SummaryLine("Discount", "-${data.formatMoney(data.discountAmount())}")
                    SummaryLine("Tax", data.formatMoney(data.taxAmount()))
                    SummaryLine(
                        if (docType == BusinessDocType.RECEIPT) "Total Paid" else "Grand Total",
                        data.formatMoney(if (docType == BusinessDocType.RECEIPT) data.effectiveAmountPaid() else data.grandTotal()),
                        emphasize = true
                    )
                }
            }

            // Notes, Payment Details, Terms & Receipt Acknowledgement Signature
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Notes, Terms & Acknowledgement", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = data.paymentDetails,
                        onValueChange = { data = data.copy(paymentDetails = it) },
                        label = { Text("Payment Details (Bank / UPI / Instructions)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = data.notes,
                        onValueChange = { data = data.copy(notes = it) },
                        label = { Text("Notes") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = data.terms,
                        onValueChange = { data = data.copy(terms = it) },
                        label = { Text("Terms & Conditions") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (docType == BusinessDocType.RECEIPT) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = { sigStrokes = emptyList(); showSignatureDialog = true }) {
                                Icon(Icons.Outlined.Draw, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (data.signaturePath != null) "Signature Attached ✓" else "Add Signature")
                            }
                            OutlinedTextField(
                                value = data.signedByName,
                                onValueChange = { data = data.copy(signedByName = it) },
                                label = { Text("Signed By") },
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                persistDraft()
                                Toast.makeText(context, "Saved editable local draft", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f).testTag("business_save_draft_btn")
                        ) { Text("Save Draft") }
                    }
                }
            }
        }
    }

    if (showDraftsDialog) {
        AlertDialog(
            onDismissRequest = { showDraftsDialog = false },
            title = { Text("Saved ${docType.title} Drafts") },
            text = {
                if (savedDrafts.isEmpty()) {
                    Text("No saved local drafts yet. Drafts save automatically when exporting or tapping Save Draft.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        savedDrafts.forEach { d ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    runCatching { json.decodeFromString<BusinessDocumentData>(d.jsonPayload) }
                                        .onSuccess { loaded ->
                                            data = loaded
                                            activeDraftId = d.id
                                            showDraftsDialog = false
                                        }
                                }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text("${d.documentNumber} · ${d.customerName}", style = MaterialTheme.typography.titleSmall)
                                        Text(d.totalFormatted, style = MonoLabelStyle)
                                    }
                                    IconButton(onClick = { scope.launch { container.workspaceRepo.deleteBusinessDoc(d.id) } }) {
                                        Icon(Icons.Outlined.DeleteOutline, "Delete draft")
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDraftsDialog = false }) { Text("Close") } }
        )
    }

    if (showSignatureDialog) {
        AlertDialog(
            onDismissRequest = { showSignatureDialog = false },
            title = { Text("Receipt Acknowledgement Signature") },
            text = {
                SignatureDrawPad(
                    strokes = sigStrokes,
                    inkColor = Color(0xFF16191D),
                    strokeWidth = 5f,
                    onAddStroke = { sigStrokes = sigStrokes + listOf(it) }
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (sigStrokes.isNotEmpty()) {
                        val f = File(container.workspaceRepo.signaturesDir, "receipt_sig_${System.currentTimeMillis()}.png")
                        renderSignatureStrokesToPng(sigStrokes, targetFile = f)
                        data = data.copy(signaturePath = f.absolutePath)
                    }
                    showSignatureDialog = false
                }) { Text("Attach") }
            },
            dismissButton = { TextButton(onClick = { sigStrokes = emptyList() }) { Text("Clear") } }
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
                generatedPdf = file
                persistDraft(file.absolutePath)
                pendingReview = null
                onOpenReader(file)
            }
        )
    }
}

@Composable
private fun SummaryLine(label: String, value: String, emphasize: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = if (emphasize) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
        Text(
            value,
            style = if (emphasize) MaterialTheme.typography.titleMedium else MonoLabelStyle,
            color = if (emphasize) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}
