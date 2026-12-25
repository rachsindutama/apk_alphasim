package com.alphasim.app;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The user's own .cube LUTs and .xmp presets from the LUTS folder on the card.
 * Phase 1 loads .xmp and already-cached .cube presets immediately; Phase 2 converts
 * uncached .cube files smallest-first and publishes progress after each conversion.
 */
public class CustomLuts {
    public static final String BRAND = "My LUTs";

    public interface Listener {
        void onConverting(int index, int total, String name);

        void onFailed(String name, String reason);

        void onProgress(List<FilmLibrary.Film> ready);

        void onLog(String msg);
    }

    private final File lutDir, altLutDir, fallbackLutDir, cacheDir;

    public CustomLuts(File cardRoot) {
        lutDir = new File(cardRoot, "LUTS");
        altLutDir = new File(new File(cardRoot, "ALPHASIM"), "LUTS");
        fallbackLutDir = new File("/mnt/sdcard/LUTS");
        cacheDir = new File(new File(cardRoot, "ALPHASIM"), "LUTCACHE");
    }

    private File resolveLutDir() {
        if (!scanPresetFiles(lutDir).isEmpty()) return lutDir;
        if (!scanPresetFiles(altLutDir).isEmpty()) return altLutDir;
        if (!scanPresetFiles(fallbackLutDir).isEmpty()) return fallbackLutDir;
        if (lutDir.isDirectory()) return lutDir;
        if (altLutDir.isDirectory()) return altLutDir;
        return fallbackLutDir;
    }

    /** Returns the canonical label stored in InternalLuts for an SD .xmp/.cube/.cub file. */
    public static String expectedLabel(File f) {
        return (isXmpFile(f) ? "[XMP] " : "[LUT] ") + displayName(f);
    }

