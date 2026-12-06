package com.example.engine

import android.graphics.BitmapFactory
import com.example.domain.model.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Forge Studio 2.1 Universal Output Validator.
 * Enforces strict format-specific structural verification across all supported types,
 * never grants verified status to unknown/corrupt/unsupported files, and validates
 * every file independently in multi-file outputs.
 */
class UniversalOutputValidator(
    private val videoEngine: VideoStudioEngine = VideoStudioEngine(),
    private val audioEngine: AudioStudioEngine = AudioStudioEngine(),
    private val fileUtilsEngine: FileUtilitiesEngine = FileUtilitiesEngine()
) {

    suspend fun validateOutput(
        outputFile: File,
        originalFile: File? = null,
        password: String = "",
        expectedMinPages: Int? = null,
        verifyRedactionRasterizedPages: Set<Int> = emptySet(),
        customChecks: List<ValidationCheckItem> = emptyList()
    ): OutputValidationReport = withContext(Dispatchers.IO) {
        val checks = mutableListOf<ValidationCheckItem>()
        val originalSize = originalFile?.takeIf { it.exists() }?.length()
        val ext = outputFile.extension.lowercase()

        if (!outputFile.exists() || !outputFile.isFile) {
            checks += ValidationCheckItem(
                label = "File Presence",
                detail = "Output file was not created on disk.",
                status = ValidationCheckStatus.FAIL
            )
            return@withContext OutputValidationReport(
                isValid = false,
                outcome = ValidationOutcome.FAILED,
                formatLabel = ext.uppercase().ifBlank { "FILE" },
                previewKind = PreviewAdapterKind.UNSUPPORTED,
                checks = checks,
                originalSizeBytes = originalSize,
                outputSizeBytes = 0L
            )
        }

        val sizeBytes = outputFile.length()
        if (sizeBytes <= 0L) {
            checks += ValidationCheckItem(
                label = "Non-Empty Output",
                detail = "Generated file is 0 bytes.",
                status = ValidationCheckStatus.FAIL
            )
            return@withContext OutputValidationReport(
                isValid = false,
                outcome = ValidationOutcome.FAILED,
                formatLabel = ext.uppercase().ifBlank { "FILE" },
                previewKind = PreviewAdapterKind.UNSUPPORTED,
                checks = checks,
                originalSizeBytes = originalSize,
                outputSizeBytes = 0L
            )
        }

        checks += ValidationCheckItem(
            label = "Output Written",
            detail = "${PdfValidationAndIo.formatBytes(sizeBytes)} staged in temporary storage",
            status = ValidationCheckStatus.PASS
        )

        if (originalFile != null && originalFile.exists()) {
            val preserved = originalFile.canonicalPath != outputFile.canonicalPath
            checks += ValidationCheckItem(
                label = "Original Preserved",
                detail = if (preserved) "Original file untouched (${originalFile.name})" else "Output path collides with original file",
                status = if (preserved) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
            )
        }

        // Dispatch strictly by exact extension — never conflate DOCX/DOC/ODT/RTF or ZIP/TAR/GZIP
        val baseReport = when (ext) {
            "pdf" -> validatePdf(
                file = outputFile,
                originalSize = originalSize,
                password = password,
                expectedMinPages = expectedMinPages,
                verifyRedactionRasterizedPages = verifyRedactionRasterizedPages,
                baseChecks = checks
            )
            "docx" -> validateDocx(outputFile, originalSize, checks)
            "doc" -> validateLegacyOleOffice(outputFile, "DOC", originalSize, checks)
            "odt" -> validateOpenDocument(outputFile, "ODT", "application/vnd.oasis.opendocument.text", originalSize, checks)
            "rtf" -> validateRtf(outputFile, originalSize, checks)
            "xlsx" -> validateXlsx(outputFile, originalSize, checks)
            "xls" -> validateLegacyOleOffice(outputFile, "XLS", originalSize, checks)
            "ods" -> validateOpenDocument(outputFile, "ODS", "application/vnd.oasis.opendocument.spreadsheet", originalSize, checks)
            "pptx" -> validatePptx(outputFile, originalSize, checks)
            "ppt" -> validateLegacyOleOffice(outputFile, "PPT", originalSize, checks)
            "odp" -> validateOpenDocument(outputFile, "ODP", "application/vnd.oasis.opendocument.presentation", originalSize, checks)
            "csv", "tsv" -> validateCsvOrTsv(outputFile, ext, originalSize, checks)
            "txt", "md", "markdown", "log", "json", "xml", "html", "htm" -> validateTextDocument(outputFile, ext, originalSize, checks)
            "jpg", "jpeg", "png", "webp", "bmp", "gif", "heic" -> validateImage(outputFile, originalSize, checks)
            "mp4", "mkv", "mov", "webm", "3gp" -> validateVideo(outputFile, originalSize, checks)
            "wav", "m4a", "mp3", "aac", "ogg", "flac" -> validateAudio(outputFile, originalSize, checks)
            "zip" -> validateZip(outputFile, originalSize, checks)
            "gz", "tgz" -> validateGzip(outputFile, originalSize, checks)
            "tar" -> validateTar(outputFile, originalSize, checks)
            else -> validateUnsupportedFormat(outputFile, ext, originalSize, checks)
        }

        val mergedChecks = if (customChecks.isEmpty()) baseReport.checks else baseReport.checks + customChecks
        val finalOutcome = computeOutcome(baseReport.outcome, mergedChecks)
        val perFile = PerFileValidationResult(
            fileName = outputFile.name,
            filePath = outputFile.absolutePath,
            formatLabel = baseReport.formatLabel,
            sizeBytes = sizeBytes,
            outcome = finalOutcome,
            checks = mergedChecks,
            metadata = baseReport.metadata
        )
        baseReport.copy(
            checks = mergedChecks,
            outcome = finalOutcome,
            isValid = finalOutcome.allowsStandardCommit,
            perFileResults = listOf(perFile)
        )
    }

    /**
     * Independently validates EVERY generated file in a multi-file output batch.
     * Never treats a batch as verified unless every individual file has been inspected.
     */
    suspend fun validateMultiFileOutputs(
        files: List<File>,
        originalFile: File? = null
    ): OutputValidationReport = withContext(Dispatchers.IO) {
        if (files.isEmpty()) {
            return@withContext OutputValidationReport(
                isValid = false,
                outcome = ValidationOutcome.FAILED,
                formatLabel = "EMPTY",
                previewKind = PreviewAdapterKind.REPORT,
                checks = listOf(ValidationCheckItem("Batch Outputs", "No output files were generated.", ValidationCheckStatus.FAIL)),
                originalSizeBytes = originalFile?.length(),
                outputSizeBytes = 0L
            )
        }
        if (files.size == 1) {
            return@withContext validateOutput(files.first(), originalFile)
        }

        val reports = files.map { file -> validateOutput(file, originalFile) }
        val perFileResults = reports.flatMap { it.perFileResults }
        val totalBytes = files.sumOf { if (it.exists()) it.length() else 0L }

        val failedCount = perFileResults.count { it.outcome == ValidationOutcome.FAILED }
        val unsupportedCount = perFileResults.count { it.outcome == ValidationOutcome.UNSUPPORTED }
        val incompleteCount = perFileResults.count { it.outcome == ValidationOutcome.INCOMPLETE }
        val warningCount = perFileResults.count { it.outcome == ValidationOutcome.VERIFIED_WITH_WARNINGS }
        val verifiedCount = perFileResults.count { it.outcome == ValidationOutcome.VERIFIED }

        val aggregateOutcome = when {
            failedCount > 0 -> ValidationOutcome.FAILED
            unsupportedCount > 0 -> ValidationOutcome.UNSUPPORTED
            incompleteCount > 0 -> ValidationOutcome.INCOMPLETE
            warningCount > 0 -> ValidationOutcome.VERIFIED_WITH_WARNINGS
            else -> ValidationOutcome.VERIFIED
        }

        val summaryStatus = when (aggregateOutcome) {
            ValidationOutcome.VERIFIED -> ValidationCheckStatus.PASS
            ValidationOutcome.VERIFIED_WITH_WARNINGS -> ValidationCheckStatus.WARNING
            ValidationOutcome.FAILED -> ValidationCheckStatus.FAIL
            ValidationOutcome.UNSUPPORTED -> ValidationCheckStatus.UNSUPPORTED
            ValidationOutcome.INCOMPLETE -> ValidationCheckStatus.INCOMPLETE
        }

        val summaryDetail = buildString {
            append("${verifiedCount + warningCount}/${files.size} file(s) passed")
            if (warningCount > 0) append(" ($warningCount with warnings)")
            if (failedCount > 0) append(" · $failedCount failed")
            if (incompleteCount > 0) append(" · $incompleteCount incomplete")
            if (unsupportedCount > 0) append(" · $unsupportedCount unsupported")
            append(" · ${PdfValidationAndIo.formatBytes(totalBytes)} total")
        }

        val firstReport = reports.first()
        val aggregateChecks = mutableListOf(
            ValidationCheckItem(
                label = "Independent Multi-File Audit",
                detail = summaryDetail,
                status = summaryStatus
            )
        )
        perFileResults.forEach { pf ->
            val st = when (pf.outcome) {
                ValidationOutcome.VERIFIED -> ValidationCheckStatus.PASS
                ValidationOutcome.VERIFIED_WITH_WARNINGS -> ValidationCheckStatus.WARNING
                ValidationOutcome.FAILED -> ValidationCheckStatus.FAIL
                ValidationOutcome.UNSUPPORTED -> ValidationCheckStatus.UNSUPPORTED
                ValidationOutcome.INCOMPLETE -> ValidationCheckStatus.INCOMPLETE
            }
            val headline = pf.checks.lastOrNull { it.status == st }?.detail ?: pf.outcome.badgeLabel
            aggregateChecks += ValidationCheckItem(
                label = pf.fileName,
                detail = "${pf.formatLabel} · ${PdfValidationAndIo.formatBytes(pf.sizeBytes)} · $headline",
                status = st
            )
        }

        firstReport.copy(
            isValid = aggregateOutcome.allowsStandardCommit,
            outcome = aggregateOutcome,
            checks = aggregateChecks,
            outputSizeBytes = totalBytes,
            perFileResults = perFileResults,
            metadata = firstReport.metadata + ("Generated Files" to files.size.toString())
        )
    }

    private fun computeOutcome(base: ValidationOutcome, checks: List<ValidationCheckItem>): ValidationOutcome {
        if (base == ValidationOutcome.FAILED || checks.any { it.status == ValidationCheckStatus.FAIL }) {
            return ValidationOutcome.FAILED
        }
        if (base == ValidationOutcome.UNSUPPORTED || checks.any { it.status == ValidationCheckStatus.UNSUPPORTED }) {
            return ValidationOutcome.UNSUPPORTED
        }
        if (base == ValidationOutcome.INCOMPLETE || checks.any { it.status == ValidationCheckStatus.INCOMPLETE }) {
            return ValidationOutcome.INCOMPLETE
        }
        if (base == ValidationOutcome.VERIFIED_WITH_WARNINGS || checks.any { it.status == ValidationCheckStatus.WARNING }) {
            return ValidationOutcome.VERIFIED_WITH_WARNINGS
        }
        return ValidationOutcome.VERIFIED
    }

    private fun validatePdf(
        file: File,
        originalSize: Long?,
        password: String,
        expectedMinPages: Int?,
        verifyRedactionRasterizedPages: Set<Int>,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        var pageCount = 0
        var redactionVerified: Boolean? = null

        return try {
            PDDocument.load(file, password).use { doc ->
                pageCount = doc.numberOfPages
                val validPages = pageCount > 0 && (expectedMinPages == null || pageCount >= expectedMinPages)
                baseChecks += ValidationCheckItem(
                    label = "PDF Structure & Reopen",
                    detail = if (validPages) "Reopened cleanly · $pageCount page(s)" else "Unexpected page count ($pageCount)",
                    status = if (validPages) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
                )
                metadata["Pages"] = pageCount.toString()
                metadata["PDF Version"] = "PDF ${doc.version}"
                metadata["Encrypted"] = if (doc.isEncrypted) "Yes" else "No"

                if (pageCount > 0) {
                    val box = doc.getPage(0).mediaBox
                    metadata["Page 1 Size"] = "${box.width.toInt()} × ${box.height.toInt()} pt"
                }

                if (verifyRedactionRasterizedPages.isNotEmpty()) {
                    val stripper = PDFTextStripper()
                    var remainingChars = 0
                    verifyRedactionRasterizedPages.forEach { zeroIdx ->
                        if (zeroIdx in 0 until pageCount) {
                            stripper.startPage = zeroIdx + 1
                            stripper.endPage = zeroIdx + 1
                            remainingChars += stripper.getText(doc).trim().length
                        }
                    }
                    redactionVerified = remainingChars == 0
                    baseChecks += ValidationCheckItem(
                        label = "Permanent Redaction Audit",
                        detail = if (remainingChars == 0) {
                            "Verified 0 extractable text characters remain on ${verifyRedactionRasterizedPages.size} rasterized redacted page(s)."
                        } else {
                            "Detected $remainingChars extractable text characters remaining on redacted page(s)."
                        },
                        status = if (remainingChars == 0) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
                    )
                }

                val ok = validPages && (redactionVerified != false)
                OutputValidationReport(
                    isValid = ok,
                    outcome = if (ok) ValidationOutcome.VERIFIED else ValidationOutcome.FAILED,
                    formatLabel = "PDF",
                    previewKind = PreviewAdapterKind.PDF,
                    checks = baseChecks,
                    metadata = metadata,
                    originalSizeBytes = originalSize,
                    outputSizeBytes = file.length(),
                    pageCount = pageCount,
                    redactionTextRemovedVerified = redactionVerified
                )
            }
        } catch (e: Exception) {
            baseChecks += ValidationCheckItem(
                label = "PDF Structure & Reopen",
                detail = "Validation error: ${e.message ?: "Unable to parse PDF"}",
                status = ValidationCheckStatus.FAIL
            )
            OutputValidationReport(
                isValid = false,
                outcome = ValidationOutcome.FAILED,
                formatLabel = "PDF",
                previewKind = PreviewAdapterKind.PDF,
                checks = baseChecks,
                metadata = metadata,
                originalSizeBytes = originalSize,
                outputSizeBytes = file.length()
            )
        }
    }

    private fun validateDocx(
        file: File,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        return try {
            ZipFile(file).use { zip ->
                val entries = zip.entries().asSequence().map { it.name }.toSet()
                val hasContentTypes = "[Content_Types].xml" in entries
                val hasRootRels = "_rels/.rels" in entries
                val docEntry = zip.getEntry("word/document.xml")

                if (docEntry == null) {
                    baseChecks += ValidationCheckItem("DOCX Package", "Missing required word/document.xml part.", ValidationCheckStatus.FAIL)
                    return OutputValidationReport(
                        isValid = false,
                        outcome = ValidationOutcome.FAILED,
                        formatLabel = "DOCX",
                        previewKind = PreviewAdapterKind.RICH_DOCUMENT,
                        checks = baseChecks,
                        metadata = metadata,
                        originalSizeBytes = originalSize,
                        outputSizeBytes = file.length()
                    )
                }

                val docXmlBytes = zip.getInputStream(docEntry).use { it.readBytes() }
                val dom = parseSecureXml(docXmlBytes)
                val paragraphs = dom.getElementsByTagNameNS("*", "p").length
                val tables = dom.getElementsByTagNameNS("*", "tbl").length
                val mediaCount = entries.count { it.startsWith("word/media/") }

                baseChecks += ValidationCheckItem(
                    label = "OOXML DOCX Structure",
                    detail = "Parsed word/document.xml cleanly · $paragraphs paragraph(s), $tables table(s), $mediaCount embedded image(s)",
                    status = ValidationCheckStatus.PASS
                )
                if (!hasContentTypes || !hasRootRels) {
                    baseChecks += ValidationCheckItem(
                        label = "OPC Package Relationships",
                        detail = "Missing [Content_Types].xml or _rels/.rels; some desktop Word apps may prompt to repair.",
                        status = ValidationCheckStatus.WARNING
                    )
                } else {
                    baseChecks += ValidationCheckItem(
                        label = "OPC Package Relationships",
                        detail = "Verified [Content_Types].xml and _rels/.rels (${entries.size} package parts)",
                        status = ValidationCheckStatus.PASS
                    )
                }

                metadata["Format"] = "DOCX (OOXML)"
                metadata["Paragraphs"] = paragraphs.toString()
                metadata["Tables"] = tables.toString()
                metadata["Embedded Media"] = mediaCount.toString()
                metadata["Package Parts"] = entries.size.toString()

                val outcome = if (hasContentTypes && hasRootRels) ValidationOutcome.VERIFIED else ValidationOutcome.VERIFIED_WITH_WARNINGS
                OutputValidationReport(
                    isValid = outcome.allowsStandardCommit,
                    outcome = outcome,
                    formatLabel = "DOCX",
                    previewKind = PreviewAdapterKind.RICH_DOCUMENT,
                    checks = baseChecks,
                    metadata = metadata,
                    originalSizeBytes = originalSize,
                    outputSizeBytes = file.length(),
                    fidelityNote = "Page preview renders headings, formatting, lists, tables, images, headers/footers, and breaks using Forge Studio's local layout engine."
                )
            }
        } catch (e: Exception) {
            baseChecks += ValidationCheckItem(
                label = "OOXML DOCX Structure",
                detail = "Corrupt or unreadable DOCX package: ${e.message ?: "invalid archive/XML"}",
                status = ValidationCheckStatus.FAIL
            )
            OutputValidationReport(
                isValid = false,
                outcome = ValidationOutcome.FAILED,
                formatLabel = "DOCX",
                previewKind = PreviewAdapterKind.RICH_DOCUMENT,
                checks = baseChecks,
                metadata = metadata,
                originalSizeBytes = originalSize,
                outputSizeBytes = file.length()
            )
        }
    }

    private fun validateXlsx(
        file: File,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        return try {
            ZipFile(file).use { zip ->
                val entries = zip.entries().asSequence().map { it.name }.toSet()
                val wbEntry = zip.getEntry("xl/workbook.xml")
                val wbRelsEntry = zip.getEntry("xl/_rels/workbook.xml.rels")
                val hasContentTypes = "[Content_Types].xml" in entries

                if (wbEntry == null || !hasContentTypes) {
                    baseChecks += ValidationCheckItem(
                        label = "OOXML XLSX Workbook",
                        detail = "Missing required xl/workbook.xml or [Content_Types].xml.",
                        status = ValidationCheckStatus.FAIL
                    )
                    return OutputValidationReport(
                        isValid = false,
                        outcome = ValidationOutcome.FAILED,
                        formatLabel = "XLSX",
                        previewKind = PreviewAdapterKind.SPREADSHEET,
                        checks = baseChecks,
                        metadata = metadata,
                        originalSizeBytes = originalSize,
                        outputSizeBytes = file.length()
                    )
                }

                val wbDom = parseSecureXml(zip.getInputStream(wbEntry).use { it.readBytes() })
                val sheetNodes = wbDom.getElementsByTagNameNS("*", "sheet")
                val sheetCount = sheetNodes.length

                // Validate workbook relationships and every referenced worksheet XML
                val relTargets = mutableMapOf<String, String>()
                if (wbRelsEntry != null) {
                    val relDom = parseSecureXml(zip.getInputStream(wbRelsEntry).use { it.readBytes() })
                    val relList = relDom.getElementsByTagNameNS("*", "Relationship")
                    for (i in 0 until relList.length) {
                        val el = relList.item(i) as? Element ?: continue
                        val id = el.getAttribute("Id")
                        val target = el.getAttribute("Target")
                        if (id.isNotBlank() && target.isNotBlank()) relTargets[id] = target
                    }
                }

                var parsedSheets = 0
                var totalCells = 0
                var formulaCells = 0
                val missingTargets = mutableListOf<String>()
                for (i in 0 until sheetCount) {
                    val el = sheetNodes.item(i) as? Element ?: continue
                    val rId = el.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                        .ifBlank { el.getAttribute("r:id") }
                    val target = relTargets[rId] ?: "worksheets/sheet${i + 1}.xml"
                    val normalizedTarget = if (target.startsWith("/")) target.trimStart('/') else "xl/${target.trimStart('/')}"
                    val sheetEntry = zip.getEntry(normalizedTarget)
                    if (sheetEntry == null) {
                        missingTargets += normalizedTarget
                    } else {
                        val sheetDom = parseSecureXml(zip.getInputStream(sheetEntry).use { it.readBytes() })
                        totalCells += sheetDom.getElementsByTagNameNS("*", "c").length
                        formulaCells += sheetDom.getElementsByTagNameNS("*", "f").length
                        parsedSheets++
                    }
                }

                val valid = sheetCount > 0 && missingTargets.isEmpty()
                baseChecks += ValidationCheckItem(
                    label = "OOXML XLSX Workbook & Worksheets",
                    detail = if (valid) {
                        "Verified $parsedSheets worksheet(s), $totalCells populated cell(s), $formulaCells formula(s)."
                    } else {
                        "Workbook missing worksheet target(s): ${missingTargets.joinToString()}"
                    },
                    status = if (valid) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
                )
                if (wbRelsEntry == null) {
                    baseChecks += ValidationCheckItem(
                        label = "Workbook Relationships",
                        detail = "Missing xl/_rels/workbook.xml.rels.",
                        status = ValidationCheckStatus.FAIL
                    )
                }

                metadata["Format"] = "XLSX (OOXML)"
                metadata["Worksheets"] = sheetCount.toString()
                metadata["Cells"] = totalCells.toString()
                metadata["Formulas"] = formulaCells.toString()

                val ok = valid && wbRelsEntry != null
                OutputValidationReport(
                    isValid = ok,
                    outcome = if (ok) ValidationOutcome.VERIFIED else ValidationOutcome.FAILED,
                    formatLabel = "XLSX",
                    previewKind = PreviewAdapterKind.SPREADSHEET,
                    checks = baseChecks,
                    metadata = metadata,
                    originalSizeBytes = originalSize,
                    outputSizeBytes = file.length()
                )
            }
        } catch (e: Exception) {
            baseChecks += ValidationCheckItem(
                label = "OOXML XLSX Workbook",
                detail = "Corrupt or unreadable XLSX package: ${e.message ?: "invalid archive/XML"}",
                status = ValidationCheckStatus.FAIL
            )
            OutputValidationReport(
                isValid = false,
                outcome = ValidationOutcome.FAILED,
                formatLabel = "XLSX",
                previewKind = PreviewAdapterKind.SPREADSHEET,
                checks = baseChecks,
                metadata = metadata,
                originalSizeBytes = originalSize,
                outputSizeBytes = file.length()
            )
        }
    }

    private fun validatePptx(
        file: File,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        return try {
            ZipFile(file).use { zip ->
                val entries = zip.entries().asSequence().map { it.name }.toSet()
                val presEntry = zip.getEntry("ppt/presentation.xml")
                val presRelsEntry = zip.getEntry("ppt/_rels/presentation.xml.rels")
                val hasContentTypes = "[Content_Types].xml" in entries

                if (presEntry == null || !hasContentTypes) {
                    baseChecks += ValidationCheckItem(
                        label = "OOXML PPTX Presentation",
                        detail = "Missing required ppt/presentation.xml or [Content_Types].xml.",
                        status = ValidationCheckStatus.FAIL
                    )
                    return OutputValidationReport(
                        isValid = false,
                        outcome = ValidationOutcome.FAILED,
                        formatLabel = "PPTX",
                        previewKind = PreviewAdapterKind.PRESENTATION,
                        checks = baseChecks,
                        metadata = metadata,
                        originalSizeBytes = originalSize,
                        outputSizeBytes = file.length()
                    )
                }

                val presDom = parseSecureXml(zip.getInputStream(presEntry).use { it.readBytes() })
                val sldIds = presDom.getElementsByTagNameNS("*", "sldId")
                val slideCount = sldIds.length

                val relTargets = mutableMapOf<String, String>()
                if (presRelsEntry != null) {
                    val relDom = parseSecureXml(zip.getInputStream(presRelsEntry).use { it.readBytes() })
                    val relList = relDom.getElementsByTagNameNS("*", "Relationship")
                    for (i in 0 until relList.length) {
                        val el = relList.item(i) as? Element ?: continue
                        val id = el.getAttribute("Id")
                        val target = el.getAttribute("Target")
                        if (id.isNotBlank() && target.isNotBlank()) relTargets[id] = target
                    }
                }

                var parsedSlides = 0
                val missingSlides = mutableListOf<String>()
                for (i in 0 until slideCount) {
                    val el = sldIds.item(i) as? Element ?: continue
                    val rId = el.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                        .ifBlank { el.getAttribute("r:id") }
                    val target = relTargets[rId] ?: "slides/slide${i + 1}.xml"
                    val normalized = if (target.startsWith("/")) target.trimStart('/') else "ppt/${target.trimStart('/')}"
                    val slideEntry = zip.getEntry(normalized)
                    if (slideEntry == null) {
                        missingSlides += normalized
                    } else {
                        parseSecureXml(zip.getInputStream(slideEntry).use { it.readBytes() })
                        parsedSlides++
                    }
                }

                val mediaCount = entries.count { it.startsWith("ppt/media/") }
                val ok = slideCount > 0 && missingSlides.isEmpty() && presRelsEntry != null
                baseChecks += ValidationCheckItem(
                    label = "OOXML PPTX Slides & Relationships",
                    detail = if (ok) {
                        "Verified $parsedSlides slide(s) and $mediaCount embedded media asset(s)."
                    } else {
                        "Presentation missing slide parts or relationships (${missingSlides.joinToString()})."
                    },
                    status = if (ok) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
                )

                metadata["Format"] = "PPTX (OOXML)"
                metadata["Slides"] = slideCount.toString()
                metadata["Embedded Media"] = mediaCount.toString()

                OutputValidationReport(
                    isValid = ok,
                    outcome = if (ok) ValidationOutcome.VERIFIED else ValidationOutcome.FAILED,
                    formatLabel = "PPTX",
                    previewKind = PreviewAdapterKind.PRESENTATION,
                    checks = baseChecks,
                    metadata = metadata,
                    originalSizeBytes = originalSize,
                    outputSizeBytes = file.length(),
                    pageCount = slideCount
                )
            }
        } catch (e: Exception) {
            baseChecks += ValidationCheckItem(
                label = "OOXML PPTX Presentation",
                detail = "Corrupt or unreadable PPTX package: ${e.message ?: "invalid archive/XML"}",
                status = ValidationCheckStatus.FAIL
            )
            OutputValidationReport(
                isValid = false,
                outcome = ValidationOutcome.FAILED,
                formatLabel = "PPTX",
                previewKind = PreviewAdapterKind.PRESENTATION,
                checks = baseChecks,
                metadata = metadata,
                originalSizeBytes = originalSize,
                outputSizeBytes = file.length()
            )
        }
    }

    private fun validateLegacyOleOffice(
        file: File,
        label: String,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val header = ByteArray(8)
        val read = FileInputStream(file).use { it.read(header) }
        val oleMagic = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
        val magicOk = read == 8 && header.contentEquals(oleMagic)

        baseChecks += ValidationCheckItem(
            label = "Legacy $label Binary Signature",
            detail = if (magicOk) "OLE2 Compound Document header matched, but deep structural validation for legacy .$label is incomplete."
            else "File does not carry a valid legacy OLE2 $label signature.",
            status = if (magicOk) ValidationCheckStatus.INCOMPLETE else ValidationCheckStatus.FAIL
        )
        val outcome = if (magicOk) ValidationOutcome.INCOMPLETE else ValidationOutcome.FAILED
        return OutputValidationReport(
            isValid = false,
            outcome = outcome,
            formatLabel = label,
            previewKind = PreviewAdapterKind.UNSUPPORTED,
            checks = baseChecks,
            metadata = mapOf("Format" to "$label (Legacy Binary)"),
            originalSizeBytes = originalSize,
            outputSizeBytes = file.length()
        )
    }

    private fun validateOpenDocument(
        file: File,
        label: String,
        expectedMime: String,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        return try {
            ZipFile(file).use { zip ->
                val mimeEntry = zip.getEntry("mimetype")
                val contentEntry = zip.getEntry("content.xml")
                val mime = mimeEntry?.let { zip.getInputStream(it).bufferedReader().use { r -> r.readText().trim() } }
                val xmlOk = contentEntry != null && runCatching {
                    parseSecureXml(zip.getInputStream(contentEntry).use { it.readBytes() })
                    true
                }.getOrDefault(false)
                val ok = xmlOk && (mime == null || mime == expectedMime)
                baseChecks += ValidationCheckItem(
                    label = "OpenDocument ($label) Package",
                    detail = if (ok) "Verified ODF content.xml structure (deep layout rendering not supported)."
                    else "Invalid ODF archive or mismatched mimetype ($mime).",
                    status = if (ok) ValidationCheckStatus.WARNING else ValidationCheckStatus.FAIL
                )
                val outcome = if (ok) ValidationOutcome.VERIFIED_WITH_WARNINGS else ValidationOutcome.FAILED
                OutputValidationReport(
                    isValid = outcome.allowsStandardCommit,
                    outcome = outcome,
                    formatLabel = label,
                    previewKind = PreviewAdapterKind.UNSUPPORTED,
                    checks = baseChecks,
                    metadata = mapOf("Format" to "$label (OpenDocument)"),
                    originalSizeBytes = originalSize,
                    outputSizeBytes = file.length()
                )
            }
        } catch (e: Exception) {
            baseChecks += ValidationCheckItem("OpenDocument ($label) Package", "Corrupt ODF archive: ${e.message}", ValidationCheckStatus.FAIL)
            OutputValidationReport(
                isValid = false,
                outcome = ValidationOutcome.FAILED,
                formatLabel = label,
                previewKind = PreviewAdapterKind.UNSUPPORTED,
                checks = baseChecks,
                originalSizeBytes = originalSize,
                outputSizeBytes = file.length()
            )
        }
    }

    private fun validateRtf(
        file: File,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val prefix = runCatching {
            FileInputStream(file).bufferedReader(Charsets.US_ASCII).use { r ->
                val buf = CharArray(16)
                val n = r.read(buf)
                if (n > 0) String(buf, 0, n) else ""
            }
        }.getOrDefault("")
        val headerOk = prefix.trimStart().startsWith("{\\rtf")
        baseChecks += ValidationCheckItem(
            label = "RTF Header Signature",
            detail = if (headerOk) "Valid {\\rtf header detected (full RTF control-word layout validation is incomplete)."
            else "Missing required {\\rtf header.",
            status = if (headerOk) ValidationCheckStatus.INCOMPLETE else ValidationCheckStatus.FAIL
        )
        val outcome = if (headerOk) ValidationOutcome.INCOMPLETE else ValidationOutcome.FAILED
        return OutputValidationReport(
            isValid = false,
            outcome = outcome,
            formatLabel = "RTF",
            previewKind = PreviewAdapterKind.DOCUMENT_TEXT,
            checks = baseChecks,
            metadata = mapOf("Format" to "RTF"),
            originalSizeBytes = originalSize,
            outputSizeBytes = file.length()
        )
    }

    private fun validateCsvOrTsv(
        file: File,
        ext: String,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        val lines = content?.lines()?.filter { it.isNotBlank() }.orEmpty()
        val ok = lines.isNotEmpty()
        val delimiter = if (ext == "tsv") '\t' else ','
        val colCounts = lines.take(200).map { it.split(delimiter).size }
        val maxCols = colCounts.maxOrNull() ?: 0
        val inconsistent = colCounts.distinct().size > 1

        baseChecks += ValidationCheckItem(
            label = "${ext.uppercase()} Table Structure",
            detail = if (ok) "${lines.size} non-empty row(s) · up to $maxCols column(s)" else "CSV/TSV file contains no rows.",
            status = if (ok) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
        )
        if (ok && inconsistent) {
            baseChecks += ValidationCheckItem(
                label = "Column Consistency",
                detail = "Rows vary in column count (common if cells contain quoted delimiters or ragged rows).",
                status = ValidationCheckStatus.WARNING
            )
        }
        metadata["Rows"] = lines.size.toString()
        metadata["Columns"] = maxCols.toString()
        metadata["Format"] = ext.uppercase()

        val outcome = when {
            !ok -> ValidationOutcome.FAILED
            inconsistent -> ValidationOutcome.VERIFIED_WITH_WARNINGS
            else -> ValidationOutcome.VERIFIED
        }
        return OutputValidationReport(
            isValid = outcome.allowsStandardCommit,
            outcome = outcome,
            formatLabel = ext.uppercase(),
            previewKind = PreviewAdapterKind.SPREADSHEET,
            checks = baseChecks,
            metadata = metadata,
            originalSizeBytes = originalSize,
            outputSizeBytes = file.length()
        )
    }

    private fun validateTextDocument(
        file: File,
        ext: String,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        val ok = content != null && content.isNotBlank()
        val lines = content?.lines()?.size ?: 0
        val words = content?.trim()?.split(Regex("\\s+"))?.count { it.isNotBlank() } ?: 0

        baseChecks += ValidationCheckItem(
            label = "Document Text Check",
            detail = if (ok) "$lines line(s) · $words word(s)" else "Text document is empty.",
            status = if (ok) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
        )
        var hasWarning = false
        if (ok && ext == "xml") {
            val xmlValid = runCatching { parseSecureXml(content!!.toByteArray(Charsets.UTF_8)); true }.getOrDefault(false)
            if (!xmlValid) {
                hasWarning = true
                baseChecks += ValidationCheckItem("XML Syntax", "Document is not strictly well-formed XML.", ValidationCheckStatus.WARNING)
            }
        }
        metadata["Lines"] = lines.toString()
        metadata["Words"] = words.toString()
        metadata["Format"] = ext.uppercase()

        val outcome = when {
            !ok -> ValidationOutcome.FAILED
            hasWarning -> ValidationOutcome.VERIFIED_WITH_WARNINGS
            else -> ValidationOutcome.VERIFIED
        }
        return OutputValidationReport(
            isValid = outcome.allowsStandardCommit,
            outcome = outcome,
            formatLabel = ext.uppercase(),
            previewKind = PreviewAdapterKind.DOCUMENT_TEXT,
            checks = baseChecks,
            metadata = metadata,
            originalSizeBytes = originalSize,
            outputSizeBytes = file.length()
        )
    }

    private fun validateImage(
        file: File,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val validDims = bounds.outWidth > 0 && bounds.outHeight > 0
        val ext = file.extension.uppercase().ifBlank { "IMAGE" }

        baseChecks += ValidationCheckItem(
            label = "Image Decode Check",
            detail = if (validDims) "${bounds.outWidth} × ${bounds.outHeight} px ($ext)" else "Failed to decode image dimensions.",
            status = if (validDims) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
        )
        if (validDims) {
            metadata["Resolution"] = "${bounds.outWidth} × ${bounds.outHeight} px"
            metadata["Format"] = ext
            bounds.outMimeType?.let { metadata["MIME"] = it }
        }
        return OutputValidationReport(
            isValid = validDims,
            outcome = if (validDims) ValidationOutcome.VERIFIED else ValidationOutcome.FAILED,
            formatLabel = ext,
            previewKind = PreviewAdapterKind.IMAGE,
            checks = baseChecks,
            metadata = metadata,
            originalSizeBytes = originalSize,
            outputSizeBytes = file.length(),
            dimensions = if (validDims) bounds.outWidth to bounds.outHeight else null
        )
    }

    private suspend fun validateVideo(
        file: File,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        val reportRes = videoEngine.inspectVideo(file)
        val rep = reportRes.getOrNull()
        val mp4Verification = if (file.extension.lowercase() in setOf("mp4", "m4v", "mov")) {
            Mp4BoxInspector.verifyMp4Output(file, requireAudioTrack = false, expectedMinDurationMs = 1L)
        } else null

        val width = rep?.width?.takeIf { it > 0 } ?: mp4Verification?.videoWidth ?: 0
        val height = rep?.height?.takeIf { it > 0 } ?: mp4Verification?.videoHeight ?: 0
        val durationMs = rep?.durationMs?.takeIf { it > 0L } ?: mp4Verification?.durationMs ?: 0L
        val hasVideo = (rep?.hasVideoTrack == true) || (mp4Verification?.hasVideoTrack == true)
        val hasAudio = (rep?.hasAudioTrack == true) || (mp4Verification?.hasAudioTrack == true)
        val playable = (rep != null && rep.durationMs > 0L && (rep.hasVideoTrack || rep.hasAudioTrack)) ||
            (mp4Verification?.isValid == true)

        baseChecks += ValidationCheckItem(
            label = "Video Container & Tracks",
            detail = if (playable) {
                "${width}×${height} · ${formatDurationShort(durationMs)} · Audio: ${if (hasAudio) "Yes" else "Muted"}"
            } else {
                mp4Verification?.summary
                    ?: "Unable to verify playable video tracks (${reportRes.exceptionOrNull()?.message ?: "unknown"})"
            },
            status = if (playable) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
        )
        if (mp4Verification != null) {
            baseChecks += ValidationCheckItem(
                label = "ISO-BMFF Stream Integrity",
                detail = mp4Verification.summary,
                status = if (mp4Verification.isValid) ValidationCheckStatus.PASS else ValidationCheckStatus.WARNING
            )
            if (mp4Verification.videoSampleCount > 0) {
                metadata["Video Samples"] = mp4Verification.videoSampleCount.toString()
            }
            if (mp4Verification.videoMime.isNotBlank()) {
                metadata["Video Codec"] = mp4Verification.videoMime
            }
        }
        if (playable) {
            metadata["Duration"] = formatDurationShort(durationMs)
            metadata["Resolution"] = "$width × $height"
            if (rep != null) {
                metadata["Rotation"] = "${rep.rotationDegrees}°"
            }
            metadata["Audio Track"] = if (hasAudio) "Present" else "Removed / Muted"
        }
        return OutputValidationReport(
            isValid = playable,
            outcome = if (playable) ValidationOutcome.VERIFIED else ValidationOutcome.FAILED,
            formatLabel = file.extension.uppercase().ifBlank { "MP4" },
            previewKind = PreviewAdapterKind.VIDEO,
            checks = baseChecks,
            metadata = metadata,
            originalSizeBytes = originalSize,
            outputSizeBytes = file.length(),
            durationMs = durationMs.takeIf { it > 0L },
            dimensions = if (width > 0 && height > 0) width to height else null
        )
    }

    private suspend fun validateAudio(
        file: File,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        val repRes = audioEngine.inspectAudio(file)
        val rep = repRes.getOrNull()
        val valid = rep != null && rep.durationMs > 0L && rep.sampleRate > 0
        baseChecks += ValidationCheckItem(
            label = "Audio Stream Check",
            detail = if (valid) {
                "${formatDurationShort(rep.durationMs)} · ${rep.sampleRate} Hz · ${if (rep.channels == 1) "Mono" else "${rep.channels}ch"}"
            } else {
                "Unable to decode audio stream (${repRes.exceptionOrNull()?.message ?: "unknown"})"
            },
            status = if (valid) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
        )
        if (rep != null) {
            metadata["Duration"] = formatDurationShort(rep.durationMs)
            metadata["Sample Rate"] = "${rep.sampleRate} Hz"
            metadata["Channels"] = if (rep.channels == 1) "Mono" else "${rep.channels} Channels"
        }
        return OutputValidationReport(
            isValid = valid,
            outcome = if (valid) ValidationOutcome.VERIFIED else ValidationOutcome.FAILED,
            formatLabel = file.extension.uppercase().ifBlank { "WAV" },
            previewKind = PreviewAdapterKind.AUDIO,
            checks = baseChecks,
            metadata = metadata,
            originalSizeBytes = originalSize,
            outputSizeBytes = file.length(),
            durationMs = rep?.durationMs
        )
    }

    private suspend fun validateZip(
        file: File,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        val inspect = fileUtilsEngine.inspectZipArchive(file).getOrNull()
        val ok = inspect != null && inspect.entries.isNotEmpty() && inspect.unsafePathCount == 0
        baseChecks += ValidationCheckItem(
            label = "ZIP Archive Structure & Safety",
            detail = when {
                inspect == null -> "Unable to read ZIP archive."
                inspect.unsafePathCount > 0 -> "Blocked ${inspect.unsafePathCount} unsafe path traversal entry(ies)."
                inspect.entries.isEmpty() -> "ZIP archive contains 0 entries."
                else -> "${inspect.entries.size} entry(ies) · ${PdfValidationAndIo.formatBytes(inspect.totalUncompressedBytes)} uncompressed · Zero path risks"
            },
            status = if (ok) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
        )
        if (inspect != null) {
            metadata["Entries"] = inspect.entries.size.toString()
            metadata["Uncompressed"] = PdfValidationAndIo.formatBytes(inspect.totalUncompressedBytes)
            metadata["Path Safety"] = if (inspect.unsafePathCount == 0) "Verified Safe" else "${inspect.unsafePathCount} Unsafe"
        }
        return OutputValidationReport(
            isValid = ok,
            outcome = if (ok) ValidationOutcome.VERIFIED else ValidationOutcome.FAILED,
            formatLabel = "ZIP",
            previewKind = PreviewAdapterKind.ARCHIVE,
            checks = baseChecks,
            metadata = metadata,
            originalSizeBytes = originalSize,
            outputSizeBytes = file.length()
        )
    }

    private fun validateGzip(
        file: File,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        return try {
            var uncompressedBytes = 0L
            GZIPInputStream(FileInputStream(file)).use { gzis ->
                val buf = ByteArray(8192)
                var n = gzis.read(buf)
                while (n > 0) {
                    uncompressedBytes += n
                    n = gzis.read(buf)
                }
            }
            baseChecks += ValidationCheckItem(
                label = "GZIP Stream CRC & Decompression",
                detail = "Decompressed ${PdfValidationAndIo.formatBytes(uncompressedBytes)} cleanly with valid CRC32.",
                status = ValidationCheckStatus.PASS
            )
            metadata["Format"] = "GZIP"
            metadata["Uncompressed"] = PdfValidationAndIo.formatBytes(uncompressedBytes)
            OutputValidationReport(
                isValid = true,
                outcome = ValidationOutcome.VERIFIED,
                formatLabel = "GZIP",
                previewKind = PreviewAdapterKind.REPORT,
                checks = baseChecks,
                metadata = metadata,
                originalSizeBytes = originalSize,
                outputSizeBytes = file.length()
            )
        } catch (e: Exception) {
            baseChecks += ValidationCheckItem(
                label = "GZIP Stream CRC & Decompression",
                detail = "Corrupt or truncated GZIP stream: ${e.message ?: "invalid header/CRC"}",
                status = ValidationCheckStatus.FAIL
            )
            OutputValidationReport(
                isValid = false,
                outcome = ValidationOutcome.FAILED,
                formatLabel = "GZIP",
                previewKind = PreviewAdapterKind.UNSUPPORTED,
                checks = baseChecks,
                originalSizeBytes = originalSize,
                outputSizeBytes = file.length()
            )
        }
    }

    private fun validateTar(
        file: File,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val metadata = linkedMapOf<String, String>()
        return try {
            var entryCount = 0
            var unsafePaths = 0
            var headerValid = true
            FileInputStream(file).use { fis ->
                val header = ByteArray(512)
                while (true) {
                    val read = fis.read(header)
                    if (read < 512) {
                        if (read > 0) headerValid = false
                        break
                    }
                    if (header.all { it.toInt() == 0 }) break
                    // Verify TAR header checksum (bytes 148..155)
                    val storedChecksum = String(header, 148, 8, Charsets.US_ASCII)
                        .trim('\u0000', ' ')
                        .toIntOrNull(8)
                    var computed = 0
                    for (i in 0 until 512) {
                        computed += if (i in 148..155) 32 else (header[i].toInt() and 0xFF)
                    }
                    if (storedChecksum == null || storedChecksum != computed) {
                        headerValid = false
                        break
                    }
                    val name = String(header, 0, 100, Charsets.UTF_8).substringBefore('\u0000')
                    if (name.startsWith("/") || name.contains("..")) unsafePaths++
                    val sizeOctal = String(header, 124, 12, Charsets.US_ASCII).trim('\u0000', ' ')
                    val entrySize = sizeOctal.toLongOrNull(8) ?: 0L
                    entryCount++
                    val paddedSkip = ((entrySize + 511L) / 512L) * 512L
                    var remaining = paddedSkip
                    while (remaining > 0L) {
                        val skipped = fis.skip(remaining)
                        if (skipped <= 0L) {
                            headerValid = false
                            break
                        }
                        remaining -= skipped
                    }
                    if (!headerValid) break
                }
            }
            val ok = headerValid && entryCount > 0 && unsafePaths == 0
            baseChecks += ValidationCheckItem(
                label = "TAR Archive Header & Safety",
                detail = when {
                    !headerValid -> "Invalid TAR header checksum or truncated archive."
                    unsafePaths > 0 -> "Blocked $unsafePaths unsafe path traversal entry(ies) in TAR."
                    entryCount == 0 -> "TAR archive contains 0 entries."
                    else -> "Verified $entryCount TAR entry(ies) with valid header checksums."
                },
                status = if (ok) ValidationCheckStatus.PASS else ValidationCheckStatus.FAIL
            )
            metadata["Format"] = "TAR"
            metadata["Entries"] = entryCount.toString()
            OutputValidationReport(
                isValid = ok,
                outcome = if (ok) ValidationOutcome.VERIFIED else ValidationOutcome.FAILED,
                formatLabel = "TAR",
                previewKind = PreviewAdapterKind.REPORT,
                checks = baseChecks,
                metadata = metadata,
                originalSizeBytes = originalSize,
                outputSizeBytes = file.length()
            )
        } catch (e: Exception) {
            baseChecks += ValidationCheckItem("TAR Archive Header", "Failed to read TAR: ${e.message}", ValidationCheckStatus.FAIL)
            OutputValidationReport(
                isValid = false,
                outcome = ValidationOutcome.FAILED,
                formatLabel = "TAR",
                previewKind = PreviewAdapterKind.UNSUPPORTED,
                checks = baseChecks,
                originalSizeBytes = originalSize,
                outputSizeBytes = file.length()
            )
        }
    }

    private fun validateUnsupportedFormat(
        file: File,
        ext: String,
        originalSize: Long?,
        baseChecks: MutableList<ValidationCheckItem>
    ): OutputValidationReport {
        val label = ext.uppercase().ifBlank { "UNKNOWN" }
        baseChecks += ValidationCheckItem(
            label = "Format Verification",
            detail = "No structural validator exists for .$label files. Cannot mark this format as verified.",
            status = ValidationCheckStatus.UNSUPPORTED
        )
        return OutputValidationReport(
            isValid = false,
            outcome = ValidationOutcome.UNSUPPORTED,
            formatLabel = label,
            previewKind = PreviewAdapterKind.UNSUPPORTED,
            checks = baseChecks,
            metadata = mapOf("Format" to "$label (Unverified)"),
            originalSizeBytes = originalSize,
            outputSizeBytes = file.length()
        )
    }

    private fun parseSecureXml(bytes: ByteArray): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    private fun formatDurationShort(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        val tenths = (ms % 1000L) / 100L
        return if (min > 0) "${min}m ${sec}s" else "${sec}.${tenths}s"
    }
}
