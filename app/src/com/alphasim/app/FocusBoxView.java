package com.alphasim.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import com.sony.scalar.hardware.CameraEx;

/**
 * Lightweight zero-allocation overlay that draws the camera's active focus area reticle
 * and green AF lock frame over the 3:2 live-view image.
 */
public class FocusBoxView extends View {
    private static final int COLOR_IDLE = 0xB8FFFFFF;
    private static final int COLOR_SOFT = 0x80FFFFFF;
    private static final int COLOR_LOCK = 0xFF39FF6A;
    private static final int COLOR_TRACK_WHITE = 0xFFFFFFFF;
    private static final int COLOR_SHADOW = 0xA6000000;

    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint softPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();
    private final RectF innerRect = new RectF();
    private final RectF unionRect = new RectF();
    private final RectF pdafRect = new RectF();

    private String focusAreaMode = "";
    private String spotSize = "";
    private int spotX, spotY;
    private int trackStartX, trackStartY;
    private boolean hasManualSpot;
    private boolean manualFocus;
    private boolean afLocked;
    private boolean afWorking;
    private boolean trackingEnabled;
    private boolean trackingActive;
    private boolean trackingLocked;
    private final Rect trackingSonyRect = new Rect();
    private boolean hasTrackingRect;
    private final RectF currentTrackRect = new RectF();
    private final RectF targetTrackRect = new RectF();
    private boolean hasAnimTrack;
    private boolean animRunning;
    private long holdTrackUntil;
    private int[] lockedIndices;
    private CameraEx.FocusAreaInfos areaInfos;
    private CameraEx.FocusAreaInfos[] allAreaInfos;

    private final Runnable animTick = new Runnable() {
        public void run() {
            if (!hasAnimTrack) {
                animRunning = false;
                return;
            }
            float dl = targetTrackRect.left - currentTrackRect.left;
            float dt = targetTrackRect.top - currentTrackRect.top;
            float dr = targetTrackRect.right - currentTrackRect.right;
            float db = targetTrackRect.bottom - currentTrackRect.bottom;
            float maxD = Math.max(Math.max(Math.abs(dl), Math.abs(dr)), Math.max(Math.abs(dt), Math.abs(db)));
            if (maxD < 1.5f) {
                currentTrackRect.set(targetTrackRect);
                animRunning = false;
                invalidate();
                return;
            }
            float step = 0.48f;
            currentTrackRect.set(
                    currentTrackRect.left + dl * step,
                    currentTrackRect.top + dt * step,
                    currentTrackRect.right + dr * step,
                    currentTrackRect.bottom + db * step
            );
            invalidate();
            postDelayed(this, 50L);
        }
    };

    public FocusBoxView(Context context) {
        this(context, null);
    }

    public FocusBoxView(Context context, AttributeSet attrs) {
        super(context, attrs);
        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setStrokeWidth(2.0f);
        shadowPaint.setStyle(Paint.Style.STROKE);
        shadowPaint.setStrokeWidth(3.5f);
        shadowPaint.setColor(COLOR_SHADOW);
        softPaint.setStyle(Paint.Style.STROKE);
        softPaint.setStrokeWidth(1.5f);
    }

    public void setMode(String mode, boolean manual) {
        String norm = mode == null ? "" : mode;
        if (norm.equals(focusAreaMode) && manual == manualFocus) return;
        focusAreaMode = norm;
        manualFocus = manual;
        invalidate();
    }

    public void setAllFocusAreaInfos(CameraEx.FocusAreaInfos[] all) {
        allAreaInfos = all;
    }

    public void setFocusAreaInfos(CameraEx.FocusAreaInfos infos) {
        if (infos != null && CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING.equals(infos.focusAreaMode)) {
            Rect extracted = extractTrackingRect(infos);
            if (extracted != null) setTrackingRect(extracted);
            return;
        }
        areaInfos = infos;
        if (infos != null && infos.focusAreaMode != null && infos.focusAreaMode.length() > 0) {
            focusAreaMode = infos.focusAreaMode;
        }
        hasManualSpot = false;
        invalidate();
    }

