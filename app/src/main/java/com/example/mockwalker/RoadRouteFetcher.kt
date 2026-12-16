package com.example.mockwalker

import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.cos

object RoadRouteFetcher {

    private const val TAG = "RoadRouteFetcher"

    fun fetchRoutePoints(
        startLat: Double,
        startLng: Double,
        endLat: Double,
        endLng: Double,
        profile: String = "foot",
        alternatives: Boolean = false
    ): List<LatLngPoint> {
        val altParam = if (alternatives) "&alternatives=true" else ""
        val urlStr =
            "https://router.project-osrm.org/route/v1/$profile/" +
                "$startLng,$startLat;$endLng,$endLat?overview=full&geometries=geojson$altParam"

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", "MockWalker/2.6 (Android; contact@example.com)")
            connectTimeout = 8000
            readTimeout = 8000
        }

        return try {
            val response = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val json = JSONObject(response)
            val routes = json.optJSONArray("routes") ?: return emptyList()
            if (routes.length() == 0) return emptyList()

            val geometry = routes.getJSONObject(0).optJSONObject("geometry") ?: return emptyList()
            val coords = geometry.optJSONArray("coordinates") ?: return emptyList()

            val points = ArrayList<LatLngPoint>(coords.length())
            for (i in 0 until coords.length()) {
                val pair = coords.getJSONArray(i)
                val lng = pair.getDouble(0)
                val lat = pair.getDouble(1)
                points.add(LatLngPoint(lat, lng))
            }
            points
        } catch (e: Exception) {
            Log.e(TAG, "fetchRoutePoints error: ${e.message}", e)
            emptyList()
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 規劃從 (startLat, startLng) -> (endLat, endLng) 且盡量避開 outboundPts 的不同路徑
     */
    fun fetchDistinctReturnRoutePoints(
        startLat: Double,
        startLng: Double,
        endLat: Double,
        endLng: Double,
        outboundPts: List<LatLngPoint>,
        profile: String = "foot"
    ): List<LatLngPoint> {
        val urlStr =
            "https://router.project-osrm.org/route/v1/$profile/" +
                "$startLng,$startLat;$endLng,$endLat?overview=full&geometries=geojson&alternatives=true"

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", "MockWalker/2.6 (Android; contact@example.com)")
            connectTimeout = 8000
            readTimeout = 8000
        }

        val candidateRoutes = mutableListOf<List<LatLngPoint>>()
        try {
            val response = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val json = JSONObject(response)
            val routes = json.optJSONArray("routes")
            if (routes != null) {
                for (rIdx in 0 until routes.length()) {
                    val coords = routes.getJSONObject(rIdx)
                        .optJSONObject("geometry")
                        ?.optJSONArray("coordinates") ?: continue
                    val pts = ArrayList<LatLngPoint>(coords.length())
                    for (i in 0 until coords.length()) {
                        val pair = coords.getJSONArray(i)
                        pts.add(LatLngPoint(pair.getDouble(1), pair.getDouble(0)))
                    }
                    if (pts.size >= 2) candidateRoutes.add(pts)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "alternatives fetch failed: ${e.message}")
        } finally {
            conn.disconnect()
        }

        // 1. 優先從 OSRM 替代路線中挑與去程平均距離最遠的一條
        val bestAlt = candidateRoutes
            .map { route -> route to averageMinDistanceMeters(route, outboundPts) }
            .filter { it.second > 25.0 }
            .maxByOrNull { it.second }
            ?.first

        if (bestAlt != null) {
            Log.d(TAG, "Picked OSRM alternative route with ${bestAlt.size} points")
            return bestAlt
        }

        // 2. 若 OSRM 只有單一路線，插入中段偏移繞路點再算一次（先往一側偏約 220m，不行再往反側）
        val midLat = (startLat + endLat) / 2.0
        val midLng = (startLng + endLng) / 2.0
        val latOffset = 0.0020 // 約 220m
        val cosLat = cos(Math.toRadians(midLat)).coerceAtLeast(0.2)
        val lngOffset = 0.0020 / cosLat

        val detourTargets = listOf(
            LatLngPoint(midLat + latOffset, midLng + lngOffset),
            LatLngPoint(midLat - latOffset, midLng - lngOffset)
        )

        for (via in detourTargets) {
            val detourUrl =
                "https://router.project-osrm.org/route/v1/$profile/" +
                    "$startLng,$startLat;${via.lng},${via.lat};$endLng,$endLat?overview=full&geometries=geojson"
            val detourPts = fetchViaUrl(detourUrl)
            if (detourPts.size >= 2 && averageMinDistanceMeters(detourPts, outboundPts) > 20.0) {
                Log.d(TAG, "Built detour return route via $via with ${detourPts.size} points")
                return detourPts
            }
        }

        // 3. 最後退回原本單一路線
        return candidateRoutes.firstOrNull()
            ?: fetchRoutePoints(startLat, startLng, endLat, endLng, profile, alternatives = false)
    }

    private fun fetchViaUrl(urlStr: String): List<LatLngPoint> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", "MockWalker/2.6 (Android; contact@example.com)")
            connectTimeout = 8000
            readTimeout = 8000
        }
        return try {
            val response = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val json = JSONObject(response)
            val coords = json.optJSONArray("routes")
                ?.optJSONObject(0)
                ?.optJSONObject("geometry")
                ?.optJSONArray("coordinates") ?: return emptyList()

            val points = ArrayList<LatLngPoint>(coords.length())
            for (i in 0 until coords.length()) {
                val pair = coords.getJSONArray(i)
                points.add(LatLngPoint(pair.getDouble(1), pair.getDouble(0)))
            }
            points
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn.disconnect()
        }
    }

    private fun averageMinDistanceMeters(
        routeA: List<LatLngPoint>,
        routeB: List<LatLngPoint>
    ): Double {
        if (routeA.isEmpty() || routeB.isEmpty()) return 0.0
        val sampled = if (routeA.size > 40) {
            val step = routeA.size / 40
            routeA.filterIndexed { idx, _ -> idx % step == 0 }
        } else {
            routeA
        }
        var sum = 0.0
        for (p in sampled) {
            var minDist = Double.MAX_VALUE
            for (q in routeB) {
                val d = RouteWalker.haversineMeters(p, q)
                if (d < minDist) minDist = d
            }
            sum += minDist
        }
        return sum / sampled.size
    }
}