    private static List<File> scanPresetFiles(File dir) {
        List<File> items = new ArrayList<File>();
        if (dir == null) return items;
        File[] files = dir.listFiles();
        if (files == null) return items;
        for (File f : files) {
            String rawName = f.getName();
            // Skip macOS AppleDouble/hidden clutter files like ._Bright Night.cube or .DS_Store
            if (rawName.startsWith(".") || f.isDirectory()) continue;
            String n = rawName.toUpperCase();
            if (n.endsWith(".CUBE") || n.endsWith(".CUB") || n.endsWith(".XMP")) {
                items.add(f);
            }
        }
        Collections.sort(items, new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return items;
    }

    /** Returns sorted preset files (.cube, .cub, .xmp) currently visible in SD /LUTS/. */
    public List<File> listSdFiles() {
        return scanPresetFiles(resolveLutDir());
    }

    /** Imports a single .cube/.cub/.xmp file from SD card directly into camera internal memory (SD stays read-only). */
    public boolean importSingleFile(File f, InternalLuts store, Listener listener) {
        if (store == null || !existsFile(f)) return false;
        boolean ok;
        if (isXmpFile(f)) {
            ok = importXmpToStore(f, store, listener);
        } else {
            File cache = cacheFile(f);
            if (existsFile(cache)) {
                ok = saveCachedCubeToStore(f, cache, store, listener);
            } else {
                ok = convertCubeToStore(f, 1, 1, store, listener, false, false);
            }
        }
        if (ok && listener != null) {
            listener.onProgress(store.loadSaved());
        }
        return ok;
    }

    /**
     * Decodes a single SD /LUTS/ .xmp or .cube/.cub file strictly in RAM for live preview
     * without writing anything to the SD card or camera internal memory.
     */
    public FilmLibrary.Look previewSdFile(File f) throws IOException {
        return previewSdFile(f, null, 0);
    }

    /**
     * Fast, abortable variant for interactive SD LUT preview.
     * Returns null immediately when cancelled via genCounter != expectedGen.
     */
    public FilmLibrary.Look previewSdFile(File f, AtomicInteger genCounter, int expectedGen) throws IOException {
        if (!existsFile(f)) throw new IOException("SD LUT file missing");
        if (genCounter != null && genCounter.get() != expectedGen) return null;
        if (isXmpFile(f)) {
            return XmpParser.loadCached(f);
        }
        File cache = cacheFile(f);
        if (existsFile(cache)) {
            FilmLibrary.Film cached = new FilmLibrary.Film("preview:" + f.getName(), f.getName(), BRAND, "Custom", 0f, cache, null);
            return FilmLibrary.load(null, cached);
        }
        Cube cube = Cube.load(f);
        if (genCounter != null && genCounter.get() != expectedGen) return null;
        LutParams p = Decomposer.decomposeFast(cube, genCounter, expectedGen);
        if (p == null) return null;
        FilmLibrary.Look lk = new FilmLibrary.Look();
        System.arraycopy(p.gamma, 0, lk.gamma, 0, 1024);
        System.arraycopy(p.matrix, 0, lk.matrix, 0, 9);
        return lk;
    }

    private boolean importXmpToStore(File f, InternalLuts store, Listener listener) {
        String label = "[XMP] " + displayName(f);
        try {
            FilmLibrary.Look look = XmpParser.loadCached(f);
            String id = String.format("XMP_%08X", displayName(f).toUpperCase().hashCode());
            store.saveFromLook(id, label, "XMP Preset", -1f, look);
            return true;
        } catch (Throwable t) {
            String why = t.getMessage() != null ? t.getMessage() : t.toString();
            if (listener != null) listener.onFailed(label, why);
            return false;
        }
    }

    private boolean saveCachedCubeToStore(File f, File cache, InternalLuts store, Listener listener) {
        String label = "[LUT] " + displayName(f);
        File err = new File(cacheDir, cache.getName().replace(".BIN", ".TXT"));
        try {
            String id = String.format("LUT_%08X", displayName(f).toUpperCase().hashCode());
            store.saveFromBinFile(id, label, "Custom", readError(err), cache);
            return true;
        } catch (Throwable t) {
            String why = t.getMessage() != null ? t.getMessage() : t.toString();
            if (listener != null) listener.onFailed(label, why);
            return false;
        }
    }

    private boolean convertCubeToStore(File f, int index, int total, InternalLuts store, Listener listener,
            boolean markBadOnError, boolean writeSdCache) {
        File cache = cacheFile(f);
        File err = new File(cacheDir, cache.getName().replace(".BIN", ".TXT"));
        String label = "[LUT] " + displayName(f);
        try {
            if (listener != null) listener.onConverting(index, total, label);
            Cube cube = Cube.load(f);
            LutParams p = Decomposer.decompose(cube);
            double errVal = meanError(cube, p);
            String id = String.format("LUT_%08X", displayName(f).toUpperCase().hashCode());
            if (writeSdCache) {
                File tmp = new File(cacheDir, cache.getName() + ".TMP");
                p.save(tmp);
                writeError(err, errVal);
                if (tmp.renameTo(cache)) {
                    store.saveFromBinFile(id, label, "Custom", (float) errVal, cache);
                    return true;
                }
            }
            FilmLibrary.Look lk = new FilmLibrary.Look();
            System.arraycopy(p.gamma, 0, lk.gamma, 0, 1024);
            System.arraycopy(p.matrix, 0, lk.matrix, 0, 9);
            store.saveFromLook(id, label, "Custom", (float) errVal, lk);
            return true;
        } catch (Throwable t) {
            String why = t instanceof OutOfMemoryError ? "too big for the camera's memory"
                    : t.getMessage() != null && t.getMessage().startsWith("bad cube") ? "not a valid .cube file"
                    : t.getMessage() != null ? t.getMessage() : t.toString();
            if (listener != null) listener.onFailed(label, why);
            if (markBadOnError) {
                try {
                    writeError(badFile(f), -1);
                } catch (IOException ignored) {
                }
            }
            return false;
        }
    }

    /**
     * Loads permanently saved internal LUTs/XMPs immediately (survives SD card swaps),
     * then scans /LUTS/ on SD card to import any new presets into camera internal storage.
     */
    public List<FilmLibrary.Film> syncToInternal(InternalLuts store, boolean forceReimport, Listener listener) {
        if (forceReimport) {
            store.clearDismissed();
        }
        List<FilmLibrary.Film> saved = store.loadSaved();
        if (!saved.isEmpty() && listener != null) {
            listener.onProgress(saved);
        }

        File dir = resolveLutDir();
        if (!dir.isDirectory() && dir.listFiles() == null) {
            if (listener != null) listener.onLog("LUTS dir unreadable: " + dir.getAbsolutePath() + " (internal=" + saved.size() + ")");
            return saved;
        }
        List<File> items = scanPresetFiles(dir);
        if (items.isEmpty() && dir.listFiles() == null) {
            if (listener != null) listener.onLog("LUTS dir unreadable: " + dir.getAbsolutePath() + " (internal=" + saved.size() + ")");
            return saved;
        }
        if (listener != null) {
            listener.onLog("Syncing " + dir.getAbsolutePath() + ": " + items.size() + " SD presets (internal=" + saved.size() + ")");
        }

        // Phase 1: Sync .XMP presets and copy any already-cached SD .BIN files into internal storage (SD stays read-only)
        List<File> toConvert = new ArrayList<File>();
        boolean updated = false;
        for (File f : items) {
            if (isXmpFile(f)) {
                String label = expectedLabel(f);
                if (!forceReimport && store.isSavedOrDismissed(label)) continue;
                if (importXmpToStore(f, store, listener)) updated = true;
                continue;
            }
            String label = expectedLabel(f);
            if (!forceReimport && store.isSavedOrDismissed(label)) continue;
            File cache = cacheFile(f);
            if (existsFile(badFile(f))) continue;
            if (existsFile(cache)) {
                if (saveCachedCubeToStore(f, cache, store, listener)) updated = true;
            } else {
                toConvert.add(f);
            }
        }
        if (updated && listener != null) {
            listener.onProgress(store.loadSaved());
        }

        // Phase 2: Convert remaining uncached .cube/.cub files smallest-first and persist internally (SD stays read-only)
        Collections.sort(toConvert, new Comparator<File>() {
            public int compare(File a, File b) {
                long diff = a.length() - b.length();
                return diff < 0 ? -1 : diff > 0 ? 1 : a.getName().compareToIgnoreCase(b.getName());
            }
        });
        int converted = 0;
        int totalConvert = toConvert.size();
        for (File f : toConvert) {
            if (convertCubeToStore(f, ++converted, totalConvert, store, listener, false, false) && listener != null) {
                listener.onProgress(store.loadSaved());
            }
        }
        return store.loadSaved();
    }

    /** Finds, converts (if needed) and returns the user's .cube LUTs and .xmp presets. */
    public List<FilmLibrary.Film> load(Listener listener) {
        List<FilmLibrary.Film> out = new ArrayList<FilmLibrary.Film>();
        File dir = lutDir.isDirectory() ? lutDir : fallbackLutDir;
        File[] files = dir.listFiles();
        if (files == null) {
            if (listener != null) listener.onLog("LUTS dir unreadable: " + dir.getAbsolutePath());
            return out;
        }
        List<File> items = new ArrayList<File>();
        for (File f : files) {
            String rawName = f.getName();
            // Skip macOS AppleDouble/hidden clutter files like ._Bright Night.cube or .DS_Store
            if (rawName.startsWith(".") || f.isDirectory()) continue;
            String n = rawName.toUpperCase();
            if (n.endsWith(".CUBE") || n.endsWith(".CUB") || n.endsWith(".XMP")) {
                items.add(f);
            }
        }
        if (listener != null) {
            listener.onLog("LUTS dir " + dir.getAbsolutePath() + ": " + files.length + " entries, " + items.size() + " valid presets");
        }
        File[] sorted = items.toArray(new File[0]);
        Arrays.sort(sorted);
        cacheDir.mkdirs();

        List<File> toConvert = new ArrayList<File>();
        // Phase 1: load ALL .xmp presets and already-cached .cube .BINs right away
        for (File f : sorted) {
            if (isXmpFile(f)) {
                String label = "[XMP] " + displayName(f);
                try {
                    XmpParser.loadCached(f);
                    String key = String.format("xmp:%08X", (f.getName() + "|" + f.length() + "|" + f.lastModified()).hashCode());
                    out.add(new FilmLibrary.Film(key, label, BRAND, "XMP Preset", -1f, f, f.getAbsolutePath()));
                } catch (Throwable t) {
                    String why = t.getMessage() != null ? t.getMessage() : t.toString();
                    if (listener != null) listener.onFailed(label, why);
                }
                continue;
            }
            File cache = cacheFile(f);
            if (existsFile(badFile(f))) continue;
            if (existsFile(cache)) {
                File err = new File(cacheDir, cache.getName().replace(".BIN", ".TXT"));
                String label = "[LUT] " + displayName(f);
                out.add(new FilmLibrary.Film("custom:" + cache.getName(), label, BRAND, "Custom", readError(err), cache, f.getAbsolutePath()));
            } else {
                toConvert.add(f);
            }
        }

        if (!out.isEmpty() && listener != null) {
            listener.onProgress(sortedCopy(out));
        }

        // Phase 2: convert uncached .cube files smallest-first so 17/25/33-pt appear first
        Collections.sort(toConvert, new Comparator<File>() {
            public int compare(File a, File b) {
                long diff = a.length() - b.length();
                return diff < 0 ? -1 : diff > 0 ? 1 : a.getName().compareToIgnoreCase(b.getName());
            }
        });

        int converted = 0;
        int totalConvert = toConvert.size();
        for (File f : toConvert) {
            File cache = cacheFile(f);
            File err = new File(cacheDir, cache.getName().replace(".BIN", ".TXT"));
            String label = "[LUT] " + displayName(f);
            try {
                if (listener != null) listener.onConverting(++converted, totalConvert, label);
                Cube cube = Cube.load(f);
                LutParams p = Decomposer.decompose(cube);
                File tmp = new File(cacheDir, cache.getName() + ".TMP");
                p.save(tmp);
                writeError(err, meanError(cube, p));
                if (!tmp.renameTo(cache)) throw new IOException("could not save the conversion");
                out.add(new FilmLibrary.Film("custom:" + cache.getName(), label, BRAND, "Custom", readError(err), cache, f.getAbsolutePath()));
                if (listener != null) listener.onProgress(sortedCopy(out));
            } catch (Throwable t) {
                String why = t instanceof OutOfMemoryError ? "too big for the camera's memory"
                        : t.getMessage() != null && t.getMessage().startsWith("bad cube") ? "not a valid .cube file"
                        : t.getMessage() != null ? t.getMessage() : t.toString();
                if (listener != null) listener.onFailed(label, why);
                try {
                    writeError(badFile(f), -1);
                } catch (IOException ignored) {
                }
            }
        }
        return sortedCopy(out);
    }

    private static List<FilmLibrary.Film> sortedCopy(List<FilmLibrary.Film> src) {
        List<FilmLibrary.Film> copy = new ArrayList<FilmLibrary.Film>(src);
        Collections.sort(copy, new Comparator<FilmLibrary.Film>() {
            public int compare(FilmLibrary.Film a, FilmLibrary.Film b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return copy;
    }

    private static boolean existsFile(File f) {
        return f != null && f.exists() && !f.isDirectory();
    }

    private static boolean isXmpFile(File f) {
        return f.getName().toUpperCase().endsWith(".XMP");
    }

    /** 8.3-safe cache name tied to the LUT's name and size, so an edited LUT gets converted again. */
    private File cacheFile(File lut) {
        return new File(cacheDir, String.format("%08X.BIN", (lut.getName() + "|" + lut.length()).hashCode()));
    }

    private File badFile(File lut) {
        return new File(cacheDir, cacheFile(lut).getName().replace(".BIN", ".BAD"));
    }

    private static String displayName(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        return n.replace('_', ' ');
    }

    private static void writeError(File f, double err) throws IOException {
        FileWriter w = new FileWriter(f);
        try {
            w.write(String.valueOf(err));
        } finally {
            w.close();
        }
    }

    private static float readError(File f) {
        try {
            BufferedReader br = new BufferedReader(new FileReader(f));
            try {
                return Float.parseFloat(br.readLine().trim());
            } finally {
                br.close();
            }
        } catch (Exception e) {
            return 5f; // unknown: show it as "close"
        }
    }

    /** Mean RMS error (0-255) between the LUT and what the camera pipeline will produce. */
    static double meanError(Cube cube, LutParams p) {
        int g = 17, n = g * g * g;
        float[] x = new float[n * 3];
        int k = 0;
        for (int r = 0; r < g; r++) for (int gg = 0; gg < g; gg++) for (int b = 0; b < g; b++) {
            x[k++] = r / (float) (g - 1);
            x[k++] = gg / (float) (g - 1);
            x[k++] = b / (float) (g - 1);
        }
        float[] target = new float[n * 3];
        cube.sample(x, target);
        double sum = 0;
        for (int i = 0; i < n; i++) {
            double[] u = new double[3];
            for (int c = 0; c < 3; c++) {
                double pos = x[i * 3 + c] * 1023;
                int a = Math.min((int) pos, 1022);
                double fr = pos - a;
                u[c] = (p.gamma[a] * (1 - fr) + p.gamma[a + 1] * fr) / 1023.0;
            }
            double e = 0;
            for (int j = 0; j < 3; j++) {
                double o = 0;
                for (int c = 0; c < 3; c++) o += p.matrix[j * 3 + c] / 1024.0 * u[c];
                o = Math.max(0, Math.min(1, o));
                double d = (o - target[i * 3 + j]) * 255;
                e += d * d;
            }
            sum += Math.sqrt(e / 3);
        }
        return sum / n;
    }
}
