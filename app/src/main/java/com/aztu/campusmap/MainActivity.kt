package com.aztu.campusmap

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.os.Bundle
import android.os.Looper
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.aztu.campusmap.data.BuildingRepository
import com.aztu.campusmap.model.Building
import com.aztu.campusmap.model.PeerDevice
import com.aztu.campusmap.wifi.DevicePrefs
import com.aztu.campusmap.wifi.WifiPeerManager
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import kotlin.math.roundToInt

/**
 * AZTU 3D Kampus Xəritəsi — Əsas Aktiviti.
 *
 * GPS vasitəsilə istifadəçinin hansı korpusda olduğunu poliqon sərhədləri
 * ilə təyin edir, interaktiv 3D xəritədə göstərir və eyni Wi-Fi şəbəkəsindəki
 * digər cihazları tapıb adlandırmağa imkan verir.
 */
class MainActivity : AppCompatActivity() {

    // ── UI elementləri ───────────────────────────────────
    private lateinit var mapView: Campus3DView
    private lateinit var statusCard: MaterialCardView
    private lateinit var statusText: TextView
    private lateinit var gpsStatusText: TextView
    private lateinit var gpsIndicator: View
    private lateinit var recenterButton: MaterialButton
    private lateinit var wifiPeersButton: MaterialButton

    // ── Lokasiya ─────────────────────────────────────────
    private lateinit var fusedClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback
    private var lastBuilding: Building? = null
    private var lastLat: Double? = null
    private var lastLng: Double? = null

    // ── Wi-Fi Cihaz Radarı ───────────────────────────────
    private lateinit var devicePrefs: DevicePrefs
    private lateinit var wifiPeerManager: WifiPeerManager
    private var currentPeers: List<PeerDevice> = emptyList()
    private var currentRadarStatus: WifiPeerManager.WifiRadarStatus? = null
    private var activePeersSheet: BottomSheetDialog? = null
    private var activeSheetView: View? = null

    companion object {
        private const val REQ_LOCATION = 1001
    }

    // ── Lifecycle ────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        mapView = findViewById(R.id.campusMapView)
        statusCard = findViewById(R.id.statusCard)
        statusText = findViewById(R.id.statusText)
        gpsStatusText = findViewById(R.id.gpsStatusText)
        gpsIndicator = findViewById(R.id.gpsIndicator)
        recenterButton = findViewById(R.id.recenterButton)
        wifiPeersButton = findViewById(R.id.wifiPeersButton)

        devicePrefs = DevicePrefs(this)
        wifiPeerManager = WifiPeerManager(
            context = this,
            prefs = devicePrefs,
            onPeersChanged = { peers -> onPeersUpdated(peers) },
            onStatusChanged = { status -> onWifiStatusUpdated(status) }
        )

        mapView.onBuildingTapped = { building ->
            Toast.makeText(
                this,
                "${building.name} — ${building.description}",
                Toast.LENGTH_SHORT
            ).show()
        }

        mapView.onPeerTapped = { peer ->
            showPeerQuickActions(peer)
        }

        recenterButton.setOnClickListener {
            mapView.focusOnUserOrCampus()
        }

        wifiPeersButton.setOnClickListener {
            showWifiPeersSheet()
        }

        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        buildLocationCallback()

