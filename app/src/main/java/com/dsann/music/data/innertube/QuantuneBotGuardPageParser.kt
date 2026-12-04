package com.dsann.music.data.innertube

import android.net.Uri
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Parses the page-bound BotGuard attestation used by current YouTube web playback.
 *
 * The challenge is deliberately read from the requested video's watch page: the old
 * /api/jnn/v1/Create bootstrap challenge is not equivalent to the page-bound challenge
 * that WEB_REMIX now expects.
 */
internal object QuantuneBotGuardPageParser {
    private const val MAX_WATCH_PAGE_CHARS = 4 * 1024 * 1024
    private const val MAX_ATTESTATION_CHARS = 1024 * 1024
    private const val MAX_INTERPRETER_CHARS = 8 * 1024 * 1024

    data class PageContext(
        val attestationJson: String,
        val eventId: String
    )

    fun parsePage(html: String): PageContext {
        require(html.isNotBlank()) { "YouTube watch page is empty" }
        require(html.length <= MAX_WATCH_PAGE_CHARS) { "YouTube watch page exceeded its size limit" }

        val attestation = extractYtAtN(html)
            ?: extractYtAtR(html)
            ?: throw IllegalStateException("YouTube watch page did not contain a BotGuard attestation challenge")

        val eventId = extractEventId(html)
            ?: throw IllegalStateException("YouTube watch page did not contain a BotGuard event ID")

        return PageContext(attestation, eventId)
    }

    fun interpreterUrl(attestationJson: String): String {
        val challenge = parseChallenge(attestationJson)
        val wrapped = challenge.getAsJsonObject("interpreterUrl")
            ?.get("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("BotGuard attestation did not include an interpreter URL")

        val normalized = if (wrapped.startsWith("//")) "https:$wrapped" else wrapped
        requireTrustedInterpreterUrl(normalized)
        return normalized
    }

    fun buildChallengeData(attestationJson: String, interpreterJavascript: String): String {
        require(interpreterJavascript.isNotBlank()) { "BotGuard interpreter was empty" }
        require(interpreterJavascript.length <= MAX_INTERPRETER_CHARS) {
            "BotGuard interpreter exceeded its size limit"
        }

        val root = JsonParser.parseString(attestationJson).asJsonObject
        val challenge = root.getAsJsonObject("bgChallenge")
            ?: throw IllegalStateException("BotGuard attestation did not include bgChallenge")

        val trustedUrl = challenge.getAsJsonObject("interpreterUrl")
            ?.get("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue")
            ?: throw IllegalStateException("BotGuard attestation did not include the trusted interpreter URL")

        val interpreter = JsonObject().apply {
            addProperty("privateDoNotAccessOrElseSafeScriptWrappedValue", interpreterJavascript)
            add("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue", trustedUrl)
        }

        val required = listOf("interpreterHash", "program", "globalName")
        required.forEach { field ->
            require(challenge.has(field) && !challenge.get(field).isJsonNull) {
                "BotGuard challenge is missing $field"
            }
        }

        return JsonObject().apply {
            add("interpreterJavascript", interpreter)
            add("interpreterHash", challenge.get("interpreterHash"))
            add("program", challenge.get("program"))
            add("globalName", challenge.get("globalName"))
        }.toString()
    }

    private fun parseChallenge(attestationJson: String): JsonObject {
        require(attestationJson.length <= MAX_ATTESTATION_CHARS) {
            "BotGuard attestation exceeded its size limit"
        }
        val root = JsonParser.parseString(attestationJson).asJsonObject
        return root.getAsJsonObject("bgChallenge")
            ?: throw IllegalStateException("BotGuard attestation did not include bgChallenge")
    }

    private fun requireTrustedInterpreterUrl(value: String) {
        val uri = Uri.parse(value)
        val host = uri.host.orEmpty().lowercase()
        val path = uri.path.orEmpty()
        val trustedHost = host == "www.google.com" || host == "www.gstatic.com"
        val trustedPath = path == "/botguard.js" ||
            (host == "www.google.com" && Regex("^/js/th/[A-Za-z0-9_-]{20,256}\\.js$").matches(path))

        require(
            uri.scheme.equals("https", ignoreCase = true) &&
                (uri.port == -1 || uri.port == 443) &&
                trustedHost &&
                trustedPath &&
                uri.userInfo == null
        ) { "BotGuard returned an untrusted interpreter URL" }
    }

    private data class JavaScriptScan(
        val value: String?,
        val end: Int
    )

    private fun extractYtAtN(page: String): String? {
        val marker = Regex("""window\s*\.\s*ytAtN""")
        var offset = 0
        while (offset < page.length) {
            val match = marker.find(page, offset) ?: return null
            val scan = extractYtAtNCall(page, match.range.last + 1)
            validateAttestation(scan.value)?.let { return it }
            offset = maxOf(scan.end, match.range.last + 1)
        }
        return null
    }

    /**
     * YouTube may put non-object arguments before the wrapper carrying R.
     * Scan the call while respecting quoted strings, then read its first object argument.
     */
    private fun extractYtAtNCall(page: String, callEnd: Int): JavaScriptScan {
        val open = page.indexOf('(', callEnd)
        if (open < 0) return JavaScriptScan(null, page.length)

        var position = open + 1
        var quote: Char? = null
        var escaped = false
        while (position < page.length) {
            val ch = page[position]
            if (quote != null) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == quote) {
                    quote = null
                }
            } else {
                when (ch) {
                    '"', '\'' -> quote = ch
                    '{' -> break
                    ')' -> return JavaScriptScan(null, position + 1)
                }
            }
            position++
        }
        if (position >= page.length) return JavaScriptScan(null, page.length)

