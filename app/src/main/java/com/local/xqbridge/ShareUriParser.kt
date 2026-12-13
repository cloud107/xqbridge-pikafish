package com.local.xqbridge

import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class CapturedShare(
    val rawUri: String,
    val shareId: String,
    val appName: String,
    val title: String,
    val description: String,
    val targetUrl: String,
    val imageUrl: String,
    val qipuId: Long?,
    val extraParams: Map<String, String>
) {
    fun isTiantianXiangqi(): Boolean {
        if (shareId == "100880170") return true
        if (appName.contains("天天象棋")) return true
        if (qipuId != null) return true
        val lower = targetUrl.lowercase()
        return lower.contains("chess.qq.com") || lower.contains("qqchess") || lower.contains("qqgame.xq")
    }

    fun toPrettyString(): String = buildString {
        if (qipuId != null) appendLine("QipuId     : $qipuId")
        if (title.isNotBlank()) appendLine("标题       : $title")
        if (description.isNotBlank()) appendLine("对局描述   : $description")
        if (targetUrl.isNotBlank()) appendLine("原始链接   : $targetUrl")
    }

    fun toJsonString(): String {
        val obj = JSONObject()
        obj.put("rawUri", rawUri)
        obj.put("shareId", shareId)
        obj.put("appName", appName)
        obj.put("title", title)
        obj.put("description", description)
        obj.put("targetUrl", targetUrl)
        obj.put("imageUrl", imageUrl)
        if (qipuId != null) obj.put("qipuId", qipuId)
        val extrasObj = JSONObject()
        extraParams.forEach { (k, v) -> extrasObj.put(k, v) }
        obj.put("extraParams", extrasObj)
        return obj.toString(2)
    }

    companion object {
        fun fromJsonString(jsonStr: String): CapturedShare? = runCatching {
            val obj = JSONObject(jsonStr)
            val target = obj.optString("targetUrl")
            val qid = if (obj.has("qipuId")) obj.optLong("qipuId").takeIf { it > 0L }
            else ShareUriParser.extractQipuId(target)
            CapturedShare(
                rawUri = obj.optString("rawUri"),
                shareId = obj.optString("shareId"),
                appName = obj.optString("appName"),
                title = obj.optString("title"),
                description = obj.optString("description"),
                targetUrl = target,
                imageUrl = obj.optString("imageUrl"),
                qipuId = qid,
                extraParams = emptyMap()
            )
        }.getOrNull()
    }
}

object ShareUriParser {

    private val base64Keys = setOf(
        "url", "title", "description", "app_name", "image_url",
        "file_data", "audioUrl", "mini_program_path", "share_to_qq_ark_info",
        "share_qq_ext_str", "game_tag_name", "game_message_ext"
    )

    fun parseMqqApiUri(uri: Uri): CapturedShare {
        val decoded = linkedMapOf<String, String>()
        for (name in uri.queryParameterNames) {
            val raw = uri.getQueryParameter(name).orEmpty()
            val value = if (name in base64Keys) decodeBase64Safe(raw) else raw
            decoded[name] = value
        }

        val shareId = decoded.remove("share_id").orEmpty()
        val appName = decoded.remove("app_name").orEmpty()
        val title = decoded.remove("title").orEmpty()
        val description = decoded.remove("description").orEmpty()
        val targetUrl = decoded.remove("url").orEmpty()
        val imageUrl = decoded.remove("image_url").orEmpty()
        val qipuId = extractQipuId(targetUrl) ?: extractQipuId(uri.toString())

        return CapturedShare(
            rawUri = uri.toString(),
            shareId = shareId,
            appName = appName,
            title = title,
            description = description,
            targetUrl = targetUrl,
            imageUrl = imageUrl,
            qipuId = qipuId,
            extraParams = decoded
        )
    }

    fun extractQipuId(input: String?): Long? {
        if (input.isNullOrBlank()) return null
        var s = input.trim()
        // If user pasted bare numeric QipuId (e.g. 80596147921)
        if (Regex("^\\d{6,16}$").matches(s)) {
            return s.toLongOrNull()
        }
        repeat(3) {
            val dec = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
            if (dec == s) return@repeat
            s = dec
        }
        val m1 = Regex("QipuId=(\\d+)", RegexOption.IGNORE_CASE).find(s)
        if (m1 != null) return m1.groupValues[1].toLongOrNull()
        val m2 = Regex("qqchess_invite_qipu-(\\d+)").find(s)
        if (m2 != null) return m2.groupValues[1].toLongOrNull()
        return null
    }

    fun extractFirstHttpUrl(text: String): String? {
        val regex = Regex("https?://[^\\s\"'<>]+")
        return regex.find(text)?.value
    }

    fun decodeBase64Safe(input: String): String {
        if (input.isBlank()) return ""
        val trimmed = input.trim().replace(' ', '+')
        return try {
            val bytes = Base64.decode(trimmed, Base64.DEFAULT)
            String(bytes, StandardCharsets.UTF_8)
        } catch (_: Throwable) {
            try {
                val bytes = Base64.decode(trimmed, Base64.URL_SAFE or Base64.NO_PADDING)
                String(bytes, StandardCharsets.UTF_8)
            } catch (_: Throwable) {
                input
            }
        }
    }
}
