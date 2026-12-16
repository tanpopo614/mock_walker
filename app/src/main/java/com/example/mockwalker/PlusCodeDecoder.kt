package com.example.mockwalker

import android.util.Log
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

object PlusCodeDecoder {

    private const val TAG = "PlusCodeDecoder"
    private const val CODE_ALPHABET = "23456789CFGHJMPQRVWX"
    private const val SEPARATOR = '+'
    private const val SEPARATOR_POSITION = 8
    private const val PADDING_CHARACTER = '0'
    private const val ENCODING_BASE = 20
    private const val LATITUDE_MAX = 90.0
    private const val LONGITUDE_MAX = 180.0
    private const val MAX_DIGIT_COUNT = 15
    private const val PAIR_CODE_LENGTH = 10
    private const val GRID_ROWS = 5
    private const val GRID_COLUMNS = 4

    private val PAIR_RESOLUTIONS = doubleArrayOf(20.0, 1.0, 0.05, 0.0025, 0.000125)

    // 僅在完全沒有帶地名、且未傳入外部參考點時使用的預設座標
    private const val DEFAULT_REF_LAT = 25.0020
    private const val DEFAULT_REF_LNG = 121.5160

    fun decode(input: String, refLat: Double = DEFAULT_REF_LAT, refLng: Double = DEFAULT_REF_LNG): LatLngPoint? {
        val raw = input.trim()
        if (raw.isEmpty() || !raw.contains(SEPARATOR)) return null

        val tokens = raw.split(Regex("\\s+"), limit = 2)
        val candidateCode = tokens[0].trimEnd(',').uppercase(Locale.US)
        val localityPart = if (tokens.size > 1) tokens[1].trim() else ""

        if (isFullCode(candidateCode)) {
            val pt = decodeFull(candidateCode)
            Log.d(TAG, "decode full '$candidateCode' ->$pt")
            return pt
        }

        if (isShortCode(candidateCode)) {
            var rLat = refLat
            var rLng = refLng
            if (localityPart.isNotEmpty()) {
                val locPt = PlaceGeocoder.searchReferencePoint(localityPart)
                if (locPt != null) {
                    rLat = locPt.lat
                    rLng = locPt.lng
                    Log.d(TAG, "shortCode '$candidateCode' locality '$localityPart' -> ref=($rLat,$rLng)")
                } else {
                    Log.w(TAG, "shortCode '$candidateCode' failed to resolve locality '$localityPart'; aborting fallback")
                    return null
                }
            }
            val recovered = recoverNearest(candidateCode, rLat, rLng) ?: return null
            val pt = decodeFull(recovered)
            Log.d(TAG, "shortCode '$candidateCode' recovered='$recovered' ->$pt")
            return pt
        }

        return null
    }

    fun isValidCodeSyntax(code: String): Boolean {
        val sepIdx = code.indexOf(SEPARATOR)
        if (sepIdx == -1 || sepIdx != code.lastIndexOf(SEPARATOR)) return false
        if (sepIdx > SEPARATOR_POSITION || sepIdx % 2 != 0) return false
        if (code.length == 1) return false

        val padIdx = code.indexOf(PADDING_CHARACTER)
        if (padIdx != -1) {
            if (sepIdx < SEPARATOR_POSITION) return false
            if (padIdx == 0 || padIdx % 2 != 0) return false
            if (code.length > sepIdx + 1) return false
            for (i in padIdx until sepIdx) {
                if (code[i] != PADDING_CHARACTER) return false
            }
        }

        if (code.length - sepIdx - 1 == 1) return false

        for (ch in code) {
            if (ch == SEPARATOR || ch == PADDING_CHARACTER) continue
            if (CODE_ALPHABET.indexOf(ch) == -1) return false
        }
        return true
    }

    fun isFullCode(code: String): Boolean {
        if (!isValidCodeSyntax(code)) return false
        val sepIdx = code.indexOf(SEPARATOR)
        if (sepIdx < SEPARATOR_POSITION) return false

        val firstLatVal = CODE_ALPHABET.indexOf(code[0]) * ENCODING_BASE
        if (firstLatVal >= LATITUDE_MAX * 2) return false

        if (code.length > 1) {
            val firstLngVal = CODE_ALPHABET.indexOf(code[1]) * ENCODING_BASE
            if (firstLngVal >= LONGITUDE_MAX * 2) return false
        }
        return true
    }

    fun isShortCode(code: String): Boolean {
        if (!isValidCodeSyntax(code)) return false
        val sepIdx = code.indexOf(SEPARATOR)
        return sepIdx in 2..SEPARATOR_POSITION && sepIdx % 2 == 0 && !isFullCode(code)
    }

