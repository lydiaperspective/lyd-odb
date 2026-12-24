package com.lyd.odb

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Offline-only backups. Restore validates a complete staged copy before touching data,
 * snapshots current files/preferences, and journals replacement for crash recovery.
 */
internal class AppBackup(private val context: Context) {
    private val root = context.filesDir
    private val transaction = File(root, ".restore-transaction")
    private val registryName = "vehicle_registry.json"
    private val prefFileName = "preferences.json"
    private val areas = listOf("logs", "diagnostics", "maintenance", "vehicles", registryName)
    private val bases = listOf("obd_settings", "adapter_capabilities", "vehicle_warnings")
    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun names(v: VehicleProfiles): Set<String> = v.profiles.flatMap { p -> bases.map { VehicleStorage(context, p.id).preferenceName(it) } }.toSet()

    fun export(uri: Uri, registry: VehicleProfiles) {
        check(!File(transaction, "ready").exists() || File(transaction, "committed").exists()) { "Restart the app to finish pending restore recovery" }
        val stage = staging("export")
        try {
            val files = linkedMapOf<String, File>()
            val profiles = File(stage, registryName).apply { writeText(VehicleCodec.encode(registry).toString()) }
            files[registryName] = profiles
            val preferences = File(stage, prefFileName).apply { writeText(snapshotPrefs(names(registry)).toString()) }
            files[prefFileName] = preferences
            registry.profiles.forEach { vehicle ->
                val scope = VehicleStorage(context, vehicle.id)
                val prefix = if (vehicle.id == DEFAULT_VEHICLE_ID) "" else "vehicles/${vehicle.id}/"
                listOf("logs", "diagnostics", "maintenance").forEach { area ->
                    val dir = File(scope.files, area)
                    if (dir.isDirectory) dir.walkTopDown().filter { it.isFile }.forEach { file ->
                        val name = prefix + file.relativeTo(scope.files).invariantSeparatorsPath
                        if (BackupArchive.isAllowed(name)) files[name] = file
                    }
                }
            }
            // Check sources and referenced photos before sharing an apparently complete backup.
            validatePayload(registry, decodePreferences(JSONObject(preferences.readText()), names(registry)), files)
            val zip = File(stage, "backup.zip")
            zip.outputStream().use { BackupArchive.write(it, files) }
            context.contentResolver.openOutputStream(uri, "wt")?.use { out -> zip.inputStream().use { it.copyTo(out) } }
                ?: error("Cannot open selected backup destination")
        } finally { stage.deleteRecursively() }
    }