        checkPermission()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        if (hasLocationPermission()) startUpdates()
        if (devicePrefs.isRadarEnabled()) wifiPeerManager.start()
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
        fusedClient.removeLocationUpdates(locationCallback)
        wifiPeerManager.stop()
    }

    // ── Lokasiya callback ────────────────────────────────

    private fun buildLocationCallback() {
        locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.lastLocation?.let { onNewLocation(it) }
            }
        }
    }

    /**
     * Yeni GPS mövqeyi alındıqda çağırılır.
     * Poliqon və bina içi tolerans ilə korpusu tapır, 3D xəritəni yeniləyir.
     */
    private fun onNewLocation(loc: Location) {
        val lat = loc.latitude
        val lng = loc.longitude
        lastLat = lat
        lastLng = lng

        gpsStatusText.text = String.format(
            "GPS: %.6f, %.6f  (±%.0f m)", lat, lng, loc.accuracy
        )
        setIndicatorColor(R.color.gps_active)

        val building = BuildingRepository.findBuildingAtLocation(lat, lng)
        mapView.updateUserLocation(lat, lng, building)
        wifiPeerManager.updateSelfLocation(lat, lng, building?.id, building?.name)

        if (building != null) {
            statusText.text = getString(R.string.current_building, building.name) +
                    "\n${building.description}"
            statusText.setTextColor(Color.WHITE)
            statusCard.setCardBackgroundColor(building.color)

            if (lastBuilding?.id != building.id) {
                Toast.makeText(
                    this,
                    "📍 ${building.name}-a daxil oldunuz",
                    Toast.LENGTH_SHORT
                ).show()
            }
        } else if (BuildingRepository.isInsideCampus(lat, lng)) {
            val nearest = BuildingRepository.findNearestBuilding(lat, lng)
            val nearestInfo = if (nearest != null) {
                "\nƏn yaxın: ${nearest.first.name} (~${nearest.second.roundToInt()} m)"
            } else {
                "\nBinanın xaricində"
            }
            statusText.text = "📍 Kampus ərazisindəsiniz$nearestInfo"
            statusText.setTextColor(Color.parseColor("#1B5E20"))
            statusCard.setCardBackgroundColor(Color.parseColor("#E8F5E9"))
        } else {
            statusText.text = getString(R.string.outside_campus)
            statusText.setTextColor(Color.parseColor("#333333"))
            statusCard.setCardBackgroundColor(Color.parseColor("#F5F5F5"))
        }

        lastBuilding = building
    }

    // ── Wi-Fi Cihaz Radarı UI ─────────────────────────────

    private fun onPeersUpdated(peers: List<PeerDevice>) {
        currentPeers = peers
        mapView.updatePeers(peers)
        wifiPeersButton.text = getString(R.string.wifi_devices_count, peers.size)
        refreshPeersSheetContent()
    }

    private fun onWifiStatusUpdated(status: WifiPeerManager.WifiRadarStatus) {
        currentRadarStatus = status
        refreshPeersSheetContent()
    }

    private fun showWifiPeersSheet() {
        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_wifi_peers, null)
        sheet.setContentView(view)

        val radarSwitch = view.findViewById<MaterialSwitch>(R.id.radarSwitch)
        val editMyNameButton = view.findViewById<MaterialButton>(R.id.editMyNameButton)
        val addIpButton = view.findViewById<MaterialButton>(R.id.addIpButton)

        radarSwitch.isChecked = devicePrefs.isRadarEnabled()
        radarSwitch.setOnCheckedChangeListener { _, isChecked ->
            devicePrefs.setRadarEnabled(isChecked)
            if (isChecked) {
                wifiPeerManager.start()
            } else {
                wifiPeerManager.stop()
            }
        }

        editMyNameButton.setOnClickListener {
            showEditMyNameDialog()
        }

        addIpButton.setOnClickListener {
            showAddManualIpDialog()
        }

        sheet.setOnDismissListener {
            activePeersSheet = null
            activeSheetView = null
        }

        activePeersSheet = sheet
        activeSheetView = view
        refreshPeersSheetContent()
        sheet.show()
    }

    private fun refreshPeersSheetContent() {
        val view = activeSheetView ?: return
        val statusSubtitle = view.findViewById<TextView>(R.id.wifiStatusSubtitle)
        val myNameText = view.findViewById<TextView>(R.id.myNameText)
        val peersHeaderText = view.findViewById<TextView>(R.id.peersHeaderText)
        val emptyPeersText = view.findViewById<TextView>(R.id.emptyPeersText)
        val peersContainer = view.findViewById<LinearLayout>(R.id.peersContainer)

        val status = currentRadarStatus
        statusSubtitle.text = when {
            !devicePrefs.isRadarEnabled() -> "Radar söndürülüb"
            status == null || !status.wifiConnected -> "Wi-Fi qoşulu deyil (Wi-Fi-a qoşulun)"
            else -> "Aktiv • IP: ${status.localIp ?: "—"}"
        }

        myNameText.text = "Öz adım: ${devicePrefs.getMyName()}"
        peersHeaderText.text = "Kampusdakı cihazlar (${currentPeers.size})"

        peersContainer.removeAllViews()
        if (currentPeers.isEmpty()) {
            emptyPeersText.visibility = View.VISIBLE
            return
        }
        emptyPeersText.visibility = View.GONE

        val inflater = LayoutInflater.from(this)
        val now = System.currentTimeMillis()

        for (peer in currentPeers) {
            val row = inflater.inflate(R.layout.item_wifi_peer, peersContainer, false)
            val dot = row.findViewById<View>(R.id.peerColorDot)
            val nameTv = row.findViewById<TextView>(R.id.peerNameText)
            val locTv = row.findViewById<TextView>(R.id.peerLocationText)
            val renameBtn = row.findViewById<MaterialButton>(R.id.renamePeerButton)
            val locateBtn = row.findViewById<MaterialButton>(R.id.locatePeerButton)

            val rgb = peer.markerColorRgb()
            val dotColor = Color.rgb(
                (rgb[0] * 255).toInt(),
                (rgb[1] * 255).toInt(),
                (rgb[2] * 255).toInt()
            )
            (dot.background as? GradientDrawable)?.setColor(dotColor)

            nameTv.text = if (!peer.customAlias.isNullOrBlank()) {
                "${peer.customAlias} (${peer.broadcastName})"
            } else {
                peer.broadcastName
            }

            locTv.text = formatPeerLocationSummary(peer, now)

            renameBtn.setOnClickListener {
                showRenamePeerDialog(peer)
            }

            locateBtn.setOnClickListener {
                mapView.focusOnLatLng(peer.lat, peer.lng)
                activePeersSheet?.dismiss()
            }

            peersContainer.addView(row)
        }
    }

    private fun formatPeerLocationSummary(peer: PeerDevice, nowMs: Long): String {
        val detectedBuilding = peer.buildingName
            ?: BuildingRepository.findBuildingAtLocation(peer.lat, peer.lng)?.name
            ?: if (BuildingRepository.isInsideCampus(peer.lat, peer.lng)) {
                "Kampus həyəti"
            } else {
                "Kampus xaricində"
            }

        val distPart = if (lastLat != null && lastLng != null) {
            val d = peer.distanceMetersFrom(lastLat!!, lastLng!!).roundToInt()
            " • ~$d m"
        } else {
            ""
        }

        val secAgo = ((nowMs - peer.lastSeenMs) / 1000L).coerceAtLeast(0L)
        val timePart = if (secAgo <= 4L) "indi" else "${secAgo}s əvvəl"
        return "$detectedBuilding$distPart • $timePart"
    }

    private fun showPeerQuickActions(peer: PeerDevice) {
        val locSummary = formatPeerLocationSummary(peer, System.currentTimeMillis())
        AlertDialog.Builder(this)
            .setTitle("📱 ${peer.displayName}")
            .setMessage("Mövqe: $locSummary\nIP: ${peer.ipAddress.ifBlank { "—" }}")
            .setPositiveButton("✏️ Adlandır") { _, _ ->
                showRenamePeerDialog(peer)
            }
            .setNeutralButton("📍 3D-də mərkəzlə") { _, _ ->
                mapView.focusOnLatLng(peer.lat, peer.lng)
            }
            .setNegativeButton("Bağla", null)
            .show()
    }

    private fun showRenamePeerDialog(peer: PeerDevice) {
        val input = EditText(this).apply {
            setText(peer.customAlias ?: "")
            hint = "Məs: Dostum Əli"
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Cihazı adlandır")
            .setMessage("Orijinal ad: ${peer.broadcastName}\n(Boş buraxsanız orijinal ad qalacaq)")
            .setView(input)
            .setPositiveButton("Yadda saxla") { _, _ ->
                devicePrefs.setAlias(peer.deviceId, input.text.toString())
                wifiPeerManager.refreshAliases()
            }
            .setNegativeButton("Ləğv et", null)
            .show()
    }

    private fun showEditMyNameDialog() {
        val input = EditText(this).apply {
            setText(devicePrefs.getMyName())
            hint = "Məs: Tuqay"
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Öz cihaz adınız")
            .setMessage("Eyni Wi-Fi-dakı digər istifadəçilər sizi bu adla görəcək:")
            .setView(input)
            .setPositiveButton("Saxla") { _, _ ->
                devicePrefs.setMyName(input.text.toString())
                refreshPeersSheetContent()
            }
            .setNegativeButton("Ləğv et", null)
            .show()
    }

    private fun showAddManualIpDialog() {
        val input = EditText(this).apply {
            hint = "Məs: 192.168.1.42"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("IP ilə cihaz əlavə et")
            .setMessage("Universitet Wi-Fi-ı avtomatik tapmanı məhdudlaşdırırsa, digər telefonun ekranındakı IP ünvanını daxil edin:")
            .setView(input)
            .setPositiveButton("Qoşul") { _, _ ->
                val ip = input.text.toString().trim()
                if (ip.isNotEmpty()) {
                    wifiPeerManager.addManualPeerIp(ip)
                    Toast.makeText(this, "$ip ünvanına sorğu göndərilir…", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Ləğv et", null)
            .show()
    }

    // ── Lokasiya yeniləmələri ────────────────────────────

    private fun startUpdates() {
        val request = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY, 2500L
        ).apply {
            setMinUpdateIntervalMillis(1000L)
            setMinUpdateDistanceMeters(1.5f)
        }.build()

        if (!hasLocationPermission()) return

        try {
            fusedClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null) onNewLocation(loc)
            }
            fusedClient.requestLocationUpdates(
                request, locationCallback, Looper.getMainLooper()
            )
            if (lastBuilding == null) {
                gpsStatusText.text = getString(R.string.gps_searching)
            }
        } catch (e: SecurityException) {
            gpsStatusText.text = getString(R.string.gps_no_permission)
        }
    }

    // ── İcazələr ─────────────────────────────────────────

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkPermission() {
        if (!hasLocationPermission()) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                REQ_LOCATION
            )
        } else {
            startUpdates()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION) {
            if (grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            ) {
                startUpdates()
            } else {
                statusText.text = getString(R.string.permission_denied)
                gpsStatusText.text = getString(R.string.gps_no_permission)
                setIndicatorColor(R.color.accent)
            }
        }
    }

    // ── Yardımçı ─────────────────────────────────────────

    private fun setIndicatorColor(colorRes: Int) {
        val drawable = gpsIndicator.background
        if (drawable is GradientDrawable) {
            drawable.setColor(ContextCompat.getColor(this, colorRes))
        }
    }
}
