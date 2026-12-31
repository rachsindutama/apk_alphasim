package com.alphasim.app;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.Camera;
import android.os.Process;
import android.os.SystemClock;

import com.sony.scalar.graphics.JpegExporter;
import com.sony.scalar.graphics.OptimizedImage;
import com.sony.scalar.hardware.CameraEx;
import com.sony.scalar.hardware.CameraSequence;
import com.sony.scalar.hardware.DeviceBuffer;
import com.sony.scalar.hardware.DeviceMemory;
import com.sony.scalar.hardware.MemoryMapConfig;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;

/**
 * On-demand Wi-Fi Live View frame grabber for Sony PMCA cameras (Android 2.3.7 / API 10).
 * - Zero overhead when idle: never opens CameraSequence until a client requests /live.jpg,
 *   and tears everything down automatically after 4 s without client requests.
 * - Uses Sony's verified CameraSequence option ladder (640x480 @ 30fps, format 256 / JPEG,
 *   falling back to simpler options and OptimizedImage + JpegExporter, then YuvImage callback).
 * - Every DeviceMemory / DeviceBuffer / OptimizedImage returned by CameraSequence is ALWAYS
 *   released in a finally block to avoid DMA buffer leaks or camera freezes.
 */
public class CameraLiveView implements CameraFileServer.LiveViewProvider {
    public interface Gate {
        boolean isCameraUnavailable();
    }

    public interface Logger {
        void log(String msg);
    }

    private static final long IDLE_STOP_MS = 4000L;
    private static final long FRAME_INTERVAL_MS = 30L;
    private static final long YUV_INTERVAL_MS = 33L;
    private static final long SUSPEND_COOLDOWN_MS = 250L;
    private static final long POST_SHUTTER_COOLDOWN_MS = 450L;
    private static final long RESUME_RETRY_DELAY_MS = 350L;
    private static final int MAX_WORKING_RETRIES = 6;
    private static final int MIN_CONTINUOUS_FRAMES = 5;
    private static final long FIRST_FRAME_WAIT_MS = 500L;
    private static final long DISCOVERY_STALL_MS = 650L;
    private static final long WORKING_STALL_MS = 1800L;
    private static final int MAX_JPEG_BYTES = 524288;
    private static final int MAX_SOI_SCAN = 4096;

    private static final int ENGINE_NONE = 0;
    private static final int ENGINE_SEQ = 1;
    private static final int ENGINE_YUV_CB = 2;

