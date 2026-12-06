package com.example

import com.example.domain.model.*
import com.example.engine.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.sin
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ForgeStudioEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun unifiedCatalog_naturalLanguageSearch_matchesExpectedStudios() {
        val smallerImg = UnifiedStudioCatalog.search("make image smaller")
        assertTrue(smallerImg.any { it.id == "img_compress" })

        val cutVid = UnifiedStudioCatalog.search("cut video")
        assertTrue(cutVid.any { it.id == "vid_trim" })

        val zipFiles = UnifiedStudioCatalog.search("zip files")
        assertTrue(zipFiles.any { it.id == "util_zip" })

        val redactPdf = UnifiedStudioCatalog.search("redact pdf")
        assertTrue(redactPdf.any { it.id == "pdf_${PdfToolId.SECURE_REDACT.name}" })
    }

    @Test
    fun fileUtilities_zipRoundTrip_andZipSlipBlocked_andChecksumVerified() = runBlocking {
        val utils = FileUtilitiesEngine()
        val f1 = tempFolder.newFile("alpha.txt").apply { writeText("Hello Forge Studio!") }
        val f2 = tempFolder.newFile("beta.md").apply { writeText("# Notes\nOffline productivity.") }
        val outZip = File(tempFolder.root, "bundle.zip")

        val created = utils.createZipArchive(listOf(f1, f2), outZip).getOrThrow()
        assertTrue(created.exists() && created.length() > 0)

        val inspection = utils.inspectZipArchive(created).getOrThrow()
        assertEquals(2, inspection.entries.size)
        assertEquals(0, inspection.unsafePathCount)

        val extractDir = tempFolder.newFolder("extracted")
        val extracted = utils.extractZipArchiveSafely(created, extractDir).getOrThrow()
        assertEquals(2, extracted.size)
        assertEquals("Hello Forge Studio!", File(extractDir, "alpha.txt").readText())

        // Verify SHA-256 & MD5 checksum verification
        val hashReport = utils.computeChecksums(f1).getOrThrow()
        assertEquals(64, hashReport.sha256.length)
        assertEquals(32, hashReport.md5.length)
        assertTrue(utils.verifyExpectedChecksum(hashReport, hashReport.sha256.uppercase()))
        assertTrue(utils.verifyExpectedChecksum(hashReport, hashReport.md5))
        assertFalse(utils.verifyExpectedChecksum(hashReport, "0000deadbeef"))

        // Verify Zip Slip path traversal attack is strictly blocked
        val maliciousZip = File(tempFolder.root, "evil.zip")
        ZipOutputStream(FileOutputStream(maliciousZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../../outside.txt"))
            zos.write("attack".toByteArray())
            zos.closeEntry()
        }
        val evilInspect = utils.inspectZipArchive(maliciousZip).getOrThrow()
        assertEquals(1, evilInspect.unsafePathCount)
        val evilExtract = utils.extractZipArchiveSafely(maliciousZip, tempFolder.newFolder("safe_dest"))
        assertTrue(evilExtract.isFailure)
    }

    @Test
    fun documentTextEngine_cleanDiffSummarizeAndExportDocxPdf() = runBlocking {
        val engine = DocumentTextStudioEngine()
        val raw = "#  Quarterly Report\n\n* First item  \n* First item\n\nContact ops@forgestudio.local by 2026-12-01 for $1,450.00 invoice review. The offline architecture guarantees full privacy across all PDF and media workflows. Local processing avoids cloud uploads completely."

        val cleaned = engine.cleanText(raw, removeDuplicateLines = true)
        assertFalse(cleaned.contains("* First item\n* First item"))

        val stats = engine.computeStats(cleaned)
        assertTrue(stats.words > 20)
        assertTrue(stats.estimatedReadMinutes >= 1)

        val diff = engine.computeTextDiff("Line A\nLine B\nLine C", "Line A\nLine B modified\nLine C\nLine D")
        assertEquals(2, diff.addedCount)
        assertEquals(1, diff.removedCount)
        assertEquals(2, diff.unchangedCount)

        val analysis = engine.analyzeAndSummarizeLocally(raw, maxSentences = 2)
        assertTrue(analysis.summarySentences.isNotEmpty())
        assertTrue(analysis.emails.contains("ops@forgestudio.local"))
        assertTrue(analysis.dates.contains("2026-12-01"))
        assertTrue(analysis.currencyAmounts.contains("$1,450.00"))

        val outDocx = File(tempFolder.root, "report.docx")
        engine.exportTextToDocx(cleaned, outDocx, "Quarterly Report").getOrThrow()
        assertTrue(outDocx.exists() && outDocx.length() > 200)

        val outPdf = File(tempFolder.root, "report.pdf")
        val pages = engine.exportTextToPdf(cleaned, outPdf, "Quarterly Report").getOrThrow()
        assertTrue(pages >= 1 && outPdf.exists() && outPdf.length() > 200)
    }

    @Test
    fun audioStudioEngine_pcmDspAndWavRoundTrip() {
        val audio = AudioStudioEngine()
        val sampleRate = 16000
        val totalSamples = sampleRate * 2 // 2 seconds mono
        // 0.25s silence + 1.5s 440Hz sine at 40% amplitude + 0.25s silence
        val pcmSamples = ShortArray(totalSamples) { i ->
            if (i < sampleRate / 4 || i >= totalSamples - sampleRate / 4) 0
            else (sin(2.0 * PI * 440.0 * i / sampleRate) * 12000.0).toInt().toShort()
        }
        val orig = PcmAudioBuffer(sampleRate = sampleRate, channels = 1, samples = pcmSamples)

        val wavFile = File(tempFolder.root, "tone.wav")
        audio.writeWavPcm(orig, wavFile)
        val decoded = audio.readWavPcm(wavFile)
        assertEquals(orig.sampleRate, decoded.sampleRate)
        assertEquals(orig.samples.size, decoded.samples.size)

        val peaks = audio.computeWaveformPeaks(decoded, 32)
        assertEquals(32, peaks.size)

        val trimmedSilence = audio.trimSilencePcm(decoded)
        assertTrue(trimmedSilence.durationMs < decoded.durationMs)

        val normalized = audio.normalizePcm(trimmedSilence)
        val maxAfterNorm = normalized.samples.maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue(maxAfterNorm > 28000)

        val (part1, part2) = audio.splitPcm(decoded, 1000L)
        val merged = audio.mergePcm(listOf(part1, part2))
        assertEquals(decoded.samples.size, merged.samples.size)

        val faster = audio.changeSpeedPcm(decoded, 2.0f)
        assertTrue(faster.durationMs in 950L..1050L)
    }

    @Test
    fun pdfAdvancedAndWorkflowEngine_csvNUpAuditAndPipelineValidation() = runBlocking {
        val adv = PdfAdvancedStudioEngine()
        val pageEngine = PdfPageEngine()
        val optSecEngine = PdfOptimizeSecurityEngine()
        val signCleanEngine = PdfSignPersonalizeCleanupEngine()
        val workflowEngine = WorkflowEngine(pageEngine, optSecEngine, signCleanEngine, ImageStudioEngine())

        // 1. CSV -> PDF -> CSV + Accessibility Audit + N-Up
        val csvFile = tempFolder.newFile("metrics.csv").apply {
            writeText("Item,Quarter,Revenue\nStudio Pro,Q1,12500\nPDF Pack,Q2,18400\nMedia Kit,Q3,22100\n")
        }
        val tablePdf = File(tempFolder.root, "metrics.pdf")
        val tablePages = adv.csvToPdf(csvFile, tablePdf, "Metrics").getOrThrow()
        assertEquals(1, tablePages)

        val exportedCsv = File(tempFolder.root, "metrics_out.csv")
        val rowCount = adv.pdfToCsv(tablePdf, exportedCsv).getOrThrow()
        assertTrue(rowCount >= 2)

        val audit = adv.auditPdfAccessibility(tablePdf).getOrThrow()
        assertEquals(1, audit.pageCount)
        assertTrue(audit.checks.isNotEmpty())
        assertTrue(audit.scannedPagesWithoutText.isEmpty())

        val nupPdf = File(tempFolder.root, "metrics_2up.pdf")
        val sheets = adv.createNUpPdf(tablePdf, nupPdf, pagesPerSheet = 2).getOrThrow()
        assertEquals(1, sheets)
        assertTrue(nupPdf.exists() && nupPdf.length() > 200)

        // 2. Workflow validation + multi-step PDF execution
        val invalid = workflowEngine.validatePipeline(
            "PDF",
            listOf(WorkflowStepConfig("bad", WorkflowStepType.IMG_RESIZE, "1200"))
        )
        assertFalse(invalid.isValid)

        val validSteps = listOf(
            WorkflowStepConfig("s1", WorkflowStepType.PDF_WATERMARK, "FORGE"),
            WorkflowStepConfig("s2", WorkflowStepType.PDF_PAGE_NUMBERS),
            WorkflowStepConfig("s3", WorkflowStepType.PDF_SCRUB_METADATA)
        )
        assertTrue(workflowEngine.validatePipeline("PDF", validSteps).isValid)

        val runRes = workflowEngine.executeWorkflow(
            inputFile = tablePdf,
            inputCategory = "PDF",
            steps = validSteps,
            tempFileProvider = { prefix, ext -> File(tempFolder.root, "${prefix}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { base, ext -> File(tempFolder.root, "${base}.$ext") }
        ).getOrThrow()
        assertEquals(3, runRes.stepsExecuted)
        assertTrue(runRes.outputFile.exists() && runRes.outputFile.length() > 200)
    }
}
