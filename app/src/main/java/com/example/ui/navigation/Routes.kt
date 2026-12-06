package com.example.ui.navigation

import kotlinx.serialization.Serializable

sealed interface AppRoute {
    // Primary Adaptive Top-Level Destinations
    @Serializable data object Home : AppRoute
    @Serializable data object Tools : AppRoute
    @Serializable data object Files : AppRoute
    @Serializable data object Projects : AppRoute
    @Serializable data object Workflows : AppRoute
    @Serializable data object Queue : AppRoute
    @Serializable data object Settings : AppRoute

    // Specialized PDF Destinations
    @Serializable data class Reader(val docId: Long = -1L, val filePath: String = "") : AppRoute
    @Serializable data class Editor(val docId: Long = -1L, val filePath: String = "") : AppRoute
    @Serializable data class Scanner(val autoOcr: Boolean = false) : AppRoute
    @Serializable data class Compare(val docAId: Long = -1L, val docBId: Long = -1L) : AppRoute
    @Serializable data class BusinessEditor(val docType: String = "INVOICE", val draftId: Long = -1L) : AppRoute
    @Serializable data class ToolWorkspace(val toolId: String, val docId: Long = -1L) : AppRoute

    // New All-in-One Studio Destinations
    @Serializable data class ProjectDetail(val projectId: Long) : AppRoute
    @Serializable data class ImageStudio(val docId: Long = -1L, val initialMode: String = "ADJUST") : AppRoute
    @Serializable data class VideoStudio(val docId: Long = -1L, val initialMode: String = "TRIM") : AppRoute
    @Serializable data class AudioStudio(val docId: Long = -1L, val initialMode: String = "EDIT") : AppRoute
    @Serializable data class DocumentStudio(val docId: Long = -1L, val initialMode: String = "RICH") : AppRoute
    @Serializable data class SpreadsheetStudio(val docId: Long = -1L, val initialMode: String = "WORKBOOK") : AppRoute
    @Serializable data class PresentationStudio(val docId: Long = -1L, val initialMode: String = "DECK") : AppRoute
    @Serializable data class FileUtilities(val initialMode: String = "ZIP", val docId: Long = -1L) : AppRoute
}
