package main

import (
	"bytes"
	"crypto/sha1"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"io"
	"io/fs"
	"math"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/dhowden/tag"
)

// Song is a music file on this PC.
type Song struct {
	ID       string  `json:"id"`
	Path     string  `json:"path"`
	Name     string  `json:"name"`
	Folder   string  `json:"folder"` // the folder it lies in, empty at the top of a music folder
	Size     int64   `json:"size"`
	Modified int64   `json:"modified"`
	Title    string  `json:"title"`
	Artist   string  `json:"artist"`
	Album    string  `json:"album"`
	By       string  `json:"albumArtist,omitempty"`
	Track    int     `json:"track,omitempty"`
	Disc     int     `json:"disc,omitempty"`
	Year     int     `json:"year,omitempty"`
	Seconds  float64 `json:"seconds"`
	Codec    string  `json:"codec"`
	Lossless bool    `json:"lossless,omitempty"`
	Rate     int     `json:"rate,omitempty"`
	Bits     int     `json:"bits,omitempty"`
	Art      bool    `json:"art,omitempty"`
	Added    int64   `json:"added"`
}

var audio = map[string]string{
	".flac": "audio/flac", ".wav": "audio/wav", ".wave": "audio/wav", ".aif": "audio/aiff", ".aiff": "audio/aiff", ".aifc": "audio/aiff",
	".mp3": "audio/mpeg", ".m4a": "audio/mp4", ".m4b": "audio/mp4", ".mp4": "audio/mp4", ".ogg": "audio/ogg", ".oga": "audio/ogg", ".opus": "audio/ogg", ".aac": "audio/aac",
}

func ext(name string) string  { return strings.ToLower(filepath.Ext(name)) }
func stem(name string) string { return strings.TrimSuffix(name, filepath.Ext(name)) }

// songID is the same as localTrackId in Lucy for Android, so a song that reached the phone in another way counts as being there.
func songID(name string, size int64) string {
	sum := sha1.Sum([]byte(name + "\x00" + itoa(size)))
	return "l" + hex.EncodeToString(sum[:10])
}

// findSongs walks the folders. Songs that did not change since the last time are taken from known.
// Those of a folder that can't be reached now, such as an unplugged disk, stay as they were.
func findSongs(folders []string, known []Song) []Song {
	byPath := map[string]Song{}
	for _, s := range known {
		byPath[s.Path] = s
	}
	type file struct {
		path, folder string
		info         fs.FileInfo
	}
	var out []Song
	var files []file
	seen := map[string]bool{}
	for _, root := range folders {
		if _, err := os.ReadDir(root); err != nil {
			for _, s := range known {
				if inside(root, s.Path) && !seen[s.Path] {
					seen[s.Path] = true
					out = append(out, s)
				}
			}
			continue
		}
		filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
			if err != nil {
				if d != nil && d.IsDir() {
					return fs.SkipDir
				}
				return nil
			}
			if path != root && (strings.HasPrefix(d.Name(), ".") || strings.HasPrefix(d.Name(), "$")) {
				if d.IsDir() {
					return fs.SkipDir
				}
				return nil
			}
			if d.IsDir() || audio[ext(d.Name())] == "" || seen[path] {
				return nil
			}
			info, err := d.Info()
			if err != nil || !info.Mode().IsRegular() || info.Size() == 0 {
				return nil
			}
			seen[path] = true
			folder := ""
			if dir := filepath.Dir(path); dir != filepath.Clean(root) {
				folder = filepath.Base(dir)
			}
			files = append(files, file{path, folder, info})
			return nil
		})
	}
	var lock sync.Mutex
	var wait sync.WaitGroup
	work := make(chan file)
	for range min(4, runtime.NumCPU()) {
		wait.Add(1)
		go func() {
			defer wait.Done()
			for f := range work {
				s, ok := byPath[f.path]
				if !ok || s.Size != f.info.Size() || s.Modified != f.info.ModTime().UnixMilli() {
					added := s.Added
					var err error
					if s, err = readSong(f.path, f.folder, f.info); err != nil {
						continue // Still being copied, or not music. The next look tries again.
					}
					if ok {
						s.Added = added
					}
				}
				lock.Lock()
				out = append(out, s)
				lock.Unlock()
			}
		}()
	}
	for _, f := range files {
		work <- f
	}
	close(work)
	wait.Wait()
	sort.Slice(out, func(i, j int) bool { return out[i].Path < out[j].Path })
	// The same file in two places is one song.
	ids := map[string]bool{}
	unique := out[:0]
	for _, s := range out {
		if !ids[s.ID] {
			ids[s.ID] = true
			unique = append(unique, s)
		}
	}
	return unique
}

