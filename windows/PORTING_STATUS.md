# Windows porting status

Last updated: 2026-12-14

## Implemented in the Windows target

- [x] Independent Compose Desktop app, self-contained Windows runtime and EXE / MSI packaging configuration.
- [x] Dedicated Windows GitHub Actions build workflow.
- [x] Stable Windows installer upgrade identity shared by MSI / EXE releases; package versions follow `windows/version.properties`.
- [x] Windows CI verifies versioned MSI / EXE outputs and publishes SHA-256 package checksums.
- [~] Independent Windows release workflow with retry-safe version assignment, stable installer upgrade identity and GitHub Release packaging; a real release dispatch has not yet been tested.
- [x] Quantune desktop navigation and Explore, Library, Queue, Lyrics, Playlists, Liked Songs, Listening History, Song Recognition and Settings pages.
- [x] Local file and recursive folder import, persistent library and queue.
- [x] Additional pure-Java Java Sound decoders for FLAC, AAC / M4A, Ogg Vorbis and APE alongside MP3, WAV, AIFF and AU.
- [x] Local title / artist search over the Windows music library.
- [~] Windows library now provides Tracks / Artists / Albums / Genres views with genre extraction and editable genre tags; genre parsing still needs sample-file validation.
- [x] Local playback controls, seek, volume, previous / next, queue reorder, shuffle and repeat-current-track.
- [x] Ten-band software EQ with persistent gain values and common presets, applied to decoded PCM before playback.
- [x] Persistent liked tracks, listening history and named playlists.
- [x] Queue-to-playlist creation with device / YouTube Music destination; device playlists retain queue order and duplicate entries.
- [x] Upload eligible device playlists to a connected YouTube Music account, persist the remote link, and remove the linked local offline mirror when the online playlist is deleted.
- [x] Reconcile the complete YouTube Music playlist library and remove linked local offline mirrors for playlists deleted externally; incomplete/failed pagination never triggers deletion reconciliation.
- [x] Add / remove playlist entries and remove tracks from the local library.
- [x] Import / export M3U and M3U8 playlists, including relative paths, Windows drive-letter paths and file URIs; exports preserve playlist metadata and repeated entries.
- [x] Read embedded audio title, artist, album, duration and cover-art tags through jaudiotagger.
- [x] Display embedded artwork in library rows, queue/playlist track rows, the mini-player and floating mini-player; the shared cache also feeds tray and SMTC artwork.
- [x] Edit title, artist and album tags directly in local files; embed validated JPG / PNG cover artwork.
- [x] Local LRC sidecar parsing and synchronized-line timeline.
- [~] Multi-provider lyrics lookup in the Windows chain: official YouTube Music, Better Lyrics / Apple Music TTML, LyricsPlus, QQ Music QRC, KuGou KRC, Bini, SyncLRC, NetEase, LiriQo, Unison, Genius and LRCLIB. Provider endpoints and returned payloads require live-track verification.
- [x] LyricsPlus syllable timing, Bini TTML word spans, NetEase YRC word timing, LiriQo timed-word parsing, and QRC/KRC word-token parsing where the source returns usable timing.
- [x] Word-level active highlighting in the main and floating Windows lyrics windows.
- [x] Provider attribution in the Windows lyrics status line.
- [x] Windows microphone capture through the default recording device, local audio fingerprint generation and Shazam match lookup.
- [x] Windows system-tray icon with play / pause, previous / next, show app, floating windows and exit actions.
- [x] Windows multimedia-key registration for play / pause, previous and next.
- [x] Native Windows SMTC metadata/artwork session, timeline properties and routed transport/seek events via a packaged WinRT bridge; taskbar/lock-screen behaviour still needs real-device validation.
- [x] Close-to-tray behaviour so playback continues while the main window is hidden.
- [x] Tray notification when the track changes while the app is hidden.
- [x] Shared bounded artwork cache with async current/next track prefetch and keep-old-cover-until-ready behaviour.
- [x] Track-scoped seek preview and release-to-seek handoff to avoid stale drag callbacks.
- [x] Always-on-top floating mini-player and floating lyrics windows as desktop replacements for Android widgets / overlay UI.
- [x] Reuse platform-neutral Android lyric model, line timeline and fingerprint logic (with a Java Base64 adapter).

## Not yet implemented / not yet verified

