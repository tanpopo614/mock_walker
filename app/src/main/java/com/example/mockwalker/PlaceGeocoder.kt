package com.example.mockwalker

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object PlaceGeocoder {

    fun searchFirstPoint(query: String): LatLngPoint? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null

        // 1. Try Plus Code (full code offline or short code with optional locality)
        val plusPoint = PlusCodeDecoder.decode(trimmed)
        if (plusPoint != null) {
            return plusPoint
        }

        // 2. Fallback to Nominatim place search
        return searchNominatimOnly(trimmed)
    }

    fun searchNominatimOnly(query: String): LatLngPoint? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null

        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val urlStr = "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=1"

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", "MockWalker/2.5 (Android; contact@example.com)")
            setRequestProperty("Accept-Language", "zh-TW,zh;q=0.9,en;q=0.8")
            connectTimeout = 8000
            readTimeout = 8000
        }

        return try {
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONArray(body)
            if (arr.length() == 0) return null

            val first = arr.getJSONObject(0)
            val lat = first.optString("lat").toDoubleOrNull() ?: return null
            val lon = first.optString("lon").toDoubleOrNull() ?: return null
            LatLngPoint(lat, lon)
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
