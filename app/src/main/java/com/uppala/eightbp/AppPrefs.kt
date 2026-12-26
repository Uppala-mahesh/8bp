package com.uppala.eightbp

import android.content.Context
import java.util.Locale

/** Persistent calibration quad (four corner fractions in TL,TR,BR,BL order) per orientation. */
object CalibStore {
    private const val PREFS = "8bp_calib"

    fun keyFor(width: Int, height: Int): String =
        if (width > height) "calib_landscape" else "calib_portrait"

    fun load(context: Context, width: Int, height: Int): DoubleArray? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(keyFor(width, height), null) ?: return null
        val parts = raw.split(",")
        if (parts.size != 8) return null
        val out = DoubleArray(8)
        for (i in 0 until 8) {
            out[i] = parts[i].trim().toDoubleOrNull() ?: return null
            if (out[i] < -0.01 || out[i] > 1.01) return null
        }
        return out
    }

    fun save(context: Context, width: Int, height: Int, corners: DoubleArray) {
        val key = keyFor(width, height)
        val text = corners.joinToString(",") { String.format(Locale.US, "%.6f", it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(key, text)
            .apply()
    }

    /** Stores the calibration using an explicit orientation key derived from the calibration image. */
    fun saveByImageSize(context: Context, imgW: Int, imgH: Int, corners: DoubleArray) {
        val key = if (imgW > imgH) "calib_landscape" else "calib_portrait"
        val text = corners.joinToString(",") { String.format(Locale.US, "%.6f", it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(key, text)
            .apply()
    }

    fun clearAll(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun hasCalibration(context: Context): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return p.contains("calib_landscape") || p.contains("calib_portrait")
    }
}