    fun restore(uri: Uri, current: VehicleProfiles) {
        recoverPendingRestore()
        val stage = staging("import")
        try {
            val zip = File(stage, "incoming.zip")
            context.contentResolver.openInputStream(uri)?.use { input ->
                zip.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        require(size <= BackupArchive.MAX_BYTES + 16L * 1024 * 1024) { "Backup exceeds the 2 GB import limit" }
                        output.write(buffer, 0, count)
                    }
                }
            } ?: error("Cannot open selected backup")
            val incoming = File(stage, "payload").apply { check(mkdirs()) }
            val files = BackupArchive.unpack(zip, incoming).associateWith { File(incoming, it) }
            val registry = VehicleCodec.decode(JSONObject(files.getValue(registryName).readText()))
            val updated = decodePreferences(JSONObject(files.getValue(prefFileName).readText()), names(registry))
            validatePayload(registry, updated, files)
            val allNames = names(current) + names(registry)
            // Complete snapshot first. The ready marker is written only before changing live storage.
            check(transaction.mkdirs())
            val original = File(transaction, "original").apply { check(mkdirs()) }
            try {
                areas.forEach { name -> copy(File(root, name), File(original, name)) }
                File(transaction, "old_preferences.json").writeText(snapshotPrefs(allNames).toString())
                File(transaction, "ready").outputStream().use { it.write(1); it.fd.sync() }
                try {
                    replaceAreas(incoming)
                    applyPreferences(allNames.associateWith { updated[it].orEmpty() })
                    markCommitted()
                } catch (e: Exception) {
                    // The journal remains until rollback succeeds, including after process restart.
                    runCatching { rollback() }.onFailure { e.addSuppressed(it) }
                    throw e
                }
                transaction.deleteRecursively()
            } catch (e: Exception) {
                if (!File(transaction, "ready").exists()) transaction.deleteRecursively()
                throw e
            }
        } finally { stage.deleteRecursively() }
    }

    fun recoverPendingRestore() {
        if (!transaction.exists()) return
        if (File(transaction, "ready").exists() && !File(transaction, "committed").exists()) rollback()
        check(transaction.deleteRecursively()) { "Unable to clean up backup restoration" }
    }

    private fun markCommitted() {
        File(transaction, "committed").outputStream().use { it.write(1); it.fd.sync() }
    }
    private fun rollback() {
        val original = File(transaction, "original")
        val old = decodePreferences(JSONObject(File(transaction, "old_preferences.json").readText()), null)
        replaceAreas(original)
        applyPreferences(old)
        markCommitted()
    }
    private fun replaceAreas(source: File) {
        areas.forEach { name ->
            val live = File(root, name)
            check(!live.exists() || live.deleteRecursively()) { "Cannot replace $name" }
            copy(File(source, name), live)
        }
    }
    private fun copy(from: File, to: File) {
        if (!from.exists()) return
        check(from.copyRecursively(to, overwrite = true)) { "Cannot copy ${from.name}" }
        if (from.isDirectory) from.walkTopDown().filter { it.isFile }.forEach { f ->
            File(to, f.relativeTo(from).path).setLastModified(f.lastModified())
        } else to.setLastModified(from.lastModified())
    }
    private fun staging(prefix: String): File = File(context.cacheDir, "lyd-$prefix-${java.util.UUID.randomUUID()}").apply { check(mkdirs()) }

    private fun snapshotPrefs(names: Set<String>) = JSONObject().apply {
        names.sorted().forEach { name ->
            put(name, JSONObject().apply {
                prefs(name).all.forEach { (key, value) ->
                    val encoded = when (value) {
                        is Boolean -> JSONObject().put("t", "bool").put("v", value)
                        is String -> JSONObject().put("t", "string").put("v", value)
                        is Long -> JSONObject().put("t", "long").put("v", value)
                        is Int -> JSONObject().put("t", "int").put("v", value)
                        is Float -> JSONObject().put("t", "float").put("v", value.toDouble())
                        is Set<*> -> JSONObject().put("t", "strings").put("v", JSONArray(value.map { it as String }.sorted()))
                        else -> error("Unsupported preference type")
                    }
                    put(key, encoded)
                }
            })
        }
    }
    private fun decodePreferences(raw: JSONObject, expected: Set<String>?): Map<String, Map<String, Any>> {
        val all = raw.keys().asSequence().toSet()
        if (expected != null) require(all == expected) { "Backup preferences do not match vehicle profiles" }
        return all.associateWith { name ->
            val base = bases.firstOrNull { name == it || name.startsWith("${it}_") && validVehicleId(name.removePrefix("${it}_")) }
                ?: error("Unknown preference store")
            val obj = raw.getJSONObject(name)
            obj.keys().asSequence().associateWith { key ->
                val o = obj.getJSONObject(key)
                val type = o.getString("t")
                val required = when (base) {
                    "obd_settings" -> when (key) {
                        "gauges", "dashboard_profiles", "active_dashboard", "adapter" -> "string"
                        "logged" -> "strings"
                        "interval" -> "long"
                        "scan_on_connect", "scan_while_recording", "monitor_warnings" -> "bool"
                        else -> error("Unknown settings key")
                    }
                    "adapter_capabilities" -> if (key in setOf("reports", "diagnostic_dump")) "string" else error("Unknown capabilities key")
                    "vehicle_warnings" -> when (key) { "records" -> "string"; "ignored" -> "strings"; else -> error("Unknown warning key") }
                    else -> error("Invalid preference store")
                }
                require(type == required) { "Invalid backup preference type" }
                when (type) {
                    "bool" -> o.get("v") as Boolean
                    "long" -> o.getLong("v").also { require(it in 250L..5000L) }
                    "string" -> o.get("v") as String
                    "strings" -> o.getJSONArray("v").let { a -> (0 until a.length()).map { a.get(it) as String }.toSet() }
                    else -> error("Unsupported preference type")
                }
            }
        }
    }
    private fun applyPreferences(values: Map<String, Map<String, Any>>) {
        values.forEach { (name, items) ->
            val editor = prefs(name).edit().clear()
            items.forEach { (key, value) ->
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is String -> editor.putString(key, value)
                    is Long -> editor.putLong(key, value)
                    is Set<*> -> editor.putStringSet(key, value.map { it as String }.toSet())
                    else -> error("Invalid preference data")
                }
            }
            check(editor.commit()) { "Could not restore settings" }
        }
    }

    private fun validatePayload(registry: VehicleProfiles, preferences: Map<String, Map<String, Any>>, files: Map<String, File>) {
        val ids = registry.profiles.map { it.id }.toSet()
        files.keys.filter { it.startsWith("vehicles/") }.forEach {
            require(it.split('/')[1] in ids) { "Data belongs to an unknown vehicle" }
        }
        files.keys.filterNot { it.startsWith("vehicles/") || it in setOf(registryName, prefFileName) }.forEach {
            require(DEFAULT_VEHICLE_ID in ids) { "Unexpected default vehicle data" }
        }
        for ((name, items) in preferences) {
            for (key in listOf("gauges", "dashboard_profiles", "reports", "records")) {
                (items[key] as? String)?.let { JSONArray(it) } // Catch malformed nested JSON before replacement.
            }
            (items["diagnostic_dump"] as? String)?.let { CapabilityDumpCodec.decode(JSONObject(it)) }
            (items["logged"] as? Set<*>)?.forEach { Signal.valueOf(it as String) }
            (items["ignored"] as? Set<*>)?.forEach { WarningRule.valueOf(it as String) }
            require(name.isNotBlank())
        }
        val diagnostic = DiagnosticStore(context, registry.activeId)
        for (vehicle in registry.profiles) {
            val prefix = if (vehicle.id == DEFAULT_VEHICLE_ID) "" else "vehicles/${vehicle.id}/"
            files.filterKeys { it.startsWith(prefix + "diagnostics/") }.forEach { (name, file) ->
                require(diagnostic.fromJson(JSONObject(file.readText())).id == name.substringAfterLast('/').removeSuffix(".json")) { "Diagnostic record ID mismatch" }
            }
            files[prefix + "maintenance/records.json"]?.let { file ->
                MaintenanceCodec.decode(JSONArray(file.readText())).forEach { record ->
                    record.photos.forEach { name -> require(files.containsKey(prefix + "maintenance/photos/$name")) { "Missing maintenance photo" } }
                }
            }
            files.filterKeys { it.startsWith(prefix + "maintenance/photos/") }.values.forEach { photo ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(photo.absolutePath, o)
                require(o.outWidth in 1..2560 && o.outHeight in 1..2560 && o.outMimeType == "image/jpeg") { "Invalid maintenance image" }
            }
        }
    }
}
