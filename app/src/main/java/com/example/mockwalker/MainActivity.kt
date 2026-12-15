package com.example.mockwalker

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private var currentBearing = 0.0
    private var joystickActive = false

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
                    val speedMps = getSpeedKmh() / 3.6
                    val intent = Intent(this, MockLocationService::class.java).apply {
                        action = MockLocationService.ACTION_START
                        putExtra(MockLocationService.EXTRA_ROUTE_LATS, pts.map { it.lat }.toDoubleArray())
                        putExtra(MockLocationService.EXTRA_ROUTE_LNGS, pts.map { it.lng }.toDoubleArray())
                        putExtra(MockLocationService.EXTRA_SPEED_MPS, speedMps)
                    }
                    ContextCompat.startForegroundService(this, intent)
                    Toast.makeText(this, "GPX loaded (${pts.size} points)", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "GPX needs at least 2 points", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private lateinit var etStartLat: EditText
    private lateinit var etStartLng: EditText
    private lateinit var etEndLat: EditText
    private lateinit var etEndLng: EditText
    private lateinit var etSpeedKmh: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scrollView = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 64)
        }

        etStartLat = EditText(this).apply {
            hint = "Start Latitude"
            setText("25.033964")
        }
        etStartLng = EditText(this).apply {
            hint = "Start Longitude"
            setText("121.564468")
        }
        etEndLat = EditText(this).apply {
            hint = "End Latitude (for A->B walk)"
            setText("25.036500")
        }
        etEndLng = EditText(this).apply {
            hint = "End Longitude (for A->B walk)"
            setText("121.567000")
        }
        etSpeedKmh = EditText(this).apply {
            hint = "Speed (km/h)"
            setText("5.0")
        }

        val tvDirection = TextView(this).apply { text = "Heading: 0° (N)" }
        val dirRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("N 0°" to 0.0, "E 90°" to 90.0, "S 180°" to 180.0, "W 270°" to 270.0).forEach { (label, deg) ->
            dirRow.addView(Button(this).apply {
                text = label
                setOnClickListener {
                    currentBearing = deg
                    tvDirection.text = "Heading: $label"
                    startService(Intent(this@MainActivity, MockLocationService::class.java).apply {
                        action = MockLocationService.ACTION_UPDATE
                        putExtra(MockLocationService.EXTRA_BEARING, currentBearing)
                        putExtra(MockLocationService.EXTRA_SPEED_MPS, getSpeedKmh() / 3.6)
                    })
                }
            })
        }

        val btnDevOptions = Button(this).apply {
            text = "1. Developer Options (Mock App)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            }
        }

        val btnStartFixed = Button(this).apply {
            text = "2. Start Fixed-Heading Walk"
            setOnClickListener {
                val lat = etStartLat.text.toString().toDoubleOrNull() ?: 25.033964
                val lng = etStartLng.text.toString().toDoubleOrNull() ?: 121.564468
                val intent = Intent(this@MainActivity, MockLocationService::class.java).apply {
                    action = MockLocationService.ACTION_START
                    putExtra(MockLocationService.EXTRA_LAT, lat)
                    putExtra(MockLocationService.EXTRA_LNG, lng)
                    putExtra(MockLocationService.EXTRA_SPEED_MPS, getSpeedKmh() / 3.6)
                    putExtra(MockLocationService.EXTRA_BEARING, currentBearing)
                }
                ContextCompat.startForegroundService(this@MainActivity, intent)
                Toast.makeText(this@MainActivity, "Started fixed-heading walk", Toast.LENGTH_SHORT).show()
            }
        }

        val btnStartRoute = Button(this).apply {
            text = "3. Walk Start -> End Line"
            setOnClickListener {
                val sLat = etStartLat.text.toString().toDoubleOrNull() ?: 25.033964
                val sLng = etStartLng.text.toString().toDoubleOrNull() ?: 121.564468
                val eLat = etEndLat.text.toString().toDoubleOrNull() ?: 25.036500
                val eLng = etEndLng.text.toString().toDoubleOrNull() ?: 121.567000
                val intent = Intent(this@MainActivity, MockLocationService::class.java).apply {
                    action = MockLocationService.ACTION_START
                    putExtra(MockLocationService.EXTRA_ROUTE_LATS, doubleArrayOf(sLat, eLat))
                    putExtra(MockLocationService.EXTRA_ROUTE_LNGS, doubleArrayOf(sLng, eLng))
                    putExtra(MockLocationService.EXTRA_SPEED_MPS, getSpeedKmh() / 3.6)
                }
                ContextCompat.startForegroundService(this@MainActivity, intent)
                Toast.makeText(this@MainActivity, "Started route walk", Toast.LENGTH_SHORT).show()
            }
        }

        val btnPickGpx = Button(this).apply {
            text = "4. Load GPX Route & Walk"
            setOnClickListener {
                gpxPicker.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "*/*"))
            }
        }

        val btnJoystick = Button(this).apply {
            text = "5. Toggle Floating Joystick"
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
                    text = "5. Hide Floating Joystick"
                } else {
                    startService(Intent(this@MainActivity, JoystickOverlayService::class.java).apply {
                        action = JoystickOverlayService.ACTION_STOP_OVERLAY
                    })
                    joystickActive = false
                    text = "5. Toggle Floating Joystick"
                }
            }
        }

        val btnStop = Button(this).apply {
            text = "Stop Mock Location"
            setOnClickListener {
                startService(Intent(this@MainActivity, MockLocationService::class.java).apply {
                    action = MockLocationService.ACTION_STOP
                })
                Toast.makeText(this@MainActivity, "Stopped", Toast.LENGTH_SHORT).show()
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
        layout.addView(btnStartFixed)
        layout.addView(btnStartRoute)
        layout.addView(btnPickGpx)
        layout.addView(btnJoystick)
        layout.addView(btnStop)

        scrollView.addView(layout)
        setContentView(scrollView)

        requestRuntimePermissions()
    }

    private fun getSpeedKmh(): Double {
        return etSpeedKmh.text.toString().toDoubleOrNull()?.coerceAtLeast(0.0) ?: 5.0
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
}
