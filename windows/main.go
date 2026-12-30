// 免费听歌 Windows 版 v1.0
// Six public free audio sources aggregated client-side. No cracked/member sources.
// Ported from the Android v1.4 Sources.java logic. Single-file portable exe:
// double-click starts a local server on 127.0.0.1 and opens the UI in the browser.
package main

import (
	_ "embed"
	"encoding/json"
	"fmt"
	"io"
	"math"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"regexp"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"
)

type Song struct {
	Key             string `json:"key"`
	Source          string `json:"source"`
	Title           string `json:"title"`
	Author          string `json:"author"`
	DurationSec     int    `json:"durationSec"`
	Plays           int64  `json:"plays"`
	Quality         string `json:"quality"`
	StreamURL       string `json:"streamUrl"`
	AltQuality      string `json:"altQuality"`
	AltStreamURL    string `json:"altStreamUrl"`
	Bitrate         int    `json:"bitrate"`
	Tier            int    `json:"tier"`
	Score           int    `json:"score"`
	MaybeIrrelevant bool   `json:"maybeIrrelevant"`
}

type Result struct {
	Songs       []Song         `json:"songs"`
	Understood  string         `json:"understood"`
	QualityNote string         `json:"qualityNote"`
	PerSource   map[string]int `json:"perSource"`
}

// ---------- nickname / correction dictionary (same as Android) ----------
var nick = [][3]string{
	{"比伯", "Justin Bieber", "贾斯汀·比伯"},
	{"霉霉", "Taylor Swift", "泰勒·斯威夫特"},
	{"黄老板", "Ed Sheeran", "艾德·希兰"},
	{"盆栽", "The Weeknd", "威肯"},
	{"肖邦", "Chopin", "肖邦"},
	{"贝多芬", "Beethoven", "贝多芬"},
	{"莫扎特", "Mozart", "莫扎特"},
	{"巴赫", "Bach", "巴赫"},
	{"断眉", "Charlie Puth", "查理·普斯"},
	{"骚姆", "Sam Smith", "山姆·史密斯"},
	{"阿黛尔", "Adele", "阿黛尔"},
	{"碧梨", "Billie Eilish", "比莉·艾利什"},
	{"火星哥", "Bruno Mars", "布鲁诺·马尔斯"},
	{"梦龙", "Imagine Dragons", "梦龙乐队"},
	{"酷玩", "Coldplay", "酷玩乐队"},
	{"魔力红", "Maroon 5", "魔力红"},
	{"共和时代", "OneRepublic", "共和时代"},
	{"林肯公园", "Linkin Park", "林肯公园"},
	{"艾薇儿", "Avril Lavigne", "艾薇儿"},
	{"嘎嘎", "Lady Gaga", "Lady Gaga"},
	{"蕾哈娜", "Rihanna", "蕾哈娜"},
	{"水果姐", "Katy Perry", "凯蒂·佩里"},
	{"傻脸娜", "Selena Gomez", "赛琳娜·戈麦斯"},
	{"A妹", "Ariana Grande", "爱莉安娜·格兰德"},
	{"公鸭", "Drake", "Drake"},
	{"姆爷", "Eminem", "Eminem"},
	{"周董", "Jay Chou", "周杰伦"},
	{"杰伦", "Jay Chou", "周杰伦"},
	{"林俊杰", "JJ Lin", "林俊杰"},
	{"邓紫棋", "G.E.M.", "邓紫棋"},
}
var fix = [][2]string{
	{"beautyandbeat", "Beauty and a Beat"},
	{"beautyandthebeat", "Beauty and a Beat"},
	{"showyouof", "Show You Off"},
	{"shapeofyou", "Shape of You"},
	{"blindinglights", "Blinding Lights"},
	{"someonelikeyou", "Someone Like You"},
	{"lovestory", "Love Story"},
	{"shakeitoff", "Shake It Off"},
	{"perfect", "Perfect"},
	{"stay", "Stay"},
	{"peaches", "Peaches"},
	{"sorry", "Sorry"},
	{"hello", "Hello"},
}

type Normalized struct {
	Term, Display, Note, Artist, Song string
}

