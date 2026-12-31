package com.alphasim.app;

import android.app.Activity;
import android.app.DAConnectionManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.hardware.Camera;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.util.DisplayMetrics;
import android.util.Pair;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.sony.scalar.graphics.OptimizedImage;
import com.sony.scalar.graphics.OptimizedImageFactory;
import com.sony.scalar.hardware.CameraEx;
import com.sony.scalar.media.AvindexContentInfo;
import com.sony.scalar.media.MediaRecorder;
import com.sony.scalar.provider.AvindexStore;
import com.sony.scalar.sysutil.KeyStatus;
import com.sony.scalar.sysutil.ScalarInput;
import com.sony.scalar.sysutil.didep.Gpelibrary;
import com.sony.scalar.widget.OptimizedImageView;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Film Sim: applies film looks through the camera's own image pipeline (tone curve + colour matrix),
 * so the viewfinder, JPEGs and anything else the ISP renders carry the look.
 *
 * Controls (A7 II): Front dial = Shutter speed, Rear dial = Aperture (or Favourites when filter is On),
 * Control wheel = ISO (or change value in Fn menu), C1 = Before/After bypass,
 * C2 = Toggle Favourite, AF/MF-AEL (638)/DISP = Clean HUD, Delete = Bypass/Fav,
 * Fn = menu, Play = review photos, MOVIE = record video, MENU = exit.
 */
public class AlphaSimActivity extends Activity implements SurfaceHolder.Callback, CameraEx.ShutterListener {
    private static final int[] IDENTITY = {1024, 0, 0, 0, 1024, 0, 0, 0, 1024};
    // Mode dial positions as reported through ScalarInput (same values as the ISV_KEY_MODE_* scan codes).
    private static final int DIAL_AUTO = 535, DIAL_SUPERIOR_AUTO = 536, DIAL_P = 537, DIAL_S = 538, DIAL_A = 539, DIAL_M = 540;
    private static final int EV_DIAL = 620;

    private final Handler handler = new Handler();

    private FilmLibrary library;
    private SurfaceView surfaceView;
    private SurfaceHolder surfaceHolder;
    private boolean surfaceReady;
    private TextView filmBar, exposureBar, message, keyInfo;
    private TextView filmBrand, filmAcc, filmStrength, filmFav;
    private TextView batteryBar, serverBadge, modeBadge, isoBadge, wbBadge;
    private TextView driveBadge, focusModeBadge, focusAreaBadge, meteringBadge;
    private FocusBoxView focusBox;
    private FramingGuideView framingGuide;
    private MenuView menuView;
    private View topHudBar, bottomHudBar, filmPill, batteryWrap, batteryFill;
    private View camModeRail, focusModePill, afLockDot;
    private View confirmOverlay;
    private TextView confirmTitle, confirmBody, confirmNoBtn, confirmYesBtn;
    private View qrOverlay;
    private TextView qrTitle, qrText;
    private ImageView qrImage;
    private Bitmap qrBitmap;
    private boolean qrOpen;
    private int qrPage;
    private final String[] menuRowLabelsBuf = new String[MENU_WINDOW];
    private final String[] menuRowValsBuf = new String[MENU_WINDOW];
    private final int[] menuRowColorsBuf = new int[MENU_WINDOW];
    private boolean customLutsLoaded;
    private long lastSdLutScanMs;
    private long lastSdFrameScanMs;
    private static final long SD_SCAN_THROTTLE_MS = 5000L;
    private Typeface tfSemiBold, tfBold, tfExtraBold;
    private float uiScale = 1.0f;
    private String displaySpec = "640x480";
    private int batteryPct = -1;
    private boolean batteryRegistered;

    // Field controls & battery saver
    private boolean cleanHud;
    private boolean bypassLook;
    private boolean favOnly;
    private int framingGuideMode;
    private boolean hudDimmed;
    private static final long AUTO_DIM_MS = 15000L;
    private static final String[] GUIDE_NAMES = {
            "Off", "Rule of Thirds (3x3)", "16:9", "4:5", "2.35:1",
            "3x3 + 16:9", "3x3 + 4:5", "3x3 + 2.35:1"
    };

    private CameraEx camera;
    private boolean takingPicture;
    private boolean pausing;

    // Look state
    private FilmLibrary.Film film;
    private FilmLibrary.Look look;
    private final Map<String, FilmLibrary.Look> lookCache = new HashMap<String, FilmLibrary.Look>();
    private final int[] tmpGamma = new int[1024];
    private final byte[] tmpGammaBytes = new byte[2048];
    private final int[] tmpMatrix = new int[9];
    private int strength = 100;

    // Fn menu: one row per setting, grouped into 7 category tabs (FRAMES & SERVER have dedicated tabs)
    private static final String[] MENU_ROWS = {"Brand", "Film", "Favourite", "Favs filter", "Strength",
            "Saved LUT", "Add from SD", "Delete LUT", "Delete All LUTs", "Restore Builtin",
            "WB", "Kelvin", "Drive mode", "Focus mode", "Focus area", "Lock-on AF", "Metering",
            "Framing guide", "D-Range", "Halation", "Grain", "Copy size", "RAW format",
            "Saved Frame", "Add Frame SD", "Delete Frame",
            "File Server", "Mode", "Auto Sync", "Batt Guard", "QR & Info"};
    private static final int ROW_BRAND = 0, ROW_FILM = 1, ROW_FAV = 2, ROW_FAV_FILTER = 3, ROW_STRENGTH = 4,
            ROW_LUT_PICK = 5, ROW_LUT_IMPORT = 6, ROW_LUT_DELETE = 7, ROW_BRAND_DELETE = 8, ROW_BUILTIN_RESTORE = 9,
            ROW_WB = 10, ROW_KELVIN = 11, ROW_DRIVE = 12, ROW_FMODE = 13, ROW_FAREA = 14, ROW_TRACKING = 15, ROW_METER = 16,
            ROW_GUIDE = 17, ROW_DRO = 18, ROW_HALATION = 19, ROW_GRAIN = 20, ROW_SIZE = 21, ROW_RAW = 22,
            ROW_FRAME_PICK = 23, ROW_FRAME_IMPORT = 24, ROW_FRAME_DELETE = 25,
            ROW_SRV_TOGGLE = 26, ROW_SRV_MODE = 27, ROW_SRV_SYNC = 28, ROW_SRV_BATT_GUARD = 29, ROW_SRV_QR = 30;
    private static final String[] TAB_NAMES = {"FILM", "MY LUTS", "CAMERA", "COLOR", "EFFECTS", "FRAMES", "SERVER"};
    private static final int[][] TAB_ROWS = {
            {ROW_BRAND, ROW_FILM, ROW_STRENGTH, ROW_FAV, ROW_FAV_FILTER},
            {ROW_LUT_PICK, ROW_LUT_IMPORT, ROW_LUT_DELETE, ROW_BRAND_DELETE, ROW_BUILTIN_RESTORE},
            {ROW_DRIVE, ROW_FMODE, ROW_FAREA, ROW_TRACKING, ROW_METER},
            {ROW_WB, ROW_KELVIN, ROW_DRO, ROW_GUIDE},
            {ROW_HALATION, ROW_GRAIN, ROW_SIZE, ROW_RAW},
            {ROW_FRAME_PICK, ROW_FRAME_IMPORT, ROW_FRAME_DELETE},
            {ROW_SRV_TOGGLE, ROW_SRV_MODE, ROW_SRV_SYNC, ROW_SRV_BATT_GUARD, ROW_SRV_QR}
    };
    private InternalFrames internalFrames;
    private String webFrameId = "none";
    private final List<String> savedFrameFiles = new ArrayList<String>();
    private final List<File> sdFrameFiles = new ArrayList<File>();
    private int sdFrameImportIdx = 0;
    private CameraWifiHelper wifiHelper;
    private CameraFileServer fileServer;
    private CameraLiveView liveView;
    private int serverMode = CameraWifiHelper.MODE_OFF;
    private int serverPreferredMode = CameraWifiHelper.MODE_HOTSPOT;
    private boolean serverAutoSync = true;
    private boolean serverBatteryGuard = false;
    private boolean serverWifiReady;
    private volatile boolean serverTxActive;
    private volatile boolean serverTxPausedShoot;
    private volatile boolean serverTxPausedBatt;
    private String lastServerBadgeText = "";
    private int lastServerBadgeColor = 0;
    private String serverStatus = "Stopped";
    private String serverSsid = "-";
    private String serverPass = "-";
    private String serverIp = "";
    private final Set<String> knownJpegPaths = new HashSet<String>();
    private boolean knownJpegsSeeded;
    private InternalLuts internalLuts;
    private int manageLutIdx;
    private final List<File> sdLutFiles = new ArrayList<File>();
    private int sdImportIdx;
    private final Map<String, FilmLibrary.Look> sdPreviewCache = new HashMap<String, FilmLibrary.Look>();
    private FilmLibrary.Look sdPreviewLook;
    private String sdPreviewName;
    private final AtomicInteger sdPreviewGen = new AtomicInteger(0);
    private final Object sdPreviewLock = new Object();
    private File sdPreviewPendingFile;
    private boolean sdPreviewWorkerRunning;
    private boolean pendingMenuFilm;
    private boolean pendingLutPick;
    private static final int CONFIRM_NONE = 0, CONFIRM_DEL_FILM = 1, CONFIRM_DEL_BRAND = 2,
            CONFIRM_RESTORE_BUILTIN = 3, CONFIRM_IMPORT_SD = 4, CONFIRM_SERVER_MODE = 5,
            CONFIRM_IMPORT_FRAME = 6, CONFIRM_DEL_FRAME = 7;
    private int pendingConfirmType = CONFIRM_NONE;
    private FilmLibrary.Film pendingConfirmFilm;
    private String pendingConfirmBrand;
    private String pendingConfirmFrameName;
    private boolean confirmChoiceYes;
    private int pendingConfirmServerMode;
    private int pendingConfirmImportIdx;
    private int pendingConfirmFrameImportIdx = -1;
    private String pendingConfirmTitle = "";
    private String pendingConfirmBody = "";
    private final Set<String> hiddenFilms = new LinkedHashSet<String>();
    private int menuTab = 0;
    private int menuTabRow = 1;
    /** Rows of the menu shown at once, so most of the picture stays visible while changing films. */
    private static final int MENU_WINDOW = 5;
    /** RAW recording modes the camera offers (compress / uncompress) and the one chosen; the app's own shooting session
     *  did not inherit the camera menu's uncompressed setting, so it is set here. */
    private final List<String> rawModes = new ArrayList<String>();
    private String rawMode = "";
    /** Keys that toggle something ignore auto-repeat and a second press within this many ms. */
    private static final long TOGGLE_GAP_MS = 250;
    private long lastToggleTime;
    private int lastToggleKey;
    private static final String[] GRAIN_NAMES = {"Off", "Fine", "Medium", "Heavy", "Coarse", "Auto"};
    /** Grain setting that picks the level from the film's speed, like the real stock. */
    private static final int GRAIN_AUTO = 5;
    private static final int[] FILM_SPEEDS = {20, 25, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800,
            1000, 1600, 3000, 3200};
    private static final String FAVOURITES = "Favourites";
    /** These looks come from spektrafilm's film models; its licence asks for this credit wherever they are used. */
    private static final String SPEKTRAFILM = "Spektrafilm";
    private static final String SPEKTRAFILM_CREDIT = "Derived from spektrafilm by Andrea Volpato, CC BY-SA 4.0";
    private static final String DEVELOP = "Develop";
    private static final String DEVELOP_CREDIT = "From Develop's film engine, after spektrafilm by Andrea Volpato, CC BY-SA 4.0";
    private boolean menuOpen;
    private int menuRow = ROW_FILM;
    private final Set<String> favourites = new LinkedHashSet<String>();
    // After-shot develop effects; any of them makes a developed copy in ALPHASIM/DEV
    private boolean halation;
    private int grain;
    private boolean largeCopy;
    // Sony's D-Range Optimizer: 0 off, 1 auto, 2.. level 1..maxDro
    private int dro;
    private int maxDro = 5;
    private List<String> droModes = new ArrayList<String>();

    // White balance panel
    private static final String[] WB_ORDER = {"auto", "daylight", "shade", "cloudy-daylight", "incandescent",
            "warm-fluorescent", "fluorescent-coolwhite", "fluorescent-daywhite", "fluorescent-daylight", "flash", "color-temp"};
    private static final String WB_KELVIN = "color-temp";
    private final List<String> wbModes = new ArrayList<String>();
    private String wbMode = "auto";
    private int kelvin = 5500, minKelvin = 2500, maxKelvin = 9900;
    private String savedWb;
    private int savedKelvin;
    private int menuBrand;
    private int menuFilm;

    // Exposure state
    private String sceneMode = "";
    private List<String> supportedSceneModes = new ArrayList<String>();
    private List<Integer> isoValues = new ArrayList<Integer>();
    private int minEv, maxEv;
    private float evStep;
    private int shutterN, shutterD;
    /** F-number x100 from the lens; 0 with a manual lens, which doesn't report one. */
    private int aperture;
    private int autoIso;
    private int meterLevel = Integer.MIN_VALUE;

    // Dirty-state caches to prevent redundant UI allocations/redraws
    private int lastExpIso = Integer.MIN_VALUE, lastExpAutoIso = Integer.MIN_VALUE, lastExpEv = Integer.MIN_VALUE;
    private int lastExpAp = Integer.MIN_VALUE, lastExpSn = Integer.MIN_VALUE, lastExpSd = Integer.MIN_VALUE;
    private int lastExpMeter = Integer.MIN_VALUE, lastExpKelvin = -1, lastBattPct = -1;
    private boolean lastBattVis = false, lastBattDim = false, lastExpDim = false;
    private String lastExpScene = "", lastExpWb = "", lastModeKey = "", lastFilmKey = null, lastCamModesKey = null;
    private long lastApertureMsgTime;

    // Camera modes: Drive, Focus Mode, Focus Area, Metering Mode & AF Lock
    private static class DriveOpt {
        final String driveMode, burstSpeed, shortLabel, menuLabel;
        final int selfTimer;
        DriveOpt(String dm, String bs, int st, String sl, String ml) {
            this.driveMode = dm; this.burstSpeed = bs; this.selfTimer = st;
            this.shortLabel = sl; this.menuLabel = ml;
        }
    }
    private static class FocusOpt {
        final String focusMode, afMode, label;
        FocusOpt(String fm, String afm, String lbl) {
            this.focusMode = fm; this.afMode = afm; this.label = lbl;
        }
    }
    private static class FocusAreaOpt {
        final String mode, spotSize, shortLabel, menuLabel;
        FocusAreaOpt(String m, String sz, String sl, String ml) {
            this.mode = m; this.spotSize = sz; this.shortLabel = sl; this.menuLabel = ml;
        }
    }
    private static final int SPOT_STEP = 100, SPOT_LIMIT = 850;
    private final List<DriveOpt> driveOpts = new ArrayList<DriveOpt>();
    private final List<FocusOpt> focusOpts = new ArrayList<FocusOpt>();
    private final List<FocusAreaOpt> focusAreaOpts = new ArrayList<FocusAreaOpt>();
    private final List<String> meteringModes = new ArrayList<String>();
    private String driveMode = "", burstSpeed = "", focusMode = "", afMode = "", focusArea = "", focusSpotSize = "", meteringMode = "";
    private int selfTimer, spotX, spotY;
    private String savedDriveMode = "", savedBurstSpeed = "", savedFocusMode = "", savedAfMode = "", savedFocusArea = "", savedFocusSpotSize = "", savedMeteringMode = "";
    private int savedSelfTimer = -1, savedSpotX = 0, savedSpotY = 0;
    private boolean hasSavedSpot;
    private boolean afLocked;
    private volatile boolean afWorking;
    private volatile String lastTrackErr = "";
    private int lastAfAnchorX, lastAfAnchorY;
    private long lastAfReengageMs;
    private final Object touchAfLock = new Object();
    private volatile int touchAfGen;
    private boolean touchAfArmed;
    private boolean touchAfSawWorking;
    private boolean touchAfDone;
    private boolean touchAfLockedResult;
    private int touchAfLastStatus = -1;
    private volatile boolean aiTrackActive = false;
    private final Runnable touchAfStopCRunnable = new Runnable() {
        public void run() {
            if (!s1Held && !takingPicture && !manualFocusHold && camera != null
                    && CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C.equals(afMode)) {
                try {
                    camera.getNormalCamera().cancelAutoFocus();
                } catch (Throwable ignored) {
                }
            }
        }
    };
    private boolean trackingSupported;
    private boolean trackingAreaSupported;
    private boolean trackingEnabled, savedTrackingEnabled, hasSavedTracking;
    private boolean trackingActive, trackingLocked;
    private static final int TRACK_NONE = 0, TRACK_API = 1, TRACK_TRIGGER_ENTER = 2, TRACK_AFC_AREA = 3;
    private int trackMethod = TRACK_NONE;
    private final List<String> afStartTriggers = new ArrayList<String>();
    private final Rect tmpTrackUnion = new Rect();
    private boolean focusHoldSupported;
    private boolean focusHoldActive;
    private boolean manualFocusHold;
    private boolean pendingCancelAf;
    private boolean s1Held;
    private boolean shutterHeld;

    // In-app playback
    /** Created only while reviewing photos: kept in the layout it stopped hidden overlays from clearing. */
    private OptimizedImageView playView;
    private RelativeLayout root;
    private TextView playInfo;
    private boolean playback;
    private final List<String> playFiles = new ArrayList<String>();
    private int playIndex;
    private int playGen;
    private PlaybackWorker playbackWorker;
    private volatile Map<String, File> devCopyCache = new HashMap<String, File>();
    private boolean overlayFullColour;
    private OptimizedImage playImage;
    private volatile Map<String, String> shotFilms = new HashMap<String, String>();
    /** Shows the developed copy (halation, grain) over the original when one exists. */
    private ImageView devView;
    private Bitmap devBitmap;
    private boolean showDeveloped = true;
    /** The developed copy decoded by Sony's viewer, which shows full colour (the app's overlay is 16 levels per colour). */
    private OptimizedImage devImage;

    /** Info about the photo currently displayed in playback. */
    private String playName = "";
    private int playOrientation = 1;
    private String playExif = "";
    private boolean playHasDev, playDevShown;

    // Video: the camera is reopened in movie mode for recording, then back in photo mode afterwards.
    private MediaRecorder recorder;
    private boolean movieMode;
    private boolean recording;
    private boolean writingVideo;
    private boolean startWhenReady;
    private int recTime = -1;
    private int returnToPhotoWaited;
    private String pendingShotLabel = "";
    private long pendingShotTime;

    // Developed copies, made in the background after each shot
    private Developer developer;
    private int developing;
    private FilmLibrary.Film shotFilm;
    /** Newest files before the next shot. The camera's clock can't be trusted (it reads 1970), so new files are
     * the ones that weren't there before. */
    private volatile File knownPhoto, knownJpeg;
    /** The saved film when it's one of the user's LUTs, which only exist once they've been loaded. */
    private String pendingFilmKey;
    private String pendingCustomPath;
    private String pendingCustomName;
    private boolean explicitNoFilm;
    private boolean restoringPrefs;
    private static final String PREF_NO_FILM = "NONE";
    private Thread customLoader;
    private long exitConfirmUntil;

