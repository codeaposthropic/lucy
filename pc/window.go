package main

import (
	"embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"time"

	qr "github.com/skip2/go-qrcode"
)

//go:embed ui
var ui embed.FS

// windowRoutes serve Lucy's own window. Only this PC can reach them.
func (l *Lucy) windowRoutes() http.Handler {
	m := http.NewServeMux()
	files, _ := fs.Sub(ui, "ui")
	m.Handle("GET /", http.FileServerFS(files))
	m.HandleFunc("GET /api/hello", func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, "lucy") })
	m.HandleFunc("GET /api/state", func(w http.ResponseWriter, r *http.Request) { reply(w, l.state()) })
	m.HandleFunc("GET /api/songs", func(w http.ResponseWriter, r *http.Request) {
		l.lock.Lock()
		songs := l.songs
		l.lock.Unlock()
		if songs == nil {
			songs = []Song{}
		}
		reply(w, songs)
	})
	m.HandleFunc("GET /api/phone/{id}", func(w http.ResponseWriter, r *http.Request) {
		l.lock.Lock()
		p := l.phone(r.PathValue("id"))
		var v PhoneLibrary
		if p != nil {
			v = p.view()
		}
		l.lock.Unlock()
		if p == nil {
			http.NotFound(w, r)
			return
		}
		reply(w, v)
	})
	m.HandleFunc("GET /api/audio/{id}", func(w http.ResponseWriter, r *http.Request) {
		s, ok := l.song(r.PathValue("id"))
		if !ok {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", audio[ext(s.Name)])
		http.ServeFile(w, r, s.Path)
	})
	m.HandleFunc("GET /api/art/{id}", func(w http.ResponseWriter, r *http.Request) {
		if s, ok := l.song(r.PathValue("id")); ok {
			if b, _ := artwork(s); len(b) > 0 {
				picture(w, b)
				return
			}
		}
		http.NotFound(w, r)
	})
	m.HandleFunc("GET /api/phone-art/{name}", func(w http.ResponseWriter, r *http.Request) {
		if b, err := os.ReadFile(l.coverPath(r.PathValue("name"))); err == nil && len(b) > 0 {
			picture(w, b)
			return
		}
		http.NotFound(w, r)
	})
	m.HandleFunc("GET /api/lyrics/{id}", func(w http.ResponseWriter, r *http.Request) {
		if s, ok := l.song(r.PathValue("id")); ok {
			reply(w, l.lyrics(s))
			return
		}
		http.NotFound(w, r)
	})
	m.HandleFunc("GET /api/folders", func(w http.ResponseWriter, r *http.Request) { reply(w, listFolders(r.URL.Query().Get("in"))) })
	m.HandleFunc("GET /api/events", l.events)
	m.HandleFunc("POST /api/do", l.do)
	m.HandleFunc("POST /api/drop", l.drop)
	return guard(m)
}

// guard keeps web pages from other sites, and other devices, away from the window's own addresses.
func guard(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		host, _, _ := strings.Cut(r.Host, ":")
		site := r.Header.Get("Sec-Fetch-Site")
		foreign := site != "" && site != "same-origin" && site != "none" && (strings.HasPrefix(r.URL.Path, "/api/") || r.Method != "GET")
		if host != "127.0.0.1" && host != "localhost" || foreign || r.Method != "GET" && r.Header.Get("X-Lucy") == "" {
			http.Error(w, "not allowed", http.StatusForbidden)
			return
		}
		h := w.Header()
		h.Set("Content-Security-Policy", "default-src 'self'; img-src 'self' data: blob:; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'")
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("Cache-Control", "no-cache")
		next.ServeHTTP(w, r)
	})
}

func picture(w http.ResponseWriter, b []byte) {
	kind := http.DetectContentType(b)
	if !strings.HasPrefix(kind, "image/") {
		http.Error(w, "not a picture", http.StatusNotFound)
		return
	}
	w.Header().Set("Content-Type", kind)
	w.Header().Set("Cache-Control", "private, max-age=86400")
	w.Write(b)
}

