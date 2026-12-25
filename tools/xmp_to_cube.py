#!/usr/bin/env python3
"""
Convert Adobe Lightroom / Camera Raw preset (.xmp) color & tone settings into a
33-point 3D LUT (.cube) ready to copy into the /LUTS/ folder on a Sony A7II SD card.

Uses only the Python 3 standard library (no numpy required).

Examples:
    python3 tools/xmp_to_cube.py preset.xmp
    python3 tools/xmp_to_cube.py preset.xmp -o my_look.cube
    python3 tools/xmp_to_cube.py presets_dir/ -o /Volumes/SDCARD/LUTS/
"""

import argparse
import math
import os
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

CRS_NS = "http://ns.adobe.com/camera-raw-settings/1.0/"
RDF_NS = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"

HSL_BANDS = [
    ("Red", 0.0),
    ("Orange", 30.0),
    ("Yellow", 60.0),
    ("Green", 120.0),
    ("Aqua", 180.0),
    ("Blue", 240.0),
    ("Purple", 275.0),
    ("Magenta", 315.0),
]

GRAY_BANDS = [
    ("Red", 0.0),
    ("Orange", 30.0),
    ("Yellow", 60.0),
    ("Green", 120.0),
    ("Aqua", 180.0),
    ("Blue", 240.0),
    ("Purple", 275.0),
    ("Magenta", 315.0),
]


def clamp(v, lo=0.0, hi=1.0):
    return lo if v < lo else hi if v > hi else v


def srgb_to_linear(c):
    if c <= 0.04045:
        return c / 12.92
    return ((c + 0.055) / 1.055) ** 2.4


def linear_to_srgb(c):
    c = clamp(c, 0.0, 1.0)
    if c <= 0.0031308:
        return 12.92 * c
    return 1.055 * (c ** (1.0 / 2.4)) - 0.055


def rgb_to_hsl(r, g, b):
    mx = max(r, g, b)
    mn = min(r, g, b)
    l = 0.5 * (mx + mn)
    d = mx - mn
    if d < 1e-8:
        return 0.0, 0.0, l
    s = d / (2.0 - mx - mn) if l > 0.5 else d / (mx + mn)
    if mx == r:
        h = ((g - b) / d) % 6.0
    elif mx == g:
        h = (b - r) / d + 2.0
    else:
        h = (r - g) / d + 4.0
    return (h * 60.0) % 360.0, clamp(s), clamp(l)


def hsl_to_rgb(h_deg, s, l):
    if s <= 1e-8:
        return l, l, l
    h = (h_deg % 360.0) / 360.0
    q = l * (1.0 + s) if l < 0.5 else l + s - l * s
    p = 2.0 * l - q

    def hue2rgb(t):
        t = t % 1.0
        if t < 1.0 / 6.0:
            return p + (q - p) * 6.0 * t
        if t < 0.5:
            return q
        if t < 2.0 / 3.0:
            return p + (q - p) * (2.0 / 3.0 - t) * 6.0
        return p

    return clamp(hue2rgb(h + 1.0 / 3.0)), clamp(hue2rgb(h)), clamp(hue2rgb(h - 1.0 / 3.0))


def hue_dist_deg(a, b):
    d = abs((a - b) % 360.0)
    return 360.0 - d if d > 180.0 else d


def parse_curve_points(raw_list):
    """Parse Lightroom curve strings like ['0, 0', '128, 140', '255, 255'] into sorted (0..1) pairs."""
    pts = []
    for item in raw_list:
        parts = [p.strip() for p in item.replace(";", ",").split(",") if p.strip()]
        if len(parts) >= 2:
            try:
                x = clamp(float(parts[0]) / 255.0)
                y = clamp(float(parts[1]) / 255.0)
                pts.append((x, y))
            except ValueError:
                continue
    if len(pts) < 2:
        return [(0.0, 0.0), (1.0, 1.0)]
    pts.sort(key=lambda p: p[0])
    # Deduplicate identical x coordinates, keeping the last y
    dedup = []
    for x, y in pts:
        if dedup and abs(dedup[-1][0] - x) < 1e-6:
            dedup[-1] = (x, y)
        else:
            dedup.append((x, y))
    if len(dedup) < 2:
        return [(0.0, 0.0), (1.0, 1.0)]
    return dedup


