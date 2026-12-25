package com.alphasim.app;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Persistent internal-storage repository for custom PNG frame overlays.
 * Stored inside the app's private internal directory (getFilesDir()/saved_frames)
 * so imported frames survive SD/MMC card swaps or formatting.
 */
public class InternalFrames {
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_FILES = 32;
    private static final byte[] PNG_MAGIC = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private final File dir;

    public InternalFrames(Context ctx) {
        this(new File(ctx.getFilesDir(), "saved_frames"));
    }

    public InternalFrames(File dir) {
        this.dir = dir;
    }

    public File getInternalDir() {
        return dir;
    }

    public static boolean isValidFileName(String name) {
        if (name == null || name.length() == 0) return false;
        if (name.indexOf('\0') >= 0 || name.indexOf("..") >= 0
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) return false;
        return !name.startsWith(".") && name.toUpperCase().endsWith(".PNG");
    }

    public static String sanitizeFileName(String raw) {
        if (raw == null) return "frame.png";
        String s = raw;
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        s = s.trim();
        StringBuilder clean = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            clean.append(ok ? c : '_');
        }
        String out = clean.toString();
        while (out.startsWith(".")) out = out.substring(1);
        while (out.indexOf("..") >= 0) out = out.replace("..", ".");
        String base;
        if (out.toUpperCase().endsWith(".PNG")) {
            base = out.substring(0, out.length() - 4);
        } else {
            base = out;
        }
        while (base.endsWith(".")) base = base.substring(0, base.length() - 1);
        if (base.length() > 56) base = base.substring(0, 56);
        if (base.length() == 0) base = "frame";
        return base + ".png";
    }

    public static String displayName(String fileName) {
        if (fileName == null || fileName.length() == 0) return "Off";
        String base = fileName;
        if (base.toUpperCase().endsWith(".PNG")) {
            base = base.substring(0, base.length() - 4);
        }
        return base.replace('_', ' ');
    }

    public synchronized List<String> listSaved() {
        List<String> out = new ArrayList<String>();
        if (dir == null || !dir.exists() || !dir.isDirectory()) return out;
        File[] files = dir.listFiles();
        if (files == null) return out;
        Arrays.sort(files, new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File f : files) {
            if (out.size() >= MAX_FILES) break;
            String n = f.getName();
            if (f.isFile() && isValidFileName(n)) {
                out.add(n);
            }
        }
        return out;
    }

    public synchronized File getSavedFile(String fileName) {
        if (dir == null || !isValidFileName(fileName)) return null;
        File candidate = new File(dir, fileName);
        if (!candidate.exists() || !candidate.isFile()) return null;
        try {
            String dirCanon = dir.getCanonicalPath();
            if (!dirCanon.endsWith(File.separator)) dirCanon += File.separator;
            String fileCanon = candidate.getCanonicalPath();
            if (fileCanon.startsWith(dirCanon)) return candidate;
        } catch (IOException ignored) {
        }
        return null;
    }

    public synchronized String importFromSd(File src) throws IOException {
        if (src == null || !src.exists() || !src.isFile()) {
            throw new IOException("File PNG tidak ditemukan");
        }
        long len = src.length();
        if (len <= PNG_MAGIC.length) {
            throw new IOException("File PNG kosong/rusak");
        }
        if (len > MAX_BYTES) {
            throw new IOException("Ukuran PNG > 4 MB");
        }
        byte[] header = new byte[PNG_MAGIC.length];
        FileInputStream checkIn = new FileInputStream(src);
        try {
            int got = 0;
            while (got < header.length) {
                int r = checkIn.read(header, got, header.length - got);
                if (r < 0) break;
                got += r;
            }
            if (got < header.length) {
                throw new IOException("Header PNG tidak valid");
            }
            for (int i = 0; i < PNG_MAGIC.length; i++) {
                if (header[i] != PNG_MAGIC[i]) {
                    throw new IOException("Bukan file PNG asli");
                }
            }
        } finally {
            try { checkIn.close(); } catch (IOException ignored) {}
        }

        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Gagal membuat folder internal");
        }
        String safeName = sanitizeFileName(src.getName());
        File target = new File(dir, safeName);
        File tmp = new File(dir, safeName + ".tmp");
        FileInputStream in = null;
        FileOutputStream out = null;
        boolean ok = false;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(tmp);
            byte[] buf = new byte[8192];
            long total = 0;
            int r;
            while ((r = in.read(buf)) >= 0) {
                total += r;
                if (total > MAX_BYTES) {
                    throw new IOException("Ukuran PNG > 4 MB");
                }
                out.write(buf, 0, r);
            }
            out.flush();
            ok = true;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
            if (out != null) try { out.close(); } catch (IOException ignored) {}
        }
        if (!ok) {
            tmp.delete();
            throw new IOException("Gagal menyalin PNG");
        }
        if (target.exists() && !target.delete()) {
            tmp.delete();
            throw new IOException("Gagal mengganti file lama");
        }
        if (!tmp.renameTo(target)) {
            tmp.delete();
            throw new IOException("Gagal menyimpan ke internal");
        }
        return safeName;
    }

    public synchronized boolean deleteSaved(String fileName) {
        File f = getSavedFile(fileName);
        return f != null && f.delete();
    }

    public static List<File> listSdFrameFiles(File cardRoot) {
        List<File> dirs = new ArrayList<File>(4);
        if (cardRoot != null) {
            dirs.add(new File(cardRoot, "FRAMES"));
            dirs.add(new File(new File(cardRoot, "ALPHASIM"), "FRAMES"));
        }
        List<File> found = scanDirs(dirs);
        if (found.isEmpty()) {
            List<File> fallback = new ArrayList<File>(2);
            fallback.add(new File("/mnt/sdcard/FRAMES"));
            fallback.add(new File("/mnt/sdcard/ALPHASIM/FRAMES"));
            found = scanDirs(fallback);
        }
        return found;
    }

    private static List<File> scanDirs(List<File> dirs) {
        List<File> out = new ArrayList<File>();
        Set<String> seen = new HashSet<String>();
        for (File d : dirs) {
            if (d == null || !d.isDirectory()) continue;
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (out.size() >= MAX_FILES) break;
                String n = f.getName();
                if (!f.isFile() || n == null || n.startsWith(".") || !n.toUpperCase().endsWith(".PNG")) {
                    continue;
                }
                String key;
                try {
                    key = f.getCanonicalPath();
                } catch (IOException e) {
                    key = f.getAbsolutePath();
                }
                if (seen.add(key)) {
                    out.add(f);
                }
            }
        }
        Collections.sort(out, new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return out;
    }
}