    private Rect findRectForIndex(int idx) {
        if (areaInfos != null && areaInfos.rectInfos != null) {
            CameraEx.FocusAreaRectInfo[] rects = areaInfos.rectInfos;
            for (int i = 0; i < rects.length; i++) {
                CameraEx.FocusAreaRectInfo ri = rects[i];
                if (ri != null && ri.index == idx && ri.rect != null) return ri.rect;
            }
        }
        if (allAreaInfos != null) {
            for (int j = 0; j < allAreaInfos.length; j++) {
                CameraEx.FocusAreaInfos info = allAreaInfos[j];
                if (info == null || info.rectInfos == null) continue;
                CameraEx.FocusAreaRectInfo[] rects = info.rectInfos;
                for (int i = 0; i < rects.length; i++) {
                    CameraEx.FocusAreaRectInfo ri = rects[i];
                    if (ri != null && ri.index == idx && ri.rect != null) return ri.rect;
                }
            }
        }
        return null;
    }

    private void resetTrackAnim() {
        removeCallbacks(animTick);
        animRunning = false;
        hasAnimTrack = false;
    }

    private void setTargetTrack(RectF target) {
        targetTrackRect.set(target);
        holdTrackUntil = System.currentTimeMillis() + 350L;
        if (!hasAnimTrack) {
            currentTrackRect.set(targetTrackRect);
            hasAnimTrack = true;
            return;
        }
        float maxD = Math.max(
                Math.max(Math.abs(targetTrackRect.left - currentTrackRect.left), Math.abs(targetTrackRect.right - currentTrackRect.right)),
                Math.max(Math.abs(targetTrackRect.top - currentTrackRect.top), Math.abs(targetTrackRect.bottom - currentTrackRect.bottom)));
        if (maxD >= 1.5f && !animRunning) {
            animRunning = true;
            postDelayed(animTick, 50L);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(animTick);
        animRunning = false;
        super.onDetachedFromWindow();
    }

    private static Rect extractTrackingRect(CameraEx.FocusAreaInfos infos) {
        if (infos == null || infos.rectInfos == null || infos.rectInfos.length == 0) return null;
        Rect union = null;
        for (int i = 0; i < infos.rectInfos.length; i++) {
            CameraEx.FocusAreaRectInfo ri = infos.rectInfos[i];
            if (ri == null || !ri.enable || ri.rect == null) continue;
            if (union == null) union = new Rect(ri.rect);
            else union.union(ri.rect);
        }
        if (union == null && infos.rectInfos[0] != null && infos.rectInfos[0].rect != null) {
            union = new Rect(infos.rectInfos[0].rect);
        }
        return union;
    }

    public void setSpot(int x, int y, String size, boolean manualSpot) {
        String s = size == null ? "" : size;
        if (x == spotX && y == spotY && s.equals(spotSize) && manualSpot == hasManualSpot) return;
        spotX = x;
        spotY = y;
        spotSize = s;
        hasManualSpot = manualSpot;
        invalidate();
    }

    private static boolean sameIndices(int[] a, int[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    public void setAfState(boolean locked, int[] indices) {
        setAfState(locked, false, indices);
    }

    public void setAfState(boolean locked, boolean working, int[] indices) {
        int[] nextIdx = (locked || working)
                ? ((indices != null && indices.length > 0) ? indices : (working ? lockedIndices : null))
                : null;
        if (afLocked == locked && afWorking == working && sameIndices(lockedIndices, nextIdx)) return;
        afLocked = locked;
        afWorking = working;
        lockedIndices = nextIdx;
        if (!locked && !working && !trackingActive) resetTrackAnim();
        invalidate();
    }

    public void setTrackingState(boolean enabled, boolean active, boolean locked) {
        if (trackingEnabled == enabled && trackingActive == active && trackingLocked == locked) return;
        trackingEnabled = enabled;
        trackingActive = active;
        trackingLocked = locked;
        if (!active && !afLocked && !afWorking) resetTrackAnim();
        invalidate();
    }

    public void setTrackingStart(int x, int y) {
        if (trackStartX == x && trackStartY == y) return;
        trackStartX = x;
        trackStartY = y;
        invalidate();
    }

    public void setTrackingRect(Rect sonyRect) {
        if (sonyRect == null) {
            if (!hasTrackingRect) return;
            hasTrackingRect = false;
            invalidate();
            return;
        }
        if (hasTrackingRect && trackingSonyRect.equals(sonyRect)) return;
        trackingSonyRect.set(sonyRect);
        hasTrackingRect = true;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (manualFocus) return;
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) return;
        // Sony A7II 3:2 live-view frame occupies the top vw * 2/3 pixels of the 4:3 screen.
        int fh = Math.min(vh, Math.round(vw * 2f / 3f));

        boolean isWide = CameraEx.ParametersModifier.FOCUS_AREA_MODE_WIDE.equals(focusAreaMode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_MULTI.equals(focusAreaMode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_SEMIWIDE.equals(focusAreaMode);
        boolean isZone = CameraEx.ParametersModifier.FOCUS_AREA_MODE_LOCAL.equals(focusAreaMode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_SEMI_MULTI.equals(focusAreaMode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING.equals(focusAreaMode);
        boolean isCenter = CameraEx.ParametersModifier.FOCUS_AREA_MODE_CENTER.equals(focusAreaMode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_CENTER_SPOT.equals(focusAreaMode);
        boolean isFlexSpot = CameraEx.ParametersModifier.FOCUS_AREA_MODE_FLEX_SPOT.equals(focusAreaMode)
                || CameraEx.ParametersModifier.FOCUS_AREA_MODE_SPOT.equals(focusAreaMode);

        boolean showTrackingBox = trackingActive
                || ((CameraEx.ParametersModifier.FOCUS_AREA_MODE_TRACKING.equals(focusAreaMode) || trackingEnabled)
                && (afLocked || afWorking));

        softPaint.setColor(afLocked ? COLOR_LOCK : COLOR_SOFT);
        float sx = vw / 640f;

        if (showTrackingBox) {
            boxPaint.setColor(afLocked ? COLOR_LOCK : COLOR_TRACK_WHITE);
            boolean drewFrame = false;

            if (lockedIndices != null && lockedIndices.length > 0) {
                boolean hasCluster = false;
                for (int i = 0; i < lockedIndices.length; i++) {
                    Rect r = findRectForIndex(lockedIndices[i]);
                    if (r == null) continue;
                    mapSonyRect(r, vw, fh, pdafRect);
                    drawBox(c, pdafRect, false, false);
                    if (!hasCluster) {
                        unionRect.set(pdafRect);
                        hasCluster = true;
                    } else {
                        unionRect.union(pdafRect);
                    }
                }
                if (hasCluster) {
                    float minW = 56f * sx;
                    float minH = 48f * sx;
                    if (unionRect.width() < minW) {
                        float padX = (minW - unionRect.width()) * 0.5f;
                        unionRect.left -= padX;
                        unionRect.right += padX;
                    } else {
                        unionRect.left -= 6f * sx;
                        unionRect.right += 6f * sx;
                    }
                    if (unionRect.height() < minH) {
                        float padY = (minH - unionRect.height()) * 0.5f;
                        unionRect.top -= padY;
                        unionRect.bottom += padY;
                    } else {
                        unionRect.top -= 6f * sx;
                        unionRect.bottom += 6f * sx;
                    }
                    clampRect(unionRect, vw, fh);
                    setTargetTrack(unionRect);
                    drawTrackingFrame(c, currentTrackRect, sx);
                    drewFrame = true;
                }
            }

            if (!drewFrame && hasTrackingRect) {
                mapSonyRect(trackingSonyRect, vw, fh, tmpRect);
                clampRect(tmpRect, vw, fh);
                setTargetTrack(tmpRect);
                drawTrackingFrame(c, currentTrackRect, sx);
                drewFrame = true;
            }
            if (!drewFrame && hasAnimTrack && System.currentTimeMillis() <= holdTrackUntil) {
                drawTrackingFrame(c, currentTrackRect, sx);
                drewFrame = true;
            }
            if (!drewFrame) {
                float bw = 64f * sx;
                float bh = 52f * sx;
                float tcx = (trackStartX + 1000f) * (vw / 2000f);
                float tcy = (trackStartY + 1000f) * (fh / 2000f);
                tmpRect.set(tcx - bw * 0.5f, tcy - bh * 0.5f, tcx + bw * 0.5f, tcy + bh * 0.5f);
                clampRect(tmpRect, vw, fh);
                drawTrackingFrame(c, tmpRect, sx);
            }
            return;
        }

        boxPaint.setColor(afLocked ? COLOR_LOCK : COLOR_IDLE);

        if (trackingEnabled && !afLocked && !isFlexSpot) {
            float rbw = 54f * sx;
            float rbh = 44f * sx;
            float rcx = vw * 0.5f;
            float rcy = fh * 0.5f;
            tmpRect.set(rcx - rbw * 0.5f, rcy - rbh * 0.5f, rcx + rbw * 0.5f, rcy + rbh * 0.5f);
            drawBrackets(c, tmpRect, 10f * sx, softPaint);
            float arm = 3.5f * sx;
            c.drawLine(rcx - arm, rcy, rcx + arm, rcy, softPaint);
            c.drawLine(rcx, rcy - arm, rcx, rcy + arm, softPaint);
        }

        // Draw locked PDAF/CDAF squares reported by Sony AutoFocusDoneListener when locked
        // (skip when a manual Flex Spot point is active so the green box stays fixed on spotX/spotY).
        if (afLocked && (!isFlexSpot || !hasManualSpot) && lockedIndices != null && lockedIndices.length > 0) {
            boolean drewLocked = false;
            for (int i = 0; i < lockedIndices.length; i++) {
                Rect r = findRectForIndex(lockedIndices[i]);
                if (r == null) continue;
                mapSonyRect(r, vw, fh, tmpRect);
                drawBox(c, tmpRect, false, false);
                drewLocked = true;
            }
            if (drewLocked) return;
        }

        // Otherwise draw the active focus area rect from FocusAreaInfos when available.
        if ((!isFlexSpot || !hasManualSpot) && areaInfos != null && areaInfos.rectInfos != null && areaInfos.rectInfos.length > 0) {
            if (isWide) {
                // Wide uses outer corner brackets so the frame stays uncluttered.
                float bw = vw * 0.48f;
                float bh = fh * 0.44f;
                tmpRect.set((vw - bw) * 0.5f, (fh - bh) * 0.5f, (vw + bw) * 0.5f, (fh + bh) * 0.5f);
                drawBrackets(c, tmpRect, vw * 0.035f, softPaint);
                return;
            }
            boolean drewEnabled = false;
            CameraEx.FocusAreaRectInfo[] rects = areaInfos.rectInfos;
            for (int i = 0; i < rects.length; i++) {
                CameraEx.FocusAreaRectInfo ri = rects[i];
                if (ri == null || !ri.enable || ri.rect == null) continue;
                mapSonyRect(ri.rect, vw, fh, tmpRect);
                drawBox(c, tmpRect, isZone, isCenter);
                if (isFlexSpot && !afLocked) drawCarets(c, tmpRect, sx);
                drewEnabled = true;
            }
            if (drewEnabled) return;
        }

        // Immediate spot position or fallback reticle scaled to display width.
        float cx = vw * 0.5f;
        float cy = fh * 0.5f;
        if (isWide || focusAreaMode.length() == 0) {
            float bw = 300f * sx;
            float bh = 184f * sx;
            tmpRect.set(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f);
            drawBrackets(c, tmpRect, 22f * sx, softPaint);
        } else if (isZone) {
            float bw = 148f * sx;
            float bh = 104f * sx;
            tmpRect.set(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f);
            drawBrackets(c, tmpRect, 16f * sx, boxPaint);
        } else if (isCenter) {
            float bw = 50f * sx;
            float bh = 40f * sx;
            tmpRect.set(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f);
            drawBox(c, tmpRect, false, true);
        } else {
            float bs = CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_L.equals(spotSize) ? 68f * sx
                    : CameraEx.ParametersModifier.FLEXIBLE_SPOT_SIZE_S.equals(spotSize) ? 32f * sx : 48f * sx;
            float scx = (spotX + 1000f) * (vw / 2000f);
            float scy = (spotY + 1000f) * (fh / 2000f);
            tmpRect.set(scx - bs * 0.5f, scy - bs * 0.5f, scx + bs * 0.5f, scy + bs * 0.5f);
            drawBox(c, tmpRect, false, false);
            if (!afLocked) drawCarets(c, tmpRect, sx);
        }
    }

    private static boolean containsIndex(int[] arr, int target) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == target) return true;
        }
        return false;
    }

    private static void mapSonyRect(Rect r, int w, int h, RectF out) {
        float l = (r.left + 1000f) * (w / 2000f);
        float t = (r.top + 1000f) * (h / 2000f);
        float ri = (r.right + 1000f) * (w / 2000f);
        float b = (r.bottom + 1000f) * (h / 2000f);
        if (ri - l < 12f) {
            float mx = (l + ri) * 0.5f;
            l = mx - 6f;
            ri = mx + 6f;
        }
        if (b - t < 12f) {
            float my = (t + b) * 0.5f;
            t = my - 6f;
            b = my + 6f;
        }
        out.set(l, t, ri, b);
    }

    private void drawBox(Canvas c, RectF r, boolean cornersOnly, boolean crosshair) {
        if (cornersOnly) {
            drawBrackets(c, r, Math.min(r.width(), r.height()) * 0.22f, boxPaint);
            return;
        }
        c.drawRect(r, shadowPaint);
        c.drawRect(r, boxPaint);
        if (crosshair) {
            float cx = r.centerX();
            float cy = r.centerY();
            float arm = Math.max(4f, Math.min(r.width(), r.height()) * 0.14f);
            c.drawLine(cx - arm, cy, cx + arm, cy, boxPaint);
            c.drawLine(cx, cy - arm, cx, cy + arm, boxPaint);
        }
    }

    private void drawBrackets(Canvas c, RectF r, float arm, Paint p) {
        drawBracketsStroke(c, r, arm, shadowPaint);
        drawBracketsStroke(c, r, arm, p);
    }

    private static void drawBracketsStroke(Canvas c, RectF r, float arm, Paint p) {
        float l = r.left, t = r.top, ri = r.right, b = r.bottom;
        // Top-left
        c.drawLine(l, t + arm, l, t, p);
        c.drawLine(l, t, l + arm, t, p);
        // Top-right
        c.drawLine(ri - arm, t, ri, t, p);
        c.drawLine(ri, t, ri, t + arm, p);
        // Bottom-right
        c.drawLine(ri, b - arm, ri, b, p);
        c.drawLine(ri, b, ri - arm, b, p);
        // Bottom-left
        c.drawLine(l + arm, b, l, b, p);
        c.drawLine(l, b, l, b - arm, p);
    }

    private static void clampRect(RectF r, int w, int h) {
        float rw = r.width();
        float rh = r.height();
        if (r.left < 2f) {
            r.left = 2f;
            r.right = Math.min(w - 2f, 2f + rw);
        }
        if (r.right > w - 2f) {
            r.right = w - 2f;
            r.left = Math.max(2f, r.right - rw);
        }
        if (r.top < 2f) {
            r.top = 2f;
            r.bottom = Math.min(h - 2f, 2f + rh);
        }
        if (r.bottom > h - 2f) {
            r.bottom = h - 2f;
            r.top = Math.max(2f, r.bottom - rh);
        }
    }

    private void drawTrackingFrame(Canvas c, RectF r, float sx) {
        drawBox(c, r, false, false);
        float inset = Math.max(4f * sx, Math.min(r.width(), r.height()) * 0.14f);
        innerRect.set(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset);
        if (innerRect.width() >= 10f && innerRect.height() >= 10f) {
            drawBrackets(c, innerRect, Math.min(innerRect.width(), innerRect.height()) * 0.28f, boxPaint);
        }
    }

    private void drawCarets(Canvas c, RectF r, float sx) {
        float cx = r.centerX();
        float cy = r.centerY();
        float gap = 5f * sx;
        float arm = 3f * sx;
        // Top
        c.drawLine(cx - arm, r.top - gap, cx, r.top - gap - arm, softPaint);
        c.drawLine(cx, r.top - gap - arm, cx + arm, r.top - gap, softPaint);
        // Bottom
        c.drawLine(cx - arm, r.bottom + gap, cx, r.bottom + gap + arm, softPaint);
        c.drawLine(cx, r.bottom + gap + arm, cx + arm, r.bottom + gap, softPaint);
        // Left
        c.drawLine(r.left - gap, cy - arm, r.left - gap - arm, cy, softPaint);
        c.drawLine(r.left - gap - arm, cy, r.left - gap, cy + arm, softPaint);
        // Right
        c.drawLine(r.right + gap, cy - arm, r.right + gap + arm, cy, softPaint);
        c.drawLine(r.right + gap + arm, cy, r.right + gap, cy + arm, softPaint);
    }
}

