package com.freeslot.app.engine

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class BindConfig(
    val endpoint: String,
    val token: String,
    val pageUrl: String = "",
)

@Serializable
private data class JsonBindPayload(
    val endpoint: String = "",
    val syncEndpoint: String = "",
    val token: String = "",
    val page: String = "",
    val scheduleUrl: String = "",
)

object BindUriParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(rawInput: String): BindConfig? {
        val text = rawInput.trim()
        if (text.isEmpty()) return null

        // 1. JSON payload fallback
        if (text.startsWith("{") && text.endsWith("}")) {
            return runCatching {
                val obj = json.decodeFromString<JsonBindPayload>(text)
                val ep = (obj.endpoint.ifBlank { obj.syncEndpoint }).trim()
                val tok = obj.token.trim()
                val pg = (obj.page.ifBlank { obj.scheduleUrl }).trim()
                if (isValidHttpUrl(ep) && tok.isNotEmpty()) BindConfig(ep, tok, pg) else null
            }.getOrNull()
        }

        // 2. freeslot://bind?endpoint=...&token=...&page=...
        return runCatching {
            val uri = URI(text)
            if (!uri.scheme.equals("freeslot", ignoreCase = true)) return null
            val query = uri.rawQuery ?: return null
            val params = mutableMapOf<String, String>()
            for (pair in query.split("&")) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                val k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name())
                val v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
                params[k] = v
            }
            val ep = params["endpoint"]?.trim().orEmpty()
            val tok = params["token"]?.trim().orEmpty()
            val pg = params["page"]?.trim().orEmpty()
            if (isValidHttpUrl(ep) && tok.isNotEmpty()) {
                BindConfig(endpoint = ep, token = tok, pageUrl = pg)
            } else {
                null
            }
        }.getOrNull()
    }

    fun derivePingEndpoint(syncEndpoint: String): String {
        val clean = syncEndpoint.trim().trimEnd('/')
        return if (clean.endsWith("/sync")) {
            clean.removeSuffix("/sync") + "/ping"
        } else {
            "$clean/ping"
        }
    }

    fun deriveInboxEndpoint(syncEndpoint: String): String {
        val clean = syncEndpoint.trim().trimEnd('/')
        return if (clean.endsWith("/sync")) {
            clean.removeSuffix("/sync") + "/inbox"
        } else {
            "$clean/inbox"
        }
    }

    fun isValidHttpUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("https://") || lower.startsWith("http://")
    }
}