def build_monotone_spline(pts):
    """Fritsch-Carlson monotone cubic Hermite spline evaluator for 0..1 tone curves."""
    n = len(pts)
    if n == 2 and abs(pts[0][0]) < 1e-6 and abs(pts[0][1]) < 1e-6 and abs(pts[1][0] - 1.0) < 1e-6 and abs(pts[1][1] - 1.0) < 1e-6:
        return lambda x: clamp(x)

    xs = [p[0] for p in pts]
    ys = [p[1] for p in pts]
    if n == 2:
        dx = xs[1] - xs[0]
        slope = (ys[1] - ys[0]) / dx if dx > 1e-8 else 1.0
        return lambda x: clamp(ys[0] + slope * (clamp(x, xs[0], xs[1]) - xs[0]))

    ds = []
    ms = []
    for i in range(n - 1):
        dx = xs[i + 1] - xs[i]
        dy = ys[i + 1] - ys[i]
        ds.append(dx)
        ms.append(dy / dx if dx > 1e-8 else 0.0)

    tangents = [0.0] * n
    tangents[0] = ms[0]
    tangents[-1] = ms[-1]
    for i in range(1, n - 1):
        if ms[i - 1] * ms[i] <= 0.0:
            tangents[i] = 0.0
        else:
            tangents[i] = 0.5 * (ms[i - 1] + ms[i])

    for i in range(n - 1):
        if abs(ms[i]) < 1e-8:
            tangents[i] = 0.0
            tangents[i + 1] = 0.0
        else:
            alpha = tangents[i] / ms[i]
            beta = tangents[i + 1] / ms[i]
            h = math.hypot(alpha, beta)
            if h > 3.0:
                t = 3.0 / h
                tangents[i] = t * alpha * ms[i]
                tangents[i + 1] = t * beta * ms[i]

    def evaluate(x):
        x = clamp(x)
        if x <= xs[0]:
            return ys[0]
        if x >= xs[-1]:
            return ys[-1]
        lo, hi = 0, n - 1
        while hi - lo > 1:
            mid = (lo + hi) // 2
            if xs[mid] <= x:
                lo = mid
            else:
                hi = mid
        h = xs[lo + 1] - xs[lo]
        if h <= 1e-8:
            return ys[lo]
        t = (x - xs[lo]) / h
        t2 = t * t
        t3 = t2 * t
        h00 = 2.0 * t3 - 3.0 * t2 + 1.0
        h10 = t3 - 2.0 * t2 + t
        h01 = -2.0 * t3 + 3.0 * t2
        h11 = t3 - t2
        return clamp(h00 * ys[lo] + h10 * h * tangents[lo] + h01 * ys[lo + 1] + h11 * h * tangents[lo + 1])

    return evaluate


def local_tag(tag):
    return tag.split("}", 1)[1] if "}" in tag else tag


def parse_xmp(path):
    """Extract Camera Raw / Lightroom crs:* parameters and curves from an .xmp file."""
    tree = ET.parse(path)
    root = tree.getroot()
    params = {}
    lists = {}

    for elem in root.iter():
        for attr_k, attr_v in elem.attrib.items():
            if attr_k.startswith("{" + CRS_NS + "}") or attr_k.startswith("crs:"):
                params[local_tag(attr_k)] = attr_v.strip()

        if elem.tag.startswith("{" + CRS_NS + "}"):
            name = local_tag(elem.tag)
            items = [li.text.strip() for li in elem.iter("{" + RDF_NS + "}li") if li.text]
            if items:
                lists[name] = items
            elif elem.text and elem.text.strip():
                params[name] = elem.text.strip()

    return params, lists


