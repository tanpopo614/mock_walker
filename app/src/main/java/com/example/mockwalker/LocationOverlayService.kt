package com.example.mockwalker

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class LocationOverlayService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var overlayView: LinearLayout? = null
    private var locationText: TextView? = null

    private val refreshLocation = object : Runnable {
        override fun run() {
            if (overlayView == null) return
            updateLocationText()
            handler.postDelayed(this, LOCATION_REFRESH_MS)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (overlayView == null && !showOverlay()) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun showOverlay(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Log.e(TAG, "Overlay permission is not granted")
            DiagnosticLogStore.append(this, "location overlay failed: overlay permission not granted")
            return false
        }

        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm == null) {
            Log.e(TAG, "WindowManager is unavailable")
            DiagnosticLogStore.append(this, "location overlay failed: WindowManager unavailable")
            return false
        }

        val content = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(10), dp(8), dp(6), dp(8))
            locationText = this
        }
        val closeButton = TextView(this).apply {
            text = "\u00D7"
            contentDescription = getString(R.string.overlay_close)
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(10), 0)
            setOnClickListener {
                stopSelf()
            }
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.argb(224, 32, 32, 32))
                cornerRadius = dp(8).toFloat()
            }
            addView(
                content,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(closeButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)))
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(12)
            y = dp(80)
        }

        return try {
            wm.addView(container, params)
            windowManager = wm
            overlayView = container
            updateLocationText()
            handler.postDelayed(refreshLocation, LOCATION_REFRESH_MS)
            DiagnosticLogStore.append(this, "location overlay shown")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Could not show location overlay: ${e.message}", e)
            DiagnosticLogStore.append(
                this,
                "location overlay failed ${e.javaClass.simpleName}: ${e.message}"
            )
            false
        }
    }

    private fun updateLocationText() {
        val saved = MockLocationService.getSavedWalkLocation(this)
        val point = saved.point
        locationText?.text = when {
            point == null -> getString(R.string.overlay_no_location)
            saved.isActive -> getString(
                R.string.overlay_location_active,
                point.lat,
                point.lng
            )
            else -> getString(
                R.string.overlay_location_stopped,
                point.lat,
                point.lng
            )
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshLocation)
        overlayView?.let { view ->
            try {
                windowManager?.removeView(view)
            } catch (e: Exception) {
                Log.e(TAG, "Could not remove location overlay: ${e.message}", e)
            }
        }
        overlayView = null
        locationText = null
        windowManager = null
        DiagnosticLogStore.append(this, "location overlay service destroyed")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "LocationOverlayService"
        private const val LOCATION_REFRESH_MS = 1_000L
        const val ACTION_SHOW = "ACTION_SHOW_LOCATION_OVERLAY"
        const val ACTION_STOP = "ACTION_STOP_LOCATION_OVERLAY"
    }
}
