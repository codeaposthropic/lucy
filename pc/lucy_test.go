package main

import (
	"math"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func start(t *testing.T) (*Lucy, *httptest.Server, string) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	t.Setenv("USERPROFILE", home)
	music := filepath.Join(home, "Music")
	os.MkdirAll(music, 0o755)
	l, err := open(filepath.Join(home, "data"))
	if err != nil {
		t.Fatal(err)
	}
	s := httptest.NewServer(l.windowRoutes())
	t.Cleanup(s.Close)
	return l, s, music
}

func wav(seconds int) []byte {
	b := []byte("RIFF\x00\x00\x00\x00WAVEfmt \x10\x00\x00\x00\x01\x00\x01\x00\x40\x1f\x00\x00\x80\x3e\x00\x00\x02\x00\x10\x00data")
	n := seconds * 16000
	b = append(b, byte(n), byte(n>>8), byte(n>>16), byte(n>>24))
	return append(b, make([]byte, n)...)
}

func post(t *testing.T, url, body string, more ...string) int {
	r, _ := http.NewRequest("POST", url, strings.NewReader(body))
	r.Header.Set("X-Lucy", "1")
	for i := 0; i+1 < len(more); i += 2 {
		r.Header.Set(more[i], more[i+1])
	}
	a, err := http.DefaultClient.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	a.Body.Close()
	return a.StatusCode
}

func TestDroppedFilesAreKept(t *testing.T) {
	l, s, music := start(t)
	good := string(wav(3))
	for name, want := range map[string]int{"A - B.wav": 200, "..%2F..%2Fevil.wav": 200, "evil.exe": 400, "CON.wav": 200} {
		if got := post(t, s.URL+"/api/drop?name="+strings.ReplaceAll(name, " ", "%20"), good); got != want {
			t.Errorf("%s: %d instead of %d", name, got, want)
		}
	}
	if got := post(t, s.URL+"/api/drop?name=noise.mp3", strings.Repeat("no music ", 99)); got != 400 {
		t.Error("noise was taken for a song: ", got)
	}
	post(t, s.URL+"/api/drop?name=A%20-%20B.wav", good) // A second time changes nothing.
	list, _ := os.ReadDir(filepath.Join(music, "Added to Lucy"))
	if len(list) != 3 {
		t.Error("files: ", list)
	}
	l.scanNow()
	if len(l.songs) != 3 {
		t.Fatal("songs: ", l.songs)
	}
	for _, x := range l.songs {
		if x.Name == "A - B.wav" && (x.Artist != "A" || x.Title != "B" || math.Abs(x.Seconds-3) > .01) {
			t.Error(x)
		}
	}
}

func TestOtherSitesStayOut(t *testing.T) {
	_, s, _ := start(t)
	if post(t, s.URL+"/api/do", `{"do":"scan"}`, "Sec-Fetch-Site", "cross-site") != 403 || post(t, s.URL+"/api/do", `{"do":"scan"}`, "X-Lucy", "") != 403 {
		t.Error("another site can give orders")
	}
	r, _ := http.NewRequest("GET", s.URL+"/api/state", nil)
	r.Host = "evil.example:80"
	if a, _ := http.DefaultClient.Do(r); a.StatusCode != 403 {
		t.Error("another name leads here")
	}
}

func TestMissingFolderKeepsItsSongs(t *testing.T) {
	l, _, music := start(t)
	os.WriteFile(filepath.Join(music, "a.wav"), wav(2), 0o644)
	l.scanNow()
	os.Rename(music, music+"-away")
	l.scanNow()
	if len(l.songs) != 1 {
		t.Error("an unplugged disk emptied the library")
	}
	os.Rename(music+"-away", music)
	os.Remove(filepath.Join(music, "a.wav"))
	l.scanNow()
	if len(l.songs) != 0 {
		t.Error("a deleted song stayed")
	}
}

func TestQueue(t *testing.T) {
	l, _, music := start(t)
	for i, n := range []string{"a.wav", "b.wav", "c.wav"} {
		os.WriteFile(filepath.Join(music, n), wav(i+2), 0o644)
	}
	l.scanNow()
	ids := map[string]string{}
	for _, s := range l.songs {
		ids[s.Name] = s.ID
	}
	p := &Phone{ID: "p", Auto: true}
	l.saved.Phones = []*Phone{p}
	reply, _ := l.plan(p, syncAsk{Hash: "1"})
	if !reply.NeedLibrary || len(p.Queue) != 0 {
		t.Fatal("songs were queued before anyone knew what is on the phone")
	}
	reply, songs := l.plan(p, syncAsk{Hash: "1", Library: &PhoneLibrary{Songs: []PhoneSong{{ID: ids["a.wav"]}}, Gone: []string{ids["b.wav"]}}})
	if len(songs) != 1 || songs[0].Name != "c.wav" {
		t.Fatal("only c is missing: ", songs)
	}
	// A removed song goes back only when someone asks.
	if l.send(p, []string{ids["b.wav"], ids["a.wav"]}) != 1 {
		t.Error(p.Queue)
	}
	// A playlist waits for its songs. The window shows it already.
	l.command(p, Command{Do: "playlist", Playlist: "x", Name: "X", Songs: []string{ids["b.wav"]}})
	l.command(p, Command{Do: "playlist", Playlist: "x", Name: "Y", Songs: []string{ids["b.wav"]}})
	if len(p.Commands) != 1 || len(p.ready()) != 0 || p.view().Playlists[0].Name != "Y" {
		t.Error(p.Commands)
	}
	l.unsend(p, []string{ids["b.wav"], ids["c.wav"]})
	if l.fill(p); len(p.Queue) != 0 || len(p.ready()) != 1 {
		t.Error("a song taken off the queue came back")
	}
}

func TestStateSurvivesARestart(t *testing.T) {
	l, _, _ := start(t)
	l.saved.Playlists = []Playlist{{"1", "Mix", []string{"a"}}}
	l.touch()
	l.save()
	again, err := open(l.dir)
	if err != nil || len(again.saved.Playlists) != 1 || again.saved.ID != l.saved.ID || string(again.saved.Cert) != string(l.saved.Cert) {
		t.Error(err, again.saved.Playlists)
	}
}

func TestPairingRunsOut(t *testing.T) {
	l, _, _ := start(t)
	s := httptest.NewServer(l.phoneRoutes())
	defer s.Close()
	try := func(proof string) int {
		return post(t, s.URL+"/v1/pair", `{"phone":"p","name":"x","proof":"`+proof+`"}`)
	}
	if try("x") != 410 {
		t.Error("paired without a code")
	}
	p := l.startPairing()
	for range pairingTries {
		if try("x") != 403 {
			t.Error("wrong code")
		}
	}
	if try(proof(p.key, "phone p")) != 410 {
		t.Error("guessing never ends")
	}
	p = l.startPairing()
	p.Until = time.Now().Add(-time.Second)
	if try(proof(p.key, "phone p")) != 410 {
		t.Error("an old code works")
	}
	p = l.startPairing()
	if try(proof(p.key, "phone p")) != 200 || post(t, s.URL+"/v1/sync", "{}") != 401 {
		t.Error("pairing")
	}
}
