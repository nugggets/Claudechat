package com.nugggets.claudechat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class CheckStatus(val icon: String, val label: String) {
    PASS("✅", "OK"),
    WARN("⚠", "ВНИМАНИЕ"),
    FAIL("❌", "ОШИБКА"),
    SKIP("⏭", "ПРОПУСК")
}

data class CheckResult(
    val id: String,
    val title: String,
    val status: CheckStatus,
    val detail: String,
    val durationMs: Long
) {
    fun formatLine(): String = "${status.icon} $title (${durationMs} мс): $detail"
}

/**
 * Авто-самопроверка приложения в 1 тап (6 проверок):
 * 1. Android Keystore (AES-256-GCM)
 * 2. Целостность чатов JSON и вложений
 * 3. Права и фоновая работа Android
 * 4. Адрес API, политика Cleartext, DNS и TCP-соединение
 * 5. Авторизация и загрузка /models
 * 6. Живой короткий тест генерации (SSE / JSON)
 */
object SelfCheck {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val resultsLock = Any()
    private var cachedResults: List<CheckResult> = emptyList()

    @Volatile var running: Boolean = false
    @Volatile var lastRunMs: Long = 0L

    fun lastResults(): List<CheckResult> = synchronized(resultsLock) { cachedResults.toList() }

    fun clear() {
        synchronized(resultsLock) {
            cachedResults = emptyList()
            lastRunMs = 0L
        }
    }

