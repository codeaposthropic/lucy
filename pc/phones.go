package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

// How a phone and this PC talk. The phone always calls, because Android lets a closed app call out now and then but not
// be called. The other side of all this is core/src/main/kotlin/app/lucy/core/pc in Lucy for Android.

const (
	phonePort    = 47801
	findPort     = 47800
	batch        = 6
	pairingTime  = 10 * time.Minute
	pairingTries = 10
	waitTime     = 50 * time.Second
)

// PhoneSong is a song in Lucy on the phone.
type PhoneSong struct {
	ID      string  `json:"id"`
	Title   string  `json:"title"`
	Artist  string  `json:"artist"`
	Album   string  `json:"album,omitempty"`
	Seconds float64 `json:"seconds,omitempty"`
	Quality string  `json:"quality,omitempty"`
	Liked   bool    `json:"liked,omitempty"`
	Cover   string  `json:"cover,omitempty"`
	FromPC  bool    `json:"fromPc,omitempty"`
}

type PhoneLibrary struct {
	Songs     []PhoneSong `json:"songs"`
	Playlists []Playlist  `json:"playlists"`
	// Gone were taken out on the phone. They are not sent again by themselves.
	Gone []string `json:"gone"`
	// Same are duplicates Lucy took out, each with the song she kept.
	Same map[string]string `json:"same"`
}

// Command is a change to the library on the phone. Every one says how things should be, so doing it twice does no harm.
type Command struct {
	ID       string   `json:"id"`
	Do       string   `json:"do"` // name, like, remove, playlist, dropPlaylist
	Song     string   `json:"song,omitempty"`
	Title    string   `json:"title,omitempty"`
	Artist   string   `json:"artist,omitempty"`
	Album    string   `json:"album,omitempty"`
	On       bool     `json:"on,omitempty"`
	Playlist string   `json:"playlist,omitempty"`
	Name     string   `json:"name,omitempty"`
	Songs    []string `json:"songs,omitempty"`
}

type Queued struct {
	Song string `json:"song"`
	Note string `json:"note,omitempty"` // why it failed. It then waits until someone asks for it again.
}

type Phone struct {
	ID       string          `json:"id"`
	Name     string          `json:"name"`
	Token    string          `json:"token"` // only its hash
	Seen     int64           `json:"seen"`
	Auto     bool            `json:"auto"`
	Hash     string          `json:"hash"`
	Library  PhoneLibrary    `json:"library"`
	Queue    []Queued        `json:"queue"`
	Commands []Command       `json:"commands"`
	Skip     map[string]bool `json:"skip"` // taken off the queue by hand

	calls   int
	sending string
	sent    int64
}

func (p *Phone) online() bool {
	return p.calls > 0 || time.Since(time.UnixMilli(p.Seen)) < 20*time.Second
}

func (p *Phone) has(id string) bool {
	if _, ok := p.Library.Same[id]; ok {
		return true
	}
	return slices.ContainsFunc(p.Library.Songs, func(s PhoneSong) bool { return s.ID == id })
}

func (p *Phone) held() map[string]bool {
	m := make(map[string]bool, len(p.Library.Songs))
	for _, s := range p.Library.Songs {
		m[s.ID] = true
	}
	for id := range p.Library.Same {
		m[id] = true
	}
	return m
}

// fill puts new songs on the queue of a phone that wants them all. Call it with the lock held.
func (l *Lucy) fill(p *Phone) {
	if !p.Auto || p.Hash == "" { // Before its first visit nobody knows what it has.
		return
	}
	no := p.held()
	for id := range p.Skip {
		no[id] = true
	}
	for _, id := range p.Library.Gone {
		no[id] = true
	}
	for _, q := range p.Queue {
		no[q.Song] = true
	}
	added := false
	for _, s := range l.songs {
		if !no[s.ID] {
			p.Queue = append(p.Queue, Queued{Song: s.ID})
			added = true
		}
	}
	if added {
		l.ring()
	}
}

// send puts songs on the queue because someone asked for it. Call it with the lock held.
func (l *Lucy) send(p *Phone, ids []string) int {
	held, n := p.held(), 0
	for _, id := range ids {
		if _, ok := l.byID[id]; !ok || held[id] {
			continue
		}
		delete(p.Skip, id)
		if i := slices.IndexFunc(p.Queue, func(q Queued) bool { return q.Song == id }); i >= 0 {
			if p.Queue[i].Note != "" {
				p.Queue[i].Note = ""
				n++
			}
			continue
		}
		p.Queue = append(p.Queue, Queued{Song: id})
		n++
	}
	if n > 0 {
		l.ring()
	}
	return n
}

