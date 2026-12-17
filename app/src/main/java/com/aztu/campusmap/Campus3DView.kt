package com.aztu.campusmap

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import com.aztu.campusmap.data.BuildingRepository
import com.aztu.campusmap.data.PlaceRepository
import com.aztu.campusmap.model.Building
import com.aztu.campusmap.model.CampusPlace
import com.aztu.campusmap.model.PeerDevice
import com.aztu.campusmap.model.PinnedSpot
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * AZTU-nun interaktiv 3D Kampus Xəritəsi görünüşü.
 *
 * - Blender-dən ixrac edilmiş real 3D binaları OpenGL ES 2.0 ilə göstərir
 * - 1 barmaqla fırlatma/əymə, 2 barmaqla yaxınlaşdırma və sürüşdürmə
 * - Hazırkı korpusu 3D-də parlaq vurğulayır
 * - İstifadəçinin canlı GPS mövqeyini 3D indikatorla göstərir
 * - Üzərində kəskin 2D korpus nişanları və kompas çəkir
 */
class Campus3DView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    // ── Kamera və Məlumat Vəziyyəti ─────────────────────────────────
    @Volatile private var yawDeg = 52f       // Default: Cənub-Şərqdən baxış (Əsas giriş tərəf)
    @Volatile private var pitchDeg = 46f     // Üfüqdən hündürlük bucağı
    @Volatile private var distance = 5.4f    // Kameranın məsafəsi
    @Volatile private var targetX = -0.15f   // Fokus X
    @Volatile private var targetY = 0.35f    // Fokus Y

    @Volatile private var currentBuildingId: Int? = null
    @Volatile private var selectedBuildingId: Int? = null
    @Volatile private var userWorldX: Float = 0f
    @Volatile private var userWorldY: Float = 0f
    @Volatile private var hasUserLocation: Boolean = false
    @Volatile private var isUserInsideCampus: Boolean = false
    @Volatile private var peers: List<PeerDevice> = emptyList()
    @Volatile private var pins: List<PinnedSpot> = emptyList()
    @Volatile private var navTarget: CampusPlace? = null
    @Volatile private var navRoutePoints: List<Pair<Float, Float>> = emptyList()

    var onBuildingTapped: ((Building) -> Unit)? = null
    var onPeerTapped: ((PeerDevice) -> Unit)? = null
    var onPinTapped: ((PinnedSpot) -> Unit)? = null

    private val buildingsById = BuildingRepository.getBuildings().associateBy { it.id }
    private val meshes: List<Mesh3D> = Campus3DModelLoader.load(context)

    private val glSurfaceView = GLSurfaceView(context).apply {
        setEGLContextClientVersion(2)
        setRenderer(CampusRenderer())
        renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
    }
    private val overlayView = HudOverlayView(context)

    // ── Jestlər ──────────────────────────────────────────────────────
    private var prevX = 0f
    private var prevY = 0f
    private var prevPanX = 0f
    private var prevPanY = 0f
    private var isScaling = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                distance = (distance / detector.scaleFactor).coerceIn(1.9f, 10.5f)
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                resetCamera()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val tappedPin = overlayView.findTappedPin(e.x, e.y)
                if (tappedPin != null) {
                    onPinTapped?.invoke(tappedPin)
                    return true
                }
                val tappedPeer = overlayView.findTappedPeer(e.x, e.y)
                if (tappedPeer != null) {
                    onPeerTapped?.invoke(tappedPeer)
                    return true
                }
                val tappedId = overlayView.findTappedBuilding(e.x, e.y)
                if (tappedId != null) {
                    selectedBuildingId = tappedId
                    buildingsById[tappedId]?.let { b ->
                        onBuildingTapped?.invoke(b)
                    }
                    return true
                }
                if (selectedBuildingId != null) {
                    selectedBuildingId = null
                    return true
                }
                return false
            }
        }
    )

    init {
        addView(glSurfaceView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlayView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    // ── Public API ──────────────────────────────────────────────────

    fun updateUserLocation(lat: Double, lng: Double, building: Building?) {
        val (wx, wy) = BuildingRepository.gpsToWorld3D(lat, lng)
        userWorldX = wx
        userWorldY = wy
        hasUserLocation = true
        isUserInsideCampus = BuildingRepository.isInsideCampus(lat, lng)
        currentBuildingId = building?.id
        rebuildRouteIfActive()
    }

    fun setNavigationTarget(place: CampusPlace?) {
        navTarget = place
        rebuildRouteIfActive()
        if (place != null) {
            focusOnLatLng(place.lat, place.lng)
        }
    }

    private fun rebuildRouteIfActive() {
        val target = navTarget
        if (target == null || !hasUserLocation) {
            navRoutePoints = emptyList()
            return
        }
        navRoutePoints = if (isUserInsideCampus) {
            PlaceRepository.buildRoute3D(userWorldX, userWorldY, target)
        } else {
            // Kampusdan kənarda olarkən giriş istiqamətinə xətt
            val clampX = userWorldX.coerceIn(-2.2f, 2.0f)
            val clampY = userWorldY.coerceIn(-2.3f, 2.9f)
            PlaceRepository.buildRoute3D(clampX, clampY, target)
        }
    }

    fun updatePeers(newPeers: List<PeerDevice>) {
        peers = newPeers
    }

    fun updatePinnedSpots(newPins: List<PinnedSpot>) {
        pins = newPins
    }

    fun focusOnLatLng(lat: Double, lng: Double) {
        val (wx, wy) = BuildingRepository.gpsToWorld3D(lat, lng)
        targetX = wx.coerceIn(-2.2f, 2.0f)
        targetY = wy.coerceIn(-2.3f, 2.9f)
        distance = 3.4f
        pitchDeg = 48f
    }

    fun resetCamera() {
        yawDeg = 52f
        pitchDeg = 46f
        distance = 5.4f
        targetX = -0.15f
        targetY = 0.35f
        selectedBuildingId = null
    }

    fun focusOnUserOrCampus() {
        if (hasUserLocation && isUserInsideCampus) {
            targetX = userWorldX
            targetY = userWorldY
            distance = 3.6f
            pitchDeg = 48f
        } else {
            resetCamera()
        }
    }

    fun onResume() = glSurfaceView.onResume()
    fun onPause() = glSurfaceView.onPause()

    // ── Toxunma İdarəsi ─────────────────────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                prevX = event.x
                prevY = event.y
                isScaling = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                isScaling = true
                if (event.pointerCount >= 2) {
                    prevPanX = (event.getX(0) + event.getX(1)) * 0.5f
                    prevPanY = (event.getY(0) + event.getY(1)) * 0.5f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val curPanX = (event.getX(0) + event.getX(1)) * 0.5f
                    val curPanY = (event.getY(0) + event.getY(1)) * 0.5f
                    val dx = curPanX - prevPanX
                    val dy = curPanY - prevPanY
                    prevPanX = curPanX
                    prevPanY = curPanY

                    val panScale = distance * 0.0014f
                    val yawRad = Math.toRadians(yawDeg.toDouble())
                    val cosY = cos(yawRad).toFloat()
                    val sinY = sin(yawRad).toFloat()
                    // Ekran X/Y sürüşdürməsini dünya X/Y-ə çevir
                    targetX = (targetX - (dx * cosY - dy * sinY) * panScale).coerceIn(-2.2f, 2.0f)
                    targetY = (targetY + (dx * sinY + dy * cosY) * panScale).coerceIn(-2.3f, 2.9f)
                } else if (!isScaling && !scaleDetector.isInProgress) {
                    val dx = event.x - prevX
                    val dy = event.y - prevY
                    yawDeg = (yawDeg - dx * 0.35f) % 360f
                    pitchDeg = (pitchDeg + dy * 0.28f).coerceIn(18f, 88f)
                    prevX = event.x
                    prevY = event.y
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount <= 2) {
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    prevX = event.getX(remaining)
                    prevY = event.getY(remaining)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isScaling = false
            }
        }
        return true
    }

    // ── OpenGL ES 2.0 Renderer ──────────────────────────────────────

    private inner class CampusRenderer : GLSurfaceView.Renderer {

        private var litProgram = 0
        private var flatProgram = 0

        private val projMatrix = FloatArray(16)
        private val viewMatrix = FloatArray(16)
        private val mvpMatrix = FloatArray(16)

        private var viewWidth = 1
        private var viewHeight = 1
        private val startTimeMs = System.currentTimeMillis()

        // Statik səhnə buferləri (yer, yollar, kompas/giriş oxu, istifadəçi mayakı)
        private lateinit var groundBuf: java.nio.FloatBuffer
        private lateinit var groundGridBuf: java.nio.FloatBuffer
        private var groundGridVerts = 0
        private lateinit var roadHuseynCavidBuf: java.nio.FloatBuffer
        private lateinit var roadNorthBuf: java.nio.FloatBuffer
        private lateinit var roadSouthBuf: java.nio.FloatBuffer
        private lateinit var entranceArrowBuf: java.nio.FloatBuffer
        private lateinit var beaconBuf: java.nio.FloatBuffer
        private var beaconVerts = 0
        private lateinit var ringBuf: java.nio.FloatBuffer
        private var ringVerts = 0
        private lateinit var stemBuf: java.nio.FloatBuffer

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0.91f, 0.96f, 0.91f, 1.0f)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

            litProgram = buildProgram(LIT_VERT_SHADER, LIT_FRAG_SHADER)
            flatProgram = buildProgram(FLAT_VERT_SHADER, FLAT_FRAG_SHADER)

            initEnvironmentBuffers()
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewWidth = width.coerceAtLeast(1)
            viewHeight = height.coerceAtLeast(1)
            GLES20.glViewport(0, 0, viewWidth, viewHeight)
            val ratio = viewWidth.toFloat() / viewHeight.toFloat()
            Matrix.perspectiveM(projMatrix, 0, 44f, ratio, 0.2f, 40f)
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

            val yaw = Math.toRadians(yawDeg.toDouble())
            val pitch = Math.toRadians(pitchDeg.toDouble())
            val horiz = distance * cos(pitch)
            val eyeX = targetX + (horiz * sin(yaw)).toFloat()
            val eyeY = targetY - (horiz * cos(yaw)).toFloat()
            val eyeZ = (distance * sin(pitch)).toFloat()

            Matrix.setLookAtM(
                viewMatrix, 0,
                eyeX, eyeY, eyeZ,
                targetX, targetY, 0.12f,
                0f, 0f, 1f
            )
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, viewMatrix, 0)

            val tSec = ((System.currentTimeMillis() - startTimeMs) % 2000L) / 2000f
            val pulse = (0.5f + 0.5f * sin(tSec * 2.0 * Math.PI)).toFloat()

            // 1. Kampus meydançası və yollar
            drawFlatQuad(groundBuf, 0.82f, 0.91f, 0.82f, 1.0f)
            drawFlatLines(groundGridBuf, groundGridVerts, 0.72f, 0.84f, 0.72f, 0.6f, 1.2f)
            drawFlatQuad(roadHuseynCavidBuf, 0.38f, 0.42f, 0.46f, 1.0f)
            drawFlatQuad(roadNorthBuf, 0.45f, 0.49f, 0.52f, 1.0f)
            drawFlatQuad(roadSouthBuf, 0.45f, 0.49f, 0.52f, 1.0f)

            // 2. Əsas giriş oxu (Şərq tərəfdə, Korpus 1-in qarşısı)
            drawFlatTriangles(entranceArrowBuf, 9, 0.85f, 0.16f, 0.16f, 0.95f)

            // 3. 3D Korpuslar və Keçidlər
            val activeId = currentBuildingId
            val selId = selectedBuildingId
            val targetPlace = navTarget
            val targetBid = targetPlace?.buildingId
            for (mesh in meshes) {
                val isCurrent = (mesh.id == activeId)
                val isSelected = (mesh.id == selId)
                val isNavBuilding = (mesh.id == targetBid && !isCurrent)
                val rgba = buildingRgba(mesh.id, isCurrent, isSelected)
                val highlight = when {
                    isCurrent -> 0.55f + 0.35f * pulse
                    isNavBuilding -> 0.25f + 0.25f * pulse
                    isSelected -> 0.45f
                    else -> 0f
                }
                drawLitMesh(mesh, rgba, highlight)

                // Kəskin kənar xətləri
                if (isCurrent) {
                    drawFlatLines(
                        mesh.edgeBuffer, mesh.edgeVertexCount,
                        1.0f, 0.18f, 0.22f, 1.0f, 4.0f
                    )
                } else if (isNavBuilding) {
                    drawFlatLines(
                        mesh.edgeBuffer, mesh.edgeVertexCount,
                        0.0f, 0.85f, 0.42f, 1.0f, 4.0f
                    )
                } else if (isSelected) {
                    drawFlatLines(
                        mesh.edgeBuffer, mesh.edgeVertexCount,
                        1.0f, 0.82f, 0.10f, 1.0f, 3.5f
                    )
                } else {
                    drawFlatLines(
                        mesh.edgeBuffer, mesh.edgeVertexCount,
                        0.15f, 0.20f, 0.24f, 0.65f, 1.8f
                    )
                }
            }

            // 3.5 Bələdçi Marşrutu və Hədəf Mayakı
            val routeSnapshot = navRoutePoints
            if (targetPlace != null && routeSnapshot.size >= 2) {
                drawNavigationRoute3D(routeSnapshot, pulse)
            }
            if (targetPlace != null) {
                drawBeacon3D(
                    targetPlace.worldX,
                    targetPlace.worldY,
                    pulse,
                    0.00f, 0.78f, 0.36f,
                    targetPlace.markerZ + 0.25f,
                    1.05f
                )
            }

            // 4. İstifadəçinin və Wi-Fi cihazlarının 3D Mayakları
            if (hasUserLocation && isUserInsideCampus) {
                drawBeacon3D(userWorldX, userWorldY, pulse, 0.10f, 0.53f, 0.98f, 0.72f, 1.0f)
            }

            val peerSnapshot = peers
            for (peer in peerSnapshot) {
                if (BuildingRepository.isInsideCampus(peer.lat, peer.lng)) {
                    val (px, py) = BuildingRepository.gpsToWorld3D(peer.lat, peer.lng)
                    val rgb = peer.markerColorRgb()
                    drawBeacon3D(px, py, pulse, rgb[0], rgb[1], rgb[2], 0.62f, 0.85f)
                }
            }

            val pinSnapshot = pins
            for (pin in pinSnapshot) {
                if (BuildingRepository.isInsideCampus(pin.lat, pin.lng)) {
                    val (px, py) = BuildingRepository.gpsToWorld3D(pin.lat, pin.lng)
                    // Qızılı-qırmızı qeyd olunmuş məkan mayakı
                    drawBeacon3D(px, py, pulse, 0.96f, 0.26f, 0.21f, 0.50f, 0.82f)
                }
            }

            // 5. 2D HUD nişanlarının proyeksiya mövqelərini yenilə
            val mvpCopy = mvpMatrix.copyOf()
            val curYaw = yawDeg
            post {
                overlayView.updateProjection(
                    mvp = mvpCopy,
                    glW = viewWidth,
                    glH = viewHeight,
                    yaw = curYaw,
                    activeId = activeId,
                    selectedId = selId,
                    showUser = hasUserLocation && isUserInsideCampus,
                    ux = userWorldX,
                    uy = userWorldY,
                    peerList = peerSnapshot,
                    pinList = pinSnapshot,
                    target = targetPlace
                )
            }
        }

        private fun buildingRgba(id: Int, isCurrent: Boolean, isSelected: Boolean): FloatArray {
            if (id == 12 || id == 13) {
                // Keçid dəhlizləri
                return floatArrayOf(0.75f, 0.79f, 0.82f, 1.0f)
            }
            val baseColor = buildingsById[id]?.color ?: Color.GRAY
            var r = Color.red(baseColor) / 255f
            var g = Color.green(baseColor) / 255f
            var b = Color.blue(baseColor) / 255f
            if (isCurrent) {
                r = (r * 1.15f + 0.18f).coerceAtMost(1f)
                g = (g * 1.15f + 0.12f).coerceAtMost(1f)
                b = (b * 1.15f + 0.12f).coerceAtMost(1f)
            } else if (isSelected) {
                r = (r * 1.1f + 0.10f).coerceAtMost(1f)
                g = (g * 1.1f + 0.10f).coerceAtMost(1f)
                b = (b * 1.1f + 0.10f).coerceAtMost(1f)
            }
            return floatArrayOf(r, g, b, 1.0f)
        }

        private fun drawLitMesh(mesh: Mesh3D, rgba: FloatArray, highlight: Float) {
            GLES20.glUseProgram(litProgram)
            val mvpHandle = GLES20.glGetUniformLocation(litProgram, "uMVPMatrix")
            val colorHandle = GLES20.glGetUniformLocation(litProgram, "uColor")
            val hiHandle = GLES20.glGetUniformLocation(litProgram, "uHighlight")
            val posHandle = GLES20.glGetAttribLocation(litProgram, "aPosition")
            val normHandle = GLES20.glGetAttribLocation(litProgram, "aNormal")

            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvpMatrix, 0)
            GLES20.glUniform4fv(colorHandle, 1, rgba, 0)
            GLES20.glUniform1f(hiHandle, highlight)

            mesh.vertexBuffer.position(0)
            mesh.normalBuffer.position(0)
            GLES20.glEnableVertexAttribArray(posHandle)
            GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, 0, mesh.vertexBuffer)
            GLES20.glEnableVertexAttribArray(normHandle)
            GLES20.glVertexAttribPointer(normHandle, 3, GLES20.GL_FLOAT, false, 0, mesh.normalBuffer)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, mesh.vertexCount)

            GLES20.glDisableVertexAttribArray(posHandle)
            GLES20.glDisableVertexAttribArray(normHandle)
        }

        private fun drawFlatQuad(buf: java.nio.FloatBuffer, r: Float, g: Float, b: Float, a: Float) {
            drawFlatTriangles(buf, 6, r, g, b, a)
        }

        private fun drawFlatTriangles(
            buf: java.nio.FloatBuffer,
            count: Int,
            r: Float,
            g: Float,
            b: Float,
            a: Float
        ) {
            GLES20.glUseProgram(flatProgram)
            val mvpHandle = GLES20.glGetUniformLocation(flatProgram, "uMVPMatrix")
            val colorHandle = GLES20.glGetUniformLocation(flatProgram, "uColor")
            val posHandle = GLES20.glGetAttribLocation(flatProgram, "aPosition")

            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvpMatrix, 0)
            GLES20.glUniform4f(colorHandle, r, g, b, a)

            buf.position(0)
            GLES20.glEnableVertexAttribArray(posHandle)
            GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, 0, buf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count)
            GLES20.glDisableVertexAttribArray(posHandle)
        }

        private fun drawFlatLines(
            buf: java.nio.FloatBuffer,
            count: Int,
            r: Float,
            g: Float,
            b: Float,
            a: Float,
            width: Float
        ) {
            if (count <= 0) return
            GLES20.glUseProgram(flatProgram)
            val mvpHandle = GLES20.glGetUniformLocation(flatProgram, "uMVPMatrix")
            val colorHandle = GLES20.glGetUniformLocation(flatProgram, "uColor")
            val posHandle = GLES20.glGetAttribLocation(flatProgram, "aPosition")

            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvpMatrix, 0)
            GLES20.glUniform4f(colorHandle, r, g, b, a)
            GLES20.glLineWidth(width)

            buf.position(0)
            GLES20.glEnableVertexAttribArray(posHandle)
            GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, 0, buf)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, count)
            GLES20.glDisableVertexAttribArray(posHandle)
        }

        private fun drawNavigationRoute3D(pts: List<Pair<Float, Float>>, pulse: Float) {
            val tris = ArrayList<Float>((pts.size - 1) * 18)
            val halfW = 0.045f
            val rz = 0.028f

            for (i in 0 until pts.size - 1) {
                val (x0, y0) = pts[i]
                val (x1, y1) = pts[i + 1]
                val dx = x1 - x0
                val dy = y1 - y0
                val len = hypot(dx, dy)
                if (len < 0.005f) continue
                val nx = -dy / len * halfW
                val ny = dx / len * halfW

                tris.addAll(
                    listOf(
                        x0 - nx, y0 - ny, rz,
                        x0 + nx, y0 + ny, rz,
                        x1 + nx, y1 + ny, rz,
                        x0 - nx, y0 - ny, rz,
                        x1 + nx, y1 + ny, rz,
                        x1 - nx, y1 - ny, rz
                    )
                )
            }

            if (tris.isNotEmpty()) {
                val routeBuf = Campus3DModelLoader.toFloatBuffer(tris.toFloatArray())
                drawFlatTriangles(routeBuf, tris.size / 3, 0.00f, 0.76f, 0.42f, 0.88f)
            }

            // Marşrut boyunca hədəfə doğru hərəkət edən yönləndirici nöqtələr
            val segLens = FloatArray(pts.size - 1)
            var totalLen = 0f
            for (i in 0 until pts.size - 1) {
                val d = hypot(pts[i + 1].first - pts[i].first, pts[i + 1].second - pts[i].second)
                segLens[i] = d
                totalLen += d
            }
            if (totalLen > 0.05f) {
                val dotCount = 4
                val phase = (System.currentTimeMillis() % 1800L) / 1800f
                for (k in 0 until dotCount) {
                    val frac = ((k.toFloat() / dotCount) + phase) % 1f
                    var targetD = frac * totalLen
                    var px = pts[0].first
                    var py = pts[0].second
                    for (i in segLens.indices) {
                        if (targetD <= segLens[i] || i == segLens.lastIndex) {
                            val t = if (segLens[i] > 0f) (targetD / segLens[i]).coerceIn(0f, 1f) else 0f
                            px = pts[i].first + (pts[i + 1].first - pts[i].first) * t
                            py = pts[i].second + (pts[i + 1].second - pts[i].second) * t
                            break
                        }
                        targetD -= segLens[i]
                    }

                    val model = FloatArray(16)
                    val dotMvp = FloatArray(16)
                    Matrix.setIdentityM(model, 0)
                    Matrix.translateM(model, 0, px, py, 0.045f)
                    Matrix.scaleM(model, 0, 0.065f, 0.065f, 1f)
                    Matrix.multiplyMM(dotMvp, 0, mvpMatrix, 0, model, 0)

                    GLES20.glUseProgram(flatProgram)
                    val mvpH = GLES20.glGetUniformLocation(flatProgram, "uMVPMatrix")
                    val colH = GLES20.glGetUniformLocation(flatProgram, "uColor")
                    val posH = GLES20.glGetAttribLocation(flatProgram, "aPosition")
                    GLES20.glUniformMatrix4fv(mvpH, 1, false, dotMvp, 0)
                    GLES20.glUniform4f(colH, 1.0f, 0.92f, 0.23f, 0.95f)
                    ringBuf.position(0)
                    GLES20.glEnableVertexAttribArray(posH)
                    GLES20.glVertexAttribPointer(posH, 3, GLES20.GL_FLOAT, false, 0, ringBuf)
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, ringVerts)
                    GLES20.glDisableVertexAttribArray(posH)
                }
            }
        }

        private fun drawBeacon3D(
            wx: Float,
            wy: Float,
            pulse: Float,
            r: Float,
            g: Float,
            b: Float,
            baseZ: Float,
            scale: Float
        ) {
            val beaconMvp = FloatArray(16)
            val model = FloatArray(16)

            // Yerdə pulsasiya edən halqa
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, wx, wy, 0.02f)
            val ringScale = (0.12f + 0.08f * pulse) * scale
            Matrix.scaleM(model, 0, ringScale, ringScale, 1f)
            Matrix.multiplyMM(beaconMvp, 0, mvpMatrix, 0, model, 0)

            GLES20.glUseProgram(flatProgram)
            val mvpH = GLES20.glGetUniformLocation(flatProgram, "uMVPMatrix")
            val colH = GLES20.glGetUniformLocation(flatProgram, "uColor")
            val posH = GLES20.glGetAttribLocation(flatProgram, "aPosition")

            GLES20.glUniformMatrix4fv(mvpH, 1, false, beaconMvp, 0)
            GLES20.glUniform4f(colH, r, g, b, 0.45f - 0.25f * pulse)
            ringBuf.position(0)
            GLES20.glEnableVertexAttribArray(posH)
            GLES20.glVertexAttribPointer(posH, 3, GLES20.GL_FLOAT, false, 0, ringBuf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, ringVerts)
            GLES20.glDisableVertexAttribArray(posH)

            // Yuxarıda üzən 3D kristal (oktaedr)
            Matrix.setIdentityM(model, 0)
            val floatZ = baseZ + 0.05f * pulse
            Matrix.translateM(model, 0, wx, wy, floatZ)
            Matrix.rotateM(model, 0, pulse * 360f, 0f, 0f, 1f)
            Matrix.scaleM(model, 0, scale, scale, scale)
            Matrix.multiplyMM(beaconMvp, 0, mvpMatrix, 0, model, 0)

            GLES20.glUniformMatrix4fv(mvpH, 1, false, beaconMvp, 0)
            GLES20.glUniform4f(colH, r, g, b, 1.0f)
            beaconBuf.position(0)
            GLES20.glEnableVertexAttribArray(posH)
            GLES20.glVertexAttribPointer(posH, 3, GLES20.GL_FLOAT, false, 0, beaconBuf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, beaconVerts)
            GLES20.glDisableVertexAttribArray(posH)

            // Şaquli dayaq xətti
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, wx, wy, 0.02f)
            Matrix.scaleM(model, 0, 1f, 1f, (floatZ - 0.08f).coerceAtLeast(0.1f))
            Matrix.multiplyMM(beaconMvp, 0, mvpMatrix, 0, model, 0)

            GLES20.glUniformMatrix4fv(mvpH, 1, false, beaconMvp, 0)
            GLES20.glUniform4f(colH, r, g, b, 0.95f)
            GLES20.glLineWidth(3.5f * scale)
            stemBuf.position(0)
            GLES20.glEnableVertexAttribArray(posH)
            GLES20.glVertexAttribPointer(posH, 3, GLES20.GL_FLOAT, false, 0, stemBuf)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, 2)
            GLES20.glDisableVertexAttribArray(posH)
        }

        private fun initEnvironmentBuffers() {
            // Kampus torpaq meydançası
            groundBuf = quadBuffer(-1.85f, 1.30f, -2.05f, 2.75f, 0.0f)

            // İncə koordinat şəbəkəsi (3D dərinlik hissi üçün)
            val gridList = ArrayList<Float>()
            var x = -1.6f
            while (x <= 1.25f) {
                gridList.addAll(listOf(x, -2.0f, 0.002f, x, 2.7f, 0.002f))
                x += 0.4f
            }
            var y = -2.0f
            while (y <= 2.75f) {
                gridList.addAll(listOf(-1.8f, y, 0.002f, 1.28f, y, 0.002f))
                y += 0.4f
            }
            groundGridVerts = gridList.size / 3
            groundGridBuf = Campus3DModelLoader.toFloatBuffer(gridList.toFloatArray())

            // Hüseyn Cavid pr. (Şərq)
            roadHuseynCavidBuf = quadBuffer(1.25f, 1.72f, -2.25f, 2.95f, 0.004f)
            // Məmməd Rahim küç. (Şimal)
            roadNorthBuf = quadBuffer(-1.95f, 1.72f, 2.65f, 2.95f, 0.004f)
            // Cənub küçəsi
            roadSouthBuf = quadBuffer(-1.95f, 1.72f, -2.25f, -1.95f, 0.004f)

            // Əsas giriş qırmızı oxu (Şərqdən Korpus 1-ə işarə edir)
            val az = 0.012f
            entranceArrowBuf = Campus3DModelLoader.toFloatBuffer(
                floatArrayOf(
                    // Ox gövdəsi
                    0.88f, 0.30f, az, 1.18f, 0.30f, az, 1.18f, 0.40f, az,
                    0.88f, 0.30f, az, 1.18f, 0.40f, az, 0.88f, 0.40f, az,
                    // Ox ucu (qərbə baxır -> Korpus 1-ə)
                    0.66f, 0.35f, az, 0.90f, 0.20f, az, 0.90f, 0.50f, az
                )
            )

            // 3D GPS Mayakı (Oktaedr)
            val r = 0.09f
            val h = 0.14f
            val bVerts = floatArrayOf(
                0f, 0f, h,   r, 0f, 0f,   0f, r, 0f,
                0f, 0f, h,   0f, r, 0f,  -r, 0f, 0f,
                0f, 0f, h,  -r, 0f, 0f,   0f,-r, 0f,
                0f, 0f, h,   0f,-r, 0f,   r, 0f, 0f,
                0f, 0f,-h,   0f, r, 0f,   r, 0f, 0f,
                0f, 0f,-h,  -r, 0f, 0f,   0f, r, 0f,
                0f, 0f,-h,   0f,-r, 0f,  -r, 0f, 0f,
                0f, 0f,-h,   r, 0f, 0f,   0f,-r, 0f
            )
            beaconVerts = bVerts.size / 3
            beaconBuf = Campus3DModelLoader.toFloatBuffer(bVerts)

            // Yerdəki halqa (Triangle Fan)
            val segs = 24
            val rList = ArrayList<Float>((segs + 2) * 3)
            rList.addAll(listOf(0f, 0f, 0f))
            for (i in 0..segs) {
                val a = (2.0 * Math.PI * i / segs)
                rList.addAll(listOf(cos(a).toFloat(), sin(a).toFloat(), 0f))
            }
            ringVerts = rList.size / 3
            ringBuf = Campus3DModelLoader.toFloatBuffer(rList.toFloatArray())
            stemBuf = Campus3DModelLoader.toFloatBuffer(floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f))
        }

        private fun quadBuffer(x0: Float, x1: Float, y0: Float, y1: Float, z: Float): java.nio.FloatBuffer {
            return Campus3DModelLoader.toFloatBuffer(
                floatArrayOf(
                    x0, y0, z, x1, y0, z, x1, y1, z,
                    x0, y0, z, x1, y1, z, x0, y1, z
                )
            )
        }

        private fun buildProgram(vertSrc: String, fragSrc: String): Int {
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertSrc)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragSrc)
            return GLES20.glCreateProgram().also { prog ->
                GLES20.glAttachShader(prog, vs)
                GLES20.glAttachShader(prog, fs)
                GLES20.glLinkProgram(prog)
            }
        }

        private fun compileShader(type: Int, src: String): Int {
            return GLES20.glCreateShader(type).also { shader ->
                GLES20.glShaderSource(shader, src)
                GLES20.glCompileShader(shader)
            }
        }
    }

    // ── 2D HUD Overlay (Korpus Nişanları + Kompas) ──────────────────

    private inner class HudOverlayView(context: Context) : View(context) {

        private var mvp: FloatArray? = null
        private var glW = 1
        private var glH = 1
        private var yaw = 52f
        private var activeId: Int? = null
        private var selectedId: Int? = null
        private var showUser = false
        private var ux = 0f
        private var uy = 0f
        private var overlayPeers: List<PeerDevice> = emptyList()
        private var overlayPins: List<PinnedSpot> = emptyList()
        private var navPlace: CampusPlace? = null

        private val projectedCenters = HashMap<Int, Pair<Float, Float>>()
        private val projectedPeers = ArrayList<Pair<PeerDevice, Pair<Float, Float>>>()
        private val projectedPins = ArrayList<Pair<PinnedSpot, Pair<Float, Float>>>()

        private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val badgeBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
        }
        private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val labelPill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(205, 255, 255, 255)
        }
        private val labelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val compassCircle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(225, 255, 255, 255)
            style = Paint.Style.FILL
        }
        private val compassStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1B5E20")
            style = Paint.Style.STROKE
        }
        private val compassText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D32F2F")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 38, 50, 56)
            textAlign = Paint.Align.CENTER
        }

        fun updateProjection(
            mvp: FloatArray,
            glW: Int,
            glH: Int,
            yaw: Float,
            activeId: Int?,
            selectedId: Int?,
            showUser: Boolean,
            ux: Float,
            uy: Float,
            peerList: List<PeerDevice>,
            pinList: List<PinnedSpot>,
            target: CampusPlace?
        ) {
            this.mvp = mvp
            this.glW = glW
            this.glH = glH
            this.yaw = yaw
            this.activeId = activeId
            this.selectedId = selectedId
            this.showUser = showUser
            this.ux = ux
            this.uy = uy
            this.overlayPeers = peerList
            this.overlayPins = pinList
            this.navPlace = target
            invalidate()
        }

        fun findTappedPin(tapX: Float, tapY: Float): PinnedSpot? {
            val thresholdPx = 46f * resources.displayMetrics.density
            var bestPin: PinnedSpot? = null
            var bestDist = thresholdPx
            for ((pin, pt) in projectedPins) {
                val d = hypot(tapX - pt.first, tapY - pt.second)
                if (d < bestDist) {
                    bestDist = d
                    bestPin = pin
                }
            }
            return bestPin
        }

        fun findTappedPeer(tapX: Float, tapY: Float): PeerDevice? {
            val thresholdPx = 46f * resources.displayMetrics.density
            var bestPeer: PeerDevice? = null
            var bestDist = thresholdPx
            for ((peer, pt) in projectedPeers) {
                val d = hypot(tapX - pt.first, tapY - pt.second)
                if (d < bestDist) {
                    bestDist = d
                    bestPeer = peer
                }
            }
            return bestPeer
        }

        fun findTappedBuilding(tapX: Float, tapY: Float): Int? {
            val thresholdPx = 44f * resources.displayMetrics.density
            var bestId: Int? = null
            var bestDist = thresholdPx
            for ((id, pt) in projectedCenters) {
                val d = hypot(tapX - pt.first, tapY - pt.second)
                if (d < bestDist) {
                    bestDist = d
                    bestId = id
                }
            }
            return bestId
        }

        private fun project(wx: Float, wy: Float, wz: Float): Pair<Float, Float>? {
            val m = mvp ?: return null
            val world = floatArrayOf(wx, wy, wz, 1f)
            val clip = FloatArray(4)
            Matrix.multiplyMV(clip, 0, m, 0, world, 0)
            if (clip[3] <= 0.05f) return null
            val ndcX = clip[0] / clip[3]
            val ndcY = clip[1] / clip[3]
            val sx = (ndcX + 1f) * 0.5f * glW
            val sy = (1f - ndcY) * 0.5f * glH
            return sx to sy
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val dp = resources.displayMetrics.density
            projectedCenters.clear()
            projectedPeers.clear()
            projectedPins.clear()

            // 1. Korpus nömrələri (1..7)
            for (mesh in meshes) {
                if (mesh.id !in 1..7) continue
                val pt = project(mesh.centerX, mesh.centerY, mesh.topZ + 0.14f) ?: continue
                projectedCenters[mesh.id] = pt

                val isCur = (mesh.id == activeId)
                val isSel = (mesh.id == selectedId)
                val radius = if (isCur) 18f * dp else 14.5f * dp

                val baseColor = buildingsById[mesh.id]?.color ?: Color.DKGRAY
                badgeBg.color = if (isCur) Color.parseColor("#E53935") else baseColor
                badgeBorder.strokeWidth = if (isCur || isSel) 3f * dp else 2f * dp
                badgeBorder.color = if (isSel) Color.parseColor("#FFD600") else Color.WHITE

                canvas.drawCircle(pt.first, pt.second, radius, badgeBg)
                canvas.drawCircle(pt.first, pt.second, radius, badgeBorder)

                badgeText.textSize = if (isCur) 14f * dp else 12f * dp
                val textY = pt.second - (badgeText.descent() + badgeText.ascent()) * 0.5f
                canvas.drawText(mesh.id.toString(), pt.first, textY, badgeText)

                if (isCur) {
                    val tag = "BURADASINIZ"
                    labelText.textSize = 10f * dp
                    labelText.color = Color.parseColor("#B71C1C")
                    val tw = labelText.measureText(tag)
                    val padH = 7f * dp
                    val boxTop = pt.second - radius - 22f * dp
                    val rect = RectF(
                        pt.first - tw / 2f - padH,
                        boxTop,
                        pt.first + tw / 2f + padH,
                        boxTop + 17f * dp
                    )
                    canvas.drawRoundRect(rect, 8f * dp, 8f * dp, labelPill)
                    canvas.drawText(tag, pt.first, boxTop + 12.5f * dp, labelText)
                }
            }

            // 2. Əsas giriş və Hüseyn Cavid pr. etiketləri
            project(0.88f, 0.35f, 0.12f)?.let { (x, y) ->
                labelText.textSize = 10.5f * dp
                labelText.color = Color.parseColor("#C62828")
                val t = "◀ Əsas giriş"
                val w = labelText.measureText(t)
                canvas.drawRoundRect(
                    RectF(x - w / 2 - 6 * dp, y - 10 * dp, x + w / 2 + 6 * dp, y + 6 * dp),
                    6 * dp, 6 * dp, labelPill
                )
                canvas.drawText(t, x, y + 2f * dp, labelText)
            }

            project(1.48f, 0.35f, 0.05f)?.let { (x, y) ->
                labelText.textSize = 9.5f * dp
                labelText.color = Color.parseColor("#37474F")
                val t = "Hüseyn Cavid pr."
                val w = labelText.measureText(t)
                canvas.drawRoundRect(
                    RectF(x - w / 2 - 5 * dp, y - 9 * dp, x + w / 2 + 5 * dp, y + 5 * dp),
                    5 * dp, 5 * dp, labelPill
                )
                canvas.drawText(t, x, y + 1.5f * dp, labelText)
            }

            // 3. İstifadəçi və Wi-Fi cihazları yazıları
            if (showUser) {
                project(ux, uy, 0.94f)?.let { (x, y) ->
                    labelText.textSize = 10f * dp
                    labelText.color = Color.parseColor("#0D47A1")
                    val t = "Siz"
                    val w = labelText.measureText(t)
                    canvas.drawRoundRect(
                        RectF(x - w / 2 - 6 * dp, y - 10 * dp, x + w / 2 + 6 * dp, y + 5 * dp),
                        6 * dp, 6 * dp, labelPill
                    )
                    canvas.drawText(t, x, y + 1.5f * dp, labelText)
                }
            }

            for (peer in overlayPeers) {
                if (!BuildingRepository.isInsideCampus(peer.lat, peer.lng)) continue
                val (px, py) = BuildingRepository.gpsToWorld3D(peer.lat, peer.lng)
                project(px, py, 0.80f)?.let { (sx, sy) ->
                    projectedPeers.add(peer to (sx to sy))
                    val rgb = peer.markerColorRgb()
                    val peerColor = Color.rgb(
                        (rgb[0] * 255).toInt(),
                        (rgb[1] * 255).toInt(),
                        (rgb[2] * 255).toInt()
                    )
                    labelText.textSize = 10f * dp
                    labelText.color = peerColor
                    val name = peer.displayName
                    val w = labelText.measureText(name)
                    val rect = RectF(
                        sx - w / 2 - 8 * dp,
                        sy - 11 * dp,
                        sx + w / 2 + 8 * dp,
                        sy + 5 * dp
                    )
                    canvas.drawRoundRect(rect, 7 * dp, 7 * dp, labelPill)
                    badgeBorder.strokeWidth = 1.4f * dp
                    badgeBorder.color = peerColor
                    canvas.drawRoundRect(rect, 7 * dp, 7 * dp, badgeBorder)
                    canvas.drawText(name, sx, sy + 1.5f * dp, labelText)
                }
            }

            // 3.3 Qeyd edilmiş cihaz mövqeləri ("Mən burdayam" / Pin)
            for (pin in overlayPins) {
                if (!BuildingRepository.isInsideCampus(pin.lat, pin.lng)) continue
                val (px, py) = BuildingRepository.gpsToWorld3D(pin.lat, pin.lng)
                project(px, py, 0.70f)?.let { (sx, sy) ->
                    projectedPins.add(pin to (sx to sy))
                    val pinColor = Color.parseColor("#C62828")
                    labelText.textSize = 10f * dp
                    labelText.color = pinColor
                    val text = "📌 ${pin.label}"
                    val w = labelText.measureText(text)
                    val rect = RectF(
                        sx - w / 2 - 8 * dp,
                        sy - 11 * dp,
                        sx + w / 2 + 8 * dp,
                        sy + 5 * dp
                    )
                    canvas.drawRoundRect(rect, 7 * dp, 7 * dp, labelPill)
                    badgeBorder.strokeWidth = 1.6f * dp
                    badgeBorder.color = pinColor
                    canvas.drawRoundRect(rect, 7 * dp, 7 * dp, badgeBorder)
                    canvas.drawText(text, sx, sy + 1.5f * dp, labelText)
                }
            }

            // 3.5 Bələdçi hədəfi etiketi
            navPlace?.let { place ->
                project(place.worldX, place.worldY, place.markerZ + 0.46f)?.let { (sx, sy) ->
                    labelText.textSize = 11f * dp
                    val targetColor = Color.parseColor("#1B5E20")
                    labelText.color = targetColor
                    val label = "🏁 ${place.name}"
                    val w = labelText.measureText(label)
                    val rect = RectF(
                        sx - w / 2 - 9 * dp,
                        sy - 13 * dp,
                        sx + w / 2 + 9 * dp,
                        sy + 6 * dp
                    )
                    canvas.drawRoundRect(rect, 8 * dp, 8 * dp, labelPill)
                    badgeBorder.strokeWidth = 2f * dp
                    badgeBorder.color = Color.parseColor("#00C853")
                    canvas.drawRoundRect(rect, 8 * dp, 8 * dp, badgeBorder)
                    canvas.drawText(label, sx, sy + 1f * dp, labelText)
                }
            }

            // 4. Fırlanan Kompas (yuxarı-sağ, Yerlər düyməsinin altında)
            val compR = 18f * dp
            val compX = width - 30f * dp
            val compY = 74f * dp
            compassStroke.strokeWidth = 1.8f * dp
            canvas.drawCircle(compX, compY, compR, compassCircle)
            canvas.drawCircle(compX, compY, compR, compassStroke)

            canvas.save()
            canvas.rotate(-yaw, compX, compY)
            compassText.textSize = 11f * dp
            canvas.drawText("▲", compX, compY - 4f * dp, compassText)
            compassText.color = Color.parseColor("#1B5E20")
            canvas.drawText("N", compX, compY + 11f * dp, compassText)
            compassText.color = Color.parseColor("#D32F2F")
            canvas.restore()

            // 5. Aşağıda jest ipucu
            hintPaint.textSize = 10.5f * dp
            canvas.drawText(
                "Fırlat: 1 barmaq  •  Zoom/Sürüşdür: 2 barmaq  •  2x Toxun: Sıfırla",
                width * 0.5f,
                height - 10f * dp,
                hintPaint
            )
        }
    }

    companion object {
        private const val LIT_VERT_SHADER = """
            uniform mat4 uMVPMatrix;
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            varying vec3 vNormal;
            void main() {
                gl_Position = uMVPMatrix * vec4(aPosition, 1.0);
                vNormal = aNormal;
            }
        """

        private const val LIT_FRAG_SHADER = """
            precision mediump float;
            uniform vec4 uColor;
            uniform float uHighlight;
            varying vec3 vNormal;
            void main() {
                vec3 n = normalize(vNormal);
                vec3 sunDir = normalize(vec3(0.55, -0.45, 0.70));
                vec3 fillDir = normalize(vec3(-0.50, 0.40, 0.50));
                float diff1 = max(dot(n, sunDir), 0.0);
                float diff2 = max(dot(n, fillDir), 0.0);
                float topBoost = max(n.z, 0.0) * 0.14;
                float light = 0.42 + diff1 * 0.46 + diff2 * 0.14 + topBoost;
                vec3 lit = uColor.rgb * min(light, 1.15);
                lit = mix(lit, vec3(1.0, 0.96, 0.85), uHighlight * 0.28);
                gl_FragColor = vec4(lit, uColor.a);
            }
        """

        private const val FLAT_VERT_SHADER = """
            uniform mat4 uMVPMatrix;
            attribute vec3 aPosition;
            void main() {
                gl_Position = uMVPMatrix * vec4(aPosition, 1.0);
            }
        """

        private const val FLAT_FRAG_SHADER = """
            precision mediump float;
            uniform vec4 uColor;
            void main() {
                gl_FragColor = uColor;
            }
        """
    }
}
