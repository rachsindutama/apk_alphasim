package com.alphasim.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

/**
 * Single-View, zero-allocation, opaque Canvas menu built for Sony A7II (Android 2.3.7 / API 10).
 * Replaces 45+ nested XML ViewGroups/TextViews/GradientDrawables with direct drawRect + drawText
 * calls using cached system fonts — zero requestLayout(), zero layout_weight double-measure,
 * and zero translucent rounded-corner blending overhead.
 */
public class MenuView extends View {
    public static final int MAX_TABS = 7;
    public static final int MAX_ROWS = 5;

    // Solid opaque native-style palette (zero software alpha blending in Skia)
    private static final int COL_PANEL_BG = 0xFF0E1014;
    private static final int COL_BORDER = 0xFF3A3F48;
    private static final int COL_TAB_BAR_BG = 0xFF171A20;
    private static final int COL_TAB_ACTIVE_BG = 0xFF2B2619;
    private static final int COL_TAB_FOCUS_BG = 0xFF4A3D1C;
    private static final int COL_TAB_TEXT_IDLE = 0xFF9EA6B2;
    private static final int COL_TAB_TEXT_ACTIVE = 0xFFFFCF6E;
    private static final int COL_HAIRLINE = 0xFF2B3038;
    private static final int COL_ROW_SEL_BG = 0xFF2D2719;
    private static final int COL_ACCENT = 0xFFFFCF6E;
    private static final int COL_LABEL_IDLE = 0xFFD4DBE5;
    private static final int COL_LABEL_SEL = 0xFFFFFFFF;
    private static final int COL_FOOTER = 0xFF9EA6B2;

    private final Paint fillPaint = new Paint();
    private final Paint tabPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint footerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private String[] tabNames = new String[0];
    private int activeTab = 0;
    private boolean tabFocused = false;
    private int rowCount = 0;
    private int selectedRow = -1;
    private final String[] labels = new String[MAX_ROWS];
    private final String[] values = new String[MAX_ROWS];
    private final String[] clippedValues = new String[MAX_ROWS];
    private final int[] valueColors = new int[MAX_ROWS];
    private String footerHint = "";
    private String clippedFooter = "";

    private float scale = 1.0f;
    private int tabBarH = 32;
    private int rowH = 31;
    private int rowPadY = 2;
    private int footerH = 24;
    private int accentW = 3;
    private int padX = 12;
    private int minLabelW = 104;
    private int valGap = 10;
    private int lastClipW = -1;

    private float tabTextY;
    private float labelTextOffY;
    private float valueTextOffY;
    private float footerTextY;

    public MenuView(Context context) {
        this(context, null);
    }

    public MenuView(Context context, AttributeSet attrs) {
        super(context, attrs);
        fillPaint.setStyle(Paint.Style.FILL);

        tabPaint.setTypeface(Typeface.DEFAULT_BOLD);
        tabPaint.setTextAlign(Paint.Align.CENTER);

        labelPaint.setTypeface(Typeface.DEFAULT_BOLD);
        labelPaint.setTextAlign(Paint.Align.LEFT);

        valuePaint.setTypeface(Typeface.DEFAULT_BOLD);
        valuePaint.setTextAlign(Paint.Align.RIGHT);

        footerPaint.setTypeface(Typeface.DEFAULT_BOLD);
        footerPaint.setTextAlign(Paint.Align.LEFT);

        for (int i = 0; i < MAX_ROWS; i++) {
            labels[i] = "";
            values[i] = "";
            clippedValues[i] = "";
            valueColors[i] = 0xFFFFFFFF;
        }
        applyScale(1.0f);
    }

    public void setScale(float s) {
        if (s <= 0f) s = 1.0f;
        applyScale(s);
        lastClipW = -1;
        invalidate();
    }

    public int desiredHeightPx() {
        return tabBarH + 1 + (rowPadY * 2) + (MAX_ROWS * rowH) + 1 + footerH;
    }

