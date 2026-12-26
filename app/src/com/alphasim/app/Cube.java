// Based on OpenMemoriesLUT by Pichuworks (MIT), see tools/LICENSE-OpenMemoriesLUT.txt
package com.alphasim.app;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;

/**
 * Reads a .cube 3D LUT and samples it with trilinear interpolation.
 * In a .cube file red changes fastest: flat index = (b * size + g) * size + r.
 */
public class Cube {
    public int size;
    public float[] data; // size³ * 3, index(r, g, b) = ((b * size + g) * size + r) * 3
    public float domainMinR = 0f, domainMinG = 0f, domainMinB = 0f;
    public float domainMaxR = 1f, domainMaxG = 1f, domainMaxB = 1f;

    public static Cube load(File f) throws IOException {
        Cube c = new Cube();
        BufferedReader br = new BufferedReader(new FileReader(f), 64 * 1024);
        try {
            float[] buf = null;
            int origSize = 0;
            int outSize = 0;
            int totalOrig = 0;
            boolean subsample = false;
            boolean oddEnd = false;
            int entryIdx = 0;
            int n = 0;
            float[] triple = new float[3];
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.length() == 0 || line.charAt(0) == '#') continue;
                char first = line.charAt(0);
                if ((first >= '0' && first <= '9') || first == '-' || first == '.' || first == '+') {
                    if (buf == null) throw new IOException("values before LUT_3D_SIZE");
                    if (entryIdx >= totalOrig) break;
                    boolean keep = true;
                    if (subsample) {
                        int r = entryIdx % origSize;
                        int t = entryIdx / origSize;
                        int g = t % origSize;
                        int b = t / origSize;
                        int lastOrig = origSize - 1;
                        keep = ((r == lastOrig) || ((r & 1) == 0 && (oddEnd || r < lastOrig - 1)))
                                && ((g == lastOrig) || ((g & 1) == 0 && (oddEnd || g < lastOrig - 1)))
                                && ((b == lastOrig) || ((b & 1) == 0 && (oddEnd || b < lastOrig - 1)));
                    }
                    entryIdx++;
                    if (keep && parseTriple(line, triple) && n + 3 <= buf.length) {
                        buf[n++] = triple[0];
                        buf[n++] = triple[1];
                        buf[n++] = triple[2];
                    }
                    if (entryIdx >= totalOrig) break; // Ignore trailing #64BLOB / binary metadata
                    continue;
                }
                String upper = line.toUpperCase();
                if (upper.startsWith("LUT_3D_SIZE") || upper.startsWith("LUT_SIZE")) {
                    String[] parts = upper.split("\\s+");
                    if (parts.length < 2) throw new IOException("bad cube size line: " + line);
                    origSize = Integer.parseInt(parts[1]);
                    if (origSize < 2 || origSize > 65) throw new IOException("LUT size " + origSize + " is too big, use up to 65 point LUT");
                    subsample = origSize > 33;
                    oddEnd = (origSize & 1) == 1;
                    outSize = subsample ? (origSize + 1) / 2 : origSize;
                    totalOrig = origSize * origSize * origSize;
                    c.size = outSize;
                    buf = new float[outSize * outSize * outSize * 3];
                } else if (upper.startsWith("DOMAIN_MIN")) {
                    String[] parts = line.split("\\s+");
                    if (parts.length >= 4) {
                        c.domainMinR = Float.parseFloat(parts[1]);
                        c.domainMinG = Float.parseFloat(parts[2]);
                        c.domainMinB = Float.parseFloat(parts[3]);
                    }
                } else if (upper.startsWith("DOMAIN_MAX")) {
                    String[] parts = line.split("\\s+");
                    if (parts.length >= 4) {
                        c.domainMaxR = Float.parseFloat(parts[1]);
                        c.domainMaxG = Float.parseFloat(parts[2]);
                        c.domainMaxB = Float.parseFloat(parts[3]);
                    }
                } else if (upper.startsWith("LUT_1D_SIZE")) {
                    throw new IOException("1D LUTs aren't supported");
                }
                // TITLE, DOMAIN_MIN/MAX and other keywords are ignored
            }
            if (buf == null || n != buf.length) {
                throw new IOException("bad cube: size=" + origSize + " out=" + outSize + " values=" + n / 3);
            }
            c.data = buf;
            return c;
        } finally {
            br.close();
        }
    }

    /** Zero-allocation fast parser for three whitespace-separated floats. */
    private static boolean parseTriple(String line, float[] out) {
        int i = 0, len = line.length();
        for (int k = 0; k < 3; k++) {
            while (i < len && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
            int start = i;
            while (i < len && line.charAt(i) != ' ' && line.charAt(i) != '\t') i++;
            if (start == i) return false;
            float v = parseFastFloat(line, start, i);
            if (Float.isNaN(v)) return false;
            out[k] = v;
        }
        return true;
    }

    private static float parseFastFloat(String s, int start, int end) {
        boolean neg = false;
        int i = start;
        char c = s.charAt(i);
        if (c == '-') {
            neg = true;
            i++;
        } else if (c == '+') {
            i++;
        }
        if (i >= end) return Float.NaN;
        long intPart = 0;
        boolean sawDigit = false;
        while (i < end) {
            c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                intPart = intPart * 10 + (c - '0');
                sawDigit = true;
                i++;
            } else {
                break;
            }
        }
        double frac = 0.0;
        double div = 1.0;
        if (i < end && s.charAt(i) == '.') {
            i++;
            while (i < end) {
                c = s.charAt(i);
                if (c >= '0' && c <= '9') {
                    if (div < 1e9) {
                        frac = frac * 10.0 + (c - '0');
                        div *= 10.0;
                    }
                    sawDigit = true;
                    i++;
                } else {
                    break;
                }
            }
        }
        if (!sawDigit) return Float.NaN;
        if (i < end) {
            try {
                return Float.parseFloat(s.substring(start, end));
            } catch (NumberFormatException e) {
                return Float.NaN;
            }
        }
        double res = intPart + (frac / div);
        return (float) (neg ? -res : res);
    }

    /** Trilinear sampling. X: input points, length N*3 (0..1); out: length N*3. */
    public void sample(float[] X, float[] out) {
        int s = size;
        float max = s - 1;
        float spanR = domainMaxR - domainMinR;
        float spanG = domainMaxG - domainMinG;
        float spanB = domainMaxB - domainMinB;
        if (Math.abs(spanR) < 1e-6f) spanR = 1f;
        if (Math.abs(spanG) < 1e-6f) spanG = 1f;
        if (Math.abs(spanB) < 1e-6f) spanB = 1f;
        boolean defaultDomain = (domainMinR == 0f && domainMinG == 0f && domainMinB == 0f
                && domainMaxR == 1f && domainMaxG == 1f && domainMaxB == 1f);
        for (int i = 0; i < X.length; i += 3) {
            float ir = defaultDomain ? X[i] : (X[i] - domainMinR) / spanR;
            float ig = defaultDomain ? X[i + 1] : (X[i + 1] - domainMinG) / spanG;
            float ib = defaultDomain ? X[i + 2] : (X[i + 2] - domainMinB) / spanB;
            float r = ir * max, g = ig * max, b = ib * max;
            if (r < 0) r = 0; else if (r > max) r = max;
            if (g < 0) g = 0; else if (g > max) g = max;
            if (b < 0) b = 0; else if (b > max) b = max;
            int r0 = (int) r, g0 = (int) g, b0 = (int) b;
            if (r0 >= s - 1) r0 = s - 2;
            if (g0 >= s - 1) g0 = s - 2;
            if (b0 >= s - 1) b0 = s - 2;
            float fr = r - r0, fg = g - g0, fb = b - b0;
            float acc0 = 0, acc1 = 0, acc2 = 0;
            for (int corner = 0; corner < 8; corner++) {
                int dr = (corner >> 2) & 1, dg = (corner >> 1) & 1, db = corner & 1;
                float w = (dr == 1 ? fr : 1 - fr) * (dg == 1 ? fg : 1 - fg) * (db == 1 ? fb : 1 - fb);
                int idx = (((b0 + db) * s + (g0 + dg)) * s + (r0 + dr)) * 3;
                acc0 += w * data[idx];
                acc1 += w * data[idx + 1];
                acc2 += w * data[idx + 2];
            }
            out[i] = acc0;
            out[i + 1] = acc1;
            out[i + 2] = acc2;
        }
    }
}
