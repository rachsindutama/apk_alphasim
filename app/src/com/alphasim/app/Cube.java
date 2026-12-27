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
    public float[] domainMin = {0f, 0f, 0f};
    public float[] domainMax = {1f, 1f, 1f};

    public static Cube load(File f) throws IOException {
        Cube c = new Cube();
        BufferedReader br = new BufferedReader(new FileReader(f), 64 * 1024);
        try {
            float[] buf = null;
            int origSize = 0;
            int outSize = 0;
            int totalOrig = 0;
            boolean subsample = false;
            boolean[] keepAxis = null;
            int entryIdx = 0;
            int n = 0;
            float[] triple = new float[3];
            String line;
            while ((line = br.readLine()) != null) {
                int hash = line.indexOf('#');
                if (hash >= 0) line = line.substring(0, hash);
                line = line.trim();
                if (line.length() == 0) continue;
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
                        keep = keepAxis[r] && keepAxis[g] && keepAxis[b];
                    }
                    entryIdx++;
                    if (keep && parseTriple(line, triple) && n + 3 <= buf.length) {
                        buf[n++] = clamp01(triple[0]);
                        buf[n++] = clamp01(triple[1]);
                        buf[n++] = clamp01(triple[2]);
                    }
                    if (entryIdx >= totalOrig) break; // Ignore trailing #64BLOB / binary metadata
                    continue;
                }
                String upper = line.toUpperCase();
                if (upper.startsWith("LUT_3D_SIZE") || upper.startsWith("LUT_SIZE")) {
                    String[] parts = upper.split("\\s+");
                    if (parts.length < 2) throw new IOException("bad cube: missing LUT_3D_SIZE value");
                    origSize = Integer.parseInt(parts[1].trim());
                    if (origSize < 2 || origSize > 65) {
                        throw new IOException("LUT size " + origSize + " is too big, use up to 65 point LUT");
                    }
                    subsample = origSize > 33;
                    outSize = subsample ? 33 : origSize;
                    if (subsample) {
                        keepAxis = buildKeepMask(origSize, outSize);
                    }
                    totalOrig = origSize * origSize * origSize;
                    c.size = outSize;
                    buf = new float[outSize * outSize * outSize * 3];
                } else if (upper.startsWith("DOMAIN_MIN")) {
                    String rest = line.substring(10).trim();
                    if (parseTriple(rest, triple)) {
                        c.domainMin[0] = triple[0];
                        c.domainMin[1] = triple[1];
                        c.domainMin[2] = triple[2];
                    }
                } else if (upper.startsWith("DOMAIN_MAX")) {
                    String rest = line.substring(10).trim();
                    if (parseTriple(rest, triple)) {
                        c.domainMax[0] = triple[0];
                        c.domainMax[1] = triple[1];
                        c.domainMax[2] = triple[2];
                    }
                } else if (upper.startsWith("LUT_1D_SIZE")) {
                    throw new IOException("1D LUTs aren't supported");
                }
                // TITLE and other keywords are ignored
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

    /** Builds a boolean mask selecting exactly outSize evenly spaced indices across 0..origSize-1. */
    private static boolean[] buildKeepMask(int origSize, int outSize) {
        boolean[] keep = new boolean[origSize];
        int last = -1;
        int picked = 0;
        for (int i = 0; i < outSize; i++) {
            int idx = Math.round(i * (origSize - 1) / (float) (outSize - 1));
            if (idx <= last) idx = last + 1;
            if (idx >= origSize) idx = origSize - 1;
            keep[idx] = true;
            last = idx;
            picked++;
        }
        // Guarantee endpoints and exact count
        if (!keep[0]) keep[0] = true;
        if (!keep[origSize - 1]) keep[origSize - 1] = true;
        if (picked != outSize) {
            int count = 0;
            for (int i = 0; i < origSize; i++) if (keep[i]) count++;
            for (int i = 1; i < origSize - 1 && count < outSize; i++) {
                if (!keep[i]) {
                    keep[i] = true;
                    count++;
                }
            }
            for (int i = origSize - 2; i >= 1 && count > outSize; i--) {
                if (keep[i]) {
                    keep[i] = false;
                    count--;
                }
            }
        }
        return keep;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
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

    /** Trilinear sampling. X: input points, length N*3 (0..1); out: length N*3 (clamped 0..1). */
    public void sample(float[] X, float[] out) {
        int s = size;
        float max = s - 1;
        float minR = domainMin[0], spanR = domainMax[0] - minR;
        float minG = domainMin[1], spanG = domainMax[1] - minG;
        float minB = domainMin[2], spanB = domainMax[2] - minB;
        float invR = Math.abs(spanR) > 1e-6f ? 1f / spanR : 1f;
        float invG = Math.abs(spanG) > 1e-6f ? 1f / spanG : 1f;
        float invB = Math.abs(spanB) > 1e-6f ? 1f / spanB : 1f;
        for (int i = 0; i < X.length; i += 3) {
            float r = (X[i] - minR) * invR * max;
            float g = (X[i + 1] - minG) * invG * max;
            float b = (X[i + 2] - minB) * invB * max;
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
            out[i] = clamp01(acc0);
            out[i + 1] = clamp01(acc1);
            out[i + 2] = clamp01(acc2);
        }
    }
}