var wsRe = regexp.MustCompile(`\s+`)

func normalize(raw string) Normalized {
	var n Normalized
	q := strings.TrimSpace(raw)
	lower := wsRe.ReplaceAllString(strings.ToLower(q), "")
	var artistEn, artistZh, nickUsed string
	for _, e := range nick {
		if strings.Contains(q, e[0]) {
			nickUsed, artistEn, artistZh = e[0], e[1], e[2]
			break
		}
	}
	if artistEn == "" {
		for _, e := range nick {
			if strings.Contains(lower, wsRe.ReplaceAllString(strings.ToLower(e[1]), "")) {
				artistEn, artistZh = e[1], e[2]
				break
			}
		}
	}
	rest := q
	if nickUsed != "" {
		rest = strings.TrimSpace(strings.ReplaceAll(strings.ReplaceAll(rest, nickUsed, " "), "的", " "))
	}
	fixedSong := ""
	restCompact := strings.NewReplacer(" ", "", "'", "", "’", "").Replace(strings.ToLower(rest))
	for _, e := range fix {
		if restCompact == e[0] || strings.Contains(lower, e[0]) {
			fixedSong = e[1]
			break
		}
	}
	var term strings.Builder
	if artistEn != "" {
		term.WriteString(artistEn)
	}
	if fixedSong != "" {
		if term.Len() > 0 {
			term.WriteString(" ")
		}
		term.WriteString(fixedSong)
	} else if rest != "" && nickUsed != "" {
		if term.Len() > 0 {
			term.WriteString(" ")
		}
		term.WriteString(rest)
	}
	if term.Len() == 0 {
		term.WriteString(q)
	}
	n.Term = strings.TrimSpace(term.String())
	n.Artist = artistEn
	n.Song = fixedSong
	if artistEn != "" {
		n.Display = artistZh + " · " + artistEn
		if fixedSong != "" {
			n.Display += "《" + fixedSong + "》"
		}
		var note strings.Builder
		if nickUsed != "" {
			note.WriteString("「" + nickUsed + "」是 " + artistEn + "。")
		}
		if fixedSong != "" && !strings.EqualFold(rest, fixedSong) {
			note.WriteString("歌名已纠正为《" + fixedSong + "》。")
		}
		n.Note = note.String()
	} else {
		n.Display = n.Term
		if fixedSong != "" {
			n.Note = "歌名已纠正为《" + fixedSong + "》。"
		}
	}
	return n
}

// ---------- http helpers ----------
var client = &http.Client{Timeout: 25 * time.Second}

func httpGet(u, referer string) ([]byte, error) {
	req, err := http.NewRequest("GET", u, nil)
	if err != nil {
		return nil, err
	}
	if referer != "" {
		req.Header.Set("Referer", referer)
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) mian-fei-ting-ge/1.0")
	req.Header.Set("Accept", "application/json")
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	return body, nil
}

func getJSON(u, referer string) (interface{}, error) {
	body, err := httpGet(u, referer)
	if err != nil {
		return nil, err
	}
	var v interface{}
	if err := json.Unmarshal(body, &v); err != nil {
		return nil, err
	}
	return v, nil
}

func asMap(v interface{}) map[string]interface{} {
	m, _ := v.(map[string]interface{})
	return m
}
func asArr(v interface{}) []interface{} {
	a, _ := v.([]interface{})
	return a
}
func str(m map[string]interface{}, k string) string {
	if m == nil {
		return ""
	}
	switch v := m[k].(type) {
	case string:
		return v
	case float64:
		if v == math.Trunc(v) {
			return strconv.FormatInt(int64(v), 10)
		}
		return strconv.FormatFloat(v, 'f', -1, 64)
	case nil:
		return ""
	default:
		return fmt.Sprintf("%v", v)
	}
}
func num(m map[string]interface{}, k string) float64 {
	if m == nil {
		return 0
	}
	switch v := m[k].(type) {
	case float64:
		return v
	case string:
		f, _ := strconv.ParseFloat(strings.TrimSpace(v), 64)
		return f
	}
	return 0
}
func enc(s string) string { return url.QueryEscape(s) }

