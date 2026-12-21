package com.example.mockwalker

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class LatLngPoint(val lat: Double, val lng: Double)

class RouteWalker(waypoints: List<LatLngPoint>, initialState: ProgressState? = null) {
    private val points: List<LatLngPoint> = if (waypoints.size >= 2) waypoints else emptyList()
    private var segmentIndex = initialState?.segmentIndex
        ?.coerceIn(0, (points.size - 1).coerceAtLeast(0)) ?: 0
    private var segmentProgressMeters = if (segmentIndex < points.lastIndex) {
        val segmentLength = haversineMeters(points[segmentIndex], points[segmentIndex + 1])
        initialState?.segmentProgressMeters?.coerceIn(0.0, segmentLength) ?: 0.0
    } else {
        0.0
    }
    private var lastBearing: Float = initialState?.lastBearing ?: 0f

    data class ProgressState(
        val segmentIndex: Int,
        val segmentProgressMeters: Double,
        val lastBearing: Float
    )

    val progressState: ProgressState
        get() = ProgressState(segmentIndex, segmentProgressMeters, lastBearing)

    val hasRoute: Boolean
        get() = points.size >= 2

    val isFinished: Boolean
        get() = segmentIndex >= points.size - 1

    val destinationPoint: LatLngPoint?
        get() = points.lastOrNull()

    fun step(distanceMeters: Double): Pair<LatLngPoint, Float>? {
        if (!hasRoute) return null

        if (isFinished) {
            return Pair(points.last(), lastBearing)
        }

        var remaining = distanceMeters
        var currentBearing = lastBearing

        while (remaining > 0.0 && segmentIndex < points.size - 1) {
            val start = points[segmentIndex]
            val end = points[segmentIndex + 1]
            val segLen = haversineMeters(start, end)

            if (segLen < 1e-6) {
                segmentIndex++
                segmentProgressMeters = 0.0
                continue
            }

            val leftInSeg = segLen - segmentProgressMeters
            currentBearing = bearingDeg(start, end).toFloat()
            lastBearing = currentBearing

            if (remaining < leftInSeg) {
                segmentProgressMeters += remaining
                remaining = 0.0
            } else {
                remaining -= leftInSeg
                segmentIndex++
                segmentProgressMeters = 0.0
            }
        }

        if (isFinished) {
            return Pair(points.last(), currentBearing)
        }

        val start = points[segmentIndex]
        val end = points[segmentIndex + 1]
        val segLen = haversineMeters(start, end).coerceAtLeast(1e-6)
        val ratio = (segmentProgressMeters / segLen).coerceIn(0.0, 1.0)

        val interpLat = start.lat + (end.lat - start.lat) * ratio
        val interpLng = start.lng + (end.lng - start.lng) * ratio
        return Pair(LatLngPoint(interpLat, interpLng), currentBearing)
    }

    companion object {
        data class RouteGap(
            val segmentIndex: Int,
            val from: LatLngPoint,
            val to: LatLngPoint,
            val distanceMeters: Double
        )

        fun findLargeSegmentGaps(
            route: List<LatLngPoint>,
            thresholdMeters: Double = 250.0
        ): List<RouteGap> {
            require(thresholdMeters > 0.0)
            val gaps = mutableListOf<RouteGap>()
            for (i in 0 until route.lastIndex) {
                val distance = haversineMeters(route[i], route[i + 1])
                if (distance > thresholdMeters) {
                    gaps.add(RouteGap(i + 1, route[i], route[i + 1], distance))
                }
            }
            return gaps
        }

        fun removeIsolatedDistanceOutliers(
            route: List<LatLngPoint>,
            maxNeighborDistanceMeters: Double = 100.0
        ): List<LatLngPoint> {
            require(maxNeighborDistanceMeters > 0.0)
            if (route.size < 3) return route

            val result = route.toMutableList()
            var index = 1
            while (index < result.lastIndex) {
                val previous = result[index - 1]
                val current = result[index]
                val next = result[index + 1]
                val previousDistance = haversineMeters(previous, current)
                val nextDistance = haversineMeters(current, next)
                val bridgeDistance = haversineMeters(previous, next)

                if (
                    previousDistance > maxNeighborDistanceMeters &&
                    nextDistance > maxNeighborDistanceMeters &&
                    bridgeDistance <= maxNeighborDistanceMeters
                ) {
                    result.removeAt(index)
                    if (index > 1) index--
                } else {
                    index++
                }
            }
            return result
        }

        fun parseGpx(inputStream: InputStream): List<LatLngPoint> {
            val result = mutableListOf<LatLngPoint>()
            val parser = Xml.newPullParser()
            parser.setInput(inputStream, null)

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    val tag = parser.name
                    if (tag == "trkpt" || tag == "wpt" || tag == "rtept") {
                        val lat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull()
                        val lon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull()
                        if (lat != null && lon != null) {
                            result.add(LatLngPoint(lat, lon))
                        }
                    }
                }
                eventType = parser.next()
            }
            return result
        }

        fun haversineMeters(a: LatLngPoint, b: LatLngPoint): Double {
            val r = 6371000.0
            val dLat = Math.toRadians(b.lat - a.lat)
            val dLng = Math.toRadians(b.lng - a.lng)
            val lat1 = Math.toRadians(a.lat)
            val lat2 = Math.toRadians(b.lat)
            val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(lat1) * cos(lat2) * sin(dLng / 2) * sin(dLng / 2)
            return 2 * r * asin(sqrt(h).coerceIn(0.0, 1.0))
        }

        fun bearingDeg(a: LatLngPoint, b: LatLngPoint): Double {
            val lat1 = Math.toRadians(a.lat)
            val lat2 = Math.toRadians(b.lat)
            val dLng = Math.toRadians(b.lng - a.lng)
            val y = sin(dLng) * cos(lat2)
            val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
            return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        }
    }
}