        val wrapper = extractJavaScriptObject(page, position)
            ?: return JavaScriptScan(null, page.length)
        return JavaScriptScan(extractRawChallenge(wrapper), position + wrapper.length)
    }

    private fun extractRawChallenge(wrapper: String): String? {
        val key = Regex("""(?:["']R["']|\bR)\s*:""").find(wrapper) ?: return null
        var position = key.range.last + 1
        while (position < wrapper.length && wrapper[position].isWhitespace()) position++
        return when (wrapper.getOrNull(position)) {
            '{' -> extractJavaScriptObject(wrapper, position)
            '"', '\'' -> decodeJavaScriptString(wrapper, position)
            else -> null
        }
    }

    private fun extractYtAtR(page: String): String? {
        val marker = Regex("""window\s*\.\s*ytAtR""").find(page) ?: return null
        val equals = page.indexOf('=', marker.range.last + 1)
        if (equals < 0) return null
        var position = equals + 1
        while (position < page.length && page[position].isWhitespace()) position++
        return validateAttestation(decodeJavaScriptString(page, position))
    }

    private fun extractEventId(page: String): String? {
        val marker = Regex("""ytcfg\s*\.\s*set""")
        var offset = 0
        while (offset < page.length) {
            val match = marker.find(page, offset) ?: return null
            val open = page.indexOf('(', match.range.last + 1)
            if (open < 0) return null
            val rawConfig = extractJavaScriptObject(page, open + 1)
            offset = open + 1
            if (rawConfig.isNullOrBlank()) continue

            val eventId = runCatching {
                JsonParser.parseString(rawConfig).asJsonObject
                    .get("EVENT_ID")
                    ?.takeIf { it.isJsonPrimitive }
                    ?.asString
            }.getOrNull()

            if (!eventId.isNullOrBlank() && eventId.length <= 1024) return eventId
        }
        return null
    }

    private fun validateAttestation(raw: String?): String? = runCatching {
        if (raw.isNullOrBlank() || raw.length > MAX_ATTESTATION_CHARS) return@runCatching null
        val root = JsonParser.parseString(raw).asJsonObject
        if (root.getAsJsonObject("bgChallenge") == null) return@runCatching null
        root.toString()
    }.getOrNull()

    /**
     * Reads one balanced JavaScript object, ignoring braces inside quoted strings.
     * This avoids fragile greedy regexes against the multi-megabyte watch page.
     */
    private fun extractJavaScriptObject(source: String, start: Int): String? {
        var position = start
        while (position < source.length && source[position].isWhitespace()) position++
        if (source.getOrNull(position) != '{') return null

        val begin = position
        var depth = 0
        var quote: Char? = null
        var escaped = false

        while (position < source.length) {
            val ch = source[position++]
            if (quote != null) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == quote) {
                    quote = null
                }
                continue
            }

            when (ch) {
                '"', '\'' -> quote = ch
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(begin, position)
                }
            }
        }
        return null
    }

    private fun decodeJavaScriptString(source: String, start: Int): String? {
        var position = start
        val quote = source.getOrNull(position) ?: return null
        if (quote != '"' && quote != '\'') return null
        position++

        val decoded = StringBuilder()
        while (position < source.length) {
            val ch = source[position++]
            if (ch == quote) return decoded.toString()
            if (ch != '\\') {
                decoded.append(ch)
                continue
            }
            if (position >= source.length) return null

            when (val escaped = source[position++]) {
                '\'', '"', '\\', '/' -> decoded.append(escaped)
                'b' -> decoded.append('\b')
                'f' -> decoded.append('\u000c')
                'n' -> decoded.append('\n')
                'r' -> decoded.append('\r')
                't' -> decoded.append('\t')
                'u', 'x' -> {
                    val digits = if (escaped == 'u') 4 else 2
                    if (position + digits > source.length) return null
                    val code = source.substring(position, position + digits).toIntOrNull(16) ?: return null
                    decoded.append(code.toChar())
                    position += digits
                }
                '\n' -> Unit
                else -> decoded.append(escaped)
            }
        }
        return null
    }
}
