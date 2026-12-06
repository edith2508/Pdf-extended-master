package com.example.engine

import android.content.Context
import com.example.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Offline Universal Template Library store supporting built-in and user-created templates across
 * Documents, Spreadsheets, Presentations, PDF layouts, and Export presets.
 * Every template stores real, directly editable Forge Studio data models.
 */
class UniversalTemplateStore(
    private val context: Context
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val templatesDir: File
        get() = File(context.filesDir, "studio_templates").apply { mkdirs() }

    private val builtInTemplates: List<StudioTemplateRecord> by lazy { buildBuiltInTemplates() }

    private val _userTemplates = MutableStateFlow<List<StudioTemplateRecord>>(loadUserTemplatesSync())
    val userTemplates: StateFlow<List<StudioTemplateRecord>> = _userTemplates.asStateFlow()

    fun allTemplatesFor(category: TemplateCategory? = null): List<StudioTemplateRecord> {
        val combined = _userTemplates.value + builtInTemplates
        return if (category == null) combined else combined.filter { it.category == category }
    }

    private fun templateFile(id: String): File {
        val safe = id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(templatesDir, "$safe.json")
    }

    private fun backupFile(target: File): File = File(templatesDir, "${target.name}.bak")

    private fun loadUserTemplatesSync(): List<StudioTemplateRecord> {
        val files = templatesDir.listFiles { f -> f.isFile && f.extension == "json" }.orEmpty()
        val seen = mutableSetOf<String>()
        val loaded = mutableListOf<StudioTemplateRecord>()
        files.forEach { f ->
            val rec = runCatching { json.decodeFromString<StudioTemplateRecord>(f.readText()) }.getOrNull()
                ?: backupFile(f).takeIf { it.exists() }?.let { bak ->
                    runCatching { json.decodeFromString<StudioTemplateRecord>(bak.readText()) }.getOrNull()
                }
            if (rec != null && seen.add(rec.id)) {
                loaded += rec
            }
        }
        return loaded.sortedByDescending { it.updatedAt }
    }

    private fun persistAtomic(record: StudioTemplateRecord) {
        val target = templateFile(record.id)
        val tmp = File(templatesDir, "${target.name}.tmp")
        val bak = backupFile(target)
        tmp.writeText(json.encodeToString(record))
        // Validate round-trip before replacing existing template
        json.decodeFromString<StudioTemplateRecord>(tmp.readText())
        if (target.exists()) {
            if (bak.exists()) bak.delete()
            if (!target.renameTo(bak)) {
                target.copyTo(bak, overwrite = true)
            }
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        if (target.exists() && target.length() > 0 && bak.exists()) {
            bak.delete()
        }
    }

    suspend fun saveUserTemplate(
        name: String,
        category: TemplateCategory,
        description: String,
        payloadJson: String,
        tags: List<String> = emptyList()
    ): StudioTemplateRecord = withContext(Dispatchers.IO) {
        val cleanName = name.trim().ifEmpty { "Custom ${category.label} Template" }
        val record = StudioTemplateRecord(
            id = "tpl_${UUID.randomUUID().toString().take(10)}",
            name = cleanName,
            category = category,
            description = description.trim(),
            isBuiltIn = false,
            payloadJson = payloadJson,
            tags = tags,
            updatedAt = System.currentTimeMillis()
        )
        persistAtomic(record)
        _userTemplates.value = (listOf(record) + _userTemplates.value).sortedByDescending { it.updatedAt }
        record
    }

    suspend fun duplicateTemplate(
        source: StudioTemplateRecord,
        newName: String? = null
    ): StudioTemplateRecord = saveUserTemplate(
        name = newName?.trim()?.ifEmpty { null } ?: "${source.name} (Copy)",
        category = source.category,
        description = source.description,
        payloadJson = source.payloadJson,
        tags = source.tags
    )

    suspend fun renameUserTemplate(templateId: String, newName: String, newDescription: String? = null): StudioTemplateRecord? =
        withContext(Dispatchers.IO) {
            val existing = _userTemplates.value.firstOrNull { it.id == templateId && !it.isBuiltIn } ?: return@withContext null
            val updated = existing.copy(
                name = newName.trim().ifEmpty { existing.name },
                description = newDescription?.trim() ?: existing.description,
                updatedAt = System.currentTimeMillis()
            )
            persistAtomic(updated)
            _userTemplates.value = (listOf(updated) + _userTemplates.value.filterNot { it.id == templateId })
                .sortedByDescending { it.updatedAt }
            updated
        }

    suspend fun deleteUserTemplate(templateId: String): Boolean = withContext(Dispatchers.IO) {
        val existing = _userTemplates.value.firstOrNull { it.id == templateId && !it.isBuiltIn } ?: return@withContext false
        templateFile(existing.id).delete()
        _userTemplates.value = _userTemplates.value.filterNot { it.id == templateId }
        true
    }

    fun decodeDocumentTemplate(record: StudioTemplateRecord): RichDocumentModel? =
        runCatching { json.decodeFromString<RichDocumentModel>(record.payloadJson) }.getOrNull()

    fun decodeSpreadsheetTemplate(record: StudioTemplateRecord): SpreadsheetWorkbook? =
        runCatching {
            SpreadsheetFormulaEngine.recalculateWorkbook(
                json.decodeFromString<SpreadsheetWorkbook>(record.payloadJson)
            )
        }.getOrNull()

    fun decodePresentationTemplate(record: StudioTemplateRecord): PresentationDeck? =
        runCatching { json.decodeFromString<PresentationDeck>(record.payloadJson) }.getOrNull()

    private fun buildBuiltInTemplates(): List<StudioTemplateRecord> = listOf(
        // ---- DOCUMENT TEMPLATES ----
        StudioTemplateRecord(
            id = "builtin_doc_blank",
            name = "Blank Document",
            category = TemplateCategory.DOCUMENT,
            description = "Clean single-column DOCX layout with page numbering.",
            isBuiltIn = true,
            tags = listOf("blank", "docx"),
            payloadJson = json.encodeToString(
                RichDocumentModel(
                    title = "Untitled Document",
                    blocks = listOf(
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Document Title", bold = true, fontSizePt = 20f)), headingLevel = 1),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Begin writing here.")))
                    )
                )
            )
        ),
        StudioTemplateRecord(
            id = "builtin_doc_letter",
            name = "Formal Business Letter",
            category = TemplateCategory.DOCUMENT,
            description = "Structured formal letter with sender header, date, recipient, body, and sign-off.",
            isBuiltIn = true,
            tags = listOf("letter", "business"),
            payloadJson = json.encodeToString(
                RichDocumentModel(
                    title = "Business_Letter",
                    pageSettings = DocPageSettings(headerText = "Business Correspondence", footerText = "Confidential", showPageNumbers = true),
                    blocks = listOf(
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Your Organization Name", bold = true, fontSizePt = 16f, textColorArgb = 0xFF1E3A8AL)), headingLevel = 1),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("123 Studio Way · City, State · contact@example.com", fontSizePt = 10f, textColorArgb = 0xFF475569L))),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Date: October 15, 2026", italic = true))),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Dear Recipient Name,", bold = true))),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Thank you for your recent correspondence regarding our upcoming collaboration. Please find the key details and proposed milestones outlined below."))),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("We remain available to review any questions at your earliest convenience."))),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Sincerely,\nYour Name\nTitle", bold = true)))
                    )
                )
            )
        ),
        StudioTemplateRecord(
            id = "builtin_doc_report",
            name = "Executive Project Report",
            category = TemplateCategory.DOCUMENT,
            description = "Multi-section report with outline headings, KPI table, and page break.",
            isBuiltIn = true,
            tags = listOf("report", "executive"),
            payloadJson = json.encodeToString(
                RichDocumentModel(
                    title = "Executive_Report",
                    pageSettings = DocPageSettings(headerText = "Executive Report", footerText = "Prepared Offline in Forge Studio", showPageNumbers = true),
                    blocks = listOf(
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Quarterly Executive Report", bold = true, fontSizePt = 22f, textColorArgb = 0xFF0F172AL)), headingLevel = 1),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("1. Executive Summary", bold = true, fontSizePt = 15f)), headingLevel = 2),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("This report summarizes delivery milestones, operational metrics, and Q4 strategic priorities."))),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("2. Key Performance Indicators", bold = true, fontSizePt = 15f)), headingLevel = 2),
                        DocBlock.Table(
                            rows = listOf(
                                listOf("Metric", "Target", "Actual", "Status"),
                                listOf("On-Time Delivery", "95%", "97.4%", "On Track"),
                                listOf("Operating Margin", "22%", "23.8%", "Exceeded"),
                                listOf("Customer Retention", "92%", "93.1%", "On Track")
                            ),
                            headerRow = true
                        ),
                        DocBlock.PageBreak(),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("3. Next Quarter Roadmap", bold = true, fontSizePt = 15f)), headingLevel = 2),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Expand offline productivity workflows across teams")), listType = DocListType.BULLET),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Complete Q4 audit and compliance sign-off")), listType = DocListType.BULLET)
                    )
                )
            )
        ),
        StudioTemplateRecord(
            id = "builtin_doc_invoice",
            name = "Professional Service Invoice",
            category = TemplateCategory.DOCUMENT,
            description = "Editable DOCX invoice with client metadata and itemized billing table.",
            isBuiltIn = true,
            tags = listOf("invoice", "billing"),
            payloadJson = json.encodeToString(
                RichDocumentModel(
                    title = "Service_Invoice",
                    pageSettings = DocPageSettings(footerText = "Thank you for your business", showPageNumbers = true),
                    blocks = listOf(
                        DocBlock.Paragraph(runs = listOf(DocTextRun("INVOICE #INV-2026-042", bold = true, fontSizePt = 20f, textColorArgb = 0xFF1D4ED8L)), headingLevel = 1),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Bill To: Client Company LLC · Issue Date: 2026-10-15 · Due: Net 30"))),
                        DocBlock.Table(
                            rows = listOf(
                                listOf("Description", "Qty", "Rate", "Amount"),
                                listOf("Architecture & Product Consultation", "10 hrs", "$150.00", "$1,500.00"),
                                listOf("Implementation & QA Verification", "20 hrs", "$140.00", "$2,800.00"),
                                listOf("Total Due", "", "", "$4,300.00")
                            ),
                            headerRow = true
                        ),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Payment Terms: Bank transfer within 30 days of invoice date.", italic = true, fontSizePt = 10f)))
                    )
                )
            )
        ),
        StudioTemplateRecord(
            id = "builtin_doc_proposal",
            name = "Business Proposal",
            category = TemplateCategory.DOCUMENT,
            description = "Client-ready proposal covering scope, deliverables, timeline, and investment.",
            isBuiltIn = true,
            tags = listOf("proposal", "client"),
            payloadJson = json.encodeToString(
                RichDocumentModel(
                    title = "Business_Proposal",
                    pageSettings = DocPageSettings(headerText = "Project Proposal", showPageNumbers = true),
                    blocks = listOf(
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Project Engagement Proposal", bold = true, fontSizePt = 22f)), headingLevel = 1),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Scope & Objectives", bold = true, fontSizePt = 15f)), headingLevel = 2),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Deliver a reliable, offline-first solution tailored to client operational goals."))),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Delivery Schedule", bold = true, fontSizePt = 15f)), headingLevel = 2),
                        DocBlock.Table(
                            rows = listOf(
                                listOf("Phase", "Deliverable", "Duration"),
                                listOf("Phase 1", "Discovery & Architecture", "2 Weeks"),
                                listOf("Phase 2", "Build & Validation", "4 Weeks"),
                                listOf("Phase 3", "Rollout & Training", "1 Week")
                            ),
                            headerRow = true
                        )
                    )
                )
            )
        ),
        StudioTemplateRecord(
            id = "builtin_doc_meeting",
            name = "Meeting Notes & Action Items",
            category = TemplateCategory.DOCUMENT,
            description = "Structured agenda, decisions log, and owner action table.",
            isBuiltIn = true,
            tags = listOf("meeting", "notes"),
            payloadJson = json.encodeToString(
                RichDocumentModel(
                    title = "Meeting_Notes",
                    blocks = listOf(
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Weekly Product Sync — Meeting Notes", bold = true, fontSizePt = 19f)), headingLevel = 1),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Attendees: Product, Engineering, Design · Date: Today"))),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Key Decisions", bold = true, fontSizePt = 14f)), headingLevel = 2),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Finalize Q4 milestone scope and offline test coverage")), listType = DocListType.NUMBERED),
                        DocBlock.Paragraph(runs = listOf(DocTextRun("Action Items", bold = true, fontSizePt = 14f)), headingLevel = 2),
                        DocBlock.Table(
                            rows = listOf(
                                listOf("Action", "Owner", "Due Date"),
                                listOf("Review exported DOCX & XLSX templates", "Alex", "Friday"),
                                listOf("Sign off release checklist", "Jordan", "Monday")
                            ),
                            headerRow = true
                        )
                    )
                )
            )
        ),

        // ---- SPREADSHEET TEMPLATES ----
        StudioTemplateRecord(
            id = "builtin_sheet_budget",
            name = "Monthly Operating Budget",
            category = TemplateCategory.SPREADSHEET,
            description = "Multi-sheet budget with live SUM, AVERAGE, IF variance formulas, and Bar chart.",
            isBuiltIn = true,
            tags = listOf("budget", "finance", "formulas"),
            payloadJson = json.encodeToString(
                SpreadsheetWorkbook(
                    title = "Monthly_Budget",
                    sheets = listOf(
                        WorksheetModel(
                            name = "Budget",
                            rowCount = 16,
                            colCount = 6,
                            cells = mapOf(
                                "0:0" to CellData("Category", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L)),
                                "0:1" to CellData("Planned", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L, align = CellAlign.RIGHT)),
                                "0:2" to CellData("Actual", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L, align = CellAlign.RIGHT)),
                                "0:3" to CellData("Variance", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L, align = CellAlign.RIGHT)),
                                "0:4" to CellData("Status", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L)),
                                "1:0" to CellData("Infrastructure"),
                                "1:1" to CellData("1200", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "1:2" to CellData("1140", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "1:3" to CellData("=B2-C2", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "1:4" to CellData("=IF(D2>=0,\"Under\",\"Over\")"),
                                "2:0" to CellData("Software Tools"),
                                "2:1" to CellData("650", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "2:2" to CellData("710", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "2:3" to CellData("=B3-C3", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "2:4" to CellData("=IF(D3>=0,\"Under\",\"Over\")"),
                                "3:0" to CellData("Marketing"),
                                "3:1" to CellData("1800", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "3:2" to CellData("1620", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "3:3" to CellData("=B4-C4", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "3:4" to CellData("=IF(D4>=0,\"Under\",\"Over\")"),
                                "4:0" to CellData("Total", style = CellStyle(bold = true)),
                                "4:1" to CellData("=SUM(B2:B4)", style = CellStyle(bold = true, numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "4:2" to CellData("=SUM(C2:C4)", style = CellStyle(bold = true, numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "4:3" to CellData("=SUM(D2:D4)", style = CellStyle(bold = true, numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "4:4" to CellData("=IF(D5>=0,\"Healthy\",\"Review\")", style = CellStyle(bold = true))
                            ),
                            chartSpec = SpreadsheetChartSpec(
                                title = "Actual Spend by Category",
                                type = SpreadsheetChartType.BAR,
                                labelColumn = 0,
                                valueColumn = 2,
                                startRow = 1,
                                endRow = 3
                            )
                        ),
                        WorksheetModel(
                            name = "Notes",
                            rowCount = 10,
                            colCount = 4,
                            cells = mapOf(
                                "0:0" to CellData("Budget Notes", style = CellStyle(bold = true)),
                                "1:0" to CellData("Update Planned and Actual columns; formulas recalculate automatically.")
                            )
                        )
                    )
                )
            )
        ),
        StudioTemplateRecord(
            id = "builtin_sheet_tracker",
            name = "Project Task Tracker",
            category = TemplateCategory.SPREADSHEET,
            description = "Task log with progress percentages, status counts, and completion summary.",
            isBuiltIn = true,
            tags = listOf("tasks", "project", "tracker"),
            payloadJson = json.encodeToString(
                SpreadsheetWorkbook(
                    title = "Task_Tracker",
                    sheets = listOf(
                        WorksheetModel(
                            name = "Tasks",
                            rowCount = 16,
                            colCount = 5,
                            cells = mapOf(
                                "0:0" to CellData("Task", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L)),
                                "0:1" to CellData("Owner", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L)),
                                "0:2" to CellData("Status", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L)),
                                "0:3" to CellData("Progress", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L)),
                                "1:0" to CellData("Architecture Audit"),
                                "1:1" to CellData("Alex"),
                                "1:2" to CellData("Done"),
                                "1:3" to CellData("1.0", style = CellStyle(numberFormat = CellNumberFormat.PERCENT)),
                                "2:0" to CellData("Formula Engine"),
                                "2:1" to CellData("Jordan"),
                                "2:2" to CellData("In Progress"),
                                "2:3" to CellData("0.75", style = CellStyle(numberFormat = CellNumberFormat.PERCENT)),
                                "3:0" to CellData("QA Sign-Off"),
                                "3:1" to CellData("Sam"),
                                "3:2" to CellData("Pending"),
                                "3:3" to CellData("0.20", style = CellStyle(numberFormat = CellNumberFormat.PERCENT)),
                                "4:0" to CellData("Average Progress", style = CellStyle(bold = true)),
                                "4:3" to CellData("=AVERAGE(D2:D4)", style = CellStyle(bold = true, numberFormat = CellNumberFormat.PERCENT))
                            )
                        )
                    )
                )
            )
        ),

        StudioTemplateRecord(
            id = "builtin_sheet_sales",
            name = "Sales & Margin Ledger",
            category = TemplateCategory.SPREADSHEET,
            description = "Product sales ledger with unit margin formulas, named range totals, and Area chart.",
            isBuiltIn = true,
            tags = listOf("sales", "ledger", "margin"),
            payloadJson = json.encodeToString(
                SpreadsheetWorkbook(
                    title = "Sales_Ledger",
                    namedRanges = mapOf("SalesTotals" to "Ledger!E2:E4"),
                    sheets = listOf(
                        WorksheetModel(
                            name = "Ledger",
                            rowCount = 14,
                            colCount = 6,
                            cells = mapOf(
                                "0:0" to CellData("Item", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L)),
                                "0:1" to CellData("Units", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L, align = CellAlign.RIGHT)),
                                "0:2" to CellData("Unit Price", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L, align = CellAlign.RIGHT)),
                                "0:3" to CellData("Unit Cost", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L, align = CellAlign.RIGHT)),
                                "0:4" to CellData("Revenue", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L, align = CellAlign.RIGHT)),
                                "0:5" to CellData("Margin %", style = CellStyle(bold = true, fillColorArgb = 0xFFE2E8F0L, align = CellAlign.RIGHT)),
                                "1:0" to CellData("Pro License"),
                                "1:1" to CellData("40", style = CellStyle(align = CellAlign.RIGHT)),
                                "1:2" to CellData("95", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "1:3" to CellData("25", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "1:4" to CellData("=B2*C2", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "1:5" to CellData("=IFERROR((C2-D2)/C2,0)", style = CellStyle(numberFormat = CellNumberFormat.PERCENT, align = CellAlign.RIGHT)),
                                "2:0" to CellData("Team Pack"),
                                "2:1" to CellData("18", style = CellStyle(align = CellAlign.RIGHT)),
                                "2:2" to CellData("240", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "2:3" to CellData("70", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "2:4" to CellData("=B3*C3", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "2:5" to CellData("=IFERROR((C3-D3)/C3,0)", style = CellStyle(numberFormat = CellNumberFormat.PERCENT, align = CellAlign.RIGHT)),
                                "3:0" to CellData("Workshop Kit"),
                                "3:1" to CellData("25", style = CellStyle(align = CellAlign.RIGHT)),
                                "3:2" to CellData("60", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "3:3" to CellData("22", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "3:4" to CellData("=B4*C4", style = CellStyle(numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT)),
                                "3:5" to CellData("=IFERROR((C4-D4)/C4,0)", style = CellStyle(numberFormat = CellNumberFormat.PERCENT, align = CellAlign.RIGHT)),
                                "4:0" to CellData("Total Revenue", style = CellStyle(bold = true)),
                                "4:4" to CellData("=SUM(SalesTotals)", style = CellStyle(bold = true, numberFormat = CellNumberFormat.CURRENCY, align = CellAlign.RIGHT))
                            ),
                            chartSpec = SpreadsheetChartSpec(
                                title = "Revenue by Product",
                                type = SpreadsheetChartType.AREA,
                                labelColumn = 0,
                                valueColumn = 4,
                                startRow = 1,
                                endRow = 3
                            )
                        )
                    )
                )
            )
        ),

        // ---- PRESENTATION TEMPLATES ----
        StudioTemplateRecord(
            id = "builtin_slide_pitch",
            name = "Executive Pitch Deck",
            category = TemplateCategory.PRESENTATION,
            description = "3-slide widescreen 16:9 deck with Cover, Problem/Solution columns, and Roadmap.",
            isBuiltIn = true,
            tags = listOf("pitch", "deck", "16:9"),
            payloadJson = json.encodeToString(
                PresentationDeck(
                    title = "Executive_Pitch_Deck",
                    aspectRatio = SlideAspectRatio.WIDESCREEN_16_9,
                    slides = listOf(
                        SlideModel.fromPreset(SlideLayoutPreset.TITLE, 1),
                        SlideModel.fromPreset(SlideLayoutPreset.TWO_COLUMN, 2),
                        SlideModel.fromPreset(SlideLayoutPreset.TITLE_BODY, 3)
                    )
                )
            )
        ),
        StudioTemplateRecord(
            id = "builtin_slide_status",
            name = "Weekly Status Briefing",
            category = TemplateCategory.PRESENTATION,
            description = "Clean 2-slide executive update with visual highlight and key metrics.",
            isBuiltIn = true,
            tags = listOf("status", "briefing"),
            payloadJson = json.encodeToString(
                PresentationDeck(
                    title = "Status_Briefing",
                    aspectRatio = SlideAspectRatio.WIDESCREEN_16_9,
                    slides = listOf(
                        SlideModel.fromPreset(SlideLayoutPreset.TITLE_BODY, 1),
                        SlideModel.fromPreset(SlideLayoutPreset.IMAGE_CAPTION, 2)
                    )
                )
            )
        ),
        StudioTemplateRecord(
            id = "builtin_slide_keynote",
            name = "Product Launch Keynote",
            category = TemplateCategory.PRESENTATION,
            description = "4-slide themed launch deck with Fade transitions, slide numbering, and master footer.",
            isBuiltIn = true,
            tags = listOf("keynote", "launch", "themed"),
            payloadJson = json.encodeToString(
                PresentationDeck(
                    title = "Product_Launch_Keynote",
                    aspectRatio = SlideAspectRatio.WIDESCREEN_16_9,
                    themeId = "executive_navy",
                    showSlideNumbers = true,
                    masterFooterText = "Product Launch Briefing",
                    slides = listOf(
                        SlideModel.fromPreset(SlideLayoutPreset.TITLE, 1).copy(transition = SlideTransitionKind.FADE),
                        SlideModel.fromPreset(SlideLayoutPreset.TITLE_BODY, 2).copy(transition = SlideTransitionKind.FADE),
                        SlideModel.fromPreset(SlideLayoutPreset.TWO_COLUMN, 3).copy(transition = SlideTransitionKind.PUSH),
                        SlideModel.fromPreset(SlideLayoutPreset.IMAGE_CAPTION, 4).copy(transition = SlideTransitionKind.FADE)
                    )
                )
            )
        )
    )
}