func inside(root, path string) bool {
	rel, err := filepath.Rel(root, path)
	return err == nil && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator))
}

func readSong(path, folder string, info fs.FileInfo) (s Song, err error) {
	// A broken file must never take the program down with it.
	defer func() {
		if recover() != nil {
			err = errors.New("damaged file")
		}
	}()
	f, err := os.Open(path)
	if err != nil {
		return s, err
	}
	defer f.Close()
	name := info.Name()
	s = Song{ID: songID(name, info.Size()), Path: path, Name: name, Folder: folder, Size: info.Size(), Modified: info.ModTime().UnixMilli(), Added: time.Now().UnixMilli()}
	if err = facts(f, info.Size(), &s); err != nil {
		return s, err
	}
	if m := readTags(f, info.Size()); m != nil {
		s.Title, s.Artist, s.Album, s.By, s.Year = clean(m.Title()), clean(m.Artist()), clean(m.Album()), clean(m.AlbumArtist()), m.Year()
		s.Track, _ = m.Track()
		s.Disc, _ = m.Disc()
		s.Art = m.Picture() != nil
	}
	if s.Codec == "WAV" && s.Title == "" {
		wavInfo(f, info.Size(), &s)
	}
	if s.Title == "" {
		s.Title = stem(name)
		if artist, title, ok := strings.Cut(s.Title, " - "); ok && s.Artist == "" {
			s.Artist, s.Title = strings.TrimSpace(artist), strings.TrimSpace(title)
		}
	}
	if s.Artist == "" {
		s.Artist = "Unknown artist"
	}
	if s.Album == "" {
		s.Album = folder
	}
	if !s.Art {
		s.Art = folderArt(path) != ""
	}
	return s, nil
}

func clean(s string) string { return strings.TrimSpace(strings.Trim(s, "\x00")) }

func readTags(f io.ReadSeeker, size int64) (m tag.Metadata) {
	defer func() {
		if recover() != nil {
			m = nil
		}
	}()
	f.Seek(0, io.SeekStart)
	if at, n := id3Chunk(f, size); n > 0 {
		m, _ = tag.ReadID3v2Tags(io.NewSectionReader(readerAt{f}, at, n))
		return m
	}
	f.Seek(0, io.SeekStart)
	m, err := tag.ReadFrom(f)
	if err != nil {
		return nil
	}
	return m
}

type readerAt struct{ f io.ReadSeeker }

func (r readerAt) ReadAt(b []byte, at int64) (int, error) {
	if _, err := r.f.Seek(at, io.SeekStart); err != nil {
		return 0, err
	}
	return io.ReadFull(r.f, b)
}

// id3Chunk finds the tags inside a WAV or AIFF file.
func id3Chunk(f io.ReadSeeker, size int64) (at, length int64) {
	chunks(readerAt{f}, size, func(id string, pos, n int64) {
		if strings.EqualFold(strings.TrimSpace(id), "id3") {
			at, length = pos, n
		}
	})
	return
}

