package com.example.sniffer

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class SniffedMediaCategory(val wireValue: String, val label: String) {
    VIDEO("video", "Video"),
    STREAM("stream", "Stream"),
    AUDIO("audio", "Audio"),
    FILE("file", "File")
}

data class SniffedMediaItem(
    val id: String,
    val url: String,
    val mimeType: String,
    val fileName: String,
    val referer: String,
    val userAgent: String,
    val cookie: String,
    val tabId: String = "",
    val pageUrl: String = "",
    val pageTitle: String = "",
    val sizeBytes: Long = -1L,
    val category: SniffedMediaCategory = SniffedMediaCategory.FILE,
    val source: String = "sniffer",
    val timestamp: Long = System.currentTimeMillis()
) {
    fun toJson(sourceOverride: String? = null): JSONObject {
        val resolvedSource = sourceOverride ?: source
        val headersObj = JSONObject().apply {
            if (referer.isNotBlank()) put("Referer", referer)
            if (userAgent.isNotBlank()) put("User-Agent", userAgent)
            if (cookie.isNotBlank()) put("Cookie", cookie)
        }
        return JSONObject().apply {
            put("id", id)
            put("tabId", tabId)
            put("url", url)
            put("mimeType", mimeType)
            put("fileName", fileName)
            put("referer", referer)
            put("userAgent", userAgent)
            put("cookie", cookie)
            put("pageUrl", pageUrl)
            put("pageTitle", pageTitle)
            put("sizeBytes", sizeBytes)
            put("category", category.wireValue)
            put("source", resolvedSource)
            put("timestamp", timestamp)
            put("headers", headersObj)
        }
    }
}

data class BrowserTabOptions(
    val activate: Boolean = true,
    val userAgent: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val textZoom: Int? = null
) {
    companion object {
        fun fromJson(rawJson: String?): BrowserTabOptions {
            if (rawJson.isNullOrBlank()) return BrowserTabOptions()
            return try {
                val obj = JSONObject(rawJson)
                val headersMap = linkedMapOf<String, String>()
                obj.optJSONObject("headers")?.let { hdr ->
                    val keys = hdr.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = hdr.optString(k, "")
                        if (k.isNotBlank() && v.isNotBlank()) {
                            headersMap[k] = v
                        }
                    }
                }
                val textZoom = if (obj.has("textZoom") && !obj.isNull("textZoom")) {
                    obj.optInt("textZoom", 100).coerceIn(70, 200)
                } else {
                    null
                }
                BrowserTabOptions(
                    activate = obj.optBoolean("activate", true),
                    userAgent = obj.optString("userAgent", "").trim().takeIf { it.isNotEmpty() },
                    headers = headersMap,
                    textZoom = textZoom
                )
            } catch (_: Exception) {
                BrowserTabOptions()
            }
        }
    }
}

data class BrowserUserscript(
    val id: String,
    val code: String,
    val runAt: String = RUN_AT_DOCUMENT_END,
    val urlPattern: String = "*"
) {
    val isDocumentStart: Boolean
        get() = runAt.equals(RUN_AT_DOCUMENT_START, ignoreCase = true)

    private val compiledPatternRegex: Regex? by lazy {
        val pattern = urlPattern.trim()
        if (pattern.isEmpty() || pattern == "*" || pattern == "<all_urls>" || pattern == "*://*/*") {
            null
        } else {
            try {
                globToRegex(pattern)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun matchesUrl(url: String?): Boolean {
        val target = url?.trim().orEmpty()
        val pattern = urlPattern.trim()
        if (pattern.isEmpty() || pattern == "*" || pattern == "<all_urls>" || pattern == "*://*/*") {
            return target.startsWith("http://", ignoreCase = true) ||
                target.startsWith("https://", ignoreCase = true) ||
                target.isEmpty()
        }
        if (target.isEmpty()) return false
        return compiledPatternRegex?.containsMatchIn(target) ?: false
    }

    /**
     * Wraps the userscript with a fast URL pattern guard and safe try/catch so it can be
     * registered globally at document_start via WebViewCompat.addDocumentStartJavaScript.
     */
    fun buildGuardedJs(): String {
        val pattern = urlPattern.trim()
        val isWildcardAll = pattern.isEmpty() || pattern == "*" || pattern == "<all_urls>" || pattern == "*://*/*"
        if (isWildcardAll) {
            return "(function(){try{\n$code\n}catch(__uErr){console.error('[Userscript:${id.replace("'", "")}]',__uErr);}})();"
        }
        val regexLiteral = globToJsRegexSource(pattern)
        val escapedRegex = JSONObject.quote(regexLiteral)
        return """
            (function(){
                try {
                    var __re = new RegExp($escapedRegex, 'i');
                    if (!__re.test(window.location.href || '')) return;
                    $code
                } catch(__uErr) {
                    console.error('[Userscript:${id.replace("'", "")}]', __uErr);
                }
            })();
        """.trimIndent()
    }

    companion object {
        const val RUN_AT_DOCUMENT_START = "document_start"
        const val RUN_AT_DOCUMENT_END = "document_end"

        fun parseListJson(scriptsJson: String?): List<BrowserUserscript> {
            if (scriptsJson.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(scriptsJson.trim())
                val out = mutableListOf<BrowserUserscript>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val code = obj.optString("code", "")
                    if (code.isBlank()) continue
                    val id = obj.optString("id", "").trim().ifBlank { "script_$i" }
                    val rawRunAt = obj.optString("runAt", RUN_AT_DOCUMENT_END).trim().lowercase(Locale.US)
                    val runAt = if (rawRunAt == RUN_AT_DOCUMENT_START) RUN_AT_DOCUMENT_START else RUN_AT_DOCUMENT_END
                    val urlPattern = obj.optString("urlPattern", "*").trim().ifBlank { "*" }
                    out.add(BrowserUserscript(id = id, code = code, runAt = runAt, urlPattern = urlPattern))
                }
                out
            } catch (_: Exception) {
                emptyList()
            }
        }

        internal fun globToJsRegexSource(glob: String): String {
            val sb = StringBuilder("^")
            for (ch in glob) {
                when (ch) {
                    '*' -> sb.append(".*")
                    '?' -> sb.append(".")
                    '\\', '.', '+', '^', '$', '(', ')', '[', ']', '{', '}', '|' -> {
                        sb.append('\\').append(ch)
                    }
                    else -> sb.append(ch)
                }
            }
            sb.append("$")
            return sb.toString()
        }

        private fun globToRegex(glob: String): Regex {
            return Regex(globToJsRegexSource(glob), RegexOption.IGNORE_CASE)
        }
    }
}
