package com.lyd.odb

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

const val DEFAULT_VEHICLE_ID = "default"
internal fun validVehicleId(id: String) = id == DEFAULT_VEHICLE_ID || maintenanceIdPattern.matches(id)
internal fun vehiclePreferenceName(base: String, id: String): String {
    require(validVehicleId(id))
    return if (id == DEFAULT_VEHICLE_ID) base else "${base}_$id"
}
internal fun vehicleRelativeRoot(id: String): String {
    require(validVehicleId(id))
    return if (id == DEFAULT_VEHICLE_ID) "" else "vehicles/$id"
}
data class VehicleProfile(val id: String = UUID.randomUUID().toString(), val name: String, val details: String = "", val autoStart: AutoStartConfig = AutoStartConfig())
data class VehicleProfiles(val profiles: List<VehicleProfile>, val activeId: String) {
    val active get() = profiles.first { it.id == activeId }
    companion object {
        fun initial() = VehicleProfiles(listOf(VehicleProfile(DEFAULT_VEHICLE_ID, "2014 Hyundai Tucson GLS", "2.0L gasoline • FWD • 6-speed manual")), DEFAULT_VEHICLE_ID)
    }
}

internal class VehicleStorage(private val context: Context, val id: String) {
    init { require(validVehicleId(id)) }
    val files: File get() = if (id == DEFAULT_VEHICLE_ID) context.filesDir else File(context.filesDir, vehicleRelativeRoot(id))
    fun preferenceName(base: String) = vehiclePreferenceName(base, id)
    fun preferences(base: String) = context.getSharedPreferences(preferenceName(base), Context.MODE_PRIVATE)
}
internal object VehicleCodec {
    fun encode(v: VehicleProfiles) = JSONObject().put("active", v.activeId).put("profiles", JSONArray().apply {
        v.profiles.forEach { p -> put(JSONObject().put("id", p.id).put("name", p.name).put("details", p.details)
            .put("autoStart", JSONObject().put("enabled", p.autoStart.enabled)
                .put("triggerAddress", p.autoStart.triggerAddress ?: JSONObject.NULL).put("triggerName", p.autoStart.triggerName)
                .put("adapterAddress", p.autoStart.adapterAddress ?: JSONObject.NULL).put("adapterName", p.autoStart.adapterName)
                .put("record", p.autoStart.record).put("disconnectOnTriggerLoss", p.autoStart.disconnectOnTriggerLoss))) }
    })
    fun decode(o: JSONObject): VehicleProfiles {
        val a = o.getJSONArray("profiles")
        require(a.length() in 1..100)
        val profiles = (0 until a.length()).map { i ->
            val p = a.getJSONObject(i)
            val a = p.optJSONObject("autoStart")
            val auto = if (a == null) AutoStartConfig() else AutoStartConfig(
                a.optBoolean("enabled"), if (a.isNull("triggerAddress")) null else a.getString("triggerAddress"), a.optString("triggerName"),
                if (a.isNull("adapterAddress")) null else a.getString("adapterAddress"), a.optString("adapterName"),
                a.optBoolean("record", true), a.optBoolean("disconnectOnTriggerLoss", true)
            )
            VehicleProfile(p.getString("id"), p.getString("name"), p.getString("details"), auto).also(::validate)
        }
        require(profiles.map { it.id }.distinct().size == profiles.size)
        require(uniqueTriggers(profiles)) { "A Bluetooth trigger cannot automatically select multiple vehicles" }
        val active = o.getString("active")
        require(profiles.any { it.id == active })
        return VehicleProfiles(profiles, active)
    }
    fun validate(p: VehicleProfile) {
        require(validVehicleId(p.id) && p.name.isNotBlank() && p.name.length <= 100 && p.details.length <= 500)
        validateAutoStart(p)
    }
}
class VehicleStore(context: Context) {
    private val atomic = AtomicFile(File(context.filesDir, "vehicle_registry.json"))
    private val _state = MutableStateFlow(load())
    val state = _state.asStateFlow()
    init { if (!atomic.baseFile.exists()) persist(_state.value) }
    fun reload() { _state.value = load() }
    private fun load(): VehicleProfiles {
        if (!atomic.baseFile.exists() && !File(atomic.baseFile.parentFile, "vehicle_registry.json.bak").exists()) return VehicleProfiles.initial()
        return VehicleCodec.decode(JSONObject(atomic.readFully().toString(Charsets.UTF_8)))
    }
    fun add(profile: VehicleProfile) {
        val old = _state.value
        VehicleCodec.validate(profile)
        require(old.profiles.size < 100 && old.profiles.none { it.id == profile.id })
        persist(VehicleProfiles(old.profiles + profile, profile.id))
    }
    fun select(id: String) {
        val old = _state.value
        require(old.profiles.any { it.id == id })
        if (id != old.activeId) persist(old.copy(activeId = id))
    }
    fun edit(profile: VehicleProfile) {
        VehicleCodec.validate(profile)
        val old = _state.value
        require(old.profiles.any { it.id == profile.id })
        persist(old.copy(profiles = old.profiles.map { if (it.id == profile.id) profile else it }))
    }
    private fun persist(v: VehicleProfiles) {
        require(uniqueTriggers(v.profiles)) { "This Bluetooth trigger is already assigned to another enabled vehicle" }
        val stream = atomic.startWrite()
        try { stream.write(VehicleCodec.encode(v).toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) }
        catch (e: Exception) { atomic.failWrite(stream); throw e }
        _state.value = v
    }
}