func chunks(f io.ReaderAt, size int64, each func(id string, pos, n int64)) string {
	h := make([]byte, 12)
	if _, err := f.ReadAt(h, 0); err != nil {
		return ""
	}
	var order binary.ByteOrder = binary.LittleEndian
	kind := string(h[8:12])
	switch string(h[:4]) {
	case "RIFF":
	case "FORM":
		order = binary.BigEndian
	default:
		return ""
	}
	for at := int64(12); at+8 <= size; {
		if _, err := f.ReadAt(h[:8], at); err != nil {
			break
		}
		n := int64(order.Uint32(h[4:]))
		each(string(h[:4]), at+8, min(n, size-at-8))
		at += 8 + n + n&1
	}
	return kind
}

// wavInfo reads the older kind of names in a WAV file.
func wavInfo(f *os.File, size int64, s *Song) {
	chunks(f, size, func(id string, pos, n int64) {
		if id != "LIST" || n < 4 || n > 1<<20 {
			return
		}
		b := make([]byte, n)
		if f.ReadAt(b, pos); string(b[:4]) != "INFO" {
			return
		}
		for at := 4; at+8 <= len(b); {
			end := at + 8 + int(binary.LittleEndian.Uint32(b[at+4:]))
			if end > len(b) {
				return
			}
			text := clean(string(b[at+8 : end]))
			switch string(b[at : at+4]) {
			case "INAM":
				s.Title = text
			case "IART":
				s.Artist = text
			case "IPRD":
				s.Album = text
			}
			at = end + end&1
		}
	})
}

var errNotMusic = errors.New("not a music file Lucy knows")

// facts reads codec, length and quality, by content and never by the file's name.
func facts(f *os.File, size int64, s *Song) error {
	start := int64(0)
	h := make([]byte, 64)
	if n, _ := f.ReadAt(h, 0); n < 12 {
		return errNotMusic
	}
	if string(h[:3]) == "ID3" {
		start = 10 + (int64(h[6]&127)<<21 | int64(h[7]&127)<<14 | int64(h[8]&127)<<7 | int64(h[9]&127))
		if h[5]&16 != 0 {
			start += 10
		}
		clear(h)
		f.ReadAt(h, start)
	}
	switch {
	case string(h[:4]) == "fLaC":
		b := h[8:]
		s.Codec, s.Lossless = "FLAC", true
		s.Rate = int(b[10])<<12 | int(b[11])<<4 | int(b[12])>>4
		s.Bits = int(b[12]&1)<<4 | int(b[13])>>4 + 1
		samples := uint64(b[13]&15)<<32 | uint64(binary.BigEndian.Uint32(b[14:]))
		if s.Rate == 0 {
			return errNotMusic
		}
		s.Seconds = float64(samples) / float64(s.Rate)
	case string(h[:4]) == "RIFF" && string(h[8:12]) == "WAVE", string(h[:4]) == "FORM" && strings.HasPrefix(string(h[8:12]), "AIF"):
		return riff(f, size, s)
	case string(h[4:8]) == "ftyp":
		return mp4(f, size, s)
	case string(h[:4]) == "OggS":
		return ogg(f, size, s)
	case h[0] == 0xFF && h[1]&0xF6 == 0xF0:
		return adts(f, start, size, s)
	default:
		return mp3(f, start, size, s)
	}
	return nil
}

func riff(f *os.File, size int64, s *Song) error {
	var data int64
	var perSecond, channels, frames float64
	kind := chunks(f, size, func(id string, pos, n int64) {
		b := make([]byte, min(n, 32))
		f.ReadAt(b, pos)
		switch {
		case id == "fmt " && len(b) >= 16:
			channels, s.Rate = float64(binary.LittleEndian.Uint16(b[2:])), int(binary.LittleEndian.Uint32(b[4:]))
			perSecond, s.Bits = float64(binary.LittleEndian.Uint32(b[8:])), int(binary.LittleEndian.Uint16(b[14:]))
		case id == "data":
			data = n
		case id == "COMM" && len(b) >= 18:
			frames, s.Bits = float64(binary.BigEndian.Uint32(b[2:])), int(binary.BigEndian.Uint16(b[6:]))
			s.Rate = int(math.Ldexp(float64(binary.BigEndian.Uint64(b[10:])), int(binary.BigEndian.Uint16(b[8:])&0x7FFF)-16383-63))
		}
	})
	s.Lossless = true
	if kind == "WAVE" && perSecond > 0 && channels > 0 {
		s.Codec, s.Seconds = "WAV", float64(data)/perSecond
	} else if s.Rate > 0 && frames > 0 {
		s.Codec, s.Seconds = "AIFF", frames/float64(s.Rate)
	} else {
		return errNotMusic
	}
	return nil
}

