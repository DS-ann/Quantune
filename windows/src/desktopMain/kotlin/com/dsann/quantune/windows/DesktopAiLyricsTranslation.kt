package com.dsann.quantune.windows

import com.dsann.music.data.lyrics.LyricLine
import com.google.gson.*
import com.sun.jna.platform.win32.Crypt32Util
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.prefs.Preferences

data class DesktopAiLyricsTranslationSettings(
    val provider: String = "OpenRouter",
    val model: String = "~google/gemini-flash-latest",
    val customEndpoint: String = "",
    val targetLanguage: String = "English",
    val mode: String = "Literal",
    val deeplFormality: String = "default",
    val systemPrompt: String = "",
    val enabled: Boolean = true
) {
    fun endpoint(): String = if (provider == "Custom") customEndpoint.trim()
    else DesktopAiLyricsTranslationCatalog.endpointFor(provider)
}

object DesktopAiLyricsTranslationCatalog {
    val providers = listOf(
        "OpenRouter", "OpenAI", "Perplexity", "Claude", "Gemini",
        "xAI", "Mistral", "Inception", "DeepL", "Custom"
    )

    private val endpoints = mapOf(
        "OpenRouter" to "https://openrouter.ai/api/v1/chat/completions",
        "OpenAI" to "https://api.openai.com/v1/chat/completions",
        "Perplexity" to "https://api.perplexity.ai/chat/completions",
        "Claude" to "https://api.anthropic.com/v1/messages",
        "Gemini" to "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        "xAI" to "https://api.x.ai/v1/chat/completions",
        "Mistral" to "https://api.mistral.ai/v1/chat/completions",
        "Inception" to "https://api.inceptionlabs.ai/v1/chat/completions",
        "DeepL" to "https://api.deepl.com/v2/translate"
    )

    private val models = mapOf(
        "OpenRouter" to listOf("~google/gemini-flash-latest", "google/gemini-3.8-flash", "openai/gpt-oss-120b"),
        "OpenAI" to listOf("gpt-5.6-sol", "gpt-5.5-2026-04-23", "gpt-5.4-2026-03-05"),
        "Perplexity" to listOf("sonar", "sonar-pro", "sonar-reasoning-pro"),
        "Claude" to listOf("claude-sonnet-5", "claude-haiku-4-5-20251001"),
        "Gemini" to listOf("gemini-flash-latest", "gemini-flash-lite-latest", "gemini-pro-latest"),
        "xAI" to listOf("grok-4.3", "grok-4.1-fast"),
        "Mistral" to listOf("mistral-large-latest", "mistral-small-latest"),
        "Inception" to listOf("mercury-2"),
        "DeepL" to emptyList(),
        "Custom" to emptyList()
    )

    private val helpUrls = mapOf(
        "OpenRouter" to "https://openrouter.ai/keys",
        "OpenAI" to "https://platform.openai.com/api-keys",
        "Perplexity" to "https://www.perplexity.ai/settings/api",
        "Claude" to "https://console.anthropic.com/settings/keys",
        "Gemini" to "https://aistudio.google.com/apikey",
        "xAI" to "https://console.x.ai",
        "Mistral" to "https://console.mistral.ai/api-keys/",
        "Inception" to "https://platform.inceptionlabs.ai/",
        "DeepL" to "https://www.deepl.com/pro-api"
    )

    fun endpointFor(provider: String): String = endpoints[provider].orEmpty()
    fun modelsFor(provider: String): List<String> = models[provider].orEmpty()
    fun defaultModelFor(provider: String): String = modelsFor(provider).firstOrNull().orEmpty()
    fun keyHelpUrl(provider: String): String = helpUrls[provider].orEmpty()
    fun isValidProvider(provider: String): Boolean = provider in providers
    fun secretName(provider: String): String =
        "lyrics_ai_key_" + provider.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_")
}

object DesktopAiLyricsTranslationSettingsStore {
    private val prefs = Preferences.userRoot().node("com/dsann/quantune/windows/lyricsTranslation")

