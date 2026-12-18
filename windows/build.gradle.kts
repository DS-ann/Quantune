import org.gradle.api.tasks.bundling.Zip
import org.gradle.api.tasks.Exec
import java.awt.AlphaComposite
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Properties
import javax.imageio.ImageIO

plugins {
    kotlin("multiplatform") version "2.5.0"
    id("org.jetbrains.compose") version "1.13.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
}

val versionProperties = Properties().apply {
    val versionFile = rootDir.resolve("version.properties")
    check(versionFile.isFile) {
        "The Windows version.properties file is missing: $versionFile"
    }
    versionFile.inputStream().use { load(it) }
}

val windowsPackageVersion = versionProperties.getProperty("VERSION_NAME")?.trim()
    ?: error("VERSION_NAME is missing from windows/version.properties")

val windowsIconSource = rootProject.projectDir.parentFile.resolve("assets/Quantune-logo.png")
val windowsIconFile = layout.buildDirectory.file("generated/windows-resources/Quantune.ico")
val generateWindowsIcon = tasks.register("generateWindowsIcon") {
    group = "build"
    description = "Generate a multi-resolution Windows icon from the shared Quantune launcher artwork."
    inputs.file(windowsIconSource)
    outputs.file(windowsIconFile)

    doLast {
        check(windowsIconSource.isFile) {
            "The shared Quantune launcher artwork is missing: $windowsIconSource"
        }
        val source = ImageIO.read(windowsIconSource)
            ?: error("The Quantune launcher artwork is not a readable image.")

        val sizes = intArrayOf(16, 24, 32, 48, 64, 128, 256)
        val pngFrames = sizes.map { size ->
            val frame = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val graphics = frame.createGraphics()
            try {
                graphics.composite = AlphaComposite.Src
                graphics.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC
                )
                graphics.setRenderingHint(
                    RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY
                )

                val scale = minOf(
                    size.toDouble() / source.width,
                    size.toDouble() / source.height
                )
                val width = (source.width * scale).toInt().coerceAtLeast(1)
                val height = (source.height * scale).toInt().coerceAtLeast(1)
                val left = (size - width) / 2
                val top = (size - height) / 2
                graphics.drawImage(source, left, top, width, height, null)
            } finally {
                graphics.dispose()
            }

            ByteArrayOutputStream().use { buffer ->
                check(ImageIO.write(frame, "png", buffer)) {
                    "Could not encode the $size px Windows icon frame."
                }
                buffer.toByteArray()
            }
        }

        val directorySize = 6 + sizes.size * 16
        val directory = ByteBuffer.allocate(directorySize).order(ByteOrder.LITTLE_ENDIAN)
        directory.putShort(0.toShort())
        directory.putShort(1.toShort())
        directory.putShort(sizes.size.toShort())

        var nextImageOffset = directorySize
        pngFrames.forEachIndexed { index, png ->
            val size = sizes[index]
            val dimension = if (size == 256) 0.toByte() else size.toByte()
            directory.put(dimension)
            directory.put(dimension)
            directory.put(0.toByte())
            directory.put(0.toByte())
            directory.putShort(1.toShort())
            directory.putShort(32.toShort())
            directory.putInt(png.size)
            directory.putInt(nextImageOffset)
            nextImageOffset += png.size
        }

        val target = windowsIconFile.get().asFile
        target.parentFile.mkdirs()
        ByteArrayOutputStream().use { output ->
            output.write(directory.array())
            pngFrames.forEach(output::write)
            target.writeBytes(output.toByteArray())
        }
        val signature = target.readBytes().take(4).toByteArray()
        check(signature.contentEquals(byteArrayOf(0, 0, 1, 0))) {
            "The generated Windows icon does not have a valid ICO header."
        }
        logger.lifecycle("Generated Quantune Windows icon: ${target.absolutePath}")
    }
}

val windowsVersionParts = windowsPackageVersion.split(".").map {
    it.toIntOrNull() ?: error("Windows package version must be MAJOR.MINOR.BUILD: $windowsPackageVersion")
}

require(
    windowsVersionParts.size == 3 &&
        windowsVersionParts[0] in 0..255 &&
        windowsVersionParts[1] in 0..255 &&
        windowsVersionParts[2] in 0..65535
) {
    "Windows MSI/EXE version must be MAJOR.MINOR.BUILD with limits 255.255.65535: $windowsPackageVersion"
}