func parseDuration(v interface{}) int {
	if v == nil {
		return 0
	}
	s := strings.TrimSpace(fmt.Sprintf("%v", v))
	if strings.Contains(s, ":") {
		total := 0
		for _, p := range strings.Split(s, ":") {
			f, err := strconv.ParseFloat(p, 64)
			if err != nil {
				return 0
			}
			total = total*60 + int(f)
		}
		return total
	}
	f, err := strconv.ParseFloat(s, 64)
	if err != nil {
		return 0
	}
	return int(f)
}

func bitrateFrom(bytes int64, durSec int) int {
	if bytes <= 0 || durSec <= 0 {
		return 0
	}
	return int(math.Round(float64(bytes) * 8.0 / float64(durSec) / 1000.0))
}

// ---------- per-source search ----------
func audiusSongs(data []interface{}, limit int) []Song {
	var out []Song
	for i, item := range data {
		if i >= limit {
			break
		}
		t := asMap(item)
		id := str(t, "id")
		out = append(out, Song{
			Source: "audius", Key: "audius:" + id,
			Title: str(t, "title"), Author: str(asMap(t["user"]), "name"),
			DurationSec: int(num(t, "duration")), Plays: int64(num(t, "play_count")),
			Quality: "320kbps MP3", Bitrate: 320,
			StreamURL: "https://api.audius.co/v1/tracks/" + id + "/stream?app_name=mian-fei-ting-ge",
		})
	}
	return out
}

func audius(q string) ([]Song, error) {
	v, err := getJSON("https://api.audius.co/v1/tracks/search?query="+enc(q)+"&app_name=mian-fei-ting-ge", "")
	if err != nil {
		return nil, err
	}
	return audiusSongs(asArr(asMap(v)["data"]), 10), nil
}

func audiusTrending() ([]Song, error) {
	v, err := getJSON("https://api.audius.co/v1/tracks/trending?app_name=mian-fei-ting-ge", "")
	if err != nil {
		return nil, err
	}
	return audiusSongs(asArr(asMap(v)["data"]), 20), nil
}

var audioExtRe = regexp.MustCompile(`(?i)\.(mp3|flac|ogg|m4a|wav)$`)

func archive(q string) ([]Song, error) {
	u := "https://archive.org/advancedsearch.php?q=" + enc("("+q+") AND mediatype:audio") +
		"&fl[]=identifier&fl[]=title&fl[]=creator&fl[]=downloads&sort[]=downloads+desc&rows=6&output=json"
	v, err := getJSON(u, "")
	if err != nil {
		return nil, err
	}
	docs := asArr(asMap(asMap(v)["response"])["docs"])
	var mu sync.Mutex
	var out []Song
	var wg sync.WaitGroup
	for _, item := range docs {
		d := asMap(item)
		wg.Add(1)
		go func(d map[string]interface{}) {
			defer wg.Done()
			id := str(d, "identifier")
			mv, err := getJSON("https://archive.org/metadata/"+enc(id), "")
			if err != nil {
				return
			}
			files := asArr(asMap(mv)["files"])
			byBase := map[string][]map[string]interface{}{}
			var order []string
			for _, fi := range files {
				f := asMap(fi)
				name := str(f, "name")
				low := strings.ToLower(name)
				if !audioExtRe.MatchString(low) {
					continue
				}
				if strings.Contains(low, "_spectrogram") || strings.Contains(low, "preview") {
					continue
				}
				base := audioExtRe.ReplaceAllString(name, "")
				if _, ok := byBase[base]; !ok {
					order = append(order, base)
				}
				byBase[base] = append(byBase[base], f)
			}
			creator := ""
			if arr := asArr(d["creator"]); len(arr) > 0 {
				creator = fmt.Sprintf("%v", arr[0])
			} else {
				creator = str(d, "creator")
			}
			if creator == "" {
				creator = "Internet Archive"
			}
			added := 0
			for _, base := range order {
				if added >= 3 {
					break
				}
				fs := byBase[base]
				sort.Slice(fs, func(i, j int) bool { return num(fs[i], "size") > num(fs[j], "size") })
				main := fs[0]
				s := Song{Source: "archive", Key: "archive:" + id + ":" + str(main, "name"),
					Title: base, Author: creator,
					DurationSec: parseDuration(main["length"]),
					Plays:       int64(num(d, "downloads"))}
				s.Bitrate = bitrateFrom(int64(num(main, "size")), s.DurationSec)
				flac := strings.HasSuffix(strings.ToLower(str(main, "name")), ".flac")
				s.Quality = map[bool]string{true: "FLAC 无损", false: "MP3"}[flac]
				if s.Bitrate > 0 {
					s.Quality += fmt.Sprintf(" · 约%dkbps", s.Bitrate)
				}
				s.StreamURL = "https://archive.org/download/" + id + "/" +
					strings.ReplaceAll(enc(str(main, "name")), "+", "%20")
				if len(fs) > 1 {
					alt := fs[len(fs)-1]
					adur := parseDuration(alt["length"])
					if adur <= 0 {
						adur = s.DurationSec
					}
					abr := bitrateFrom(int64(num(alt, "size")), adur)
					ogg := strings.HasSuffix(strings.ToLower(str(alt, "name")), ".ogg")
					s.AltQuality = map[bool]string{true: "OGG", false: "MP3"}[ogg]
					if abr > 0 {
						s.AltQuality += fmt.Sprintf(" · 约%dkbps", abr)
					}
					s.AltStreamURL = "https://archive.org/download/" + id + "/" +
						strings.ReplaceAll(enc(str(alt, "name")), "+", "%20")
				}
				mu.Lock()
				out = append(out, s)
				mu.Unlock()
				added++
			}
		}(d)
	}
	wg.Wait()
	return out, nil
}

