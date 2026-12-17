package com.aztu.campusmap

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.aztu.campusmap.data.BuildingRepository
import com.aztu.campusmap.data.PlaceRepository
import com.aztu.campusmap.model.Building
import com.aztu.campusmap.model.CampusPlace
import com.aztu.campusmap.model.LessonSlot
import com.aztu.campusmap.model.PeerDevice
import com.aztu.campusmap.model.PinnedSpot
import com.aztu.campusmap.schedule.LessonAlarmScheduler
import com.aztu.campusmap.schedule.SchedulePrefs
import com.aztu.campusmap.service.CampusBackgroundService
import com.aztu.campusmap.service.CampusLiveCoordinator
import com.aztu.campusmap.wifi.DevicePrefs
import com.aztu.campusmap.wifi.WifiPeerManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * AZTU 3D Kampus Xəritəsi — Əsas Aktiviti.
 *
 * GPS, 3D xəritə, yerlər bələdçisi, 5 günlük dərs bildirişləri,
 * Wi-Fi cihaz radarı və arxa plan xidmətini idarə edir.
 */
class MainActivity : AppCompatActivity(), CampusLiveCoordinator.Listener {

    // ── UI elementləri ───────────────────────────────────
    private lateinit var mapView: Campus3DView
    private lateinit var statusCard: MaterialCardView
    private lateinit var statusText: TextView
    private lateinit var gpsStatusText: TextView
    private lateinit var gpsIndicator: View
    private lateinit var settingsButton: MaterialButton
    private lateinit var recenterButton: MaterialButton
    private lateinit var placesButton: MaterialButton
    private lateinit var scheduleButton: MaterialButton
    private lateinit var wifiPeersButton: MaterialButton
    private lateinit var guidanceCard: MaterialCardView
    private lateinit var guidanceTitleText: TextView
    private lateinit var guidanceDetailText: TextView
    private lateinit var stopGuidanceButton: MaterialButton

    // ── Vəziyyət ─────────────────────────────────────────
    private var lastBuilding: Building? = null
    private var lastLat: Double? = null
    private var lastLng: Double? = null
    private var activeNavPlace: CampusPlace? = null
    private var announcedArrival = false

    // ── Prefs & Panellər ─────────────────────────────────
    private lateinit var devicePrefs: DevicePrefs
    private lateinit var schedulePrefs: SchedulePrefs
    private var currentPeers: List<PeerDevice> = emptyList()
    private var currentPins: List<PinnedSpot> = emptyList()
    private var currentRadarStatus: WifiPeerManager.WifiRadarStatus? = null
    private var activePeersSheet: BottomSheetDialog? = null
    private var activePeersView: View? = null
    private var activeSettingsView: View? = null

    companion object {
        private const val REQ_LOCATION = 1001
        private const val REQ_NOTIFICATIONS = 1002
    }

    // ── Lifecycle ────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        CampusLiveCoordinator.ensureInit(this)
        devicePrefs = CampusLiveCoordinator.devicePrefs
        schedulePrefs = SchedulePrefs(this)

        mapView = findViewById(R.id.campusMapView)
        statusCard = findViewById(R.id.statusCard)
        statusText = findViewById(R.id.statusText)
        gpsStatusText = findViewById(R.id.gpsStatusText)
        gpsIndicator = findViewById(R.id.gpsIndicator)
        settingsButton = findViewById(R.id.settingsButton)
        recenterButton = findViewById(R.id.recenterButton)
        placesButton = findViewById(R.id.placesButton)
        scheduleButton = findViewById(R.id.scheduleButton)
        wifiPeersButton = findViewById(R.id.wifiPeersButton)
        guidanceCard = findViewById(R.id.guidanceCard)
        guidanceTitleText = findViewById(R.id.guidanceTitleText)
        guidanceDetailText = findViewById(R.id.guidanceDetailText)
        stopGuidanceButton = findViewById(R.id.stopGuidanceButton)

        LessonAlarmScheduler.scheduleAll(this)
        updateScheduleButtonLabel()

        mapView.onBuildingTapped = { building ->
            Toast.makeText(
                this,
                "${building.name} — ${building.description}",
                Toast.LENGTH_SHORT
            ).show()
        }

        mapView.onPeerTapped = { peer -> showPeerQuickActions(peer) }
        mapView.onPinTapped = { pin -> showPinQuickActions(pin) }