func (l *Lucy) unsend(p *Phone, ids []string) {
	if p.Skip == nil {
		p.Skip = map[string]bool{}
	}
	p.Queue = slices.DeleteFunc(p.Queue, func(q Queued) bool {
		if slices.Contains(ids, q.Song) {
			p.Skip[q.Song] = true
			return true
		}
		return false
	})
	l.touch()
}

// command queues a change. A newer change to the same thing replaces the older one.
func (l *Lucy) command(p *Phone, c Command) {
	c.ID = random(8)
	p.Commands = slices.DeleteFunc(p.Commands, func(o Command) bool {
		return o.Song == c.Song && o.Playlist == c.Playlist && (o.Do == c.Do || c.Do == "remove" || c.Do == "dropPlaylist")
	})
	p.Commands = append(p.Commands, c)
	l.ring()
}

// view is the phone's library as it will be once the phone has fetched the changes that wait for it.
func (p *Phone) view() PhoneLibrary {
	v := PhoneLibrary{Songs: slices.Clone(p.Library.Songs), Playlists: slices.Clone(p.Library.Playlists)}
	for _, c := range p.Commands {
		for i := range v.Songs {
			if s := &v.Songs[i]; s.ID == c.Song {
				switch c.Do {
				case "name":
					s.Title, s.Artist, s.Album = c.Title, c.Artist, c.Album
				case "like":
					s.Liked = c.On
				}
			}
		}
		at := slices.IndexFunc(v.Playlists, func(x Playlist) bool { return x.ID == c.Playlist })
		switch c.Do {
		case "remove":
			v.Songs = slices.DeleteFunc(v.Songs, func(s PhoneSong) bool { return s.ID == c.Song })
		case "playlist":
			if x := (Playlist{c.Playlist, c.Name, c.Songs}); at >= 0 {
				v.Playlists[at] = x
			} else {
				v.Playlists = append(v.Playlists, x)
			}
		case "dropPlaylist":
			if at >= 0 {
				v.Playlists = slices.Delete(v.Playlists, at, at+1)
			}
		}
	}
	return v
}

// ready are the changes the phone can carry out now. A playlist waits for its songs.
func (p *Phone) ready() []Command {
	waiting := map[string]bool{}
	for _, q := range p.Queue {
		if q.Note == "" {
			waiting[q.Song] = true
		}
	}
	out := []Command{}
	for _, c := range p.Commands {
		if c.Do != "playlist" || !slices.ContainsFunc(c.Songs, func(id string) bool { return waiting[id] }) {
			out = append(out, c)
		}
	}
	return out
}

// ---- Pairing ----

// Pairing is open for a few minutes after someone asked for a code in the window. Both sides prove that they know the
// code without sending it, and the proof covers the certificate, so nobody in between can take part.
type Pairing struct {
	Code  string
	Until time.Time
	key   []byte
	tries int
}

const codeLetters = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

func (l *Lucy) startPairing() *Pairing {
	b := make([]byte, 10)
	rand.Read(b)
	for i := range b {
		b[i] = codeLetters[b[i]&31]
	}
	p := &Pairing{Code: string(b), Until: time.Now().Add(pairingTime)}
	p.key = pairingKey(p.Code, l.saved.Cert)
	l.pairing = p
	return p
}

func pairingKey(code string, cert []byte) []byte {
	print := sha256.Sum256(cert)
	key, err := pbkdf2.Key(sha256.New, code, print[:], 100_000, 32)
	if err != nil {
		panic(err)
	}
	return key
}

func proof(key []byte, text string) string {
	m := hmac.New(sha256.New, key)
	m.Write([]byte(text))
	return hex.EncodeToString(m.Sum(nil))
}

func random(n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return hex.EncodeToString(b)
}

func hash(s string) string {
	h := sha256.Sum256([]byte(s))
	return hex.EncodeToString(h[:])
}

func newCertificate() (key, cert []byte, err error) {
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return
	}
	// The phone checks the fingerprint and nothing else, so the dates only have to be wide enough.
	t := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "Lucy"}, NotBefore: time.Date(2020, 1, 1, 0, 0, 0, 0, time.UTC), NotAfter: time.Date(2090, 1, 1, 0, 0, 0, 0, time.UTC), KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	if cert, err = x509.CreateCertificate(rand.Reader, t, t, &k.PublicKey, k); err != nil {
		return
	}
	key, err = x509.MarshalECPrivateKey(k)
	return
}

