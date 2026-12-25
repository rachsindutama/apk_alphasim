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
 * Lightweight Adobe Lightroom / Camera Raw (.xmp) parser for Sony Android 2.3.7 (API 10).
 * Reads only core global parameters from &lt;rdf:Description&gt; via XmlPullParser, skips heavy
 * mask/history/grain blocks to avoid GC churn, interpolates tone curves linearly, and caches
 * parsed FilmLibrary.Look instances in memory.
 */
public class XmpParser {
    private static final String CRS_NS = "http://ns.adobe.com/camera-raw-settings/1.0/";
    private static final int MAX_CACHE_ENTRIES = 64;
    private static final int MAX_CURVE_POINTS = 64;

    private static final String[] HSL_BANDS = {
        "Red", "Orange", "Yellow", "Green", "Aqua", "Blue", "Purple", "Magenta"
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
            } else if (key.startsWith("HueAdjustment")) {
                int idx = bandIndex(key.substring(13));
                if (idx >= 0) data.hue[idx] = parseFloatSafe(val, 0f);
            } else if (key.startsWith("SaturationAdjustment")) {
                int idx = bandIndex(key.substring(20));
                if (idx >= 0) data.sat[idx] = parseFloatSafe(val, 0f);
            } else if (key.startsWith("LuminanceAdjustment")) {
                int idx = bandIndex(key.substring(19));
                if (idx >= 0) data.lum[idx] = parseFloatSafe(val, 0f);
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
        data.curveMaster.finalizePoints();
        data.curveRed.finalizePoints();
        data.curveGreen.finalizePoints();
        data.curveBlue.finalizePoints();

        FilmLibrary.Look look = new FilmLibrary.Look();
        boolean hasMaster = data.curveMaster.hasCurve();
        boolean hasRed = data.curveRed.hasCurve();
        boolean hasGreen = data.curveGreen.hasCurve();
        boolean hasBlue = data.curveBlue.hasCurve();
        boolean hasRgbCurves = hasRed || hasGreen || hasBlue;

        double evGain = data.exposure != 0f ? Math.pow(2.0, clamp(data.exposure, -4.0, 4.0)) : 1.0;
        double contrastAmt = clamp(data.contrast, -100.0, 100.0) / 100.0;
        double hiAmt = clamp(data.highlights, -100.0, 100.0) / 100.0;
        double shAmt = clamp(data.shadows, -100.0, 100.0) / 100.0;
        double whAmt = clamp(data.whites, -100.0, 100.0) / 100.0;
        double blAmt = clamp(data.blacks, -100.0, 100.0) / 100.0;
        boolean hasTone = data.highlights != 0f || data.shadows != 0f || data.whites != 0f || data.blacks != 0f;

        for (int i = 0; i < 1024; i++) {
            double y = i / 1023.0;
            if (data.exposure != 0f) {
                double lin = Math.pow(y, 2.2) * evGain;
                y = lin <= 0.0 ? 0.0 : lin >= 1.0 ? 1.0 : Math.pow(lin, 1.0 / 2.2);
            }
            if (hasTone) {
                if (data.blacks != 0f || data.whites != 0f) {
                    y = clamp01((y + 0.06 * blAmt * (1.0 - y)) * (1.0 + 0.12 * whAmt * y));
                }
                if (data.shadows != 0f || data.highlights != 0f) {
                    double shMask = (1.0 - y) * (1.0 - y) * y * 2.5;
                    double hiMask = y * y * (1.0 - y) * 2.5;
                    y = clamp01(y + 0.18 * shAmt * shMask + 0.18 * hiAmt * hiMask);
                }
            }
            if (data.contrast != 0f) {
                y = clamp01(y - 0.14 * contrastAmt * Math.sin(2.0 * Math.PI * y));
            }
            if (hasMaster) {
                y = data.curveMaster.evalLinear((float) y);
            }
            if (hasRgbCurves) {
                double r = hasRed ? data.curveRed.evalLinear((float) y) : y;
                double g = hasGreen ? data.curveGreen.evalLinear((float) y) : y;
                double b = hasBlue ? data.curveBlue.evalLinear((float) y) : y;
                y = clamp01(0.2126 * r + 0.7152 * g + 0.0722 * b);
            }
            int gVal = (int) Math.round(y * 1023.0);
            look.gamma[i] = gVal < 0 ? 0 : gVal > 1023 ? 1023 : gVal;
        }

        // Build 3x3 colour matrix (identity = 1.0)
        double[] m = {
            1.0, 0.0, 0.0,
            0.0, 1.0, 0.0,
            0.0, 0.0, 1.0
        };

        // 1. Temperature / Tint gains
        double tempNorm = 0.0;
        if (data.hasIncTemp) {
            tempNorm = clamp(data.incTemp, -100.0, 100.0) / 100.0;
        } else if (data.hasAbsTemp) {
            if (Math.abs(data.absTemp) > 250.0) {
                tempNorm = clamp((data.absTemp - 5500.0) / 4500.0, -1.0, 1.0);
            } else {
                tempNorm = clamp(data.absTemp, -100.0, 100.0) / 100.0;
            }
        }
        double tintNorm = 0.0;
        if (data.hasIncTint) {
            tintNorm = clamp(data.incTint, -100.0, 100.0) / 100.0;
        } else if (data.hasTint) {
            tintNorm = clamp(data.tint, -100.0, 100.0) / 100.0;
        }

        if (tempNorm != 0.0 || tintNorm != 0.0) {
            double rGain = clamp(1.0 + 0.20 * tempNorm + 0.07 * tintNorm, 0.60, 1.45);
            double gGain = clamp(1.0 - 0.12 * tintNorm, 0.65, 1.40);
            double bGain = clamp(1.0 - 0.22 * tempNorm + 0.07 * tintNorm, 0.60, 1.45);
            scaleRow(m, 0, rGain);
            scaleRow(m, 1, gGain);
            scaleRow(m, 2, bGain);
        }

        // 2. Per-channel RGB curve relative balance (mid-weighted average)
        if (hasRgbCurves) {
            double rSample = hasRed ? sampleChannelGain(data.curveRed) : 0.5;
            double gSample = hasGreen ? sampleChannelGain(data.curveGreen) : 0.5;
            double bSample = hasBlue ? sampleChannelGain(data.curveBlue) : 0.5;
            double avg = Math.max(0.05, (rSample + gSample + bSample) / 3.0);
            scaleRow(m, 0, clamp(rSample / avg, 0.65, 1.45));
            scaleRow(m, 1, clamp(gSample / avg, 0.65, 1.45));
            scaleRow(m, 2, clamp(bSample / avg, 0.65, 1.45));
        }

        // 3. Aggregate 8-band HSL onto R, G, B primaries
        // Bands: 0:Red, 1:Orange, 2:Yellow, 3:Green, 4:Aqua, 5:Blue, 6:Purple, 7:Magenta
        double dLumR = (data.lum[0] + 0.6 * data.lum[1] + 0.4 * data.lum[7]) / 100.0;
        double dLumG = (data.lum[3] + 0.6 * data.lum[2] + 0.4 * data.lum[4]) / 100.0;
        double dLumB = (data.lum[5] + 0.5 * data.lum[4] + 0.5 * data.lum[6]) / 100.0;

        double dSatR = (data.sat[0] + 0.5 * data.sat[1] + 0.4 * data.sat[7]) / 100.0;
        double dSatG = (data.sat[3] + 0.5 * data.sat[2] + 0.4 * data.sat[4]) / 100.0;
        double dSatB = (data.sat[5] + 0.4 * data.sat[4] + 0.5 * data.sat[6]) / 100.0;

        double dHueR = (data.hue[0] + 0.6 * data.hue[1] + 0.3 * data.hue[7]) / 100.0;
        double dHueG = (data.hue[3] + 0.5 * data.hue[2] + 0.4 * data.hue[4]) / 100.0;
        double dHueB = (data.hue[5] + 0.4 * data.hue[4] + 0.5 * data.hue[6]) / 100.0;

        if (dLumR != 0.0 || dLumG != 0.0 || dLumB != 0.0
                || dSatR != 0.0 || dSatG != 0.0 || dSatB != 0.0
                || dHueR != 0.0 || dHueG != 0.0 || dHueB != 0.0) {
            double hR = clamp(0.18 * dHueR, -0.25, 0.25);
            double hG = clamp(0.18 * dHueG, -0.25, 0.25);
            double hB = clamp(0.18 * dHueB, -0.25, 0.25);
            double sR = clamp(0.22 * dSatR, -0.35, 0.35);
            double sG = clamp(0.22 * dSatG, -0.35, 0.35);
            double sB = clamp(0.22 * dSatB, -0.35, 0.35);
            double lR = clamp(1.0 + 0.25 * dLumR, 0.70, 1.35);
            double lG = clamp(1.0 + 0.25 * dLumG, 0.70, 1.35);
            double lB = clamp(1.0 + 0.25 * dLumB, 0.70, 1.35);

            double[] hsl = {
                lR * (1.0 + sR - Math.abs(hR) * 0.5), lR * (hR - 0.5 * sR),             lR * (-0.5 * sR),
                lG * (-0.5 * sG),                     lG * (1.0 + sG - Math.abs(hG) * 0.5), lG * (hG - 0.5 * sG),
                lB * (hB - 0.5 * sB),                 lB * (-0.5 * sB),                 lB * (1.0 + sB - Math.abs(hB) * 0.5)
            };
            // Normalize each row sum back to its target luminance lC
            normalizeRowSum(hsl, 0, lR);
            normalizeRowSum(hsl, 1, lG);
            normalizeRowSum(hsl, 2, lB);
            m = mul3x3(hsl, m);
        }

        // 4. Global Saturation / Vibrance / Grayscale
        if (data.grayscale) {
            double[] gray = {
                0.2126, 0.7152, 0.0722,
                0.2126, 0.7152, 0.0722,
                0.2126, 0.7152, 0.0722
            };
            m = mul3x3(gray, m);
        } else if (data.saturation != 0f || data.vibrance != 0f) {
            double s = clamp(1.0 + (data.saturation / 100.0) + 0.45 * (data.vibrance / 100.0), 0.0, 2.2);
            double lr = 0.2126, lg = 0.7152, lb = 0.0722;
            double[] satM = {
                lr * (1.0 - s) + s, lg * (1.0 - s),     lb * (1.0 - s),
                lr * (1.0 - s),     lg * (1.0 - s) + s, lb * (1.0 - s),
                lr * (1.0 - s),     lg * (1.0 - s),     lb * (1.0 - s) + s
            };
            m = mul3x3(satM, m);
        }

        for (int i = 0; i < 9; i++) {
            int fixed = (int) Math.round(m[i] * 1024.0);
            look.matrix[i] = fixed < -2048 ? -2048 : fixed > 3072 ? 3072 : fixed;
        }
        return look;
    }

