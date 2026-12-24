package com.lyd.odb

import android.app.*
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

class ConnectionService : Service() {
    private val controller get() = (application as ObdApplication).controller
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        wakeLock = checkNotNull(getSystemService(PowerManager::class.java)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LYD OBD:recording").apply { setReferenceCounted(false) }
        checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(
            NotificationChannel("obd_connection", "Vehicle connection", NotificationManager.IMPORTANCE_LOW)
        )
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel("vehicle_warnings", "Vehicle data warnings", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            controller.disconnect()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RECORD_START || intent?.action == ACTION_RECORD_STOP) {
            if (controller.state.value.phase != Phase.CONNECTED) {
                if (controller.state.value.phase == Phase.DISCONNECTED) stopSelf()
                return START_NOT_STICKY
            }
            if (intent?.action == ACTION_RECORD_STOP) controller.stopLog()
            else controller.startLog()?.let { AutoStartNotifications.notice(this, "Recording not started", it) }
            return START_NOT_STICKY
        }
        val address = intent?.getStringExtra(EXTRA_ADDRESS)
        val automatic = intent?.action == ACTION_AUTO_CONNECT
        // An automatic trigger never interrupts an existing connection or recording.
        if (controller.state.value.phase != Phase.DISCONNECTED) return START_NOT_STICKY
        startForeground(1, notification(ConnectionState(Phase.CONNECTING, "Connecting…")))
        if (address == null || controller.backupBusy.value) { stopSelf(); return START_NOT_STICKY }
        val autoConfig = if (automatic) {
            val trigger = intent?.getStringExtra(EXTRA_TRIGGER)
            val vehicle = trigger?.let { controller.vehicles.state.value.matchTrigger(it) }
            if (vehicle == null || vehicle.id != intent?.getStringExtra(EXTRA_VEHICLE_ID) ||
                !vehicle.autoStart.adapterAddress.equals(address, true)) { stopSelf(); return START_NOT_STICKY }
            val failure = controller.selectVehicle(vehicle.id)
            if (failure != null) { AutoStartNotifications.notice(this, "Automatic connection unavailable", failure); stopSelf(); return START_NOT_STICKY }
            AutoStartNotifications.cancel(this, vehicle)
            vehicle.autoStart
        } else null
        scope.coroutineContext.cancelChildren()
        controller.connect(address, autoConfig) {
            if (controller.state.value.phase == Phase.DISCONNECTED) AutoStartNotifications.ended(this, controller.state.value.message)
            stopSelf()
        }
        scope.launch {
            controller.state.collectLatest {
                wakeLock?.let { lock ->
                    if (it.logging && !lock.isHeld) lock.acquire()
                    else if (!it.logging && lock.isHeld) lock.release()
                }
                runCatching { getSystemService(NotificationManager::class.java)?.notify(1, notification(it)) }
            }
        }
        scope.launch {
            controller.warningStore.state.map { it.active }.distinctUntilChanged().collectLatest { active ->
                val manager = getSystemService(NotificationManager::class.java)
                runCatching {
                    if (active.isEmpty()) manager?.cancel(2)
                    else {
                        val open = PendingIntent.getActivity(this@ConnectionService, 0,
                            Intent(this@ConnectionService, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                        manager?.notify(2, NotificationCompat.Builder(this@ConnectionService, "vehicle_warnings")
                            .setSmallIcon(R.drawable.ic_obd)
                            .setContentTitle(if (active.size == 1) active.first().rule.title else "${active.size} vehicle data warnings")
                            .setContentText("Check LYD OBD when safely parked.")
                            .setContentIntent(open).setAutoCancel(true).build())
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(state: ConnectionState): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, ConnectionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val startRecord = PendingIntent.getService(this, 4, Intent(this, ConnectionService::class.java).setAction(ACTION_RECORD_START), PendingIntent.FLAG_IMMUTABLE)
        val stopRecord = PendingIntent.getService(this, 5, Intent(this, ConnectionService::class.java).setAction(ACTION_RECORD_STOP), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, "obd_connection").setSmallIcon(R.drawable.ic_obd)
            .setContentTitle("LYD OBD • ${controller.vehicles.state.value.active.name}")
            .setContentText(if (state.logging) "Recording vehicle data • ${state.samples} samples" else state.autoRecordError ?: state.message)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (state.logging) builder.addAction(0, "Stop recording", stopRecord)
        else if (state.phase == Phase.CONNECTED && !state.diagnosticBusy) builder.addAction(0, "Start recording", startRecord)
        return builder.addAction(0, "Disconnect", stop).build()
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        scope.cancel()
        getSystemService(NotificationManager::class.java)?.cancel(2)
        wakeLock?.let { if (it.isHeld) it.release() }
        // Preserve a connection failure message rather than replacing it with the idle message.
        if (controller.state.value.phase != Phase.DISCONNECTED) controller.disconnect()
        super.onDestroy()
    }
    companion object {
        const val EXTRA_ADDRESS = "address"
        const val EXTRA_TRIGGER = "trigger"
        const val EXTRA_VEHICLE_ID = "vehicle_id"
        const val ACTION_AUTO_CONNECT = "com.lyd.odb.AUTO_CONNECT"
        const val ACTION_RECORD_START = "com.lyd.odb.RECORD_START"
        const val ACTION_RECORD_STOP = "com.lyd.odb.RECORD_STOP"
        const val ACTION_STOP = "com.lyd.odb.DISCONNECT"
    }
}
