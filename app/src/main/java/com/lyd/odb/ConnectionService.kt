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
        val address = intent?.getStringExtra(EXTRA_ADDRESS)
        if (address == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, notification(ConnectionState(Phase.CONNECTING, "Connecting…")))
        scope.coroutineContext.cancelChildren()
        controller.connect(address) { stopSelf() }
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
        return NotificationCompat.Builder(this, "obd_connection").setSmallIcon(R.drawable.ic_obd)
            .setContentTitle("LYD OBD")
            .setContentText(if (state.logging) "Recording vehicle data • ${state.samples} samples" else state.message)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(0, "Disconnect", stop).build()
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
        const val ACTION_STOP = "com.lyd.odb.DISCONNECT"
    }
}