    private static double sampleChannelGain(CurvePoints c) {
        return 0.25 * c.evalLinear(0.25f) + 0.50 * c.evalLinear(0.50f) + 0.25 * c.evalLinear(0.75f);
    }

    private static void scaleRow(double[] m, int row, double factor) {
        int off = row * 3;
        m[off] *= factor;
        m[off + 1] *= factor;
        m[off + 2] *= factor;
    }

    private static void normalizeRowSum(double[] m, int row, double targetSum) {
        int off = row * 3;
        double sum = m[off] + m[off + 1] + m[off + 2];
        if (Math.abs(sum) > 1e-6) {
            double k = targetSum / sum;
            m[off] *= k;
            m[off + 1] *= k;
            m[off + 2] *= k;
        }
    }

    private static double[] mul3x3(double[] a, double[] b) {
        double[] c = new double[9];
        for (int r = 0; r < 3; r++) {
            for (int col = 0; col < 3; col++) {
                c[r * 3 + col] = a[r * 3] * b[col]
                        + a[r * 3 + 1] * b[3 + col]
                        + a[r * 3 + 2] * b[6 + col];
            }
        }
        return c;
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
        boolean hasExposure2012, hasContrast2012, grayscale;
        float incTemp, absTemp, incTint, tint;
        boolean hasIncTemp, hasAbsTemp, hasIncTint, hasTint;
        final float[] hue = new float[8];
        final float[] sat = new float[8];
        final float[] lum = new float[8];
        final CurvePoints curveMaster = new CurvePoints();
        final CurvePoints curveRed = new CurvePoints();
        final CurvePoints curveGreen = new CurvePoints();
        final CurvePoints curveBlue = new CurvePoints();
    }

    private static class CurvePoints {
        final float[] xs = new float[MAX_CURVE_POINTS];
        final float[] ys = new float[MAX_CURVE_POINTS];
        int count;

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
            // Deduplicate identical X coordinates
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

        /** Lightweight piecewise-linear interpolation over sorted control points. */
        double evalLinear(float x) {
            if (count < 2) return x;
            if (x <= xs[0]) return ys[0];
            if (x >= xs[count - 1]) return ys[count - 1];
            int lo = 0;
            int hi = count - 1;
            while (hi - lo > 1) {
                int mid = (lo + hi) >> 1;
                if (xs[mid] <= x) lo = mid;
                else hi = mid;
            }
            float dx = xs[hi] - xs[lo];
            if (dx <= 1e-6f) return ys[lo];
            float t = (x - xs[lo]) / dx;
            return clamp01(ys[lo] + t * (ys[hi] - ys[lo]));
        }
    }
}

