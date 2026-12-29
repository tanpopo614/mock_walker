package com.example.mockwalker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

data class SavedWalkLocation(
    val isActive: Boolean,
    val point: LatLngPoint?
)

class MockLocationService : Service() {

    private var locationManager: LocationManager? = null
    private val handler = Handler(Looper.getMainLooper())
    private var isRunning = false
    private var providerReady = false
    private var holdingDestination = false
    private var lastHoldingNotified = false
    private var pushCounter = 0L
    private var tickCounter = 0L

    private var lastProviderFailureLogMs = 0L
    private var lastPushFailureLogMs = 0L

    private var currentLat = 25.033964
    private var currentLng = 121.564468
    private var speedMps = 1.4
    private var bearingDeg = 0.0
    private val updateIntervalMs = 500L
    private var routeWalker: RouteWalker? = null
    private var routePoints: List<LatLngPoint> = emptyList()
    private val statePrefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) {
                Log.w(TAG, "tickRunnable exited because isRunning=false")
                return
            }

            tickCounter++
            try {
                val distanceMeters = speedMps * (updateIntervalMs / 1000.0)
                val walker = routeWalker

                if (walker != null && walker.hasRoute) {
                    val stepResult = walker.step(distanceMeters)
                    if (stepResult != null) {
                        currentLat = stepResult.first.lat
                        currentLng = stepResult.first.lng
                        bearingDeg = stepResult.second.toDouble()
                    }
                    if (walker.isFinished) {
                        holdingDestination = true
                        walker.destinationPoint?.let { dest ->
                            currentLat = dest.lat
                            currentLng = dest.lng
                        }
                        pushMockLocation(currentLat, currentLng, 0f, bearingDeg.toFloat())
                        if (!lastHoldingNotified) {
                            lastHoldingNotified = true
                            updateNotificationText(
                                getString(R.string.notif_holding_dest, currentLat, currentLng)
                            )
                        }
                    } else {
                        holdingDestination = false
                        lastHoldingNotified = false
                        pushMockLocation(currentLat, currentLng, speedMps.toFloat(), bearingDeg.toFloat())
                    }
                } else {
                    holdingDestination = false
                    val nextPos = movePoint(currentLat, currentLng, distanceMeters, bearingDeg)
                    currentLat = nextPos.first
                    currentLng = nextPos.second
                    pushMockLocation(currentLat, currentLng, speedMps.toFloat(), bearingDeg.toFloat())
                }

                if (tickCounter <= 5L || tickCounter % 20L == 0L) {
                    Log.d(
                        TAG,
                        "tick #$tickCounter isRunning=$isRunning providerReady=$providerReady pushCount=$pushCounter pos=($currentLat, $currentLng)"
                    )
                }
                if (tickCounter % DIAGNOSTIC_HEARTBEAT_TICKS == 0L) {
                    val heartbeat =
                        "heartbeat tick=$tickCounter pushes=$pushCounter providerReady=$providerReady holdingDestination=$holdingDestination"
                    Log.i(TAG, heartbeat)
                    DiagnosticLogStore.append(this@MockLocationService, heartbeat)
                }
            } catch (e: Exception) {
                Log.e(TAG, "tickRunnable error at tick #$tickCounter: ${e.message}", e)
                DiagnosticLogStore.append(
                    this@MockLocationService,
                    "tick error tick=$tickCounter ${e.javaClass.simpleName}: ${e.message}"
                )
            } finally {
                if (isRunning) {
                    persistWalkState()
                    handler.removeCallbacks(this)
                    handler.postDelayed(this, updateIntervalMs)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        createNotificationChannel()
        Log.i(TAG, "onCreate: locationManagerReady=${locationManager != null}")
        DiagnosticLogStore.append(this, "service onCreate locationManagerReady=${locationManager != null}")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        Log.i(TAG, "onStartCommand action=$action startId=$startId")
        DiagnosticLogStore.append(this, "onStartCommand action=${action ?: "null"} startId=$startId")

        when (action) {
            ACTION_START -> {
                if (!promoteToForeground(
                        getString(
                            R.string.notif_walking_speed,
                            intent.getDoubleExtra(EXTRA_SPEED_MPS, speedMps)
                        )
                    )
                ) {
                    DiagnosticLogStore.append(this, "ACTION_START foreground promotion failed")
                    clearPersistedWalk()
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }

                holdingDestination = false
                lastHoldingNotified = false
                pushCounter = 0L
                tickCounter = 0L
                currentLat = intent.getDoubleExtra(EXTRA_LAT, currentLat)
                currentLng = intent.getDoubleExtra(EXTRA_LNG, currentLng)
                speedMps = intent.getDoubleExtra(EXTRA_SPEED_MPS, 1.4)
                bearingDeg = intent.getDoubleExtra(EXTRA_BEARING, 0.0)

                val lats = intent.getDoubleArrayExtra(EXTRA_ROUTE_LATS)
                val lngs = intent.getDoubleArrayExtra(EXTRA_ROUTE_LNGS)
                if (lats != null && lngs != null && lats.size >= 2 && lats.size == lngs.size) {
                    val pts = lats.indices.map { LatLngPoint(lats[it], lngs[it]) }
                    routePoints = pts
                    currentLat = pts.first().lat
                    currentLng = pts.first().lng
                    routeWalker = RouteWalker(pts)
                    Log.i(TAG, "ACTION_START route points=${pts.size}, start=($currentLat, $currentLng)")
                    DiagnosticLogStore.append(this, "ACTION_START route points=${pts.size}")
                } else {
                    routePoints = emptyList()
                    routeWalker = null
                    Log.i(TAG, "ACTION_START fixed/point start=($currentLat, $currentLng), bearing=$bearingDeg")
                    DiagnosticLogStore.append(this, "ACTION_START fixed location")
                }

                persistRoute()
                providerReady = setupTestProvider()
                isRunning = true
                persistWalkState()
                handler.removeCallbacks(tickRunnable)
                handler.post(tickRunnable)
            }

            ACTION_UPDATE -> {
                if (intent.hasExtra(EXTRA_SPEED_MPS)) {
                    speedMps = intent.getDoubleExtra(EXTRA_SPEED_MPS, speedMps)
                }
                if (intent.hasExtra(EXTRA_BEARING)) {
                    bearingDeg = intent.getDoubleExtra(EXTRA_BEARING, bearingDeg)
                }
                if (isRunning && !holdingDestination) {
                    updateNotificationText(
                        getString(R.string.notif_walking_detail, speedMps, bearingDeg.toInt())
                    )
                }
                if (isRunning) persistWalkState()
            }

            ACTION_STOP -> {
                DiagnosticLogStore.append(this, "ACTION_STOP received")
                stopMocking()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_RESUME, null -> {
                if (action == ACTION_RESUME && isRunning) {
                    Log.i(TAG, "Walk already running; ignoring duplicate resume request")
                    DiagnosticLogStore.append(this, "duplicate ACTION_RESUME ignored; service already running")
                    return START_STICKY
                }
                val savedSpeed = statePrefs.getString(KEY_SPEED, null)?.toDoubleOrNull() ?: 1.4
                if (!promoteToForeground(getString(R.string.notif_walking_speed, savedSpeed))) {
                    DiagnosticLogStore.append(this, "resume foreground promotion failed")
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                if (!restorePersistedWalk()) {
                    Log.i(TAG, "No saved walk to resume")
                    DiagnosticLogStore.append(this, "resume found no saved active walk")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }

                providerReady = setupTestProvider()
                isRunning = true
                persistWalkState()
                handler.removeCallbacks(tickRunnable)
                handler.post(tickRunnable)
                Log.i(TAG, "Restored walk at ($currentLat, $currentLng)")
                DiagnosticLogStore.append(this, "walk restored providerReady=$providerReady")
            }

            else -> {
                Log.w(TAG, "Unknown service action=$action; stopping")
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun promoteToForeground(text: String): Boolean {
        return try {
            startForeground(1001, buildNotification(text))
            true
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed: ${e.message}", e)
            DiagnosticLogStore.append(
                this,
                "startForeground failed ${e.javaClass.simpleName}: ${e.message}"
            )
            false
        }
    }

    private fun persistRoute() {
        val routeText = routePoints.joinToString(";") { "${it.lat},${it.lng}" }
        statePrefs.edit().putString(KEY_ROUTE_POINTS, routeText).apply()
    }

    private fun restorePersistedWalk(): Boolean {
        if (!statePrefs.getBoolean(KEY_ACTIVE, false)) return false

        currentLat = statePrefs.getString(KEY_LAT, null)?.toDoubleOrNull() ?: return false
        currentLng = statePrefs.getString(KEY_LNG, null)?.toDoubleOrNull() ?: return false
        speedMps = statePrefs.getString(KEY_SPEED, null)?.toDoubleOrNull() ?: 1.4
        bearingDeg = statePrefs.getString(KEY_BEARING, null)?.toDoubleOrNull() ?: 0.0
        holdingDestination = statePrefs.getBoolean(KEY_HOLDING_DESTINATION, false)
        lastHoldingNotified = holdingDestination

        routePoints = statePrefs.getString(KEY_ROUTE_POINTS, null)
            .orEmpty()
            .split(';')
            .mapNotNull { encodedPoint ->
                val parts = encodedPoint.split(',')
                if (parts.size != 2) return@mapNotNull null
                val lat = parts[0].toDoubleOrNull() ?: return@mapNotNull null
                val lng = parts[1].toDoubleOrNull() ?: return@mapNotNull null
                LatLngPoint(lat, lng)
            }

        routeWalker = if (routePoints.size >= 2) {
            RouteWalker(
                routePoints,
                RouteWalker.ProgressState(
                    segmentIndex = statePrefs.getInt(KEY_SEGMENT_INDEX, 0),
                    segmentProgressMeters = statePrefs.getString(KEY_SEGMENT_PROGRESS, null)
                        ?.toDoubleOrNull() ?: 0.0,
                    lastBearing = statePrefs.getString(KEY_ROUTE_BEARING, null)
                        ?.toFloatOrNull() ?: bearingDeg.toFloat()
                )
            )
        } else {
            null
        }
        return true
    }

    private fun persistWalkState() {
        val progress = routeWalker?.progressState
        statePrefs.edit()
            .putBoolean(KEY_ACTIVE, true)
            .putString(KEY_LAT, currentLat.toString())
            .putString(KEY_LNG, currentLng.toString())
            .putString(KEY_SPEED, speedMps.toString())
            .putString(KEY_BEARING, bearingDeg.toString())
            .putBoolean(KEY_HOLDING_DESTINATION, holdingDestination)
            .putInt(KEY_SEGMENT_INDEX, progress?.segmentIndex ?: 0)
            .putString(KEY_SEGMENT_PROGRESS, progress?.segmentProgressMeters?.toString() ?: "0.0")
            .putString(KEY_ROUTE_BEARING, progress?.lastBearing?.toString() ?: "0.0")
            .apply()
    }

    private fun clearPersistedWalk() {
        statePrefs.edit()
            .putBoolean(KEY_ACTIVE, false)
            .remove(KEY_ROUTE_POINTS)
            .apply()
    }

    private fun updateNotificationText(text: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(1001, buildNotification(text))
        } catch (e: Exception) {
            Log.w(TAG, "updateNotificationText failed: ${e.message}")
        }
    }

    private fun setupTestProvider(): Boolean {
        val lm = locationManager
        if (lm == null) {
            Log.e(TAG, "setupTestProvider: locationManager is null")
            return false
        }
        val provider = LocationManager.GPS_PROVIDER
        try {
            lm.removeTestProvider(provider)
        } catch (_: Exception) {
        }

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                lm.addTestProvider(
                    provider,
                    false, false, false, false,
                    true, true, true,
                    ProviderProperties.POWER_USAGE_LOW,
                    ProviderProperties.ACCURACY_FINE
                )
            } else {
                @Suppress("DEPRECATION")
                lm.addTestProvider(
                    provider,
                    false, false, false, false,
                    true, true, true,
                    1, 1
                )
            }
            lm.setTestProviderEnabled(provider, true)
            Log.i(TAG, "Test provider '$provider' ready")
            DiagnosticLogStore.append(this, "test provider ready")
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException in setupTestProvider (check Developer Options mock app): ${e.message}", e)
            logProviderFailure(e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "setupTestProvider failed: ${e.message}", e)
            logProviderFailure(e)
            false
        }
    }

    private fun logProviderFailure(error: Exception) {
        val now = SystemClock.elapsedRealtime()
        if (lastProviderFailureLogMs == 0L ||
            now - lastProviderFailureLogMs >= DIAGNOSTIC_ERROR_INTERVAL_MS
        ) {
            lastProviderFailureLogMs = now
            DiagnosticLogStore.append(
                this,
                "test provider setup failed ${error.javaClass.simpleName}: ${error.message}"
            )
        }
    }

    private fun pushMockLocation(lat: Double, lng: Double, speed: Float, bearing: Float) {
        val lm = locationManager ?: return
        if (!providerReady) {
            providerReady = setupTestProvider()
            if (!providerReady) {
                if (tickCounter % 10L == 1L) {
                    Log.w(TAG, "pushMockLocation skipped because providerReady=false (tick #$tickCounter)")
                }
                return
            }
        }

        val mockLocation = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = lat
            longitude = lng
            altitude = 10.0
            accuracy = 3.0f
            this.speed = speed
            this.bearing = bearing
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        try {
            lm.setTestProviderLocation(LocationManager.GPS_PROVIDER, mockLocation)
            pushCounter++
            if (pushCounter % 20L == 1L) {
                Log.d(TAG, "push #$pushCounter lat=$lat lng=$lng speed=$speed bearing=$bearing")
            }
        } catch (e: SecurityException) {
            providerReady = false
            Log.e(TAG, "SecurityException on setTestProviderLocation: ${e.message}", e)
            logPushFailure(e)
        } catch (e: Exception) {
            providerReady = false
            Log.e(TAG, "setTestProviderLocation failed: ${e.message}", e)
            logPushFailure(e)
        }
    }

    private fun logPushFailure(error: Exception) {
        val now = SystemClock.elapsedRealtime()
        if (lastPushFailureLogMs == 0L ||
            now - lastPushFailureLogMs >= DIAGNOSTIC_ERROR_INTERVAL_MS
        ) {
            lastPushFailureLogMs = now
            DiagnosticLogStore.append(
                this,
                "location push failed ${error.javaClass.simpleName}: ${error.message}"
            )
        }
    }

    private fun stopMocking() {
        Log.i(TAG, "stopMocking called")
        DiagnosticLogStore.append(
            this,
            "stopMocking called isRunning=$isRunning providerReady=$providerReady tick=$tickCounter pushes=$pushCounter"
        )
        isRunning = false
        holdingDestination = false
        lastHoldingNotified = false
        clearPersistedWalk()
        handler.removeCallbacks(tickRunnable)
        val lm = locationManager ?: return
        try {
            lm.setTestProviderEnabled(LocationManager.GPS_PROVIDER, false)
            lm.removeTestProvider(LocationManager.GPS_PROVIDER)
        } catch (e: Exception) {
            Log.w(TAG, "stopMocking removeTestProvider warning: ${e.message}")
        }
        providerReady = false
    }

    private fun movePoint(
        latDeg: Double,
        lngDeg: Double,
        distanceMeters: Double,
        bearingDeg: Double
    ): Pair<Double, Double> {
        val earthRadius = 6371000.0
        val angularDist = distanceMeters / earthRadius
        val bearingRad = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(latDeg)
        val lng1 = Math.toRadians(lngDeg)

        val lat2 = asin(
            sin(lat1) * cos(angularDist) +
                cos(lat1) * sin(angularDist) * cos(bearingRad)
        )
        val lng2 = lng1 + atan2(
            sin(bearingRad) * sin(angularDist) * cos(lat1),
            cos(angularDist) - sin(lat1) * sin(lat2)
        )
        return Pair(Math.toDegrees(lat2), Math.toDegrees(lng2))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                )
                val manager = getSystemService(NotificationManager::class.java)
                manager?.createNotificationChannel(channel)
            } catch (e: Exception) {
                Log.e(TAG, "createNotificationChannel failed: ${e.message}", e)
            }
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        DiagnosticLogStore.append(
            this,
            "service onDestroy isRunning=$isRunning providerReady=$providerReady tick=$tickCounter pushes=$pushCounter"
        )
        stopMocking()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        DiagnosticLogStore.append(this, "service onTaskRemoved")
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "MockLocationService"
        private const val DIAGNOSTIC_HEARTBEAT_TICKS = 120L
        private const val DIAGNOSTIC_ERROR_INTERVAL_MS = 30_000L
        const val CHANNEL_ID = "mock_walker_channel"
        const val ACTION_START = "ACTION_START"
        const val ACTION_UPDATE = "ACTION_UPDATE"
        const val ACTION_STOP = "ACTION_STOP"
        const val EXTRA_LAT = "EXTRA_LAT"
        const val EXTRA_LNG = "EXTRA_LNG"
        const val EXTRA_SPEED_MPS = "EXTRA_SPEED_MPS"
        const val EXTRA_BEARING = "EXTRA_BEARING"
        const val EXTRA_ROUTE_LATS = "EXTRA_ROUTE_LATS"
        const val EXTRA_ROUTE_LNGS = "EXTRA_ROUTE_LNGS"
        const val ACTION_RESUME = "ACTION_RESUME"

        private const val PREFS_NAME = "mock_location_recovery"
        private const val KEY_ACTIVE = "active"
        private const val KEY_LAT = "lat"
        private const val KEY_LNG = "lng"
        private const val KEY_SPEED = "speed"
        private const val KEY_BEARING = "bearing"
        private const val KEY_HOLDING_DESTINATION = "holding_destination"
        private const val KEY_ROUTE_POINTS = "route_points"
        private const val KEY_SEGMENT_INDEX = "segment_index"
        private const val KEY_SEGMENT_PROGRESS = "segment_progress"
        private const val KEY_ROUTE_BEARING = "route_bearing"

        fun getSavedWalkLocation(context: Context): SavedWalkLocation {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lat = prefs.getString(KEY_LAT, null)?.toDoubleOrNull()
            val lng = prefs.getString(KEY_LNG, null)?.toDoubleOrNull()
            val point = if (
                lat != null && lng != null &&
                lat.isFinite() && lng.isFinite() &&
                lat in -90.0..90.0 && lng in -180.0..180.0
            ) {
                LatLngPoint(lat, lng)
            } else {
                null
            }
            return SavedWalkLocation(prefs.getBoolean(KEY_ACTIVE, false), point)
        }

        fun getSavedRoutePoints(context: Context): List<LatLngPoint> {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return prefs.getString(KEY_ROUTE_POINTS, null)
                .orEmpty()
                .split(';')
                .mapNotNull { encodedPoint ->
                    val parts = encodedPoint.split(',')
                    if (parts.size != 2) return@mapNotNull null
                    val lat = parts[0].toDoubleOrNull() ?: return@mapNotNull null
                    val lng = parts[1].toDoubleOrNull() ?: return@mapNotNull null
                    if (
                        !lat.isFinite() || !lng.isFinite() ||
                        lat !in -90.0..90.0 || lng !in -180.0..180.0
                    ) {
                        return@mapNotNull null
                    }
                    LatLngPoint(lat, lng)
                }
        }

        fun hasSavedActiveWalk(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ACTIVE, false)
    }
}