def fparam(params, key, default=0.0):
    val = params.get(key)
    if val is None or val == "":
        return default
    try:
        return float(val)
    except ValueError:
        return default


def bparam(params, key):
    val = params.get(key, "").lower()
    return val in ("true", "1", "yes")


class XmpTransform:
    """Evaluates parsed Lightroom XMP color and tone adjustments on sRGB [0, 1] triples."""

    def __init__(self, params, lists):
        self.params = params
        self.lists = lists

        # White balance shift (handle both relative Incremental* and absolute Temperature)
        inc_temp = fparam(params, "IncrementalTemperature", 0.0)
        if inc_temp == 0.0 and "Temperature" in params:
            abs_temp = fparam(params, "Temperature", 5500.0)
            # Normalize around 5500K daylight baseline if an absolute Kelvin is stored
            inc_temp = clamp((abs_temp - 5500.0) / 45.0, -100.0, 100.0)
        self.temp = inc_temp / 100.0

        inc_tint = fparam(params, "IncrementalTint", 0.0)
        if inc_tint == 0.0 and "Tint" in params:
            inc_tint = clamp(fparam(params, "Tint", 0.0), -100.0, 100.0)
        self.tint = inc_tint / 100.0

        # Basic tone controls
        self.exposure = fparam(params, "Exposure2012", fparam(params, "Exposure", 0.0))
        self.contrast = fparam(params, "Contrast2012", fparam(params, "Contrast", 0.0)) / 100.0
        self.highlights = fparam(params, "Highlights2012", 0.0) / 100.0
        self.shadows = fparam(params, "Shadows2012", 0.0) / 100.0
        self.whites = fparam(params, "Whites2012", 0.0) / 100.0
        self.blacks = fparam(params, "Blacks2012", 0.0) / 100.0

        # Parametric tone curve
        self.para_shadows = fparam(params, "ParametricShadows", 0.0) / 100.0
        self.para_darks = fparam(params, "ParametricDarks", 0.0) / 100.0
        self.para_lights = fparam(params, "ParametricLights", 0.0) / 100.0
        self.para_highlights = fparam(params, "ParametricHighlights", 0.0) / 100.0
        self.split_shadow = fparam(params, "ParametricShadowSplit", 25.0) / 100.0
        self.split_mid = fparam(params, "ParametricMidtoneSplit", 50.0) / 100.0
        self.split_high = fparam(params, "ParametricHighlightSplit", 75.0) / 100.0

        # Point tone curves (PV2012 preferred, fallback to legacy ToneCurve*)
        master_pts = parse_curve_points(lists.get("ToneCurvePV2012") or lists.get("ToneCurve") or [])
        red_pts = parse_curve_points(lists.get("ToneCurvePV2012Red") or lists.get("ToneCurveRed") or [])
        green_pts = parse_curve_points(lists.get("ToneCurvePV2012Green") or lists.get("ToneCurveGreen") or [])
        blue_pts = parse_curve_points(lists.get("ToneCurvePV2012Blue") or lists.get("ToneCurveBlue") or [])

        self.curve_master = build_monotone_spline(master_pts)
        self.curve_r = build_monotone_spline(red_pts)
        self.curve_g = build_monotone_spline(green_pts)
        self.curve_b = build_monotone_spline(blue_pts)

        # Presence / Monochrome
        self.vibrance = fparam(params, "Vibrance", 0.0) / 100.0
        self.saturation = fparam(params, "Saturation", 0.0) / 100.0
        self.grayscale = bparam(params, "ConvertToGrayscale")
        self.gray_mixer = [fparam(params, "GrayMixer" + name, 0.0) / 100.0 for name, _ in GRAY_BANDS]

        # HSL 8-band adjustments
        self.hsl_h = [fparam(params, "HueAdjustment" + name, 0.0) / 100.0 for name, _ in HSL_BANDS]
        self.hsl_s = [fparam(params, "SaturationAdjustment" + name, 0.0) / 100.0 for name, _ in HSL_BANDS]
        self.hsl_l = [fparam(params, "LuminanceAdjustment" + name, 0.0) / 100.0 for name, _ in HSL_BANDS]

        # Color Grading (fallback to SplitToning if ColorGrade* is absent)
        self.cg_shadow_h = fparam(params, "ColorGradeShadowHue", fparam(params, "SplitToningShadowHue", 0.0))
        self.cg_shadow_s = fparam(params, "ColorGradeShadowSat", fparam(params, "SplitToningShadowSaturation", 0.0)) / 100.0
        self.cg_shadow_l = fparam(params, "ColorGradeShadowLum", 0.0) / 100.0
        self.cg_mid_h = fparam(params, "ColorGradeMidtoneHue", 0.0)
        self.cg_mid_s = fparam(params, "ColorGradeMidtoneSat", 0.0) / 100.0
        self.cg_mid_l = fparam(params, "ColorGradeMidtoneLum", 0.0) / 100.0
        self.cg_high_h = fparam(params, "ColorGradeHighlightHue", fparam(params, "SplitToningHighlightHue", 0.0))
        self.cg_high_s = fparam(params, "ColorGradeHighlightSat", fparam(params, "SplitToningHighlightSaturation", 0.0)) / 100.0
        self.cg_high_l = fparam(params, "ColorGradeHighlightLum", 0.0) / 100.0
        self.cg_global_h = fparam(params, "ColorGradeGlobalHue", 0.0)
        self.cg_global_s = fparam(params, "ColorGradeGlobalSat", 0.0) / 100.0
        self.cg_global_l = fparam(params, "ColorGradeGlobalLum", 0.0) / 100.0
        self.cg_blending = fparam(params, "ColorGradeBlending", 50.0) / 100.0
        self.cg_balance = fparam(params, "ColorGradeBalance", fparam(params, "SplitToningBalance", 0.0)) / 100.0

        # Camera Calibration primaries
        self.cal_shadow_tint = fparam(params, "ShadowTint", 0.0) / 100.0
        self.cal_r_hue = fparam(params, "RedHue", 0.0) / 100.0
        self.cal_r_sat = fparam(params, "RedSaturation", 0.0) / 100.0
        self.cal_g_hue = fparam(params, "GreenHue", 0.0) / 100.0
        self.cal_g_sat = fparam(params, "GreenSaturation", 0.0) / 100.0
        self.cal_b_hue = fparam(params, "BlueHue", 0.0) / 100.0
        self.cal_b_sat = fparam(params, "BlueSaturation", 0.0) / 100.0

    def _parametric_curve(self, x):
        if (
            self.para_shadows == 0.0
            and self.para_darks == 0.0
            and self.para_lights == 0.0
            and self.para_highlights == 0.0
        ):
            return x
        w_shad = max(0.0, 1.0 - x / max(0.05, self.split_shadow)) ** 1.6
        w_dark = math.exp(-((x - 0.5 * (self.split_shadow + self.split_mid)) ** 2) / 0.045)
        w_light = math.exp(-((x - 0.5 * (self.split_mid + self.split_high)) ** 2) / 0.045)
        w_high = max(0.0, (x - self.split_high) / max(0.05, 1.0 - self.split_high)) ** 1.6
        envelope = math.sin(math.pi * clamp(x))
        delta = (
            self.para_shadows * w_shad
            + self.para_darks * w_dark
            + self.para_lights * w_light
            + self.para_highlights * w_high
        ) * (0.18 * envelope + 0.06 * x * (1.0 - x))
        return clamp(x + delta)

    def apply(self, r_in, g_in, b_in):
        # 1. Linear-light Exposure + White Balance
        lr = srgb_to_linear(r_in)
        lg = srgb_to_linear(g_in)
        lb = srgb_to_linear(b_in)

        if self.exposure != 0.0:
            ev_gain = 2.0 ** self.exposure
            lr *= ev_gain
            lg *= ev_gain
            lb *= ev_gain

        if self.temp != 0.0 or self.tint != 0.0:
            lr *= 1.0 + 0.22 * self.temp + 0.08 * self.tint
            lg *= 1.0 - 0.14 * self.tint
            lb *= 1.0 - 0.24 * self.temp + 0.08 * self.tint

        # Camera calibration shadow tint in linear shadows
        if self.cal_shadow_tint != 0.0:
            luma_lin = 0.2126 * lr + 0.7152 * lg + 0.0722 * lb
            shad_w = max(0.0, 1.0 - luma_lin * 3.0)
            lg = max(0.0, lg * (1.0 - 0.15 * self.cal_shadow_tint * shad_w))

        r = linear_to_srgb(lr)
        g = linear_to_srgb(lg)
        b = linear_to_srgb(lb)

        # 2. Whites / Blacks / Highlights / Shadows / Contrast in display sRGB
        if self.whites != 0.0 or self.blacks != 0.0:
            blk_lift = 0.07 * self.blacks
            wht_gain = 1.0 + 0.14 * self.whites
            r = clamp((r + blk_lift) * wht_gain)
            g = clamp((g + blk_lift) * wht_gain)
            b = clamp((b + blk_lift) * wht_gain)

        if self.shadows != 0.0 or self.highlights != 0.0:
            lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
            shad_mask = ((1.0 - lum) ** 2.2) * (1.0 - 0.3 * (1.0 - lum))
            high_mask = (lum ** 2.2) * (1.0 - 0.3 * lum)
            shift = 0.26 * self.shadows * shad_mask + 0.26 * self.highlights * high_mask
            if lum > 1e-6:
                scale = clamp(lum + shift) / lum
                r = clamp(r * scale)
                g = clamp(g * scale)
                b = clamp(b * scale)
            elif shift > 0.0:
                r = g = b = clamp(shift)

        if self.contrast != 0.0:
            # Smooth S-curve anchored at 0.5
            k = 1.0 + 0.65 * self.contrast
            def contrast_ch(v):
                if v <= 0.0 or v >= 1.0:
                    return clamp(v)
                s = 0.5 * ((2.0 * v) ** k) if v < 0.5 else 1.0 - 0.5 * ((2.0 * (1.0 - v)) ** k)
                return clamp(s)
            r = contrast_ch(r)
            g = contrast_ch(g)
            b = contrast_ch(b)

        # 3. Parametric + Point Tone Curves (Master + R/G/B)
        r = self.curve_r(self.curve_master(self._parametric_curve(r)))
        g = self.curve_g(self.curve_master(self._parametric_curve(g)))
        b = self.curve_b(self.curve_master(self._parametric_curve(b)))

        # 4. Camera Calibration primary hue/sat shifts
        if any(abs(v) > 1e-6 for v in (self.cal_r_hue, self.cal_r_sat, self.cal_g_hue, self.cal_g_sat, self.cal_b_hue, self.cal_b_sat)):
            h, s, l = rgb_to_hsl(r, g, b)
            if s > 1e-4:
                w_r = max(0.0, 1.0 - hue_dist_deg(h, 0.0) / 90.0)
                w_g = max(0.0, 1.0 - hue_dist_deg(h, 120.0) / 90.0)
                w_b = max(0.0, 1.0 - hue_dist_deg(h, 240.0) / 90.0)
                h = (h + 24.0 * (w_r * self.cal_r_hue + w_g * self.cal_g_hue + w_b * self.cal_b_hue)) % 360.0
                s = clamp(s * (1.0 + 0.35 * (w_r * self.cal_r_sat + w_g * self.cal_g_sat + w_b * self.cal_b_sat)))
                r, g, b = hsl_to_rgb(h, s, l)

        # 5. HSL 8-band mixer (or Grayscale mixer)
        has_hsl = any(abs(v) > 1e-6 for v in self.hsl_h + self.hsl_s + self.hsl_l)
        if self.grayscale:
            h, s, l = rgb_to_hsl(r, g, b)
            base_gray = 0.299 * r + 0.587 * g + 0.114 * b
            mix_delta = 0.0
            for idx, (_, center) in enumerate(GRAY_BANDS):
                d = hue_dist_deg(h, center)
                if d < 45.0:
                    w = (1.0 - d / 45.0) * s
                    mix_delta += w * self.gray_mixer[idx]
            gray_v = clamp(base_gray + 0.25 * mix_delta)
            r = g = b = gray_v
        elif has_hsl:
            h, s, l = rgb_to_hsl(r, g, b)
            if s > 1e-4:
                dh = ds = dl = 0.0
                for idx, (_, center) in enumerate(HSL_BANDS):
                    d = hue_dist_deg(h, center)
                    if d < 45.0:
                        w = 1.0 - d / 45.0
                        dh += w * self.hsl_h[idx]
                        ds += w * self.hsl_s[idx]
                        dl += w * self.hsl_l[idx]
                h = (h + 25.0 * dh) % 360.0
                s = clamp(s * (1.0 + 0.65 * ds))
                l = clamp(l + 0.22 * dl * s * (1.0 - abs(2.0 * l - 1.0)))
                r, g, b = hsl_to_rgb(h, s, l)

        # 6. Vibrance & Saturation
        if not self.grayscale and (self.vibrance != 0.0 or self.saturation != 0.0):
            lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
            mx = max(r, g, b)
            mn = min(r, g, b)
            sat_cur = mx - mn
            vib_gain = self.vibrance * (1.0 - sat_cur) * 0.75
            sat_gain = 1.0 + self.saturation + vib_gain
            if sat_gain < 0.0:
                sat_gain = 0.0
            r = clamp(lum + (r - lum) * sat_gain)
            g = clamp(lum + (g - lum) * sat_gain)
            b = clamp(lum + (b - lum) * sat_gain)

        # 7. Color Grading / Split Toning
        if any(
            abs(v) > 1e-6
            for v in (
                self.cg_shadow_s, self.cg_shadow_l,
                self.cg_mid_s, self.cg_mid_l,
                self.cg_high_s, self.cg_high_l,
                self.cg_global_s, self.cg_global_l,
            )
        ):
            lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
            pivot = clamp(0.5 - 0.25 * self.cg_balance, 0.15, 0.85)
            blend_pow = 1.0 + (1.0 - self.cg_blending) * 1.6
            w_sh = clamp((pivot - lum) / max(0.05, pivot)) ** blend_pow
            w_hi = clamp((lum - pivot) / max(0.05, 1.0 - pivot)) ** blend_pow
            w_mid = clamp(1.0 - w_sh - w_hi)

            def apply_grade(cr, cg, cb, hue_deg, sat_amt, lum_amt, weight):
                if weight <= 1e-5:
                    return cr, cg, cb
                if lum_amt != 0.0:
                    delta_l = 0.14 * lum_amt * weight
                    cr = clamp(cr + delta_l)
                    cg = clamp(cg + delta_l)
                    cb = clamp(cb + delta_l)
                if sat_amt > 1e-5:
                    tr, tg, tb = hsl_to_rgb(hue_deg, 1.0, 0.5)
                    # Soft tint preserving tonal luminance
                    t_lum = 0.2126 * tr + 0.7152 * tg + 0.0722 * tb
                    mix = 0.28 * sat_amt * weight
                    cr = clamp(cr + (tr - t_lum) * mix)
                    cg = clamp(cg + (tg - t_lum) * mix)
                    cb = clamp(cb + (tb - t_lum) * mix)
                return cr, cg, cb

            r, g, b = apply_grade(r, g, b, self.cg_shadow_h, self.cg_shadow_s, self.cg_shadow_l, w_sh)
            r, g, b = apply_grade(r, g, b, self.cg_mid_h, self.cg_mid_s, self.cg_mid_l, w_mid)
            r, g, b = apply_grade(r, g, b, self.cg_high_h, self.cg_high_s, self.cg_high_l, w_hi)
            r, g, b = apply_grade(r, g, b, self.cg_global_h, self.cg_global_s, self.cg_global_l, 1.0)

        return r, g, b


