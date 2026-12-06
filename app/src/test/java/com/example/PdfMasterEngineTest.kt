package com.example

import com.example.domain.model.*
import com.example.engine.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PdfMasterEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var pageEngine: PdfPageEngine
    private lateinit var editFormEngine: PdfEditAndFormEngine
    private lateinit var optSecEngine: PdfOptimizeSecurityEngine
    private lateinit var signCleanEngine: PdfSignPersonalizeCleanupEngine

    @Before
    fun setUp() {
        pageEngine = PdfPageEngine()
        editFormEngine = PdfEditAndFormEngine()
        optSecEngine = PdfOptimizeSecurityEngine()
        signCleanEngine = PdfSignPersonalizeCleanupEngine()
    }

    private fun createSimplePdf(name: String, pageCount: Int = 1): File {
        val file = File(tempFolder.root, name)
        PDDocument().use { doc ->
            repeat(pageCount) {
                doc.addPage(PDPage(PDRectangle.A4))
            }
            doc.save(file)
        }
        return file
    }

    @Test
    fun catalogContainsAll42NumberedToolsAcrossAll8Categories() {
        assertEquals(42, PdfToolId.entries.size)
        assertEquals((1..42).toList(), PdfToolId.entries.map { it.number })
        assertEquals(8, ToolCategory.entries.size)
        ToolCategory.entries.forEach { cat ->
            assertTrue("Category ${cat.title} should have tools", PdfToolId.entries.any { it.category == cat })
        }
    }

    @Test
    fun pageSelectionParserHandlesRangesOddEvenAndBounds() {
        assertEquals(listOf(0, 1, 2, 3, 4), PdfValidationAndIo.parsePageSelection("all", 5))
        assertEquals(listOf(0, 2, 3, 4), PdfValidationAndIo.parsePageSelection("1, 3-5", 6))
        assertEquals(listOf(0, 2, 4), PdfValidationAndIo.parsePageSelection("odd", 5))
        assertEquals(listOf(1, 3), PdfValidationAndIo.parsePageSelection("even", 5))
        assertEquals(emptyList<Int>(), PdfValidationAndIo.parsePageSelection("all", 0))
    }

    @Test
    fun mergeSplitDeleteReorderExtractRotateCropWorkEndToEnd() = runBlocking {
        val doc1 = createSimplePdf("doc1.pdf", pageCount = 1)
        val doc2 = createSimplePdf("doc2.pdf", pageCount = 2)

        // Merge (1 + 2 = 3 pages)
        val merged = File(tempFolder.root, "merged.pdf")
        val mergedFile = pageEngine.mergePdfs(
            listOf(
                MergeSourceSpec(doc1.absolutePath, doc1.name, "all"),
                MergeSourceSpec(doc2.absolutePath, doc2.name, "all")
            ),
            merged
        ) {}
        assertTrue(mergedFile.exists())
        PDDocument.load(mergedFile).use { assertEquals(3, it.numberOfPages) }

        // Split every page -> 3 single-page PDFs
        val splitParts = pageEngine.splitPdf(
            merged,
            outputFileProvider = { label -> File(tempFolder.root, "split_$label.pdf") },
            mode = SplitMode.EVERY_PAGE
        ) {}
        assertEquals(3, splitParts.size)

        // Delete middle page -> 2 pages
        val deleted = File(tempFolder.root, "deleted.pdf")
        assertEquals(2, pageEngine.deletePages(merged, deleted, setOf(1)))

        // Reorder -> 3 pages
        val reordered = File(tempFolder.root, "reordered.pdf")
        assertEquals(3, pageEngine.reorderPages(merged, reordered, listOf(2, 0, 1)))

        // Extract -> 2 pages
        val extracted = File(tempFolder.root, "extracted.pdf")
        assertEquals(2, pageEngine.extractPages(merged, extracted, "1,3"))

        // Rotate -> verify exact degrees
        val rotated = File(tempFolder.root, "rotated.pdf")
        assertEquals(3, pageEngine.rotatePages(merged, rotated, mapOf(0 to 90, 1 to 180)))
        PDDocument.load(rotated).use { pd ->
            assertEquals(90, pd.getPage(0).rotation)
            assertEquals(180, pd.getPage(1).rotation)
        }

        // Crop -> non-destructive CropBox smaller than MediaBox
        val cropped = File(tempFolder.root, "cropped.pdf")
        assertEquals(3, pageEngine.cropPages(merged, cropped, listOf(0), 0.1f, 0.1f, 0.1f, 0.1f))
        PDDocument.load(cropped).use { pd ->
            val p = pd.getPage(0)
            assertTrue(p.cropBox.width < p.mediaBox.width)
            assertTrue(p.cropBox.height < p.mediaBox.height)
        }
    }

    @Test
    fun metadataSecurityRepairAndCleanupWorkEndToEnd() = runBlocking {
        val src = createSimplePdf("sec_src.pdf", pageCount = 2)

        // Metadata update & read back
        val metaOut = File(tempFolder.root, "meta.pdf")
        editFormEngine.updateDocumentMetadata(src, metaOut, "Master Title", "Jane Doe", "Contracts", "pdf,offline", "PDF Master")
        val meta = editFormEngine.readDocumentInfo(metaOut)
        assertEquals("Master Title", meta.title)
        assertEquals("Jane Doe", meta.author)
        assertEquals("Contracts", meta.subject)
        assertEquals(2, meta.pageCount)

        // Protect & Unlock with AES-128
        val protectedFile = File(tempFolder.root, "protected.pdf")
        optSecEngine.protectPdf(metaOut, protectedFile, userOpenPassword = "user123", ownerPermissionPassword = "owner456")
        val lockedMeta = editFormEngine.readDocumentInfo(protectedFile, password = "user123")
        assertTrue(lockedMeta.isEncrypted)

        val unlockedFile = File(tempFolder.root, "unlocked.pdf")
        assertEquals(2, optSecEngine.unlockPdf(protectedFile, unlockedFile, password = "user123"))
        assertFalse(editFormEngine.readDocumentInfo(unlockedFile).isEncrypted)

        // Repair & Verify Signatures (unsigned doc)
        val repaired = File(tempFolder.root, "repaired.pdf")
        val repairRep = optSecEngine.repairPdf(unlockedFile, repaired) {}
        assertNotNull(repairRep.outputPath)
        assertEquals(2, repairRep.recoveredPages)
        assertTrue(optSecEngine.verifySignatures(repaired).isEmpty())

        // Clean metadata & hidden info
        val cleaned = File(tempFolder.root, "cleaned.pdf")
        val (cleanPages, actions) = signCleanEngine.cleanDocument(repaired, cleaned)
        assertEquals(2, cleanPages)
        assertTrue(actions.isNotEmpty())
        val cleanedMeta = editFormEngine.readDocumentInfo(cleaned)
        assertEquals("", cleanedMeta.author)
        assertEquals("", cleanedMeta.title)
    }

    @Test
    fun businessDocumentBigDecimalCalculationsAreExact() {
        val draft = BusinessDocumentData(
            docType = BusinessDocType.INVOICE,
            documentNumber = "INV-2026-001",
            businessName = "Acme Studio LLC",
            customerName = "Northwind Corp",
            currencySymbol = "$",
            discountPercent = "10",
            taxPercent = "8",
            items = listOf(
                BusinessLineItem("1", "PDF Engineering", "2", "100.00"),
                BusinessLineItem("2", "Audit Consulting", "1", "50.00")
            )
        )
        // Subtotal = 250.00, Discount 10% = 25.00 -> Taxable 225.00, Tax 8% = 18.00 -> Grand Total = 243.00
        assertEquals("250.00", draft.subtotal().toPlainString())
        assertEquals("25.00", draft.discountAmount().toPlainString())
        assertEquals("225.00", draft.taxableSubtotal().toPlainString())
        assertEquals("18.00", draft.taxAmount().toPlainString())
        assertEquals("243.00", draft.grandTotal().toPlainString())
        assertEquals("$243.00", draft.formatMoney(draft.grandTotal()))
        assertEquals(3, BusinessDocType.entries.size)
        assertEquals(3, BusinessTemplateStyle.entries.size)
    }
}
