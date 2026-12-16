# Quantune for Windows

This folder contains the independent Windows desktop application target. The Android application module and Android release signing configuration remain unchanged.

## Build

Use JDK 21 or newer and the repository Gradle wrapper:

~~~powershell
.\gradlew.bat -p windows --no-daemon clean desktopTest packageWindowsInstallersZip
~~~

Build outputs:

- `windows/build/distributions/Quantune-Windows-Installers.zip` — the only distributable ZIP, containing exactly one `Quantune-Windows-VERSION.exe` setup installer and one `Quantune-Windows-VERSION.msi` installer. The EXE is the simplest standard setup option; the MSI is available for Windows installer-management workflows.

The installer version is read from the Windows branch's `windows/version.properties` (`VERSION_NAME`). Windows MSI/EXE packages require a numeric `MAJOR.MINOR.BUILD` version; the Gradle build validates the Windows version limits before packaging.

## Updating an existing Windows installation

The Windows MSI and EXE installers use a fixed Quantune `upgradeUuid` in `windows/build.gradle.kts`. Keep this UUID unchanged for every future release. When the package version increases, running the newer MSI or EXE installer upgrades the existing Quantune installation instead of registering it as a separate application.

To publish an upgrade, increase `VERSION_NAME` in `windows/version.properties`, build the Windows packages, and distribute the newer installer bundle ZIP. The GitHub Actions workflow verifies that the archive contains exactly the two versioned installer files.

Quantune for Windows includes a Settings → Windows app updates check that reads only stable `windows-vMAJOR.MINOR.BUILD` releases, downloads the single installer ZIP, verifies it against GitHub's SHA-256 asset digest, and safely extracts the MSI and EXE into the user's Downloads folder. The MSI is offered as the default update action; the EXE remains available as an alternative. Quantune never starts an installer automatically.

## Windows signing

The Android release keystore is used by Android's APK-signing process. That does not, by itself, provide Windows with a trusted Authenticode publisher identity, and it is not required for MSI upgrade detection. The Windows update relationship is established by the stable `upgradeUuid` and increasing installer version.

The current Windows workflow therefore does not claim to Authenticode-sign the EXE/MSI with the Android key. Trusted Windows publisher signing requires a certificate suitable for Windows code signing and its protected private key. Do not upload or expose the Android keystore as a substitute for a Windows code-signing certificate. CI-generated SHA-256 checksums help verify that downloaded packages have not changed, but they are not digital signatures.

## Implemented Windows features

