package com.alphasim.receiver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Foreground service that polls AlphaSim camera (/api/feed) and saves full-res .JPG
 * directly into a user-selected SAF directory or Pictures/<CustomFolder>/ with
 * HTTP 206 Range auto-resume, live Auto-Save ON/OFF toggle, and manual Save Pending support.
 */
public class SyncService extends Service {
    public static final String ACTION_START = "com.alphasim.receiver.START";
    public static final String ACTION_STOP = "com.alphasim.receiver.STOP";
    public static final String ACTION_SET_CONFIG = "com.alphasim.receiver.SET_CONFIG";
    public static final String ACTION_SAVE_PENDING = "com.alphasim.receiver.SAVE_PENDING";

    public static final String EXTRA_HOST = "host";
    public static final String EXTRA_PORT = "port";
    public static final String EXTRA_SYNC_EXISTING = "sync_existing";
    public static final String EXTRA_AUTO_SAVE = "auto_save";
    public static final String EXTRA_FOLDER = "folder";
    public static final String EXTRA_TREE_URI = "tree_uri";

    private static final String CHANNEL_ID = "alphasim_sync";
    private static final int NOTIF_ID = 1001;
    private static final String PREFS_NAME = "alphasim_receiver";
    private static final String KEY_SAVED = "saved_keys";
    private static final int MAX_SAVED_KEYS = 500;
    private static final int MAX_LOG_LINES = 50;
    private static final String ROUTE_SYNC_FEED = "/api/sync/feed";
    private static final String ROUTE_SYNC_FEED_LEGACY = "/api/feed";
    private static final String ROUTE_GALLERY_LIST = "/api/gallery/list";
    private static final String ROUTE_GALLERY_LIST_LEGACY = "/api/list";
    private static final int POLL_MS = 1200;

    public interface Listener {
        void onState(boolean running, String statusKind, String statusText,
                     int savedCount, int pendingCount, boolean autoSave,
                     String folderName, String treeUriStr, String latestFilePath, List<String> logs);
    }

    private static class FeedItem {
        final String relPath;
        final String name;
        final long size;

        FeedItem(String relPath, String name, long size) {
            this.relPath = relPath;
            this.name = name;
            this.size = size;
        }
    }

    private static volatile Listener sListener;
    private static volatile boolean sRunning;
    private static volatile String sStatusKind = "idle";
    private static volatile String sStatusText = "Berhenti";
    private static volatile int sSavedCount;
    private static volatile int sPendingCount;
    private static volatile boolean sAutoSave = true;
    private static volatile String sFolderName = "AlphaSim";
    private static volatile String sTreeUriStr = "";
    private static volatile boolean sFlushRequested;
    private static volatile String sLatestPreviewPath = "";
    private static volatile String sActiveHost = "";
    private static volatile int sActivePort = 8080;
    private static final ArrayDeque<String> sLogs = new ArrayDeque<String>(MAX_LOG_LINES);

    private volatile boolean workerRunning;
    private Thread workerThread;
    private final Set<String> savedKeys = new LinkedHashSet<String>();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    public static void setListener(Listener listener) {
        sListener = listener;
        emitSnapshot();
    }

    public static void clearLogs() {
        synchronized (sLogs) {
            sLogs.clear();
        }
        emitSnapshot();
    }

    public static void appendExternalLog(String msg) {
        if (msg == null || msg.isEmpty()) return;
        String line = "[" + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "] " + msg;
        synchronized (sLogs) {
            sLogs.addFirst(line);
            while (sLogs.size() > MAX_LOG_LINES) sLogs.removeLast();
        }
        emitSnapshot();
    }

    public static boolean isRunning() {
        return sRunning;
    }

    public static boolean isAutoSave() {
        return sAutoSave;
    }

    public static String getFolderName() {
        return sFolderName;
    }

    public static String getTreeUriStr() {
        return sTreeUriStr;
    }

    public static String getActiveHost() {
        return sActiveHost;
    }

    public static int getActivePort() {
        return sActivePort;
    }

    public static String sanitizeFolderName(String raw) {
        return sanitizeFolderName(raw, false);
    }