func pcName() string {
	if n, err := os.Hostname(); err == nil && n != "" {
		return n
	}
	return "My PC"
}

// addresses are where a phone may find this PC, the likeliest first.
func addresses() []string {
	first := ""
	if c, err := net.Dial("udp4", "192.0.2.1:9"); err == nil { // Sends nothing. It only asks which way is out.
		first = c.LocalAddr().(*net.UDPAddr).IP.String()
		c.Close()
	}
	var out []string
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		name := strings.ToLower(i.Name)
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagLoopback != 0 || strings.Contains(name, "vethernet") || strings.Contains(name, "virtual") || strings.Contains(name, "vmware") || strings.HasPrefix(name, "docker") {
			continue
		}
		list, _ := i.Addrs()
		for _, a := range list {
			n, ok := a.(*net.IPNet)
			if !ok || n.IP.To4() == nil || n.IP.IsLinkLocalUnicast() {
				continue
			}
			if s := n.IP.String(); s == first {
				out = slices.Insert(out, 0, s)
			} else {
				out = append(out, s)
			}
		}
	}
	return out
}

// ---- The server for phones ----

// listen opens this PC to phones. It waits until a phone is wanted, because Windows then asks the user about the network.
func (l *Lucy) listen() {
	l.lock.Lock()
	defer l.lock.Unlock()
	if l.port != 0 {
		return
	}
	key, err := x509.ParseECPrivateKey(l.saved.Key)
	if err != nil {
		l.problem = "Lucy's key is damaged"
		return
	}
	n, err := net.Listen("tcp4", ":"+strconv.Itoa(phonePort))
	if err != nil {
		n, err = net.Listen("tcp4", ":0") // Phones ask for the port anyway.
	}
	if err != nil {
		l.problem = "Windows did not let Lucy use the network"
		log.Print(err)
		return
	}
	l.problem = ""
	l.port = n.Addr().(*net.TCPAddr).Port
	server := &http.Server{
		Handler:           l.phoneRoutes(),
		TLSConfig:         &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{{Certificate: [][]byte{l.saved.Cert}, PrivateKey: key}}},
		ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 2 * time.Minute, ErrorLog: log.New(io.Discard, "", 0),
	}
	go func() { log.Print(server.ServeTLS(n, "", "")) }()
	go l.answer()
}

// answer replies to phones that ask who is there, for when this PC got a new address.
func (l *Lucy) answer() {
	c, err := net.ListenPacket("udp4", ":"+strconv.Itoa(findPort))
	if err != nil {
		log.Print("phones can't search for this PC: ", err)
		return
	}
	b := make([]byte, 256)
	for {
		n, from, err := c.ReadFrom(b)
		if err != nil {
			time.Sleep(time.Second)
			continue
		}
		if strings.HasPrefix(string(b[:n]), "LUCY?") {
			reply, _ := json.Marshal(map[string]any{"lucy": 1, "id": l.saved.ID, "name": pcName(), "port": l.port})
			c.WriteTo(reply, from)
		}
	}
}

func (l *Lucy) phoneRoutes() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("POST /v1/pair", l.pair)
	m.HandleFunc("POST /v1/sync", l.known(l.sync))
	m.HandleFunc("GET /v1/wait", l.known(l.waitForWork))
	m.HandleFunc("GET /v1/song/{id}", l.known(l.giveSong))
	m.HandleFunc("GET /v1/lyrics/{id}", l.known(func(w http.ResponseWriter, r *http.Request, p *Phone) {
		if s, ok := l.song(r.PathValue("id")); ok {
			io.WriteString(w, ownLyrics(s))
		}
	}))
	m.HandleFunc("GET /v1/art/{id}", l.known(func(w http.ResponseWriter, r *http.Request, p *Phone) {
		if s, ok := l.song(r.PathValue("id")); ok {
			if path := folderArt(s.Path); path != "" {
				http.ServeFile(w, r, path)
				return
			}
		}
		http.NotFound(w, r)
	}))
	m.HandleFunc("PUT /v1/cover/{name}", l.known(l.takeCover))
	m.HandleFunc("POST /v1/bye", l.known(func(w http.ResponseWriter, r *http.Request, p *Phone) { l.forget(p.ID) }))
	return m
}

func (l *Lucy) song(id string) (Song, bool) {
	l.lock.Lock()
	defer l.lock.Unlock()
	s, ok := l.byID[id]
	return s, ok
}

func (l *Lucy) phone(id string) *Phone {
	for _, p := range l.saved.Phones {
		if p.ID == id {
			return p
		}
	}
	return nil
}

