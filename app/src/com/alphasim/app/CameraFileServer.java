package com.alphasim.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * High-speed, strictly read-only HTTP photo & video file server for Sony A7II (Android 2.3.7 / API 10).
 * - Exposes ONLY photos & videos (.JPG, .JPEG, .ARW, .MP4, .MTS, .MOV, .M4V) inside approved SD media folders.
 * - Never exposes LUT/XMP/config/hidden files and rejects POST/PUT/DELETE/PATCH with 405 Method Not Allowed.
 * - Uses fixed background worker pool, reusable 32 KB buffers, TCP_NODELAY, zero-decode EXIF thumbnails,
 *   an in-memory 64-entry LRU thumbnail cache with ETag/304, a 3s media list cache, and paginated web UI.
 */
public class CameraFileServer {
    public interface PauseCheck {
        boolean isBusy();
    }

    public interface TransferListener {
        void onTransferStateChanged(boolean activeStream, boolean pausedShooting, boolean pausedBattery);
    }

    public static class LiveFrame {
        public final long seq;
        public final byte[] jpeg;
        public final int offset;
        public final int length;

        public LiveFrame(long seq, byte[] jpeg) {
            this.seq = seq;
            this.jpeg = jpeg;
            this.offset = 0;
            this.length = jpeg != null ? jpeg.length : 0;
        }

        public LiveFrame(long seq, byte[] buf, int offset, int length) {
            this.seq = seq;
            this.jpeg = buf;
            this.offset = offset;
            this.length = length;
        }
    }

    public interface LiveViewProvider {
        byte[] getLatestFrame();

        LiveFrame waitForFrame(long afterSeq, long timeoutMs);

        LiveFrame copyNextFrame(long afterSeq, long timeoutMs, byte[] reusableDst);

        void touch();

        void setFastMode(boolean fast);

        String buildStatusJson();

        boolean isPaused();

        void stop();
    }

    public interface RemoteControlListener {
        boolean onRemoteShoot();

        String onRemoteTouchFocus(float nx, float ny);

        String onRemoteTrackFocus(float nx, float ny, boolean start);

        String onRemoteToggleRecord();

        int getRecordingSeconds();

        boolean onRemoteCancelFocus();
    }

    public static class FeedEntry {
        public final long seq;
        public final String relPath;
        public final String name;
        public final long size;
        public final long modified;
        public final String kind;
        public final boolean isDev;

        FeedEntry(long seq, String relPath, String name, long size, long modified, String kind, boolean isDev) {
            this.seq = seq;
            this.relPath = relPath;
            this.name = name;
            this.size = size;
            this.modified = modified;
            this.kind = kind;
            this.isDev = isDev;
        }
    }

    public static class MediaEntry {
        public final String relPath;
        public final String name;
        public final long size;
        public final long modified;
        public final String kind; // "photo", "raw", "video"

        MediaEntry(String relPath, String name, long size, long modified, String kind) {
            this.relPath = relPath;
            this.name = name;
            this.size = size;
            this.modified = modified;
            this.kind = kind;
        }
    }

    private static final String[] MEDIA_ROOTS = {
            "DCIM",
            "ALPHASIM/DEV",
            "PRIVATE/M4ROOT/CLIP",
            "MP_ROOT",
            "PRIVATE/AVCHD/BDMV/STREAM"
    };

    private static final int MAX_WORKERS = 5;
    private static final int MAX_QUEUED = 32;
    private static final int SOCKET_TIMEOUT_MS = 15000;
    private static final int STREAM_BUF_SIZE = 32768;
    private static final int MAX_FILES = 600;
    private static final int MAX_THUMB_CACHE = 64;
    private static final int EXIF_READ_LIMIT = 65536;
    private static final int THUMB_TARGET_PX = 240;
    private static final long LIST_CACHE_MS = 1500L;
    private static final int MAX_FEED_ENTRIES = 64;
    private static final long SHOOT_COOLDOWN_MS = 1500L;
    private static final int BATTERY_GUARD_MIN_PCT = 15;
    private static final int MAX_CONCURRENT_FILE_STREAMS = 1;
    private static final long STREAM_SLOT_WAIT_MS = 1200L;

    private final File cardRoot;
    private final File customFramesDir;
    private final int preferredPort;
    private final PauseCheck pauseCheck;
    private final Object thumbLock = new Object();
    private final Object cacheLock = new Object();
    private final Object listLock = new Object();
    private final Object queueLock = new Object();
    private final Object feedLock = new Object();
    private final Object streamSlotLock = new Object();
    private final Object stateNotifyLock = new Object();
    private final ArrayDeque<Socket> socketQueue = new ArrayDeque<Socket>(MAX_QUEUED);
    private final ArrayDeque<FeedEntry> feedRing = new ArrayDeque<FeedEntry>(MAX_FEED_ENTRIES);

