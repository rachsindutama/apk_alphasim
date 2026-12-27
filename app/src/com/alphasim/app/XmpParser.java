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
 * Accurate Adobe Lightroom / Camera Raw (.xmp) parser for Sony Android 2.3.7 (API 10).
 *
 * Mirrors tools/xmp_to_cube.py's colour & tone pipeline (monotone cubic Hermite splines,
 * linear-light Exposure & WB, Whites/Blacks/Highlights/Shadows, Contrast, Parametric curves,
 * Camera Calibration primaries, 8-band HSL / GrayMixer, Vibrance/Saturation, and Color Grading /
 * Split Toning), samples a 12³ RGB grid, and decomposes it with photo-weighted ALS into Sony's
 * native tone curve + 3x3 colour matrix pipeline.
 */
public class XmpParser {
    private static final String CRS_NS = "http://ns.adobe.com/camera-raw-settings/1.0/";
    private static final int MAX_CACHE_ENTRIES = 64;
    private static final int MAX_CURVE_POINTS = 64;
    private static final int SAMPLE_GRID = 12;
    private static final int DECOMP_ITERS = 16;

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
        if (file == null) {
            throw new IOException("missing .xmp file");
        }
        String key = file.getAbsolutePath() + "|" + file.length() + "|" + file.lastModified();
        FilmLibrary.Look cached = CACHE.get(key);
        if (cached != null) return cached;

