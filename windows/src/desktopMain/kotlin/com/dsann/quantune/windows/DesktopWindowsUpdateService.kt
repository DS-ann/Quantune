package com.dsann.quantune.windows

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class DesktopWindowsUpdateResult(
    val currentVersion: String,
    val latestVersion: String? = null,
    val releaseUrl: String? = null,
    val message: String,
    val updateAvailable: Boolean = false
)

/** Reads only the Windows-specific release stream; Android APK releases are ignored. */
internal object DesktopWindowsUpdateService {
    private const val RELEASES_URL =
        "https://api.github.com/repos/DS-ann/Quantune/releases?per_page=100"
    private const val MAX_RESPONSE_BYTES = 1_000_000

    fun check(currentVersion: String): DesktopWindowsUpdateResult {
        require(parseVersion(currentVersion) != null) { "The installed Windows version is invalid." }
        val connection = URL(RELEASES_URL).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty("User-Agent", "Quantune-Windows-Updater")
            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("GitHub returned HTTP $responseCode while checking Windows releases.")
            }
            val declaredLength = connection.contentLengthLong
            require(declaredLength <= MAX_RESPONSE_BYTES) { "The Windows release response was unexpectedly large." }
            val payload = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= MAX_RESPONSE_BYTES) {
                        "The Windows release response exceeded the safety limit."
                    }
                    output.write(buffer, 0, count)
                }
                output.toString(Charsets.UTF_8.name())
            }
            return parseReleaseList(payload, currentVersion)
        } finally {
            connection.disconnect()
        }
    }

    internal fun parseReleaseList(payload: String, currentVersion: String): DesktopWindowsUpdateResult {
        val current = parseVersion(currentVersion)
            ?: return DesktopWindowsUpdateResult(currentVersion, message = "The installed Windows version is invalid.")
        val releaseArray = runCatching { JsonParser.parseString(payload).asJsonArray }.getOrNull()
            ?: return DesktopWindowsUpdateResult(currentVersion, message = "GitHub returned an invalid release list.")
        val latest = releaseArray.asSequence()
            .mapNotNull(::parseWindowsRelease)
            .maxWithOrNull { left, right -> compareVersions(left.versionParts, right.versionParts) }

        if (latest == null) {
            return DesktopWindowsUpdateResult(
                currentVersion = currentVersion,
                message = "No stable Windows release has been published yet."
            )
        }
        if (compareVersions(latest.versionParts, current) <= 0) {
            return DesktopWindowsUpdateResult(
                currentVersion = currentVersion,
                latestVersion = latest.version,
                releaseUrl = latest.url,
                message = "Quantune for Windows is up to date (version " + currentVersion + ")."
            )
        }
        return DesktopWindowsUpdateResult(
            currentVersion = currentVersion,
            latestVersion = latest.version,
            releaseUrl = latest.url,
            message = "Quantune for Windows " + latest.version + " is available. Your installed version is " + currentVersion + ".",
            updateAvailable = true
        )
    }

    private data class WindowsRelease(
        val version: String,
        val versionParts: List<Int>,
        val url: String
    )

    private fun parseWindowsRelease(element: JsonElement): WindowsRelease? {
        val objectValue = element.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        if (objectValue.get("draft")?.asBoolean == true || objectValue.get("prerelease")?.asBoolean == true) return null
        val tag = objectValue.get("tag_name")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        val match = Regex("""^windows-v(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$""").matchEntire(tag)
            ?: return null
        val version = match.groupValues.drop(1).joinToString(".")
        val parts = parseVersion(version) ?: return null
        val url = objectValue.get("html_url")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.scheme != "https" || !uri.host.equals("github.com", true) ||
            !uri.path.startsWith("/DS-ann/Quantune/releases/tag/windows-v")
        ) return null
        return WindowsRelease(version, parts, uri.toASCIIString())
    }

    private fun parseVersion(value: String): List<Int>? {
        val match = Regex("""^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$""").matchEntire(value) ?: return null
        return match.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
    }

    private fun compareVersions(left: List<Int>, right: List<Int>): Int {
        for (index in 0..2) {
            val compare = left[index].compareTo(right[index])
            if (compare != 0) return compare
        }
        return 0
    }
}

private fun JsonArray.asSequence(): Sequence<JsonElement> = (0 until size()).asSequence().map(::get)