    private void applyScale(float s) {
        scale = s;
        tabBarH = Math.max(20, Math.round(32f * s));
        rowH = Math.max(20, Math.round(31f * s));
        rowPadY = Math.max(1, Math.round(2f * s));
        footerH = Math.max(16, Math.round(24f * s));
        accentW = Math.max(2, Math.round(3f * s));
        padX = Math.max(6, Math.round(12f * s));
        minLabelW = Math.max(60, Math.round(104f * s));
        valGap = Math.max(4, Math.round(10f * s));

        tabPaint.setTextSize(Math.max(9f, 11f * s));
        labelPaint.setTextSize(Math.max(11f, 15f * s));
        valuePaint.setTextSize(Math.max(11f, 15f * s));
        footerPaint.setTextSize(Math.max(10f, 12.5f * s));

        tabTextY = baselineOffset(tabPaint, tabBarH);
        labelTextOffY = baselineOffset(labelPaint, rowH);
        valueTextOffY = baselineOffset(valuePaint, rowH);
        footerTextY = baselineOffset(footerPaint, footerH);
    }

    private static float baselineOffset(Paint p, int boxH) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return (boxH - fm.ascent - fm.descent) * 0.5f;
    }

    public void setTabNames(String[] names) {
        if (names == null) return;
        tabNames = names;
        invalidate();
    }

    /** Updates menu state and invalidates ONLY if something visibly changed. */
    public void updateState(int activeTab, boolean tabFocused, int rowCount, int selectedRow,
                            String[] rowLabels, String[] rowValues, int[] rowValColors, String footer) {
        boolean changed = false;
        if (this.activeTab != activeTab) {
            this.activeTab = activeTab;
            changed = true;
        }
        if (this.tabFocused != tabFocused) {
            this.tabFocused = tabFocused;
            changed = true;
        }
        int clampedCount = Math.max(0, Math.min(rowCount, MAX_ROWS));
        if (this.rowCount != clampedCount) {
            this.rowCount = clampedCount;
            changed = true;
        }
        if (this.selectedRow != selectedRow) {
            this.selectedRow = selectedRow;
            changed = true;
        }
        int vw = getWidth();
        for (int i = 0; i < MAX_ROWS; i++) {
            String nl = (i < clampedCount && rowLabels[i] != null) ? rowLabels[i] : "";
            String nv = (i < clampedCount && rowValues[i] != null) ? rowValues[i] : "";
            int nc = (i < clampedCount) ? rowValColors[i] : 0xFFFFFFFF;
            boolean rowDirty = false;
            if (!nl.equals(labels[i])) {
                labels[i] = nl;
                changed = true;
                rowDirty = true;
            }
            if (!nv.equals(values[i])) {
                values[i] = nv;
                changed = true;
                rowDirty = true;
            }
            if (valueColors[i] != nc) {
                valueColors[i] = nc;
                changed = true;
            }
            if (vw > 0 && (rowDirty || lastClipW != vw)) {
                clippedValues[i] = clipValueForRow(i, vw);
            }
        }
        String nf = footer != null ? footer : "";
        if (!nf.equals(footerHint) || (vw > 0 && lastClipW != vw)) {
            footerHint = nf;
            if (vw > 0) clippedFooter = clipRight(footerPaint, nf, vw - padX * 2);
            changed = true;
        }
        if (vw > 0) lastClipW = vw;
        if (changed) invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0) return;
        for (int i = 0; i < MAX_ROWS; i++) {
            clippedValues[i] = clipValueForRow(i, w);
        }
        clippedFooter = clipRight(footerPaint, footerHint, w - padX * 2);
        lastClipW = w;
    }

    private String clipValueForRow(int i, int viewW) {
        String v = values[i];
        if (v.length() == 0) return "";
        float lblW = Math.max(minLabelW, labelPaint.measureText(labels[i]));
        float maxW = viewW - (padX * 2) - lblW - valGap;
        if (maxW <= 16f) return "";
        return clipRight(valuePaint, v, maxW);
    }

    private static String clipRight(Paint p, String text, float maxW) {
        if (text == null || text.length() == 0) return "";
        if (p.measureText(text) <= maxW) return text;
        int n = p.breakText(text, true, Math.max(8f, maxW - p.measureText("...")), null);
        if (n <= 0) return "";
        if (n >= text.length()) return text;
        return text.substring(0, n) + "...";
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (lastClipW != w) {
            for (int i = 0; i < MAX_ROWS; i++) {
                clippedValues[i] = clipValueForRow(i, w);
            }
            clippedFooter = clipRight(footerPaint, footerHint, w - padX * 2);
            lastClipW = w;
        }

        // 1. Solid opaque background (no alpha blend!)
        fillPaint.setColor(COL_PANEL_BG);
        c.drawRect(0f, 0f, w, h, fillPaint);

        // 2. Tab bar
        fillPaint.setColor(COL_TAB_BAR_BG);
        c.drawRect(0f, 0f, w, tabBarH, fillPaint);
        int tabCount = tabNames.length;
        if (tabCount > 0) {
            float tabW = w / (float) tabCount;
            int lineH = Math.max(2, Math.round(2f * scale));
            for (int t = 0; t < tabCount; t++) {
                float x0 = Math.round(t * tabW);
                float x1 = (t == tabCount - 1) ? w : Math.round((t + 1) * tabW);
                boolean active = (t == activeTab);
                if (active) {
                    fillPaint.setColor(tabFocused ? COL_TAB_FOCUS_BG : COL_TAB_ACTIVE_BG);
                    c.drawRect(x0, 0f, x1, tabBarH, fillPaint);
                    fillPaint.setColor(COL_ACCENT);
                    c.drawRect(x0, tabBarH - lineH, x1, tabBarH, fillPaint);
                }
                tabPaint.setColor(active ? COL_TAB_TEXT_ACTIVE : COL_TAB_TEXT_IDLE);
                c.drawText(tabNames[t], (x0 + x1) * 0.5f, tabTextY, tabPaint);
            }
        }

        // Top hairline divider under tab bar
        fillPaint.setColor(COL_HAIRLINE);
        c.drawRect(0f, tabBarH, w, tabBarH + 1, fillPaint);

        // 3. Rows (fixed coordinates, zero layout pass)
        int rowsTop = tabBarH + 1 + rowPadY;
        float valRightX = w - padX;
        for (int i = 0; i < rowCount; i++) {
            int y0 = rowsTop + i * rowH;
            int y1 = y0 + rowH;
            boolean sel = (i == selectedRow);
            if (sel) {
                fillPaint.setColor(COL_ROW_SEL_BG);
                c.drawRect(0f, y0, w, y1, fillPaint);
                fillPaint.setColor(COL_ACCENT);
                c.drawRect(0f, y0, accentW, y1, fillPaint);
            }
            labelPaint.setColor(sel ? COL_LABEL_SEL : COL_LABEL_IDLE);
            c.drawText(labels[i], padX, y0 + labelTextOffY, labelPaint);

            String vt = clippedValues[i];
            if (vt != null && vt.length() > 0) {
                valuePaint.setColor(valueColors[i]);
                c.drawText(vt, valRightX, y0 + valueTextOffY, valuePaint);
            }
        }

        // Bottom hairline divider above footer
        int divY = h - footerH - 1;
        fillPaint.setColor(COL_HAIRLINE);
        c.drawRect(0f, divY, w, divY + 1, fillPaint);

        // 4. Footer hint
        if (clippedFooter != null && clippedFooter.length() > 0) {
            footerPaint.setColor(COL_FOOTER);
            c.drawText(clippedFooter, padX, divY + 1 + footerTextY, footerPaint);
        }

        // 5. Crisp 1px outer frame border (native Sony style)
        fillPaint.setColor(COL_BORDER);
        c.drawRect(0f, 0f, w, 1f, fillPaint);
        c.drawRect(0f, h - 1f, w, h, fillPaint);
        c.drawRect(0f, 0f, 1f, h, fillPaint);
        c.drawRect(w - 1f, 0f, w, h, fillPaint);
    }
}