        InputStream in = new BufferedInputStream(new FileInputStream(file), 8192);
        try {
            FilmLibrary.Look look = parse(in);
            if (CACHE.size() >= MAX_CACHE_ENTRIES) {
                CACHE.clear();
            }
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
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    String local = localName(parser.getName());
                    if ("Description".equals(local)) {
                        readDescriptionAttributes(parser, data);
                    } else if (isSkippedHeavyTag(local)) {
                        skipSubtree(parser);
                    } else if (isCrsTag(parser)) {
                        if ("ToneCurvePV2012".equals(local)) {
                            parseCurveSequence(parser, data.curveMaster, true);
                        } else if ("ToneCurvePV2012Red".equals(local)) {
                            parseCurveSequence(parser, data.curveRed, true);
                        } else if ("ToneCurvePV2012Green".equals(local)) {
                            parseCurveSequence(parser, data.curveGreen, true);
                        } else if ("ToneCurvePV2012Blue".equals(local)) {
                            parseCurveSequence(parser, data.curveBlue, true);
                        } else if ("ToneCurve".equals(local)) {
                            if (!data.curveMaster.hasPoints()) parseCurveSequence(parser, data.curveMaster, false);
                            else skipSubtree(parser);
                        } else if ("ToneCurveRed".equals(local)) {
                            if (!data.curveRed.hasPoints()) parseCurveSequence(parser, data.curveRed, false);
                            else skipSubtree(parser);
                        } else if ("ToneCurveGreen".equals(local)) {
                            if (!data.curveGreen.hasPoints()) parseCurveSequence(parser, data.curveGreen, false);
                            else skipSubtree(parser);
                        } else if ("ToneCurveBlue".equals(local)) {
                            if (!data.curveBlue.hasPoints()) parseCurveSequence(parser, data.curveBlue, false);
                            else skipSubtree(parser);
                        }
                        // Note: <crs:Look> and <crs:Parameters> are intentionally traversed so
                        // modern Lightroom CC / Classic presets storing sliders inside Look/Parameters work!
                    }
                }
                event = parser.next();
            }
        } catch (XmlPullParserException e) {
            throw new IOException("bad xmp: " + e.getMessage());
        }
        return buildLook(data);
    }

    private static boolean isSkippedHeavyTag(String local) {
        return "MaskGroupBasedCorrections".equals(local)
                || "CircularGradientBasedCorrections".equals(local)
                || "GradientBasedCorrections".equals(local)
                || "PaintBasedCorrections".equals(local)
                || "RetouchAreas".equals(local)
                || "History".equals(local)
                || "Thumbnails".equals(local)
                || "RedEyeInfo".equals(local);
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

    private static void parseCurveSequence(XmlPullParser parser, CurvePoints out, boolean overwrite)
            throws XmlPullParserException, IOException {
        if (overwrite) out.reset();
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

    private static void readDescriptionAttributes(XmlPullParser parser, ParsedXmp data) {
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
            } else if ("SplitToningShadowHue".equals(key) && !data.hasCgShadowH) {
                data.cgShadowH = parseFloatSafe(val, data.cgShadowH);
            } else if ("ColorGradeShadowSat".equals(key)) {
                data.cgShadowS = parseFloatSafe(val, data.cgShadowS);
                data.hasCgShadowS = true;
            } else if ("SplitToningShadowSaturation".equals(key) && !data.hasCgShadowS) {
                data.cgShadowS = parseFloatSafe(val, data.cgShadowS);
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
            } else if ("SplitToningHighlightHue".equals(key) && !data.hasCgHighH) {
                data.cgHighH = parseFloatSafe(val, data.cgHighH);
            } else if ("ColorGradeHighlightSat".equals(key)) {
                data.cgHighS = parseFloatSafe(val, data.cgHighS);
                data.hasCgHighS = true;
            } else if ("SplitToningHighlightSaturation".equals(key) && !data.hasCgHighS) {
                data.cgHighS = parseFloatSafe(val, data.cgHighS);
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
    }

    private static int bandIndex(String suffix) {
        for (int i = 0; i < HSL_BANDS.length; i++) {
            if (HSL_BANDS[i].equals(suffix)) return i;
        }
        return -1;
    }

    private static FilmLibrary.Look buildLook(ParsedXmp data) {
        data.prepare();
        int n = SAMPLE_GRID * SAMPLE_GRID * SAMPLE_GRID;
        float[] X = new float[n * 3];
        float[] L = new float[n * 3];
        float[] tmp = new float[3];
        float denom = (float) (SAMPLE_GRID - 1);
        int p = 0;
        for (int ri = 0; ri < SAMPLE_GRID; ri++) {
            float r = ri / denom;
            for (int gi = 0; gi < SAMPLE_GRID; gi++) {
                float gg = gi / denom;
                for (int bi = 0; bi < SAMPLE_GRID; bi++) {
                    float b = bi / denom;
                    X[p] = r;
                    X[p + 1] = gg;
                    X[p + 2] = b;
                    data.applyPixel(r, gg, b, tmp);
                    L[p] = tmp[0];
                    L[p + 1] = tmp[1];
                    L[p + 2] = tmp[2];
                    p += 3;
                }
            }
        }

        LutParams params = Decomposer.decomposeFromSamples(X, L, SAMPLE_GRID, DECOMP_ITERS, true, null, 0);
        FilmLibrary.Look look = new FilmLibrary.Look();
        System.arraycopy(params.gamma, 0, look.gamma, 0, 1024);
        System.arraycopy(params.matrix, 0, look.matrix, 0, 9);
        return look;
    }

    private static double srgbToLinear(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double linearToSrgb(double c) {
        c = clamp01(c);
        return c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1.0 / 2.4) - 0.055;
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
        h = (h * 60.0) % 360.0;
        if (h < 0.0) h += 360.0;
        out[0] = h;
        out[1] = clamp01(s);
        out[2] = clamp01(l);
    }

    private static double hue2rgb(double p, double q, double t) {
        if (t < 0.0) t += 1.0;
        else if (t > 1.0) t -= 1.0;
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
        double h = ((hDeg % 360.0) + 360.0) % 360.0 / 360.0;
        double q = l < 0.5 ? l * (1.0 + s) : l + s - l * s;
        double p = 2.0 * l - q;
        out[0] = clamp01(hue2rgb(p, q, h + 1.0 / 3.0));
        out[1] = clamp01(hue2rgb(p, q, h));
        out[2] = clamp01(hue2rgb(p, q, h - 1.0 / 3.0));
    }

    private static double hueDistDeg(double a, double b) {
        double d = Math.abs(((a - b) % 360.0 + 360.0) % 360.0);
        return d > 180.0 ? 360.0 - d : d;
    }

    private static double contrastChannel(double v, double k) {
        if (v <= 0.0 || v >= 1.0) return clamp01(v);
        double s = v < 0.5 ? 0.5 * Math.pow(2.0 * v, k) : 1.0 - 0.5 * Math.pow(2.0 * (1.0 - v), k);
        return clamp01(s);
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

    private static class ParsedXmp {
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

        // Precomputed normalized scalars for fast zero-allocation 12³ grid sampling
        double tempN, tintN, evGain, contrastN, contrastK;
        double hiN, shN, whN, blN, satN, vibN;
        double pSh, pDk, pLt, pHi, spSh, spMid, spHi;
        double cShTint, cRH, cRS, cGH, cGS, cBH, cBS;
        double gShH, gShS, gShL, gMidH, gMidS, gMidL, gHiH, gHiS, gHiL, gGlH, gGlS, gGlL;
        double gPivot, gBlendPow;
        boolean hasPara, hasCal, hasHsl, hasGrade;
        boolean hasMaster, hasR, hasG, hasB;
        final double[] hslH = new double[8];
        final double[] hslS = new double[8];
        final double[] hslL = new double[8];
        final double[] grayM = new double[8];
        final double[] hslTmp = new double[3];
        final double[] rgbTmp = new double[3];
        final double[] tintTmp = new double[3];
        final double[] gShRgb = new double[3];
        final double[] gMidRgb = new double[3];
        final double[] gHiRgb = new double[3];
        final double[] gGlRgb = new double[3];
        double gShLum, gMidLum, gHiLum, gGlLum;

        void prepare() {
            double incT = hasIncTemp ? incTemp : 0.0;
            if (incT == 0.0 && hasAbsTemp) {
                incT = clamp((absTemp - 5500.0) / 45.0, -100.0, 100.0);
            }
            tempN = incT / 100.0;

            double incTn = hasIncTint ? incTint : 0.0;
            if (incTn == 0.0 && hasTint) {
                incTn = clamp(tint, -100.0, 100.0);
            }
            tintN = incTn / 100.0;

            evGain = exposure != 0f ? Math.pow(2.0, clamp(exposure, -4.0, 4.0)) : 1.0;
            contrastN = clamp(contrast, -100.0, 100.0) / 100.0;
            contrastK = 1.0 + 0.65 * contrastN;
            hiN = clamp(highlights, -100.0, 100.0) / 100.0;
            shN = clamp(shadows, -100.0, 100.0) / 100.0;
            whN = clamp(whites, -100.0, 100.0) / 100.0;
            blN = clamp(blacks, -100.0, 100.0) / 100.0;
            satN = clamp(saturation, -100.0, 100.0) / 100.0;
            vibN = clamp(vibrance, -100.0, 100.0) / 100.0;

            pSh = clamp(paraShadows, -100.0, 100.0) / 100.0;
            pDk = clamp(paraDarks, -100.0, 100.0) / 100.0;
            pLt = clamp(paraLights, -100.0, 100.0) / 100.0;
            pHi = clamp(paraHighlights, -100.0, 100.0) / 100.0;
            spSh = clamp(splitShadow, 1.0, 99.0) / 100.0;
            spMid = clamp(splitMid, 1.0, 99.0) / 100.0;
            spHi = clamp(splitHigh, 1.0, 99.0) / 100.0;
            hasPara = pSh != 0.0 || pDk != 0.0 || pLt != 0.0 || pHi != 0.0;

            curveMaster.finalizePoints();
            curveRed.finalizePoints();
            curveGreen.finalizePoints();
            curveBlue.finalizePoints();
            hasMaster = curveMaster.hasCurve();
            hasR = curveRed.hasCurve();
            hasG = curveGreen.hasCurve();
            hasB = curveBlue.hasCurve();

            cShTint = clamp(calShadowTint, -100.0, 100.0) / 100.0;
            cRH = clamp(calRHue, -100.0, 100.0) / 100.0;
            cRS = clamp(calRSat, -100.0, 100.0) / 100.0;
            cGH = clamp(calGHue, -100.0, 100.0) / 100.0;
            cGS = clamp(calGSat, -100.0, 100.0) / 100.0;
            cBH = clamp(calBHue, -100.0, 100.0) / 100.0;
            cBS = clamp(calBSat, -100.0, 100.0) / 100.0;
            hasCal = cRH != 0.0 || cRS != 0.0 || cGH != 0.0 || cGS != 0.0 || cBH != 0.0 || cBS != 0.0;

            hasHsl = false;
            for (int i = 0; i < 8; i++) {
                hslH[i] = clamp(hue[i], -100.0, 100.0) / 100.0;
                hslS[i] = clamp(sat[i], -100.0, 100.0) / 100.0;
                hslL[i] = clamp(lum[i], -100.0, 100.0) / 100.0;
                grayM[i] = clamp(grayMixer[i], -100.0, 100.0) / 100.0;
                if (hslH[i] != 0.0 || hslS[i] != 0.0 || hslL[i] != 0.0) hasHsl = true;
            }

            gShH = cgShadowH; gShS = clamp(cgShadowS, 0.0, 100.0) / 100.0; gShL = clamp(cgShadowL, -100.0, 100.0) / 100.0;
            gMidH = cgMidH; gMidS = clamp(cgMidS, 0.0, 100.0) / 100.0; gMidL = clamp(cgMidL, -100.0, 100.0) / 100.0;
            gHiH = cgHighH; gHiS = clamp(cgHighS, 0.0, 100.0) / 100.0; gHiL = clamp(cgHighL, -100.0, 100.0) / 100.0;
            gGlH = cgGlobalH; gGlS = clamp(cgGlobalS, 0.0, 100.0) / 100.0; gGlL = clamp(cgGlobalL, -100.0, 100.0) / 100.0;
            double blending = clamp(cgBlending, 0.0, 100.0) / 100.0;
            double balance = clamp(cgBalance, -100.0, 100.0) / 100.0;
            gPivot = clamp(0.5 - 0.25 * balance, 0.15, 0.85);
            gBlendPow = 1.0 + (1.0 - blending) * 1.6;
            hasGrade = gShS != 0.0 || gShL != 0.0 || gMidS != 0.0 || gMidL != 0.0
                    || gHiS != 0.0 || gHiL != 0.0 || gGlS != 0.0 || gGlL != 0.0;
            if (hasGrade) {
                hslToRgb(gShH, 1.0, 0.5, gShRgb); gShLum = 0.2126 * gShRgb[0] + 0.7152 * gShRgb[1] + 0.0722 * gShRgb[2];
                hslToRgb(gMidH, 1.0, 0.5, gMidRgb); gMidLum = 0.2126 * gMidRgb[0] + 0.7152 * gMidRgb[1] + 0.0722 * gMidRgb[2];
                hslToRgb(gHiH, 1.0, 0.5, gHiRgb); gHiLum = 0.2126 * gHiRgb[0] + 0.7152 * gHiRgb[1] + 0.0722 * gHiRgb[2];
                hslToRgb(gGlH, 1.0, 0.5, gGlRgb); gGlLum = 0.2126 * gGlRgb[0] + 0.7152 * gGlRgb[1] + 0.0722 * gGlRgb[2];
            }
        }

        private double parametricCurve(double x) {
            if (!hasPara) return x;
            double wShad = Math.pow(Math.max(0.0, 1.0 - x / Math.max(0.05, spSh)), 1.6);
            double dDark = x - 0.5 * (spSh + spMid);
            double wDark = Math.exp(-(dDark * dDark) / 0.045);
            double dLight = x - 0.5 * (spMid + spHi);
            double wLight = Math.exp(-(dLight * dLight) / 0.045);
            double wHigh = Math.pow(Math.max(0.0, (x - spHi) / Math.max(0.05, 1.0 - spHi)), 1.6);
            double env = Math.sin(Math.PI * clamp01(x));
            double delta = (pSh * wShad + pDk * wDark + pLt * wLight + pHi * wHigh)
                    * (0.18 * env + 0.06 * x * (1.0 - x));
            return clamp01(x + delta);
        }

        private void applyGrade(double[] rgb, double[] tintRgb, double tintLum, double satAmt, double lumAmt, double weight) {
            if (weight <= 1e-5) return;
            if (lumAmt != 0.0) {
                double deltaL = 0.14 * lumAmt * weight;
                rgb[0] = clamp01(rgb[0] + deltaL);
                rgb[1] = clamp01(rgb[1] + deltaL);
                rgb[2] = clamp01(rgb[2] + deltaL);
            }
            if (satAmt > 1e-5) {
                double mix = 0.28 * satAmt * weight;
                rgb[0] = clamp01(rgb[0] + (tintRgb[0] - tintLum) * mix);
                rgb[1] = clamp01(rgb[1] + (tintRgb[1] - tintLum) * mix);
                rgb[2] = clamp01(rgb[2] + (tintRgb[2] - tintLum) * mix);
            }
        }

        void applyPixel(float rIn, float gIn, float bIn, float[] out) {
            // 1. Linear-light Exposure + White Balance + Shadow Tint
            double r, g, b;
            if (evGain != 1.0 || tempN != 0.0 || tintN != 0.0 || cShTint != 0.0) {
                double lr = srgbToLinear(rIn);
                double lg = srgbToLinear(gIn);
                double lb = srgbToLinear(bIn);
                if (evGain != 1.0) {
                    lr *= evGain;
                    lg *= evGain;
                    lb *= evGain;
                }
                if (tempN != 0.0 || tintN != 0.0) {
                    lr *= 1.0 + 0.22 * tempN + 0.08 * tintN;
                    lg *= 1.0 - 0.14 * tintN;
                    lb *= 1.0 - 0.24 * tempN + 0.08 * tintN;
                }
                if (cShTint != 0.0) {
                    double lumaLin = 0.2126 * lr + 0.7152 * lg + 0.0722 * lb;
                    double shadW = Math.max(0.0, 1.0 - lumaLin * 3.0);
                    lg = Math.max(0.0, lg * (1.0 - 0.15 * cShTint * shadW));
                }
                r = linearToSrgb(lr);
                g = linearToSrgb(lg);
                b = linearToSrgb(lb);
            } else {
                r = rIn;
                g = gIn;
                b = bIn;
            }

            // 2. Whites / Blacks / Highlights / Shadows / Contrast in display sRGB
            if (whN != 0.0 || blN != 0.0) {
                double blkLift = 0.07 * blN;
                double whtGain = 1.0 + 0.14 * whN;
                r = clamp01((r + blkLift) * whtGain);
                g = clamp01((g + blkLift) * whtGain);
                b = clamp01((b + blkLift) * whtGain);
            }

            if (shN != 0.0 || hiN != 0.0) {
                double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                double shadMask = Math.pow(1.0 - lum, 2.2) * (1.0 - 0.3 * (1.0 - lum));
                double highMask = Math.pow(lum, 2.2) * (1.0 - 0.3 * lum);
                double shift = 0.26 * shN * shadMask + 0.26 * hiN * highMask;
                if (lum > 1e-6) {
                    double sc = clamp01(lum + shift) / lum;
                    r = clamp01(r * sc);
                    g = clamp01(g * sc);
                    b = clamp01(b * sc);
                } else if (shift > 0.0) {
                    r = g = b = clamp01(shift);
                }
            }

            if (contrastN != 0.0) {
                r = contrastChannel(r, contrastK);
                g = contrastChannel(g, contrastK);
                b = contrastChannel(b, contrastK);
            }

            // 3. Parametric + Point Tone Curves (Master + R/G/B)
            if (hasPara) {
                r = parametricCurve(r);
                g = parametricCurve(g);
                b = parametricCurve(b);
            }
            if (hasMaster) {
                r = curveMaster.eval(r);
                g = curveMaster.eval(g);
                b = curveMaster.eval(b);
            }
            if (hasR) r = curveRed.eval(r);
            if (hasG) g = curveGreen.eval(g);
            if (hasB) b = curveBlue.eval(b);

            // 4. Camera Calibration primary hue/sat shifts
            if (hasCal) {
                rgbToHsl(r, g, b, hslTmp);
                double h = hslTmp[0], s = hslTmp[1], l = hslTmp[2];
                if (s > 1e-4) {
                    double wR = Math.max(0.0, 1.0 - hueDistDeg(h, 0.0) / 90.0);
                    double wG = Math.max(0.0, 1.0 - hueDistDeg(h, 120.0) / 90.0);
                    double wB = Math.max(0.0, 1.0 - hueDistDeg(h, 240.0) / 90.0);
                    h = ((h + 24.0 * (wR * cRH + wG * cGH + wB * cBH)) % 360.0 + 360.0) % 360.0;
                    s = clamp01(s * (1.0 + 0.35 * (wR * cRS + wG * cGS + wB * cBS)));
                    hslToRgb(h, s, l, rgbTmp);
                    r = rgbTmp[0]; g = rgbTmp[1]; b = rgbTmp[2];
                }
            }

            // 5. HSL 8-band mixer (or Grayscale + GrayMixer)
            if (grayscale) {
                rgbToHsl(r, g, b, hslTmp);
                double h = hslTmp[0], s = hslTmp[1];
                double baseGray = 0.299 * r + 0.587 * g + 0.114 * b;
                double mixDelta = 0.0;
                for (int idx = 0; idx < 8; idx++) {
                    double d = hueDistDeg(h, HSL_CENTERS[idx]);
                    if (d < 45.0) {
                        mixDelta += (1.0 - d / 45.0) * s * grayM[idx];
                    }
                }
                double gv = clamp01(baseGray + 0.25 * mixDelta);
                r = g = b = gv;
            } else if (hasHsl) {
                rgbToHsl(r, g, b, hslTmp);
                double h = hslTmp[0], s = hslTmp[1], l = hslTmp[2];
                if (s > 1e-4) {
                    double dh = 0.0, ds = 0.0, dl = 0.0;
                    for (int idx = 0; idx < 8; idx++) {
                        double d = hueDistDeg(h, HSL_CENTERS[idx]);
                        if (d < 45.0) {
                            double w = 1.0 - d / 45.0;
                            dh += w * hslH[idx];
                            ds += w * hslS[idx];
                            dl += w * hslL[idx];
                        }
                    }
                    h = ((h + 25.0 * dh) % 360.0 + 360.0) % 360.0;
                    s = clamp01(s * (1.0 + 0.65 * ds));
                    l = clamp01(l + 0.22 * dl * s * (1.0 - Math.abs(2.0 * l - 1.0)));
                    hslToRgb(h, s, l, rgbTmp);
                    r = rgbTmp[0]; g = rgbTmp[1]; b = rgbTmp[2];
                }
            }

            // 6. Vibrance & Saturation
            if (!grayscale && (vibN != 0.0 || satN != 0.0)) {
                double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                double mx = Math.max(r, Math.max(g, b));
                double mn = Math.min(r, Math.min(g, b));
                double satCur = mx - mn;
                double vibGain = vibN * (1.0 - satCur) * 0.75;
                double satGain = Math.max(0.0, 1.0 + satN + vibGain);
                r = clamp01(lum + (r - lum) * satGain);
                g = clamp01(lum + (g - lum) * satGain);
                b = clamp01(lum + (b - lum) * satGain);
            }

            // 7. Color Grading / Split Toning
            if (hasGrade) {
                double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                double wSh = Math.pow(clamp01((gPivot - lum) / Math.max(0.05, gPivot)), gBlendPow);
                double wHi = Math.pow(clamp01((lum - gPivot) / Math.max(0.05, 1.0 - gPivot)), gBlendPow);
                double wMid = clamp01(1.0 - wSh - wHi);
                tintTmp[0] = r; tintTmp[1] = g; tintTmp[2] = b;
                applyGrade(tintTmp, gShRgb, gShLum, gShS, gShL, wSh);
                applyGrade(tintTmp, gMidRgb, gMidLum, gMidS, gMidL, wMid);
                applyGrade(tintTmp, gHiRgb, gHiLum, gHiS, gHiL, wHi);
                applyGrade(tintTmp, gGlRgb, gGlLum, gGlS, gGlL, 1.0);
                r = tintTmp[0]; g = tintTmp[1]; b = tintTmp[2];
            }

            out[0] = (float) r;
            out[1] = (float) g;
            out[2] = (float) b;
        }
    }

    private static class CurvePoints {
        final float[] xs = new float[MAX_CURVE_POINTS];
        final float[] ys = new float[MAX_CURVE_POINTS];
        final double[] tangents = new double[MAX_CURVE_POINTS];
        int count;

        void reset() {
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
            // Small insertion sort by X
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
            // Deduplicate identical X coordinates (keeping the last y)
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
            if (count < 2) return;

            // Fritsch-Carlson monotone cubic Hermite tangents (matches tools/xmp_to_cube.py)
            if (count == 2) {
                double dx = xs[1] - xs[0];
                double slope = dx > 1e-8 ? (ys[1] - ys[0]) / dx : 1.0;
                tangents[0] = slope;
                tangents[1] = slope;
                return;
            }
            double[] ms = new double[count - 1];
            for (int i = 0; i < count - 1; i++) {
                double dx = xs[i + 1] - xs[i];
                ms[i] = dx > 1e-8 ? (ys[i + 1] - ys[i]) / dx : 0.0;
            }
            tangents[0] = ms[0];
            tangents[count - 1] = ms[count - 2];
            for (int i = 1; i < count - 1; i++) {
                tangents[i] = (ms[i - 1] * ms[i] <= 0.0) ? 0.0 : 0.5 * (ms[i - 1] + ms[i]);
            }
            for (int i = 0; i < count - 1; i++) {
                if (Math.abs(ms[i]) < 1e-8) {
                    tangents[i] = 0.0;
                    tangents[i + 1] = 0.0;
                } else {
                    double alpha = tangents[i] / ms[i];
                    double beta = tangents[i + 1] / ms[i];
                    double h = Math.hypot(alpha, beta);
                    if (h > 3.0) {
                        double t = 3.0 / h;
                        tangents[i] = t * alpha * ms[i];
                        tangents[i + 1] = t * beta * ms[i];
                    }
                }
            }
        }

        boolean hasCurve() {
            if (count < 2) return false;
            if (count == 2 && Math.abs(xs[0]) < 1e-4f && Math.abs(ys[0]) < 1e-4f
                    && Math.abs(xs[1] - 1f) < 1e-4f && Math.abs(ys[1] - 1f) < 1e-4f) {
                return false;
            }
            return true;
        }

        /** Evaluates the Fritsch-Carlson monotone cubic Hermite spline in [0, 1]. */
        double eval(double x) {
            if (count < 2) return x;
            x = clamp01(x);
            if (x <= xs[0]) return ys[0];
            if (x >= xs[count - 1]) return ys[count - 1];
            int lo = 0;
            int hi = count - 1;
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
            return clamp01(h00 * ys[lo] + h10 * h * tangents[lo] + h01 * ys[hi] + h11 * h * tangents[hi]);
        }
    }
}