        settingsButton.setOnClickListener { showSettingsSheet() }
        recenterButton.setOnClickListener { mapView.focusOnUserOrCampus() }
        placesButton.setOnClickListener { showPlacesSheet() }
        scheduleButton.setOnClickListener {
            ensureNotificationPermission()
            showScheduleSheet()
        }
        stopGuidanceButton.setOnClickListener { stopNavigation() }
        wifiPeersButton.setOnClickListener { showWifiPeersSheet() }

        checkLocationPermission()
        handleNotificationIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        CampusLiveCoordinator.addListener(this)
        CampusLiveCoordinator.setUiActive(this, true)
        if (devicePrefs.isBackgroundEnabled() && hasLocationPermission()) {
            CampusBackgroundService.start(this)
        }
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
        CampusLiveCoordinator.removeListener(this)
        CampusLiveCoordinator.setUiActive(this, false)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val bid = intent?.getIntExtra(LessonAlarmScheduler.EXTRA_TARGET_BUILDING_ID, -1) ?: -1
        if (bid in 1..7) {
            PlaceRepository.placeForBuilding(bid)?.let { startNavigationTo(it) }
        }

        val pinDeviceId = intent?.getStringExtra(CampusLiveCoordinator.EXTRA_PIN_DEVICE_ID)
        if (!pinDeviceId.isNullOrBlank()) {
            val pin = devicePrefs.getPinnedSpots().firstOrNull { it.deviceId == pinDeviceId }
            if (pin != null) {
                mapView.focusOnLatLng(pin.lat, pin.lng)
                showPinQuickActions(pin)
            }
        }
    }

    // ── CampusLiveCoordinator.Listener ───────────────────

    override fun onLocationUpdated(lat: Double, lng: Double, accuracy: Float, building: Building?) {
        lastLat = lat
        lastLng = lng

        gpsStatusText.text = String.format(
            "GPS: %.6f, %.6f  (±%.0f m)", lat, lng, accuracy
        )
        setIndicatorColor(R.color.gps_active)

        mapView.updateUserLocation(lat, lng, building)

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
        refreshGuidanceBanner()
    }

    override fun onPeersUpdated(peers: List<PeerDevice>) {
        currentPeers = peers
        mapView.updatePeers(peers)
        wifiPeersButton.text = getString(R.string.wifi_devices_count, peers.size)
        refreshPeersSheetContent()
    }

    override fun onRadarStatusUpdated(status: WifiPeerManager.WifiRadarStatus) {
        currentRadarStatus = status
        refreshPeersSheetContent()
        refreshSettingsSheetContent()
    }

    override fun onPinsUpdated(pins: List<PinnedSpot>) {
        currentPins = pins
        mapView.updatePinnedSpots(pins)
        refreshPeersSheetContent()
        refreshSettingsSheetContent()
    }

    override fun onPingArrived(event: WifiPeerManager.PingEvent, pin: PinnedSpot) {
        Toast.makeText(
            this,
            "👋 ${pin.label}: Mən burdayam! (${pin.buildingName ?: "Kampus"})",
            Toast.LENGTH_LONG
        ).show()
    }

    // ── Ayarlar Paneli (Arxa Plan Rejimi və s.) ──────────

    private fun showSettingsSheet() {
        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        sheet.setContentView(view)

        val bgSwitch = view.findViewById<MaterialSwitch>(R.id.settingsBackgroundSwitch)
        val radarSwitch = view.findViewById<MaterialSwitch>(R.id.settingsRadarSwitch)
        val editNameBtn = view.findViewById<MaterialButton>(R.id.settingsEditNameButton)
        val schedSwitch = view.findViewById<MaterialSwitch>(R.id.settingsScheduleSwitch)
        val clearPinsBtn = view.findViewById<MaterialButton>(R.id.settingsClearPinsButton)

        bgSwitch.isChecked = devicePrefs.isBackgroundEnabled()
        radarSwitch.isChecked = devicePrefs.isRadarEnabled()
        schedSwitch.isChecked = schedulePrefs.isMasterEnabled()

        bgSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                if (!hasLocationPermission()) {
                    bgSwitch.isChecked = false
                    checkLocationPermission()
                    Toast.makeText(this, "Əvvəlcə lokasiya icazəsi verin", Toast.LENGTH_SHORT).show()
                    return@setOnCheckedChangeListener
                }
                ensureNotificationPermission()
                devicePrefs.setBackgroundEnabled(true)
                CampusBackgroundService.start(this)
                Toast.makeText(
                    this,
                    "🔄 Arxa planda işləmə aktiv edildi",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                devicePrefs.setBackgroundEnabled(false)
                CampusBackgroundService.stop(this)
                Toast.makeText(this, "Arxa plan xidməti dayandırıldı", Toast.LENGTH_SHORT).show()
            }
        }

        radarSwitch.setOnCheckedChangeListener { _, isChecked ->
            devicePrefs.setRadarEnabled(isChecked)
            CampusLiveCoordinator.syncEngines()
            refreshSettingsSheetContent()
        }

        editNameBtn.setOnClickListener { showEditMyNameDialog() }

        schedSwitch.setOnCheckedChangeListener { _, isChecked ->
            schedulePrefs.setMasterEnabled(isChecked)
            if (isChecked) ensureNotificationPermission()
            LessonAlarmScheduler.scheduleAll(this)
            updateScheduleButtonLabel()
        }

        clearPinsBtn.setOnClickListener {
            CampusLiveCoordinator.clearAllPins()
            Toast.makeText(this, "Qeyd edilmiş yerlər təmizləndi", Toast.LENGTH_SHORT).show()
        }

        sheet.setOnDismissListener { activeSettingsView = null }
        activeSettingsView = view
        refreshSettingsSheetContent()
        sheet.show()
    }

    private fun refreshSettingsSheetContent() {
        val view = activeSettingsView ?: return
        val wifiInfo = view.findViewById<TextView>(R.id.settingsWifiInfoText)
        val nameTv = view.findViewById<TextView>(R.id.settingsMyNameText)
        val pinsTv = view.findViewById<TextView>(R.id.settingsPinsCountText)

        val status = currentRadarStatus
        wifiInfo.text = when {
            !devicePrefs.isRadarEnabled() -> "Söndürülüb"
            status == null || !status.wifiConnected -> "Wi-Fi qoşulu deyil"
            else -> "Aktiv • IP: ${status.localIp ?: "—"} • ${status.peerCount} cihaz"
        }
        nameTv.text = "👤 Öz adım: ${devicePrefs.getMyName()}"
        pinsTv.text = "📌 Qeyd edilmiş yerlər: ${currentPins.size}"
    }

    // ── Universitet Yerlər Siyahısı və Bələdçilik ─────────

    private fun showPlacesSheet() {
        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_places, null)
        sheet.setContentView(view)

        val container = view.findViewById<LinearLayout>(R.id.placesContainer)
        val inflater = LayoutInflater.from(this)
        val places = PlaceRepository.getPlaces()

        for (place in places) {
            val row = inflater.inflate(R.layout.item_place, container, false)
            val emojiTv = row.findViewById<TextView>(R.id.placeEmojiText)
            val nameTv = row.findViewById<TextView>(R.id.placeNameText)
            val subTv = row.findViewById<TextView>(R.id.placeSubtitleText)
            val goBtn = row.findViewById<MaterialButton>(R.id.navigatePlaceButton)

            emojiTv.text = place.iconEmoji
            nameTv.text = place.name

            val distStr = if (lastLat != null && lastLng != null) {
                val meters = PlaceRepository.routeDistanceMeters(lastLat!!, lastLng!!, place).roundToInt()
                " • ~$meters m"
            } else {
                ""
            }
            subTv.text = "${place.locationLabel}$distStr"

            goBtn.setOnClickListener {
                startNavigationTo(place)
                sheet.dismiss()
            }
            row.setOnClickListener {
                startNavigationTo(place)
                sheet.dismiss()
            }

            container.addView(row)
        }

        sheet.show()
    }

    private fun startNavigationTo(place: CampusPlace) {
        activeNavPlace = place
        announcedArrival = false
        mapView.setNavigationTarget(place)
        guidanceCard.visibility = View.VISIBLE
        refreshGuidanceBanner()
    }

    private fun stopNavigation() {
        activeNavPlace = null
        announcedArrival = false
        mapView.setNavigationTarget(null)
        guidanceCard.visibility = View.GONE
    }

    private fun refreshGuidanceBanner() {
        val place = activeNavPlace ?: return
        guidanceTitleText.text = "🧭 Hədəf: ${place.iconEmoji} ${place.name} (${place.locationLabel})"

        val lat = lastLat
        val lng = lastLng
        if (lat == null || lng == null) {
            guidanceDetailText.text = "GPS siqnalı gözlənilir… 3D xəritədə yer göstərildi."
            guidanceCard.setCardBackgroundColor(Color.parseColor("#E8F5E9"))
            return
        }

        val routeMeters = PlaceRepository.routeDistanceMeters(lat, lng, place).roundToInt()
        val straightMeters = place.distanceMetersFrom(lat, lng).roundToInt()

        if (straightMeters <= 14) {
            guidanceDetailText.text = "🎉 Çatdınız! ${place.name} buradadır."
            guidanceCard.setCardBackgroundColor(Color.parseColor("#C8E6C9"))
            if (!announcedArrival) {
                announcedArrival = true
                Toast.makeText(this, "🎉 ${place.name} məkanına çatdınız!", Toast.LENGTH_LONG).show()
            }
        } else {
            val mins = ((routeMeters / 70.0).coerceAtLeast(1.0)).roundToInt()
            val dirHint = place.directionHintFrom(lat, lng)
            val insideCampus = BuildingRepository.isInsideCampus(lat, lng)
            val extraHint = if (!insideCampus) {
                "Kampusa daxil olun (${place.locationLabel})"
            } else {
                "$dirHint → ${place.locationLabel}"
            }
            guidanceDetailText.text = "📏 ~$routeMeters m (~$mins dəq piyada) • $extraHint"
            guidanceCard.setCardBackgroundColor(Color.parseColor("#E8F5E9"))
        }
    }

    // ── Dərs Cədvəli və 3 dəq Bildiriş Sistemi ────────────

    private fun updateScheduleButtonLabel() {
        val next = schedulePrefs.getNextNotification()
        scheduleButton.text = if (next != null) {
            "📅 ${next.first.startTimeText}"
        } else {
            getString(R.string.schedule_menu)
        }
    }

    private fun showScheduleSheet() {
        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_schedule, null)
        sheet.setContentView(view)

        val masterSwitch = view.findViewById<MaterialSwitch>(R.id.scheduleMasterSwitch)
        val nextText = view.findViewById<TextView>(R.id.scheduleNextText)
        val testBtn = view.findViewById<MaterialButton>(R.id.testNotifButton)
        val exactPermBtn = view.findViewById<MaterialButton>(R.id.exactAlarmPermButton)
        val container = view.findViewById<LinearLayout>(R.id.lessonsContainer)

        masterSwitch.isChecked = schedulePrefs.isMasterEnabled()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !LessonAlarmScheduler.canScheduleExact(this)
        ) {
            exactPermBtn.visibility = View.VISIBLE
            exactPermBtn.setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM))
                } catch (_: Exception) {}
            }
        }

        fun renderSlots() {
            val next = schedulePrefs.getNextNotification()
            nextText.text = if (!schedulePrefs.isMasterEnabled()) {
                "Bildirişlər söndürülüb"
            } else if (next != null) {
                val (slot, cal) = next
                val dayName = when (cal.get(Calendar.DAY_OF_WEEK)) {
                    Calendar.MONDAY -> "B.e"
                    Calendar.TUESDAY -> "Ç.a"
                    Calendar.WEDNESDAY -> "Çər"
                    Calendar.THURSDAY -> "C.a"
                    Calendar.FRIDAY -> "Cümə"
                    else -> ""
                }
                "Növbəti bildiriş: $dayName ${slot.notifyTimeText} (${slot.startTimeText} dərsi)"
            } else {
                "Aktiv dərs saatı yoxdur"
            }

            container.removeAllViews()
            val inflater = LayoutInflater.from(this)
            for (slot in schedulePrefs.getSlots()) {
                val row = inflater.inflate(R.layout.item_lesson, container, false)
                val timeTv = row.findViewById<TextView>(R.id.lessonTimeText)
                val notifyTv = row.findViewById<TextView>(R.id.lessonNotifyTimeText)
                val titleTv = row.findViewById<TextView>(R.id.lessonTitleText)
                val subTv = row.findViewById<TextView>(R.id.lessonSubtitleText)
                val goBtn = row.findViewById<MaterialButton>(R.id.lessonGoButton)
                val editBtn = row.findViewById<MaterialButton>(R.id.lessonEditButton)
                val slotSwitch = row.findViewById<MaterialSwitch>(R.id.lessonSwitch)

                timeTv.text = slot.startTimeText
                notifyTv.text = "🔔 ${slot.notifyTimeText}"
                titleTv.text = slot.subject.ifBlank { "${slot.id + 1}-ci dərs" }
                subTv.text = if (slot.buildingId != null) {
                    "Korpus ${slot.buildingId}"
                } else {
                    "Korpus təyin edilməyib (✏️ toxunun)"
                }

                if (slot.buildingId != null) {
                    goBtn.visibility = View.VISIBLE
                    goBtn.setOnClickListener {
                        PlaceRepository.placeForBuilding(slot.buildingId)?.let { place ->
                            startNavigationTo(place)
                            sheet.dismiss()
                        }
                    }
                }

                editBtn.setOnClickListener {
                    showEditLessonDialog(slot) {
                        LessonAlarmScheduler.scheduleAll(this)
                        updateScheduleButtonLabel()
                        renderSlots()
                    }
                }

                slotSwitch.isChecked = slot.enabled
                slotSwitch.setOnCheckedChangeListener { _, isChecked ->
                    schedulePrefs.setSlotEnabled(slot.id, isChecked)
                    LessonAlarmScheduler.scheduleAll(this)
                    updateScheduleButtonLabel()
                    renderSlots()
                }

                container.addView(row)
            }
        }

        masterSwitch.setOnCheckedChangeListener { _, isChecked ->
            schedulePrefs.setMasterEnabled(isChecked)
            if (isChecked) ensureNotificationPermission()
            LessonAlarmScheduler.scheduleAll(this)
            updateScheduleButtonLabel()
            renderSlots()
        }

        testBtn.setOnClickListener {
            ensureNotificationPermission()
            val sampleSlot = schedulePrefs.getSlots().firstOrNull { it.enabled }
                ?: schedulePrefs.getSlots().first()
            LessonAlarmScheduler.showLessonNotification(this, sampleSlot, isTest = true)
            Toast.makeText(this, "Test bildirişi göndərildi", Toast.LENGTH_SHORT).show()
        }

        renderSlots()
        sheet.show()
    }

    private fun showEditLessonDialog(slot: LessonSlot, onSaved: () -> Unit) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }

        val subjectInput = EditText(this).apply {
            setText(slot.subject)
            hint = "Fənn adı (məs: Riyaziyyat)"
            setSingleLine()
        }

        val options = arrayOf(
            "Korpus seçilməyib",
            "Korpus 1", "Korpus 2", "Korpus 3",
            "Korpus 4", "Korpus 5", "Korpus 6", "Korpus 7"
        )
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options)
            setSelection(slot.buildingId ?: 0)
        }

        layout.addView(subjectInput)
        layout.addView(spinner)

        AlertDialog.Builder(this)
            .setTitle("${slot.startTimeText} dərsi (bildiriş ${slot.notifyTimeText})")
            .setView(layout)
            .setPositiveButton("Yadda saxla") { _, _ ->
                val pos = spinner.selectedItemPosition
                val bid = if (pos in 1..7) pos else null
                schedulePrefs.updateSlotDetails(slot.id, subjectInput.text.toString(), bid)
                onSaved()
            }
            .setNegativeButton("Ləğv et", null)
            .show()
    }

    // ── Wi-Fi Cihaz Radarı + "Mən Burdayam!" + Yer Qeydi ──

    private fun showWifiPeersSheet() {
        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_wifi_peers, null)
        sheet.setContentView(view)

        val radarSwitch = view.findViewById<MaterialSwitch>(R.id.radarSwitch)
        val editMyNameButton = view.findViewById<MaterialButton>(R.id.editMyNameButton)
        val pingAllButton = view.findViewById<MaterialButton>(R.id.pingAllButton)
        val addIpButton = view.findViewById<MaterialButton>(R.id.addIpButton)

        radarSwitch.isChecked = devicePrefs.isRadarEnabled()
        radarSwitch.setOnCheckedChangeListener { _, isChecked ->
            devicePrefs.setRadarEnabled(isChecked)
            CampusLiveCoordinator.syncEngines()
        }

        editMyNameButton.setOnClickListener { showEditMyNameDialog() }

        pingAllButton.setOnClickListener {
            sendHerePingWithFeedback(targetDeviceId = null, targetLabel = "Bütün cihazlara")
        }

        addIpButton.setOnClickListener { showAddManualIpDialog() }

        sheet.setOnDismissListener {
            activePeersSheet = null
            activePeersView = null
        }

        activePeersSheet = sheet
        activePeersView = view
        refreshPeersSheetContent()
        sheet.show()
    }

    private fun refreshPeersSheetContent() {
        val view = activePeersView ?: return
        val statusSubtitle = view.findViewById<TextView>(R.id.wifiStatusSubtitle)
        val myNameText = view.findViewById<TextView>(R.id.myNameText)
        val peersHeaderText = view.findViewById<TextView>(R.id.peersHeaderText)
        val emptyPeersText = view.findViewById<TextView>(R.id.emptyPeersText)
        val peersContainer = view.findViewById<LinearLayout>(R.id.peersContainer)
        val pinnedHeaderText = view.findViewById<TextView>(R.id.pinnedHeaderText)
        val pinnedContainer = view.findViewById<LinearLayout>(R.id.pinnedContainer)

        val status = currentRadarStatus
        statusSubtitle.text = when {
            !devicePrefs.isRadarEnabled() -> "Radar söndürülüb"
            status == null || !status.wifiConnected -> "Wi-Fi qoşulu deyil (Wi-Fi-a qoşulun)"
            else -> "Aktiv • IP: ${status.localIp ?: "—"}"
        }

        myNameText.text = "Öz adım: ${devicePrefs.getMyName()}"
        peersHeaderText.text = "Kampusdakı cihazlar (${currentPeers.size})"

        peersContainer.removeAllViews()
        val inflater = LayoutInflater.from(this)
        val now = System.currentTimeMillis()

        if (currentPeers.isEmpty()) {
            emptyPeersText.visibility = View.VISIBLE
        } else {
            emptyPeersText.visibility = View.GONE
            for (peer in currentPeers) {
                val row = inflater.inflate(R.layout.item_wifi_peer, peersContainer, false)
                val dot = row.findViewById<View>(R.id.peerColorDot)
                val nameTv = row.findViewById<TextView>(R.id.peerNameText)
                val locTv = row.findViewById<TextView>(R.id.peerLocationText)
                val renameBtn = row.findViewById<MaterialButton>(R.id.renamePeerButton)
                val pingBtn = row.findViewById<MaterialButton>(R.id.pingPeerButton)
                val pinBtn = row.findViewById<MaterialButton>(R.id.pinPeerButton)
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

                renameBtn.setOnClickListener { showRenamePeerDialog(peer) }
                pingBtn.setOnClickListener {
                    sendHerePingWithFeedback(peer.deviceId, peer.displayName)
                }
                pinBtn.setOnClickListener {
                    val pin = CampusLiveCoordinator.pinPeerLocation(peer)
                    Toast.makeText(
                        this,
                        "📌 ${pin.label} (${pin.buildingName}) xəritədə qeyd edildi",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                locateBtn.setOnClickListener {
                    mapView.focusOnLatLng(peer.lat, peer.lng)
                    activePeersSheet?.dismiss()
                }

                peersContainer.addView(row)
            }
        }

        // Qeyd edilmiş yerlər
        pinnedContainer.removeAllViews()
        if (currentPins.isEmpty()) {
            pinnedHeaderText.visibility = View.GONE
        } else {
            pinnedHeaderText.visibility = View.VISIBLE
            pinnedHeaderText.text = "📌 Qeyd edilmiş yerlər (${currentPins.size})"
            for (pin in currentPins) {
                val card = MaterialCardView(this).apply {
                    radius = 12f * resources.displayMetrics.density
                    strokeWidth = (1f * resources.displayMetrics.density).toInt()
                    strokeColor = Color.parseColor("#FFCDD2")
                    setCardBackgroundColor(Color.parseColor("#FFF8F8"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8 * resources.displayMetrics.density).toInt() }
                }
                val inner = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    val pad = (10 * resources.displayMetrics.density).toInt()
                    setPadding(pad, pad, pad, pad)
                    gravity = android.view.Gravity.CENTER_VERTICAL
                }
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val titleTv = TextView(this).apply {
                    text = "📌 ${pin.label}"
                    textSize = 14f
                    setTextColor(Color.parseColor("#B71C1C"))
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }
                val minsAgo = ((now - pin.pinnedAtMs) / 60_000L).coerceAtLeast(0L)
                val timeStr = if (minsAgo == 0L) "indi" else "${minsAgo} dəq əvvəl"
                val subTv = TextView(this).apply {
                    text = "${pin.buildingName ?: "Kampus"} • ${pin.message} • $timeStr"
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#555555"))
                }
                textCol.addView(titleTv)
                textCol.addView(subTv)

                val goBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "🧭 Get"
                    textSize = 11f
                    minWidth = 0
                    setOnClickListener {
                        navigateToPinnedSpot(pin)
                        activePeersSheet?.dismiss()
                    }
                }
                val delBtn = MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                    text = "✕"
                    textSize = 13f
                    minWidth = 0
                    setTextColor(Color.parseColor("#C62828"))
                    setOnClickListener { CampusLiveCoordinator.removePin(pin.deviceId) }
                }

                inner.addView(textCol)
                inner.addView(goBtn)
                inner.addView(delBtn)
                card.addView(inner)
                pinnedContainer.addView(card)
            }
        }
    }

    private fun sendHerePingWithFeedback(targetDeviceId: String?, targetLabel: String) {
        val ok = CampusLiveCoordinator.sendHerePing(targetDeviceId)
        if (ok) {
            Toast.makeText(
                this,
                "👋 \"$targetLabel\" üçün 'Mən burdayam!' bildirişi göndərildi",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(
                this,
                "⚠️ Göndərmək üçün Wi-Fi və GPS aktiv olmalıdır",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun navigateToPinnedSpot(pin: PinnedSpot) {
        val (wx, wy) = BuildingRepository.gpsToWorld3D(pin.lat, pin.lng)
        val place = CampusPlace(
            id = "pin_${pin.deviceId}",
            name = pin.label,
            locationLabel = pin.buildingName ?: "Kampus",
            buildingId = pin.buildingId,
            iconEmoji = "📌",
            lat = pin.lat,
            lng = pin.lng,
            worldX = wx,
            worldY = wy,
            markerZ = 0.45f
        )
        startNavigationTo(place)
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
            .setPositiveButton("👋 Mən burdayam") { _, _ ->
                sendHerePingWithFeedback(peer.deviceId, peer.displayName)
            }
            .setNeutralButton("📌 Qeyd et / Ad") { _, _ ->
                CampusLiveCoordinator.pinPeerLocation(peer)
                showRenamePeerDialog(peer)
            }
            .setNegativeButton("📍 Mərkəzlə") { _, _ ->
                mapView.focusOnLatLng(peer.lat, peer.lng)
            }
            .show()
    }

    private fun showPinQuickActions(pin: PinnedSpot) {
        AlertDialog.Builder(this)
            .setTitle("📌 ${pin.label}")
            .setMessage("Yer: ${pin.buildingName ?: "Kampus"}\nMesaj: ${pin.message}")
            .setPositiveButton("🧭 Yanına get") { _, _ ->
                navigateToPinnedSpot(pin)
            }
            .setNeutralButton("📍 Mərkəzlə") { _, _ ->
                mapView.focusOnLatLng(pin.lat, pin.lng)
            }
            .setNegativeButton("🗑️ Qeydi sil") { _, _ ->
                CampusLiveCoordinator.removePin(pin.deviceId)
            }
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
                CampusLiveCoordinator.refreshAliases()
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
                refreshSettingsSheetContent()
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
                    CampusLiveCoordinator.addManualPeerIp(ip)
                    Toast.makeText(this, "$ip ünvanına sorğu göndərilir…", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Ləğv et", null)
            .show()
    }

    // ── İcazələr ─────────────────────────────────────────

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkLocationPermission() {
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
            CampusLiveCoordinator.syncEngines()
        }
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQ_NOTIFICATIONS
                )
            }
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
                CampusLiveCoordinator.syncEngines()
                if (devicePrefs.isBackgroundEnabled()) {
                    CampusBackgroundService.start(this)
                }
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