    private fun decodeFull(fullCode: String): LatLngPoint? {
        if (!isFullCode(fullCode)) return null
        val clean = fullCode.replace("+", "").replace("0", "")
        if (clean.length < 2) return null

        var normalLat = -LATITUDE_MAX
        var normalLng = -LONGITUDE_MAX
        var latPlaceVal = 400.0
        var lngPlaceVal = 400.0

        val pairLen = min(clean.length, PAIR_CODE_LENGTH)
        var i = 0
        while (i < pairLen) {
            latPlaceVal /= ENCODING_BASE
            lngPlaceVal /= ENCODING_BASE
            val latDigit = CODE_ALPHABET.indexOf(clean[i])
            val lngDigit = CODE_ALPHABET.indexOf(clean[i + 1])
            if (latDigit < 0 || lngDigit < 0) return null
            normalLat += latDigit * latPlaceVal
            normalLng += lngDigit * lngPlaceVal
            i += 2
        }

        var latPrecision = latPlaceVal
        var lngPrecision = lngPlaceVal

        if (clean.length > PAIR_CODE_LENGTH) {
            val gridLen = min(clean.length, MAX_DIGIT_COUNT)
            for (j in PAIR_CODE_LENGTH until gridLen) {
                val digit = CODE_ALPHABET.indexOf(clean[j])
                if (digit < 0) return null
                val row = digit / GRID_COLUMNS
                val col = digit % GRID_COLUMNS
                latPlaceVal /= GRID_ROWS
                lngPlaceVal /= GRID_COLUMNS
                normalLat += row * latPlaceVal
                normalLng += col * lngPlaceVal
            }
            latPrecision = latPlaceVal
            lngPrecision = lngPlaceVal
        }

        val centerLat = min(normalLat + latPrecision / 2.0, LATITUDE_MAX)
        val centerLng = min(normalLng + lngPrecision / 2.0, LONGITUDE_MAX)
        return LatLngPoint(round(centerLat * 1e6) / 1e6, round(centerLng * 1e6) / 1e6)
    }

    fun recoverNearest(shortCode: String, refLat: Double, refLng: Double): String? {
        if (!isShortCode(shortCode)) {
            return if (isFullCode(shortCode)) shortCode else null
        }

        val clampedLat = clipLatitude(refLat)
        val normalizedLng = normalizeLongitude(refLng)

        val sepIdx = shortCode.indexOf(SEPARATOR)
        val paddingLen = SEPARATOR_POSITION - sepIdx
        val resolution = 20.0.pow(2.0 - (paddingLen / 2.0))
        val halfRes = resolution / 2.0

        val refFull = encodePairPrefix(clampedLat, normalizedLng, paddingLen)
        val candidate = refFull + shortCode
        val decoded = decodeFull(candidate) ?: return null

        var lat = decoded.lat
        var lng = decoded.lng

        val latDiff = lat - clampedLat
        if (latDiff > halfRes && lat - resolution > -LATITUDE_MAX) {
            lat -= resolution
        } else if (latDiff < -halfRes && lat + resolution < LATITUDE_MAX) {
            lat += resolution
        }

        val lngDiff = lng - normalizedLng
        if (lngDiff > halfRes) {
            lng -= resolution
        } else if (lngDiff < -halfRes) {
            lng += resolution
        }

        val reEncodedPrefix = encodePairPrefix(lat, lng, paddingLen)
        val fullRecovered = reEncodedPrefix + shortCode
        return if (isFullCode(fullRecovered)) fullRecovered else null
    }

    private fun encodePairPrefix(lat: Double, lng: Double, prefixLen: Int): String {
        var remLat = clipLatitude(lat) + LATITUDE_MAX
        var remLng = normalizeLongitude(lng) + LONGITUDE_MAX
        val sb = StringBuilder(prefixLen)
        val steps = prefixLen / 2
        for (i in 0 until steps) {
            val res = PAIR_RESOLUTIONS[i]
            val latDigit = min(floor(remLat / res).toInt(), ENCODING_BASE - 1)
            val lngDigit = min(floor(remLng / res).toInt(), ENCODING_BASE - 1)
            remLat -= latDigit * res
            remLng -= lngDigit * res
            sb.append(CODE_ALPHABET[latDigit])
            sb.append(CODE_ALPHABET[lngDigit])
        }
        return sb.toString()
    }

    private fun clipLatitude(lat: Double): Double = min(90.0, max(-90.0, lat))

    private fun normalizeLongitude(lng: Double): Double {
        var result = lng
        while (result < -180.0) result += 360.0
        while (result >= 180.0) result -= 360.0
        return result
    }
}