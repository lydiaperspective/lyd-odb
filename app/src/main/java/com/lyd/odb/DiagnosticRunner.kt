package com.lyd.odb

import kotlinx.coroutines.CancellationException
import java.io.IOException

/** Runs only inside the serialized OBD polling coroutine, never concurrently with telemetry. */
class DiagnosticRunner(
    private val command: suspend (String) -> String,
    private val save: (DiagnosticScan) -> Unit
) {
    suspend fun scan(reason: ScanReason, driveLog: String?): DiagnosticScan {
        var snapshot = DiagnosticScan(reason = reason, driveLog = driveLog)
        try {
            val bus = ObdBus.fromElm(command("ATDPN"))
            val monitor = FaultDecoder.monitor(command("0101"))
            snapshot = snapshot.copy(bus = bus, milOn = monitor.milOn, reportedCount = monitor.reportedCount)
            if (bus.isCan) {
                // Headers keep responses from separate CAN modules distinguishable.
                // Some clones return headerless data regardless; the decoder supports both.
                command("ATH1")
            }
            for (category in FaultCategory.entries) {
                val raw = command(category.request)
                var result = FaultDecoder.decode(raw, bus, category)
                if (category == FaultCategory.STORED && monitor.reportedCount != null
                    && monitor.reportedCount > result.codes.size && result.status == FaultStatus.COMPLETE) {
                    result = result.copy(status = FaultStatus.PARTIAL)
                }
                snapshot = snapshot.copy(results = snapshot.results.map { if (it.category == category) result else it })
            }
            if (bus.isCan) {
                if (!command("ATH0").contains("OK", ignoreCase = true)) throw IOException("Could not restore adapter formatting")
            }
        } catch (e: CancellationException) {
            // Don't issue more vehicle commands after the user disconnects.
            runCatching { save(snapshot) }
            throw e
        } catch (e: Exception) {
            // Preserve the replies already received. The controller stops this connection
            // on transport failure, so no header restoration is needed on that path.
            runCatching { save(snapshot) }
            throw e
        }
        save(snapshot)
        return snapshot
    }

    private suspend fun parkedEngineOff(): Boolean =
        FaultDecoder.safeToClear(command("010C"), command("010D"))

    /** The request must already have been explicitly confirmed by the user. */
    suspend fun clear(): String {
        if (!parkedEngineOff()) return "Clear not sent: engine speed and vehicle speed must both report zero."
        val before = scan(ScanReason.BEFORE_CLEAR, null)
        val stored = before.results.first { it.category == FaultCategory.STORED }
        val pending = before.results.first { it.category == FaultCategory.PENDING }
        if (stored.status != FaultStatus.COMPLETE || pending.status in listOf(FaultStatus.ERROR, FaultStatus.PARTIAL, FaultStatus.NOT_RUN)) {
            save(before.copy(clearOutcome = "Not sent: incomplete pre-clear snapshot"))
            return "Clear not sent: the pre-clear code scan was incomplete."
        }
        if (!parkedEngineOff()) {
            save(before.copy(clearOutcome = "Not sent: engine-off/stationary check failed"))
            return "Clear not sent: switch off the engine and keep the vehicle stationary."
        }
        // Persist the pre-clear snapshot and audit marker BEFORE sending any destructive service.
        // A storage exception aborts the request. The marker survives a lost connection.
        val attempted = before.copy(clearOutcome = "Clear requested; outcome not confirmed")
        save(attempted)
        val raw = command("04")
        val acknowledged = FaultDecoder.clearAcknowledged(raw, before.bus)
        val outcome = if (acknowledged) "ECU acknowledged Mode 04" else "No complete positive acknowledgement; outcome uncertain"
        save(attempted.copy(clearOutcome = outcome))
        scan(ScanReason.AFTER_CLEAR, null)
        return if (acknowledged) "Clear request acknowledged; check the after-clear scan."
        else "Clear was not confirmed. Check the after-clear scan before doing anything else."
    }
}