func ccmixter(q string) ([]Song, error) {
	v, err := getJSON("https://ccmixter.org/api/query?f=json&search="+enc(q)+"&limit=8", "")
	if err != nil {
		return nil, err
	}
	var out []Song
	for _, item := range asArr(v) {
		u := asMap(item)
		var mp3, flac map[string]interface{}
		for _, fi := range asArr(u["files"]) {
			f := asMap(fi)
			name := strings.ToLower(str(f, "file_name"))
			if strings.HasSuffix(name, ".mp3") && mp3 == nil {
				mp3 = f
			}
			if strings.HasSuffix(name, ".flac") && flac == nil {
				flac = f
			}
		}
		main := flac
		if main == nil {
			main = mp3
		}
		if main == nil {
			continue
		}
		isFlac := flac != nil && main != nil && str(main, "file_name") == str(flac, "file_name")
		s := Song{Source: "ccmixter", Key: "ccmixter:" + str(u, "upload_id"),
			Title: str(u, "upload_name"), Author: str(u, "user_name")}
		info := asMap(main["file_format_info"])
		if info != nil {
			s.DurationSec = parseDuration(info["ps"])
		}
		s.Bitrate = bitrateFrom(int64(num(main, "file_size")), s.DurationSec)
		if isFlac {
			s.Quality = "FLAC 无损"
		} else {
			s.Quality = "MP3"
		}
		if s.Bitrate > 0 {
			s.Quality += fmt.Sprintf(" · 约%dkbps", s.Bitrate)
		} else {
			s.Quality += " · VBR"
		}
		if isFlac && s.Bitrate == 0 {
			s.Bitrate = 800
		}
		s.StreamURL = str(main, "download_url")
		if isFlac && mp3 != nil {
			s.AltQuality = "MP3 · VBR"
			s.AltStreamURL = str(mp3, "download_url")
		}
		out = append(out, s)
	}
	return out, nil
}

