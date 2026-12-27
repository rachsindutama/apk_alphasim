package com.alphasim.app;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Accurate Adobe Lightroom / Camera Raw (.xmp) preset engine for Sony Android 2.3.7 (API 10).
 * Extracts core global crs:* parameters (attributes and child elements, with <crs:Look>/<crs:Parameters>
 * fallback when top-level has no edits) via XmlPullParser while skipping heavy mask/history blocks.
 *
 * Evaluates the full Lightroom-style color pipeline (linear-light Exposure/WB, Whites/Blacks,
 * Shadows/Highlights, S-curve Contrast, Parametric + Fritsch-Carlson monotone cubic Hermite Tone Curves,
 * Camera Calibration, 8-band HSL / Grayscale Mixer, Vibrance/Saturation, and Color Grading / Split Toning)
 * onto a 3D grid, then fits Sony's ISP (gamma[1024] + 3x3 matrix) via photo-weighted Decomposer.
 */
public class XmpParser {
    private static final String CRS_NS = "http://ns.adobe.com/camera-raw-settings/1.0/";
    private static final int MAX_CACHE_ENTRIES = 64;
    private static final int MAX_CURVE_POINTS = 64;
    private static final int FULL_GRID = 17;
    private static final int PREVIEW_GRID = 12;

    private static final String[] HSL_BANDS = {
        "Red", "Orange", "Yellow", "Green", "Aqua", "Blue", "Purple", "Magenta"
    };
    private static final double[] HSL_CENTERS = {
        0.0, 30.0, 60.0, 120.0, 180.0, 240.0, 275.0, 315.0
    };

    private static final HashMap<String, FilmLibrary.Look> CACHE = new HashMap<String, FilmLibrary.Look>();
    private static final HashMap<String, FilmLibrary.Look> PREVIEW_CACHE = new HashMap<String, FilmLibrary.Look>();

    private XmpParser() {}

    public static synchronized void clearCache() {
        CACHE.clear();
        PREVIEW_CACHE.clear();
    }

    private static String cacheKey(File file) {
        return file.getAbsolutePath() + "|" + file.length() + "|" + file.lastModified();
    }

    public static FilmLibrary.Look loadCached(File file) throws IOException {
        if (file == null) {
            throw new IOException("missing .xmp file");
        }
        String key = cacheKey(file);
        synchronized (XmpParser.class) {
            FilmLibrary.Look cached = CACHE.get(key);
            if (cached != null) return cached;
        }
        ParsedXmp data;
        InputStream in = new BufferedInputStream(new FileInputStream(file), 8192);
        try {
            data = parseToData(in);
        } finally {
            in.close();
        }
        FilmLibrary.Look look = buildLook(data, false, null, 0);
        synchronized (XmpParser.class) {
            if (CACHE.size() >= MAX_CACHE_ENTRIES) CACHE.clear();
            CACHE.put(key, look);
        }
        return look;
    }

    /**
     * Fast, abortable preview loader: checks full cache first, then fast preview cache,
     * else evaluates a 12x12x12 grid + photo-weighted fast decomposition without holding locks.
     * Returns null immediately if cancelled via genCounter != expectedGen.
     */
    public static FilmLibrary.Look previewCached(File file, AtomicInteger genCounter, int expectedGen) throws IOException {
        if (file == null) {
            throw new IOException("missing .xmp file");
        }
        if (genCounter != null && genCounter.get() != expectedGen) return null;
        String key = cacheKey(file);
        synchronized (XmpParser.class) {
            FilmLibrary.Look full = CACHE.get(key);
            if (full != null) return full;
            FilmLibrary.Look prev = PREVIEW_CACHE.get(key);
            if (prev != null) return prev;
        }
        ParsedXmp data;
        InputStream in = new BufferedInputStream(new FileInputStream(file), 8192);
        try {
            data = parseToData(in);
        } finally {
            in.close();
        }
        if (genCounter != null && genCounter.get() != expectedGen) return null;
        FilmLibrary.Look look = buildLook(data, true, genCounter, expectedGen);
        if (look == null) return null;
        synchronized (XmpParser.class) {
            if (PREVIEW_CACHE.size() >= MAX_CACHE_ENTRIES) PREVIEW_CACHE.clear();
            PREVIEW_CACHE.put(key, look);
        }
        return look;
    }

    public static FilmLibrary.Look parse(InputStream in) throws IOException {
        return buildLook(parseToData(in), false, null, 0);
    }

