package com.alphasim.app;

import android.graphics.Bitmap;

/**
 * Dependency-free ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1..6, up to 106 UTF-8 bytes).
 * Compatible with Android 2.3.7 (API 10). Produces crisp RGB_565 bitmaps for fast low-memory rendering on Sony A7II.
 */
public final class QrCode {
    private static final int[] TOTAL_DATA_BYTES = {0, 16, 28, 44, 64, 86, 108};
    private static final int[] EC_BYTES_PER_BLOCK = {0, 10, 16, 26, 18, 24, 16};
    private static final int[] NUM_BLOCKS = {0, 1, 1, 1, 2, 2, 4};
    private static final int[][] ALIGN_POS = {
            {},
            {},
            {6, 18},
            {6, 22},
            {6, 26},
            {6, 30},
            {6, 34}
    };

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = x;
            GF_LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11D;
        }
        for (int i = 255; i < 512; i++) {
            GF_EXP[i] = GF_EXP[i - 255];
        }
    }

    private QrCode() {}

    /** Builds standard WPA Wi-Fi auto-join QR payload. */
    public static String wifiPayload(String ssid, String password) {
        return "WIFI:T:WPA;S:" + escapeWifi(ssid) + ";P:" + escapeWifi(password) + ";;";
    }

    private static String escapeWifi(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == ';' || c == ',' || c == ':') sb.append('\\');
            sb.append(c);
        }
        return sb.toString();
    }

    /** Encodes text into a square boolean module matrix (true = black). */
    public static boolean[][] encode(String text) {
        byte[] bytes;
        try {
            bytes = (text == null ? "" : text).getBytes("UTF-8");
        } catch (Exception e) {
            bytes = new byte[0];
        }
        int ver = 0;
        for (int v = 1; v <= 6; v++) {
            int maxPayload = TOTAL_DATA_BYTES[v] - 2; // 4-bit mode + 8-bit length + 4-bit terminator = 16 bits
            if (bytes.length <= maxPayload) {
                ver = v;
                break;
            }
        }
        if (ver == 0) {
            throw new IllegalArgumentException("QR text too long: " + bytes.length + " bytes (max 106)");
        }

        byte[] dataCodewords = buildDataCodewords(bytes, TOTAL_DATA_BYTES[ver]);
        byte[] allCodewords = interleaveWithEc(dataCodewords, ver);
        int size = 17 + ver * 4;
        boolean[][] isFunc = new boolean[size][size];
        boolean[][] base = new boolean[size][size];

        drawFunctionPatterns(base, isFunc, ver, size);
        drawDataBits(base, isFunc, allCodewords, size);

        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] bestMatrix = null;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] cand = new boolean[size][size];
            for (int r = 0; r < size; r++) {
                System.arraycopy(base[r], 0, cand[r], 0, size);
            }
            applyMask(cand, isFunc, mask, size);
            drawFormatBits(cand, mask, size);
            int p = computePenalty(cand, size);
            if (p < bestPenalty) {
                bestPenalty = p;
                bestMask = mask;
                bestMatrix = cand;
            }
        }
        return bestMatrix != null ? bestMatrix : base;
    }

    /** Renders text as a crisp RGB_565 QR Bitmap with a 4-module white quiet zone. */
    public static Bitmap renderBitmap(String text, int targetPx) {
        boolean[][] mat = encode(text);
        int n = mat.length;
        int quiet = 4;
        int totalMods = n + quiet * 2;
        int scale = Math.max(1, targetPx / totalMods);
        int imgSize = totalMods * scale;
        int[] pixels = new int[imgSize * imgSize];
        int white = 0xFFFFFFFF;
        int black = 0xFF000000;
        for (int i = 0; i < pixels.length; i++) pixels[i] = white;
        for (int r = 0; r < n; r++) {
            int y0 = (r + quiet) * scale;
            for (int c = 0; c < n; c++) {
                if (!mat[r][c]) continue;
                int x0 = (c + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int rowOff = (y0 + dy) * imgSize + x0;
                    for (int dx = 0; dx < scale; dx++) {
                        pixels[rowOff + dx] = black;
                    }
                }
            }
        }
        return Bitmap.createBitmap(pixels, imgSize, imgSize, Bitmap.Config.RGB_565);
    }

    private static byte[] buildDataCodewords(byte[] payload, int capacityBytes) {
        int[] bits = new int[capacityBytes * 8];
        int pos = 0;
        // Byte mode indicator: 0100
        pos = appendBits(bits, pos, 0b0100, 4);
        // Character count indicator (8 bits for versions 1..9)
        pos = appendBits(bits, pos, payload.length, 8);
        for (byte b : payload) {
            pos = appendBits(bits, pos, b & 0xFF, 8);
        }
        // Terminator (up to 4 zero bits)
        int term = Math.min(4, bits.length - pos);
        pos += term;
        // Pad to byte boundary
        while ((pos & 7) != 0 && pos < bits.length) pos++;
        byte[] out = new byte[capacityBytes];
        for (int i = 0; i < pos / 8; i++) {
            int v = 0;
            for (int b = 0; b < 8; b++) v = (v << 1) | bits[i * 8 + b];
            out[i] = (byte) v;
        }
        int padIdx = 0;
        for (int i = pos / 8; i < capacityBytes; i++) {
            out[i] = (byte) ((padIdx++ & 1) == 0 ? 0xEC : 0x11);
        }
        return out;
    }

    private static int appendBits(int[] bits, int pos, int value, int count) {
        for (int i = count - 1; i >= 0 && pos < bits.length; i--) {
            bits[pos++] = (value >>> i) & 1;
        }
        return pos;
    }

    private static byte[] interleaveWithEc(byte[] data, int ver) {
        int numBlocks = NUM_BLOCKS[ver];
        int ecLen = EC_BYTES_PER_BLOCK[ver];
        int blockLen = data.length / numBlocks;
        byte[][] dataBlocks = new byte[numBlocks][blockLen];
        byte[][] ecBlocks = new byte[numBlocks][ecLen];
        int[] gen = rsGenerator(ecLen);
        for (int b = 0; b < numBlocks; b++) {
            System.arraycopy(data, b * blockLen, dataBlocks[b], 0, blockLen);
            ecBlocks[b] = rsComputeRemainder(dataBlocks[b], gen, ecLen);
        }
        byte[] out = new byte[data.length + numBlocks * ecLen];
        int idx = 0;
        for (int i = 0; i < blockLen; i++) {
            for (int b = 0; b < numBlocks; b++) out[idx++] = dataBlocks[b][i];
        }
        for (int i = 0; i < ecLen; i++) {
            for (int b = 0; b < numBlocks; b++) out[idx++] = ecBlocks[b][i];
        }
        return out;
    }

    private static int gfMul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return GF_EXP[GF_LOG[a] + GF_LOG[b]];
    }

    private static int[] rsGenerator(int degree) {
        int[] poly = new int[degree + 1];
        poly[0] = 1;
        int curDeg = 0;
        for (int i = 0; i < degree; i++) {
            int root = GF_EXP[i];
            for (int j = curDeg; j >= 0; j--) {
                poly[j + 1] ^= gfMul(poly[j], root);
            }
            curDeg++;
        }
        return poly;
    }

    private static byte[] rsComputeRemainder(byte[] data, int[] gen, int ecLen) {
        int[] rem = new int[ecLen];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecLen - 1);
            rem[ecLen - 1] = 0;
            if (factor != 0) {
                for (int i = 0; i < ecLen; i++) {
                    rem[i] ^= gfMul(gen[i + 1], factor);
                }
            }
        }
        byte[] out = new byte[ecLen];
        for (int i = 0; i < ecLen; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static void drawFunctionPatterns(boolean[][] m, boolean[][] f, int ver, int size) {
        drawFinder(m, f, 0, 0, size);
        drawFinder(m, f, 0, size - 7, size);
        drawFinder(m, f, size - 7, 0, size);

        // Timing patterns
        for (int i = 8; i < size - 8; i++) {
            boolean dark = (i & 1) == 0;
            setFunc(m, f, 6, i, dark);
            setFunc(m, f, i, 6, dark);
        }

        // Alignment patterns (Versions 2..6)
        int[] ap = ALIGN_POS[ver];
        for (int ay : ap) {
            for (int ax : ap) {
                if ((ay == 6 && ax == 6) || (ay == 6 && ax == size - 7) || (ay == size - 7 && ax == 6)) continue;
                drawAlignment(m, f, ay, ax);
            }
        }

        // Dark module
        setFunc(m, f, 4 * ver + 9, 8, true);

        // Reserve format info areas
        for (int i = 0; i <= 8; i++) {
            if (!f[8][i]) setFunc(m, f, 8, i, false);
            if (!f[i][8]) setFunc(m, f, i, 8, false);
        }
        for (int i = 0; i < 8; i++) {
            setFunc(m, f, 8, size - 1 - i, false);
        }
        for (int i = 0; i < 7; i++) {
            setFunc(m, f, size - 1 - i, 8, false);
        }
    }

    private static void drawFinder(boolean[][] m, boolean[][] f, int top, int left, int size) {
        for (int dy = -1; dy <= 7; dy++) {
            int r = top + dy;
            if (r < 0 || r >= size) continue;
            for (int dx = -1; dx <= 7; dx++) {
                int c = left + dx;
                if (c < 0 || c >= size) continue;
                int dist = Math.max(Math.abs(dy - 3), Math.abs(dx - 3));
                boolean dark = (dist == 0 || dist == 1 || dist == 3);
                setFunc(m, f, r, c, dark);
            }
        }
    }

    private static void drawAlignment(boolean[][] m, boolean[][] f, int cr, int cc) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int dist = Math.max(Math.abs(dy), Math.abs(dx));
                setFunc(m, f, cr + dy, cc + dx, dist != 1);
            }
        }
    }

    private static void setFunc(boolean[][] m, boolean[][] f, int r, int c, boolean dark) {
        m[r][c] = dark;
        f[r][c] = true;
    }

    private static void drawDataBits(boolean[][] m, boolean[][] f, byte[] data, int size) {
        int bitIdx = 0;
        int totalBits = data.length * 8;
        int dir = -1;
        for (int col = size - 1; col >= 1; col -= 2) {
            if (col == 6) col--;
            for (int step = 0; step < size; step++) {
                int r = (dir < 0) ? (size - 1 - step) : step;
                for (int dx = 0; dx < 2; dx++) {
                    int c = col - dx;
                    if (f[r][c]) continue;
                    boolean dark = false;
                    if (bitIdx < totalBits) {
                        dark = (((data[bitIdx >>> 3] & 0xFF) >>> (7 - (bitIdx & 7))) & 1) != 0;
                        bitIdx++;
                    }
                    m[r][c] = dark;
                }
            }
            dir = -dir;
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] f, int mask, int size) {
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (f[r][c]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = ((r + c) & 1) == 0; break;
                    case 1: invert = (r & 1) == 0; break;
                    case 2: invert = (c % 3) == 0; break;
                    case 3: invert = ((r + c) % 3) == 0; break;
                    case 4: invert = (((r / 2) + (c / 3)) & 1) == 0; break;
                    case 5: invert = (((r * c) & 1) + ((r * c) % 3)) == 0; break;
                    case 6: invert = ((((r * c) & 1) + ((r * c) % 3)) & 1) == 0; break;
                    default: invert = ((((r + c) & 1) + ((r * c) % 3)) & 1) == 0; break;
                }
                if (invert) m[r][c] = !m[r][c];
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, int mask, int size) {
        // ECC Level M indicator = 00
        int data = (0b00 << 3) | (mask & 7);
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;

        // First copy (around top-left finder): MSB (bit 14) at (8,0) .. LSB (bit 0) at (0,8)
        for (int i = 0; i <= 5; i++) m[8][i] = getBit(bits, 14 - i);
        m[8][7] = getBit(bits, 8);
        m[8][8] = getBit(bits, 7);
        m[7][8] = getBit(bits, 6);
        for (int i = 9; i < 15; i++) m[14 - i][8] = getBit(bits, 14 - i);

        // Second copy: bottom-left (size-1,8)=bit14 .. (size-7,8)=bit8, top-right (8,size-8)=bit7 .. (8,size-1)=bit0
        for (int i = 0; i < 7; i++) m[size - 1 - i][8] = getBit(bits, 14 - i);
        for (int i = 0; i < 8; i++) m[8][size - 8 + i] = getBit(bits, 7 - i);
    }

    private static boolean getBit(int val, int i) {
        return ((val >>> i) & 1) != 0;
    }

    private static int computePenalty(boolean[][] m, int size) {
        int penalty = 0;
        // Rule 1: runs of 5+ same-color modules
        for (int r = 0; r < size; r++) {
            int run = 1;
            for (int c = 1; c < size; c++) {
                if (m[r][c] == m[r][c - 1]) {
                    run++;
                } else {
                    if (run >= 5) penalty += 3 + (run - 5);
                    run = 1;
                }
            }
            if (run >= 5) penalty += 3 + (run - 5);
        }
        for (int c = 0; c < size; c++) {
            int run = 1;
            for (int r = 1; r < size; r++) {
                if (m[r][c] == m[r - 1][c]) {
                    run++;
                } else {
                    if (run >= 5) penalty += 3 + (run - 5);
                    run = 1;
                }
            }
            if (run >= 5) penalty += 3 + (run - 5);
        }
        // Rule 2: 2x2 blocks
        for (int r = 0; r < size - 1; r++) {
            for (int c = 0; c < size - 1; c++) {
                boolean v = m[r][c];
                if (v == m[r][c + 1] && v == m[r + 1][c] && v == m[r + 1][c + 1]) penalty += 3;
            }
        }
        // Rule 4: dark ratio balance
        int dark = 0;
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (m[r][c]) dark++;
            }
        }
        int total = size * size;
        int pctDiff = Math.abs(dark * 100 / total - 50) / 5;
        penalty += pctDiff * 10;
        return penalty;
    }
}
