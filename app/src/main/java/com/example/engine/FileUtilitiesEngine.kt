package com.example.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ZipEntrySummary(
    val name: String,
    val uncompressedBytes: Long,
    val compressedBytes: Long,
    val isDirectory: Boolean,
    val isSafePath: Boolean
)

data class ZipInspectionReport(
    val archiveName: String,
    val archiveBytes: Long,
    val entries: List<ZipEntrySummary>,
    val totalUncompressedBytes: Long,
    val unsafePathCount: Int
)

data class FileChecksumReport(
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val md5: String
)

class FileUtilitiesEngine {

    suspend fun createZipArchive(
        sourceFiles: List<File>,
        outputZip: File,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val validFiles = sourceFiles.filter { it.exists() && it.isFile }
            require(validFiles.isNotEmpty()) { "Select at least one valid file to archive." }

            val usedNames = mutableSetOf<String>()
            ZipOutputStream(FileOutputStream(outputZip)).use { zos ->
                val buffer = ByteArray(16 * 1024)
                validFiles.forEachIndexed { idx, file ->
                    var entryName = file.name
                    var suffix = 1
                    while (!usedNames.add(entryName)) {
                        entryName = "${file.nameWithoutExtension}_$suffix.${file.extension}"
                        suffix++
                    }
                    zos.putNextEntry(ZipEntry(entryName))
                    FileInputStream(file).use { input ->
                        var read = input.read(buffer)
                        while (read > 0) {
                            zos.write(buffer, 0, read)
                            read = input.read(buffer)
                        }
                    }
                    zos.closeEntry()
                    onProgress((idx + 1).toFloat() / validFiles.size)
                }
            }
            outputZip
        }
    }

    suspend fun inspectZipArchive(zipFile: File): Result<ZipInspectionReport> = withContext(Dispatchers.IO) {
        runCatching {
            require(zipFile.exists() && zipFile.length() > 0) { "ZIP archive file not found." }
            val entries = mutableListOf<ZipEntrySummary>()
            var totalUncompressed = 0L
            var unsafeCount = 0

            ZipInputStream(FileInputStream(zipFile)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val safe = isSafeZipEntryName(entry.name)
                    if (!safe) unsafeCount++
                    // Drain entry if size is unknown (-1) to compute exact size & verify CRC
                    var measuredSize = entry.size
                    if (measuredSize < 0 && !entry.isDirectory) {
                        var sum = 0L
                        val buf = ByteArray(8192)
                        var r = zis.read(buf)
                        while (r > 0) {
                            sum += r
                            r = zis.read(buf)
                        }
                        measuredSize = sum
                    }
                    totalUncompressed += measuredSize.coerceAtLeast(0L)
                    entries += ZipEntrySummary(
                        name = entry.name,
                        uncompressedBytes = measuredSize.coerceAtLeast(0L),
                        compressedBytes = entry.compressedSize.coerceAtLeast(0L),
                        isDirectory = entry.isDirectory,
                        isSafePath = safe
                    )
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            ZipInspectionReport(
                archiveName = zipFile.name,
                archiveBytes = zipFile.length(),
                entries = entries,
                totalUncompressedBytes = totalUncompressed,
                unsafePathCount = unsafeCount
            )
        }
    }

    /**
     * Safely extracts ZIP entries into destDir with strict Zip Slip path-traversal protection.
     * Rejects any entry attempting to escape destDir via "../" or absolute paths.
     */
    suspend fun extractZipArchiveSafely(
        zipFile: File,
        destDir: File,
        maxExtractBytes: Long = 512L * 1024 * 1024
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        runCatching {
            destDir.mkdirs()
            val canonicalDest = destDir.canonicalPath + File.separator
            val extractedFiles = mutableListOf<File>()
            var totalWritten = 0L

            ZipInputStream(FileInputStream(zipFile)).use { zis ->
                val buffer = ByteArray(16 * 1024)
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!isSafeZipEntryName(entry.name)) {
                        throw SecurityException("Blocked unsafe ZIP path traversal entry: ${entry.name}")
                    }
                    val target = File(destDir, entry.name)
                    val canonicalTarget = target.canonicalPath
                    if (!canonicalTarget.startsWith(canonicalDest)) {
                        throw SecurityException("Blocked Zip Slip escape attempt: ${entry.name}")
                    }

                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            var read = zis.read(buffer)
                            while (read > 0) {
                                totalWritten += read
                                if (totalWritten > maxExtractBytes) {
                                    throw IllegalStateException("Archive exceeds safe extraction size limit.")
                                }
                                out.write(buffer, 0, read)
                                read = zis.read(buffer)
                            }
                        }
                        extractedFiles += target
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            extractedFiles
        }
    }

    suspend fun computeChecksums(file: File): Result<FileChecksumReport> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.exists() && file.isFile) { "File not found." }
            val sha256Digest = MessageDigest.getInstance("SHA-256")
            val md5Digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(16 * 1024)
            FileInputStream(file).use { input ->
                var read = input.read(buffer)
                while (read > 0) {
                    sha256Digest.update(buffer, 0, read)
                    md5Digest.update(buffer, 0, read)
                    read = input.read(buffer)
                }
            }
            FileChecksumReport(
                fileName = file.name,
                sizeBytes = file.length(),
                sha256 = sha256Digest.digest().joinToString("") { "%02x".format(it) },
                md5 = md5Digest.digest().joinToString("") { "%02x".format(it) }
            )
        }
    }

    fun verifyExpectedChecksum(report: FileChecksumReport, expectedHex: String): Boolean {
        val clean = expectedHex.trim().lowercase().replace(Regex("\\s+"), "")
        if (clean.isEmpty()) return false
        return report.sha256.equals(clean, ignoreCase = true) || report.md5.equals(clean, ignoreCase = true)
    }

    fun isSafeZipEntryName(name: String): Boolean {
        if (name.isBlank()) return false
        if (name.startsWith("/") || name.startsWith("\\")) return false
        if (name.contains("..")) {
            val segments = name.replace('\\', '/').split('/')
            if (segments.any { it == ".." }) return false
        }
        return true
    }
}
