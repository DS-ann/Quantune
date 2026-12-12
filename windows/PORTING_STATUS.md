# Windows porting status

Last updated: 2026-12-12

## Implemented in the initial desktop milestone

- [x] Independent Compose Desktop Windows application project.
- [x] Separate Windows build workflow and self-contained application ZIP artifact.
- [x] Quantune branding and desktop navigation shell.
- [x] Explore, Library, Queue, Lyrics and Settings pages.
- [x] Import audio files and recursively import a music folder.
- [x] Local playback controls: play, pause, previous, next, seek and volume.
- [x] Queue reordering, shuffle and repeat-current-track controls.
- [x] MP3, WAV, AIFF and AU playback through Java Sound (decoder support varies by file encoding).
- [x] Read local .lrc sidecar files and synchronize the active line.
- [x] Reuse Android's platform-independent LyricLine, LyricWord and LineSyncedLyricTimeline source files.
- [x] Copy only the Quantune logo and the three lyric source files needed by this initial desktop project.

## Not yet ported

- [ ] Pixel-identical Android UI, responsive tablet / phone layouts and all animations.
- [ ] Online Explore catalogue, search, recommendations, artist / album / genre pages.
- [ ] YouTube / InnerTube / NewPipe resolvers and online streaming.
- [ ] Lyrics providers, automatic lyric fetching, karaoke and AI translation.
- [ ] Persistent playlists, liked songs, history, tags and database migration.
- [ ] Downloads, streaming cache, cache management and offline online-track playback.
- [ ] Gapless playback, crossfade, equalizer, audio effects and visualizers.
- [ ] Listen Together sessions and synchronization.
- [ ] Song recognition and microphone capture.
- [ ] Windows system media transport integration, taskbar controls and notifications.
- [ ] Desktop equivalents for Android home-screen widgets and floating lyrics overlays.
- [ ] Artwork extraction, metadata editing and full audio-format coverage.
- [ ] Automated desktop UI, playback, queue and LRC tests.

## Platform notes

The Android implementation is an Android application, not a shared Kotlin Multiplatform module. Its Android Activity / Service lifecycle, Media3 player, Android permissions, MediaStore, notifications, widgets and view / resource system cannot be transplanted into Windows unchanged.

The desktop target is kept separate so Android releases remain untouched. Shared business logic should be moved into platform-neutral Kotlin modules incrementally; each Android-specific capability needs a corresponding Windows implementation before it can be marked complete.
