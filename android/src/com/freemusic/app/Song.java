package com.freemusic.app;

import org.json.JSONObject;

public class Song {
    public String key = "", source = "", title = "", author = "";
    public int durationSec = 0;
    public long plays = 0;
    public String quality = "", streamUrl = "", altQuality = "", altStreamUrl = "";
    public int bitrate = 0; // kbps, 0 = unknown
    public int tier = 1;    // 0 = original, 1 = other, 2 = remix/live/cover...
    public int score = 0;   // search relevance score vs the query (v1.4)
    public boolean maybeIrrelevant = false; // no artist/title token matched the query

    public String sourceLabel() {
        switch (source) {
            case "audius": return "Audius";
            case "archive": return "Archive";
            case "ccmixter": return "ccMixter";
            case "openverse": return "Openverse";
            case "wikimedia": return "Wikimedia";
            case "hearthis": return "hearthis";
            default: return source;
        }
    }

    public String durationText() {
        if (durationSec <= 0) return "--:--";
        return String.format("%d:%02d", durationSec / 60, durationSec % 60);
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("key", key); o.put("source", source); o.put("title", title);
            o.put("author", author); o.put("durationSec", durationSec);
            o.put("plays", plays); o.put("quality", quality);
            o.put("streamUrl", streamUrl); o.put("altQuality", altQuality);
            o.put("altStreamUrl", altStreamUrl); o.put("bitrate", bitrate);
            o.put("tier", tier); o.put("score", score);
            o.put("maybeIrrelevant", maybeIrrelevant);
        } catch (Exception ignored) {}
        return o;
    }

    public static Song fromJson(JSONObject o) {
        Song s = new Song();
        s.key = o.optString("key"); s.source = o.optString("source");
        s.title = o.optString("title"); s.author = o.optString("author");
        s.durationSec = o.optInt("durationSec"); s.plays = o.optLong("plays");
        s.quality = o.optString("quality"); s.streamUrl = o.optString("streamUrl");
        s.altQuality = o.optString("altQuality"); s.altStreamUrl = o.optString("altStreamUrl");
        s.bitrate = o.optInt("bitrate"); s.tier = o.optInt("tier", 1);
        s.score = o.optInt("score"); s.maybeIrrelevant = o.optBoolean("maybeIrrelevant");
        return s;
    }
}