    private final LinkedHashMap<String, byte[]> thumbCache = new LinkedHashMap<String, byte[]>(MAX_THUMB_CACHE, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            return size() > MAX_THUMB_CACHE;
        }
    };

    private volatile String cardRootCanon = "";
    private volatile String[] canonicalRoots = new String[0];
    private volatile byte[] cachedListJson;
    private volatile long cachedListAt;
    private volatile ServerSocket serverSocket;
    private volatile Thread acceptThread;
    private volatile Thread[] workers;
    private volatile boolean running;
    private volatile int boundPort;
    private volatile int lastMediaCount;
    private volatile String activeFrameId = "none";
    private volatile boolean autoSyncEnabled = true;
    private volatile boolean batteryGuardEnabled = false;
    private volatile int batteryPct = -1;
    private volatile long lastBusyUptimeMs = 0L;
    private volatile TransferListener transferListener;
    private volatile LiveViewProvider liveViewProvider;
    private volatile RemoteControlListener remoteControlListener;
    private volatile int liveStreamGen = 0;
    private volatile int activeLiveStreams = 0;
    private int activeFileStreams = 0;

    public void setLiveViewProvider(LiveViewProvider provider) {
        this.liveViewProvider = provider;
    }

    public void setRemoteControlListener(RemoteControlListener listener) {
        this.remoteControlListener = listener;
    }
    private long feedSeq = 0L;
    private boolean lastNotifiedActive = false;
    private boolean lastNotifiedBusy = false;
    private boolean lastNotifiedBatt = false;

    public void setAutoSyncEnabled(boolean enabled) {
        this.autoSyncEnabled = enabled;
        emitTransferState();
    }

    public boolean isAutoSyncEnabled() {
        return autoSyncEnabled;
    }

    public void setBatteryGuardEnabled(boolean enabled) {
        this.batteryGuardEnabled = enabled;
        emitTransferState();
    }

    public boolean isBatteryGuardEnabled() {
        return batteryGuardEnabled;
    }

    public void setBatteryPct(int pct) {
        this.batteryPct = pct;
        emitTransferState();
    }

    public void setTransferListener(TransferListener l) {
        this.transferListener = l;
        if (l != null) {
            boolean active;
            synchronized (streamSlotLock) {
                active = activeFileStreams > 0;
            }
            boolean busy = isCameraCoolingOrBusy();
            boolean batt = isBatteryGuardPaused();
            synchronized (stateNotifyLock) {
                lastNotifiedActive = active;
                lastNotifiedBusy = busy;
                lastNotifiedBatt = batt;
            }
            l.onTransferStateChanged(active, busy, batt);
        }
    }

    public boolean isBatteryGuardPaused() {
        return batteryGuardEnabled && batteryPct > 0 && batteryPct < BATTERY_GUARD_MIN_PCT;
    }

    private boolean isCameraCoolingOrBusy() {
        long now = android.os.SystemClock.uptimeMillis();
        if (pauseCheck != null && pauseCheck.isBusy()) {
            lastBusyUptimeMs = now;
            return true;
        }
        long last = lastBusyUptimeMs;
        return last > 0L && (now - last) < SHOOT_COOLDOWN_MS;
    }

    private void emitTransferState() {
        TransferListener l = transferListener;
        if (l == null) return;
        boolean active;
        synchronized (streamSlotLock) {
            active = activeFileStreams > 0;
        }
        boolean busy = isCameraCoolingOrBusy();
        boolean batt = isBatteryGuardPaused();
        boolean changed;
        synchronized (stateNotifyLock) {
            changed = (active != lastNotifiedActive) || (busy != lastNotifiedBusy) || (batt != lastNotifiedBatt);
            if (changed) {
                lastNotifiedActive = active;
                lastNotifiedBusy = busy;
                lastNotifiedBatt = batt;
            }
        }
        if (changed) {
            l.onTransferStateChanged(active, busy, batt);
        }
    }

    public boolean notifyNewJpeg(File file, boolean isDev) {
        if (!existsFile(file)) return false;
        String name = file.getName();
        if (!"photo".equals(mediaKind(name))) return false;
        long sz = file.length();
        if (sz <= 0L) return false;
        String rootCanon = cardRootCanon;
        if (rootCanon == null || rootCanon.length() == 0) {
            rootCanon = buildCardRootCanon();
            cardRootCanon = rootCanon;
        }
        String relPath;
        try {
            String canon = file.getCanonicalPath();
            if (rootCanon.length() == 0 || !canon.startsWith(rootCanon)) return false;
            relPath = canon.substring(rootCanon.length()).replace('\\', '/');
        } catch (IOException e) {
            return false;
        }
        if (resolveAllowedMedia(relPath) == null) return false;
        long mod = file.lastModified();
        synchronized (feedLock) {
            FeedEntry tail = feedRing.peekLast();
            if (tail != null && tail.relPath.equals(relPath) && tail.size == sz) {
                return false;
            }
            long seq = ++feedSeq;
            feedRing.addLast(new FeedEntry(seq, relPath, name, sz, mod, "photo", isDev));
            while (feedRing.size() > MAX_FEED_ENTRIES) {
                feedRing.pollFirst();
            }
        }
        invalidateMediaCache();
        return true;
    }

    private String buildCardRootCanon() {
        try {
            String canon = cardRoot.getCanonicalPath();
            if (!canon.endsWith(File.separator)) canon += File.separator;
            return canon;
        } catch (IOException e) {
            return "";
        }
    }

    public void setActiveFrame(String frameId) {
        if (frameId != null && frameId.startsWith("custom:")) {
            String fname = frameId.substring(7);
            if (isValidFrameName(fname)) {
                this.activeFrameId = "custom:" + fname;
                return;
            }
        }
        this.activeFrameId = "none";
    }

    public String getActiveFrame() {
        return activeFrameId;
    }

    private static boolean isValidFrameName(String fileName) {
        if (fileName == null || fileName.length() == 0) return false;
        if (fileName.indexOf('\0') >= 0 || fileName.indexOf("..") >= 0
                || fileName.indexOf('/') >= 0 || fileName.indexOf('\\') >= 0) return false;
        return !fileName.startsWith(".") && fileName.toUpperCase().endsWith(".PNG");
    }

    private File resolveAllowedFrame(String fileName) {
        if (customFramesDir == null || !isValidFrameName(fileName)) return null;
        File candidate = new File(customFramesDir, fileName);
        if (!existsFile(candidate)) return null;
        try {
            String dirCanon = customFramesDir.getCanonicalPath();
            if (!dirCanon.endsWith(File.separator)) dirCanon += File.separator;
            String fileCanon = candidate.getCanonicalPath();
            if (fileCanon.startsWith(dirCanon)) return candidate;
        } catch (IOException ignored) {
        }
        return null;
    }

    private String buildConfigJson() {
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"frame\":\"");
        appendJsonEscaped(sb, activeFrameId);
        sb.append("\",\"autoSync\":").append(autoSyncEnabled);
        sb.append(",\"batteryGuard\":").append(batteryGuardEnabled);
        sb.append(",\"syncType\":\"jpg\"}");
        return sb.toString();
    }

    private String buildFeedJson(boolean initOnly, long sinceSeq) {
        boolean busy = isCameraCoolingOrBusy();
        boolean battPaused = isBatteryGuardPaused();
        boolean syncOn = autoSyncEnabled;
        String state = !syncOn ? "off" : busy ? "paused_shooting" : battPaused ? "paused_battery" : "idle";
        int active;
        synchronized (streamSlotLock) {
            active = activeFileStreams;
        }
        StringBuilder sb = new StringBuilder(256);
        long curSeq;
        List<FeedEntry> matched = null;
        synchronized (feedLock) {
            curSeq = feedSeq;
            if (!initOnly && syncOn && !feedRing.isEmpty()) {
                matched = new ArrayList<FeedEntry>(feedRing.size());
                for (FeedEntry e : feedRing) {
                    if (e.seq > sinceSeq) matched.add(e);
                }
            }
        }
        sb.append("{\"seq\":").append(curSeq);
        sb.append(",\"autoSync\":").append(syncOn);
        sb.append(",\"syncType\":\"jpg\"");
        sb.append(",\"state\":\"").append(state).append('"');
        sb.append(",\"busy\":").append(busy);
        sb.append(",\"battery\":").append(batteryPct);
        sb.append(",\"batteryGuard\":").append(batteryGuardEnabled);
        sb.append(",\"activeTransfers\":").append(active);
        sb.append(",\"items\":[");
        if (matched != null) {
            for (int i = 0; i < matched.size(); i++) {
                FeedEntry e = matched.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"seq\":").append(e.seq);
                sb.append(",\"p\":\"");
                appendJsonEscaped(sb, e.relPath);
                sb.append("\",\"n\":\"");
                appendJsonEscaped(sb, e.name);
                sb.append("\",\"s\":").append(e.size);
                sb.append(",\"t\":").append(e.modified);
                sb.append(",\"k\":\"").append(e.kind).append('"');
                sb.append(",\"dev\":").append(e.isDev).append('}');
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    public CameraFileServer(File cardRoot, int preferredPort, PauseCheck pauseCheck) {
        this(cardRoot, new File(new File(cardRoot, "ALPHASIM"), "FRAMES"), preferredPort, pauseCheck);
    }

    public CameraFileServer(File cardRoot, File customFramesDir, int preferredPort, PauseCheck pauseCheck) {
        this.cardRoot = cardRoot;
        this.customFramesDir = customFramesDir;
        this.preferredPort = preferredPort;
        this.pauseCheck = pauseCheck;
    }

    public synchronized void start() throws IOException {
        if (running) return;
        ServerSocket ss = null;
        int[] candidates = {preferredPort, preferredPort + 1};
        IOException lastErr = null;
        for (int p : candidates) {
            try {
                ServerSocket candidate = new ServerSocket();
                candidate.setReuseAddress(true);
                candidate.bind(new InetSocketAddress("0.0.0.0", p), 16);
                ss = candidate;
                boundPort = p;
                break;
            } catch (IOException e) {
                lastErr = e;
            }
        }
        if (ss == null) {
            throw lastErr != null ? lastErr : new IOException("Could not bind HTTP port");
        }
        cardRootCanon = buildCardRootCanon();
        canonicalRoots = buildCanonicalRoots();
        lastBusyUptimeMs = 0L;
        serverSocket = ss;
        running = true;

        Thread[] pool = new Thread[MAX_WORKERS];
        for (int i = 0; i < MAX_WORKERS; i++) {
            final int workerIdx = i;
            Thread w = new Thread(new Runnable() {
                public void run() {
                    setControlPriority();
                    byte[] reusableBuf = new byte[STREAM_BUF_SIZE];
                    while (running) {
                        Socket client = null;
                        synchronized (queueLock) {
                            while (running && socketQueue.isEmpty()) {
                                try {
                                    queueLock.wait();
                                } catch (InterruptedException ignored) {
                                }
                            }
                            if (!running) break;
                            client = socketQueue.pollFirst();
                        }
                        if (client == null) continue;
                        try {
                            client.setTcpNoDelay(true);
                            client.setSoTimeout(SOCKET_TIMEOUT_MS);
                            handleClient(client, reusableBuf);
                        } catch (Throwable ignored) {
                        } finally {
                            closeQuiet(client);
                        }
                    }
                }
            }, "srv-worker-" + workerIdx);
            w.setDaemon(true);
            w.setPriority(Thread.NORM_PRIORITY);
            w.start();
            pool[i] = w;
        }
        workers = pool;

        final ServerSocket activeSocket = ss;
        acceptThread = new Thread(new Runnable() {
            public void run() {
                setControlPriority();
                while (running) {
                    try {
                        Socket client = activeSocket.accept();
                        if (!running) {
                            closeQuiet(client);
                            break;
                        }
                        boolean accepted;
                        synchronized (queueLock) {
                            if (socketQueue.size() < MAX_QUEUED) {
                                socketQueue.addLast(client);
                                queueLock.notify();
                                accepted = true;
                            } else {
                                accepted = false;
                            }
                        }
                        if (!accepted) {
                            sendBusyAndClose(client);
                        }
                    } catch (IOException e) {
                        if (!running) break;
                    }
                }
            }
        }, "file-server-accept");
        acceptThread.setDaemon(true);
        acceptThread.setPriority(Thread.NORM_PRIORITY);
        acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        liveStreamGen++;
        LiveViewProvider lvp = liveViewProvider;
        if (lvp != null) {
            try { lvp.stop(); } catch (Throwable ignored) {}
        }
        ServerSocket ss = serverSocket;
        serverSocket = null;
        boundPort = 0;
        if (ss != null) {
            try { ss.close(); } catch (IOException ignored) {}
        }
        synchronized (queueLock) {
            while (!socketQueue.isEmpty()) {
                closeQuiet(socketQueue.pollFirst());
            }
            queueLock.notifyAll();
        }
        synchronized (streamSlotLock) {
            activeFileStreams = 0;
            streamSlotLock.notifyAll();
        }
        synchronized (feedLock) {
            feedRing.clear();
        }
        workers = null;
        acceptThread = null;
        invalidateMediaCache();
        synchronized (cacheLock) {
            thumbCache.clear();
        }
        emitTransferState();
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return boundPort > 0 ? boundPort : preferredPort;
    }

    public int getLastMediaCount() {
        return lastMediaCount;
    }

    public void invalidateMediaCache() {
        synchronized (listLock) {
            cachedListJson = null;
            cachedListAt = 0L;
        }
    }

    private String[] buildCanonicalRoots() {
        List<String> list = new ArrayList<String>(MEDIA_ROOTS.length);
        for (String rootRel : MEDIA_ROOTS) {
            try {
                File dir = new File(cardRoot, rootRel);
                String canon = dir.getCanonicalPath();
                if (!canon.endsWith(File.separator)) canon += File.separator;
                list.add(canon);
            } catch (IOException ignored) {
            }
        }
        return list.toArray(new String[list.size()]);
    }

    public List<MediaEntry> listMediaFiles() {
        List<MediaEntry> out = new ArrayList<MediaEntry>();
        for (String relRoot : MEDIA_ROOTS) {
            File dir = new File(cardRoot, relRoot);
            if (!dir.exists() || !dir.isDirectory()) continue;
            scanDir(dir, relRoot, out, 0);
            if (out.size() >= MAX_FILES) break;
        }
        Collections.sort(out, new Comparator<MediaEntry>() {
            public int compare(MediaEntry a, MediaEntry b) {
                if (a.modified != b.modified) return a.modified > b.modified ? -1 : 1;
                return b.name.compareToIgnoreCase(a.name);
            }
        });
        lastMediaCount = out.size();
        return out;
    }

    private byte[] getListJsonBytes(boolean forceFresh) {
        long now = System.currentTimeMillis();
        synchronized (listLock) {
            if (!forceFresh && cachedListJson != null && (now - cachedListAt) < LIST_CACHE_MS) {
                return cachedListJson;
            }
        }
        byte[] json;
        try {
            json = buildListJson(listMediaFiles()).getBytes("UTF-8");
        } catch (Exception e) {
            json = new byte[]{'[', ']'};
        }
        synchronized (listLock) {
            cachedListJson = json;
            cachedListAt = System.currentTimeMillis();
        }
        return json;
    }

    private void scanDir(File dir, String relPrefix, List<MediaEntry> out, int depth) {
        if (depth > 4 || out.size() >= MAX_FILES) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (out.size() >= MAX_FILES) return;
            String name = f.getName();
            if (name == null || name.length() == 0 || name.startsWith(".") || name.indexOf("..") >= 0) continue;
            String rel = relPrefix + "/" + name;
            if (f.isDirectory()) {
                scanDir(f, rel, out, depth + 1);
                continue;
            }
            String kind = mediaKind(name);
            if (kind == null) continue;
            if (!f.exists()) continue;
            out.add(new MediaEntry(rel, name, f.length(), f.lastModified(), kind));
        }
    }

    private void handleClient(Socket socket, byte[] streamBuf) throws IOException {
        InputStream rawIn = new BufferedInputStream(socket.getInputStream(), 4096);
        OutputStream out = new BufferedOutputStream(socket.getOutputStream(), STREAM_BUF_SIZE);
        String requestLine = readLineAscii(rawIn);
        if (requestLine == null || requestLine.length() == 0) return;

        String[] parts = requestLine.split(" ");
        if (parts.length < 2) {
            sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "Bad request");
            return;
        }
        String method = parts[0].toUpperCase();
        String fullTarget = parts[1];

        String rangeHeader = null;
        String ifNoneMatch = null;
        String line;
        int headerCount = 0;
        while ((line = readLineAscii(rawIn)) != null && line.length() > 0 && headerCount < 64) {
            headerCount++;
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim().toLowerCase();
                if ("range".equals(k)) rangeHeader = line.substring(colon + 1).trim();
                else if ("if-none-match".equals(k)) ifNoneMatch = line.substring(colon + 1).trim();
            }
        }

        boolean isHead = "HEAD".equals(method);
        if (!"GET".equals(method) && !isHead) {
            writeHeaders(out, 405, "Method Not Allowed", "text/plain; charset=utf-8", 22, "Allow: GET, HEAD\r\n");
            if (!isHead) out.write("Read-only media server".getBytes("UTF-8"));
            out.flush();
            return;
        }

        String path = fullTarget;
        String query = "";
        int q = fullTarget.indexOf('?');
        if (q >= 0) {
            path = fullTarget.substring(0, q);
            query = fullTarget.substring(q + 1);
        }

        if ("/".equals(path) || "/index.html".equals(path)) {
            writeHeaders(out, 200, "OK", "text/html; charset=utf-8", INDEX_HTML_BYTES.length, "Cache-Control: no-cache\r\n");
            if (!isHead) out.write(INDEX_HTML_BYTES);
            out.flush();
        } else if ("/live".equals(path) || "/live.html".equals(path)) {
            writeHeaders(out, 200, "OK", "text/html; charset=utf-8", LIVE_HTML_BYTES.length, "Cache-Control: no-cache\r\n");
            if (!isHead) out.write(LIVE_HTML_BYTES);
            out.flush();
        } else if ("/api/gallery/list".equals(path) || "/api/list".equals(path)) {
            boolean fresh = "1".equals(queryParam(query, "fresh"));
            byte[] json = getListJsonBytes(fresh);
            writeHeaders(out, 200, "OK", "application/json; charset=utf-8", json.length, "Cache-Control: no-cache\r\n");
            if (!isHead) out.write(json);
            out.flush();
        } else if ("/api/gallery/config".equals(path) || "/api/config".equals(path)) {
            byte[] json = buildConfigJson().getBytes("UTF-8");
            writeHeaders(out, 200, "OK", "application/json; charset=utf-8", json.length, "Cache-Control: no-cache\r\n");
            if (!isHead) out.write(json);
            out.flush();
        } else if ("/api/sync/feed".equals(path) || "/api/feed".equals(path)) {
            boolean initOnly = "1".equals(queryParam(query, "init"));
            long sinceSeq = 0L;
            String sinceStr = queryParam(query, "since");
            if (sinceStr != null && sinceStr.length() > 0) {
                try {
                    sinceSeq = Long.parseLong(sinceStr);
                } catch (NumberFormatException ignored) {
                    sinceSeq = 0L;
                }
            }
            byte[] json = buildFeedJson(initOnly, sinceSeq).getBytes("UTF-8");
            writeHeaders(out, 200, "OK", "application/json; charset=utf-8", json.length, "Cache-Control: no-cache\r\n");
            if (!isHead) out.write(json);
            out.flush();
        } else if ("/api/live/status".equals(path)) {
            LiveViewProvider lvp = liveViewProvider;
            String stJson = lvp != null ? lvp.buildStatusJson() : "{\"active\":false,\"paused\":false,\"engine\":\"off\",\"fps\":0,\"frames\":0,\"w\":0,\"h\":0,\"error\":\"\"}";
            byte[] json = stJson.getBytes("UTF-8");
            writeHeaders(out, 200, "OK", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
            if (!isHead) out.write(json);
            out.flush();
        } else if ("/api/camera/shoot".equals(path) || "/api/shoot".equals(path)) {
            RemoteControlListener rcl = remoteControlListener;
            if (rcl == null) {
                byte[] json = "{\"ok\":false,\"reason\":\"unavailable\"}".getBytes("UTF-8");
                writeHeaders(out, 503, "Service Unavailable", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
                if (!isHead) out.write(json);
                out.flush();
                return;
            }
            boolean ok = rcl.onRemoteShoot();
            byte[] json = (ok ? "{\"ok\":true}" : "{\"ok\":false,\"reason\":\"busy\"}").getBytes("UTF-8");
            writeHeaders(out, 200, "OK", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
            if (!isHead) out.write(json);
            out.flush();
        } else if ("/api/camera/focus".equals(path) || "/api/focus".equals(path)) {
            RemoteControlListener rcl = remoteControlListener;
            if (rcl == null) {
                byte[] json = "{\"ok\":false,\"locked\":false,\"reason\":\"unavailable\"}".getBytes("UTF-8");
                writeHeaders(out, 503, "Service Unavailable", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
                if (!isHead) out.write(json);
                out.flush();
                return;
            }
            float nx = 0.5f;
            float ny = 0.5f;
            try {
                String xs = queryParam(query, "x");
                String ys = queryParam(query, "y");
                if (xs != null && xs.length() > 0) nx = Float.parseFloat(xs);
                if (ys != null && ys.length() > 0) ny = Float.parseFloat(ys);
                if (Float.isNaN(nx) || Float.isInfinite(nx) || Float.isNaN(ny) || Float.isInfinite(ny)) {
                    throw new NumberFormatException("bad coords");
                }
            } catch (NumberFormatException e) {
                byte[] json = "{\"ok\":false,\"locked\":false,\"reason\":\"bad_coords\"}".getBytes("UTF-8");
                writeHeaders(out, 400, "Bad Request", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
                if (!isHead) out.write(json);
                out.flush();
                return;
            }
            String resJson = rcl.onRemoteTouchFocus(nx, ny);
            if (resJson == null || resJson.length() == 0) resJson = "{\"ok\":false,\"locked\":false,\"reason\":\"error\"}";
            byte[] json = resJson.getBytes("UTF-8");
            writeHeaders(out, 200, "OK", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
            if (!isHead) out.write(json);
            out.flush();
        } else if ("/api/camera/track".equals(path) || "/api/track".equals(path)) {
            RemoteControlListener rcl = remoteControlListener;
            if (rcl == null) {
                byte[] json = "{\"ok\":false,\"reason\":\"unavailable\"}".getBytes("UTF-8");
                writeHeaders(out, 503, "Service Unavailable", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
                if (!isHead) out.write(json);
                out.flush();
                return;
            }
            float nx = 0.5f;
            float ny = 0.5f;
            boolean start = "1".equals(queryParam(query, "start"));
            try {
                String xs = queryParam(query, "x");
                String ys = queryParam(query, "y");
                if (xs != null && xs.length() > 0) nx = Float.parseFloat(xs);
                if (ys != null && ys.length() > 0) ny = Float.parseFloat(ys);
                if (Float.isNaN(nx) || Float.isInfinite(nx) || Float.isNaN(ny) || Float.isInfinite(ny)) {
                    throw new NumberFormatException("bad coords");
                }
            } catch (NumberFormatException e) {
                byte[] json = "{\"ok\":false,\"reason\":\"bad_coords\"}".getBytes("UTF-8");
                writeHeaders(out, 400, "Bad Request", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
                if (!isHead) out.write(json);
                out.flush();
                return;
            }
            String resJson = rcl.onRemoteTrackFocus(nx, ny, start);
            if (resJson == null || resJson.length() == 0) resJson = "{\"ok\":false,\"reason\":\"error\"}";
            byte[] json = resJson.getBytes("UTF-8");
            writeHeaders(out, 200, "OK", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
            if (!isHead) out.write(json);
            out.flush();
        } else if ("/api/camera/record".equals(path) || "/api/record".equals(path)) {
            RemoteControlListener rcl = remoteControlListener;
            if (rcl == null) {
                byte[] json = "{\"ok\":false,\"reason\":\"unavailable\"}".getBytes("UTF-8");
                writeHeaders(out, 503, "Service Unavailable", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
                if (!isHead) out.write(json);
                out.flush();
                return;
            }
            String resJson = rcl.onRemoteToggleRecord();
            if (resJson == null || resJson.length() == 0) resJson = "{\"ok\":false,\"reason\":\"error\"}";
            byte[] json = resJson.getBytes("UTF-8");
            writeHeaders(out, 200, "OK", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
            if (!isHead) out.write(json);
            out.flush();
        } else if ("/api/camera/focus/cancel".equals(path) || "/api/focus/cancel".equals(path)) {
            RemoteControlListener rcl = remoteControlListener;
            boolean ok = rcl != null && rcl.onRemoteCancelFocus();
            byte[] json = (ok ? "{\"ok\":true}" : "{\"ok\":false}").getBytes("UTF-8");
            writeHeaders(out, 200, "OK", "application/json; charset=utf-8", json.length, "Cache-Control: no-store\r\n");
            if (!isHead) out.write(json);
            out.flush();
        } else if ("/live/stream".equals(path) || "/live.mjpg".equals(path)) {
            LiveViewProvider lvp = liveViewProvider;
            if (lvp == null) {
                byte[] body = "Live View unavailable".getBytes("UTF-8");
                writeHeaders(out, 503, "Service Unavailable", "text/plain; charset=utf-8", body.length,
                        "Cache-Control: no-store\r\nX-Live-State: unavailable\r\nRetry-After: 2\r\n");
                if (!isHead) out.write(body);
                out.flush();
                return;
            }
            String qMode = queryParam(query, "q");
            if ("hd".equals(qMode)) lvp.setFastMode(false);
            else if ("fast".equals(qMode)) lvp.setFastMode(true);
            writeHeaders(out, 200, "OK", "multipart/x-mixed-replace; boundary=alphasim", -1,
                    "Cache-Control: no-store, no-cache, must-revalidate\r\nPragma: no-cache\r\n");
            out.flush();
            if (isHead) return;
            try { socket.setSendBufferSize(32768); } catch (Throwable ignored) {}
            serveMjpegStream(socket.getOutputStream(), lvp);
        } else if ("/live/frame".equals(path) || "/live.jpg".equals(path)) {
            LiveViewProvider lvp = liveViewProvider;
            if (lvp == null) {
                byte[] body = "Live View unavailable".getBytes("UTF-8");
                writeHeaders(out, 503, "Service Unavailable", "text/plain; charset=utf-8", body.length,
                        "Cache-Control: no-store\r\nX-Live-State: unavailable\r\nRetry-After: 2\r\n");
                if (!isHead) out.write(body);
                out.flush();
                return;
            }
            if (lvp.isPaused()) {
                byte[] body = "Live View paused".getBytes("UTF-8");
                writeHeaders(out, 503, "Service Unavailable", "text/plain; charset=utf-8", body.length,
                        "Cache-Control: no-store\r\nX-Live-State: paused\r\nRetry-After: 1\r\n");
                if (!isHead) out.write(body);
                out.flush();
                return;
            }
            byte[] jpg = lvp.getLatestFrame();
            if (jpg == null || jpg.length == 0) {
                byte[] body = "Live View starting".getBytes("UTF-8");
                writeHeaders(out, 503, "Service Unavailable", "text/plain; charset=utf-8", body.length,
                        "Cache-Control: no-store\r\nX-Live-State: starting\r\nRetry-After: 1\r\n");
                if (!isHead) out.write(body);
                out.flush();
                return;
            }
            writeHeaders(out, 200, "OK", "image/jpeg", jpg.length, "Cache-Control: no-store, no-cache\r\n");
            if (!isHead) out.write(jpg);
            out.flush();
        } else if ("/frame".equals(path)) {
            String fname = queryParam(query, "f");
            if (fname == null || !("custom:" + fname).equals(activeFrameId)) {
                sendText(out, 403, "Forbidden", "text/plain; charset=utf-8", "Forbidden");
                return;
            }
            File target = resolveAllowedFrame(fname);
            if (target == null) {
                sendText(out, 403, "Forbidden", "text/plain; charset=utf-8", "Forbidden");
                return;
            }
            serveFile(out, target, null, false, isHead, false, false, streamBuf);
        } else if ("/thumb".equals(path)) {
            String rel = queryParam(query, "p");
            File target = resolveAllowedMedia(rel);
            if (target == null) {
                sendText(out, 403, "Forbidden", "text/plain; charset=utf-8", "Forbidden");
                return;
            }
            serveThumb(out, rel, target, ifNoneMatch, isHead);
        } else if ("/file".equals(path)) {
            String rel = queryParam(query, "p");
            boolean download = "1".equals(queryParam(query, "dl"));
            boolean isSyncReq = "1".equals(queryParam(query, "sync"));
            File target = resolveAllowedMedia(rel);
            if (target == null) {
                sendText(out, 403, "Forbidden", "text/plain; charset=utf-8", "Forbidden");
                return;
            }
            serveFile(out, target, rangeHeader, download, isHead, true, isSyncReq, streamBuf);
        } else {
            sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "Not found");
        }
    }

    private void serveMjpegStream(OutputStream rawOut, LiveViewProvider lvp) {
        final int myGen = ++liveStreamGen;
        activeLiveStreams++;
        long lastSeq = 0L;
        byte[] txBuf = new byte[65536];
        byte[] endLine = "\r\n".getBytes();
        try {
            while (running && myGen >= liveStreamGen - 1) {
                lvp.touch();
                if (lvp.isPaused()) {
                    try { Thread.sleep(40); } catch (InterruptedException ignored) { break; }
                    continue;
                }
                LiveFrame frame = lvp.copyNextFrame(lastSeq, 400L, txBuf);
                if (frame == null || frame.jpeg == null || frame.length <= 0) {
                    continue;
                }
                txBuf = frame.jpeg;
                lastSeq = frame.seq;
                RemoteControlListener rcl = remoteControlListener;
                int recSec = rcl != null ? rcl.getRecordingSeconds() : -1;
                String partHdr = (recSec >= 0)
                        ? ("--alphasim\r\nContent-Type: image/jpeg\r\nContent-Length: "
                        + frame.length + "\r\nX-Rec: " + recSec + "\r\n\r\n")
                        : ("--alphasim\r\nContent-Type: image/jpeg\r\nContent-Length: "
                        + frame.length + "\r\n\r\n");
                rawOut.write(partHdr.getBytes("UTF-8"));
                rawOut.write(frame.jpeg, frame.offset, frame.length);
                rawOut.write(endLine);
                rawOut.flush();
            }
        } catch (IOException ignored) {
            // Client closed stream cleanly
        } finally {
            if (activeLiveStreams > 0) activeLiveStreams--;
        }
    }

    private void serveThumb(OutputStream out, String rel, File file, String ifNoneMatch, boolean isHead) throws IOException {
        String name = file.getName();
        String kind = mediaKind(name);
        if ("video".equals(kind)) {
            writeHeaders(out, 200, "OK", "image/svg+xml", VIDEO_THUMB_SVG_BYTES.length, "Cache-Control: public, max-age=3600\r\n");
            if (!isHead) out.write(VIDEO_THUMB_SVG_BYTES);
            out.flush();
            return;
        }

        long len = file.length();
        long mtime = file.lastModified();
        String etag = "W/\"" + len + "-" + mtime + "\"";
        if (ifNoneMatch != null && ifNoneMatch.indexOf(etag) >= 0) {
            writeHeaders(out, 304, "Not Modified", "image/jpeg", 0, "ETag: " + etag + "\r\nCache-Control: public, max-age=3600\r\n");
            out.flush();
            return;
        }

        String cacheKey = rel + ":" + mtime + ":" + len;
        byte[] jpeg;
        synchronized (cacheLock) {
            jpeg = thumbCache.get(cacheKey);
        }

        if (jpeg == null) {
            yieldIfCameraBusy(3);
            if ("raw".equals(kind)) {
                synchronized (thumbLock) {
                    try {
                        byte[] embedded = ArwPreview.read(file);
                        if (embedded != null) {
                            jpeg = extractExifThumbFromBytes(embedded, embedded.length);
                            if (jpeg == null) jpeg = decodeThumbBytes(embedded);
                        }
                    } catch (Throwable ignored) {
                        jpeg = null;
                    }
                }
            } else {
                // Fast path: extract embedded EXIF JPEG thumbnail from first 64 KB (zero BitmapFactory decode!)
                jpeg = extractExifThumb(file);
                if (jpeg == null) {
                    synchronized (thumbLock) {
                        try {
                            jpeg = decodeThumbFile(file);
                        } catch (Throwable ignored) {
                            jpeg = null;
                        }
                    }
                }
            }
            if (jpeg != null && jpeg.length > 0) {
                synchronized (cacheLock) {
                    thumbCache.put(cacheKey, jpeg);
                }
            }
        }

        if (jpeg == null || jpeg.length == 0) {
            byte[] svg = "raw".equals(kind) ? RAW_THUMB_SVG_BYTES : PHOTO_THUMB_SVG_BYTES;
            writeHeaders(out, 200, "OK", "image/svg+xml", svg.length, "Cache-Control: public, max-age=300\r\n");
            if (!isHead) out.write(svg);
            out.flush();
            return;
        }
        writeHeaders(out, 200, "OK", "image/jpeg", jpeg.length,
                "ETag: " + etag + "\r\nCache-Control: public, max-age=3600\r\n");
        if (!isHead) out.write(jpeg);
        out.flush();
    }

    /**
     * Reads only the first 64 KB of a JPEG and pulls out the embedded EXIF thumbnail (FF D8 ... FF D9 inside APP1)
     * with zero BitmapFactory decoding or re-compression.
     */
    private static byte[] extractExifThumb(File file) {
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(file);
            byte[] head = new byte[EXIF_READ_LIMIT];
            int total = 0;
            while (total < head.length) {
                int r = fis.read(head, total, head.length - total);
                if (r <= 0) break;
                total += r;
            }
            return extractExifThumbFromBytes(head, total);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (fis != null) {
                try { fis.close(); } catch (IOException ignored) {}
            }
        }
    }

    private static byte[] extractExifThumbFromBytes(byte[] data, int len) {
        if (data == null || len < 16) return null;
        if ((data[0] & 0xFF) != 0xFF || (data[1] & 0xFF) != 0xD8) return null;
        int pos = 2;
        while (pos + 4 < len) {
            if ((data[pos] & 0xFF) != 0xFF) return null;
            int marker = data[pos + 1] & 0xFF;
            if (marker == 0xFF) {
                pos++;
                continue;
            }
            if (marker == 0xDA || marker == 0xD9) break;
            int segLen = ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            if (segLen < 2 || pos + 2 + segLen > len) break;
            if (marker == 0xE1 && segLen > 8
                    && data[pos + 4] == 'E' && data[pos + 5] == 'x'
                    && data[pos + 6] == 'i' && data[pos + 7] == 'f'
                    && data[pos + 8] == 0 && data[pos + 9] == 0) {
                int segStart = pos + 10;
                int segEnd = pos + 2 + segLen;
                int thumbStart = -1;
                for (int i = segStart; i + 2 < segEnd; i++) {
                    if ((data[i] & 0xFF) == 0xFF && (data[i + 1] & 0xFF) == 0xD8 && (data[i + 2] & 0xFF) == 0xFF) {
                        thumbStart = i;
                        break;
                    }
                }
                if (thumbStart >= 0) {
                    for (int j = segEnd - 2; j > thumbStart + 512; j--) {
                        if ((data[j] & 0xFF) == 0xFF && (data[j + 1] & 0xFF) == 0xD9) {
                            int thumbLen = (j + 2) - thumbStart;
                            if (thumbLen >= 512 && thumbLen <= segEnd - thumbStart) {
                                return Arrays.copyOfRange(data, thumbStart, j + 2);
                            }
                            break;
                        }
                    }
                }
                break;
            }
            pos += 2 + segLen;
        }
        return null;
    }

    private static byte[] decodeThumbFile(File file) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = calcSample(bounds.outWidth, bounds.outHeight, THUMB_TARGET_PX);
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        return compressBitmap(bmp);
    }

    private static byte[] decodeThumbBytes(byte[] data) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = calcSample(bounds.outWidth, bounds.outHeight, THUMB_TARGET_PX);
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        return compressBitmap(bmp);
    }

    private static int calcSample(int w, int h, int target) {
        int s = 1;
        int max = Math.max(w, h);
        while (max / (s * 2) >= target) s *= 2;
        return s;
    }

    private static byte[] compressBitmap(Bitmap bmp) {
        if (bmp == null) return null;
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(12288);
            bmp.compress(Bitmap.CompressFormat.JPEG, 70, baos);
            return baos.toByteArray();
        } finally {
            bmp.recycle();
        }
    }

    private void yieldIfCameraBusy(int maxTicks) {
        for (int i = 0; i < maxTicks && running && isCameraCoolingOrBusy(); i++) {
            emitTransferState();
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {
                break;
            }
        }
        emitTransferState();
    }

    private void serveFile(OutputStream out, File file, String rangeHeader, boolean download, boolean isHead,
                           boolean throttleSlot, boolean isSyncReq, byte[] buf)
            throws IOException {
        if (isSyncReq && isBatteryGuardPaused()) {
            emitTransferState();
            byte[] body = "Battery guard active".getBytes("UTF-8");
            writeHeaders(out, 503, "Service Unavailable", "text/plain; charset=utf-8", body.length, "Retry-After: 5\r\n");
            if (!isHead) out.write(body);
            out.flush();
            return;
        }
        boolean slotAcquired = false;
        if (throttleSlot && !isHead) {
            long deadline = android.os.SystemClock.uptimeMillis() + STREAM_SLOT_WAIT_MS;
            synchronized (streamSlotLock) {
                while (running && activeFileStreams >= MAX_CONCURRENT_FILE_STREAMS) {
                    long left = deadline - android.os.SystemClock.uptimeMillis();
                    if (left <= 0L) break;
                    try {
                        streamSlotLock.wait(Math.min(left, 250L));
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
                if (running && activeFileStreams < MAX_CONCURRENT_FILE_STREAMS) {
                    activeFileStreams++;
                    slotAcquired = true;
                }
            }
            if (!slotAcquired) {
                byte[] body = "Transfer slot busy, retry".getBytes("UTF-8");
                writeHeaders(out, 503, "Service Unavailable", "text/plain; charset=utf-8", body.length, "Retry-After: 2\r\n");
                out.write(body);
                out.flush();
                return;
            }
            emitTransferState();
        }
        try {
            long total = file.length();
            String ctype = contentType(file.getName());
            String extra = "Accept-Ranges: bytes\r\n";
            if (download) {
                String safeName = file.getName().replace("\"", "").replace("\r", "").replace("\n", "");
                extra += "Content-Disposition: attachment; filename=\"" + safeName + "\"\r\n";
            }
            long start = 0;
            long end = total > 0 ? total - 1 : 0;
            boolean partial = false;
            if (rangeHeader != null && rangeHeader.toLowerCase().startsWith("bytes=") && total > 0) {
                String spec = rangeHeader.substring(6).trim();
                int comma = spec.indexOf(',');
                if (comma >= 0) spec = spec.substring(0, comma).trim();
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    String a = spec.substring(0, dash).trim();
                    String b = spec.substring(dash + 1).trim();
                    try {
                        if (a.length() == 0 && b.length() > 0) {
                            long suffix = Long.parseLong(b);
                            start = Math.max(0, total - suffix);
                            end = total - 1;
                            partial = true;
                        } else if (a.length() > 0) {
                            start = Long.parseLong(a);
                            end = b.length() > 0 ? Math.min(total - 1, Long.parseLong(b)) : total - 1;
                            partial = true;
                        }
                    } catch (NumberFormatException ignored) {
                        partial = false;
                    }
                }
                if (partial && (start < 0 || start >= total || start > end)) {
                    writeHeaders(out, 416, "Requested Range Not Satisfiable", "text/plain; charset=utf-8", 0,
                            "Content-Range: bytes */" + total + "\r\n");
                    out.flush();
                    return;
                }
            }

            long len = total == 0 ? 0 : (end - start + 1);
            if (partial) {
                extra += "Content-Range: bytes " + start + "-" + end + "/" + total + "\r\n";
                writeHeaders(out, 206, "Partial Content", ctype, len, extra);
            } else {
                writeHeaders(out, 200, "OK", ctype, len, extra);
            }
            if (isHead || len == 0) {
                out.flush();
                return;
            }
            FileInputStream fis = new FileInputStream(file);
            setBackgroundPriority();
            try {
                long skipLeft = start;
                while (skipLeft > 0) {
                    long skipped = fis.skip(skipLeft);
                    if (skipped <= 0) break;
                    skipLeft -= skipped;
                }
                long remaining = len;
                while (remaining > 0 && running) {
                    while (running && isCameraCoolingOrBusy()) {
                        emitTransferState();
                        try { Thread.sleep(150); } catch (InterruptedException ignored) { break; }
                    }
                    if (!running) break;
                    if (isSyncReq && isBatteryGuardPaused()) {
                        emitTransferState();
                        break;
                    }
                    int want = (int) Math.min(buf.length, remaining);
                    int r = fis.read(buf, 0, want);
                    if (r < 0) break;
                    out.write(buf, 0, r);
                    remaining -= r;
                    if (activeLiveStreams > 0 && remaining > 0) {
                        out.flush();
                        try { Thread.sleep(18); } catch (InterruptedException ignored) { break; }
                    }
                }
                out.flush();
            } finally {
                fis.close();
                setControlPriority();
            }
        } finally {
            if (slotAcquired) {
                synchronized (streamSlotLock) {
                    if (activeFileStreams > 0) activeFileStreams--;
                    streamSlotLock.notifyAll();
                }
                emitTransferState();
            }
        }
    }

    private File resolveAllowedMedia(String relPath) {
        if (relPath == null || relPath.length() == 0) return null;
        if (relPath.indexOf('\0') >= 0 || relPath.indexOf("..") >= 0 || relPath.indexOf('\\') >= 0) return null;
        if (relPath.startsWith("/")) return null;
        String[] segs = relPath.split("/");
        for (String s : segs) {
            if (s.length() == 0 || s.startsWith(".")) return null;
        }
        if (mediaKind(segs[segs.length - 1]) == null) return null;

        File candidate = new File(cardRoot, relPath);
        if (!existsFile(candidate)) return null;
        String[] roots = canonicalRoots;
        if (roots.length == 0) {
            roots = buildCanonicalRoots();
            canonicalRoots = roots;
        }
        try {
            String canon = candidate.getCanonicalPath();
            for (String rootCanon : roots) {
                if (canon.startsWith(rootCanon)) return candidate;
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private static String mediaKind(String name) {
        if (name == null) return null;
        String u = name.toUpperCase();
        if (u.endsWith(".JPG") || u.endsWith(".JPEG")) return "photo";
        if (u.endsWith(".ARW")) return "raw";
        if (u.endsWith(".MP4") || u.endsWith(".MOV") || u.endsWith(".M4V") || u.endsWith(".MTS")) return "video";
        return null;
    }

    private static String contentType(String name) {
        String u = name.toUpperCase();
        if (u.endsWith(".JPG") || u.endsWith(".JPEG")) return "image/jpeg";
        if (u.endsWith(".PNG")) return "image/png";
        if (u.endsWith(".ARW")) return "application/octet-stream";
        if (u.endsWith(".MP4") || u.endsWith(".M4V")) return "video/mp4";
        if (u.endsWith(".MOV")) return "video/quicktime";
        if (u.endsWith(".MTS")) return "video/mp2t";
        return "application/octet-stream";
    }

    private static String buildListJson(List<MediaEntry> list) {
        StringBuilder sb = new StringBuilder(Math.max(64, list.size() * 96));
        sb.append('[');
        for (int i = 0; i < list.size(); i++) {
            MediaEntry e = list.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"p\":\"");
            appendJsonEscaped(sb, e.relPath);
            sb.append("\",\"n\":\"");
            appendJsonEscaped(sb, e.name);
            sb.append("\",\"s\":").append(e.size);
            sb.append(",\"t\":").append(e.modified);
            sb.append(",\"k\":\"").append(e.kind).append("\"}");
        }
        sb.append(']');
        return sb.toString();
    }

    private static void appendJsonEscaped(StringBuilder sb, String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '"') {
                sb.append('\\').append(c);
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else if (c < 0x20) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
    }

    private static String queryParam(String query, String key) {
        if (query == null || query.length() == 0) return null;
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = pair.substring(0, eq);
            if (!key.equals(k)) continue;
            try {
                return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    private static String readLineAscii(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder(64);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\r') {
                int next = in.read();
                if (next >= 0 && next != '\n') return sb.toString();
                return sb.toString();
            }
            if (c == '\n') return sb.toString();
            if (sb.length() < 2048) sb.append((char) c);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static void writeHeaders(OutputStream out, int code, String reason, String contentType, long length, String extra)
            throws IOException {
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        sb.append("Content-Type: ").append(contentType).append("\r\n");
        if (length >= 0) sb.append("Content-Length: ").append(length).append("\r\n");
        sb.append("Connection: close\r\n");
        if (extra != null) sb.append(extra);
        sb.append("\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
    }

    private static void sendText(OutputStream out, int code, String reason, String contentType, String body) throws IOException {
        byte[] b = body.getBytes("UTF-8");
        writeHeaders(out, code, reason, contentType, b.length, null);
        out.write(b);
        out.flush();
    }

    private static void sendBusyAndClose(Socket client) {
        try {
            OutputStream out = client.getOutputStream();
            sendText(out, 503, "Service Unavailable", "text/plain; charset=utf-8", "Server busy, retry");
        } catch (IOException ignored) {
        } finally {
            closeQuiet(client);
        }
    }

    private static void setControlPriority() {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE);
        } catch (Throwable ignored) {
        }
    }

    private static void setBackgroundPriority() {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        } catch (Throwable ignored) {
        }
    }

    private static boolean existsFile(File f) {
        return f != null && f.exists() && !f.isDirectory();
    }

    private static void closeQuiet(Socket s) {
        if (s == null) return;
        try { s.close(); } catch (IOException ignored) {}
    }

    private static byte[] utf8(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static final String VIDEO_THUMB_SVG =
            "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 160 107'><rect width='160' height='107' fill='#151515'/>"
                    + "<polygon points='68,38 100,53.5 68,69' fill='#888'/></svg>";

    private static final String RAW_THUMB_SVG =
            "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 160 107'><rect width='160' height='107' fill='#151515'/>"
                    + "<text x='80' y='59' text-anchor='middle' font-family='sans-serif' font-size='16' font-weight='600' letter-spacing='2' fill='#777'>RAW</text></svg>";

    private static final String PHOTO_THUMB_SVG =
            "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 160 107'><rect width='160' height='107' fill='#151515'/>"
                    + "<rect x='58' y='37' width='44' height='33' rx='2' fill='none' stroke='#444' stroke-width='2'/>"
                    + "<circle cx='71' cy='48' r='3' fill='#444'/>"
                    + "<path d='M60 66l12-12 9 9 7-6 12 9' fill='none' stroke='#444' stroke-width='2'/></svg>";

    private static final String INDEX_HTML =
            "<!doctype html><html lang='id'><head><meta charset='utf-8'>"
                    + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                    + "<title>AlphaSim</title>"
                    + "<style>"
                    + "*{box-sizing:border-box}"
                    + "body{margin:0;background:#0a0a0a;color:#f5f5f5;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;-webkit-font-smoothing:antialiased}"
                    + "header{max-width:1120px;margin:0 auto;padding:24px 20px 14px;display:flex;align-items:baseline;justify-content:space-between;gap:12px}"
                    + ".brand{display:flex;align-items:baseline;gap:10px;min-width:0}"
                    + ".t{font-size:18px;font-weight:600;letter-spacing:-0.015em;color:#f5f5f5}"
                    + ".c{font-size:13px;color:#8a8a8a;font-variant-numeric:tabular-nums}"
                    + ".rbtn{background:transparent;border:1px solid #2c2c2c;color:#e5e5e5;border-radius:6px;padding:6px 12px;font-size:13px;font-weight:500;cursor:pointer;flex-shrink:0}"
                    + ".rbtn:hover{border-color:#f5f5f5;color:#fff}"
                    + "nav{max-width:1120px;margin:0 auto;padding:0 20px;border-bottom:1px solid #222;display:flex;gap:22px}"
                    + "nav button{background:none;border:0;border-bottom:2px solid transparent;margin-bottom:-1px;padding:10px 0;font-size:14px;font-weight:500;color:#8a8a8a;cursor:pointer}"
                    + "nav button.on{color:#f5f5f5;border-bottom-color:#f5f5f5}"
                    + ".grid{max-width:1120px;margin:0 auto;padding:16px 20px 24px;display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:8px}"
                    + ".tile{position:relative;aspect-ratio:3/2;background:#151515;border-radius:3px;overflow:hidden;cursor:pointer;padding:0;border:0;display:block;width:100%}"
                    + ".tile.framed{aspect-ratio:var(--far,3/2)}"
                    + ".twrap{width:100%;height:100%;position:relative;display:flex;align-items:center;justify-content:center;overflow:hidden;background:#0a0a0a}"
                    + ".ph-mask{position:absolute;inset:0;width:100%;height:100%;overflow:hidden;z-index:1;-webkit-mask-size:100% 100%;mask-size:100% 100%;-webkit-mask-repeat:no-repeat;mask-repeat:no-repeat}"
                    + ".ph-slot{position:absolute;overflow:hidden}"
                    + ".ph-slot img.ph{width:100%;height:100%;object-fit:cover;display:block;max-width:none;max-height:none}"
                    + ".twrap img.ph{width:100%;height:100%;object-fit:cover;display:block;opacity:0;transition:opacity .2s ease;position:relative;z-index:1}"
                    + ".twrap img.ph.ok{opacity:1}"
                    + ".twrap img.fov{position:absolute;inset:0;width:100%;height:100%;object-fit:contain;pointer-events:none;z-index:2}"
                    + ".tag{position:absolute;right:6px;bottom:6px;background:rgba(0,0,0,.68);color:#f5f5f5;font-size:10px;font-weight:600;letter-spacing:.04em;padding:2px 6px;border-radius:3px;z-index:4}"
                    + ".empty{grid-column:1/-1;padding:48px 0;text-align:center;color:#8a8a8a;font-size:14px}"
                    + ".more{max-width:1120px;margin:0 auto;padding:8px 20px 44px;text-align:center}"
                    + ".more button{background:transparent;border:1px solid #2c2c2c;color:#f5f5f5;border-radius:6px;padding:9px 20px;font-size:13px;font-weight:500;cursor:pointer}"
                    + ".more button:hover{border-color:#f5f5f5}"
                    + "#lb{display:none;position:fixed;inset:0;background:#000;z-index:20;flex-direction:column}"
                    + "#lb.on{display:flex}"
                    + ".lb-stage{flex:1;position:relative;display:flex;align-items:center;justify-content:center;padding:20px 56px;min-height:0}"
                    + ".lb-wrap{position:relative;display:inline-flex;align-items:center;justify-content:center;max-width:100%;max-height:100%}"
                    + ".lb-wrap.framed{width:min(84vw,calc(74vh * var(--far,1.5)));aspect-ratio:var(--far,1.5);max-height:74vh;overflow:hidden;background:#0a0a0a}"
                    + ".lb-wrap img.ph,.lb-wrap video{max-width:86vw;max-height:74vh;object-fit:contain;display:block;position:relative;z-index:1}"
                    + ".lb-wrap.framed .ph-slot img.ph,.lb-wrap.framed img.ph{width:100%;height:100%;max-width:none;max-height:none;object-fit:cover}"
                    + ".lb-wrap img.fov{position:absolute;inset:0;width:100%;height:100%;object-fit:contain;pointer-events:none;z-index:2}"
                    + ".navbtn{position:absolute;top:50%;transform:translateY(-50%);width:40px;height:40px;border-radius:50%;border:0;background:rgba(255,255,255,.1);color:#fff;font-size:22px;line-height:1;cursor:pointer;display:flex;align-items:center;justify-content:center;z-index:5}"
                    + ".navbtn:hover{background:rgba(255,255,255,.22)}"
                    + ".prev{left:12px}.next{right:12px}"
                    + ".lb-bar{padding:14px 20px;display:flex;align-items:center;justify-content:space-between;gap:12px;border-top:1px solid #1e1e1e;flex-wrap:wrap}"
                    + ".lb-meta{display:flex;align-items:baseline;gap:10px;min-width:0;color:#fff}"
                    + ".lb-name{font-size:14px;font-weight:500;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}"
                    + ".lb-sz{font-size:12px;color:#8a8a8a}"
                    + ".lb-acts{display:flex;gap:8px;align-items:center}"
                    + ".dl{background:#fff;color:#0a0a0a;border:0;text-decoration:none;border-radius:6px;padding:8px 16px;font-size:13px;font-weight:600;cursor:pointer}"
                    + ".cls{background:transparent;border:1px solid #333;color:#f5f5f5;border-radius:6px;padding:8px 14px;font-size:13px;font-weight:500;text-decoration:none;cursor:pointer}"
                    + "@media(max-width:600px){header{padding:16px 14px 10px}nav{padding-left:14px;padding-right:14px}.grid{padding:10px 14px 20px;grid-template-columns:repeat(auto-fill,minmax(115px,1fr));gap:5px}.lb-stage{padding:14px 10px}.navbtn{display:none}}"
                    + "</style></head><body>"
                    + "<header><div class='brand'><span class='t'>AlphaSim</span><span class='c' id='cnt'></span></div>"
                    + "<button class='rbtn' onclick='load(1)'>Muat ulang</button></header>"
                    + "<nav>"
                    + "<button class='on' onclick=\"setF('all',this)\">Semua</button>"
                    + "<button onclick=\"setF('photo',this)\">Foto</button>"
                    + "<button onclick=\"setF('raw',this)\">RAW</button>"
                    + "<button onclick=\"setF('video',this)\">Video</button>"
                    + "</nav><main class='grid' id='g'></main><div class='more' id='m'></div>"
                    + "<div id='lb' onclick='if(event.target===this)cls()'>"
                    + "<div class='lb-stage' onclick='if(event.target===this)cls()'>"
                    + "<button class='navbtn prev' onclick='step(-1)' aria-label='Sebelumnya'>&#8249;</button>"
                    + "<div id='lbc' style='display:flex;align-items:center;justify-content:center;width:100%;height:100%'></div>"
                    + "<button class='navbtn next' onclick='step(1)' aria-label='Berikutnya'>&#8250;</button>"
                    + "</div>"
                    + "<div class='lb-bar'><div class='lb-meta'><span class='lb-name' id='lbn'></span><span class='lb-sz' id='lbs'></span></div>"
                    + "<div class='lb-acts'><button class='dl' id='lbd' onclick='dlCur()'>Unduh</button>"
                    + "<button class='cls' onclick='cls()'>Tutup</button></div></div></div>"
                    + "<script>"
                    + "var items=[],filtered=[],cur=0,flt='all',limit=24,PAGE=24,q=[],inflight=0,qGen=0,activeFrame='none',frameMeta=null;"
                    + "function fmt(n){if(n<1024)return n+' B';if(n<1048576)return(n/1024).toFixed(0)+' KB';return(n/1048576).toFixed(1)+' MB';}"
                    + "function fUrl(){return activeFrame.indexOf('custom:')===0?'/frame?f='+encodeURIComponent(activeFrame.slice(7)):'';}"
                    + "function analyzeFrameImg(im){"
                    + "var ar=(im.naturalWidth&&im.naturalHeight)?(im.naturalWidth/im.naturalHeight):1.5;"
                    + "var sw=320,sh=Math.max(1,Math.round(sw/ar)),cv=document.createElement('canvas');cv.width=sw;cv.height=sh;"
                    + "var cx=cv.getContext('2d');cx.drawImage(im,0,0,sw,sh);"
                    + "var d=cx.getImageData(0,0,sw,sh).data,n=sw*sh,op=new Uint8Array(n),out=new Uint8Array(n),qq=new Int32Array(n),qh=0,qt=0;"
                    + "for(var i=0;i<n;i++)op[i]=d[i*4+3]>28?1:0;"
                    + "for(var x=0;x<sw;x++){var t=x,b=(sh-1)*sw+x;if(!op[t]&&!out[t]){out[t]=1;qq[qt++]=t;}if(!op[b]&&!out[b]){out[b]=1;qq[qt++]=b;}}"
                    + "for(var y=0;y<sh;y++){var l=y*sw,r=l+sw-1;if(!op[l]&&!out[l]){out[l]=1;qq[qt++]=l;}if(!op[r]&&!out[r]){out[r]=1;qq[qt++]=r;}}"
                    + "while(qh<qt){var p=qq[qh++],px=p%sw,py=(p-px)/sw;"
                    + "if(px>0&&!op[p-1]&&!out[p-1]){out[p-1]=1;qq[qt++]=p-1;}"
                    + "if(px<sw-1&&!op[p+1]&&!out[p+1]){out[p+1]=1;qq[qt++]=p+1;}"
                    + "if(py>0&&!op[p-sw]&&!out[p-sw]){out[p-sw]=1;qq[qt++]=p-sw;}"
                    + "if(py<sh-1&&!op[p+sw]&&!out[p+sw]){out[p+sw]=1;qq[qt++]=p+sw;}}"
                    + "var vis=new Uint8Array(n),best=0,bx0=0,bx1=0,by0=0,by1=0;"
                    + "for(var s=0;s<n;s++){if(op[s]||out[s]||vis[s])continue;"
                    + "qh=0;qt=0;vis[s]=1;qq[qt++]=s;var x0=sw,x1=0,y0=sh,y1=0;"
                    + "while(qh<qt){var u=qq[qh++],ux=u%sw,uy=(u-ux)/sw;"
                    + "if(ux<x0)x0=ux;if(ux>x1)x1=ux;if(uy<y0)y0=uy;if(uy>y1)y1=uy;"
                    + "if(ux>0&&!op[u-1]&&!out[u-1]&&!vis[u-1]){vis[u-1]=1;qq[qt++]=u-1;}"
                    + "if(ux<sw-1&&!op[u+1]&&!out[u+1]&&!vis[u+1]){vis[u+1]=1;qq[qt++]=u+1;}"
                    + "if(uy>0&&!op[u-sw]&&!out[u-sw]&&!vis[u-sw]){vis[u-sw]=1;qq[qt++]=u-sw;}"
                    + "if(uy<sh-1&&!op[u+sw]&&!out[u+sw]&&!vis[u+sw]){vis[u+sw]=1;qq[qt++]=u+sw;}}"
                    + "if(qt>best){best=qt;bx0=x0;bx1=x1;by0=y0;by1=y1;}}"
                    + "if(best<n*0.08)return{ar:ar,hole:null};"
                    + "var mc=document.createElement('canvas');mc.width=sw;mc.height=sh;var mx=mc.getContext('2d'),mi=mx.createImageData(sw,sh),md=mi.data;"
                    + "var ex0=Math.max(0,bx0-1),ex1=Math.min(sw-1,bx1+1),ey0=Math.max(0,by0-1),ey1=Math.min(sh-1,by1+1);"
                    + "for(var yy=ey0;yy<=ey1;yy++){for(var xx=ex0;xx<=ex1;xx++){var k=yy*sw+xx,fill=false;"
                    + "if(xx>=bx0&&xx<=bx1&&yy>=by0&&yy<=by1&&!out[k])fill=true;"
                    + "else if(op[k]){if((xx>0&&!out[k-1]&&!op[k-1])||(xx<sw-1&&!out[k+1]&&!op[k+1])||(yy>0&&!out[k-sw]&&!op[k-sw])||(yy<sh-1&&!out[k+sw]&&!op[k+sw]))fill=true;}"
                    + "if(fill){var o=k*4;md[o]=255;md[o+1]=255;md[o+2]=255;md[o+3]=255;}}}"
                    + "mx.putImageData(mi,0,0);"
                    + "return{ar:ar,hole:{x:ex0/sw,y:ey0/sh,w:(ex1-ex0+1)/sw,h:(ey1-ey0+1)/sh,mask:mc.toDataURL('image/png')}};}"
                    + "function syncFrameMeta(cb){var ov=fUrl();if(!ov){frameMeta=null;cb();return;}var p=new Image();p.onload=function(){try{frameMeta=analyzeFrameImg(p);}catch(e){frameMeta={ar:(p.naturalWidth&&p.naturalHeight)?(p.naturalWidth/p.naturalHeight):1.5,hole:null};}cb();};p.onerror=function(){frameMeta=null;cb();};p.src=ov;}"
                    + "function framedInner(imgHtml,ov){if(frameMeta&&frameMeta.hole){var h=frameMeta.hole;"
                    + "return \"<div class='ph-mask' style='-webkit-mask-image:url(\"+h.mask+\");mask-image:url(\"+h.mask+\")'><div class='ph-slot' style='left:\"+(h.x*100).toFixed(3)+\"%;top:\"+(h.y*100).toFixed(3)+\"%;width:\"+(h.w*100).toFixed(3)+\"%;height:\"+(h.h*100).toFixed(3)+\"%'>\"+imgHtml+\"</div></div><img class='fov' src='\"+ov+\"' alt=''>\";}"
                    + "return imgHtml+\"<img class='fov' src='\"+ov+\"' alt=''>\";}"
                    + "function drawCover(cx,im,dx,dy,dw,dh){var ir=im.width/im.height,dr=dw/dh,sx=0,sy=0,sw=im.width,sh=im.height;"
                    + "if(ir>dr){sw=Math.round(im.height*dr);sx=Math.round((im.width-sw)/2);}else{sh=Math.round(im.width/dr);sy=Math.round((im.height-sh)/2);}"
                    + "cx.drawImage(im,sx,sy,sw,sh,dx,dy,dw,dh);}"
                    + "function setF(f,b){flt=f;limit=PAGE;var bs=document.querySelectorAll('nav button');for(var i=0;i<bs.length;i++)bs[i].className='';b.className='on';draw();}"
                    + "function pump(gId){while(inflight<2&&q.length&&gId===qGen){var img=q.shift();if(!img||!img.parentNode)continue;inflight++;"
                    + "(function(el,url,gen){el.onload=function(){el.className='ph ok';inflight--;pump(gen);};"
                    + "el.onerror=function(){if(!el.dataset.rt){el.dataset.rt='1';setTimeout(function(){if(gen===qGen)q.push(el);pump(gen);},400);}inflight--;pump(gen);};"
                    + "el.src=url;})(img,img.dataset.src,gId);}}"
                    + "function more(){limit+=PAGE;draw();}"
                    + "function draw(){qGen++;q=[];var g=document.getElementById('g'),m=document.getElementById('m'),h='';"
                    + "filtered=items.filter(function(x){return flt==='all'||x.k===flt;});"
                    + "var show=filtered.slice(0,limit);"
                    + "document.getElementById('cnt').textContent=filtered.length+' item';"
                    + "var ov=fUrl(),far=(frameMeta&&frameMeta.ar)?frameMeta.ar:0,tcls=(ov&&far>0)?'tile framed':'tile',tst=(ov&&far>0)?\" style='--far:\"+far.toFixed(5)+\"'\":'';"
                    + "for(var i=0;i<show.length;i++){var x=show[i],enc=encodeURIComponent(x.p);"
                    + "var tag=x.k==='video'?\"<span class='tag'>&#9654;</span>\":x.k==='raw'?\"<span class='tag'>RAW</span>\":\"\";"
                    + "var useF=(x.k==='photo'&&ov),imgH=\"<img class='ph' data-src='/thumb?p=\"+enc+\"' alt=''>\";"
                    + "h+=\"<button type='button' class='\"+(useF?tcls:'tile')+\"'\"+(useF?tst:'')+\" onclick='op(\"+i+\")'><div class='twrap'>\"+(useF?framedInner(imgH,ov):imgH)+\"</div>\"+tag+\"</button>\";}"
                    + "g.innerHTML=h||\"<div class='empty'>Belum ada foto atau video.</div>\";"
                    + "m.innerHTML=filtered.length>show.length?\"<button onclick='more()'>Tampilkan lebih banyak (\"+show.length+' / '+filtered.length+\")</button>\":\"\";"
                    + "var imgs=g.querySelectorAll('img[data-src]');for(var j=0;j<imgs.length;j++)q.push(imgs[j]);pump(qGen);}"
                    + "function op(idx){if(!filtered.length)return;cur=(idx+filtered.length)%filtered.length;var x=filtered[cur],enc=encodeURIComponent(x.p);"
                    + "var c=document.getElementById('lbc'),ov=fUrl();"
                    + "if(x.k==='video')c.innerHTML=\"<div class='lb-wrap'><video controls autoplay playsinline src='/file?p=\"+enc+\"'></video></div>\";"
                    + "else if(x.k==='raw')c.innerHTML=\"<div class='lb-wrap'><img class='ph' src='/thumb?p=\"+enc+\"'></div>\";"
                    + "else{var ar=((frameMeta&&frameMeta.ar)?frameMeta.ar:1.5).toFixed(5),cls=ov?'lb-wrap framed':'lb-wrap',st=ov?\" style='--far:\"+ar+\"'\":'',imgH=\"<img class='ph' src='/file?p=\"+enc+\"'>\";"
                    + "c.innerHTML=\"<div class='\"+cls+\"'\"+st+\">\"+(ov?framedInner(imgH,ov):imgH)+\"</div>\";}"
                    + "document.getElementById('lbn').textContent=x.n;document.getElementById('lbs').textContent=fmt(x.s);"
                    + "document.getElementById('lb').className='on';}"
                    + "function step(d){if(document.getElementById('lb').className==='on')op(cur+d);}"
                    + "function cls(){document.getElementById('lb').className='';document.getElementById('lbc').innerHTML='';}"
                    + "function dlCur(){var x=filtered[cur];if(!x)return;var enc=encodeURIComponent(x.p),ov=fUrl();"
                    + "if(x.k!=='photo'||!ov){location.href='/file?p='+enc+'&dl=1';return;}"
                    + "var im=new Image();im.onload=function(){"
                    + "var oi=new Image();oi.onload=function(){"
                    + "var fm=frameMeta||analyzeFrameImg(oi),fr=fm.ar||(im.width/im.height),ir=im.width/im.height,cw,ch;"
                    + "if(ir>fr){ch=im.height;cw=Math.round(im.height*fr);}else{cw=im.width;ch=Math.round(im.width/fr);}"
                    + "var cv=document.createElement('canvas');cv.width=cw;cv.height=ch;var cx=cv.getContext('2d');"
                    + "cx.fillStyle='#0a0a0a';cx.fillRect(0,0,cw,ch);"
                    + "var exp=function(){var a=document.createElement('a');a.href=cv.toDataURL('image/jpeg',.94);a.download='framed_'+x.n;document.body.appendChild(a);a.click();document.body.removeChild(a);};"
                    + "if(fm.hole){var mi=new Image();mi.onload=function(){"
                    + "var tc=document.createElement('canvas');tc.width=cw;tc.height=ch;var tx=tc.getContext('2d');"
                    + "drawCover(tx,im,Math.round(fm.hole.x*cw),Math.round(fm.hole.y*ch),Math.round(fm.hole.w*cw),Math.round(fm.hole.h*ch));"
                    + "tx.globalCompositeOperation='destination-in';tx.drawImage(mi,0,0,cw,ch);"
                    + "cx.drawImage(tc,0,0);cx.drawImage(oi,0,0,cw,ch);exp();};"
                    + "mi.onerror=function(){drawCover(cx,im,0,0,cw,ch);cx.drawImage(oi,0,0,cw,ch);exp();};mi.src=fm.hole.mask;}"
                    + "else{drawCover(cx,im,0,0,cw,ch);cx.drawImage(oi,0,0,cw,ch);exp();}};"
                    + "oi.onerror=function(){location.href='/file?p='+enc+'&dl=1';};oi.src=ov;};"
                    + "im.onerror=function(){location.href='/file?p='+enc+'&dl=1';};im.src='/file?p='+enc;}"
                    + "document.addEventListener('keydown',function(e){if(document.getElementById('lb').className!=='on')return;"
                    + "if(e.key==='Escape')cls();else if(e.key==='ArrowLeft')step(-1);else if(e.key==='ArrowRight')step(1);});"
                    + "function load(fresh){document.getElementById('cnt').textContent='Memuat...';"
                    + "var pCfg=fetch('/api/config').then(function(r){return r.json();}).then(function(c){activeFrame=(c&&c.frame)?c.frame:'none';}).catch(function(){activeFrame='none';});"
                    + "var pList=fetch(fresh?'/api/list?fresh=1':'/api/list').then(function(r){return r.json();}).then(function(d){items=d||[];});"
                    + "Promise.all([pCfg,pList]).then(function(){syncFrameMeta(function(){draw();if(document.getElementById('lb').className==='on')op(cur);});});}"
                    + "load(0);</script></body></html>";

    private static final String LIVE_HTML =
            "<!doctype html><html lang='id'><head><meta charset='utf-8'>"
                    + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                    + "<title>AlphaSim Live</title>"
                    + "<style>"
                    + "*{box-sizing:border-box}"
                    + "html,body{margin:0;height:100%;background:#000;color:#f5f5f5;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;overflow:hidden}"
                    + ".wrap{display:flex;flex-direction:column;height:100%}"
                    + ".bar{padding:10px 14px;background:#0e0e0e;border-bottom:1px solid #222;display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap}"
                    + ".left{display:flex;align-items:center;gap:10px;min-width:0}"
                    + ".brand{font-size:14px;font-weight:600;color:#fff;white-space:nowrap}"
                    + ".st{display:flex;align-items:center;gap:6px;font-size:12px;color:#b8b8b8;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}"
                    + ".dot{width:8px;height:8px;border-radius:50%;background:#555;flex-shrink:0}"
                    + ".dot.ok{background:#4ade80}.dot.warn{background:#fbbf24}.dot.err{background:#f87171}"
                    + ".acts{display:flex;gap:6px;flex-shrink:0}"
                    + ".btn{background:#191919;border:1px solid #303030;color:#e5e5e5;border-radius:6px;padding:6px 11px;font-size:12px;font-weight:500;cursor:pointer}"
                    + ".btn.on{background:#173326;border-color:#2f6f4f;color:#6ee7b7}"
                    + ".btn.pause{background:#3b1416;border-color:#992e33;color:#ff8a8e}"
                    + ".stage{flex:1;position:relative;display:flex;align-items:center;justify-content:center;background:#000;min-height:0}"
                    + ".stage img.lv{max-width:100%;max-height:100%;width:100%;height:100%;object-fit:contain;display:block}"
                    + ".stage img.fov{position:absolute;inset:0;width:100%;height:100%;object-fit:contain;pointer-events:none;z-index:2;display:none}"
                    + ".msg{position:absolute;bottom:14px;left:50%;transform:translateX(-50%);background:rgba(0,0,0,.72);color:#d4d4d4;font-size:12px;padding:6px 12px;border-radius:6px;max-width:92vw;text-align:center;display:none;z-index:3}"
                    + ".msg.on{display:block}"
                    + "</style></head><body><div class='wrap'>"
                    + "<div class='bar'><div class='left'><span class='brand'>AlphaSim Live</span>"
                    + "<span class='st'><span class='dot warn' id='dot'></span><span id='st'>Menghubungkan...</span></span></div>"
                    + "<div class='acts'>"
                    + "<button class='btn' id='bRun' onclick='toggleRun()'>Jeda</button>"
                    + "<button class='btn' id='bFov' onclick='toggleFov()'>Bingkai: OFF</button>"
                    + "<button class='btn' onclick='goFs()'>Layar Penuh</button>"
                    + "</div></div>"
                    + "<div class='stage' id='stage'><img id='img' class='lv' alt='Live View'>"
                    + "<img id='fov' class='fov' alt=''><div class='msg' id='msg'></div></div>"
                    + "</div><script>"
                    + "var run=true,tm=null,frameUrl='',showFov=false;"
                    + "function setUi(c,t,e){var d=document.getElementById('dot'),s=document.getElementById('st'),m=document.getElementById('msg');"
                    + "d.className='dot'+(c?' '+c:'');s.textContent=t;if(e){m.textContent=e;m.className='msg on';}else{m.className='msg';}}"
                    + "function startStream(){if(!run||document.hidden)return;setUi('ok','LIVE','');document.getElementById('img').src='/live/stream?t='+Date.now();}"
                    + "function stopStream(){document.getElementById('img').removeAttribute('src');if(tm){clearTimeout(tm);tm=null;}}"
                    + "function toggleRun(){run=!run;var b=document.getElementById('bRun');"
                    + "if(run){b.textContent='Jeda';b.className='btn';startStream();}"
                    + "else{b.textContent='Lanjut';b.className='btn pause';stopStream();setUi('','Dijeda','');}}"
                    + "function applyFov(){var f=document.getElementById('fov'),b=document.getElementById('bFov');"
                    + "if(showFov&&frameUrl){f.src=frameUrl;f.style.display='block';b.textContent='Bingkai: ON';b.className='btn on';}"
                    + "else{f.style.display='none';b.textContent='Bingkai: OFF';b.className='btn';}}"
                    + "function toggleFov(){showFov=!showFov;if(showFov&&!frameUrl){loadCfg(applyFov);}else{applyFov();}}"
                    + "function loadCfg(cb){fetch('/api/config').then(function(r){return r.json();}).then(function(c){"
                    + "var af=(c&&c.frame)?c.frame:'none';frameUrl=af.indexOf('custom:')===0?'/frame?f='+encodeURIComponent(af.slice(7)):'';if(cb)cb();}).catch(function(){if(cb)cb();});}"
                    + "function goFs(){var el=document.getElementById('stage');if(el&&el.requestFullscreen)el.requestFullscreen();else if(el&&el.webkitRequestFullscreen)el.webkitRequestFullscreen();}"
                    + "document.getElementById('img').onerror=function(){if(!run)return;"
                    + "fetch('/api/live/status').then(function(r){return r.json();}).then(function(st){if(!run)return;"
                    + "if(st&&st.paused)setUi('warn','Jeda: kamera memotret/rekam','');"
                    + "else if(st&&st.engine==='unsupported')setUi('err','Live View tidak didukung',st.error||'');"
                    + "else setUi('warn','Menyiapkan Live View...',st&&st.error?st.error:'');}).catch(function(){if(run)setUi('err','Koneksi terputus...','');});"
                    + "if(tm)clearTimeout(tm);tm=setTimeout(startStream,700);};"
                    + "document.addEventListener('visibilitychange',function(){if(document.hidden)stopStream();else if(run)startStream();});"
                    + "loadCfg();startStream();</script></body></html>";

    private static final byte[] INDEX_HTML_BYTES = utf8(INDEX_HTML);
    private static final byte[] LIVE_HTML_BYTES = utf8(LIVE_HTML);
    private static final byte[] VIDEO_THUMB_SVG_BYTES = utf8(VIDEO_THUMB_SVG);
    private static final byte[] RAW_THUMB_SVG_BYTES = utf8(RAW_THUMB_SVG);
    private static final byte[] PHOTO_THUMB_SVG_BYTES = utf8(PHOTO_THUMB_SVG);
}