func openverse(q string) ([]Song, error) {
	u := "https://api.openverse.org/v1/audio/?q=" + enc(q) + "&page_size=8"
	v, err := getJSON(u, "")
	if err != nil { // anonymous rate limit: one retry
		time.Sleep(2500 * time.Millisecond)
		v, err = getJSON(u, "")
		if err != nil {
			return nil, err
		}
	}
	var out []Song
	for _, item := range asArr(asMap(v)["results"]) {
		t := asMap(item)
		stream := str(t, "url")
		if stream == "" {
			continue
		}
		s := Song{Source: "openverse", Key: "openverse:" + str(t, "id"),
			Title: str(t, "title"), Author: str(t, "creator"),
			DurationSec: int(num(t, "duration")) / 1000, StreamURL: stream}
		if s.Title == "" {
			s.Title = "Untitled"
		}
		if s.Author == "" {
			s.Author = "Openverse"
		}
		s.Bitrate = bitrateFrom(int64(num(t, "filesize")), s.DurationSec)
		ft := strings.ToUpper(str(t, "filetype"))
		if ft == "" {
			ft = "MP3"
		}
		s.Quality = ft
		if s.Bitrate > 0 {
			s.Quality += fmt.Sprintf(" · 约%dkbps", s.Bitrate)
		}
		out = append(out, s)
	}
	return out, nil
}

var wikiExtRe = regexp.MustCompile(`(?i)\.(mp3|ogg|flac|wav|opus|m4a)$`)

func wikimedia(q string) ([]Song, error) {
	u := "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
		"&generator=search&gsrsearch=" + enc("filetype:audio "+q) +
		"&gsrnamespace=6&gsrlimit=8&prop=imageinfo&iiprop=url%7Csize%7Cmediatype%7Cmime%7Cextmetadata"
	v, err := getJSON(u, "")
	if err != nil || asMap(v)["error"] != nil { // Commons search intermittently "too busy"
		time.Sleep(2 * time.Second)
		v, err = getJSON(u, "")
		if err != nil {
			return nil, err
		}
	}
	pages := asMap(asMap(asMap(v)["query"])["pages"])
	var out []Song
	for _, item := range pages {
		p := asMap(item)
		ii := asArr(p["imageinfo"])
		if len(ii) == 0 {
			continue
		}
		info := asMap(ii[0])
		stream := str(info, "url")
		if i := strings.Index(stream, "?"); i > 0 {
			stream = stream[:i]
		}
		low := strings.ToLower(stream)
		if stream == "" || !wikiExtRe.MatchString(low) {
			continue
		}
		title := strings.ReplaceAll(wikiExtRe.ReplaceAllString(
			strings.TrimPrefix(str(p, "title"), "File:"), ""), "_", " ")
		s := Song{Source: "wikimedia", Key: "wikimedia:" + title, Title: title,
			Author: "Wikimedia Commons", StreamURL: stream}
		if em := asMap(info["extmetadata"]); em != nil {
			if d := asMap(em["Duration"]); d != nil {
				s.DurationSec = parseDuration(d["value"])
			}
		}
		s.Bitrate = bitrateFrom(int64(num(info, "size")), s.DurationSec)
		switch {
		case strings.HasSuffix(low, ".flac"):
			s.Quality = "FLAC 无损"
		case strings.HasSuffix(low, ".ogg"):
			s.Quality = "OGG"
		case strings.HasSuffix(low, ".wav"):
			s.Quality = "WAV"
		default:
			s.Quality = "MP3"
		}
		if s.Bitrate > 0 {
			s.Quality += fmt.Sprintf(" · 约%dkbps", s.Bitrate)
		}
		out = append(out, s)
	}
	return out, nil
}

func hearthis(q string) ([]Song, error) {
	v, err := getJSON("https://api-v2.hearthis.at/search/?t="+enc(q)+"&page=1&count=8", "")
	if err != nil {
		return nil, err
	}
	var out []Song
	for _, item := range asArr(v) {
		t := asMap(item)
		s := Song{Source: "hearthis", Key: "hearthis:" + str(t, "id"),
			Title: str(t, "title"), Author: str(asMap(t["user"]), "username"),
			DurationSec: int(num(t, "duration")), Plays: int64(num(t, "playback_count")),
			Quality: "MP3 · 128kbps", Bitrate: 128, StreamURL: str(t, "stream_url")}
		if s.StreamURL != "" {
			out = append(out, s)
		}
	}
	return out, nil
}

// ---------- lyrics-fragment search (candidate identification only) ----------
type LyricCandidate struct {
	Title  string `json:"title"`
	Artist string `json:"artist"`
}