func mp4(f *os.File, size int64, s *Song) error {
	h := make([]byte, 16)
	for at := int64(0); at+8 <= size; {
		f.ReadAt(h, at)
		n := int64(binary.BigEndian.Uint32(h))
		if n == 1 {
			n = int64(binary.BigEndian.Uint64(h[8:]))
		} else if n == 0 {
			n = size - at
		}
		if n < 8 {
			break
		}
		if string(h[4:8]) == "moov" {
			moov := make([]byte, min(n, size-at, 64<<20))
			f.ReadAt(moov, at)
			i := bytes.Index(moov, []byte("mvhd"))
			if i < 0 || i+36 > len(moov) || !bytes.Contains(moov, []byte("soun")) {
				return errNotMusic
			}
			b := moov[i+4:]
			if b[0] == 1 {
				s.Seconds = float64(binary.BigEndian.Uint64(b[24:])) / float64(max(1, binary.BigEndian.Uint32(b[20:])))
			} else {
				s.Seconds = float64(binary.BigEndian.Uint32(b[16:])) / float64(max(1, binary.BigEndian.Uint32(b[12:])))
			}
			s.Codec = "AAC"
			if i := bytes.Index(moov, []byte("stsd")); i >= 0 && i+48 <= len(moov) {
				entry := moov[i+12:]
				s.Rate = int(binary.BigEndian.Uint16(entry[32:]))
				if string(entry[4:8]) == "alac" {
					s.Codec, s.Lossless, s.Bits = "ALAC", true, int(binary.BigEndian.Uint16(entry[26:]))
					// The real numbers are in the cookie: 36 bytes of entry, then an atom of 8 + 4.
					if len(entry) >= 72 {
						s.Bits, s.Rate = int(entry[36+12+5]), int(binary.BigEndian.Uint32(entry[36+12+20:]))
					}
				}
			}
			return nil
		}
		at += n
	}
	return errNotMusic
}

func ogg(f *os.File, size int64, s *Song) error {
	h := make([]byte, 128)
	f.ReadAt(h, 0)
	per, skip := 48000.0, 0.0
	if i := bytes.Index(h, []byte("OpusHead")); i >= 0 && i+12 < len(h) {
		s.Codec, s.Rate, skip = "Opus", 48000, float64(binary.LittleEndian.Uint16(h[i+10:]))
	} else if i := bytes.Index(h, []byte("\x01vorbis")); i >= 0 && i+16 < len(h) {
		s.Codec, s.Rate = "Vorbis", int(binary.LittleEndian.Uint32(h[i+12:]))
		per = float64(s.Rate)
	} else {
		return errNotMusic
	}
	end := make([]byte, min(size, 131072))
	f.ReadAt(end, size-int64(len(end)))
	if i := bytes.LastIndex(end, []byte("OggS")); i >= 0 && i+14 <= len(end) && per > 0 {
		s.Seconds = max(0, (float64(binary.LittleEndian.Uint64(end[i+6:]))-skip)/per)
	}
	return nil
}

func adts(f *os.File, start, size int64, s *Song) error {
	rates := []int{96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350}
	b := make([]byte, min(size-start, 1<<20))
	n, _ := f.ReadAt(b, start)
	frames, at := 0, 0
	for at+7 <= n && b[at] == 0xFF && b[at+1]&0xF6 == 0xF0 {
		r := int(b[at+2] >> 2 & 15)
		length := int(b[at+3]&3)<<11 | int(b[at+4])<<3 | int(b[at+5])>>5
		if r >= len(rates) || length < 7 {
			break
		}
		s.Rate = rates[r]
		at += length
		frames++
	}
	if frames < 3 {
		return errNotMusic
	}
	s.Codec = "AAC"
	s.Seconds = float64(frames) * 1024 / float64(s.Rate) * float64(size-start) / float64(at)
	return nil
}