kotlin {
    jvm("desktop")
    sourceSets {
        val desktopMain by getting {
            resources.srcDir(layout.buildDirectory.dir("generated/smtc-resources"))
            dependencies {
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation(compose.ui)
                implementation(compose.desktop.currentOs)
                implementation("com.googlecode.soundlibs:mp3spi:1.9.5.4")
                implementation("com.tianscar.javasound:javasound-flac:1.4.1")
                implementation("com.tianscar.javasound:javasound-aac:0.9.8")
                implementation("com.tianscar.javasound:javasound-ape:1.7.7")
                implementation("com.tianscar.javasound:javasound-alac:0.2.3")
                implementation("io.github.jseproject:jse-spi-opus:1.1.0")
                implementation("com.github.trilarion:java-vorbis-support:1.2.1")
                implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")
                implementation("com.google.code.gson:gson:2.13.2")
                implementation("org.jmdns:jmdns:3.6.5")
                implementation("org.xerial:sqlite-jdbc:3.47.1.0")
                implementation("org.openjfx:javafx-base:21.0.13.1:win")
                implementation("org.openjfx:javafx-graphics:21.0.13.1:win")
                implementation("org.openjfx:javafx-controls:21.0.13.1:win")
                implementation("org.openjfx:javafx-media:21.0.13.1:win")
                implementation("org.openjfx:javafx-swing:21.0.13.1:win")
                implementation("org.openjfx:javafx-web:21.0.13.1:win")
                implementation("net.java.dev.jna:jna:5.19.1")
                implementation("net.java.dev.jna:jna-platform:5.19.1")
                implementation("com.github.Adonai:jaudiotagger:2.3.14")
            }
        }
        val desktopTest by getting {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}

val smtcPublishDirectory = layout.buildDirectory.dir("generated/smtc-publish")
val smtcResourceDirectory = layout.buildDirectory.dir("generated/smtc-resources/native")

val buildWindowsSmtcBridge = tasks.register<Exec>("buildWindowsSmtcBridge") {
    group = "build"
    description = "Build the native Windows System Media Transport Controls bridge."
    workingDir(projectDir)
    commandLine(
        "dotnet",
        "publish",
        file("native/smtc/QuantuneSmtc.csproj").absolutePath,
        "--configuration", "Release",
        "--runtime", "win-x64",
        "--self-contained", "true",
        "-p:PublishAot=true",
        "-p:OptimizationPreference=Size",
        "-p:StripSymbols=true",
        "-o", smtcPublishDirectory.get().asFile.absolutePath
    )
    doLast {
        val executable = smtcPublishDirectory.get().file("QuantuneSmtc.exe").asFile
        check(executable.isFile) { "The Windows media-session bridge was not published." }
        logger.lifecycle("Native Windows media bridge size: ${executable.length()} bytes")
        copy {
            from(executable)
            into(smtcResourceDirectory)
        }
    }
}

val windowsVersionResource = layout.buildDirectory.file("generated/smtc-resources/quantune-version.properties")
val generateWindowsVersionResource = tasks.register("generateWindowsVersionResource") {
    group = "build"
    description = "Expose the Windows package version to the desktop UI."
    outputs.file(windowsVersionResource)
    doLast {
        val output = windowsVersionResource.get().asFile
        output.parentFile.mkdirs()
        output.writeText("VERSION_NAME=" + windowsPackageVersion + "\n")
    }
}

tasks.named("desktopProcessResources") {
    dependsOn(buildWindowsSmtcBridge, generateWindowsVersionResource)
}

compose.desktop {
    application {
        mainClass = "com.dsann.quantune.windows.MainKt"
        nativeDistributions {
            targetFormats(
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Exe,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Msi
            )
            packageName = "Quantune"
            packageVersion = windowsPackageVersion
            description = "Quantune music player for Windows"
            vendor = "DS-ann"
            // Keep the self-contained Windows runtime compact without dropping the
            // Java SE APIs used by Compose, JavaFX, networking, SQL and audio playback.
            // JavaFX WebView and platform integrations additionally require the JDK modules below.
            // The CI launch smoke test guards this list against missing runtime components.
            includeAllModules = false
            modules(
                "java.se",
                "jdk.accessibility",
                "jdk.charsets",
                "jdk.crypto.ec",
                "jdk.jsobject",
                "jdk.localedata",
                "jdk.management",
                "jdk.unsupported",
                "jdk.unsupported.desktop",
                "jdk.xml.dom"
            )
            windows {
                iconFile.set(windowsIconFile.get().asFile)
                // Keep this GUID unchanged across releases so newer installers upgrade
                // the existing Quantune installation instead of creating a separate app.
                upgradeUuid = "2354b055-9b62-4899-81c3-f9d5260f8c9e"
                menuGroup = "Quantune"
                shortcut = true
                dirChooser = true
            }
        }
    }
}

tasks.matching { it.name == "createDistributableImpl" }.configureEach {
    dependsOn(generateWindowsIcon)
}

tasks.register<Zip>("packageWindowsInstallersZip") {
    group = "distribution"
    description = "Package exactly one EXE installer and one MSI installer into a single download."
    dependsOn("packageDistributionForCurrentOS")
    archiveFileName.set("Quantune-Windows-Installers.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false

    from(layout.buildDirectory.dir("compose/binaries/main/exe")) {
        include("Quantune-${windowsPackageVersion}.exe")
        rename { "Quantune-Windows-${windowsPackageVersion}.exe" }
    }
    from(layout.buildDirectory.dir("compose/binaries/main/msi")) {
        include("Quantune-${windowsPackageVersion}.msi")
        rename { "Quantune-Windows-${windowsPackageVersion}.msi" }
    }

    doFirst {
        val exe = layout.buildDirectory.file(
            "compose/binaries/main/exe/Quantune-${windowsPackageVersion}.exe"
        ).get().asFile
        val msi = layout.buildDirectory.file(
            "compose/binaries/main/msi/Quantune-${windowsPackageVersion}.msi"
        ).get().asFile
        check(exe.isFile && exe.length() > 0L) { "The Windows EXE installer was not generated." }
        check(msi.isFile && msi.length() > 0L) { "The Windows MSI installer was not generated." }
    }
}
