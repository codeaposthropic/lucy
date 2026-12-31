# Lucy

A free music player for Android. No ads, no tracking, and no account needed. Connecting YouTube is optional.

- Plays FLAC, ALAC, WAV, AIFF, MP3, AAC, OGG and Opus from the phone, offline
- New songs on the phone are added by themselves, also with Lucy closed. Ringtones, voice notes and songs you removed stay out
- Letters down the side of the song list: slide along them to jump, with Hindi and other scripts after Z
- Songs that are in the library twice, with the same title, artist and sound, are removed by themselves. The better file stays, and the other goes to the phone's trash
- 10-band EQ with bass and air shelves, true-peak limiter, ReplayGain, crossfade and gapless albums
- Synced lyrics from `.lrc` files, YouTube Music or LRCLIB, fetched ahead of time for the songs on the phone so they work offline. Hold a line to line it up with what you hear
- Discover finds any artist, label or channel on YouTube and their songs, also with typing mistakes. Each has a page with all songs, uploads and similar artists
- New artists close to the ones in your library, and new songs from labels and channels that present them
- Discover: full songs from Audius that play in the background and can be downloaded when the artist allows it
- Free Creative Commons albums from the Internet Archive's netlabels, all downloadable, and a filter that shows only songs that can be kept
- For you: new songs based on your YouTube likes, the latest music from channels you follow, and your liked songs ([set-up](docs/google-sign-in.md)). Likes and dislikes from Spotify can shape it too ([how](docs/spotify.md))
- Album covers from YouTube Music (or the video's picture) for the songs on the phone, found by title, artist and length and kept offline
- YouTube songs in the official player with synced lyrics. Its rules apply: the video stays visible, playback pauses with the screen off, and the sound does not go through the EQ

## Install

On the phone, download [lucy.apk](https://github.com/codeaposthropic/lucy/releases/latest/download/lucy.apk), open it, and allow installs from the browser when Android asks. Android 8 or newer. What changed is on the [Releases page](https://github.com/codeaposthropic/lucy/releases).

## Build

JDK 17 or newer and the Android SDK are needed.

```sh
./gradlew :app:assembleRelease
```

The APK lands in `app/build/outputs/apk/release/`. To sign with your own key, create `signing.properties` (never commit it):

```
storeFile=lucy.keystore
storePassword=...
keyAlias=lucy
keyPassword=...
```

On GitHub, the same key can be supplied through the repository secrets `LUCY_KEYSTORE_BASE64` and `LUCY_KEYSTORE_PASSWORD`. With them, every change to `main` is published as a release. Without them each build gets a throwaway key, which can't update an installed Lucy, so it is only kept as a workflow artifact and not released.

## Test

```sh
sh scripts/make-fixtures.sh /tmp/fixtures   # needs ffmpeg
./gradlew :core:test -Dfixtures=/tmp/fixtures
```

## Layout

- `core`: plain Kotlin with no Android in it: EQ, limiter, loudness, ALAC decoder, tag reader, lyrics, title matching
- `app`: playback (Media3), storage and the screens (Compose)

## Licences of included work

Media3, AndroidX, Kotlin and Coil: Apache 2.0. Fonts (Plus Jakarta Sans, DM Sans, JetBrains Mono): SIL OFL 1.1. Icons: Lucide, ISC. Full texts are in `licenses/`.
