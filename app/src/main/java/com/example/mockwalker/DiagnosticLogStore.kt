package com.example.mockwalker

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagnosticLogStore {
    private const val PREFS_NAME = "mock_walker_diagnostics"
    private const val KEY_EVENTS = "events"
    private const val MAX_EVENTS = 120

    @Synchronized
    fun append(context: Context, event: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val safeEvent = event.replace('\n', ' ').replace('\r', ' ').take(MAX_EVENT_LENGTH)
        val previousEvents = prefs.getString(KEY_EVENTS, "").orEmpty()
            .lineSequence()
            .filter { it.isNotBlank() }
            .toList()
            .takeLast(MAX_EVENTS - 1)

        prefs.edit()
            .putString(KEY_EVENTS, (previousEvents + "$timestamp $safeEvent").joinToString("\n"))
            .apply()
    }

    fun read(context: Context): String =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_EVENTS, "")
            .orEmpty()

    private const val MAX_EVENT_LENGTH = 500
}