    static ParsedXmp parseToData(InputStream in) throws IOException {
        ParsedXmp top = new ParsedXmp();
        ParsedXmp lookFallback = new ParsedXmp();
        try {
            XmlPullParser parser = newParser();
            parser.setInput(in, "UTF-8");

            int event = parser.getEventType();
            int descDepth = -1;
            int depth = 0;

            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    depth++;
                    String local = localName(parser.getName());
                    if ("Description".equals(local)) {
                        descDepth = depth;
                        readAttributes(parser, top);
                    } else if (descDepth > 0 && depth == descDepth + 1) {
                        if (isCrsTag(parser)) {
                            if ("Look".equals(local)) {
                                parseLookFallback(parser, lookFallback);
                                depth--;
                            } else if (isHeavySkipTag(local)) {
                                skipSubtree(parser);
                                depth--;
                            } else if (handleChildElement(parser, local, top)) {
                                depth--;
                            }
                        } else {
                            skipSubtree(parser);
                            depth--;
                        }
                    }
                } else if (event == XmlPullParser.END_TAG) {
                    if (depth == descDepth) descDepth = -1;
                    depth--;
                }
                event = parser.next();
            }
        } catch (XmlPullParserException e) {
            throw new IOException("bad xmp: " + e.getMessage());
        }
        if (!top.hasMeaningfulEdits() && lookFallback.hasMeaningfulEdits()) {
            return lookFallback;
        }
        return top;
    }

    private static boolean isHeavySkipTag(String local) {
        return "MaskGroupBasedCorrections".equals(local)
                || "History".equals(local)
                || "RetouchAreas".equals(local)
                || "PaintBasedCorrections".equals(local)
                || "CircularGradientBasedCorrections".equals(local)
                || "GradientBasedCorrections".equals(local)
                || "RedEyeInfo".equals(local)
                || "PerspectiveUpright".equals(local)
                || "LensBlur".equals(local)
                || "LookTable".equals(local)
                || "RGBTables".equals(local);
    }

    private static void parseLookFallback(XmlPullParser parser, ParsedXmp fallback)
            throws XmlPullParserException, IOException {
        int subDepth = 1;
        while (subDepth > 0) {
            int next = parser.next();
            if (next == XmlPullParser.START_TAG) {
                subDepth++;
                String local = localName(parser.getName());
                if ("Parameters".equals(local) && isCrsTag(parser)) {
                    readAttributes(parser, fallback);
                    int pDepth = 1;
                    while (pDepth > 0) {
                        int pNext = parser.next();
                        if (pNext == XmlPullParser.START_TAG) {
                            pDepth++;
                            String pLocal = localName(parser.getName());
                            if (isCrsTag(parser)) {
                                if (isHeavySkipTag(pLocal)) {
                                    skipSubtree(parser);
                                    pDepth--;
                                } else if (handleChildElement(parser, pLocal, fallback)) {
                                    pDepth--;
                                }
                            } else {
                                skipSubtree(parser);
                                pDepth--;
                            }
                        } else if (pNext == XmlPullParser.END_TAG) {
                            pDepth--;
                        } else if (pNext == XmlPullParser.END_DOCUMENT) {
                            break;
                        }
                    }
                    subDepth--; // consumed matching </crs:Parameters>
                } else if ("Description".equals(local)) {
                    readAttributes(parser, fallback);
                } else if ("LookTable".equals(local) || "RGBTables".equals(local)) {
                    skipSubtree(parser);
                    subDepth--;
                }
            } else if (next == XmlPullParser.END_TAG) {
                subDepth--;
            } else if (next == XmlPullParser.END_DOCUMENT) {
                break;
            }
        }
    }

    /** Returns true if the matching END_TAG of this child element was consumed. */
    private static boolean handleChildElement(XmlPullParser parser, String local, ParsedXmp data)
            throws XmlPullParserException, IOException {
        if ("ToneCurvePV2012".equals(local)) {
            data.curveMaster.clear();
            parseCurveSequence(parser, data.curveMaster);
            return true;
        } else if ("ToneCurvePV2012Red".equals(local)) {
            data.curveRed.clear();
            parseCurveSequence(parser, data.curveRed);
            return true;
        } else if ("ToneCurvePV2012Green".equals(local)) {
            data.curveGreen.clear();
            parseCurveSequence(parser, data.curveGreen);
            return true;
        } else if ("ToneCurvePV2012Blue".equals(local)) {
            data.curveBlue.clear();
            parseCurveSequence(parser, data.curveBlue);
            return true;
        } else if ("ToneCurve".equals(local) && !data.curveMaster.hasPoints()) {
            parseCurveSequence(parser, data.curveMaster);
            return true;
        } else if ("ToneCurveRed".equals(local) && !data.curveRed.hasPoints()) {
            parseCurveSequence(parser, data.curveRed);
            return true;
        } else if ("ToneCurveGreen".equals(local) && !data.curveGreen.hasPoints()) {
            parseCurveSequence(parser, data.curveGreen);
            return true;
        } else if ("ToneCurveBlue".equals(local) && !data.curveBlue.hasPoints()) {
            parseCurveSequence(parser, data.curveBlue);
            return true;
        } else if (isRecognizedScalarKey(local)) {
            String text = readSimpleText(parser).trim();
            if (text.length() > 0) applyParam(local, text, data);
            return true;
        } else {
            skipSubtree(parser);
            return true;
        }
    }

    private static XmlPullParser newParser() throws XmlPullParserException {
        try {
            XmlPullParser p = Xml.newPullParser();
            if (p != null) {
                try { p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true); } catch (Throwable ignored) {}
                return p;
            }
        } catch (Throwable ignored) {
        }
        XmlPullParserFactory factory = XmlPullParserFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newPullParser();
    }

    private static boolean isCrsTag(XmlPullParser p) {
        String ns = p.getNamespace();
        if (CRS_NS.equals(ns)) return true;
        String raw = p.getName();
        return raw != null && raw.startsWith("crs:");
    }

    private static String localName(String name) {
        if (name == null) return "";
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static void skipSubtree(XmlPullParser parser) throws XmlPullParserException, IOException {
        int subDepth = 1;
        while (subDepth > 0) {
            int next = parser.next();
            if (next == XmlPullParser.START_TAG) subDepth++;
            else if (next == XmlPullParser.END_TAG) subDepth--;
            else if (next == XmlPullParser.END_DOCUMENT) break;
        }
    }

    private static void parseCurveSequence(XmlPullParser parser, CurvePoints out)
            throws XmlPullParserException, IOException {
        int subDepth = 1;
        while (subDepth > 0) {
            int next = parser.next();
            if (next == XmlPullParser.START_TAG) {
                subDepth++;
                if ("li".equals(localName(parser.getName()))) {
                    String text = readSimpleText(parser);
                    subDepth--; // readSimpleText consumes matching </rdf:li>
                    parsePointPair(text, out);
                }
            } else if (next == XmlPullParser.END_TAG) {
                subDepth--;
            } else if (next == XmlPullParser.END_DOCUMENT) {
                break;
            }
        }
    }

    private static String readSimpleText(XmlPullParser parser) throws XmlPullParserException, IOException {
        StringBuilder sb = null;
        int subDepth = 1;
        while (subDepth > 0) {
            int next = parser.next();
            if (next == XmlPullParser.TEXT) {
                String t = parser.getText();
                if (t != null && t.length() > 0) {
                    if (sb == null) sb = new StringBuilder();
                    sb.append(t);
                }
            } else if (next == XmlPullParser.START_TAG) {
                subDepth++;
            } else if (next == XmlPullParser.END_TAG) {
                subDepth--;
            } else if (next == XmlPullParser.END_DOCUMENT) {
                break;
            }
        }
        return sb == null ? "" : sb.toString();
    }

    private static void parsePointPair(String text, CurvePoints out) {
        if (text == null || out.count >= MAX_CURVE_POINTS) return;
        int comma = text.indexOf(',');
        if (comma < 0) comma = text.indexOf(';');
        if (comma <= 0 || comma >= text.length() - 1) return;
        float x = parseFloatSafe(text.substring(0, comma).trim(), Float.NaN);
        float y = parseFloatSafe(text.substring(comma + 1).trim(), Float.NaN);
        if (Float.isNaN(x) || Float.isNaN(y)) return;
        out.add(clamp01(x / 255.0f), clamp01(y / 255.0f));
    }

    private static void readAttributes(XmlPullParser parser, ParsedXmp data) {
        int n = parser.getAttributeCount();
        for (int i = 0; i < n; i++) {
            String ns = parser.getAttributeNamespace(i);
            String rawName = parser.getAttributeName(i);
            boolean crs = CRS_NS.equals(ns) || (rawName != null && rawName.startsWith("crs:"));
            if (!crs) continue;
            String key = localName(rawName);
            String val = parser.getAttributeValue(i);
            if (val == null || val.length() == 0) continue;
            applyParam(key, val.trim(), data);
        }
    }

    private static boolean isRecognizedScalarKey(String key) {
        return "WhiteBalance".equals(key)
                || "Exposure2012".equals(key) || "Exposure".equals(key)
                || "Contrast2012".equals(key) || "Contrast".equals(key)
                || "Highlights2012".equals(key) || "Shadows2012".equals(key)
                || "Whites2012".equals(key) || "Blacks2012".equals(key)
                || "ParametricShadows".equals(key) || "ParametricDarks".equals(key)
                || "ParametricLights".equals(key) || "ParametricHighlights".equals(key)
                || "ParametricShadowSplit".equals(key) || "ParametricMidtoneSplit".equals(key)
                || "ParametricHighlightSplit".equals(key)
                || "Saturation".equals(key) || "Vibrance".equals(key)
                || "ConvertToGrayscale".equals(key)
                || "IncrementalTemperature".equals(key) || "Temperature".equals(key)
                || "IncrementalTint".equals(key) || "Tint".equals(key)
                || "ColorGradeShadowHue".equals(key) || "ColorGradeShadowSat".equals(key) || "ColorGradeShadowLum".equals(key)
                || "ColorGradeMidtoneHue".equals(key) || "ColorGradeMidtoneSat".equals(key) || "ColorGradeMidtoneLum".equals(key)
                || "ColorGradeHighlightHue".equals(key) || "ColorGradeHighlightSat".equals(key) || "ColorGradeHighlightLum".equals(key)
                || "ColorGradeGlobalHue".equals(key) || "ColorGradeGlobalSat".equals(key) || "ColorGradeGlobalLum".equals(key)
                || "ColorGradeBlending".equals(key) || "ColorGradeBalance".equals(key)
                || "SplitToningShadowHue".equals(key) || "SplitToningShadowSaturation".equals(key)
                || "SplitToningHighlightHue".equals(key) || "SplitToningHighlightSaturation".equals(key)
                || "SplitToningBalance".equals(key)
                || "ShadowTint".equals(key)
                || "RedHue".equals(key) || "RedSaturation".equals(key)
                || "GreenHue".equals(key) || "GreenSaturation".equals(key)
                || "BlueHue".equals(key) || "BlueSaturation".equals(key)
                || key.startsWith("HueAdjustment")
                || key.startsWith("SaturationAdjustment")
                || key.startsWith("LuminanceAdjustment")
                || key.startsWith("GrayMixer");
    }

    static void applyParam(String key, String val, ParsedXmp data) {
        if ("WhiteBalance".equals(key)) {
            data.whiteBalance = val;
        } else if ("Exposure2012".equals(key)) {
            data.exposure = parseFloatSafe(val, data.exposure);
            data.hasExposure2012 = true;
        } else if ("Exposure".equals(key) && !data.hasExposure2012) {
            data.exposure = parseFloatSafe(val, data.exposure);
        } else if ("Contrast2012".equals(key)) {
            data.contrast = parseFloatSafe(val, data.contrast);
            data.hasContrast2012 = true;
        } else if ("Contrast".equals(key) && !data.hasContrast2012) {
            data.contrast = parseFloatSafe(val, data.contrast);
        } else if ("Highlights2012".equals(key)) {
            data.highlights = parseFloatSafe(val, data.highlights);
        } else if ("Shadows2012".equals(key)) {
            data.shadows = parseFloatSafe(val, data.shadows);
        } else if ("Whites2012".equals(key)) {
            data.whites = parseFloatSafe(val, data.whites);
        } else if ("Blacks2012".equals(key)) {
            data.blacks = parseFloatSafe(val, data.blacks);
        } else if ("ParametricShadows".equals(key)) {
            data.paraShadows = parseFloatSafe(val, data.paraShadows);
        } else if ("ParametricDarks".equals(key)) {
            data.paraDarks = parseFloatSafe(val, data.paraDarks);
        } else if ("ParametricLights".equals(key)) {
            data.paraLights = parseFloatSafe(val, data.paraLights);
        } else if ("ParametricHighlights".equals(key)) {
            data.paraHighlights = parseFloatSafe(val, data.paraHighlights);
        } else if ("ParametricShadowSplit".equals(key)) {
            data.splitShadow = parseFloatSafe(val, data.splitShadow);
        } else if ("ParametricMidtoneSplit".equals(key)) {
            data.splitMid = parseFloatSafe(val, data.splitMid);
        } else if ("ParametricHighlightSplit".equals(key)) {
            data.splitHigh = parseFloatSafe(val, data.splitHigh);
        } else if ("Saturation".equals(key)) {
            data.saturation = parseFloatSafe(val, data.saturation);
        } else if ("Vibrance".equals(key)) {
            data.vibrance = parseFloatSafe(val, data.vibrance);
        } else if ("ConvertToGrayscale".equals(key)) {
            data.grayscale = "true".equalsIgnoreCase(val) || "1".equals(val);
        } else if ("IncrementalTemperature".equals(key)) {
            data.incTemp = parseFloatSafe(val, data.incTemp);
            data.hasIncTemp = true;
        } else if ("Temperature".equals(key)) {
            data.absTemp = parseFloatSafe(val, data.absTemp);
            data.hasAbsTemp = true;
        } else if ("IncrementalTint".equals(key)) {
            data.incTint = parseFloatSafe(val, data.incTint);
            data.hasIncTint = true;
        } else if ("Tint".equals(key)) {
            data.tint = parseFloatSafe(val, data.tint);
            data.hasTint = true;
        } else if ("ColorGradeShadowHue".equals(key)) {
            data.cgShadowH = parseFloatSafe(val, data.cgShadowH);
            data.hasCgShadowH = true;
        } else if ("ColorGradeShadowSat".equals(key)) {
            data.cgShadowS = parseFloatSafe(val, data.cgShadowS);
            data.hasCgShadowS = true;
        } else if ("ColorGradeShadowLum".equals(key)) {
            data.cgShadowL = parseFloatSafe(val, data.cgShadowL);
        } else if ("ColorGradeMidtoneHue".equals(key)) {
            data.cgMidH = parseFloatSafe(val, data.cgMidH);
        } else if ("ColorGradeMidtoneSat".equals(key)) {
            data.cgMidS = parseFloatSafe(val, data.cgMidS);
        } else if ("ColorGradeMidtoneLum".equals(key)) {
            data.cgMidL = parseFloatSafe(val, data.cgMidL);
        } else if ("ColorGradeHighlightHue".equals(key)) {
            data.cgHighH = parseFloatSafe(val, data.cgHighH);
            data.hasCgHighH = true;
        } else if ("ColorGradeHighlightSat".equals(key)) {
            data.cgHighS = parseFloatSafe(val, data.cgHighS);
            data.hasCgHighS = true;
        } else if ("ColorGradeHighlightLum".equals(key)) {
            data.cgHighL = parseFloatSafe(val, data.cgHighL);
        } else if ("ColorGradeGlobalHue".equals(key)) {
            data.cgGlobalH = parseFloatSafe(val, data.cgGlobalH);
        } else if ("ColorGradeGlobalSat".equals(key)) {
            data.cgGlobalS = parseFloatSafe(val, data.cgGlobalS);
        } else if ("ColorGradeGlobalLum".equals(key)) {
            data.cgGlobalL = parseFloatSafe(val, data.cgGlobalL);
        } else if ("ColorGradeBlending".equals(key)) {
            data.cgBlending = parseFloatSafe(val, data.cgBlending);
        } else if ("ColorGradeBalance".equals(key)) {
            data.cgBalance = parseFloatSafe(val, data.cgBalance);
            data.hasCgBalance = true;
        } else if ("SplitToningShadowHue".equals(key) && !data.hasCgShadowH) {
            data.cgShadowH = parseFloatSafe(val, data.cgShadowH);
        } else if ("SplitToningShadowSaturation".equals(key) && !data.hasCgShadowS) {
            data.cgShadowS = parseFloatSafe(val, data.cgShadowS);
        } else if ("SplitToningHighlightHue".equals(key) && !data.hasCgHighH) {
            data.cgHighH = parseFloatSafe(val, data.cgHighH);
        } else if ("SplitToningHighlightSaturation".equals(key) && !data.hasCgHighS) {
            data.cgHighS = parseFloatSafe(val, data.cgHighS);
        } else if ("SplitToningBalance".equals(key) && !data.hasCgBalance) {
            data.cgBalance = parseFloatSafe(val, data.cgBalance);
        } else if ("ShadowTint".equals(key)) {
            data.calShadowTint = parseFloatSafe(val, data.calShadowTint);
        } else if ("RedHue".equals(key)) {
            data.calRHue = parseFloatSafe(val, data.calRHue);
        } else if ("RedSaturation".equals(key)) {
            data.calRSat = parseFloatSafe(val, data.calRSat);
        } else if ("GreenHue".equals(key)) {
            data.calGHue = parseFloatSafe(val, data.calGHue);
        } else if ("GreenSaturation".equals(key)) {
            data.calGSat = parseFloatSafe(val, data.calGSat);
        } else if ("BlueHue".equals(key)) {
            data.calBHue = parseFloatSafe(val, data.calBHue);
        } else if ("BlueSaturation".equals(key)) {
            data.calBSat = parseFloatSafe(val, data.calBSat);
        } else if (key.startsWith("HueAdjustment")) {
            int idx = bandIndex(key.substring(13));
            if (idx >= 0) data.hue[idx] = parseFloatSafe(val, 0f);
        } else if (key.startsWith("SaturationAdjustment")) {
            int idx = bandIndex(key.substring(20));
            if (idx >= 0) data.sat[idx] = parseFloatSafe(val, 0f);
        } else if (key.startsWith("LuminanceAdjustment")) {
            int idx = bandIndex(key.substring(19));
            if (idx >= 0) data.lum[idx] = parseFloatSafe(val, 0f);
        } else if (key.startsWith("GrayMixer")) {
            int idx = bandIndex(key.substring(9));
            if (idx >= 0) data.grayMixer[idx] = parseFloatSafe(val, 0f);
        }
    }

    private static int bandIndex(String suffix) {
        for (int i = 0; i < HSL_BANDS.length; i++) {
            if (HSL_BANDS[i].equals(suffix)) return i;
        }
        return -1;
    }

    /** Evaluates the parsed XMP preset over a 3D grid and fits Sony ISP gamma + 3x3 matrix. */
    static FilmLibrary.Look buildLook(ParsedXmp data, boolean fast, AtomicInteger genCounter, int expectedGen) {
        if (genCounter != null && genCounter.get() != expectedGen) return null;
        int size = fast ? PREVIEW_GRID : FULL_GRID;
        XmpTransform tx = new XmpTransform(data);
        Cube cube = new Cube();
        cube.size = size;
        cube.data = new float[size * size * size * 3];

        float denom = (float) (size - 1);
        float[] tmp = new float[3];
        int p = 0;
        // Exact Cube order: red changes fastest -> (b outer, g middle, r inner)
        for (int bi = 0; bi < size; bi++) {
            if (genCounter != null && genCounter.get() != expectedGen) return null;
            float b0 = bi / denom;
            for (int gi = 0; gi < size; gi++) {
                float g0 = gi / denom;
                for (int ri = 0; ri < size; ri++) {
                    float r0 = ri / denom;
                    tx.apply(r0, g0, b0, tmp);
                    cube.data[p++] = tmp[0];
                    cube.data[p++] = tmp[1];
                    cube.data[p++] = tmp[2];
                }
            }
        }

        if (genCounter != null && genCounter.get() != expectedGen) return null;
        LutParams params = fast
                ? Decomposer.decomposeFast(cube, genCounter, expectedGen)
                : Decomposer.decompose(cube);
        if (params == null) return null;
        return CustomLuts.paramsToLook(params);
    }

    // ---------------- Lightroom-accurate color math ----------------

    private static double srgbToLinear(double c) {
        if (c <= 0.04045) return c / 12.92;
        return Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double linearToSrgb(double c) {
        if (c <= 0.0) return 0.0;
        if (c >= 1.0) return 1.0;
        if (c <= 0.0031308) return 12.92 * c;
        return 1.055 * Math.pow(c, 1.0 / 2.4) - 0.055;
    }

    private static void rgbToHsl(double r, double g, double b, double[] out) {
        double mx = Math.max(r, Math.max(g, b));
        double mn = Math.min(r, Math.min(g, b));
        double l = 0.5 * (mx + mn);
        double d = mx - mn;
        if (d < 1e-8) {
            out[0] = 0.0;
            out[1] = 0.0;
            out[2] = l;
            return;
        }
        double s = l > 0.5 ? d / (2.0 - mx - mn) : d / (mx + mn);
        double h;
        if (mx == r) {
            h = ((g - b) / d) % 6.0;
            if (h < 0.0) h += 6.0;
        } else if (mx == g) {
            h = (b - r) / d + 2.0;
        } else {
            h = (r - g) / d + 4.0;
        }
        out[0] = mod360(h * 60.0);
        out[1] = clamp01(s);
        out[2] = clamp01(l);
    }

    private static double hue2rgb(double p, double q, double t) {
        t = t - Math.floor(t);
        if (t < 1.0 / 6.0) return p + (q - p) * 6.0 * t;
        if (t < 0.5) return q;
        if (t < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - t) * 6.0;
        return p;
    }

    private static void hslToRgb(double hDeg, double s, double l, double[] out) {
        if (s <= 1e-8) {
            out[0] = l;
            out[1] = l;
            out[2] = l;
            return;
        }
        double h = mod360(hDeg) / 360.0;
        double q = l < 0.5 ? l * (1.0 + s) : l + s - l * s;
        double p = 2.0 * l - q;
        out[0] = clamp01(hue2rgb(p, q, h + 1.0 / 3.0));
        out[1] = clamp01(hue2rgb(p, q, h));
        out[2] = clamp01(hue2rgb(p, q, h - 1.0 / 3.0));
    }

    private static double mod360(double deg) {
        double m = deg % 360.0;
        return m < 0.0 ? m + 360.0 : m;
    }

    private static double hueDistDeg(double a, double b) {
        double d = Math.abs(mod360(a - b));
        return d > 180.0 ? 360.0 - d : d;
    }

    private static class XmpTransform {
        final double temp, tint;
        final double exposure, contrast, highlights, shadows, whites, blacks;
        final double paraShadows, paraDarks, paraLights, paraHighlights;
        final double splitShadow, splitMid, splitHigh;
        final boolean hasParaCurve;
        final boolean hasToneWB, hasContrast;
        final MonotoneSpline curveMaster, curveR, curveG, curveB;
        final double vibrance, saturation;
        final boolean grayscale, hasHsl, hasCal, hasCg;
        final double[] grayMixer = new double[8];
        final double[] hslH = new double[8];
        final double[] hslS = new double[8];
        final double[] hslL = new double[8];
        final double cgShadowH, cgShadowS, cgShadowL;
        final double cgMidH, cgMidS, cgMidL;
        final double cgHighH, cgHighS, cgHighL;
        final double cgGlobalH, cgGlobalS, cgGlobalL;
        final double cgBlending, cgBalance;
        final double calShadowTint, calRHue, calRSat, calGHue, calGSat, calBHue, calBSat;
        final double[] hslBuf = new double[3];
        final double[] rgbBuf = new double[3];

        XmpTransform(ParsedXmp d) {
            // Only apply absolute Temperature when WhiteBalance is explicitly non-"As Shot"
            double incTemp = d.hasIncTemp ? d.incTemp : 0.0;
            if (!d.hasIncTemp && d.hasAbsTemp) {
                String wb = d.whiteBalance != null ? d.whiteBalance.trim() : "";
                boolean isAsShot = wb.length() == 0 || "As Shot".equalsIgnoreCase(wb);
                if (!isAsShot) {
                    if (Math.abs(d.absTemp) > 250.0) {
                        incTemp = clamp((d.absTemp - 5500.0) / 45.0, -100.0, 100.0);
                    } else {
                        incTemp = clamp(d.absTemp, -100.0, 100.0);
                    }
                }
            }
            this.temp = incTemp / 100.0;

            double incTint = d.hasIncTint ? d.incTint : 0.0;
            if (!d.hasIncTint && d.hasTint) {
                String wb = d.whiteBalance != null ? d.whiteBalance.trim() : "";
                boolean isAsShot = wb.length() == 0 || "As Shot".equalsIgnoreCase(wb);
                if (!isAsShot) {
                    incTint = clamp(d.tint, -100.0, 100.0);
                }
            }
            this.tint = incTint / 100.0;

            this.exposure = clamp(d.exposure, -4.0, 4.0);
            this.contrast = clamp(d.contrast, -100.0, 100.0) / 100.0;
            this.highlights = clamp(d.highlights, -100.0, 100.0) / 100.0;
            this.shadows = clamp(d.shadows, -100.0, 100.0) / 100.0;
            this.whites = clamp(d.whites, -100.0, 100.0) / 100.0;
            this.blacks = clamp(d.blacks, -100.0, 100.0) / 100.0;
            this.hasToneWB = this.whites != 0.0 || this.blacks != 0.0;
            this.hasContrast = this.contrast != 0.0;

            this.paraShadows = clamp(d.paraShadows, -100.0, 100.0) / 100.0;
            this.paraDarks = clamp(d.paraDarks, -100.0, 100.0) / 100.0;
            this.paraLights = clamp(d.paraLights, -100.0, 100.0) / 100.0;
            this.paraHighlights = clamp(d.paraHighlights, -100.0, 100.0) / 100.0;
            this.splitShadow = clamp(d.splitShadow, 5.0, 95.0) / 100.0;
            this.splitMid = clamp(d.splitMid, 5.0, 95.0) / 100.0;
            this.splitHigh = clamp(d.splitHigh, 5.0, 95.0) / 100.0;
            this.hasParaCurve = this.paraShadows != 0.0 || this.paraDarks != 0.0
                    || this.paraLights != 0.0 || this.paraHighlights != 0.0;

            d.curveMaster.finalizePoints();
            d.curveRed.finalizePoints();
            d.curveGreen.finalizePoints();
            d.curveBlue.finalizePoints();
            this.curveMaster = new MonotoneSpline(d.curveMaster);
            this.curveR = new MonotoneSpline(d.curveRed);
            this.curveG = new MonotoneSpline(d.curveGreen);
            this.curveB = new MonotoneSpline(d.curveBlue);

            this.vibrance = clamp(d.vibrance, -100.0, 100.0) / 100.0;
            this.saturation = clamp(d.saturation, -100.0, 100.0) / 100.0;
            this.grayscale = d.grayscale;

            boolean anyHsl = false;
            for (int i = 0; i < 8; i++) {
                this.grayMixer[i] = clamp(d.grayMixer[i], -100.0, 100.0) / 100.0;
                this.hslH[i] = clamp(d.hue[i], -100.0, 100.0) / 100.0;
                this.hslS[i] = clamp(d.sat[i], -100.0, 100.0) / 100.0;
                this.hslL[i] = clamp(d.lum[i], -100.0, 100.0) / 100.0;
                if (Math.abs(this.hslH[i]) > 1e-6 || Math.abs(this.hslS[i]) > 1e-6 || Math.abs(this.hslL[i]) > 1e-6) {
                    anyHsl = true;
                }
            }
            this.hasHsl = anyHsl;

            this.cgShadowH = d.cgShadowH;
            this.cgShadowS = clamp(d.cgShadowS, 0.0, 100.0) / 100.0;
            this.cgShadowL = clamp(d.cgShadowL, -100.0, 100.0) / 100.0;
            this.cgMidH = d.cgMidH;
            this.cgMidS = clamp(d.cgMidS, 0.0, 100.0) / 100.0;
            this.cgMidL = clamp(d.cgMidL, -100.0, 100.0) / 100.0;
            this.cgHighH = d.cgHighH;
            this.cgHighS = clamp(d.cgHighS, 0.0, 100.0) / 100.0;
            this.cgHighL = clamp(d.cgHighL, -100.0, 100.0) / 100.0;
            this.cgGlobalH = d.cgGlobalH;
            this.cgGlobalS = clamp(d.cgGlobalS, 0.0, 100.0) / 100.0;
            this.cgGlobalL = clamp(d.cgGlobalL, -100.0, 100.0) / 100.0;
            this.cgBlending = clamp(d.cgBlending, 0.0, 100.0) / 100.0;
            this.cgBalance = clamp(d.cgBalance, -100.0, 100.0) / 100.0;
            this.hasCg = this.cgShadowS > 1e-6 || Math.abs(this.cgShadowL) > 1e-6
                    || this.cgMidS > 1e-6 || Math.abs(this.cgMidL) > 1e-6
                    || this.cgHighS > 1e-6 || Math.abs(this.cgHighL) > 1e-6
                    || this.cgGlobalS > 1e-6 || Math.abs(this.cgGlobalL) > 1e-6;

            this.calShadowTint = clamp(d.calShadowTint, -100.0, 100.0) / 100.0;
            this.calRHue = clamp(d.calRHue, -100.0, 100.0) / 100.0;
            this.calRSat = clamp(d.calRSat, -100.0, 100.0) / 100.0;
            this.calGHue = clamp(d.calGHue, -100.0, 100.0) / 100.0;
            this.calGSat = clamp(d.calGSat, -100.0, 100.0) / 100.0;
            this.calBHue = clamp(d.calBHue, -100.0, 100.0) / 100.0;
            this.calBSat = clamp(d.calBSat, -100.0, 100.0) / 100.0;
            this.hasCal = Math.abs(this.calRHue) > 1e-6 || Math.abs(this.calRSat) > 1e-6
                    || Math.abs(this.calGHue) > 1e-6 || Math.abs(this.calGSat) > 1e-6
                    || Math.abs(this.calBHue) > 1e-6 || Math.abs(this.calBSat) > 1e-6;
        }

        private double parametricCurve(double x) {
            if (!hasParaCurve) return x;
            double wShad = Math.pow(Math.max(0.0, 1.0 - x / Math.max(0.05, splitShadow)), 1.6);
            double dd = x - 0.5 * (splitShadow + splitMid);
            double wDark = Math.exp(-(dd * dd) / 0.045);
            double dl = x - 0.5 * (splitMid + splitHigh);
            double wLight = Math.exp(-(dl * dl) / 0.045);
            double wHigh = Math.pow(Math.max(0.0, (x - splitHigh) / Math.max(0.05, 1.0 - splitHigh)), 1.6);
            double xc = clamp01(x);
            double envelope = Math.sin(Math.PI * xc);
            double delta = (paraShadows * wShad + paraDarks * wDark + paraLights * wLight + paraHighlights * wHigh)
                    * (0.18 * envelope + 0.06 * xc * (1.0 - xc));
            return clamp01(x + delta);
        }

        private double contrastChannel(double v) {
            if (v <= 0.0 || v >= 1.0) return clamp01(v);
            double k = 1.0 + 0.65 * contrast;
            double s = v < 0.5
                    ? 0.5 * Math.pow(2.0 * v, k)
                    : 1.0 - 0.5 * Math.pow(2.0 * (1.0 - v), k);
            return clamp01(s);
        }

        private void applyGrade(double hueDeg, double satAmt, double lumAmt, double weight) {
            if (weight <= 1e-5) return;
            double cr = rgbBuf[0], cg = rgbBuf[1], cb = rgbBuf[2];
            if (lumAmt != 0.0) {
                double deltaL = 0.14 * lumAmt * weight;
                cr = clamp01(cr + deltaL);
                cg = clamp01(cg + deltaL);
                cb = clamp01(cb + deltaL);
            }
            if (satAmt > 1e-5) {
                double[] tRgb = hslBuf;
                hslToRgb(hueDeg, 1.0, 0.5, tRgb);
                double tLum = 0.2126 * tRgb[0] + 0.7152 * tRgb[1] + 0.0722 * tRgb[2];
                double mix = 0.28 * satAmt * weight;
                cr = clamp01(cr + (tRgb[0] - tLum) * mix);
                cg = clamp01(cg + (tRgb[1] - tLum) * mix);
                cb = clamp01(cb + (tRgb[2] - tLum) * mix);
            }
            rgbBuf[0] = cr;
            rgbBuf[1] = cg;
            rgbBuf[2] = cb;
        }

        void apply(float rIn, float gIn, float bIn, float[] out) {
            // 1. Linear-light Exposure + White Balance
            double lr = srgbToLinear(rIn);
            double lg = srgbToLinear(gIn);
            double lb = srgbToLinear(bIn);

            if (exposure != 0.0) {
                double evGain = Math.pow(2.0, exposure);
                lr *= evGain;
                lg *= evGain;
                lb *= evGain;
            }
            if (temp != 0.0 || tint != 0.0) {
                lr *= 1.0 + 0.22 * temp + 0.08 * tint;
                lg *= 1.0 - 0.14 * tint;
                lb *= 1.0 - 0.24 * temp + 0.08 * tint;
            }
            if (calShadowTint != 0.0) {
                double lumaLin = 0.2126 * lr + 0.7152 * lg + 0.0722 * lb;
                double shadW = Math.max(0.0, 1.0 - lumaLin * 3.0);
                lg = Math.max(0.0, lg * (1.0 - 0.15 * calShadowTint * shadW));
            }

            double r = linearToSrgb(lr);
            double g = linearToSrgb(lg);
            double b = linearToSrgb(lb);

            // 2. Whites / Blacks / Shadows / Highlights / Contrast in display sRGB
            if (hasToneWB) {
                double blkLift = 0.07 * blacks;
                double whtGain = 1.0 + 0.14 * whites;
                r = clamp01((r + blkLift) * whtGain);
                g = clamp01((g + blkLift) * whtGain);
                b = clamp01((b + blkLift) * whtGain);
            }
            if (shadows != 0.0 || highlights != 0.0) {
                double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                double shadMask = Math.pow(1.0 - lum, 2.2) * (1.0 - 0.3 * (1.0 - lum));
                double highMask = Math.pow(lum, 2.2) * (1.0 - 0.3 * lum);
                double shift = 0.26 * shadows * shadMask + 0.26 * highlights * highMask;
                if (lum > 1e-6) {
                    double sc = clamp01(lum + shift) / lum;
                    r = clamp01(r * sc);
                    g = clamp01(g * sc);
                    b = clamp01(b * sc);
                } else if (shift > 0.0) {
                    double v = clamp01(shift);
                    r = v; g = v; b = v;
                }
            }
            if (hasContrast) {
                r = contrastChannel(r);
                g = contrastChannel(g);
                b = contrastChannel(b);
            }

            // 3. Parametric + Point Tone Curves (Master + R/G/B)
            r = curveR.eval(curveMaster.eval(parametricCurve(r)));
            g = curveG.eval(curveMaster.eval(parametricCurve(g)));
            b = curveB.eval(curveMaster.eval(parametricCurve(b)));

            // 4. Camera Calibration primary hue/sat shifts
            if (hasCal) {
                rgbToHsl(r, g, b, hslBuf);
                double h = hslBuf[0], s = hslBuf[1], l = hslBuf[2];
                if (s > 1e-4) {
                    double wR = Math.max(0.0, 1.0 - hueDistDeg(h, 0.0) / 90.0);
                    double wG = Math.max(0.0, 1.0 - hueDistDeg(h, 120.0) / 90.0);
                    double wB = Math.max(0.0, 1.0 - hueDistDeg(h, 240.0) / 90.0);
                    h = mod360(h + 24.0 * (wR * calRHue + wG * calGHue + wB * calBHue));
                    s = clamp01(s * (1.0 + 0.35 * (wR * calRSat + wG * calGSat + wB * calBSat)));
                    hslToRgb(h, s, l, rgbBuf);
                    r = rgbBuf[0]; g = rgbBuf[1]; b = rgbBuf[2];
                }
            }

            // 5. HSL 8-band mixer (or Grayscale mixer)
            if (grayscale) {
                rgbToHsl(r, g, b, hslBuf);
                double h = hslBuf[0], s = hslBuf[1];
                double baseGray = 0.299 * r + 0.587 * g + 0.114 * b;
                double mixDelta = 0.0;
                for (int idx = 0; idx < 8; idx++) {
                    double dist = hueDistDeg(h, HSL_CENTERS[idx]);
                    if (dist < 45.0) {
                        mixDelta += (1.0 - dist / 45.0) * s * grayMixer[idx];
                    }
                }
                double gv = clamp01(baseGray + 0.25 * mixDelta);
                r = gv; g = gv; b = gv;
            } else if (hasHsl) {
                rgbToHsl(r, g, b, hslBuf);
                double h = hslBuf[0], s = hslBuf[1], l = hslBuf[2];
                if (s > 1e-4) {
                    double dh = 0.0, ds = 0.0, dl = 0.0;
                    for (int idx = 0; idx < 8; idx++) {
                        double dist = hueDistDeg(h, HSL_CENTERS[idx]);
                        if (dist < 45.0) {
                            double w = 1.0 - dist / 45.0;
                            dh += w * hslH[idx];
                            ds += w * hslS[idx];
                            dl += w * hslL[idx];
                        }
                    }
                    h = mod360(h + 25.0 * dh);
                    s = clamp01(s * (1.0 + 0.65 * ds));
                    l = clamp01(l + 0.22 * dl * s * (1.0 - Math.abs(2.0 * l - 1.0)));
                    hslToRgb(h, s, l, rgbBuf);
                    r = rgbBuf[0]; g = rgbBuf[1]; b = rgbBuf[2];
                }
            }

            // 6. Vibrance & Saturation
            if (!grayscale && (vibrance != 0.0 || saturation != 0.0)) {
                double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                double mx = Math.max(r, Math.max(g, b));
                double mn = Math.min(r, Math.min(g, b));
                double satCur = mx - mn;
                double vibGain = vibrance * (1.0 - satCur) * 0.75;
                double satGain = Math.max(0.0, 1.0 + saturation + vibGain);
                r = clamp01(lum + (r - lum) * satGain);
                g = clamp01(lum + (g - lum) * satGain);
                b = clamp01(lum + (b - lum) * satGain);
            }

            // 7. Color Grading / Split Toning
            if (hasCg) {
                double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                double pivot = clamp(0.5 - 0.25 * cgBalance, 0.15, 0.85);
                double blendPow = 1.0 + (1.0 - cgBlending) * 1.6;
                double wSh = Math.pow(clamp01((pivot - lum) / Math.max(0.05, pivot)), blendPow);
                double wHi = Math.pow(clamp01((lum - pivot) / Math.max(0.05, 1.0 - pivot)), blendPow);
                double wMid = clamp01(1.0 - wSh - wHi);
                rgbBuf[0] = r; rgbBuf[1] = g; rgbBuf[2] = b;
                applyGrade(cgShadowH, cgShadowS, cgShadowL, wSh);
                applyGrade(cgMidH, cgMidS, cgMidL, wMid);
                applyGrade(cgHighH, cgHighS, cgHighL, wHi);
                applyGrade(cgGlobalH, cgGlobalS, cgGlobalL, 1.0);
                r = rgbBuf[0]; g = rgbBuf[1]; b = rgbBuf[2];
            }

            out[0] = (float) r;
            out[1] = (float) g;
            out[2] = (float) b;
        }
    }

    /** Fritsch-Carlson monotone cubic Hermite spline matching Lightroom / xmp_to_cube.py. */
    private static class MonotoneSpline {
        final boolean identity;
        final int n;
        final double[] xs;
        final double[] ys;
        final double[] tangents;

        MonotoneSpline(CurvePoints cp) {
            if (!cp.hasCurve()) {
                identity = true;
                n = 0;
                xs = null;
                ys = null;
                tangents = null;
                return;
            }
            identity = false;
            n = cp.count;
            xs = new double[n];
            ys = new double[n];
            for (int i = 0; i < n; i++) {
                xs[i] = cp.xs[i];
                ys[i] = cp.ys[i];
            }
            if (n == 2) {
                tangents = null;
                return;
            }
            double[] ms = new double[n - 1];
            for (int i = 0; i < n - 1; i++) {
                double dx = xs[i + 1] - xs[i];
                ms[i] = dx > 1e-8 ? (ys[i + 1] - ys[i]) / dx : 0.0;
            }
            tangents = new double[n];
            tangents[0] = ms[0];
            tangents[n - 1] = ms[n - 2];
            for (int i = 1; i < n - 1; i++) {
                tangents[i] = (ms[i - 1] * ms[i] <= 0.0) ? 0.0 : 0.5 * (ms[i - 1] + ms[i]);
            }
            for (int i = 0; i < n - 1; i++) {
                if (Math.abs(ms[i]) < 1e-8) {
                    tangents[i] = 0.0;
                    tangents[i + 1] = 0.0;
                } else {
                    double alpha = tangents[i] / ms[i];
                    double beta = tangents[i + 1] / ms[i];
                    double h = Math.sqrt(alpha * alpha + beta * beta);
                    if (h > 3.0) {
                        double t = 3.0 / h;
                        tangents[i] = t * alpha * ms[i];
                        tangents[i + 1] = t * beta * ms[i];
                    }
                }
            }
        }

        double eval(double x) {
            if (identity) return clamp01(x);
            x = clamp01(x);
            if (x <= xs[0]) return ys[0];
            if (x >= xs[n - 1]) return ys[n - 1];
            if (n == 2) {
                double dx = xs[1] - xs[0];
                double slope = dx > 1e-8 ? (ys[1] - ys[0]) / dx : 1.0;
                return clamp01(ys[0] + slope * (x - xs[0]));
            }
            int lo = 0, hi = n - 1;
            while (hi - lo > 1) {
                int mid = (lo + hi) >> 1;
                if (xs[mid] <= x) lo = mid;
                else hi = mid;
            }
            double h = xs[lo + 1] - xs[lo];
            if (h <= 1e-8) return ys[lo];
            double t = (x - xs[lo]) / h;
            double t2 = t * t;
            double t3 = t2 * t;
            double h00 = 2.0 * t3 - 3.0 * t2 + 1.0;
            double h10 = t3 - 2.0 * t2 + t;
            double h01 = -2.0 * t3 + 3.0 * t2;
            double h11 = t3 - t2;
            return clamp01(h00 * ys[lo] + h10 * h * tangents[lo]
                    + h01 * ys[lo + 1] + h11 * h * tangents[lo + 1]);
        }
    }

    private static float parseFloatSafe(String s, float fallback) {
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    private static double clamp01(double v) {
        return v < 0.0 ? 0.0 : v > 1.0 ? 1.0 : v;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    static class ParsedXmp {
        String whiteBalance = "";
        float exposure, contrast, highlights, shadows, whites, blacks, saturation, vibrance;
        float paraShadows, paraDarks, paraLights, paraHighlights;
        float splitShadow = 25f, splitMid = 50f, splitHigh = 75f;
        boolean hasExposure2012, hasContrast2012, grayscale;
        float incTemp, absTemp, incTint, tint;
        boolean hasIncTemp, hasAbsTemp, hasIncTint, hasTint;
        float cgShadowH, cgShadowS, cgShadowL;
        float cgMidH, cgMidS, cgMidL;
        float cgHighH, cgHighS, cgHighL;
        float cgGlobalH, cgGlobalS, cgGlobalL;
        float cgBlending = 50f, cgBalance;
        boolean hasCgShadowH, hasCgShadowS, hasCgHighH, hasCgHighS, hasCgBalance;
        float calShadowTint, calRHue, calRSat, calGHue, calGSat, calBHue, calBSat;
        final float[] hue = new float[8];
        final float[] sat = new float[8];
        final float[] lum = new float[8];
        final float[] grayMixer = new float[8];
        final CurvePoints curveMaster = new CurvePoints();
        final CurvePoints curveRed = new CurvePoints();
        final CurvePoints curveGreen = new CurvePoints();
        final CurvePoints curveBlue = new CurvePoints();

        boolean hasMeaningfulEdits() {
            if (exposure != 0f || contrast != 0f || highlights != 0f || shadows != 0f
                    || whites != 0f || blacks != 0f || saturation != 0f || vibrance != 0f
                    || paraShadows != 0f || paraDarks != 0f || paraLights != 0f || paraHighlights != 0f
                    || grayscale || hasIncTemp || hasIncTint
                    || cgShadowS != 0f || cgShadowL != 0f || cgMidS != 0f || cgMidL != 0f
                    || cgHighS != 0f || cgHighL != 0f || cgGlobalS != 0f || cgGlobalL != 0f
                    || calShadowTint != 0f || calRHue != 0f || calRSat != 0f
                    || calGHue != 0f || calGSat != 0f || calBHue != 0f || calBSat != 0f) {
                return true;
            }
            for (int i = 0; i < 8; i++) {
                if (hue[i] != 0f || sat[i] != 0f || lum[i] != 0f || grayMixer[i] != 0f) return true;
            }
            return curveMaster.hasPoints() || curveRed.hasPoints()
                    || curveGreen.hasPoints() || curveBlue.hasPoints();
        }
    }

    static class CurvePoints {
        final float[] xs = new float[MAX_CURVE_POINTS];
        final float[] ys = new float[MAX_CURVE_POINTS];
        int count;

        void clear() {
            count = 0;
        }

        boolean hasPoints() {
            return count >= 2;
        }

        void add(float x, float y) {
            if (count >= MAX_CURVE_POINTS) return;
            xs[count] = x;
            ys[count] = y;
            count++;
        }

        void finalizePoints() {
            if (count < 2) return;
            for (int i = 1; i < count; i++) {
                float kx = xs[i];
                float ky = ys[i];
                int j = i - 1;
                while (j >= 0 && xs[j] > kx) {
                    xs[j + 1] = xs[j];
                    ys[j + 1] = ys[j];
                    j--;
                }
                xs[j + 1] = kx;
                ys[j + 1] = ky;
            }
            int write = 0;
            for (int i = 0; i < count; i++) {
                if (write > 0 && Math.abs(xs[i] - xs[write - 1]) < 1e-5f) {
                    ys[write - 1] = ys[i];
                } else {
                    xs[write] = xs[i];
                    ys[write] = ys[i];
                    write++;
                }
            }
            count = write;
        }

        boolean hasCurve() {
            if (count < 2) return false;
            if (count == 2 && Math.abs(xs[0]) < 1e-4f && Math.abs(ys[0]) < 1e-4f
                    && Math.abs(xs[1] - 1f) < 1e-4f && Math.abs(ys[1] - 1f) < 1e-4f) {
                return false;
            }
            return true;
        }
    }
}