    public static String sanitizeFolderName(String raw, boolean allowEmpty) {
        if (raw == null) return allowEmpty ? "" : "AlphaSim";
        String cleaned = raw.trim().replace('\\', '/');
        while (cleaned.contains("..")) cleaned = cleaned.replace("..", "");
        StringBuilder sb = new StringBuilder();
        String[] parts = cleaned.split("/");
        for (String p : parts) {
            String t = p.trim().replaceAll("[^A-Za-z0-9._ -]", "");
            while (t.endsWith(".")) t = t.substring(0, t.length() - 1).trim();
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(t);
        }
        String res = sb.toString();
        if (res.isEmpty()) return allowEmpty ? "" : "AlphaSim";
        return res;
    }

    public static String formatSaveLocation(String treeUriStr, String subFolder) {
        String trimmedTree = safeTrim(treeUriStr);
        if (trimmedTree.isEmpty()) {
            return "Pictures/" + sanitizeFolderName(subFolder, false) + "/";
        }
        String base;
        try {
            Uri treeUri = Uri.parse(trimmedTree);
            String docId = null;
            try {
                docId = DocumentsContract.getTreeDocumentId(treeUri);
            } catch (Throwable ignored) {
            }
            if (docId == null || docId.isEmpty()) {
                docId = treeUri.getLastPathSegment();
            }
            if (docId != null && docId.startsWith("primary:")) {
                String rel = docId.substring(8);
                base = rel.isEmpty() ? "Internal" : ("Internal/" + rel);
            } else if (docId != null && docId.contains(":")) {
                int idx = docId.indexOf(':');
                String vol = docId.substring(0, idx);
                String rel = docId.substring(idx + 1);
                base = rel.isEmpty() ? ("Storage (" + vol + ")") : ("Storage (" + vol + ")/" + rel);
            } else {
                base = (docId == null || docId.isEmpty()) ? "Lokasi Custom" : docId;
            }
        } catch (Throwable t) {
            base = "Lokasi Custom";
        }
        while (base.endsWith("/") && base.length() > 1) {
            base = base.substring(0, base.length() - 1);
        }
        String sub = sanitizeFolderName(subFolder, true);
        return sub.isEmpty() ? (base + "/") : (base + "/" + sub + "/");
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static void emitSnapshot() {
        final Listener l = sListener;
        if (l == null) return;
        final boolean r = sRunning;
        final String k = sStatusKind;
        final String t = sStatusText;
        final int cnt = sSavedCount;
        final int pnd = sPendingCount;
        final boolean as = sAutoSave;
        final String fn = sFolderName;
        final String tree = sTreeUriStr;
        final String prev = sLatestPreviewPath;
        final List<String> logCopy;
        synchronized (sLogs) {
            logCopy = new ArrayList<String>(sLogs);
        }
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                l.onState(r, k, t, cnt, pnd, as, fn, tree, prev, logCopy);
            }
        });
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        loadPrefsAndSavedKeys();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSync();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_SET_CONFIG.equals(intent.getAction())) {
            boolean nextAuto = intent.getBooleanExtra(EXTRA_AUTO_SAVE, sAutoSave);
            String nextTree = intent.hasExtra(EXTRA_TREE_URI)
                    ? safeTrim(intent.getStringExtra(EXTRA_TREE_URI)) : sTreeUriStr;
            String nextFolder = intent.hasExtra(EXTRA_FOLDER)
                    ? sanitizeFolderName(intent.getStringExtra(EXTRA_FOLDER), !nextTree.isEmpty())
                    : sanitizeFolderName(sFolderName, !nextTree.isEmpty());
            boolean changedAuto = (nextAuto != sAutoSave);
            boolean changedLoc = !nextTree.equals(sTreeUriStr) || !nextFolder.equals(sFolderName);
            sAutoSave = nextAuto;
            sTreeUriStr = nextTree;
            sFolderName = nextFolder;
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                    .putBoolean("auto_save", sAutoSave)
                    .putString("save_tree_uri", sTreeUriStr)
                    .putString("save_folder", sFolderName)
                    .apply();
            if (changedAuto) addLog("Auto-Save diubah ke: " + (sAutoSave ? "ON" : "OFF"));
            if (changedLoc) addLog("Lokasi simpan diubah ke: " + formatSaveLocation(sTreeUriStr, sFolderName));
            if (sRunning) updateStateUi("idle", sPendingCount);
            else emitSnapshot();
            return sRunning ? START_STICKY : START_NOT_STICKY;
        }
        if (intent != null && ACTION_SAVE_PENDING.equals(intent.getAction())) {
            sFlushRequested = true;
            addLog("Menyimpan antrean foto tertunda...");
            emitSnapshot();
            return sRunning ? START_STICKY : START_NOT_STICKY;
        }

        SharedPreferences sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String host = intent != null ? intent.getStringExtra(EXTRA_HOST) : null;
        int port = intent != null ? intent.getIntExtra(EXTRA_PORT, 8080) : 8080;
        boolean syncExisting = intent != null && intent.getBooleanExtra(EXTRA_SYNC_EXISTING, false);
        sAutoSave = intent != null && intent.hasExtra(EXTRA_AUTO_SAVE)
                ? intent.getBooleanExtra(EXTRA_AUTO_SAVE, true)
                : sp.getBoolean("auto_save", true);
        sTreeUriStr = intent != null && intent.hasExtra(EXTRA_TREE_URI)
                ? safeTrim(intent.getStringExtra(EXTRA_TREE_URI))
                : safeTrim(sp.getString("save_tree_uri", ""));
        sFolderName = intent != null && intent.hasExtra(EXTRA_FOLDER)
                ? sanitizeFolderName(intent.getStringExtra(EXTRA_FOLDER), !sTreeUriStr.isEmpty())
                : sanitizeFolderName(sp.getString("save_folder", "AlphaSim"), !sTreeUriStr.isEmpty());
        if (host == null || host.trim().isEmpty()) {
            host = sp.getString("last_host", "192.168.122.1");
            port = sp.getInt("last_port", 8080);
        }
        host = host.trim();
        sActiveHost = host;
        sActivePort = port;
        sp.edit()
                .putString("last_host", host)
                .putInt("last_port", port)
                .putBoolean("auto_save", sAutoSave)
                .putString("save_tree_uri", sTreeUriStr)
                .putString("save_folder", sFolderName)
                .apply();

        Notification notif = buildNotification("Menghubungkan ke " + host + ":" + port + "...");
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, notif);
        }

        startSync(host, port, syncExisting);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopSync();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private synchronized void startSync(final String host, final int port, final boolean syncExisting) {
        stopWorkerLocked();
        sRunning = true;
        sPendingCount = 0;
        sFlushRequested = false;
        workerRunning = true;
        setStatus("warn", "Menghubungkan " + host + ":" + port + "...");
        addLog("Mulai sync → " + formatSaveLocation(sTreeUriStr, sFolderName)
                + " (Auto-Save: " + (sAutoSave ? "ON" : "OFF") + ")");
        workerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runLoop(host, port, syncExisting);
            }
        }, "alphasim-sync");
        workerThread.start();
    }

    private synchronized void stopSync() {
        sRunning = false;
        sPendingCount = 0;
        sFlushRequested = false;
        stopWorkerLocked();
        setStatus("idle", "Berhenti • " + sSavedCount + " JPG tersimpan");
        addLog("Sync dihentikan");
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
    }

    private void stopWorkerLocked() {
        workerRunning = false;
        Thread t = workerThread;
        workerThread = null;
        if (t != null) {
            t.interrupt();
        }
    }

    private void runLoop(String host, int port, boolean syncExisting) {
        String base = "http://" + host + ":" + port;
        long seq = 0L;
        boolean inited = false;
        ArrayDeque<FeedItem> pending = new ArrayDeque<FeedItem>();
        Set<String> queuedKeys = new HashSet<String>();
        String lastState = "";

        while (workerRunning) {
            try {
                if (!inited) {
                    JSONObject feed = getJsonWithFallback(base + ROUTE_SYNC_FEED + "?init=1", base + ROUTE_SYNC_FEED_LEGACY + "?init=1");
                    seq = feed.optLong("seq", 0L);
                    inited = true;
                    String st = feed.optString("state", "idle");
                    addLog("Terhubung ke kamera (seq=" + seq + ", state=" + st + ")");
                    if (syncExisting) {
                        JSONArray list = getJsonArrayWithFallback(base + ROUTE_GALLERY_LIST + "?fresh=1", base + ROUTE_GALLERY_LIST_LEGACY + "?fresh=1");
                        int added = 0;
                        for (int i = list.length() - 1; i >= 0; i--) {
                            JSONObject o = list.optJSONObject(i);
                            if (o == null || !"photo".equals(o.optString("k"))) continue;
                            FeedItem fi = new FeedItem(o.optString("p"), o.optString("n"), o.optLong("s", 0L));
                            String key = fi.relPath + ":" + fi.size;
                            if (!isAlreadySaved(key) && queuedKeys.add(key)) {
                                pending.addLast(fi);
                                added++;
                            }
                        }
                        if (added > 0) addLog("Antre " + added + " foto JPG lama");
                    }
                    sPendingCount = pending.size();
                    lastState = st;
                    updateStateUi(st, pending.size());
                } else {
                    JSONObject feed = getJsonWithFallback(base + ROUTE_SYNC_FEED + "?since=" + seq, base + ROUTE_SYNC_FEED_LEGACY + "?since=" + seq);
                    long nextSeq = feed.optLong("seq", seq);
                    if (nextSeq >= seq) seq = nextSeq;
                    String st = feed.optString("state", "idle");
                    JSONArray items = feed.optJSONArray("items");
                    if (items != null) {
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject o = items.optJSONObject(i);
                            if (o == null || !"photo".equals(o.optString("k"))) continue;
                            FeedItem fi = new FeedItem(o.optString("p"), o.optString("n"), o.optLong("s", 0L));
                            String key = fi.relPath + ":" + fi.size;
                            if (!isAlreadySaved(key) && queuedKeys.add(key)) {
                                pending.addLast(fi);
                                addLog("Foto baru: " + fi.name + " (" + fmtSize(fi.size) + ")");
                            }
                        }
                    }
                    sPendingCount = pending.size();
                    if (!st.equals(lastState) || !pending.isEmpty()) {
                        lastState = st;
                        updateStateUi(st, pending.size());
                    }
                }

                boolean canSaveNow = sAutoSave || sFlushRequested;
                while (workerRunning && !pending.isEmpty() && canSaveNow) {
                    JSONObject stCheck = getJsonWithFallback(base + ROUTE_SYNC_FEED + "?since=" + seq, base + ROUTE_SYNC_FEED_LEGACY + "?since=" + seq);
                    long nextSeq = stCheck.optLong("seq", seq);
                    if (nextSeq >= seq) seq = nextSeq;
                    JSONArray more = stCheck.optJSONArray("items");
                    if (more != null) {
                        for (int i = 0; i < more.length(); i++) {
                            JSONObject o = more.optJSONObject(i);
                            if (o == null || !"photo".equals(o.optString("k"))) continue;
                            FeedItem fi = new FeedItem(o.optString("p"), o.optString("n"), o.optLong("s", 0L));
                            String key = fi.relPath + ":" + fi.size;
                            if (!isAlreadySaved(key) && queuedKeys.add(key)) {
                                pending.addLast(fi);
                                addLog("Foto baru: " + fi.name + " (" + fmtSize(fi.size) + ")");
                            }
                        }
                    }
                    sPendingCount = pending.size();
                    String st = stCheck.optString("state", "idle");
                    if ("paused_shooting".equals(st) || "paused_battery".equals(st) || "off".equals(st)) {
                        lastState = st;
                        updateStateUi(st, pending.size());
                        break;
                    }
                    FeedItem cur = pending.peekFirst();
                    if (cur == null) break;
                    String curTree = sTreeUriStr;
                    String curFolder = sFolderName;
                    String destLabel = formatSaveLocation(curTree, curFolder);
                    setStatus("ok", "Menyimpan " + cur.name + " → " + destLabel);
                    int res = downloadAndSaveJpeg(base, cur, curTree, curFolder, destLabel);
                    if (res == 1) {
                        pending.pollFirst();
                        sPendingCount = pending.size();
                        markSaved(cur.relPath + ":" + cur.size);
                        sSavedCount++;
                        updateStateUi("idle", pending.size());
                    } else if (res == 2) {
                        pending.pollFirst();
                        sPendingCount = pending.size();
                        addLog("Lewati " + cur.name + " (tidak tersedia)");
                    } else {
                        break;
                    }
                    canSaveNow = sAutoSave || sFlushRequested;
                }
                if (pending.isEmpty()) {
                    sFlushRequested = false;
                }
            } catch (Exception e) {
                if (!workerRunning) break;
                if (!"offline".equals(lastState)) {
                    lastState = "offline";
                    addLog("Menunggu koneksi kamera...");
                }
                setStatus("err", "Offline • menunggu " + host + ":" + port);
            }
            sleepQuiet(POLL_MS);
        }
    }

    private void updateStateUi(String state, int queued) {
        String suffix = sSavedCount + " JPG disimpan";
        if (queued > 0) {
            suffix += sAutoSave ? (" • antre " + queued) : (" • " + queued + " menunggu");
        }
        if ("paused_shooting".equals(state)) {
            setStatus("warn", "Kamera memotret (jeda) • " + suffix);
        } else if ("paused_battery".equals(state)) {
            setStatus("err", "Baterai kamera <15% (jeda) • " + suffix);
        } else if ("off".equals(state)) {
            setStatus("idle", "Auto-Sync Off di kamera • " + suffix);
        } else if (!sAutoSave) {
            setStatus("warn", "Manual Mode (Auto-Save OFF) • " + suffix);
        } else {
            setStatus("ok", "Auto-Save ON • " + suffix);
        }
    }

    private int downloadAndSaveJpeg(String base, FeedItem item, String treeUriStr,
                                    String folderName, String destLabel) {
        String safeName = sanitizeName(item.name);
        File partFile = new File(getCacheDir(), safeName + ".part");
        long offset = partFile.exists() ? partFile.length() : 0L;
        if (item.size > 0L && offset > item.size) {
            partFile.delete();
            offset = 0L;
        }
        HttpURLConnection conn = null;
        try {
            if (item.size <= 0L || offset < item.size) {
                String encoded = URLEncoder.encode(item.relPath, "UTF-8");
                URL url = new URL(base + "/file?p=" + encoded + "&dl=1&sync=1");
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("Connection", "close");
                if (offset > 0L) {
                    conn.setRequestProperty("Range", "bytes=" + offset + "-");
                }
                int code = conn.getResponseCode();
                if (code == 503) return 0;
                if (code == 403 || code == 404) {
                    partFile.delete();
                    return 2;
                }
                if (code == 416) {
                    if (!(item.size > 0L && partFile.length() == item.size)) {
                        partFile.delete();
                        return 0;
                    }
                } else if (code == 206 || code == 200) {
                    boolean append = (code == 206 && offset > 0L);
                    if (!append) offset = 0L;
                    long expectedTotal = item.size;
                    if (code == 200 && conn.getContentLengthLong() > 0L) {
                        expectedTotal = conn.getContentLengthLong();
                    }
                    InputStream in = new BufferedInputStream(conn.getInputStream(), 32768);
                    FileOutputStream fos = new FileOutputStream(partFile, append);
                    byte[] buf = new byte[32768];
                    long written = offset;
                    try {
                        int r;
                        while (workerRunning && (r = in.read(buf)) > 0) {
                            fos.write(buf, 0, r);
                            written += r;
                        }
                        fos.flush();
                    } finally {
                        try { fos.close(); } catch (IOException ignored) {}
                        try { in.close(); } catch (IOException ignored) {}
                    }
                    if (!workerRunning) return 0;
                    if (expectedTotal > 0L && written != expectedTotal) return 0;
                } else {
                    return 0;
                }
            }

            if (!partFile.exists() || partFile.length() == 0L) return 0;
            boolean ok;
            if (treeUriStr != null && !treeUriStr.isEmpty()) {
                ok = saveToSafTree(partFile, safeName, Uri.parse(treeUriStr), folderName);
            } else {
                ok = saveToPicturesFolder(partFile, safeName, folderName);
            }
            if (!ok) {
                addLog("Gagal simpan ke " + destLabel + safeName);
                return 0;
            }
            File prevFile = new File(getCacheDir(), "latest_preview.jpg");
            if (prevFile.exists()) prevFile.delete();
            if (partFile.renameTo(prevFile)) {
                sLatestPreviewPath = prevFile.getAbsolutePath();
            } else {
                partFile.delete();
            }
            addLog("✓ " + destLabel + safeName + " (" + fmtSize(item.size) + ")");
            return 1;
        } catch (IOException e) {
            return 0;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private boolean saveToSafTree(File srcFile, String fileName, Uri treeUri, String subFolder) {
        ContentResolver cr = getContentResolver();
        Uri fileDocUri = null;
        try {
            String curDocId = DocumentsContract.getTreeDocumentId(treeUri);
            String cleanSub = sanitizeFolderName(subFolder, true);
            if (!cleanSub.isEmpty()) {
                String[] parts = cleanSub.split("/");
                for (String seg : parts) {
                    if (seg.isEmpty()) continue;
                    String existingDirId = findChildDocumentId(cr, treeUri, curDocId, seg, true, -1L);
                    if (existingDirId != null) {
                        curDocId = existingDirId;
                    } else {
                        Uri parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, curDocId);
                        Uri createdDir = DocumentsContract.createDocument(
                                cr, parentDocUri, DocumentsContract.Document.MIME_TYPE_DIR, seg);
                        if (createdDir == null) return false;
                        curDocId = DocumentsContract.getDocumentId(createdDir);
                    }
                }
            }

            String sameFileId = findChildDocumentId(cr, treeUri, curDocId, fileName, false, srcFile.length());
            if (sameFileId != null) {
                return true;
            }

            Uri parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, curDocId);
            fileDocUri = DocumentsContract.createDocument(cr, parentDocUri, "image/jpeg", fileName);
            if (fileDocUri == null) return false;

            OutputStream out = cr.openOutputStream(fileDocUri, "w");
            if (out == null) {
                out = cr.openOutputStream(fileDocUri);
            }
            if (out == null) {
                DocumentsContract.deleteDocument(cr, fileDocUri);
                return false;
            }
            copyFileToStream(srcFile, out);

            if (curDocId != null && curDocId.startsWith("primary:")) {
                String rel = curDocId.substring(8);
                File realDir = rel.isEmpty()
                        ? Environment.getExternalStorageDirectory()
                        : new File(Environment.getExternalStorageDirectory(), rel);
                File realFile = new File(realDir, fileName);
                if (realFile.exists()) {
                    MediaScannerConnection.scanFile(
                            this, new String[]{realFile.getAbsolutePath()}, new String[]{"image/jpeg"}, null);
                }
            }
            return true;
        } catch (SecurityException e) {
            if (fileDocUri != null) {
                try { DocumentsContract.deleteDocument(cr, fileDocUri); } catch (Throwable ignored) {}
            }
            addLog("Izin lokasi simpan hilang — pilih ulang di tab SETUP");
            return false;
        } catch (Exception e) {
            if (fileDocUri != null) {
                try { DocumentsContract.deleteDocument(cr, fileDocUri); } catch (Throwable ignored) {}
            }
            return false;
        }
    }

    private static String findChildDocumentId(ContentResolver cr, Uri treeUri, String parentDocId,
                                              String targetName, boolean wantDir, long matchSize) {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] proj = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
        };
        Cursor c = null;
        try {
            c = cr.query(childrenUri, proj, null, null, null);
            if (c == null) return null;
            while (c.moveToNext()) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? -1L : c.getLong(3);
                if (id == null || name == null) continue;
                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                if (isDir != wantDir) continue;
                if (!targetName.equalsIgnoreCase(name)) continue;
                if (!wantDir && matchSize >= 0L && size != matchSize) continue;
                return id;
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    private boolean saveToPicturesFolder(File srcFile, String fileName, String folderName) {
        String safeFolder = sanitizeFolderName(folderName);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + safeFolder);
            cv.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) return false;
            try {
                OutputStream out = cr.openOutputStream(uri);
                if (out == null) {
                    cr.delete(uri, null, null);
                    return false;
                }
                copyFileToStream(srcFile, out);
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                cr.update(uri, done, null, null);
                return true;
            } catch (IOException e) {
                try { cr.delete(uri, null, null); } catch (Throwable ignored) {}
                return false;
            }
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), safeFolder);
            if (!dir.exists() && !dir.mkdirs()) return false;
            File target = uniqueTargetFile(dir, fileName, srcFile.length());
            File tmp = new File(dir, "." + target.getName() + ".tmp");
            try {
                OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp), 32768);
                copyFileToStream(srcFile, out);
                if (target.exists() && target.length() == tmp.length()) {
                    tmp.delete();
                } else if (!tmp.renameTo(target)) {
                    tmp.delete();
                    return false;
                }
                MediaScannerConnection.scanFile(this, new String[]{target.getAbsolutePath()}, new String[]{"image/jpeg"}, null);
                return true;
            } catch (IOException e) {
                tmp.delete();
                return false;
            }
        }
    }

    private static File uniqueTargetFile(File dir, String name, long size) {
        File f = new File(dir, name);
        if (!f.exists() || f.length() == size) return f;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : ".JPG";
        for (int i = 2; i < 999; i++) {
            File alt = new File(dir, stem + "_" + i + ext);
            if (!alt.exists() || alt.length() == size) return alt;
        }
        return f;
    }

    private static void copyFileToStream(File src, OutputStream out) throws IOException {
        FileInputStream in = new FileInputStream(src);
        byte[] buf = new byte[32768];
        try {
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            out.flush();
        } finally {
            try { in.close(); } catch (IOException ignored) {}
            try { out.close(); } catch (IOException ignored) {}
        }
    }

    private JSONObject getJsonWithFallback(String primaryUrl, String fallbackUrl) throws Exception {
        try {
            return new JSONObject(getText(primaryUrl));
        } catch (IOException e) {
            if ("HTTP 404".equals(e.getMessage())) {
                return new JSONObject(getText(fallbackUrl));
            }
            throw e;
        }
    }

    private JSONArray getJsonArrayWithFallback(String primaryUrl, String fallbackUrl) throws Exception {
        try {
            return new JSONArray(getText(primaryUrl));
        } catch (IOException e) {
            if ("HTTP 404".equals(e.getMessage())) {
                return new JSONArray(getText(fallbackUrl));
            }
            throw e;
        }
    }

    private String getText(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Connection", "close");
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            InputStream in = new BufferedInputStream(conn.getInputStream(), 8192);
            ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
            byte[] buf = new byte[4096];
            int r;
            while ((r = in.read(buf)) > 0) baos.write(buf, 0, r);
            in.close();
            return baos.toString("UTF-8");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void loadPrefsAndSavedKeys() {
        savedKeys.clear();
        SharedPreferences sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        sAutoSave = sp.getBoolean("auto_save", true);
        sTreeUriStr = safeTrim(sp.getString("save_tree_uri", ""));
        sFolderName = sanitizeFolderName(sp.getString("save_folder", "AlphaSim"), !sTreeUriStr.isEmpty());
        String raw = sp.getString(KEY_SAVED, "");
        if (raw != null && !raw.isEmpty()) {
            for (String line : raw.split("\n")) {
                if (!line.isEmpty()) savedKeys.add(line);
            }
        }
    }

    private boolean isAlreadySaved(String key) {
        synchronized (savedKeys) {
            return savedKeys.contains(key);
        }
    }

    private void markSaved(String key) {
        StringBuilder sb = new StringBuilder();
        synchronized (savedKeys) {
            savedKeys.remove(key);
            savedKeys.add(key);
            while (savedKeys.size() > MAX_SAVED_KEYS) {
                String first = savedKeys.iterator().next();
                savedKeys.remove(first);
            }
            for (String k : savedKeys) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(k);
            }
        }
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putString(KEY_SAVED, sb.toString()).apply();
    }

    private void setStatus(String kind, String text) {
        sStatusKind = kind;
        sStatusText = text;
        updateNotification(text);
        emitSnapshot();
    }

    private void addLog(String msg) {
        String line = "[" + timeFmt.format(new Date()) + "] " + msg;
        synchronized (sLogs) {
            sLogs.addFirst(line);
            while (sLogs.size() > MAX_LOG_LINES) sLogs.removeLast();
        }
        emitSnapshot();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "AlphaSim Auto-Sync", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Transfer foto JPG dari kamera ke lokasi pilihan di HP");
                nm.createNotificationChannel(ch);
            }
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, ReceiverActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int piFlags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle("AlphaSim Receiver")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void updateNotification(String text) {
        if (!sRunning) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification(text));
        } catch (Throwable ignored) {
        }
    }

    private static String sanitizeName(String name) {
        String n = (name == null || name.isEmpty()) ? "photo.jpg" : new File(name).getName();
        n = n.replaceAll("[^A-Za-z0-9._-]", "_");
        return n.isEmpty() ? "photo.jpg" : n;
    }

    private static String fmtSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1048576L) return (bytes / 1024L) + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