- [~] Windows desktop now uses a compact icon navigation rail and reduced mini-player at narrow widths; remaining work is page-specific responsive layout and Windows-native animation/interaction polish.
- [x] YouTube Music WEB_REMIX search with NewPipe Extractor fallback, plus the dedicated JDK HTTP downloader.
- [x] Windows direct online playback through JavaFX MediaPlayer, fed by the loopback HTTP bridge with upstream User-Agent / Referer forwarding and HTTP Range support for seeking.
- [x] Range-response cache fill from the same bytes used for playback, with complete-coverage checks, Windows decoder validation, and atomic promotion to the ordinary online cache.
- [x] Direct-stream failure fallback to the resolver download pipeline and Java Sound playback.
- [x] Online stream gapless handoff and equal-power crossfade using a second paused JavaFX MediaPlayer and bounded next-track resolver/proxy preload; actual audio transition quality still needs Windows device testing.
- [x] Audio-only stream resolution and cache trimming (100 MB per track, 2 GB total, seven-day cache age).
- [x] Add remote search results to the persistent library and inspect / clear the online cache from Settings.
- [x] Windows Explore shelves, category chips, browseable album/artist/playlist cards, browse-detail pages, section-level See all routes, and home/detail continuation pagination with parser tests.
- [x] Windows-native adaptive playback resolver ladder: NewPipe, InnerTube Android/iOS, VisionOS, WEB_REMIX with locally generated BotGuard player and GVS PO tokens, and compatible AAC fallback.
- [x] Resolver preference selector, remembered last-successful route, per-resolver error reporting, and automatic failover when resolution, direct streaming, or cache download fails.
- [x] HTTP Range resume for each resolver's own partial stream file; route-specific partial files prevent mixing bytes from different signed URLs.
- [x] Windows-local BotGuard challenge execution in JavaFX WebView; player-request and streaming/GVS PO tokens are generated on-device and attached to their respective requests.
- [~] Some challenges may still fail under JavaFX WebView or require additional current browser signals; those tracks fall through to the next resolver.
- [~] Signed-in YouTube Music route: embedded Windows sign-in flow, per-user DPAPI-protected session storage, signed-in InnerTube client fallbacks and HTTP-401 session invalidation are implemented. Actual Google sign-in acceptance, cookie retrieval, expiry behaviour and authenticated playback still require verification on physical Windows 10 / 11 devices.
- [x] Official YouTube Music lyrics tab lookup on Windows, ahead of community fallbacks, with LRC and TTML parsing when available.
- [x] AI lyrics translation / pronunciation transcription with OpenRouter, OpenAI-compatible providers, Claude, DeepL and custom HTTPS endpoints; provider keys use Windows DPAPI and translated lines retain source timestamps.
- [~] Better Lyrics / Apple Music, QQ, KuGou, Unison and Genius provider adapters are implemented; live endpoint availability and sample-song timing need testing.
- [~] Import of Android Room playlist metadata, YouTube-backed playlist entries and history events; Android-local MediaStore entries cannot be mapped to Windows paths and are reported as skipped.
- [x] Bounded cache for automatically downloaded online audio used by the player.
- [x] Separate persistent Downloads folder, offline library collection, saved download restoration, progress, cancellation and delete controls.
- [x] Download queue metadata persistence and automatic resume after app restart using retained partial files and HTTP Range requests when supported by the stream origin.
- [x] Persisted scheduled offline downloads with due-job polling while Quantune is running and overdue-job recovery on next launch.
- [x] Android downloaded-track URI-manifest migration by matching saved filenames to audio files copied into a selected Windows folder; unmatched and unsafe paths are skipped.
- [x] Gapless playback and configurable equal-power crossfade for local/cached tracks with bounded PCM preloading.
- [x] Direct online stream gapless handoff and equal-power crossfade with next-stream resolution/proxy preloading.
- [~] Local waveform visualization and JavaFX live-spectrum visualization for direct online playback, with Bars/Mirror/Line styles; performance/output still needs Windows audio-device verification. Ten-band software EQ remains available.
- [x] Listen Together internet rooms: create / join, host approval, listener list, synchronized YouTube Music tracks / queue, host playback and seek, guest play / pause requests, chat, server time-sync and reconnect.
- [~] Listen Together local-Wi-Fi rooms now advertise the same DNS-SD service type as Android and include initial chat history/playback state in Android-compatible approval messages. LAN framing enforces bounded protocol lines, socket read timeouts and a 12-peer limit; cross-device/firewall verification remains.
- [~] Local audio file sharing over a room-token-protected HTTP range server and bounded guest download cache. Cross-device Windows/Android and firewall/mDNS behaviour still needs end-to-end testing.
- [~] Song recognition capture now negotiates 44.1/48 kHz mono or stereo Windows input and normalizes it to 16 kHz mono; real microphone/Shazam matching still needs Windows hardware verification.
- [ ] Listen Together verified end-to-end with Android and Windows devices against the deployed room server.
- [~] Native Windows SMTC metadata/artwork session, playback timeline, taskbar/lock-screen transport and seek-event routing implemented through a packaged WinRT bridge; behaviour needs verification on Windows 10/11 devices.
- [~] Added Java Sound Opus and ALAC decoder dependencies (ALAC supports 16/24-bit); real sample-file playback and the remaining less-common codec coverage still need verification.
- [~] Embedded artwork validation now uses installed ImageIO readers with an 8 MB / 40-megapixel bound and rejects malformed payloads before tag writes. Full coverage across every supported container and every UI surface still needs sample-file/device verification.
- [~] Added automated Windows tests for Android offline-download manifest migration, AI lyric translation parsing/sync alignment, Explore browse/continuation parsing, bounded local-room protocol framing, waveform analysis, metadata failure handling, LRC parsing, M3U round trips and PCM downmix/resampling. Playback, media-key, microphone hardware and full UI automation remain to be added.
- [ ] Verify native installers and playback on real Windows 10 / 11 devices.

## Platform mapping

| Android capability | Windows implementation |
|---|---|
| MediaStore / storage permission | Windows file picker, filesystem scanning and per-user library paths |
| MediaSessionService / foreground playback | Desktop audio engine with close-to-tray lifecycle and native Windows SMTC bridge |
| Playback notification and action buttons | System-tray menu, track-change notice and native Windows SMTC metadata/artwork and taskbar/lock-screen transport |
| Media buttons | Windows multimedia-key registration |
| Home-screen widgets | Always-on-top desktop mini-player window |
| Floating lyrics overlay permission | Always-on-top desktop lyrics window |
| SharedPreferences / Room | Per-user Preferences store, M3U / M3U8 import-export and an Android Room database importer; platform-local media paths still need manual re-linking |
| Microphone permission / AudioRecord | Explicit capture request from the default Windows recording device; Windows privacy settings govern access |
| Android tag editor / MediaStore tag write | Direct jaudiotagger reads/writes to local audio files and embedded cover-art display |
| Android lifecycle / splash | Desktop window lifecycle and close-to-tray behaviour |

These implementations provide equivalent interaction patterns, not Android API compatibility.

The Windows target remains isolated under windows/; Android releases and the main branch are not changed by this port.
