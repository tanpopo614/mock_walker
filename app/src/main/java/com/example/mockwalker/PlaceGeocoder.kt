package com.example.mockwalker

import android.util.Log
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object PlaceGeocoder {

    private const val TAG = "PlaceGeocoder"

    fun searchFirstPoint(query: String): LatLngPoint? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null

        // 1. Plus Code（完整碼或短碼 + 地區）
        val plusPoint = PlusCodeDecoder.decode(trimmed)
        if (plusPoint != null) {
            return plusPoint
        }

        // 2. 一般地名／地點搜尋
        return searchNominatimWithFallback(trimmed)
    }

    /**
     * 專門用來查短碼 Plus Code 後方的參考地區（例如 "Hounslow, 英國"）
     */
    fun searchReferencePoint(locality: String): LatLngPoint? {
        val trimmed = locality.trim()
        if (trimmed.isEmpty()) return null
        return searchNominatimWithFallback(trimmed)
    }

    fun searchNominatimWithFallback(query: String): LatLngPoint? {
        val candidates = buildQueryCandidates(query)
        for (candidate in candidates) {
            val pt = searchNominatimOnly(candidate, acceptLanguage = "en,zh-TW;q=0.8,zh;q=0.7")
            if (pt != null) {
                Log.d(TAG, "Nominatim hit '$candidate' -> $pt")
                return pt
            }
        }
        Log.w(TAG, "Nominatim miss all candidates for '$query'")
        return null
    }

    private fun buildQueryCandidates(raw: String): List<String> {
        val list = mutableListOf<String>()
        val trimmed = raw.trim()
        if (trimmed.isNotEmpty()) list.add(trimmed)

        val normalized = trimmed
            .replace("，", ",")
            .replace("英國", "UK")
            .replace("日本", "Japan")
            .replace("台灣", "Taiwan")
            .replace("臺灣", "Taiwan")
            .trim()
        if (normalized.isNotEmpty() && normalized !in list) {
            list.add(normalized)
        }

        val primaryPlace = normalized.split(",").firstOrNull()?.trim().orEmpty()
        if (primaryPlace.isNotEmpty() && primaryPlace !in list) {
            list.add(primaryPlace)
        }
        return list
    }

    fun searchNominatimOnly(
        query: String,
        acceptLanguage: String = "en,zh-TW;q=0.8,zh;q=0.7"
    ): LatLngPoint? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null

        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val urlStr = "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=1"

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", "MockWalker/2.5 (Android; contact@example.com)")
            setRequestProperty("Accept-Language", acceptLanguage)
            connectTimeout = 8000
            readTimeout = 8000
        }

        return try {
            if (conn.responseCode !in 200..299) {
                Log.w(TAG, "Nominatim HTTP ${conn.responseCode} for '$trimmed'")
                return null
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONArray(body)
            if (arr.length() == 0) return null

            val first = arr.getJSONObject(0)
            val lat = first.optString("lat").toDoubleOrNull() ?: return null
            val lon = first.optString("lon").toDoubleOrNull() ?: return null
            LatLngPoint(lat, lon)
        } catch (e: Exception) {
            Log.e(TAG, "Nominatim error for '$trimmed': ${e.message}", e)
            null
        } finally {
            conn.disconnect()
        }
    }
}