    private BufferedWriter logWriter;
    private final SimpleDateFormat logFmt = new SimpleDateFormat("HH:mm:ss");
    private final Date logDate = new Date();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);
        surfaceView = (SurfaceView) findViewById(R.id.surfaceView);
        surfaceHolder = surfaceView.getHolder();
        surfaceHolder.setType(SurfaceHolder.SURFACE_TYPE_PUSH_BUFFERS);
        surfaceHolder.addCallback(this);
        filmPill = findViewById(R.id.filmPill);
        filmBrand = (TextView) findViewById(R.id.filmBrand);
        filmBar = (TextView) findViewById(R.id.filmBar);
        filmAcc = (TextView) findViewById(R.id.filmAcc);
        filmStrength = (TextView) findViewById(R.id.filmStrength);
        filmFav = (TextView) findViewById(R.id.filmFav);
        exposureBar = (TextView) findViewById(R.id.exposureBar);
        batteryWrap = findViewById(R.id.batteryWrap);
        batteryFill = findViewById(R.id.batteryFill);
        batteryBar = (TextView) findViewById(R.id.batteryBar);
        modeBadge = (TextView) findViewById(R.id.modeBadge);
        isoBadge = (TextView) findViewById(R.id.isoBadge);
        wbBadge = (TextView) findViewById(R.id.wbBadge);
        framingGuide = (FramingGuideView) findViewById(R.id.framingGuide);
        focusBox = (FocusBoxView) findViewById(R.id.focusBox);
        camModeRail = findViewById(R.id.camModeRail);
        focusModePill = findViewById(R.id.focusModePill);
        driveBadge = (TextView) findViewById(R.id.driveBadge);
        focusModeBadge = (TextView) findViewById(R.id.focusModeBadge);
        focusAreaBadge = (TextView) findViewById(R.id.focusAreaBadge);
        meteringBadge = (TextView) findViewById(R.id.meteringBadge);
        afLockDot = findViewById(R.id.afLockDot);
        topHudBar = findViewById(R.id.topHudBar);
        bottomHudBar = findViewById(R.id.bottomHudBar);
        menuView = (MenuView) findViewById(R.id.menuView);
        if (menuView != null) menuView.setTabNames(TAB_NAMES);
        serverBadge = (TextView) findViewById(R.id.serverBadge);
        internalLuts = new InternalLuts(this);
        internalFrames = new InternalFrames(this);
        savedFrameFiles.clear();
        savedFrameFiles.addAll(internalFrames.listSaved());
        message = (TextView) findViewById(R.id.message);
        keyInfo = (TextView) findViewById(R.id.keyInfo);
        root = (RelativeLayout) findViewById(R.id.root);
        playInfo = (TextView) findViewById(R.id.playInfo);
        confirmOverlay = findViewById(R.id.confirmOverlay);
        confirmTitle = (TextView) findViewById(R.id.confirmTitle);
        confirmBody = (TextView) findViewById(R.id.confirmBody);
        confirmNoBtn = (TextView) findViewById(R.id.confirmNoBtn);
        confirmYesBtn = (TextView) findViewById(R.id.confirmYesBtn);
        qrOverlay = findViewById(R.id.qrOverlay);
        qrTitle = (TextView) findViewById(R.id.qrTitle);
        qrImage = (ImageView) findViewById(R.id.qrImage);
        qrText = (TextView) findViewById(R.id.qrText);
        initHudFonts();
        applyDisplayScaleIfNeeded();
        developer = new Developer(new File(new File(Environment.getExternalStorageDirectory(), "ALPHASIM"), "DEV"),
                new Developer.Listener() {
                    public boolean cameraBusy() {
                        return takingPicture || recording || writingVideo;
                    }

                    public void onStatus(final int queued) {
                        runOnUiThread(new Runnable() {
                            public void run() {
                                developing = queued;
                                refreshFilmBar();
                                if (playback) refreshPlayInfo();
                            }
                        });
                    }

                    public void onDone(final String source, final File result, final long millis) {
                        cacheDevFile(result);
                        if (fileServer != null) fileServer.notifyNewJpeg(result, true);
                        runOnUiThread(new Runnable() {
                            public void run() {
                                log("developed " + source + " -> " + result.getName() + " in " + millis + " ms: " + developer.lastTiming + " (" + developer.memNote + ")");
                                showMessage("Developed copy saved: " + result.getName() + " (" + (millis / 1000) + " s)");
                                if (playback) showPhoto();
                            }
                        });
                    }

                    public void onFailed(final String source, final Throwable error) {
                        if (fileServer != null && knownJpeg != null && knownJpeg.getName().equals(source)) {
                            fileServer.notifyNewJpeg(knownJpeg, false);
                        }
                        runOnUiThread(new Runnable() {
                            public void run() {
                                log("develop " + source + " failed: " + error);
                                showMessage("Developing failed: " + error.getMessage());
                            }
                        });
                    }
                });
        try {
            library = new FilmLibrary(getAssets());
            List<FilmLibrary.Film> savedCustom = internalLuts.loadSaved();
            if (!savedCustom.isEmpty()) library.setCustom(savedCustom);
            customLutsLoaded = true;
        } catch (IOException e) {
            message.setText("Could not load films: " + e);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        pausing = false;
        openLog();
        log("display " + displaySpec + " scale " + uiScale);
        notifyAppInfo();
        restorePrefs();
        registerBatteryReceiver();
        final File dcim = new File(Environment.getExternalStorageDirectory(), "DCIM");
        new Thread(new Runnable() {
            public void run() {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                knownPhoto = newestPhoto(dcim);
                knownJpeg = newestJpeg(dcim);
                seedKnownJpegs(dcim);
            }
        }, "dcim-scan").start();
        if (!openCamera()) return;
        readCapabilities();
        startShooting();
        // SD /LUTS/ is NEVER auto-saved to internal camera memory; load only LUTs already saved by user.
        if (library != null && internalLuts != null) {
            if (!customLutsLoaded) {
                library.setCustom(internalLuts.loadSaved());
                customLutsLoaded = true;
            }
            if (pendingFilmKey != null) {
                FilmLibrary.Film f = matchPendingCustomFilm();
                clearPendingCustom();
                if (f != null) selectFilm(f);
                else if (library.defaultFilm() != null) selectFilm(library.defaultFilm());
            }
            refreshAll();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        pausing = true;
        unregisterBatteryReceiver();
        commitPendingMenuFilm();
        commitPendingLutPick();
        clearSdPreview();
        developer.cancel();
        handler.removeCallbacksAndMessages(null);
        if (hudDimmed) setHudDimmed(false);
        savePrefs(true);
        closeQrPopup();
        if (liveView != null) liveView.stop();
        stopFileServer();
        closePlayback(false);
        closeCamera();
        movieMode = false;
        writingVideo = false;
        takingPicture = false;
        s1Held = false;
        shutterHeld = false;
        log("exit");
        closeLog();
    }

    /** Settings that have to be (re)applied every time the camera is opened. */
    private void startShooting() {
        if (savedWb != null) setWhiteBalance(savedWb, savedKelvin, false);
        applyRawMode();
        applyDro();
        applyModeDial();
        if (!movieMode) applySavedCameraModes();
        else applyMovieAfMode();
        refreshTrackingAndAreaCapabilities();
        applyEvDial();
        resetCameraColorBaseline();
        applyLook();
        applyFramingGuide();
        refreshAll();
        handler.removeCallbacks(poll);
        handler.postDelayed(poll, 4000);
        resetIdleTimer();
    }

    private boolean openCamera() {
        try {
            if (movieMode) {
                CameraEx.OpenOptions opts = new CameraEx.OpenOptions();
                opts.setRecordingMode(1);
                camera = CameraEx.open(0, opts);
            } else {
                camera = CameraEx.open(0, null);
            }
            camera.setShutterListener(this);
            camera.setShutterSpeedChangeListener(new CameraEx.ShutterSpeedChangeListener() {
                public void onShutterSpeedChange(final CameraEx.ShutterSpeedInfo info, CameraEx c) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            shutterN = info.currentShutterSpeed_n;
                            shutterD = info.currentShutterSpeed_d;
                            refreshExposureBar();
                        }
                    });
                }
            });
            camera.setAutoISOSensitivityListener(new CameraEx.AutoISOSensitivityListener() {
                public void onChanged(final int iso, CameraEx c) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            autoIso = iso;
                            refreshExposureBar();
                        }
                    });
                }
            });
            camera.setProperExposureLevelCallback(new CameraEx.ProperExposureLevelCallback() {
                public void onControlLevelNotify(final int level, CameraEx c) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            meterLevel = level;
                            refreshExposureBar();
                        }
                    });
                }
            });
            try {
                camera.setApertureChangeListener(new CameraEx.ApertureChangeListener() {
                    public void onApertureChange(final CameraEx.ApertureInfo info, CameraEx c) {
                        runOnUiThread(new Runnable() {
                            public void run() {
                                aperture = info.currentAperture;
                                refreshExposureBar();
                            }
                        });
                    }
                });
            } catch (Throwable t) {
                log("aperture listener failed: " + t);
            }
            if (!movieMode) {
                try {
                    camera.setAutoFocusDoneListener(new CameraEx.AutoFocusDoneListener() {
                        public void onDone(final int status, final int[] index, CameraEx c) {
                            synchronized (touchAfLock) {
                                if (touchAfArmed && !touchAfDone) {
                                    touchAfLastStatus = status;
                                    if (status == CameraEx.AutoFocusDoneListener.STATUS_WORKING) {
                                        touchAfSawWorking = true;
                                    } else if (status == CameraEx.AutoFocusDoneListener.STATUS_LOCK
                                            || status == CameraEx.AutoFocusDoneListener.STATUS_CONTINUOUS
                                            || status == CameraEx.AutoFocusDoneListener.STATUS_LOCK_WARM
                                            || status == CameraEx.AutoFocusDoneListener.STATUS_LOCK_WARN) {
                                        touchAfLockedResult = true;
                                        touchAfDone = true;
                                        touchAfArmed = false;
                                        touchAfLock.notifyAll();
                                        if (!aiTrackActive && CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C.equals(afMode)) {
                                            handler.removeCallbacks(touchAfStopCRunnable);
                                            handler.postDelayed(touchAfStopCRunnable, 120L);
                                        }
                                    } else if (touchAfSawWorking) {
                                        touchAfLockedResult = false;
                                        touchAfDone = true;
                                        touchAfArmed = false;
                                        touchAfLock.notifyAll();
                                    }
                                }
                            }
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    if (takingPicture) return;
                                    boolean prevLocked = afLocked;
                                    boolean mf = isManualFocus();
                                    boolean locked = !mf && (status == CameraEx.AutoFocusDoneListener.STATUS_LOCK
                                            || status == CameraEx.AutoFocusDoneListener.STATUS_CONTINUOUS);
                                    boolean working = !mf && status == CameraEx.AutoFocusDoneListener.STATUS_WORKING;
                                    afLocked = locked;
                                    afWorking = working;
                                    if (focusBox != null) focusBox.setAfState(afLocked, working, (locked || working) ? index : null);
                                    if (afLocked != prevLocked) refreshCameraModes();
                                }
                            });
                        }
                    });
                } catch (Throwable t) {
                    log("af done listener failed: " + t);
                }
                try {
                    camera.setFocusAreaListener(new CameraEx.FocusAreaListener() {
                        public void onChanged(final CameraEx.FocusAreaInfos infos, CameraEx c) {
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    if (infos != null && CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING.equals(infos.focusAreaMode)) {
                                        if (focusBox != null) focusBox.setFocusAreaInfos(infos);
                                        return;
                                    }
                                    boolean modeChanged = false;
                                    if (infos != null && !trackingActive && infos.focusAreaMode != null && infos.focusAreaMode.length() > 0) {
                                        modeChanged = !infos.focusAreaMode.equals(focusArea);
                                        focusArea = infos.focusAreaMode;
                                    }
                                    if (focusBox != null) {
                                        focusBox.setFocusAreaInfos(infos);
                                        if (trackingActive && infos != null && infos.rectInfos != null) {
                                            Rect r = extractEnabledUnion(infos.rectInfos, 3);
                                            if (r != null) focusBox.setTrackingRect(r);
                                        }
                                    }
                                    if (modeChanged) refreshCameraModes();
                                }
                            });
                        }
                    });
                } catch (Throwable t) {
                    log("focus area listener failed: " + t);
                }
                try {
                    camera.setTrackingFocusListener(new CameraEx.TrackingFocusListener() {
                        public void onChanged(final CameraEx.TrackingFocusInfo info, CameraEx c) {
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    String st = info != null && info.state != null ? info.state : "";
                                    boolean nextActive = CameraEx.TrackingFocusInfo.TRACK_ON.equals(st)
                                            || CameraEx.TrackingFocusInfo.DETECTED.equals(st)
                                            || CameraEx.TrackingFocusInfo.SCANNING.equals(st);
                                    boolean nextLocked = CameraEx.TrackingFocusInfo.TRACK_ON.equals(st)
                                            || CameraEx.TrackingFocusInfo.DETECTED.equals(st);
                                    boolean changed = nextActive != trackingActive || nextLocked != trackingLocked;
                                    trackingActive = nextActive;
                                    trackingLocked = nextLocked;
                                    if (!trackingActive) {
                                        trackMethod = TRACK_NONE;
                                        if (focusBox != null) focusBox.setTrackingRect(null);
                                    }
                                    if (focusBox != null) {
                                        focusBox.setTrackingState(trackingEnabled, trackingActive, trackingLocked);
                                    }
                                    if (changed) refreshCameraModes();
                                }
                            });
                        }
                    });
                } catch (Throwable t) {
                    log("tracking focus listener failed: " + t);
                }
                try {
                    CameraEx.AutoPictureReviewControl aprc = new CameraEx.AutoPictureReviewControl();
                    camera.setAutoPictureReviewControl(aprc);
                    aprc.setPictureReviewTime(0);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            log("CameraEx.open failed: " + t);
            message.setText("Camera open failed: " + t);
            camera = null;
            return false;
        }
        if (movieMode && !openRecorder()) {
            movieMode = false;
            closeCamera();
            return openCamera();
        }
        if (surfaceReady) startPreview();
        return true;
    }

    private boolean openRecorder() {
        try {
            recorder = new MediaRecorder();
            recorder.setVideoSource(1);
            recorder.setOutputMedia(AvindexStore.getExternalMediaIds()[0]);
            recorder.setCamera(camera);
            recorder.setOnRecordListener(new MediaRecorder.OnRecordListener() {
                public void onStarted(final boolean ok, MediaRecorder mr) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            recording = ok;
                            recTime = 0;
                            if (!ok) showMessage("Could not start recording");
                            log("recording started: " + ok);
                            refreshFilmBar();
                        }
                    });
                }

                public void onStopped(MediaRecorder mr) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            recording = false;
                            log("recording stopped, last time " + recTime);
                            refreshFilmBar();
                            backToPhotosWhenWritten(0);
                        }
                    });
                }
            });
            recorder.setOnStreamWriteListener(new MediaRecorder.OnStreamWriteListener() {
                public void onStarted(MediaRecorder mr) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            writingVideo = true;
                            refreshFilmBar();
                        }
                    });
                }

                public void onCompleted(MediaRecorder mr) {
                    if (fileServer != null) fileServer.invalidateMediaCache();
                    runOnUiThread(new Runnable() {
                        public void run() {
                            writingVideo = false;
                            refreshFilmBar();
                            if (!recording && !startWhenReady && movieMode) {
                                handler.removeCallbacks(returnToPhotoRunnable);
                                finishVideoAndReturnToPhoto();
                            }
                        }
                    });
                }
            });
            recorder.setOnRecTimeListener(new MediaRecorder.OnRecTimeListener() {
                public void onChanged(final int time, MediaRecorder mr) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            recTime = time;
                            refreshFilmBar();
                        }
                    });
                }
            });
            recorder.setOnErrorListener(new MediaRecorder.OnErrorListener() {
                public void onError(final int code, MediaRecorder mr) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            log("recorder error " + code);
                            showMessage("Video error " + code);
                            recording = false;
                            writingVideo = false;
                            refreshFilmBar();
                        }
                    });
                }
            });
            recorder.prepare();
            log("recorder prepared");
            return true;
        } catch (Throwable t) {
            log("recorder setup failed: " + t);
            showMessage("Video not available: " + t);
            releaseRecorder();
            return false;
        }
    }

    private void releaseRecorder() {
        if (recorder == null) return;
        if (recording) {
            if (liveView != null) liveView.suspendQuick(600L);
            try {
                recorder.stop();
            } catch (Throwable t) {
                log("recorder stop failed: " + t);
            }
            recording = false;
        }
        try {
            recorder.release();
        } catch (Throwable t) {
            log("recorder release failed: " + t);
        }
        recorder = null;
    }

    /** Reopens the camera in photo or movie mode, keeping the film look. */
    private void switchMode(boolean movie) {
        if (movie == movieMode && camera != null) return;
        closeCamera();
        if (liveView != null) liveView.suspendNow();
        movieMode = movie;
        if (openCamera()) startShooting();
        refreshFilmBar();
    }

    private void toggleRecording() {
        if (recording) {
            if (liveView != null) liveView.suspendQuick(600L);
            try {
                recorder.stop();
            } catch (Throwable t) {
                log("stop recording failed: " + t);
                showMessage("Could not stop recording: " + t);
            }
            return;
        }
        if (takingPicture || writingVideo) {
            showMessage("Wait for saving to finish");
            return;
        }
        if (!movieMode) {
            if (liveView != null) liveView.suspendNow();
            showMessage("Switching to video...");
            switchMode(true);
            if (!movieMode) return;
            startWhenReady = true;
            handler.postDelayed(startRecording, 1500);
            return;
        }
        startRecording.run();
    }

    private final Runnable startRecording = new Runnable() {
        public void run() {
            startWhenReady = false;
            if (recorder == null || recording) return;
            if (liveView != null) liveView.suspendQuick(500L);
            try {
                recorder.start();
            } catch (Throwable t) {
                log("start recording failed: " + t);
                showMessage("Could not start recording: " + t);
            }
        }
    };

    private final Runnable returnToPhotoRunnable = new Runnable() {
        public void run() {
            if (recording || startWhenReady || pausing) return;
            if (writingVideo && returnToPhotoWaited < 60) {
                returnToPhotoWaited++;
                handler.postDelayed(returnToPhotoRunnable, 250L);
                return;
            }
            if (movieMode) finishVideoAndReturnToPhoto();
        }
    };

    /** After a clip stops, wait briefly for stream write to finish, then finalize and index video right away. */
    private void backToPhotosWhenWritten(final int waited) {
        returnToPhotoWaited = waited;
        handler.removeCallbacks(returnToPhotoRunnable);
        handler.postDelayed(returnToPhotoRunnable, 250L);
    }

    private void finishVideoAndReturnToPhoto() {
        if (movieMode) switchMode(false);
        syncMediaGalleryAsync();
    }

    /** Triggers Sony Avindex database update so newly recorded videos appear immediately in gallery. */
    private void syncMediaGalleryAsync() {
        if (fileServer != null) fileServer.invalidateMediaCache();
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) {
                }
                try {
                    String[] ids = AvindexStore.getExternalMediaIds();
                    if (ids != null && ids.length > 0 && ids[0] != null) {
                        boolean ok = AvindexStore.Files.waitAndUpdateDatabase(getContentResolver(), ids[0]);
                        log("avindex sync " + ids[0] + " ok=" + ok);
                    }
                } catch (Throwable th) {
                    log("avindex sync failed: " + th);
                }
                if (fileServer != null) fileServer.invalidateMediaCache();
            }
        }, "avindex-sync");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Resets Sony's Picture Effect and Creative Style to neutral/standard baseline so
     * custom .cube/.xmp gamma+matrix looks are not double-graded by camera settings.
     */
    @SuppressWarnings("rawtypes")
    private void resetCameraColorBaseline() {
        if (camera == null) return;
        try {
            Camera.Parameters sup = camera.getSupportedParameters();
            CameraEx.ParametersModifier sm = camera.createParametersModifier(sup);
            Camera.Parameters cur = camera.getNormalCamera().getParameters();
            CameraEx.ParametersModifier cm = camera.createParametersModifier(cur);
            try {
                String curEff = cm.getPictureEffect();
                if (curEff != null && !CameraEx.ParametersModifier.PICTURE_EFFECT_OFF.equals(curEff)) {
                    Camera.Parameters p = camera.createEmptyParameters();
                    camera.createParametersModifier(p).setPictureEffect(CameraEx.ParametersModifier.PICTURE_EFFECT_OFF);
                    camera.getNormalCamera().setParameters(p);
                    log("baseline reset PictureEffect " + curEff + " -> off");
                }
            } catch (Throwable t) {
                log("reset PictureEffect failed: " + t);
            }
            try {
                List modes = sm.getSupportedColorModes();
                if (modes != null && modes.contains(CameraEx.ParametersModifier.COLOR_MODE_STANDARD)) {
                    String curCol = cm.getColorMode();
                    if (curCol != null && !CameraEx.ParametersModifier.COLOR_MODE_STANDARD.equals(curCol)) {
                        Camera.Parameters p = camera.createEmptyParameters();
                        camera.createParametersModifier(p).setColorMode(CameraEx.ParametersModifier.COLOR_MODE_STANDARD);
                        camera.getNormalCamera().setParameters(p);
                        log("baseline reset ColorMode " + curCol + " -> standard");
                    }
                }
            } catch (Throwable t) {
                log("reset ColorMode failed: " + t);
            }
        } catch (Throwable t) {
            log("resetCameraColorBaseline failed: " + t);
        }
    }

    /** Undoes the look and hands the camera back (on exit, and while reviewing photos, like Sony's apps). */
    private void closeCamera() {
        if (camera == null) return;
        if (liveView != null) liveView.setCamera(null);
        s1Held = false;
        shutterHeld = false;
        afWorking = false;
        stopActiveTrackingSafe();
        handler.removeCallbacks(cancelAfRunnable);
        handler.removeCallbacks(touchAfStopCRunnable);
        pendingCancelAf = false;
        manualFocusHold = false;
        stopFocusHoldSafe();
        if (focusBox != null) {
            focusBox.setTrackingRect(null);
            focusBox.setAfState(false, false, null);
            focusBox.setTrackingState(trackingEnabled, false, false);
        }
        handler.removeCallbacks(poll);
        handler.removeCallbacks(startRecording);
        handler.removeCallbacks(returnToPhotoRunnable);
        startWhenReady = false;
        releaseRecorder();
        clearLook();
        try {
            camera.getNormalCamera().stopPreview();
        } catch (Throwable t) {
            log("stopPreview failed: " + t);
        }
        try {
            camera.release();
        } catch (Throwable t) {
            log("release failed: " + t);
        }
        camera = null;
    }

    // ---------------- capabilities ----------------

    @SuppressWarnings("rawtypes")
    private void readCapabilities() {
        log("==== AlphaSim on " + Build.MODEL + " sdk " + Build.VERSION.SDK_INT);
        try {
            Camera.Parameters sup = camera.getSupportedParameters();
            CameraEx.ParametersModifier m = camera.createParametersModifier(sup);
            supportedSceneModes = sup.getSupportedSceneModes();
            if (supportedSceneModes == null) supportedSceneModes = new ArrayList<String>();
            isoValues.clear();
            List iso = m.getSupportedISOSensitivities();
            if (iso != null) {
                for (Object o : iso) {
                    try {
                        isoValues.add(Integer.parseInt(o.toString()));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            Collections.sort(isoValues);
            try {
                List modes = m.getSupportedDROModes();
                droModes.clear();
                if (modes != null) for (Object o : modes) droModes.add(o.toString());
                maxDro = Math.max(1, m.getMaxDROLevel());
                log("dro modes " + droModes + " max level " + maxDro);
            } catch (Throwable t) {
                log("dro capabilities failed: " + t);
            }
            try {
                rawModes.clear();
                List rm = m.getSupportedRawRecModes();
                if (rm != null) for (Object o : rm) rawModes.add(o.toString());
                CameraEx.ParametersModifier cur = camera.createParametersModifier(camera.getNormalCamera().getParameters());
                log("raw rec modes " + rawModes + " current " + cur.getRawRecMode());
            } catch (Throwable t) {
                log("raw rec modes failed: " + t);
            }
            wbModes.clear();
            List<String> wb = sup.getSupportedWhiteBalance();
            for (String mode : WB_ORDER) {
                if (wb == null || wb.contains(mode)) wbModes.add(mode);
            }
            try {
                minKelvin = m.getMinColorTemperatureForWhiteBalance();
                maxKelvin = m.getMaxColorTemperatureForWhiteBalance();
            } catch (Throwable ignored) {
            }
            log("scene modes " + supportedSceneModes + " | iso " + isoValues
                    + " | wb " + wb + " kelvin " + minKelvin + ".." + maxKelvin);
            focusHoldSupported = false;
            try { focusHoldSupported = m.isSupportedFocusHold(); } catch (Throwable ignored) {}
            log("focusHoldSupported=" + focusHoldSupported);
            buildCameraModeCapabilities(sup, m);
        } catch (Throwable t) {
            log("readCapabilities failed: " + t);
        }
        try {
            Camera.Parameters p = camera.getNormalCamera().getParameters();
            minEv = p.getMinExposureCompensation();
            maxEv = p.getMaxExposureCompensation();
            evStep = p.getExposureCompensationStep();
            log("ev " + minEv + ".." + maxEv + " step " + evStep);
        } catch (Throwable t) {
            log("ev range failed: " + t);
        }
    }

    // ---------------- drive / focus / metering ----------------

    @SuppressWarnings("rawtypes")
    private void buildCameraModeCapabilities(Camera.Parameters sup, CameraEx.ParametersModifier m) {
        driveOpts.clear();
        focusOpts.clear();
        focusAreaOpts.clear();
        meteringModes.clear();

        List<String> rawDrive = new ArrayList<String>();
        List<String> rawBurstSpeeds = new ArrayList<String>();
        List<Integer> rawTimers = new ArrayList<Integer>();
        try {
            List dm = m.getSupportedDriveModes();
            if (dm != null) for (Object o : dm) rawDrive.add(o.toString());
        } catch (Throwable ignored) {
        }
        try {
            List bs = m.getSupportedBurstDriveSpeeds();
            if (bs != null) for (Object o : bs) rawBurstSpeeds.add(o.toString());
        } catch (Throwable ignored) {
        }
        try {
            List st = m.getSupportedSelfTimers();
            if (st != null) {
                for (Object o : st) {
                    try {
                        int v = Integer.parseInt(o.toString());
                        if (v > 0 && !rawTimers.contains(v)) rawTimers.add(v);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            Collections.sort(rawTimers);
        } catch (Throwable ignored) {
        }

        if (rawDrive.isEmpty() || rawDrive.contains(CameraEx.ParametersModifier.DRIVE_MODE_SINGLE)) {
            driveOpts.add(new DriveOpt(CameraEx.ParametersModifier.DRIVE_MODE_SINGLE, null, 0, "SGL", "Single Shooting"));
        }
        if (rawDrive.contains(CameraEx.ParametersModifier.DRIVE_MODE_BURST)) {
            if (rawBurstSpeeds.contains(CameraEx.ParametersModifier.BURST_DRIVE_SPEED_HIGH)) {
                driveOpts.add(new DriveOpt(CameraEx.ParametersModifier.DRIVE_MODE_BURST,
                        CameraEx.ParametersModifier.BURST_DRIVE_SPEED_HIGH, 0, "CONT Hi", "Continuous Shooting: Hi"));
            }
            if (rawBurstSpeeds.contains(CameraEx.ParametersModifier.BURST_DRIVE_SPEED_MIDDLE)) {
                driveOpts.add(new DriveOpt(CameraEx.ParametersModifier.DRIVE_MODE_BURST,
                        CameraEx.ParametersModifier.BURST_DRIVE_SPEED_MIDDLE, 0, "CONT Mid", "Continuous Shooting: Mid"));
            }
            if (rawBurstSpeeds.contains(CameraEx.ParametersModifier.BURST_DRIVE_SPEED_LOW)) {
                driveOpts.add(new DriveOpt(CameraEx.ParametersModifier.DRIVE_MODE_BURST,
                        CameraEx.ParametersModifier.BURST_DRIVE_SPEED_LOW, 0, "CONT Lo", "Continuous Shooting: Lo"));
            }
            if (rawBurstSpeeds.isEmpty()) {
                driveOpts.add(new DriveOpt(CameraEx.ParametersModifier.DRIVE_MODE_BURST, null, 0, "CONT", "Continuous Shooting"));
            }
        }
        if (rawDrive.contains(CameraEx.ParametersModifier.DRIVE_MODE_SPEED_PRIOR_BURST)) {
            driveOpts.add(new DriveOpt(CameraEx.ParametersModifier.DRIVE_MODE_SPEED_PRIOR_BURST, null, 0, "SPD Hi", "Speed Priority Cont."));
        }
        for (int sec : rawTimers) {
            driveOpts.add(new DriveOpt(CameraEx.ParametersModifier.DRIVE_MODE_SINGLE, null, sec,
                    sec + "s", "Self-Timer " + sec + "s"));
        }

        List<String> fmList = new ArrayList<String>();
        try {
            List<String> supFm = sup.getSupportedFocusModes();
            if (supFm != null) fmList.addAll(supFm);
        } catch (Throwable ignored) {
        }
        List<String> afList = new ArrayList<String>();
        try {
            List supAf = m.getSupportedAutoFocusModes();
            if (supAf != null) for (Object o : supAf) afList.add(o.toString());
        } catch (Throwable ignored) {
        }
        if (fmList.contains(Camera.Parameters.FOCUS_MODE_AUTO) || fmList.isEmpty()) {
            boolean addedAf = false;
            for (String af : afList) {
                if (CameraEx.ParametersModifier.AUTO_FOCUS_MODE_MOVIE.equals(af)) continue;
                focusOpts.add(new FocusOpt(Camera.Parameters.FOCUS_MODE_AUTO, af, afLabel(af)));
                addedAf = true;
            }
            if (!addedAf) focusOpts.add(new FocusOpt(Camera.Parameters.FOCUS_MODE_AUTO, null, "AF"));
        }
        if (fmList.contains(CameraEx.ParametersModifier.FOCUS_MODE_DMF)) {
            focusOpts.add(new FocusOpt(CameraEx.ParametersModifier.FOCUS_MODE_DMF, null, "DMF"));
        }
        if (fmList.contains(CameraEx.ParametersModifier.FOCUS_MODE_MANUAL)) {
            focusOpts.add(new FocusOpt(CameraEx.ParametersModifier.FOCUS_MODE_MANUAL, null, "MF"));
        }

        try {
            List mm = m.getSupportedMeteringModes();
            if (mm != null) for (Object o : mm) {
                String s = o.toString();
                if (!meteringModes.contains(s)) meteringModes.add(s);
            }
        } catch (Throwable ignored) {
        }

        try {
            Camera.Parameters curP = camera.getNormalCamera().getParameters();
            CameraEx.ParametersModifier curM = camera.createParametersModifier(curP);
            try { driveMode = nonNull(curM.getDriveMode()); } catch (Throwable ignored) {}
            try { burstSpeed = nonNull(curM.getBurstDriveSpeed()); } catch (Throwable ignored) {}
            try { selfTimer = curM.getSelfTimer(); } catch (Throwable ignored) {}
            try { focusMode = nonNull(curP.getFocusMode()); } catch (Throwable ignored) {}
            try { afMode = nonNull(curM.getAutoFocusMode()); } catch (Throwable ignored) {}
            try { focusArea = nonNull(curM.getFocusAreaMode()); } catch (Throwable ignored) {}
            try { focusSpotSize = nonNull(curM.getFocusAreaFlexibleSpotSize()); } catch (Throwable ignored) {}
            try {
                Pair fp = curM.getFocusPoint();
                if (fp != null && fp.first instanceof Number && fp.second instanceof Number) {
                    spotX = clampSpot(((Number) fp.first).intValue());
                    spotY = clampSpot(((Number) fp.second).intValue());
                }
            } catch (Throwable ignored) {}
            try { meteringMode = nonNull(curM.getMeteringMode()); } catch (Throwable ignored) {}
            try {
                trackingEnabled = CameraEx.ParametersModifier.TRACKING_FOCUS_ON.equals(curM.getTrackingFocus());
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            log("read current camera modes failed: " + t);
        }

        refreshTrackingAndAreaCapabilities();
        updateFocusBoxAreaInfos();
        if (focusBox != null && isFlexSpotMode(focusArea)) {
            focusBox.setSpot(spotX, spotY, focusSpotSize, true);
        }
        if (focusBox != null) focusBox.setTrackingState(trackingEnabled, trackingActive, trackingLocked);
        log("drive " + rawDrive + " speeds " + rawBurstSpeeds + " timers " + rawTimers
                + " | focus " + fmList + " af " + afList
                + " | meter " + meteringModes);
    }

    @SuppressWarnings("rawtypes")
    private void refreshTrackingAndAreaCapabilities() {
        if (camera == null) return;
        try {
            Camera.Parameters sup = camera.getSupportedParameters();
            CameraEx.ParametersModifier m = camera.createParametersModifier(sup);
            List<String> spotSizes = new ArrayList<String>();
            try {
                List ss = m.getSupportedFocusAreaFlexibleSpotSizes();
                if (ss != null) for (Object o : ss) {
                    String s = o.toString();
                    if (!spotSizes.contains(s)) spotSizes.add(s);
                }
            } catch (Throwable ignored) {
            }
            List<String> seenFa = new ArrayList<String>();
            focusAreaOpts.clear();
            trackingAreaSupported = false;
            try {
                List fa = m.getSupportedFocusAreaModes();
                if (fa != null) for (Object o : fa) {
                    String s = o.toString();
                    if (seenFa.contains(s)) continue;
                    seenFa.add(s);
                    if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING.equals(s)) {
                        trackingAreaSupported = true;
                    }
                    if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT.equals(s) && !spotSizes.isEmpty()) {
                        String[] order = {
                            CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_S,
                            CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_M,
                            CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_L
                        };
                        for (String sz : order) {
                            if (spotSizes.contains(sz)) {
                                String sl = spotSizeShort(sz);
                                focusAreaOpts.add(new FocusAreaOpt(s, sz, "SPOT " + sl, "Flexible Spot: " + sl));
                            }
                        }
                        for (String sz : spotSizes) {
                            boolean listed = false;
                            for (String known : order) if (known.equals(sz)) listed = true;
                            if (!listed) focusAreaOpts.add(new FocusAreaOpt(s, sz, "SPOT", "Flexible Spot: " + sz));
                        }
                    } else {
                        focusAreaOpts.add(new FocusAreaOpt(s, null, focusAreaShortLabel(s, ""), focusAreaMenuLabel(s, "")));
                    }
                }
            } catch (Throwable ignored) {
            }
            List<String> trackModes = new ArrayList<String>();
            trackingSupported = false;
            try {
                List tm = m.getSupportedTrackingFocusModes();
                if (tm != null) {
                    for (Object o : tm) {
                        String s = o.toString();
                        trackModes.add(s);
                        if (CameraEx.ParametersModifier.TRACKING_FOCUS_ON.equals(s)) trackingSupported = true;
                    }
                }
            } catch (Throwable ignored) {
            }
            afStartTriggers.clear();
            try {
                List tr = m.getSupportedAutoFocusStartTriggers();
                if (tr != null) {
                    for (Object o : tr) {
                        String s = o.toString();
                        if (!afStartTriggers.contains(s)) afStartTriggers.add(s);
                    }
                }
            } catch (Throwable ignored) {
            }
            log("track_cap modes=" + trackModes + " areas=" + seenFa + " spots=" + spotSizes
                    + " triggers=" + afStartTriggers + " focus=" + focusMode + "/" + afMode);
        } catch (Throwable t) {
            log("refreshTrackingAndAreaCapabilities failed: " + t);
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static String afLabel(String af) {
        if (CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_S.equals(af)) return "AF-S";
        if (CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C.equals(af)) return "AF-C";
        if (CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_A.equals(af)) return "AF-A";
        return af == null ? "AF" : af.toUpperCase();
    }

    private boolean isManualFocus() {
        return CameraEx.ParametersModifier.FOCUS_MODE_MANUAL.equals(focusMode);
    }

    private boolean isBurstDrive() {
        return CameraEx.ParametersModifier.DRIVE_MODE_BURST.equals(driveMode)
                || CameraEx.ParametersModifier.DRIVE_MODE_SPEED_PRIOR_BURST.equals(driveMode);
    }

    private int currentDriveIndex() {
        if (driveOpts.isEmpty()) return 0;
        for (int i = 0; i < driveOpts.size(); i++) {
            DriveOpt d = driveOpts.get(i);
            if (!d.driveMode.equals(driveMode)) continue;
            if (d.selfTimer != selfTimer) continue;
            if (d.burstSpeed != null && !d.burstSpeed.equals(burstSpeed)) continue;
            return i;
        }
        return 0;
    }

    private int currentFocusIndex() {
        if (focusOpts.isEmpty()) return 0;
        for (int i = 0; i < focusOpts.size(); i++) {
            FocusOpt f = focusOpts.get(i);
            if (!f.focusMode.equals(focusMode)) continue;
            if (f.afMode == null || f.afMode.equals(afMode)) return i;
        }
        return 0;
    }

    private int currentFocusAreaIndex() {
        if (focusAreaOpts.isEmpty()) return 0;
        for (int i = 0; i < focusAreaOpts.size(); i++) {
            FocusAreaOpt fa = focusAreaOpts.get(i);
            if (!fa.mode.equals(focusArea)) continue;
            if (fa.spotSize == null || fa.spotSize.equals(focusSpotSize)) return i;
        }
        for (int i = 0; i < focusAreaOpts.size(); i++) {
            if (focusAreaOpts.get(i).mode.equals(focusArea)) return i;
        }
        return 0;
    }

    private static int clampSpot(int v) {
        return Math.max(-SPOT_LIMIT, Math.min(SPOT_LIMIT, v));
    }

    private static boolean isFlexSpotMode(String mode) {
        return CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT.equals(mode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_SPOT.equals(mode);
    }

    private boolean isFlexSpotActive() {
        return !isManualFocus() && isFlexSpotMode(focusArea);
    }

    private final Runnable applySpotRunnable = new Runnable() {
        public void run() {
            if (camera == null || !isFlexSpotActive()) return;
            try {
                Camera.Parameters p = camera.createEmptyParameters();
                camera.createParametersModifier(p).setFocusPoint(spotX, spotY);
                camera.getNormalCamera().setParameters(p);
            } catch (Throwable t) {
                log("setFocusPoint failed: " + t);
            }
        }
    };

    private void moveFocusSpot(int dx, int dy) {
        spotX = clampSpot(spotX + dx);
        spotY = clampSpot(spotY + dy);
        savedSpotX = spotX;
        savedSpotY = spotY;
        hasSavedSpot = true;
        if (afLocked) {
            afLocked = false;
            if (focusBox != null) focusBox.setAfState(false, null);
            refreshCameraModes();
        }
        if (focusBox != null) focusBox.setSpot(spotX, spotY, focusSpotSize, true);
        handler.removeCallbacks(applySpotRunnable);
        handler.postDelayed(applySpotRunnable, 30);
        scheduleSavePrefs();
    }

    private void centerFocusSpot() {
        spotX = 0;
        spotY = 0;
        savedSpotX = 0;
        savedSpotY = 0;
        hasSavedSpot = true;
        if (afLocked) {
            afLocked = false;
            if (focusBox != null) focusBox.setAfState(false, null);
            refreshCameraModes();
        }
        if (focusBox != null) focusBox.setSpot(0, 0, focusSpotSize, true);
        handler.removeCallbacks(applySpotRunnable);
        applySpotRunnable.run();
        scheduleSavePrefs();
        showMessage("Focus point centered");
    }

    private void applyDriveOpt(DriveOpt opt, boolean remember) {
        if (camera == null || opt == null) return;
        try {
            Camera.Parameters p = camera.createEmptyParameters();
            CameraEx.ParametersModifier pm = camera.createParametersModifier(p);
            pm.setDriveMode(opt.driveMode);
            if (opt.burstSpeed != null) pm.setBurstDriveSpeed(opt.burstSpeed);
            try { pm.setSelfTimer(opt.selfTimer); } catch (Throwable ignored) {}
            camera.getNormalCamera().setParameters(p);
            driveMode = opt.driveMode;
            burstSpeed = nonNull(opt.burstSpeed);
            selfTimer = opt.selfTimer;
            if (remember) {
                savedDriveMode = driveMode;
                savedBurstSpeed = burstSpeed;
                savedSelfTimer = selfTimer;
                scheduleSavePrefs();
            }
        } catch (Throwable t) {
            log("applyDriveOpt failed: " + t);
            showMessage("Drive mode failed: " + t);
        }
        refreshCameraModes();
    }

    private void applyFocusOpt(FocusOpt opt, boolean remember) {
        if (camera == null || opt == null) return;
        try {
            manualFocusHold = false;
            stopFocusHoldSafe();
            Camera.Parameters p = camera.createEmptyParameters();
            p.setFocusMode(opt.focusMode);
            if (opt.afMode != null) {
                camera.createParametersModifier(p).setAutoFocusMode(opt.afMode);
            }
            camera.getNormalCamera().setParameters(p);
            focusMode = opt.focusMode;
            if (opt.afMode != null) afMode = opt.afMode;
            if (isManualFocus()) {
                afLocked = false;
                stopActiveTrackingSafe();
                if (focusBox != null) {
                    focusBox.setAfState(false, false, null);
                    focusBox.setTrackingRect(null);
                    focusBox.setTrackingState(trackingEnabled, false, false);
                }
            }
            if (remember) {
                savedFocusMode = focusMode;
                savedAfMode = opt.afMode != null ? opt.afMode : "";
                scheduleSavePrefs();
            }
        } catch (Throwable t) {
            log("applyFocusOpt failed: " + t);
            showMessage("Focus mode failed: " + t);
        }
        refreshTrackingAndAreaCapabilities();
        updateFocusBoxAreaInfos();
        refreshCameraModes();
    }

    private void applyFocusAreaOpt(FocusAreaOpt opt, boolean remember) {
        if (camera == null || opt == null) return;
        try {
            Camera.Parameters p = camera.createEmptyParameters();
            CameraEx.ParametersModifier pm = camera.createParametersModifier(p);
            pm.setFocusAreaMode(opt.mode);
            if (opt.spotSize != null) pm.setFocusAreaFlexibleSpotSize(opt.spotSize);
            if (isFlexSpotMode(opt.mode)) pm.setFocusPoint(spotX, spotY);
            camera.getNormalCamera().setParameters(p);
            focusArea = opt.mode;
            if (opt.spotSize != null) focusSpotSize = opt.spotSize;
            if (remember) {
                savedFocusArea = focusArea;
                savedFocusSpotSize = focusSpotSize;
                scheduleSavePrefs();
            }
        } catch (Throwable t) {
            log("applyFocusAreaOpt failed: " + t);
            showMessage("Focus area failed: " + t);
        }
        updateFocusBoxAreaInfos();
        if (focusBox != null && isFlexSpotMode(focusArea)) {
            focusBox.setSpot(spotX, spotY, focusSpotSize, true);
        }
        refreshCameraModes();
    }

    private void applyMeteringMode(String mode, boolean remember) {
        if (camera == null || mode == null || mode.length() == 0) return;
        try {
            Camera.Parameters p = camera.createEmptyParameters();
            camera.createParametersModifier(p).setMeteringMode(mode);
            camera.getNormalCamera().setParameters(p);
            meteringMode = mode;
            if (remember) {
                savedMeteringMode = mode;
                scheduleSavePrefs();
            }
        } catch (Throwable t) {
            log("applyMeteringMode failed: " + t);
            showMessage("Metering failed: " + t);
        }
        refreshCameraModes();
    }

    private FocusOpt findAfOpt(String preferredAfMode) {
        for (FocusOpt f : focusOpts) {
            if (Camera.Parameters.FOCUS_MODE_AUTO.equals(f.focusMode)
                    && (preferredAfMode == null || preferredAfMode.equals(f.afMode))) {
                return f;
            }
        }
        for (FocusOpt f : focusOpts) {
            if (Camera.Parameters.FOCUS_MODE_AUTO.equals(f.focusMode)) return f;
        }
        return null;
    }

    private Rect extractEnabledUnion(CameraEx.FocusAreaRectInfo[] rects, int maxBoxes) {
        if (rects == null || rects.length == 0) return null;
        int count = 0;
        for (int i = 0; i < rects.length; i++) {
            CameraEx.FocusAreaRectInfo ri = rects[i];
            if (ri == null || !ri.enable || ri.rect == null) continue;
            if (count == 0) tmpTrackUnion.set(ri.rect);
            else tmpTrackUnion.union(ri.rect);
            count++;
            if (maxBoxes > 0 && count > maxBoxes) return null;
        }
        return count > 0 ? tmpTrackUnion : null;
    }

    private void stopActiveTrackingSafe() {
        if (camera != null) {
            if (trackMethod == TRACK_API || (trackMethod == TRACK_NONE && trackingActive)) {
                try { camera.stopTrackingFocus(); } catch (Throwable ignored) {}
            } else if (trackMethod == TRACK_TRIGGER_ENTER) {
                try { camera.executeAutoFocusStartTrigger(false, CameraEx.ParametersModifier.TRIGGER_ENTER); } catch (Throwable ignored) {}
            } else if (trackMethod == TRACK_AFC_AREA) {
                try { camera.getNormalCamera().cancelAutoFocus(); } catch (Throwable ignored) {}
            }
        }
        trackMethod = TRACK_NONE;
        trackingActive = false;
        trackingLocked = false;
    }

    private void applyTrackingFocus(boolean enable, boolean remember) {
        if (camera == null) return;
        if (!enable) {
            try {
                stopActiveTrackingSafe();
                Camera.Parameters p = camera.createEmptyParameters();
                camera.createParametersModifier(p).setTrackingFocus(CameraEx.ParametersModifier.TRACKING_FOCUS_OFF);
                camera.getNormalCamera().setParameters(p);
            } catch (Throwable t) {
                log("disable trackingFocus failed: " + t);
            }
            trackingEnabled = false;
            if (focusBox != null) {
                focusBox.setTrackingRect(null);
                focusBox.setTrackingState(false, false, false);
            }
            if (remember) {
                savedTrackingEnabled = false;
                hasSavedTracking = true;
                scheduleSavePrefs();
            }
            refreshCameraModes();
            return;
        }

        // Sony Lock-on AF requires an AF focus mode (prefer AF-C). Auto-switch if in MF or DMF.
        if (isManualFocus() || CameraEx.ParametersModifier.FOCUS_MODE_DMF.equals(focusMode)) {
            FocusOpt afc = findAfOpt(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C);
            if (afc != null) applyFocusOpt(afc, remember);
        }
        refreshTrackingAndAreaCapabilities();

        boolean enabledOk = trySetTrackingOn();
        if (!enabledOk && !CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C.equals(afMode)) {
            FocusOpt afc = findAfOpt(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C);
            if (afc != null) {
                applyFocusOpt(afc, remember);
                refreshTrackingAndAreaCapabilities();
                enabledOk = trySetTrackingOn();
            }
        }
        if (!enabledOk && trackingAreaSupported) {
            try {
                Camera.Parameters p = camera.createEmptyParameters();
                camera.createParametersModifier(p).setFocusAreaMode(CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING);
                camera.getNormalCamera().setParameters(p);
                focusArea = CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING;
                enabledOk = true;
            } catch (Throwable t) {
                log("setFocusAreaMode(tracking) failed: " + t);
            }
        }
        if (enabledOk) {
            trackingEnabled = true;
            if (focusBox != null) focusBox.setTrackingState(true, trackingActive, trackingLocked);
            if (remember) {
                savedTrackingEnabled = true;
                hasSavedTracking = true;
                scheduleSavePrefs();
            }
        } else {
            showMessage("Lock-on AF unavailable (check AF lens / " + focusModeLabel() + ")");
        }
        refreshCameraModes();
    }

    private boolean trySetTrackingOn() {
        try {
            Camera.Parameters p = camera.createEmptyParameters();
            camera.createParametersModifier(p).setTrackingFocus(CameraEx.ParametersModifier.TRACKING_FOCUS_ON);
            camera.getNormalCamera().setParameters(p);
            Camera.Parameters curP = camera.getNormalCamera().getParameters();
            CameraEx.ParametersModifier curM = camera.createParametersModifier(curP);
            String val = nonNull(curM.getTrackingFocus());
            log("trySetTrackingOn result=" + val + " trackingSupported=" + trackingSupported + " areaSupported=" + trackingAreaSupported);
            return CameraEx.ParametersModifier.TRACKING_FOCUS_ON.equals(val) || trackingSupported;
        } catch (Throwable t) {
            log("trySetTrackingOn failed: " + t);
            return false;
        }
    }

    private void toggleTrackingLock() {
        if (camera == null) return;
        if (isManualFocus()) {
            showMessage("Set Focus mode to AF-C/AF-S for Lock-on AF");
            return;
        }
        if (trackingActive) {
            stopActiveTrackingSafe();
            if (focusBox != null) {
                focusBox.setTrackingRect(null);
                focusBox.setTrackingState(trackingEnabled, false, false);
            }
            refreshCameraModes();
            showMessage("Lock-on AF released");
            return;
        }
        if (!trackingEnabled) applyTrackingFocus(true, false);
        int tx = isFlexSpotActive() ? spotX : 0;
        int ty = isFlexSpotActive() ? spotY : 0;
        if (focusBox != null) focusBox.setTrackingStart(tx, ty);

        Throwable lastErr = null;
        // Tier 1: Hardware startTrackingFocus API (with center 0,0 fallback)
        if (trackingSupported) {
            try {
                camera.startTrackingFocus(tx, ty);
                trackMethod = TRACK_API;
                trackingActive = true;
            } catch (Throwable t) {
                lastErr = t;
                log("startTrackingFocus(" + tx + "," + ty + ") failed: " + t);
                if (tx != 0 || ty != 0) {
                    try {
                        camera.startTrackingFocus(0, 0);
                        if (focusBox != null) focusBox.setTrackingStart(0, 0);
                        trackMethod = TRACK_API;
                        trackingActive = true;
                    } catch (Throwable t2) {
                        lastErr = t2;
                        log("startTrackingFocus(0,0) failed: " + t2);
                    }
                }
            }
        }
        // Tier 2: Non-touch Sony A7II Center Lock-on AF trigger (TRIGGER_ENTER)
        if (!trackingActive && (afStartTriggers.contains(CameraEx.ParametersModifier.TRIGGER_ENTER) || afStartTriggers.isEmpty())) {
            try {
                camera.executeAutoFocusStartTrigger(true, CameraEx.ParametersModifier.TRIGGER_ENTER);
                trackMethod = TRACK_TRIGGER_ENTER;
                trackingActive = true;
            } catch (Throwable t) {
                lastErr = t;
                log("executeAutoFocusStartTrigger(TRIGGER_ENTER) failed: " + t);
            }
        }
        // Tier 3: AF-C + FOCUS_AREA_MODE_TRACKING + native PDAF tracking autoFocus fallback
        if (!trackingActive) {
            try {
                if (!CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C.equals(afMode)) {
                    FocusOpt afc = findAfOpt(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C);
                    if (afc != null) applyFocusOpt(afc, false);
                }
                if (trackingAreaSupported && !CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING.equals(focusArea)) {
                    Camera.Parameters p = camera.createEmptyParameters();
                    camera.createParametersModifier(p).setFocusAreaMode(CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING);
                    camera.getNormalCamera().setParameters(p);
                    focusArea = CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING;
                    updateFocusBoxAreaInfos();
                }
                camera.getNormalCamera().autoFocus(null);
                trackMethod = TRACK_AFC_AREA;
                trackingActive = true;
            } catch (Throwable t) {
                lastErr = t;
                log("AF-C tracking fallback failed: " + t);
            }
        }

        if (trackingActive) {
            if (focusBox != null) focusBox.setTrackingState(trackingEnabled, true, trackingLocked);
            refreshCameraModes();
            showMessage("Lock-on AF: tracking object");
        } else {
            log("Lock-on AF unavailable: " + lastErr);
            showMessage("Lock-on AF unavailable (check AF lens)");
        }
    }

    @SuppressWarnings("rawtypes")
    private void applyMovieAfMode() {
        if (camera == null || !movieMode || isManualFocus()) return;
        try {
            Camera.Parameters sup = camera.getSupportedParameters();
            CameraEx.ParametersModifier sm = camera.createParametersModifier(sup);
            List<String> supFm = null;
            List supAf = null;
            try { supFm = sup.getSupportedFocusModes(); } catch (Throwable ignored) {}
            try { supAf = sm.getSupportedAutoFocusModes(); } catch (Throwable ignored) {}
            Camera.Parameters p = camera.createEmptyParameters();
            CameraEx.ParametersModifier pm = camera.createParametersModifier(p);
            String chosen = "";
            if (supAf != null && supAf.contains(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_MOVIE)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
                pm.setAutoFocusMode(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_MOVIE);
                focusMode = Camera.Parameters.FOCUS_MODE_AUTO;
                afMode = CameraEx.ParametersModifier.AUTO_FOCUS_MODE_MOVIE;
                chosen = "movie";
            } else if (supFm != null && supFm.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO);
                focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO;
                chosen = "continuous-video";
            } else if (supAf != null && supAf.contains(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
                pm.setAutoFocusMode(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C);
                focusMode = Camera.Parameters.FOCUS_MODE_AUTO;
                afMode = CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C;
                chosen = "af-c";
            }
            if (chosen.length() > 0) {
                camera.getNormalCamera().setParameters(p);
                log("movie AF set to " + chosen);
            }
        } catch (Throwable t) {
            log("applyMovieAfMode failed: " + t);
        }
    }

    private void applySavedCameraModes() {
        if (savedDriveMode.length() > 0) {
            for (DriveOpt d : driveOpts) {
                if (d.driveMode.equals(savedDriveMode)
                        && (savedSelfTimer < 0 || d.selfTimer == savedSelfTimer)
                        && (d.burstSpeed == null || savedBurstSpeed.length() == 0 || d.burstSpeed.equals(savedBurstSpeed))) {
                    applyDriveOpt(d, false);
                    break;
                }
            }
        }
        if (savedFocusMode.length() > 0) {
            for (FocusOpt f : focusOpts) {
                if (f.focusMode.equals(savedFocusMode)
                        && (f.afMode == null || savedAfMode.length() == 0 || f.afMode.equals(savedAfMode))) {
                    applyFocusOpt(f, false);
                    break;
                }
            }
        }
        if (savedFocusArea.length() > 0 && !focusAreaOpts.isEmpty()) {
            FocusAreaOpt match = null;
            for (FocusAreaOpt fa : focusAreaOpts) {
                if (fa.mode.equals(savedFocusArea) && (fa.spotSize == null || savedFocusSpotSize.length() == 0 || fa.spotSize.equals(savedFocusSpotSize))) {
                    match = fa;
                    break;
                }
            }
            if (match == null) {
                for (FocusAreaOpt fa : focusAreaOpts) {
                    if (fa.mode.equals(savedFocusArea)) {
                        match = fa;
                        break;
                    }
                }
            }
            if (hasSavedSpot) {
                spotX = clampSpot(savedSpotX);
                spotY = clampSpot(savedSpotY);
            }
            if (match != null) applyFocusAreaOpt(match, false);
        }
        if (savedMeteringMode.length() > 0 && meteringModes.contains(savedMeteringMode)) {
            applyMeteringMode(savedMeteringMode, false);
        }
        if (hasSavedTracking && savedTrackingEnabled) {
            applyTrackingFocus(true, false);
        }
    }

    private void updateFocusBoxAreaInfos() {
        if (focusBox == null) return;
        focusBox.setMode(focusArea, isManualFocus());
        if (camera == null || movieMode) return;
        try {
            CameraEx.FocusAreaInfos[] infos = camera.getFocusAreaInfos(CameraEx.PREVIEW_ASPECT_TYPE_3_2);
            if (infos != null && infos.length > 0) {
                focusBox.setAllFocusAreaInfos(infos);
                for (CameraEx.FocusAreaInfos info : infos) {
                    if (info != null && focusArea.equals(info.focusAreaMode)) {
                        focusBox.setFocusAreaInfos(info);
                        return;
                    }
                }
                focusBox.setFocusAreaInfos(infos[0]);
            }
        } catch (Throwable ignored) {
        }
    }

    private String driveShortLabel() {
        if (!driveOpts.isEmpty()) return driveOpts.get(currentDriveIndex()).shortLabel;
        if (selfTimer > 0) return selfTimer + "s";
        if (isBurstDrive()) return "CONT";
        return "SGL";
    }

    private String driveMenuLabel() {
        if (driveOpts.isEmpty()) return "n/a";
        return driveOpts.get(currentDriveIndex()).menuLabel;
    }

    private String focusModeLabel() {
        if (!focusOpts.isEmpty()) return focusOpts.get(currentFocusIndex()).label;
        if (isManualFocus()) return "MF";
        if (CameraEx.ParametersModifier.FOCUS_MODE_DMF.equals(focusMode)) return "DMF";
        return afMode.length() > 0 ? afLabel(afMode) : "AF-S";
    }

    private static String spotSizeShort(String sz) {
        if (CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_S.equals(sz)) return "S";
        if (CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_L.equals(sz)) return "L";
        return "M";
    }

    private static String focusAreaShortLabel(String mode, String spotSz) {
        if (mode == null || mode.length() == 0) return "WIDE";
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_WIDE.equals(mode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_MULTI.equals(mode)) return "WIDE";
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_LOCAL.equals(mode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_SEMIWIDE.equals(mode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_SEMI_MULTI.equals(mode)) return "ZONE";
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_CENTER.equals(mode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_CENTER_SPOT.equals(mode)) return "CTR";
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT.equals(mode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_SPOT.equals(mode)) {
            return spotSz != null && spotSz.length() > 0 ? "SPOT " + spotSizeShort(spotSz) : "SPOT";
        }
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING.equals(mode)) return "TRK";
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_TOUCH.equals(mode)) return "TCH";
        return mode.toUpperCase();
    }

    private static String focusAreaMenuLabel(String mode, String spotSz) {
        if (mode == null || mode.length() == 0) return "n/a";
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_WIDE.equals(mode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_MULTI.equals(mode)) return "Wide";
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_LOCAL.equals(mode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_SEMIWIDE.equals(mode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_SEMI_MULTI.equals(mode)) return "Zone";
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_CENTER.equals(mode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_CENTER_SPOT.equals(mode)) return "Center";
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT.equals(mode)) {
            return spotSz != null && spotSz.length() > 0 ? "Flexible Spot: " + spotSizeShort(spotSz) : "Flexible Spot";
        }
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_SPOT.equals(mode)) return "Spot";
        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING.equals(mode)) return "Lock-on AF";
        return mode;
    }

    private static String meteringShortLabel(String mode) {
        if (mode == null || mode.length() == 0) return "MULTI";
        if (CameraEx.ParametersModifier.METERING_MODE_MULTI.equals(mode)) return "MULTI";
        if (CameraEx.ParametersModifier.METERING_MODE_CENTER_WEIGHTED.equals(mode)
                || CameraEx.ParametersModifier.METERING_MODE_CENTER_WEIGHTED_AVERAGE.equals(mode)
                || CameraEx.ParametersModifier.METERING_MODE_ENTIRE_SCREEN_AVERAGE.equals(mode)) return "CTR";
        if (CameraEx.ParametersModifier.METERING_MODE_CENTER_SPOT.equals(mode)
                || "spot".equals(mode)) return "SPOT";
        if (CameraEx.ParametersModifier.METERING_MODE_HIGHLIGHT_WEIGHTED.equals(mode)) return "HI-WT";
        return mode.toUpperCase();
    }

    private static String meteringMenuLabel(String mode) {
        if (mode == null || mode.length() == 0) return "n/a";
        if (CameraEx.ParametersModifier.METERING_MODE_MULTI.equals(mode)) return "Multi";
        if (CameraEx.ParametersModifier.METERING_MODE_CENTER_WEIGHTED.equals(mode)
                || CameraEx.ParametersModifier.METERING_MODE_CENTER_WEIGHTED_AVERAGE.equals(mode)) return "Center";
        if (CameraEx.ParametersModifier.METERING_MODE_CENTER_SPOT.equals(mode)
                || "spot".equals(mode)) return "Spot";
        if (CameraEx.ParametersModifier.METERING_MODE_ENTIRE_SCREEN_AVERAGE.equals(mode)) return "Entire Avg";
        if (CameraEx.ParametersModifier.METERING_MODE_HIGHLIGHT_WEIGHTED.equals(mode)) return "Highlight";
        return mode;
    }

    private void refreshCameraModes() {
        boolean showRail = !playback && !cleanHud && !menuOpen;
        int vis = showRail ? View.VISIBLE : View.GONE;
        if (camModeRail != null && camModeRail.getVisibility() != vis) camModeRail.setVisibility(vis);
        if (focusBox != null) {
            int boxVis = (!playback && !menuOpen && !cleanHud) ? View.VISIBLE : View.GONE;
            if (focusBox.getVisibility() != boxVis) focusBox.setVisibility(boxVis);
            focusBox.setMode(focusArea, isManualFocus());
        }
        if (!showRail) return;

        String dl = driveShortLabel();
        String fl = manualFocusHold ? "AF HOLD" : focusModeLabel();
        boolean mf = isManualFocus();
        boolean locked = (afLocked || trackingLocked || manualFocusHold) && !mf;
        String fa;
        if (trackingActive && !mf) {
            fa = "TRK";
        } else {
            String baseFa = !focusAreaOpts.isEmpty() ? focusAreaOpts.get(currentFocusAreaIndex()).shortLabel
                    : focusAreaShortLabel(focusArea, focusSpotSize);
            fa = (trackingEnabled && !mf && !"TRK".equals(baseFa)) ? (baseFa + "·L") : baseFa;
        }
        String ml = meteringShortLabel(meteringMode);

        String key = dl + "|" + fl + "|" + fa + "|" + ml + "|" + mf + "|" + locked + "|" + manualFocusHold + "|" + trackingActive + "|" + hudDimmed;
        if (key.equals(lastCamModesKey)) return;
        lastCamModesKey = key;

        if (driveBadge != null) {
            driveBadge.setText(dl);
            driveBadge.setTextColor(dimColor(0xFFF3F5F8));
        }
        if (focusModeBadge != null) {
            focusModeBadge.setText(fl);
            focusModeBadge.setTextColor(dimColor(manualFocusHold ? 0xFFFFCF6E : locked ? 0xFF39FF6A : 0xFFF3F5F8));
        }
        if (afLockDot != null) {
            afLockDot.setVisibility(locked ? View.VISIBLE : View.GONE);
        }
        if (focusAreaBadge != null) {
            focusAreaBadge.setText(fa);
            int faColor = mf ? 0x77FFFFFF : (trackingActive ? (trackingLocked ? 0xFF39FF6A : 0xFF38BDF8) : 0xFFF3F5F8);
            focusAreaBadge.setTextColor(dimColor(faColor));
        }
        if (meteringBadge != null) {
            meteringBadge.setText(ml);
            meteringBadge.setTextColor(dimColor(0xFFF3F5F8));
        }
    }

    // ---------------- film look ----------------

    private FilmLibrary.Look getCachedLook(FilmLibrary.Film f) throws IOException {
        FilmLibrary.Look cached = lookCache.get(f.file);
        if (cached == null) {
            if (lookCache.size() > 48) lookCache.clear();
            cached = FilmLibrary.load(getAssets(), f);
            lookCache.put(f.file, cached);
        }
        return cached;
    }

    /** Writes the current film (at the current strength) into the pipeline, or clears it. */
    private void applyLook() {
        if (camera == null || pausing) return;
        if (takingPicture) {
            handler.removeCallbacks(applyLookRunnable);
            handler.postDelayed(applyLookRunnable, 300);
            return;
        }
        if ((film == null && sdPreviewLook == null) || bypassLook) {
            clearLook();
            return;
        }
        try {
            FilmLibrary.Look activeLook = sdPreviewLook != null ? sdPreviewLook : (look != null ? look : (look = getCachedLook(film)));
            double a = strength / 100.0;
            for (int i = 0; i < 1024; i++) tmpGamma[i] = (int) Math.round((1 - a) * i + a * activeLook.gamma[i]);
            for (int i = 0; i < 9; i++) tmpMatrix[i] = (int) Math.round((1 - a) * IDENTITY[i] + a * activeLook.matrix[i]);
            writeGamma(tmpGamma);
            writeMatrix(tmpMatrix);
        } catch (Throwable t) {
            log("applyLook failed: " + t);
            showMessage("Could not apply film: " + t);
        }
    }

    private final Runnable applyLookRunnable = new Runnable() {
        public void run() {
            applyLook();
        }
    };

    private void scheduleApplyLook() {
        handler.removeCallbacks(applyLookRunnable);
        handler.postDelayed(applyLookRunnable, 60);
    }

    private void applyRawMode() {
        if (camera == null || rawModes.isEmpty()) return;
        if (!rawModes.contains(rawMode)) {
            // first run: uncompressed if the camera offers it
            rawMode = rawModes.contains(CameraEx.ParametersModifier.RAW_REC_MODE_UNCOMPRESS)
                    ? CameraEx.ParametersModifier.RAW_REC_MODE_UNCOMPRESS : rawModes.get(0);
        }
        try {
            Camera.Parameters p = camera.createEmptyParameters();
            camera.createParametersModifier(p).setRawRecMode(rawMode);
            camera.getNormalCamera().setParameters(p);
            log("raw rec mode set to " + rawMode);
        } catch (Throwable t) {
            log("setRawRecMode failed: " + t);
        }
    }

    private static String rawLabel(String mode) {
        return CameraEx.ParametersModifier.RAW_REC_MODE_UNCOMPRESS.equals(mode) ? "Uncompressed  (about 48 MB)"
                : CameraEx.ParametersModifier.RAW_REC_MODE_COMPRESS.equals(mode) ? "Compressed  (about 24 MB)" : mode;
    }

    private void clearLook() {
        if (camera == null) return;
        try {
            camera.setExtendedGammaTable(null);
        } catch (Throwable t) {
            log("clear gamma failed: " + t);
        }
        try {
            writeMatrix(IDENTITY);
        } catch (Throwable t) {
            log("clear matrix failed: " + t);
        }
    }

    private void writeGamma(int[] g) {
        for (int i = 0; i < 1024; i++) {
            tmpGammaBytes[2 * i] = (byte) (g[i] & 0xff);
            tmpGammaBytes[2 * i + 1] = (byte) ((g[i] >> 8) & 0xff);
        }
        CameraEx.GammaTable table = camera.createGammaTable();
        table.setPictureEffectGammaForceOff(true);
        table.write(new ByteArrayInputStream(tmpGammaBytes));
        camera.setExtendedGammaTable(table);
        table.release();
    }

    private void writeMatrix(int[] mtx) {
        Camera.Parameters p = camera.createEmptyParameters();
        camera.createParametersModifier(p).setRGBMatrix(mtx);
        camera.getNormalCamera().setParameters(p);
    }

    private void selectFilm(FilmLibrary.Film f) {
        boolean wantExplicitNone = (f == null);
        if (f == film && explicitNoFilm == wantExplicitNone && pendingFilmKey == null) return;
        if (f != null && f != film && bypassLook) {
            bypassLook = false;
        }
        film = f;
        explicitNoFilm = wantExplicitNone;
        pendingFilmKey = null;
        pendingCustomPath = null;
        pendingCustomName = null;
        look = null;
        if (f != null && CustomLuts.BRAND.equals(f.brand) && library != null) {
            List<FilmLibrary.Film> customList = library.byBrand(CustomLuts.BRAND);
            int idx = customList.indexOf(f);
            if (idx >= 0) manageLutIdx = idx;
        }
        applyLook();
        refreshFilmBar();
        scheduleSavePrefs();
        if (f != null && SPEKTRAFILM.equals(f.brand) && !menuOpen) {
            showMessage(SPEKTRAFILM_CREDIT);
        } else if (f != null && DEVELOP.equals(f.brand) && !menuOpen) {
            showMessage(DEVELOP_CREDIT);
        } else if (f != null && f.name.contains("800T")) {
            showMessage("Tip: Tungsten or ~3200K WB for night");
        }
    }

    /** Next/previous film across the whole library (brand order), or favourites if favOnly is enabled. */
    private void stepFilm(int dir) {
        if (favOnly && activeFavouriteCount() > 0) {
            stepFavouriteFilm(dir);
            return;
        }
        List<FilmLibrary.Film> all = library.all();
        if (all.isEmpty()) return;
        int i = film == null ? (dir > 0 ? -1 : 0) : all.indexOf(film);
        i = (i + dir + all.size()) % all.size();
        selectFilm(all.get(i));
    }

    private void stepFavouriteFilm(int dir) {
        List<FilmLibrary.Film> favs = menuFilms(FAVOURITES);
        if (favs.isEmpty()) {
            showMessage("No favourites saved yet (C2 to mark)");
            return;
        }
        int i = film == null ? (dir > 0 ? -1 : 0) : favs.indexOf(film);
        i = (i + dir + favs.size()) % favs.size();
        selectFilm(favs.get(i));
    }

    private void toggleBypass() {
        if (film == null) {
            showMessage("Select a film first");
            return;
        }
        bypassLook = !bypassLook;
        applyLook();
        refreshFilmBar();
        showMessage(bypassLook ? "ORIGINAL sensor (Bypass ON)" : "FILM: " + film.name);
    }

    private void toggleCleanHud() {
        cleanHud = !cleanHud;
        if (cleanHud && menuOpen) closeMenu();
        refreshAll();
        repaintSoon();
        resetIdleTimer();
        scheduleSavePrefs();
    }

    private void applyFramingGuide() {
        if (framingGuide == null) return;
        framingGuide.setVisibility(playback ? View.GONE : View.VISIBLE);
        framingGuide.setGuideMode(framingGuideMode);
        framingGuide.setDimmed(hudDimmed);
    }

    private void toggleFavourite() {
        commitPendingMenuFilm();
        commitPendingLutPick();
        FilmLibrary.Film target = film;
        String prevBrand = null;
        if (menuOpen && menuTab == 0) {
            List<String> brands = menuBrands();
            if (!brands.isEmpty()) {
                menuBrand = Math.max(0, Math.min(menuBrand, brands.size() - 1));
                prevBrand = brands.get(menuBrand);
                List<FilmLibrary.Film> list = menuFilms(prevBrand);
                if (!list.isEmpty()) {
                    menuFilm = Math.max(0, Math.min(menuFilm, list.size() - 1));
                    target = list.get(menuFilm);
                }
            }
        }
        if (target == null) return;
        String key = favKey(target);
        boolean added;
        if (favourites.contains(key)) {
            favourites.remove(key);
            added = false;
        } else {
            favourites.add(key);
            added = true;
        }
        if (menuOpen && menuTab == 0) {
            List<String> newBrands = menuBrands();
            if (!newBrands.isEmpty()) {
                if (FAVOURITES.equals(prevBrand)) {
                    if (newBrands.contains(FAVOURITES)) {
                        menuBrand = newBrands.indexOf(FAVOURITES);
                        List<FilmLibrary.Film> favList = menuFilms(FAVOURITES);
                        menuFilm = favList.isEmpty() ? 0 : Math.max(0, Math.min(menuFilm, favList.size() - 1));
                    } else {
                        menuBrand = newBrands.contains(target.brand) ? newBrands.indexOf(target.brand) : 0;
                        List<FilmLibrary.Film> list = menuFilms(newBrands.get(menuBrand));
                        int idx = list.indexOf(target);
                        menuFilm = idx >= 0 ? idx : 0;
                    }
                } else if (prevBrand != null && newBrands.contains(prevBrand)) {
                    menuBrand = newBrands.indexOf(prevBrand);
                    List<FilmLibrary.Film> list = menuFilms(prevBrand);
                    int idx = list.indexOf(target);
                    menuFilm = idx >= 0 ? idx : Math.max(0, Math.min(menuFilm, Math.max(0, list.size() - 1)));
                } else {
                    syncMenuCursorToFilm();
                }
            }
        }
        lastFilmKey = null;
        refreshFilmBar();
        if (menuOpen) refreshMenu();
        scheduleSavePrefs();
        showMessage((added ? "Added \u2665: " : "Removed \u2665: ") + target.name);
    }

    // ---------------- picker ----------------

    private static String favKey(FilmLibrary.Film f) {
        return f.brand + "|" + f.name;
    }

    private boolean isFavourite(FilmLibrary.Film f) {
        return f != null && favourites.contains(favKey(f));
    }

    private int activeFavouriteCount() {
        if (library == null || favourites.isEmpty()) return 0;
        int n = 0;
        for (FilmLibrary.Film f : library.all()) {
            if (isFavourite(f)) n++;
        }
        return n;
    }

    /** Brands in menu order; "Favourites" comes first once at least one active film is marked. */
    private List<String> menuBrands() {
        List<String> out = new ArrayList<String>();
        if (activeFavouriteCount() > 0) out.add(FAVOURITES);
        out.addAll(library.brands());
        return out;
    }

    private List<FilmLibrary.Film> menuFilms(String brand) {
        if (!FAVOURITES.equals(brand)) return library.byBrand(brand);
        List<FilmLibrary.Film> out = new ArrayList<FilmLibrary.Film>();
        for (FilmLibrary.Film f : library.all()) {
            if (isFavourite(f)) out.add(f);
        }
        return out;
    }

    private void syncMenuRow() {
        int[] rows = TAB_ROWS[menuTab];
        if (menuTabRow < 0) menuRow = -1;
        else menuRow = rows[Math.min(menuTabRow, rows.length - 1)];
    }

    private void openMenu(int row) {
        if (cleanHud) {
            cleanHud = false;
            scheduleSavePrefs();
            refreshAll();
        }
        menuOpen = true;
        int foundTab = -1, foundRow = 0;
        for (int t = 0; t < TAB_ROWS.length; t++) {
            for (int r = 0; r < TAB_ROWS[t].length; r++) {
                if (TAB_ROWS[t][r] == row) {
                    foundTab = t;
                    foundRow = r;
                    break;
                }
            }
            if (foundTab >= 0) break;
        }
        if (foundTab >= 0) {
            menuTab = foundTab;
            menuTabRow = foundRow;
        } else {
            menuTab = 0;
            menuTabRow = 1;
        }
        syncMenuRow();
        List<String> brands = menuBrands();
        if (favOnly && brands.contains(FAVOURITES)) {
            menuBrand = brands.indexOf(FAVOURITES);
        } else {
            menuBrand = film != null ? Math.max(0, brands.indexOf(film.brand)) : 0;
        }
        List<FilmLibrary.Film> list = menuFilms(brands.get(menuBrand));
        menuFilm = film != null ? Math.max(0, list.indexOf(film)) : 0;
        List<FilmLibrary.Film> savedCustom = library != null ? library.byBrand(CustomLuts.BRAND) : new ArrayList<FilmLibrary.Film>();
        manageLutIdx = (film != null && CustomLuts.BRAND.equals(film.brand))
                ? Math.max(0, savedCustom.indexOf(film))
                : Math.min(manageLutIdx, Math.max(0, savedCustom.size() - 1));
        clearPendingConfirm();
        maybeRefreshTabSdData();
        if (menuRow == ROW_LUT_IMPORT) scheduleSdPreview();
        else clearSdPreview();
        refreshMenu();
    }

    private void maybeRefreshTabSdData() {
        long now = android.os.SystemClock.uptimeMillis();
        if (menuTab == 1 && (sdLutFiles.isEmpty() || now - lastSdLutScanMs > SD_SCAN_THROTTLE_MS)) {
            lastSdLutScanMs = now;
            refreshSdLutListAsync();
        } else if (menuTab == 5 && (sdFrameFiles.isEmpty() || now - lastSdFrameScanMs > SD_SCAN_THROTTLE_MS)) {
            lastSdFrameScanMs = now;
            refreshSdFrameListAsync();
        }
    }

    private void closeMenu() {
        commitPendingMenuFilm();
        commitPendingLutPick();
        closeQrPopup();
        clearPendingConfirm();
        clearSdPreview();
        menuOpen = false;
        refreshMenu();
        resetIdleTimer();
    }

    private void menuSwitchTab(int dir) {
        commitPendingMenuFilm();
        commitPendingLutPick();
        clearPendingConfirm();
        menuTab = (menuTab + dir + TAB_ROWS.length) % TAB_ROWS.length;
        if (menuTabRow >= TAB_ROWS[menuTab].length) {
            menuTabRow = TAB_ROWS[menuTab].length - 1;
        }
        syncMenuRow();
        if (menuTab == 0) {
            syncMenuCursorToFilm();
        } else if (menuTab == 1 && library != null) {
            List<FilmLibrary.Film> savedCustom = library.byBrand(CustomLuts.BRAND);
            if (film != null && CustomLuts.BRAND.equals(film.brand)) {
                int idx = savedCustom.indexOf(film);
                manageLutIdx = idx >= 0 ? idx : 0;
            } else {
                manageLutIdx = savedCustom.isEmpty() ? 0 : Math.max(0, Math.min(manageLutIdx, savedCustom.size() - 1));
            }
        }
        maybeRefreshTabSdData();
        if (menuRow == ROW_LUT_IMPORT) scheduleSdPreview();
        else clearSdPreview();
        refreshMenu();
    }

    private void menuMove(int dir) {
        int prevRow = menuRow;
        clearPendingConfirm();
        int len = TAB_ROWS[menuTab].length;
        if (menuTabRow < 0) {
            menuTabRow = dir > 0 ? 0 : len - 1;
        } else {
            int next = menuTabRow + dir;
            if (next < 0 || next >= len) menuTabRow = -1;
            else menuTabRow = next;
        }
        syncMenuRow();
        if ((prevRow == ROW_BRAND || prevRow == ROW_FILM) && menuRow != ROW_BRAND && menuRow != ROW_FILM) {
            commitPendingMenuFilm();
        }
        if (prevRow == ROW_LUT_PICK && menuRow != ROW_LUT_PICK) {
            commitPendingLutPick();
        }
        if (menuRow == ROW_LUT_IMPORT) scheduleSdPreview();
        else clearSdPreview();
        refreshMenu();
    }

    /** Left/right or the wheel: change the value on the highlighted row. */
    private void menuChange(int dir) {
        clearPendingConfirm();
        List<String> brands = menuBrands();
        switch (menuRow) {
            case ROW_BRAND:
                if (!brands.isEmpty()) {
                    menuBrand = (Math.max(0, Math.min(menuBrand, brands.size() - 1)) + dir + brands.size()) % brands.size();
                    menuFilm = 0;
                    scheduleMenuFilm();
                }
                break;
            case ROW_FILM: {
                if (!brands.isEmpty()) {
                    menuBrand = Math.max(0, Math.min(menuBrand, brands.size() - 1));
                    List<FilmLibrary.Film> list = menuFilms(brands.get(menuBrand));
                    if (!list.isEmpty()) {
                        menuFilm = (Math.max(0, Math.min(menuFilm, list.size() - 1)) + dir + list.size()) % list.size();
                        scheduleMenuFilm();
                    }
                }
                break;
            }
            case ROW_FAV:
                toggleFavourite();
                return;
            case ROW_FAV_FILTER:
                favOnly = !favOnly;
                if (favOnly && activeFavouriteCount() == 0) {
                    showMessage("Mark favourites first (Favourite row or C2)");
                } else {
                    showMessage(favOnly ? "Rear dial cycles Favourites only" : "Rear dial controls Aperture");
                }
                scheduleSavePrefs();
                break;
            case ROW_STRENGTH:
                strength = Math.max(0, Math.min(100, strength + dir * 5));
                scheduleApplyLook();
                refreshFilmBar();
                scheduleSavePrefs();
                break;
            case ROW_LUT_PICK: {
                List<FilmLibrary.Film> customList = library.byBrand(CustomLuts.BRAND);
                if (customList.isEmpty()) {
                    showMessage("No saved LUTs. Run Add from SD first");
                } else {
                    manageLutIdx = (Math.max(0, Math.min(manageLutIdx, customList.size() - 1)) + dir + customList.size()) % customList.size();
                    scheduleLutPick();
                }
                break;
            }
            case ROW_LUT_IMPORT: {
                int count = sdLutFiles.size() > 1 ? sdLutFiles.size() + 1 : Math.max(1, sdLutFiles.size());
                sdImportIdx = (Math.min(sdImportIdx, count - 1) + dir + count) % count;
                if (sdLutFiles.isEmpty()) refreshSdLutListAsync();
                else scheduleSdPreview();
                break;
            }
            case ROW_LUT_DELETE:
            case ROW_BRAND_DELETE:
            case ROW_BUILTIN_RESTORE:
                break;
            case ROW_WB:
                if (!wbModes.isEmpty()) {
                    int i = Math.max(0, wbModes.indexOf(wbMode));
                    i = (i + dir + wbModes.size()) % wbModes.size();
                    setWhiteBalance(wbModes.get(i), kelvin, true);
                }
                break;
            case ROW_KELVIN:
                if (wbModes.contains(WB_KELVIN)) {
                    wbMode = WB_KELVIN;
                    kelvin = Math.max(minKelvin, Math.min(maxKelvin, kelvin + dir * 100));
                    savedWb = WB_KELVIN;
                    savedKelvin = kelvin;
                    refreshExposureBar();
                    scheduleKelvinApply();
                    scheduleSavePrefs();
                }
                break;
            case ROW_DRIVE:
                if (!driveOpts.isEmpty()) {
                    int idx = (currentDriveIndex() + dir + driveOpts.size()) % driveOpts.size();
                    applyDriveOpt(driveOpts.get(idx), true);
                }
                break;
            case ROW_FMODE:
                if (!focusOpts.isEmpty()) {
                    int idx = (currentFocusIndex() + dir + focusOpts.size()) % focusOpts.size();
                    applyFocusOpt(focusOpts.get(idx), true);
                }
                break;
            case ROW_FAREA:
                if (!focusAreaOpts.isEmpty()) {
                    int idx = (currentFocusAreaIndex() + dir + focusAreaOpts.size()) % focusAreaOpts.size();
                    applyFocusAreaOpt(focusAreaOpts.get(idx), true);
                }
                break;
            case ROW_TRACKING:
                applyTrackingFocus(!trackingEnabled, true);
                if (trackingEnabled) showMessage("Lock-on AF Ready: press Centre to track object");
                break;
            case ROW_METER:
                if (!meteringModes.isEmpty()) {
                    int idx = Math.max(0, meteringModes.indexOf(meteringMode));
                    idx = (idx + dir + meteringModes.size()) % meteringModes.size();
                    applyMeteringMode(meteringModes.get(idx), true);
                }
                break;
            case ROW_GUIDE:
                framingGuideMode = (framingGuideMode + dir + GUIDE_NAMES.length) % GUIDE_NAMES.length;
                applyFramingGuide();
                scheduleSavePrefs();
                break;
            case ROW_DRO:
                if (!droModes.isEmpty()) {
                    int count = maxDro + 2;
                    dro = (dro + dir + count) % count;
                    applyDro();
                    scheduleSavePrefs();
                }
                break;
            case ROW_HALATION:
                halation = !halation;
                developHint();
                scheduleSavePrefs();
                break;
            case ROW_GRAIN:
                grain = (grain + dir + GRAIN_NAMES.length) % GRAIN_NAMES.length;
                developHint();
                scheduleSavePrefs();
                break;
            case ROW_FRAME_PICK:
                stepWebFrame(dir);
                break;
            case ROW_FRAME_IMPORT:
                if (sdFrameFiles.isEmpty()) {
                    refreshSdFrameListAsync();
                    showMessage("Taruh .png di SD /FRAMES/ atau /ALPHASIM/FRAMES/");
                } else {
                    sdFrameImportIdx = (sdFrameImportIdx + dir + sdFrameFiles.size()) % sdFrameFiles.size();
                }
                break;
            case ROW_FRAME_DELETE:
                requestDeleteFrameConfirm();
                break;
            case ROW_SIZE:
                largeCopy = !largeCopy;
                showMessage(largeCopy ? "Large copies: 3000 px wide, slow (1-2 min each)" : "Small copies: 1500 px wide, much faster");
                scheduleSavePrefs();
                break;
            case ROW_RAW:
                if (!rawModes.isEmpty()) {
                    int i = Math.max(0, rawModes.indexOf(rawMode));
                    rawMode = rawModes.get((i + dir + rawModes.size()) % rawModes.size());
                    applyRawMode();
                    scheduleSavePrefs();
                }
                break;
            case ROW_SRV_TOGGLE:
                requestServerModeConfirm(serverMode == CameraWifiHelper.MODE_OFF
                        ? serverPreferredMode : CameraWifiHelper.MODE_OFF);
                break;
            case ROW_SRV_MODE: {
                int nextPref = (serverPreferredMode == CameraWifiHelper.MODE_HOTSPOT)
                        ? CameraWifiHelper.MODE_LAN : CameraWifiHelper.MODE_HOTSPOT;
                if (serverMode == CameraWifiHelper.MODE_OFF) {
                    serverPreferredMode = nextPref;
                    scheduleSavePrefs();
                } else {
                    requestServerModeConfirm(nextPref);
                }
                break;
            }
            case ROW_SRV_SYNC:
                serverAutoSync = !serverAutoSync;
                applyServerSyncSettings();
                scheduleSavePrefs();
                showMessage(serverAutoSync ? "Auto Sync JPG: On" : "Auto Sync JPG: Off");
                break;
            case ROW_SRV_BATT_GUARD:
                serverBatteryGuard = !serverBatteryGuard;
                applyServerSyncSettings();
                scheduleSavePrefs();
                showMessage(serverBatteryGuard ? "Battery Guard: On (<15% pause)" : "Battery Guard: Off");
                break;
            case ROW_SRV_QR:
                refreshServerStatusAction();
                break;
        }
        refreshMenu();
    }

    private void ensureWifiHelper() {
        if (wifiHelper != null) return;
        wifiHelper = new CameraWifiHelper(this, new CameraWifiHelper.Listener() {
            public void onStateChanged(int mode, boolean ready, String status, String ssid, String password, String ip) {
                serverMode = mode;
                serverWifiReady = ready;
                serverStatus = status != null ? status : "Stopped";
                serverSsid = ssid != null ? ssid : "-";
                serverPass = password != null ? password : "-";
                serverIp = ip != null ? ip : "";
                refreshServerBadge();
                if (menuOpen) refreshMenu();
            }

            public void onLog(String msg) {
                log(msg);
            }
        });
    }

    private void setServerMode(int mode) {
        if (mode == CameraWifiHelper.MODE_OFF) {
            stopFileServer();
            showMessage("Public File Server OFF");
            refreshServerBadge();
            refreshMenu();
            return;
        }
        ensureWifiHelper();
        if (fileServer == null) {
            File framesDir = internalFrames != null
                    ? internalFrames.getInternalDir()
                    : new File(getFilesDir(), "saved_frames");
            fileServer = new CameraFileServer(Environment.getExternalStorageDirectory(), framesDir, 8080, new CameraFileServer.PauseCheck() {
                public boolean isBusy() {
                    return takingPicture || s1Held || recording || writingVideo || developing > 0;
                }
            });
        }
        fileServer.setActiveFrame(webFrameId);
        if (liveView == null) {
            liveView = new CameraLiveView(new CameraLiveView.Gate() {
                public boolean isCameraUnavailable() {
                    // Half-press shutter (s1Held), movieMode, and active recording stay live!
                    // Only pause during capture, video startup/finalize, playback, or battery guard.
                    return takingPicture || startWhenReady || (writingVideo && !recording)
                            || playback || pausing || developing > 0
                            || (fileServer != null && fileServer.isBatteryGuardPaused());
                }
            }, new CameraLiveView.Logger() {
                public void log(String msg) {
                    AlphaSimActivity.this.log(msg);
                }
            });
        }
        liveView.setCamera(camera);
        fileServer.setLiveViewProvider(liveView);
        fileServer.setRemoteControlListener(new CameraFileServer.RemoteControlListener() {
            public boolean onRemoteShoot() {
                if (camera == null || takingPicture || recording || writingVideo || playback || movieMode || pausing) {
                    return false;
                }
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (camera == null || takingPicture || recording || writingVideo || playback || movieMode) {
                            return;
                        }
                        if (qrOpen) closeQrPopup();
                        if (isConfirmActive()) clearPendingConfirm();
                        if (menuOpen) closeMenu();
                        if (hudDimmed) setHudDimmed(false);
                        else resetIdleTimerQuiet();
                        shoot();
                    }
                });
                return true;
            }

            public String onRemoteTouchFocus(final float nx, final float ny) {
                if (camera == null || takingPicture || (writingVideo && !recording) || playback || pausing) {
                    return "{\"ok\":false,\"locked\":false,\"reason\":\"busy\"}";
                }
                if (isManualFocus()) {
                    return "{\"ok\":false,\"locked\":false,\"reason\":\"mf\"}";
                }
                final float cx = Math.max(0f, Math.min(1f, nx));
                final float cy = Math.max(0f, Math.min(1f, ny));
                final int tx = clampSpot(Math.round(((cx - 0.5f) * 2000f) / 10f) * 10);
                final int ty = clampSpot(Math.round(((cy - 0.5f) * 2000f) / 10f) * 10);
                if (movieMode) {
                    final long mt0 = SystemClock.uptimeMillis();
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (camera == null || pausing || isManualFocus()) return;
                            aiTrackActive = false;
                            try {
                                Camera.Parameters mp = camera.createEmptyParameters();
                                camera.createParametersModifier(mp).setFocusPoint(tx, ty);
                                camera.getNormalCamera().setParameters(mp);
                                spotX = tx;
                                spotY = ty;
                                if (focusBox != null) focusBox.setSpot(tx, ty, focusSpotSize, true);
                                camera.getNormalCamera().autoFocus(null);
                            } catch (Throwable ignored) {}
                        }
                    });
                    long elapsed = SystemClock.uptimeMillis() - mt0;
                    return "{\"ok\":true,\"locked\":true,\"ms\":" + elapsed + ",\"sx\":" + tx + ",\"sy\":" + ty + ",\"st\":0,\"area\":\"movie\",\"err\":\"\"}";
                }
                final int myGen;
                synchronized (touchAfLock) {
                    myGen = ++touchAfGen;
                    touchAfArmed = false;
                    touchAfSawWorking = false;
                    touchAfDone = false;
                    touchAfLockedResult = false;
                    touchAfLastStatus = -1;
                    touchAfLock.notifyAll();
                }
                final String[] errHolder = new String[]{""};
                final long t0 = SystemClock.uptimeMillis();
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (myGen != touchAfGen) return;
                        if (camera == null || takingPicture || recording || writingVideo || playback || movieMode || pausing || isManualFocus()) {
                            synchronized (touchAfLock) {
                                if (myGen == touchAfGen) {
                                    touchAfArmed = false;
                                    touchAfDone = true;
                                    touchAfLockedResult = false;
                                    touchAfLock.notifyAll();
                                }
                            }
                            return;
                        }
                        if (hudDimmed) setHudDimmed(false);
                        else resetIdleTimerQuiet();
                        aiTrackActive = false;
                        handler.removeCallbacks(cancelAfRunnable);
                        handler.removeCallbacks(touchAfStopCRunnable);
                        handler.removeCallbacks(applySpotRunnable);
                        pendingCancelAf = false;
                        if (focusHoldActive && !manualFocusHold) stopFocusHoldSafe();
                        if (trackingActive) stopActiveTrackingSafe();

                        // Step A: Set focus area mode separately if not already Flex Spot / Spot
                        boolean areaSwitched = false;
                        if (!isFlexSpotMode(focusArea)) {
                            String targetMode = null;
                            for (int i = 0; i < focusAreaOpts.size(); i++) {
                                FocusAreaOpt opt = focusAreaOpts.get(i);
                                if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT.equals(opt.mode)) {
                                    targetMode = opt.mode;
                                    break;
                                }
                            }
                            if (targetMode == null) {
                                for (int i = 0; i < focusAreaOpts.size(); i++) {
                                    FocusAreaOpt opt = focusAreaOpts.get(i);
                                    if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_SPOT.equals(opt.mode)) {
                                        targetMode = opt.mode;
                                        break;
                                    }
                                }
                            }
                            if (targetMode == null) {
                                targetMode = CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT;
                            }
                            try {
                                Camera.Parameters p1 = camera.createEmptyParameters();
                                CameraEx.ParametersModifier pm1 = camera.createParametersModifier(p1);
                                pm1.setFocusAreaMode(targetMode);
                                if (focusSpotSize != null && focusSpotSize.length() > 0) {
                                    pm1.setFocusAreaFlexibleSpotSize(focusSpotSize);
                                }
                                camera.getNormalCamera().setParameters(p1);
                                focusArea = targetMode;
                                savedFocusArea = targetMode;
                                areaSwitched = true;
                            } catch (Throwable t1) {
                                if (liveView != null && liveView.isActive()) {
                                    liveView.suspendQuick(250L);
                                    try {
                                        Camera.Parameters p1r = camera.createEmptyParameters();
                                        CameraEx.ParametersModifier pm1r = camera.createParametersModifier(p1r);
                                        pm1r.setFocusAreaMode(targetMode);
                                        if (focusSpotSize != null && focusSpotSize.length() > 0) {
                                            pm1r.setFocusAreaFlexibleSpotSize(focusSpotSize);
                                        }
                                        camera.getNormalCamera().setParameters(p1r);
                                        focusArea = targetMode;
                                        savedFocusArea = targetMode;
                                        areaSwitched = true;
                                    } catch (Throwable t1r) {
                                        errHolder[0] = "area:" + t1r.getMessage();
                                        log("remoteTouchFocus area failed: " + t1r);
                                    }
                                } else {
                                    errHolder[0] = "area:" + t1.getMessage();
                                    log("remoteTouchFocus area failed: " + t1);
                                }
                            }
                        }
                        if (areaSwitched) {
                            updateFocusBoxAreaInfos();
                        }

                        // Step B: Move focus point separately so camera firmware accepts it cleanly
                        try {
                            Camera.Parameters p2 = camera.createEmptyParameters();
                            camera.createParametersModifier(p2).setFocusPoint(tx, ty);
                            camera.getNormalCamera().setParameters(p2);
                            spotX = tx;
                            spotY = ty;
                            savedSpotX = tx;
                            savedSpotY = ty;
                            hasSavedSpot = true;
                        } catch (Throwable t2) {
                            if (liveView != null && liveView.isActive()) {
                                liveView.suspendQuick(250L);
                                try {
                                    Camera.Parameters p2r = camera.createEmptyParameters();
                                    camera.createParametersModifier(p2r).setFocusPoint(tx, ty);
                                    camera.getNormalCamera().setParameters(p2r);
                                    spotX = tx;
                                    spotY = ty;
                                    savedSpotX = tx;
                                    savedSpotY = ty;
                                    hasSavedSpot = true;
                                } catch (Throwable t2r) {
                                    errHolder[0] = (errHolder[0].length() > 0 ? errHolder[0] + "|" : "") + "pt:" + t2r.getMessage();
                                    log("remoteTouchFocus point failed: " + t2r);
                                }
                            } else {
                                errHolder[0] = (errHolder[0].length() > 0 ? errHolder[0] + "|" : "") + "pt:" + t2.getMessage();
                                log("remoteTouchFocus point failed: " + t2);
                            }
                        }

                        if (focusBox != null) {
                            focusBox.setMode(focusArea, false);
                            focusBox.setSpot(tx, ty, focusSpotSize, true);
                            focusBox.setAfState(false, true, null);
                        }
                        final boolean hadLock = afLocked;
                        if (hadLock) {
                            try { camera.getNormalCamera().cancelAutoFocus(); } catch (Throwable ignored) {}
                            afLocked = false;
                        }
                        synchronized (touchAfLock) {
                            if (myGen == touchAfGen) {
                                touchAfArmed = true;
                                touchAfSawWorking = false;
                            }
                        }
                        // Step C: Use Sony native autoFocus(null) matching physical S1 half-press
                        final Runnable fireNativeAf = new Runnable() {
                            public void run() {
                                if (myGen != touchAfGen || camera == null) return;
                                try {
                                    camera.getNormalCamera().autoFocus(null);
                                } catch (Throwable t) {
                                    errHolder[0] = (errHolder[0].length() > 0 ? errHolder[0] + "|" : "") + "af:" + t.getMessage();
                                    log("remoteTouchFocus autoFocus failed: " + t);
                                    synchronized (touchAfLock) {
                                        if (myGen == touchAfGen) {
                                            touchAfArmed = false;
                                            touchAfDone = true;
                                            touchAfLockedResult = false;
                                            touchAfLock.notifyAll();
                                        }
                                    }
                                }
                            }
                        };
                        if (hadLock) {
                            handler.postDelayed(fireNativeAf, 40L);
                        } else {
                            fireNativeAf.run();
                        }
                        scheduleSavePrefs();
                        refreshCameraModes();
                    }
                });
                long deadline = t0 + 1800L;
                boolean superseded = false;
                boolean done = false;
                boolean lockedResult = false;
                int lastSt;
                synchronized (touchAfLock) {
                    while (myGen == touchAfGen && !touchAfDone) {
                        long left = deadline - SystemClock.uptimeMillis();
                        if (left <= 0L) break;
                        try {
                            touchAfLock.wait(Math.min(left, 150L));
                        } catch (InterruptedException ignored) {
                            break;
                        }
                    }
                    superseded = (myGen != touchAfGen);
                    done = touchAfDone;
                    lockedResult = touchAfLockedResult;
                    lastSt = touchAfLastStatus;
                }
                long elapsed = SystemClock.uptimeMillis() - t0;
                if (superseded) {
                    return "{\"ok\":false,\"locked\":false,\"reason\":\"superseded\",\"ms\":" + elapsed + "}";
                }
                boolean locked = done ? lockedResult : afLocked;
                String safeErr = errHolder[0] == null ? "" : errHolder[0].replace('\\', '/').replace('"', '\'').replace('\n', ' ').replace('\r', ' ');
                String safeArea = focusArea == null ? "" : focusArea.replace('\\', '/').replace('"', '\'');
                return "{\"ok\":true,\"locked\":" + locked + ",\"ms\":" + elapsed
                        + ",\"sx\":" + tx + ",\"sy\":" + ty
                        + ",\"st\":" + lastSt
                        + ",\"area\":\"" + safeArea + "\""
                        + ",\"err\":\"" + safeErr + "\"}";
            }

            public String onRemoteTrackFocus(final float nx, final float ny, final boolean start) {
                if (camera == null || takingPicture || (writingVideo && !recording) || playback || pausing) {
                    return "{\"ok\":false,\"reason\":\"busy\"}";
                }
                if (isManualFocus()) {
                    return "{\"ok\":false,\"reason\":\"mf\"}";
                }
                final float cx = Math.max(0f, Math.min(1f, nx));
                final float cy = Math.max(0f, Math.min(1f, ny));
                final int tx = clampSpot(Math.round(((cx - 0.5f) * 2000f) / 10f) * 10);
                final int ty = clampSpot(Math.round(((cy - 0.5f) * 2000f) / 10f) * 10);
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (camera == null || takingPicture || (writingVideo && !recording) || playback || pausing || isManualFocus()) {
                            return;
                        }
                        final long nowMs = SystemClock.uptimeMillis();
                        final int moved = Math.max(Math.abs(tx - spotX), Math.abs(ty - spotY));
                        final int distAnchor = Math.max(Math.abs(tx - lastAfAnchorX), Math.abs(ty - lastAfAnchorY));
                        lastTrackErr = "";
                        aiTrackActive = true;
                        handler.removeCallbacks(cancelAfRunnable);
                        handler.removeCallbacks(touchAfStopCRunnable);
                        handler.removeCallbacks(applySpotRunnable);
                        pendingCancelAf = false;
                        if (focusHoldActive && !manualFocusHold) stopFocusHoldSafe();
                        if (trackingActive) stopActiveTrackingSafe();
                        if (start && !movieMode) {
                            if (hudDimmed) setHudDimmed(false);
                            else resetIdleTimerQuiet();
                            if (!CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C.equals(afMode)) {
                                FocusOpt afc = findAfOpt(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C);
                                if (afc != null) applyFocusOpt(afc, false);
                            }
                            String targetMode = focusArea;
                            String targetSize = focusSpotSize;
                            boolean needAreaUpdate = !isFlexSpotMode(focusArea);
                            if (needAreaUpdate) {
                                targetMode = null;
                                for (int i = 0; i < focusAreaOpts.size(); i++) {
                                    FocusAreaOpt opt = focusAreaOpts.get(i);
                                    if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT.equals(opt.mode)) {
                                        targetMode = opt.mode;
                                        break;
                                    }
                                }
                                if (targetMode == null) {
                                    for (int i = 0; i < focusAreaOpts.size(); i++) {
                                        FocusAreaOpt opt = focusAreaOpts.get(i);
                                        if (CameraEx.ParametersModifier.FOCUS_AREA_MODE_SPOT.equals(opt.mode)) {
                                            targetMode = opt.mode;
                                            break;
                                        }
                                    }
                                }
                                if (targetMode == null) targetMode = CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT;
                            }
                            // Larger multi-point PDAF cluster (L, fallback M) tracks moving subjects smoothly with fewer re-anchors
                            if (targetSize == null || targetSize.length() == 0
                                    || CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_S.equals(targetSize)) {
                                String preferred = null;
                                for (int i = 0; i < focusAreaOpts.size(); i++) {
                                    FocusAreaOpt opt = focusAreaOpts.get(i);
                                    if (CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_L.equals(opt.spotSize)) {
                                        preferred = opt.spotSize;
                                        break;
                                    }
                                }
                                if (preferred == null) {
                                    for (int i = 0; i < focusAreaOpts.size(); i++) {
                                        FocusAreaOpt opt = focusAreaOpts.get(i);
                                        if (CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_M.equals(opt.spotSize)) {
                                            preferred = opt.spotSize;
                                            break;
                                        }
                                    }
                                }
                                if (preferred != null) {
                                    targetSize = preferred;
                                    needAreaUpdate = true;
                                }
                            }
                            if (needAreaUpdate) {
                                try {
                                    Camera.Parameters p1 = camera.createEmptyParameters();
                                    CameraEx.ParametersModifier pm1 = camera.createParametersModifier(p1);
                                    pm1.setFocusAreaMode(targetMode);
                                    if (targetSize != null && targetSize.length() > 0) {
                                        pm1.setFocusAreaFlexibleSpotSize(targetSize);
                                    }
                                    camera.getNormalCamera().setParameters(p1);
                                    focusArea = targetMode;
                                    savedFocusArea = targetMode;
                                    if (targetSize != null && targetSize.length() > 0) {
                                        focusSpotSize = targetSize;
                                        savedFocusSpotSize = targetSize;
                                    }
                                    updateFocusBoxAreaInfos();
                                } catch (Throwable t1) {
                                    if (liveView != null && liveView.isActive()) {
                                        liveView.suspendQuick(250L);
                                        try {
                                            Camera.Parameters p1r = camera.createEmptyParameters();
                                            CameraEx.ParametersModifier pm1r = camera.createParametersModifier(p1r);
                                            pm1r.setFocusAreaMode(targetMode);
                                            if (targetSize != null && targetSize.length() > 0) {
                                                pm1r.setFocusAreaFlexibleSpotSize(targetSize);
                                            }
                                            camera.getNormalCamera().setParameters(p1r);
                                            focusArea = targetMode;
                                            savedFocusArea = targetMode;
                                            if (targetSize != null && targetSize.length() > 0) {
                                                focusSpotSize = targetSize;
                                                savedFocusSpotSize = targetSize;
                                            }
                                            updateFocusBoxAreaInfos();
                                        } catch (Throwable t1r) {
                                            lastTrackErr = String.valueOf(t1r.getMessage() != null ? t1r.getMessage() : t1r);
                                        }
                                    } else {
                                        lastTrackErr = String.valueOf(t1.getMessage() != null ? t1.getMessage() : t1);
                                    }
                                }
                            }
                        } else if (start && movieMode && !isFlexSpotMode(focusArea)) {
                            // Try switching Movie AF area to FLEX_SPOT (L/M) or SPOT so setFocusPoint actually steers AF
                            String mSize = focusSpotSize;
                            for (int i = 0; i < focusAreaOpts.size(); i++) {
                                String s = focusAreaOpts.get(i).spotSize;
                                if (CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_L.equals(s)) { mSize = s; break; }
                                if (CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_M.equals(s)) { mSize = s; }
                            }
                            try {
                                Camera.Parameters mp1 = camera.createEmptyParameters();
                                CameraEx.ParametersModifier mpm1 = camera.createParametersModifier(mp1);
                                mpm1.setFocusAreaMode(CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT);
                                if (mSize != null && mSize.length() > 0) {
                                    mpm1.setFocusAreaFlexibleSpotSize(mSize);
                                }
                                camera.getNormalCamera().setParameters(mp1);
                                focusArea = CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT;
                                if (mSize != null && mSize.length() > 0) focusSpotSize = mSize;
                            } catch (Throwable m1) {
                                try {
                                    Camera.Parameters mp2 = camera.createEmptyParameters();
                                    camera.createParametersModifier(mp2).setFocusAreaMode(CameraEx.ParametersModifier.FOCUS_AREA_MODE_SPOT);
                                    camera.getNormalCamera().setParameters(mp2);
                                    focusArea = CameraEx.ParametersModifier.FOCUS_AREA_MODE_SPOT;
                                } catch (Throwable ignored) {}
                            }
                        }

                        if (start) {
                            boolean contMovie = movieMode
                                    && (CameraEx.ParametersModifier.AUTO_FOCUS_MODE_MOVIE.equals(afMode)
                                        || Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO.equals(focusMode));
                            if (!contMovie) {
                                try { camera.getNormalCamera().cancelAutoFocus(); } catch (Throwable ignored) {}
                                afLocked = false;
                                afWorking = false;
                            }
                            try {
                                Camera.Parameters p = camera.createEmptyParameters();
                                camera.createParametersModifier(p).setFocusPoint(tx, ty);
                                camera.getNormalCamera().setParameters(p);
                                spotX = tx;
                                spotY = ty;
                                if (!movieMode) {
                                    savedSpotX = tx;
                                    savedSpotY = ty;
                                    hasSavedSpot = true;
                                }
                            } catch (Throwable t) {
                                if (contMovie) {
                                    try { camera.getNormalCamera().cancelAutoFocus(); } catch (Throwable ignored) {}
                                    afLocked = false;
                                    afWorking = false;
                                }
                                if (liveView != null && liveView.isActive()) {
                                    liveView.suspendQuick(250L);
                                }
                                try {
                                    Camera.Parameters pr = camera.createEmptyParameters();
                                    camera.createParametersModifier(pr).setFocusPoint(tx, ty);
                                    camera.getNormalCamera().setParameters(pr);
                                    spotX = tx;
                                    spotY = ty;
                                    if (!movieMode) {
                                        savedSpotX = tx;
                                        savedSpotY = ty;
                                        hasSavedSpot = true;
                                    }
                                } catch (Throwable tr) {
                                    lastTrackErr = String.valueOf(tr.getMessage() != null ? tr.getMessage() : tr);
                                }
                            }
                            if (focusBox != null) {
                                focusBox.setMode(focusArea, false);
                                focusBox.setSpot(tx, ty, focusSpotSize, true);
                            }
                            lastAfAnchorX = tx;
                            lastAfAnchorY = ty;
                            lastAfReengageMs = nowMs;
                            if (!contMovie) {
                                try {
                                    camera.getNormalCamera().autoFocus(null);
                                    afWorking = true;
                                } catch (Throwable ta) {
                                    lastTrackErr = String.valueOf(ta.getMessage() != null ? ta.getMessage() : ta);
                                }
                            }
                            scheduleSavePrefs();
                            refreshCameraModes();
                        } else if (!movieMode) {
                            if (moved >= 50) {
                                // Smooth path: try live setFocusPoint FIRST without cancelling active AF-C drive
                                boolean liveMoved = false;
                                try {
                                    Camera.Parameters p = camera.createEmptyParameters();
                                    camera.createParametersModifier(p).setFocusPoint(tx, ty);
                                    camera.getNormalCamera().setParameters(p);
                                    spotX = tx;
                                    spotY = ty;
                                    savedSpotX = tx;
                                    savedSpotY = ty;
                                    hasSavedSpot = true;
                                    liveMoved = true;
                                } catch (Throwable t) {
                                    lastTrackErr = String.valueOf(t.getMessage() != null ? t.getMessage() : t);
                                }
                                if (liveMoved) {
                                    if (focusBox != null) {
                                        focusBox.setMode(focusArea, false);
                                        focusBox.setSpot(tx, ty, focusSpotSize, true);
                                    }
                                    // Never interrupt an active lens drive; re-anchor gently only on big drift
                                    if (distAnchor >= 180 && (nowMs - lastAfReengageMs) >= 450L && !afWorking) {
                                        try { camera.getNormalCamera().cancelAutoFocus(); } catch (Throwable ignored) {}
                                        afLocked = false;
                                        try {
                                            camera.getNormalCamera().autoFocus(null);
                                            afWorking = true;
                                        } catch (Throwable ignored) {}
                                        lastAfAnchorX = tx;
                                        lastAfAnchorY = ty;
                                        lastAfReengageMs = nowMs;
                                    }
                                } else if (distAnchor >= 120 && (nowMs - lastAfReengageMs) >= 380L && !afWorking) {
                                    // HAL refused live move while locked: release once, move, re-engage AF-C
                                    try { camera.getNormalCamera().cancelAutoFocus(); } catch (Throwable ignored) {}
                                    afLocked = false;
                                    try {
                                        Camera.Parameters pr = camera.createEmptyParameters();
                                        camera.createParametersModifier(pr).setFocusPoint(tx, ty);
                                        camera.getNormalCamera().setParameters(pr);
                                        spotX = tx;
                                        spotY = ty;
                                        savedSpotX = tx;
                                        savedSpotY = ty;
                                        hasSavedSpot = true;
                                        lastTrackErr = "";
                                    } catch (Throwable tr) {
                                        lastTrackErr = String.valueOf(tr.getMessage() != null ? tr.getMessage() : tr);
                                    }
                                    if (focusBox != null) {
                                        focusBox.setMode(focusArea, false);
                                        focusBox.setSpot(tx, ty, focusSpotSize, true);
                                    }
                                    try {
                                        camera.getNormalCamera().autoFocus(null);
                                        afWorking = true;
                                    } catch (Throwable ignored) {}
                                    lastAfAnchorX = tx;
                                    lastAfAnchorY = ty;
                                    lastAfReengageMs = nowMs;
                                }
                            } else if (CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C.equals(afMode)) {
                                // Pure Z-axis motion: keep hardware AF-C running uninterrupted
                                if (!afLocked && !afWorking) {
                                    try {
                                        camera.getNormalCamera().autoFocus(null);
                                        afWorking = true;
                                    } catch (Throwable ignored) {}
                                }
                            } else if ((nowMs - lastAfReengageMs) >= 450L && !afWorking) {
                                // AF-S fallback: gentle re-trigger at new depth
                                try { camera.getNormalCamera().cancelAutoFocus(); } catch (Throwable ignored) {}
                                afLocked = false;
                                try {
                                    camera.getNormalCamera().autoFocus(null);
                                    afWorking = true;
                                } catch (Throwable ignored) {}
                                lastAfReengageMs = nowMs;
                            }
                        } else {
                            // Movie mode smooth steering: move spot directly without interrupting continuous Movie AF
                            if (moved >= 50) {
                                boolean movedOk = false;
                                try {
                                    Camera.Parameters p = camera.createEmptyParameters();
                                    camera.createParametersModifier(p).setFocusPoint(tx, ty);
                                    camera.getNormalCamera().setParameters(p);
                                    spotX = tx;
                                    spotY = ty;
                                    movedOk = true;
                                } catch (Throwable t) {
                                    try { camera.getNormalCamera().cancelAutoFocus(); } catch (Throwable ignored) {}
                                    afLocked = false;
                                    afWorking = false;
                                    try {
                                        Camera.Parameters pr = camera.createEmptyParameters();
                                        camera.createParametersModifier(pr).setFocusPoint(tx, ty);
                                        camera.getNormalCamera().setParameters(pr);
                                        spotX = tx;
                                        spotY = ty;
                                        movedOk = true;
                                    } catch (Throwable tr) {
                                        lastTrackErr = String.valueOf(tr.getMessage() != null ? tr.getMessage() : tr);
                                    }
                                }
                                if (movedOk && focusBox != null) {
                                    focusBox.setMode(focusArea, false);
                                    focusBox.setSpot(tx, ty, focusSpotSize, true);
                                }
                            }
                        }
                    }
                });
                String safeAf = afMode == null ? "" : afMode.replace('\\', '/').replace('"', '\'');
                String safeErr = lastTrackErr == null ? "" : lastTrackErr.replace('\\', '/').replace('"', '\'').replace('\n', ' ').replace('\r', ' ');
                return "{\"ok\":true,\"sx\":" + tx + ",\"sy\":" + ty
                        + ",\"af\":\"" + safeAf + "\",\"locked\":" + afLocked
                        + ",\"err\":\"" + safeErr + "\"}";
            }

            public String onRemoteToggleRecord() {
                if (camera == null || takingPicture || (writingVideo && !recording) || playback || pausing) {
                    return "{\"ok\":false,\"reason\":\"busy\"}";
                }
                final boolean nextRec = !recording;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (camera == null || takingPicture || (writingVideo && !recording) || playback) {
                            return;
                        }
                        if (qrOpen) closeQrPopup();
                        if (isConfirmActive()) clearPendingConfirm();
                        if (menuOpen) closeMenu();
                        if (hudDimmed) setHudDimmed(false);
                        else resetIdleTimerQuiet();
                        toggleRecording();
                    }
                });
                return "{\"ok\":true,\"recording\":" + nextRec + ",\"movieMode\":true}";
            }

            public int getRecordingSeconds() {
                return recording ? Math.max(0, recTime) : -1;
            }

            public boolean onRemoteCancelFocus() {
                aiTrackActive = false;
                if (camera == null || takingPicture || playback) return false;
                runOnUiThread(new Runnable() {
                    public void run() {
                        aiTrackActive = false;
                        handler.removeCallbacks(cancelAfRunnable);
                        handler.removeCallbacks(touchAfStopCRunnable);
                        handler.post(cancelAfRunnable);
                    }
                });
                return true;
            }
        });
        applyServerSyncSettings();
        if (!knownJpegsSeeded) {
            final File dcim = new File(Environment.getExternalStorageDirectory(), "DCIM");
            new Thread(new Runnable() {
                public void run() {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    seedKnownJpegs(dcim);
                }
            }, "seed-jpegs").start();
        }
        try {
            fileServer.start();
        } catch (Throwable t) {
            log("fileServer.start failed: " + t);
            showMessage("File Server failed: " + t.getMessage());
            stopFileServer();
            return;
        }
        serverMode = mode;
        serverPreferredMode = mode;
        scheduleSavePrefs();
        serverWifiReady = false;
        if (mode == CameraWifiHelper.MODE_HOTSPOT) {
            serverStatus = "Starting Hotspot...";
            showMessage("Starting Hotspot...");
            if (wifiHelper != null) wifiHelper.startHotspot();
        } else {
            serverStatus = "Connecting Wi-Fi LAN...";
            showMessage("Connecting Wi-Fi LAN...");
            if (wifiHelper != null) wifiHelper.startLan();
        }
        refreshServerBadge();
        refreshMenu();
    }

    private void reloadSavedFrames() {
        savedFrameFiles.clear();
        if (internalFrames != null) {
            savedFrameFiles.addAll(internalFrames.listSaved());
        }
        if (webFrameId != null && webFrameId.startsWith("custom:")) {
            String want = webFrameId.substring(7);
            if (!savedFrameFiles.contains(want)) {
                webFrameId = "none";
                if (fileServer != null) fileServer.setActiveFrame("none");
            }
        }
    }

    private List<String> allFrameIds() {
        List<String> ids = new ArrayList<String>(1 + savedFrameFiles.size());
        ids.add("none");
        for (String f : savedFrameFiles) ids.add("custom:" + f);
        return ids;
    }

    private String currentFrameLabel() {
        if (webFrameId != null && webFrameId.startsWith("custom:")) {
            String fname = webFrameId.substring(7);
            int idx = savedFrameFiles.indexOf(fname);
            String label = InternalFrames.displayName(fname);
            return idx >= 0 ? label + "  (" + (idx + 1) + "/" + savedFrameFiles.size() + ")" : label;
        }
        return "Off";
    }

    private void stepWebFrame(int dir) {
        if (savedFrameFiles.isEmpty()) {
            webFrameId = "none";
            if (fileServer != null) fileServer.setActiveFrame("none");
            showMessage("Belum ada bingkai tersimpan. Import di Add Frame SD");
            return;
        }
        List<String> ids = allFrameIds();
        int cur = ids.indexOf(webFrameId);
        if (cur < 0) cur = 0;
        webFrameId = ids.get(((cur + dir) % ids.size() + ids.size()) % ids.size());
        if (fileServer != null) fileServer.setActiveFrame(webFrameId);
        scheduleSavePrefs();
    }

    private void refreshSdFrameListAsync() {
        final File card = Environment.getExternalStorageDirectory();
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) {
                }
                final List<File> found = InternalFrames.listSdFrameFiles(card);
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (pausing) return;
                        sdFrameFiles.clear();
                        sdFrameFiles.addAll(found);
                        if (sdFrameImportIdx >= sdFrameFiles.size()) {
                            sdFrameImportIdx = 0;
                        }
                        if (menuOpen) refreshMenu();
                    }
                });
            }
        }, "sd-frame-scan");
        t.setDaemon(true);
        t.start();
    }

    private void requestImportSdFrameConfirm() {
        if (sdFrameFiles.isEmpty()) {
            refreshSdFrameListAsync();
            showMessage("Taruh file .png di SD /FRAMES/ atau /ALPHASIM/FRAMES/");
            return;
        }
        int idx = Math.max(0, Math.min(sdFrameImportIdx, sdFrameFiles.size() - 1));
        clearPendingConfirm();
        pendingConfirmFrameImportIdx = idx;
        openConfirmDialog(CONFIRM_IMPORT_FRAME, "Simpan bingkai?", sdFrameFiles.get(idx).getName());
        refreshMenu();
    }

    private void importSelectedFrameFromSd(int idx) {
        if (internalFrames == null || idx < 0 || idx >= sdFrameFiles.size()) {
            showMessage("File PNG tidak ditemukan");
            return;
        }
        final File src = sdFrameFiles.get(idx);
        showMessage("Menyimpan bingkai " + src.getName() + "...");
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) {
                }
                String saved = null;
                String err = null;
                try {
                    saved = internalFrames.importFromSd(src);
                } catch (Throwable th) {
                    err = th.getMessage() != null ? th.getMessage() : th.toString();
                }
                final String fSaved = saved;
                final String fErr = err;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (fErr != null || fSaved == null) {
                            showMessage("Import failed: " + (fErr != null ? fErr : "error"));
                            return;
                        }
                        reloadSavedFrames();
                        webFrameId = "custom:" + fSaved;
                        if (fileServer != null) fileServer.setActiveFrame(webFrameId);
                        scheduleSavePrefs();
                        showMessage("Saved frame: " + InternalFrames.displayName(fSaved));
                        if (menuOpen) refreshMenu();
                    }
                });
            }
        }, "frame-import");
        t.setDaemon(true);
        t.start();
    }

    private void requestDeleteFrameConfirm() {
        if (webFrameId == null || !webFrameId.startsWith("custom:")) {
            showMessage("Pilih bingkai di Saved Frame dulu");
            return;
        }
        String fname = webFrameId.substring(7);
        clearPendingConfirm();
        pendingConfirmFrameName = fname;
        openConfirmDialog(CONFIRM_DEL_FRAME, "Hapus bingkai?", InternalFrames.displayName(fname));
        refreshMenu();
    }

    private void applyServerSyncSettings() {
        if (fileServer != null) {
            fileServer.setAutoSyncEnabled(serverAutoSync);
            fileServer.setBatteryGuardEnabled(serverBatteryGuard);
            fileServer.setBatteryPct(batteryPct);
            fileServer.setTransferListener(new CameraFileServer.TransferListener() {
                public void onTransferStateChanged(final boolean activeStream, final boolean pausedShooting, final boolean pausedBattery) {
                    serverTxActive = activeStream;
                    serverTxPausedShoot = pausedShooting;
                    serverTxPausedBatt = pausedBattery;
                    runOnUiThread(new Runnable() {
                        public void run() {
                            refreshServerBadge();
                        }
                    });
                }
            });
        }
        refreshServerBadge();
    }

    private void stopFileServer() {
        closeQrPopup();
        if (liveView != null) {
            liveView.stop();
        }
        if (fileServer != null) {
            fileServer.setRemoteControlListener(null);
            fileServer.setLiveViewProvider(null);
            fileServer.setTransferListener(null);
            fileServer.stop();
        }
        if (wifiHelper != null) {
            wifiHelper.stop();
        }
        serverMode = CameraWifiHelper.MODE_OFF;
        serverWifiReady = false;
        serverTxActive = false;
        serverTxPausedShoot = false;
        serverTxPausedBatt = false;
        serverStatus = "Stopped";
        serverSsid = "-";
        serverPass = "-";
        serverIp = "";
        refreshServerBadge();
    }

    private void refreshServerStatusAction() {
        if (serverMode == CameraWifiHelper.MODE_OFF) {
            showMessage("File Server is OFF (turn File Server row)");
            return;
        }
        ensureWifiHelper();
        wifiHelper.refreshInfo();
        if (serverIp.length() > 0 && fileServer != null && fileServer.isRunning()) {
            showMessage("Open http://" + serverIp + ":" + fileServer.getPort() + " (Read-only)", 4000L);
        } else {
            showMessage(serverStatus);
        }
    }

    private boolean hasUrlQr() {
        return serverMode != CameraWifiHelper.MODE_OFF
                && serverIp != null && serverIp.length() > 0
                && fileServer != null && fileServer.isRunning();
    }

    private boolean hasWifiQr() {
        return serverMode == CameraWifiHelper.MODE_HOTSPOT
                && CameraWifiHelper.isValidStr(serverSsid)
                && CameraWifiHelper.isValidStr(serverPass);
    }

    private void openQrPopup() {
        if (serverMode == CameraWifiHelper.MODE_OFF) {
            showMessage("Aktifkan File Server dulu");
            return;
        }
        if (!hasUrlQr()) {
            refreshServerStatusAction();
            return;
        }
        qrPage = hasWifiQr() ? 0 : 1;
        qrOpen = true;
        refreshQrPopup();
    }

    private void refreshQrPopup() {
        if (!qrOpen || qrOverlay == null) return;
        if (!hasUrlQr()) {
            closeQrPopup();
            return;
        }
        if (qrPage == 0 && !hasWifiQr()) qrPage = 1;
        if (qrPage < 0 || qrPage > 2) qrPage = hasWifiQr() ? 0 : 1;
        int totalPages = hasWifiQr() ? 3 : 2;
        int pageNum = hasWifiQr() ? (qrPage + 1) : qrPage;
        String payload;
        String title;
        String caption;
        if (qrPage == 0) {
            payload = QrCode.wifiPayload(serverSsid, serverPass);
            title = "QR " + pageNum + "/" + totalPages + ": Wi-Fi  \u25c0 \u25b6";
            caption = serverSsid + "\nPass: " + serverPass;
            try {
                Bitmap next = QrCode.renderBitmap(payload, 184);
                Bitmap old = qrBitmap;
                qrBitmap = next;
                if (qrImage != null) qrImage.setImageBitmap(next);
                if (old != null && old != next) old.recycle();
                if (qrTitle != null) qrTitle.setText(title);
                if (qrText != null) qrText.setText(caption);
                qrOverlay.setVisibility(View.VISIBLE);
                repaintSoon();
                return;
            } catch (IllegalArgumentException tooLong) {
                log("wifi qr too long: " + tooLong.getMessage());
                showMessage("SSID/Pass terlalu panjang untuk QR");
                qrPage = 1;
                pageNum = hasWifiQr() ? 2 : 1;
            } catch (Throwable t) {
                log("wifi qr render failed: " + t);
                qrPage = 1;
                pageNum = hasWifiQr() ? 2 : 1;
            }
        }
        String baseUrl = "http://" + serverIp + ":" + fileServer.getPort();
        boolean isLivePage = (qrPage == 2);
        String url = isLivePage ? (baseUrl + "/live") : baseUrl;
        title = "QR " + pageNum + "/" + totalPages + ": " + (isLivePage ? "Live View" : "Galeri Tamu") + "  \u25c0 \u25b6";
        try {
            Bitmap next = QrCode.renderBitmap(url, 184);
            Bitmap old = qrBitmap;
            qrBitmap = next;
            if (qrImage != null) qrImage.setImageBitmap(next);
            if (old != null && old != next) old.recycle();
        } catch (Throwable t) {
            log("qr render failed: " + t);
            showMessage("QR error: " + t.getMessage());
            closeQrPopup();
            return;
        }
        if (qrTitle != null) qrTitle.setText(title);
        if (qrText != null) qrText.setText(url);
        qrOverlay.setVisibility(View.VISIBLE);
        repaintSoon();
    }

    private void closeQrPopup() {
        boolean wasOpen = qrOpen || (qrOverlay != null && qrOverlay.getVisibility() == View.VISIBLE);
        qrOpen = false;
        if (qrOverlay != null) qrOverlay.setVisibility(View.GONE);
        if (qrImage != null) qrImage.setImageBitmap(null);
        if (qrBitmap != null) {
            qrBitmap.recycle();
            qrBitmap = null;
        }
        if (wasOpen) repaintSoon();
    }

    private String serverModeLabel() {
        if (serverMode == CameraWifiHelper.MODE_HOTSPOT) return "Hotspot (AP)";
        if (serverMode == CameraWifiHelper.MODE_LAN) return "Wi-Fi LAN";
        return "Off";
    }

    private String serverUrlLabel() {
        if (serverMode == CameraWifiHelper.MODE_OFF || fileServer == null || !fileServer.isRunning()) return "Offline";
        if (serverIp.length() == 0) return serverStatus;
        return "http://" + serverIp + ":" + fileServer.getPort();
    }

    private void refreshServerBadge() {
        if (serverBadge == null) return;
        boolean show = !playback && !cleanHud && serverMode != CameraWifiHelper.MODE_OFF;
        int vis = show ? View.VISIBLE : View.GONE;
        if (serverBadge.getVisibility() != vis) serverBadge.setVisibility(vis);
        if (!show) {
            lastServerBadgeText = "";
            return;
        }
        String txt;
        int rawCol;
        if (!serverWifiReady) {
            txt = "SRV...";
            rawCol = 0xFFFFCF6E;
        } else if (!serverAutoSync) {
            txt = "SRV";
            rawCol = 0xFF6EE7B7;
        } else if (serverTxPausedBatt || (serverBatteryGuard && batteryPct > 0 && batteryPct < 15)) {
            txt = "TX LOW";
            rawCol = 0xFFFF6B6B;
        } else if (serverTxPausedShoot) {
            txt = "TX ||";
            rawCol = 0xFFFFCF6E;
        } else if (serverTxActive) {
            txt = "TX*";
            rawCol = 0xFF6EE7B7;
        } else {
            txt = "TX";
            rawCol = 0xFF6EE7B7;
        }
        int col = dimColor(rawCol);
        if (!txt.equals(lastServerBadgeText)) {
            lastServerBadgeText = txt;
            serverBadge.setText(txt);
        }
        if (col != lastServerBadgeColor) {
            lastServerBadgeColor = col;
            serverBadge.setTextColor(col);
        }
    }

    private final Runnable sdPreviewRunnable = new Runnable() {
        public void run() {
            if (!menuOpen || menuRow != ROW_LUT_IMPORT || sdImportIdx < 0 || sdImportIdx >= sdLutFiles.size()) {
                clearSdPreview();
                return;
            }
            final File f = sdLutFiles.get(sdImportIdx);
            final String cacheKey = f.getAbsolutePath() + "|" + f.length();
            final String cleanName = CustomLuts.expectedLabel(f);
            FilmLibrary.Look cached = sdPreviewCache.get(cacheKey);
            if (cached != null) {
                sdPreviewGen.incrementAndGet();
                sdPreviewLook = cached;
                sdPreviewName = cleanName;
                applyLook();
                refreshFilmBar();
                return;
            }
            sdPreviewGen.incrementAndGet();
            sdPreviewName = cleanName + " ...";
            refreshFilmBar();
            synchronized (sdPreviewLock) {
                sdPreviewPendingFile = f;
                if (sdPreviewWorkerRunning) return;
                sdPreviewWorkerRunning = true;
            }
            final File card = Environment.getExternalStorageDirectory();
            new Thread(new Runnable() {
                public void run() {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    CustomLuts helper = new CustomLuts(card);
                    while (true) {
                        final File next;
                        final int gen;
                        synchronized (sdPreviewLock) {
                            next = sdPreviewPendingFile;
                            sdPreviewPendingFile = null;
                            if (next == null) {
                                sdPreviewWorkerRunning = false;
                                return;
                            }
                            gen = sdPreviewGen.get();
                        }
                        if (pausing || gen != sdPreviewGen.get()) continue;
                        final String nextKey = next.getAbsolutePath() + "|" + next.length();
                        final String nextName = CustomLuts.expectedLabel(next);
                        try {
                            final FilmLibrary.Look lk = helper.previewSdFile(next, sdPreviewGen, gen);
                            if (lk == null || pausing || gen != sdPreviewGen.get()) continue;
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    if (pausing || gen != sdPreviewGen.get() || !menuOpen || menuRow != ROW_LUT_IMPORT) return;
                                    if (sdPreviewCache.size() >= 48) sdPreviewCache.clear();
                                    sdPreviewCache.put(nextKey, lk);
                                    sdPreviewLook = lk;
                                    sdPreviewName = nextName;
                                    applyLook();
                                    refreshFilmBar();
                                }
                            });
                        } catch (final Throwable t) {
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    if (pausing || gen != sdPreviewGen.get()) return;
                                    sdPreviewLook = null;
                                    sdPreviewName = null;
                                    applyLook();
                                    refreshFilmBar();
                                    showMessage("Preview failed " + next.getName() + ": " + t.getMessage());
                                }
                            });
                        }
                    }
                }
            }, "sd-lut-preview").start();
        }
    };

    private void scheduleSdPreview() {
        handler.removeCallbacks(sdPreviewRunnable);
        if (!menuOpen || menuRow != ROW_LUT_IMPORT || sdImportIdx < 0 || sdImportIdx >= sdLutFiles.size()) {
            clearSdPreview();
            return;
        }
        File f = sdLutFiles.get(sdImportIdx);
        if (bypassLook) bypassLook = false;
        String cacheKey = f.getAbsolutePath() + "|" + f.length();
        FilmLibrary.Look cached = sdPreviewCache.get(cacheKey);
        if (cached != null) {
            sdPreviewGen.incrementAndGet();
            synchronized (sdPreviewLock) {
                sdPreviewPendingFile = null;
            }
            sdPreviewLook = cached;
            sdPreviewName = CustomLuts.expectedLabel(f);
            applyLook();
            refreshFilmBar();
            return;
        }
        handler.postDelayed(sdPreviewRunnable, 100L);
    }

    private void clearSdPreview() {
        handler.removeCallbacks(sdPreviewRunnable);
        sdPreviewGen.incrementAndGet();
        synchronized (sdPreviewLock) {
            sdPreviewPendingFile = null;
        }
        boolean hadPreview = (sdPreviewLook != null || sdPreviewName != null);
        sdPreviewLook = null;
        sdPreviewName = null;
        if (hadPreview) {
            applyLook();
            refreshFilmBar();
        }
    }

    private void refreshSdLutListAsync() {
        final File card = Environment.getExternalStorageDirectory();
        new Thread(new Runnable() {
            public void run() {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                final List<File> found = new CustomLuts(card).listSdFiles();
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (pausing) return;
                        sdLutFiles.clear();
                        sdLutFiles.addAll(found);
                        int maxIdx = sdLutFiles.size() > 1 ? sdLutFiles.size() : Math.max(0, sdLutFiles.size() - 1);
                        if (sdImportIdx > maxIdx) sdImportIdx = 0;
                        if (menuOpen) {
                            refreshMenu();
                            if (menuRow == ROW_LUT_IMPORT) scheduleSdPreview();
                        }
                    }
                });
            }
        }, "sd-lut-scan").start();
    }

    private void importCustomLutsFromSd() {
        if (customLoader != null && customLoader.isAlive()) {
            showMessage("LUT import already running...");
            return;
        }
        if (sdLutFiles.isEmpty()) {
            refreshSdLutListAsync();
            showMessage("No LUT/XMP found in SD /LUTS/");
            return;
        }
        if (sdImportIdx >= 0 && sdImportIdx < sdLutFiles.size()) {
            final File target = sdLutFiles.get(sdImportIdx);
            final File card = Environment.getExternalStorageDirectory();
            showMessage("Adding " + target.getName() + " to camera memory...");
            customLoader = new Thread(new Runnable() {
                public void run() {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    final boolean[] ok = {false};
                    try {
                        ok[0] = new CustomLuts(card).importSingleFile(target, internalLuts, new CustomLuts.Listener() {
                            public void onConverting(final int index, final int total, final String name) {
                                runOnUiThread(new Runnable() {
                                    public void run() {
                                        showMessage("Converting " + name + "...");
                                    }
                                });
                            }

                            public void onFailed(final String name, final String reason) {
                                runOnUiThread(new Runnable() {
                                    public void run() {
                                        log("import single " + name + " failed: " + reason);
                                        showMessage("Failed " + name + ": " + reason);
                                    }
                                });
                            }

                            public void onProgress(List<FilmLibrary.Film> ready) {}

                            public void onLog(final String msg) {
                                runOnUiThread(new Runnable() {
                                    public void run() {
                                        log(msg);
                                    }
                                });
                            }
                        });
                    } catch (final Throwable t) {
                        runOnUiThread(new Runnable() {
                            public void run() {
                                log("importSingleFile crashed: " + t);
                                showMessage("Import error: " + t.getMessage());
                            }
                        });
                    }
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (pausing) return;
                            List<FilmLibrary.Film> custom = internalLuts.loadSaved();
                            library.setCustom(custom);
                            if (ok[0]) {
                                clearSdPreview();
                                String wantName = InternalLuts.sanitize(CustomLuts.expectedLabel(target));
                                FilmLibrary.Film added = library.findByName(CustomLuts.BRAND, wantName);
                                if (added != null) {
                                    lookCache.remove(added.file);
                                    look = null;
                                    film = null;
                                    manageLutIdx = Math.max(0, custom.indexOf(added));
                                    selectFilm(added);
                                    syncMenuCursorToFilm();
                                }
                                showMessage("Added to camera: " + target.getName());
                            }
                            refreshAll();
                        }
                    });
                }
            }, "custom-lut-single");
            customLoader.start();
            return;
        }
        clearSdPreview();
        showMessage("Importing new LUT/XMP from SD /LUTS/...");
        loadCustomLuts(true);
    }

    private void syncMenuCursorToFilm() {
        if (library == null) return;
        List<String> brands = menuBrands();
        if (brands.isEmpty()) return;
        if (film != null && brands.contains(film.brand)) {
            menuBrand = brands.indexOf(film.brand);
        } else {
            menuBrand = Math.max(0, Math.min(menuBrand, brands.size() - 1));
        }
        List<FilmLibrary.Film> list = menuFilms(brands.get(menuBrand));
        menuFilm = (film != null && list.contains(film)) ? list.indexOf(film) : 0;
    }

    private FilmLibrary.Film currentManagedCustomLut() {
        List<FilmLibrary.Film> list = library.byBrand(CustomLuts.BRAND);
        if (list.isEmpty()) return null;
        manageLutIdx = Math.max(0, Math.min(manageLutIdx, list.size() - 1));
        return list.get(manageLutIdx);
    }

    private FilmLibrary.Film pickFallbackFilm(String preferredBrand) {
        if (preferredBrand != null) {
            List<FilmLibrary.Film> same = library.byBrand(preferredBrand);
            if (!same.isEmpty()) return same.get(0);
        }
        FilmLibrary.Film def = library.defaultFilm();
        return def != null ? def : (library.all().isEmpty() ? null : library.all().get(0));
    }

    private void clearPendingConfirm() {
        boolean wasOpen = (confirmOverlay != null && confirmOverlay.getVisibility() == View.VISIBLE);
        pendingConfirmType = CONFIRM_NONE;
        pendingConfirmFilm = null;
        pendingConfirmBrand = null;
        pendingConfirmFrameName = null;
        pendingConfirmFrameImportIdx = -1;
        confirmChoiceYes = false;
        pendingConfirmTitle = "";
        pendingConfirmBody = "";
        if (confirmOverlay != null) confirmOverlay.setVisibility(View.GONE);
        if (wasOpen) repaintSoon();
    }

    private boolean isConfirmActive() {
        return pendingConfirmType != CONFIRM_NONE;
    }

    private void openConfirmDialog(int type, String title, String body) {
        pendingConfirmType = type;
        confirmChoiceYes = false;
        pendingConfirmTitle = title != null ? title : "KONFIRMASI";
        pendingConfirmBody = body != null ? body : "";
        refreshConfirmDialog();
    }

    private void refreshConfirmDialog() {
        if (confirmOverlay == null) return;
        if (!isConfirmActive()) {
            confirmOverlay.setVisibility(View.GONE);
            return;
        }
        confirmOverlay.setVisibility(View.VISIBLE);
        if (confirmTitle != null) confirmTitle.setText(pendingConfirmTitle);
        if (confirmBody != null) confirmBody.setText(pendingConfirmBody);
        if (confirmNoBtn != null) {
            confirmNoBtn.setText("Tidak");
            confirmNoBtn.setTextColor(confirmChoiceYes ? 0x99FFFFFF : 0xFF0B0D10);
            confirmNoBtn.setBackgroundResource(confirmChoiceYes ? R.drawable.hud_confirm_btn_idle : R.drawable.hud_confirm_btn_no);
        }
        if (confirmYesBtn != null) {
            confirmYesBtn.setText("Ya");
            confirmYesBtn.setTextColor(confirmChoiceYes ? 0xFF0B0D10 : 0x99FFFFFF);
            confirmYesBtn.setBackgroundResource(confirmChoiceYes ? R.drawable.hud_confirm_btn_yes : R.drawable.hud_confirm_btn_idle);
        }
        confirmOverlay.invalidate();
    }

    private void cancelConfirm(boolean announce) {
        clearPendingConfirm();
        if (announce) showMessage("Dibatalkan");
        refreshMenu();
    }

    private void requestDeleteFilmConfirm(FilmLibrary.Film target) {
        if (library == null) return;
        if (target == null) {
            showMessage("No film selected to delete");
            return;
        }
        if (library.all().size() <= 1) {
            showMessage("Cannot delete the last remaining film");
            return;
        }
        clearPendingConfirm();
        pendingConfirmFilm = target;
        openConfirmDialog(CONFIRM_DEL_FILM, "Hapus film?", target.brand + " " + target.name);
        refreshMenu();
    }

    private void requestDeleteBrandConfirm(String brandName) {
        if (library == null) return;
        if (brandName == null || brandName.length() == 0 || FAVOURITES.equals(brandName)) {
            showMessage("Highlight a real brand to delete");
            return;
        }
        List<FilmLibrary.Film> list = library.byBrand(brandName);
        if (list.isEmpty()) {
            showMessage("No films in " + brandName);
            return;
        }
        if (library.brands().size() <= 1) {
            showMessage("Cannot delete the last remaining brand");
            return;
        }
        clearPendingConfirm();
        pendingConfirmBrand = brandName;
        openConfirmDialog(CONFIRM_DEL_BRAND, "Hapus brand?", brandName + " (" + list.size() + " film)");
        refreshMenu();
    }

    private void requestRestoreBuiltinConfirm() {
        if (hiddenFilms.isEmpty()) {
            showMessage("All built-in films are already active");
            return;
        }
        clearPendingConfirm();
        openConfirmDialog(CONFIRM_RESTORE_BUILTIN, "Pulihkan film?", hiddenFilms.size() + " film terhapus");
        refreshMenu();
    }

    private void requestImportSdConfirm() {
        if (customLoader != null && customLoader.isAlive()) {
            showMessage("LUT import already running...");
            return;
        }
        if (sdLutFiles.isEmpty()) {
            refreshSdLutListAsync();
            showMessage("No LUT/XMP found in SD /LUTS/");
            return;
        }
        clearPendingConfirm();
        pendingConfirmImportIdx = sdImportIdx;
        String body = (sdImportIdx >= 0 && sdImportIdx < sdLutFiles.size())
                ? sdLutFiles.get(sdImportIdx).getName()
                : sdLutFiles.size() + " file SD";
        openConfirmDialog(CONFIRM_IMPORT_SD, "Simpan LUT?", body);
        refreshMenu();
    }

    private void requestServerModeConfirm(int targetMode) {
        clearPendingConfirm();
        pendingConfirmServerMode = targetMode;
        if (targetMode == CameraWifiHelper.MODE_OFF) {
            openConfirmDialog(CONFIRM_SERVER_MODE, "Matikan server?", "File Server");
        } else {
            String title = (serverMode == CameraWifiHelper.MODE_OFF)
                    ? "Aktifkan server?" : "Ubah server?";
            String modeName = (targetMode == CameraWifiHelper.MODE_HOTSPOT) ? "Hotspot (AP)" : "Wi-Fi LAN";
            openConfirmDialog(CONFIRM_SERVER_MODE, title, modeName);
        }
        refreshMenu();
    }

    private void executePendingConfirm() {
        if (!isConfirmActive()) return;
        int type = pendingConfirmType;
        FilmLibrary.Film targetFilm = pendingConfirmFilm;
        String targetBrand = pendingConfirmBrand;
        String targetFrameName = pendingConfirmFrameName;
        int targetSrvMode = pendingConfirmServerMode;
        int importIdx = pendingConfirmImportIdx;
        int frameImportIdx = pendingConfirmFrameImportIdx;
        clearPendingConfirm();
        if (type == CONFIRM_RESTORE_BUILTIN) {
            restoreBuiltinFilms();
            return;
        }
        if (type == CONFIRM_IMPORT_SD) {
            sdImportIdx = importIdx;
            importCustomLutsFromSd();
            refreshMenu();
            return;
        }
        if (type == CONFIRM_IMPORT_FRAME) {
            sdFrameImportIdx = frameImportIdx;
            importSelectedFrameFromSd(frameImportIdx);
            refreshMenu();
            return;
        }
        if (type == CONFIRM_DEL_FRAME && targetFrameName != null) {
            if (internalFrames != null) internalFrames.deleteSaved(targetFrameName);
            if (("custom:" + targetFrameName).equals(webFrameId)) {
                webFrameId = "none";
                if (fileServer != null) fileServer.setActiveFrame("none");
            }
            reloadSavedFrames();
            scheduleSavePrefs();
            showMessage("Deleted frame: " + InternalFrames.displayName(targetFrameName));
            refreshMenu();
            return;
        }
        if (type == CONFIRM_SERVER_MODE) {
            setServerMode(targetSrvMode);
            refreshMenu();
            return;
        }
        if (library == null) return;
        clearSdPreview();
        if (type == CONFIRM_DEL_FILM && targetFilm != null) {
            if (library.all().size() <= 1) {
                showMessage("Cannot delete the last remaining film");
                return;
            }
            String oldBrand = targetFilm.brand;
            boolean isInternalCustom = targetFilm.external != null && targetFilm.file.startsWith(InternalLuts.KEY_PREFIX);
            lookCache.remove(targetFilm.file);
            favourites.remove(favKey(targetFilm));
            if (isInternalCustom) {
                if (!internalLuts.deleteById(targetFilm.file)) {
                    showMessage("Could not delete " + targetFilm.name);
                    refreshAll();
                    return;
                }
                List<FilmLibrary.Film> remaining = internalLuts.loadSaved();
                library.setCustom(remaining);
                manageLutIdx = remaining.isEmpty() ? 0 : Math.min(manageLutIdx, remaining.size() - 1);
                FilmLibrary.Film next = !remaining.isEmpty() ? remaining.get(manageLutIdx) : pickFallbackFilm(null);
                selectFilm(next);
                showMessage("Deleted LUT: " + targetFilm.name);
            } else {
                hiddenFilms.add(FilmLibrary.hiddenKey(targetFilm));
                library.setHidden(hiddenFilms);
                FilmLibrary.Film next = pickFallbackFilm(oldBrand);
                selectFilm(next);
                showMessage("Deleted film: " + targetFilm.name);
            }
        } else if (type == CONFIRM_DEL_BRAND && targetBrand != null) {
            if (library.brands().size() <= 1) {
                showMessage("Cannot delete the last remaining brand");
                return;
            }
            List<FilmLibrary.Film> list = library.byBrand(targetBrand);
            for (FilmLibrary.Film f : list) {
                lookCache.remove(f.file);
                favourites.remove(favKey(f));
            }
            if (CustomLuts.BRAND.equals(targetBrand)) {
                int count = internalLuts.deleteAll();
                library.setCustom(new ArrayList<FilmLibrary.Film>());
                manageLutIdx = 0;
                selectFilm(pickFallbackFilm(null));
                showMessage("Deleted all " + count + " saved LUTs");
            } else {
                for (FilmLibrary.Film f : list) {
                    hiddenFilms.add(FilmLibrary.hiddenKey(f));
                }
                library.setHidden(hiddenFilms);
                selectFilm(pickFallbackFilm(null));
                showMessage("Deleted brand " + targetBrand + " (" + list.size() + " films)");
            }
        }
        syncMenuCursorToFilm();
        scheduleSavePrefs();
        refreshAll();
    }

    private void restoreBuiltinFilms() {
        if (hiddenFilms.isEmpty()) {
            showMessage("All built-in films are already active");
            return;
        }
        int restored = hiddenFilms.size();
        hiddenFilms.clear();
        library.setHidden(hiddenFilms);
        syncMenuCursorToFilm();
        scheduleSavePrefs();
        refreshAll();
        showMessage("Restored " + restored + " built-in film(s)");
    }

    /** Loads saved LUTs from camera internal memory and syncs any new /LUTS/ files from SD card. */
    private void loadCustomLuts() {
        loadCustomLuts(false);
    }

    private void loadCustomLuts(final boolean forceReimport) {
        if (customLoader != null && customLoader.isAlive()) return;
        final File card = Environment.getExternalStorageDirectory();
        customLoader = new Thread(new Runnable() {
            public void run() {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                try {
                    final List<FilmLibrary.Film> custom = new CustomLuts(card).syncToInternal(internalLuts, forceReimport, new CustomLuts.Listener() {
                        public void onConverting(final int index, final int total, final String name) {
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    showMessage("Saving LUT " + index + "/" + total + ": " + name);
                                }
                            });
                        }

                        public void onFailed(final String name, final String reason) {
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    log("custom LUT " + name + " failed: " + reason);
                                    showMessage("Couldn't use " + name + ": " + reason);
                                }
                            });
                        }

                        public void onProgress(final List<FilmLibrary.Film> ready) {
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    if (pausing) return;
                                    library.setCustom(ready);
                                    if (pendingFilmKey != null) {
                                        FilmLibrary.Film f = matchPendingCustomFilm();
                                        if (f != null) {
                                            clearPendingCustom();
                                            selectFilm(f);
                                        }
                                    }
                                    refreshMenu();
                                    refreshFilmBar();
                                }
                            });
                        }

                        public void onLog(final String msg) {
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    log(msg);
                                }
                            });
                        }
                    });
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (pausing) return;
                            library.setCustom(custom);
                            if (!custom.isEmpty()) log("saved custom LUTs/XMP active: " + custom.size());
                            if (forceReimport) {
                                lookCache.clear();
                                look = null;
                                if (!custom.isEmpty()) {
                                    FilmLibrary.Film keep = (film != null && CustomLuts.BRAND.equals(film.brand))
                                            ? library.findByName(CustomLuts.BRAND, film.name) : null;
                                    FilmLibrary.Film next = keep != null ? keep : custom.get(0);
                                    manageLutIdx = Math.max(0, custom.indexOf(next));
                                    film = null;
                                    selectFilm(next);
                                }
                                syncMenuCursorToFilm();
                                showMessage(custom.isEmpty() ? "No valid LUT/XMP found in SD /LUTS/"
                                        : "Saved " + custom.size() + " LUT/XMP in camera memory");
                                refreshAll();
                                return;
                            }
                            if (pendingFilmKey != null) {
                                FilmLibrary.Film f = matchPendingCustomFilm();
                                clearPendingCustom();
                                if (f != null) {
                                    selectFilm(f);
                                } else {
                                    FilmLibrary.Film fallback = library.defaultFilm();
                                    if (fallback != null) selectFilm(fallback);
                                    else savePrefs(false);
                                    showMessage("Saved LUT/XMP missing, using default");
                                }
                            }
                            refreshMenu();
                            refreshFilmBar();
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            log("loadCustomLuts crashed: " + t);
                            showMessage("LUT load error: " + t.getMessage());
                        }
                    });
                }
            }
        }, "custom-luts");
        customLoader.start();
    }

    private FilmLibrary.Film matchPendingCustomFilm() {
        FilmLibrary.Film f = library.find(pendingFilmKey);
        if (f == null && pendingCustomPath != null && pendingCustomPath.length() > 0) {
            f = library.findBySourcePath(pendingCustomPath);
        }
        if (f == null && pendingCustomName != null && pendingCustomName.length() > 0) {
            f = library.findByName(CustomLuts.BRAND, pendingCustomName);
        }
        return f;
    }

    private void clearPendingCustom() {
        pendingFilmKey = null;
        pendingCustomPath = null;
        pendingCustomName = null;
    }

    /**
     * The grain level to use for a film. Auto reads the film's speed from its name (Portra 160, Tri-X 400,
     * Delta 3200...): slow films get fine grain, fast ones coarse. Films with no speed in the name get Medium.
     */
    private int grainFor(FilmLibrary.Film f) {
        if (grain != GRAIN_AUTO) return grain;
        int speed = 0;
        if (f != null) {
            String name = f.name;
            int i = 0;
            while (i < name.length()) {
                if (!Character.isDigit(name.charAt(i))) {
                    i++;
                    continue;
                }
                int j = i;
                while (j < name.length() && Character.isDigit(name.charAt(j))) j++;
                if (j - i <= 4) {
                    int v = Integer.parseInt(name.substring(i, j));
                    for (int known : FILM_SPEEDS) {
                        if (v == known) speed = Math.max(speed, v);
                    }
                }
                i = j;
            }
        }
        if (speed == 0) return 2;
        return speed <= 100 ? 1 : speed <= 400 ? 2 : speed <= 800 ? 3 : 4;
    }

    private boolean developOn() {
        return halation || grain > 0;
    }

    private void developHint() {
        if (developOn()) showMessage("After each shot a developed copy goes to ALPHASIM/DEV");
        refreshFilmBar();
    }

    /** Applies the highlighted film after a short pause, so scrolling quickly doesn't flood the pipeline. */
    private void scheduleMenuFilm() {
        pendingMenuFilm = true;
        handler.removeCallbacks(menuApply);
        handler.postDelayed(menuApply, 140);
    }

    private void commitPendingMenuFilm() {
        if (!pendingMenuFilm) return;
        handler.removeCallbacks(menuApply);
        pendingMenuFilm = false;
        if (library == null) return;
        List<String> brands = menuBrands();
        if (brands.isEmpty()) return;
        menuBrand = Math.max(0, Math.min(menuBrand, brands.size() - 1));
        List<FilmLibrary.Film> list = menuFilms(brands.get(menuBrand));
        if (!list.isEmpty()) {
            menuFilm = Math.max(0, Math.min(menuFilm, list.size() - 1));
            selectFilm(list.get(menuFilm));
        }
    }

    private final Runnable menuApply = new Runnable() {
        public void run() {
            if (!menuOpen) {
                pendingMenuFilm = false;
                return;
            }
            commitPendingMenuFilm();
        }
    };

    private void scheduleLutPick() {
        pendingLutPick = true;
        handler.removeCallbacks(lutPickApply);
        handler.postDelayed(lutPickApply, 140);
    }

    private void commitPendingLutPick() {
        if (!pendingLutPick) return;
        handler.removeCallbacks(lutPickApply);
        pendingLutPick = false;
        FilmLibrary.Film target = currentManagedCustomLut();
        if (target != null) {
            selectFilm(target);
            syncMenuCursorToFilm();
        }
    }

    private final Runnable lutPickApply = new Runnable() {
        public void run() {
            if (!menuOpen) {
                pendingLutPick = false;
                return;
            }
            commitPendingLutPick();
        }
    };

    private String computeMenuRowValue(int row, String brand, int brandsCount, FilmLibrary.Film highlightedFilm, List<FilmLibrary.Film> filmList) {
        switch (row) {
            case ROW_BRAND:
                return brand + "   (" + (menuBrand + 1) + "/" + brandsCount + ")";
            case ROW_FILM:
                if (filmList == null || filmList.isEmpty() || highlightedFilm == null) return "-";
                int filmIdx = Math.min(menuFilm, filmList.size() - 1);
                return highlightedFilm.name + "  " + stars(highlightedFilm) + (isFavourite(highlightedFilm) ? " \u2665" : "")
                        + "   (" + (filmIdx + 1) + "/" + filmList.size() + ")";
            case ROW_FAV:
                return highlightedFilm == null ? "-"
                        : (isFavourite(highlightedFilm) ? "\u2665 Saved in Favourites" : "Off  (turn to mark \u2665)");
            case ROW_FAV_FILTER:
                return favOnly ? "On  (" + activeFavouriteCount() + " \u2665, Rear dial)" : "Off  (Rear dial = Aperture)";
            case ROW_STRENGTH:
                return strength + "%";
            case ROW_LUT_PICK: {
                List<FilmLibrary.Film> savedCustom = library.byBrand(CustomLuts.BRAND);
                FilmLibrary.Film managedTarget = currentManagedCustomLut();
                return managedTarget == null ? "None saved"
                        : managedTarget.name + "  (" + (manageLutIdx + 1) + "/" + savedCustom.size() + ")";
            }
            case ROW_LUT_IMPORT:
                if (sdLutFiles.isEmpty()) return "No files in SD /LUTS/";
                if (sdImportIdx >= 0 && sdImportIdx < sdLutFiles.size()) {
                    return sdLutFiles.get(sdImportIdx).getName() + " (" + (sdImportIdx + 1) + "/" + sdLutFiles.size() + ")";
                }
                return "Import ALL SD (" + sdLutFiles.size() + " files)";
            case ROW_LUT_DELETE: {
                FilmLibrary.Film delTarget = currentManagedCustomLut();
                return delTarget == null ? "None saved" : delTarget.name;
            }
            case ROW_BRAND_DELETE: {
                int delBrandCount = library.byBrand(CustomLuts.BRAND).size();
                return delBrandCount == 0 ? "None saved" : "My LUTs (" + delBrandCount + " LUTs)";
            }
            case ROW_BUILTIN_RESTORE:
                return hiddenFilms.isEmpty() ? "All active" : "Restore " + hiddenFilms.size() + " removed";
            case ROW_WB:
                return wbModes.isEmpty() ? "n/a" : wbLabel(wbMode, kelvin);
            case ROW_KELVIN:
                return WB_KELVIN.equals(wbMode) ? kelvin + "K" : "off  (turn to use Kelvin)";
            case ROW_DRIVE:
                return driveMenuLabel();
            case ROW_FMODE:
                return focusModeLabel();
            case ROW_FAREA:
                return !focusAreaOpts.isEmpty() ? focusAreaOpts.get(currentFocusAreaIndex()).menuLabel
                        : focusAreaMenuLabel(focusArea, focusSpotSize);
            case ROW_TRACKING:
                return trackingActive ? "Tracking (Locked)" : trackingEnabled ? "On  (Centre = track)" : "Off";
            case ROW_METER:
                return meteringMenuLabel(meteringMode);
            case ROW_GUIDE:
                return GUIDE_NAMES[framingGuideMode];
            case ROW_DRO:
                return droLabel();
            case ROW_HALATION:
                return halation ? "On" : "Off";
            case ROW_GRAIN:
                return grain == GRAIN_AUTO ? "Auto  (by film speed: " + GRAIN_NAMES[grainFor(film)] + ")" : GRAIN_NAMES[grain];
            case ROW_SIZE:
                return largeCopy ? "Large  (3000 px, slow)" : "Small  (1500 px, fast)";
            case ROW_RAW:
                return rawModes.isEmpty() ? "n/a" : rawLabel(rawMode.length() > 0 ? rawMode : rawModes.get(0));
            case ROW_FRAME_PICK:
                return currentFrameLabel();
            case ROW_FRAME_IMPORT:
                if (sdFrameFiles.isEmpty()) return "None in /FRAMES/";
                int fIdx = Math.min(sdFrameImportIdx, sdFrameFiles.size() - 1);
                return sdFrameFiles.get(fIdx).getName() + " (" + (fIdx + 1) + "/" + sdFrameFiles.size() + ")";
            case ROW_FRAME_DELETE:
                return (webFrameId != null && webFrameId.startsWith("custom:"))
                        ? InternalFrames.displayName(webFrameId.substring(7)) : "-";
            case ROW_SRV_TOGGLE:
                return serverMode == CameraWifiHelper.MODE_OFF ? "Off" : "On";
            case ROW_SRV_MODE:
                return serverPreferredMode == CameraWifiHelper.MODE_HOTSPOT ? "Hotspot (AP)" : "Wi-Fi LAN";
            case ROW_SRV_SYNC:
                return serverAutoSync ? "Auto (JPG)" : "Off";
            case ROW_SRV_BATT_GUARD:
                return serverBatteryGuard ? "On (<15%)" : "Off";
            case ROW_SRV_QR:
                return serverUrlLabel();
            default:
                return "-";
        }
    }

    private void refreshMenu() {
        int panelVis = menuOpen ? View.VISIBLE : View.GONE;
        boolean wasOpen = (menuView != null && menuView.getVisibility() == View.VISIBLE);
        if (menuView != null && menuView.getVisibility() != panelVis) {
            menuView.setVisibility(panelVis);
        }
        if (camModeRail != null) {
            int railVis = (!playback && !cleanHud && !menuOpen) ? View.VISIBLE : View.GONE;
            if (camModeRail.getVisibility() != railVis) camModeRail.setVisibility(railVis);
        }
        if (focusBox != null) {
            int fbVis = (menuOpen || playback || cleanHud) ? View.GONE : View.VISIBLE;
            if (focusBox.getVisibility() != fbVis) focusBox.setVisibility(fbVis);
        }
        if (!menuOpen) {
            if (wasOpen) repaintSoon();
            return;
        }
        if (menuView == null) return;

        String brand = null;
        int brandsCount = 0;
        List<FilmLibrary.Film> filmList = null;
        FilmLibrary.Film highlightedFilm = film;
        if (menuTab == 0) {
            List<String> brands = menuBrands();
            brandsCount = brands.size();
            if (brandsCount > 0) {
                menuBrand = Math.max(0, Math.min(menuBrand, brandsCount - 1));
                brand = brands.get(menuBrand);
                filmList = menuFilms(brand);
                if (!filmList.isEmpty()) {
                    menuFilm = Math.max(0, Math.min(menuFilm, filmList.size() - 1));
                    highlightedFilm = filmList.get(menuFilm);
                }
            }
        }

        int[] tabRows = TAB_ROWS[menuTab];
        for (int rowIdx = 0; rowIdx < tabRows.length && rowIdx < MENU_WINDOW; rowIdx++) {
            int i = tabRows[rowIdx];
            boolean sel = (rowIdx == menuTabRow);
            String rawVal = computeMenuRowValue(i, brand, brandsCount, highlightedFilm, filmList);
            boolean showArrows = sel && !isNoArrowRow(i);
            menuRowLabelsBuf[rowIdx] = MENU_ROWS[i];
            menuRowValsBuf[rowIdx] = showArrows ? "\u2039  " + rawVal + "  \u203a" : rawVal;
            menuRowColorsBuf[rowIdx] = sel ? 0xFFFFCF6E
                    : (i == ROW_SRV_TOGGLE && serverMode != CameraWifiHelper.MODE_OFF) ? 0xFF6EE7B7
                    : 0xFFFFFFFF;
        }

        String hint;
        if (menuTabRow < 0) hint = "\u25c0/\u25b6 or Dials: switch tab   \u25bc/Centre: settings   Fn: close";
        else if (menuRow == ROW_BRAND) hint = "\u25c0/\u25b6: Brand   DEL(C4): Hapus brand";
        else if (menuRow == ROW_FILM) hint = "\u25c0/\u25b6: Film   C2: Fav   DEL(C4): Hapus film";
        else if (menuRow == ROW_FAV) hint = "Or press C2 anytime to star/unstar current film";
        else if (menuRow == ROW_FAV_FILTER) hint = "When On, rear dial cycles Favourites only";
        else if (menuRow == ROW_LUT_PICK) hint = "\u25c0/\u25b6/Wheel: preview saved LUT   DEL(C4): Hapus";
        else if (menuRow == ROW_LUT_IMPORT) hint = "\u25c0/\u25b6: Preview SD   Enter: Simpan ke kamera";
        else if (menuRow == ROW_LUT_DELETE) hint = "Enter: Hapus LUT terpilih";
        else if (menuRow == ROW_BRAND_DELETE) hint = "Enter: Hapus semua LUT tersimpan";
        else if (menuRow == ROW_BUILTIN_RESTORE) hint = "Enter: Pulihkan";
        else if (menuRow == ROW_FAREA) hint = "Flexible Spot: D-pad moves point, Centre resets";
        else if (menuRow == ROW_TRACKING) hint = "When On: press Centre in live view to lock/track object";
        else if (menuRow == ROW_GUIDE) hint = "Rule of Thirds 3x3 & aspect ratio overlays";
        else if (menuRow == ROW_FRAME_PICK) hint = "\u25c0/\u25b6: Pilih bingkai internal   DEL(C4): Hapus";
        else if (menuRow == ROW_FRAME_IMPORT) hint = "\u25c0/\u25b6: Pilih SD /FRAMES/   Enter: Simpan ke kamera";
        else if (menuRow == ROW_FRAME_DELETE) hint = "Enter / DEL(C4): Hapus bingkai tersimpan";
        else if (menuRow >= ROW_HALATION && menuRow <= ROW_SIZE) hint = "Added after the shot to a copy in ALPHASIM/DEV";
        else if (menuRow == ROW_SRV_TOGGLE) hint = "\u25c0/\u25b6 / Centre: On / Off File Server";
        else if (menuRow == ROW_SRV_MODE) hint = "\u25c0/\u25b6: Pilih Hotspot (AP) / Wi-Fi LAN";
        else if (menuRow == ROW_SRV_SYNC) hint = "\u25c0/\u25b6 / Centre: Auto-Sync JPG ke HP/Laptop";
        else if (menuRow == ROW_SRV_BATT_GUARD) hint = "\u25c0/\u25b6 / Centre: Jeda Auto-Sync saat <15%";
        else if (menuRow == ROW_SRV_QR) hint = "Centre: QR Wi-Fi & Web URL";
        else hint = "Dials: tab   \u25b2/\u25bc: row   \u25c0/\u25b6/Wheel: change   Fn: close";

        menuView.updateState(menuTab, menuTabRow < 0, tabRows.length, menuTabRow,
                menuRowLabelsBuf, menuRowValsBuf, menuRowColorsBuf, hint);
    }

    private static boolean isNoArrowRow(int row) {
        return row == ROW_LUT_DELETE || row == ROW_BRAND_DELETE || row == ROW_BUILTIN_RESTORE
                || row == ROW_FRAME_DELETE
                || row == ROW_SRV_QR;
    }

    private static String stars(FilmLibrary.Film f) {
        if (f.designed()) return "\u25c6";
        int s = f.stars();
        return s == 3 ? "★★★" : s == 2 ? "★★☆" : "★☆☆";
    }

    // ---------------- white balance ----------------

    private void setWhiteBalance(String mode, int k, boolean remember) {
        if (camera == null) return;
        try {
            Camera.Parameters p = camera.createEmptyParameters();
            p.setWhiteBalance(mode);
            if (WB_KELVIN.equals(mode)) {
                k = Math.max(minKelvin, Math.min(maxKelvin, k));
                camera.createParametersModifier(p).setColorTemperatureForWhiteBalance(k);
            }
            camera.getNormalCamera().setParameters(p);
            wbMode = mode;
            if (WB_KELVIN.equals(mode)) kelvin = k;
            if (remember) {
                savedWb = mode;
                savedKelvin = kelvin;
                scheduleSavePrefs();
            }
        } catch (Throwable t) {
            log("setWhiteBalance " + mode + " failed: " + t);
            showMessage("White balance failed: " + t);
        }
        refreshExposureBar();
        refreshMenu();
    }

    private final Runnable applyKelvinRunnable = new Runnable() {
        public void run() {
            setWhiteBalance(WB_KELVIN, kelvin, true);
        }
    };

    private void scheduleKelvinApply() {
        handler.removeCallbacks(applyKelvinRunnable);
        handler.postDelayed(applyKelvinRunnable, 80);
    }

    private void applyDro() {
        if (camera == null || droModes.isEmpty()) return;
        try {
            Camera.Parameters p = camera.createEmptyParameters();
            CameraEx.ParametersModifier m = camera.createParametersModifier(p);
            if (dro == 0) {
                m.setDROMode(CameraEx.ParametersModifier.DRO_MODE_OFF);
            } else if (dro == 1 && droModes.contains(CameraEx.ParametersModifier.DRO_MODE_AUTO)) {
                m.setDROMode(CameraEx.ParametersModifier.DRO_MODE_AUTO);
            } else {
                m.setDROMode(CameraEx.ParametersModifier.DRO_MODE_ON);
                m.setDROLevel(Math.max(1, Math.min(maxDro, dro - 1)));
            }
            camera.getNormalCamera().setParameters(p);
        } catch (Throwable t) {
            log("applyDro failed: " + t);
            showMessage("D-Range failed: " + t);
        }
    }

    private String droLabel() {
        if (droModes.isEmpty()) return "n/a";
        return dro == 0 ? "Off" : dro == 1 ? "Auto" : "Level " + (dro - 1) + "  (more highlight and shadow detail)";
    }

    private static String wbLabel(String mode, int k) {
        if ("auto".equals(mode)) return "AWB";
        if ("daylight".equals(mode)) return "Daylight";
        if ("shade".equals(mode)) return "Shade";
        if ("cloudy-daylight".equals(mode)) return "Cloudy";
        if ("incandescent".equals(mode)) return "Tungsten";
        if ("warm-fluorescent".equals(mode)) return "Fluor. warm";
        if ("fluorescent-coolwhite".equals(mode)) return "Fluor. cool";
        if ("fluorescent-daywhite".equals(mode)) return "Fluor. day white";
        if ("fluorescent-daylight".equals(mode)) return "Fluor. daylight";
        if ("flash".equals(mode)) return "Flash";
        if (WB_KELVIN.equals(mode)) return k + "K";
        return mode;
    }

    // ---------------- exposure ----------------

    private void applyModeDial() {
        try {
            KeyStatus ks = ScalarInput.getKeyStatus(ScalarInput.ISV_KEY_MODE_DIAL);
            if (ks == null || ks.valid != 1) return;
            String mode = null;
            switch (ks.status) {
                case DIAL_P: mode = "program-auto"; break;
                case DIAL_S: mode = "shutter-speed"; break;
                case DIAL_A: mode = "aperture-priority"; break;
                case DIAL_M: mode = "manual-exposure"; break;
                case DIAL_AUTO:
                case DIAL_SUPERIOR_AUTO: mode = supportedSceneModes.contains("auto") ? "auto" : "program-auto"; break;
            }
            if (mode == null) {
                showMessage("Set the mode dial to P, A, S or M");
                return;
            }
            if (!supportedSceneModes.isEmpty() && !supportedSceneModes.contains(mode)) {
                log("scene mode " + mode + " not supported");
                return;
            }
            Camera.Parameters p = camera.createEmptyParameters();
            p.setSceneMode(mode);
            camera.getNormalCamera().setParameters(p);
            log("mode dial " + ks.status + " -> " + mode);
        } catch (Throwable t) {
            log("applyModeDial failed: " + t);
        }
        readExposure();
        refreshTrackingAndAreaCapabilities();
    }

    private void applyEvDial() {
        try {
            KeyStatus ks = ScalarInput.getKeyStatus(EV_DIAL);
            if (ks == null || ks.valid != 1) return;
            int pos = ks.status;
            if ((pos & 512) == 512) pos = -(pos - 512);
            setEvIndex(pos);
        } catch (Throwable t) {
            log("applyEvDial failed: " + t);
        }
    }

    private void setEvIndex(int index) {
        index = Math.max(minEv, Math.min(maxEv, index));
        evIndex = index;
        refreshExposureBar();
        try {
            Camera.Parameters p = camera.createEmptyParameters();
            p.setExposureCompensation(index);
            camera.getNormalCamera().setParameters(p);
        } catch (Throwable t) {
            log("setExposureCompensation failed: " + t);
        }
    }

    private final Runnable debouncedReadExposure = new Runnable() {
        public void run() {
            if (!s1Held && !takingPicture) readExposure();
        }
    };

    private void scheduleReadExposure() {
        handler.removeCallbacks(debouncedReadExposure);
        handler.postDelayed(debouncedReadExposure, 250);
    }

    private void stepShutter(int dir) {
        try {
            if (dir > 0) camera.incrementShutterSpeed();
            else camera.decrementShutterSpeed();
        } catch (Throwable t) {
            log("shutter step failed: " + t);
        }
        scheduleReadExposure();
    }

    private void stepAperture(int dir) {
        if (aperture <= 0) {
            long now = System.currentTimeMillis();
            if (now - lastApertureMsgTime > 2000) {
                lastApertureMsgTime = now;
                showMessage("This lens has no aperture control from the camera");
            }
            return;
        }
        try {
            if (dir > 0) camera.incrementAperture();
            else camera.decrementAperture();
        } catch (Throwable t) {
            log("aperture step failed: " + t);
        }
        scheduleReadExposure();
    }

    private final Runnable applyIsoRunnable = new Runnable() {
        public void run() {
            if (camera == null || takingPicture) return;
            try {
                Camera.Parameters p = camera.createEmptyParameters();
                camera.createParametersModifier(p).setISOSensitivity(iso);
                camera.getNormalCamera().setParameters(p);
            } catch (Throwable t) {
                log("stepIso failed: " + t);
            }
        }
    };

    private void stepIso(int dir) {
        if (isoValues.isEmpty()) return;
        int cur = iso;
        int i = isoValues.indexOf(cur);
        if (i < 0) {
            i = 0;
            while (i < isoValues.size() - 1 && isoValues.get(i) < cur) i++;
        }
        i = Math.max(0, Math.min(isoValues.size() - 1, i + dir));
        int nextIso = isoValues.get(i);
        if (nextIso == iso) return;
        iso = nextIso;
        refreshExposureBar();
        handler.removeCallbacks(applyIsoRunnable);
        handler.postDelayed(applyIsoRunnable, 25);
    }

    private int iso;
    private int evIndex;

    @SuppressWarnings("unchecked")
    private void readExposure() {
        if (camera == null || takingPicture) return;
        try {
            Camera.Parameters p = camera.getNormalCamera().getParameters();
            CameraEx.ParametersModifier m = camera.createParametersModifier(p);
            sceneMode = p.getSceneMode() == null ? "" : p.getSceneMode();
            iso = m.getISOSensitivity();
            evIndex = p.getExposureCompensation();
            if (p.getWhiteBalance() != null) wbMode = p.getWhiteBalance();
            try {
                int k = m.getColorTemperatureForWhiteBalance();
                if (k > 0) kelvin = k;
            } catch (Throwable ignored) {
            }
            try {
                aperture = m.getAperture();
            } catch (Throwable ignored) {
            }
            Pair<Integer, Integer> ss = m.getShutterSpeed();
            if (ss != null) {
                shutterN = ss.first;
                shutterD = ss.second;
            }
            if ("manual-exposure".equals(sceneMode)) camera.getProperExposureLevel();
        } catch (Throwable t) {
            log("readExposure failed: " + t);
        }
        refreshExposureBar();
    }

    private final Runnable poll = new Runnable() {
        public void run() {
            if (!menuOpen && !takingPicture && !playback && !s1Held) {
                readExposure();
                refreshBattery();
            }
            handler.postDelayed(this, 4000);
        }
    };

    // ---------------- capture ----------------

    private void toggleManualFocusHold() {
        if (camera == null) return;
        if (manualFocusHold) {
            manualFocusHold = false;
            stopFocusHoldSafe();
            refreshCameraModes();
            showMessage("Focus Hold OFF");
            return;
        }
        if (isManualFocus()) {
            showMessage("Already in Manual Focus");
            return;
        }
        handler.removeCallbacks(cancelAfRunnable);
        handler.removeCallbacks(touchAfStopCRunnable);
        pendingCancelAf = false;
        try {
            camera.startFocusHold();
            focusHoldActive = true;
            manualFocusHold = true;
            refreshCameraModes();
            showMessage("Focus Hold ON (C3 to release)");
        } catch (Throwable t) {
            log("toggleManualFocusHold failed: " + t);
            showMessage("Focus Hold unavailable in this mode");
        }
    }

    private void stopFocusHoldSafe() {
        if (focusHoldActive && camera != null) {
            try {
                camera.stopFocusHold();
            } catch (Throwable ignored) {
            }
        }
        focusHoldActive = false;
    }

    private final Runnable cancelAfRunnable = new Runnable() {
        public void run() {
            aiTrackActive = false;
            afWorking = false;
            if (s1Held || takingPicture || manualFocusHold) {
                pendingCancelAf = takingPicture && !s1Held && !manualFocusHold;
                return;
            }
            pendingCancelAf = false;
            boolean changed = false;
            if (afLocked) {
                afLocked = false;
                if (focusBox != null) focusBox.setAfState(false, false, null);
                changed = true;
            }
            if (trackMethod == TRACK_AFC_AREA) {
                trackMethod = TRACK_NONE;
                trackingActive = false;
                trackingLocked = false;
                if (focusBox != null) {
                    focusBox.setTrackingRect(null);
                    focusBox.setTrackingState(trackingEnabled, false, false);
                }
                changed = true;
            }
            if (changed) refreshCameraModes();
            if (camera != null && !isManualFocus()) {
                try {
                    camera.getNormalCamera().cancelAutoFocus();
                } catch (Throwable t) {
                    log("cancelAutoFocus failed: " + t);
                }
            }
        }
    };

    private void shoot() {
        if (camera == null || takingPicture) return;
        aiTrackActive = false;
        if (liveView != null) liveView.suspendNow();
        handler.removeCallbacks(cancelAfRunnable);
        handler.removeCallbacks(touchAfStopCRunnable);
        pendingCancelAf = false;
        takingPicture = true;
        if (!focusHoldActive && afLocked && !isManualFocus() && (!isBurstDrive() || CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_S.equals(afMode))) {
            if (focusHoldSupported || !focusHoldActive) {
                try {
                    camera.startFocusHold();
                    focusHoldActive = true;
                } catch (Throwable t) {
                    log("startFocusHold failed: " + t);
                }
            }
        }
        try {
            camera.burstableTakePicture();
        } catch (Throwable t) {
            if (!manualFocusHold) stopFocusHoldSafe();
            takingPicture = false;
            if (liveView != null) liveView.onShutterFinished(300L);
            log("burstableTakePicture failed: " + t);
        }
    }

    private final Runnable recordShotRunnable = new Runnable() {
        public void run() {
            recordShot(pendingShotLabel, pendingShotTime);
        }
    };

    /** The exposure is finished: end the burst unless holding shutter in burst drive mode. */
    public void onShutter(int status, CameraEx cameraEx) {
        final boolean keepBurst = isBurstDrive() && shutterHeld;
        if (!keepBurst) {
            try {
                cameraEx.cancelTakePicture();
            } catch (Throwable t) {
                log("cancelTakePicture failed: " + t);
            }
            if (!manualFocusHold) stopFocusHoldSafe();
        }
        final String label = film == null ? "No film" : film.brand + " " + film.name + " " + strength + "%";
        shotFilm = film;
        final long shotTime = System.currentTimeMillis();
        runOnUiThread(new Runnable() {
            public void run() {
                if (!keepBurst) {
                    takingPicture = false;
                    if (liveView != null) liveView.onShutterFinished(450L);
                    if (pendingCancelAf || !s1Held) {
                        handler.removeCallbacks(cancelAfRunnable);
                        handler.post(cancelAfRunnable);
                    }
                }
                pendingShotLabel = label;
                pendingShotTime = shotTime;
                handler.removeCallbacks(recordShotRunnable);
                handler.postDelayed(recordShotRunnable, 1500L);
            }
        });
    }

    /** Appends "photo file, film, time" to ALPHASIM/SHOTS.TXT on a background thread once written. */
    private void recordShot(final String label, final long shotTime) {
        if (takingPicture) {
            handler.postDelayed(new Runnable() {
                public void run() {
                    recordShot(label, shotTime);
                }
            }, 1000);
            return;
        }
        final boolean needDevelop = developOn();
        final int gLevel = grainFor(shotFilm);
        final boolean monoShot = shotFilm != null && "Black & white".equals(shotFilm.type);
        final int sample = largeCopy ? 2 : 4;
        new Thread(new Runnable() {
            public void run() {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                File dcim = new File(Environment.getExternalStorageDirectory(), "DCIM");
                File newest = newestPhoto(dcim);
                boolean newPhoto = newest != null && !newest.equals(knownPhoto);
                String name = newPhoto ? newest.getName() : "?";
                knownPhoto = newest;
                try {
                    File dir = new File(Environment.getExternalStorageDirectory(), "ALPHASIM");
                    dir.mkdirs();
                    FileWriter w = new FileWriter(new File(dir, "SHOTS.TXT"), true);
                    try {
                        w.write(name + "\t" + label + "\t" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(shotTime)) + "\n");
                    } finally {
                        w.close();
                    }
                } catch (IOException e) {
                    log("shot log failed: " + e);
                }
                List<File> addedJpegs = collectNewJpegs(dcim, newPhoto);
                if (!needDevelop) {
                    knownJpeg = newestJpeg(dcim);
                    if (fileServer != null) {
                        for (int i = 0; i < addedJpegs.size(); i++) {
                            File jf = addedJpegs.get(i);
                            if (jf.length() > 0L) fileServer.notifyNewJpeg(jf, false);
                        }
                        if (newPhoto || !addedJpegs.isEmpty()) fileServer.invalidateMediaCache();
                    }
                    return;
                }
                File jpeg = newestJpeg(dcim);
                boolean fresh = jpeg != null && !jpeg.equals(knownJpeg);
                knownJpeg = jpeg;
                if ((fresh || newPhoto || !addedJpegs.isEmpty()) && fileServer != null) {
                    fileServer.invalidateMediaCache();
                }
                File source = fresh ? jpeg : newPhoto && newest.getName().toUpperCase().endsWith(".ARW") ? newest : null;
                if (source != null) {
                    Develop.Options opt = new Develop.Options();
                    opt.halation = halation;
                    opt.grain = gLevel;
                    opt.lightLeak = false;
                    opt.sample = !fresh ? 1 : sample;
                    opt.monochrome = monoShot;
                    opt.seed = source.getName().hashCode() * 31L + shotTime;
                    developer.add(source, opt);
                } else {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            showMessage("Couldn't find the new photo to develop");
                        }
                    });
                }
            }
        }, "shot-log").start();
    }

    private void seedKnownJpegs(File dcim) {
        synchronized (knownJpegPaths) {
            if (knownJpegsSeeded) return;
            File[] dirs = dcim.listFiles();
            if (dirs != null) {
                for (File d : dirs) {
                    File[] files = d.listFiles();
                    if (files == null) continue;
                    for (File f : files) {
                        String n = f.getName().toUpperCase();
                        if (n.endsWith(".JPG") || n.endsWith(".JPEG")) {
                            knownJpegPaths.add(f.getAbsolutePath());
                        }
                    }
                }
            }
            knownJpegsSeeded = true;
        }
    }

    private List<File> collectNewJpegs(File dcim, boolean newPhoto) {
        List<File> fresh = new ArrayList<File>();
        synchronized (knownJpegPaths) {
            if (!knownJpegsSeeded) {
                File keepLatest = newPhoto ? newestJpeg(dcim) : null;
                String keepPath = keepLatest != null ? keepLatest.getAbsolutePath() : null;
                File[] dirs = dcim.listFiles();
                if (dirs != null) {
                    for (File d : dirs) {
                        File[] files = d.listFiles();
                        if (files == null) continue;
                        for (File f : files) {
                            String n = f.getName().toUpperCase();
                            if (!n.endsWith(".JPG") && !n.endsWith(".JPEG")) continue;
                            String ap = f.getAbsolutePath();
                            if (keepPath != null && keepPath.equals(ap)) continue;
                            knownJpegPaths.add(ap);
                        }
                    }
                }
                knownJpegsSeeded = true;
            }
            File[] dirs = dcim.listFiles();
            if (dirs != null) {
                for (File d : dirs) {
                    File[] files = d.listFiles();
                    if (files == null) continue;
                    for (File f : files) {
                        String n = f.getName().toUpperCase();
                        if (!n.endsWith(".JPG") && !n.endsWith(".JPEG")) continue;
                        String ap = f.getAbsolutePath();
                        if (!knownJpegPaths.contains(ap)) {
                            knownJpegPaths.add(ap);
                            fresh.add(f);
                        }
                    }
                }
            }
        }
        Collections.sort(fresh, new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return fresh;
    }

    private static File newestJpeg(File dcim) {
        File best = null;
        File[] dirs = dcim.listFiles();
        if (dirs == null) return null;
        for (File d : dirs) {
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (f.getName().toUpperCase().endsWith(".JPG") && (best == null || f.lastModified() > best.lastModified())) best = f;
            }
        }
        return best;
    }

    private static File newestPhoto(File dcim) {
        File best = null;
        File[] dirs = dcim.listFiles();
        if (dirs == null) return null;
        for (File d : dirs) {
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                String n = f.getName().toUpperCase();
                if ((n.endsWith(".JPG") || n.endsWith(".ARW")) && (best == null || f.lastModified() > best.lastModified())) {
                    best = f;
                }
            }
        }
        return best;
    }

    // ---------------- playback ----------------

    private void openPlayback() {
        if (recording || writingVideo) {
            showMessage(recording ? "Stop recording first" : "Wait for video to finish saving");
            return;
        }
        if (movieMode) switchMode(false);
        if (takingPicture) {
            showMessage("Wait for the photo to finish saving");
            return;
        }
        if (liveView != null) liveView.suspendNow();
        playFiles.clear();
        Cursor c = null;
        try {
            c = getContentResolver().query(AvindexStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[] {AvindexStore.Images.Media.DATA}, null, null,
                    AvindexStore.Images.Media.CONTENT_CREATED_UTC_DATE_TIME + " DESC");
            while (c != null && c.moveToNext()) playFiles.add(c.getString(0));
        } catch (Throwable t) {
            log("playback query failed: " + t);
        } finally {
            if (c != null) c.close();
        }
        if (playFiles.isEmpty()) {
            showMessage("No photos on the card");
            return;
        }
        closeMenu();
        closeCamera();
        playback = true;
        playIndex = 0;
        playGen++;
        surfaceView.setVisibility(View.GONE);
        if (framingGuide != null) framingGuide.setVisibility(View.GONE);
        if (focusBox != null) focusBox.setVisibility(View.GONE);
        if (camModeRail != null) camModeRail.setVisibility(View.GONE);
        if (topHudBar != null) topHudBar.setVisibility(View.GONE);
        if (bottomHudBar != null) bottomHudBar.setVisibility(View.GONE);
        handler.removeCallbacks(dimHudRunnable);
        if (hudDimmed) setHudDimmed(false);
        filmBar.setVisibility(View.GONE);
        exposureBar.setVisibility(View.GONE);
        overlayFullColour = false;
        playView = new OptimizedImageView(this);
        playView.setDisplayType(OptimizedImageView.DisplayType.DISPLAY_TYPE_CENTER_INNER);
        // just above the live view surface, below the info line
        root.addView(playView, 1, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        devView = new ImageView(this);
        devView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        devView.setBackgroundColor(0xFF000000);
        devView.setVisibility(View.GONE);
        root.addView(devView, 2, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        playInfo.setVisibility(View.VISIBLE);
        playbackWorker = new PlaybackWorker();
        playbackWorker.start();
        showPhoto();
    }

    /** Leaves playback; with reopen, takes the camera back and restores the film look. */
    private void closePlayback(boolean reopen) {
        if (!playback) return;
        playback = false;
        playGen++;
        if (playbackWorker != null) {
            playbackWorker.quit();
            try {
                playbackWorker.join(400);
            } catch (InterruptedException ignored) {
            }
            playbackWorker = null;
        }
        if (menuView != null) menuView.setVisibility(View.GONE);
        try {
            if (playView != null) playView.setOptimizedImage(null);
        } catch (Throwable t) {
            log("clear image failed: " + t);
        }
        releasePlayImage();
        repaintSoon();
        if (devView != null) {
            devView.setImageBitmap(null);
            root.removeView(devView);
            devView = null;
        }
        releaseDevBitmap();
        releaseDevImage();
        synchronized (devCopyCache) {
            devCopyCache.clear();
        }
        setOverlayColour(false);
        if (playView != null) {
            root.removeView(playView);
            try {
                playView.release();
            } catch (Throwable t) {
                log("release image view failed: " + t);
            }
            playView = null;
        }
        playInfo.setVisibility(View.GONE);
        surfaceView.setVisibility(View.VISIBLE);
        if (reopen && openCamera()) startShooting();
    }

    private void releaseDevImage() {
        if (devImage != null) {
            try {
                devImage.release();
            } catch (Throwable ignored) {
            }
            devImage = null;
        }
    }

    /** Full colour (8 bits per channel) or the camera's usual 4-bit overlay. */
    private void setOverlayColour(boolean full) {
        if (overlayFullColour == full) return;
        overlayFullColour = full;
        try {
            Gpelibrary.changeFrameBufferPixel(full ? Gpelibrary.GS_FRAMEBUFFER_TYPE.ABGR8888 : Gpelibrary.GS_FRAMEBUFFER_TYPE.RGBA4444);
        } catch (Throwable t) {
            log("overlay colour change failed: " + t);
        }
    }

    private void releaseDevBitmap() {
        if (devBitmap != null) {
            devBitmap.recycle();
            devBitmap = null;
        }
    }

    private void releasePlayImage() {
        if (playImage != null) {
            try {
                playImage.release();
            } catch (Throwable ignored) {
            }
            playImage = null;
        }
    }

    private boolean onPlaybackKey(int scan) {
        switch (scan) {
            case ScalarInput.ISV_KEY_RIGHT:
            case ScalarInput.ISV_DIAL_KURU_CLOCKWISE:
            case ScalarInput.ISV_DIAL_3_CLOCKWISE:
            case ScalarInput.ISV_DIAL_1_CLOCKWISE:
            case ScalarInput.ISV_DIAL_2_CLOCKWISE:
                stepPhoto(1);
                return true;
            case ScalarInput.ISV_KEY_LEFT:
            case ScalarInput.ISV_DIAL_KURU_COUNTERCW:
            case ScalarInput.ISV_DIAL_3_COUNTERCW:
            case ScalarInput.ISV_DIAL_1_COUNTERCW:
            case ScalarInput.ISV_DIAL_2_COUNTERCW:
                stepPhoto(-1);
                return true;
            case ScalarInput.ISV_KEY_PLAY:
            case ScalarInput.ISV_KEY_S1_1:
            case ScalarInput.ISV_KEY_S2:
                closePlayback(true);
                return true;
            default:
                return true;
        }
    }

    /** dir 1 = older photo, -1 = newer. Wraps around infinitely across the album. */
    private void stepPhoto(int dir) {
        int n = playFiles.size();
        if (n <= 1) return;
        playIndex = ((playIndex + dir) % n + n) % n;
        playExif = "";
        playHasDev = false;
        playDevShown = false;
        playName = "...";
        refreshPlayInfo();
        showPhoto();
    }

    private void showPhoto() {
        if (!playback || playFiles.isEmpty()) return;
        int gen = ++playGen;
        if (devView != null && devView.getVisibility() != View.GONE) {
            devView.setImageBitmap(null);
            releaseDevBitmap();
            devView.setVisibility(View.GONE);
        }
        if (playbackWorker == null) {
            playbackWorker = new PlaybackWorker();
            playbackWorker.start();
        }
        playbackWorker.request(playFiles.get(playIndex), gen, showDeveloped);
    }

    private void onPhotoDecoded(int gen, OptimizedImage img, String name, int orientation,
            String exif, boolean hasDev, boolean devShown, File devFallbackFile) {
        if (!playback || gen != playGen) {
            safeReleaseImage(img);
            return;
        }
        playName = name != null ? name : "";
        playOrientation = orientation;
        playExif = exif != null ? exif : "";
        playHasDev = hasDev;
        playDevShown = devShown;

        if (devFallbackFile != null && !devShown && showDeveloped) {
            if (img != null) {
                try {
                    playView.setOptimizedImage(img);
                } catch (Throwable ignored) {
                }
            }
            releasePlayImage();
            playImage = img;
            setOverlayColour(true);
            if (showDevCopy(devFallbackFile, orientation)) {
                playView.setVisibility(View.INVISIBLE);
                playDevShown = true;
            } else {
                playView.setVisibility(View.VISIBLE);
            }
        } else {
            if (devView != null) {
                devView.setImageBitmap(null);
                releaseDevBitmap();
                devView.setVisibility(View.GONE);
            }
            playView.setVisibility(View.VISIBLE);
            try {
                playView.setOptimizedImage(img);
            } catch (Throwable t) {
                log("setOptimizedImage failed: " + t);
            }
            releasePlayImage();
            playImage = img;
            setOverlayColour(false);
        }
        refreshPlayInfo();
        if (img == null && !playDevShown) playInfo.append("\n(could not show this file)");
    }

    private static void safeReleaseImage(OptimizedImage img) {
        if (img != null) {
            try {
                img.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String extractPhotoDigits(String name) {
        if (name == null) return "";
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '.') break;
            if (Character.isDigit(c)) digits.append(c);
        }
        return digits.length() > 6 ? digits.substring(digits.length() - 6) : digits.toString();
    }

    private static boolean existsFile(File f) {
        return f != null && f.exists() && !f.isDirectory();
    }

    private void cacheDevFile(File f) {
        if (!existsFile(f)) return;
        String upper = f.getName().toUpperCase();
        if (!upper.startsWith("D") || !upper.endsWith(".JPG") || upper.length() < 7) return;
        int slotIdx = "V23456789ABCDEFGHJKLMNPQRSTUWXYZ".indexOf(upper.charAt(1));
        if (slotIdx < 0) return;
        int dot = upper.lastIndexOf('.');
        String digits = upper.substring(2, dot);
        synchronized (devCopyCache) {
            File existing = devCopyCache.get(digits);
            if (existing != null) {
                int oldSlot = "V23456789ABCDEFGHJKLMNPQRSTUWXYZ".indexOf(existing.getName().toUpperCase().charAt(1));
                if (oldSlot > slotIdx) return;
            }
            devCopyCache.put(digits, f);
        }
    }

    private File lookupDevCopy(String photoName) {
        if (photoName == null || photoName.length() == 0) return null;
        String digits = extractPhotoDigits(photoName);
        if (digits.length() == 0) digits = "0";
        synchronized (devCopyCache) {
            return devCopyCache.get(digits);
        }
    }

    /**
     * Background hardware decoder for fast gallery browsing. Only the newest requested photo is decoded;
     * spinning a dial fast skips intermediate photos instead of blocking the UI thread.
     */
    private class PlaybackWorker extends Thread {
        private String wantData;
        private int wantGen;
        private boolean wantAllowDev;
        private boolean pending, quit;
        private boolean cachesReady;

        PlaybackWorker() {
            super("playback-decode");
        }

        synchronized void request(String data, int gen, boolean allowDev) {
            wantData = data;
            wantGen = gen;
            wantAllowDev = allowDev;
            pending = true;
            notifyAll();
        }

        synchronized void quit() {
            quit = true;
            notifyAll();
        }

        private synchronized boolean superseded() {
            return pending || quit;
        }

        private void ensureCaches() {
            if (cachesReady) return;
            cachesReady = true;
            File card = Environment.getExternalStorageDirectory();
            File devDir = new File(new File(card, "ALPHASIM"), "DEV");
            File[] devFiles = devDir.listFiles();
            synchronized (devCopyCache) {
                devCopyCache.clear();
            }
            if (devFiles != null) {
                for (File f : devFiles) cacheDevFile(f);
            }
            shotFilms = readShotLog();
        }

        @Override
        public void run() {
            ensureCaches();
            while (true) {
                final String data;
                final int gen;
                final boolean allowDev;
                synchronized (this) {
                    while (!pending && !quit) {
                        try {
                            wait();
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    if (quit) return;
                    pending = false;
                    data = wantData;
                    gen = wantGen;
                    allowDev = wantAllowDev;
                }
                OptimizedImage img = null;
                OptimizedImage devImg = null;
                try {
                    OptimizedImageFactory.Options o = new OptimizedImageFactory.Options();
                    o.imageType = OptimizedImageFactory.Options.SCN;
                    o.colorType = OptimizedImageFactory.Options.SRGB;
                    o.bBasicInfo = true;
                    o.bCamInfo = true;
                    img = OptimizedImageFactory.decodeImage(data, o);
                    if (img == null && !superseded()) {
                        o.imageType = OptimizedImageFactory.Options.MAIN;
                        img = OptimizedImageFactory.decodeImage(data, o);
                    }
                    if (superseded()) {
                        safeReleaseImage(img);
                        continue;
                    }
                    String info = "";
                    int orientation = 1;
                    String name = null;
                    AvindexContentInfo ci = o.outContentInfo;
                    if (ci != null) {
                        double t = ci.getAttributeDouble(AvindexContentInfo.TAG_EXPOSURE_TIME, 0);
                        int exifIso = ci.getAttributeInt(AvindexContentInfo.TAG_ISO, 0);
                        if (t > 0) info += (t < 1 ? "1/" + Math.round(1 / t) : String.format("%.1f\"", t)) + "   ";
                        if (exifIso > 0) info += "ISO " + exifIso + "   ";
                        orientation = ci.getAttributeInt(AvindexContentInfo.TAG_ORIENTATION, 1);
                        name = ci.getAttribute(AvindexContentInfo.TAG_DCF_TBL_FILE_NAME);
                    }
                    if (name == null || name.length() == 0) {
                        try {
                            AvindexContentInfo full = AvindexStore.Images.Media.getImageInfo(data);
                            if (full != null) name = full.getAttribute(AvindexContentInfo.TAG_DCF_TBL_FILE_NAME);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (name == null || name.length() == 0) name = new File(data).getName();

                    File dev = lookupDevCopy(name);
                    final boolean hasDev = dev != null;
                    boolean devShown = false;
                    File fallbackFile = null;
                    if (hasDev && allowDev && !superseded()) {
                        try {
                            OptimizedImageFactory.Options doOpts = new OptimizedImageFactory.Options();
                            doOpts.imageType = OptimizedImageFactory.Options.SCN;
                            doOpts.colorType = OptimizedImageFactory.Options.SRGB;
                            devImg = OptimizedImageFactory.decodeImage(dev.getAbsolutePath(), doOpts);
                            if (devImg == null && !superseded()) {
                                doOpts.imageType = OptimizedImageFactory.Options.MAIN;
                                devImg = OptimizedImageFactory.decodeImage(dev.getAbsolutePath(), doOpts);
                            }
                        } catch (Throwable ignored) {
                            devImg = null;
                        }
                        if (devImg != null) {
                            safeReleaseImage(img);
                            img = devImg;
                            devImg = null;
                            devShown = true;
                        } else {
                            fallbackFile = dev;
                        }
                    }
                    if (superseded()) {
                        safeReleaseImage(img);
                        continue;
                    }
                    final OptimizedImage finalImg = img;
                    final String finalName = name;
                    final int finalOrient = orientation;
                    final String finalInfo = info;
                    final boolean finalDevShown = devShown;
                    final File finalFallback = fallbackFile;
                    img = null;
                    runOnUiThread(new Runnable() {
                        public void run() {
                            onPhotoDecoded(gen, finalImg, finalName, finalOrient, finalInfo, hasDev, finalDevShown, finalFallback);
                        }
                    });
                } catch (Throwable t) {
                    safeReleaseImage(img);
                    safeReleaseImage(devImg);
                    log("playback decode failed: " + t);
                }
            }
        }
    }

    /** The two lines under the photo: what is on screen, and what the buttons do. */
    private void refreshPlayInfo() {
        if (!playback) return;
        String head = !playHasDev ? "" : playDevShown ? "COPY" : "ORIGINAL";
        String filmUsed = shotFilms.get(playName.toUpperCase());
        StringBuilder sb = new StringBuilder();
        if (head.length() > 0) sb.append(head).append("   ");
        sb.append(playName).append("   ");
        if (filmUsed != null) sb.append("shot on ").append(filmUsed).append("   ");
        sb.append(playExif).append(playIndex + 1).append('/').append(playFiles.size());
        if (developing > 0) sb.append("   saving ").append(developing).append("...");
        sb.append('\n').append("< > / Wheel: browse (loop)   Play / MENU: back");
        playInfo.setText(sb.toString());
    }

    /** Decodes the developed copy at screen size and shows it over the original. */
    private boolean showDevCopy(File dev, int orientation) {
        devView.setImageBitmap(null);
        releaseDevBitmap();
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(dev.getPath(), o);
            o.inJustDecodeBounds = false;
            o.inSampleSize = 1;
            while (o.outWidth / (o.inSampleSize * 2) >= 800) o.inSampleSize *= 2;
            Bitmap b = BitmapFactory.decodeFile(dev.getPath(), o);
            if (b == null) {
                devView.setVisibility(View.GONE);
                return false;
            }
            int deg = orientation == 6 ? 90 : orientation == 3 ? 180 : orientation == 8 ? 270 : 0;
            if (deg != 0) {
                Matrix m = new Matrix();
                m.postRotate(deg);
                Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
                if (r != b) b.recycle();
                b = r;
            }
            devBitmap = b;
            devView.setImageBitmap(b);
            devView.setVisibility(View.VISIBLE);
            return true;
        } catch (Throwable t) {
            log("showDevCopy failed: " + t);
            devView.setVisibility(View.GONE);
            return false;
        }
    }

    /** Photo file name -> film it was shot with, from ALPHASIM/SHOTS.TXT. */
    private static Map<String, String> readShotLog() {
        Map<String, String> map = new HashMap<String, String>();
        File f = new File(new File(Environment.getExternalStorageDirectory(), "ALPHASIM"), "SHOTS.TXT");
        if (!existsFile(f)) return map;
        try {
            BufferedReader br = new BufferedReader(new FileReader(f));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    String[] parts = line.split("\t");
                    if (parts.length >= 2) map.put(parts[0].toUpperCase(), parts[1]);
                }
            } finally {
                br.close();
            }
        } catch (IOException ignored) {
        }
        return map;
    }

    // ---------------- preview ----------------

    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (camera != null) startPreview();
    }

    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
    }

    private void startPreview() {
        try {
            camera.getNormalCamera().setPreviewDisplay(surfaceHolder);
            camera.getNormalCamera().startPreview();
            if (liveView != null) liveView.setCamera(camera);
        } catch (Throwable t) {
            log("preview failed: " + t);
        }
    }

    // ---------------- keys ----------------

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int scan = event.getScanCode();
        if (playback) return onPlaybackKey(scan);
        if (camera == null) {
            resetIdleTimer();
            return super.onKeyDown(keyCode, event);
        }
        if (scan == ScalarInput.ISV_KEY_S1_1) {
            // Fire AF immediately for full native A7II speed; never re-trigger if focus is already locked green.
            if (event.getRepeatCount() > 0 || s1Held) return true;
            s1Held = true;
            handler.removeCallbacks(cancelAfRunnable);
            pendingCancelAf = false;
            if (!isManualFocus() && !afLocked && !takingPicture && !manualFocusHold) {
                try {
                    camera.getNormalCamera().autoFocus(null);
                } catch (Throwable t) {
                    log("autoFocus failed: " + t);
                }
            }
            if (qrOpen) closeQrPopup();
            if (isConfirmActive()) clearPendingConfirm();
            if (menuOpen) closeMenu();
            if (hudDimmed) handler.post(wakeHudRunnable);
            else resetIdleTimerQuiet();
            return true;
        }
        if (scan == ScalarInput.ISV_KEY_S2) {
            if (event.getRepeatCount() > 0 || (shutterHeld && isBurstDrive())) return true;
            if (recording || writingVideo) {
                showMessage(recording ? "Stop recording first (MOVIE)" : "Wait for video to finish saving");
                return true;
            }
            if (movieMode) {
                switchMode(false);
                showMessage("Photo mode");
                return true;
            }
            shutterHeld = true;
            if (qrOpen) closeQrPopup();
            if (isConfirmActive()) clearPendingConfirm();
            shoot();
            if (menuOpen) closeMenu();
            if (hudDimmed) handler.post(wakeHudRunnable);
            else resetIdleTimerQuiet();
            return true;
        }
        resetIdleTimer();
        if (isToggleKey(scan)) {
            // holding a button a moment too long repeats it, which closed and reopened the menu
            long now = event.getEventTime();
            if (event.getRepeatCount() > 0 || (scan == lastToggleKey && now - lastToggleTime < TOGGLE_GAP_MS)) return true;
            lastToggleKey = scan;
            lastToggleTime = now;
        }
        if (scan == ScalarInput.ISV_KEY_MODE_DIAL || (scan >= 534 && scan <= 551)) {
            applyModeDial();
            return true;
        }
        if (qrOpen) {
            switch (scan) {
                case ScalarInput.ISV_KEY_LEFT:
                case ScalarInput.ISV_DIAL_1_COUNTERCW:
                case ScalarInput.ISV_DIAL_2_COUNTERCW:
                case ScalarInput.ISV_DIAL_3_COUNTERCW:
                case ScalarInput.ISV_DIAL_KURU_COUNTERCW: {
                    int minP = hasWifiQr() ? 0 : 1;
                    qrPage--;
                    if (qrPage < minP) qrPage = 2;
                    refreshQrPopup();
                    return true;
                }
                case ScalarInput.ISV_KEY_RIGHT:
                case ScalarInput.ISV_DIAL_1_CLOCKWISE:
                case ScalarInput.ISV_DIAL_2_CLOCKWISE:
                case ScalarInput.ISV_DIAL_3_CLOCKWISE:
                case ScalarInput.ISV_DIAL_KURU_CLOCKWISE: {
                    int minP = hasWifiQr() ? 0 : 1;
                    qrPage++;
                    if (qrPage > 2) qrPage = minP;
                    refreshQrPopup();
                    return true;
                }
                case ScalarInput.ISV_KEY_ENTER:
                case ScalarInput.ISV_KEY_FN:
                case ScalarInput.ISV_KEY_DELETE:
                case ScalarInput.ISV_KEY_SK2:
                    closeQrPopup();
                    return true;
                default:
                    return true;
            }
        }
        if (isConfirmActive()) {
            switch (scan) {
                case ScalarInput.ISV_KEY_LEFT:
                case ScalarInput.ISV_DIAL_1_COUNTERCW:
                case ScalarInput.ISV_DIAL_2_COUNTERCW:
                case ScalarInput.ISV_DIAL_KURU_COUNTERCW:
                case ScalarInput.ISV_DIAL_3_COUNTERCW:
                    confirmChoiceYes = false;
                    refreshConfirmDialog();
                    return true;
                case ScalarInput.ISV_KEY_RIGHT:
                case ScalarInput.ISV_DIAL_1_CLOCKWISE:
                case ScalarInput.ISV_DIAL_2_CLOCKWISE:
                case ScalarInput.ISV_DIAL_KURU_CLOCKWISE:
                case ScalarInput.ISV_DIAL_3_CLOCKWISE:
                    confirmChoiceYes = true;
                    refreshConfirmDialog();
                    return true;
                case ScalarInput.ISV_KEY_ENTER:
                    if (confirmChoiceYes) executePendingConfirm();
                    else cancelConfirm(true);
                    return true;
                case ScalarInput.ISV_KEY_FN:
                case ScalarInput.ISV_KEY_DELETE:
                case ScalarInput.ISV_KEY_SK2:
                    cancelConfirm(true);
                    return true;
                default:
                    return true;
            }
        }
        switch (scan) {
            case ScalarInput.ISV_KEY_S1_2:
                return true;
            case ScalarInput.ISV_KEY_STASTOP:
            case ScalarInput.ISV_KEY_2ND_STASTOP:
                toggleRecording();
                return true;
            case ScalarInput.ISV_DIAL_1_CLOCKWISE:
            case ScalarInput.ISV_DIAL_1_COUNTERCW: {
                int dir = scan == ScalarInput.ISV_DIAL_1_CLOCKWISE ? 1 : -1;
                if (menuOpen) menuSwitchTab(dir);
                else stepShutter(dir);
                return true;
            }
            case ScalarInput.ISV_DIAL_2_CLOCKWISE:
            case ScalarInput.ISV_DIAL_2_COUNTERCW: {
                int dir = scan == ScalarInput.ISV_DIAL_2_CLOCKWISE ? 1 : -1;
                if (menuOpen) menuSwitchTab(dir);
                else if (favOnly && activeFavouriteCount() > 0) stepFavouriteFilm(dir);
                else stepAperture(dir);
                return true;
            }
            case ScalarInput.ISV_DIAL_KURU_CLOCKWISE:
            case ScalarInput.ISV_DIAL_KURU_COUNTERCW:
            case ScalarInput.ISV_DIAL_3_CLOCKWISE:
            case ScalarInput.ISV_DIAL_3_COUNTERCW: {
                int dir = (scan == ScalarInput.ISV_DIAL_KURU_CLOCKWISE || scan == ScalarInput.ISV_DIAL_3_CLOCKWISE) ? 1 : -1;
                if (menuOpen) {
                    if (menuTabRow < 0) menuSwitchTab(dir);
                    else menuChange(dir);
                } else {
                    stepIso(dir);
                }
                return true;
            }
            case EV_DIAL:
                applyEvDial();
                return true;
            case ScalarInput.ISV_KEY_UP:
            case ScalarInput.ISV_KEY_DOWN: {
                int dir = scan == ScalarInput.ISV_KEY_DOWN ? 1 : -1;
                if (menuOpen) menuMove(dir);
                else if (isFlexSpotActive()) moveFocusSpot(0, dir * SPOT_STEP);
                return true;
            }
            case ScalarInput.ISV_KEY_LEFT:
            case ScalarInput.ISV_KEY_RIGHT: {
                int dir = scan == ScalarInput.ISV_KEY_RIGHT ? 1 : -1;
                if (menuOpen) {
                    if (menuTabRow < 0) menuSwitchTab(dir);
                    else menuChange(dir);
                } else if (isFlexSpotActive()) {
                    moveFocusSpot(dir * SPOT_STEP, 0);
                }
                return true;
            }
            case ScalarInput.ISV_KEY_ENTER:
                if (menuOpen) {
                    commitPendingMenuFilm();
                    commitPendingLutPick();
                    if (menuTabRow < 0) {
                        menuTabRow = 0;
                        syncMenuRow();
                        if (menuRow == ROW_LUT_IMPORT) scheduleSdPreview();
                        refreshMenu();
                    } else if (menuRow == ROW_LUT_PICK) {
                        FilmLibrary.Film target = currentManagedCustomLut();
                        if (target == null) {
                            showMessage("No saved LUTs. Run Add from SD first");
                        } else {
                            selectFilm(target);
                            syncMenuCursorToFilm();
                            closeMenu();
                        }
                    } else if (menuRow == ROW_LUT_IMPORT) {
                        requestImportSdConfirm();
                    } else if (menuRow == ROW_LUT_DELETE) {
                        FilmLibrary.Film delTarget = currentManagedCustomLut();
                        if (delTarget == null) showMessage("No saved LUTs to delete");
                        else requestDeleteFilmConfirm(delTarget);
                    } else if (menuRow == ROW_BRAND_DELETE) {
                        if (library.byBrand(CustomLuts.BRAND).isEmpty()) showMessage("No saved LUTs to delete");
                        else requestDeleteBrandConfirm(CustomLuts.BRAND);
                    } else if (menuRow == ROW_BUILTIN_RESTORE) {
                        requestRestoreBuiltinConfirm();
                    } else if (menuRow == ROW_FRAME_IMPORT) {
                        requestImportSdFrameConfirm();
                    } else if (menuRow == ROW_FRAME_DELETE) {
                        requestDeleteFrameConfirm();
                    } else if (menuRow == ROW_SRV_TOGGLE) {
                        requestServerModeConfirm(serverMode == CameraWifiHelper.MODE_OFF
                                ? serverPreferredMode : CameraWifiHelper.MODE_OFF);
                    } else if (menuRow == ROW_SRV_MODE || menuRow == ROW_SRV_SYNC || menuRow == ROW_SRV_BATT_GUARD) {
                        menuChange(1);
                    } else if (menuRow == ROW_SRV_QR) {
                        openQrPopup();
                    } else {
                        closeMenu();
                    }
                } else if (trackingEnabled && !isManualFocus()) {
                    toggleTrackingLock();
                } else if (isFlexSpotActive()) {
                    centerFocusSpot();
                }
                return true;
            case ScalarInput.ISV_KEY_FN:
                if (menuOpen) closeMenu();
                else openMenu(menuRow);
                return true;
            case ScalarInput.ISV_KEY_CUSTOM1:
                toggleBypass();
                return true;
            case ScalarInput.ISV_KEY_CUSTOM2:
                toggleFavourite();
                return true;
            case ScalarInput.ISV_KEY_CUSTOM3:
                toggleManualFocusHold();
                return true;
            case ScalarInput.ISV_KEY_DELETE:
            case ScalarInput.ISV_KEY_SK2:
                if (menuOpen) {
                    commitPendingMenuFilm();
                    commitPendingLutPick();
                    if (menuRow == ROW_FILM) {
                        List<String> brands = menuBrands();
                        String b = brands.get(Math.max(0, Math.min(menuBrand, brands.size() - 1)));
                        List<FilmLibrary.Film> list = menuFilms(b);
                        FilmLibrary.Film target = list.isEmpty() ? film : list.get(Math.max(0, Math.min(menuFilm, list.size() - 1)));
                        requestDeleteFilmConfirm(target);
                    } else if (menuRow == ROW_LUT_PICK || menuRow == ROW_LUT_DELETE) {
                        FilmLibrary.Film delTarget = currentManagedCustomLut();
                        if (delTarget == null) showMessage("No saved LUTs to delete");
                        else requestDeleteFilmConfirm(delTarget);
                    } else if (menuRow == ROW_BRAND) {
                        List<String> brands = menuBrands();
                        String b = brands.get(Math.max(0, Math.min(menuBrand, brands.size() - 1)));
                        requestDeleteBrandConfirm(b);
                    } else if (menuRow == ROW_BRAND_DELETE) {
                        if (library.byBrand(CustomLuts.BRAND).isEmpty()) showMessage("No saved LUTs to delete");
                        else requestDeleteBrandConfirm(CustomLuts.BRAND);
                    } else if (menuRow == ROW_FRAME_PICK || menuRow == ROW_FRAME_DELETE) {
                        requestDeleteFrameConfirm();
                    } else {
                        showMessage("Highlight Brand, Film, Saved LUT, or Saved Frame then press DELETE (C4)");
                    }
                } else {
                    toggleBypass();
                }
                return true;
            case ScalarInput.ISV_KEY_AEL_AFMF: // scan 638
            case ScalarInput.ISV_KEY_AEL:
            case ScalarInput.ISV_KEY_AFMF:
            case ScalarInput.ISV_KEY_DISP:
                toggleCleanHud();
                return true;
            case ScalarInput.ISV_KEY_PLAY:
                if (recording || writingVideo) showMessage("Stop recording first");
                else openPlayback();
                return true;
            case ScalarInput.ISV_KEY_MENU:
            case ScalarInput.ISV_KEY_SK1:
                return true;
        }
        return true;
    }

    private static boolean isToggleKey(int scan) {
        switch (scan) {
            case ScalarInput.ISV_KEY_FN:
            case ScalarInput.ISV_KEY_ENTER:
            case ScalarInput.ISV_KEY_PLAY:
            case ScalarInput.ISV_KEY_STASTOP:
            case ScalarInput.ISV_KEY_2ND_STASTOP:
            case ScalarInput.ISV_KEY_CUSTOM1:
            case ScalarInput.ISV_KEY_CUSTOM2:
            case ScalarInput.ISV_KEY_CUSTOM3:
            case ScalarInput.ISV_KEY_DELETE:
            case ScalarInput.ISV_KEY_SK2:
            case ScalarInput.ISV_KEY_AEL_AFMF:
            case ScalarInput.ISV_KEY_AEL:
            case ScalarInput.ISV_KEY_AFMF:
            case ScalarInput.ISV_KEY_DISP:
                return true;
        }
        return false;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        int scan = event.getScanCode();
        switch (scan) {
            case ScalarInput.ISV_KEY_S1_1:
                s1Held = false;
                if (takingPicture) {
                    pendingCancelAf = true;
                } else {
                    handler.removeCallbacks(cancelAfRunnable);
                    handler.postDelayed(cancelAfRunnable, 80L);
                }
                return true;
            case ScalarInput.ISV_KEY_S2:
                shutterHeld = false;
                if (camera != null && isBurstDrive() && takingPicture) {
                    try {
                        camera.cancelTakePicture();
                    } catch (Throwable t) {
                        log("cancelTakePicture on up failed: " + t);
                    }
                    if (!manualFocusHold) stopFocusHoldSafe();
                    takingPicture = false;
                    if (pendingCancelAf || !s1Held) {
                        handler.removeCallbacks(cancelAfRunnable);
                        handler.post(cancelAfRunnable);
                    }
                }
                return true;
            case ScalarInput.ISV_KEY_MENU:
            case ScalarInput.ISV_KEY_SK1:
                if (qrOpen) closeQrPopup();
                else if (isConfirmActive()) cancelConfirm(true);
                else if (playback) closePlayback(true);
                else if (menuOpen) closeMenu();
                else exitApp();
                return true;
        }
        return true;
    }

    private void exitApp() {
        if (recording || writingVideo) {
            showMessage(recording ? "Stop recording first (MOVIE)" : "Wait for the video to finish saving");
            return;
        }
        if (takingPicture) {
            showMessage("Wait for the photo to finish saving");
            return;
        }
        if (developer.pending() > 0 && System.currentTimeMillis() > exitConfirmUntil) {
            exitConfirmUntil = System.currentTimeMillis() + 3000;
            showMessage("Still developing a copy. Press MENU again to stop it and exit");
            return;
        }
        developer.cancel();
        try {
            new DAConnectionManager(this).finish();
        } catch (Throwable t) {
            log("DAConnectionManager.finish failed: " + t);
        }
        finish();
    }

    private void notifyAppInfo() {
        Intent intent = new Intent("com.android.server.DAConnectionManagerService.AppInfoReceive");
        intent.putExtra("package_name", getComponentName().getPackageName());
        intent.putExtra("class_name", getComponentName().getClassName());
        sendBroadcast(intent);
    }

    // ---------------- display ----------------

    private void refreshAll() {
        lastFilmKey = null;
        lastModeKey = null;
        lastExpScene = null;
        lastCamModesKey = null;
        lastBattPct = -1;
        refreshFilmBar();
        refreshCameraModes();
        refreshExposureBar();
        refreshBattery();
        refreshServerBadge();
        refreshMenu();
    }

    private Typeface loadFont(String assetPath, Typeface fallback) {
        try {
            return Typeface.createFromAsset(getAssets(), assetPath);
        } catch (Throwable t) {
            return fallback;
        }
    }

    private void initHudFonts() {
        tfSemiBold = loadFont("fonts/Inter-SemiBold.ttf", Typeface.DEFAULT_BOLD);
        tfBold = loadFont("fonts/Inter-Bold.ttf", Typeface.DEFAULT_BOLD);
        tfExtraBold = loadFont("fonts/Inter-ExtraBold.ttf", Typeface.DEFAULT_BOLD);

        setFont(filmBrand, tfExtraBold);
        setFont(modeBadge, tfExtraBold);
        setFont(exposureBar, tfExtraBold);
        setFont(isoBadge, tfExtraBold);

        setFont(filmBar, tfBold);
        setFont(filmStrength, tfBold);
        setFont(batteryBar, tfBold);
        setFont(serverBadge, tfExtraBold);
        setFont(wbBadge, tfBold);
        setFont(driveBadge, tfBold);
        setFont(focusModeBadge, tfBold);
        setFont(focusAreaBadge, tfBold);
        setFont(meteringBadge, tfBold);
        setFont(message, tfBold);
        setFont(playInfo, tfBold);
        setFont(keyInfo, tfBold);
        setFont(confirmTitle, tfExtraBold);
        setFont(confirmBody, tfBold);
        setFont(confirmNoBtn, tfExtraBold);
        setFont(confirmYesBtn, tfExtraBold);
        setFont(qrTitle, tfExtraBold);
        setFont(qrText, tfBold);

        // Inter lacks ★/☆/◆/♥ glyphs, so keep symbol views on system bold font.
        setFont(filmAcc, Typeface.DEFAULT_BOLD);
        setFont(filmFav, Typeface.DEFAULT_BOLD);
    }

    private static void setFont(TextView tv, Typeface tf) {
        if (tv != null && tf != null) tv.setTypeface(tf);
    }

    private void applyDisplayScaleIfNeeded() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        if (dm == null || dm.widthPixels <= 0 || dm.heightPixels <= 0) return;
        displaySpec = dm.widthPixels + "x" + dm.heightPixels + " (d=" + dm.density + ")";
        float s = Math.min(dm.widthPixels / 640f, dm.heightPixels / 480f);
        uiScale = s;
        if (Math.abs(s - 1f) <= 0.03f) return;
        scaleViewTree(topHudBar, s);
        scaleViewTree(camModeRail, s);
        scaleViewTree(bottomHudBar, s);
        if (menuView != null) {
            menuView.setScale(s);
            ViewGroup.LayoutParams mlp = menuView.getLayoutParams();
            if (mlp != null) {
                mlp.height = menuView.desiredHeightPx();
                if (mlp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mm = (ViewGroup.MarginLayoutParams) mlp;
                    mm.leftMargin = Math.round(mm.leftMargin * s);
                    mm.rightMargin = Math.round(mm.rightMargin * s);
                    mm.bottomMargin = Math.round(mm.bottomMargin * s);
                }
                menuView.setLayoutParams(mlp);
            }
        }
        scaleViewTree(message, s);
        scaleViewTree(playInfo, s);
        scaleViewTree(keyInfo, s);
        scaleViewTree(confirmOverlay, s);
        scaleViewTree(qrOverlay, s);
    }

    private static void scaleViewTree(View v, float s) {
        if (v == null) return;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null) {
            if (lp.width > 0) lp.width = Math.max(1, Math.round(lp.width * s));
            if (lp.height > 0) lp.height = Math.max(1, Math.round(lp.height * s));
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                mlp.leftMargin = Math.round(mlp.leftMargin * s);
                mlp.topMargin = Math.round(mlp.topMargin * s);
                mlp.rightMargin = Math.round(mlp.rightMargin * s);
                mlp.bottomMargin = Math.round(mlp.bottomMargin * s);
            }
            v.setLayoutParams(lp);
        }
        v.setPadding(
                Math.round(v.getPaddingLeft() * s),
                Math.round(v.getPaddingTop() * s),
                Math.round(v.getPaddingRight() * s),
                Math.round(v.getPaddingBottom() * s)
        );
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, tv.getTextSize() * s);
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                scaleViewTree(vg.getChildAt(i), s);
            }
        }
    }

    private final Runnable dimHudRunnable = new Runnable() {
        public void run() {
            if (!pausing && !playback && !menuOpen && !cleanHud) {
                setHudDimmed(true);
            }
        }
    };

    private final Runnable wakeHudRunnable = new Runnable() {
        public void run() {
            resetIdleTimer();
        }
    };

    private void resetIdleTimerQuiet() {
        handler.removeCallbacks(dimHudRunnable);
        if (!pausing && !playback && !menuOpen && !cleanHud) {
            handler.postDelayed(dimHudRunnable, AUTO_DIM_MS);
        }
    }

    private void resetIdleTimer() {
        handler.removeCallbacks(dimHudRunnable);
        if (hudDimmed) setHudDimmed(false);
        if (!pausing && !playback && !menuOpen && !cleanHud) {
            handler.postDelayed(dimHudRunnable, AUTO_DIM_MS);
        }
    }

    private int dimColor(int argb) {
        if (!hudDimmed) return argb;
        int a = argb >>> 24;
        int dimmedA = Math.max(0x38, (a * 100) / 255);
        return (dimmedA << 24) | (argb & 0x00FFFFFF);
    }

    private static void setBgAlpha(View v, int alpha) {
        if (v == null) return;
        Drawable bg = v.getBackground();
        if (bg != null) {
            bg.mutate().setAlpha(alpha);
            v.invalidate();
        }
    }

    private void setHudDimmed(boolean dim) {
        if (hudDimmed == dim) return;
        hudDimmed = dim;
        int bgAlpha = dim ? 95 : 255;
        setBgAlpha(filmPill, bgAlpha);
        setBgAlpha(filmStrength, bgAlpha);
        setBgAlpha(batteryWrap, bgAlpha);
        setBgAlpha(driveBadge, bgAlpha);
        setBgAlpha(focusModePill, bgAlpha);
        setBgAlpha(focusAreaBadge, bgAlpha);
        setBgAlpha(meteringBadge, bgAlpha);
        setBgAlpha(bottomHudBar, bgAlpha);
        setBgAlpha(modeBadge, bgAlpha);
        if (framingGuide != null) framingGuide.setDimmed(dim);
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = dim ? 0.25f : -1.0f;
            getWindow().setAttributes(lp);
        } catch (Throwable ignored) {
        }
        lastFilmKey = null;
        lastCamModesKey = null;
        refreshFilmBar();
        refreshCameraModes();
        refreshExposureBar();
        updateBatteryViews();
        repaintSoon();
    }

    private static String shortBrand(String b) {
        if (CustomLuts.BRAND.equals(b)) return "CUSTOM";
        if ("Fujifilm".equals(b)) return "FUJI";
        if ("Spektrafilm".equals(b)) return "SPEKTRA";
        if ("More film".equals(b)) return "FILM";
        return b.toUpperCase();
    }

    private static String shortWbLabel(String mode, int k) {
        if ("warm-fluorescent".equals(mode)) return "Fl.Warm";
        if ("fluorescent-coolwhite".equals(mode)) return "Fl.Cool";
        if ("fluorescent-daywhite".equals(mode)) return "Fl.DayW";
        if ("fluorescent-daylight".equals(mode)) return "Fl.Day";
        return wbLabel(mode, k);
    }

    private void refreshFilmBar() {
        boolean showTop = !playback && !cleanHud;
        int vis = showTop ? View.VISIBLE : View.GONE;
        if (topHudBar != null && topHudBar.getVisibility() != vis) topHudBar.setVisibility(vis);
        if (filmPill != null && filmPill.getVisibility() != vis) filmPill.setVisibility(vis);
        if (filmBar.getVisibility() != vis) filmBar.setVisibility(vis);
        if (!showTop) return;

        String prefix = null;
        int prefixColor = 0xFFFFCF6E;
        if (recording) {
            int sec = recTime > 100000 ? recTime / 1000 : Math.max(0, recTime);
            prefix = "\u25cf REC " + (sec / 60) + ":" + String.format("%02d", sec % 60);
            prefixColor = 0xFFFF5555;
        } else if (writingVideo) {
            prefix = "SAVING";
        } else if (movieMode) {
            prefix = "VIDEO";
        } else if (developing > 0) {
            prefix = "DEV " + developing;
            prefixColor = 0xFF77DDFF;
        }

        boolean fav = isFavourite(film);
        String key = (prefix != null ? prefix : "") + "|" + (sdPreviewName != null ? sdPreviewName : "") + "|"
                + (film == null ? "NONE" : film.file) + "|" + strength + "|" + bypassLook + "|" + fav + "|" + hudDimmed;
        if (key.equals(lastFilmKey)) return;
        lastFilmKey = key;

        if (filmBrand != null) {
            if (prefix != null) {
                filmBrand.setVisibility(View.VISIBLE);
                filmBrand.setTypeface(recording ? Typeface.DEFAULT_BOLD : tfExtraBold);
                filmBrand.setTextColor(dimColor(prefixColor));
                filmBrand.setText(prefix);
            } else if (sdPreviewName != null) {
                filmBrand.setVisibility(View.VISIBLE);
                filmBrand.setTypeface(tfExtraBold);
                filmBrand.setTextColor(dimColor(0xFF77DDFF));
                filmBrand.setText("SD PREVIEW");
            } else if (film != null) {
                filmBrand.setVisibility(View.VISIBLE);
                filmBrand.setTypeface(tfExtraBold);
                filmBrand.setTextColor(dimColor(0xFFFFCF6E));
                filmBrand.setText(shortBrand(film.brand));
            } else {
                filmBrand.setVisibility(View.GONE);
            }
        }

        filmBar.setTextColor(dimColor(0xFFFFFFFF));
        if (filmAcc != null) filmAcc.setTextColor(dimColor(0xFFF2C46B));
        if (filmFav != null) filmFav.setTextColor(dimColor(0xFFFF6B81));

        if (sdPreviewName != null) {
            filmBar.setText(sdPreviewName);
            if (filmAcc != null) filmAcc.setVisibility(View.GONE);
            if (filmStrength != null) {
                if (bypassLook) {
                    filmStrength.setText("ORIG");
                    filmStrength.setTextColor(dimColor(0xFFFFB04D));
                } else {
                    filmStrength.setText(strength + "%");
                    filmStrength.setTextColor(dimColor(0xFFE6EBF2));
                }
            }
            if (filmFav != null) filmFav.setVisibility(View.GONE);
        } else if (film == null) {
            filmBar.setText("No film");
            if (filmAcc != null) filmAcc.setVisibility(View.GONE);
            if (filmStrength != null) {
                filmStrength.setText("Fn: menu");
                filmStrength.setTextColor(dimColor(0xFFE6EBF2));
            }
            if (filmFav != null) filmFav.setVisibility(View.GONE);
        } else {
            filmBar.setText(film.name);
            if (filmAcc != null) {
                filmAcc.setVisibility(View.VISIBLE);
                filmAcc.setText(stars(film));
            }
            if (filmStrength != null) {
                if (bypassLook) {
                    filmStrength.setText("ORIG");
                    filmStrength.setTextColor(dimColor(0xFFFFB04D));
                } else {
                    filmStrength.setText(strength + "%");
                    filmStrength.setTextColor(dimColor(0xFFF3F5F8));
                }
            }
            if (filmFav != null) {
                filmFav.setVisibility(fav ? View.VISIBLE : View.GONE);
            }
        }
    }

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            readBatteryIntent(intent);
            updateBatteryViews();
        }
    };

    private void registerBatteryReceiver() {
        if (batteryRegistered) return;
        try {
            Intent sticky = registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            batteryRegistered = true;
            readBatteryIntent(sticky);
        } catch (Throwable t) {
            batteryRegistered = false;
        }
    }

    private void unregisterBatteryReceiver() {
        if (!batteryRegistered) return;
        try {
            unregisterReceiver(batteryReceiver);
        } catch (Throwable ignored) {
        }
        batteryRegistered = false;
    }

    private void readBatteryIntent(Intent bat) {
        if (bat == null) return;
        int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level >= 0 && scale > 0) {
            batteryPct = Math.max(0, Math.min(100, (level * 100) / scale));
            if (fileServer != null) fileServer.setBatteryPct(batteryPct);
            if (serverMode != CameraWifiHelper.MODE_OFF) refreshServerBadge();
        }
    }

    private void refreshBattery() {
        if (batteryPct < 0) {
            try {
                readBatteryIntent(registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED)));
            } catch (Throwable ignored) {
            }
        }
        updateBatteryViews();
    }

    private void updateBatteryViews() {
        if (batteryWrap == null || batteryBar == null) return;
        boolean vis = !playback && !cleanHud && batteryPct >= 0;
        int targetVis = vis ? View.VISIBLE : View.GONE;
        if (batteryWrap.getVisibility() != targetVis) batteryWrap.setVisibility(targetVis);
        if (!vis) {
            lastBattVis = false;
            return;
        }
        if (lastBattVis && batteryPct == lastBattPct && hudDimmed == lastBattDim) return;
        lastBattVis = true;
        lastBattPct = batteryPct;
        lastBattDim = hudDimmed;
        batteryBar.setText(batteryPct + "%");
        int fillColor = batteryPct < 20 ? 0xFFFF5555 : batteryPct < 40 ? 0xFFF2C46B : 0xFF6EE7B7;
        batteryBar.setTextColor(dimColor(0xFFFFFFFF));
        if (batteryFill != null) {
            batteryFill.setBackgroundColor(dimColor(fillColor));
            ViewGroup.LayoutParams lp = batteryFill.getLayoutParams();
            int maxW = Math.max(2, Math.round(14f * uiScale));
            int w = Math.max(1, Math.round(maxW * batteryPct / 100f));
            if (lp != null && lp.width != w) {
                lp.width = w;
                batteryFill.setLayoutParams(lp);
            }
        }
    }

    private static void appendStyled(SpannableStringBuilder sb, String text, int color, int pxSize) {
        int start = sb.length();
        sb.append(text);
        sb.setSpan(new ForegroundColorSpan(color), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new AbsoluteSizeSpan(pxSize, false), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void refreshExposureBar() {
        boolean showBottom = !playback && !cleanHud;
        int vis = showBottom ? View.VISIBLE : View.GONE;
        if (bottomHudBar != null && bottomHudBar.getVisibility() != vis) bottomHudBar.setVisibility(vis);
        if (exposureBar.getVisibility() != vis) exposureBar.setVisibility(vis);
        if (!showBottom) return;

        boolean dimChanged = hudDimmed != lastExpDim;
        lastExpDim = hudDimmed;

        if (modeBadge != null) {
            String mode = modeLetter();
            if (!mode.equals(lastModeKey) || dimChanged) {
                lastModeKey = mode;
                if (mode.length() == 0) {
                    modeBadge.setVisibility(View.GONE);
                } else {
                    modeBadge.setVisibility(View.VISIBLE);
                    modeBadge.setText(mode);
                    modeBadge.setTextColor(dimColor(0xFF0B0D10));
                }
            }
        }

        int subPx = Math.max(10, Math.round(15f * uiScale));
        int isoLabelPx = Math.max(10, Math.round(14f * uiScale));

        if (dimChanged || !sceneMode.equals(lastExpScene) || shutterN != lastExpSn || shutterD != lastExpSd
                || aperture != lastExpAp || evIndex != lastExpEv || meterLevel != lastExpMeter) {
            lastExpScene = sceneMode;
            lastExpSn = shutterN;
            lastExpSd = shutterD;
            lastExpAp = aperture;
            lastExpEv = evIndex;
            lastExpMeter = meterLevel;
            exposureBar.setTextColor(dimColor(0xFFFFFFFF));
            SpannableStringBuilder sb = new SpannableStringBuilder();
            sb.append(formatShutter()).append("  ");
            if (aperture > 0) sb.append(formatAperture()).append("  ");
            float ev = evIndex * evStep;
            String evText = (ev >= 0 ? "+" : "") + String.format("%.1f", ev) + " EV";
            appendStyled(sb, evText, dimColor(Math.abs(ev) > 0.05f ? 0xFFFFCF6E : 0xFFFFFFFF), subPx);
            if ("manual-exposure".equals(sceneMode) && meterLevel != Integer.MIN_VALUE) {
                appendStyled(sb, "  M " + meterLevel, dimColor(0xFFDDDDDD), isoLabelPx);
            }
            exposureBar.setText(sb);
        }

        if (isoBadge != null && (dimChanged || iso != lastExpIso || autoIso != lastExpAutoIso)) {
            lastExpIso = iso;
            lastExpAutoIso = autoIso;
            isoBadge.setTextColor(dimColor(0xFFFFFFFF));
            SpannableStringBuilder isoSb = new SpannableStringBuilder();
            appendStyled(isoSb, "ISO ", dimColor(0xB8FFFFFF), isoLabelPx);
            if (iso == 0) {
                isoSb.append("AUTO");
                if (autoIso > 0) isoSb.append(" (").append(String.valueOf(autoIso)).append(')');
            } else {
                isoSb.append(String.valueOf(iso));
            }
            isoBadge.setText(isoSb);
        }

        if (wbBadge != null && (dimChanged || !wbMode.equals(lastExpWb) || kelvin != lastExpKelvin)) {
            lastExpWb = wbMode;
            lastExpKelvin = kelvin;
            wbBadge.setText(shortWbLabel(wbMode, kelvin));
            wbBadge.setTextColor(dimColor(0xFFDBEAFE));
        }
    }

    private String modeLetter() {
        if ("manual-exposure".equals(sceneMode)) return "M";
        if ("shutter-speed".equals(sceneMode)) return "S";
        if ("aperture-priority".equals(sceneMode)) return "A";
        if ("program-auto".equals(sceneMode)) return "P";
        if ("auto".equals(sceneMode)) return "AUTO";
        return sceneMode;
    }

    private String formatAperture() {
        float f = aperture / 100f;
        return "F" + (f >= 10 || f == Math.floor(f) && f >= 4 ? String.valueOf(Math.round(f)) : String.format("%.1f", f));
    }

    private String formatShutter() {
        if (shutterD <= 0) return "--";
        if (shutterN == 1 && shutterD > 1) return "1/" + shutterD;
        float s = shutterN / (float) shutterD;
        return (s == Math.floor(s) ? String.valueOf((int) s) : String.format("%.1f", s)) + "\"";
    }

    private final Runnable hideMessage = new Runnable() {
        public void run() {
            message.setVisibility(View.GONE);
            repaintSoon();
        }
    };

    /** Full repaints over the next few frames, so every screen buffer drops whatever was just hidden. */
    private void repaintSoon() {
        root.invalidate();
        handler.removeCallbacks(repaint);
        handler.postDelayed(repaint, 50);
    }

    private final Runnable repaint = new Runnable() {
        public void run() {
            root.invalidate();
        }
    };

    private void showMessage(String text) {
        showMessage(text, 2000L);
    }

    private void showMessage(String text, long durationMs) {
        message.setText(text);
        message.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideMessage);
        handler.postDelayed(hideMessage, durationMs);
    }

    // ---------------- settings ----------------

    private void restorePrefs() {
        restoringPrefs = true;
        try {
            SharedPreferences prefs = getSharedPreferences("alphasim", MODE_PRIVATE);
            hiddenFilms.clear();
            for (String key : prefs.getString("hidden_films", "").split("\n")) {
                if (key.length() > 0) hiddenFilms.add(key);
            }
            if (library != null) library.setHidden(hiddenFilms);
            strength = prefs.getInt("strength", 100);
            // films are remembered by brand and name: the bundled file numbers change when films are added
            String filmKey = prefs.getString("filmname", "");
            pendingCustomPath = prefs.getString("custom_lut_path", "");
            pendingCustomName = prefs.getString("custom_lut_name", "");
            int savedIndex = prefs.getInt("film_index", -1);
            film = null;
            pendingFilmKey = null;
            explicitNoFilm = PREF_NO_FILM.equals(filmKey);
            if (!explicitNoFilm && library != null) {
                if (filmKey.startsWith(InternalLuts.KEY_PREFIX) || filmKey.startsWith("custom:") || filmKey.startsWith("xmp:")) {
                    for (FilmLibrary.Film f : library.all()) {
                        if (filmKey.equals(f.file)) {
                            film = f;
                            break;
                        }
                    }
                    if (film == null && pendingCustomPath.length() > 0) {
                        film = library.findBySourcePath(pendingCustomPath);
                    }
                    if (film == null) {
                        pendingFilmKey = filmKey;
                        if (pendingCustomPath.length() > 0 && !existsFile(new File(pendingCustomPath))) {
                            film = library.defaultFilm();
                        }
                    }
                } else {
                    for (FilmLibrary.Film f : library.all()) {
                        if (filmKey.equals(f.external != null ? f.file : favKey(f))) {
                            film = f;
                            break;
                        }
                    }
                    if (film == null && savedIndex >= 0 && savedIndex < library.all().size()) {
                        film = library.all().get(savedIndex);
                    }
                    if (film == null) {
                        film = library.defaultFilm();
                    }
                }
            }
            rawMode = prefs.getString("rawmode", "");
            look = null;
            savedWb = prefs.getString("wb", null);
            halation = prefs.getBoolean("halation", false);
            grain = Math.max(0, Math.min(GRAIN_NAMES.length - 1, prefs.getInt("grain", 0)));
            webFrameId = prefs.getString("web_frame_id", "none");
            if (webFrameId == null || !webFrameId.startsWith("custom:")
                    || internalFrames == null || internalFrames.getSavedFile(webFrameId.substring(7)) == null) {
                webFrameId = "none";
            }
            largeCopy = prefs.getBoolean("largecopy", false);
            dro = Math.max(0, prefs.getInt("dro", 0));
            savedDriveMode = prefs.getString("drive_mode", "");
            savedBurstSpeed = prefs.getString("burst_speed", "");
            savedSelfTimer = prefs.getInt("self_timer", -1);
            savedFocusMode = prefs.getString("focus_mode", "");
            savedAfMode = prefs.getString("af_mode", "");
            savedFocusArea = prefs.getString("focus_area", "");
            savedFocusSpotSize = prefs.getString("focus_spot_size", "");
            hasSavedSpot = prefs.contains("spot_x") && prefs.contains("spot_y");
            savedSpotX = clampSpot(prefs.getInt("spot_x", 0));
            savedSpotY = clampSpot(prefs.getInt("spot_y", 0));
            savedMeteringMode = prefs.getString("metering_mode", "");
            hasSavedTracking = prefs.contains("tracking_focus");
            savedTrackingEnabled = prefs.getBoolean("tracking_focus", false);
            favourites.clear();
            for (String key : prefs.getString("favourites", "").split("\n")) {
                if (key.length() > 0) favourites.add(key);
            }
            favOnly = prefs.getBoolean("fav_only", false);
            framingGuideMode = Math.max(0, Math.min(GUIDE_NAMES.length - 1, prefs.getInt("framing_guide", 0)));
            int savedPrefSrv = prefs.getInt("srv_pref_mode", CameraWifiHelper.MODE_HOTSPOT);
            serverPreferredMode = (savedPrefSrv == CameraWifiHelper.MODE_LAN)
                    ? CameraWifiHelper.MODE_LAN : CameraWifiHelper.MODE_HOTSPOT;
            serverAutoSync = prefs.getBoolean("srv_auto_sync", true);
            serverBatteryGuard = prefs.getBoolean("srv_batt_guard", false);
            cleanHud = prefs.getBoolean("clean_hud", false);
            savedKelvin = prefs.getInt("kelvin", 5500);
            applyFramingGuide();
        } finally {
            restoringPrefs = false;
        }
    }

    private final Runnable savePrefsRunnable = new Runnable() {
        public void run() {
            savePrefs(false);
        }
    };

    private void scheduleSavePrefs() {
        if (restoringPrefs) return;
        handler.removeCallbacks(savePrefsRunnable);
        handler.postDelayed(savePrefsRunnable, 500);
    }

    private void savePrefs(boolean sync) {
        if (restoringPrefs) return;
        if (sync) handler.removeCallbacks(savePrefsRunnable);
        SharedPreferences prefs = getSharedPreferences("alphasim", MODE_PRIVATE);
        boolean keepPendingCustom = pendingFilmKey != null && film == null;
        String filmKey = keepPendingCustom ? prefs.getString("filmname", "")
                : explicitNoFilm ? PREF_NO_FILM
                : film == null ? ""
                : film.external != null ? film.file : favKey(film);
        String customPath = keepPendingCustom ? prefs.getString("custom_lut_path", "")
                : (film != null && film.sourcePath != null ? film.sourcePath : "");
        String customName = keepPendingCustom ? prefs.getString("custom_lut_name", "")
                : (film != null && film.external != null ? film.name : "");
        int filmIdx = keepPendingCustom ? prefs.getInt("film_index", -1)
                : (library != null && film != null ? library.all().indexOf(film) : -1);
        SharedPreferences.Editor ed = prefs.edit()
                .putInt("strength", strength)
                .putString("filmname", filmKey)
                .putString("custom_lut_path", customPath)
                .putString("custom_lut_name", customName)
                .putInt("film_index", filmIdx)
                .putString("rawmode", rawMode)
                .putString("wb", savedWb)
                .putInt("kelvin", savedKelvin)
                .putBoolean("halation", halation)
                .putInt("grain", grain)
                .putString("web_frame_id", webFrameId)
                .putBoolean("largecopy", largeCopy)
                .putInt("dro", dro)
                .putString("drive_mode", savedDriveMode)
                .putString("burst_speed", savedBurstSpeed)
                .putInt("self_timer", savedSelfTimer)
                .putString("focus_mode", savedFocusMode)
                .putString("af_mode", savedAfMode)
                .putString("focus_area", savedFocusArea)
                .putString("focus_spot_size", savedFocusSpotSize)
                .putInt("spot_x", spotX)
                .putInt("spot_y", spotY)
                .putString("metering_mode", savedMeteringMode)
                .putBoolean("tracking_focus", hasSavedTracking ? savedTrackingEnabled : trackingEnabled)
                .putString("favourites", joinLines(favourites))
                .putString("hidden_films", joinLines(hiddenFilms))
                .putBoolean("fav_only", favOnly)
                .putInt("framing_guide", framingGuideMode)
                .putInt("srv_pref_mode", serverPreferredMode)
                .putBoolean("srv_auto_sync", serverAutoSync)
                .putBoolean("srv_batt_guard", serverBatteryGuard)
                .putBoolean("clean_hud", cleanHud);
        if (sync) ed.commit();
        else ed.apply();
    }

    private static String joinLines(Set<String> keys) {
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(k);
        }
        return sb.toString();
    }

    // ---------------- log ----------------

    private void openLog() {
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "ALPHASIM");
            dir.mkdirs();
            logWriter = new BufferedWriter(new FileWriter(new File(dir, "LOG.TXT"), true), 4096);
        } catch (IOException e) {
            logWriter = null;
        }
    }

    private void closeLog() {
        if (logWriter == null) return;
        try {
            logWriter.flush();
            logWriter.close();
        } catch (IOException ignored) {
        }
        logWriter = null;
    }

    /** Writes to ALPHASIM/LOG.TXT, buffered and never while a photo is being saved. */
    private void log(String msg) {
        if (logWriter == null || takingPicture) return;
        try {
            logDate.setTime(System.currentTimeMillis());
            logWriter.write(logFmt.format(logDate));
            logWriter.write(' ');
            logWriter.write(msg);
            logWriter.write('\n');
        } catch (IOException ignored) {
        }
    }
}
