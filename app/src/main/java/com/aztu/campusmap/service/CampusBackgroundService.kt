package com.aztu.campusmap.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aztu.campusmap.MainActivity
import com.aztu.campusmap.R
import com.aztu.campusmap.model.Building
import com.aztu.campusmap.model.PeerDevice
import com.aztu.campusmap.wifi.WifiPeerManager

/**
 * Tətbiq bağlı və ya arxa planda olduqda GPS + Wi-Fi cihaz radarını
 * aktiv saxlayan Foreground Service.
 */
class CampusBackgroundService : Service(), CampusLiveCoordinator.Listener {

    companion object {
        private const val CHANNEL_ID = "aztu_bg_service_channel"
        private const val NOTIF_ID = 7001
        private const val ACTION_STOP = "com.aztu.campusmap.ACTION_STOP_BG"

        fun start(context: Context) {
            val intent = Intent(context, CampusBackgroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CampusBackgroundService::class.java))
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        CampusLiveCoordinator.ensureInit(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            CampusLiveCoordinator.devicePrefs.setBackgroundEnabled(false)
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }

        CampusLiveCoordinator.addListener(this)
        CampusLiveCoordinator.setServiceActive(this, true)
        return START_STICKY
    }

    override fun onDestroy() {
        CampusLiveCoordinator.removeListener(this)
        CampusLiveCoordinator.setServiceActive(this, false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onLocationUpdated(lat: Double, lng: Double, accuracy: Float, building: Building?) {
        refreshNotification()
    }

    override fun onPeersUpdated(peers: List<PeerDevice>) {
        refreshNotification()
    }

    override fun onRadarStatusUpdated(status: WifiPeerManager.WifiRadarStatus) {
        refreshNotification()
    }

    private fun refreshNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildForegroundNotification())
    }

    private fun buildForegroundNotification(): Notification {
        val openPi = PendingIntent.getActivity(
            this,
            7002,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPi = PendingIntent.getService(
            this,
            7003,
            Intent(this, CampusBackgroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val bName = CampusLiveCoordinator.lastBuilding?.name ?: "Kampus izlənilir"
        val peerCount = CampusLiveCoordinator.currentPeers.size
        val content = "$bName • Wi-Fi cihazlar: $peerCount"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle("📡 AZTU Xəritə arxa planda aktivdir")
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPi)
            .addAction(0, "Dayandır", stopPi)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Arxa Plan İzləmə",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Tətbiqi açmadan kampusdakı cihazları görmək üçün arxa plan xidməti"
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }
}
