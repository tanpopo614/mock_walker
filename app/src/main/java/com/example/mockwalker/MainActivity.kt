package com.example.mockwalker

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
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
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private var currentBearing = 0.0
    private var joystickActive = false
    private var isInitializingInputs = true

    private lateinit var etStartLat: EditText
    private lateinit var etStartLng: EditText
    private lateinit var etEndLat: EditText
    private lateinit var etEndLng: EditText
    private lateinit var etSpeedKmh: EditText

    private val networkExecutor = Executors.newSingleThreadExecutor()

    private val walkerPrefs by lazy {
        getSharedPreferences("mock_walker_prefs", Context.MODE_PRIVATE)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    private val gpxPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val pts = RouteWalker.parseGpx(stream)
                    if (pts.size >= 2) {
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
            } catch (_: Exception) {
                Toast.makeText(this, getString(R.string.toast_gpx_invalid), Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scrollView = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 64)
        }

        val signedDecimalInput = InputType.TYPE_CLASS_NUMBER or
            InputType.TYPE_NUMBER_FLAG_DECIMAL or
            InputType.TYPE_NUMBER_FLAG_SIGNED

        val coordWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!isInitializingInputs) {
                    saveCurrentCoordinates()
                }
            }
        }

        etStartLat = EditText(this).apply {
            hint = getString(R.string.hint_start_lat)
            inputType = signedDecimalInput
            setText(loadSavedStartLat())
            addTextChangedListener(coordWatcher)
        }
        etStartLng = EditText(this).apply {
            hint = getString(R.string.hint_start_lng)
            inputType = signedDecimalInput
            setText(loadSavedStartLng())
            addTextChangedListener(coordWatcher)
        }
        etEndLat = EditText(this).apply {
            hint = getString(R.string.hint_end_lat)
            inputType = signedDecimalInput
            setText(loadSavedEndLat())
            addTextChangedListener(coordWatcher)
        }
        etEndLng = EditText(this).apply {
            hint = getString(R.string.hint_end_lng)
            inputType = signedDecimalInput
            setText(loadSavedEndLng())
            addTextChangedListener(coordWatcher)
        }

        etSpeedKmh = EditText(this).apply {
            hint = getString(R.string.hint_speed_kmh)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(loadSavedSpeedText())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (isInitializingInputs) return
                    val raw = s?.toString().orEmpty()
                    val parsed = raw.toDoubleOrNull()
                    if (parsed != null && parsed >= 0.0) {
                        walkerPrefs.edit().putString(KEY_SPEED_KMH, raw).apply()
                        val speedMps = parsed / 3.6
                        try {
                            startService(Intent(this@MainActivity, MockLocationService::class.java).apply {
                                action = MockLocationService.ACTION_UPDATE
                                putExtra(MockLocationService.EXTRA_SPEED_MPS, speedMps)
                            })
                            if (joystickActive) {
                                startService(Intent(this@MainActivity, JoystickOverlayService::class.java).apply {
                                    putExtra(MockLocationService.EXTRA_SPEED_MPS, speedMps)
                                })
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
            })
        }

        isInitializingInputs = false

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
                    try {
                        startService(Intent(this@MainActivity, MockLocationService::class.java).apply {
                            action = MockLocationService.ACTION_UPDATE
                            putExtra(MockLocationService.EXTRA_BEARING, currentBearing)
                            putExtra(MockLocationService.EXTRA_SPEED_MPS, getSpeedKmh() / 3.6)
                        })
                    } catch (_: Exception) {
                    }
                }
            })
        }

        val btnDevOptions = Button(this).apply {
            text = getString(R.string.btn_dev_options)
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                } catch (_: Exception) {
                }
            }
        }

        val btnPlanWalk = Button(this).apply {
            text = getString(R.string.btn_plan_walk)
            setOnClickListener {
                saveCurrentCoordinates()
                val sLat = etStartLat.text.toString().toDoubleOrNull() ?: loadSavedStartLat().toDoubleOrNull() ?: 25.033964
                val sLng = etStartLng.text.toString().toDoubleOrNull() ?: loadSavedStartLng().toDoubleOrNull() ?: 121.564468
                val eLat = etEndLat.text.toString().toDoubleOrNull() ?: loadSavedEndLat().toDoubleOrNull() ?: 25.036500
                val eLng = etEndLng.text.toString().toDoubleOrNull() ?: loadSavedEndLng().toDoubleOrNull() ?: 121.567000
                startRoadWalkFromTwoPoints(sLat, sLng, eLat, eLng)
            }
        }

        val btnStartFixed = Button(this).apply {
            text = getString(R.string.btn_fixed_walk)
            setOnClickListener {
                saveCurrentCoordinates()
                val lat = etStartLat.text.toString().toDoubleOrNull() ?: loadSavedStartLat().toDoubleOrNull() ?: 25.033964
                val lng = etStartLng.text.toString().toDoubleOrNull() ?: loadSavedStartLng().toDoubleOrNull() ?: 121.564468
                try {
                    val intent = Intent(this@MainActivity, MockLocationService::class.java).apply {
                        action = MockLocationService.ACTION_START
                        putExtra(MockLocationService.EXTRA_LAT, lat)
                        putExtra(MockLocationService.EXTRA_LNG, lng)
                        putExtra(MockLocationService.EXTRA_SPEED_MPS, getSpeedKmh() / 3.6)
                        putExtra(MockLocationService.EXTRA_BEARING, currentBearing)
                    }
                    ContextCompat.startForegroundService(this@MainActivity, intent)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_fixed_started), Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                }
            }
        }

        val btnPickGpx = Button(this).apply {
            text = getString(R.string.btn_load_gpx)
            setOnClickListener {
                try {
                    gpxPicker.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "*/*"))
                } catch (_: Exception) {
                }
            }
        }

        val btnJoystick = Button(this).apply {
            text = getString(R.string.btn_joystick_show)
            setOnClickListener {
                try {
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
                } catch (_: Exception) {
                }
            }
        }

        val btnStop = Button(this).apply {
            text = getString(R.string.btn_stop)
            setOnClickListener {
                try {
                    startService(Intent(this@MainActivity, MockLocationService::class.java).apply {
                        action = MockLocationService.ACTION_STOP
                    })
                    Toast.makeText(this@MainActivity, getString(R.string.toast_stopped), Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                }
            }
        }

        layout.addView(etStartLat)
        layout.addView(etStartLng)
        layout.addView(etEndLat)
        layout.addView(etEndLng)
        layout.addView(etSpeedKmh)
        layout.addView(tvDirection)
        layout.addView(dirRow)
        layout.addView(btnDevOptions)
        layout.addView(btnPlanWalk)
        layout.addView(btnStartFixed)
        layout.addView(btnPickGpx)
        layout.addView(btnJoystick)
        layout.addView(btnStop)

        scrollView.addView(layout)
        setContentView(scrollView)

        requestRuntimePermissions()
    }

    private fun startRoadWalkFromTwoPoints(
        startLat: Double,
        startLng: Double,
        endLat: Double,
        endLng: Double
    ) {
        val speedMps = getSpeedKmh() / 3.6
        Toast.makeText(this, getString(R.string.toast_routing), Toast.LENGTH_SHORT).show()

        networkExecutor.execute {
            val roadPts = RoadRouteFetcher.fetchRoutePoints(
                startLat = startLat,
                startLng = startLng,
                endLat = endLat,
                endLng = endLng,
                profile = "foot"
            )

            val useRoad = roadPts.size >= 2
            val finalPts = if (useRoad) {
                roadPts
            } else {
                listOf(
                    LatLngPoint(startLat, startLng),
                    LatLngPoint(endLat, endLng)
                )
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                try {
                    val intent = Intent(this@MainActivity, MockLocationService::class.java).apply {
                        action = MockLocationService.ACTION_START
                        putExtra(MockLocationService.EXTRA_ROUTE_LATS, finalPts.map { it.lat }.toDoubleArray())
                        putExtra(MockLocationService.EXTRA_ROUTE_LNGS, finalPts.map { it.lng }.toDoubleArray())
                        putExtra(MockLocationService.EXTRA_SPEED_MPS, speedMps)
                    }
                    ContextCompat.startForegroundService(this@MainActivity, intent)

                    if (useRoad) {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.toast_route_ready, finalPts.size),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.toast_route_fallback),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    override fun onDestroy() {
        networkExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun saveCurrentCoordinates() {
        val sLat = etStartLat.text.toString().trim()
        val sLng = etStartLng.text.toString().trim()
        val eLat = etEndLat.text.toString().trim()
        val eLng = etEndLng.text.toString().trim()
        walkerPrefs.edit()
            .putString(KEY_START_LAT, sLat)
            .putString(KEY_START_LNG, sLng)
            .putString(KEY_END_LAT, eLat)
            .putString(KEY_END_LNG, eLng)
            .apply()
    }

    private fun loadSavedStartLat(): String =
        walkerPrefs.getString(KEY_START_LAT, "25.033964") ?: "25.033964"

    private fun loadSavedStartLng(): String =
        walkerPrefs.getString(KEY_START_LNG, "121.564468") ?: "121.564468"

    private fun loadSavedEndLat(): String =
        walkerPrefs.getString(KEY_END_LAT, "25.036500") ?: "25.036500"

    private fun loadSavedEndLng(): String =
        walkerPrefs.getString(KEY_END_LNG, "121.567000") ?: "121.567000"

    private fun loadSavedSpeedText(): String =
        walkerPrefs.getString(KEY_SPEED_KMH, "5.0") ?: "5.0"

    private fun getSpeedKmh(): Double {
        return etSpeedKmh.text.toString().toDoubleOrNull()?.coerceAtLeast(0.0)
            ?: loadSavedSpeedText().toDoubleOrNull()?.coerceAtLeast(0.0)
            ?: 5.0
    }

    private fun requestRuntimePermissions() {
        try {
            val perms = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            permissionLauncher.launch(perms.toTypedArray())
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val KEY_SPEED_KMH = "speed_kmh"
        private const val KEY_START_LAT = "start_lat"
        private const val KEY_START_LNG = "start_lng"
        private const val KEY_END_LAT = "end_lat"
        private const val KEY_END_LNG = "end_lng"
    }
}
