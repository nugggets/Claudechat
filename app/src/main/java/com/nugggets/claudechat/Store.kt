package com.nugggets.claudechat

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Потокобезопасное шифрование API-ключей через Android Keystore (AES-256-GCM). */
object Crypto {
    private const val ALIAS = "claudechat_key"

    @Synchronized
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        val existing = ks.getKey(ALIAS, null)
        if (existing is SecretKey) return existing
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return g.generateKey()
    }

    @Synchronized
    fun enc(s: String): String {
        if (s.isEmpty()) return ""
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            val iv = c.iv
            val ct = c.doFinal(s.toByteArray(Charsets.UTF_8))
            "e:" + Base64.encodeToString(iv + ct, Base64.NO_WRAP)
        } catch (e: Exception) {
            "p:" + Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }
    }

    @Synchronized
    fun dec(s: String): String {
        if (s.length < 3) return ""
        return try {
            val raw = Base64.decode(s.substring(2), Base64.NO_WRAP)
            if (s.startsWith("p:")) {
                String(raw, Charsets.UTF_8)
            } else {
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
                String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
            }
        } catch (e: Exception) {
            ""
        }
    }
}

object Store {
    const val DEFAULT_URL = "https://api.anthropic.com"
    const val DEFAULT_MODEL = "claude-opus-5-5"

    /** Чистая и компактная инструкция по умолчанию (~550 симв. вместо 3500). */
    const val DEFAULT_SYSTEM = """Отвечай на языке собеседника прямо, ясно и по существу, без вводных фраз, лести и лишних извинений.
Подстраивай объём под задачу: на простые вопросы отвечай кратко, на сложные и технические — подробно и структурированно.
Используй списки, таблицы и блоки кода там, где они улучшают читаемость. Код давай целиком и рабочим, без заглушек.
Отделяй факты от предположений: если данных не хватает или они могли устареть — скажи прямо, ничего не выдумывай."""

    val DEFAULT_MODELS = listOf(
        "Opus 5.5" to "claude-opus-5-5",
        "Sonnet 5.5" to "claude-sonnet-5-5",
        "Haiku 5.5" to "claude-haiku-5-5",
        "Fable 5.1" to "claude-fable-5-1"
    )

    val PRESETS = listOf(
        ProfilePreset(
            name = "Anthropic (официальный)",
            url = "https://api.anthropic.com",
            proto = ApiProto.ANTHROPIC,
            auth = AuthMode.X_API_KEY,
            defaultModel = "claude-sonnet-5-5",
            defaultAuxModel = "claude-haiku-5-5",
            supportsCache = true
        ),
        ProfilePreset(
            name = "OpenRouter",
            url = "https://openrouter.ai/api/v1",
            proto = ApiProto.OPENAI,
            auth = AuthMode.BEARER,
            defaultModel = "cognitivecomputations/dolphin-mistral-24b-venice-edition:free",
            extraHeaders = "X-Title: ClaudeChat"
        ),
        ProfilePreset(
            name = "DeepSeek API",
            url = "https://api.deepseek.com/v1",
            proto = ApiProto.OPENAI,
            auth = AuthMode.BEARER,
            defaultModel = "deepseek-chat"
        ),
        ProfilePreset(
            name = "Venice AI",
            url = "https://api.venice.ai/api/v1",
            proto = ApiProto.OPENAI,
            auth = AuthMode.BEARER,
            defaultModel = "venice-uncensored"
        ),
        ProfilePreset(
            name = "Локальный llama-server (Termux)",
            url = "http://127.0.0.1:8080/v1",
            proto = ApiProto.OPENAI,
            auth = AuthMode.NONE,
            defaultModel = "local-model"
        ),
        ProfilePreset(
            name = "Прокси Anthropic",
            url = "https://",
            proto = ApiProto.ANTHROPIC,
            auth = AuthMode.BEARER,
            defaultModel = "claude-sonnet-5-5"
        )
    )

