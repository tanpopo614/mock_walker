package com.example.mockwalker

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object RoadRouteFetcher {

    fun fetchRoutePoints(
        startLat: Double,
        startLng: Double,
        endLat: Double,
        endLng: Double,
        profile: String = "foot"
    ): List<LatLngPoint> {
        val urlStr =
            "https://router.project-osrm.org/route/v1/$profile/" +
                "$startLng,$startLat;$endLng,$endLat?overview=full&geometries=geojson"

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", "MockWalker/1.4 (Android; contact@example.com)")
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
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn.disconnect()
        }
    }
}
