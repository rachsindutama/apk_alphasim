package com.alphasim.receiver;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.DhcpInfo;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * AlphaSim Receiver v1.3.0:
 * Organized 4-tab Android companion app (LIVE / SYNC / SETUP / LOG) with:
 * - Zero-buffer MJPEG Live View (/live/stream with auto-resume after shutter)
 * - Fast Touch-to-Focus (tap anywhere on Live View → /api/camera/focus)
 * - Remote Shutter button + Self-Timer (0s / 2s / 5s / 10s) with countdown overlay
 * - Custom save location picker (SAF: Internal/DCIM/Download/SD Card/OTG) + optional sub-folder
 * - Live Auto-Save ON/OFF toggle + manual Save Pending button
 * - Official AlphaSim logo icon
 */
public class ReceiverActivity extends Activity implements SyncService.Listener {
    private static final String PREFS_NAME = "alphasim_receiver";
    private static final int REQ_PERMS = 2001;
    private static final int REQ_PICK_TREE = 2002;
    private static final int TAB_LIVE = 0;
    private static final int TAB_SYNC = 1;
    private static final int TAB_SETUP = 2;
    private static final int TAB_LOG = 3;
    private static final int[] TIMER_OPTIONS = {0, 2, 5, 10};

    // Explicit, cleanly separated camera HTTP routes (with 404 legacy fallback)
    private static final String ROUTE_LIVE_STREAM = "/live/stream";
    private static final String ROUTE_LIVE_STREAM_LEGACY = "/live.mjpg";
    private static final String ROUTE_LIVE_FRAME = "/live/frame";
    private static final String ROUTE_LIVE_FRAME_LEGACY = "/live.jpg";
    private static final String ROUTE_CAMERA_SHOOT = "/api/camera/shoot";
    private static final String ROUTE_CAMERA_SHOOT_LEGACY = "/api/shoot";
    private static final String ROUTE_CAMERA_RECORD = "/api/camera/record";
    private static final String ROUTE_CAMERA_RECORD_LEGACY = "/api/record";
    private static final String ROUTE_CAMERA_FOCUS = "/api/camera/focus";
    private static final String ROUTE_CAMERA_FOCUS_LEGACY = "/api/focus";
    private static final String ROUTE_CAMERA_TRACK = "/api/camera/track";
    private static final String ROUTE_CAMERA_TRACK_LEGACY = "/api/track";
    private static final String ROUTE_CAMERA_FOCUS_CANCEL = "/api/camera/focus/cancel";
    private static final String ROUTE_CAMERA_FOCUS_CANCEL_LEGACY = "/api/focus/cancel";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int currentTab = TAB_LIVE;
    private final TextView[] tabBtns = new TextView[4];
    private final View[] tabUnderlines = new View[4];
    private final View[] tabPanels = new View[4];

    // Header / status
    private TextView headerSub;
    private View statusDot;
    private TextView statusText;

    // Tab LIVE
    private ImageView liveImg;
    private FocusReticleView focusReticle;
    private TextView liveHintText;
    private TextView liveStateBadge;
    private TextView liveAfBadge;
    private TextView countdownOverlay;
    private Button liveToggleBtn;
    private Button liveQualityBtn;
    private Button focusModeBtn;
    private Button resetAfBtn;
    private Button shutterBtn;
    private Button recordBtn;
    private volatile int activeRecSec = -1;
    private boolean liveFastMode = true;
    private boolean aiTrackMode = true;
    private final SubjectTracker subjectTracker = new SubjectTracker();
    private volatile boolean pendingTrackInit = false;
    private volatile float pendingTrackNx = 0.5f;
    private volatile float pendingTrackNy = 0.5f;
    private final AtomicBoolean trackSteerBusy = new AtomicBoolean(false);
    private volatile long lastTrackSteerMs = 0L;
    private volatile float lastSteerNx = -1f;
    private volatile float lastSteerNy = -1f;
    private volatile float lastSteerScale = 1.0f;
    private volatile String lastTrackErrLogged = "";
    private final Button[] timerBtns = new Button[TIMER_OPTIONS.length];
    private int selectedTimerSec = 0;
    private int countdownLeft = 0;
    private boolean countdownActive = false;
    private final AtomicInteger touchFocusSeq = new AtomicInteger(0);
    private long lastTouchAfAtMs = 0L;
    private final Runnable hideReticleRunnable = new Runnable() {
        @Override
        public void run() {
            if (focusReticle != null) focusReticle.clear();
            if (liveAfBadge != null) liveAfBadge.setVisibility(View.GONE);
        }
    };
    private long liveFpsWindowStart = 0L;
    private int liveFpsCount = 0;
    private long liveBytesAccum = 0L;
    private boolean liveStatusLogged = false;

    // Tab SYNC
    private Button syncAutoSaveToggle;
    private Button syncStartStopBtn;
    private Button savePendingBtn;
    private TextView syncFolderLabel;
    private ImageView syncPreviewImg;
    private TextView syncPreviewCaption;

    // Tab SETUP
    private EditText hostInput;
    private EditText portInput;
    private EditText folderInput;
    private TextView folderPreviewText;
    private Button pickLocationBtn;
    private Button resetLocationBtn;
    private Button applyFolderBtn;
    private CheckBox setupAutoSaveCheck;
    private CheckBox syncOldCheck;
    private Button setupStartStopBtn;

    // Tab LOG
    private TextView logView;

    // Runtime state
    private boolean autoSaveEnabled = true;
    private String activeTreeUri = "";
    private String activeFolder = "AlphaSim";
    private String lastShownPreviewPath = "";
    private Bitmap liveBitmap;
    private Bitmap syncBitmap;

    // Zero-buffer Live View threads
    private volatile boolean liveOn;
    private volatile boolean liveRunning;
    private Thread liveNetThread;
    private Thread liveDecodeThread;
    private final AtomicReference<byte[]> latestLiveBytes = new AtomicReference<byte[]>(null);
    private final AtomicReference<Bitmap> pendingUiBitmap = new AtomicReference<Bitmap>(null);
    private final AtomicBoolean uiFrameScheduled = new AtomicBoolean(false);
    private final AtomicInteger liveSessionGen = new AtomicInteger(0);
    private volatile HttpURLConnection activeLiveConn;
    private final Object liveSignal = new Object();
    private final Runnable applyLiveBitmapRunnable = new Runnable() {
        @Override
        public void run() {
            uiFrameScheduled.set(false);
            Bitmap bmp = pendingUiBitmap.getAndSet(null);
            if (bmp == null) return;
            if (!liveOn) {
                recycleBitmap(bmp);
                return;
            }
            Bitmap old = liveBitmap;
            liveBitmap = bmp;
            liveImg.setImageBitmap(bmp);
            recycleBitmap(old);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        autoSaveEnabled = sp.getBoolean("auto_save", true);
        liveFastMode = sp.getBoolean("live_fast_mode", true);
        aiTrackMode = sp.getBoolean("ai_track_mode", true);
        activeTreeUri = sp.getString("save_tree_uri", "").trim();
        activeFolder = SyncService.sanitizeFolderName(sp.getString("save_folder", "AlphaSim"), !activeTreeUri.isEmpty());

        buildUi();

        String savedHost = sp.getString("last_host", "");
        if (savedHost.isEmpty()) {
            String gw = detectWifiGateway();
            savedHost = gw != null ? gw : "192.168.122.1";
        }
        hostInput.setText(savedHost);
        portInput.setText(String.valueOf(sp.getInt("last_port", 8080)));
        folderInput.setText(activeFolder);
        updateLocationLabels(activeFolder);
        setupAutoSaveCheck.setChecked(autoSaveEnabled);
        syncOldCheck.setChecked(sp.getBoolean("sync_existing", false));
        updateAutoSaveButtons();
        updateTimerButtons();
        switchTab(TAB_LIVE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        SyncService.setListener(this);
    }

    @Override
    protected void onPause() {
        cancelCountdown();
        stopLiveView();
        SyncService.setListener(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        cancelCountdown();
        stopLiveView();
        recycleBitmap(liveBitmap);
        liveBitmap = null;
        recycleBitmap(syncBitmap);
        syncBitmap = null;
        super.onDestroy();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0A0A0A);

        // Fixed header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(16), dp(18), dp(16), dp(10));
        header.setBackgroundColor(0xFF0E0E0E);

        TextView title = new TextView(this);
        title.setText("AlphaSim Receiver");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title);

        headerSub = new TextView(this);
        headerSub.setText("Lokasi: " + SyncService.formatSaveLocation(activeTreeUri, activeFolder));
        headerSub.setTextColor(0xFF9EA6B2);
        headerSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        headerSub.setPadding(0, dp(2), 0, dp(8));
        header.addView(headerSub);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        statusDot.setBackground(roundBg(0xFF555555, 8, 0, 0));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dLp.rightMargin = dp(8);
        statusRow.addView(statusDot, dLp);
        statusText = new TextView(this);
        statusText.setText("Berhenti");
        statusText.setTextColor(0xFFD4DBE5);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusText.setSingleLine(true);
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(statusRow);
        root.addView(header, matchWrap(0, 0));

        // 4-tab bar
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(0xFF0E0E0E);
        String[] labels = {"LIVE", "SYNC", "SETUP", "LOG"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    switchTab(idx);
                }
            });
            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setPadding(0, dp(10), 0, dp(9));
            tabBtns[i] = tv;
            cell.addView(tv, matchWrap(0, 0));