def convert_file(xmp_path, out_path, size=33, strength=1.0):
    params, lists = parse_xmp(xmp_path)
    tx = XmpTransform(params, lists)
    title = Path(xmp_path).stem.replace("_", " ")

    out_path = Path(out_path)
    out_path.parent.mkdir(parents=True, exist_ok=True)

    # Exact Cube.java order: red changes fastest -> (b outer, g middle, r inner)
    denom = float(size - 1)
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(f'TITLE "{title}"\n')
        f.write("# Generated by tools/xmp_to_cube.py for Sony Alpha Film Sim (/LUTS/)\n")
        f.write("DOMAIN_MIN 0.0 0.0 0.0\n")
        f.write("DOMAIN_MAX 1.0 1.0 1.0\n")
        f.write(f"LUT_3D_SIZE {size}\n")
        for bi in range(size):
            b0 = bi / denom
            for gi in range(size):
                g0 = gi / denom
                for ri in range(size):
                    r0 = ri / denom
                    r1, g1, b1 = tx.apply(r0, g0, b0)
                    if strength < 1.0:
                        r1 = r0 + (r1 - r0) * strength
                        g1 = g0 + (g1 - g0) * strength
                        b1 = b0 + (b1 - b0) * strength
                    f.write(f"{clamp(r1):.6f} {clamp(g1):.6f} {clamp(b1):.6f}\n")


