package com.example.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DecimalFormat

object PdfValidationAndIo {

    private val bitmapCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        ((Runtime.getRuntime().maxMemory() / 1024).toInt() / 8).coerceIn(8 * 1024, 64 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun clearRenderCache() {
        bitmapCache.evictAll()
    }

    /**
     * Atomically saves a PDDocument to a temporary sibling file, validates by reopening and
     * verifying page count & readability, then moves it to [targetFile]. Never corrupts originals.
     */
    fun saveAndValidate(
        document: PDDocument,
        targetFile: File,
        passwordForValidation: String = ""
    ): Int {
        targetFile.parentFile?.mkdirs()
        val tempFile = File(targetFile.parentFile, ".tmp_${System.currentTimeMillis()}_${targetFile.name}")
        try {
            document.save(tempFile)
            check(tempFile.exists() && tempFile.length() > 0L) {
                "Generated PDF file is empty."
            }
            val verifiedPages = PDDocument.load(tempFile, passwordForValidation).use { checkDoc ->
                check(checkDoc.numberOfPages > 0) { "Generated PDF contains zero pages." }
                checkDoc.numberOfPages
            }
            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            return verifiedPages
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            throw e
        }
    }

    /**
     * Parses expressions like "1-3, 5, 8-10" into 0-based unique page indices in order.
     */
    fun parsePageSelection(spec: String, totalPages: Int): List<Int> {
        if (totalPages <= 0) return emptyList()
        val trimmed = spec.trim()
        if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) {
            return (0 until totalPages).toList()
        }
        if (trimmed.equals("odd", ignoreCase = true)) {
            return (0 until totalPages).filter { it % 2 == 0 }
        }
        if (trimmed.equals("even", ignoreCase = true)) {
            return (0 until totalPages).filter { it % 2 == 1 }
        }
        val result = mutableListOf<Int>()
        val tokens = trimmed.split(",", ";")
        for (raw in tokens) {
            val part = raw.trim()
            if (part.isEmpty()) continue
            if (part.contains("-")) {
                val bounds = part.split("-", limit = 2)
                val start = (bounds[0].trim().toIntOrNull() ?: 1).coerceIn(1, totalPages)
                val end = (bounds[1].trim().toIntOrNull() ?: totalPages).coerceIn(1, totalPages)
                val range = if (start <= end) start..end else start downTo end
                for (p in range) result.add(p - 1)
            } else {
                val single = part.toIntOrNull()
                if (single != null && single in 1..totalPages) {
                    result.add(single - 1)
                }
            }
        }
        return result.distinct()
    }

    /**
     * Renders a single page safely using Android's native PdfRenderer (fast, low memory) with
     * automatic PDFBox PDFRenderer fallback for password-protected or non-standard streams.
     */
    suspend fun renderPageBitmap(
        file: File,
        pageIndex: Int,
        targetWidthPx: Int = 720,
        password: String = ""
    ): Bitmap? = withContext(Dispatchers.IO) {
        val cacheKey = "${file.absolutePath}_${file.lastModified()}_${pageIndex}_$targetWidthPx"
        bitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return@withContext it }

        val clampedWidth = targetWidthPx.coerceIn(120, 2200)
        // Prefer Android native PdfRenderer when no password is needed
        if (password.isEmpty() && file.exists()) {
            try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        if (pageIndex in 0 until renderer.pageCount) {
                            renderer.openPage(pageIndex).use { page ->
                                val scale = clampedWidth.toFloat() / page.width.coerceAtLeast(1)
                                val h = (page.height * scale).toInt().coerceIn(120, 3200)
                                val bmp = Bitmap.createBitmap(clampedWidth, h, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bitmapCache.put(cacheKey, bmp)
                                return@withContext bmp
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Fall back to PDFBox renderer
            }
        }

        // PDFBox fallback (supports password-protected PDFs and JVM/Robolectric tests)
        return@withContext try {
            PDDocument.load(file, password).use { doc ->
                if (pageIndex !in 0 until doc.numberOfPages) return@use null
                val box = doc.getPage(pageIndex).cropBox ?: doc.getPage(pageIndex).mediaBox
                val dpi = ((clampedWidth / box.width.coerceAtLeast(1f)) * 72f).coerceIn(36f, 240f)
                val renderer = PDFRenderer(doc)
                val bmp = renderer.renderImageWithDPI(pageIndex, dpi, ImageType.RGB)
                bitmapCache.put(cacheKey, bmp)
                bmp
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Strips characters unsupported by PDF standard WinAnsi Type1 fonts to guarantee clean rendering.
     */
    fun sanitizeWinAnsi(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when {
                ch == '\t' -> sb.append("    ")
                ch == '\u2013' || ch == '\u2014' -> sb.append('-')
                ch == '\u2018' || ch == '\u2019' -> sb.append('\'')
                ch == '\u201C' || ch == '\u201D' -> sb.append('"')
                ch == '\u2022' -> sb.append('*')
                ch == '\u20AC' -> sb.append("EUR ")
                ch == '\u20B9' -> sb.append("INR ")
                ch == '\u00A3' -> sb.append("GBP ")
                ch == '\u00A5' -> sb.append("JPY ")
                ch.code in 32..126 || ch.code in 160..255 -> sb.append(ch)
                else -> sb.append(' ')
            }
        }
        return sb.toString()
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val df = DecimalFormat("#.##")
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "${df.format(kb)} KB"
        val mb = kb / 1024.0
        if (mb < 1024.0) return "${df.format(mb)} MB"
        return "${df.format(mb / 1024.0)} GB"
    }

    fun checkHasDigitalSignatures(file: File, password: String = ""): Boolean {
        return try {
            PDDocument.load(file, password).use { it.signatureDictionaries.isNotEmpty() }
        } catch (_: Exception) {
            false
        }
    }
}
