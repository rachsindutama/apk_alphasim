package com.alphasim.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * Lightweight zero-allocation overlay that draws Rule of Thirds (3x3) grids
 * and aspect ratio crop guides (16:9, 4:5, 2.35:1) over the Sony A7II 3:2 frame.
 */
public class FramingGuideView extends View {
    public static final int MODE_OFF = 0;
    public static final int MODE_GRID_3X3 = 1;
    public static final int MODE_16_9 = 2;
    public static final int MODE_4_5 = 3;
    public static final int MODE_235_1 = 4;
    public static final int MODE_3X3_16_9 = 5;
    public static final int MODE_3X3_4_5 = 6;
    public static final int MODE_3X3_235_1 = 7;

    private final Paint linePaint = new Paint();
    private final Paint shadowPaint = new Paint();
    private final Paint maskPaint = new Paint();
    private final Paint borderPaint = new Paint();

    private int mode = MODE_OFF;
    private boolean dimmed;

    public FramingGuideView(Context context) {
        this(context, null);
    }

    public FramingGuideView(Context context, AttributeSet attrs) {
        super(context, attrs);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(1.0f);

        shadowPaint.setStyle(Paint.Style.STROKE);
        shadowPaint.setStrokeWidth(2.5f);

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1.5f);

        maskPaint.setStyle(Paint.Style.FILL);
        applyPaints();
    }

    public void setGuideMode(int guideMode) {
        int clamped = (guideMode < 0 || guideMode > MODE_3X3_235_1) ? MODE_OFF : guideMode;
        if (clamped == mode) return;
        mode = clamped;
        invalidate();
    }

    public int getGuideMode() {
        return mode;
    }

    public void setDimmed(boolean dim) {
        if (dim == dimmed) return;
        dimmed = dim;
        applyPaints();
        if (mode != MODE_OFF) invalidate();
    }

    private void applyPaints() {
        linePaint.setColor(dimmed ? 0x44FFFFFF : 0x88FFFFFF);
        shadowPaint.setColor(dimmed ? 0x33000000 : 0x66000000);
        borderPaint.setColor(dimmed ? 0x66FFFFFF : 0xB8FFFFFF);
        maskPaint.setColor(0x66000000);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (mode == MODE_OFF) return;
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        // Sony A7II 3:2 live-view image fills the top vw * 2/3 pixels of the 4:3 screen.
        int fh = Math.min(vh, Math.round(vw * 2f / 3f));

        boolean drawGrid = mode == MODE_GRID_3X3 || mode >= MODE_3X3_16_9;
        float aspect = 0f;
        if (mode == MODE_16_9 || mode == MODE_3X3_16_9) aspect = 16f / 9f;
        else if (mode == MODE_4_5 || mode == MODE_3X3_4_5) aspect = 4f / 5f;
        else if (mode == MODE_235_1 || mode == MODE_3X3_235_1) aspect = 2.35f;

        float cropLeft = 0f, cropTop = 0f, cropRight = vw, cropBottom = fh;
        if (aspect > 0f) {
            float frameAspect = vw / (float) fh;
            if (aspect > frameAspect) {
                // Wider aspect -> letterbox bars top & bottom
                float targetH = vw / aspect;
                float bar = (fh - targetH) * 0.5f;
                cropTop = bar;
                cropBottom = fh - bar;
                c.drawRect(0f, 0f, vw, cropTop, maskPaint);
                c.drawRect(0f, cropBottom, vw, fh, maskPaint);
                drawCrispLine(c, 0f, cropTop, vw, cropTop, borderPaint);
                drawCrispLine(c, 0f, cropBottom, vw, cropBottom, borderPaint);
            } else if (aspect < frameAspect) {
                // Taller aspect (e.g. 4:5) -> pillarbox bars left & right
                float targetW = fh * aspect;
                float bar = (vw - targetW) * 0.5f;
                cropLeft = bar;
                cropRight = vw - bar;
                c.drawRect(0f, 0f, cropLeft, fh, maskPaint);
                c.drawRect(cropRight, 0f, vw, fh, maskPaint);
                drawCrispLine(c, cropLeft, 0f, cropLeft, fh, borderPaint);
                drawCrispLine(c, cropRight, 0f, cropRight, fh, borderPaint);
            }
        }

        if (drawGrid) {
            float gw = cropRight - cropLeft;
            float gh = cropBottom - cropTop;
            float x1 = cropLeft + gw / 3f;
            float x2 = cropLeft + (2f * gw) / 3f;
            float y1 = cropTop + gh / 3f;
            float y2 = cropTop + (2f * gh) / 3f;
            drawCrispLine(c, x1, cropTop, x1, cropBottom, linePaint);
            drawCrispLine(c, x2, cropTop, x2, cropBottom, linePaint);
            drawCrispLine(c, cropLeft, y1, cropRight, y1, linePaint);
            drawCrispLine(c, cropLeft, y2, cropRight, y2, linePaint);
        }
    }

    private void drawCrispLine(Canvas c, float x0, float y0, float x1, float y1, Paint fg) {
        c.drawLine(x0, y0, x1, y1, shadowPaint);
        c.drawLine(x0, y0, x1, y1, fg);
    }
}

