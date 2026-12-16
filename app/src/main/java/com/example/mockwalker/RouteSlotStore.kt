package com.example.mockwalker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class RouteSlot(
    val slot: Int, // 1..5
    val title: String,
    val startRaw: String,
    val startLat: Double?,
    val startLng: Double?,
    val endRaw: String,
    val endLat: Double?,
    val endLng: Double?
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("slot", slot)
        put("title", title)
        put("startRaw", startRaw)
        put("startLat", startLat ?: JSONObject.NULL)
        put("startLng", startLng ?: JSONObject.NULL)
        put("endRaw", endRaw)
        put("endLat", endLat ?: JSONObject.NULL)
        put("endLng", endLng ?: JSONObject.NULL)
    }

    companion object {
        fun defaultSlot(slot: Int): RouteSlot = RouteSlot(
            slot = slot,
            title = "路線 $slot",
            startRaw = "",
            startLat = null,
            startLng = null,
            endRaw = "",
            endLat = null,
            endLng = null
        )

        fun fromJson(obj: JSONObject, fallbackSlot: Int): RouteSlot {
            val sLat = if (obj.isNull("startLat")) null else obj.optDouble("startLat")
            val sLng = if (obj.isNull("startLng")) null else obj.optDouble("startLng")
            val eLat = if (obj.isNull("endLat")) null else obj.optDouble("endLat")
            val eLng = if (obj.isNull("endLng")) null else obj.optDouble("endLng")
            return RouteSlot(
                slot = obj.optInt("slot", fallbackSlot).coerceIn(1, 5),
                title = obj.optString("title", "路線 $fallbackSlot").ifBlank { "路線 $fallbackSlot" },
                startRaw = obj.optString("startRaw", ""),
                startLat = sLat?.takeIf { !it.isNaN() },
                startLng = sLng?.takeIf { !it.isNaN() },
                endRaw = obj.optString("endRaw", ""),
                endLat = eLat?.takeIf { !it.isNaN() },
                endLng = eLng?.takeIf { !it.isNaN() }
            )
        }
    }
}

class RouteSlotStore(context: Context) {
    private val prefs = context.getSharedPreferences("mock_walker_route_slots", Context.MODE_PRIVATE)

    fun loadSlots(): List<RouteSlot> {
        val raw = prefs.getString(KEY_SLOTS, null)
            ?: return defaultSlots().also { saveSlots(it) }

        return try {
            val arr = JSONArray(raw)
            val bySlot = mutableMapOf<Int, RouteSlot>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val num = item.optInt("slot", i + 1).coerceIn(1, 5)
                bySlot[num] = RouteSlot.fromJson(item, num)
            }
            (1..5).map { idx -> bySlot[idx] ?: RouteSlot.defaultSlot(idx) }
        } catch (_: Exception) {
            defaultSlots()
        }
    }

    fun saveSlots(slots: List<RouteSlot>) {
        val normalized = (1..5).map { idx ->
            slots.find { it.slot == idx } ?: RouteSlot.defaultSlot(idx)
        }
        val arr = JSONArray().apply {
            normalized.forEach { put(it.toJson()) }
        }
        prefs.edit().putString(KEY_SLOTS, arr.toString()).apply()
    }

    fun overwriteSlot(
        slotIndex: Int,
        title: String,
        startRaw: String,
        startLat: Double?,
        startLng: Double?,
        endRaw: String,
        endLat: Double?,
        endLng: Double?
    ): List<RouteSlot> {
        val target = slotIndex.coerceIn(1, 5)
        val updated = loadSlots().map { item ->
            if (item.slot == target) {
                RouteSlot(
                    slot = target,
                    title = title.trim().ifEmpty { "路線 $target" },
                    startRaw = startRaw,
                    startLat = startLat,
                    startLng = startLng,
                    endRaw = endRaw,
                    endLat = endLat,
                    endLng = endLng
                )
            } else {
                item
            }
        }
        saveSlots(updated)
        return updated
    }

    fun renameSlot(slotIndex: Int, newTitle: String): List<RouteSlot> {
        val target = slotIndex.coerceIn(1, 5)
        val updated = loadSlots().map { item ->
            if (item.slot == target) {
                item.copy(title = newTitle.trim().ifEmpty { "路線 $target" })
            } else {
                item
            }
        }
        saveSlots(updated)
        return updated
    }

    private fun defaultSlots(): List<RouteSlot> = (1..5).map { RouteSlot.defaultSlot(it) }

    companion object {
        private const val KEY_SLOTS = "route_slots_v1"
    }
}