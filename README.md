# Lucy

A free music player for Android. No ads, no tracking, and no account needed. Connecting YouTube is optional.

- Plays FLAC, ALAC, WAV, AIFF, MP3, AAC, OGG and Opus from the phone, offline
- New songs on the phone are added by themselves, also with Lucy closed. Ringtones, voice notes and songs you removed stay out
- Letters down the side of the song list: slide along them to jump, with Hindi and other scripts after Z
- Songs that are in the library twice, with the same title, artist and sound, are removed by themselves. The better file stays, and the other goes to the phone's trash
- Browse by song, album, artist, genre or folder, pin what you like to Home, and edit the details of many songs at once (in Lucy only, the files are not touched)
- Daily mixes from your own songs, made on the phone, and smart playlists that fill themselves by rules
- Listening stats: top songs and artists by month or year, counted on the phone and sent nowhere
- When the queue ends, similar songs from your library and from Audius go on. Earlier queues remember their place
- 10-band EQ with bass and air shelves, six parametric filters, true-peak limiter, ReplayGain, crossfade, mixing on the beat and gapless albums
- Corrections for thousands of measured headphones and earbuds from [AutoEq](https://github.com/jaakkopasanen/AutoEq). A pair that nobody has measured can be tuned by ear in five questions
- Speed and pitch, each on its own
- Synced lyrics from `.lrc` files, YouTube Music or LRCLIB, fetched ahead of time for the songs on the phone so they work offline. Hold a line to line it up with what you hear
- Lucy listens to each song on the phone once, finds where the words are sung and lines the lyrics up with that very file. On the phone itself, with [YAMNet](https://www.kaggle.com/models/google/yamnet) (Apache 2.0)
- Albums by mood and genre, such as Romantic, Pop or Party, made from your own songs by their genre, words and sound
- Lyrics translated into English, Hindi or Nepali with Google Translate, and Hindi and Nepali in English letters
- Home screen widget, Android Auto ([switch it on](#android-auto)) and Google Cast to a TV or speaker
- Dark and light look, in the colour of the cover or one you choose
- Backup of everything Lucy knows in one file, to restore on another phone
- Discover finds any artist, label or channel on YouTube and their songs, also with typing mistakes. Each has a page with all songs, uploads and similar artists
- New artists close to the ones in your library, and new songs from labels and channels that present them
- Discover: full songs from Audius that play in the background and can be downloaded when the artist allows it
- Free Creative Commons albums from the Internet Archive's netlabels, all downloadable, and a filter that shows only songs that can be kept
- A filter in Discover for songs that play on with the screen off
- A YouTube video window you can drag anywhere, in two sizes and full screen
- For you: new songs based on your YouTube likes, the latest music from channels you follow, and your liked songs ([set-up](docs/google-sign-in.md)). Likes and dislikes from Spotify can shape it too ([how](docs/spotify.md))
- Album covers from YouTube Music (or the video's picture) for the songs on the phone, found by title, artist and length and kept offline
- YouTube songs in the official player with synced lyrics. Its rules apply: the video stays visible, playback pauses with the screen off, and the sound does not go through the EQ

## Install

On the phone, download [lucy.apk](https://github.com/codeaposthropic/lucy/releases/latest/download/lucy.apk), open it, and allow installs from the browser when Android asks. Android 8 or newer. What changed is on the [Releases page](https://github.com/codeaposthropic/lucy/releases).

## Android Auto

Android Auto hides apps that don't come from the Play Store until you allow them once. In the Android Auto settings on the phone, tap Version until developer settings open, then turn on Unknown sources in the menu at the top right. After that Lucy shows up in the car.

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
./gradlew :core:test :app:testDebugUnitTest -Dfixtures=/tmp/fixtures
```

## Layout

- `core`: plain Kotlin with no Android in it: EQ, limiter, loudness, ALAC decoder, tag reader, lyrics, title matching
- `app`: playback (Media3), storage and the screens (Compose)

## Licences of included work

Media3, AndroidX, Kotlin and Coil: Apache 2.0. Fonts (Plus Jakarta Sans, DM Sans, JetBrains Mono): SIL OFL 1.1. Icons: Lucide, ISC. Headphone corrections: AutoEq by Jaakko Pasanen, MIT. Full texts are in `licenses/`.
