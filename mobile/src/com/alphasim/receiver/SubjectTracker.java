package com.alphasim.receiver;

import android.graphics.Bitmap;

/**
 * Fast, zero-dependency, GC-minimal visual subject tracker for Live View frames.
 * Uses multi-scale coarse-to-fine Normalized Cross-Correlation (luminance),
 * opponent-color similarity (R-G, B-Y), velocity prediction, anchor-guarded
 * template adaptation, and shallow-DOF defocus resilience (< 2.5 ms/frame).
 */
public class SubjectTracker {
    public static final int STATE_IDLE = 0;
    public static final int STATE_LOCKED = 1;
    public static final int STATE_SEARCHING = 2;
    public static final int STATE_LOST = 3;

    public static class Result {
        public final int state;
        public final float nx;
        public final float ny;
        public final float score;
        public final float scale;
        public final boolean defocused;
        public final float velNx;
        public final float velNy;

        Result(int state, float nx, float ny, float score, float scale, boolean defocused, float velNx, float velNy) {
            this.state = state;
            this.nx = nx;
            this.ny = ny;
            this.score = score;
            this.scale = scale;
            this.defocused = defocused;
            this.velNx = velNx;
            this.velNy = velNy;
        }
    }

    private static final int GRID_W = 96;
    private static final int GRID_H = 72;
    private static final int GRID_LEN = GRID_W * GRID_H;
    private static final int PATCH_R = 7; // 15x15 patch
    private static final int PATCH_SIDE = PATCH_R * 2 + 1;
    private static final int PATCH_LEN = PATCH_SIDE * PATCH_SIDE;
    private static final int SEARCH_R = 18; // ~19% of frame when locked
    private static final int SEARCH_R_SEARCHING = 26; // wider capture radius when re-acquiring
    private static final int MAX_LOST_FRAMES = 45;
    private static final float MIN_SCALE = 0.55f;
    private static final float MAX_SCALE = 2.10f;
    private static final float SCALE_INERTIA_PENALTY = 0.015f;
    private static final float ANCHOR_PULL = 0.15f;
    private static final float MIN_TPL_VAR = 4.5e-5f;

    private final Object lock = new Object();
    private final int[] pixels = new int[GRID_LEN];
    private final float[] luma = new float[GRID_LEN];
    private final float[] rg = new float[GRID_LEN];
    private final float[] by = new float[GRID_LEN];

    private final float[] tplLuma = new float[PATCH_LEN];
    private final float[] tplRg = new float[PATCH_LEN];
    private final float[] tplBy = new float[PATCH_LEN];
    private final float[] anchorLuma = new float[PATCH_LEN];
    private final float[] anchorRg = new float[PATCH_LEN];
    private final float[] anchorBy = new float[PATCH_LEN];
    private final float[] tmpLuma = new float[PATCH_LEN];
    private final int[] patchOffX = new int[PATCH_SIDE];
    private final int[] patchOffY = new int[PATCH_SIDE];
    private final boolean[] tmpDefocus = new boolean[1];

    private float tplMeanLuma = 0.5f;
    private float tplEnergy = 1f;
    private float anchorMeanLuma = 0.5f;
    private float anchorEnergy = 1f;

    private int state = STATE_IDLE;
    private float curNx = 0.5f;
    private float curNy = 0.5f;
    private float curScale = 1.0f;
    private float velNx = 0f;
    private float velNy = 0f;
    private int lostFrames = 0;

    public void startTracking(Bitmap frame, float nx, float ny) {
        if (frame == null || frame.isRecycled()) return;
        float cx = clamp(nx, 0.05f, 0.95f);
        float cy = clamp(ny, 0.05f, 0.95f);
        synchronized (lock) {
            extractFeatures(frame);
            int half = computeScaleOffsets(1.0f);
            int gx = clampInt(Math.round(cx * (GRID_W - 1)), half, GRID_W - 1 - half);
            int gy = clampInt(Math.round(cy * (GRID_H - 1)), half, GRID_H - 1 - half);
            captureTemplate(gx, gy);
            System.arraycopy(tplLuma, 0, anchorLuma, 0, PATCH_LEN);
            System.arraycopy(tplRg, 0, anchorRg, 0, PATCH_LEN);
            System.arraycopy(tplBy, 0, anchorBy, 0, PATCH_LEN);
            anchorMeanLuma = tplMeanLuma;
            anchorEnergy = tplEnergy;
            curNx = gx / (float) (GRID_W - 1);
            curNy = gy / (float) (GRID_H - 1);
            curScale = 1.0f;
            velNx = 0f;
            velNy = 0f;
            lostFrames = 0;
            state = STATE_LOCKED;
        }
    }

