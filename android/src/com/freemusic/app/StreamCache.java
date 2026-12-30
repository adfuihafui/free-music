package com.freemusic.app;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Streaming cache: downloads the upstream audio with HttpURLConnection
 * (manual redirect following, browser UA, Referer where needed) into a
 * cache file while the player reads the growing file through a
 * MediaDataSource (see PlaybackService.CacheDataSource).
 *
 * Why not the v1.3 localhost proxy: on the user's REDMI K80 Ultra
 * MediaPlayer still failed against http://127.0.0.1:<port>/stream even
 * though the app's own HttpURLConnection could reach upstream (the
 * download fallback got a Content-Length). The exact reason is unknown
 * (cleartext loopback, response headers, or the player's network stack),
 * so v1.4 removes the player from the network entirely: it only reads
 * bytes from this class, like a local file. Large files start playing
 * after ~1MB is buffered instead of after a full download.
 *
 * Pure java.* so the download/read logic is desktop-testable.
 */
public class StreamCache {
    public static final long CACHE_CAP = 500L * 1024 * 1024;
    private static final long WAIT_WINDOW = 2L * 1024 * 1024;
    private static final long READ_WAIT_MS = 60000;

    private final String url;
    private final String referer;
    private final File file;
    private final Object lock = new Object();
    private final Object fileLock = new Object();
    private final List<long[]> intervals = new ArrayList<>(); // [start,end) downloaded
    private RandomAccessFile raf;
    private Thread downloadThread;
    private volatile HttpURLConnection activeConn;
    private volatile boolean closed = false;
    private volatile boolean complete = false;
    private volatile boolean capped = false;
    private volatile long total = -1;          // upstream length, -1 unknown
    private volatile long contiguous = 0;      // bytes available from offset 0
    private volatile long downloaded = 0;      // sequential bytes written
    private volatile int upstreamCode = 0;
    private volatile String upstreamHost = "";
    private volatile String error = "";        // fatal download error detail
    private volatile String lastRangeError = "";

    public StreamCache(String url, String referer, File file) {
        this.url = url;
        this.referer = referer;
        this.file = file;
    }

    public void start() throws IOException {
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        if (file.exists()) file.delete();
        raf = new RandomAccessFile(file, "rw");
        downloadThread = new Thread(new Runnable() {
            public void run() { download(); }
        });
        downloadThread.setDaemon(true);
        downloadThread.start();
    }

    // ---------- downloader ----------
    private void download() {
        HttpURLConnection c = null;
        try {
            c = openUpstream(url, referer, null);
            activeConn = c;
            upstreamCode = c.getResponseCode();
            upstreamHost = c.getURL().getHost();
            if (upstreamCode < 200 || upstreamCode >= 300) {
                throw new IOException("upstream HTTP " + upstreamCode + " " + upstreamHost);
            }
            long len = c.getContentLengthLong();
            if (len > 0) {
                total = len;
                synchronized (fileLock) { raf.setLength(Math.min(len, CACHE_CAP)); }
            }
            long limit = len > 0 ? Math.min(len, CACHE_CAP) : CACHE_CAP;
            if (len > CACHE_CAP) capped = true;
            InputStream in = c.getInputStream();
            byte[] buf = new byte[65536];
            long pos = 0;
            int n;
            while (!closed && pos < limit && (n = in.read(buf, 0,
                    (int) Math.min(buf.length, limit - pos))) > 0) {
                synchronized (fileLock) {
                    raf.seek(pos);
                    raf.write(buf, 0, n);
                }
                pos += n;
                synchronized (lock) {
                    downloaded = pos;
                    addIntervalLocked(0, pos);
                    lock.notifyAll();
                }
            }
            synchronized (lock) {
                if (!closed) {
                    if (total < 0) { total = pos; complete = true; }
                    else if (pos >= Math.min(total, CACHE_CAP)) complete = true;
                    else error = "连接提前结束 已下载" + mb(pos) + "/" + mb(total);
                }
                lock.notifyAll();
            }
        } catch (Exception e) {
            synchronized (lock) {
                if (!closed && error.isEmpty()) {
                    error = e.getClass().getSimpleName() + ": " + e.getMessage()
                            + " 已下载" + mb(downloaded)
                            + (total > 0 ? "/" + mb(total) : "")
                            + (upstreamCode > 0 ? " HTTP " + upstreamCode : "")
                            + (upstreamHost.isEmpty() ? "" : " " + upstreamHost);
                }
                lock.notifyAll();
            }
        } finally {
            if (c != null) c.disconnect();
            activeConn = null;
        }
    }

    // ---------- player-side reads (MediaDataSource contract) ----------
    /**
     * Reads up to size bytes at position, waiting for the download when the
     * position is just ahead of the buffered region, or Range-fetching the
     * chunk when it is far ahead (seek / container tail metadata).
     * Returns bytes read, or -1 at end of stream.
     */
    public int readAt(long position, byte[] buffer, int offset, int size) throws IOException {
        if (size <= 0) return 0;
        long deadline = System.currentTimeMillis() + READ_WAIT_MS;
        while (true) {
            if (closed) throw new IOException("缓存已关闭");
            long avail;
            synchronized (lock) {
                if (total > 0 && position >= total) return -1;
                avail = availableLocked(position);
                if (avail > 0) {
                    int toRead = (int) Math.min(size, avail);
                    synchronized (fileLock) {
                        raf.seek(position);
                        raf.readFully(buffer, offset, toRead);
                    }
                    return toRead;
                }
                if (complete) return -1;
                if (!error.isEmpty()) throw new IOException("下载失败 " + error);
                boolean nearBuffer = position - contiguous <= WAIT_WINDOW && !capped;
                if (nearBuffer) {
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) {
                        throw new IOException("等待缓冲超时 " + detail());
                    }
                    try { lock.wait(Math.min(remain, 1000)); }
                    catch (InterruptedException e) { throw new IOException("读取被中断"); }
                    continue;
                }
            }
            // Far ahead of the buffered region (or cache capped): fetch this
            // chunk with a Range request instead of waiting for the whole file.
            rangeFetch(position, Math.max(size, 512 * 1024));
        }
    }

    public long getSize() {
        return total > 0 ? total : -1;
    }

    private void rangeFetch(long position, int want) throws IOException {
        int chunk = (int) Math.min(want, 2 * 1024 * 1024);
        long end = position + chunk - 1;
        HttpURLConnection c = null;
        try {
            c = openUpstream(url, referer, "bytes=" + position + "-" + end);
            int code = c.getResponseCode();
            if (code != 206 && code != 200) {
                throw new IOException("Range 请求 HTTP " + code + " " + c.getURL().getHost());
            }
            InputStream in = c.getInputStream();
            if (code == 200) skipFully(in, position); // upstream ignored Range
            byte[] buf = new byte[65536];
            long pos = position;
            int n;
            while (pos <= end && (n = in.read(buf, 0,
                    (int) Math.min(buf.length, end - pos + 1))) > 0) {
                synchronized (fileLock) {
                    if (pos + n > raf.length()) raf.setLength(pos + n);
                    raf.seek(pos);
                    raf.write(buf, 0, n);
                }
                pos += n;
                synchronized (lock) {
                    addIntervalLocked(position, pos);
                    lock.notifyAll();
                }
            }
            if (pos == position) throw new IOException("Range 请求无数据 @" + position);
        } catch (IOException e) {
            lastRangeError = e.getMessage();
            throw e;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static void skipFully(InputStream in, long count) throws IOException {
        long skipped = 0;
        byte[] buf = new byte[65536];
        while (skipped < count) {
            long s = in.skip(count - skipped);
            if (s > 0) { skipped += s; continue; }
            int n = in.read(buf, 0, (int) Math.min(buf.length, count - skipped));
            if (n < 0) break;
            skipped += n;
        }
        if (skipped < count) throw new IOException("Range 跳读失败 " + skipped + "/" + count);
    }

    // ---------- intervals ----------
    private void addIntervalLocked(long start, long end) {
        if (end <= start) return;
        intervals.add(new long[]{start, end});
        // merge (list stays small: sequential prefix + a few range chunks)
        intervals.sort(new java.util.Comparator<long[]>() {
            public int compare(long[] a, long[] b) { return Long.compare(a[0], b[0]); }
        });
        List<long[]> merged = new ArrayList<>();
        for (long[] iv : intervals) {
            if (!merged.isEmpty() && iv[0] <= merged.get(merged.size() - 1)[1]) {
                long[] last = merged.get(merged.size() - 1);
                last[1] = Math.max(last[1], iv[1]);
            } else {
                merged.add(new long[]{iv[0], iv[1]});
            }
        }
        intervals.clear();
        intervals.addAll(merged);
        contiguous = (!intervals.isEmpty() && intervals.get(0)[0] == 0)
                ? intervals.get(0)[1] : 0;
    }

    private long availableLocked(long position) {
        for (long[] iv : intervals) {
            if (position >= iv[0] && position < iv[1]) return iv[1] - position;
        }
        return 0;
    }

    // ---------- status ----------
    /** Waits until at least minBytes are buffered from 0, download ends, or timeout. */
    public boolean awaitBuffer(long minBytes, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (contiguous < minBytes && !complete && error.isEmpty() && !closed) {
                if (total > 0 && contiguous >= total) break;
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) break;
                try { lock.wait(Math.min(remain, 500)); }
                catch (InterruptedException e) { break; }
            }
            return contiguous >= Math.min(minBytes, total > 0 ? total : minBytes)
                    || (complete && contiguous > 0);
        }
    }

    public long bufferedBytes() { return contiguous; }
    public long totalBytes() { return total; }
    public boolean isComplete() { return complete; }
    public String error() { return error; }

    public String detail() {
        StringBuilder sb = new StringBuilder();
        sb.append("已缓冲").append(mb(contiguous));
        if (total > 0) sb.append("/").append(mb(total));
        if (upstreamCode > 0) sb.append(" HTTP ").append(upstreamCode);
        if (!upstreamHost.isEmpty()) sb.append(' ').append(upstreamHost);
        if (!error.isEmpty()) sb.append(" 错误:").append(error);
        if (!lastRangeError.isEmpty()) sb.append(" Range错误:").append(lastRangeError);
        return sb.toString();
    }

    static String mb(long bytes) {
        if (bytes < 1024 * 1024) return (bytes / 1024) + "KB";
        return String.format(java.util.Locale.ROOT, "%.1fMB", bytes / 1048576.0);
    }

    public void close(boolean deleteFile) {
        closed = true;
        HttpURLConnection c = activeConn;
        if (c != null) c.disconnect();
        synchronized (lock) { lock.notifyAll(); }
        if (downloadThread != null) downloadThread.interrupt();
        synchronized (fileLock) {
            try { if (raf != null) raf.close(); } catch (Exception ignored) {}
        }
        if (deleteFile) {
            try { file.delete(); } catch (Exception ignored) {}
        }
    }

    /** Opens upstream following redirects manually (incl. https->http). */
    public static HttpURLConnection openUpstream(String url, String referer, String range)
            throws IOException {
        String current = url;
        for (int hop = 0; hop < 8; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) "
                            + "Chrome/120.0 Mobile Safari/537.36 mian-fei-ting-ge/1.4");
            c.setRequestProperty("Accept", "*/*");
            if (referer != null) c.setRequestProperty("Referer", referer);
            if (range != null) c.setRequestProperty("Range", range);
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || loc.isEmpty()) throw new IOException("redirect without Location");
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            return c;
        }
        throw new IOException("too many redirects");
    }
}
