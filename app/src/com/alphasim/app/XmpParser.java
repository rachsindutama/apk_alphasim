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

/**
 * Accurate Adobe Lightroom / Camera Raw (.xmp) parser for Sony A7II (Android 2.3.7 / API 10).
 * Mirrors tools/xmp_to_cube.py math:
 *  - Linear-light Exposure & safe WB/Tint shifts
 *  - Whites/Blacks/Highlights/Shadows/Contrast + Parametric curve
 *  - Fritsch-Carlson monotone cubic spline ToneCurvePV2012 (+ Red/Green/Blue)
 *  - Camera Calibration primaries, 8-band HSL / GrayMixer, Vibrance/Saturation
 *  - Color Grading / Split Toning
 * Evaluates on a compact 13^3 Cube in RAM and fits (gamma, 3x3 matrix) with Decomposer
 * so Sony A7II receives the exact same tone/color fit quality as a .cube 3D LUT.
 */
public class XmpParser {
    private static final String CRS_NS = "http://ns.adobe.com/camera-raw-settings/1.0/";
    private static final int MAX_CACHE_ENTRIES = 64;
    private static final int MAX_CURVE_POINTS = 64;
    private static final int FIT_CUBE_SIZE = 13;

    private static final String[] HSL_BANDS = {
        "Red", "Orange", "Yellow", "Green", "Aqua", "Blue", "Purple", "Magenta"
    };
    private static final float[] HSL_CENTERS = {
        0f, 30f, 60f, 120f, 180f, 240f, 275f, 315f
    };

    private static final HashMap<String, FilmLibrary.Look> CACHE = new HashMap<String, FilmLibrary.Look>();

    private XmpParser() {}

    public static synchronized void clearCache() {
        CACHE.clear();
    }

    public static synchronized FilmLibrary.Look loadCached(File file) throws IOException {
        if (file == null) throw new IOException("missing .xmp file");
        String key = file.getAbsolutePath() + "|" + file.length() + "|" + file.lastModified();
        FilmLibrary.Look cached = CACHE.get(key);
        if (cached != null) return cached;

        InputStream in = new BufferedInputStream(new FileInputStream(file), 8192);
        try {
            FilmLibrary.Look look = parse(in);
            if (CACHE.size() >= MAX_CACHE_ENTRIES) CACHE.clear();
            CACHE.put(key, look);
            return look;
        } finally {
            in.close();
        }
    }