    fun load(): DesktopAiLyricsTranslationSettings {
        val savedProvider = prefs.get("provider", "OpenRouter")
        val provider = savedProvider.takeIf(DesktopAiLyricsTranslationCatalog::isValidProvider) ?: "OpenRouter"
        val defaultModel = DesktopAiLyricsTranslationCatalog.defaultModelFor(provider)
        val oldModel = prefs.get("model", defaultModel)
        val model = if (provider == "OpenRouter" && oldModel == "google/gemini-2.5-flash-lite") {
            defaultModel
        } else oldModel
        return DesktopAiLyricsTranslationSettings(
            provider = provider,
            model = model,
            customEndpoint = prefs.get("customEndpoint", ""),
            targetLanguage = prefs.get("targetLanguage", "English"),
            mode = prefs.get("mode", "Literal"),
            deeplFormality = prefs.get("deeplFormality", "default"),
            systemPrompt = prefs.get("systemPrompt", ""),
            enabled = prefs.getBoolean("enabled", true)
        )
    }

    fun save(settings: DesktopAiLyricsTranslationSettings) {
        require(DesktopAiLyricsTranslationCatalog.isValidProvider(settings.provider))
        prefs.put("provider", settings.provider)
        prefs.put("model", settings.model.take(300))
        prefs.put("customEndpoint", settings.customEndpoint.take(2000))
        prefs.put("targetLanguage", settings.targetLanguage.trim().take(80))
        prefs.put("mode", settings.mode.takeIf { it == "Literal" || it == "Transcribed" } ?: "Literal")
        prefs.put("deeplFormality", settings.deeplFormality.takeIf { it in setOf("default", "more", "less") } ?: "default")
        prefs.put("systemPrompt", settings.systemPrompt.take(8000))
        prefs.putBoolean("enabled", settings.enabled)
        prefs.flush()
    }
}

/** API credentials are protected per Windows user with DPAPI, not stored as plaintext preferences. */
object DesktopAiLyricsTranslationSecretStore {
    private const val UI_FORBIDDEN = 0x1
    private val prefs = Preferences.userRoot().node("com/dsann/quantune/windows/lyricsTranslationSecrets")

    fun hasKey(provider: String): Boolean = read(provider).isNotBlank()

    @Synchronized
    fun save(provider: String, key: String) {
        check(isWindows()) { "Encrypted lyrics API-key storage is available on Windows only." }
        val value = key.trim()
        require(value.isNotBlank()) { "Enter an API key first." }
        require(value.length <= 4096) { "The API key is too long." }
        val plain = value.toByteArray(StandardCharsets.UTF_8)
        val entropy = entropy(provider)
        var encrypted: ByteArray? = null
        try {
            encrypted = Crypt32Util.cryptProtectData(
                plain, entropy, UI_FORBIDDEN, "Quantune lyrics translation credential", null
            )
            prefs.put(DesktopAiLyricsTranslationCatalog.secretName(provider), Base64.getEncoder().encodeToString(encrypted))
            prefs.flush()
        } finally {
            plain.fill(0)
            entropy.fill(0)
            encrypted?.fill(0)
        }
    }

    @Synchronized
    fun read(provider: String): String {
        if (!isWindows()) return ""
        val name = DesktopAiLyricsTranslationCatalog.secretName(provider)
        val encoded = prefs.get(name, null) ?: return ""
        val encrypted = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull() ?: run {
            clear(provider)
            return ""
        }
        val entropy = entropy(provider)
        return try {
            val plain = Crypt32Util.cryptUnprotectData(encrypted, entropy, UI_FORBIDDEN, null)
            try { String(plain, StandardCharsets.UTF_8) } finally { plain.fill(0) }
        } catch (_: Throwable) {
            clear(provider)
            ""
        } finally {
            encrypted.fill(0)
            entropy.fill(0)
        }
    }

    @Synchronized
    fun clear(provider: String) {
        runCatching {
            prefs.remove(DesktopAiLyricsTranslationCatalog.secretName(provider))
            prefs.flush()
        }
    }

    private fun entropy(provider: String) =
        ("com.dsann.quantune.windows.lyrics-ai.v1." + provider).toByteArray(StandardCharsets.UTF_8)

    private fun isWindows() =
        System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
}

object DesktopAiLyricsTranslationService {
    private const val MAX_SOURCE_LENGTH = 24_000
    private const val MAX_RESPONSE_CHARS = 2_000_000
    private const val MAX_ATTEMPTS = 3
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 90_000