func looksLikeLyric(q string) bool {
	t := strings.TrimSpace(q)
	han := 0
	for _, c := range t {
		if c >= 0x4E00 && c <= 0x9FFF {
			han++
		}
	}
	if han >= 6 {
		return true
	}
	return len([]rune(t)) >= 12 && strings.Contains(t, " ")
}

func searchLyrics(fragment string) []LyricCandidate {
	out := []LyricCandidate{}
	seen := map[string]bool{}
	add := func(title, artist string) {
		key := strings.ToLower(title + "|" + artist)
		if title != "" && !seen[key] && len(out) < 8 {
			seen[key] = true
			out = append(out, LyricCandidate{title, artist})
		}
	}
	// Primary: NetEase cloudsearch type=1006 (lyrics search), metadata only.
	if v, err := getJSON("https://music.163.com/api/cloudsearch/pc?s="+enc(fragment)+
		"&type=1006&limit=8&offset=0", "https://music.163.com/"); err == nil {
		songs := asArr(asMap(asMap(v)["result"])["songs"])
		for _, item := range songs {
			o := asMap(item)
			var artists []string
			for _, ai := range asArr(o["ar"]) {
				if n := str(asMap(ai), "name"); n != "" {
					artists = append(artists, n)
				}
			}
			add(strings.TrimSpace(str(o, "name")), strings.Join(artists, " / "))
		}
	}
	if len(out) == 0 {
		// Fallback: LRCLIB rows whose plainLyrics contain the fragment.
		if v, err := getJSON("https://lrclib.net/api/search?q="+enc(fragment), ""); err == nil {
			frag := wsRe.ReplaceAllString(strings.ToLower(fragment), " ")
			for _, item := range asArr(v) {
				o := asMap(item)
				plain := wsRe.ReplaceAllString(strings.ToLower(str(o, "plainLyrics")), " ")
				if !strings.Contains(plain, frag) {
					continue
				}
				add(strings.TrimSpace(str(o, "trackName")), strings.TrimSpace(str(o, "artistName")))
			}
		}
	}
	return out
}

// ---------- ranking (same as Android v1.4) ----------
var nonOriginal = []string{
	"remix", "live", "cover", "instrumental", "acoustic", "karaoke",
	"playback", "edit", "mix", "tribute", "rendition", "rehearsal",
	"翻唱", "现场", "伴奏", "纯音乐版", "bootleg", "sped up", "slowed",
	"nightcore", "mashup", "speech", "interview", "podcast", "演讲",
}

func classify(s *Song) {
	hay := strings.ToLower(s.Title + " " + s.Author)
	non := false
	for _, w := range nonOriginal {
		if strings.Contains(hay, w) {
			non = true
			break
		}
	}
	if strings.Contains(hay, "official audio") || strings.Contains(hay, "official video") {
		non = false
	}
	if non {
		s.Tier = 2
	} else {
		s.Tier = 0
	}
}

func normText(t string) string {
	var b strings.Builder
	for _, c := range strings.ToLower(t) {
		if unicode.IsLetter(c) || unicode.IsDigit(c) {
			b.WriteRune(c)
		} else {
			b.WriteRune(' ')
		}
	}
	return strings.TrimSpace(wsRe.ReplaceAllString(b.String(), " "))
}

func tokens(t string) []string {
	var out []string
	for _, w := range strings.Split(normText(t), " ") {
		r := []rune(w)
		if len(r) >= 2 || (len(r) == 1 && r[0] > 127) {
			out = append(out, w)
		}
	}
	return out
}

