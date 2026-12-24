package com.lyd.odb

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal val maintenanceIdPattern = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
internal val maintenancePhotoPattern = Regex(maintenanceIdPattern.pattern + "\\.jpg")
internal fun validPartsLink(value: String): Boolean = value.isBlank() || runCatching {
    val uri = java.net.URI(value)
    uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
}.getOrDefault(false)

internal object MaintenanceCodec {
    fun encode(records: List<MaintenanceRecord>): JSONArray = JSONArray().apply {
        records.forEach { r ->
            put(JSONObject().put("id", r.id).put("kind", r.kind.name).put("title", r.title).put("notes", r.notes)
                .put("created", r.created.toString()).put("serviceDate", r.serviceDate?.toString() ?: JSONObject.NULL)
                .put("odometerKm", r.odometerKm ?: JSONObject.NULL).put("completedAt", r.completedAt?.toString() ?: JSONObject.NULL)
                .put("source", r.source?.let { JSONObject().put("kind", it.kind).put("reference", it.reference).put("detail", it.detail) } ?: JSONObject.NULL)
                .put("parts", JSONArray().apply { r.parts.forEach { p ->
                    put(JSONObject().put("id", p.id).put("name", p.name).put("link", p.link).put("quantity", p.quantity)
                        .put("unitCents", p.unitCents ?: JSONObject.NULL))
                } }).put("laborCents", r.laborCents).put("otherCents", r.otherCents).put("currency", r.currency)
                .put("photos", JSONArray(r.photos)))
        }
    }
    fun decode(raw: JSONArray): List<MaintenanceRecord> {
        val records = (0 until raw.length()).map { i ->
            val o = raw.getJSONObject(i)
            val parts = o.getJSONArray("parts")
            val photos = o.getJSONArray("photos")
            MaintenanceRecord(
                id = o.getString("id"), kind = MaintenanceKind.valueOf(o.getString("kind")), title = o.getString("title"),
                notes = o.getString("notes"), created = Instant.parse(o.getString("created")),
                serviceDate = if (o.isNull("serviceDate")) null else LocalDate.parse(o.getString("serviceDate")),
                odometerKm = if (o.isNull("odometerKm")) null else o.getLong("odometerKm"),
                completedAt = if (o.isNull("completedAt")) null else Instant.parse(o.getString("completedAt")),
                source = o.optJSONObject("source")?.let { MaintenanceSource(it.getString("kind"), it.getString("reference"), it.getString("detail")) },
                parts = (0 until parts.length()).map { j ->
                    val p = parts.getJSONObject(j)
                    PartLine(p.getString("id"), p.getString("name"), p.getString("link"), p.getInt("quantity"), if (p.isNull("unitCents")) null else p.getLong("unitCents"))
                },
                laborCents = o.getLong("laborCents"), otherCents = o.getLong("otherCents"), currency = o.getString("currency"),
                photos = (0 until photos.length()).map { photos.getString(it) }
            ).also(::validate)
        }
        require(records.map { it.id }.distinct().size == records.size) { "Duplicate maintenance record IDs" }
        require(records.flatMap { it.photos }.distinct().size == records.sumOf { it.photos.size }) { "Duplicate photo references" }
        return records
    }
    fun validate(r: MaintenanceRecord) {
        require(maintenanceIdPattern.matches(r.id) && r.title.isNotBlank() && r.title.length <= 200)
        require(r.currency.matches(Regex("[A-Z]{3}")))
        require(r.odometerKm == null || r.odometerKm in 0L..9_999_999L)
        require(r.kind != MaintenanceKind.SERVICE || r.completedAt == null)
        require(r.pending || (r.serviceDate != null && r.odometerKm != null)) { "Date and odometer required for completed work" }
        require(r.laborCents in 0..MaintenanceMoney.MAX_CENTS && r.otherCents in 0..MaintenanceMoney.MAX_CENTS)
        require(r.parts.size <= 1000 && r.parts.map { it.id }.distinct().size == r.parts.size)
        r.parts.forEach { p ->
            require(maintenanceIdPattern.matches(p.id) && p.name.isNotBlank() && p.quantity in 1..999)
            require(p.unitCents == null || p.unitCents in 0..MaintenanceMoney.MAX_CENTS)
            require(validPartsLink(p.link)) { "Part link must be an HTTP or HTTPS URL" }
        }
        require(r.photos.size <= 100 && r.photos.all { maintenancePhotoPattern.matches(it) } && r.photos.distinct().size == r.photos.size)
    }
}

class MaintenanceStore(private val context: Context, vehicleId: String = DEFAULT_VEHICLE_ID) {
    private val root = File(VehicleStorage(context, vehicleId).files, "maintenance")
    private val photoDir = File(root, "photos")
    private val atomic = AtomicFile(File(root, "records.json"))
    private val _records = MutableStateFlow(load())
    val records = _records.asStateFlow()

    private fun load(): List<MaintenanceRecord> {
        if (!atomic.baseFile.exists() && !File(root, "records.json.bak").exists()) return emptyList()
        return MaintenanceCodec.decode(JSONArray(atomic.readFully().toString(Charsets.UTF_8)))
    }
    fun reload() { _records.value = load() }
    fun save(record: MaintenanceRecord) {
        MaintenanceCodec.validate(record)
        persist(listOf(record) + _records.value.filterNot { it.id == record.id })
    }
    fun delete(id: String) {
        val existing = _records.value.firstOrNull { it.id == id } ?: return
        persist(_records.value.filterNot { it.id == id })
        existing.photos.forEach { photoFile(it)?.delete() }
    }
    fun removePhoto(id: String, name: String) {
        val record = _records.value.firstOrNull { it.id == id } ?: return
        if (name !in record.photos) return
        save(record.copy(photos = record.photos - name))
        photoFile(name)?.delete()
    }
    fun attachPhotos(id: String, names: List<String>) {
        try {
            val record = _records.value.firstOrNull { it.id == id } ?: error("Maintenance record no longer exists")
            require(names.all { photoFile(it)?.isFile == true })
            save(record.copy(photos = record.photos + names))
        } catch (e: Exception) {
            names.forEach { photoFile(it)?.delete() }
            throw e
        }
    }
    fun photoFile(name: String): File? = name.takeIf { maintenancePhotoPattern.matches(it) }?.let { File(photoDir, it) }
    /** Run on IO. Decode to a bounded, normalized JPEG so picker access isn't needed again. */
    fun importPhoto(uri: Uri): String {
        check(photoDir.isDirectory || photoDir.mkdirs()) { "Cannot create photo folder" }
        val bitmap = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                require(width > 0 && height > 0)
                val factor = minOf(1.0, 2560.0 / maxOf(width, height))
                decoder.setTargetSize((width * factor).toInt().coerceAtLeast(1), (height * factor).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Cannot read image" }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2560) sample *= 2
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                ?: error("Cannot decode image")
        }
        val name = "${UUID.randomUUID()}.jpg"
        val target = checkNotNull(photoFile(name))
        try {
            target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) { "Cannot encode photo" } }
            return name
        } catch (e: Exception) { target.delete(); throw e } finally { bitmap.recycle() }
    }
    private fun persist(next: List<MaintenanceRecord>) {
        check(root.isDirectory || root.mkdirs())
        val sorted = next.sortedByDescending { it.created }
        val payload = MaintenanceCodec.encode(sorted).toString().toByteArray(Charsets.UTF_8)
        val out = atomic.startWrite()
        try { out.write(payload); atomic.finishWrite(out) }
        catch (e: Exception) { atomic.failWrite(out); throw e }
        _records.value = sorted
    }
}
