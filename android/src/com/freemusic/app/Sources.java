package com.freemusic.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Six public free audio sources, aggregated client-side. No cracked/member sources. */
public class Sources {

    public static class Result {
        public List<Song> songs = new ArrayList<>();
        public String understood = "";
        public String qualityNote = "";
        public Map<String, Integer> perSource = new LinkedHashMap<>();
    }

    // ---------- nickname / correction dictionary ----------
    private static final String[][] NICK = {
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
    };
    private static final String[][] FIX = {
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
    };

    public static class Normalized {
        public String term, display, note;
        public String artist = ""; // canonical artist if a nickname/name matched
        public String song = "";   // corrected song title if one matched
    }

    public static Normalized normalize(String raw) {
        Normalized n = new Normalized();
        String q = raw == null ? "" : raw.trim();
        String lower = q.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        String artistEn = null, artistZh = null, nickUsed = null;
        for (String[] e : NICK) {
            if (q.contains(e[0])) { nickUsed = e[0]; artistEn = e[1]; artistZh = e[2]; break; }
        }
        // reverse: english name typed, show chinese
        if (artistEn == null) {
            for (String[] e : NICK) {
                if (lower.contains(e[1].toLowerCase(Locale.ROOT).replaceAll("\\s+", ""))) {
                    artistEn = e[1]; artistZh = e[2]; break;
                }
            }
        }
        String rest = q;
        if (nickUsed != null) rest = rest.replace(nickUsed, " ").replace("的", " ").trim();
        String fixedSong = null;
        String restCompact = rest.toLowerCase(Locale.ROOT).replaceAll("[\\s'’]", "");
        for (String[] e : FIX) {
            if (restCompact.equals(e[0]) || lower.contains(e[0])) { fixedSong = e[1]; break; }
        }
        StringBuilder term = new StringBuilder();
        if (artistEn != null) term.append(artistEn);
        if (fixedSong != null) {
            if (term.length() > 0) term.append(' ');
            term.append(fixedSong);
        } else if (!rest.isEmpty() && nickUsed != null) {
            if (term.length() > 0) term.append(' ');
            term.append(rest);
        }
        if (term.length() == 0) term.append(q);
        n.term = term.toString().trim();
        n.artist = artistEn == null ? "" : artistEn;
        n.song = fixedSong == null ? "" : fixedSong;
        if (artistEn != null) {
            n.display = artistZh + " · " + artistEn + (fixedSong != null ? "《" + fixedSong + "》" : "");
            StringBuilder note = new StringBuilder();
            if (nickUsed != null) note.append("「").append(nickUsed).append("」是 ").append(artistEn).append("。");
            if (fixedSong != null && !rest.equalsIgnoreCase(fixedSong))
                note.append("歌名已纠正为《").append(fixedSong).append("》。");
            n.note = note.toString();
        } else {
            n.display = n.term;
            n.note = fixedSong != null ? "歌名已纠正为《" + fixedSong + "》。" : "";
        }
        return n;
    }

    // ---------- http ----------
    static String httpGet(String url) throws Exception { return httpGet(url, null); }

