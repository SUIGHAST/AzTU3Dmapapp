package com.aztu.campusmap.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.aztu.campusmap.MainActivity
import com.aztu.campusmap.R
import com.aztu.campusmap.data.BuildingRepository
import com.aztu.campusmap.model.Building
import com.aztu.campusmap.model.PeerDevice
import com.aztu.campusmap.model.PinnedSpot
import com.aztu.campusmap.wifi.DevicePrefs
import com.aztu.campusmap.wifi.WifiPeerManager
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.util.concurrent.CopyOnWriteArraySet

/**
 * GPS lokasiyasını, Wi-Fi cihaz radarını, qeyd edilmiş yerləri və "Mən burdayam!"
 * bildirişlərini tək mərkəzdən idarə edən koordinator.
 *
 * Həm MainActivity, həm də CampusBackgroundService bu obyektə qoşulur ki,
 * port toqquşması olmadan arxa planda və ön planda eyni data işləsin.
 */
object CampusLiveCoordinator {

    const val PING_CHANNEL_ID = "aztu_ping_channel"
    const val EXTRA_PIN_DEVICE_ID = "extra_pin_device_id"

    interface Listener {
        fun onLocationUpdated(lat: Double, lng: Double, accuracy: Float, building: Building?) {}
        fun onPeersUpdated(peers: List<PeerDevice>) {}
        fun onRadarStatusUpdated(status: WifiPeerManager.WifiRadarStatus) {}
        fun onPinsUpdated(pins: List<PinnedSpot>) {}
        fun onPingArrived(event: WifiPeerManager.PingEvent, pin: PinnedSpot) {}
    }

    private var initialized = false
    private lateinit var appContext: Context
    lateinit var devicePrefs: DevicePrefs
        private set
    private lateinit var wifiPeerManager: WifiPeerManager
    private lateinit var fusedClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback

    private val listeners = CopyOnWriteArraySet<Listener>()
    private var locationStarted = false
    private var uiActive = false
    private var serviceActive = false

    @Volatile var lastLat: Double? = null
        private set
    @Volatile var lastLng: Double? = null
        private set
    @Volatile var lastAccuracy: Float = 0f
        private set
    @Volatile var lastBuilding: Building? = null
        private set
    @Volatile var currentPeers: List<PeerDevice> = emptyList()
        private set
    @Volatile var currentStatus: WifiPeerManager.WifiRadarStatus? = null
        private set
    @Volatile var pinnedSpots: List<PinnedSpot> = emptyList()
        private set

