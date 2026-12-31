#!/bin/sh
# Makes small tagged audio files in every supported format. Needs ffmpeg.
# Usage: scripts/make-fixtures.sh /tmp/fixtures && ./gradlew :core:test -Dfixtures=/tmp/fixtures
set -e
out="$1"; mkdir -p "$out"; cd "$out"
ff() { ffmpeg -nostdin -hide_banner -loglevel error -y "$@"; }
ff -f lavfi -i testsrc=size=300x300:rate=1 -frames:v 1 cover.jpg
SRC="aevalsrc=0.6*sin(2*PI*220*t)+0.25*random(0)*sin(3*t)|0.5*sin(2*PI*330*t)+0.1*random(1):s=48000:d=3"
ff -f lavfi -i "$SRC" -ar 44100 -c:a pcm_s16le base.wav
ff -f lavfi -i "$SRC" -c:a pcm_s24le base24.wav
set -- -metadata "title=Títle One" -metadata "artist=The Artist" -metadata "album=Albüm" -metadata "track=7/12" -metadata "REPLAYGAIN_TRACK_GAIN=-6.50 dB"
COVER="-i cover.jpg -map 0:a -map 1:v -c:v copy -disposition:v attached_pic"
ff -i base.wav $COVER "$@" -c:a flac tagged.flac
ff -i base24.wav $COVER "$@" -c:a flac -sample_fmt s32 -bits_per_raw_sample 24 tagged24.flac
ff -i base.wav $COVER "$@" -id3v2_version 3 -c:a libmp3lame -b:a 192k tagged.mp3
ff -i base.wav $COVER "$@" -id3v2_version 4 -c:a libmp3lame -b:a 192k tagged-v4.mp3
ff -i base.wav $COVER "$@" -c:a aac tagged.m4a
ff -i base.wav $COVER "$@" -c:a alac tagged-alac.m4a
ff -i base24.wav $COVER "$@" -c:a alac -sample_fmt s32p tagged-alac24.m4a
ff -i base.wav "$@" -c:a libvorbis tagged.ogg
ff -i base.wav "$@" -c:a libopus tagged.opus
ff -i base.wav "$@" tagged.wav
ff -i base.wav "$@" -write_id3v2 1 tagged.aiff
ff -i base.wav -ac 1 -sample_fmt s16p -c:a alac alac-mono.m4a
ff -f lavfi -i "aevalsrc=0:s=44100:d=1" -sample_fmt s16p -c:a alac alac-silence.m4a
ff -f lavfi -i "anoisesrc=d=1:a=1:r=44100" -ac 2 -sample_fmt s16p -c:a alac alac-noise.m4a
for f in *alac*.m4a; do case $f in *24*) c=s24le;; *) c=s16le;; esac; ff -i "$f" -map 0:a -f $c -c:a pcm_$c "$f.pcm"; done