    public Result update(Bitmap frame) {
        synchronized (lock) {
            if (state == STATE_IDLE || state == STATE_LOST || frame == null || frame.isRecycled()) {
                return new Result(state, curNx, curNy, 0f, curScale, false, velNx, velNy);
            }
            extractFeatures(frame);

            float predNx = clamp(curNx + velNx, 0.04f, 0.96f);
            float predNy = clamp(curNy + velNy, 0.04f, 0.96f);
            int searchR = (state == STATE_SEARCHING) ? SEARCH_R_SEARCHING : SEARCH_R;
            int half = computeScaleOffsets(curScale);

            int predX = clampInt(Math.round(predNx * (GRID_W - 1)), half, GRID_W - 1 - half);
            int predY = clampInt(Math.round(predNy * (GRID_H - 1)), half, GRID_H - 1 - half);

            int minX = Math.max(half, predX - searchR);
            int maxX = Math.min(GRID_W - 1 - half, predX + searchR);
            int minY = Math.max(half, predY - searchR);
            int maxY = Math.min(GRID_H - 1 - half, predY + searchR);

            // Coarse pass (stride 2, subsampled patch) at current scale
            int bestCx = predX;
            int bestCy = predY;
            float bestCoarse = -10f;
            for (int y = minY; y <= maxY; y += 2) {
                for (int x = minX; x <= maxX; x += 2) {
                    float s = scorePatch(x, y, 2, predX, predY, searchR, tmpDefocus);
                    if (s > bestCoarse) {
                        bestCoarse = s;
                        bestCx = x;
                        bestCy = y;
                    }
                }
            }

            // Fine pass (+/- 2 around best coarse, full 15x15 patch) at current scale
            int fMinX = Math.max(half, bestCx - 2);
            int fMaxX = Math.min(GRID_W - 1 - half, bestCx + 2);
            int fMinY = Math.max(half, bestCy - 2);
            int fMaxY = Math.min(GRID_H - 1 - half, bestCy + 2);
            int bestFx = bestCx;
            int bestFy = bestCy;
            float bestScore = -10f;
            boolean bestDefocused = false;
            for (int y = fMinY; y <= fMaxY; y++) {
                for (int x = fMinX; x <= fMaxX; x++) {
                    float s = scorePatch(x, y, 1, predX, predY, searchR, tmpDefocus);
                    if (s > bestScore) {
                        bestScore = s;
                        bestFx = x;
                        bestFy = y;
                        bestDefocused = tmpDefocus[0];
                    }
                }
            }

            // 3-scale refinement pass around (bestFx, bestFy) for Z-axis movement
            float bestScale = curScale;
            float candDown = clamp(curScale * 0.90f, MIN_SCALE, MAX_SCALE);
            float candUp = clamp(curScale * 1.10f, MIN_SCALE, MAX_SCALE);
            for (int si = 0; si < 2; si++) {
                float candScale = (si == 0) ? candDown : candUp;
                if (Math.abs(candScale - curScale) < 0.01f) continue;
                int sHalf = computeScaleOffsets(candScale);
                int sx = clampInt(bestFx, sHalf, GRID_W - 1 - sHalf);
                int sy = clampInt(bestFy, sHalf, GRID_H - 1 - sHalf);
                float raw = scorePatch(sx, sy, 1, predX, predY, searchR, tmpDefocus);
                if (raw - SCALE_INERTIA_PENALTY > bestScore) {
                    bestScore = raw;
                    bestFx = sx;
                    bestFy = sy;
                    bestScale = candScale;
                    bestDefocused = tmpDefocus[0];
                }
            }

            if (bestScore >= 0.55f) {
                // Quadratic sub-pixel peak refinement to eliminate 96x72 grid stair-stepping
                int rHalf = computeScaleOffsets(bestScale);
                int rx = clampInt(bestFx, rHalf, GRID_W - 1 - rHalf);
                int ry = clampInt(bestFy, rHalf, GRID_H - 1 - rHalf);
                float subX = 0f;
                float subY = 0f;
                if (rx > rHalf && rx < GRID_W - 1 - rHalf) {
                    float sL = scorePatch(rx - 1, ry, 1, predX, predY, searchR, tmpDefocus);
                    float sR = scorePatch(rx + 1, ry, 1, predX, predY, searchR, tmpDefocus);
                    float denomX = sL - 2f * bestScore + sR;
                    if (denomX < -1e-4f) {
                        subX = clamp(0.5f * (sL - sR) / denomX, -0.5f, 0.5f);
                    }
                }
                if (ry > rHalf && ry < GRID_H - 1 - rHalf) {
                    float sU = scorePatch(rx, ry - 1, 1, predX, predY, searchR, tmpDefocus);
                    float sD = scorePatch(rx, ry + 1, 1, predX, predY, searchR, tmpDefocus);
                    float denomY = sU - 2f * bestScore + sD;
                    if (denomY < -1e-4f) {
                        subY = clamp(0.5f * (sU - sD) / denomY, -0.5f, 0.5f);
                    }
                }
                float foundNx = (rx + subX) / (float) (GRID_W - 1);
                float foundNy = (ry + subY) / (float) (GRID_H - 1);
                // Adaptive smoothing: rock-steady when still, crisp & low-lag when moving fast
                float jump = (float) Math.hypot(foundNx - curNx, foundNy - curNy);
                float posAlpha = clamp(0.28f + jump * 6.5f, 0.28f, 0.72f);
                float newNx = clamp(posAlpha * foundNx + (1f - posAlpha) * curNx, 0.04f, 0.96f);
                float newNy = clamp(posAlpha * foundNy + (1f - posAlpha) * curNy, 0.04f, 0.96f);
                velNx = clamp(0.40f * (newNx - curNx) + 0.60f * velNx, -0.12f, 0.12f);
                velNy = clamp(0.40f * (newNy - curNy) + 0.60f * velNy, -0.12f, 0.12f);
                curNx = newNx;
                curNy = newNy;
                curScale = clamp(0.18f * bestScale + 0.82f * curScale, MIN_SCALE, MAX_SCALE);
                lostFrames = 0;
                state = STATE_LOCKED;
                // Only adapt template when sharp (never absorb shallow-DOF bokeh background)
                if (!bestDefocused && bestScore >= 0.76f) {
                    adaptTemplate(rx, ry, curScale, 0.08f);
                }
            } else {
                velNx *= 0.80f;
                velNy *= 0.80f;
                curNx = clamp(curNx + velNx, 0.04f, 0.96f);
                curNy = clamp(curNy + velNy, 0.04f, 0.96f);
                lostFrames++;
                if (lostFrames >= MAX_LOST_FRAMES) {
                    state = STATE_LOST;
                } else {
                    state = STATE_SEARCHING;
                }
            }
            return new Result(state, curNx, curNy, bestScore, curScale, bestDefocused, velNx, velNy);
        }
    }

