# Lucy

A free music player for Android and Windows. No ads, no tracking, and no account needed. Connecting YouTube is optional.

- Plays FLAC, ALAC, WAV, AIFF, MP3, AAC, OGG and Opus from the phone, offline
- New songs on the phone are added by themselves, also with Lucy closed. Ringtones, voice notes and songs you removed stay out
- Letters down the side of the song list: slide along them to jump, with Hindi and other scripts after Z
- Songs that are in the library twice, with the same title, artist and sound, are removed by themselves. The better file stays, and the other goes to the phone's trash
- 10-band EQ with bass and air shelves, true-peak limiter, ReplayGain, crossfade and gapless albums
- Synced lyrics from `.lrc` files, YouTube Music or LRCLIB, fetched ahead of time for the songs on the phone so they work offline. Hold a line to line it up with what you hear
- Discover: full songs from Audius that play in the background and can be downloaded when the artist allows it
- Free Creative Commons albums from the Internet Archive's netlabels, all downloadable, and a filter that shows only songs that can be kept
- For you: new songs based on your YouTube likes, the latest music from channels you follow, and your liked songs ([set-up](docs/google-sign-in.md)). Likes and dislikes from Spotify can shape it too ([how](docs/spotify.md))
- Album covers from YouTube Music (or the video's picture) for the songs on the phone, found by title, artist and length and kept offline
- YouTube songs in the official player with synced lyrics. Its rules apply: the video stays visible, playback pauses with the screen off, and the sound does not go through the EQ

## Lucy for PC

Plays the music on a Windows PC, and sends it to Lucy on the phone over the home network. No cloud and no account.

- Songs, albums, playlists, 10-band EQ, synced lyrics and covers in her own window. Any browser on the PC can open her too, at `http://127.0.0.1:47810`
- Send songs, albums or playlists to the phone, or let every new song go there by itself. Drag files or folders onto the window to add them
- Change the phone's library from the PC: names, likes, playlists, and which songs are on it
- The phone fetches what is new also with Lucy closed. Android decides when, 15 minutes apart at the least. With "Always ready" on, it takes seconds
- ALAC and AIFF files go to the phone, but can't be played on the PC. Discover and YouTube are only on the phone

To connect: start Lucy on the PC, choose **Connect your phone**, and allow her to use the network when Windows asks. On the phone, open **Sync**, then **Your PC**, and scan the code. Both need the same Wi-Fi. The two only talk to each other, encrypted, and the phone checks that it is the PC it was paired with.

Lucy.exe needs no installation. She isn't signed by a company Windows knows, so Windows warns the first time.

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

Lucy for PC needs Go:

```sh
cd pc && GOOS=windows CGO_ENABLED=0 go build -trimpath -ldflags "-s -w -H=windowsgui" -o Lucy.exe .
```

On GitHub, the same key can be supplied through the repository secrets `LUCY_KEYSTORE_BASE64` and `LUCY_KEYSTORE_PASSWORD`. With them, every change to `main` is published as a release. Without them each build gets a throwaway key, which can't update an installed Lucy, so it is only kept as a workflow artifact and not released.

## Test

```sh
sh scripts/make-fixtures.sh /tmp/fixtures   # needs ffmpeg
(cd pc && go test ./... && go build -o /tmp/lucy-pc .)
./gradlew :core:test -Dfixtures=/tmp/fixtures -Dpc=/tmp/lucy-pc
```

## Layout

- `core`: plain Kotlin with no Android in it: EQ, limiter, loudness, ALAC decoder, tag reader, lyrics, title matching
- `app`: playback (Media3), storage and the screens (Compose)
- `pc`: Lucy for PC, in Go, with her window in `pc/ui`. `pc/phones.go` and `core/.../pc` are the two ends of the line between PC and phone

## Licences of included work

Media3, AndroidX, Kotlin and Coil: Apache 2.0. Fonts (Plus Jakarta Sans, DM Sans, JetBrains Mono): SIL OFL 1.1. Icons: Lucide, ISC. Lucy for PC: Go and golang.org/x/sys (BSD 3-Clause), dhowden/tag (BSD 2-Clause), fyne.io/systray (Apache 2.0), skip2/go-qrcode (MIT). The code scanner is Google Play services. Full texts are in `licenses/`.