def main():
    parser = argparse.ArgumentParser(
        description="Convert Lightroom .xmp preset(s) into 33-point .cube LUT(s) for Sony A7II Film Sim (/LUTS/)."
    )
    parser.add_argument("input", help="Path to an .xmp file or directory containing .xmp files")
    parser.add_argument("-o", "--output", help="Output .cube file or output directory (default: beside input)")
    parser.add_argument("--size", type=int, default=33, choices=[17, 33, 65], help="3D LUT grid size (default: 33)")
    parser.add_argument("--strength", type=float, default=1.0, help="Look strength blend 0.0..1.0 (default: 1.0)")
    args = parser.parse_args()

    strength = clamp(args.strength, 0.0, 1.0)
    src = Path(args.input)
    if not src.exists():
        print(f"Error: input not found: {src}", file=sys.stderr)
        return 1

    if src.is_dir():
        out_dir = Path(args.output) if args.output else src
        xmp_files = sorted(p for p in src.iterdir() if p.is_file() and p.suffix.lower() == ".xmp")
        if not xmp_files:
            print(f"No .xmp files found in {src}", file=sys.stderr)
            return 1
        for xmp in xmp_files:
            dst = out_dir / (xmp.stem + ".cube")
            convert_file(xmp, dst, size=args.size, strength=strength)
            print(f"Converted: {xmp.name} -> {dst}")
        return 0

    if src.suffix.lower() != ".xmp":
        print(f"Warning: {src.name} does not have .xmp extension, attempting parse anyway...", file=sys.stderr)

    if args.output:
        out_p = Path(args.output)
        if out_p.is_dir() or str(args.output).endswith(os.sep):
            dst = out_p / (src.stem + ".cube")
        else:
            dst = out_p
    else:
        dst = src.with_suffix(".cube")

    convert_file(src, dst, size=args.size, strength=strength)
    print(f"Converted: {src.name} -> {dst} ({args.size}x{args.size}x{args.size})")
    return 0


if __name__ == "__main__":
    sys.exit(main())

