# Quantune for Windows

This folder contains the independent Windows desktop application target. The Android application module and release configuration remain unchanged.

## Build

Use JDK 21 or newer and the repository Gradle wrapper:

~~~powershell
.\gradlew.bat -p windows --no-daemon clean packageWindowsZip
~~~

Build outputs:

- windows/build/distributions/Quantune-Windows.zip — self-contained app image.
- windows/build/compose/binaries/main/exe/ — Windows installer executable.
- windows/build/compose/binaries/main/msi/ — Windows MSI installer.

The ZIP contains a self-contained app folder. Extract it and launch Quantune.exe.

The GitHub Actions workflow at .github/workflows/windows-build.yml builds the Windows packages when this branch changes and can also be started manually from GitHub Actions.

## Working desktop features

- Compose Desktop interface with Explore, Library, Queue, Lyrics, Playlists, Liked Songs, Listening History and Settings.
- Local audio file and recursive folder import.
- Local playback controls, queue reorder, shuffle, repeat, seek and volume.
- Persistent library, queue, liked tracks, listening history and playlists in the current Windows user's preferences store.
- Add / remove tracks from playlists and remove library entries.
- Local LRC sidecar lyrics plus an exact track / artist online lookup through LRCLIB.
- Windows notification-area icon with transport commands and now-playing notifications while hidden.
- Windows global play / pause, previous and next multimedia key registrations.
- Close-to-tray playback, a separate always-on-top mini-player and a separate always-on-top lyrics window.

## Windows-specific replacements

Android MediaStore is replaced with filesystem and file-picker access. The Android foreground audio service is replaced by the desktop player engine and a tray-resident application lifecycle. Android playback notifications and media buttons are replaced by a Windows notification-area menu and multimedia key registration. Android home-screen player widgets and the floating lyrics permission overlay are replaced by independent always-on-top desktop windows.

These are Windows-native behaviour equivalents, not Android APIs running on Windows.

## Remaining work

This is an incremental port, not yet full Android feature parity. Online music discovery and streaming, all Android resolver integrations, the full lyrics-provider chain and karaoke / translation, downloads and stream cache, crossfade / gapless playback, EQ and visualizers, Listen Together, song recognition, system media transport metadata integration, full artwork / tag editing and broad codec support still need desktop implementations.

See PORTING_STATUS.md for a tracked list. Android-only services and resources are deliberately not copied into the Windows source set.
