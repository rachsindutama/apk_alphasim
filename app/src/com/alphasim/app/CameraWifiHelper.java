package com.alphasim.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import com.sony.wifi.direct.DirectConfiguration;
import com.sony.wifi.direct.DirectError;
import com.sony.wifi.direct.DirectManager;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * Dual-mode Wi-Fi manager for Sony A7II (Android 2.3.7 / API 10):
 * - MODE_HOTSPOT: Camera acts as Wi-Fi Direct Group Owner (DirectManager.startGo).
 * - MODE_LAN: Connects to camera's saved Wi-Fi LAN / phone hotspot via WifiManager.
 */
public class CameraWifiHelper {
    public static final int MODE_OFF = 0;
    public static final int MODE_HOTSPOT = 1;
    public static final int MODE_LAN = 2;

    public interface Listener {
        void onStateChanged(int mode, boolean ready, String status, String ssid, String password, String ip);

        void onLog(String msg);
    }

    private final Context ctx;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object wifiLock = new Object();
    private WifiManager wifiManager;
    private DirectManager directManager;
    private BroadcastReceiver receiver;
    private boolean receiverRegistered;

    private volatile int mode = MODE_OFF;
    private volatile int gen;
    private volatile boolean ready;
    private volatile boolean groupCreated;
    private volatile boolean groupFailed;
    private volatile int groupErrorCode;
    private volatile String status = "Stopped";
    private volatile String ssid = "-";
    private volatile String password = "-";
    private volatile String ip = "";
    private volatile String directIfName = "";

    public CameraWifiHelper(Context context, Listener listener) {
        this.ctx = context.getApplicationContext();
        this.listener = listener;
        try {
            this.wifiManager = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
        } catch (Throwable ignored) {
        }
        try {
            this.directManager = (DirectManager) ctx.getSystemService(DirectManager.WIFI_DIRECT_SERVICE);
        } catch (Throwable ignored) {
        }
    }

    public int getMode() {
        return mode;
    }

    public boolean isReady() {
        return ready;
    }

    public String getStatus() {
        return status;
    }

    public String getSsid() {
        return ssid;
    }

    public String getPassword() {
        return password;
    }

    public String getIp() {
        return ip;
    }

    public synchronized void startHotspot() {
        final int myGen = ++gen;
        mode = MODE_HOTSPOT;
        ready = false;
        groupCreated = false;
        groupFailed = false;
        groupErrorCode = 0;
        status = "Enabling Wi-Fi...";
        ssid = "-";
        password = "-";
        ip = "";
        directIfName = "";
        unregisterDirectReceiver();
        registerDirectReceiver();
        notifyState();

        new Thread(new Runnable() {
            public void run() {
                synchronized (wifiLock) {
                    runHotspotSequence(myGen);
                }
            }
        }, "wifi-hotspot-start").start();
    }

    public synchronized void startLan() {
        final int myGen = ++gen;
        mode = MODE_LAN;
        ready = false;
        groupCreated = false;
        groupFailed = false;
        groupErrorCode = 0;
        status = "Connecting Wi-Fi LAN...";
        ssid = "-";
        password = "(Saved Wi-Fi)";
        ip = "";
        directIfName = "";
        unregisterDirectReceiver();
        notifyState();

        new Thread(new Runnable() {
            public void run() {
                synchronized (wifiLock) {
                    runLanSequence(myGen);
                }
            }
        }, "wifi-lan-start").start();
    }

    public synchronized void stop() {
        final int myGen = ++gen;
        mode = MODE_OFF;
        ready = false;
        groupCreated = false;
        groupFailed = false;
        groupErrorCode = 0;
        status = "Stopped";
        ssid = "-";
        password = "-";
        ip = "";
        directIfName = "";
        unregisterDirectReceiver();
        notifyState();

        new Thread(new Runnable() {
            public void run() {
                synchronized (wifiLock) {
                    if (myGen != gen || mode != MODE_OFF) return;
                    DirectManager dm = directManager;
                    if (dm != null) {
                        try { dm.removeGroup(); } catch (Throwable ignored) {}
                        try { dm.setDirectEnabled(false); } catch (Throwable ignored) {}
                    }
                    WifiManager wm = wifiManager;
                    if (wm != null) {
                        try { wm.setWifiEnabled(false); } catch (Throwable ignored) {}
                    }
                }
            }
        }, "wifi-stop").start();
    }

