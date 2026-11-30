/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import se.jonsolberg.sideb.ui.Pal
import se.jonsolberg.sideb.ui.dpi
import java.util.Locale

/** The manual, bundled as HTML in the app (English or Swedish, following the phone). */
class ManualActivity : Activity() {
    private lateinit var web: WebView
    private var lang = "en"

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Lang.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE)
        val mode = prefs.getString("theme", "auto")
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = mode == "dark" || (mode != "light" && night)
        Pal.apply(dark)
        setTheme(if (dark) R.style.Theme_SideB else R.style.Theme_SideB_Light)
        super.onCreate(savedInstanceState)
        lang = savedInstanceState?.getString("lang") ?: if (Lang.shown(this) == "sv") "sv" else "en"

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Pal.BG)
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dpi(4f), 0, dpi(12f), 0)
        val back = ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(Pal.TEXT)
            setBackgroundResource(android.R.drawable.list_selector_background)
            contentDescription = getString(R.string.close)
            setOnClickListener { finish() }
        }
        bar.addView(back, LinearLayout.LayoutParams(dpi(48f), dpi(48f)))
        bar.addView(TextView(this).apply {
            text = getString(R.string.manual_title)
            setTextColor(Pal.TEXT); textSize = 17f; typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(52f)))

        web = WebView(this)
        web.isVerticalScrollBarEnabled = false; web.isHorizontalScrollBarEnabled = false
        web.setBackgroundColor(Pal.BG)
        web.settings.javaScriptEnabled = false
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                when {
                    url.scheme == "lang" -> { lang = url.schemeSpecificPart; load(); }
                    url.scheme == "http" || url.scheme == "https" ->
                        try { startActivity(Intent(Intent.ACTION_VIEW, url)) } catch (_: Exception) { }
                    else -> return false
                }
                return true
            }
        }
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        if (!dark) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= 30) {
                val f = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(f, f)
            } else window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("lang", lang)
    }

    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    private fun load() {
        val html = assets.open("manual-$lang.html").bufferedReader().use { it.readText() }
        val css = ":root{--bg:${hex(Pal.BG)};--panel:${hex(Pal.PANEL)};--line:${hex(Pal.LINE)};--text:${hex(Pal.TEXT)};" +
            "--dim:${hex(Pal.DIM)};--accent:${hex(Pal.ACCENT)};--rec:${hex(Pal.REC)};--lcd:${hex(Pal.LCD)};--lcdtext:${hex(Pal.LCD_TEXT)}}"
        val page = html.replace("/*THEME*/", css).replace("{VERSION}", BuildConfig.VERSION_NAME)
        web.loadDataWithBaseURL("file:///android_asset/", page, "text/html", "utf-8", null)
        web.scrollTo(0, 0)
    }

    @Suppress("unused")
    private fun open(url: String) = startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}
