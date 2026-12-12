# Quantune for Windows

This folder contains the independent Windows desktop application target. It does not modify the Android application module or its release configuration.

## Build

Use JDK 21 or newer and the repository Gradle wrapper:

~~~powershell
.\gradlew.bat -p windows --no-daemon packageWindowsZip
~~~

The output is:

windows/build/distributions/Quantune-Windows.zip

The ZIP contains a self-contained Windows application image. Extract it and launch Quantune.exe from the included app folder.

The GitHub Actions workflow at .github/workflows/windows-build.yml builds this artifact on Windows whenever the Windows branch is updated. It can also be run manually from the Actions tab.

## Current preview scope

The first desktop milestone includes a Windows-native Compose Desktop shell, Explore / Library / Queue / Lyrics / Settings pages, local file and folder import, queue ordering, playback controls, seek and volume controls, MP3/WAV/AIFF/AU playback through Java Sound, and local sidecar .lrc lyrics.

The platform-independent lyric line models and playback timeline implementation are reused from the Android source. Only those required files and the Quantune logo are copied into this desktop project.

## Porting status

This is a working foundation, not yet full Android feature parity. Android-only classes such as Media3 playback services, Android widgets, foreground notifications, content providers, MediaStore access, overlay services, and Android UI screens cannot be compiled as Windows code. They need Windows-specific implementations or appropriate desktop equivalents.

See PORTING_STATUS.md for the feature-by-feature status and remaining work.
