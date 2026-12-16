package com.dsann.quantune.windows

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

data class DesktopWindowsUpdateResult(
    val currentVersion: String,
    val latestVersion: String? = null,
    val releaseUrl: String? = null,
    val installerAssetName: String? = null,
    val installerUrl: String? = null,
    val checksumUrl: String? = null,
    val message: String,
    val updateAvailable: Boolean = false
)

/** Reads only the Windows-specific release stream; Android APK releases are ignored. */
internal object DesktopWindowsUpdateService {
    private const val RELEASES_URL =
        "https://api.github.com/repos/DS-ann/Quantune/releases?per_page=100"
    private const val MAX_RESPONSE_BYTES = 1_000_000
    private const val MAX_INSTALLER_BYTES = 650L * 1024L * 1024L
    private val trustedAssetHosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")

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
                installerAssetName = latest.installerAssetName,
                installerUrl = latest.installerUrl,
                checksumUrl = latest.checksumUrl,
                message = "Quantune for Windows is up to date (version " + currentVersion + ")."
            )
        }
        return DesktopWindowsUpdateResult(
            currentVersion = currentVersion,
            latestVersion = latest.version,
            releaseUrl = latest.url,
            installerAssetName = latest.installerAssetName,
            installerUrl = latest.installerUrl,
            checksumUrl = latest.checksumUrl,
            message = "Quantune for Windows " + latest.version + " is available. Your installed version is " + currentVersion + ".",
            updateAvailable = true
        )
    }

    private data class WindowsRelease(
        val version: String,
        val versionParts: List<Int>,
        val url: String,
        val installerAssetName: String?,
        val installerUrl: String?,
        val checksumUrl: String?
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
            uri.path != "/DS-ann/Quantune/releases/tag/" + tag
        ) return null

        val parsedAssets = objectValue.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.mapNotNull { element ->
                val asset = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val name = asset.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                val downloadUrl = asset.get("browser_download_url")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                val downloadUri = runCatching { URI(downloadUrl) }.getOrNull() ?: return@mapNotNull null
                if (downloadUri.scheme != "https" || !downloadUri.host.equals("github.com", true) ||
                    !downloadUri.path.startsWith("/DS-ann/Quantune/releases/download/" + tag + "/")
                ) return@mapNotNull null
                name to downloadUri.toASCIIString()
            }.orEmpty()
        val msiName = "Quantune-Windows-" + version + ".msi"
        val exeName = "Quantune-Windows-" + version + ".exe"
        val selected = parsedAssets.firstOrNull { it.first == msiName }
            ?: parsedAssets.firstOrNull { it.first == exeName }
        val checksum = selected?.let { candidate ->
            parsedAssets.firstOrNull { it.first == candidate.first + ".sha256" }
        }
        return WindowsRelease(
            version,
            parts,
            uri.toASCIIString(),
            selected?.first,
            selected?.second,
            checksum?.second
        )
    }



    /**
     * Downloads the official Windows release installer and SHA-256 sidecar,
     * verifies the digest and atomically exposes the installer to the user.
     * It never starts an installer process itself.
     */
    fun downloadAndVerifyInstaller(
        update: DesktopWindowsUpdateResult,
        destinationDirectory: File = File(System.getProperty("user.home"), "Downloads/Quantune Updates")
    ): File {
        require(update.updateAvailable) { "There is no newer Windows release to install." }
        val assetName = update.installerAssetName
            ?: throw IllegalStateException("The Windows release does not contain an MSI or EXE installer.")
        val installerUrl = update.installerUrl
            ?: throw IllegalStateException("The Windows release installer link is missing.")
        val checksumUrl = update.checksumUrl
            ?: throw IllegalStateException("The Windows release checksum is missing.")
        require(assetName.matches(Regex("""Quantune-Windows-\d+\.\d+\.\d+\.(msi|exe)"""))) {
            "The Windows release installer filename is invalid."
        }
        validateReleaseAssetUrl(installerUrl)
        validateReleaseAssetUrl(checksumUrl)
        require(destinationDirectory.exists() || destinationDirectory.mkdirs()) {
            "Could not create the Quantune update download folder."
        }

        val installerTemp = File.createTempFile("quantune-update-", ".part", destinationDirectory)
        val checksumTemp = File.createTempFile("quantune-checksum-", ".part", destinationDirectory)
        try {
            downloadBounded(installerUrl, installerTemp, MAX_INSTALLER_BYTES)
            downloadBounded(checksumUrl, checksumTemp, 4096L)
            val checksumLine = checksumTemp.readText(Charsets.UTF_8).trim()
            val match = Regex("""^([A-Fa-f0-9]{64})\s+\*?(.+)$""").matchEntire(checksumLine)
                ?: throw IllegalStateException("The Windows installer checksum file is malformed.")
            require(match.groupValues[2].trim() == assetName) {
                "The Windows checksum does not name the selected installer."
            }
            val expected = match.groupValues[1].lowercase()
            val actual = sha256(installerTemp)
            require(MessageDigest.isEqual(expected.toByteArray(), actual.toByteArray())) {
                "The downloaded Windows installer failed SHA-256 verification."
            }

            val finalFile = File(destinationDirectory, assetName)
            try {
                Files.move(
                    installerTemp.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Exception) {
                Files.move(installerTemp.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return finalFile
        } catch (error: Exception) {
            throw IllegalStateException(
                error.message ?: "Could not download and verify the Windows installer.",
                error
            )
        } finally {
            runCatching { installerTemp.delete() }
            runCatching { checksumTemp.delete() }
        }
    }

    private fun downloadBounded(url: String, destination: File, limit: Long) {
        validateReleaseAssetUrl(url)
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "Quantune-Windows-Updater")
            connection.setRequestProperty("Accept", "application/octet-stream")
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                throw IllegalStateException("GitHub returned HTTP " + responseCode + " while downloading the update.")
            }
            val finalUri = runCatching { connection.url.toURI() }.getOrNull()
                ?: throw IllegalStateException("The Windows download redirected to an invalid URL.")
            require(finalUri.scheme == "https" && finalUri.host.lowercase() in trustedAssetHosts) {
                "The Windows download redirected to an untrusted host."
            }
            require(connection.contentLengthLong <= limit) {
                "The Windows download exceeds the allowed file size."
            }
            FileOutputStream(destination).use { output ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= limit) { "The Windows download exceeded the allowed file size." }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun validateReleaseAssetUrl(value: String) {
        val uri = runCatching { URI(value) }.getOrNull()
            ?: throw IllegalArgumentException("The Windows release asset URL is invalid.")
        require(uri.scheme == "https" && uri.host.equals("github.com", true) &&
            uri.path.startsWith("/DS-ann/Quantune/releases/download/windows-v")
        ) { "The Windows release asset URL is not an official Quantune GitHub download." }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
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
