/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The app's language: "" follows the phone, otherwise "sv" or "en".
 * Android 13+ keeps it as the per-app language (also shown in the phone's settings);
 * older versions keep it in the app's preferences and wrap each activity's context.
 */
object Lang {
    private fun prefs(c: Context) = c.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)

    fun current(c: Context): String {
        if (Build.VERSION.SDK_INT >= 33) {
            val l = c.getSystemService(LocaleManager::class.java).applicationLocales
            return if (l.isEmpty) "" else l[0].language
        }
        return prefs(c).getString("lang", "") ?: ""
    }

    fun set(a: Activity, code: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            // Android re-creates the activities with the new language by itself.
            a.getSystemService(LocaleManager::class.java).applicationLocales =
                if (code.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(code)
        } else {
            prefs(a).edit().putString("lang", code).commit()
            a.recreate()
        }
    }

    /** For attachBaseContext on Android 12 and older. */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val code = prefs(base).getString("lang", "") ?: ""
        if (code.isEmpty()) return base
        val loc = Locale(code)
        Locale.setDefault(loc)
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(loc)
        return base.createConfigurationContext(cfg)
    }

    /** The language the UI is shown in right now. */
    fun shown(c: Context): String = c.resources.configuration.locales[0].language
}
