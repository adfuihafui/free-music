package com.freemusic.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.MediaMetadata;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Foreground playback service: background play + lock-screen / notification controls. */
public class PlaybackService extends Service {
    public static final String ACTION_PLAY_QUEUE = "com.freemusic.app.PLAY_QUEUE";
    public static final String ACTION_TOGGLE = "com.freemusic.app.TOGGLE";
    public static final String ACTION_NEXT = "com.freemusic.app.NEXT";
    public static final String ACTION_PREV = "com.freemusic.app.PREV";
    public static final String ACTION_STOP = "com.freemusic.app.STOP";
    public static final String ACTION_SEEK = "com.freemusic.app.SEEK";

    // Shared state read by MainActivity (same process).
    public static volatile List<Song> queue = new ArrayList<>();
    public static volatile int index = -1;
    public static volatile boolean playing = false;
    public static volatile boolean dataSaver = false;
    public static volatile String lastError = "";
    private static PlaybackService instance;

    private MediaPlayer player;
    private MediaSession session;
    private StreamCache cache;
    private String stageErrors = "";
    private int generation = 0;
    // play chain stage: 0=stream-cache main, 1=stream-cache alt, then give up
    private int stage = 0;

    public static Song current() {
        if (index >= 0 && index < queue.size()) return queue.get(index);
        return null;
    }

    public static int positionMs() {
        try {
            if (instance != null && instance.player != null) return instance.player.getCurrentPosition();
        } catch (Exception ignored) {}
        return 0;
    }

