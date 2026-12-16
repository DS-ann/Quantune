package com.dsann.quantune.windows

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class DesktopWindowsUpdateResult(
    val currentVersion: String,
    val latestVersion: String? = null,
    val releaseUrl: String? = null,
    val installerAssetName: String? = null,
    val installerUrl: String? = null,
    val installerSha256: String? = null,
    val message: String,
    val updateAvailable: Boolean = false
)

/** Reads only the Windows-specific release stream; Android APK releases are ignored. */
internal object DesktopWindowsUpdateService {
    private const val RELEASES_URL =
        "https://api.github.com/repos/DS-ann/Quantune/releases?per_page=100"
    private const val MAX_RESPONSE_BYTES = 1_000_000
    private const val MAX_INSTALLER_BYTES = 600L * 1024L * 1024L
    private const val MAX_EXTRACTED_FILE_BYTES = 300L * 1024L * 1024L
    private const val MAX_EXTRACTED_TOTAL_BYTES = 600L * 1024L * 1024L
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
                message = "No stable Windows installer bundle has been published yet."
            )
        }
        if (compareVersions(latest.versionParts, current) <= 0) {
            return DesktopWindowsUpdateResult(
                currentVersion = currentVersion,
                latestVersion = latest.version,
                releaseUrl = latest.url,
                installerAssetName = latest.installerAssetName,
                installerUrl = latest.installerUrl,
                installerSha256 = latest.installerSha256,
                message = "Quantune for Windows is up to date (version " + currentVersion + ")."
            )
        }
        return DesktopWindowsUpdateResult(
            currentVersion = currentVersion,
            latestVersion = latest.version,
            releaseUrl = latest.url,
            installerAssetName = latest.installerAssetName,
            installerUrl = latest.installerUrl,
            installerSha256 = latest.installerSha256,
            message = "Quantune for Windows " + latest.version + " is available. Your installed version is " + currentVersion + ".",
            updateAvailable = true
        )
    }

    private data class WindowsRelease(
        val version: String,
        val versionParts: List<Int>,
        val url: String,
        val installerAssetName: String,
        val installerUrl: String,
        val installerSha256: String
    )

    private data class ReleaseAsset(
        val name: String,
        val url: String,
        val sha256: String?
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
            uri.userInfo != null || uri.query != null || uri.fragment != null ||
            uri.path != "/DS-ann/Quantune/releases/tag/" + tag
        ) return null

        val bundleName = "Quantune-Windows-" + version + "-Installers.zip"
        val assets = objectValue.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.mapNotNull { element ->
                val asset = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val name = asset.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                val downloadUrl = asset.get("browser_download_url")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: return@mapNotNull null
                val downloadUri = runCatching { URI(downloadUrl) }.getOrNull() ?: return@mapNotNull null
                if (downloadUri.scheme != "https" || !downloadUri.host.equals("github.com", true) ||
                    downloadUri.userInfo != null || downloadUri.query != null || downloadUri.fragment != null ||
                    downloadUri.path != "/DS-ann/Quantune/releases/download/" + tag + "/" + bundleName
                ) return@mapNotNull null
                val digestValue = asset.get("digest")?.takeIf { it.isJsonPrimitive }?.asString
                val digest = digestValue?.removePrefix("sha256:")
                    ?.takeIf { it.matches(Regex("""[A-Fa-f0-9]{64}""")) }
                    ?.lowercase()
                ReleaseAsset(name, downloadUri.toASCIIString(), digest)
            }.orEmpty()
        val selected = assets.firstOrNull { it.name == bundleName && it.sha256 != null } ?: return null
        return WindowsRelease(
            version = version,
            versionParts = parts,
            url = uri.toASCIIString(),
            installerAssetName = selected.name,
            installerUrl = selected.url,
            installerSha256 = selected.sha256!!
        )
    }

    /**
     * Downloads the single official installer bundle, validates GitHub's SHA-256
     * asset digest, and extracts exactly one EXE and one MSI. It never starts an installer.
     * The MSI is returned as the default update action; the EXE remains beside it.
     */
    fun downloadAndVerifyInstaller(
        update: DesktopWindowsUpdateResult,
        destinationDirectory: File = File(System.getProperty("user.home"), "Downloads/Quantune Updates")
    ): File {
        require(update.updateAvailable) { "There is no newer Windows release to install." }
        val version = update.latestVersion
            ?: throw IllegalStateException("The Windows release version is missing.")
        val assetName = update.installerAssetName
            ?: throw IllegalStateException("The Windows release does not contain an installer ZIP.")
        val installerUrl = update.installerUrl
            ?: throw IllegalStateException("The Windows installer ZIP link is missing.")
        val expectedSha256 = update.installerSha256
            ?: throw IllegalStateException("GitHub did not provide a SHA-256 digest for the installer ZIP.")
        require(parseVersion(version) != null) { "The Windows release version is invalid." }
        require(assetName == "Quantune-Windows-" + version + "-Installers.zip") {
            "The Windows installer ZIP filename is invalid."
        }
        require(expectedSha256.matches(Regex("""[A-Fa-f0-9]{64}"""))) {
            "The Windows installer ZIP digest is invalid."
        }
        validateReleaseAssetUrl(installerUrl)
        require(destinationDirectory.exists() || destinationDirectory.mkdirs()) {
            "Could not create the Quantune update download folder."
        }

        val archiveTemp = File.createTempFile("quantune-update-", ".zip.part", destinationDirectory)
        try {
            downloadBounded(installerUrl, archiveTemp, MAX_INSTALLER_BYTES)
            val actual = sha256(archiveTemp)
            require(MessageDigest.isEqual(expectedSha256.lowercase().toByteArray(), actual.toByteArray())) {
                "The downloaded Windows installer ZIP failed SHA-256 verification."
            }
            return extractInstallerBundle(archiveTemp, version, destinationDirectory)
        } catch (error: Exception) {
            throw IllegalStateException(
                error.message ?: "Could not download and verify the Windows installer bundle.",
                error
            )
        } finally {
            runCatching { archiveTemp.delete() }
        }
    }

    internal fun extractInstallerBundle(archive: File, version: String, destinationDirectory: File): File {
        require(parseVersion(version) != null) { "The Windows installer version is invalid." }
        require(archive.isFile && archive.length() in 1..MAX_INSTALLER_BYTES) {
            "The Windows installer ZIP is missing or exceeds the allowed size."
        }
        require(destinationDirectory.exists() || destinationDirectory.mkdirs()) {
            "Could not create the Quantune update download folder."
        }

        val exeName = "Quantune-Windows-" + version + ".exe"
        val msiName = "Quantune-Windows-" + version + ".msi"
        val expectedNames = setOf(exeName, msiName)
        val foundNames = linkedSetOf<String>()
        var totalExtractedBytes = 0L
        val stagingDirectory = Files.createTempDirectory(destinationDirectory.toPath(), "quantune-installer-staging-").toFile()
        try {
            ZipInputStream(BufferedInputStream(archive.inputStream())).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    require(!entry.isDirectory) { "The Windows installer ZIP contains an unexpected directory." }
                    val name = entry.name
                    require(name in expectedNames && '/' !in name && '\\' !in name) {
                        "The Windows installer ZIP contains an unexpected file: " + name.take(120)
                    }
                    require(foundNames.add(name)) { "The Windows installer ZIP contains a duplicate file." }

                    val outputFile = File(stagingDirectory, name)
                    FileOutputStream(outputFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var entryBytes = 0L
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            entryBytes += count
                            totalExtractedBytes += count
                            require(entryBytes <= MAX_EXTRACTED_FILE_BYTES &&
                                totalExtractedBytes <= MAX_EXTRACTED_TOTAL_BYTES
                            ) { "The Windows installer ZIP expands beyond the allowed size." }
                            output.write(buffer, 0, count)
                        }
                        output.fd.sync()
                    }
                    require(outputFile.length() > 0L) { "The Windows installer ZIP contains an empty installer." }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            require(foundNames == expectedNames) {
                "The Windows installer ZIP must contain exactly one versioned EXE and one versioned MSI."
            }

            val finalExe = File(destinationDirectory, exeName)
            val finalMsi = File(destinationDirectory, msiName)
            moveIntoPlace(File(stagingDirectory, exeName), finalExe)
            moveIntoPlace(File(stagingDirectory, msiName), finalMsi)
            return finalMsi
        } finally {
            runCatching { stagingDirectory.deleteRecursively() }
        }
    }

    private fun moveIntoPlace(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Exception) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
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
            uri.userInfo == null && uri.query == null && uri.fragment == null &&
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
