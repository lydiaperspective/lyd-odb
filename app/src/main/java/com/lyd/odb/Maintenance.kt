package com.lyd.odb

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class MaintenanceKind { ORDER, SERVICE }
data class PartLine(
    val id: String = UUID.randomUUID().toString(), val name: String,
    val link: String = "", val quantity: Int = 1, val unitCents: Long? = null
) {
    val totalCents: Long? get() = unitCents?.let { it * quantity }
}
data class MaintenanceSource(val kind: String, val reference: String, val detail: String)
data class MaintenanceRecord(
    val id: String = UUID.randomUUID().toString(),
    val kind: MaintenanceKind,
    val title: String,
    val notes: String = "",
    val created: Instant = Instant.now(),
    val serviceDate: LocalDate? = null,
    val odometerKm: Long? = null,
    val completedAt: Instant? = null,
    val source: MaintenanceSource? = null,
    val parts: List<PartLine> = emptyList(),
    val laborCents: Long = 0,
    val otherCents: Long = 0,
    val currency: String = "CAD",
    val photos: List<String> = emptyList()
) {
    val pending get() = kind == MaintenanceKind.ORDER && completedAt == null
    val partsCents get() = parts.sumOf { it.totalCents ?: 0L }
    val totalCents get() = partsCents + laborCents + otherCents
    val unpricedParts get() = parts.count { it.unitCents == null }
    fun complete(date: LocalDate, km: Long, time: Instant = Instant.now()): MaintenanceRecord {
        require(kind == MaintenanceKind.ORDER && pending && km >= 0)
        return copy(serviceDate = date, odometerKm = km, completedAt = time)
    }
}
object MaintenanceMoney {
    // Prices are stored in integer cents, never floating point.
    const val MAX_CENTS = 100_000_000L
    fun parse(raw: String): Long? = runCatching {
        val value = BigDecimal(raw.trim()).setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact()
        require(value in 0..MAX_CENTS)
        value
    }.getOrNull()
    fun decimal(cents: Long) = BigDecimal.valueOf(cents, 2).toPlainString()
    fun format(cents: Long, currency: String) = "$currency ${decimal(cents)}"
}
