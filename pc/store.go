package main

import (
	"encoding/json"
	"log"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"time"
)

func itoa(n int64) string { return strconv.FormatInt(n, 10) }

type Playlist struct {
	ID    string   `json:"id"`
	Name  string   `json:"name"`
	Songs []string `json:"songs"`
}

// Saved is everything Lucy remembers between two starts, apart from the song list, which has its own file.
type Saved struct {
	ID           string     `json:"id"`
	Key          []byte     `json:"key"`
	Cert         []byte     `json:"cert"`
	Folders      []string   `json:"folders"`
	Playlists    []Playlist `json:"playlists"`
	Liked        []string   `json:"liked"`
	OnlineLyrics bool       `json:"onlineLyrics"`
	Phones       []*Phone   `json:"phones"`
}

// Lucy is the whole program. The lock guards everything below it.
type Lucy struct {
	dir string

	lock     sync.Mutex
	saved    Saved
	songs    []Song
	byID     map[string]Song
	scanning bool
	dirty    bool
	dirtySet bool // the song list changed
	pairing  *Pairing
	problem  string // why phones can't reach this PC

	changed listeners // for the window
	work    listeners // for waiting phones
	rev     int64     // goes up when a phone has something to fetch

	scan chan struct{}
	port int // where phones connect, 0 until it is needed
	quit func()
}

// listeners wakes everyone who waits.
type listeners struct {
	lock sync.Mutex
	c    chan struct{}
}

func (l *listeners) wait() <-chan struct{} {
	l.lock.Lock()
	defer l.lock.Unlock()
	if l.c == nil {
		l.c = make(chan struct{})
	}
	return l.c
}

func (l *listeners) wake() {
	l.lock.Lock()
	defer l.lock.Unlock()
	if l.c != nil {
		close(l.c)
		l.c = nil
	}
}

func open(dir string) (*Lucy, error) {
	if err := os.MkdirAll(filepath.Join(dir, "covers"), 0o700); err != nil {
		return nil, err
	}
	l := &Lucy{dir: dir, rev: time.Now().UnixMilli(), scan: make(chan struct{}, 1), byID: map[string]Song{}}
	l.saved.OnlineLyrics = true
	if err := load(filepath.Join(dir, "lucy.json"), &l.saved); err != nil {
		return nil, err
	}
	load(filepath.Join(dir, "songs.json"), &l.songs) // It can always be built again.
	l.index()
	if l.saved.ID == "" {
		l.saved.ID = random(8)
	}
	if len(l.saved.Cert) == 0 {
		var err error
		if l.saved.Key, l.saved.Cert, err = newCertificate(); err != nil {
			return nil, err
		}
	}
	if l.saved.Folders == nil {
		if home, err := os.UserHomeDir(); err == nil {
			if music := filepath.Join(home, "Music"); isDir(music) {
				l.saved.Folders = []string{music}
			}
		}
	}
	l.dirty = true
	l.save()
	return l, nil
}

func isDir(p string) bool {
	i, err := os.Stat(p)
	return err == nil && i.IsDir()
}

func (l *Lucy) index() {
	l.byID = make(map[string]Song, len(l.songs))
	for _, s := range l.songs {
		l.byID[s.ID] = s
	}
}

// touch notes a change that must be saved and shown. Call it with the lock held.
func (l *Lucy) touch() {
	l.dirty = true
	l.changed.wake()
}

// ring tells waiting phones to come and look. Call it with the lock held.
func (l *Lucy) ring() {
	l.rev++
	l.touch()
	l.work.wake()
}

func (l *Lucy) save() {
	l.lock.Lock()
	var state, songs []byte
	if l.dirty {
		state, _ = json.Marshal(l.saved)
		l.dirty = false
	}
	if l.dirtySet {
		songs, _ = json.Marshal(l.songs)
		l.dirtySet = false
	}
	l.lock.Unlock()
	if state != nil {
		store(filepath.Join(l.dir, "lucy.json"), state)
	}
	if songs != nil {
		store(filepath.Join(l.dir, "songs.json"), songs)
	}
}

func (l *Lucy) keepSaving() {
	for range time.Tick(time.Second) {
		l.save()
	}
}

func load(path string, into any) error {
	b, err := os.ReadFile(path)
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		return err
	}
	if err := json.Unmarshal(b, into); err != nil {
		// Keep the damaged file instead of writing over it.
		log.Print("damaged file ", path, ": ", err)
		return os.Rename(path, path+".damaged")
	}
	return nil
}

// store never leaves half a file behind.
func store(path string, b []byte) {
	part := path + ".part"
	if err := os.WriteFile(part, b, 0o600); err != nil {
		log.Print(err)
		return
	}
	if err := os.Rename(part, path); err != nil {
		log.Print(err)
	}
}

// look asks for a scan of the music folders soon.
func (l *Lucy) look() {
	select {
	case l.scan <- struct{}{}:
	default:
	}
}

func (l *Lucy) keepLooking() {
	l.look()
	tick := time.Tick(time.Minute)
	for {
		select {
		case <-l.scan:
		case <-tick:
		}
		l.scanNow()
	}
}

func (l *Lucy) scanNow() {
	l.lock.Lock()
	folders, known := append([]string{}, l.saved.Folders...), l.songs
	l.scanning = true
	l.changed.wake()
	l.lock.Unlock()

	songs := findSongs(folders, known)

	l.lock.Lock()
	defer l.lock.Unlock()
	l.scanning = false
	same := len(songs) == len(l.songs)
	for i := 0; same && i < len(songs); i++ {
		same = songs[i] == l.songs[i]
	}
	if same {
		l.changed.wake()
		return
	}
	l.songs = songs
	l.dirtySet = true
	l.index()
	for _, p := range l.saved.Phones {
		l.fill(p)
	}
	l.touch()
}
