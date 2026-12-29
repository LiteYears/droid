package com.adetkov.droid

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/**
 * A user-configured OpenAI-compatible provider wired into OpenCode (`~/.config/opencode/opencode.json`).
 * The API key is NOT stored here; it lives only in OpenCode's `~/.local/share/opencode/auth.json` (mode 0600).
 */
data class CustomProvider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val models: List<String> = emptyList(),
)

/** Common OpenAI-compatible endpoints offered as quick-fill presets. */
data class ProviderPreset(val id: String, val name: String, val baseUrl: String)

val PROVIDER_PRESETS = listOf(
    ProviderPreset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1"),
    ProviderPreset("groq", "Groq", "https://api.groq.com/openai/v1"),
    ProviderPreset("deepseek", "DeepSeek", "https://api.deepseek.com/v1"),
    ProviderPreset("together", "Together", "https://api.together.xyz/v1"),
    ProviderPreset("ollama", "Ollama", "http://localhost:11434/v1"),
    ProviderPreset("lmstudio", "LM Studio", "http://localhost:1234/v1"),
)

private val PROVIDER_ID_BAD = Regex("[^a-z0-9._-]+")
private val PROVIDER_ID_OK = Regex("[a-z0-9][a-z0-9._-]{0,40}")

/** Turns a display name or id into a valid OpenCode provider id. */
internal fun slugifyProviderId(raw: String): String =
    raw.trim().lowercase().replace(PROVIDER_ID_BAD, "-").trim('-', '.', '_').take(40)

internal fun isValidProviderId(id: String): Boolean = PROVIDER_ID_OK.matches(id)

/** Trims whitespace and trailing slashes from an API base URL. */
internal fun normalizeBaseUrl(raw: String): String = raw.trim().trimEnd('/')

internal fun isValidBaseUrl(url: String): Boolean = runCatching {
    val uri = URI(url)
    (uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrBlank()
}.getOrDefault(false)

/**
 * Parses model IDs from an OpenAI-compatible `/models` response.
 * Supports `{"data":[{"id":"..."}]}`, `{"models":[{"id":"..."}]}`, and a top-level JSON array.
 */
internal fun parseOpenAiModels(body: String): List<String> {
    val trimmed = body.trim()
    val arr: JSONArray = when {
        trimmed.startsWith("[") -> JSONArray(trimmed)
        trimmed.startsWith("{") -> {
            val obj = JSONObject(trimmed)
            obj.optJSONArray("data") ?: obj.optJSONArray("models") ?: JSONArray()
        }
        else -> JSONArray()
    }
    val seen = LinkedHashSet<String>()
    for (i in 0 until arr.length()) {
        val item = arr.opt(i)
        val id = when (item) {
            is JSONObject -> item.optString("id").ifBlank { item.optString("name") }
            is String -> item
            else -> ""
        }.trim()
        if (id.isNotEmpty()) seen.add(id)
    }
    return seen.sorted()
}

/**
 * Fetches available models from an OpenAI-compatible endpoint (`GET {baseUrl}/models`).
 * Falls back to `{baseUrl}/v1/models` on HTTP 404 when the base URL does not already end with `/v1`.
 * Returns the resolved base URL (in case `/v1` was appended) and the sorted model ID list.
 */
fun fetchOpenAiModels(rawBaseUrl: String, apiKey: String): Pair<String, List<String>> {
    val base = normalizeBaseUrl(rawBaseUrl)
    if (!isValidBaseUrl(base)) throw IOException("Enter a valid http:// or https:// base URL.")
    val key = apiKey.trim()

    fun get(url: String): Pair<Int, String> {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("Accept", "application/json")
        if (key.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $key")
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }

    var resolvedBase = base
    var (code, body) = get("$base/models")
    if (code == 404 && !base.endsWith("/v1")) {
        val altBase = "$base/v1"
        val alt = get("$altBase/models")
        if (alt.first in 200..299) {
            resolvedBase = altBase
            code = alt.first
            body = alt.second
        }
    }
    if (code !in 200..299) {
        val msg = runCatching {
            val obj = JSONObject(body)
            obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
        }.getOrNull()
        throw IOException(if (msg != null) "HTTP $code: $msg" else "HTTP $code from $resolvedBase/models")
    }
    val models = runCatching { parseOpenAiModels(body) }.getOrElse {
        throw IOException("Could not parse model list from $resolvedBase/models")
    }
    return resolvedBase to models
}

internal fun encodeCustomProviders(list: List<CustomProvider>): String {
    val arr = JSONArray()
    list.forEach { p ->
        val obj = JSONObject()
            .put("id", p.id)
            .put("name", p.name)
            .put("baseUrl", p.baseUrl)
            .put("models", JSONArray(p.models))
        arr.put(obj)
    }
    return arr.toString()
}

internal fun decodeCustomProviders(json: String?): List<CustomProvider> {
    if (json.isNullOrBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(json)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val baseUrl = obj.optString("baseUrl").trim()
                if (id.isEmpty() || baseUrl.isEmpty()) continue
                val name = obj.optString("name").ifBlank { id }
                val modelsArr = obj.optJSONArray("models") ?: JSONArray()
                val models = buildList {
                    for (j in 0 until modelsArr.length()) {
                        modelsArr.optString(j).trim().takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
                add(CustomProvider(id, name, baseUrl, models))
            }
        }
    }.getOrDefault(emptyList())
}
