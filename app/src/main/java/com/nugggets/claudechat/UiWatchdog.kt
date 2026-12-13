package com.nugggets.claudechat

import android.os.Debug
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class FreezeRecord(
    val id: Int,
    val tsMs: Long,
    val durationMs: Long,
    val topFrame: String,
    val stackTrace: String
) {
    fun formatShort(): String {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(tsMs))
        return "#$id [$t] ⚠ Фриз UI ${durationMs} мс — $topFrame"
    }

    fun formatDetail(): String {
        val t = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(tsMs))
        return "Фриз главного потока #$id\n" +
            "Время: $t\n" +
            "Длительность: ${durationMs} мс\n" +
            "Точка зависания: $topFrame\n\n" +
            "--- СТЕК ГЛАВНОГО ПОТОКА ---\n$stackTrace"
    }
}

/**
 * Лёгкий детектор фризов главного потока (UI Watchdog).
 * Работает только когда приложение открыто на экране (0% нагрузки в фоне).
 * Если главный поток не отвечает дольше 1.2 с — фиксирует стектрейс и длительность фриза.
 */
object UiWatchdog {
    private const val PING_INTERVAL_MS = 2200L
    private const val FREEZE_THRESHOLD_MS = 1200L
    private const val MAX_RECORDS = 15

    private val mainHandler = Handler(Looper.getMainLooper())
    private val fgCounter = AtomicInteger(0)
    private val records = ArrayList<FreezeRecord>()
    private var nextId = 1

    @Volatile private var workerThread: Thread? = null
    @Volatile private var running = false

    fun onForeground() {
        val cnt = fgCounter.incrementAndGet()
        if (cnt == 1) startLoop()
    }

    fun onBackground() {
        val cnt = fgCounter.decrementAndGet()
        if (cnt <= 0) {
            fgCounter.set(0)
            stopLoop()
        }
    }

    @Synchronized
    private fun startLoop() {
        if (running) return
        running = true
        val t = Thread({
            loop()
        }, "ClaudeChat-Watchdog").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
        workerThread = t
        t.start()
    }

    @Synchronized
    private fun stopLoop() {
        running = false
        workerThread?.interrupt()
        workerThread = null
    }

    private fun loop() {
        while (running && fgCounter.get() > 0) {
            try {
                Thread.sleep(PING_INTERVAL_MS)
            } catch (_: InterruptedException) {
                if (!running || fgCounter.get() <= 0) break
            }
            if (!running || fgCounter.get() <= 0) break
            if (Debug.isDebuggerConnected()) continue

            val t0 = System.currentTimeMillis()
            val latch = CountDownLatch(1)
            val posted = mainHandler.post { latch.countDown() }
            if (!posted) continue

            val ok = try {
                latch.await(FREEZE_THRESHOLD_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            }

            if (!ok && running && fgCounter.get() > 0 && !Debug.isDebuggerConnected()) {
                val mainThread = Looper.getMainLooper().thread
                val traceArr = mainThread.stackTrace
                val appFrame = traceArr.firstOrNull { it.className.startsWith("com.nugggets.claudechat") }
                val topElem = appFrame ?: traceArr.firstOrNull()
                val topFrame = if (topElem != null) {
                    "${topElem.className.substringAfterLast('.')}.${topElem.methodName}:${topElem.lineNumber}"
                } else {
                    "unknown"
                }
                val stackStr = traceArr.take(22).joinToString("\n") { "  at $it" }

                // Дожидаемся выхода из фриза (до 6 с), чтобы замерить реальную длительность
                try {
                    latch.await(6000L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                }
                val dur = (System.currentTimeMillis() - t0).coerceAtLeast(FREEZE_THRESHOLD_MS)
                recordFreeze(t0, dur, topFrame, stackStr)
            }
        }
    }

    @Synchronized
    private fun recordFreeze(tsMs: Long, durationMs: Long, topFrame: String, stackTrace: String) {
        val rec = FreezeRecord(
            id = nextId++,
            tsMs = tsMs,
            durationMs = durationMs,
            topFrame = topFrame,
            stackTrace = stackTrace
        )
        records.add(rec)
        if (records.size > MAX_RECORDS) records.removeAt(0)
        Diag.warn("WATCHDOG", "Фриз UI ${durationMs} мс в $topFrame")
    }

    @Synchronized
    fun snapshot(): List<FreezeRecord> = records.asReversed().toList()

    @Synchronized
    fun count(): Int = records.size

    @Synchronized
    fun maxFreezeMs(): Long = records.maxOfOrNull { it.durationMs } ?: 0L

    @Synchronized
    fun summary(): String {
        if (records.isEmpty()) return "0 (интерфейс плавный ✅)"
        return "${records.size} (макс. ${maxFreezeMs()} мс ⚠)"
    }

    @Synchronized
    fun clear() {
        records.clear()
    }
}
