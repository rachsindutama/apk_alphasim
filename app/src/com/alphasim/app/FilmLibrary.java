package com.alphasim.app;

import android.content.res.AssetManager;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The film stocks bundled in assets/films.txt, grouped by brand in file order. */
public class FilmLibrary {
    public static class Film {
        public final String file;
        public final String name;
        public final String brand;
        public final String type;
        /** Mean error (0-255) between the original LUT and what the camera can reproduce. */
        public final float error;
        /** Set for the user's own LUTs: the converted look on the card, instead of an app asset. */
        public final File external;
        /** Original .cube file path on SD card when loaded via CustomLuts, else null. */
        public final String sourcePath;

        Film(String file, String name, String brand, String type, float error) {
            this(file, name, brand, type, error, null, null);
        }

        Film(String file, String name, String brand, String type, float error, File external) {
            this(file, name, brand, type, error, external, null);
        }

        Film(String file, String name, String brand, String type, float error, File external, String sourcePath) {
            this.file = file;
            this.name = name;
            this.brand = brand;
            this.type = type;
            this.error = error;
            this.external = external;
            this.sourcePath = sourcePath;
        }

        /** Designed directly in the camera's model, so it reproduces exactly (error stored as -1). */
        public boolean designed() {
            return error < 0;
        }

        /** 3 stars = very close to the original LUT, 1 star = rough approximation. */
        public int stars() {
            return designed() || error < 4 ? 3 : error < 10 ? 2 : 1;
        }

        public boolean isXmp() {
            return (file != null && file.startsWith("xmp:"))
                    || (sourcePath != null && sourcePath.toUpperCase().endsWith(".XMP"));
        }
    }

    /** Tone curve (1024 points, 0-1023) and 3x3 matrix (x1024, row-major) for one film. */
    public static class Look {
        public final int[] gamma = new int[1024];
        public final int[] matrix = new int[9];
    }

    private final List<Film> bundled = new ArrayList<Film>();
    private final List<Film> customFilms = new ArrayList<Film>();
    private final Set<String> hidden = new HashSet<String>();
    private final List<Film> films = new ArrayList<Film>();
    private final List<String> brands = new ArrayList<String>();

    public FilmLibrary(AssetManager assets) throws IOException {
        this(new BufferedReader(new InputStreamReader(assets.open("films.txt"), "UTF-8")));
    }

    public FilmLibrary(BufferedReader br) throws IOException {
        try {
            String line;
            while ((line = br.readLine()) != null) {
                String[] f = line.split("\\|");
                if (f.length < 5) continue;
                bundled.add(new Film(f[0], f[1], f[2], f[3], Float.parseFloat(f[4])));
            }
        } finally {
            br.close();
        }
        rebuild();
    }

    public static String hiddenKey(Film f) {
        return f == null ? "" : f.brand + "|" + f.name;
    }

    private void rebuild() {
        films.clear();
        brands.clear();
        if (!customFilms.isEmpty()) {
            films.addAll(customFilms);
            brands.add(CustomLuts.BRAND);
        }
        for (Film f : bundled) {
            if (hidden.contains(hiddenKey(f))) continue;
            films.add(f);
            if (!brands.contains(f.brand)) brands.add(f.brand);
        }
        if (films.isEmpty() && !bundled.isEmpty()) {
            Film first = bundled.get(0);
            hidden.remove(hiddenKey(first));
            films.add(first);
            brands.add(first.brand);
        }
    }

    public List<Film> all() {
        return films;
    }

    public List<String> brands() {
        return brands;
    }

    public List<Film> byBrand(String brand) {
        List<Film> out = new ArrayList<Film>();
        for (Film f : films) {
            if (f.brand.equals(brand)) out.add(f);
        }
        return out;
    }

    public Film find(String file) {
        for (Film f : films) {
            if (f.file.equals(file)) return f;
        }
        return null;
    }

    public Film findBySourcePath(String path) {
        if (path == null || path.length() == 0) return null;
        for (Film f : films) {
            if (path.equals(f.sourcePath)) return f;
        }
        return null;
    }

    public Film findByName(String brand, String name) {
        if (name == null || name.length() == 0) return null;
        for (Film f : films) {
            if (brand.equals(f.brand) && name.equals(f.name)) return f;
        }
        return null;
    }

    /** Safe fallback recipe (Portra 400 if bundled, otherwise the first built-in look). */
    public Film defaultFilm() {
        Film preferred = findByName("Kodak", "Portra 400");
        if (preferred != null) return preferred;
        for (Film f : films) {
            if (f.external == null) return f;
        }
        return films.isEmpty() ? null : films.get(0);
    }

    /** Puts the user's LUTs in their own brand at the front of the list (replacing any from before). */
    public void setCustom(List<Film> custom) {
        customFilms.clear();
        if (custom != null) customFilms.addAll(custom);
        rebuild();
    }

    /** Hides the specified built-in films (keyed by "brand|name") and rebuilds active brands/films. */
    public void setHidden(Set<String> hiddenKeys) {
        hidden.clear();
        if (hiddenKeys != null) hidden.addAll(hiddenKeys);
        rebuild();
    }

    public int hiddenCount() {
        return hidden.size();
    }

    public List<Film> bundledByBrand(String brand) {
        List<Film> out = new ArrayList<Film>();
        for (Film f : bundled) {
            if (f.brand.equals(brand)) out.add(f);
        }
        return out;
    }

    private static int readIntBE(byte[] buf, int off) {
        return ((buf[off] & 0xFF) << 24)
                | ((buf[off + 1] & 0xFF) << 16)
                | ((buf[off + 2] & 0xFF) << 8)
                | (buf[off + 3] & 0xFF);
    }

    public static Look load(AssetManager assets, Film film) throws IOException {
        if (film.isXmp() && film.external != null) {
            return XmpParser.loadCached(film.external);
        }
        DataInputStream in = new DataInputStream(film.external != null
                ? new FileInputStream(film.external) : assets.open("films/" + film.file));
        try {
            byte[] buf = new byte[4136];
            in.readFully(buf);
            if (readIntBE(buf, 0) != 1) throw new IOException("bad film file " + film.file);
            Look look = new Look();
            int off = 4;
            for (int i = 0; i < 1024; i++, off += 4) look.gamma[i] = readIntBE(buf, off);
            for (int i = 0; i < 9; i++, off += 4) look.matrix[i] = readIntBE(buf, off);
            return look;
        } finally {
            in.close();
        }
    }
}