func mp3(f *os.File, start, size int64, s *Song) error {
	b := make([]byte, min(max(0, size-start), 65536))
	n, _ := f.ReadAt(b, start)
	b = b[:n]
	for i := 0; i+200 < len(b); i++ {
		length, rate, samples, bitrate := mp3Frame(b[i:])
		if length == 0 || i+length+4 > len(b) {
			continue
		}
		if next, r, _, _ := mp3Frame(b[i+length:]); next == 0 || r != rate {
			continue
		}
		s.Codec, s.Rate = "MP3", rate
		s.Seconds = float64(size-start-int64(i)) * 8 / float64(bitrate)
		frame := b[i : i+length]
		for _, mark := range []string{"Xing", "Info"} {
			if k := bytes.Index(frame, []byte(mark)); k > 0 && k+12 <= len(frame) && frame[k+7]&1 != 0 {
				s.Seconds = float64(binary.BigEndian.Uint32(frame[k+8:])) * float64(samples) / float64(rate)
			}
		}
		if k := bytes.Index(frame, []byte("VBRI")); k > 0 && k+18 <= len(frame) {
			s.Seconds = float64(binary.BigEndian.Uint32(frame[k+14:])) * float64(samples) / float64(rate)
		}
		return nil
	}
	return errNotMusic
}

func mp3Frame(b []byte) (length, rate, samples, bitrate int) {
	if len(b) < 4 || b[0] != 0xFF || b[1]&0xE0 != 0xE0 {
		return
	}
	version, layer, kbit, sr := b[1]>>3&3, b[1]>>1&3, int(b[2]>>4), int(b[2]>>2&3)
	if version == 1 || layer != 1 || kbit == 0 || kbit == 15 || sr == 3 {
		return
	}
	rate = []int{44100, 48000, 32000}[sr]
	if version == 3 {
		bitrate = []int{0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320}[kbit] * 1000
		samples = 1152
	} else {
		bitrate = []int{0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160}[kbit] * 1000
		samples = 576
		rate /= 2
		if version == 0 {
			rate /= 2
		}
	}
	return samples/8*bitrate/rate + int(b[2]>>1&1), rate, samples, bitrate
}

// folderArt finds a picture that lies next to the song.
func folderArt(path string) string {
	list, err := os.ReadDir(filepath.Dir(path))
	if err != nil {
		return ""
	}
	best, place := "", 99
	names := []string{"cover", "folder", "front", "album", "albumart"}
	for _, e := range list {
		x := ext(e.Name())
		if x != ".jpg" && x != ".jpeg" && x != ".png" && x != ".webp" {
			continue
		}
		for i, n := range names {
			if i < place && strings.EqualFold(stem(e.Name()), n) {
				best, place = filepath.Join(filepath.Dir(path), e.Name()), i
			}
		}
	}
	return best
}

// artwork gives the song's own picture, or the one in its folder.
func artwork(s Song) ([]byte, string) {
	if f, err := os.Open(s.Path); err == nil {
		defer f.Close()
		if m := readTags(f, s.Size); m != nil && m.Picture() != nil {
			return m.Picture().Data, "image/*"
		}
	}
	if p := folderArt(s.Path); p != "" {
		if b, err := os.ReadFile(p); err == nil {
			return b, "image/*"
		}
	}
	return nil, ""
}

// ownLyrics are those next to the song or inside it.
func ownLyrics(s Song) string {
	for _, x := range []string{".lrc", ".LRC"} {
		if b, err := os.ReadFile(stem(s.Path) + x); err == nil && len(b) < 1<<20 {
			return string(b)
		}
	}
	if f, err := os.Open(s.Path); err == nil {
		defer f.Close()
		if m := readTags(f, s.Size); m != nil {
			return clean(m.Lyrics())
		}
	}
	return ""
}
