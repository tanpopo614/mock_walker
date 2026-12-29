package com.example.mockwalker

import android.Manifest
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private var currentBearing = 0.0
    private var joystickActive = false
    private var isInitializingInputs = true
    private var isSlotSheetExpanded = false

    private var currentStartLat: Double? = null
    private var currentStartLng: Double? = null
    private var currentEndLat: Double? = null
    private var currentEndLng: Double? = null

    private lateinit var etStartPlace: EditText
    private lateinit var etStartLatLng: EditText
    private lateinit var etEndPlace: EditText
    private lateinit var etEndLatLng: EditText
    private lateinit var etSpeedKmh: EditText
    private lateinit var cbRoundTripDifferentRoad: CheckBox
    private lateinit var tvRouteDiagnostics: TextView
    private lateinit var slotSheetBody: LinearLayout
    private lateinit var btnToggleSlotSheet: Button

    private val routeSlotStore by lazy { RouteSlotStore(this) }
    private var routeSlots: List<RouteSlot> = emptyList()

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
                        showRouteDiagnostics("GPX", pts)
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

        routeSlots = routeSlotStore.loadSlots()

        val rootContainer = FrameLayout(this)

        val scrollView = ScrollView(this).apply {
            setPadding(0, 0, 0, 140)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 56, 48, 96)
        }

        val inputWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!isInitializingInputs) {
                    currentStartLat = null
                    currentStartLng = null
                    currentEndLat = null
                    currentEndLng = null
                    savePlaces()
                }
            }
        }

        val tvStartHeader = TextView(this).apply {
            text = "起點（Plus Code／地名 或 經緯度 二擇一）"
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        etStartPlace = EditText(this).apply {
            hint = getString(R.string.hint_start_place)
            inputType = InputType.TYPE_CLASS_TEXT
            setText(loadSavedStartPlace())
            addTextChangedListener(inputWatcher)
        }
        etStartLatLng = EditText(this).apply {
            hint = "起點經緯度（選填，例：51.4648, -0.3678）"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(loadSavedStartLatLng())
            addTextChangedListener(inputWatcher)
        }

        val tvEndHeader = TextView(this).apply {
            text = "終點（Plus Code／地名 或 經緯度 二擇一）"
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 16, 0, 0)
        }
        etEndPlace = EditText(this).apply {
            hint = getString(R.string.hint_end_place)
            inputType = InputType.TYPE_CLASS_TEXT
            setText(loadSavedEndPlace())
            addTextChangedListener(inputWatcher)
        }
        etEndLatLng = EditText(this).apply {
            hint = "終點經緯度（選填，例：51.4712, -0.3615）"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(loadSavedEndLatLng())
            addTextChangedListener(inputWatcher)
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

        cbRoundTripDifferentRoad = CheckBox(this).apply {
            text = "多一個來回（起點→終點→起點，回程走不同路）"
            isChecked = walkerPrefs.getBoolean(KEY_ROUND_TRIP_DIFF_ROAD, true)
            setOnCheckedChangeListener { _, isChecked ->
                walkerPrefs.edit().putBoolean(KEY_ROUND_TRIP_DIFF_ROAD, isChecked).apply()
            }
        }
        tvRouteDiagnostics = TextView(this).apply {
            text = getString(R.string.route_diagnostics_waiting)
            setPadding(0, 16, 0, 16)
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
                savePlaces()
                startRoadWalkFromInputs()
            }
        }

        val btnStartFixed = Button(this).apply {
            text = getString(R.string.btn_fixed_walk)
            setOnClickListener {
                savePlaces()
                startFixedWalkFromInputs()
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

        val btnShowMap = Button(this).apply {
            text = getString(R.string.btn_show_map)
            setOnClickListener {
                startActivity(Intent(this@MainActivity, MapActivity::class.java))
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

        val btnShowLocationOverlay = Button(this).apply {
            text = getString(R.string.btn_show_location_overlay)
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    !Settings.canDrawOverlays(this@MainActivity)
                ) {
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                        Toast.makeText(
                            this@MainActivity,
                            R.string.toast_overlay_permission,
                            Toast.LENGTH_LONG
                        ).show()
                    } catch (e: Exception) {
                        Log.e(TAG, "Could not open overlay permission settings", e)
                        Toast.makeText(
                            this@MainActivity,
                            R.string.toast_overlay_start_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return@setOnClickListener
                }

                try {
                    startService(
                        Intent(this@MainActivity, LocationOverlayService::class.java).apply {
                            action = LocationOverlayService.ACTION_SHOW
                        }
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Could not start location overlay", e)
                    Toast.makeText(
                        this@MainActivity,
                        R.string.toast_overlay_start_failed,
                        Toast.LENGTH_SHORT
                    ).show()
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

        val btnDiagnostics = Button(this).apply {
            text = getString(R.string.btn_diagnostics)
            setOnClickListener { showDiagnosticLog() }
        }

        layout.addView(tvStartHeader)
        layout.addView(etStartPlace)
        layout.addView(etStartLatLng)
        layout.addView(tvEndHeader)
        layout.addView(etEndPlace)
        layout.addView(etEndLatLng)
        layout.addView(etSpeedKmh)
        layout.addView(cbRoundTripDifferentRoad)
        layout.addView(tvRouteDiagnostics)
        layout.addView(tvDirection)
        layout.addView(dirRow)
        layout.addView(btnDevOptions)
        layout.addView(btnPlanWalk)
        layout.addView(btnStartFixed)
        layout.addView(btnPickGpx)
        layout.addView(btnShowMap)
        layout.addView(btnJoystick)
        layout.addView(btnShowLocationOverlay)
        layout.addView(btnStop)
        layout.addView(btnDiagnostics)

        scrollView.addView(layout)
        rootContainer.addView(scrollView)

        val bottomSheetPanel = buildBottomSlotSheet()
        val sheetParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM
        }
        rootContainer.addView(bottomSheetPanel, sheetParams)

        setContentView(rootContainer)
        requestRuntimePermissions()
    }

    private fun buildBottomSlotSheet(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF4F6F9.toInt())
            setPadding(32, 18, 32, 28)
            elevation = 16f
        }

        btnToggleSlotSheet = Button(this).apply {
            text = "已存路線槽位 (1～5) ▲ 點擊展開"
            setOnClickListener {
                isSlotSheetExpanded = !isSlotSheetExpanded
                slotSheetBody.visibility = if (isSlotSheetExpanded) View.VISIBLE else View.GONE
                btnToggleSlotSheet.text = if (isSlotSheetExpanded) {
                    "已存路線槽位 (1～5) ▼ 點擊收合"
                } else {
                    "已存路線槽位 (1～5) ▲ 點擊展開"
                }
                if (isSlotSheetExpanded) {
                    renderSlotRows()
                }
            }
        }

        slotSheetBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        panel.addView(btnToggleSlotSheet)
        panel.addView(slotSheetBody)
        renderSlotRows()
        return panel
    }

    private fun renderSlotRows() {
        slotSheetBody.removeAllViews()
        routeSlots.forEach { slot ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(0xFFFFFFFF.toInt())
                setPadding(24, 18, 24, 18)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = 12
                }
            }

            val tvTitle = TextView(this).apply {
                text = "[槽位 ${slot.slot}] ${slot.title}"
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }

            val startSummary = buildEndpointSummary(slot.startRaw, slot.startLat, slot.startLng)
            val endSummary = buildEndpointSummary(slot.endRaw, slot.endLat, slot.endLng)

            val tvDetail = TextView(this).apply {
                text = "起點：$startSummary\n終點：$endSummary"
                textSize = 12f
                setPadding(0, 6, 0, 10)
            }

            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val btnFillOnly = Button(this).apply {
                text = "一鍵填入"
                setOnClickListener { applySlotToInputsOnly(slot) }
            }
            val btnSaveHere = Button(this).apply {
                text = "存入此格"
                setOnClickListener { showSaveSlotDialog(slot) }
            }
            val btnRename = Button(this).apply {
                text = "改名"
                setOnClickListener { showRenameSlotDialog(slot) }
            }

            actionRow.addView(btnFillOnly)
            actionRow.addView(btnSaveHere)
            actionRow.addView(btnRename)

            card.addView(tvTitle)
            card.addView(tvDetail)
            card.addView(actionRow)
            slotSheetBody.addView(card)
        }
    }

    private fun buildEndpointSummary(rawText: String, lat: Double?, lng: Double?): String {
        val coordText = if (lat != null && lng != null) "${formatCoord(lat)}, ${formatCoord(lng)}" else ""
        return when {
            rawText.isNotBlank() && coordText.isNotEmpty() -> "$rawText ($coordText)"
            coordText.isNotEmpty() -> coordText
            rawText.isNotBlank() -> rawText
            else -> "未設定"
        }
    }

    /**
     * 一鍵填入：只同步起終點輸入框與座標狀態、收合面板，不自動算路。
     */
    private fun applySlotToInputsOnly(slot: RouteSlot) {
        isInitializingInputs = true
        etStartPlace.setText(slot.startRaw)
        etStartLatLng.setText(
            if (slot.startLat != null && slot.startLng != null) {
                "${formatCoord(slot.startLat)}, ${formatCoord(slot.startLng)}"
            } else {
                ""
            }
        )
        etEndPlace.setText(slot.endRaw)
        etEndLatLng.setText(
            if (slot.endLat != null && slot.endLng != null) {
                "${formatCoord(slot.endLat)}, ${formatCoord(slot.endLng)}"
            } else {
                ""
            }
        )
        isInitializingInputs = false

        currentStartLat = slot.startLat
        currentStartLng = slot.startLng
        currentEndLat = slot.endLat
        currentEndLng = slot.endLng

        savePlaces()

        isSlotSheetExpanded = false
        slotSheetBody.visibility = View.GONE
        btnToggleSlotSheet.text = "已存路線槽位 (1～5) ▲ 點擊展開"

        Toast.makeText(
            this,
            "已填入「${slot.title}」（請按規劃／重新計算路徑）",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun showSaveSlotDialog(slot: RouteSlot) {
        val input = EditText(this).apply {
            setText(slot.title)
            hint = "輸入路線名稱"
        }
        AlertDialog.Builder(this)
            .setTitle("存入槽位 ${slot.slot}")
            .setMessage("將目前起終點與座標存入此槽位：")
            .setView(input)
            .setPositiveButton("儲存") { _, _ ->
                val titleText = input.text.toString()
                val sPlace = etStartPlace.text.toString().trim()
                val sCoord = etStartLatLng.text.toString().trim()
                val ePlace = etEndPlace.text.toString().trim()
                val eCoord = etEndLatLng.text.toString().trim()

                networkExecutor.execute {
                    val sPt = resolveEndpoint(sPlace, sCoord, currentStartLat, currentStartLng)
                    val ePt = resolveEndpoint(ePlace, eCoord, currentEndLat, currentEndLng)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        currentStartLat = sPt?.lat
                        currentStartLng = sPt?.lng
                        currentEndLat = ePt?.lat
                        currentEndLng = ePt?.lng
                        routeSlots = routeSlotStore.overwriteSlot(
                            slotIndex = slot.slot,
                            title = titleText,
                            startRaw = sPlace,
                            startLat = sPt?.lat,
                            startLng = sPt?.lng,
                            endRaw = ePlace,
                            endLat = ePt?.lat,
                            endLng = ePt?.lng
                        )
                        renderSlotRows()
                        Toast.makeText(this, "已儲存至槽位 ${slot.slot}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showRenameSlotDialog(slot: RouteSlot) {
        val input = EditText(this).apply {
            setText(slot.title)
            hint = "新的路線名稱"
        }
        AlertDialog.Builder(this)
            .setTitle("重新命名槽位 ${slot.slot}")
            .setView(input)
            .setPositiveButton("確定") { _, _ ->
                routeSlots = routeSlotStore.renameSlot(slot.slot, input.text.toString())
                renderSlotRows()
                Toast.makeText(this, "已更新槽位 ${slot.slot} 名稱", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 二擇一解析規則：
     * 1. 若「經緯度輸入框」有合法 lat,lng，優先採用並跳過所有地名/Plus Code 查詢。
     * 2. 否則若有有效快取座標則回傳，再不然用 Plus Code / 地名框解析。
     */
    private fun resolveEndpoint(
        placeRaw: String,
        latLngRaw: String,
        cachedLat: Double?,
        cachedLng: Double?
    ): LatLngPoint? {
        if (latLngRaw.isNotEmpty()) {
            val direct = PlaceGeocoder.parseDirectLatLng(latLngRaw)
            if (direct != null) {
                Log.d(TAG, "Using direct lat,lng input '$latLngRaw' -> $direct")
                return direct
            } else {
                Log.w(TAG, "Invalid lat,lng format: '$latLngRaw'")
                return null
            }
        }
        if (cachedLat != null && cachedLng != null && placeRaw.isNotEmpty()) {
            return LatLngPoint(cachedLat, cachedLng)
        }
        if (placeRaw.isEmpty()) return null
        return PlaceGeocoder.searchFirstPoint(placeRaw)
    }

    private fun startFixedWalkFromInputs() {
        val sPlace = etStartPlace.text.toString().trim()
        val sCoord = etStartLatLng.text.toString().trim()
        if (sPlace.isEmpty() && sCoord.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_place_not_found), Toast.LENGTH_SHORT).show()
            return
        }
        val speedMps = getSpeedKmh() / 3.6
        Toast.makeText(this, getString(R.string.toast_geocoding), Toast.LENGTH_SHORT).show()

        networkExecutor.execute {
            val pt = resolveEndpoint(sPlace, sCoord, currentStartLat, currentStartLng)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (pt == null) {
                    Toast.makeText(
                        this@MainActivity,
                        "無法解析起點（請確認經緯度格式為 lat, lng 或完整 Plus Code）",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@runOnUiThread
                }
                currentStartLat = pt.lat
                currentStartLng = pt.lng
                try {
                    val intent = Intent(this@MainActivity, MockLocationService::class.java).apply {
                        action = MockLocationService.ACTION_START
                        putExtra(MockLocationService.EXTRA_LAT, pt.lat)
                        putExtra(MockLocationService.EXTRA_LNG, pt.lng)
                        putExtra(MockLocationService.EXTRA_SPEED_MPS, speedMps)
                        putExtra(MockLocationService.EXTRA_BEARING, currentBearing)
                    }
                    ContextCompat.startForegroundService(this@MainActivity, intent)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_fixed_started), Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun startRoadWalkFromInputs() {
        val sPlace = etStartPlace.text.toString().trim()
        val sCoord = etStartLatLng.text.toString().trim()
        val ePlace = etEndPlace.text.toString().trim()
        val eCoord = etEndLatLng.text.toString().trim()

        if ((sPlace.isEmpty() && sCoord.isEmpty()) || (ePlace.isEmpty() && eCoord.isEmpty())) {
            Toast.makeText(this, getString(R.string.toast_place_not_found), Toast.LENGTH_SHORT).show()
            return
        }
        val speedMps = getSpeedKmh() / 3.6
        val includeReturnDifferentRoad = cbRoundTripDifferentRoad.isChecked
        Toast.makeText(this, getString(R.string.toast_geocoding), Toast.LENGTH_SHORT).show()

        networkExecutor.execute {
            val startPt = resolveEndpoint(sPlace, sCoord, currentStartLat, currentStartLng)
            val endPt = resolveEndpoint(ePlace, eCoord, currentEndLat, currentEndLng)

            Log.d(TAG, "Resolved start=$startPt, end=$endPt, roundTripDifferentRoad=$includeReturnDifferentRoad")

            if (startPt == null || endPt == null) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Toast.makeText(
                        this@MainActivity,
                        "無法解析起終點（請確認經緯度格式為 lat, lng 或完整 Plus Code）",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                return@execute
            }

            currentStartLat = startPt.lat
            currentStartLng = startPt.lng
            currentEndLat = endPt.lat
            currentEndLng = endPt.lng

            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.toast_routing),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            val roadPts = RoadRouteFetcher.fetchRoutePoints(
                startLat = startPt.lat,
                startLng = startPt.lng,
                endLat = endPt.lat,
                endLng = endPt.lng,
                profile = "foot"
            )

            val useRoad = roadPts.size >= 2
            val outboundPts = if (useRoad) {
                roadPts
            } else {
                listOf(startPt, endPt)
            }

            val finalPts = if (includeReturnDifferentRoad) {
                val rawReturnPts = RoadRouteFetcher.fetchDistinctReturnRoutePoints(
                    startLat = endPt.lat,
                    startLng = endPt.lng,
                    endLat = startPt.lat,
                    endLng = startPt.lng,
                    outboundPts = outboundPts,
                    profile = "foot"
                )
                val returnPts = if (rawReturnPts.size >= 2) {
                    rawReturnPts
                } else {
                    listOf(endPt, startPt)
                }
                val returnStartIndex = if (
                    RouteWalker.haversineMeters(outboundPts.last(), returnPts.first()) <= 1.0
                ) {
                    1
                } else {
                    0
                }
                RouteWalker.removeIsolatedDistanceOutliers(
                    outboundPts + returnPts.drop(returnStartIndex)
                )
            } else {
                outboundPts
            }

            showRouteDiagnostics("OSRM", finalPts)

            Log.d(
                TAG,
                "Route built: useRoad=$useRoad, roundTrip=$includeReturnDifferentRoad, " +
                    "points=${finalPts.size}, first=${finalPts.firstOrNull()}, last=${finalPts.lastOrNull()}"
            )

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

    private fun showRouteDiagnostics(source: String, route: List<LatLngPoint>) {
        val gaps = RouteWalker.findLargeSegmentGaps(route)
        val summary = if (gaps.isEmpty()) {
            getString(R.string.route_diagnostics_clean, source, route.size)
        } else {
            gaps.take(5).forEach { gap ->
                Log.w(
                    TAG,
                    "Route jump source=$source segment=${gap.segmentIndex} " +
                        "distance=${"%.1f".format(Locale.US, gap.distanceMeters)}m " +
                        "from=(${formatCoord(gap.from.lat)}, ${formatCoord(gap.from.lng)}) " +
                        "to=(${formatCoord(gap.to.lat)}, ${formatCoord(gap.to.lng)})"
                )
            }
            getString(
                R.string.route_diagnostics_gaps,
                source,
                route.size,
                gaps.size,
                gaps.take(5).joinToString(" | ") { gap ->
                    "#${gap.segmentIndex} ${"%.0f".format(Locale.US, gap.distanceMeters)}m"
                }
            )
        }

        if (gaps.isEmpty()) {
            Log.i(TAG, "Route diagnostic source=$source points=${route.size}: no gaps above 250m")
        }

        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                tvRouteDiagnostics.text = summary
            }
        }
    }

    private fun formatCoord(v: Double): String = String.format(Locale.US, "%.6f", v)

    private fun showDiagnosticLog() {
        val logText = DiagnosticLogStore.read(this)
        val content = TextView(this).apply {
            setPadding(32, 16, 32, 16)
            setTextIsSelectable(true)
            text = buildString {
                append(getString(R.string.diagnostics_note))
                append("\n\n")
                append(logText.ifBlank { getString(R.string.diagnostics_empty) })
            }
        }
        val scrollView = ScrollView(this).apply {
            addView(content)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.btn_diagnostics)
            .setView(scrollView)
            .setPositiveButton(R.string.diagnostics_copy) { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText(
                        getString(R.string.btn_diagnostics),
                        logText.ifBlank { getString(R.string.diagnostics_empty) }
                    )
                )
                Toast.makeText(this, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        if (MockLocationService.hasSavedActiveWalk(this)) {
            try {
                ContextCompat.startForegroundService(
                    this,
                    Intent(this, MockLocationService::class.java).apply {
                        action = MockLocationService.ACTION_RESUME
                    }
                )
            } catch (e: Exception) {
                Log.e("MainActivity", "Could not resume saved walk: ${e.message}", e)
            }
        }
    }

    override fun onDestroy() {
        networkExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun savePlaces() {
        walkerPrefs.edit()
            .putString(KEY_START_PLACE, etStartPlace.text.toString().trim())
            .putString(KEY_START_LATLNG, etStartLatLng.text.toString().trim())
            .putString(KEY_END_PLACE, etEndPlace.text.toString().trim())
            .putString(KEY_END_LATLNG, etEndLatLng.text.toString().trim())
            .apply()
    }

    private fun loadSavedStartPlace(): String =
        walkerPrefs.getString(KEY_START_PLACE, "7QQ3XGW9+5X") ?: "7QQ3XGW9+5X"

    private fun loadSavedStartLatLng(): String =
        walkerPrefs.getString(KEY_START_LATLNG, "") ?: ""

    private fun loadSavedEndPlace(): String =
        walkerPrefs.getString(KEY_END_PLACE, "7QQ32G56+9M") ?: "7QQ32G56+9M"

    private fun loadSavedEndLatLng(): String =
        walkerPrefs.getString(KEY_END_LATLNG, "") ?: ""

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
        private const val TAG = "MainActivity"
        private const val KEY_SPEED_KMH = "speed_kmh"
        private const val KEY_START_PLACE = "start_place"
        private const val KEY_START_LATLNG = "start_latlng"
        private const val KEY_END_PLACE = "end_place"
        private const val KEY_END_LATLNG = "end_latlng"
        private const val KEY_ROUND_TRIP_DIFF_ROAD = "round_trip_diff_road"
    }
}