- Compose Desktop UI with Explore, Library, Queue, Lyrics, Playlists, Liked Songs, Listening History, Song Recognition and Settings.
- Local audio file and recursive folder import; Tracks / Artists / Albums / Genres library views, group drill-down, and title / artist / album / genre search. Java Sound decoders cover MP3, WAV, AIFF, AU, FLAC, AAC/M4A, Ogg Vorbis, APE, ALAC and Opus. ALAC and Opus use pure-Java Java Sound SPI decoders; sample-file verification is still required.
- Local playback controls, queue reorder, shuffle, repeat, seek and volume.
- Persistent library, queue, liked tracks, listening history, playlists and a dedicated offline Downloads collection.
- Import Android Room databases: migrate playlist titles / metadata, YouTube-backed playlist songs and listening history; Android-local MediaStore IDs are reported as unavailable because they do not identify Windows files.
- Manual online-track downloads with progress, cancellation and removal; interrupted downloads retain partial files and automatically resume from their saved byte offset on the next launch when the origin supports HTTP Range requests.
- A 10-band software equalizer with saved band levels and Flat / Bass / Rock / Vocal / Treble presets.
- Gapless switching and configurable equal-power crossfade for local/cached files and direct online streams, using bounded next-track preloading.
- Player visualizers: background-computed local waveforms and JavaFX live-spectrum data for direct online playback, with Bars / Mirror / Line display styles.
- Shared bounded artwork cache with asynchronous current/next-track prefetch; previous cover art remains visible until the new image is ready.
- Track-scoped seek preview and release-to-seek handling so a drag cannot apply a stale position to a newly selected track.
- Playlist search and persistent sorting, upload of eligible device playlists to YouTube Music, stored remote playlist links, and deletion of the linked online copy without deleting the local playlist.
- Queue-to-playlist creation with an explicit This device / YouTube Music destination; device playlists preserve queue order and repeated entries.
- Add / remove tracks from playlists, remove library entries and import / export M3U / M3U8 playlists with relative paths.
- Read embedded title, artist, album, genre, duration and cover-art tags; display embedded artwork in track rows and player windows; edit title, artist, album and genre; validate image payloads through Java ImageIO with size/pixel limits before embedding.
- Listen Together internet rooms: create / join by room code, host approval, room member list, synchronized YouTube Music playback and queue, chat, server time-sync and automatic reconnect.
- Listen Together local-Wi-Fi rooms: mDNS discovery, manual IP:port joining, six-digit host PIN, join approval, local chat and synchronized playback/queue. PINs are not published in discovery records and per-address join attempts are rate-limited.
- Host-to-guest local audio sharing over a room-token-protected HTTP endpoint with Range support; guests download shared tracks into a bounded local cache before playback.
- YouTube Music song search through InnerTube WEB_REMIX with NewPipe fallback.
- Adaptive Windows playback resolver ladder: signed-in InnerTube clients when connected, NewPipe, InnerTube Android/iOS, VisionOS, WEB_REMIX with locally generated BotGuard player and GVS PO tokens, then compatible AAC fallback. The embedded account window stores the YouTube Music session with current-user Windows DPAPI protection rather than plaintext preferences. Actual Google sign-in, cookie retrieval and signed-in playback still need physical-device verification. The last successful route is remembered and tried first on subsequent plays.
- Online tracks stream progressively through JavaFX MediaPlayer via a loopback HTTP range proxy; playback can start without downloading the complete track first. The same response bytes fill a route-specific cache partial, which is validated and atomically promoted when all ranges are present. A failed direct stream falls back to the resolver download pipeline and Java Sound playback.
- The online cache remains bounded to 2 GB, with a 100 MB per-track limit and seven-day age policy; newly completed progressive-stream cache files invoke the same cache trimmer.
- Save online search results into the persistent library and manage the online cache from Settings.
- Bounded online audio cache (100 MB per track, 2 GB total, seven-day cache age) with cache-backed playback through the Windows decoder.
- Personalized YouTube Music home-feed recommendations with track shelves, alongside NewPipe song search.
- Official YouTube Music lyrics lookup, followed by the Windows synced-first multi-provider fallback chain.
- Optional AI lyric translation / pronunciation transcription through OpenRouter, OpenAI-compatible APIs, Claude, DeepL and custom HTTPS endpoints; API keys are protected per Windows user with DPAPI and lyric line timestamps remain aligned.
- Local LRC sidecar lyrics; multi-provider lookup through Better Lyrics / Apple Music, LyricsPlus, QQ Music, KuGou, Bini, SyncLRC, NetEase, LiriQo, Unison, Genius and LRCLIB, with provider attribution. TTML, QRC and KRC timing is retained where the provider returns usable word/syllable data.
- Word-timed karaoke data is retained where providers supply them and highlighted in the main and floating lyrics windows.
- Song recognition using the Windows default recording device, local fingerprint generation and Shazam matching. Only the fingerprint is transmitted; captured audio is not sent.
- Windows notification-area icon with transport commands and now-playing notifications while hidden.
- Native Windows System Media Transport Controls session with title, artist, album, artwork, timeline position, play/pause/next/previous/stop and seek-event routing; this uses a packaged WinRT/.NET bridge.
- Windows global play / pause, previous and next multimedia key registrations.
- Close-to-tray playback, plus separate always-on-top mini-player and lyrics windows.
- Self-contained Windows runtime and one published ZIP containing exactly one EXE installer and one MSI installer.
- Independent Windows version file and versioned release workflow that advances/reuses the assigned version safely, keeps a stable MSI/EXE upgrade identity, publishes one verified installer ZIP and provides a Windows-only Settings update check.

## Windows-specific replacements

Android MediaStore is replaced with filesystem and file-picker access. The Android foreground audio service is replaced by the desktop player engine and a tray-resident application lifecycle. Android playback notifications and media buttons are replaced by a Windows notification-area menu and multimedia key registration. Android home-screen player widgets and the floating lyrics permission overlay are replaced by independent always-on-top desktop windows. Android microphone recording is replaced by explicit user-started capture from the default Windows recording device. Android Room playlists are represented by desktop playlists and can be imported / exported as M3U files. Android tag editing is replaced by direct filesystem tag reads and writes with jaudiotagger.

These are Windows-native behaviour equivalents, not Android APIs running on Windows.

## Remaining work

This is an incremental port, not yet fully verified Android feature parity. Remaining work is concentrated in live Google sign-in/cookie/session refresh, current BotGuard challenge compatibility, live verification of community lyric providers and timing, page-specific responsive layouts/desktop interaction polish, cross-device Listen Together and local-network/firewall behaviour, visualizer and playback quality on real Windows audio devices, real-file Opus/ALAC and less-common codec coverage, full tag/artwork coverage across all supported containers, and installer/SMTC validation on Windows 10/11. The Windows release workflow and in-app release check are implemented, but the release workflow still needs a real published Windows release test.

See PORTING_STATUS.md for the tracked list. Android-only services and resources are deliberately not copied into the Windows source set.
