# Quantune for Windows

This folder contains the independent Windows desktop application target. The Android application module and release configuration remain unchanged.

## Build

Use JDK 21 or newer and the repository Gradle wrapper:

~~~powershell
.\gradlew.bat -p windows --no-daemon clean packageWindowsZip packageDistributionForCurrentOS
~~~

Build outputs:

- windows/build/distributions/Quantune-Windows.zip — self-contained app image.
- windows/build/compose/binaries/main/exe/Quantune-0.2.0.exe — Windows installer.
- windows/build/compose/binaries/main/msi/Quantune-0.2.0.msi — MSI installer.

The GitHub Actions workflow at .github/workflows/windows-build.yml builds and uploads all three outputs for this branch.

## Implemented Windows features

- Compose Desktop UI with Explore, Library, Queue, Lyrics, Playlists, Liked Songs, Listening History, Song Recognition and Settings.
- Local audio file and recursive folder import; title / artist search across the local library. Java Sound decoders cover MP3, WAV, AIFF, AU, FLAC, AAC/M4A, Ogg Vorbis and APE.
- Local playback controls, queue reorder, shuffle, repeat, seek and volume.
- Persistent library, queue, liked tracks, listening history, playlists and a dedicated offline Downloads collection.
- Import Android Room databases: migrate playlist titles / metadata, YouTube-backed playlist songs and listening history; Android-local MediaStore IDs are reported as unavailable because they do not identify Windows files.
- Manual online-track downloads with progress, cancellation and removal; interrupted downloads retain partial files and automatically resume from their saved byte offset on the next launch when the origin supports HTTP Range requests.
- A 10-band software equalizer with saved band levels and Flat / Bass / Rock / Vocal / Treble presets.
- Gapless track switching and configurable equal-power crossfade for local and cached tracks, with bounded next-track PCM preloading.
- Player visualizers: a background-computed local waveform and JavaFX live spectrum for direct online streams.
- Add / remove tracks from playlists, remove library entries and import / export M3U / M3U8 playlists with relative paths.
- Read embedded title, artist, album, duration and cover-art tags; display embedded artwork in track rows and player windows; edit tags and embed JPG / PNG cover art.
- Listen Together internet rooms: create / join by room code, host approval, room member list, synchronized YouTube Music playback and queue, chat, server time-sync and automatic reconnect.
- YouTube Music song search through InnerTube WEB_REMIX with NewPipe fallback.
- Adaptive Windows playback resolver ladder: signed-in InnerTube clients when connected, NewPipe, InnerTube Android/iOS, VisionOS, WEB_REMIX with locally generated BotGuard player and GVS PO tokens, then compatible AAC fallback. The account window stores the YouTube Music session using current-user Windows DPAPI protection rather than plaintext preferences. Actual Google sign-in and signed-in playback still need verification on a physical Windows device. The last successful route is remembered and tried first on subsequent plays.
- Online tracks stream progressively through JavaFX MediaPlayer via a loopback HTTP range proxy; playback can start without downloading the complete track first. The same response bytes fill a route-specific cache partial, which is validated and atomically promoted when all ranges are present. A failed direct stream falls back to the resolver download pipeline and Java Sound playback.
- The online cache remains bounded to 2 GB, with a 100 MB per-track limit and seven-day age policy; newly completed progressive-stream cache files invoke the same cache trimmer.
- Save online search results into the persistent library and manage the online cache from Settings.
- Bounded online audio cache (100 MB per track, 2 GB total, seven-day cache age) with cache-backed playback through the Windows decoder.
- Personalized YouTube Music home-feed recommendations with track shelves, alongside NewPipe song search.
- Official YouTube Music lyrics lookup, followed by the Windows synced-first multi-provider fallback chain.
- Local LRC sidecar lyrics; multi-provider lookup through LyricsPlus, Bini, SyncLRC, NetEase, LiriQo and LRCLIB, with source name shown in the player.
- Word-timed karaoke data is retained where providers supply it and highlighted in the main and floating lyrics windows.
- Song recognition using the Windows default recording device, local fingerprint generation and Shazam matching. Only the fingerprint is transmitted; captured audio is not sent.
- Windows notification-area icon with transport commands and now-playing notifications while hidden.
- Windows global play / pause, previous and next multimedia key registrations.
- Close-to-tray playback, plus separate always-on-top mini-player and lyrics windows.
- Self-contained Windows runtime, ZIP package, EXE installer and MSI installer.

## Windows-specific replacements

Android MediaStore is replaced with filesystem and file-picker access. The Android foreground audio service is replaced by the desktop player engine and a tray-resident application lifecycle. Android playback notifications and media buttons are replaced by a Windows notification-area menu and multimedia key registration. Android home-screen player widgets and the floating lyrics permission overlay are replaced by independent always-on-top desktop windows. Android microphone recording is replaced by explicit user-started capture from the default Windows recording device. Android Room playlists are represented by desktop playlists and can be imported / exported as M3U files. Android tag editing is replaced by direct filesystem tag reads and writes with jaudiotagger.

These are Windows-native behaviour equivalents, not Android APIs running on Windows.

## Remaining work

This is an incremental port, not yet full Android feature parity. Remaining gaps include videos for which YouTube's current BotGuard challenge cannot be completed by JavaFX WebView, signed-in account login/cookie behaviour verification on Windows, direct online-stream crossfade and gapless transitions, Android-equivalent player URL refresh / telemetry metadata, native Windows System Media Transport Controls metadata/artwork and button-event routing, local-Wi-Fi Listen Together discovery and local-file sharing, Opus / ALAC and less-common codec support, and real-device verification.

See PORTING_STATUS.md for the tracked list. Android-only services and resources are deliberately not copied into the Windows source set.
