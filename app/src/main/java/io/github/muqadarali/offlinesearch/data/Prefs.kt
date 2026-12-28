package io.github.muqadarali.offlinesearch.data

import android.content.Context

/** Tiny SharedPreferences wrapper: user toggles + onboarding flags only. */
class Prefs(ctx: Context, name: String = "offlinesearch") {
    private val sp = ctx.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    /** Bulk text extraction on battery. Off by default (battery friendly). */
    var ocrOnBattery: Boolean
        get() = sp.getBoolean("ocr_on_battery", false)
        set(v) = sp.edit().putBoolean("ocr_on_battery", v).apply()

    var onboarded: Boolean
        get() = sp.getBoolean("onboarded", false)
        set(v) = sp.edit().putBoolean("onboarded", v).apply()

    /** ARGB highlight colour for image/PDF matches. Default: yellow. */
    var highlightColor: Int
        get() = sp.getInt("highlight_color", HighlightPalette.DEFAULT)
        set(v) = sp.edit().putInt("highlight_color", v).apply()
}
