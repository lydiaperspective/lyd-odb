package com.lyd.odb

import java.time.Instant
import java.util.Locale

data class CapabilityExchange(val command: String, val elapsedMs: Long, val response: String, val failed: Boolean = false)

data class CapabilityDump(
    val startedAt: Instant,
    val finishedAt: Instant,
    val detailed: Boolean,
    val completed: Boolean,
    val entries: List<CapabilityExchange>,
    val summary: String,
    val truncated: Boolean,
    val error: String? = null
) {
    fun filename() = "lyd-odb-capabilities-${startedAt.toEpochMilli()}.txt"

    fun render(version: String, androidApi: Int): String = buildString {
        appendLine("LYD OBD diagnostic capability dump • format 1")
        appendLine("Exported by app: $version | Android API: $androidApi")
        appendLine("Started UTC: $startedAt")
        appendLine("Finished UTC: $finishedAt")
        appendLine("Scan: ${if (detailed) "Detailed" else "Standard"}")
        appendLine("Result: ${if (completed) "Completed (individual queries may be inconclusive)" else "Interrupted"}")
        error?.let { appendLine("Interruption: $it") }
        appendLine("Captured exchanges: ${entries.size}")
        if (truncated) appendLine("Capture limit reached; some response text or exchanges omitted.")
        appendLine("Privacy: VIN reply omitted; profile name, VIN hash/suffix and Bluetooth address not exported.")
        appendLine("Raw adapter/ECU replies can contain other identifying information. Review before sharing.")
        appendLine("Read-only OBD requests; temporary adapter header formatting restored on normal completion.")
        appendLine()
        appendLine(summary)
        appendLine("=== Command / response transcript (in order) ===")
        entries.forEachIndexed { index, item ->
            appendLine()
            appendLine("--- ${index + 1}: ${item.command} | ${item.elapsedMs} ms${if (item.failed) " | FAILED" else ""} ---")
            // Preserve line boundaries and empty/negative responses for troubleshooting.
            appendLine(item.response.ifEmpty { "[Empty reply]" })
        }
    }
}

/** Captures what the probe actually received, rather than fabricating data for unavailable PIDs. */
class CapabilityCapture(private val detailed: Boolean) {
    private val started = Instant.now()
    private val entries = mutableListOf<CapabilityExchange>()
    private var characters = 0
    private var truncated = false

    suspend fun query(command: String, transport: suspend (String) -> String): String {
        val start = System.nanoTime()
        try {
            val reply = transport(command)
            record(command, start, if (command.equals("0902", true)) "[VIN response omitted for privacy]" else reply)
            return reply
        } catch (e: Exception) {
            // Exception messages can contain Bluetooth device identifiers.
            record(command, start, e.javaClass.simpleName, failed = true)
            throw e
        }
    }

    private fun record(command: String, start: Long, raw: String, failed: Boolean = false) {
        val remaining = 384 * 1024 - characters
        if (entries.size >= 1024 || remaining <= 0) { truncated = true; return }
        val limit = minOf(8192, remaining)
        val response = raw.take(limit)
        if (response.length < raw.length) truncated = true
        characters += response.length
        entries += CapabilityExchange(command, (System.nanoTime() - start) / 1_000_000, response, failed)
    }

    fun finish(result: Pair<PidInventory, CapabilityReport>?, error: String?): CapabilityDump {
        val summary = result?.let { (inventory, report) ->
            buildString {
                appendLine("Adapter protocol: ${report.protocolNumber ?: "Unknown"}")
                appendLine("Advertised Mode 01 PIDs (hex): " + inventory.advertised.sorted().joinToString(" ") { "%02X".format(Locale.US, it) })
                appendLine("Known app signals:")
                Signal.entries.forEach { appendLine("  ${it.title}: ${report.signals[it]?.label ?: "Not tested"}") }
                appendLine("Diagnostic service checks:")
                report.checks.forEach { appendLine("  ${it.title}: ${it.status.label} — ${it.detail}") }
            }
        } ?: "Probe did not finish. Partial raw replies below; previous capability results are retained."
        return CapabilityDump(started, Instant.now(), detailed, result != null, entries.toList(), summary, truncated, error)
    }
}