func (l *Lucy) state() any {
	l.lock.Lock()
	defer l.lock.Unlock()
	phones := []any{}
	for _, p := range l.saved.Phones {
		bytes := int64(0)
		for _, q := range p.Queue {
			if q.Note == "" {
				bytes += l.byID[q.Song].Size
			}
		}
		held := []string{}
		for id := range p.held() {
			if _, ok := l.byID[id]; ok {
				held = append(held, id)
			}
		}
		slices.Sort(held)
		phones = append(phones, map[string]any{
			"id": p.ID, "name": p.Name, "seen": p.Seen, "online": p.online(), "auto": p.Auto, "known": p.Hash != "",
			"queue": append([]Queued{}, p.Queue...), "bytes": bytes, "changes": len(p.Commands), "sending": p.sending, "sent": p.sent, "has": held, "count": len(p.Library.Songs),
		})
	}
	var pairing any
	if p := l.pairing; p != nil && time.Now().Before(p.Until) {
		where := addresses()
		text := fmt.Sprintf("lucy-pc:1?c=%s&i=%s&p=%d&h=%s", p.Code, l.saved.ID, l.port, url.QueryEscape(strings.Join(where, ",")))
		pairing = map[string]any{"code": p.Code[:5] + "-" + p.Code[5:], "until": p.Until.UnixMilli(), "addresses": where, "port": l.port, "qr": squares(text), "link": text}
	}
	return map[string]any{
		"version": version, "name": pcName(), "folders": append([]string{}, l.saved.Folders...), "scanning": l.scanning, "count": len(l.songs),
		"playlists": append([]Playlist{}, l.saved.Playlists...), "liked": append([]string{}, l.saved.Liked...), "onlineLyrics": l.saved.OnlineLyrics,
		"phones": phones, "pairing": pairing, "problem": l.problem, "startsWithPC": startsWithPC(), "canStartWithPC": canStartWithPC,
	}
}

// squares is the QR code as rows of 0 and 1, which the window draws itself.
func squares(text string) []string {
	c, err := qr.New(text, qr.Medium)
	if err != nil {
		return nil
	}
	c.DisableBorder = true
	var rows []string
	for _, row := range c.Bitmap() {
		b := make([]byte, len(row))
		for i, on := range row {
			b[i] = '0'
			if on {
				b[i] = '1'
			}
		}
		rows = append(rows, string(b))
	}
	return rows
}

// events tells the window that something changed. It then asks for the new state.
func (l *Lucy) events(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "text/event-stream")
	out := http.NewResponseController(w)
	for {
		c := l.changed.wait()
		if _, err := io.WriteString(w, "data: 1\n\n"); err != nil || out.Flush() != nil {
			return
		}
		select {
		case <-c:
		case <-time.After(15 * time.Second): // Whether a phone is still there shows only with time.
		case <-r.Context().Done():
			return
		}
		time.Sleep(150 * time.Millisecond)
	}
}

type request struct {
	Do       string
	Phone    string
	Songs    []string
	Playlist string
	Name     string
	Path     string
	On       bool
	Song     string
	Title    string
	Artist   string
	Album    string
}

func (l *Lucy) do(w http.ResponseWriter, r *http.Request) {
	var q request
	if json.NewDecoder(io.LimitReader(r.Body, 16<<20)).Decode(&q) != nil {
		http.Error(w, "bad request", http.StatusBadRequest)
		return
	}
	if q.Do == "pair" {
		l.listen()
	}
	result, err := l.act(q)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	reply(w, result)
}

var errGone = errors.New("That is no longer there.")