    private static final String[] SEQ_PROFILE_NAMES = {
            "seq_320_cont",
            "seq_320_r30",
            "seq_320_r30k",
            "seq_vga_cont",
            "seq_vga_r30",
            "seq_vga_r30k",
            "seq_fmt256",
            "seq_vga_m60",
            "seq_empty",
            "seq_null"
    };
    private static final int[] FAST_ORDER = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9};
    private static final int[] HD_ORDER = {3, 4, 5, 0, 1, 2, 6, 7, 8, 9};

    private final Gate gate;
    private final Logger logger;
    private final Object ctrlLock = new Object();
    private final Object frameLock = new Object();
    private final StringBuilder diagBuf = new StringBuilder(256);

    private CameraEx camera;
    private CameraSequence sequence;
    private JpegExporter jpegExporter;
    private Camera yuvCamera;
    private boolean yuvPlainCallback;
    private byte[] yuvCbBuf;
    private int yuvW;
    private int yuvH;
    private int yuvFmt;
    private long lastYuvEncodeMs;
    private int activeEngine = ENGINE_NONE;
    private int activeSeqProfileIdx = -1;
    private int workingSeqProfileIdx = -1;
    private int firstShotSeqIdx = -1;
    private int profileFrameCount = 0;
    private int workingRetryCount = 0;
    private int nextSeqProfileIdx = 0;
    private boolean seqTriedAndFailed;
    private boolean allocPolicyApplied;
    private boolean loggedFirstFrame;
    private long engineStartedAtMs;
    private long lastGoodFrameAtMs;
    private byte[] captureBuf;
    private final byte[] optReadTmp = new byte[8192];
    private Thread worker;
    private volatile boolean running;
    private volatile boolean preferFastMode = true;

    private volatile long lastClientTouchUptimeMs;
    private volatile boolean suspended;
    private volatile long suspendUntilUptimeMs;
    private volatile String engineName = "idle";
    private volatile String lastError = "";
    private volatile long totalFrames;

    private byte[] latestBuf;
    private int latestOff;
    private int latestLen;
    private long latestFrameSeq;
    private int latestWidth;
    private int latestHeight;
    private int latestBytes;
    private int fpsEstimate;
    private long fpsWindowStartMs;
    private int fpsWindowCount;

    public CameraLiveView(Gate gate, Logger logger) {
        this.gate = gate;
        this.logger = logger;
    }

    public void setCamera(CameraEx cam) {
        synchronized (ctrlLock) {
            if (cam == camera) return;
            teardownCaptureLocked();
            camera = cam;
            activeSeqProfileIdx = -1;
            workingSeqProfileIdx = -1;
            firstShotSeqIdx = -1;
            profileFrameCount = 0;
            workingRetryCount = 0;
            nextSeqProfileIdx = 0;
            seqTriedAndFailed = false;
            loggedFirstFrame = false;
            diagBuf.setLength(0);
            lastError = "";
            if (cam == null) {
                clearLatestFrame();
                if (!"paused".equals(engineName)) engineName = "idle";
            }
        }
    }

    public void touch() {
        lastClientTouchUptimeMs = SystemClock.uptimeMillis();
    }

    public void setFastMode(boolean fast) {
        if (fast == preferFastMode) return;
        preferFastMode = fast;
        synchronized (ctrlLock) {
            teardownCaptureLocked();
            activeSeqProfileIdx = -1;
            workingSeqProfileIdx = -1;
            firstShotSeqIdx = -1;
            profileFrameCount = 0;
            workingRetryCount = 0;
            nextSeqProfileIdx = 0;
            seqTriedAndFailed = false;
            loggedFirstFrame = false;
        }
        emitLog("live-view mode switched to " + (fast ? "fast(320p)" : "hd(640p)"));
    }

    public boolean isActive() {
        return running && activeEngine != ENGINE_NONE && !isPaused();
    }

    public void suspendQuick(long cooldownMs) {
        suspended = true;
        suspendUntilUptimeMs = SystemClock.uptimeMillis() + Math.max(150L, cooldownMs);
        synchronized (ctrlLock) {
            teardownCaptureLocked();
            workingRetryCount = 0;
        }
        engineName = "resuming";
        synchronized (frameLock) {
            frameLock.notifyAll();
        }
    }

    public void onShutterFinished(long cooldownMs) {
        suspended = true;
        suspendUntilUptimeMs = SystemClock.uptimeMillis() + Math.max(250L, cooldownMs);
        workingRetryCount = 0;
        engineName = "resuming";
        synchronized (frameLock) {
            frameLock.notifyAll();
        }
    }

    public void suspendNow() {
        suspended = true;
        suspendUntilUptimeMs = SystemClock.uptimeMillis() + 800L;
        synchronized (ctrlLock) {
            teardownCaptureLocked();
            workingRetryCount = 0;
        }
        clearLatestFrame();
        engineName = "paused";
        synchronized (frameLock) {
            frameLock.notifyAll();
        }
    }

    public boolean isPaused() {
        if (gate != null && gate.isCameraUnavailable()) return true;
        if (suspended && SystemClock.uptimeMillis() < suspendUntilUptimeMs) return true;
        return false;
    }

    public void stop() {
        running = false;
        suspended = false;
        synchronized (ctrlLock) {
            teardownCaptureLocked();
            activeSeqProfileIdx = -1;
            workingRetryCount = 0;
            nextSeqProfileIdx = 0;
            seqTriedAndFailed = false;
            loggedFirstFrame = false;
            worker = null;
        }
        clearLatestFrame();
        engineName = "idle";
        fpsEstimate = 0;
        synchronized (frameLock) {
            frameLock.notifyAll();
        }
    }

    public byte[] getLatestFrame() {
        long now = SystemClock.uptimeMillis();
        lastClientTouchUptimeMs = now;
        if (gate != null && gate.isCameraUnavailable()) {
            engineName = "paused";
            return null;
        }
        if (suspended) {
            if (now < suspendUntilUptimeMs) {
                engineName = "paused";
                return null;
            }
            suspended = false;
        }
        ensureWorkerStarted();
        synchronized (frameLock) {
            if (latestBuf == null && running) {
                long deadline = SystemClock.uptimeMillis() + FIRST_FRAME_WAIT_MS;
                while (running && latestBuf == null && !isPaused()) {
                    long left = deadline - SystemClock.uptimeMillis();
                    if (left <= 0L) break;
                    try {
                        frameLock.wait(Math.min(left, 150L));
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
            }
            if (latestBuf == null || latestLen <= 0) return null;
            return Arrays.copyOfRange(latestBuf, latestOff, latestOff + latestLen);
        }
    }

    public CameraFileServer.LiveFrame waitForFrame(long afterSeq, long timeoutMs) {
        long now = SystemClock.uptimeMillis();
        lastClientTouchUptimeMs = now;
        if (gate != null && gate.isCameraUnavailable()) {
            engineName = "paused";
            return null;
        }
        if (suspended) {
            if (now < suspendUntilUptimeMs) {
                engineName = "paused";
                return null;
            }
            suspended = false;
        }
        ensureWorkerStarted();
        long deadline = SystemClock.uptimeMillis() + Math.max(50L, timeoutMs);
        synchronized (frameLock) {
            while (running && !isPaused() && (latestBuf == null || latestFrameSeq <= afterSeq)) {
                lastClientTouchUptimeMs = SystemClock.uptimeMillis();
                long left = deadline - lastClientTouchUptimeMs;
                if (left <= 0L) break;
                try {
                    frameLock.wait(Math.min(left, 100L));
                } catch (InterruptedException ignored) {
                    break;
                }
            }
            if (latestBuf == null || latestLen <= 0 || latestFrameSeq <= afterSeq) return null;
            return new CameraFileServer.LiveFrame(latestFrameSeq, latestBuf, latestOff, latestLen);
        }
    }

    public CameraFileServer.LiveFrame copyNextFrame(long afterSeq, long timeoutMs, byte[] reusableDst) {
        long now = SystemClock.uptimeMillis();
        lastClientTouchUptimeMs = now;
        if (gate != null && gate.isCameraUnavailable()) {
            engineName = "paused";
            return null;
        }
        if (suspended) {
            if (now < suspendUntilUptimeMs) {
                engineName = "paused";
                return null;
            }
            suspended = false;
        }
        ensureWorkerStarted();
        long deadline = SystemClock.uptimeMillis() + Math.max(50L, timeoutMs);
        synchronized (frameLock) {
            while (running && !isPaused() && (latestBuf == null || latestFrameSeq <= afterSeq)) {
                lastClientTouchUptimeMs = SystemClock.uptimeMillis();
                long left = deadline - lastClientTouchUptimeMs;
                if (left <= 0L) break;
                try {
                    frameLock.wait(Math.min(left, 100L));
                } catch (InterruptedException ignored) {
                    break;
                }
            }
            if (latestBuf == null || latestLen <= 0 || latestFrameSeq <= afterSeq) return null;
            byte[] dst = (reusableDst != null && reusableDst.length >= latestLen)
                    ? reusableDst
                    : new byte[Math.max(latestLen, 65536)];
            System.arraycopy(latestBuf, latestOff, dst, 0, latestLen);
            return new CameraFileServer.LiveFrame(latestFrameSeq, dst, 0, latestLen);
        }
    }

    public String buildStatusJson() {
        boolean active = running && activeEngine != ENGINE_NONE
                && (SystemClock.uptimeMillis() - lastClientTouchUptimeMs) < IDLE_STOP_MS;
        boolean paused = isPaused();
        int w;
        int h;
        int fps;
        int bytes;
        synchronized (frameLock) {
            w = latestWidth;
            h = latestHeight;
            bytes = latestBytes;
            fps = active && !paused ? fpsEstimate : 0;
        }
        String eng = paused ? "paused" : engineName;
        String err = lastError == null ? "" : lastError;
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"active\":").append(active);
        sb.append(",\"paused\":").append(paused);
        sb.append(",\"engine\":\"");
        appendJsonEscaped(sb, eng);
        sb.append("\",\"fps\":").append(fps);
        sb.append(",\"frames\":").append(totalFrames);
        sb.append(",\"w\":").append(w);
        sb.append(",\"h\":").append(h);
        sb.append(",\"bytes\":").append(bytes);
        sb.append(",\"error\":\"");
        appendJsonEscaped(sb, err);
        sb.append("\"}");
        return sb.toString();
    }

    private void ensureWorkerStarted() {
        synchronized (ctrlLock) {
            if (running && worker != null && worker.isAlive()) return;
            running = true;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT);
                    } catch (Throwable ignored) {
                    }
                    runLoop();
                }
            }, "live-view");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY);
            worker = t;
            t.start();
        }
    }

    private void runLoop() {
        emitLog("live-view worker started");
        try {
            while (running) {
                long now = SystemClock.uptimeMillis();
                if ((now - lastClientTouchUptimeMs) >= IDLE_STOP_MS) {
                    break;
                }
                if (suspended && now >= suspendUntilUptimeMs) {
                    suspended = false;
                }
                boolean unavailable = (gate != null && gate.isCameraUnavailable()) || suspended;
                CameraEx curCam;
                int curEngine;
                synchronized (ctrlLock) {
                    curCam = camera;
                    if (unavailable || curCam == null) {
                        teardownCaptureLocked();
                        if (unavailable) engineName = "paused";
                        else engineName = "idle";
                        curEngine = ENGINE_NONE;
                    } else {
                        if (activeEngine == ENGINE_NONE) {
                            initCaptureLocked(curCam);
                        }
                        curEngine = activeEngine;
                    }
                }
                if (unavailable || curCam == null || curEngine == ENGINE_NONE) {
                    sleepQuiet(150L);
                    continue;
                }
                if (curEngine == ENGINE_SEQ) {
                    boolean gotFrame = grabSequenceFrame();
                    if (gotFrame) {
                        lastGoodFrameAtMs = SystemClock.uptimeMillis();
                        // Zero artificial sleep: let Sony hardware clock pace the stream naturally
                        continue;
                    }
                    long stallLimit = (workingSeqProfileIdx >= 0) ? WORKING_STALL_MS : DISCOVERY_STALL_MS;
                    if ((SystemClock.uptimeMillis() - Math.max(engineStartedAtMs, lastGoodFrameAtMs)) >= stallLimit) {
                        String failedName = engineName;
                        int gotCnt = profileFrameCount;
                        boolean instantRestart = false;
                        boolean retryWorking = false;
                        synchronized (ctrlLock) {
                            teardownCaptureLocked();
                            if (workingSeqProfileIdx >= 0 && gotCnt >= MIN_CONTINUOUS_FRAMES) {
                                // Streamed smoothly then hit cap; restart immediately with 0ms pause
                                workingRetryCount = 0;
                                instantRestart = true;
                            } else if (workingSeqProfileIdx >= 0 && workingRetryCount < MAX_WORKING_RETRIES) {
                                workingRetryCount++;
                                retryWorking = true;
                            } else if (workingSeqProfileIdx >= 0) {
                                workingSeqProfileIdx = -1;
                                workingRetryCount = 0;
                                nextSeqProfileIdx = 0;
                                seqTriedAndFailed = false;
                            } else if (nextSeqProfileIdx >= SEQ_PROFILE_NAMES.length) {
                                seqTriedAndFailed = true;
                            }
                        }
                        if (instantRestart) {
                            emitLog("live-view " + failedName + " reached cap (" + gotCnt + "f), restarting immediately");
                        } else if (retryWorking) {
                            suspended = true;
                            suspendUntilUptimeMs = SystemClock.uptimeMillis() + RESUME_RETRY_DELAY_MS;
                            engineName = "resuming";
                            emitLog("live-view " + failedName + " empty after resume, retrying (" + workingRetryCount + "/" + MAX_WORKING_RETRIES + ")");
                        } else {
                            appendDiag(failedName + ":stall(" + gotCnt + "f)");
                            lastError = diagBuf.toString();
                            emitLog("live-view " + failedName + " stalled after " + gotCnt + "f, advancing ladder");
                        }
                        continue;
                    }
                    sleepQuiet(10L);
                } else {
                    // Tier 2 callback pushes frames asynchronously; just monitor idle/gate state.
                    sleepQuiet(120L);
                }
            }
        } finally {
            synchronized (ctrlLock) {
                teardownCaptureLocked();
                // Reset retry ladder on idle exit so reopening Live View always tries fresh.
                activeSeqProfileIdx = -1;
                workingRetryCount = 0;
                nextSeqProfileIdx = 0;
                seqTriedAndFailed = false;
                loggedFirstFrame = false;
                running = false;
                worker = null;
            }
            if (!isPaused()) engineName = "idle";
            fpsEstimate = 0;
            emitLog("live-view worker stopped");
        }
    }

    private void initCaptureLocked(CameraEx cam) {
        if (!allocPolicyApplied) {
            allocPolicyApplied = true;
            try {
                MemoryMapConfig.setAllocationPolicy(MemoryMapConfig.ALLOCATION_POLICY_VERSION_1);
                emitLog("live-view MemoryMapConfig policy=1 applied");
            } catch (Throwable t) {
                emitLog("live-view MemoryMapConfig skipped: " + t.getMessage());
            }
        }
        if (workingSeqProfileIdx >= 0) {
            if (tryStartSequenceProfileLocked(cam, workingSeqProfileIdx)) {
                return;
            }
            if (workingRetryCount < MAX_WORKING_RETRIES) {
                workingRetryCount++;
                suspended = true;
                suspendUntilUptimeMs = SystemClock.uptimeMillis() + RESUME_RETRY_DELAY_MS;
                engineName = "resuming";
                emitLog("live-view resume retry " + workingRetryCount + "/" + MAX_WORKING_RETRIES + " on " + SEQ_PROFILE_NAMES[workingSeqProfileIdx]);
                return;
            }
            emitLog("live-view working profile exhausted, rescanning ladder");
            workingSeqProfileIdx = -1;
            workingRetryCount = 0;
            nextSeqProfileIdx = 0;
            seqTriedAndFailed = false;
        }
        if (!seqTriedAndFailed) {
            int[] order = preferFastMode ? FAST_ORDER : HD_ORDER;
            while (nextSeqProfileIdx < order.length) {
                int idx = order[nextSeqProfileIdx++];
                if (tryStartSequenceProfileLocked(cam, idx)) {
                    return;
                }
            }
            seqTriedAndFailed = true;
        }
        if (tryStartYuvCallbackLocked(cam)) {
            return;
        }
        if (firstShotSeqIdx >= 0) {
            appendDiag("all_cont_failed_firstshot:" + SEQ_PROFILE_NAMES[firstShotSeqIdx]);
        }
        activeEngine = ENGINE_NONE;
        engineName = "unsupported";
        lastError = diagBuf.length() > 0 ? diagBuf.toString() : "no preview engine available";
    }

    private boolean tryStartSequenceProfileLocked(CameraEx cam, int idx) {
        String label = SEQ_PROFILE_NAMES[idx];
        CameraSequence seq = null;
        int w = 640;
        int h = 480;
        try {
            seq = CameraSequence.open(cam);
            CameraSequence.Options opts = null;
            switch (idx) {
                case 0: // seq_320_cont (NO MAX_NUM, NO RATE)
                    opts = new CameraSequence.Options();
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_FORMAT, ImageFormat.JPEG);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_WIDTH, 320);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_HEIGHT, 240);
                    w = 320;
                    h = 240;
                    break;
                case 1: // seq_320_r30 (NO MAX_NUM)
                    opts = new CameraSequence.Options();
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_FORMAT, ImageFormat.JPEG);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_WIDTH, 320);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_HEIGHT, 240);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_RATE, 30);
                    w = 320;
                    h = 240;
                    break;
                case 2: // seq_320_r30k (NO MAX_NUM, rate=30000)
                    opts = new CameraSequence.Options();
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_FORMAT, ImageFormat.JPEG);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_WIDTH, 320);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_HEIGHT, 240);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_RATE, 30000);
                    w = 320;
                    h = 240;
                    break;
                case 3: // seq_vga_cont (NO MAX_NUM, NO RATE)
                    opts = new CameraSequence.Options();
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_FORMAT, ImageFormat.JPEG);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_WIDTH, 640);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_HEIGHT, 480);
                    w = 640;
                    h = 480;
                    break;
                case 4: // seq_vga_r30 (NO MAX_NUM)
                    opts = new CameraSequence.Options();
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_FORMAT, ImageFormat.JPEG);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_WIDTH, 640);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_HEIGHT, 480);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_RATE, 30);
                    w = 640;
                    h = 480;
                    break;
                case 5: // seq_vga_r30k (NO MAX_NUM, rate=30000)
                    opts = new CameraSequence.Options();
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_FORMAT, ImageFormat.JPEG);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_WIDTH, 640);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_HEIGHT, 480);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_RATE, 30000);
                    w = 640;
                    h = 480;
                    break;
                case 6: // seq_fmt256 (format only)
                    opts = new CameraSequence.Options();
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_FORMAT, ImageFormat.JPEG);
                    w = 0;
                    h = 0;
                    break;
                case 7: // seq_vga_m60 (high burst cap)
                    opts = new CameraSequence.Options();
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_FORMAT, ImageFormat.JPEG);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_WIDTH, 640);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_HEIGHT, 480);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_RATE, 30);
                    opts.setOption(CameraSequence.Options.PREVIEW_FRAME_MAX_NUM, 60);
                    w = 640;
                    h = 480;
                    break;
                case 8: // seq_empty
                    opts = new CameraSequence.Options();
                    w = 0;
                    h = 0;
                    break;
                default: // seq_null
                    opts = null;
                    w = 0;
                    h = 0;
                    break;
            }
            seq.startPreviewSequence(opts);
            sequence = seq;
            activeEngine = ENGINE_SEQ;
            activeSeqProfileIdx = idx;
            profileFrameCount = 0;
            engineName = label;
            latestWidth = w;
            latestHeight = h;
            engineStartedAtMs = SystemClock.uptimeMillis();
            lastGoodFrameAtMs = 0L;
            emitLog("live-view started " + label + (w > 0 ? " " + w + "x" + h : ""));
            return true;
        } catch (Throwable t) {
            String msg = shortErr(t);
            appendDiag(label + ":" + msg);
            lastError = diagBuf.toString();
            emitLog("live-view init fail " + label + ": " + t);
            if (seq != null) {
                try { seq.stopPreviewSequence(); } catch (Throwable ignored) {}
                try { seq.release(); } catch (Throwable ignored) {}
            }
            return false;
        }
    }

    @SuppressWarnings("rawtypes")
    private boolean tryStartYuvCallbackLocked(CameraEx cam) {
        try {
            Camera normal = cam.getNormalCamera();
            if (normal == null) {
                appendDiag("yuv:null_cam");
                lastError = diagBuf.toString();
                return false;
            }
            Camera.Parameters params = null;
            try { params = normal.getParameters(); } catch (Throwable ignored) {}
            Camera.Size sz = params != null ? params.getPreviewSize() : null;
            int w = sz != null ? sz.width : 0;
            int h = sz != null ? sz.height : 0;
            if ((w <= 0 || h <= 0) && params != null) {
                try {
                    List supported = params.getSupportedPreviewSizes();
                    if (supported != null) {
                        for (int i = 0; i < supported.size(); i++) {
                            Object o = supported.get(i);
                            if (o instanceof Camera.Size) {
                                Camera.Size cand = (Camera.Size) o;
                                if (cand.width > 0 && cand.height > 0) {
                                    w = cand.width;
                                    h = cand.height;
                                    break;
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (w <= 0 || h <= 0) {
                w = 640;
                h = 480;
            }
            int fmt = ImageFormat.NV21;
            if (params != null) {
                try { fmt = params.getPreviewFormat(); } catch (Throwable ignored) {}
            }
            final int ffmt = (fmt == ImageFormat.YUY2 || fmt == ImageFormat.NV21) ? fmt : ImageFormat.NV21;
            int bpp = ImageFormat.getBitsPerPixel(ffmt);
            if (bpp <= 0) bpp = 12;
            int bufSize = (w * h * bpp) / 8;
            if (bufSize <= 0 || bufSize > 2 * 1024 * 1024) {
                appendDiag("yuv:bad_buf_" + bufSize);
                lastError = diagBuf.toString();
                return false;
            }
            final int fw = w;
            final int fh = h;
            yuvW = fw;
            yuvH = fh;
            yuvFmt = ffmt;
            yuvCamera = normal;
            lastYuvEncodeMs = 0L;

            final Camera.PreviewCallback cb = new Camera.PreviewCallback() {
                public void onPreviewFrame(byte[] data, Camera c) {
                    if (data == null) return;
                    try {
                        long now = SystemClock.uptimeMillis();
                        if (!running || isPaused() || (now - lastClientTouchUptimeMs) >= IDLE_STOP_MS) {
                            return;
                        }
                        if ((now - lastYuvEncodeMs) < YUV_INTERVAL_MS) {
                            return;
                        }
                        lastYuvEncodeMs = now;
                        YuvImage img = new YuvImage(data, ffmt, fw, fh, null);
                        ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
                        if (img.compressToJpeg(new Rect(0, 0, fw, fh), 55, baos)) {
                            byte[] jpg = baos.toByteArray();
                            if (jpg != null && jpg.length > 0 && jpg.length <= MAX_JPEG_BYTES) {
                                if (!loggedFirstFrame) {
                                    loggedFirstFrame = true;
                                    emitLog("live-view first frame yuv_cb " + fw + "x" + fh + " bytes=" + jpg.length);
                                }
                                publishExternalJpeg(jpg, fw, fh);
                            }
                        }
                    } catch (Throwable t) {
                        appendDiag("yuv_enc:" + shortErr(t));
                        lastError = diagBuf.toString();
                    } finally {
                        if (!yuvPlainCallback) {
                            try {
                                if (c != null && running && activeEngine == ENGINE_YUV_CB) {
                                    c.addCallbackBuffer(data);
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            };

            try {
                yuvCbBuf = new byte[bufSize];
                yuvPlainCallback = false;
                normal.addCallbackBuffer(yuvCbBuf);
                normal.setPreviewCallbackWithBuffer(cb);
                activeEngine = ENGINE_YUV_CB;
                engineName = "yuv_cb";
                latestWidth = fw;
                latestHeight = fh;
                engineStartedAtMs = SystemClock.uptimeMillis();
                lastGoodFrameAtMs = SystemClock.uptimeMillis();
                emitLog("live-view started yuv_cb " + fw + "x" + fh + " fmt=" + ffmt);
                return true;
            } catch (Throwable bufErr) {
                appendDiag("yuv_buf:" + shortErr(bufErr));
                yuvCbBuf = null;
                // Last resort: plain preview callback
                yuvPlainCallback = true;
                normal.setPreviewCallback(cb);
                activeEngine = ENGINE_YUV_CB;
                engineName = "yuv_cb";
                latestWidth = fw;
                latestHeight = fh;
                engineStartedAtMs = SystemClock.uptimeMillis();
                lastGoodFrameAtMs = SystemClock.uptimeMillis();
                emitLog("live-view started yuv_cb(plain) " + fw + "x" + fh + " fmt=" + ffmt);
                return true;
            }
        } catch (Throwable t) {
            appendDiag("yuv:" + shortErr(t));
            lastError = diagBuf.toString();
            emitLog("live-view yuv fallback fail: " + t);
            yuvCamera = null;
            yuvCbBuf = null;
            yuvPlainCallback = false;
            return false;
        }
    }

    private byte[] ensureCaptureBuf(int minSize) {
        byte[] buf = captureBuf;
        if (buf == null || buf.length < minSize) {
            buf = new byte[Math.min(MAX_JPEG_BYTES, Math.max(minSize, 131072))];
            captureBuf = buf;
        }
        return buf;
    }

    private static boolean isValidJpegSlice(byte[] buf, int start, int end) {
        return start >= 0 && end > start + 64 && end <= buf.length
                && (buf[start] & 0xFF) == 0xFF && (buf[start + 1] & 0xFF) == 0xD8
                && (buf[end - 2] & 0xFF) == 0xFF && (buf[end - 1] & 0xFF) == 0xD9;
    }

    private boolean grabSequenceFrame() {
        CameraSequence seq;
        synchronized (ctrlLock) {
            seq = sequence;
        }
        if (seq == null) return false;
        DeviceMemory[] frames = null;
        try {
            // ALWAYS request 1 frame so hardware never stalls waiting to accumulate 2!
            frames = seq.getPreviewSequenceFrames(1);
            if (frames == null || frames.length == 0) return false;
            DeviceMemory mem = null;
            for (int i = frames.length - 1; i >= 0; i--) {
                if (frames[i] != null) {
                    mem = frames[i];
                    break;
                }
            }
            if (mem == null) return false;
            if (mem instanceof DeviceBuffer) {
                return readDeviceBufferFrame((DeviceBuffer) mem);
            } else if (mem instanceof OptimizedImage) {
                return readOptimizedImageFrame((OptimizedImage) mem);
            } else {
                if (!loggedFirstFrame) {
                    loggedFirstFrame = true;
                    emitLog("live-view unexpected frame class: " + mem.getClass().getName());
                }
            }
            return false;
        } catch (Throwable t) {
            appendDiag("grab:" + shortErr(t));
            lastError = diagBuf.toString();
            return false;
        } finally {
            if (frames != null) {
                for (int i = 0; i < frames.length; i++) {
                    DeviceMemory m = frames[i];
                    if (m != null) {
                        try { m.release(); } catch (Throwable ignored) {}
                    }
                }
            }
        }
    }

    private boolean readDeviceBufferFrame(DeviceBuffer db) {
        int sz = db.getSize();
        if (sz <= 64 || sz > MAX_JPEG_BYTES) {
            if (!loggedFirstFrame) {
                loggedFirstFrame = true;
                emitLog("live-view DeviceBuffer bad size=" + sz);
            }
            return false;
        }
        byte[] buf = ensureCaptureBuf(sz);
        int n = 0;
        try {
            ByteBuffer bb = ByteBuffer.wrap(buf, 0, sz);
            n = db.read(bb);
        } catch (Throwable ignored) {
            n = 0;
        }
        if (n <= 0) {
            try {
                n = db.read(buf);
            } catch (Throwable ignored) {
                n = 0;
            }
            if (n <= 0) {
                if (!loggedFirstFrame) {
                    loggedFirstFrame = true;
                    emitLog("live-view DeviceBuffer read failed sz=" + sz);
                }
                return false;
            }
        }
        if (n > buf.length) n = buf.length;
        int start = findJpegSoi(buf, n, Math.min(n, MAX_SOI_SCAN));
        int end = start >= 0 ? findJpegEoiForward(buf, start, n) : -1;
        if (!loggedFirstFrame) {
            loggedFirstFrame = true;
            emitLog("live-view DeviceBuffer sz=" + sz + " read=" + n + " soi=" + start + " eoi=" + end);
        }
        if (!isValidJpegSlice(buf, start, end)) return false;
        publishCapturedBuffer(start, end - start, latestWidth, latestHeight);
        return true;
    }

    private boolean readOptimizedImageFrame(OptimizedImage optImg) {
        JpegExporter exp;
        synchronized (ctrlLock) {
            if (jpegExporter == null) {
                jpegExporter = new JpegExporter();
            }
            exp = jpegExporter;
        }
        InputStream in = null;
        try {
            JpegExporter.Options opts = new JpegExporter.Options();
            opts.quality = JpegExporter.Options.STANDARD;
            opts.rotateDegree = JpegExporter.Options.ROTATE_DEGREE_0;
            in = exp.encode(optImg, opts);
            if (in == null) return false;
            byte[] slot = ensureCaptureBuf(131072);
            int total = 0;
            int r;
            while ((r = in.read(optReadTmp)) > 0) {
                if (total + r > MAX_JPEG_BYTES) return false;
                if (total + r > slot.length) {
                    byte[] grown = new byte[Math.min(MAX_JPEG_BYTES, Math.max(slot.length * 2, total + r))];
                    System.arraycopy(slot, 0, grown, 0, total);
                    slot = grown;
                    captureBuf = grown;
                }
                System.arraycopy(optReadTmp, 0, slot, total, r);
                total += r;
            }
            if (!loggedFirstFrame) {
                loggedFirstFrame = true;
                emitLog("live-view OptimizedImage " + optImg.getWidth() + "x" + optImg.getHeight() + " jpegBytes=" + total);
            }
            if (!isValidJpegSlice(slot, 0, total)) return false;
            publishCapturedBuffer(0, total, optImg.getWidth(), optImg.getHeight());
            return true;
        } catch (Throwable t) {
            appendDiag("jexp:" + shortErr(t));
            lastError = diagBuf.toString();
            return false;
        } finally {
            if (in != null) {
                try { in.close(); } catch (IOException ignored) {}
            }
        }
    }

    private void publishCapturedBuffer(int off, int len, int w, int h) {
        long now = SystemClock.uptimeMillis();
        synchronized (frameLock) {
            byte[] prevLatest = latestBuf;
            latestBuf = captureBuf;
            captureBuf = prevLatest;
            latestOff = off;
            latestLen = len;
            recordPublishLocked(now, len, w, h);
        }
    }

    private void publishExternalJpeg(byte[] jpg, int w, int h) {
        if (!isValidJpegSlice(jpg, 0, jpg.length)) return;
        long now = SystemClock.uptimeMillis();
        synchronized (frameLock) {
            byte[] dst = latestBuf;
            if (dst == null || dst.length < jpg.length) {
                dst = new byte[Math.min(MAX_JPEG_BYTES, Math.max(jpg.length, 65536))];
                latestBuf = dst;
            }
            System.arraycopy(jpg, 0, dst, 0, jpg.length);
            latestOff = 0;
            latestLen = jpg.length;
            recordPublishLocked(now, jpg.length, w, h);
        }
    }

    private void recordPublishLocked(long now, int len, int w, int h) {
        latestFrameSeq++;
        latestBytes = len;
        profileFrameCount++;
        if (activeEngine == ENGINE_SEQ && activeSeqProfileIdx >= 0) {
            if (firstShotSeqIdx < 0) firstShotSeqIdx = activeSeqProfileIdx;
            if (profileFrameCount >= MIN_CONTINUOUS_FRAMES) {
                workingSeqProfileIdx = activeSeqProfileIdx;
                workingRetryCount = 0;
            }
        }
        if (w > 0) latestWidth = w;
        if (h > 0) latestHeight = h;
        totalFrames++;
        if (fpsWindowStartMs == 0L) {
            fpsWindowStartMs = now;
            fpsWindowCount = 1;
        } else {
            fpsWindowCount++;
            long span = now - fpsWindowStartMs;
            if (span >= 1000L) {
                fpsEstimate = Math.max(1, Math.round((fpsWindowCount * 1000f) / span));
                fpsWindowStartMs = now;
                fpsWindowCount = 0;
            }
        }
        frameLock.notifyAll();
    }

    private void clearLatestFrame() {
        synchronized (frameLock) {
            latestBuf = null;
            latestOff = 0;
            latestLen = 0;
            fpsEstimate = 0;
            fpsWindowStartMs = 0L;
            fpsWindowCount = 0;
        }
    }

    private void teardownCaptureLocked() {
        if (sequence != null) {
            try { sequence.stopPreviewSequence(); } catch (Throwable ignored) {}
            try { sequence.release(); } catch (Throwable ignored) {}
            sequence = null;
        }
        if (jpegExporter != null) {
            try { jpegExporter.release(); } catch (Throwable ignored) {}
            jpegExporter = null;
        }
        if (yuvCamera != null) {
            try {
                if (yuvPlainCallback) yuvCamera.setPreviewCallback(null);
                else yuvCamera.setPreviewCallbackWithBuffer(null);
            } catch (Throwable ignored) {}
            yuvCamera = null;
        }
        yuvCbBuf = null;
        yuvPlainCallback = false;
        activeEngine = ENGINE_NONE;
    }

    private void appendDiag(String part) {
        if (part == null || part.length() == 0) return;
        if (diagBuf.length() > 200) return;
        if (diagBuf.length() > 0) diagBuf.append(" | ");
        diagBuf.append(part);
    }

    private static String shortErr(Throwable t) {
        if (t == null) return "err";
        String m = t.getMessage();
        if (m != null && m.length() > 0) return m;
        return t.getClass().getSimpleName();
    }

    private static int findJpegSoi(byte[] data, int len, int maxScan) {
        int lim = Math.min(len - 3, maxScan);
        for (int i = 0; i <= lim; i++) {
            if ((data[i] & 0xFF) == 0xFF && (data[i + 1] & 0xFF) == 0xD8 && (data[i + 2] & 0xFF) == 0xFF) {
                return i;
            }
        }
        return -1;
    }

    private static int findJpegEoiForward(byte[] data, int soi, int len) {
        int pos = soi + 2;
        while (pos + 1 < len) {
            if ((data[pos] & 0xFF) != 0xFF) {
                pos++;
                continue;
            }
            while (pos + 1 < len && (data[pos + 1] & 0xFF) == 0xFF) {
                pos++;
            }
            if (pos + 1 >= len) break;
            int marker = data[pos + 1] & 0xFF;
            if (marker == 0x00) {
                pos += 2;
                continue;
            }
            if (marker == 0xD9) {
                return pos + 2;
            }
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
                pos += 2;
                continue;
            }
            if (pos + 3 >= len) break;
            int segLen = ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            if (segLen < 2 || pos + 2 + segLen > len) break;
            pos += 2 + segLen;
            if (marker == 0xDA) {
                // Inside entropy-coded scan data: scan forward for real EOI (FF D9)
                int i = pos;
                while (i + 1 < len) {
                    if ((data[i] & 0xFF) == 0xFF) {
                        int nxt = data[i + 1] & 0xFF;
                        if (nxt == 0xD9) {
                            return i + 2;
                        }
                        if (nxt == 0xFF) {
                            i++;
                            continue;
                        }
                        if (nxt == 0x00 || (nxt >= 0xD0 && nxt <= 0xD7)) {
                            i += 2;
                            continue;
                        }
                    }
                    i++;
                }
                break;
            }
        }
        // Fallback: first forward FF D9 after SOI header (avoids DMA tail bloat)
        for (int i = soi + 16; i + 1 < len; i++) {
            if ((data[i] & 0xFF) == 0xFF && (data[i + 1] & 0xFF) == 0xD9) {
                return i + 2;
            }
        }
        return -1;
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void emitLog(String msg) {
        if (logger != null) logger.log(msg);
    }

    private static void appendJsonEscaped(StringBuilder sb, String s) {
        if (s == null) return;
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
}