            View ul = new View(this);
            tabUnderlines[i] = ul;
            cell.addView(ul, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
            tabBar.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(tabBar, matchWrap(0, 0));

        View hairline = new View(this);
        hairline.setBackgroundColor(0xFF222222);
        root.addView(hairline, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // Content container
        FrameLayout contentHost = new FrameLayout(this);
        tabPanels[TAB_LIVE] = buildLiveTab();
        tabPanels[TAB_SYNC] = buildSyncTab();
        tabPanels[TAB_SETUP] = buildSetupTab();
        tabPanels[TAB_LOG] = buildLogTab();
        for (int i = 0; i < 4; i++) {
            contentHost.addView(tabPanels[i], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        root.addView(contentHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private View buildLiveTab() {
        ScrollView sv = makeTabScroll();
        LinearLayout col = makeTabColumn(sv);

        // Live stage
        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(0xFF000000);
        liveImg = new ImageView(this);
        liveImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        liveImg.setBackgroundColor(0xFF000000);
        liveImg.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    handleLiveTouchFocus(ev.getX(), ev.getY());
                    return true;
                }
                return false;
            }
        });
        stage.addView(liveImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        focusReticle = new FocusReticleView(this);
        stage.addView(focusReticle, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        liveHintText = new TextView(this);
        liveHintText.setText("Tekan Live View: ON — ketuk objek untuk AI Focus Track");
        liveHintText.setTextColor(0xFF7D8590);
        liveHintText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        liveHintText.setGravity(Gravity.CENTER);
        stage.addView(liveHintText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        liveStateBadge = new TextView(this);
        liveStateBadge.setText("OFF");
        liveStateBadge.setTextColor(0xFFE5E5E5);
        liveStateBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        liveStateBadge.setTypeface(Typeface.DEFAULT_BOLD);
        liveStateBadge.setPadding(dp(8), dp(4), dp(8), dp(4));
        liveStateBadge.setBackground(roundBg(0xAA000000, 5, 0xFF333333, 1));
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        badgeLp.setMargins(dp(10), dp(10), 0, 0);
        stage.addView(liveStateBadge, badgeLp);

        liveAfBadge = new TextView(this);
        liveAfBadge.setTextColor(0xFFFBBF24);
        liveAfBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        liveAfBadge.setTypeface(Typeface.DEFAULT_BOLD);
        liveAfBadge.setPadding(dp(8), dp(4), dp(8), dp(4));
        liveAfBadge.setBackground(roundBg(0xAA000000, 5, 0xFF333333, 1));
        liveAfBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams afBadgeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        afBadgeLp.setMargins(0, dp(10), dp(10), 0);
        stage.addView(liveAfBadge, afBadgeLp);

        countdownOverlay = new TextView(this);
        countdownOverlay.setTextColor(0xFFFFFFFF);
        countdownOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 64);
        countdownOverlay.setTypeface(Typeface.DEFAULT_BOLD);
        countdownOverlay.setGravity(Gravity.CENTER);
        countdownOverlay.setBackgroundColor(0x66000000);
        countdownOverlay.setVisibility(View.GONE);
        stage.addView(countdownOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        col.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(290)));

        // Live toggle + Reset AF
        LinearLayout liveCtrl = makeCard();
        LinearLayout liveTop = new LinearLayout(this);
        liveTop.setOrientation(LinearLayout.HORIZONTAL);
        liveTop.setGravity(Gravity.CENTER_VERTICAL);
        TextView lvLbl = makeLabel("Live View + Touch AF");
        liveTop.addView(lvLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        resetAfBtn = makeChip("Reset AF");
        resetAfBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancelRemoteFocus();
            }
        });
        LinearLayout.LayoutParams rafLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rafLp.rightMargin = dp(6);
        liveTop.addView(resetAfBtn, rafLp);
        liveToggleBtn = makeChip("Live View: OFF");
        liveToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (liveOn) stopLiveView();
                else startLiveView();
            }
        });
        liveTop.addView(liveToggleBtn);
        liveCtrl.addView(liveTop, matchWrap(0, dp(8)));

        // Quality selector (320p Lancar vs 640p Tajam)
        LinearLayout qualRow = new LinearLayout(this);
        qualRow.setOrientation(LinearLayout.HORIZONTAL);
        qualRow.setGravity(Gravity.CENTER_VERTICAL);
        qualRow.addView(makeLabel("Kualitas Live"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        liveQualityBtn = makeChip(liveFastMode ? "320p Lancar" : "640p Tajam");
        updateLiveQualityButton();
        liveQualityBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                liveFastMode = !liveFastMode;
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putBoolean("live_fast_mode", liveFastMode)
                        .apply();
                updateLiveQualityButton();
                if (liveOn) {
                    stopLiveView();
                    startLiveView();
                }
            }
        });
        qualRow.addView(liveQualityBtn);
        liveCtrl.addView(qualRow, matchWrap(0, dp(8)));

        // Focus mode selector (AI Track vs Spot AF)
        LinearLayout fmRow = new LinearLayout(this);
        fmRow.setOrientation(LinearLayout.HORIZONTAL);
        fmRow.setGravity(Gravity.CENTER_VERTICAL);
        fmRow.addView(makeLabel("Mode Fokus"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        focusModeBtn = makeChip(aiTrackMode ? "AI Track" : "Spot AF");
        updateFocusModeButton();
        focusModeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                aiTrackMode = !aiTrackMode;
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putBoolean("ai_track_mode", aiTrackMode)
                        .apply();
                updateFocusModeButton();
                if (!aiTrackMode) {
                    subjectTracker.stop();
                    pendingTrackInit = false;
                    cancelRemoteFocus();
                }
            }
        });
        fmRow.addView(focusModeBtn);
        liveCtrl.addView(fmRow, matchWrap(0, dp(10)));

        // Timer chips
        liveCtrl.addView(makeLabel("Timer Shutter"), matchWrap(0, dp(6)));
        LinearLayout timerRow = new LinearLayout(this);
        timerRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < TIMER_OPTIONS.length; i++) {
            final int sec = TIMER_OPTIONS[i];
            Button tb = makeChip(sec == 0 ? "0s" : (sec + "s"));
            tb.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (countdownActive) cancelCountdown();
                    selectedTimerSec = sec;
                    updateTimerButtons();
                }
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < TIMER_OPTIONS.length - 1) tlp.rightMargin = dp(6);
            timerBtns[i] = tb;
            timerRow.addView(tb, tlp);
        }
        liveCtrl.addView(timerRow, matchWrap(0, dp(14)));

        // Action row: Shutter + Video Record
        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        shutterBtn = new Button(this);
        shutterBtn.setText("JEPRET");
        shutterBtn.setAllCaps(true);
        shutterBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        shutterBtn.setTextColor(0xFF0A0A0A);
        shutterBtn.setTypeface(Typeface.DEFAULT_BOLD);
        shutterBtn.setBackground(roundBg(0xFFFFFFFF, 10, 0, 0));
        shutterBtn.setPadding(dp(12), dp(15), dp(12), dp(15));
        shutterBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onShutterPressed();
            }
        });
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f);
        shLp.rightMargin = dp(8);
        actRow.addView(shutterBtn, shLp);

        recordBtn = new Button(this);
        recordBtn.setText("REC ●");
        recordBtn.setAllCaps(false);
        recordBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        recordBtn.setTypeface(Typeface.DEFAULT_BOLD);
        recordBtn.setPadding(dp(10), dp(15), dp(10), dp(15));
        updateRecordButton(-1);
        recordBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fireRemoteRecord();
            }
        });
        actRow.addView(recordBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        liveCtrl.addView(actRow, matchWrap(0, 0));

        col.addView(liveCtrl, matchWrap(dp(12), 0));
        return sv;
    }

    private View buildSyncTab() {
        ScrollView sv = makeTabScroll();
        LinearLayout col = makeTabColumn(sv);

        LinearLayout ctrlCard = makeCard();
        syncFolderLabel = new TextView(this);
        syncFolderLabel.setText("Simpan ke: " + SyncService.formatSaveLocation(activeTreeUri, activeFolder));
        syncFolderLabel.setTextColor(0xFF6EE7B7);
        syncFolderLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        syncFolderLabel.setTypeface(Typeface.DEFAULT_BOLD);
        ctrlCard.addView(syncFolderLabel, matchWrap(0, dp(10)));

        syncAutoSaveToggle = new Button(this);
        syncAutoSaveToggle.setAllCaps(false);
        syncAutoSaveToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        syncAutoSaveToggle.setTypeface(Typeface.DEFAULT_BOLD);
        syncAutoSaveToggle.setPadding(dp(12), dp(12), dp(12), dp(12));
        syncAutoSaveToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setAutoSaveMode(!autoSaveEnabled);
            }
        });
        ctrlCard.addView(syncAutoSaveToggle, matchWrap(0, dp(8)));

        savePendingBtn = new Button(this);
        savePendingBtn.setText("Simpan Baru (0 JPG)");
        savePendingBtn.setAllCaps(false);
        savePendingBtn.setTextColor(0xFF0A0A0A);
        savePendingBtn.setTypeface(Typeface.DEFAULT_BOLD);
        savePendingBtn.setBackground(roundBg(0xFFFFCF6E, 8, 0, 0));
        savePendingBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        savePendingBtn.setVisibility(View.GONE);
        savePendingBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(ReceiverActivity.this, SyncService.class);
                i.setAction(SyncService.ACTION_SAVE_PENDING);
                startService(i);
            }
        });
        ctrlCard.addView(savePendingBtn, matchWrap(0, dp(8)));

        syncStartStopBtn = new Button(this);
        syncStartStopBtn.setText("MULAI SYNC");
        syncStartStopBtn.setAllCaps(true);
        syncStartStopBtn.setTypeface(Typeface.DEFAULT_BOLD);
        syncStartStopBtn.setPadding(dp(12), dp(13), dp(12), dp(13));
        syncStartStopBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (SyncService.isRunning()) stopSyncService();
                else ensurePermsAndStart();
            }
        });
        ctrlCard.addView(syncStartStopBtn, matchWrap(0, 0));
        col.addView(ctrlCard, matchWrap(0, dp(12)));

        LinearLayout prevCard = makeCard();
        syncPreviewCaption = makeLabel("Preview Foto Terbaru");
        prevCard.addView(syncPreviewCaption, matchWrap(0, dp(8)));
        syncPreviewImg = new ImageView(this);
        syncPreviewImg.setBackgroundColor(0xFF000000);
        syncPreviewImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        prevCard.addView(syncPreviewImg, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));
        col.addView(prevCard, matchWrap(0, 0));
        return sv;
    }

    private View buildSetupTab() {
        ScrollView sv = makeTabScroll();
        LinearLayout col = makeTabColumn(sv);

        // Connection card
        LinearLayout connCard = makeCard();
        connCard.addView(makeLabel("Alamat IP Kamera"));
        LinearLayout addrRow = new LinearLayout(this);
        addrRow.setOrientation(LinearLayout.HORIZONTAL);
        hostInput = makeInput("192.168.122.1", InputType.TYPE_CLASS_TEXT);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hlp.rightMargin = dp(8);
        addrRow.addView(hostInput, hlp);
        portInput = makeInput("8080", InputType.TYPE_CLASS_NUMBER);
        addrRow.addView(portInput, new LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        connCard.addView(addrRow, matchWrap(dp(6), dp(8)));

        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        Button chipHotspot = makeChip("Hotspot 192.168.122.1");
        chipHotspot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hostInput.setText("192.168.122.1");
            }
        });
        LinearLayout.LayoutParams c1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        c1Lp.rightMargin = dp(8);
        chipRow.addView(chipHotspot, c1Lp);
        Button chipGw = makeChip("Deteksi Gateway");
        chipGw.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String gw = detectWifiGateway();
                if (gw != null) {
                    hostInput.setText(gw);
                    Toast.makeText(ReceiverActivity.this, "Gateway: " + gw, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(ReceiverActivity.this, "Tidak ada gateway Wi-Fi aktif", Toast.LENGTH_SHORT).show();
                }
            }
        });
        chipRow.addView(chipGw, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        connCard.addView(chipRow, matchWrap(0, 0));
        col.addView(connCard, matchWrap(0, dp(12)));

        // Custom Save Location & Sub-folder card
        LinearLayout folderCard = makeCard();
        folderCard.addView(makeLabel("Lokasi Simpan File (Custom)"));

        folderPreviewText = new TextView(this);
        folderPreviewText.setTextColor(0xFF6EE7B7);
        folderPreviewText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        folderPreviewText.setTypeface(Typeface.DEFAULT_BOLD);
        folderPreviewText.setText("Lokasi aktif: " + SyncService.formatSaveLocation(activeTreeUri, activeFolder));
        folderCard.addView(folderPreviewText, matchWrap(dp(6), dp(8)));

        LinearLayout locBtnRow = new LinearLayout(this);
        locBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        pickLocationBtn = new Button(this);
        pickLocationBtn.setText("Pilih Lokasi...");
        pickLocationBtn.setAllCaps(false);
        pickLocationBtn.setTextColor(0xFF0A0A0A);
        pickLocationBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pickLocationBtn.setTypeface(Typeface.DEFAULT_BOLD);
        pickLocationBtn.setBackground(roundBg(0xFFFFFFFF, 6, 0, 0));
        pickLocationBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        pickLocationBtn.setMinHeight(0);
        pickLocationBtn.setMinimumHeight(0);
        pickLocationBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchFolderPicker();
            }
        });
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
        pickLp.rightMargin = dp(8);
        locBtnRow.addView(pickLocationBtn, pickLp);

        resetLocationBtn = makeChip("Reset Pictures/");
        resetLocationBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                resetSaveLocationToPictures();
            }
        });
        locBtnRow.addView(resetLocationBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        folderCard.addView(locBtnRow, matchWrap(0, dp(12)));

        folderCard.addView(makeLabel("Sub-folder Tambahan (Opsional)"));
        folderInput = makeInput(
                activeTreeUri.isEmpty() ? "AlphaSim" : "Opsional (kosong = langsung di lokasi)",
                InputType.TYPE_CLASS_TEXT);
        folderInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { updateFolderPreview(); }
        });
        folderCard.addView(folderInput, matchWrap(dp(6), dp(8)));

        LinearLayout fPresets = new LinearLayout(this);
        fPresets.setOrientation(LinearLayout.HORIZONTAL);
        Button pDefault = makeChip("Kosong / AlphaSim");
        pDefault.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                folderInput.setText(activeTreeUri.isEmpty() ? "AlphaSim" : "");
            }
        });
        LinearLayout.LayoutParams p1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p1Lp.rightMargin = dp(8);
        fPresets.addView(pDefault, p1Lp);
        Button pDate = makeChip("Tanggal Hari Ini");
        pDate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
                folderInput.setText("AlphaSim_" + today);
            }
        });
        fPresets.addView(pDate, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        folderCard.addView(fPresets, matchWrap(0, dp(8)));

        applyFolderBtn = makeChip("Terapkan Folder");
        applyFolderBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyLocationSetting(true);
            }
        });
        folderCard.addView(applyFolderBtn, matchWrap(0, 0));
        col.addView(folderCard, matchWrap(0, dp(12)));

        // Options card
        LinearLayout optCard = makeCard();
        setupAutoSaveCheck = new CheckBox(this);
        setupAutoSaveCheck.setText("Auto-Save JPG otomatis saat foto masuk");
        setupAutoSaveCheck.setTextColor(0xFFD4DBE5);
        setupAutoSaveCheck.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        setupAutoSaveCheck.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setAutoSaveMode(setupAutoSaveCheck.isChecked());
            }
        });
        optCard.addView(setupAutoSaveCheck, matchWrap(0, dp(4)));

        syncOldCheck = new CheckBox(this);
        syncOldCheck.setText("Unduh foto JPG lama juga (saat mulai)");
        syncOldCheck.setTextColor(0xFFD4DBE5);
        syncOldCheck.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        optCard.addView(syncOldCheck);
        col.addView(optCard, matchWrap(0, dp(12)));

        setupStartStopBtn = new Button(this);
        setupStartStopBtn.setText("MULAI SYNC");
        setupStartStopBtn.setAllCaps(true);
        setupStartStopBtn.setTypeface(Typeface.DEFAULT_BOLD);
        setupStartStopBtn.setPadding(dp(12), dp(14), dp(12), dp(14));
        setupStartStopBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (SyncService.isRunning()) stopSyncService();
                else ensurePermsAndStart();
            }
        });
        col.addView(setupStartStopBtn, matchWrap(0, 0));
        return sv;
    }

    private View buildLogTab() {
        ScrollView sv = makeTabScroll();
        LinearLayout col = makeTabColumn(sv);

        LinearLayout card = makeCard();
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(makeLabel("Riwayat Transfer"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button clearBtn = makeChip("Bersihkan Log");
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SyncService.clearLogs();
            }
        });
        top.addView(clearBtn);
        card.addView(top, matchWrap(0, dp(8)));

        logView = new TextView(this);
        logView.setText("Belum ada transfer.");
        logView.setTextColor(0xFFB8C0CC);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setLineSpacing(dp(2), 1f);
        card.addView(logView);
        col.addView(card, matchWrap(0, 0));
        return sv;
    }

    private void switchTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < 4; i++) {
            boolean on = (i == idx);
            tabPanels[i].setVisibility(on ? View.VISIBLE : View.GONE);
            tabBtns[i].setTextColor(on ? 0xFFFFFFFF : 0xFF8A8A8A);
            tabUnderlines[i].setBackgroundColor(on ? 0xFFFFFFFF : 0x00000000);
        }
    }

    private void launchFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_PICK_TREE);
        } catch (Exception e) {
            Toast.makeText(this, "File picker tidak tersedia di perangkat ini", Toast.LENGTH_LONG).show();
        }
    }

    private void resetSaveLocationToPictures() {
        activeTreeUri = "";
        if (folderInput.getText().toString().trim().isEmpty()) {
            folderInput.setText("AlphaSim");
        }
        folderInput.setHint("AlphaSim");
        applyLocationSetting(true);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_TREE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri treeUri = data.getData();
            int takeFlags = data.getFlags()
                    & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if (takeFlags == 0) {
                takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            }
            try {
                getContentResolver().takePersistableUriPermission(treeUri, takeFlags);
            } catch (SecurityException ignored) {
            }
            activeTreeUri = treeUri.toString();
            if ("AlphaSim".equals(folderInput.getText().toString().trim())) {
                folderInput.setText("");
            }
            folderInput.setHint("Opsional (kosong = langsung di lokasi)");
            applyLocationSetting(true);
        }
    }

    private void updateFolderPreview() {
        String raw = folderInput != null ? folderInput.getText().toString() : activeFolder;
        String clean = SyncService.sanitizeFolderName(raw, !activeTreeUri.isEmpty());
        if (folderPreviewText != null) {
            folderPreviewText.setText("Lokasi aktif: " + SyncService.formatSaveLocation(activeTreeUri, clean));
        }
    }

    private void updateLocationLabels(String folderForDisplay) {
        String loc = SyncService.formatSaveLocation(activeTreeUri, folderForDisplay);
        if (headerSub != null) headerSub.setText("Lokasi: " + loc);
        if (syncFolderLabel != null) syncFolderLabel.setText("Simpan ke: " + loc);
        if (folderInput != null) {
            folderInput.setHint(activeTreeUri.isEmpty() ? "AlphaSim" : "Opsional (kosong = langsung di lokasi)");
        }
        updateFolderPreview();
    }

    private void applyLocationSetting(boolean toast) {
        String clean = SyncService.sanitizeFolderName(folderInput.getText().toString(), !activeTreeUri.isEmpty());
        activeFolder = clean;
        folderInput.setText(clean);
        folderInput.setSelection(clean.length());
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString("save_tree_uri", activeTreeUri)
                .putString("save_folder", clean)
                .apply();
        updateLocationLabels(clean);
        if (SyncService.isRunning()) {
            Intent i = new Intent(this, SyncService.class);
            i.setAction(SyncService.ACTION_SET_CONFIG);
            i.putExtra(SyncService.EXTRA_TREE_URI, activeTreeUri);
            i.putExtra(SyncService.EXTRA_FOLDER, clean);
            i.putExtra(SyncService.EXTRA_AUTO_SAVE, autoSaveEnabled);
            startService(i);
        }
        if (toast) {
            Toast.makeText(this, "Lokasi diset: " + SyncService.formatSaveLocation(activeTreeUri, clean),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void setAutoSaveMode(boolean enabled) {
        autoSaveEnabled = enabled;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean("auto_save", enabled).apply();
        updateAutoSaveButtons();
        if (SyncService.isRunning()) {
            Intent i = new Intent(this, SyncService.class);
            i.setAction(SyncService.ACTION_SET_CONFIG);
            i.putExtra(SyncService.EXTRA_AUTO_SAVE, enabled);
            i.putExtra(SyncService.EXTRA_TREE_URI, activeTreeUri);
            i.putExtra(SyncService.EXTRA_FOLDER, activeFolder);
            startService(i);
        }
    }

    private void updateAutoSaveButtons() {
        if (setupAutoSaveCheck != null) setupAutoSaveCheck.setChecked(autoSaveEnabled);
        if (syncAutoSaveToggle != null) {
            syncAutoSaveToggle.setText(autoSaveEnabled ? "Auto-Save JPG: ON (Otomatis)" : "Auto-Save JPG: OFF (Manual)");
            syncAutoSaveToggle.setBackground(roundBg(
                    autoSaveEnabled ? 0xFF173326 : 0xFF261E14, 8,
                    autoSaveEnabled ? 0xFF2F6F4F : 0xFF6B4F22, 1));
            syncAutoSaveToggle.setTextColor(autoSaveEnabled ? 0xFF6EE7B7 : 0xFFFFCF6E);
        }
    }

    private void updateLiveQualityButton() {
        if (liveQualityBtn == null) return;
        liveQualityBtn.setText(liveFastMode ? "320p Lancar" : "640p Tajam");
        liveQualityBtn.setBackground(roundBg(
                liveFastMode ? 0xFF173326 : 0xFF1E293B, 6,
                liveFastMode ? 0xFF2F6F4F : 0xFF475569, 1));
        liveQualityBtn.setTextColor(liveFastMode ? 0xFF6EE7B7 : 0xFF93C5FD);
    }

    private void updateFocusModeButton() {
        if (focusModeBtn == null) return;
        focusModeBtn.setText(aiTrackMode ? "AI Track" : "Spot AF");
        focusModeBtn.setBackground(roundBg(
                aiTrackMode ? 0xFF0E3440 : 0xFF1E1E1E, 6,
                aiTrackMode ? 0xFF22D3EE : 0xFF444444, 1));
        focusModeBtn.setTextColor(aiTrackMode ? 0xFF67E8F9 : 0xFFE5E5E5);
    }

    private void updateTimerButtons() {
        for (int i = 0; i < TIMER_OPTIONS.length; i++) {
            boolean on = (TIMER_OPTIONS[i] == selectedTimerSec);
            timerBtns[i].setBackground(roundBg(on ? 0xFFFFFFFF : 0xFF1E1E1E, 6, on ? 0xFFFFFFFF : 0xFF333333, 1));
            timerBtns[i].setTextColor(on ? 0xFF0A0A0A : 0xFFE5E5E5);
        }
        if (!countdownActive && shutterBtn != null) {
            shutterBtn.setText(selectedTimerSec > 0 ? ("JEPRET (" + selectedTimerSec + "s)") : "JEPRET");
        }
    }

    private void onShutterPressed() {
        if (countdownActive) {
            cancelCountdown();
            return;
        }
        if (selectedTimerSec <= 0) {
            fireRemoteShutter();
            return;
        }
        countdownActive = true;
        countdownLeft = selectedTimerSec;
        countdownOverlay.setVisibility(View.VISIBLE);
        shutterBtn.setText("BATAL");
        tickCountdown.run();
    }

    private final Runnable tickCountdown = new Runnable() {
        @Override
        public void run() {
            if (!countdownActive) return;
            if (countdownLeft <= 0) {
                cancelCountdown();
                fireRemoteShutter();
                return;
            }
            countdownOverlay.setText(String.valueOf(countdownLeft));
            countdownLeft--;
            mainHandler.postDelayed(this, 1000L);
        }
    };

    private void cancelCountdown() {
        countdownActive = false;
        mainHandler.removeCallbacks(tickCountdown);
        if (countdownOverlay != null) countdownOverlay.setVisibility(View.GONE);
        if (shutterBtn != null) {
            shutterBtn.setText(selectedTimerSec > 0 ? ("JEPRET (" + selectedTimerSec + "s)") : "JEPRET");
        }
    }

    private void handleLiveTouchFocus(float tapX, float tapY) {
        long nowMs = android.os.SystemClock.uptimeMillis();
        if (nowMs - lastTouchAfAtMs < 250L) return;
        lastTouchAfAtMs = nowMs;
        if (!liveOn || liveImg == null || liveImg.getDrawable() == null) {
            Toast.makeText(this, "Aktifkan Live View dulu untuk Touch Fokus", Toast.LENGTH_SHORT).show();
            return;
        }
        String host = hostInput.getText().toString().trim();
        if (host.isEmpty()) {
            Toast.makeText(this, "Isi IP kamera di tab SETUP", Toast.LENGTH_SHORT).show();
            switchTab(TAB_SETUP);
            return;
        }
        Drawable d = liveImg.getDrawable();
        int dw = d.getIntrinsicWidth();
        int dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;

        RectF imgRect = new RectF(0f, 0f, dw, dh);
        Matrix m = liveImg.getImageMatrix();
        if (m != null) m.mapRect(imgRect);
        if (imgRect.width() <= 1f || imgRect.height() <= 1f) return;

        float clampedX = Math.max(imgRect.left, Math.min(imgRect.right, tapX));
        float clampedY = Math.max(imgRect.top, Math.min(imgRect.bottom, tapY));
        float nx = Math.max(0.04f, Math.min(0.96f, (clampedX - imgRect.left) / imgRect.width()));
        float ny = Math.max(0.04f, Math.min(0.96f, (clampedY - imgRect.top) / imgRect.height()));

        // Instant 0ms visual feedback on the tapped coordinate
        mainHandler.removeCallbacks(hideReticleRunnable);
        if (aiTrackMode) {
            pendingTrackNx = nx;
            pendingTrackNy = ny;
            pendingTrackInit = true;
            lastSteerNx = nx;
            lastSteerNy = ny;
            lastSteerScale = 1.0f;
            lastTrackSteerMs = android.os.SystemClock.uptimeMillis();
            if (focusReticle != null) {
                focusReticle.showAt(clampedX, clampedY, FocusReticleView.STATE_TRACK_LOCK);
            }
            if (liveAfBadge != null) {
                liveAfBadge.setText("AI TRACK...");
                liveAfBadge.setTextColor(0xFF22D3EE);
                liveAfBadge.setVisibility(View.VISIBLE);
            }
            sendCameraTrack(host, parsePort(), nx, ny, true);
        } else {
            subjectTracker.stop();
            pendingTrackInit = false;
            if (focusReticle != null) {
                focusReticle.showAt(clampedX, clampedY, FocusReticleView.STATE_FOCUSING);
            }
            if (liveAfBadge != null) {
                liveAfBadge.setText("AF...");
                liveAfBadge.setTextColor(0xFFFBBF24);
                liveAfBadge.setVisibility(View.VISIBLE);
            }
            triggerTouchFocus(host, parsePort(), nx, ny);
        }
    }

    private void sendCameraTrack(final String host, final int port, final float nx, final float ny, final boolean start) {
        if (!start && !trackSteerBusy.compareAndSet(false, true)) return;
        final String qs = String.format(Locale.US, "?x=%.3f&y=%.3f&start=%d", nx, ny, start ? 1 : 0);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String body = fetchControlGet(
                            "http://" + host + ":" + port + ROUTE_CAMERA_TRACK + qs,
                            "http://" + host + ":" + port + ROUTE_CAMERA_TRACK_LEGACY + qs,
                            1200, 1800);
                    if (body == null && start) {
                        // Older camera APK fallback to single-spot focus
                        body = fetchControlGet(
                                "http://" + host + ":" + port + ROUTE_CAMERA_FOCUS
                                        + String.format(Locale.US, "?x=%.3f&y=%.3f", nx, ny),
                                "http://" + host + ":" + port + ROUTE_CAMERA_FOCUS_LEGACY
                                        + String.format(Locale.US, "?x=%.3f&y=%.3f", nx, ny),
                                1200, 2500);
                    }
                    if (body != null) {
                        try {
                            JSONObject j = new JSONObject(body);
                            if (start) {
                                boolean ok = j.optBoolean("ok", false);
                                String af = j.optString("af", "");
                                String reason = j.optString("reason", "");
                                String err = j.optString("err", "");
                                if (ok) {
                                    lastTrackErrLogged = "";
                                    SyncService.appendExternalLog("AI Track: aktif ("
                                            + Math.round(nx * 100) + "%," + Math.round(ny * 100) + "%"
                                            + (af.isEmpty() ? "" : (" " + af)) + ")"
                                            + (err.isEmpty() ? "" : (" err=" + err)));
                                } else if ("mf".equals(reason)) {
                                    mainHandler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            subjectTracker.stop();
                                            pendingTrackInit = false;
                                            if (focusReticle != null) focusReticle.setState(FocusReticleView.STATE_FAILED);
                                            if (liveAfBadge != null) {
                                                liveAfBadge.setText("MF MODE");
                                                liveAfBadge.setTextColor(0xFFF87171);
                                                liveAfBadge.setVisibility(View.VISIBLE);
                                            }
                                            Toast.makeText(ReceiverActivity.this, "Kamera sedang Manual Focus (MF)", Toast.LENGTH_SHORT).show();
                                        }
                                    });
                                }
                            } else {
                                String err = j.optString("err", "");
                                if (!err.isEmpty() && !err.equals(lastTrackErrLogged)) {
                                    lastTrackErrLogged = err;
                                    SyncService.appendExternalLog("AI Track err: " + err);
                                } else if (err.isEmpty()) {
                                    lastTrackErrLogged = "";
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                } finally {
                    if (!start) trackSteerBusy.set(false);
                }
            }
        }, start ? "ai-track-start" : "ai-track-steer").start();
    }

    private void maybeSteerCameraTrack(String host, int port, float nx, float ny, float scale) {
        long now = android.os.SystemClock.uptimeMillis();
        long elapsed = now - lastTrackSteerMs;
        float dist = (float) Math.hypot(nx - lastSteerNx, ny - lastSteerNy);
        boolean xyMoved = elapsed >= 280L && dist >= 0.04f;
        boolean zMoved = elapsed >= 600L && Math.abs(scale - lastSteerScale) >= 0.16f;
        if (!xyMoved && !zMoved) return;
        lastTrackSteerMs = now;
        lastSteerNx = nx;
        lastSteerNy = ny;
        lastSteerScale = scale;
        sendCameraTrack(host, port, nx, ny, false);
    }

    private void updateTrackOverlay(final SubjectTracker.Result r) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!liveOn || liveImg == null || liveImg.getDrawable() == null) return;
                if (r.state == SubjectTracker.STATE_LOST) {
                    if (focusReticle != null) focusReticle.setState(FocusReticleView.STATE_FAILED);
                    if (liveAfBadge != null) {
                        liveAfBadge.setText("AI LEPAS");
                        liveAfBadge.setTextColor(0xFFF87171);
                        liveAfBadge.setVisibility(View.VISIBLE);
                    }
                    mainHandler.removeCallbacks(hideReticleRunnable);
                    mainHandler.postDelayed(hideReticleRunnable, 1400L);
                    return;
                }
                Drawable d = liveImg.getDrawable();
                int dw = d.getIntrinsicWidth();
                int dh = d.getIntrinsicHeight();
                if (dw > 0 && dh > 0 && focusReticle != null) {
                    RectF rect = new RectF(0f, 0f, dw, dh);
                    Matrix m = liveImg.getImageMatrix();
                    if (m != null) m.mapRect(rect);
                    if (rect.width() > 1f && rect.height() > 1f) {
                        float px = rect.left + r.nx * rect.width();
                        float py = rect.top + r.ny * rect.height();
                        int st = (r.state == SubjectTracker.STATE_LOCKED)
                                ? FocusReticleView.STATE_TRACK_LOCK
                                : FocusReticleView.STATE_TRACK_SEARCH;
                        focusReticle.showAt(px, py, st, r.scale);
                    }
                }
                if (liveAfBadge != null) {
                    if (r.state == SubjectTracker.STATE_LOCKED) {
                        if (r.defocused) {
                            liveAfBadge.setText("AI DOF...");
                            liveAfBadge.setTextColor(0xFFFBBF24);
                        } else {
                            liveAfBadge.setText("AI TRACK");
                            liveAfBadge.setTextColor(0xFF22D3EE);
                        }
                    } else {
                        liveAfBadge.setText("AI CARI...");
                        liveAfBadge.setTextColor(0xFFFBBF24);
                    }
                    liveAfBadge.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    private void triggerTouchFocus(final String host, final int port, final float nx, final float ny) {
        final int seq = touchFocusSeq.incrementAndGet();
        final String qs = String.format(Locale.US, "?x=%.3f&y=%.3f", nx, ny);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String body = fetchControlGet(
                        "http://" + host + ":" + port + ROUTE_CAMERA_FOCUS + qs,
                        "http://" + host + ":" + port + ROUTE_CAMERA_FOCUS_LEGACY + qs,
                        1500, 3500);
                if (seq != touchFocusSeq.get()) return;
                boolean ok = false;
                boolean locked = false;
                long ms = -1L;
                int st = -1;
                String area = "";
                String err = "";
                String reason = "";
                if (body != null) {
                    try {
                        JSONObject j = new JSONObject(body);
                        ok = j.optBoolean("ok", false);
                        locked = j.optBoolean("locked", false);
                        ms = j.optLong("ms", -1L);
                        st = j.optInt("st", -1);
                        area = j.optString("area", "");
                        err = j.optString("err", "");
                        reason = j.optString("reason", "");
                    } catch (Exception ignored) {
                    }
                }
                final boolean fOk = ok;
                final boolean fLocked = locked;
                final long fMs = ms;
                final int fSt = st;
                final String fArea = area;
                final String fErr = err;
                final String fReason = reason;
                if (fOk && fLocked) {
                    SyncService.appendExternalLog("Touch AF: LOCK " + fMs + "ms"
                            + (fArea.isEmpty() ? "" : (" (" + fArea + ")")));
                } else if (!fReason.isEmpty()) {
                    SyncService.appendExternalLog("Touch AF: " + fReason + (fMs >= 0 ? (" " + fMs + "ms") : ""));
                } else {
                    SyncService.appendExternalLog("Touch AF: gagal st=" + fSt
                            + (fMs >= 0 ? (" " + fMs + "ms") : "")
                            + (fArea.isEmpty() ? "" : (" area=" + fArea))
                            + (fErr.isEmpty() ? "" : (" err=" + fErr)));
                }
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != touchFocusSeq.get()) return;
                        if (fOk && fLocked) {
                            if (focusReticle != null) focusReticle.setState(FocusReticleView.STATE_LOCKED);
                            if (liveAfBadge != null) {
                                liveAfBadge.setText(fMs >= 0 ? ("AF LOCK • " + fMs + "ms") : "AF LOCK");
                                liveAfBadge.setTextColor(0xFF4ADE80);
                                liveAfBadge.setVisibility(View.VISIBLE);
                            }
                        } else if ("mf".equals(fReason)) {
                            if (focusReticle != null) focusReticle.setState(FocusReticleView.STATE_FAILED);
                            if (liveAfBadge != null) {
                                liveAfBadge.setText("MF MODE");
                                liveAfBadge.setTextColor(0xFFF87171);
                                liveAfBadge.setVisibility(View.VISIBLE);
                            }
                            Toast.makeText(ReceiverActivity.this, "Kamera sedang Manual Focus (MF)", Toast.LENGTH_SHORT).show();
                        } else if ("busy".equals(fReason)) {
                            if (focusReticle != null) focusReticle.setState(FocusReticleView.STATE_FAILED);
                            if (liveAfBadge != null) {
                                liveAfBadge.setText("AF SIBUK");
                                liveAfBadge.setTextColor(0xFFFBBF24);
                                liveAfBadge.setVisibility(View.VISIBLE);
                            }
                        } else {
                            if (focusReticle != null) focusReticle.setState(FocusReticleView.STATE_FAILED);
                            if (liveAfBadge != null) {
                                String lbl = !fErr.isEmpty() ? ("AF ERR: " + fErr)
                                        : (fSt >= 0 ? ("AF GAGAL (" + fSt + ")") : "AF GAGAL");
                                liveAfBadge.setText(lbl);
                                liveAfBadge.setTextColor(0xFFF87171);
                                liveAfBadge.setVisibility(View.VISIBLE);
                            }
                        }
                        mainHandler.removeCallbacks(hideReticleRunnable);
                        mainHandler.postDelayed(hideReticleRunnable, 2200L);
                    }
                });
            }
        }, "touch-af").start();
    }

    private void sendCameraCancelFocus(final String host, final int port) {
        if (host == null || host.isEmpty()) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                fetchControlGet(
                        "http://" + host + ":" + port + ROUTE_CAMERA_FOCUS_CANCEL,
                        "http://" + host + ":" + port + ROUTE_CAMERA_FOCUS_CANCEL_LEGACY,
                        1500, 2000);
            }
        }, "cancel-af").start();
    }

    private void cancelRemoteFocus() {
        final String host = hostInput.getText().toString().trim();
        touchFocusSeq.incrementAndGet();
        subjectTracker.stop();
        pendingTrackInit = false;
        mainHandler.removeCallbacks(hideReticleRunnable);
        if (focusReticle != null) focusReticle.clear();
        if (liveAfBadge != null) liveAfBadge.setVisibility(View.GONE);
        if (host.isEmpty()) return;
        sendCameraCancelFocus(host, parsePort());
    }

    private String fetchControlGet(String primaryUrl, String legacyUrl, int connectMs, int readMs) {
        String res = doSimpleGet(primaryUrl, connectMs, readMs);
        if ("__404__".equals(res) && legacyUrl != null) {
            res = doSimpleGet(legacyUrl, connectMs, readMs);
        }
        return "__404__".equals(res) ? null : res;
    }

    private String doSimpleGet(String urlStr, int connectMs, int readMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("Connection", "close");
            int code = conn.getResponseCode();
            if (code == 404) return "__404__";
            if (code != 200) return null;
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
            byte[] b = new byte[256];
            int r;
            while ((r = in.read(b)) > 0) baos.write(b, 0, r);
            in.close();
            return baos.toString("UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String fmtRecTime(int sec) {
        int s = Math.max(0, sec);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void updateRecordButton(int recSec) {
        if (recordBtn == null) return;
        if (recSec >= 0) {
            recordBtn.setText("STOP " + fmtRecTime(recSec));
            recordBtn.setBackground(roundBg(0xFFEF4444, 10, 0, 0));
            recordBtn.setTextColor(0xFFFFFFFF);
        } else {
            recordBtn.setText("REC ●");
            recordBtn.setBackground(roundBg(0xFF3B1416, 10, 0xFF992E33, 1));
            recordBtn.setTextColor(0xFFFF8A8E);
        }
    }

    private void fireRemoteRecord() {
        final String host = hostInput.getText().toString().trim();
        if (host.isEmpty()) {
            Toast.makeText(this, "Isi IP kamera di tab SETUP", Toast.LENGTH_SHORT).show();
            return;
        }
        final int port = parsePort();
        recordBtn.setEnabled(false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                String msg = "Gagal akses rekam video";
                String body = fetchControlGet(
                        "http://" + host + ":" + port + ROUTE_CAMERA_RECORD,
                        "http://" + host + ":" + port + ROUTE_CAMERA_RECORD_LEGACY,
                        3000, 4000);
                if (body != null) {
                    try {
                        JSONObject j = new JSONObject(body);
                        ok = j.optBoolean("ok", false);
                        boolean nowRec = j.optBoolean("recording", false);
                        msg = ok
                                ? (nowRec ? "Mulai merekam video..." : "Menghentikan rekaman...")
                                : ("Kamera sibuk: " + j.optString("reason", "busy"));
                        if (ok) SyncService.appendExternalLog(nowRec ? "Video: mulai REC" : "Video: stop REC");
                    } catch (Exception e) {
                        msg = "Respon kamera tidak valid";
                    }
                } else {
                    msg = "Tidak terhubung ke kamera";
                }
                final String finalMsg = msg;
                final boolean finalOk = ok;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        recordBtn.setEnabled(true);
                        Toast.makeText(ReceiverActivity.this, finalMsg, finalOk ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "remote-rec").start();
    }

    private void fireRemoteShutter() {
        final String host = hostInput.getText().toString().trim();
        if (host.isEmpty()) {
            Toast.makeText(this, "Isi IP kamera di tab SETUP", Toast.LENGTH_SHORT).show();
            return;
        }
        final int port = parsePort();
        shutterBtn.setEnabled(false);
        if (liveOn) postLiveBadge("SHUTTER...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                String msg = "Gagal jepret";
                String body = fetchControlGet(
                        "http://" + host + ":" + port + ROUTE_CAMERA_SHOOT,
                        "http://" + host + ":" + port + ROUTE_CAMERA_SHOOT_LEGACY,
                        3000, 4000);
                if (body != null) {
                    try {
                        JSONObject j = new JSONObject(body);
                        ok = j.optBoolean("ok", false);
                        msg = ok ? "Shutter terkirim!" : ("Kamera sibuk: " + j.optString("reason", "busy"));
                    } catch (Exception e) {
                        msg = "Respon kamera tidak valid";
                    }
                } else {
                    msg = "Tidak terhubung ke kamera";
                }
                final String finalMsg = msg;
                final boolean finalOk = ok;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        shutterBtn.setEnabled(true);
                        if (!finalOk && liveOn) postLiveBadge("LIVE");
                        Toast.makeText(ReceiverActivity.this, finalMsg, finalOk ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "remote-shoot").start();
    }

    private void ensurePermsAndStart() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMS);
                return;
            }
        } else if (Build.VERSION.SDK_INT <= 28 && activeTreeUri.isEmpty()) {
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERMS);
                return;
            }
        }
        startSyncService();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_PERMS) {
            if (Build.VERSION.SDK_INT <= 28 && grantResults.length > 0 && grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Izin penyimpanan wajib untuk simpan ke Pictures/", Toast.LENGTH_LONG).show();
                return;
            }
            startSyncService();
        }
    }

    private void startSyncService() {
        String host = hostInput.getText().toString().trim();
        if (host.isEmpty()) {
            Toast.makeText(this, "Isi IP kamera di tab SETUP", Toast.LENGTH_SHORT).show();
            switchTab(TAB_SETUP);
            return;
        }
        applyLocationSetting(false);
        int port = parsePort();
        boolean syncOld = syncOldCheck.isChecked();
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString("last_host", host)
                .putInt("last_port", port)
                .putBoolean("sync_existing", syncOld)
                .putBoolean("auto_save", autoSaveEnabled)
                .putString("save_tree_uri", activeTreeUri)
                .putString("save_folder", activeFolder)
                .apply();

        Intent i = new Intent(this, SyncService.class);
        i.setAction(SyncService.ACTION_START);
        i.putExtra(SyncService.EXTRA_HOST, host);
        i.putExtra(SyncService.EXTRA_PORT, port);
        i.putExtra(SyncService.EXTRA_SYNC_EXISTING, syncOld);
        i.putExtra(SyncService.EXTRA_AUTO_SAVE, autoSaveEnabled);
        i.putExtra(SyncService.EXTRA_TREE_URI, activeTreeUri);
        i.putExtra(SyncService.EXTRA_FOLDER, activeFolder);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void stopSyncService() {
        Intent i = new Intent(this, SyncService.class);
        i.setAction(SyncService.ACTION_STOP);
        startService(i);
    }

    /**
     * Zero-buffer MJPEG Live View: network reader drops unrendered frames into AtomicReference
     * while decoder thread always decodes ONLY the newest frame with zero sleep backlog.
     */
    private void startLiveView() {
        final String host = hostInput.getText().toString().trim();
        if (host.isEmpty()) {
            Toast.makeText(this, "Isi IP kamera di tab SETUP", Toast.LENGTH_SHORT).show();
            switchTab(TAB_SETUP);
            return;
        }
        final int port = parsePort();
        final int myGen = liveSessionGen.incrementAndGet();
        liveOn = true;
        liveRunning = true;
        liveFpsWindowStart = 0L;
        liveFpsCount = 0;
        liveBytesAccum = 0L;
        liveStatusLogged = false;
        activeRecSec = -1;
        updateRecordButton(-1);
        latestLiveBytes.set(null);
        Bitmap stalePending = pendingUiBitmap.getAndSet(null);
        recycleBitmap(stalePending);
        if (liveHintText != null) liveHintText.setVisibility(View.GONE);
        liveToggleBtn.setText("Live View: ON");
        liveToggleBtn.setBackground(roundBg(0xFF3B1416, 6, 0xFF992E33, 1));
        liveToggleBtn.setTextColor(0xFFFF8A8E);
        liveStateBadge.setText("CONNECTING...");

        liveDecodeThread = new Thread(new Runnable() {
            @Override
            public void run() {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inPreferredConfig = Bitmap.Config.RGB_565;
                while (liveRunning && liveSessionGen.get() == myGen) {
                    byte[] frame = latestLiveBytes.getAndSet(null);
                    if (frame == null) {
                        synchronized (liveSignal) {
                            try { liveSignal.wait(250L); } catch (InterruptedException ignored) { break; }
                        }
                        continue;
                    }
                    Bitmap bmp = BitmapFactory.decodeByteArray(frame, 0, frame.length, opts);
                    if (bmp != null) {
                        if (!liveOn || liveSessionGen.get() != myGen) {
                            recycleBitmap(bmp);
                            break;
                        }
                        if (pendingTrackInit) {
                            pendingTrackInit = false;
                            subjectTracker.startTracking(bmp, pendingTrackNx, pendingTrackNy);
                        } else if (subjectTracker.isActive()) {
                            SubjectTracker.Result tr = subjectTracker.update(bmp);
                            updateTrackOverlay(tr);
                            if (tr.state == SubjectTracker.STATE_LOCKED) {
                                double speed = Math.hypot(tr.velNx, tr.velNy);
                                float leadX = 0f;
                                float leadY = 0f;
                                if (speed >= 0.008) {
                                    leadX = Math.max(-0.05f, Math.min(0.05f, tr.velNx * 1.2f));
                                    leadY = Math.max(-0.05f, Math.min(0.05f, tr.velNy * 1.2f));
                                }
                                float leadNx = Math.max(0.04f, Math.min(0.96f, tr.nx + leadX));
                                float leadNy = Math.max(0.04f, Math.min(0.96f, tr.ny + leadY));
                                maybeSteerCameraTrack(host, port, leadNx, leadNy, tr.scale);
                            } else if (tr.state == SubjectTracker.STATE_LOST) {
                                subjectTracker.stop();
                                SyncService.appendExternalLog("AI Track: objek lepas");
                                touchFocusSeq.incrementAndGet();
                                sendCameraCancelFocus(host, port);
                            }
                        }
                        Bitmap dropped = pendingUiBitmap.getAndSet(bmp);
                        recycleBitmap(dropped);
                        if (uiFrameScheduled.compareAndSet(false, true)) {
                            mainHandler.post(applyLiveBitmapRunnable);
                        }
                    }
                }
            }
        }, "live-decode-" + myGen);
        liveDecodeThread.start();

        liveNetThread = new Thread(new Runnable() {
            @Override
            public void run() {
                String streamPrimary = "http://" + host + ":" + port + ROUTE_LIVE_STREAM;
                String streamLegacy = "http://" + host + ":" + port + ROUTE_LIVE_STREAM_LEGACY;
                String framePrimary = "http://" + host + ":" + port + ROUTE_LIVE_FRAME;
                String frameLegacy = "http://" + host + ":" + port + ROUTE_LIVE_FRAME_LEGACY;
                String statusUrl = "http://" + host + ":" + port + "/api/live/status";
                boolean useLegacyStream = false;
                boolean useSnapshotFallback = false;
                while (liveRunning && liveSessionGen.get() == myGen) {
                    if (useSnapshotFallback) {
                        readSingleSnapshot(framePrimary, frameLegacy);
                        try { Thread.sleep(150L); } catch (InterruptedException ignored) { break; }
                        continue;
                    }
                    int rc = readMjpegStream(useLegacyStream ? streamLegacy : streamPrimary, statusUrl, myGen);
                    if (!liveRunning || liveSessionGen.get() != myGen) break;
                    if (rc == 404 && !useLegacyStream) {
                        useLegacyStream = true;
                        continue;
                    }
                    if (rc == 404) {
                        useSnapshotFallback = true;
                        continue;
                    }
                    logLiveStatusOnce(statusUrl, rc != 0);
                    // On normal timeout/disconnect (e.g. long shutter), reconnect MJPEG directly
                    postLiveBadge("RECONNECTING...");
                    try { Thread.sleep(200L); } catch (InterruptedException ignored) { break; }
                }
            }
        }, "live-mjpeg-" + myGen);
        liveNetThread.start();
    }

    private void logLiveStatusOnce(final String statusUrl, final boolean force) {
        if (!force && liveStatusLogged) return;
        liveStatusLogged = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                String body = doSimpleGet(statusUrl, 1500, 2000);
                if (body == null || "__404__".equals(body)) return;
                try {
                    JSONObject j = new JSONObject(body);
                    String eng = j.optString("engine", "?");
                    int w = j.optInt("w", 0);
                    int h = j.optInt("h", 0);
                    int fps = j.optInt("fps", 0);
                    int bytes = j.optInt("bytes", 0);
                    String err = j.optString("error", "");
                    String msg = "Live: " + eng
                            + (w > 0 ? (" " + w + "x" + h) : "")
                            + (fps > 0 ? (" " + fps + "fps") : "")
                            + (bytes > 0 ? (" " + Math.max(1, bytes / 1024) + "KB") : "")
                            + (err.isEmpty() ? "" : (" [" + err + "]"));
                    SyncService.appendExternalLog(msg);
                    if ("unsupported".equals(eng)) {
                        postLiveBadge("UNSUPPORTED" + (err.isEmpty() ? "" : (": " + err)));
                    }
                } catch (Exception ignored) {
                }
            }
        }, "live-status").start();
    }

    private int readMjpegStream(String urlStr, String statusUrl, int myGen) {
        HttpURLConnection conn = null;
        try {
            String q = liveFastMode ? "fast" : "hd";
            conn = (HttpURLConnection) new URL(urlStr + "?q=" + q + "&t=" + System.currentTimeMillis()).openConnection();
            activeLiveConn = conn;
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Connection", "close");
            int code = conn.getResponseCode();
            if (code != 200) return code;
            String ct = conn.getContentType();
            if (ct == null || !ct.toLowerCase(Locale.US).contains("multipart")) return 404;
            InputStream in = new BufferedInputStream(conn.getInputStream(), 16384);
            postLiveBadge("LIVE");
            while (liveRunning && liveSessionGen.get() == myGen) {
                String line = readAsciiLine(in);
                if (line == null) break;
                int contentLen = -1;
                int partRecSec = -1;
                if (line.startsWith("--")) {
                    while (liveRunning && liveSessionGen.get() == myGen) {
                        String hdr = readAsciiLine(in);
                        if (hdr == null) return 0;
                        if (hdr.isEmpty()) break;
                        String low = hdr.toLowerCase(Locale.US);
                        if (low.startsWith("content-length:")) {
                            try {
                                contentLen = Integer.parseInt(hdr.substring(15).trim());
                            } catch (NumberFormatException ignored) {
                            }
                        } else if (low.startsWith("x-rec:")) {
                            try {
                                partRecSec = Integer.parseInt(hdr.substring(6).trim());
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                    if (partRecSec != activeRecSec) {
                        activeRecSec = partRecSec;
                        final int uiRec = partRecSec;
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                updateRecordButton(uiRec);
                            }
                        });
                    }
                    if (contentLen > 64 && contentLen <= 600000) {
                        byte[] jpg = new byte[contentLen];
                        int off = 0;
                        while (off < contentLen && liveRunning && liveSessionGen.get() == myGen) {
                            int r = in.read(jpg, off, contentLen - off);
                            if (r <= 0) return 0;
                            off += r;
                        }
                        if (off == contentLen && liveSessionGen.get() == myGen) {
                            latestLiveBytes.set(jpg);
                            synchronized (liveSignal) {
                                liveSignal.notify();
                            }
                            if (!liveStatusLogged) logLiveStatusOnce(statusUrl, false);
                            long now = System.currentTimeMillis();
                            if (liveFpsWindowStart == 0L) {
                                liveFpsWindowStart = now;
                                liveFpsCount = 1;
                                liveBytesAccum = contentLen;
                            } else {
                                liveFpsCount++;
                                liveBytesAccum += contentLen;
                                long span = now - liveFpsWindowStart;
                                if (span >= 1000L) {
                                    int fps = Math.max(1, Math.round((liveFpsCount * 1000f) / span));
                                    long avgKb = Math.max(1L, (liveBytesAccum / Math.max(1, liveFpsCount)) / 1024L);
                                    String prefix = activeRecSec >= 0 ? ("REC " + fmtRecTime(activeRecSec) + " • ") : "LIVE • ";
                                    postLiveBadge(prefix + fps + " fps • " + avgKb + "KB");
                                    liveFpsWindowStart = now;
                                    liveFpsCount = 0;
                                    liveBytesAccum = 0L;
                                }
                            }
                        }
                    }
                }
            }
            return 0;
        } catch (IOException e) {
            return -1;
        } finally {
            if (activeLiveConn == conn) activeLiveConn = null;
            if (conn != null) conn.disconnect();
        }
    }

    private void readSingleSnapshot(String primaryUrl, String legacyUrl) {
        if (!tryReadSnapshot(primaryUrl)) {
            tryReadSnapshot(legacyUrl);
        }
    }

    private boolean tryReadSnapshot(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr + "?t=" + System.currentTimeMillis()).openConnection();
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(3000);
            conn.setRequestProperty("Connection", "close");
            int code = conn.getResponseCode();
            if (code == 404) return false;
            if (code == 200) {
                InputStream in = new BufferedInputStream(conn.getInputStream(), 16384);
                ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) > 0) baos.write(buf, 0, r);
                in.close();
                latestLiveBytes.set(baos.toByteArray());
                synchronized (liveSignal) {
                    liveSignal.notify();
                }
                postLiveBadge("LIVE");
            } else {
                postLiveBadge("WAIT / PAUSED");
            }
            return true;
        } catch (IOException e) {
            postLiveBadge("OFFLINE");
            return true;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void postLiveBadge(final String text) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (liveOn && liveStateBadge != null) liveStateBadge.setText(text);
            }
        });
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder(64);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\r') {
                int nxt = in.read();
                if (nxt >= 0 && nxt != '\n') return sb.toString();
                return sb.toString();
            }
            if (c == '\n') return sb.toString();
            if (sb.length() < 512) sb.append((char) c);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private void stopLiveView() {
        liveSessionGen.incrementAndGet();
        liveOn = false;
        liveRunning = false;
        final HttpURLConnection oldConn = activeLiveConn;
        activeLiveConn = null;
        if (oldConn != null) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try { oldConn.disconnect(); } catch (Throwable ignored) {}
                }
            }, "live-close").start();
        }
        liveFpsWindowStart = 0L;
        liveFpsCount = 0;
        liveBytesAccum = 0L;
        liveStatusLogged = false;
        activeRecSec = -1;
        updateRecordButton(-1);
        touchFocusSeq.incrementAndGet();
        subjectTracker.stop();
        pendingTrackInit = false;
        mainHandler.removeCallbacks(hideReticleRunnable);
        mainHandler.removeCallbacks(applyLiveBitmapRunnable);
        uiFrameScheduled.set(false);
        Bitmap stalePending = pendingUiBitmap.getAndSet(null);
        recycleBitmap(stalePending);
        latestLiveBytes.set(null);
        synchronized (liveSignal) {
            liveSignal.notifyAll();
        }
        if (liveNetThread != null) {
            liveNetThread.interrupt();
            liveNetThread = null;
        }
        if (liveDecodeThread != null) {
            liveDecodeThread.interrupt();
            liveDecodeThread = null;
        }
        if (liveImg != null) {
            liveImg.setImageBitmap(null);
        }
        recycleBitmap(liveBitmap);
        liveBitmap = null;
        if (focusReticle != null) focusReticle.clear();
        if (liveAfBadge != null) liveAfBadge.setVisibility(View.GONE);
        if (liveHintText != null) liveHintText.setVisibility(View.VISIBLE);
        if (liveToggleBtn != null) {
            liveToggleBtn.setText("Live View: OFF");
            liveToggleBtn.setBackground(roundBg(0xFF1E1E1E, 6, 0xFF333333, 1));
            liveToggleBtn.setTextColor(0xFFE5E5E5);
        }
        if (liveStateBadge != null) liveStateBadge.setText("OFF");
    }

    /** Crisp Sony-style 4-corner AF & AI Track reticle drawn directly above Live View. */
    private class FocusReticleView extends View {
        static final int STATE_HIDDEN = 0;
        static final int STATE_FOCUSING = 1;
        static final int STATE_LOCKED = 2;
        static final int STATE_FAILED = 3;
        static final int STATE_TRACK_LOCK = 4;
        static final int STATE_TRACK_SEARCH = 5;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float dispCx;
        private float dispCy;
        private float dispScale = 1.0f;
        private float targetCx;
        private float targetCy;
        private float targetScale = 1.0f;
        private boolean hasDispPos = false;
        private long lastAnimMs = 0L;
        private int state = STATE_HIDDEN;

        FocusReticleView(Context ctx) {
            super(ctx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setStrokeCap(Paint.Cap.SQUARE);
        }

        private boolean isTrackState(int st) {
            return st == STATE_TRACK_LOCK || st == STATE_TRACK_SEARCH;
        }

        void showAt(float x, float y, int st) {
            showAt(x, y, st, 1.0f);
        }

        void showAt(float x, float y, int st, float sc) {
            targetCx = x;
            targetCy = y;
            targetScale = Math.max(0.60f, Math.min(2.0f, sc));
            state = st;
            if (!hasDispPos || !isTrackState(st)) {
                dispCx = targetCx;
                dispCy = targetCy;
                dispScale = targetScale;
                hasDispPos = true;
                lastAnimMs = android.os.SystemClock.uptimeMillis();
            }
            postInvalidateOnAnimation();
        }

        void setState(int st) {
            state = st;
            postInvalidateOnAnimation();
        }

        void clear() {
            state = STATE_HIDDEN;
            hasDispPos = false;
            targetScale = 1.0f;
            dispScale = 1.0f;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (state == STATE_HIDDEN) return;
            if (state == STATE_LOCKED) paint.setColor(0xFF4ADE80);
            else if (state == STATE_FAILED) paint.setColor(0xFFF87171);
            else if (state == STATE_TRACK_LOCK) paint.setColor(0xFF22D3EE);
            else if (state == STATE_TRACK_SEARCH) paint.setColor(0xFFFBBF24);
            else paint.setColor(0xFFFBBF24);

            boolean isTrack = isTrackState(state);
            boolean keepAnimating = false;
            if (isTrack && hasDispPos) {
                long now = android.os.SystemClock.uptimeMillis();
                float dt = Math.max(0.001f, Math.min(0.05f, (now - lastAnimMs) / 1000f));
                lastAnimMs = now;
                float k = 1f - (float) Math.exp(-dt * 18f);
                dispCx += (targetCx - dispCx) * k;
                dispCy += (targetCy - dispCy) * k;
                dispScale += (targetScale - dispScale) * k;
                if (Math.abs(targetCx - dispCx) > 0.4f
                        || Math.abs(targetCy - dispCy) > 0.4f
                        || Math.abs(targetScale - dispScale) > 0.005f) {
                    keepAnimating = true;
                }
            }
            float cx = hasDispPos ? dispCx : targetCx;
            float cy = hasDispPos ? dispCy : targetCy;
            float sc = isTrack ? dispScale : 1.0f;
            float half = (isTrack ? dp(30) : dp(28)) * sc;
            float arm = dp(10);
            float l = cx - half;
            float t = cy - half;
            float r = cx + half;
            float b = cy + half;

            // Outer 4-corner brackets
            canvas.drawLine(l, t, l + arm, t, paint);
            canvas.drawLine(l, t, l, t + arm, paint);
            canvas.drawLine(r - arm, t, r, t, paint);
            canvas.drawLine(r, t, r, t + arm, paint);
            canvas.drawLine(l, b, l + arm, b, paint);
            canvas.drawLine(l, b - arm, l, b, paint);
            canvas.drawLine(r - arm, b, r, b, paint);
            canvas.drawLine(r, b - arm, r, b, paint);

            if (isTrack) {
                // Sony-style inner double-bracket frame + center crosshair
                float ih = dp(24) * sc;
                float ia = dp(6);
                float il = cx - ih;
                float it = cy - ih;
                float ir = cx + ih;
                float ib = cy + ih;
                paint.setStrokeWidth(dp(1));
                canvas.drawLine(il, it, il + ia, it, paint);
                canvas.drawLine(il, it, il, it + ia, paint);
                canvas.drawLine(ir - ia, it, ir, it, paint);
                canvas.drawLine(ir, it, ir, it + ia, paint);
                canvas.drawLine(il, ib, il + ia, ib, paint);
                canvas.drawLine(il, ib - ia, il, ib, paint);
                canvas.drawLine(ir - ia, ib, ir, ib, paint);
                canvas.drawLine(ir, ib - ia, ir, ib, paint);
                float ch = dp(4);
                canvas.drawLine(cx - ch, cy, cx + ch, cy, paint);
                canvas.drawLine(cx, cy - ch, cx, cy + ch, paint);
                paint.setStrokeWidth(dp(2));
            }
            if (keepAnimating) {
                postInvalidateOnAnimation();
            }
        }
    }

    private void loadSavedPreview(String path) {
        File f = new File(path);
        if (!f.exists()) return;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        int sample = 1;
        int max = Math.max(bounds.outWidth, bounds.outHeight);
        while (max / (sample * 2) >= 720) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap bmp = BitmapFactory.decodeFile(path, opts);
        if (bmp != null) {
            Bitmap old = syncBitmap;
            syncBitmap = bmp;
            syncPreviewImg.setImageBitmap(bmp);
            recycleBitmap(old);
        }
    }

    @Override
    public void onState(boolean running, String statusKind, String statusMsg,
                        int savedCount, int pendingCount, boolean autoSave,
                        String folderName, String treeUriStr, String latestFilePath, List<String> logs) {
        autoSaveEnabled = autoSave;
        activeTreeUri = treeUriStr != null ? treeUriStr : "";
        activeFolder = folderName != null ? folderName : "";
        String loc = SyncService.formatSaveLocation(activeTreeUri, activeFolder);
        headerSub.setText("Lokasi: " + loc);
        syncFolderLabel.setText("Simpan ke: " + loc);
        updateAutoSaveButtons();

        String btnText = running ? "HENTIKAN SYNC" : "MULAI SYNC";
        int btnBg = running ? 0xFFEF4444 : 0xFFFFFFFF;
        int btnFg = running ? 0xFFFFFFFF : 0xFF0A0A0A;
        syncStartStopBtn.setText(btnText);
        syncStartStopBtn.setBackground(roundBg(btnBg, 8, 0, 0));
        syncStartStopBtn.setTextColor(btnFg);
        setupStartStopBtn.setText(btnText);
        setupStartStopBtn.setBackground(roundBg(btnBg, 8, 0, 0));
        setupStartStopBtn.setTextColor(btnFg);

        hostInput.setEnabled(!running);
        portInput.setEnabled(!running);
        syncOldCheck.setEnabled(!running);

        if (!autoSave && pendingCount > 0 && running) {
            savePendingBtn.setVisibility(View.VISIBLE);
            savePendingBtn.setText("Simpan Baru (" + pendingCount + " JPG)");
        } else {
            savePendingBtn.setVisibility(View.GONE);
        }

        int dotCol = 0xFF555555;
        if ("ok".equals(statusKind)) dotCol = 0xFF4ADE80;
        else if ("warn".equals(statusKind)) dotCol = 0xFFFBBF24;
        else if ("err".equals(statusKind)) dotCol = 0xFFF87171;
        statusDot.setBackground(roundBg(dotCol, 8, 0, 0));
        statusText.setText(statusMsg);

        if (latestFilePath != null && !latestFilePath.isEmpty()) {
            boolean changed = !latestFilePath.equals(lastShownPreviewPath);
            lastShownPreviewPath = latestFilePath;
            if (changed) {
                loadSavedPreview(latestFilePath);
                syncPreviewCaption.setText("Foto Terbaru (" + savedCount + " JPG disimpan)");
            }
        }

        if (logs == null || logs.isEmpty()) {
            logView.setText("Belum ada transfer.");
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < logs.size(); i++) {
                if (i > 0) sb.append('\n');
                sb.append(logs.get(i));
            }
            logView.setText(sb.toString());
        }
    }

    private static void recycleBitmap(Bitmap b) {
        if (b != null && !b.isRecycled()) b.recycle();
    }

    private int parsePort() {
        try {
            int p = Integer.parseInt(portInput.getText().toString().trim());
            if (p > 0 && p <= 65535) return p;
        } catch (NumberFormatException ignored) {
        }
        return 8080;
    }

    private String detectWifiGateway() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm == null) return null;
            DhcpInfo dhcp = wm.getDhcpInfo();
            if (dhcp == null || dhcp.gateway == 0) return null;
            int g = dhcp.gateway;
            return (g & 0xFF) + "." + ((g >> 8) & 0xFF) + "." + ((g >> 16) & 0xFF) + "." + ((g >> 24) & 0xFF);
        } catch (Throwable t) {
            return null;
        }
    }

    private ScrollView makeTabScroll() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        return sv;
    }

    private LinearLayout makeTabColumn(ScrollView sv) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        int p = dp(14);
        ll.setPadding(p, p, p, dp(24));
        sv.addView(ll);
        return ll;
    }

    private LinearLayout makeCard() {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setBackground(roundBg(0xFF141414, 10, 0xFF262626, 1));
        int p = dp(14);
        ll.setPadding(p, p, p, p);
        return ll;
    }

    private TextView makeLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF9EA6B2);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private EditText makeInput(String hint, int inputType) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(0xFF666666);
        et.setTextColor(0xFFFFFFFF);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        et.setInputType(inputType);
        et.setSingleLine(true);
        et.setBackground(roundBg(0xFF0A0A0A, 6, 0xFF333333, 1));
        et.setPadding(dp(10), dp(9), dp(10), dp(9));
        return et;
    }

    private Button makeChip(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(0xFFE5E5E5);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setBackground(roundBg(0xFF1E1E1E, 6, 0xFF333333, 1));
        b.setPadding(dp(10), dp(7), dp(10), dp(7));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        return b;
    }

    private GradientDrawable roundBg(int fill, int radiusDp, int strokeCol, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) d.setStroke(dp(strokeDp), strokeCol);
        return d;
    }

    private LinearLayout.LayoutParams matchWrap(int topMargin, int bottomMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        lp.bottomMargin = bottomMargin;
        return lp;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