func (l *Lucy) forget(id string) {
	l.lock.Lock()
	defer l.lock.Unlock()
	l.saved.Phones = slices.DeleteFunc(l.saved.Phones, func(p *Phone) bool { return p.ID == id })
	l.ring()
}

// known lets only paired phones through.
func (l *Lucy) known(next func(http.ResponseWriter, *http.Request, *Phone)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		token, _ := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
		h := hash(token)
		l.lock.Lock()
		i := slices.IndexFunc(l.saved.Phones, func(p *Phone) bool { return hmac.Equal([]byte(p.Token), []byte(h)) })
		if i < 0 {
			l.lock.Unlock()
			http.Error(w, "not paired", http.StatusUnauthorized)
			return
		}
		p := l.saved.Phones[i]
		was := p.online()
		p.calls++
		p.Seen = time.Now().UnixMilli()
		if !was {
			l.changed.wake()
		}
		l.lock.Unlock()
		defer func() {
			l.lock.Lock()
			p.calls--
			p.Seen = time.Now().UnixMilli()
			l.lock.Unlock()
		}()
		next(w, r, p)
	}
}

func (l *Lucy) pair(w http.ResponseWriter, r *http.Request) {
	var ask struct{ Phone, Name, Proof string }
	if json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&ask) != nil || ask.Phone == "" || len(ask.Phone) > 64 {
		http.Error(w, "bad request", http.StatusBadRequest)
		return
	}
	l.lock.Lock()
	defer l.lock.Unlock()
	p := l.pairing
	if p == nil || time.Now().After(p.Until) {
		http.Error(w, "no code is open", http.StatusGone)
		return
	}
	if !hmac.Equal([]byte(proof(p.key, "phone "+ask.Phone)), []byte(ask.Proof)) {
		if p.tries++; p.tries >= pairingTries {
			l.pairing = nil
			l.changed.wake()
		}
		http.Error(w, "wrong code", http.StatusForbidden)
		return
	}
	l.pairing = nil
	token := random(24)
	phone := l.phone(ask.Phone)
	if phone == nil {
		phone = &Phone{ID: ask.Phone}
		l.saved.Phones = append(l.saved.Phones, phone)
	}
	phone.Token, phone.Seen, phone.Hash = hash(token), time.Now().UnixMilli(), ""
	if phone.Name = strings.TrimSpace(ask.Name); phone.Name == "" || len(phone.Name) > 80 {
		phone.Name = "Phone"
	}
	l.touch()
	reply(w, map[string]string{"token": token, "pc": l.saved.ID, "name": pcName(), "proof": proof(p.key, "pc "+token)})
}

type syncAsk struct {
	Hash    string        `json:"hash"`
	Library *PhoneLibrary `json:"library"`
	Done    []struct {
		ID   string `json:"id"`
		OK   bool   `json:"ok"`
		Note string `json:"note"`
	} `json:"done"`
}

type pcSong struct {
	ID     string `json:"id"`
	Name   string `json:"name"`
	Size   int64  `json:"size"`
	Folder string `json:"folder"`
	Lyrics bool   `json:"lyrics"`
	Art    bool   `json:"art"`
}

type syncReply struct {
	Rev         int64     `json:"rev"`
	NeedLibrary bool      `json:"needLibrary"`
	Commands    []Command `json:"commands"`
	Songs       []pcSong  `json:"songs"`
	Covers      []string  `json:"covers"`
	Left        int       `json:"left"`
}

func (l *Lucy) sync(w http.ResponseWriter, r *http.Request, p *Phone) {
	var ask syncAsk
	if err := json.NewDecoder(io.LimitReader(r.Body, 64<<20)).Decode(&ask); err != nil {
		http.Error(w, "bad request", http.StatusBadRequest)
		return
	}
	out, songs := l.plan(p, ask)
	// The lock is free again, because this reads files.
	for _, s := range songs {
		out.Songs = append(out.Songs, pcSong{s.ID, s.Name, s.Size, s.Folder, ownLyrics(s) != "", folderArt(s.Path) != ""})
	}
	reply(w, out)
}