func (l *Lucy) act(q request) (any, error) {
	l.lock.Lock()
	defer l.lock.Unlock()
	defer l.touch()
	ok := map[string]any{}
	var p *Phone
	if q.Phone != "" {
		if p = l.phone(q.Phone); p == nil {
			return nil, errGone
		}
	}
	name := strings.TrimSpace(q.Name)
	at := slices.IndexFunc(l.saved.Playlists, func(x Playlist) bool { return x.ID == q.Playlist })
	switch q.Do {
	case "pair":
		if l.problem != "" {
			return nil, errors.New(l.problem + ".")
		}
		l.startPairing()
	case "stopPairing":
		l.pairing = nil
	case "addFolder":
		if !isDir(q.Path) {
			return nil, errors.New("That folder can't be opened.")
		}
		path := filepath.Clean(q.Path)
		for _, f := range l.saved.Folders {
			if inside(f, path) {
				return nil, errors.New("Lucy already looks in there.")
			}
		}
		l.saved.Folders = append(slices.DeleteFunc(l.saved.Folders, func(f string) bool { return inside(path, f) }), path)
		l.look()
	case "removeFolder":
		l.saved.Folders = slices.DeleteFunc(l.saved.Folders, func(f string) bool { return f == q.Path })
		l.look()
	case "scan":
		l.look()
	case "onlineLyrics":
		l.saved.OnlineLyrics = q.On
	case "startWithPC":
		return ok, startWithPC(q.On)
	case "quit":
		time.AfterFunc(200*time.Millisecond, l.quit)
	case "like":
		l.saved.Liked = slices.DeleteFunc(l.saved.Liked, func(id string) bool { return id == q.Song })
		if q.On {
			l.saved.Liked = append(l.saved.Liked, q.Song)
		}
	case "playlist":
		if name == "" {
			return nil, errors.New("Give the playlist a name.")
		}
		if q.Songs == nil {
			q.Songs = []string{}
		}
		if at < 0 {
			l.saved.Playlists = append(l.saved.Playlists, Playlist{random(8), name, unique(q.Songs)})
			ok["id"] = l.saved.Playlists[len(l.saved.Playlists)-1].ID
		} else {
			l.saved.Playlists[at] = Playlist{q.Playlist, name, unique(q.Songs)}
		}
	case "dropPlaylist":
		if at >= 0 {
			l.saved.Playlists = slices.Delete(l.saved.Playlists, at, at+1)
		}
	default:
		if p == nil {
			return nil, errors.New("Unknown request.")
		}
		return ok, l.actOnPhone(p, q, name, at, ok)
	}
	return ok, nil
}

func (l *Lucy) actOnPhone(p *Phone, q request, name string, at int, ok map[string]any) error {
	switch q.Do {
	case "send":
		ok["added"] = l.send(p, q.Songs)
	case "unsend":
		l.unsend(p, q.Songs)
	case "auto":
		p.Auto = q.On
		l.fill(p)
	case "sendPlaylist":
		if at < 0 {
			return errGone
		}
		list := l.saved.Playlists[at]
		ok["added"] = l.send(p, list.Songs)
		l.command(p, Command{Do: "playlist", Playlist: list.ID, Name: list.Name, Songs: list.Songs})
	case "phoneName":
		if strings.TrimSpace(q.Title) == "" {
			return errors.New("A song needs a title.")
		}
		l.command(p, Command{Do: "name", Song: q.Song, Title: strings.TrimSpace(q.Title), Artist: strings.TrimSpace(q.Artist), Album: strings.TrimSpace(q.Album)})
	case "phoneLike":
		l.command(p, Command{Do: "like", Song: q.Song, On: q.On})
	case "phoneRemove":
		for _, id := range q.Songs {
			l.command(p, Command{Do: "remove", Song: id})
		}
	case "phonePlaylist":
		if name == "" {
			return errors.New("Give the playlist a name.")
		}
		id := q.Playlist
		if id == "" {
			id = random(8)
		}
		ok["id"] = id
		l.command(p, Command{Do: "playlist", Playlist: id, Name: name, Songs: unique(q.Songs)})
	case "phoneDropPlaylist":
		l.command(p, Command{Do: "dropPlaylist", Playlist: q.Playlist})
	case "forgetPhone":
		l.saved.Phones = slices.DeleteFunc(l.saved.Phones, func(x *Phone) bool { return x == p })
		l.ring()
	default:
		return errors.New("Unknown request.")
	}
	return nil
}

