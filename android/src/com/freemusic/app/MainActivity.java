package com.freemusic.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private EditText searchBox;
    private TextView noteView, nowTitle, nowSub, timeView, errorView;
    private ListView listView;
    private SeekBar seekBar;
    private Button playBtn, qualityBtn, favBtn;
    private List<Song> shown = new ArrayList<>();
    private SongAdapter adapter;
    private boolean seeking = false;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs() { return getSharedPreferences("library", MODE_PRIVATE); }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        PlaybackService.dataSaver = prefs().getBoolean("dataSaver", false);
        buildUi();
        loadHome();
        handler.post(ticker);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        super.onDestroy();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private Button btn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        TextView header = new TextView(this);
        header.setText("免费听歌");
        header.setTextSize(22);
        header.setTextColor(Color.WHITE);
        header.setBackgroundColor(Color.parseColor("#C2185B"));
        header.setPadding(dp(16), dp(14), dp(16), dp(6));
        root.addView(header);
        TextView sub = new TextView(this);
        sub.setText("聚合 Audius、Internet Archive、ccMixter、Openverse、Wikimedia、hearthis 六个免费源 · 原版优先 · 每首标真实码率");
        sub.setTextSize(11);
        sub.setTextColor(Color.WHITE);
        sub.setBackgroundColor(Color.parseColor("#C2185B"));
        sub.setPadding(dp(16), 0, dp(16), dp(12));
        root.addView(sub);

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setPadding(dp(12), dp(10), dp(12), dp(2));
        searchBox = new EditText(this);
        searchBox.setHint("搜歌名/歌手，或输入一小段歌词找歌");
        searchBox.setSingleLine(true);
        searchBox.setTextSize(14);
        searchRow.addView(searchBox, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button searchBtn = btn("智能搜");
        searchBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { doSearch(searchBox.getText().toString()); }
        });
        searchRow.addView(searchBtn, new LinearLayout.LayoutParams(dp(84), dp(48)));
        root.addView(searchRow);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(dp(12), dp(2), dp(12), dp(2));
        String[] examples = {"比伯的beautyandbeat", "霉霉", "黄老板", "天青色等烟雨 而我在等你"};
        for (final String ex : examples) {
            Button c = btn(ex);
            c.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { searchBox.setText(ex); doSearch(ex); }
            });
            chips.addView(c, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        }
        root.addView(chips);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(12), dp(2), dp(12), dp(2));
        Button home = btn("热门推荐");
        home.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { loadHome(); }
        });
        Button favs = btn("我的收藏");
        favs.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showLibrary("favorites", "我的收藏"); }
        });
        Button hist = btn("最近播放");
        hist.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showLibrary("history", "最近播放"); }
        });
        qualityBtn = btn(PlaybackService.dataSaver ? "流畅省流量" : "高音质优先");
        qualityBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                PlaybackService.dataSaver = !PlaybackService.dataSaver;
                prefs().edit().putBoolean("dataSaver", PlaybackService.dataSaver).apply();
                qualityBtn.setText(PlaybackService.dataSaver ? "流畅省流量" : "高音质优先");
                Toast.makeText(MainActivity.this,
                        PlaybackService.dataSaver ? "已切换流畅省流量（有备链的歌用低码率）"
                                : "已切换高音质优先", Toast.LENGTH_SHORT).show();
            }
        });
        tabs.addView(home); tabs.addView(favs); tabs.addView(hist); tabs.addView(qualityBtn);
        root.addView(tabs);

        noteView = new TextView(this);
        noteView.setTextSize(12);
        noteView.setTextColor(Color.parseColor("#555555"));
        noteView.setPadding(dp(16), dp(4), dp(16), dp(6));
        root.addView(noteView);

        listView = new ListView(this);
        adapter = new SongAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                playQueue(shown, pos);
            }
        });
        root.addView(listView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // bottom player
        LinearLayout player = new LinearLayout(this);
        player.setOrientation(LinearLayout.VERTICAL);
        player.setBackgroundColor(Color.parseColor("#FFF0F5"));
        player.setPadding(dp(16), dp(8), dp(16), dp(10));
        nowTitle = new TextView(this);
        nowTitle.setText("还没点歌");
        nowTitle.setTextSize(15);
        nowTitle.setSingleLine(true);
        player.addView(nowTitle);
        nowSub = new TextView(this);
        nowSub.setText("点一首开始播放，退出应用也能后台听");
        nowSub.setTextSize(12);
        nowSub.setTextColor(Color.parseColor("#777777"));
        nowSub.setSingleLine(true);
        player.addView(nowSub);
        // Full, untruncated error/status text; long-press copies it.
        errorView = new TextView(this);
        errorView.setTextSize(12);
        errorView.setTextColor(Color.parseColor("#B71C1C"));
        errorView.setTextIsSelectable(true);
        errorView.setVisibility(View.GONE);
        errorView.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("error", errorView.getText()));
                    Toast.makeText(MainActivity.this, "错误信息已复制", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        });
        player.addView(errorView);
        seekBar = new SeekBar(this);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {}
            public void onStartTrackingTouch(SeekBar sb) { seeking = true; }
            public void onStopTrackingTouch(SeekBar sb) {
                seeking = false;
                Intent i = new Intent(MainActivity.this, PlaybackService.class)
                        .setAction(PlaybackService.ACTION_SEEK).putExtra("pos", sb.getProgress());
                startService(i);
            }
        });
        player.addView(seekBar);
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        Button prev = btn("⏮ 上一首");
        prev.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { serviceAction(PlaybackService.ACTION_PREV); }
        });
        playBtn = btn("▶ 播放");
        playBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (PlaybackService.current() == null && !shown.isEmpty()) playQueue(shown, 0);
                else serviceAction(PlaybackService.ACTION_TOGGLE);
            }
        });
        Button next = btn("下一首 ⏭");
        next.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { serviceAction(PlaybackService.ACTION_NEXT); }
        });
        favBtn = btn("♡ 收藏");
        favBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleFavorite(); }
        });
        timeView = new TextView(this);
        timeView.setTextSize(12);
        timeView.setPadding(dp(8), 0, 0, 0);
        controls.addView(prev); controls.addView(playBtn);
        controls.addView(next); controls.addView(favBtn); controls.addView(timeView);
        player.addView(controls);
        root.addView(player);

        setContentView(root);
    }

    private void serviceAction(String action) {
        startService(new Intent(this, PlaybackService.class).setAction(action));
    }

    private void playQueue(List<Song> songs, int pos) {
        if (songs.isEmpty()) return;
        PlaybackService.queue = new ArrayList<>(songs);
        Intent i = new Intent(this, PlaybackService.class)
                .setAction(PlaybackService.ACTION_PLAY_QUEUE).putExtra("index", pos);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
        recordPlay(songs.get(pos));
    }

    private void doSearch(final String query) {
        if (query == null || query.trim().isEmpty()) return;
        final String q = query.trim();
        if (Sources.looksLikeLyric(q)) {
            noteView.setText("像是一段歌词，正在按歌词找候选歌曲…");
            Executors.newSingleThreadExecutor().execute(new Runnable() {
                public void run() {
                    final List<Sources.LyricCandidate> cands = Sources.searchLyrics(q);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (cands.isEmpty()) {
                                doSearchDirect(q, "歌词源没找到候选，已按原关键词搜索。\n");
                            } else {
                                showLyricCandidates(q, cands);
                            }
                        }
                    });
                }
            });
        } else {
            doSearchDirect(q, "");
        }
    }

    private void showLyricCandidates(final String q, final List<Sources.LyricCandidate> cands) {
        final String[] labels = new String[cands.size() + 1];
        for (int i = 0; i < cands.size(); i++) labels[i] = cands.get(i).label();
        labels[cands.size()] = "都不是，按原关键词搜";
        noteView.setText("按歌词找到 " + cands.size() + " 首候选，点一首用六个免费源找可播版本。");
        new AlertDialog.Builder(this)
                .setTitle("歌词匹配到这些歌")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which >= cands.size()) {
                            doSearchDirect(q, "已按原关键词搜索。\n");
                        } else {
                            Sources.LyricCandidate c = cands.get(which);
                            String term = (c.artist + " " + c.title).trim();
                            searchBox.setText(term);
                            doSearchDirect(term, "歌词候选：" + c.label() + "\n");
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doSearchDirect(final String query, final String prefixNote) {
        noteView.setText("正在六个免费源里找…");
        Executors.newSingleThreadExecutor().execute(new Runnable() {
            public void run() {
                final Sources.Result r = Sources.search(query);
                runOnUiThread(new Runnable() {
                    public void run() {
                        shown = r.songs;
                        adapter.notifyDataSetChanged();
                        noteView.setText(prefixNote + "理解为：" + r.understood + "\n" + r.qualityNote);
                    }
                });
            }
        });
    }

    private void loadHome() {
        noteView.setText("加载热门推荐…");
        Executors.newSingleThreadExecutor().execute(new Runnable() {
            public void run() {
                List<Song> all = new ArrayList<>();
                try { all.addAll(Sources.audiusTrending()); } catch (Exception ignored) {}
                try { all.addAll(Sources.archive("Chopin piano")); } catch (Exception ignored) {}
                try { all.addAll(Sources.ccmixter("piano")); } catch (Exception ignored) {}
                final List<Song> result = all;
                runOnUiThread(new Runnable() {
                    public void run() {
                        shown = result;
                        adapter.notifyDataSetChanged();
                        noteView.setText(result.isEmpty()
                                ? "热门加载失败，检查网络后搜一首试试。"
                                : "热门推荐 · Audius 热门 + Archive 精选 + ccMixter 热门");
                    }
                });
            }
        });
    }

    // ---------- library ----------
    private List<Song> readLibrary(String name) {
        List<Song> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs().getString(name, "[]"));
            for (int i = 0; i < arr.length(); i++) out.add(Song.fromJson(arr.getJSONObject(i)));
        } catch (Exception ignored) {}
        return out;
    }

    private void writeLibrary(String name, List<Song> songs) {
        JSONArray arr = new JSONArray();
        for (Song s : songs) arr.put(s.toJson());
        prefs().edit().putString(name, arr.toString()).apply();
    }

    private void showLibrary(String name, String label) {
        shown = readLibrary(name);
        adapter.notifyDataSetChanged();
        noteView.setText(shown.isEmpty() ? label + "还是空的" : label + " · " + shown.size() + " 首");
    }

    private void recordPlay(Song s) {
        List<Song> hist = readLibrary("history");
        for (int i = hist.size() - 1; i >= 0; i--)
            if (hist.get(i).key.equals(s.key)) hist.remove(i);
        hist.add(0, s);
        while (hist.size() > 50) hist.remove(hist.size() - 1);
        writeLibrary("history", hist);
    }

    private boolean isFavorite(Song s) {
        for (Song f : readLibrary("favorites")) if (f.key.equals(s.key)) return true;
        return false;
    }

    private void toggleFavorite() {
        Song cur = PlaybackService.current();
        if (cur == null) {
            Toast.makeText(this, "先点一首歌再收藏", Toast.LENGTH_SHORT).show();
            return;
        }
        List<Song> favs = readLibrary("favorites");
        boolean removed = false;
        for (int i = favs.size() - 1; i >= 0; i--) {
            if (favs.get(i).key.equals(cur.key)) { favs.remove(i); removed = true; }
        }
        if (!removed) favs.add(0, cur);
        writeLibrary("favorites", favs);
        Toast.makeText(this, removed ? "已取消收藏" : "已收藏", Toast.LENGTH_SHORT).show();
    }

    // ---------- ticker ----------
    private final Runnable ticker = new Runnable() {
        public void run() {
            Song cur = PlaybackService.current();
            if (cur != null) {
                nowTitle.setText((PlaybackService.playing ? "♪ " : "") + cur.title);
                nowSub.setText(cur.author + " · " + cur.sourceLabel() + " · " + cur.quality);
                String err = PlaybackService.lastError;
                if (err == null || err.isEmpty()) {
                    errorView.setVisibility(View.GONE);
                } else {
                    errorView.setVisibility(View.VISIBLE);
                    if (!err.equals(errorView.getText().toString())) errorView.setText(err);
                }
                int dur = PlaybackService.durationMs();
                int pos = PlaybackService.positionMs();
                if (!seeking && dur > 0) {
                    seekBar.setMax(dur);
                    seekBar.setProgress(Math.min(pos, dur));
                }
                timeView.setText(fmt(pos / 1000) + " / " + fmt(dur / 1000));
                favBtn.setText(isFavorite(cur) ? "♥ 已收藏" : "♡ 收藏");
            }
            playBtn.setText(PlaybackService.playing ? "⏸ 暂停" : "▶ 播放");
            handler.postDelayed(this, 600);
        }
    };

    private String fmt(int sec) {
        if (sec < 0) sec = 0;
        return String.format("%d:%02d", sec / 60, sec % 60);
    }

    // ---------- adapter ----------
    private class SongAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int i) { return shown.get(i); }
        public long getItemId(int i) { return i; }
        public View getView(int i, View convert, ViewGroup parent) {
            LinearLayout row;
            TextView title, sub;
            if (convert == null) {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(16), dp(10), dp(16), dp(10));
                title = new TextView(MainActivity.this);
                title.setTextSize(15);
                title.setSingleLine(true);
                sub = new TextView(MainActivity.this);
                sub.setTextSize(12);
                sub.setTextColor(Color.parseColor("#777777"));
                sub.setSingleLine(true);
                row.addView(title);
                row.addView(sub);
                row.setTag(new TextView[]{title, sub});
            } else {
                row = (LinearLayout) convert;
            }
            TextView[] tv = (TextView[]) row.getTag();
            Song s = shown.get(i);
            Song cur = PlaybackService.current();
            boolean isCur = cur != null && cur.key.equals(s.key);
            tv[0].setText((isCur ? "♪ " : "") + s.title);
            tv[0].setTextColor(isCur ? Color.parseColor("#C2185B") : Color.BLACK);
            String tier = (s.tier == 2 ? " · 非原版" : "")
                    + (s.maybeIrrelevant ? " · 可能无关" : "");
            tv[1].setText(s.author + " · " + s.sourceLabel() + " · " + s.quality
                    + " · " + s.durationText() + tier);
            return row;
        }
    }
}
