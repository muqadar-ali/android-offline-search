package io.github.muqadarali.offlinesearch.index

import android.content.Context
import android.os.PowerManager

/** Battery/thermal guard used before bulk extraction. */
object Thermal {

    /** true when the OS reports meaningful thermal pressure — stop bulk work. */
    fun problem(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
    }
}