    static String httpGet(String url, String referer) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (referer != null) c.setRequestProperty("Referer", referer);
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) mian-fei-ting-ge/1.0");
        c.setRequestProperty("Accept", "application/json");
        int code = c.getResponseCode();
        InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        if (in == null) throw new Exception("HTTP " + code);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[8192]; int m;
            while ((m = r.read(buf)) > 0) sb.append(buf, 0, m);
        }
        if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
        return sb.toString();
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    static int parseDuration(Object v) {
        if (v == null) return 0;
        String s = String.valueOf(v).trim();
        try {
            if (s.contains(":")) {
                int total = 0;
                for (String p : s.split(":")) total = total * 60 + (int) Double.parseDouble(p);
                return total;
            }
            return (int) Double.parseDouble(s);
        } catch (Exception e) { return 0; }
    }

    static int bitrateFrom(long bytes, int durSec) {
        if (bytes <= 0 || durSec <= 0) return 0;
        return (int) Math.round(bytes * 8.0 / durSec / 1000.0);
    }

    // ---------- per-source search ----------
    static List<Song> audius(String q) throws Exception {
        String url = "https://api.audius.co/v1/tracks/search?query=" + enc(q)
                + "&app_name=mian-fei-ting-ge";
        JSONArray data = new JSONObject(httpGet(url)).optJSONArray("data");
        List<Song> out = new ArrayList<>();
        if (data == null) return out;
        for (int i = 0; i < Math.min(data.length(), 10); i++) {
            JSONObject t = data.getJSONObject(i);
            Song s = new Song();
            s.source = "audius"; s.key = "audius:" + t.optString("id");
            s.title = t.optString("title");
            JSONObject u = t.optJSONObject("user");
            s.author = u == null ? "" : u.optString("name");
            s.durationSec = t.optInt("duration");
            s.plays = t.optLong("play_count");
            s.quality = "320kbps MP3"; s.bitrate = 320;
            s.streamUrl = "https://api.audius.co/v1/tracks/" + t.optString("id")
                    + "/stream?app_name=mian-fei-ting-ge";
            out.add(s);
        }
        return out;
    }

    public static List<Song> audiusTrending() throws Exception {
        String url = "https://api.audius.co/v1/tracks/trending?app_name=mian-fei-ting-ge";
        JSONArray data = new JSONObject(httpGet(url)).optJSONArray("data");
        List<Song> out = new ArrayList<>();
        if (data == null) return out;
        for (int i = 0; i < Math.min(data.length(), 20); i++) {
            JSONObject t = data.getJSONObject(i);
            Song s = new Song();
            s.source = "audius"; s.key = "audius:" + t.optString("id");
            s.title = t.optString("title");
            JSONObject u = t.optJSONObject("user");
            s.author = u == null ? "" : u.optString("name");
            s.durationSec = t.optInt("duration");
            s.plays = t.optLong("play_count");
            s.quality = "320kbps MP3"; s.bitrate = 320;
            s.streamUrl = "https://api.audius.co/v1/tracks/" + t.optString("id")
                    + "/stream?app_name=mian-fei-ting-ge";
            out.add(s);
        }
        return out;
    }

    static List<Song> archive(String q) throws Exception {
        String url = "https://archive.org/advancedsearch.php?q="
                + enc("(" + q + ") AND mediatype:audio")
                + "&fl[]=identifier&fl[]=title&fl[]=creator&fl[]=downloads"
                + "&sort[]=downloads+desc&rows=6&output=json";
        JSONObject resp = new JSONObject(httpGet(url)).optJSONObject("response");
        JSONArray docs = resp == null ? null : resp.optJSONArray("docs");
        List<Song> out = new ArrayList<>();
        if (docs == null) return out;
        ExecutorService pool = Executors.newFixedThreadPool(3);
        List<Future<List<Song>>> futs = new ArrayList<>();
        for (int i = 0; i < docs.length(); i++) {
            final JSONObject d = docs.getJSONObject(i);
            futs.add(pool.submit(new Callable<List<Song>>() {
                public List<Song> call() {
                    List<Song> r = new ArrayList<>();
                    try {
                        String id = d.optString("identifier");
                        JSONObject meta = new JSONObject(httpGet("https://archive.org/metadata/" + enc(id)));
                        JSONArray files = meta.optJSONArray("files");
                        if (files == null) return r;
                        // group audio files by base name, pick best + alt
                        Map<String, List<JSONObject>> byBase = new LinkedHashMap<>();
                        for (int j = 0; j < files.length(); j++) {
                            JSONObject f = files.getJSONObject(j);
                            String name = f.optString("name");
                            String low = name.toLowerCase(Locale.ROOT);
                            if (!(low.endsWith(".mp3") || low.endsWith(".flac") || low.endsWith(".ogg")
                                    || low.endsWith(".m4a") || low.endsWith(".wav"))) continue;
                            if (low.contains("_spectrogram") || low.contains("preview")) continue;
                            String base = name.replaceAll("(?i)\\.(mp3|flac|ogg|m4a|wav)$", "");
                            List<JSONObject> l = byBase.get(base);
                            if (l == null) { l = new ArrayList<>(); byBase.put(base, l); }
                            l.add(f);
                        }
                        int added = 0;
                        for (Map.Entry<String, List<JSONObject>> e : byBase.entrySet()) {
                            if (added >= 3) break;
                            List<JSONObject> fs = e.getValue();
                            Collections.sort(fs, new Comparator<JSONObject>() {
                                public int compare(JSONObject a, JSONObject b) {
                                    return Long.compare(b.optLong("size"), a.optLong("size"));
                                }
                            });
                            JSONObject main = fs.get(0);
                            Song s = new Song();
                            s.source = "archive";
                            s.key = "archive:" + id + ":" + main.optString("name");
                            s.title = e.getKey();
                            Object creator = d.opt("creator");
                            s.author = creator instanceof JSONArray
                                    ? ((JSONArray) creator).optString(0) : d.optString("creator");
                            if (s.author.isEmpty()) s.author = "Internet Archive";
                            s.durationSec = parseDuration(main.opt("length"));
                            s.plays = d.optLong("downloads");
                            s.bitrate = bitrateFrom(main.optLong("size"), s.durationSec);
                            String fmt = main.optString("name").toLowerCase(Locale.ROOT).endsWith(".flac")
                                    ? "FLAC 无损" : "MP3";
                            s.quality = fmt + (s.bitrate > 0 ? " · 约" + s.bitrate + "kbps" : "");
                            s.streamUrl = "https://archive.org/download/" + id + "/"
                                    + enc(main.optString("name")).replace("+", "%20");
                            if (fs.size() > 1) {
                                JSONObject alt = fs.get(fs.size() - 1);
                                int adur = parseDuration(alt.opt("length"));
                                int abr = bitrateFrom(alt.optLong("size"), adur > 0 ? adur : s.durationSec);
                                s.altQuality = (alt.optString("name").toLowerCase(Locale.ROOT).endsWith(".ogg")
                                        ? "OGG" : "MP3") + (abr > 0 ? " · 约" + abr + "kbps" : "");
                                s.altStreamUrl = "https://archive.org/download/" + id + "/"
                                        + enc(alt.optString("name")).replace("+", "%20");
                            }
                            r.add(s); added++;
                        }
                    } catch (Exception ignored) {}
                    return r;
                }
            }));
        }
        pool.shutdown();
        for (Future<List<Song>> f : futs) {
            try { out.addAll(f.get(20, TimeUnit.SECONDS)); } catch (Exception ignored) {}
        }
        return out;
    }

    static List<Song> ccmixter(String q) throws Exception {
        String url = "https://ccmixter.org/api/query?f=json&search=" + enc(q) + "&limit=8";
        JSONArray arr = new JSONArray(httpGet(url));
        List<Song> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject u = arr.getJSONObject(i);
            JSONArray files = u.optJSONArray("files");
            if (files == null) continue;
            JSONObject mp3 = null, flac = null;
            for (int j = 0; j < files.length(); j++) {
                JSONObject f = files.getJSONObject(j);
                String name = f.optString("file_name").toLowerCase(Locale.ROOT);
                if (name.endsWith(".mp3") && mp3 == null) mp3 = f;
                if (name.endsWith(".flac") && flac == null) flac = f;
            }
            JSONObject main = flac != null ? flac : mp3;
            if (main == null) continue;
            Song s = new Song();
            s.source = "ccmixter"; s.key = "ccmixter:" + u.optString("upload_id");
            s.title = u.optString("upload_name");
            s.author = u.optString("user_name");
            JSONObject info = main.optJSONObject("file_format_info");
            s.durationSec = info == null ? 0 : parseDuration(info.optString("ps"));
            long size = main.optLong("file_size");
            s.bitrate = bitrateFrom(size, s.durationSec);
            boolean isFlac = main == flac;
            s.quality = (isFlac ? "FLAC 无损" : "MP3")
                    + (s.bitrate > 0 ? " · 约" + s.bitrate + "kbps" : " · VBR");
            if (isFlac && s.bitrate == 0) s.bitrate = 800;
            s.streamUrl = main.optString("download_url");
            if (isFlac && mp3 != null) {
                s.altQuality = "MP3 · VBR";
                s.altStreamUrl = mp3.optString("download_url");
            }
            out.add(s);
        }
        return out;
    }

    static List<Song> openverse(String q) throws Exception {
        String url = "https://api.openverse.org/v1/audio/?q=" + enc(q) + "&page_size=8";
        String body;
        try { body = httpGet(url); }
        catch (Exception e) { // anonymous rate limit: one retry
            Thread.sleep(2500);
            body = httpGet(url);
        }
        JSONArray arr = new JSONObject(body).optJSONArray("results");
        List<Song> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject t = arr.getJSONObject(i);
            String stream = t.optString("url");
            if (stream.isEmpty()) continue;
            Song s = new Song();
            s.source = "openverse"; s.key = "openverse:" + t.optString("id");
            s.title = t.optString("title", "Untitled");
            s.author = t.optString("creator", "Openverse");
            s.durationSec = t.optInt("duration") / 1000;
            s.bitrate = bitrateFrom(t.optLong("filesize"), s.durationSec);
            String ft = t.optString("filetype", "mp3").toUpperCase(Locale.ROOT);
            s.quality = ft + (s.bitrate > 0 ? " · 约" + s.bitrate + "kbps" : "");
            s.streamUrl = stream;
            out.add(s);
        }
        return out;
    }

    static List<Song> wikimedia(String q) throws Exception {
        String url = "https://commons.wikimedia.org/w/api.php?action=query&format=json"
                + "&generator=search&gsrsearch=" + enc("filetype:audio " + q)
                + "&gsrnamespace=6&gsrlimit=8&prop=imageinfo"
                + "&iiprop=url%7Csize%7Cmediatype%7Cmime%7Cextmetadata";
        JSONObject query = new JSONObject(httpGet(url)).optJSONObject("query");
        JSONObject pages = query == null ? null : query.optJSONObject("pages");
        List<Song> out = new ArrayList<>();
        if (pages == null) return out;
        java.util.Iterator<String> it = pages.keys();
        while (it.hasNext()) {
            JSONObject p = pages.getJSONObject(it.next());
            JSONArray ii = p.optJSONArray("imageinfo");
            if (ii == null || ii.length() == 0) continue;
            JSONObject info = ii.getJSONObject(0);
            String stream = info.optString("url");
            if (stream.isEmpty()) continue;
            int qm = stream.indexOf('?');
            if (qm > 0) stream = stream.substring(0, qm);
            String low = stream.toLowerCase(Locale.ROOT);
            if (!(low.endsWith(".mp3") || low.endsWith(".ogg") || low.endsWith(".flac")
                    || low.endsWith(".wav") || low.endsWith(".opus") || low.endsWith(".m4a"))) continue;
            Song s = new Song();
            s.source = "wikimedia";
            String title = p.optString("title").replaceFirst("^File:", "")
                    .replaceAll("(?i)\\.(mp3|ogg|flac|wav|opus|m4a)$", "").replace('_', ' ');
            s.key = "wikimedia:" + title;
            s.title = title;
            s.author = "Wikimedia Commons";
            // duration from extmetadata if present
            JSONObject em = info.optJSONObject("extmetadata");
            if (em != null) {
                JSONObject d = em.optJSONObject("Duration");
                if (d != null) s.durationSec = parseDuration(d.optString("value"));
            }
            s.bitrate = bitrateFrom(info.optLong("size"), s.durationSec);
            String fmt = low.endsWith(".flac") ? "FLAC 无损" : low.endsWith(".ogg") ? "OGG"
                    : low.endsWith(".wav") ? "WAV" : "MP3";
            s.quality = fmt + (s.bitrate > 0 ? " · 约" + s.bitrate + "kbps" : "");
            s.streamUrl = stream;
            out.add(s);
        }
        return out;
    }

    static List<Song> hearthis(String q) throws Exception {
        String url = "https://api-v2.hearthis.at/search/?t=" + enc(q) + "&page=1&count=8";
        JSONArray arr = new JSONArray(httpGet(url));
        List<Song> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject t = arr.getJSONObject(i);
            Song s = new Song();
            s.source = "hearthis"; s.key = "hearthis:" + t.optString("id");
            s.title = t.optString("title");
            JSONObject u = t.optJSONObject("user");
            s.author = u == null ? "" : u.optString("username");
            s.durationSec = t.optInt("duration");
            s.plays = t.optLong("playback_count");
            s.quality = "MP3 · 128kbps"; s.bitrate = 128;
            s.streamUrl = t.optString("stream_url");
            if (!s.streamUrl.isEmpty()) out.add(s);
        }
        return out;
    }


    // ---------- lyrics-fragment search (candidate identification only) ----------
    public static class LyricCandidate {
        public String title, artist;
        public LyricCandidate(String t, String a) { title = t; artist = a; }
        public String label() { return title + " · " + artist; }
    }

    /** True when a query looks like a lyric fragment rather than a title/artist. */
    public static boolean looksLikeLyric(String q) {
        if (q == null) return false;
        String t = q.trim();
        int han = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) han++;
        }
        if (han >= 6) return true;
        return t.length() >= 12 && t.contains(" ");
    }

    /**
     * Identify candidate songs from a lyric fragment. Primary: NetEase Cloud
     * Music public cloudsearch type=1006 (lyrics search) - metadata only,
     * playback still comes from the six free sources. Fallback: LRCLIB
     * metadata search filtered to rows whose plainLyrics contain the fragment
     * (LRCLIB q itself does not search lyric text; verified 2026-12-30).
     * Returns empty list on no hit / failure; caller must tell the user.
     */
    public static List<LyricCandidate> searchLyrics(String fragment) {
        List<LyricCandidate> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        try {
            String url = "https://music.163.com/api/cloudsearch/pc?s=" + enc(fragment)
                    + "&type=1006&limit=8&offset=0";
            JSONObject resp = new JSONObject(httpGet(url, "https://music.163.com/"));
            JSONArray songs = resp.optJSONObject("result") == null ? null
                    : resp.optJSONObject("result").optJSONArray("songs");
            if (songs != null) {
                for (int i = 0; i < songs.length() && out.size() < 8; i++) {
                    JSONObject o = songs.optJSONObject(i);
                    if (o == null) continue;
                    String title = o.optString("name", "").trim();
                    StringBuilder artist = new StringBuilder();
                    JSONArray ar = o.optJSONArray("ar");
                    if (ar != null) for (int j = 0; j < ar.length(); j++) {
                        String n = ar.optJSONObject(j) == null ? "" : ar.optJSONObject(j).optString("name", "");
                        if (!n.isEmpty()) { if (artist.length() > 0) artist.append(" / "); artist.append(n); }
                    }
                    String key = (title + "|" + artist).toLowerCase(Locale.ROOT);
                    if (!title.isEmpty() && seen.add(key))
                        out.add(new LyricCandidate(title, artist.toString()));
                }
            }
        } catch (Exception ignored) {}
        if (out.isEmpty()) {
            try {
                String url = "https://lrclib.net/api/search?q=" + enc(fragment);
                JSONArray arr = new JSONArray(httpGet(url));
                String frag = fragment.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
                for (int i = 0; i < arr.length() && out.size() < 8; i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String plain = o.optString("plainLyrics", "").toLowerCase(Locale.ROOT)
                            .replaceAll("\\s+", " ");
                    if (!plain.contains(frag)) continue;
                    String title = o.optString("trackName", "").trim();
                    String artist = o.optString("artistName", "").trim();
                    String key = (title + "|" + artist).toLowerCase(Locale.ROOT);
                    if (!title.isEmpty() && seen.add(key))
                        out.add(new LyricCandidate(title, artist));
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    // ---------- ranking ----------
    private static final String[] NON_ORIGINAL = {
        "remix", "live", "cover", "instrumental", "acoustic", "karaoke",
        "playback", "edit", "mix", "tribute", "rendition", "rehearsal",
        "翻唱", "现场", "伴奏", "纯音乐版", "bootleg", "sped up", "slowed",
        "nightcore", "mashup", "speech", "interview", "podcast", "演讲"
    };

    static void classify(Song s, String term) {
        String hay = (s.title + " " + s.author).toLowerCase(Locale.ROOT);
        boolean nonOriginal = false;
        for (String w : NON_ORIGINAL) {
            if (hay.contains(w)) { nonOriginal = true; break; }
        }
        if (hay.contains("official audio") || hay.contains("official video")) nonOriginal = false;
        s.tier = nonOriginal ? 2 : 0;
    }

    // ---------- relevance ----------
    // v1.3 ranked only by tier/bitrate/plays, so for an artist search the
    // tag-based sources (ccMixter etc.) flooded the top with unrelated
    // high-bitrate FLAC. v1.4 scores artist/title token matches first;
    // results matching nothing sink to the bottom labelled 可能无关.
    private static String normText(String t) {
        return (t == null ? "" : t).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static java.util.List<String> tokens(String t) {
        java.util.List<String> out = new ArrayList<>();
        for (String w : normText(t).split(" ")) {
            if (w.length() >= 2) out.add(w);
            else if (w.length() == 1 && w.charAt(0) > 127) out.add(w);
        }
        return out;
    }

    private static boolean isPlaceholderAuthor(String author) {
        String a = normText(author);
        return a.isEmpty() || a.equals("wikimedia commons")
                || a.equals("internet archive") || a.equals("openverse");
    }

    static void scoreRelevance(Song s, Normalized n) {
        String title = normText(s.title);
        String author = isPlaceholderAuthor(s.author) ? "" : normText(s.author);
        String hay = title + " " + author;
        int score = 0;
        String artist = normText(n.artist);
        if (!artist.isEmpty()) {
            if (author.equals(artist)) score += 100;
            else if (!author.isEmpty() && (author.contains(artist) || artist.contains(author))) score += 80;
            else {
                java.util.List<String> at = tokens(n.artist);
                int hit = 0;
                for (String t : at) if (author.contains(t)) hit++;
                if (!at.isEmpty() && hit == at.size()) score += 60;
                else score += hit * 20;
            }
            if (title.contains(artist)) score += 45;
            else {
                for (String t : tokens(n.artist)) if (title.contains(t)) score += 12;
            }
        }
        String song = normText(n.song);
        if (!song.isEmpty()) {
            if (title.contains(song)) score += 80;
            else for (String t : tokens(n.song)) if (title.contains(t)) score += 15;
        }
        // Generic query (no nickname/song recognised): match raw term tokens.
        if (artist.isEmpty() && song.isEmpty()) {
            String term = normText(n.term);
            if (!term.isEmpty() && hay.contains(term)) score += 70;
            for (String t : tokens(n.term)) {
                if (title.contains(t)) score += 25;
                if (author.contains(t)) score += 25;
            }
            // Chinese titles often have no spaces: substring of the raw term.
            String raw = n.term.trim();
            if (raw.length() >= 2 && (s.title.contains(raw) || s.author.contains(raw)))
                score += 70;
        }
        s.score = score;
        s.maybeIrrelevant = score <= 0;
    }

    private static int scoreBucket(Song s) {
        if (s.maybeIrrelevant) return 3;
        if (s.score >= 60) return 0;
        if (s.score >= 25) return 1;
        return 2;
    }

    public static Result search(String rawQuery) {
        Normalized n = normalize(rawQuery);
        Result r = new Result();
        r.understood = n.display + (n.note.isEmpty() ? "" : "\n" + n.note);
        final String term = n.term;
        Map<String, Callable<List<Song>>> jobs = new LinkedHashMap<>();
        jobs.put("audius", new Callable<List<Song>>() { public List<Song> call() throws Exception { return audius(term); } });
        jobs.put("archive", new Callable<List<Song>>() { public List<Song> call() throws Exception { return archive(term); } });
        jobs.put("ccmixter", new Callable<List<Song>>() { public List<Song> call() throws Exception { return ccmixter(term); } });
        jobs.put("openverse", new Callable<List<Song>>() { public List<Song> call() throws Exception { return openverse(term); } });
        jobs.put("wikimedia", new Callable<List<Song>>() { public List<Song> call() throws Exception { return wikimedia(term); } });
        jobs.put("hearthis", new Callable<List<Song>>() { public List<Song> call() throws Exception { return hearthis(term); } });

        ExecutorService pool = Executors.newFixedThreadPool(6);
        Map<String, Future<List<Song>>> futs = new LinkedHashMap<>();
        for (Map.Entry<String, Callable<List<Song>>> e : jobs.entrySet())
            futs.put(e.getKey(), pool.submit(e.getValue()));
        pool.shutdown();
        List<Song> all = new ArrayList<>();
        for (Map.Entry<String, Future<List<Song>>> e : futs.entrySet()) {
            int count = 0;
            try {
                List<Song> l = e.getValue().get(30, TimeUnit.SECONDS);
                count = l.size();
                all.addAll(l);
            } catch (Exception ignored) {}
            r.perSource.put(e.getKey(), count);
        }
        for (Song s : all) { classify(s, term); scoreRelevance(s, n); }
        Collections.sort(all, new Comparator<Song>() {
            public int compare(Song a, Song b) {
                int ba = scoreBucket(a), bb = scoreBucket(b);
                if (ba != bb) return Integer.compare(ba, bb);
                if (a.tier != b.tier) return Integer.compare(a.tier, b.tier);
                if (a.score != b.score) return Integer.compare(b.score, a.score);
                if (a.bitrate != b.bitrate) return Integer.compare(b.bitrate, a.bitrate);
                return Long.compare(b.plays, a.plays);
            }
        });
        // Keep at most 10 maybe-irrelevant results, at the bottom.
        List<Song> kept = new ArrayList<>();
        int irr = 0;
        for (Song s : all) {
            if (s.maybeIrrelevant && ++irr > 10) continue;
            kept.add(s);
            if (kept.size() >= 40) break;
        }
        all = kept;
        r.songs = all;
        int bestOriginal = 0;
        for (Song s : all) if (s.tier == 0 && !s.maybeIrrelevant) bestOriginal = Math.max(bestOriginal, s.bitrate);
        if (all.isEmpty()) {
            r.qualityNote = "六个免费源都没有找到可播结果，换个关键词试试。";
        } else if (bestOriginal >= 320) {
            r.qualityNote = "已汇集 6 个免费纯音频源：原版最高音质约" + bestOriginal + "kbps。";
        } else if (bestOriginal > 0) {
            r.qualityNote = "已汇集 6 个免费纯音频源：这首当前可播原版最高音质约" + bestOriginal
                    + "kbps，免费源里暂时没有 320kbps/无损原版。更高码率的只有 Remix/现场/翻唱等非原版，已排在原版后面。";
        } else {
            r.qualityNote = "已汇集 6 个免费纯音频源，码率按文件大小推算或平台规格如实标注。";
        }
        return r;
    }
}
