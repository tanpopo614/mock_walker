package com.example.mockwalker

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.util.Locale

class MapActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var mapView: MapView
    private lateinit var statusView: TextView
    private var locationMarker: Marker? = null
    private var displayedLocation: LatLngPoint? = null

    private val refreshLocation = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            updateLocation()
            handler.postDelayed(this, LOCATION_REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Configuration.getInstance().userAgentValue =
            "MockWalker/2.4 (Android; https://github.com/tanpopo614/mock_walker)"
        mapView = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
        }

        statusView = TextView(this).apply {
            setPadding(dp(16), dp(10), dp(16), dp(10))
            textSize = 14f
        }

        val centerButton = Button(this).apply {
            text = getString(R.string.map_center_current)
            setOnClickListener {
                displayedLocation?.let { point ->
                    mapView.controller.animateTo(GeoPoint(point.lat, point.lng))
                    mapView.controller.setZoom(17.0)
                }
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(statusView)
            addView(
                mapView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            )
            addView(centerButton)
        }
        setContentView(root)

        mapView.overlays.add(CopyrightOverlay(this))
        showSavedRoute()
        updateLocation()
        handler.post(refreshLocation)
    }

    private fun showSavedRoute() {
        val route = MockLocationService.getSavedRoutePoints(this)
        if (route.size >= 2) {
            val routeLine = Polyline().apply {
                setPoints(route.map { GeoPoint(it.lat, it.lng) })
                outlinePaint.color = Color.rgb(33, 100, 210)
                outlinePaint.strokeWidth = dp(5).toFloat()
            }
            mapView.overlays.add(routeLine)

            val north = route.maxOf { it.lat }
            val south = route.minOf { it.lat }
            val east = route.maxOf { it.lng }
            val west = route.minOf { it.lng }
            if (north != south || east != west) {
                mapView.post {
                    mapView.zoomToBoundingBox(
                        BoundingBox(north, east, south, west),
                        true,
                        dp(48)
                    )
                }
            } else {
                mapView.controller.setCenter(GeoPoint(route.first().lat, route.first().lng))
                mapView.controller.setZoom(16.0)
            }
        }
    }

    private fun updateLocation() {
        val saved = MockLocationService.getSavedWalkLocation(this)
        val point = saved.point
        if (point == null) {
            statusView.text = getString(R.string.map_status_no_location)
            return
        }

        if (point != displayedLocation) {
            displayedLocation = point
            val geoPoint = GeoPoint(point.lat, point.lng)
            val marker = locationMarker ?: Marker(mapView).also {
                it.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                it.title = getString(R.string.map_current_location)
                locationMarker = it
                mapView.overlays.add(it)
            }
            marker.position = geoPoint
            mapView.invalidate()
        }

        val status = if (saved.isActive) {
            R.string.map_status_active
        } else {
            R.string.map_status_stopped
        }
        statusView.text = getString(
            status,
            String.format(Locale.US, "%.6f", point.lat),
            String.format(Locale.US, "%.6f", point.lng)
        )
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        handler.removeCallbacks(refreshLocation)
        handler.post(refreshLocation)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshLocation)
        mapView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshLocation)
        mapView.onDetach()
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val LOCATION_REFRESH_MS = 500L
    }
}
