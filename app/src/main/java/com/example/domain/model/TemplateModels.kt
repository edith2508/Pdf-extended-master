package com.example.domain.model

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class TemplateCategory(val label: String) {
    DOCUMENT("Documents"),
    SPREADSHEET("Spreadsheets"),
    PRESENTATION("Presentations"),
    PDF_LAYOUT("PDF Layouts"),
    EXPORT_CONFIG("Export Presets")
}

/**
 * Editable local template persisted offline in Forge Studio 2.2.
 * Always stores actual editable document/workbook/deck/config JSON structures — never static screenshots.
 */
@Serializable
data class StudioTemplateRecord(
    val id: String = "tpl_${UUID.randomUUID().toString().take(10)}",
    val name: String,
    val category: TemplateCategory,
    val description: String = "",
    val isBuiltIn: Boolean = false,
    val payloadJson: String,
    val tags: List<String> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis()
)