    fun translate(sourceText: String, settings: DesktopAiLyricsTranslationSettings, apiKey: String): String {
        val source = sourceText.replace("\r\n", "\n").replace('\r', '\n')
        require(source.isNotBlank()) { "There are no lyrics available to translate." }
        require(source.length <= MAX_SOURCE_LENGTH) { "These lyrics are too long for one request." }
        require(settings.targetLanguage.isNotBlank()) { "Enter a target language." }
        if (settings.provider != "DeepL") require(settings.model.isNotBlank()) { "Enter a model ID." }
        require(apiKey.isNotBlank()) { "Save an API key for the selected provider first." }
        return when (settings.provider) {
            "DeepL" -> translateDeepL(source, settings, apiKey)
            "Claude" -> translateClaude(source, settings, apiKey)
            else -> translateChatCompletions(source, settings, apiKey)
        }
    }

    private fun translateChatCompletions(
        source: String,
        settings: DesktopAiLyricsTranslationSettings,
        apiKey: String
    ): String {
        val endpoint = validatedEndpoint(settings.endpoint())
        val count = source.split('\n').size
        val prompts = prompts(source, settings)
        val body = JsonObject().apply {
            addProperty("model", settings.model.trim())
            add("messages", JsonArray().apply {
                add(JsonObject().apply { addProperty("role", "system"); addProperty("content", prompts.first) })
                add(JsonObject().apply { addProperty("role", "user"); addProperty("content", prompts.second) })
            })
            val tokenLimit = (count * 100).coerceIn(1000, 8000)
            if (endpoint.contains("api.openai.com", true)) addProperty("max_completion_tokens", tokenLimit)
            else {
                addProperty("temperature", 0.2)
                addProperty("max_tokens", tokenLimit)
            }
        }
        val response = post(endpoint, body, mapOf("Authorization" to "Bearer " + apiKey.trim()))
        val message = response.array("choices")?.firstOrNull()?.asObject()?.obj("message")
            ?: throw IllegalStateException("The provider returned no completion.")
        val text = extractText(message.get("content"))
        require(text.isNotBlank()) { "The provider returned an empty translation." }
        return parseTranslatedLines(text, count).joinToString("\n")
    }

    private fun translateClaude(
        source: String,
        settings: DesktopAiLyricsTranslationSettings,
        apiKey: String
    ): String {
        val count = source.split('\n').size
        val prompts = prompts(source, settings)
        val body = JsonObject().apply {
            addProperty("model", settings.model.trim())
            addProperty("max_tokens", (count * 100).coerceIn(1000, 8000))
            addProperty("system", prompts.first)
            add("messages", JsonArray().apply {
                add(JsonObject().apply { addProperty("role", "user"); addProperty("content", prompts.second) })
            })
        }
        val response = post(
            validatedEndpoint(settings.endpoint()),
            body,
            mapOf("x-api-key" to apiKey.trim(), "anthropic-version" to "2023-06-01")
        )
        val contentBlocks = response.array("content")
            ?: throw IllegalStateException("Claude returned no message content.")
        val text = buildString {
            for (index in 0 until contentBlocks.size()) {
                val item = contentBlocks.get(index).asObject() ?: continue
                if (item.string("type") == "text") append(item.string("text").orEmpty())
            }
        }
        require(text.isNotBlank()) { "Claude returned an empty translation." }
        return parseTranslatedLines(text, count).joinToString("\n")
    }

    private fun translateDeepL(
        source: String,
        settings: DesktopAiLyricsTranslationSettings,
        apiKey: String
    ): String {
        val lines = source.split('\n')
        val output = MutableList(lines.size) { "" }
        val indexes = lines.indices.filter { lines[it].isNotBlank() }
        require(indexes.isNotEmpty()) { "There are no non-empty lyric lines to translate." }
        val endpoint = if (apiKey.trim().endsWith(":fx")) "https://api-free.deepl.com/v2/translate"
        else "https://api.deepl.com/v2/translate"
        indexes.chunked(50).forEach { chunk ->
            val body = JsonObject().apply {
                add("text", JsonArray().apply { chunk.forEach { add(lines[it]) } })
                addProperty("target_lang", deepLLanguageCode(settings.targetLanguage))
                addProperty("preserve_formatting", true)
                if (settings.deeplFormality != "default") addProperty("formality", settings.deeplFormality)
            }
            val translations = post(
                endpoint, body, mapOf("Authorization" to "DeepL-Auth-Key " + apiKey.trim())
            ).array("translations") ?: throw IllegalStateException("DeepL returned no translations.")
            require(translations.size() >= chunk.size) { "DeepL returned fewer translations than requested." }
            chunk.forEachIndexed { index, sourceIndex ->
                output[sourceIndex] = translations[index].asObject()?.string("text").orEmpty()
            }
        }
        return output.joinToString("\n")
    }