// plan takes in what the phone reports and decides what it should do next.
func (l *Lucy) plan(p *Phone, ask syncAsk) (out syncReply, songs []Song) {
	l.lock.Lock()
	defer l.lock.Unlock()
	if ask.Library != nil {
		p.Library, p.Hash = *ask.Library, ask.Hash
		// What came to the phone in another way needs no sending.
		held := p.held()
		p.Queue = slices.DeleteFunc(p.Queue, func(q Queued) bool { return held[q.Song] })
	}
	for _, d := range ask.Done {
		p.Commands = slices.DeleteFunc(p.Commands, func(c Command) bool { return c.ID == d.ID })
		if i := slices.IndexFunc(p.Queue, func(q Queued) bool { return q.Song == d.ID }); i >= 0 {
			if d.OK {
				p.Queue = slices.Delete(p.Queue, i, i+1)
			} else {
				p.Queue[i].Note = d.Note
				if d.Note == "" {
					p.Queue[i].Note = "The phone could not add it"
				}
			}
		}
		if p.sending == d.ID {
			p.sending = ""
		}
	}
	if ask.Library != nil || len(ask.Done) > 0 {
		l.touch()
	}
	out = syncReply{Commands: []Command{}, Songs: []pcSong{}, Covers: []string{}}
	if p.Hash == "" || p.Hash != ask.Hash {
		out.NeedLibrary = true
		return
	}
	l.fill(p)
	out.Rev, out.Commands = l.rev, p.ready()
	for i := range p.Queue {
		q := &p.Queue[i]
		s, ok := l.byID[q.Song]
		if !ok && q.Note == "" {
			q.Note = "It is no longer on this PC"
			l.touch()
		}
		if q.Note != "" {
			continue
		}
		if out.Left++; len(songs) < batch {
			songs = append(songs, s)
		}
	}
	seen := map[string]bool{}
	for _, s := range p.Library.Songs {
		if len(out.Covers) >= 40 {
			break
		}
		if path := l.coverPath(s.Cover); path != "" && !seen[s.Cover] {
			seen[s.Cover] = true
			if _, err := os.Stat(path); err != nil {
				out.Covers = append(out.Covers, s.Cover)
			}
		}
	}
	return
}

func (l *Lucy) waitForWork(w http.ResponseWriter, r *http.Request, p *Phone) {
	rev, _ := strconv.ParseInt(r.URL.Query().Get("rev"), 10, 64)
	end := time.After(waitTime)
	for {
		c := l.work.wait()
		l.lock.Lock()
		now := l.rev
		gone := l.phone(p.ID) == nil
		l.lock.Unlock()
		if now != rev || gone {
			reply(w, map[string]int64{"rev": now})
			return
		}
		select {
		case <-c:
		case <-end:
			reply(w, map[string]int64{"rev": now})
			return
		case <-r.Context().Done():
			return
		}
	}
}

func (l *Lucy) giveSong(w http.ResponseWriter, r *http.Request, p *Phone) {
	id := r.PathValue("id")
	l.lock.Lock()
	s, ok := l.byID[id]
	// A phone gets what was sent to it, not everything on this PC.
	ok = ok && slices.ContainsFunc(p.Queue, func(q Queued) bool { return q.Song == id })
	l.lock.Unlock()
	if !ok {
		http.NotFound(w, r)
		return
	}
	f, err := os.Open(s.Path)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	defer f.Close()
	if info, err := f.Stat(); err != nil || info.Size() != s.Size {
		l.look()
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Length", itoa(s.Size))
	buffer := make([]byte, 256<<10)
	var sent int64
	last := time.Time{}
	for {
		n, err := f.Read(buffer)
		if n > 0 {
			if _, e := w.Write(buffer[:n]); e != nil {
				break
			}
			sent += int64(n)
		}
		if time.Since(last) > 250*time.Millisecond || err != nil {
			last = time.Now()
			l.lock.Lock()
			p.sending, p.sent = id, sent
			l.lock.Unlock()
			l.changed.wake()
		}
		if err != nil {
			break
		}
	}
}

var coverName = regexp.MustCompile(`^[A-Za-z0-9_-][A-Za-z0-9._-]{0,99}$`)

func (l *Lucy) coverPath(name string) string {
	if !coverName.MatchString(name) {
		return ""
	}
	return filepath.Join(l.dir, "covers", name)
}

func (l *Lucy) takeCover(w http.ResponseWriter, r *http.Request, p *Phone) {
	path := l.coverPath(r.PathValue("name"))
	b, err := io.ReadAll(io.LimitReader(r.Body, 2<<20))
	if path == "" || err != nil {
		http.Error(w, "bad request", http.StatusBadRequest)
		return
	}
	// An empty picture is kept too: it says that the phone has none, so nobody asks again.
	store(path, b)
	l.changed.wake()
}

func reply(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	if err := json.NewEncoder(w).Encode(v); err != nil {
		fmt.Fprintln(os.Stderr, err)
	}
}
