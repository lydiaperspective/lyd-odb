package com.lyd.odb

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A strict allowlist, versioned manifest and per-file SHA-256; no arbitrary ZIP paths are restored. */
internal object BackupArchive {
    const val MAX_BYTES = 2L * 1024 * 1024 * 1024
    private const val MAX_ENTRIES = 10_000
    private const val MAGIC = "LYD OBD BACKUP\t1"
    private const val MANIFEST = "manifest.txt"
    private val uuid = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    private val logPath = Regex("logs/[A-Za-z0-9_-]{1,180}\\.csv")
    private val diagPath = Regex("diagnostics/$uuid\\.json")
    private val photoPath = Regex("maintenance/photos/$uuid\\.jpg")
    private val scopePath = Regex("vehicles/($uuid)/(.+)")

    fun isAllowed(name: String): Boolean {
        if (name in setOf("preferences.json", "vehicle_registry.json")) return true
        val relative = scopePath.matchEntire(name)?.groupValues?.get(2) ?: name
        return relative == "maintenance/records.json" || logPath.matches(relative) ||
            diagPath.matches(relative) || photoPath.matches(relative)
    }
    private fun limit(name: String): Long = when {
        name.endsWith(".jpg") -> 20L * 1024 * 1024
        name.endsWith(".json") -> 64L * 1024 * 1024
        else -> MAX_BYTES
    }
    private data class Item(val size: Long, val hash: String)
    private fun transfer(input: InputStream, output: OutputStream, maxBytes: Long): Item {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= maxBytes) { "Backup size limit exceeded" }
            digest.update(buffer, 0, count)
            output.write(buffer, 0, count)
        }
        return Item(total, digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) })
    }

    fun write(output: OutputStream, files: Map<String, File>) {
        require(files.size < MAX_ENTRIES && files.keys.all(::isAllowed))
        require(files.keys.containsAll(listOf("preferences.json", "vehicle_registry.json")))
        var total = 0L
        val manifest = StringBuilder(MAGIC).append('\n')
        ZipOutputStream(output.buffered()).use { zip ->
            for ((name, file) in files.toSortedMap()) {
                require(file.isFile)
                zip.putNextEntry(ZipEntry(name).apply { time = file.lastModified() })
                val item = file.inputStream().use { transfer(it, zip, minOf(limit(name), MAX_BYTES - total)) }
                total += item.size
                zip.closeEntry()
                manifest.append(item.hash).append('\t').append(item.size).append('\t').append(name).append('\n')
            }
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }

    fun unpack(file: File, target: File): Set<String> {
        require(target.isDirectory && target.list().orEmpty().isEmpty()) { "Restore staging folder must be empty" }
        require(file.length() <= MAX_BYTES + 16L * 1024 * 1024)
        ZipFile(file).use { zip ->
            val entries = linkedMapOf<String, ZipEntry>()
            val list = zip.entries()
            while (list.hasMoreElements()) {
                val e = list.nextElement()
                require(!e.isDirectory && (e.name == MANIFEST || isAllowed(e.name))) { "Unexpected backup entry: ${e.name}" }
                require(entries.put(e.name, e) == null && entries.size <= MAX_ENTRIES) { "Duplicate or too many backup entries" }
            }
            val meta = entries.remove(MANIFEST) ?: error("Missing backup manifest")
            require(meta.size in 1L..2_000_000L) { "Invalid backup manifest" }
            val bytes = zip.getInputStream(meta).use { input -> java.io.ByteArrayOutputStream().also { transfer(input, it, 2_000_000) }.toByteArray() }
            val lines = bytes.toString(Charsets.UTF_8).lineSequence().toList()
            require(lines.firstOrNull() == MAGIC) { "Unsupported LYD OBD backup version" }
            val expected = linkedMapOf<String, Item>()
            var total = 0L
            for (line in lines.drop(1).filter { it.isNotBlank() }) {
                val fields = line.split('\t')
                require(fields.size == 3 && fields[0].matches(Regex("[0-9a-f]{64}")) && isAllowed(fields[2])) { "Malformed backup manifest" }
                val size = fields[1].toLongOrNull() ?: error("Invalid backup size")
                require(size in 0L..limit(fields[2]) && size <= MAX_BYTES - total)
                total += size
                require(expected.put(fields[2], Item(size, fields[0])) == null)
            }
            require(entries.keys == expected.keys && expected.keys.containsAll(listOf("preferences.json", "vehicle_registry.json"))) { "Backup is missing data" }
            for ((name, entry) in entries) {
                val item = expected.getValue(name)
                require(entry.size == item.size) { "Backup entry size mismatch" }
                val output = File(target, name)
                val root = target.canonicalFile
                require(output.canonicalPath.startsWith(root.path + File.separator))
                check(output.parentFile?.isDirectory == true || output.parentFile?.mkdirs() == true)
                val actual = zip.getInputStream(entry).use { input -> output.outputStream().use { transfer(input, it, item.size) } }
                require(actual == item) { "Backup integrity check failed for $name" }
                if (entry.time > 0) output.setLastModified(entry.time)
            }
            return entries.keys.toSet()
        }
    }
}
