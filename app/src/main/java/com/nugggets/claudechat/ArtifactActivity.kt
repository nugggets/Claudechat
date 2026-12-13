package com.nugggets.claudechat

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Передача HTML/SVG между экранами (Intent не вмещает большие страницы). */
object ArtHolder {
    @Volatile var html: String = ""
    @Volatile var rawCode: String = ""
    @Volatile var title: String = "Предпросмотр"
    @Volatile var fileName: String = "artifact.html"
}

/**
 * Встроенный просмотрщик HTML/SVG-артефактов:
 * прогресс-бар загрузки, переключатель фона (светлый/тёмный), перезагрузка, сохранение, копирование и JS-консоль.
 */
class ArtifactActivity : Activity() {
    private var web: WebView? = null
    private lateinit var consoleBtn: TextView
    private lateinit var progressTrack: FrameLayout
    private lateinit var progressBar: View
    private lateinit var bgToggleBtn: ImageView
    private var darkCanvas = false
    private val jsLogs = ArrayList<String>()
    private var jsErrorCount = 0

    private fun updateConsoleBtn() {
        if (jsErrorCount > 0) {
            consoleBtn.text = "⚠ $jsErrorCount"
            consoleBtn.setTextColor(Pal.err)
            consoleBtn.background = withRipple(roundedStroke(0x22FF6B6B, Pal.err, dp(1), dp(10).toFloat()))
        } else if (jsLogs.isNotEmpty()) {
            consoleBtn.text = ">_ ${jsLogs.size}"
            consoleBtn.setTextColor(Pal.text)
            consoleBtn.background = withRipple(roundedStroke(Pal.surface, Pal.border, dp(1), dp(10).toFloat()))
        } else {
            consoleBtn.text = ">_"
            consoleBtn.setTextColor(Pal.sub)
            consoleBtn.background = withRipple(rounded(0x00000000, dp(10).toFloat()))
        }
    }

    private fun updateProgress(pct: Int) {
        if (pct >= 100) {
            progressBar.animate().alpha(0f).setDuration(220L).withEndAction {
                progressTrack.visibility = View.INVISIBLE
                progressBar.alpha = 1f
            }.start()
        } else {
            progressTrack.visibility = View.VISIBLE
            progressBar.alpha = 1f
            val totalW = progressTrack.width
            if (totalW > 0) {
                val lp = progressBar.layoutParams
                lp.width = maxOf(dp(12), (totalW * pct.coerceIn(5, 100)) / 100)
                progressBar.layoutParams = lp
            }
        }
    }

    private fun showConsoleDialog() {
        val content = if (jsLogs.isEmpty()) {
            "Консоль пуста — ошибок и сообщений JavaScript не зафиксировано."
        } else {
            jsLogs.joinToString("\n")
        }
        val sv = ScrollView(this)
        val tv = label(content, 11.5f, Pal.text, false)
        tv.typeface = Typeface.MONOSPACE
        tv.setPadding(dp(16), dp(12), dp(16), dp(12))
        tv.setTextIsSelectable(true)
        sv.addView(tv)
        dlg()
            .setTitle("JS Консоль (ошибок: $jsErrorCount)")
            .setView(sv)
            .setPositiveButton("Скопировать для ИИ") { _, _ -> ExportHelper.copy(this, content) }
            .setNeutralButton("Очистить") { _, _ ->
                jsLogs.clear()
                jsErrorCount = 0
                updateConsoleBtn()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun loadArtifact() {
        jsLogs.clear()
        jsErrorCount = 0
        updateConsoleBtn()
        updateProgress(15)
        web?.loadDataWithBaseURL("https://localhost/", ArtHolder.html, "text/html", "utf-8", null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.crumb("Artifact", "Открыт предпросмотр: ${ArtHolder.title}")
        Pal.load(this)
        styleWindow()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Pal.bg)

        val title = ArtHolder.title.ifBlank { "Предпросмотр" }
        val bar = topBar(title, "←") { finishSmooth() }

        consoleBtn = label(">_", 12.5f, Pal.sub, true)
        consoleBtn.gravity = Gravity.CENTER
        consoleBtn.setPadding(dp(9), dp(6), dp(9), dp(6))
        Anim.bindPress(consoleBtn)
        consoleBtn.setOnClickListener { showConsoleDialog() }
        val clp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        clp.rightMargin = dp(2)
        bar.addView(consoleBtn, clp)

        val ilp = { LinearLayout.LayoutParams(dp(40), dp(40)) }
        bgToggleBtn = iconBtn(IconId.SUN, iconDp = 19, tint = Pal.sub, padH = 9, padV = 9) {
            darkCanvas = !darkCanvas
            val canvasBg = if (darkCanvas) 0xFF161614.toInt() else 0xFFFFFFFF.toInt()
            web?.setBackgroundColor(canvasBg)
            bgToggleBtn.setImageDrawable(VectorIcon(IconId.SUN, if (darkCanvas) Pal.user else Pal.sub))
            ExportHelper.toast(this, if (darkCanvas) "Тёмный фон холста" else "Светлый фон холста")
        }
        bar.addView(bgToggleBtn, ilp())
        bar.addView(iconBtn(IconId.RELOAD, iconDp = 19, tint = Pal.text, padH = 9, padV = 9) { loadArtifact() }, ilp())
        bar.addView(iconBtn(IconId.SAVE, iconDp = 19, tint = Pal.text, padH = 9, padV = 9) {
            val code = ArtHolder.rawCode.ifEmpty { ArtHolder.html }
            val name = ArtHolder.fileName.ifBlank { "artifact-${System.currentTimeMillis() / 1000 % 100000}.html" }
            ExportHelper.saveTextToDownloads(this, name, code)
        }, ilp())
        bar.addView(iconBtn(IconId.COPY, iconDp = 19, tint = Pal.text, padH = 9, padV = 9) {
            ExportHelper.copy(this, ArtHolder.rawCode.ifEmpty { ArtHolder.html })
        }, ilp())

        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Тонкий анимированный индикатор загрузки
        progressTrack = FrameLayout(this)
        progressTrack.setBackgroundColor(Pal.border)
        progressBar = View(this)
        progressBar.setBackgroundColor(Pal.user)
        progressTrack.addView(progressBar, FrameLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(progressTrack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)))

        val w = WebView(this)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        w.webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                val msg = "[NET ERROR] ${request?.url}: ${error?.description}"
                jsLogs.add(msg)
                jsErrorCount++
                runOnUiThread { updateConsoleBtn() }
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                runOnUiThread { updateProgress(newProgress) }
            }
            override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                if (cm != null) {
                    val lvl = cm.messageLevel().name
                    val entry = "[$lvl L${cm.lineNumber()}] ${cm.message()}"
                    if (jsLogs.size >= 150) jsLogs.removeAt(0)
                    jsLogs.add(entry)
                    if (cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) jsErrorCount++
                    runOnUiThread { updateConsoleBtn() }
                }
                return true
            }
        }
        w.setBackgroundColor(0xFFFFFFFF.toInt())
        root.addView(w, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        web = w
        loadArtifact()
    }

    override fun onResume() {
        super.onResume()
        UiWatchdog.onForeground()
    }

    override fun onPause() {
        UiWatchdog.onBackground()
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val w = web
        if (w != null && w.canGoBack()) {
            w.goBack()
        } else {
            finishSmooth()
        }
    }

    override fun onDestroy() {
        val w = web
        web = null
        if (w != null) {
            try {
                (w.parent as? ViewGroup)?.removeView(w)
                w.stopLoading()
                w.loadUrl("about:blank")
                w.destroy()
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }
}