func scoreRelevance(s *Song, n Normalized) {
	title := normText(s.Title)
	author := normText(s.Author)
	if author == "" || author == "wikimedia commons" || author == "internet archive" || author == "openverse" {
		author = ""
	}
	hay := title + " " + author
	score := 0
	artist := normText(n.Artist)
	if artist != "" {
		switch {
		case author == artist:
			score += 100
		case author != "" && (strings.Contains(author, artist) || strings.Contains(artist, author)):
			score += 80
		default:
			at := tokens(n.Artist)
			hit := 0
			for _, t := range at {
				if strings.Contains(author, t) {
					hit++
				}
			}
			if len(at) > 0 && hit == len(at) {
				score += 60
			} else {
				score += hit * 20
			}
		}
		if strings.Contains(title, artist) {
			score += 45
		} else {
			for _, t := range tokens(n.Artist) {
				if strings.Contains(title, t) {
					score += 12
				}
			}
		}
	}
	song := normText(n.Song)
	if song != "" {
		if strings.Contains(title, song) {
			score += 80
		} else {
			for _, t := range tokens(n.Song) {
				if strings.Contains(title, t) {
					score += 15
				}
			}
		}
	}
	if artist == "" && song == "" {
		term := normText(n.Term)
		if term != "" && strings.Contains(hay, term) {
			score += 70
		}
		for _, t := range tokens(n.Term) {
			if strings.Contains(title, t) {
				score += 25
			}
			if strings.Contains(author, t) {
				score += 25
			}
		}
		raw := strings.TrimSpace(n.Term)
		if len([]rune(raw)) >= 2 && (strings.Contains(s.Title, raw) || strings.Contains(s.Author, raw)) {
			score += 70
		}
	}
	s.Score = score
	s.MaybeIrrelevant = score <= 0
}

func scoreBucket(s Song) int {
	if s.MaybeIrrelevant {
		return 3
	}
	if s.Score >= 60 {
		return 0
	}
	if s.Score >= 25 {
		return 1
	}
	return 2
}

func search(rawQuery string) Result {
	n := normalize(rawQuery)
	r := Result{PerSource: map[string]int{}}
	r.Understood = n.Display
	if n.Note != "" {
		r.Understood += "\n" + n.Note
	}
	term := n.Term
	jobs := []struct {
		name string
		fn   func(string) ([]Song, error)
	}{
		{"audius", audius}, {"archive", archive}, {"ccmixter", ccmixter},
		{"openverse", openverse}, {"wikimedia", wikimedia}, {"hearthis", hearthis},
	}
	type res struct {
		name  string
		songs []Song
	}
	ch := make(chan res, len(jobs))
	for _, j := range jobs {
		go func(name string, fn func(string) ([]Song, error)) {
			songs, err := fn(term)
			if err != nil {
				songs = nil
			}
			ch <- res{name, songs}
		}(j.name, j.fn)
	}
	var all []Song
	for range jobs {
		x := <-ch
		r.PerSource[x.name] = len(x.songs)
		all = append(all, x.songs...)
	}
	for i := range all {
		classify(&all[i])
		scoreRelevance(&all[i], n)
	}
	sort.SliceStable(all, func(i, j int) bool {
		a, b := all[i], all[j]
		if scoreBucket(a) != scoreBucket(b) {
			return scoreBucket(a) < scoreBucket(b)
		}
		if a.Tier != b.Tier {
			return a.Tier < b.Tier
		}
		if a.Score != b.Score {
			return a.Score > b.Score
		}
		if a.Bitrate != b.Bitrate {
			return a.Bitrate > b.Bitrate
		}
		return a.Plays > b.Plays
	})
	kept := []Song{}
	irr := 0
	for _, s := range all {
		if s.MaybeIrrelevant {
			irr++
			if irr > 10 {
				continue
			}
		}
		kept = append(kept, s)
		if len(kept) >= 40 {
			break
		}
	}
	r.Songs = kept
	bestOriginal := 0
	for _, s := range kept {
		if s.Tier == 0 && !s.MaybeIrrelevant && s.Bitrate > bestOriginal {
			bestOriginal = s.Bitrate
		}
	}
	switch {
	case len(kept) == 0:
		r.QualityNote = "六个免费源都没有找到可播结果，换个关键词试试。"
	case bestOriginal >= 320:
		r.QualityNote = fmt.Sprintf("已汇集 6 个免费纯音频源：原版最高音质约%dkbps。", bestOriginal)
	case bestOriginal > 0:
		r.QualityNote = fmt.Sprintf("已汇集 6 个免费纯音频源：这首当前可播原版最高音质约%dkbps，免费源里暂时没有 320kbps/无损原版。更高码率的只有 Remix/现场/翻唱等非原版，已排在原版后面。", bestOriginal)
	default:
		r.QualityNote = "已汇集 6 个免费纯音频源，码率按文件大小推算或平台规格如实标注。"
	}
	return r
}