    public static int durationMs() {
        try {
            if (instance != null && instance.player != null) return instance.player.getDuration();
        } catch (Exception ignored) {}
        Song s = current();
        return s == null ? 0 : s.durationSec * 1000;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                    "playback", "播放", NotificationManager.IMPORTANCE_LOW));
        }
        session = new MediaSession(this, "FreeMusic");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onStop() { stopAll(); }
            @Override public void onSeekTo(long pos) { seek((int) pos); }
        });
        session.setActive(true);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_PLAY_QUEUE.equals(action)) {
            index = intent.getIntExtra("index", 0);
            stage = 0;
            playCurrent();
        } else if (ACTION_TOGGLE.equals(action)) {
            if (playing) pause(); else resume();
        } else if (ACTION_NEXT.equals(action)) {
            next();
        } else if (ACTION_PREV.equals(action)) {
            prev();
        } else if (ACTION_SEEK.equals(action)) {
            seek(intent.getIntExtra("pos", 0));
        } else if (ACTION_STOP.equals(action)) {
            stopAll();
        }
        return START_STICKY;
    }

    private String urlFor(Song s) {
        if (dataSaver && s.altStreamUrl != null && !s.altStreamUrl.isEmpty()) return s.altStreamUrl;
        return s.streamUrl;
    }

    private String refererFor(Song s) {
        return "ccmixter".equals(s.source) ? "https://ccmixter.org/" : null;
    }

    /**
     * Play chain (v1.4): stream-cache the main URL, then the alt URL.
     * MediaPlayer never touches the network: v1.2 direct upstream and the
     * v1.3 localhost proxy both failed on the user's device while the app's
     * own HttpURLConnection could reach upstream. The player reads the
     * growing cache file via MediaDataSource, so large files start after
     * ~1MB buffered instead of after a full download. On final failure the
     * accumulated stage errors are shown in full; no silent queue skipping.
     */
    private void playCurrent() {
        final Song s = current();
        if (s == null) return;
        final int gen = ++generation;
        releasePlayer();
        if (stage == 0) { stageErrors = ""; lastError = ""; }
        final String main = urlFor(s);
        final String alt = (s.altStreamUrl != null && !s.altStreamUrl.isEmpty()
                && !s.altStreamUrl.equals(main)) ? s.altStreamUrl : null;
        try {
            startForegroundWith(buildNotification(s, true));
        } catch (Exception e) {
            lastError = "前台服务启动失败：" + e.getMessage();
        }
        final String target = stage == 1 && alt != null ? alt : main;
        final String stageName = stage == 1 ? "备链" : "主链";
        playing = true;
        updateState();
        new Thread(new Runnable() {
            public void run() {
                StreamCache c = null;
                try {
                    cleanupOldCache();
                    File f = new File(getCacheDir(),
                            "stream-" + gen + "-" + Math.abs(s.key.hashCode()) + ".audio");
                    c = new StreamCache(target, refererFor(s), f);
                    synchronized (PlaybackService.this) {
                        if (gen != generation) { c.close(true); return; }
                        cache = c;
                    }
                    c.start();
                    lastError = stageName + "缓冲中…";
                    boolean ready = c.awaitBuffer(1024 * 1024, 45000);
                    if (gen != generation) return;
                    if (!ready) {
                        onStageFailed(s, gen, stageName + "缓冲失败 " + c.detail());
                        return;
                    }
                    lastError = "";
                    final StreamCache fc = c;
                    new Handler(Looper.getMainLooper()).post(new Runnable() {
                        public void run() { playFromCache(s, fc, gen, stageName); }
                    });
                } catch (final Exception e) {
                    if (c != null) c.close(true);
                    onStageFailed(s, gen, stageName + "启动失败 "
                            + e.getClass().getSimpleName() + ": " + e.getMessage());
                }
            }
        }).start();
    }

    private void cleanupOldCache() {
        try {
            File[] files = getCacheDir().listFiles();
            if (files == null) return;
            for (File f : files) {
                String n = f.getName();
                if (n.startsWith("stream-") || n.startsWith("song-")) f.delete();
            }
        } catch (Exception ignored) {}
    }

    /** MediaDataSource over the growing cache file; player reads local bytes only. */
    private static class CacheDataSource extends MediaDataSource {
        private final StreamCache cache;
        CacheDataSource(StreamCache cache) { this.cache = cache; }
        @Override public int readAt(long position, byte[] buffer, int offset, int size)
                throws IOException {
            return cache.readAt(position, buffer, offset, size);
        }
        @Override public long getSize() { return cache.getSize(); }
        @Override public void close() { /* service owns cache lifecycle */ }
    }

    private void playFromCache(final Song s, final StreamCache c, final int gen,
                               final String stageName) {
        if (gen != generation) return;
        try {
            final MediaPlayer mp = new MediaPlayer();
            mp.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            mp.setDataSource(new CacheDataSource(c));
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer m) {
                    if (gen != generation) return;
                    lastError = "";
                    m.start();
                    playing = true;
                    updateState();
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer m) { if (gen == generation) next(); }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer m, int what, int extra) {
                    if (gen != generation) return true;
                    String detail = stageName + "播放失败 what=" + what + " extra=" + extra
                            + " " + c.detail();
                    onStageFailed(s, gen, detail);
                    return true;
                }
            });
            synchronized (this) {
                if (gen != generation) { mp.release(); return; }
                player = mp;
            }
            mp.prepareAsync();
        } catch (Exception e) {
            onStageFailed(s, gen, stageName + "播放失败 "
                    + e.getClass().getSimpleName() + ": " + e.getMessage() + " " + c.detail());
        }
    }

    private void onStageFailed(final Song s, final int gen, final String detail) {
        if (gen != generation) return;
        stageErrors = stageErrors.isEmpty() ? detail : stageErrors + "\n" + detail;
        boolean hasAlt = s.altStreamUrl != null && !s.altStreamUrl.isEmpty()
                && !s.altStreamUrl.equals(urlFor(s));
        if (stage == 0 && hasAlt) {
            stage = 1;
            lastError = stageErrors + "\n换备链…";
            playCurrent();
        } else {
            stage = 0;
            playing = false;
            lastError = stageErrors + "\n已停止，未自动跳歌。长按错误文字可复制。";
            releasePlayer();
            updateState();
        }
    }

    private void resume() {
        if (player != null) {
            try { player.start(); playing = true; } catch (Exception ignored) { playCurrent(); return; }
            Song s = current();
            if (s != null) startForegroundWith(buildNotification(s, true));
            updateState();
        } else if (current() != null) {
            playCurrent();
        }
    }

    private void pause() {
        if (player != null) {
            try { player.pause(); } catch (Exception ignored) {}
        }
        playing = false;
        Song s = current();
        if (s != null) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(1, buildNotification(s, false));
        }
        updateState();
    }

    private void next() {
        if (queue.isEmpty()) return;
        index = (index + 1) % queue.size();
        stage = 0;
        playCurrent();
    }

    private void prev() {
        if (queue.isEmpty()) return;
        if (positionMs() > 4000) { seek(0); return; }
        index = (index - 1 + queue.size()) % queue.size();
        stage = 0;
        playCurrent();
    }

    private void seek(int pos) {
        if (player != null) {
            try { player.seekTo(pos); } catch (Exception ignored) {}
        }
        updateState();
    }

    private void stopAll() {
        playing = false;
        releasePlayer();
        updateState();
        stopForeground(true);
        stopSelf();
    }

    private void releasePlayer() {
        if (cache != null) { cache.close(true); cache = null; }
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
    }

    private void startForegroundWith(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(1, n);
        }
    }

    private PendingIntent actionIntent(String action, int code) {
        Intent i = new Intent(this, PlaybackService.class).setAction(action);
        return PendingIntent.getService(this, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification(Song s, boolean isPlaying) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "playback")
                : new Notification.Builder(this);
        b.setContentTitle(s.title)
                .setContentText(s.author + " · " + s.quality)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(content)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(isPlaying)
                .addAction(android.R.drawable.ic_media_previous, "上一首", actionIntent(ACTION_PREV, 1))
                .addAction(isPlaying ? android.R.drawable.ic_media_pause
                                : android.R.drawable.ic_media_play,
                        isPlaying ? "暂停" : "播放", actionIntent(ACTION_TOGGLE, 2))
                .addAction(android.R.drawable.ic_media_next, "下一首", actionIntent(ACTION_NEXT, 3))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        return b.build();
    }

    private void updateState() {
        Song s = current();
        if (s != null) {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, s.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, s.author)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs())
                    .build());
        }
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        positionMs(), playing ? 1f : 0f)
                .build());
    }

    @Override
    public void onDestroy() {
        releasePlayer();
        if (session != null) { session.setActive(false); session.release(); }
        instance = null;
        playing = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
