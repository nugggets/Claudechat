package com.nugggets.claudechat

import java.util.UUID

enum class ApiProto(val id: String, val title: String) {
    ANTHROPIC("anthropic", "Anthropic (/v1/messages)"),
    OPENAI("openai", "OpenAI-совместимый (/v1/chat/completions)");

    companion object {
        fun fromId(id: String?): ApiProto =
            values().firstOrNull { it.id.equals(id, true) } ?: ANTHROPIC
    }
}

enum class AuthMode(val id: String, val title: String) {
    X_API_KEY("x-api-key", "x-api-key (Anthropic)"),
    BEARER("bearer", "Authorization: Bearer"),
    NONE("none", "Без ключа (локальный сервер)");

    companion object {
        fun fromId(id: String?): AuthMode =
            values().firstOrNull { it.id.equals(id, true) } ?: X_API_KEY
    }
}

/** Профиль подключения к API (Anthropic, OpenRouter, DeepSeek, Venice, локальный llama-server и др.). */
data class ApiProfile(
    val id: String = UUID.randomUUID().toString().take(8),
    var name: String = "Anthropic",
    var url: String = Store.DEFAULT_URL,
    var key: String = "",
    var proto: ApiProto = ApiProto.ANTHROPIC,
    var auth: AuthMode = AuthMode.X_API_KEY,
    var model: String = Store.DEFAULT_MODEL,
    var auxModel: String = "",
    var models: List<String> = emptyList(),
    var supportsCache: Boolean = true,
    var supportsWeb: Boolean = false,
    var extraHeaders: String = ""
) {
    fun effectiveAuxModel(): String = auxModel.trim().ifEmpty { model }
    fun isOfficialAnthropic(): Boolean =
        proto == ApiProto.ANTHROPIC && url.contains("api.anthropic.com", ignoreCase = true)
}

/** Готовый шаблон для быстрого добавления или переключения API. */
data class ProfilePreset(
    val name: String,
    val url: String,
    val proto: ApiProto,
    val auth: AuthMode,
    val defaultModel: String,
    val defaultAuxModel: String = "",
    val supportsCache: Boolean = false,
    val extraHeaders: String = ""
)

/** Вложение: имя для показа, MIME-тип, имя файла в папке вложений и размер. */
data class Att(
    val name: String,
    val mime: String,
    val file: String,
    val sizeBytes: Long = 0L
) {
    val isImage: Boolean get() = mime.startsWith("image/")
    val isPdf: Boolean get() = mime == "application/pdf"
    val isZip: Boolean get() = name.endsWith(".zip", true) || mime.contains("zip", true)
}

/** Сообщение диалога с отдельным полем под размышления и статистикой генерации. */
class Msg(
    val role: String,
    var text: String,
    val atts: MutableList<Att> = mutableListOf(),
    var thinking: String = "",
    val id: String = System.nanoTime().toString(36),
    val ts: Long = System.currentTimeMillis(),
    var model: String = "",
    var inTok: Int = 0,
    var outTok: Int = 0,
    var elapsedMs: Long = 0L,
    var stopReason: String = ""
) {
    fun isNotEmpty(): Boolean = text.isNotEmpty() || thinking.isNotEmpty() || atts.isNotEmpty()

    /** Объединённый текст для отображения до нового рендера карточек (Этап 6). */
    fun displayText(): String {
        if (thinking.isEmpty()) return text
        val th = "💭 *Размышления:*\n> " + thinking.replace("\n", "\n> ")
        return if (text.isEmpty()) th else "$th\n\n---\n\n$text"
    }
}

/** Чат со всеми сообщениями, сжатой историей и собственными настройками. */
class Chat(
    val id: String,
    var title: String,
    val msgs: MutableList<Msg>,
    var updated: Long,
    var sys: String = "",
    var summary: String = "",
    var sumCount: Int = 0,
    var pinned: Boolean = false,
    var devMode: Boolean = false,
    var profileId: String = "",
    var modelOverride: String = "",
    var totalInTok: Long = 0L,
    var totalOutTok: Long = 0L
)
