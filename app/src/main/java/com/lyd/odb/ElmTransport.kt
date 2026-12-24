package com.lyd.odb

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*

/** One connection, one outstanding command. A timed-out stream is closed, never reused. */
class ElmTransport {
    @Volatile private var socket: BluetoothSocket? = null
    private val spp = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    @SuppressLint("MissingPermission")
    suspend fun connect(device: BluetoothDevice) = coroutineScope {
        val newSocket = device.createRfcommSocketToServiceRecord(spp)
        socket = newSocket
        val watchdog = launch(Dispatchers.IO) { delay(12000); close() }
        try {
            withContext(Dispatchers.IO) { newSocket.connect() }
        } finally {
            watchdog.cancel()
        }
    }

    suspend fun command(command: String, timeout: Long = 4000): String = withContext(Dispatchers.IO) {
        val s = socket ?: throw IOException("Adapter disconnected")
        try {
            withTimeout(timeout) {
                val input = s.inputStream
                s.outputStream.write((command + "\r").toByteArray(Charsets.US_ASCII))
                s.outputStream.flush()
                val result = StringBuilder()
                while (true) {
                    ensureActive()
                    if (input.available() == 0) {
                        if (!s.isConnected) throw IOException("Adapter disconnected")
                        delay(10)
                        continue
                    }
                    val b = input.read()
                    if (b < 0) throw IOException("Adapter closed the connection")
                    if (b == '>'.code) break
                    result.append(b.toChar())
                    if (result.length > 65536) throw IOException("Invalid adapter response")
                }
                result.toString()
            }
        } catch (e: TimeoutCancellationException) {
            close()
            throw IOException("Adapter timed out on $command", e)
        }
    }

    suspend fun initialize(): Set<Int> {
        command("ATZ", 6000)
        for (cmd in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")) {
            if (!command(cmd).contains("OK", ignoreCase = true)) throw IOException("Adapter does not support $cmd")
        }
        val supported = mutableSetOf<Int>()
        for (base in listOf(0x00, 0x20, 0x40, 0x60)) {
            val raw = command(ObdProtocol.request(base), if (base == 0) 15000 else 4000)
            if (base == 0 && ObdProtocol.responses(raw, base, 4).isEmpty()) {
                throw IOException("No OBD-II ECU response. Check ignition and adapter.")
            }
            val page = ObdProtocol.supported(raw, base)
            supported.addAll(page)
            if (base + 32 !in page) break
        }
        return supported
    }

    fun close() {
        val old = socket
        socket = null
        runCatching { old?.close() }
    }
}
