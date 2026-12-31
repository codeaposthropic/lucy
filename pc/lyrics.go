package main

import (
	"context"
	"encoding/json"
	"io"
	"math"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"time"
)

type Lyrics struct {
	Text   string `json:"text"`
	Source string `json:"source"`
}

var lrclib = "https://lrclib.net"

// lyrics come from the song itself, or else from LRCLIB when that is allowed. What was found is kept.
func (l *Lucy) lyrics(s Song) Lyrics {
	if text := ownLyrics(s); text != "" {
		return Lyrics{text, "file"}
	}
	kept := filepath.Join(l.dir, "lyrics", s.ID+".lrc")
	if b, err := os.ReadFile(kept); err == nil && len(b) > 0 {
		return Lyrics{string(b), "LRCLIB"}
	}
	l.lock.Lock()
	ok := l.saved.OnlineLyrics
	l.lock.Unlock()
	if !ok || s.Artist == "Unknown artist" {
		return Lyrics{}
	}
	ctx, stop := context.WithTimeout(context.Background(), 12*time.Second)
	defer stop()
	q := url.Values{"track_name": {s.Title}, "artist_name": {s.Artist}}
	req, err := http.NewRequestWithContext(ctx, "GET", lrclib+"/api/search?"+q.Encode(), nil)
	if err != nil {
		return Lyrics{}
	}
	req.Header.Set("User-Agent", "Lucy")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		return Lyrics{Source: "offline"}
	}
	defer res.Body.Close()
	var found []struct {
		Duration     float64
		SyncedLyrics string
	}
	if res.StatusCode != 200 || json.NewDecoder(io.LimitReader(res.Body, 8<<20)).Decode(&found) != nil {
		return Lyrics{}
	}
	best, off := "", 4.0 // Another length is another version, and its lines would run late.
	for _, f := range found {
		if d := math.Abs(f.Duration - s.Seconds); f.SyncedLyrics != "" && d < off {
			best, off = f.SyncedLyrics, d
		}
	}
	if best == "" {
		return Lyrics{}
	}
	os.MkdirAll(filepath.Dir(kept), 0o700)
	store(kept, []byte(best))
	return Lyrics{best, "LRCLIB"}
}