    public void refreshInfo() {
        final int curMode = mode;
        if (curMode == MODE_OFF) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) {
                }
                if (curMode != mode) return;
                if (curMode == MODE_HOTSPOT) {
                    readDirectConfig();
                    String found = findLocalIp(true, directIfName);
                    if (curMode != mode) return;
                    if (found != null && found.length() > 0) {
                        ip = found;
                        ready = true;
                        status = "Hotspot Ready";
                    }
                    notifyState();
                } else if (curMode == MODE_LAN) {
                    String found = readLanIp();
                    if (curMode != mode) return;
                    if (found != null && found.length() > 0) {
                        ip = found;
                        ready = true;
                        status = "LAN Ready";
                    }
                    notifyState();
                }
            }
        }, "wifi-refresh").start();
    }

    private void runHotspotSequence(int myGen) {
        if (wifiManager == null) {
            try {
                wifiManager = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            } catch (Throwable t) {
                emitLog("getSystemService(wifi) failed: " + t);
            }
        }
        if (wifiManager == null) {
            if (myGen == gen) {
                status = "Wi-Fi unavailable";
                notifyState();
            }
            return;
        }

        // Stage 1: Wait until Wi-Fi radio is truly ENABLED
        int ws = safeWifiState();
        if (ws != WifiManager.WIFI_STATE_ENABLED) {
            try {
                boolean ok = wifiManager.setWifiEnabled(true);
                emitLog("setWifiEnabled(true)=" + ok + " prevState=" + ws);
            } catch (Throwable t) {
                emitLog("setWifiEnabled(true) failed: " + t);
            }
            if (!waitForWifiEnabled(myGen, 12000L)) {
                if (myGen == gen) {
                    status = "Wi-Fi failed (cek Airplane Mode)";
                    emitLog("Wi-Fi enable timeout state=" + safeWifiState());
                    notifyState();
                }
                return;
            }
        }
        if (myGen != gen) return;

        // Stage 2: Acquire DirectManager & wait until DIRECT_STATE_ENABLED
        if (directManager == null) {
            try {
                directManager = (DirectManager) ctx.getSystemService(DirectManager.WIFI_DIRECT_SERVICE);
            } catch (Throwable t) {
                emitLog("getSystemService(wifi-direct) failed: " + t);
            }
        }
        if (directManager == null) {
            if (myGen == gen) {
                status = "Wi-Fi Direct unavailable";
                notifyState();
            }
            return;
        }

        if (myGen == gen) {
            status = "Enabling Wi-Fi Direct...";
            notifyState();
        }
        if (!isDirectReady()) {
            try {
                boolean en = directManager.setDirectEnabled(true);
                emitLog("setDirectEnabled(true)=" + en + " prevState=" + safeDirectStateStr());
            } catch (Throwable t) {
                emitLog("setDirectEnabled(true) failed: " + t);
            }
            if (!waitForDirectEnabled(myGen, 12000L)) {
                if (myGen == gen) {
                    status = "Direct enable failed";
                    emitLog("Direct enable timeout state=" + safeDirectStateStr());
                    notifyState();
                }
                return;
            }
        }
        if (myGen != gen) return;

        // Stage 3: Reuse already-active GO if present, else try saved netId -> PERSISTENT_GO -> TEMPORARY_GO
        if (myGen == gen) {
            status = "Starting Hotspot...";
            notifyState();
        }
        readDirectConfig();
        String existingIp = findLocalIp(true, directIfName);
        if (existingIp != null && existingIp.length() > 0 && hasValidDirectConfig()) {
            ip = existingIp;
            ready = true;
            status = "Hotspot Ready";
            emitLog("hotspot already active ssid=" + ssid + " ip=" + ip + " if=" + directIfName);
            notifyState();
            return;
        }

        List<Integer> candidates = buildGoCandidates();
        boolean goStarted = false;
        for (int ci = 0; ci < candidates.size() && myGen == gen; ci++) {
            int arg = candidates.get(ci);
            groupCreated = false;
            groupFailed = false;
            groupErrorCode = 0;
            boolean callOk = false;
            try {
                callOk = directManager.startGo(arg);
                emitLog("startGo(" + arg + ")=" + callOk);
            } catch (Throwable t) {
                emitLog("startGo(" + arg + ") threw: " + t);
            }
            if (!callOk) {
                continue;
            }
            // Wait up to 5s to see if GROUP_CREATE_SUCCESS or IP arrives, or GROUP_CREATE_FAILURE fires
            for (int w = 0; w < 25 && myGen == gen; w++) {
                readDirectConfig();
                String checkIp = findLocalIp(true, directIfName);
                if (groupCreated || (checkIp != null && checkIp.length() > 0)) {
                    goStarted = true;
                    break;
                }
                if (groupFailed) {
                    break;
                }
                sleepQuiet(200);
            }
            if (goStarted) {
                break;
            }
            if (groupFailed && myGen == gen) {
                emitLog("startGo(" + arg + ") failed err=" + safeDirectErrStr(groupErrorCode));
                if (ci + 1 < candidates.size()) {
                    groupFailed = false;
                    try { directManager.removeGroup(); } catch (Throwable ignored) {}
                    sleepQuiet(400);
                }
            } else {
                // No failure broadcast yet; give Stage 4 a full chance to collect IP
                goStarted = true;
                break;
            }
        }
        if (myGen != gen) return;

        // Stage 4: Wait for IP address & SSID/Password
        if (myGen == gen) {
            status = "Waiting for Hotspot IP...";
            notifyState();
        }
        for (int i = 0; i < 40 && myGen == gen; i++) {
            readDirectConfig();
            String foundIp = findLocalIp(true, directIfName);
            if (foundIp != null && foundIp.length() > 0) {
                ip = foundIp;
                ready = true;
                status = "Hotspot Ready";
                emitLog("hotspot ready ssid=" + ssid + " ip=" + ip + " if=" + directIfName);
                notifyState();
                return;
            }
            if (groupFailed && i >= 4) {
                break;
            }
            sleepQuiet(500);
        }
        if (myGen == gen) {
            status = groupFailed
                    ? "Hotspot err: " + safeDirectErrStr(groupErrorCode)
                    : "Hotspot timeout (try LAN)";
            emitLog("hotspot fail status=" + status
                    + " wifi=" + safeWifiState()
                    + " direct=" + safeDirectStateStr()
                    + " if=" + directIfName
                    + " ip=" + findLocalIp(true, directIfName));
            notifyState();
        }
    }

    private void runLanSequence(int myGen) {
        if (directManager != null && isDirectReady()) {
            try { directManager.removeGroup(); } catch (Throwable ignored) {}
            try { directManager.setDirectEnabled(false); } catch (Throwable ignored) {}
            for (int i = 0; i < 15 && myGen == gen; i++) {
                if (directManager.getDirectState() == DirectManager.DIRECT_STATE_DISABLED) break;
                sleepQuiet(200);
            }
        }
        if (myGen != gen) return;

        if (wifiManager == null) {
            try {
                wifiManager = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            } catch (Throwable ignored) {
            }
        }
        if (wifiManager == null) {
            if (myGen == gen) {
                status = "Wi-Fi service unavailable";
                notifyState();
            }
            return;
        }
        if (safeWifiState() != WifiManager.WIFI_STATE_ENABLED) {
            try {
                wifiManager.setWifiEnabled(true);
            } catch (Throwable t) {
                emitLog("LAN setWifiEnabled(true) failed: " + t);
            }
            if (!waitForWifiEnabled(myGen, 12000L)) {
                if (myGen == gen) {
                    status = "Wi-Fi failed (cek Airplane Mode)";
                    notifyState();
                }
                return;
            }
        }
        if (myGen != gen) return;

        try {
            wifiManager.reconnect();
        } catch (Throwable t) {
            emitLog("LAN reconnect failed: " + t);
        }

        for (int i = 0; i < 40 && myGen == gen; i++) {
            String foundIp = readLanIp();
            if (foundIp != null && foundIp.length() > 0) {
                ip = foundIp;
                ready = true;
                status = "LAN Ready";
                emitLog("LAN ready ssid=" + ssid + " ip=" + ip);
                notifyState();
                return;
            }
            sleepQuiet(500);
        }
        if (myGen == gen) {
            status = "Set Wi-Fi AP in Sony menu first";
            notifyState();
        }
    }

    @SuppressWarnings("rawtypes")
    private List<Integer> buildGoCandidates() {
        List<Integer> out = new ArrayList<Integer>(3);
        try {
            List list = directManager.getConfigurations();
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    Object o = list.get(i);
                    if (o instanceof DirectConfiguration) {
                        int id = ((DirectConfiguration) o).getNetworkId();
                        if (id >= 0) {
                            out.add(id);
                            break;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            emitLog("getConfigurations failed: " + t);
        }
        out.add(DirectManager.PERSISTENT_GO);
        out.add(DirectManager.TEMPORARY_GO);
        return out;
    }

    private boolean waitForWifiEnabled(int myGen, long timeoutMs) {
        int steps = Math.max(1, (int) (timeoutMs / 200L));
        for (int i = 0; i < steps && myGen == gen; i++) {
            if (safeWifiState() == WifiManager.WIFI_STATE_ENABLED) return true;
            sleepQuiet(200);
        }
        return safeWifiState() == WifiManager.WIFI_STATE_ENABLED;
    }

    private boolean waitForDirectEnabled(int myGen, long timeoutMs) {
        int steps = Math.max(1, (int) (timeoutMs / 200L));
        for (int i = 0; i < steps && myGen == gen; i++) {
            if (isDirectReady()) return true;
            sleepQuiet(200);
        }
        return isDirectReady();
    }

    private boolean isDirectReady() {
        if (directManager == null) return false;
        try {
            if (directManager.isDirectEnabled()) return true;
        } catch (Throwable ignored) {
        }
        try {
            return directManager.getDirectState() == DirectManager.DIRECT_STATE_ENABLED;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private int safeWifiState() {
        if (wifiManager == null) return WifiManager.WIFI_STATE_UNKNOWN;
        try {
            return wifiManager.getWifiState();
        } catch (Throwable ignored) {
            return WifiManager.WIFI_STATE_UNKNOWN;
        }
    }

    private String safeDirectStateStr() {
        if (directManager == null) return "null";
        try {
            int st = directManager.getDirectState();
            return st + "(" + directManager.getDirectStateStr(st) + ")";
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private static String safeDirectErrStr(int code) {
        try {
            String s = DirectError.getErrorStr(code);
            if (s != null && s.length() > 0) return s + "(" + code + ")";
        } catch (Throwable ignored) {
        }
        return "code " + code;
    }

    private boolean hasValidDirectConfig() {
        return ssid != null && ssid.length() > 0 && !"-".equals(ssid);
    }

    @SuppressWarnings("rawtypes")
    private void readDirectConfig() {
        if (directManager == null) return;
        try {
            DirectConfiguration cfg = directManager.getCurrentConfiguration();
            if (cfg == null) {
                List list = directManager.getConfigurations();
                if (list != null && !list.isEmpty() && list.get(0) instanceof DirectConfiguration) {
                    cfg = (DirectConfiguration) list.get(0);
                }
            }
            applyDirectConfig(cfg);
        } catch (Throwable ignored) {
        }
    }

    private void applyDirectConfig(DirectConfiguration cfg) {
        if (cfg == null) return;
        try {
            String s = cfg.getSsid();
            if (s != null && s.length() > 0) ssid = s;
        } catch (Throwable ignored) {
        }
        try {
            String p = cfg.getPreSharedKey();
            if (p != null && p.length() > 0) password = p;
        } catch (Throwable ignored) {
        }
        try {
            String ifn = cfg.getIfName();
            if (ifn != null && ifn.length() > 0) directIfName = ifn;
        } catch (Throwable ignored) {
        }
    }

    private String readLanIp() {
        if (wifiManager != null) {
            try {
                WifiInfo info = wifiManager.getConnectionInfo();
                if (info != null) {
                    String s = info.getSSID();
                    if (s != null && s.length() > 0) ssid = s;
                    int raw = info.getIpAddress();
                    if (raw != 0) {
                        return (raw & 0xFF) + "."
                                + ((raw >> 8) & 0xFF) + "."
                                + ((raw >> 16) & 0xFF) + "."
                                + ((raw >> 24) & 0xFF);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return findLocalIp(false, "");
    }

    private static String findLocalIp(boolean preferDirect, String prefIfName) {
        String p2pMatch = null;
        String wlanMatch = null;
        String fallback = null;
        String wantIf = prefIfName == null ? "" : prefIfName.toLowerCase();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase();
                if (name.startsWith("lo")) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
                    String host = addr.getHostAddress();
                    if (host == null || host.length() == 0 || host.startsWith("0.") || host.startsWith("127.")) continue;
                    if (wantIf.length() > 0 && name.equals(wantIf)) {
                        return host;
                    }
                    if (preferDirect && (name.contains("p2p") || host.startsWith("192.168.122."))) {
                        if (p2pMatch == null) p2pMatch = host;
                    } else if (!preferDirect && (name.startsWith("wl") || name.contains("wlan"))) {
                        if (wlanMatch == null) wlanMatch = host;
                    }
                    if (fallback == null) fallback = host;
                }
            }
        } catch (Throwable ignored) {
        }
        if (preferDirect && p2pMatch != null) return p2pMatch;
        if (!preferDirect && wlanMatch != null) return wlanMatch;
        return fallback;
    }

    private void registerDirectReceiver() {
        if (receiverRegistered) return;
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || mode != MODE_HOTSPOT) return;
                String action = intent.getAction();
                if (DirectManager.GROUP_CREATE_SUCCESS_ACTION.equals(action)) {
                    groupCreated = true;
                    groupFailed = false;
                    DirectConfiguration cfg = intent.getParcelableExtra(DirectManager.EXTRA_DIRECT_CONFIG);
                    if (cfg != null) applyDirectConfig(cfg);
                    else readDirectConfig();
                    String found = findLocalIp(true, directIfName);
                    if (found != null && found.length() > 0) {
                        ip = found;
                        ready = true;
                        status = "Hotspot Ready";
                    } else {
                        status = "Group ready, getting IP...";
                    }
                    emitLog("GROUP_CREATE_SUCCESS ssid=" + ssid + " if=" + directIfName + " ip=" + ip);
                    notifyState();
                } else if (DirectManager.GROUP_CREATE_FAILURE_ACTION.equals(action)) {
                    groupErrorCode = intent.getIntExtra(DirectManager.EXTRA_ERROR_CODE, -1);
                    groupFailed = true;
                    emitLog("GROUP_CREATE_FAILURE " + safeDirectErrStr(groupErrorCode));
                    notifyState();
                } else if (DirectManager.STA_CONNECTED_ACTION.equals(action)) {
                    emitLog("client connected to hotspot");
                    if (ready) {
                        status = "Hotspot Ready (client on)";
                        notifyState();
                    }
                } else if (DirectManager.STA_DISCONNECTED_ACTION.equals(action)) {
                    emitLog("client disconnected from hotspot");
                    if (ready) {
                        status = "Hotspot Ready";
                        notifyState();
                    }
                }
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(DirectManager.DIRECT_STATE_CHANGED_ACTION);
        f.addAction(DirectManager.GROUP_CREATE_SUCCESS_ACTION);
        f.addAction(DirectManager.GROUP_CREATE_FAILURE_ACTION);
        f.addAction(DirectManager.STA_CONNECTED_ACTION);
        f.addAction(DirectManager.STA_DISCONNECTED_ACTION);
        try {
            ctx.registerReceiver(receiver, f);
            receiverRegistered = true;
        } catch (Throwable t) {
            emitLog("registerReceiver failed: " + t);
        }
    }

    private void unregisterDirectReceiver() {
        if (!receiverRegistered || receiver == null) return;
        try {
            ctx.unregisterReceiver(receiver);
        } catch (Throwable ignored) {
        }
        receiverRegistered = false;
        receiver = null;
    }

    private void notifyState() {
        if (listener == null) return;
        final int m = mode;
        final boolean r = ready;
        final String st = status;
        final String ss = ssid;
        final String pw = password;
        final String curIp = ip;
        mainHandler.post(new Runnable() {
            public void run() {
                listener.onStateChanged(m, r, st, ss, pw, curIp);
            }
        });
    }

    private void emitLog(final String msg) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            public void run() {
                listener.onLog("[wifi] " + msg);
            }
        });
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