    public static FilmLibrary.Look parse(InputStream in) throws IOException {
        ParsedXmp data = new ParsedXmp();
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
                        readDescriptionAttributes(parser, data);
                    } else if (descDepth > 0 && depth == descDepth + 1) {
                        if (isCrsTag(parser)) {
                            if ("ToneCurvePV2012".equals(local)) {
                                parseCurveSequence(parser, data.curveMaster);
                                depth--;
                            } else if ("ToneCurvePV2012Red".equals(local)) {
                                parseCurveSequence(parser, data.curveRed);
                                depth--;
                            } else if ("ToneCurvePV2012Green".equals(local)) {
                                parseCurveSequence(parser, data.curveGreen);
                                depth--;
                            } else if ("ToneCurvePV2012Blue".equals(local)) {
                                parseCurveSequence(parser, data.curveBlue);
                                depth--;
                            } else if ("ToneCurve".equals(local) && !data.curveMaster.hasPoints()) {
                                parseCurveSequence(parser, data.curveMaster);
                                depth--;
                            } else if ("ToneCurveRed".equals(local) && !data.curveRed.hasPoints()) {
                                parseCurveSequence(parser, data.curveRed);
                                depth--;
                            } else if ("ToneCurveGreen".equals(local) && !data.curveGreen.hasPoints()) {
                                parseCurveSequence(parser, data.curveGreen);
                                depth--;
                            } else if ("ToneCurveBlue".equals(local) && !data.curveBlue.hasPoints()) {
                                parseCurveSequence(parser, data.curveBlue);
                                depth--;
                            } else {
                                // Skip heavy blocks (MaskGroupBasedCorrections, History, Look, etc.)
                                skipSubtree(parser);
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
        return buildLook(data);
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

    private static void parseCurveSequence(XmlPullParser parser, CurveSpline out)
            throws XmlPullParserException, IOException {
        int subDepth = 1;
        while (subDepth > 0) {
            int next = parser.next();
            if (next == XmlPullParser.START_TAG) {
                subDepth++;
                if ("li".equals(localName(parser.getName()))) {
                    String text = readSimpleText(parser);
                    subDepth--;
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

    private static void parsePointPair(String text, CurveSpline out) {
        if (text == null || out.count >= MAX_CURVE_POINTS) return;
        int comma = text.indexOf(',');
        if (comma < 0) comma = text.indexOf(';');
        if (comma <= 0 || comma >= text.length() - 1) return;
        float x = parseFloatSafe(text.substring(0, comma).trim(), Float.NaN);
        float y = parseFloatSafe(text.substring(comma + 1).trim(), Float.NaN);
        if (Float.isNaN(x) || Float.isNaN(y)) return;
        out.add(clamp01(x / 255.0), clamp01(y / 255.0));
    }

    private static void readDescriptionAttributes(XmlPullParser parser, ParsedXmp d) {
        int n = parser.getAttributeCount();
        for (int i = 0; i < n; i++) {
            String ns = parser.getAttributeNamespace(i);
            String rawName = parser.getAttributeName(i);
            boolean crs = CRS_NS.equals(ns) || (rawName != null && rawName.startsWith("crs:"));
            if (!crs) continue;
            String key = localName(rawName);
            String val = parser.getAttributeValue(i);
            if (val == null || val.length() == 0) continue;

            if ("Exposure2012".equals(key)) {
                d.exposure = parseFloatSafe(val, d.exposure);
                d.hasExposure2012 = true;
            } else if ("Exposure".equals(key) && !d.hasExposure2012) {
                d.exposure = parseFloatSafe(val, d.exposure);
            } else if ("Contrast2012".equals(key)) {
                d.contrast = parseFloatSafe(val, d.contrast);
                d.hasContrast2012 = true;
            } else if ("Contrast".equals(key) && !d.hasContrast2012) {
                d.contrast = parseFloatSafe(val, d.contrast);
            } else if ("Highlights2012".equals(key)) d.highlights = parseFloatSafe(val, d.highlights);
            else if ("Shadows2012".equals(key)) d.shadows = parseFloatSafe(val, d.shadows);
            else if ("Whites2012".equals(key)) d.whites = parseFloatSafe(val, d.whites);
            else if ("Blacks2012".equals(key)) d.blacks = parseFloatSafe(val, d.blacks);
            else if ("ParametricShadows".equals(key)) d.paraShadows = parseFloatSafe(val, d.paraShadows);
            else if ("ParametricDarks".equals(key)) d.paraDarks = parseFloatSafe(val, d.paraDarks);
            else if ("ParametricLights".equals(key)) d.paraLights = parseFloatSafe(val, d.paraLights);
            else if ("ParametricHighlights".equals(key)) d.paraHighlights = parseFloatSafe(val, d.paraHighlights);
            else if ("ParametricShadowSplit".equals(key)) d.splitShadow = parseFloatSafe(val, d.splitShadow);
            else if ("ParametricMidtoneSplit".equals(key)) d.splitMid = parseFloatSafe(val, d.splitMid);
            else if ("ParametricHighlightSplit".equals(key)) d.splitHigh = parseFloatSafe(val, d.splitHigh);
            else if ("Saturation".equals(key)) d.saturation = parseFloatSafe(val, d.saturation);
            else if ("Vibrance".equals(key)) d.vibrance = parseFloatSafe(val, d.vibrance);
            else if ("ConvertToGrayscale".equals(key)) d.grayscale = "true".equalsIgnoreCase(val) || "1".equals(val);
            else if ("IncrementalTemperature".equals(key)) {
                d.incTemp = parseFloatSafe(val, d.incTemp);
                d.hasIncTemp = true;
            } else if ("Temperature".equals(key)) {
                d.absTemp = parseFloatSafe(val, d.absTemp);
                d.hasAbsTemp = true;
            } else if ("IncrementalTint".equals(key)) {
                d.incTint = parseFloatSafe(val, d.incTint);
                d.hasIncTint = true;
            } else if ("Tint".equals(key)) {
                d.tint = parseFloatSafe(val, d.tint);
                d.hasTint = true;
            } else if ("ShadowTint".equals(key)) d.calShadowTint = parseFloatSafe(val, d.calShadowTint);
            else if ("RedHue".equals(key)) d.calRHue = parseFloatSafe(val, d.calRHue);
            else if ("RedSaturation".equals(key)) d.calRSat = parseFloatSafe(val, d.calRSat);
            else if ("GreenHue".equals(key)) d.calGHue = parseFloatSafe(val, d.calGHue);
            else if ("GreenSaturation".equals(key)) d.calGSat = parseFloatSafe(val, d.calGSat);
            else if ("BlueHue".equals(key)) d.calBHue = parseFloatSafe(val, d.calBHue);
            else if ("BlueSaturation".equals(key)) d.calBSat = parseFloatSafe(val, d.calBSat);
            else if ("ColorGradeShadowHue".equals(key)) { d.cgShadowH = parseFloatSafe(val, d.cgShadowH); d.hasCgShadowH = true; }
            else if ("SplitToningShadowHue".equals(key) && !d.hasCgShadowH) d.cgShadowH = parseFloatSafe(val, d.cgShadowH);
            else if ("ColorGradeShadowSat".equals(key)) { d.cgShadowS = parseFloatSafe(val, d.cgShadowS); d.hasCgShadowS = true; }
            else if ("SplitToningShadowSaturation".equals(key) && !d.hasCgShadowS) d.cgShadowS = parseFloatSafe(val, d.cgShadowS);
            else if ("ColorGradeShadowLum".equals(key)) d.cgShadowL = parseFloatSafe(val, d.cgShadowL);
            else if ("ColorGradeMidtoneHue".equals(key)) d.cgMidH = parseFloatSafe(val, d.cgMidH);
            else if ("ColorGradeMidtoneSat".equals(key)) d.cgMidS = parseFloatSafe(val, d.cgMidS);
            else if ("ColorGradeMidtoneLum".equals(key)) d.cgMidL = parseFloatSafe(val, d.cgMidL);
            else if ("ColorGradeHighlightHue".equals(key)) { d.cgHighH = parseFloatSafe(val, d.cgHighH); d.hasCgHighH = true; }
            else if ("SplitToningHighlightHue".equals(key) && !d.hasCgHighH) d.cgHighH = parseFloatSafe(val, d.cgHighH);
            else if ("ColorGradeHighlightSat".equals(key)) { d.cgHighS = parseFloatSafe(val, d.cgHighS); d.hasCgHighS = true; }
            else if ("SplitToningHighlightSaturation".equals(key) && !d.hasCgHighS) d.cgHighS = parseFloatSafe(val, d.cgHighS);
            else if ("ColorGradeHighlightLum".equals(key)) d.cgHighL = parseFloatSafe(val, d.cgHighL);
            else if ("ColorGradeGlobalHue".equals(key)) d.cgGlobalH = parseFloatSafe(val, d.cgGlobalH);
            else if ("ColorGradeGlobalSat".equals(key)) d.cgGlobalS = parseFloatSafe(val, d.cgGlobalS);
            else if ("ColorGradeGlobalLum".equals(key)) d.cgGlobalL = parseFloatSafe(val, d.cgGlobalL);
            else if ("ColorGradeBlending".equals(key)) d.cgBlending = parseFloatSafe(val, d.cgBlending);
            else if ("ColorGradeBalance".equals(key)) { d.cgBalance = parseFloatSafe(val, d.cgBalance); d.hasCgBalance = true; }
            else if ("SplitToningBalance".equals(key) && !d.hasCgBalance) d.cgBalance = parseFloatSafe(val, d.cgBalance);
            else if (key.startsWith("HueAdjustment")) {
                int idx = bandIndex(key.substring(13));
                if (idx >= 0) d.hue[idx] = parseFloatSafe(val, 0f);
            } else if (key.startsWith("SaturationAdjustment")) {
                int idx = bandIndex(key.substring(20));
                if (idx >= 0) d.sat[idx] = parseFloatSafe(val, 0f);
            } else if (key.startsWith("LuminanceAdjustment")) {
                int idx = bandIndex(key.substring(19));
                if (idx >= 0) d.lum[idx] = parseFloatSafe(val, 0f);
            } else if (key.startsWith("GrayMixer")) {
                int idx = bandIndex(key.substring(9));
                if (idx >= 0) d.grayMixer[idx] = parseFloatSafe(val, 0f);
            }
        }
    }

    private static int bandIndex(String suffix) {
        for (int i = 0; i < HSL_BANDS.length; i++) {
            if (HSL_BANDS[i].equals(suffix)) return i;
        }
        return -1;
    }

    private static FilmLibrary.Look buildLook(ParsedXmp d) {
        d.curveMaster.buildSpline();
        d.curveRed.buildSpline();
        d.curveGreen.buildSpline();
        d.curveBlue.buildSpline();

        // Build compact 13^3 virtual 3D LUT using exact Lightroom/xmp_to_cube math
        // and fit (gamma, 3x3 matrix) through the weighted Decomposer.
        Cube cube = new Cube();
        cube.size = FIT_CUBE_SIZE;
        cube.data = new float[FIT_CUBE_SIZE * FIT_CUBE_SIZE * FIT_CUBE_SIZE * 3];

        // Relative WB/Tint: use Incremental* fully; clamp absolute Temperature/Tint gently
        // so preset-author camera WB metadata never nukes the Sony A7II's own white balance.
        double temp;
        if (d.hasIncTemp && d.incTemp != 0f) {
            temp = clamp(d.incTemp, -100.0, 100.0) / 100.0;
        } else if (d.hasAbsTemp) {
            temp = clamp((d.absTemp - 5500.0) / 45.0, -35.0, 35.0) / 100.0;
        } else {
            temp = 0.0;
        }
        double tint;
        if (d.hasIncTint && d.incTint != 0f) {
            tint = clamp(d.incTint, -100.0, 100.0) / 100.0;
        } else if (d.hasTint) {
            tint = clamp(d.tint, -25.0, 25.0) / 100.0;
        } else {
            tint = 0.0;
        }

        double exposure = clamp(d.exposure, -4.0, 4.0);
        double evGain = exposure != 0.0 ? Math.pow(2.0, exposure) : 1.0;
        double contrast = clamp(d.contrast, -100.0, 100.0) / 100.0;
        double highlights = clamp(d.highlights, -100.0, 100.0) / 100.0;
        double shadows = clamp(d.shadows, -100.0, 100.0) / 100.0;
        double whites = clamp(d.whites, -100.0, 100.0) / 100.0;
        double blacks = clamp(d.blacks, -100.0, 100.0) / 100.0;
        double paraSh = clamp(d.paraShadows, -100.0, 100.0) / 100.0;
        double paraDk = clamp(d.paraDarks, -100.0, 100.0) / 100.0;
        double paraLt = clamp(d.paraLights, -100.0, 100.0) / 100.0;
        double paraHi = clamp(d.paraHighlights, -100.0, 100.0) / 100.0;
        double splitSh = Math.max(0.05, d.splitShadow / 100.0);
        double splitMid = d.splitMid / 100.0;
        double splitHi = Math.min(0.95, d.splitHigh / 100.0);
        boolean hasPara = (paraSh != 0.0 || paraDk != 0.0 || paraLt != 0.0 || paraHi != 0.0);
        double satGlobal = clamp(d.saturation, -100.0, 100.0) / 100.0;
        double vibGlobal = clamp(d.vibrance, -100.0, 100.0) / 100.0;

        boolean hasCal = (d.calRHue != 0f || d.calRSat != 0f || d.calGHue != 0f
                || d.calGSat != 0f || d.calBHue != 0f || d.calBSat != 0f);
        boolean hasHsl = false;
        for (int i = 0; i < 8; i++) {
            if (d.hue[i] != 0f || d.sat[i] != 0f || d.lum[i] != 0f) {
                hasHsl = true;
                break;
            }
        }
        double cgShS = clamp(d.cgShadowS, 0.0, 100.0) / 100.0;
        double cgShL = clamp(d.cgShadowL, -100.0, 100.0) / 100.0;
        double cgMidS = clamp(d.cgMidS, 0.0, 100.0) / 100.0;
        double cgMidL = clamp(d.cgMidL, -100.0, 100.0) / 100.0;
        double cgHiS = clamp(d.cgHighS, 0.0, 100.0) / 100.0;
        double cgHiL = clamp(d.cgHighL, -100.0, 100.0) / 100.0;
        double cgGlS = clamp(d.cgGlobalS, 0.0, 100.0) / 100.0;
        double cgGlL = clamp(d.cgGlobalL, -100.0, 100.0) / 100.0;
        double cgBlend = clamp(d.cgBlending, 0.0, 100.0) / 100.0;
        double cgBal = clamp(d.cgBalance, -100.0, 100.0) / 100.0;
        boolean hasCg = (cgShS != 0.0 || cgShL != 0.0 || cgMidS != 0.0 || cgMidL != 0.0
                || cgHiS != 0.0 || cgHiL != 0.0 || cgGlS != 0.0 || cgGlL != 0.0);

        double[] hslBuf = new double[3];
        double[] rgbBuf = new double[3];
        double denom = (double) (FIT_CUBE_SIZE - 1);
        int p = 0;

        for (int bi = 0; bi < FIT_CUBE_SIZE; bi++) {
            double bIn = bi / denom;
            for (int gi = 0; gi < FIT_CUBE_SIZE; gi++) {
                double gIn = gi / denom;
                for (int ri = 0; ri < FIT_CUBE_SIZE; ri++) {
                    double rIn = ri / denom;

                    // 1. Linear-light Exposure + WB
                    double lr = srgbToLinear(rIn);
                    double lg = srgbToLinear(gIn);
                    double lb = srgbToLinear(bIn);
                    if (exposure != 0.0) {
                        lr *= evGain;
                        lg *= evGain;
                        lb *= evGain;
                    }
                    if (temp != 0.0 || tint != 0.0) {
                        lr *= 1.0 + 0.22 * temp + 0.08 * tint;
                        lg *= 1.0 - 0.14 * tint;
                        lb *= 1.0 - 0.24 * temp + 0.08 * tint;
                    }
                    if (d.calShadowTint != 0f) {
                        double lumaLin = 0.2126 * lr + 0.7152 * lg + 0.0722 * lb;
                        double shadW = Math.max(0.0, 1.0 - lumaLin * 3.0);
                        lg = Math.max(0.0, lg * (1.0 - 0.15 * (d.calShadowTint / 100.0) * shadW));
                    }
                    double r = linearToSrgb(lr);
                    double g = linearToSrgb(lg);
                    double b = linearToSrgb(lb);

                    // 2. Whites / Blacks / Highlights / Shadows / Contrast in display sRGB
                    if (whites != 0.0 || blacks != 0.0) {
                        double blkLift = 0.07 * blacks;
                        double whtGain = 1.0 + 0.14 * whites;
                        r = clamp01((r + blkLift) * whtGain);
                        g = clamp01((g + blkLift) * whtGain);
                        b = clamp01((b + blkLift) * whtGain);
                    }
                    if (shadows != 0.0 || highlights != 0.0) {
                        double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                        double shMask = Math.pow(1.0 - lum, 2.2) * (1.0 - 0.3 * (1.0 - lum));
                        double hiMask = Math.pow(lum, 2.2) * (1.0 - 0.3 * lum);
                        double shift = 0.26 * shadows * shMask + 0.26 * highlights * hiMask;
                        if (lum > 1e-6) {
                            double sc = clamp01(lum + shift) / lum;
                            r = clamp01(r * sc);
                            g = clamp01(g * sc);
                            b = clamp01(b * sc);
                        } else if (shift > 0.0) {
                            r = g = b = clamp01(shift);
                        }
                    }
                    if (contrast != 0.0) {
                        double k = 1.0 + 0.65 * contrast;
                        r = contrastCh(r, k);
                        g = contrastCh(g, k);
                        b = contrastCh(b, k);
                    }

                    // 3. Parametric + Point Tone Curves (Master + R/G/B)
                    if (hasPara) {
                        r = evalParametric(r, paraSh, paraDk, paraLt, paraHi, splitSh, splitMid, splitHi);
                        g = evalParametric(g, paraSh, paraDk, paraLt, paraHi, splitSh, splitMid, splitHi);
                        b = evalParametric(b, paraSh, paraDk, paraLt, paraHi, splitSh, splitMid, splitHi);
                    }
                    r = d.curveRed.eval(d.curveMaster.eval(r));
                    g = d.curveGreen.eval(d.curveMaster.eval(g));
                    b = d.curveBlue.eval(d.curveMaster.eval(b));

                    // 4. Camera Calibration primary hue/sat shifts
                    if (hasCal) {
                        rgbToHsl(r, g, b, hslBuf);
                        double h = hslBuf[0], s = hslBuf[1], l = hslBuf[2];
                        if (s > 1e-4) {
                            double wR = Math.max(0.0, 1.0 - hueDistDeg(h, 0.0) / 90.0);
                            double wG = Math.max(0.0, 1.0 - hueDistDeg(h, 120.0) / 90.0);
                            double wB = Math.max(0.0, 1.0 - hueDistDeg(h, 240.0) / 90.0);
                            h = wrap360(h + 24.0 * (wR * d.calRHue + wG * d.calGHue + wB * d.calBHue) / 100.0);
                            s = clamp01(s * (1.0 + 0.35 * (wR * d.calRSat + wG * d.calGSat + wB * d.calBSat) / 100.0));
                            hslToRgb(h, s, l, rgbBuf);
                            r = rgbBuf[0]; g = rgbBuf[1]; b = rgbBuf[2];
                        }
                    }

                    // 5. Grayscale mixer or 8-band HSL
                    if (d.grayscale) {
                        rgbToHsl(r, g, b, hslBuf);
                        double h = hslBuf[0], s = hslBuf[1];
                        double baseGray = 0.299 * r + 0.587 * g + 0.114 * b;
                        double mixDelta = 0.0;
                        for (int idx = 0; idx < 8; idx++) {
                            double dist = hueDistDeg(h, HSL_CENTERS[idx]);
                            if (dist < 45.0) {
                                mixDelta += (1.0 - dist / 45.0) * s * (d.grayMixer[idx] / 100.0);
                            }
                        }
                        double gv = clamp01(baseGray + 0.25 * mixDelta);
                        r = g = b = gv;
                    } else if (hasHsl) {
                        rgbToHsl(r, g, b, hslBuf);
                        double h = hslBuf[0], s = hslBuf[1], l = hslBuf[2];
                        if (s > 1e-4) {
                            double dh = 0.0, ds = 0.0, dl = 0.0;
                            for (int idx = 0; idx < 8; idx++) {
                                double dist = hueDistDeg(h, HSL_CENTERS[idx]);
                                if (dist < 45.0) {
                                    double w = 1.0 - dist / 45.0;
                                    dh += w * (d.hue[idx] / 100.0);
                                    ds += w * (d.sat[idx] / 100.0);
                                    dl += w * (d.lum[idx] / 100.0);
                                }
                            }
                            h = wrap360(h + 25.0 * dh);
                            s = clamp01(s * (1.0 + 0.65 * ds));
                            l = clamp01(l + 0.22 * dl * s * (1.0 - Math.abs(2.0 * l - 1.0)));
                            hslToRgb(h, s, l, rgbBuf);
                            r = rgbBuf[0]; g = rgbBuf[1]; b = rgbBuf[2];
                        }
                    }

                    // 6. Vibrance & Saturation
                    if (!d.grayscale && (vibGlobal != 0.0 || satGlobal != 0.0)) {
                        double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                        double satCur = Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
                        double satGain = Math.max(0.0, 1.0 + satGlobal + vibGlobal * (1.0 - satCur) * 0.75);
                        r = clamp01(lum + (r - lum) * satGain);
                        g = clamp01(lum + (g - lum) * satGain);
                        b = clamp01(lum + (b - lum) * satGain);
                    }

                    // 7. Color Grading / Split Toning
                    if (hasCg) {
                        double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                        double pivot = clamp(0.5 - 0.25 * cgBal, 0.15, 0.85);
                        double blendPow = 1.0 + (1.0 - cgBlend) * 1.6;
                        double wSh = Math.pow(clamp01((pivot - lum) / Math.max(0.05, pivot)), blendPow);
                        double wHi = Math.pow(clamp01((lum - pivot) / Math.max(0.05, 1.0 - pivot)), blendPow);
                        double wMid = clamp01(1.0 - wSh - wHi);
                        rgbBuf[0] = r; rgbBuf[1] = g; rgbBuf[2] = b;
                        applyGrade(rgbBuf, d.cgShadowH, cgShS, cgShL, wSh);
                        applyGrade(rgbBuf, d.cgMidH, cgMidS, cgMidL, wMid);
                        applyGrade(rgbBuf, d.cgHighH, cgHiS, cgHiL, wHi);
                        applyGrade(rgbBuf, d.cgGlobalH, cgGlS, cgGlL, 1.0);
                        r = rgbBuf[0]; g = rgbBuf[1]; b = rgbBuf[2];
                    }

                    cube.data[p++] = (float) r;
                    cube.data[p++] = (float) g;
                    cube.data[p++] = (float) b;
                }
            }
        }

        LutParams params = Decomposer.decompose(cube);
        FilmLibrary.Look look = new FilmLibrary.Look();
        System.arraycopy(params.gamma, 0, look.gamma, 0, 1024);
        System.arraycopy(params.matrix, 0, look.matrix, 0, 9);
        return look;
    }

    private static double evalParametric(double x, double pSh, double pDk, double pLt, double pHi,
                                         double sSh, double sMid, double sHi) {
        double wSh = Math.pow(Math.max(0.0, 1.0 - x / Math.max(0.05, sSh)), 1.6);
        double d1 = x - 0.5 * (sSh + sMid);
        double wDk = Math.exp(-(d1 * d1) / 0.045);
        double d2 = x - 0.5 * (sMid + sHi);
        double wLt = Math.exp(-(d2 * d2) / 0.045);
        double wHi = Math.pow(Math.max(0.0, (x - sHi) / Math.max(0.05, 1.0 - sHi)), 1.6);
        double env = Math.sin(Math.PI * clamp01(x));
        double delta = (pSh * wSh + pDk * wDk + pLt * wLt + pHi * wHi) * (0.18 * env + 0.06 * x * (1.0 - x));
        return clamp01(x + delta);
    }

    private static void applyGrade(double[] rgb, double hueDeg, double satAmt, double lumAmt, double weight) {
        if (weight <= 1e-5) return;
        if (lumAmt != 0.0) {
            double dl = 0.14 * lumAmt * weight;
            rgb[0] = clamp01(rgb[0] + dl);
            rgb[1] = clamp01(rgb[1] + dl);
            rgb[2] = clamp01(rgb[2] + dl);
        }
        if (satAmt > 1e-5) {
            double[] tint = new double[3];
            hslToRgb(hueDeg, 1.0, 0.5, tint);
            double tLum = 0.2126 * tint[0] + 0.7152 * tint[1] + 0.0722 * tint[2];
            double mix = 0.28 * satAmt * weight;
            rgb[0] = clamp01(rgb[0] + (tint[0] - tLum) * mix);
            rgb[1] = clamp01(rgb[1] + (tint[1] - tLum) * mix);
            rgb[2] = clamp01(rgb[2] + (tint[2] - tLum) * mix);
        }
    }

    private static double contrastCh(double v, double k) {
        if (v <= 0.0 || v >= 1.0) return clamp01(v);
        return v < 0.5 ? clamp01(0.5 * Math.pow(2.0 * v, k)) : clamp01(1.0 - 0.5 * Math.pow(2.0 * (1.0 - v), k));
    }

    private static double srgbToLinear(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double linearToSrgb(double c) {
        c = clamp01(c);
        return c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1.0 / 2.4) - 0.055;
    }

    private static double wrap360(double h) {
        h %= 360.0;
        return h < 0.0 ? h + 360.0 : h;
    }

    private static double hueDistDeg(double a, double b) {
        double d = Math.abs(wrap360(a - b));
        return d > 180.0 ? 360.0 - d : d;
    }

    private static void rgbToHsl(double r, double g, double b, double[] out) {
        double mx = Math.max(r, Math.max(g, b));
        double mn = Math.min(r, Math.min(g, b));
        double l = 0.5 * (mx + mn);
        double d = mx - mn;
        if (d < 1e-8) {
            out[0] = 0.0; out[1] = 0.0; out[2] = l;
            return;
        }
        double s = l > 0.5 ? d / (2.0 - mx - mn) : d / (mx + mn);
        double h;
        if (mx == r) h = ((g - b) / d) % 6.0;
        else if (mx == g) h = (b - r) / d + 2.0;
        else h = (r - g) / d + 4.0;
        out[0] = wrap360(h * 60.0);
        out[1] = clamp01(s);
        out[2] = clamp01(l);
    }

    private static double hue2rgb(double p, double q, double t) {
        t %= 1.0;
        if (t < 0.0) t += 1.0;
        if (t < 1.0 / 6.0) return p + (q - p) * 6.0 * t;
        if (t < 0.5) return q;
        if (t < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - t) * 6.0;
        return p;
    }

    private static void hslToRgb(double hDeg, double s, double l, double[] out) {
        if (s <= 1e-8) {
            out[0] = out[1] = out[2] = l;
            return;
        }
        double h = wrap360(hDeg) / 360.0;
        double q = l < 0.5 ? l * (1.0 + s) : l + s - l * s;
        double p = 2.0 * l - q;
        out[0] = clamp01(hue2rgb(p, q, h + 1.0 / 3.0));
        out[1] = clamp01(hue2rgb(p, q, h));
        out[2] = clamp01(hue2rgb(p, q, h - 1.0 / 3.0));
    }

    private static float parseFloatSafe(String s, float fallback) {
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double clamp01(double v) {
        return v < 0.0 ? 0.0 : v > 1.0 ? 1.0 : v;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    private static class ParsedXmp {
        float exposure, contrast, highlights, shadows, whites, blacks, saturation, vibrance;
        float paraShadows, paraDarks, paraLights, paraHighlights;
        float splitShadow = 25f, splitMid = 50f, splitHigh = 75f;
        boolean hasExposure2012, hasContrast2012, grayscale;
        float incTemp, absTemp, incTint, tint;
        boolean hasIncTemp, hasAbsTemp, hasIncTint, hasTint;
        float calShadowTint, calRHue, calRSat, calGHue, calGSat, calBHue, calBSat;
        float cgShadowH, cgShadowS, cgShadowL;
        float cgMidH, cgMidS, cgMidL;
        float cgHighH, cgHighS, cgHighL;
        float cgGlobalH, cgGlobalS, cgGlobalL;
        float cgBlending = 50f, cgBalance;
        boolean hasCgShadowH, hasCgShadowS, hasCgHighH, hasCgHighS, hasCgBalance;
        final float[] hue = new float[8];
        final float[] sat = new float[8];
        final float[] lum = new float[8];
        final float[] grayMixer = new float[8];
        final CurveSpline curveMaster = new CurveSpline();
        final CurveSpline curveRed = new CurveSpline();
        final CurveSpline curveGreen = new CurveSpline();
        final CurveSpline curveBlue = new CurveSpline();
    }

    /** Fritsch-Carlson monotone cubic Hermite spline matching Lightroom tone curves. */
    private static class CurveSpline {
        final double[] xs = new double[MAX_CURVE_POINTS];
        final double[] ys = new double[MAX_CURVE_POINTS];
        final double[] tan = new double[MAX_CURVE_POINTS];
        int count;
        boolean identity = true;

        boolean hasPoints() {
            return count >= 2;
        }

        void add(double x, double y) {
            if (count >= MAX_CURVE_POINTS) return;
            xs[count] = x;
            ys[count] = y;
            count++;
        }

        void buildSpline() {
            if (count < 2) { identity = true; return; }
            for (int i = 1; i < count; i++) {
                double kx = xs[i], ky = ys[i];
                int j = i - 1;
                while (j >= 0 && xs[j] > kx) {
                    xs[j + 1] = xs[j];
                    ys[j + 1] = ys[j];
                    j--;
                }
                xs[j + 1] = kx;
                ys[j + 1] = ky;
            }
            int w = 0;
            for (int i = 0; i < count; i++) {
                if (w > 0 && Math.abs(xs[i] - xs[w - 1]) < 1e-5) {
                    ys[w - 1] = ys[i];
                } else {
                    xs[w] = xs[i];
                    ys[w] = ys[i];
                    w++;
                }
            }
            count = w;
            if (count < 2 || (count == 2 && Math.abs(xs[0]) < 1e-4 && Math.abs(ys[0]) < 1e-4
                    && Math.abs(xs[1] - 1.0) < 1e-4 && Math.abs(ys[1] - 1.0) < 1e-4)) {
                identity = true;
                return;
            }
            identity = false;
            if (count == 2) return;

            double[] ms = new double[count - 1];
            for (int i = 0; i < count - 1; i++) {
                double dx = xs[i + 1] - xs[i];
                ms[i] = dx > 1e-8 ? (ys[i + 1] - ys[i]) / dx : 0.0;
            }
            tan[0] = ms[0];
            tan[count - 1] = ms[count - 2];
            for (int i = 1; i < count - 1; i++) {
                tan[i] = ms[i - 1] * ms[i] <= 0.0 ? 0.0 : 0.5 * (ms[i - 1] + ms[i]);
            }
            for (int i = 0; i < count - 1; i++) {
                if (Math.abs(ms[i]) < 1e-8) {
                    tan[i] = 0.0;
                    tan[i + 1] = 0.0;
                } else {
                    double a = tan[i] / ms[i];
                    double b = tan[i + 1] / ms[i];
                    double h = Math.sqrt(a * a + b * b);
                    if (h > 3.0) {
                        double t = 3.0 / h;
                        tan[i] = t * a * ms[i];
                        tan[i + 1] = t * b * ms[i];
                    }
                }
            }
        }

        double eval(double x) {
            if (identity) return x;
            x = clamp01(x);
            if (x <= xs[0]) return ys[0];
            if (x >= xs[count - 1]) return ys[count - 1];
            if (count == 2) {
                double dx = xs[1] - xs[0];
                return dx <= 1e-8 ? ys[0] : clamp01(ys[0] + (ys[1] - ys[0]) * (x - xs[0]) / dx);
            }
            int lo = 0, hi = count - 1;
            while (hi - lo > 1) {
                int mid = (lo + hi) >> 1;
                if (xs[mid] <= x) lo = mid;
                else hi = mid;
            }
            double h = xs[hi] - xs[lo];
            if (h <= 1e-8) return ys[lo];
            double t = (x - xs[lo]) / h;
            double t2 = t * t;
            double t3 = t2 * t;
            double h00 = 2.0 * t3 - 3.0 * t2 + 1.0;
            double h10 = t3 - 2.0 * t2 + t;
            double h01 = -2.0 * t3 + 3.0 * t2;
            double h11 = t3 - t2;
            return clamp01(h00 * ys[lo] + h10 * h * tan[lo] + h01 * ys[hi] + h11 * h * tan[hi]);
        }
    }
}