    fun ensureInit(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            devicePrefs = DevicePrefs(appContext)
            pinnedSpots = devicePrefs.getPinnedSpots()

            wifiPeerManager = WifiPeerManager(
                context = appContext,
                prefs = devicePrefs,
                onPeersChanged = { peers ->
                    currentPeers = peers
                    listeners.forEach { it.onPeersUpdated(peers) }
                },
                onStatusChanged = { status ->
                    currentStatus = status
                    listeners.forEach { it.onRadarStatusUpdated(status) }
                },
                onPingReceived = { event -> handlePingReceived(event) }
            )

            fusedClient = LocationServices.getFusedLocationProviderClient(appContext)
            locationCallback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    result.lastLocation?.let { handleLocation(it) }
                }
            }
            initialized = true
        }
    }

    fun addListener(listener: Listener) {
        listeners.add(listener)
        if (lastLat != null && lastLng != null) {
            listener.onLocationUpdated(lastLat!!, lastLng!!, lastAccuracy, lastBuilding)
        }
        listener.onPeersUpdated(currentPeers)
        currentStatus?.let { listener.onRadarStatusUpdated(it) }
        listener.onPinsUpdated(pinnedSpots)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun setUiActive(context: Context, active: Boolean) {
        ensureInit(context)
        uiActive = active
        syncEngines()
    }

    fun setServiceActive(context: Context, active: Boolean) {
        ensureInit(context)
        serviceActive = active
        syncEngines()
    }

    fun syncEngines() {
        if (!initialized) return
        val shouldRun = uiActive || serviceActive
        if (shouldRun) {
            startLocationIfPermitted()
            if (devicePrefs.isRadarEnabled()) {
                wifiPeerManager.start()
            } else {
                wifiPeerManager.stop()
            }
        } else {
            stopLocation()
            wifiPeerManager.stop()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationIfPermitted() {
        val granted = ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted || locationStarted) return

        val intervalMs = if (uiActive) 2500L else 5000L
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs).apply {
            setMinUpdateIntervalMillis(if (uiActive) 1000L else 2500L)
            setMinUpdateDistanceMeters(if (uiActive) 1.5f else 3f)
        }.build()

        try {
            fusedClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null) handleLocation(loc)
            }
            fusedClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
            locationStarted = true
        } catch (_: SecurityException) {}
    }

    private fun stopLocation() {
        if (!locationStarted) return
        try {
            fusedClient.removeLocationUpdates(locationCallback)
        } catch (_: Exception) {}
        locationStarted = false
    }

    private fun handleLocation(loc: Location) {
        val lat = loc.latitude
        val lng = loc.longitude
        lastLat = lat
        lastLng = lng
        lastAccuracy = loc.accuracy
        val building = BuildingRepository.findBuildingAtLocation(lat, lng)
        lastBuilding = building

        wifiPeerManager.updateSelfLocation(lat, lng, building?.id, building?.name)
        listeners.forEach { it.onLocationUpdated(lat, lng, loc.accuracy, building) }
    }

    private fun handlePingReceived(event: WifiPeerManager.PingEvent) {
        val sender = event.sender
        val bName = sender.buildingName
            ?: BuildingRepository.findBuildingAtLocation(sender.lat, sender.lng)?.name
            ?: if (BuildingRepository.isInsideCampus(sender.lat, sender.lng)) "Kampus həyəti" else "Kampus xaricində"

        val pin = PinnedSpot(
            deviceId = sender.deviceId,
            label = sender.displayName,
            lat = sender.lat,
            lng = sender.lng,
            buildingId = sender.buildingId,
            buildingName = bName,
            message = event.message,
            pinnedAtMs = event.receivedAtMs
        )
        devicePrefs.savePinnedSpot(pin)
        pinnedSpots = devicePrefs.getPinnedSpots()

        listeners.forEach {
            it.onPinsUpdated(pinnedSpots)
            it.onPingArrived(event, pin)
        }
        showPingNotification(pin)
    }

    fun pinPeerLocation(peer: PeerDevice): PinnedSpot {
        val bName = peer.buildingName
            ?: BuildingRepository.findBuildingAtLocation(peer.lat, peer.lng)?.name
            ?: if (BuildingRepository.isInsideCampus(peer.lat, peer.lng)) "Kampus həyəti" else "Kampus xaricində"

        val pin = PinnedSpot(
            deviceId = peer.deviceId,
            label = peer.displayName,
            lat = peer.lat,
            lng = peer.lng,
            buildingId = peer.buildingId,
            buildingName = bName,
            message = "Yer qeyd edildi",
            pinnedAtMs = System.currentTimeMillis()
        )
        devicePrefs.savePinnedSpot(pin)
        pinnedSpots = devicePrefs.getPinnedSpots()
        listeners.forEach { it.onPinsUpdated(pinnedSpots) }
        return pin
    }

    fun removePin(deviceId: String) {
        devicePrefs.removePinnedSpot(deviceId)
        pinnedSpots = devicePrefs.getPinnedSpots()
        listeners.forEach { it.onPinsUpdated(pinnedSpots) }
    }

    fun clearAllPins() {
        devicePrefs.clearPinnedSpots()
        pinnedSpots = emptyList()
        listeners.forEach { it.onPinsUpdated(pinnedSpots) }
    }

    fun sendHerePing(targetDeviceId: String? = null): Boolean {
        if (!initialized) return false
        return wifiPeerManager.sendHerePing(targetDeviceId, "Mən burdayam!")
    }

    fun addManualPeerIp(ip: String) {
        if (initialized) wifiPeerManager.addManualPeerIp(ip)
    }

    fun refreshAliases() {
        if (!initialized) return
        wifiPeerManager.refreshAliases()
        // Mövcud qeyd edilmiş nöqtələrin adlarını da yenilə
        val updated = devicePrefs.getPinnedSpots().map { spot ->
            val alias = devicePrefs.getAlias(spot.deviceId)
            if (!alias.isNullOrBlank()) {
                devicePrefs.savePinnedSpot(spot.copy(label = alias))
                spot.copy(label = alias)
            } else {
                spot
            }
        }
        pinnedSpots = updated
        listeners.forEach { it.onPinsUpdated(pinnedSpots) }
    }

    private fun showPingNotification(pin: PinnedSpot) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                PING_CHANNEL_ID,
                "Mən Burdayam Bildirişləri",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Digər cihazların göndərdiyi yer bildirişləri"
                enableVibration(true)
            }
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_PIN_DEVICE_ID, pin.deviceId)
        }
        val pi = PendingIntent.getActivity(
            appContext,
            5000 + (pin.deviceId.hashCode() and 0x0FFF),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val locLabel = pin.buildingName ?: "Kampus"
        val body = "${pin.message} • Yer: $locLabel (Xəritədə görmək üçün toxunun)"

        val notif = NotificationCompat.Builder(appContext, PING_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle("👋 ${pin.label}: Mən burdayam!")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        try {
            NotificationManagerCompat.from(appContext)
                .notify(5500 + (pin.deviceId.hashCode() and 0x0FFF), notif)
        } catch (_: SecurityException) {}
    }
}
