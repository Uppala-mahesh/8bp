package com.uppala.eightbp

import android.content.Context

/** SharedPreferences-backed settings read by the service and overlay. */
object AppSettings {
    const val PREFS = "8bp_settings"

    const val KEY_POWER = "power"
    const val KEY_SIDE_SPIN = "side_spin"
    const val KEY_TOP_SPIN = "top_spin"

    const val SHOW_TABLE = "show_table"
    const val SHOW_DETECTION = "show_detection"
    const val SHOW_GHOST = "show_ghost"
    const val SHOW_CUE_PATH = "show_cue_path"
    const val SHOW_OBJECT_PATHS = "show_object_paths"
    const val SHOW_BOUNCE = "show_bounce"
    const val SHOW_REST = "show_rest"
    const val SHOW_CHAIN = "show_chain"
    const val SHOW_SWEEP = "show_sweep"

    data class Layers(
        val showTable: Boolean,
        val showDetection: Boolean,
        val showGhost: Boolean,
        val showCuePath: Boolean,
        val showObjectPaths: Boolean,
        val showBounce: Boolean,
        val showRest: Boolean,
        val showChain: Boolean,
        val showSweep: Boolean
    )

    fun layers(context: Context): Layers {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Layers(
            showTable = p.getBoolean(SHOW_TABLE, true),
            showDetection = p.getBoolean(SHOW_DETECTION, true),
            showGhost = p.getBoolean(SHOW_GHOST, true),
            showCuePath = p.getBoolean(SHOW_CUE_PATH, true),
            showObjectPaths = p.getBoolean(SHOW_OBJECT_PATHS, true),
            showBounce = p.getBoolean(SHOW_BOUNCE, true),
            showRest = p.getBoolean(SHOW_REST, true),
            showChain = p.getBoolean(SHOW_CHAIN, true),
            showSweep = p.getBoolean(SHOW_SWEEP, true)
        )
    }

    fun power(context: Context): Double =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_POWER, 0.65f).toDouble()

    fun sideSpin(context: Context): Double =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_SIDE_SPIN, 0f).toDouble()

    fun topSpin(context: Context): Double =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_TOP_SPIN, 0f).toDouble()
}
