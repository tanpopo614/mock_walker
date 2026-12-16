package com.example.mockwalker

import android.util.Log
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

object PlaceGeocoder {

    private const val TAG = "PlaceGeocoder"

    // 常見城市／地區快速離線參考點（避免 Nominatim 限流或中英混寫失敗）
    private val KNOWN_LOCALITIES: List<Pair<String, LatLngPoint>> = listOf(
        "hounslow" to LatLngPoint(51.4680, -0.3610),
        "heathrow" to LatLngPoint(51.4700, -0.4543),
        "london" to LatLngPoint(51.5074, -0.1278),
        "倫敦" to LatLngPoint(51.5074, -0.1278),
        "nagoya" to LatLngPoint(35.1709, 136.8815),
        "名古屋" to LatLngPoint(35.1709, 136.8815),
        "suzuka" to LatLngPoint(34.8823, 136.5844),
        "鈴鹿" to LatLngPoint(34.8823, 136.5844),
        "tokyo" to LatLngPoint(35.6812, 139.7671),
        "東京" to LatLngPoint(35.6812, 139.7671),
        "osaka" to LatLngPoint(34.6937, 135.5023),
        "大阪" to LatLngPoint(34.6937, 135.5023),
        "taipei" to LatLngPoint(25.0330, 121.5654),
        "台北" to LatLngPoint(25.0330, 121.5654),
        "臺北" to LatLngPoint(25.0330, 121.5654)
    )

    fun parseDirectLatLng(raw: String): LatLngPoint? {
        val parts = raw.trim().split(",")
        if (parts.size != 2) return null
        val lat = parts[0].trim().toDoubleOrNull() ?: return null
        val lng = parts[1].trim().toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        return LatLngPoint(lat, lng)
    }

    fun searchFirstPoint(query: String): LatLngPoint? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null

        // 0. 直接輸入 lat,lng 座標
        parseDirectLatLng(trimmed)?.let { return it }

        // 1. Plus Code（完整碼或短碼 + 地區）
        if (trimmed.contains("+")) {
            return PlusCodeDecoder.decode(trimmed)
        }

        // 2. 一般地名／地點搜尋
        return searchNominatimWithFallback(trimmed)
    }

    fun searchReferencePoint(locality: String): LatLngPoint? {
        val trimmed = locality.trim()
        if (trimmed.isEmpty()) return null

        val lower = trimmed.lowercase(Locale.ROOT)
        for ((key, pt) in KNOWN_LOCALITIES) {
            if (lower.contains(key)) {
                Log.d(TAG, "Offline locality match '$trimmed' ->$pt")
                return pt
            }
        }

        return searchNominatimWithFallback(trimmed)
    }

    fun searchNominatimWithFallback(query: String): LatLngPoint? {
        val candidates = buildQueryCandidates(query)
        for (candidate in candidates) {
            val pt = searchNominatimOnly(candidate, acceptLanguage = "en,zh-TW;q=0.8,zh;q=0.7")
            if (pt != null) {
                Log.d(TAG, "Nominatim hit '$candidate' ->$pt")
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
            setRequestProperty("User-Agent", "MockWalker/2.6 (Android; contact@example.com)")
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
            Log.e(TAG, "Nominatim error for '$trimmed':${e.message}", e)
            null
        } finally {
            conn.disconnect()
        }
    }
}