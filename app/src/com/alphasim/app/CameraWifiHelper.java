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
import com.sony.wifi.direct.DirectManager;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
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
    private WifiManager wifiManager;
    private DirectManager directManager;
    private BroadcastReceiver receiver;
    private boolean receiverRegistered;

    private volatile int mode = MODE_OFF;
    private volatile int gen;
    private volatile boolean ready;
    private volatile String status = "Stopped";
    private volatile String ssid = "-";
    private volatile String password = "-";
    private volatile String ip = "";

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
        stopInternal(false);
        final int myGen = ++gen;
        mode = MODE_HOTSPOT;
        ready = false;
        status = "Starting Hotspot...";
        ssid = "-";
        password = "-";
        ip = "";
        notifyState();

        registerDirectReceiver();
        new Thread(new Runnable() {
            public void run() {
                runHotspotSequence(myGen);
            }
        }, "wifi-hotspot-start").start();
    }

    public synchronized void startLan() {
        stopInternal(false);
        final int myGen = ++gen;
        mode = MODE_LAN;
        ready = false;
        status = "Connecting Wi-Fi LAN...";
        ssid = "-";
        password = "(Saved Wi-Fi)";
        ip = "";
        notifyState();

        new Thread(new Runnable() {
            public void run() {
                runLanSequence(myGen);
            }
        }, "wifi-lan-start").start();
    }

    public synchronized void stop() {
        stopInternal(true);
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
                    String found = findLocalIp(true);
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

    private void stopInternal(boolean notify) {
        gen++;
        mode = MODE_OFF;
        ready = false;
        status = "Stopped";
        ssid = "-";
        password = "-";
        ip = "";
        unregisterDirectReceiver();
        final DirectManager dm = directManager;
        final WifiManager wm = wifiManager;
        new Thread(new Runnable() {
            public void run() {
                if (dm != null) {
                    try { dm.removeGroup(); } catch (Throwable ignored) {}
                    try { dm.setDirectEnabled(false); } catch (Throwable ignored) {}
                }
                if (wm != null) {
                    try { wm.setWifiEnabled(false); } catch (Throwable ignored) {}
                }
            }
        }, "wifi-stop").start();
        if (notify) notifyState();
    }

    private void runHotspotSequence(int myGen) {
        if (wifiManager != null) {
            try {
                wifiManager.setWifiEnabled(true);
            } catch (Throwable t) {
                emitLog("setWifiEnabled(true) failed: " + t);
            }
        }
        sleepQuiet(600);
        if (myGen != gen) return;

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

        try {
            directManager.setDirectEnabled(true);
        } catch (Throwable t) {
            emitLog("setDirectEnabled(true) failed: " + t);
        }
        sleepQuiet(700);
        if (myGen != gen) return;

        boolean started = false;
        try {
            started = directManager.startGo(DirectManager.PERSISTENT_GO);
            emitLog("startGo(PERSISTENT_GO)=" + started);
        } catch (Throwable t) {
            emitLog("startGo(PERSISTENT_GO) threw: " + t);
        }
        if (!started && myGen == gen) {
            try {
                started = directManager.startGo(DirectManager.TEMPORARY_GO);
                emitLog("startGo(TEMPORARY_GO)=" + started);
            } catch (Throwable t) {
                emitLog("startGo(TEMPORARY_GO) threw: " + t);
            }
        }

        readDirectConfig();
        if (myGen == gen) {
            status = "Waiting for Hotspot IP...";
            notifyState();
        }

        for (int i = 0; i < 36 && myGen == gen; i++) {
            readDirectConfig();
            String foundIp = findLocalIp(true);
            if (foundIp != null && foundIp.length() > 0) {
                ip = foundIp;
                ready = true;
                status = "Hotspot Ready";
                emitLog("hotspot ready ssid=" + ssid + " ip=" + ip);
                notifyState();
                return;
            }
            sleepQuiet(500);
        }
        if (myGen == gen) {
            status = ready ? "Hotspot Ready" : "Hotspot timeout (try LAN)";
            notifyState();
        }
    }

    private void runLanSequence(int myGen) {
        if (directManager != null) {
            try { directManager.removeGroup(); } catch (Throwable ignored) {}
            try { directManager.setDirectEnabled(false); } catch (Throwable ignored) {}
        }
        if (wifiManager == null) {
            if (myGen == gen) {
                status = "Wi-Fi service unavailable";
                notifyState();
            }
            return;
        }
        try {
            wifiManager.setWifiEnabled(true);
            wifiManager.reconnect();
        } catch (Throwable t) {
            emitLog("LAN enable/reconnect failed: " + t);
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
        return findLocalIp(false);
    }

    private static String findLocalIp(boolean preferDirect) {
        String fallback = null;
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
                    if (preferDirect && (name.contains("p2p") || host.startsWith("192.168.122."))) {
                        return host;
                    }
                    if (!preferDirect && (name.startsWith("wl") || name.contains("wlan"))) {
                        return host;
                    }
                    if (fallback == null) fallback = host;
                }
            }
        } catch (Throwable ignored) {
        }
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
                    DirectConfiguration cfg = intent.getParcelableExtra(DirectManager.EXTRA_DIRECT_CONFIG);
                    if (cfg != null) applyDirectConfig(cfg);
                    else readDirectConfig();
                    String found = findLocalIp(true);
                    if (found != null && found.length() > 0) {
                        ip = found;
                        ready = true;
                        status = "Hotspot Ready";
                    } else {
                        status = "Group ready, getting IP...";
                    }
                    notifyState();
                } else if (DirectManager.GROUP_CREATE_FAILURE_ACTION.equals(action)) {
                    status = "Hotspot failed (code " + intent.getIntExtra(DirectManager.EXTRA_ERROR_CODE, -1) + ")";
                    emitLog(status);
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

