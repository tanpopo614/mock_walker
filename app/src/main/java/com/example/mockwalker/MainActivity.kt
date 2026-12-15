package com.example.mockwalker

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.preference.PreferenceManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private var currentBearing = 0.0
    private var joystickActive = false
    private var tapSelectsEnd = false

    private var startPoint = GeoPoint(25.033964, 121.564468)
    private var endPoint: GeoPoint? = null
    private var plannedRoute: List<LatLngPoint> = emptyList()

    private lateinit var mapView: MapView
    private var startMarker: Marker? = null
    private var endMarker: Marker? = null
    private var currentMarker: Marker? = null
    private var routeLine: Polyline? = null

    private lateinit var tvStartCoord: TextView
    private lateinit var tvEndCoord: TextView
    private lateinit var etSpeedKmh: EditText

    private val networkExecutor = Executors.newSingleThreadExecutor()

    private val walkerPrefs by lazy {
        getSharedPreferences("mock_walker_prefs", Context.MODE_PRIVATE)
    }

    private val locationTickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == MockLocationService.ACTION_LOCATION_TICK) {
                val lat = intent.getDoubleExtra(MockLocationService.EXTRA_LAT, startPoint.latitude)
                val lng = intent.getDoubleExtra(MockLocationService.EXTRA_LNG, startPoint.longitude)
                updateCurrentMarker(GeoPoint(lat, lng))
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    private val gpxPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            contentResolver.openInputStream(uri)?.use { stream ->
                val pts = RouteWalker.parseGpx(stream)
                if (pts.size >= 2) {
                    plannedRoute = pts
                    drawRouteOnMap(pts)
                    val speedMps = getSpeedKmh() / 3.6
                    val intent = Intent(this, MockLocationService::class.java).apply {
                        action = MockLocationService.ACTION_START
                        putExtra(MockLocationService.EXTRA_ROUTE_LATS, pts.map { it.lat }.toDoubleArray())
                        putExtra(MockLocationService.EXTRA_ROUTE_LNGS, pts.map { it.lng }.toDoubleArray())
                        putExtra(MockLocationService.EXTRA_SPEED_MPS, speedMps)
                    }
                    ContextCompat.startForegroundService(this, intent)
                    Toast.makeText(this, getString(R.string.toast_gpx_loaded, pts.size), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, getString(R.string.toast_gpx_invalid), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        @Suppress("DEPRECATION")
        val osmConfig = Configuration.getInstance()
        osmConfig.load(applicationContext, PreferenceManager.getDefaultSharedPreferences(applicationContext))
        osmConfig.userAgentValue = "MockWalker/1.4 (Android; contact@example.com)"

        val cartoPositronSource = object : XYTileSource(
            "CartoLight",
            0,
            19,
            256,
            ".png",
            arrayOf(
                "https://a.basemaps.cartocdn.com/light_all/",
                "https://b.basemaps.cartocdn.com/light_all/",
                "https://c.basemaps.cartocdn.com/light_all/"
            ),
            "© OpenStreetMap contributors © CARTO"
        ) {}

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        mapView = MapView(this).apply {
            setTileSource(cartoPositronSource)
            setMultiTouchControls(true)
            controller.setZoom(16.0)
            controller.setCenter(startPoint)
        }

        val mapParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1.15f
        )
        rootLayout.addView(mapView, mapParams)

        val scrollView = ScrollView(this)
        val scrollParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1.0f
        )
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 36)
        }

        val tvMapHint = TextView(this).apply {
            text = getString(R.string.map_hint)
            textSize = 13f
        }
        tvStartCoord = TextView(this).apply {
            text = getString(R.string.start_point_label, startPoint.latitude, startPoint.longitude)
        }
        tvEndCoord = TextView(this).apply {
            text = getString(R.string.end_not_set)
        }

        etSpeedKmh = EditText(this).apply {
            hint = getString(R.string.hint_speed_kmh)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(loadSavedSpeedText())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val raw = s?.toString().orEmpty()
                    val parsed = raw.toDoubleOrNull()
                    if (parsed != null && parsed >= 0.0) {
                        walkerPrefs.edit().putString(KEY_SPEED_KMH, raw).apply()
                        val speedMps = parsed / 3.6
                        startService(Intent(this@MainActivity, MockLocationService::class.java).apply {
                            action = MockLocationService.ACTION_UPDATE
                            putExtra(MockLocationService.EXTRA_SPEED_MPS, speedMps)
                        })
                        if (joystickActive) {
                            startService(Intent(this@MainActivity, JoystickOverlayService::class.java).apply {
                                putExtra(MockLocationService.EXTRA_SPEED_MPS, speedMps)
                            })
                        }
                    }
                }
            })
        }

        val tvDirection = TextView(this).apply {
            text = getString(R.string.heading_format, getString(R.string.dir_n), 0)
        }
        val dirRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dirs = listOf(
            Triple(R.string.dir_n, 0.0, 0),
            Triple(R.string.dir_e, 90.0, 90),
            Triple(R.string.dir_s, 180.0, 180),
            Triple(R.string.dir_w, 270.0, 270)
        )
        dirs.forEach { (labelRes, deg, degInt) ->
            dirRow.addView(Button(this).apply {
                text = "${getString(labelRes)} $degInt°"
                setOnClickListener {
                    currentBearing = deg
                    tvDirection.text = getString(R.string.heading_format, getString(labelRes), degInt)
                    startService(Intent(this@MainActivity, MockLocationService::class.java).apply {
                        action = MockLocationService.ACTION_UPDATE
                        putExtra(MockLocationService.EXTRA_BEARING, currentBearing)
                        putExtra(MockLocationService.EXTRA_SPEED_MPS, getSpeedKmh() / 3.6)
                    })
                }
            })
        }

        val btnDevOptions = Button(this).apply {
            text = getString(R.string.btn_dev_options)
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            }
        }

        val btnPlanWalk = Button(this).apply {
            text = getString(R.string.btn_plan_walk)
            setOnClickListener {
                val end = endPoint
                if (end == null) {
                    Toast.makeText(this@MainActivity, getString(R.string.toast_select_end_first), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val pts = if (plannedRoute.size >= 2) {
                    plannedRoute
                } else {
                    listOf(
                        LatLngPoint(startPoint.latitude, startPoint.longitude),
                        LatLngPoint(end.latitude, end.longitude)
                    )
                }
                startRouteWalk(pts)
            }
        }

        val btnStartFixed = Button(this).apply {
            text = getString(R.string.btn_fixed_walk)
            setOnClickListener {
                val intent = Intent(this@MainActivity, MockLocationService::class.java).apply {
                    action = MockLocationService.ACTION_START
                    putExtra(MockLocationService.EXTRA_LAT, startPoint.latitude)
                    putExtra(MockLocationService.EXTRA_LNG, startPoint.longitude)
                    putExtra(MockLocationService.EXTRA_SPEED_MPS, getSpeedKmh() / 3.6)
                    putExtra(MockLocationService.EXTRA_BEARING, currentBearing)
                }
                ContextCompat.startForegroundService(this@MainActivity, intent)
                Toast.makeText(this@MainActivity, getString(R.string.toast_fixed_started), Toast.LENGTH_SHORT).show()
            }
        }

        val btnPickGpx = Button(this).apply {
            text = getString(R.string.btn_load_gpx)
            setOnClickListener {
                gpxPicker.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "*/*"))
            }
        }

        val btnJoystick = Button(this).apply {
            text = getString(R.string.btn_joystick_show)
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                    return@setOnClickListener
                }
                if (!joystickActive) {
                    startService(Intent(this@MainActivity, JoystickOverlayService::class.java).apply {
                        putExtra(MockLocationService.EXTRA_SPEED_MPS, getSpeedKmh() / 3.6)
                    })
                    joystickActive = true
                    text = getString(R.string.btn_joystick_hide)
                } else {
                    startService(Intent(this@MainActivity, JoystickOverlayService::class.java).apply {
                        action = JoystickOverlayService.ACTION_STOP_OVERLAY
                    })
                    joystickActive = false
                    text = getString(R.string.btn_joystick_show)
                }
            }
        }

        val btnStop = Button(this).apply {
            text = getString(R.string.btn_stop)
            setOnClickListener {
                startService(Intent(this@MainActivity, MockLocationService::class.java).apply {
                    action = MockLocationService.ACTION_STOP
                })
                Toast.makeText(this@MainActivity, getString(R.string.toast_stopped), Toast.LENGTH_SHORT).show()
            }
        }

        controls.addView(tvMapHint)
        controls.addView(tvStartCoord)
        controls.addView(tvEndCoord)
        controls.addView(etSpeedKmh)
        controls.addView(tvDirection)
        controls.addView(dirRow)
        controls.addView(btnDevOptions)
        controls.addView(btnPlanWalk)
        controls.addView(btnStartFixed)
        controls.addView(btnPickGpx)
        controls.addView(btnJoystick)
        controls.addView(btnStop)

        scrollView.addView(controls)
        rootLayout.addView(scrollView, scrollParams)
        setContentView(rootLayout)

        setupMapOverlays()
        updateStartMarker(startPoint)
        requestRuntimePermissions()
    }

    private fun setupMapOverlays() {
        val eventsReceiver = object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                if (!tapSelectsEnd) {
                    startPoint = p
                    endPoint = null
                    plannedRoute = emptyList()
                    clearRouteLine()
                    endMarker?.let { mapView.overlays.remove(it) }
                    endMarker = null
                    updateStartMarker(p)
                    tvStartCoord.text = getString(R.string.start_point_label, p.latitude, p.longitude)
                    tvEndCoord.text = getString(R.string.end_not_set)
                    tapSelectsEnd = true
                    Toast.makeText(this@MainActivity, getString(R.string.toast_start_set), Toast.LENGTH_SHORT).show()
                } else {
                    endPoint = p
                    updateEndMarker(p)
                    tvEndCoord.text = getString(R.string.end_point_label, p.latitude, p.longitude)
                    tapSelectsEnd = false
                    Toast.makeText(this@MainActivity, getString(R.string.toast_end_set_routing), Toast.LENGTH_SHORT).show()
                    fetchAndPreviewRoadRoute(startPoint, p)
                }
                mapView.invalidate()
                return true
            }

            override fun longPressHelper(p: GeoPoint): Boolean = false
        }
        mapView.overlays.add(MapEventsOverlay(eventsReceiver))
    }

    private fun fetchAndPreviewRoadRoute(start: GeoPoint, end: GeoPoint) {
        networkExecutor.execute {
            val pts = RoadRouteFetcher.fetchRoutePoints(
                start.latitude,
                start.longitude,
                end.latitude,
                end.longitude,
                profile = "foot"
            )
            runOnUiThread {
                if (pts.size >= 2) {
                    plannedRoute = pts
                    drawRouteOnMap(pts)
                    Toast.makeText(this, getString(R.string.toast_route_ready, pts.size), Toast.LENGTH_SHORT).show()
                } else {
                    plannedRoute = listOf(
                        LatLngPoint(start.latitude, start.longitude),
                        LatLngPoint(end.latitude, end.longitude)
                    )
                    drawRouteOnMap(plannedRoute)
                    Toast.makeText(this, getString(R.string.toast_route_fallback), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun startRouteWalk(pts: List<LatLngPoint>) {
        val intent = Intent(this, MockLocationService::class.java).apply {
            action = MockLocationService.ACTION_START
            putExtra(MockLocationService.EXTRA_ROUTE_LATS, pts.map { it.lat }.toDoubleArray())
            putExtra(MockLocationService.EXTRA_ROUTE_LNGS, pts.map { it.lng }.toDoubleArray())
            putExtra(MockLocationService.EXTRA_SPEED_MPS, getSpeedKmh() / 3.6)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun updateStartMarker(point: GeoPoint) {
        if (startMarker == null) {
            startMarker = Marker(mapView).apply {
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = getString(R.string.marker_start)
            }
            mapView.overlays.add(startMarker)
        }
        startMarker?.position = point
        mapView.invalidate()
    }

    private fun updateEndMarker(point: GeoPoint) {
        if (endMarker == null) {
            endMarker = Marker(mapView).apply {
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = getString(R.string.marker_end)
            }
            mapView.overlays.add(endMarker)
        }
        endMarker?.position = point
        mapView.invalidate()
    }

    private fun updateCurrentMarker(point: GeoPoint) {
        if (currentMarker == null) {
            currentMarker = Marker(mapView).apply {
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            }
            mapView.overlays.add(currentMarker)
        }
        currentMarker?.position = point
        mapView.invalidate()
    }

    private fun drawRouteOnMap(pts: List<LatLngPoint>) {
        clearRouteLine()
        val line = Polyline().apply {
            outlinePaint.color = Color.parseColor("#1976D2")
            outlinePaint.strokeWidth = 10f
            setPoints(pts.map { GeoPoint(it.lat, it.lng) })
        }
        routeLine = line
        mapView.overlays.add(line)
        mapView.invalidate()
    }

    private fun clearRouteLine() {
        routeLine?.let {
            mapView.overlays.remove(it)
            routeLine = null
        }
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        ContextCompat.registerReceiver(
            this,
            locationTickReceiver,
            IntentFilter(MockLocationService.ACTION_LOCATION_TICK),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onPause() {
        unregisterReceiver(locationTickReceiver)
        mapView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        networkExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun loadSavedSpeedText(): String {
        return walkerPrefs.getString(KEY_SPEED_KMH, "5.0") ?: "5.0"
    }

    private fun getSpeedKmh(): Double {
        return etSpeedKmh.text.toString().toDoubleOrNull()?.coerceAtLeast(0.0)
            ?: loadSavedSpeedText().toDoubleOrNull()?.coerceAtLeast(0.0)
            ?: 5.0
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    companion object {
        private const val KEY_SPEED_KMH = "speed_kmh"
    }
}