func unique(list []string) []string {
	seen := map[string]bool{}
	out := []string{}
	for _, s := range list {
		if !seen[s] {
			seen[s] = true
			out = append(out, s)
		}
	}
	return out
}

// drop takes a file that was dragged onto the window and keeps a copy in the music folder.
func (l *Lucy) drop(w http.ResponseWriter, r *http.Request) {
	name := safeName(r.URL.Query().Get("name"))
	if audio[ext(name)] == "" && ext(name) != ".lrc" {
		http.Error(w, "Lucy doesn't know this kind of file.", http.StatusBadRequest)
		return
	}
	l.lock.Lock()
	base := ""
	for _, f := range l.saved.Folders {
		if isDir(f) {
			base = f
			break
		}
	}
	l.lock.Unlock()
	if base == "" {
		http.Error(w, "Add a music folder in Settings first.", http.StatusBadRequest)
		return
	}
	dir := filepath.Join(base, "Added to Lucy")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		http.Error(w, "Lucy can't write to "+base+".", http.StatusInternalServerError)
		return
	}
	part, err := os.CreateTemp(dir, ".lucy-*.part")
	if err != nil {
		http.Error(w, "Lucy can't write to "+dir+".", http.StatusInternalServerError)
		return
	}
	defer os.Remove(part.Name())
	n, err := io.Copy(part, r.Body)
	if e := part.Close(); err == nil {
		err = e
	}
	if err != nil || n == 0 || r.ContentLength > 0 && n != r.ContentLength {
		http.Error(w, "The file did not arrive whole.", http.StatusBadRequest)
		return
	}
	path := filepath.Join(dir, name)
	for i := 2; ; i++ {
		info, err := os.Stat(path)
		if err != nil {
			break
		}
		if info.Size() == n { // It is there already.
			reply(w, map[string]string{"id": songID(info.Name(), n)})
			return
		}
		path = filepath.Join(dir, fmt.Sprintf("%s (%d)%s", stem(name), i, filepath.Ext(name)))
	}
	if err := os.Rename(part.Name(), path); err != nil {
		http.Error(w, "Lucy can't write to "+dir+".", http.StatusInternalServerError)
		return
	}
	os.Chmod(path, 0o644)
	if ext(name) != ".lrc" {
		info, err := os.Stat(path)
		if err == nil {
			_, err = readSong(path, "", info)
		}
		if err != nil {
			os.Remove(path)
			http.Error(w, "Not a music file Lucy can play.", http.StatusBadRequest)
			return
		}
	}
	reply(w, map[string]string{"id": songID(filepath.Base(path), n)})
}

var unsafe = regexp.MustCompile(`[<>:"/\\|?*\x00-\x1f]`)

func safeName(name string) string {
	name = strings.TrimLeft(strings.TrimRight(unsafe.ReplaceAllString(name, "_"), ". "), ".")
	if reserved := strings.ToUpper(stem(name)); slices.Contains([]string{"CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "LPT1", "LPT2", "LPT3"}, reserved) {
		name = "_" + name
	}
	return name
}

type folderList struct {
	In      string   `json:"in"`
	Up      string   `json:"up"`
	Folders []string `json:"folders"`
	Places  []string `json:"places"`
}

// listFolders lets the window show a folder picker, because a web page can't open the one of Windows.
func listFolders(in string) folderList {
	out := folderList{Folders: []string{}, Places: drives()}
	home, _ := os.UserHomeDir()
	for _, n := range []string{"Music", "Downloads", "Desktop", "Documents"} {
		if p := filepath.Join(home, n); isDir(p) {
			out.Places = append(out.Places, p)
		}
	}
	if in == "" || !isDir(in) {
		in = home
	}
	out.In = filepath.Clean(in)
	if up := filepath.Dir(out.In); up != out.In {
		out.Up = up
	}
	list, _ := os.ReadDir(out.In)
	for _, e := range list {
		if e.IsDir() && !strings.HasPrefix(e.Name(), ".") && !strings.HasPrefix(e.Name(), "$") {
			out.Folders = append(out.Folders, filepath.Join(out.In, e.Name()))
		}
	}
	return out
}
