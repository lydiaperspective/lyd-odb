package com.lyd.odb

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.companion.CompanionDeviceManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

data class AutoStartConfig(
    val enabled: Boolean = false,
    val triggerAddress: String? = null,
    val triggerName: String = "",
    val adapterAddress: String? = null,
    val adapterName: String = "",
    val record: Boolean = true,
    val disconnectOnTriggerLoss: Boolean = true
)
internal fun validBluetoothAddress(address: String?) = address != null && address.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}"))
internal fun VehicleProfiles.matchTrigger(address: String): VehicleProfile? = profiles.filter {
    it.autoStart.enabled && it.autoStart.triggerAddress.equals(address, ignoreCase = true) && validBluetoothAddress(it.autoStart.adapterAddress)
}.singleOrNull()
internal fun validateAutoStart(profile: VehicleProfile) {
    val c = profile.autoStart
    require(c.triggerAddress == null || validBluetoothAddress(c.triggerAddress))
    require(c.adapterAddress == null || validBluetoothAddress(c.adapterAddress))
    require(!c.enabled || (validBluetoothAddress(c.triggerAddress) && validBluetoothAddress(c.adapterAddress))) { "Choose both Bluetooth devices before enabling auto-start" }
}
internal fun uniqueTriggers(profiles: List<VehicleProfile>): Boolean {
    val triggers = profiles.filter { it.autoStart.enabled }.mapNotNull { it.autoStart.triggerAddress?.uppercase() }
    return triggers.distinct().size == triggers.size
}

@Suppress("DEPRECATION")
internal fun companionAuthorized(context: Context, address: String?): Boolean {
    if (address == null) return false
    return runCatching {
        val manager = context.getSystemService(CompanionDeviceManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= 33) manager.myAssociations.any { it.deviceMacAddress?.toString().equals(address, true) }
        else manager.associations.any { it.equals(address, true) }
    }.getOrDefault(false)
}

internal object AutoStartNotifications {
    const val CHANNEL = "automatic_recording"
    private fun id(vehicle: VehicleProfile) = 10000 + (vehicle.id.hashCode() and 0x3fffffff)
    fun cancel(context: Context, vehicle: VehicleProfile) {
        context.getSystemService(NotificationManager::class.java)?.cancel(id(vehicle))
    }
    fun intent(context: Context, vehicle: VehicleProfile) = Intent(context, ConnectionService::class.java)
        .setAction(ConnectionService.ACTION_AUTO_CONNECT)
        .putExtra(ConnectionService.EXTRA_VEHICLE_ID, vehicle.id)
        .putExtra(ConnectionService.EXTRA_ADDRESS, vehicle.autoStart.adapterAddress)
        .putExtra(ConnectionService.EXTRA_TRIGGER, vehicle.autoStart.triggerAddress)

    fun prompt(context: Context, vehicle: VehicleProfile) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Automatic vehicle recording", NotificationManager.IMPORTANCE_DEFAULT))
        val start = PendingIntent.getForegroundService(context, id(vehicle), intent(context, vehicle),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        runCatching {
            manager.notify(id(vehicle), NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_obd)
                .setContentTitle("${vehicle.name} detected")
                .setContentText("Tap to ${if (vehicle.autoStart.record) "connect and record" else "connect"} the OBD adapter.")
                .setContentIntent(start).addAction(0, "Connect", start).setAutoCancel(true).build())
        }
    }
    fun notice(context: Context, title: String, detail: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Automatic vehicle recording", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 10, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        runCatching { manager.notify(3, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_obd)
            .setContentTitle(title).setContentText(detail.take(180)).setContentIntent(open).setAutoCancel(true).build()) }
    }
    fun ended(context: Context, detail: String) = notice(context, "Vehicle connection ended", detail)
}

/** A paired Bluetooth connection is the trigger, not mere radio proximity. */
class AutoStartReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED)) return
        if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            else intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
        val address = runCatching { device?.takeIf { it.bondState == BluetoothDevice.BOND_BONDED }?.address }.getOrNull() ?: return
        val controller = (context.applicationContext as ObdApplication).controller
        val state = controller.state.value
        if (intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) {
            controller.vehicles.state.value.profiles.filter { it.autoStart.triggerAddress.equals(address, true) }.forEach { AutoStartNotifications.cancel(context, it) }
            if (state.automaticTrigger.equals(address, true) && state.stopOnTriggerLoss) {
                controller.disconnect()
                context.stopService(Intent(context, ConnectionService::class.java))
            }
            return
        }
        if (state.phase != Phase.DISCONNECTED || controller.backupBusy.value) return
        val vehicle = controller.vehicles.state.value.matchTrigger(address) ?: return
        val adapterPaired = runCatching { controller.adapters().any { it.address.equals(vehicle.autoStart.adapterAddress, true) } }.getOrDefault(false)
        if (!adapterPaired) { AutoStartNotifications.notice(context, "Automatic connection unavailable", "Pair ${vehicle.autoStart.adapterName.ifBlank { "the configured OBD adapter" }} before auto-start."); return }
        // Android may disallow a background foreground-service start. An explicitly authorized
        // companion device is the supported exemption; otherwise offer a user-initiated start.
        if (Build.VERSION.SDK_INT >= 31 && !companionAuthorized(context, address)) {
            AutoStartNotifications.prompt(context, vehicle)
            return
        }
        runCatching { ContextCompat.startForegroundService(context, AutoStartNotifications.intent(context, vehicle)) }
            .onFailure { AutoStartNotifications.prompt(context, vehicle) }
    }
}