    public void stop() {
        synchronized (lock) {
            state = STATE_IDLE;
            lostFrames = 0;
            velNx = 0f;
            velNy = 0f;
            curScale = 1.0f;
        }
    }

    public boolean isActive() {
        synchronized (lock) {
            return state == STATE_LOCKED || state == STATE_SEARCHING;
        }
    }

    private int computeScaleOffsets(float scale) {
        int half = 1;
        for (int i = 0; i < PATCH_SIDE; i++) {
            int off = Math.round((i - PATCH_R) * scale);
            patchOffX[i] = off;
            patchOffY[i] = off;
            int a = Math.abs(off);
            if (a > half) half = a;
        }
        return half;
    }

    private void extractFeatures(Bitmap src) {
        Bitmap scaled = Bitmap.createScaledBitmap(src, GRID_W, GRID_H, false);
        try {
            scaled.getPixels(pixels, 0, GRID_W, 0, 0, GRID_W, GRID_H);
        } finally {
            if (scaled != src && !scaled.isRecycled()) {
                scaled.recycle();
            }
        }
        for (int i = 0; i < GRID_LEN; i++) {
            int c = pixels[i];
            float r = ((c >> 16) & 0xFF) / 255f;
            float g = ((c >> 8) & 0xFF) / 255f;
            float b = (c & 0xFF) / 255f;
            luma[i] = 0.299f * r + 0.587f * g + 0.114f * b;
            rg[i] = r - g;
            by[i] = 0.5f * (r + g) - b;
        }
    }

    private void captureTemplate(int cx, int cy) {
        float sum = 0f;
        int k = 0;
        for (int iy = 0; iy < PATCH_SIDE; iy++) {
            int row = (cy + patchOffY[iy]) * GRID_W;
            for (int ix = 0; ix < PATCH_SIDE; ix++) {
                int idx = row + cx + patchOffX[ix];
                float lv = luma[idx];
                tplLuma[k] = lv;
                tplRg[k] = rg[idx];
                tplBy[k] = by[idx];
                sum += lv;
                k++;
            }
        }
        float mean = sum / PATCH_LEN;
        float energy = 0f;
        for (int i = 0; i < PATCH_LEN; i++) {
            float z = tplLuma[i] - mean;
            tplLuma[i] = z;
            energy += z * z;
        }
        tplMeanLuma = mean;
        tplEnergy = energy;
    }

