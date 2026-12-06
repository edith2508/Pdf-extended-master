package com.example.domain.model

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.math.RoundingMode

@Serializable
enum class BusinessDocType(val title: String, val numberPrefix: String) {
    INVOICE("Invoice", "INV-"),
    RECEIPT("Receipt", "RCP-"),
    QUOTE("Quotation", "QT-")
}

@Serializable
enum class BusinessTemplateStyle(val label: String, val tagline: String) {
    EXECUTIVE_SLATE("Executive Slate", "Deep ink header band & precision grid"),
    EDITORIAL_MINIMAL("Editorial Minimal", "Clean vermilion accent & airy spacing"),
    CLASSIC_LEDGER("Classic Ledger", "Formal double-ruled accounting table")
}

@Serializable
data class BusinessLineItem(
    val id: String,
    val description: String = "",
    val quantity: String = "1",
    val unitPrice: String = "0.00"
) {
    fun lineTotal(): BigDecimal {
        val qty = quantity.toBigDecimalOrNull() ?: BigDecimal.ZERO
        val price = unitPrice.toBigDecimalOrNull() ?: BigDecimal.ZERO
        return qty.multiply(price).setScale(2, RoundingMode.HALF_UP)
    }
}

@Serializable
data class BusinessDocumentData(
    val docType: BusinessDocType = BusinessDocType.INVOICE,
    val documentNumber: String = "",
    val issueDate: String = "",
    val secondaryDate: String = "", // Due date for Invoice, Expiry date for Quote
    val currencySymbol: String = "$",
    val currencyCode: String = "USD",
    val template: BusinessTemplateStyle = BusinessTemplateStyle.EXECUTIVE_SLATE,
    // Business Info
    val businessName: String = "",
    val businessAddress: String = "",
    val businessEmail: String = "",
    val businessPhone: String = "",
    val businessTaxId: String = "",
    val logoPath: String? = null,
    // Customer Info
    val customerName: String = "",
    val customerAddress: String = "",
    val customerEmail: String = "",
    val customerPhone: String = "",
    // Line Items & Financials
    val items: List<BusinessLineItem> = listOf(
        BusinessLineItem(id = "item_1", description = "", quantity = "1", unitPrice = "")
    ),
    val discountPercent: String = "0",
    val taxPercent: String = "0",
    // Receipt-specific
    val paymentMethod: String = "",
    val amountPaid: String = "",
    val signaturePath: String? = null,
    val signedByName: String = "",
    // Notes & Payment Info
    val paymentDetails: String = "",
    val notes: String = "",
    val terms: String = ""
) {
    fun subtotal(): BigDecimal = items.fold(BigDecimal.ZERO) { acc, item -> acc.add(item.lineTotal()) }
        .setScale(2, RoundingMode.HALF_UP)

    fun discountAmount(): BigDecimal {
        val rate = (discountPercent.toBigDecimalOrNull() ?: BigDecimal.ZERO)
            .coerceIn(BigDecimal.ZERO, BigDecimal(100))
        return subtotal().multiply(rate)
            .divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
    }

    fun taxableSubtotal(): BigDecimal = subtotal().subtract(discountAmount()).max(BigDecimal.ZERO)

    fun taxAmount(): BigDecimal {
        val rate = (taxPercent.toBigDecimalOrNull() ?: BigDecimal.ZERO)
            .coerceIn(BigDecimal.ZERO, BigDecimal(100))
        return taxableSubtotal().multiply(rate)
            .divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
    }

    fun grandTotal(): BigDecimal = taxableSubtotal().add(taxAmount()).setScale(2, RoundingMode.HALF_UP)

    fun effectiveAmountPaid(): BigDecimal =
        amountPaid.toBigDecimalOrNull()?.setScale(2, RoundingMode.HALF_UP) ?: grandTotal()

    fun formatMoney(value: BigDecimal): String = "$currencySymbol${value.setScale(2, RoundingMode.HALF_UP)}"
}
