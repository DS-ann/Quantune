package com.dsann.quantune.windows

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.prefs.Preferences

/**
 * Portable Quantune settings/library backup. Audio files and stream cache contents
 * are deliberately excluded: playlists keep their file paths and online IDs.
 */
internal object DesktopBackupService {
    const val PREFERENCES_PATH = "com/dsann/quantune/windows"
    private const val FORMAT_VERSION = 1
    private const val JSON_ENTRY = "quantune-backup.json"
    private const val README_ENTRY = "README.txt"
    private const val MAX_BACKUP_BYTES = 24L * 1024L * 1024L
    private const val MAX_ENTRY_BYTES = 20L * 1024L * 1024L
    private const val MAX_HISTORY_ENTRIES = 200
    private val historyPattern = Regex("^history\\.(\\d+)$")

    data class RestoreReport(
        val preferenceCount: Int,
        val childNodeCount: Int,
        val historyIncluded: Boolean
    )

    private data class NodeSnapshot(
        val path: String,
        val values: Map<String, String>,
        val children: Map<String, NodeSnapshot>
    )

    fun export(
        destination: File,
        includeHistory: Boolean,
        preferences: Preferences = Preferences.userRoot().node(PREFERENCES_PATH)
    ) {
        require(destination.extension.equals("qbackup", ignoreCase = true)) {
            "Choose a .qbackup file name."
        }
        val snapshot = snapshot(preferences, includeHistory, PREFERENCES_PATH)
        val root = JsonObject().apply {
            addProperty("format", "Quantune Windows Backup")
            addProperty("formatVersion", FORMAT_VERSION)
            addProperty("createdAt", System.currentTimeMillis())
            addProperty("includeHistory", includeHistory)
            add("preferences", encodeNode(snapshot))
        }
        val jsonBytes = root.toString().toByteArray(Charsets.UTF_8)
        require(jsonBytes.size.toLong() <= MAX_ENTRY_BYTES) {
            "This backup is too large to export safely."
        }

        destination.absoluteFile.parentFile?.mkdirs()
        val temporary = File(destination.absolutePath + ".tmp")
        try {
            ZipOutputStream(temporary.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(JSON_ENTRY).apply { time = 0L })
                zip.write(jsonBytes)
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(README_ENTRY).apply { time = 0L })
                zip.write(
                    (
                        "Quantune Windows backup\n" +
                            "Contains app preferences, library references and playlist metadata.\n" +
                            "Audio files and temporary playback cache files are not included.\n" +
                            "Restore this archive from Quantune Settings > Backup & Restore.\n"
                        ).toByteArray(Charsets.UTF_8)
                )
                zip.closeEntry()
            }
            require(temporary.length() in 1L..MAX_BACKUP_BYTES) {
                "The generated backup exceeded the permitted size."
            }
            try {
                java.nio.file.Files.move(
                    temporary.toPath(),
                    destination.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(
                    temporary.toPath(),
                    destination.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            runCatching { temporary.delete() }
        }
    }

    fun restore(
        source: File,
        preferences: Preferences = Preferences.userRoot().node(PREFERENCES_PATH)
    ): RestoreReport {
        require(source.isFile && source.length() in 1L..MAX_BACKUP_BYTES) {
            "Choose a valid Quantune .qbackup file."
        }
        val jsonBytes = readBackupJson(source)
        val root = JsonParser.parseString(jsonBytes.toString(Charsets.UTF_8)).asJsonObject
        require(root.get("format")?.asString == "Quantune Windows Backup") {
            "This file is not a Quantune Windows backup."
        }
        require(root.get("formatVersion")?.asInt == FORMAT_VERSION) {
            "This backup format is not supported by this Windows version."
        }
        val historyIncluded = root.get("includeHistory")?.asBoolean ?: false
        val nodeJson = root.getAsJsonObject("preferences")
            ?: throw IllegalArgumentException("The backup has no preference data.")
        val snapshot = decodeNode(nodeJson, PREFERENCES_PATH, depth = 0)
        require(snapshot.path == PREFERENCES_PATH) {
            "The backup belongs to an unexpected preference namespace."
        }

        // Validate everything before mutating the current preference tree.
        val counts = countContents(snapshot)
        require(counts.first <= 100_000 && counts.second <= 256) {
            "The backup contains too many preference entries."
        }
        applySnapshot(preferences, snapshot)
        preferences.flush()
        return RestoreReport(counts.first, counts.second, historyIncluded)
    }

    private fun snapshot(node: Preferences, includeHistory: Boolean, logicalPath: String): NodeSnapshot {
        val values = node.keys().associateWith { key ->
            node.get(key, "").take(16_384)
        }.toMutableMap()

        if (!includeHistory) {
            values.keys.filter { it == "history.count" || historyPattern.matches(it) }
                .forEach(values::remove)
        } else {
            val oldCount = values["history.count"]?.toIntOrNull()?.coerceIn(0, 20_000) ?: 0
            val compacted = (0 until oldCount.coerceAtMost(MAX_HISTORY_ENTRIES))
                .mapNotNull { index -> values["history.$index"]?.takeIf { it.isNotBlank() } }
            values.keys.filter { it == "history.count" || historyPattern.matches(it) }
                .forEach(values::remove)
            values["history.count"] = compacted.size.toString()
            compacted.forEachIndexed { index, path -> values["history.$index"] = path }
        }

        val children = node.childrenNames().associateWith { childName ->
            snapshot(node.node(childName), includeHistory, logicalPath + "/" + childName)
        }
        return NodeSnapshot(logicalPath, values, children)
    }

    private fun encodeNode(node: NodeSnapshot): JsonObject = JsonObject().apply {
        addProperty("path", node.path)
        add("values", JsonObject().apply {
            node.values.toSortedMap().forEach { (key, value) -> addProperty(key, value) }
        })
        add("children", JsonObject().apply {
            node.children.toSortedMap().forEach { (name, child) -> add(name, encodeNode(child)) }
        })
    }

    private fun decodeNode(json: JsonObject, expectedPath: String, depth: Int): NodeSnapshot {
        require(depth <= 12) { "The backup preference tree is too deeply nested." }
        val path = json.get("path")?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw IllegalArgumentException("The backup preference node has no path.")
        require(path == expectedPath) { "The backup preference tree contains an unexpected path." }

        val valuesJson = json.getAsJsonObject("values")
            ?: throw IllegalArgumentException("The backup preference node is missing its values.")
        val values = linkedMapOf<String, String>()
        valuesJson.entrySet().forEach { (key, value) ->
            require(key.length in 1..80 && !key.contains('/') && !key.contains('\\')) {
                "The backup contains an invalid preference key."
            }
            require(value.isJsonPrimitive && value.asJsonPrimitive.isString) {
                "The backup contains a non-string preference value."
            }
            val text = value.asString
            require(text.length <= 16_384) { "A preference value is too large." }
            values[key] = text
        }

        val childrenJson = json.getAsJsonObject("children")
            ?: throw IllegalArgumentException("The backup preference node is missing its children.")
        val children = linkedMapOf<String, NodeSnapshot>()
        childrenJson.entrySet().forEach { (name, value) ->
            require(name.isNotBlank() && name.length <= 80 && name != "." && name != ".." &&
                !name.contains('/') && !name.contains('\\')
            ) { "The backup contains an invalid preference child node." }
            require(value.isJsonObject) { "The backup contains an invalid preference child node." }
            children[name] = decodeNode(value.asJsonObject, "$expectedPath/$name", depth + 1)
        }
        return NodeSnapshot(path, values, children)
    }

    private fun countContents(node: NodeSnapshot): Pair<Int, Int> {
        var values = node.values.size
        var nodes = node.children.size
        node.children.values.forEach { child ->
            val nested = countContents(child)
            values += nested.first
            nodes += nested.second
        }
        return values to nodes
    }

    private fun applySnapshot(target: Preferences, snapshot: NodeSnapshot) {
        target.keys().forEach(target::remove)
        target.childrenNames().forEach { child ->
            runCatching { target.node(child).removeNode() }
        }
        snapshot.values.forEach { (key, value) -> target.put(key, value) }
        snapshot.children.forEach { (name, child) ->
            applySnapshot(target.node(name), child)
        }
    }

    private fun readBackupJson(source: File): ByteArray {
        var json: ByteArray? = null
        var total = 0L
        ZipInputStream(source.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(!entry.isDirectory && entry.name !in setOf(".", "..") &&
                    !entry.name.startsWith("/") && !entry.name.contains("..") &&
                    !entry.name.contains('\\')
                ) { "The backup contains an unsafe archive entry." }
                require(entry.name == JSON_ENTRY || entry.name == README_ENTRY) {
                    "The backup contains an unexpected file: " + entry.name.take(80)
                }
                if (entry.name == JSON_ENTRY) {
                    require(json == null) { "The backup contains duplicate preference data." }
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_ENTRY_BYTES) { "The backup content is too large." }
                        output.write(buffer, 0, count)
                    }
                    json = output.toByteArray()
                } else {
                    var entryBytes = 0
                    val buffer = ByteArray(2048)
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        entryBytes += count
                        require(entryBytes <= 4096) { "The backup information file is too large." }
                    }
                }
                zip.closeEntry()
            }
        }
        return json ?: throw IllegalArgumentException("The backup archive is missing its preference data.")
    }
}
