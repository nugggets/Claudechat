package com.nugggets.claudechat

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.app.Dialog
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

/** Утилиты экспорта, буфера обмена, предпросмотра вложений, сохранения ZIP и показа диагностики. */
object ExportHelper {

    fun toast(c: Context, t: String) {
        Toast.makeText(c, t, Toast.LENGTH_SHORT).show()
    }

    fun toastLong(c: Context, t: String) {
        Toast.makeText(c, t, Toast.LENGTH_LONG).show()
    }

    fun copy(c: Context, text: String) {
        val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ClaudeChat", text))
        toast(c, "Скопировано")
    }

    fun shareText(c: Context, text: String) {
        val i = Intent(Intent.ACTION_SEND)
        i.type = "text/plain"
        i.putExtra(Intent.EXTRA_TEXT, text)
        try {
            c.startActivity(Intent.createChooser(i, "Поделиться"))
        } catch (_: Exception) {
            toast(c, "Не удалось открыть список приложений")
        }
    }

    fun saveBitmapToDownloads(c: Context, bmp: Bitmap, name: String) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                    ?: throw Exception("Не удалось создать файл")
                c.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            } else {
                @Suppress("DEPRECATION")
                val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dlDir.mkdirs()
                FileOutputStream(File(dlDir, name)).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            }
            toastLong(c, "✅ Фото сохранено в Загрузки: $name")
        } catch (e: Exception) {
            Diag.logErr("saveBitmapToDownloads", e)
            toastLong(c, "Не удалось сохранить фото: ${e.message}")
        }
    }

    /** Полноэкранный просмотрщик фото с щипковым зумом, двойным тапом, панорамированием и сохранением. */
    fun showImage(c: Context, b: Bitmap, title: String = "Изображение") {
        val dialog = Dialog(c, android.R.style.Theme_Black_NoTitleBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = FrameLayout(c)
        root.setBackgroundColor(0xF20A0A0A.toInt())

        val zoomView = ZoomImageView(c, b)
        root.addView(zoomView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Верхняя полупрозрачная панель (учитывает topPad для экранов с неработающим верхом)
        val topBar = LinearLayout(c)
        topBar.orientation = LinearLayout.HORIZONTAL
        topBar.gravity = Gravity.CENTER_VERTICAL
        topBar.setBackgroundColor(0x99000000.toInt())
        topBar.setPadding(c.dp(6), c.dp(6) + c.dp(Store.topPad(c)), c.dp(6), c.dp(6))

        val closeBtn = c.iconBtn(IconId.BACK, iconDp = 22, tint = Pal.white, padH = 11, padV = 10) {
            dialog.dismiss()
        }
        topBar.addView(closeBtn, LinearLayout.LayoutParams(c.dp(44), c.dp(44)))

        val tvTitle = c.label(title, 16f, Pal.white, true)
        tvTitle.maxLines = 1
        tvTitle.ellipsize = android.text.TextUtils.TruncateAt.END
        val tlp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        tlp.leftMargin = c.dp(6)
        topBar.addView(tvTitle, tlp)

        val saveBtn = c.iconBtn(IconId.SAVE, iconDp = 20, tint = Pal.white, padH = 11, padV = 10) {
            val fname = "claude-img-${System.currentTimeMillis() / 1000 % 100000}.jpg"
            saveBitmapToDownloads(c, b, fname)
        }
        topBar.addView(saveBtn, LinearLayout.LayoutParams(c.dp(44), c.dp(44)))

        root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        val hint = c.label("Щипок или двойной тап для увеличения", 12f, 0xBBFFFFFF.toInt(), false)
        hint.setPadding(c.dp(14), c.dp(6), c.dp(14), c.dp(6))
        hint.background = rounded(0x77000000, c.dp(14).toFloat())
        val hlp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        hlp.bottomMargin = c.dp(22)
        root.addView(hint, hlp)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(0xF20A0A0A.toInt()))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        dialog.show()
        if (Anim.enabled) {
            root.alpha = 0f
            root.animate().alpha(1f).setDuration(180L).start()
        }
    }

    private class ZoomImageView(context: Context, private val bmp: Bitmap) : ImageView(context) {
        private val mtx = Matrix()
        private val vals = FloatArray(9)
        private var baseScale = 1f
        private var currentScale = 1f
        private var lastX = 0f
        private var lastY = 0f
        private var dragging = false
        private var initialized = false

        private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val factor = d.scaleFactor
                val target = (currentScale * factor).coerceIn(1f, 5f)
                val applied = target / currentScale
                currentScale = target
                mtx.postScale(applied, applied, d.focusX, d.focusY)
                fixBounds()
                imageMatrix = mtx
                return true
            }
        })

        private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (currentScale > 1.15f) {
                    fitCenter()
                } else {
                    val target = 2.6f
                    val applied = target / currentScale
                    currentScale = target
                    mtx.postScale(applied, applied, e.x, e.y)
                    fixBounds()
                    imageMatrix = mtx
                }
                return true
            }
        })

        init {
            scaleType = ScaleType.MATRIX
            setImageBitmap(bmp)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0 && !initialized) {
                initialized = true
                fitCenter()
            }
        }

        private fun fitCenter() {
            val vw = width.toFloat()
            val vh = height.toFloat()
            val bw = bmp.width.toFloat()
            val bh = bmp.height.toFloat()
            if (vw <= 0f || vh <= 0f || bw <= 0f || bh <= 0f) return
            baseScale = minOf(vw / bw, vh / bh)
            currentScale = 1f
            mtx.reset()
            mtx.postScale(baseScale, baseScale)
            val dx = (vw - bw * baseScale) / 2f
            val dy = (vh - bh * baseScale) / 2f
            mtx.postTranslate(dx, dy)
            imageMatrix = mtx
        }

        private fun fixBounds() {
            mtx.getValues(vals)
            val tx = vals[Matrix.MTRANS_X]
            val ty = vals[Matrix.MTRANS_Y]
            val contentW = bmp.width * baseScale * currentScale
            val contentH = bmp.height * baseScale * currentScale
            val vw = width.toFloat()
            val vh = height.toFloat()
            var fixX = 0f
            var fixY = 0f
            if (contentW <= vw) {
                fixX = (vw - contentW) / 2f - tx
            } else {
                if (tx > 0f) fixX = -tx
                else if (tx + contentW < vw) fixX = vw - (tx + contentW)
            }
            if (contentH <= vh) {
                fixY = (vh - contentH) / 2f - ty
            } else {
                if (ty > 0f) fixY = -ty
                else if (ty + contentH < vh) fixY = vh - (ty + contentH)
            }
            if (fixX != 0f || fixY != 0f) mtx.postTranslate(fixX, fixY)
        }

        @Suppress("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(ev)
            tapDetector.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = ev.x
                    lastY = ev.y
                    dragging = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging && !scaleDetector.isInProgress && currentScale > 1.02f) {
                        mtx.postTranslate(ev.x - lastX, ev.y - lastY)
                        fixBounds()
                        imageMatrix = mtx
                        lastX = ev.x
                        lastY = ev.y
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> {
                    dragging = false
                }
            }
            return true
        }
    }

    fun previewAtt(c: Context, a: Att) {
        val f = File(Store.attDir(c), a.file)
        if (!f.exists()) {
            toast(c, "Файл вложения не найден")
            return
        }
        if (a.isImage) {
            val bmp = ThumbCache.decodeSync(c, a.file, 1400)
            if (bmp != null) showImage(c, bmp, a.name)
            return
        }
        if (a.isPdf) {
            toast(c, "PDF-документ (${maxOf(1L, f.length() / 1024)} КБ)")
            return
        }
        val txt = try {
            f.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            "Не удалось прочитать содержимое"
        }
        val sv = ScrollView(c)
        val preview = txt.take(15000) + if (txt.length > 15000) "\n\n…(всего ${txt.length} симв.)" else ""
        val tv = c.label(preview, 12f, Pal.text, false)
        tv.setPadding(c.dp(16), c.dp(12), c.dp(16), c.dp(12))
        tv.setTextIsSelectable(true)
        sv.addView(tv)
        c.dlg()
            .setTitle("${a.name} (${txt.length} симв.)")
            .setView(sv)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f МБ", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> "${bytes / 1024L} КБ"
        else -> "$bytes Б"
    }

    fun showDiagDialog(c: Context, chat: Chat?, pending: List<Att>, note: String) {
        val report = Diag.buildReport(c, chat, pending, note)
        val wrap = android.widget.LinearLayout(c)
        wrap.orientation = android.widget.LinearLayout.VERTICAL

        val actionBar = android.widget.LinearLayout(c)
        actionBar.orientation = android.widget.LinearLayout.HORIZONTAL
        actionBar.setPadding(c.dp(14), c.dp(8), c.dp(14), c.dp(6))

        fun actBtn(text: String, onClick: () -> Unit) {
            val b = c.label(text, 12.5f, Pal.text, true)
            b.setPadding(c.dp(10), c.dp(6), c.dp(10), c.dp(6))
            b.background = withRipple(roundedStroke(Pal.field, Pal.border, c.dp(1), c.dp(8).toFloat()))
            b.setOnClickListener { onClick() }
            val lp = android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.rightMargin = c.dp(8)
            actionBar.addView(b, lp)
        }

        actBtn("💾 В Загрузки") {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            saveTextToDownloads(c, "claudechat-diag-$stamp.txt", report)
        }
        actBtn("↗ Поделиться") { shareText(c, report) }
        wrap.addView(actionBar)

        val sv = ScrollView(c)
        val tv = c.label(report, 11f, Pal.text, false)
        tv.setPadding(c.dp(16), c.dp(8), c.dp(16), c.dp(12))
        tv.setTextIsSelectable(true)
        tv.typeface = Typeface.MONOSPACE
        sv.addView(tv)
        wrap.addView(
            sv,
            android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        c.dlg()
            .setTitle("🐞 Диагностика для ИИ")
            .setView(wrap)
            .setPositiveButton("Скопировать") { _, _ -> copy(c, report) }
            .setNeutralButton("Очистить лог") { _, _ ->
                Diag.clear(c)
                toast(c, "Журнал очищен")
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    fun saveTextToDownloads(c: Context, name: String, text: String) {
        try {
            val mime = when {
                name.endsWith(".html") -> "text/html"
                name.endsWith(".json") -> "application/json"
                name.endsWith(".svg") -> "image/svg+xml"
                else -> "text/plain"
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                    ?: throw Exception("Не удалось создать файл в Загрузках")
                c.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            } else {
                @Suppress("DEPRECATION")
                val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dlDir.mkdirs()
                File(dlDir, name).writeText(text, Charsets.UTF_8)
            }
            toastLong(c, "✅ Сохранено в Загрузки: $name")
        } catch (e: Exception) {
            Diag.logErr("saveTextToDownloads", e)
            toastLong(c, "Не удалось сохранить: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    fun saveZipToDownloads(
        a: Activity,
        chat: Chat,
        zipName: String,
        overrides: Map<String, String>,
        onFallbackPicker: (String, Map<String, String>) -> Unit
    ) {
        val baseZip = Builder.findBaseZipFile(Store.attDir(a), chat)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = a.contentResolver
                try {
                    resolver.delete(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                        arrayOf(zipName)
                    )
                } catch (_: Exception) {
                }
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, zipName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                    ?: throw Exception("Не удалось создать файл в Загрузках")
                var count = 0
                resolver.openOutputStream(uri)?.use { out ->
                    count = Builder.writeMergedZip(baseZip, overrides, out)
                }
                toastLong(a, "✅ Сохранено в Загрузки: $zipName (файлов в архиве: $count)")
                Diag.log("ZIP сохранён в Загрузки: $zipName (файлов: $count, базовый архив: ${baseZip != null})")
            } else {
                @Suppress("DEPRECATION")
                val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dlDir.mkdirs()
                val outFile = File(dlDir, zipName)
                var count = 0
                FileOutputStream(outFile).use { out ->
                    count = Builder.writeMergedZip(baseZip, overrides, out)
                }
                toastLong(a, "✅ Сохранено: ${outFile.absolutePath} (файлов: $count)")
                Diag.log("ZIP сохранён: ${outFile.absolutePath} (файлов: $count)")
            }
        } catch (e: Exception) {
            Diag.logErr("saveZipToDownloads", e)
            onFallbackPicker(zipName, overrides)
        }
    }

    fun showExtractedFilesDialog(
        a: Activity,
        chat: Chat,
        files: Map<String, String>,
        zipName: String,
        onSaveSingleFile: (fileName: String, content: String) -> Unit,
        onSaveZip: (zipName: String, files: Map<String, String>) -> Unit
    ) {
        val names = files.keys.toList()
        val labels = names.map { "$it (${files[it]?.length ?: 0} симв.)" }.toTypedArray()
        a.dlg()
            .setTitle("Файлы в ответе (${names.size})")
            .setItems(labels) { _, which ->
                val path = names[which]
                val content = files[path] ?: ""
                val sv = ScrollView(a)
                val tv = a.label(content, 11f, Pal.text, false)
                tv.typeface = Typeface.MONOSPACE
                tv.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
                tv.setTextIsSelectable(true)
                sv.addView(tv)
                a.dlg()
                    .setTitle(path)
                    .setView(sv)
                    .setPositiveButton("Скопировать код") { _, _ -> copy(a, content) }
                    .setNeutralButton("Сохранить файл") { _, _ ->
                        onSaveSingleFile(path.substringAfterLast('/'), content)
                    }
                    .setNegativeButton("Назад") { _, _ ->
                        showExtractedFilesDialog(a, chat, files, zipName, onSaveSingleFile, onSaveZip)
                    }
                    .show()
            }
            .setPositiveButton("📦 Скачать весь ZIP ($zipName)") { _, _ ->
                onSaveZip(zipName, files)
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /** Сохраняет полный диагностический ZIP-бандл в папку «Загрузки». */
    fun saveDiagBundle(c: Context, chat: Chat?, pending: List<Att>, note: String): Pair<String, Int>? {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        val zipName = "claudechat-diag-$stamp.zip"
        return try {
            var count = 0
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, zipName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                    ?: throw Exception("Не удалось создать файл в Загрузках")
                c.contentResolver.openOutputStream(uri)?.use { out ->
                    count = Diag.writeBundleZip(c, chat, pending, note, out)
                }
            } else {
                @Suppress("DEPRECATION")
                val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dlDir.mkdirs()
                FileOutputStream(File(dlDir, zipName)).use { out ->
                    count = Diag.writeBundleZip(c, chat, pending, note, out)
                }
            }
            Diag.record(DiagLevel.INFO, "DIAG", "ZIP-бандл сохранён в Загрузки: $zipName ($count файлов)")
            zipName to count
        } catch (e: Exception) {
            Diag.logErr("saveDiagBundle", e)
            null
        }
    }

    fun extFor(lang: String): String = when (lang.lowercase()) {
        "html", "htm" -> "html"
        "svg" -> "svg"
        "css" -> "css"
        "js", "javascript" -> "js"
        "ts", "typescript" -> "ts"
        "json" -> "json"
        "csv" -> "csv"
        "md", "markdown" -> "md"
        "py", "python" -> "py"
        "kt", "kotlin" -> "kt"
        "java" -> "java"
        "sh", "bash", "shell" -> "sh"
        "xml" -> "xml"
        "yaml", "yml" -> "yml"
        "sql" -> "sql"
        "c" -> "c"
        "cpp", "c++" -> "cpp"
        "go" -> "go"
        "rs", "rust" -> "rs"
        "php" -> "php"
        "swift" -> "swift"
        else -> "txt"
    }
}