func home() []Song {
	var mu sync.Mutex
	var out []Song
	var wg sync.WaitGroup
	add := func(fn func() ([]Song, error)) {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if songs, err := fn(); err == nil {
				mu.Lock()
				out = append(out, songs...)
				mu.Unlock()
			}
		}()
	}
	add(audiusTrending)
	add(func() ([]Song, error) { return archive("Chopin piano") })
	add(func() ([]Song, error) { return ccmixter("piano") })
	wg.Wait()
	if out == nil {
		out = []Song{}
	}
	return out
}

// ---------- local server ----------
//
//go:embed index.html
var indexHTML []byte

func writeJSON(w http.ResponseWriter, v interface{}) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	json.NewEncoder(w).Encode(v)
}

// Only proxy https public audio links (same rule as the Space/Android app):
// reject http, credentials, LAN and localhost targets.
func publicHTTPS(raw string) bool {
	u, err := url.Parse(raw)
	if err != nil || u.Scheme != "https" || u.User != nil || u.Host == "" {
		return false
	}
	host := u.Hostname()
	if strings.EqualFold(host, "localhost") {
		return false
	}
	if ip := net.ParseIP(host); ip != nil {
		return !ip.IsLoopback() && !ip.IsPrivate() && !ip.IsLinkLocalUnicast() && !ip.IsUnspecified()
	}
	return true
}

func streamProxy(w http.ResponseWriter, r *http.Request) {
	target := r.URL.Query().Get("u")
	if !publicHTTPS(target) {
		http.Error(w, "only https public audio links are allowed", http.StatusBadRequest)
		return
	}
	req, err := http.NewRequest("GET", target, nil)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) mian-fei-ting-ge/1.0")
	if u, err := url.Parse(target); err == nil {
		// Some sources (ccMixter) 403 without a same-site Referer.
		req.Header.Set("Referer", u.Scheme+"://"+u.Host+"/")
	}
	if rng := r.Header.Get("Range"); rng != "" {
		req.Header.Set("Range", rng)
	}
	// No overall timeout: long FLAC streams must not be cut mid-play.
	resp, err := (&http.Client{}).Do(req)
	if err != nil {
		http.Error(w, "upstream: "+err.Error(), http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()
	for _, h := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"} {
		if v := resp.Header.Get(h); v != "" {
			w.Header().Set(h, v)
		}
	}
	if w.Header().Get("Content-Type") == "" {
		w.Header().Set("Content-Type", "audio/mpeg")
	}
	w.WriteHeader(resp.StatusCode)
	io.Copy(w, resp.Body)
}

func openBrowser(u string) {
	var cmd *exec.Cmd
	switch runtime.GOOS {
	case "windows":
		cmd = exec.Command("rundll32", "url.dll,FileProtocolHandler", u)
	case "darwin":
		cmd = exec.Command("open", u)
	default:
		cmd = exec.Command("xdg-open", u)
	}
	cmd.Start()
}

func main() {
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/" {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Write(indexHTML)
	})
	mux.HandleFunc("/api/search", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, search(r.URL.Query().Get("q")))
	})
	mux.HandleFunc("/api/home", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, home())
	})
	mux.HandleFunc("/api/lyrics", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, searchLyrics(r.URL.Query().Get("q")))
	})
	mux.HandleFunc("/api/stream", streamProxy)

	port := os.Getenv("PORT")
	if port == "" {
		port = "18765"
	}
	ln, err := net.Listen("tcp", "127.0.0.1:"+port)
	if err != nil { // port busy: fall back to a free one
		ln, err = net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			fmt.Println("启动失败:", err)
			fmt.Println("按回车退出")
			fmt.Scanln()
			return
		}
	}
	u := "http://" + ln.Addr().String() + "/"
	fmt.Println("免费听歌 Windows 版已启动:", u)
	fmt.Println("浏览器会自动打开界面。听歌期间不要关这个窗口，关掉窗口即退出。")
	if os.Getenv("NO_OPEN") == "" {
		openBrowser(u)
	}
	http.Serve(ln, mux)
}
