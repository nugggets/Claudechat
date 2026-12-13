package com.nugggets.claudechat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

/**
 * Ограниченный по памяти кэш миниатюр изображений (LruCache) с асинхронным декодированием.
 * Защищает от OutOfMemoryError и не тормозит главный поток при открытии чатов с фото.
 */
object ThumbCache {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val decodeExec = Executors.newFixedThreadPool(2)

    private val cache: LruCache<String, Bitmap> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxKb / 12).coerceIn(4 * 1024, 24 * 1024)
        object : LruCache<String, Bitmap>(cacheKb) {
            override fun sizeOf(key: String, value: Bitmap): Int = maxOf(1, value.byteCount / 1024)
        }
    }

    fun getCached(fileKey: String): Bitmap? = cache.get(fileKey)

    fun decodeSync(c: Context, fileKey: String, maxSide: Int = 800): Bitmap? {
        cache.get(fileKey)?.let { return it }
        return decodeFile(c.applicationContext, fileKey, maxSide)?.also {
            cache.put(fileKey, it)
        }
    }

    /** Привязывает миниатюру к ImageView: из кэша мгновенно, иначе декодирует в фоне. */
    fun bind(c: Context, a: Att, iv: ImageView, onClick: (Bitmap) -> Unit) {
        val key = a.file
        iv.tag = key
        val cached = cache.get(key)
        if (cached != null) {
            iv.setImageBitmap(cached)
            iv.setOnClickListener { onClick(cached) }
            return
        }
        val app = c.applicationContext
        decodeExec.execute {
            val bmp = decodeFile(app, key, 800) ?: return@execute
            cache.put(key, bmp)
            mainHandler.post {
                if (iv.tag == key) {
                    iv.setImageBitmap(bmp)
                    iv.setOnClickListener { onClick(bmp) }
                }
            }
        }
    }

    fun evict(fileKey: String) {
        cache.remove(fileKey)
    }

    fun clear() {
        cache.evictAll()
    }

    fun stats(): String {
        return "${cache.size()} КБ / ${cache.maxSize()} КБ (объектов: ${cache.snapshot().size})"
    }

    private fun decodeFile(app: Context, fileKey: String, maxSide: Int): Bitmap? {
        return try {
            val f = File(Store.attDir(app), fileKey)
            if (!f.exists()) return null
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) return null
            var sample = 1
            while (o.outWidth / sample > maxSide || o.outHeight / sample > maxSide) sample *= 2
            val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(f.path, o2)
        } catch (_: Exception) {
            null
        }
    }
}