    fun formatSummary(): String {
        val list = lastResults()
        if (list.isEmpty()) return "Самопроверка ещё не запускалась"
        val pass = list.count { it.status == CheckStatus.PASS }
        val warn = list.count { it.status == CheckStatus.WARN }
        val fail = list.count { it.status == CheckStatus.FAIL }
        val skip = list.count { it.status == CheckStatus.SKIP }
        val t = if (lastRunMs > 0L) SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(lastRunMs)) else ""
        val parts = mutableListOf("✅ $pass")
        if (warn > 0) parts.add("⚠ $warn")
        if (fail > 0) parts.add("❌ $fail")
        if (skip > 0) parts.add("⏭ $skip")
        return "Итог ($t): ${parts.joinToString(" · ")}"
    }

    fun formatFull(): String {
        val list = lastResults()
        if (list.isEmpty()) return "Самопроверка не выполнялась."
        val sb = StringBuilder()
        sb.append("=== АВТО-САМОПРОВЕРКА CLAUDE CHAT ===\n")
        sb.append(formatSummary()).append("\n\n")
        for (r in list) sb.append(r.formatLine()).append("\n")
        return sb.toString().trimEnd()
    }

    fun runAsync(
        c: Context,
        chat: Chat?,
        onProgress: (step: Int, total: Int, stepTitle: String, done: List<CheckResult>) -> Unit,
        onFinished: (List<CheckResult>) -> Unit
    ) {
        if (running) return
        running = true
        val app = c.applicationContext
        val pr = Store.effectiveProfile(app, chat)
        Diag.record(DiagLevel.INFO, "CHECK", "Запуск авто-самопроверки (профиль: ${pr.name}, ${pr.proto.id})")

        Thread({
            val total = 6
            val out = ArrayList<CheckResult>()

            fun notifyStep(idx: Int, title: String) {
                val snap = out.toList()
                mainHandler.post { onProgress(idx, total, title, snap) }
            }

            fun runStep(idx: Int, title: String, block: () -> CheckResult): CheckResult {
                notifyStep(idx, title)
                val t0 = System.currentTimeMillis()
                val res = try {
                    block()
                } catch (e: Throwable) {
                    CheckResult(
                        id = "step_$idx",
                        title = title,
                        status = CheckStatus.FAIL,
                        detail = "${e.javaClass.simpleName}: ${e.message}",
                        durationMs = System.currentTimeMillis() - t0
                    )
                }
                out.add(res)
                val lvl = when (res.status) {
                    CheckStatus.FAIL -> DiagLevel.ERR
                    CheckStatus.WARN -> DiagLevel.WARN
                    else -> DiagLevel.INFO
                }
                Diag.record(lvl, "CHECK", res.formatLine())
                return res
            }

            // 1. Keystore
            runStep(1, "Шифрование Android Keystore") { checkKeystore() }

            // 2. Хранилище и целостность JSON
            runStep(2, "Чаты JSON и вложения") { checkStorage(app) }

            // 3. Разрешения и фоновый режим
            runStep(3, "Фоновый режим и права") { checkPermissions(app) }

            // 4. DNS, политика Cleartext и TCP-доступность хоста
            val netRes = runStep(4, "DNS, TLS и доступность хоста") { checkNetworkReachability(pr) }

            // 5. Список моделей (/models)
            runStep(5, "Авторизация и /models") {
                if (netRes.status == CheckStatus.FAIL) {
                    CheckResult("models", "Авторизация и /models", CheckStatus.SKIP, "Пропущено: хост недоступен", 0L)
                } else {
                    checkModelsEndpoint(pr)
                }
            }

            // 6. Живой тест генерации
            runStep(6, "Живой тест ответа (${pr.model.substringAfterLast('/')})") {
                if (netRes.status == CheckStatus.FAIL) {
                    CheckResult("gen", "Живой тест ответа", CheckStatus.SKIP, "Пропущено: хост недоступен", 0L)
                } else {
                    checkLiveGeneration(app, pr)
                }
            }

            val finalList = out.toList()
            synchronized(resultsLock) {
                cachedResults = finalList
                lastRunMs = System.currentTimeMillis()
            }
            running = false
            Diag.record(DiagLevel.INFO, "CHECK", "Самопроверка завершена: ${formatSummary()}")
            mainHandler.post { onFinished(finalList) }
        }, "ClaudeChat-SelfCheck").start()
    }

    private fun checkKeystore(): CheckResult {
        val t0 = System.currentTimeMillis()
        val probe = "cc_probe_2026"
        val enc = Crypto.enc(probe)
        val dec = Crypto.dec(enc)
        val dt = System.currentTimeMillis() - t0
        return when {
            dec != probe -> CheckResult("keystore", "Шифрование Android Keystore", CheckStatus.FAIL, "Ошибка расшифровки пробной строки", dt)
            enc.startsWith("e:") -> CheckResult("keystore", "Шифрование Android Keystore", CheckStatus.PASS, "AES-256-GCM аппаратно/Keystore работает", dt)
            else -> CheckResult("keystore", "Шифрование Android Keystore", CheckStatus.WARN, "Работает запасной режим (Keystore недоступен)", dt)
        }
    }

    private fun checkStorage(app: Context): CheckResult {
        val t0 = System.currentTimeMillis()
        val chats = Store.list(app, forceReload = true)
        val bad = Store.unreadable
        val attDir = Store.attDir(app)
        var totalAtts = 0
        var missingAtts = 0
        for (ch in chats) {
            for (m in ch.msgs) {
                for (a in m.atts) {
                    totalAtts++
                    if (!File(attDir, a.file).exists()) missingAtts++
                }
            }
        }
        val st = Store.storageStats(app)
        val dt = System.currentTimeMillis() - t0
        return when {
            bad > 0 -> CheckResult("storage", "Чаты JSON и вложения", CheckStatus.FAIL, "Повреждённых чатов: $bad из ${chats.size + bad}", dt)
            missingAtts > 0 || st.orphanCount > 5 -> CheckResult(
                "storage",
                "Чаты JSON и вложения",
                CheckStatus.WARN,
                "Чатов: ${chats.size} · вложений: $totalAtts (пропало: $missingAtts, лишних: ${st.orphanCount})",
                dt
            )
            else -> CheckResult(
                "storage",
                "Чаты JSON и вложения",
                CheckStatus.PASS,
                "Чатов: ${chats.size} (0 битых) · вложений: $totalAtts · ${ExportHelper.formatBytes(st.chatBytes + st.attBytes)}",
                dt
            )
        }
    }

    private fun checkPermissions(app: Context): CheckResult {
        val t0 = System.currentTimeMillis()
        val notifOk = if (Build.VERSION.SDK_INT >= 33) {
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val battOk = Diag.isBatteryUnrestricted(app)
        val dt = System.currentTimeMillis() - t0
        return when {
            notifOk && battOk -> CheckResult("perms", "Фоновый режим и права", CheckStatus.PASS, "Уведомления разрешены, батарея без ограничений", dt)
            !notifOk && !battOk -> CheckResult("perms", "Фоновый режим и права", CheckStatus.WARN, "Нет прав на уведомления и ограничена батарея (фон может обрываться)", dt)
            !battOk -> CheckResult("perms", "Фоновый режим и права", CheckStatus.WARN, "Ограничения батареи активны — Android может усыплять фоновую генерацию", dt)
            else -> CheckResult("perms", "Фоновый режим и права", CheckStatus.WARN, "Уведомления запрещены — в шторке не будет статуса фоновой генерации", dt)
        }
    }

    private fun checkNetworkReachability(pr: ApiProfile): CheckResult {
        val t0 = System.currentTimeMillis()
        val u = try {
            URL(pr.url.trim())
        } catch (e: Exception) {
            return CheckResult("net", "DNS, TLS и доступность хоста", CheckStatus.FAIL, "Некорректный URL: ${pr.url}", System.currentTimeMillis() - t0)
        }
        val scheme = u.protocol.lowercase()
        val host = u.host
        val isLocal = host == "127.0.0.1" || host.equals("localhost", true) || host == "10.0.2.2"
        if (scheme == "http" && !isLocal) {
            return CheckResult(
                "net",
                "DNS, TLS и доступность хоста",
                CheckStatus.FAIL,
                "http:// запрещён Android для внешних хостов ($host). Нужен https:// или 127.0.0.1",
                System.currentTimeMillis() - t0
            )
        }
        val port = if (u.port > 0) u.port else if (scheme == "https") 443 else 80
        val addr = try {
            InetAddress.getByName(host)
        } catch (e: Exception) {
            return CheckResult("net", "DNS, TLS и доступность хоста", CheckStatus.FAIL, "DNS не нашёл хост $host (${e.message})", System.currentTimeMillis() - t0)
        }
        val dnsMs = System.currentTimeMillis() - t0
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(addr, port), 5000)
            }
            val total = System.currentTimeMillis() - t0
            CheckResult(
                "net",
                "DNS, TLS и доступность хоста",
                CheckStatus.PASS,
                "$host (${addr.hostAddress}:$port) доступен · DNS ${dnsMs}мс, TCP ${total}мс",
                total
            )
        } catch (e: Exception) {
            val total = System.currentTimeMillis() - t0
            val hint = if (isLocal) "Локальный сервер на порту $port не запущен" else "Порт $port недоступен: ${e.message}"
            CheckResult("net", "DNS, TLS и доступность хоста", CheckStatus.FAIL, hint, total)
        }
    }

    private fun checkModelsEndpoint(pr: ApiProfile): CheckResult {
        val t0 = System.currentTimeMillis()
        if (pr.auth != AuthMode.NONE && pr.key.isBlank()) {
            return CheckResult("models", "Авторизация и /models", CheckStatus.SKIP, "API-ключ не указан в профиле «${pr.name}»", 0L)
        }
        val cfg = Cfg(
            url = pr.url,
            key = pr.key,
            model = pr.model,
            maxTokens = 16,
            system = "",
            proto = pr.proto,
            auth = pr.auth,
            stream = false,
            extraHeaders = pr.extraHeaders
        )
        return try {
            val ids = fetchModels(cfg)
            val dt = System.currentTimeMillis() - t0
            val hasModel = ids.any { it == pr.model }
            if (hasModel || pr.model.isBlank()) {
                CheckResult("models", "Авторизация и /models", CheckStatus.PASS, "Доступно моделей: ${ids.size} (выбранная найдена)", dt)
            } else {
                CheckResult("models", "Авторизация и /models", CheckStatus.WARN, "Моделей: ${ids.size}, но «${pr.model}» нет в списке", dt)
            }
        } catch (e: ApiError) {
            val dt = System.currentTimeMillis() - t0
            val st = if (e.code == 404) CheckStatus.WARN else CheckStatus.FAIL
            val msg = (e.message ?: "Ошибка").replace("\n", " ").take(110)
            CheckResult("models", "Авторизация и /models", st, msg, dt)
        } catch (e: Exception) {
            CheckResult("models", "Авторизация и /models", CheckStatus.FAIL, "${e.javaClass.simpleName}: ${e.message}", System.currentTimeMillis() - t0)
        }
    }

    private fun checkLiveGeneration(app: Context, pr: ApiProfile): CheckResult {
        val t0 = System.currentTimeMillis()
        if (pr.auth != AuthMode.NONE && pr.key.isBlank()) {
            return CheckResult("gen", "Живой тест ответа", CheckStatus.SKIP, "API-ключ не указан", 0L)
        }
        if (pr.model.isBlank()) {
            return CheckResult("gen", "Живой тест ответа", CheckStatus.SKIP, "Модель не выбрана", 0L)
        }
        val cfg = Cfg(
            url = pr.url,
            key = pr.key,
            model = pr.model,
            maxTokens = 24,
            system = "",
            proto = pr.proto,
            auth = pr.auth,
            stream = Store.stream(app),
            extraHeaders = pr.extraHeaders
        )
        return try {
            val acc = StringBuilder()
            var ttfb = 0L
            val r = Req(cfg).run(
                history = listOf(Msg("user", "Ответь одним словом: ок")),
                onThinking = { if (ttfb == 0L && it.isNotEmpty()) ttfb = System.currentTimeMillis() - t0 },
                onDelta = {
                    if (ttfb == 0L && it.isNotEmpty()) ttfb = System.currentTimeMillis() - t0
                    acc.append(it)
                }
            )
            val dt = System.currentTimeMillis() - t0
            val ans = acc.toString().trim().replace("\n", " ").take(30).ifEmpty { "(пусто)" }
            val ttfbStr = if (ttfb > 0L) "TTFB ${ttfb}мс, " else ""
            CheckResult(
                "gen",
                "Живой тест ответа",
                CheckStatus.PASS,
                "Ответ «$ans» · ${ttfbStr}всего ${dt}мс · ${r.inTok}/${r.outTok} тк",
                dt
            )
        } catch (e: ApiError) {
            val msg = (e.message ?: "Ошибка").replace("\n", " ").take(120)
            CheckResult("gen", "Живой тест ответа", CheckStatus.FAIL, msg, System.currentTimeMillis() - t0)
        } catch (e: Exception) {
            CheckResult("gen", "Живой тест ответа", CheckStatus.FAIL, "${e.javaClass.simpleName}: ${e.message}", System.currentTimeMillis() - t0)
        }
    }
}