    private void adaptTemplate(int cx, int cy, float scale, float alpha) {
        int half = computeScaleOffsets(scale);
        int scx = clampInt(cx, half, GRID_W - 1 - half);
        int scy = clampInt(cy, half, GRID_H - 1 - half);
        float keep = 1f - alpha;
        float pullKeep = 1f - ANCHOR_PULL;
        float sum = 0f;
        int k = 0;
        for (int iy = 0; iy < PATCH_SIDE; iy++) {
            int row = (scy + patchOffY[iy]) * GRID_W;
            for (int ix = 0; ix < PATCH_SIDE; ix++) {
                int idx = row + scx + patchOffX[ix];
                tmpLuma[k] = luma[idx];
                float nRg = keep * tplRg[k] + alpha * rg[idx];
                float nBy = keep * tplBy[k] + alpha * by[idx];
                tplRg[k] = pullKeep * nRg + ANCHOR_PULL * anchorRg[k];
                tplBy[k] = pullKeep * nBy + ANCHOR_PULL * anchorBy[k];
                sum += tmpLuma[k];
                k++;
            }
        }
        float mean = sum / PATCH_LEN;
        float zSum = 0f;
        for (int i = 0; i < PATCH_LEN; i++) {
            float blended = keep * tplLuma[i] + alpha * (tmpLuma[i] - mean);
            float anchored = pullKeep * blended + ANCHOR_PULL * anchorLuma[i];
            tplLuma[i] = anchored;
            zSum += anchored;
        }
        float zMean = zSum / PATCH_LEN;
        float energy = 0f;
        for (int i = 0; i < PATCH_LEN; i++) {
            float z = tplLuma[i] - zMean;
            tplLuma[i] = z;
            energy += z * z;
        }
        float nMean = keep * tplMeanLuma + alpha * mean;
        tplMeanLuma = pullKeep * nMean + ANCHOR_PULL * anchorMeanLuma;
        tplEnergy = energy > 1e-4f ? energy : anchorEnergy;
    }

    private float scorePatch(int cx, int cy, int step, int predX, int predY, int searchR, boolean[] outDefocus) {
        float sumL = 0f;
        int cnt = 0;
        for (int iy = 0; iy < PATCH_SIDE; iy += step) {
            int row = (cy + patchOffY[iy]) * GRID_W;
            for (int ix = 0; ix < PATCH_SIDE; ix += step) {
                sumL += luma[row + cx + patchOffX[ix]];
                cnt++;
            }
        }
        float meanL = sumL / cnt;

        float dot = 0f;
        float tplE = 0f;
        float curE = 0f;
        float colDiff = 0f;
        for (int iy = 0; iy < PATCH_SIDE; iy += step) {
            int tRow = iy * PATCH_SIDE;
            int gRow = (cy + patchOffY[iy]) * GRID_W;
            for (int ix = 0; ix < PATCH_SIDE; ix += step) {
                int ti = tRow + ix;
                int gi = gRow + cx + patchOffX[ix];
                float tl = tplLuma[ti];
                float cl = luma[gi] - meanL;
                dot += tl * cl;
                tplE += tl * tl;
                curE += cl * cl;
                colDiff += Math.abs(rg[gi] - tplRg[ti]) + Math.abs(by[gi] - tplBy[ti]);
            }
        }

        float ncc;
        if (tplE < 1e-3f && curE < 1e-3f) {
            ncc = 0.7f;
        } else {
            float denom = (float) Math.sqrt((tplE + 1e-4f) * (curE + 1e-4f));
            ncc = dot / denom;
        }
        float meanColDiff = colDiff / (cnt * 2f);
        float colorSim = 1f - Math.min(1f, meanColDiff * 2.5f);
        float lumaSim = 1f - Math.min(1f, Math.abs(meanL - tplMeanLuma) * 2.5f);

        float tplVar = tplE / cnt;
        float curVar = curE / cnt;
        float sharpRatio = curVar / (tplVar + 1e-5f);
        float baseScore;
        if (sharpRatio < 0.40f && tplVar >= MIN_TPL_VAR && colorSim >= 0.52f && ncc >= 0.20f) {
            // Shallow-DOF bokeh/blur moment: lean on color & low-freq luminance instead of lost edges
            outDefocus[0] = true;
            baseScore = 0.30f * Math.max(0f, ncc) + 0.58f * colorSim + 0.12f * lumaSim;
        } else {
            outDefocus[0] = false;
            baseScore = 0.60f * ncc + 0.32f * colorSim + 0.08f * lumaSim;
        }

        float dist = (float) Math.hypot(cx - predX, cy - predY) / searchR;
        return baseScore - 0.04f * dist;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}