    private fun prompts(source: String, settings: DesktopAiLyricsTranslationSettings): Pair<String, String> {
        val count = source.split('\n').size
        val defaultPrompt = (
            "You are a precise song-lyrics translation assistant. Return only a JSON object " +
                "with the shape {\"lines\":[\"line 1\",\"line 2\"]}. The array must contain exactly " +
                count + " string entries. Preserve empty lines. Do not add commentary or markdown."
            )
        val system = settings.systemPrompt.trim().takeIf { it.isNotBlank() }
            ?.replace("{lineCount}", count.toString()) ?: defaultPrompt
        val task = if (settings.mode == "Transcribed") {
            "Transcribe each line phonetically into the native writing system for " +
                settings.targetLanguage + ". Do not translate the meaning. Keep one output line per input line."
        } else {
            "Translate every lyric line naturally into " + settings.targetLanguage +
                ". Preserve meaning, tone, names, repetitions, punctuation and poetic flow. Keep one output line per input line."
        }
        val user = task + "\nReturn JSON with exactly " + count +
            " strings in the lines array. Preserve blank lines.\n\nLyrics:\n" + source
        return system to user
    }

    private fun post(endpoint: String, body: JsonObject, headers: Map<String, String>): JsonObject {
        var lastError: Exception? = null
        for (attempt in 0 until MAX_ATTEMPTS) {
            try {
                val connection = URL(endpoint).openConnection() as? HttpURLConnection
                    ?: throw IllegalArgumentException("The translation endpoint must use HTTP or HTTPS.")
                try {
                    connection.requestMethod = "POST"
                    connection.connectTimeout = CONNECT_TIMEOUT_MS
                    connection.readTimeout = READ_TIMEOUT_MS
                    connection.doOutput = true
                    connection.useCaches = false
                    connection.instanceFollowRedirects = false
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("User-Agent", "Quantune-Windows")
                    headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                    connection.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val response = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { reader ->
                        val text = StringBuilder()
                        val buffer = CharArray(8192)
                        while (true) {
                            val read = reader.read(buffer)
                            if (read < 0) break
                            require(text.length + read <= MAX_RESPONSE_CHARS) {
                                "The translation provider returned an oversized response."
                            }
                            text.append(buffer, 0, read)
                        }
                        text.toString()
                    }.orEmpty()
                    if (code in 200..299) {
                        return try { JsonParser.parseString(response).asJsonObject }
                        catch (_: Exception) { throw IllegalStateException("The provider returned invalid JSON.") }
                    }
                    val error = IllegalStateException(providerError(response, code))
                    if (code != 429 && code < 500) throw error
                    lastError = error
                } finally {
                    connection.disconnect()
                }
            } catch (error: Exception) {
                if (error.message?.startsWith("Translation failed (HTTP 4") == true &&
                    !error.message.orEmpty().contains("HTTP 429")
                ) throw error
                lastError = error
            }
            if (attempt < MAX_ATTEMPTS - 1) {
                try { Thread.sleep(1000L * (attempt + 1)) }
                catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IllegalStateException("Lyrics translation was cancelled.")
                }
            }
        }
        throw lastError ?: IllegalStateException("Translation failed after multiple attempts.")
    }

    private fun providerError(response: String, code: Int): String {
        val detail = runCatching {
            val root = JsonParser.parseString(response).asJsonObject
            val error = root.get("error")
            if (error?.isJsonObject == true) {
                error.asJsonObject.string("message") ?: error.asJsonObject.string("type").orEmpty()
            } else error?.asString ?: root.string("message").orEmpty()
        }.getOrDefault("")
        return if (detail.isNotBlank()) "Translation failed (HTTP $code): " + detail.take(600)
        else "Translation failed (HTTP $code). Check the provider, model ID and API key."
    }

    internal fun parseTranslatedLines(content: String, expectedCount: Int): List<String> {
        require(expectedCount in 1..10000)
        val fence = String(charArrayOf(96.toChar(), 96.toChar(), 96.toChar()))
        val cleaned = content.replace(fence + "json", "", true).replace(fence, "").trim()
        val candidates = buildList {
            add(cleaned)
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            if (start >= 0 && end > start) add(cleaned.substring(start, end + 1))
            val arrayStart = cleaned.indexOf('[')
            val arrayEnd = cleaned.lastIndexOf(']')
            if (arrayStart >= 0 && arrayEnd > arrayStart) add(cleaned.substring(arrayStart, arrayEnd + 1))
        }
        var parsed: List<String>? = null
        for (candidate in candidates) {
            parsed = runCatching {
                val json = JsonParser.parseString(candidate)
                val array = when {
                    json.isJsonArray -> json.asJsonArray
                    json.isJsonObject -> json.asJsonObject.array("lines")
                        ?: json.asJsonObject.array("translations")
                    else -> null
                } ?: return@runCatching null
                array.map { item -> if (item.isJsonNull) "" else item.asString }
            }.getOrNull()
            if (parsed != null) break
        }
        if (parsed == null) {
            parsed = cleaned.lines().map {
                it.trim().replace(Regex("^\\d+[.)]\\s*"), "").replace(Regex("^-\\s*"), "")
            }.takeIf { it.isNotEmpty() }
        }
        val result = parsed ?: throw IllegalStateException("Could not parse the translation response.")
        return result.take(expectedCount) + List((expectedCount - result.size).coerceAtLeast(0)) { "" }
    }

    fun mapToSyncedLines(original: List<LyricLine>, translatedText: String): List<LyricLine> {
        val translated = translatedText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        return original.mapIndexed { index, line ->
            val fallback = line.content.ifBlank { line.words.joinToString("") { it.text } }
            line.copy(
                content = translated.getOrNull(index)?.takeIf { it.isNotBlank() } ?: fallback,
                isWordByWord = false,
                words = emptyList(),
                backgroundContent = null,
                backgroundWords = emptyList()
            )
        }
    }

    internal fun deepLLanguageCode(language: String): String {
        val value = language.trim()
        if (Regex("^[a-zA-Z]{2}(-[a-zA-Z]{2})?$").matches(value)) return value.uppercase(Locale.US)
        return when (value.lowercase(Locale.US)) {
            "english", "english (us)" -> "EN-US"
            "english (uk)" -> "EN-GB"
            "german", "deutsch" -> "DE"
            "french", "français" -> "FR"
            "spanish", "español" -> "ES"
            "italian", "italiano" -> "IT"
            "portuguese", "português" -> "PT-PT"
            "dutch", "nederlands" -> "NL"
            "polish", "polski" -> "PL"
            "russian", "русский" -> "RU"
            "japanese", "日本語" -> "JA"
            "korean", "한국어" -> "KO"
            "chinese", "中文" -> "ZH"
            "indonesian", "bahasa indonesia" -> "ID"
            "turkish", "türkçe" -> "TR"
            "ukrainian", "українська" -> "UK"
            "swedish", "svenska" -> "SV"
            "danish", "dansk" -> "DA"
            "norwegian", "norsk" -> "NB"
            "finnish", "suomi" -> "FI"
            "czech", "čeština" -> "CS"
            "greek", "ελληνικά" -> "EL"
            "arabic", "العربية" -> "AR"
            "hindi", "हिन्दी" -> "HI"
            "bengali", "বাংলা" -> "BN"
            else -> value.uppercase(Locale.US).take(2)
        }
    }

    private fun validatedEndpoint(endpoint: String): String {
        val url = URL(endpoint.trim())
        require(url.protocol.equals("https", true) && url.host.isNotBlank()) {
            "The translation endpoint must be a valid HTTPS URL to protect your API key."
        }
        return url.toString()
    }

    private fun extractText(value: JsonElement?): String = when {
        value == null || value.isJsonNull -> ""
        value.isJsonPrimitive -> value.asString
        value.isJsonArray -> value.asJsonArray.mapNotNull { part ->
            part.takeIf { it.isJsonObject }?.asJsonObject?.string("text")
        }.joinToString("")
        else -> ""
    }

    private fun JsonObject.string(name: String): String? =
        runCatching { get(name)?.takeIf { !it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()

    private fun JsonObject.array(name: String): JsonArray? =
        runCatching { get(name)?.takeIf { it.isJsonArray }?.asJsonArray }.getOrNull()

    private fun JsonObject.obj(name: String): JsonObject? =
        runCatching { get(name)?.takeIf { it.isJsonObject }?.asJsonObject }.getOrNull()

    private fun JsonElement.asObject(): JsonObject? = takeIf { it.isJsonObject }?.asJsonObject
}