    private val ioLock = Any()
    private val ioExec = Executors.newSingleThreadExecutor()
    private val chatCache = object : LinkedHashMap<String, Chat>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Chat>?): Boolean = size > 24
    }
    @Volatile private var listCache: List<Chat>? = null
    @Volatile private var profilesCache: MutableList<ApiProfile>? = null
    @Volatile var unreadable = 0

    private fun p(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    // ==================== ПРОФИЛИ API ====================

    @Synchronized
    private fun ensureMigrated(c: Context) {
        val prefs = p(c)
        if (prefs.getBoolean("v4_migrated", false)) return

        val migrated = mutableListOf<ApiProfile>()
        val oldUrl = (prefs.getString("url", DEFAULT_URL) ?: DEFAULT_URL).trim().ifEmpty { DEFAULT_URL }
        val oldKey = Crypto.dec(prefs.getString("key", "") ?: "")
        val oldBearer = prefs.getBoolean("bearer", false)
        val oldModel = (prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL).trim().ifEmpty { DEFAULT_MODEL }
        val oldModels = (prefs.getString("mlist", "") ?: "").split("\n").filter { it.isNotBlank() }
        val oldWeb = prefs.getBoolean("web", false)
        val isAnthropicOfficial = oldUrl.contains("api.anthropic.com", ignoreCase = true)
        val looksOpenAi = oldUrl.contains("openrouter", true) ||
            oldUrl.contains("openai.com", true) ||
            oldUrl.contains("deepseek", true) ||
            oldUrl.contains("venice.ai", true) ||
            oldUrl.contains("127.0.0.1", true) ||
            oldUrl.contains("localhost", true) ||
            oldUrl.endsWith("/chat/completions", true)

        val mainProfile = ApiProfile(
            id = "default",
            name = if (isAnthropicOfficial) "Anthropic" else "Основной API",
            url = oldUrl,
            key = oldKey,
            proto = if (looksOpenAi) ApiProto.OPENAI else ApiProto.ANTHROPIC,
            auth = if (oldBearer || looksOpenAi) AuthMode.BEARER else AuthMode.X_API_KEY,
            model = oldModel,
            auxModel = "",
            models = oldModels,
            supportsCache = isAnthropicOfficial,
            supportsWeb = oldWeb && isAnthropicOfficial
        )
        migrated.add(mainProfile)

        val pxUrl = (prefs.getString("px_url", "") ?: "").trim()
        val pxKey = Crypto.dec(prefs.getString("px_key", "") ?: "")
        if (pxUrl.isNotEmpty() && pxUrl != oldUrl) {
            migrated.add(
                ApiProfile(
                    id = "proxy",
                    name = "Прежний прокси",
                    url = pxUrl,
                    key = pxKey,
                    proto = ApiProto.ANTHROPIC,
                    auth = AuthMode.BEARER,
                    model = oldModel,
                    supportsCache = false,
                    supportsWeb = false
                )
            )
        }

        val oldSys = prefs.getString("system", "") ?: ""
        val isLegacyDefault = oldSys.isBlank() ||
            oldSys.startsWith("Ты Claude, ассистент от Anthropic.") ||
            oldSys.startsWith("Ты Claude, ИИ-ассистент от Anthropic.")
        val editor = prefs.edit()
            .putBoolean("v4_migrated", true)
            .putString("active_profile", mainProfile.id)
        if (isLegacyDefault) {
            editor.putString("system", DEFAULT_SYSTEM)
        }
        if (prefs.getInt("max", 16384) < 8192) {
            editor.putInt("max", 16384)
        }
        editor.apply()

        saveProfilesInternal(c, migrated)
    }

    @Synchronized
    fun profiles(c: Context): List<ApiProfile> {
        ensureMigrated(c)
        profilesCache?.let { return it.map { pr -> pr.copy() } }
        val raw = p(c).getString("profiles_json", "") ?: ""
        val out = mutableListOf<ApiProfile>()
        if (raw.isNotBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val mArr = o.optJSONArray("models")
                    val mList = mutableListOf<String>()
                    if (mArr != null) {
                        for (k in 0 until mArr.length()) {
                            val s = mArr.optString(k, "")
                            if (s.isNotBlank()) mList.add(s)
                        }
                    }
                    out.add(
                        ApiProfile(
                            id = o.optString("id", "p_$i"),
                            name = o.optString("name", "API"),
                            url = o.optString("url", DEFAULT_URL),
                            key = Crypto.dec(o.optString("key", "")),
                            proto = ApiProto.fromId(o.optString("proto")),
                            auth = AuthMode.fromId(o.optString("auth")),
                            model = o.optString("model", DEFAULT_MODEL),
                            auxModel = o.optString("auxModel", ""),
                            models = mList,
                            supportsCache = o.optBoolean("cache", false),
                            supportsWeb = o.optBoolean("web", false),
                            extraHeaders = o.optString("headers", "")
                        )
                    )
                }
            } catch (e: Exception) {
                Diag.logErr("Store.profiles", e)
            }
        }
        if (out.isEmpty()) {
            out.add(ApiProfile(id = "default", name = "Anthropic"))
            saveProfilesInternal(c, out)
        }
        profilesCache = out
        return out.map { it.copy() }
    }

    @Synchronized
    private fun saveProfilesInternal(c: Context, list: List<ApiProfile>) {
        val arr = JSONArray()
        for (pr in list) {
            val o = JSONObject()
            o.put("id", pr.id)
            o.put("name", pr.name)
            o.put("url", pr.url)
            o.put("key", Crypto.enc(pr.key))
            o.put("proto", pr.proto.id)
            o.put("auth", pr.auth.id)
            o.put("model", pr.model)
            o.put("auxModel", pr.auxModel)
            o.put("cache", pr.supportsCache)
            o.put("web", pr.supportsWeb)
            o.put("headers", pr.extraHeaders)
            val mArr = JSONArray()
            for (m in pr.models) mArr.put(m)
            o.put("models", mArr)
            arr.put(o)
        }
        p(c).edit().putString("profiles_json", arr.toString()).apply()
        profilesCache = list.map { it.copy() }.toMutableList()
    }

    @Synchronized
    fun activeProfileId(c: Context): String {
        ensureMigrated(c)
        return p(c).getString("active_profile", "default") ?: "default"
    }

    @Synchronized
    fun setActiveProfile(c: Context, id: String) {
        p(c).edit().putString("active_profile", id).apply()
    }

    @Synchronized
    fun profileById(c: Context, id: String): ApiProfile? {
        if (id.isBlank()) return null
        return profiles(c).firstOrNull { it.id == id }
    }

    @Synchronized
    fun activeProfile(c: Context): ApiProfile {
        val list = profiles(c)
        val aid = activeProfileId(c)
        return list.firstOrNull { it.id == aid } ?: list.first()
    }

    @Synchronized
    fun effectiveProfile(c: Context, chat: Chat?): ApiProfile {
        val pid = chat?.profileId ?: ""
        return profileById(c, pid) ?: activeProfile(c)
    }

    @Synchronized
    fun upsertProfile(c: Context, profile: ApiProfile, makeActive: Boolean = false) {
        val list = profiles(c).toMutableList()
        val idx = list.indexOfFirst { it.id == profile.id }
        if (idx >= 0) list[idx] = profile.copy() else list.add(profile.copy())
        saveProfilesInternal(c, list)
        if (makeActive) setActiveProfile(c, profile.id)
    }

    @Synchronized
    fun deleteProfile(c: Context, id: String): Boolean {
        val list = profiles(c).toMutableList()
        if (list.size <= 1) return false
        val removed = list.removeAll { it.id == id }
        if (!removed) return false
        saveProfilesInternal(c, list)
        if (activeProfileId(c) == id) {
            setActiveProfile(c, list.first().id)
        }
        return true
    }

    fun modelIds(c: Context, profile: ApiProfile = activeProfile(c)): List<String> {
        if (profile.models.isNotEmpty()) return profile.models
        return if (profile.proto == ApiProto.ANTHROPIC) DEFAULT_MODELS.map { it.second }
        else listOf(profile.model).filter { it.isNotBlank() }
    }

    fun setModel(c: Context, m: String, profileId: String = activeProfileId(c)) {
        val pr = profileById(c, profileId) ?: activeProfile(c)
        pr.model = m
        upsertProfile(c, pr)
    }

    fun setModelIds(c: Context, ids: List<String>, profileId: String = activeProfileId(c)) {
        val pr = profileById(c, profileId) ?: activeProfile(c)
        pr.models = ids
        upsertProfile(c, pr)
    }

    // ==================== ПАРАМЕТРЫ ГЕНЕРАЦИИ И UI ====================

    fun maxTokens(c: Context): Int = p(c).getInt("max", 16384).coerceIn(256, 200000)
    fun setMaxTokens(c: Context, v: Int) { p(c).edit().putInt("max", v.coerceIn(256, 200000)).apply() }

    fun system(c: Context): String {
        ensureMigrated(c)
        return p(c).getString("system", DEFAULT_SYSTEM) ?: DEFAULT_SYSTEM
    }
    fun setSystem(c: Context, v: String) { p(c).edit().putString("system", v).apply() }

    fun stream(c: Context): Boolean = p(c).getBoolean("stream", true)
    fun setStream(c: Context, v: Boolean) { p(c).edit().putBoolean("stream", v).apply() }

    fun temp(c: Context): String = p(c).getString("temp", "") ?: ""
    fun setTemp(c: Context, v: String) { p(c).edit().putString("temp", v.trim()).apply() }

    fun topP(c: Context): String = p(c).getString("top_p", "") ?: ""
    fun setTopP(c: Context, v: String) { p(c).edit().putString("top_p", v.trim()).apply() }

    fun think(c: Context): Boolean = p(c).getBoolean("think", false)
    fun setThink(c: Context, v: Boolean) { p(c).edit().putBoolean("think", v).apply() }

    fun thinkBudget(c: Context): Int = p(c).getInt("think_budget", 8192).coerceIn(1024, 64000)
    fun setThinkBudget(c: Context, v: Int) { p(c).edit().putInt("think_budget", v.coerceIn(1024, 64000)).apply() }

    const val MODE_AUTO = "auto"
    const val MODE_MANUAL = "manual"

    fun presetMode(c: Context): String {
        val raw = p(c).getString("preset_mode", MODE_AUTO) ?: MODE_AUTO
        return when {
            raw.equals(MODE_AUTO, true) -> MODE_AUTO
            raw.equals(MODE_MANUAL, true) -> MODE_MANUAL
            else -> AiPresetMode.fromId(raw).id
        }
    }

    fun setPresetMode(c: Context, id: String) {
        val norm = when {
            id.equals(MODE_AUTO, true) -> MODE_AUTO
            id.equals(MODE_MANUAL, true) -> MODE_MANUAL
            else -> AiPresetMode.fromId(id).id
        }
        p(c).edit().putString("preset_mode", norm).apply()
    }

    fun profile(c: Context): String = p(c).getString("profile", "") ?: ""
    fun setProfile(c: Context, v: String) { p(c).edit().putString("profile", v).apply() }

    fun mem(c: Context): String = p(c).getString("mem", "") ?: ""
    fun autoMem(c: Context): Boolean = p(c).getBoolean("automem", true)
    fun setMem(c: Context, text: String, auto: Boolean) {
        p(c).edit().putString("mem", text).putBoolean("automem", auto).apply()
    }
    fun updateMemText(c: Context, text: String) {
        p(c).edit().putString("mem", text).apply()
    }

    fun autoTitle(c: Context): Boolean = p(c).getBoolean("autotitle", true)
    fun setAutoTitle(c: Context, v: Boolean) { p(c).edit().putBoolean("autotitle", v).apply() }

    fun autoCompress(c: Context): Boolean = p(c).getBoolean("autocompress", true)
    fun setAutoCompress(c: Context, v: Boolean) { p(c).edit().putBoolean("autocompress", v).apply() }

    fun textSize(c: Context): Int = p(c).getInt("size", 16).coerceIn(10, 32)
    fun setTextSize(c: Context, v: Int) { p(c).edit().putInt("size", v.coerceIn(10, 32)).apply() }

    fun themeId(c: Context): String {
        val saved = p(c).getString("theme_id", null)
        if (!saved.isNullOrBlank()) return saved
        return if (p(c).getBoolean("dark", true)) AppTheme.WARM_DARK.id else AppTheme.WARM_LIGHT.id
    }
    fun setThemeId(c: Context, id: String) {
        val th = AppTheme.fromId(id)
        p(c).edit().putString("theme_id", th.id).putBoolean("dark", th.isDark).apply()
    }
    fun dark(c: Context): Boolean = AppTheme.fromId(themeId(c)).isDark
    fun setDark(c: Context, v: Boolean) {
        setThemeId(c, if (v) AppTheme.WARM_DARK.id else AppTheme.WARM_LIGHT.id)
    }

    fun haptics(c: Context): Boolean = p(c).getBoolean("haptics", true)
    fun setHaptics(c: Context, v: Boolean) { p(c).edit().putBoolean("haptics", v).apply() }

    fun animations(c: Context): Boolean = p(c).getBoolean("anims", true)
    fun setAnimations(c: Context, v: Boolean) { p(c).edit().putBoolean("anims", v).apply() }

    fun topPad(c: Context): Int = p(c).getInt("toppad", 72).coerceIn(0, 240)
    fun setTopPad(c: Context, v: Int) { p(c).edit().putInt("toppad", v.coerceIn(0, 240)).apply() }

    // ==================== ТОКЕНЫ ====================

    fun tokIn(c: Context): Long = p(c).getLong("tin", 0L)
    fun tokOut(c: Context): Long = p(c).getLong("tout", 0L)
    fun auxTokIn(c: Context): Long = p(c).getLong("aux_tin", 0L)
    fun auxTokOut(c: Context): Long = p(c).getLong("aux_tout", 0L)

    @Synchronized
    fun addTokens(c: Context, i: Int, o: Int, aux: Boolean = false) {
        if (i <= 0 && o <= 0) return
        val prefs = p(c)
        val ed = prefs.edit()
        if (aux) {
            ed.putLong("aux_tin", prefs.getLong("aux_tin", 0L) + i)
                .putLong("aux_tout", prefs.getLong("aux_tout", 0L) + o)
        } else {
            ed.putLong("tin", prefs.getLong("tin", 0L) + i)
                .putLong("tout", prefs.getLong("tout", 0L) + o)
        }
        ed.apply()
    }

    @Synchronized
    fun resetTokens(c: Context) {
        p(c).edit()
            .putLong("tin", 0L).putLong("tout", 0L)
            .putLong("aux_tin", 0L).putLong("aux_tout", 0L)
            .apply()
    }

    fun curId(c: Context): String = p(c).getString("cur", "") ?: ""
    fun setCur(c: Context, id: String) { p(c).edit().putString("cur", id).apply() }

    // ==================== ЧАТЫ И ВЛОЖЕНИЯ ====================

    private fun dir(c: Context): File {
        val d = File(c.applicationContext.filesDir, "chats")
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun attDir(c: Context): File {
        val d = File(c.applicationContext.filesDir, "att")
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun newChat(): Chat {
        val now = System.currentTimeMillis()
        return Chat(now.toString(), "Новый чат", mutableListOf(), now)
    }

    private fun serializeChat(chat: Chat): String? {
        val real = chat.msgs.filter { it.isNotEmpty() }
        if (real.isEmpty()) return null
        val o = JSONObject()
        o.put("v", 2)
        o.put("id", chat.id)
        o.put("title", chat.title)
        o.put("updated", chat.updated)
        o.put("sys", chat.sys)
        o.put("summary", chat.summary)
        o.put("sumCount", chat.sumCount)
        o.put("pinned", chat.pinned)
        o.put("devMode", chat.devMode)
        if (chat.profileId.isNotEmpty()) o.put("profileId", chat.profileId)
        if (chat.modelOverride.isNotEmpty()) o.put("modelOverride", chat.modelOverride)
        if (chat.totalInTok > 0) o.put("inTok", chat.totalInTok)
        if (chat.totalOutTok > 0) o.put("outTok", chat.totalOutTok)
        val a = JSONArray()
        for (m in real) {
            val j = JSONObject()
            j.put("id", m.id)
            j.put("r", m.role)
            j.put("t", m.text)
            if (m.thinking.isNotEmpty()) j.put("th", m.thinking)
            j.put("ts", m.ts)
            if (m.model.isNotEmpty()) j.put("mdl", m.model)
            if (m.inTok > 0) j.put("it", m.inTok)
            if (m.outTok > 0) j.put("ot", m.outTok)
            if (m.elapsedMs > 0) j.put("ms", m.elapsedMs)
            if (m.stopReason.isNotEmpty()) j.put("sr", m.stopReason)
            if (m.tuneBadge.isNotEmpty()) j.put("tb", m.tuneBadge)
            if (m.tuneExplain.isNotEmpty()) j.put("te", m.tuneExplain)
            if (m.atts.isNotEmpty()) {
                val aa = JSONArray()
                for (t in m.atts) {
                    val x = JSONObject()
                    x.put("n", t.name)
                    x.put("m", t.mime)
                    x.put("f", t.file)
                    if (t.sizeBytes > 0) x.put("s", t.sizeBytes)
                    aa.put(x)
                }
                j.put("a", aa)
            }
            a.put(j)
        }
        o.put("msgs", a)
        return o.toString()
    }

    private fun writeAtomic(d: File, id: String, json: String?) {
        synchronized(ioLock) {
            try {
                val f = File(d, "$id.json")
                if (json == null) {
                    f.delete()
                    return
                }
                val tmp = File(d, "$id.tmp")
                tmp.writeText(json, Charsets.UTF_8)
                if (!tmp.renameTo(f)) {
                    f.writeText(json, Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (e: Exception) {
                Diag.logErr("Store.writeAtomic", e)
            }
        }
    }

    fun save(c: Context, chat: Chat) {
        val json = serializeChat(chat)
        synchronized(ioLock) {
            if (json == null) chatCache.remove(chat.id) else chatCache[chat.id] = chat
            listCache = null
        }
        writeAtomic(dir(c), chat.id, json)
    }

    fun saveAsync(c: Context, chat: Chat) {
        val d = dir(c)
        val id = chat.id
        val json = serializeChat(chat)
        synchronized(ioLock) {
            if (json == null) chatCache.remove(id) else chatCache[id] = chat
            listCache = null
        }
        ioExec.execute { writeAtomic(d, id, json) }
    }

    private fun splitLegacyThinking(raw: String): Pair<String, String> {
        if (!raw.startsWith("💭")) return "" to raw
        val marker = "\n\n---\n\n"
        val i = raw.indexOf(marker)
        if (i < 0) return "" to raw
        val th = raw.substring(0, i)
            .removePrefix("💭 *Размышления:*")
            .trim()
            .lines()
            .joinToString("\n") { it.removePrefix("> ").removePrefix(">") }
            .trim()
        val body = raw.substring(i + marker.length).trimStart('\n')
        return th to body
    }

    private fun parse(s: String): Chat {
        val o = JSONObject(s)
        val a = o.getJSONArray("msgs")
        val list = mutableListOf<Msg>()
        for (i in 0 until a.length()) {
            val m = a.getJSONObject(i)
            val role = m.optString("r", "user")
            var text = m.optString("t", "")
            var thinking = m.optString("th", "")
            if (role == "assistant" && thinking.isEmpty() && text.startsWith("💭")) {
                val (th, body) = splitLegacyThinking(text)
                thinking = th
                text = body
            }
            val msg = Msg(
                role = role,
                text = text,
                thinking = thinking,
                id = m.optString("id", "").ifEmpty { "${o.optString("id")}_$i" },
                ts = m.optLong("ts", 0L),
                model = m.optString("mdl", ""),
                inTok = m.optInt("it", 0),
                outTok = m.optInt("ot", 0),
                elapsedMs = m.optLong("ms", 0L),
                stopReason = m.optString("sr", ""),
                tuneBadge = m.optString("tb", ""),
                tuneExplain = m.optString("te", "")
            )
            val aa = m.optJSONArray("a")
            if (aa != null) {
                for (k in 0 until aa.length()) {
                    val x = aa.getJSONObject(k)
                    msg.atts.add(
                        Att(
                            name = x.optString("n", "файл"),
                            mime = x.optString("m", ""),
                            file = x.optString("f", ""),
                            sizeBytes = x.optLong("s", 0L)
                        )
                    )
                }
            }
            list.add(msg)
        }
        return Chat(
            id = o.optString("id"),
            title = o.optString("title", "Чат"),
            msgs = list,
            updated = o.optLong("updated", 0L),
            sys = o.optString("sys", ""),
            summary = o.optString("summary", ""),
            sumCount = o.optInt("sumCount", 0),
            pinned = o.optBoolean("pinned", false),
            devMode = o.optBoolean("devMode", false),
            profileId = o.optString("profileId", ""),
            modelOverride = o.optString("modelOverride", ""),
            totalInTok = o.optLong("inTok", 0L),
            totalOutTok = o.optLong("outTok", 0L)
        )
    }

    fun load(c: Context, id: String, useCache: Boolean = true): Chat? {
        if (id.isBlank()) return null
        synchronized(ioLock) {
            if (useCache) chatCache[id]?.let { return it }
            return try {
                val f = File(dir(c), "$id.json")
                if (!f.exists()) null
                else parse(f.readText(Charsets.UTF_8)).also { chatCache[id] = it }
            } catch (e: Exception) {
                Diag.logErr("Store.load($id)", e)
                null
            }
        }
    }

    fun list(c: Context, forceReload: Boolean = false): List<Chat> {
        synchronized(ioLock) {
            if (!forceReload) listCache?.let { return it }
            val files = dir(c).listFiles { x -> x.name.endsWith(".json") } ?: emptyArray()
            val out = mutableListOf<Chat>()
            var bad = 0
            for (f in files) {
                try {
                    val ch = parse(f.readText(Charsets.UTF_8))
                    if (ch.id.isEmpty()) throw IllegalStateException("no id")
                    out.add(ch)
                } catch (e: Exception) {
                    bad++
                }
            }
            unreadable = bad
            out.sortWith(compareByDescending<Chat> { it.pinned }.thenByDescending { it.updated })
            listCache = out
            return out
        }
    }

    fun delete(c: Context, id: String) {
        val ch = load(c, id)
        if (ch != null) {
            for (m in ch.msgs) Files.dropAll(c, m.atts)
        }
        synchronized(ioLock) {
            chatCache.remove(id)
            listCache = null
            File(dir(c), "$id.json").delete()
        }
    }

    fun exportJson(c: Context): String {
        val arr = JSONArray()
        synchronized(ioLock) {
            for (f in dir(c).listFiles { x -> x.name.endsWith(".json") } ?: emptyArray()) {
                try {
                    arr.put(JSONObject(f.readText(Charsets.UTF_8)))
                } catch (_: Exception) {
                }
            }
        }
        val o = JSONObject()
        o.put("app", "claudechat")
        o.put("version", 2)
        o.put("exportedAt", System.currentTimeMillis())
        o.put("chats", arr)
        return o.toString()
    }

    fun importJson(c: Context, text: String): Int {
        var n = 0
        val root = JSONObject(text)
        val arr = root.getJSONArray("chats")
        val d = dir(c)
        synchronized(ioLock) {
            for (i in 0 until arr.length()) {
                try {
                    val o = arr.getJSONObject(i)
                    val id = o.getString("id")
                    val f = File(d, "$id.json")
                    if (f.exists()) {
                        val old = try {
                            JSONObject(f.readText(Charsets.UTF_8)).optLong("updated", 0L)
                        } catch (_: Exception) { -1L }
                        if (old >= o.optLong("updated", 0L)) continue
                    }
                    writeAtomic(d, id, o.toString())
                    chatCache.remove(id)
                    n++
                } catch (_: Exception) {
                }
            }
            listCache = null
        }
        return n
    }

    // ==================== СТАТИСТИКА И ОЧИСТКА ХРАНИЛИЩА ====================

    data class StorageStats(
        val chatCount: Int,
        val chatBytes: Long,
        val attCount: Int,
        val attBytes: Long,
        val orphanCount: Int,
        val orphanBytes: Long
    )

    private fun referencedAttFiles(c: Context, extraProtected: Set<String> = emptySet()): Set<String> {
        val used = HashSet<String>()
        used.addAll(extraProtected)
        for (ch in list(c)) {
            for (m in ch.msgs) {
                for (a in m.atts) {
                    used.add(a.file)
                    used.add(a.file + ".orig.zip")
                }
            }
        }
        for (t in ChatEngine.allTasks()) {
            for (m in t.chat.msgs) {
                for (a in m.atts) {
                    used.add(a.file)
                    used.add(a.file + ".orig.zip")
                }
            }
        }
        return used
    }

    fun storageStats(c: Context, extraProtected: Set<String> = emptySet()): StorageStats {
        synchronized(ioLock) {
            val cFiles = dir(c).listFiles { x -> x.name.endsWith(".json") } ?: emptyArray()
            val cBytes = cFiles.sumOf { it.length() }
            val aFiles = attDir(c).listFiles() ?: emptyArray()
            val aBytes = aFiles.sumOf { it.length() }
            val used = referencedAttFiles(c, extraProtected)
            var oCnt = 0
            var oBytes = 0L
            for (f in aFiles) {
                if (f.isFile && !used.contains(f.name)) {
                    oCnt++
                    oBytes += f.length()
                }
            }
            return StorageStats(cFiles.size, cBytes, aFiles.size, aBytes, oCnt, oBytes)
        }
    }

    /** Безопасно удаляет осиротевшие файлы вложений, не привязанные ни к одному чату. */
    fun cleanOrphanAttachments(c: Context, extraProtected: Set<String> = emptySet()): Pair<Int, Long> {
        synchronized(ioLock) {
            val aFiles = attDir(c).listFiles() ?: return 0 to 0L
            val used = referencedAttFiles(c, extraProtected)
            var deleted = 0
            var freed = 0L
            for (f in aFiles) {
                if (f.isFile && !used.contains(f.name)) {
                    val len = f.length()
                    if (f.delete()) {
                        deleted++
                        freed += len
                    }
                }
            }
            return deleted to freed
        }
    }
}
