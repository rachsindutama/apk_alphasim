package com.alphasim.app;

import android.content.Context;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Persistent internal-storage repository for user's custom .cube LUTs and .xmp presets.
 * Stored inside the app's private internal directory (getFilesDir()/saved_luts) as compact
 * 4,136-byte .bin curve+matrix files so presets survive SD card swaps or formatting.
 */
public class InternalLuts {
    public static final String KEY_PREFIX = "internal:";

    private final File dir;
    private final File indexFile;
    private final File dismissedFile;

    private static class Entry {
        final String id;
        final String name;
        final String type;
        final float error;

        Entry(String id, String name, String type, float error) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.error = error;
        }
    }

    public InternalLuts(Context ctx) {
        this(new File(ctx.getFilesDir(), "saved_luts"));
    }

    public InternalLuts(File dir) {
        this.dir = dir;
        this.indexFile = new File(dir, "index.txt");
        this.dismissedFile = new File(dir, "dismissed.txt");
    }

    public synchronized List<FilmLibrary.Film> loadSaved() {
        List<FilmLibrary.Film> out = new ArrayList<FilmLibrary.Film>();
        List<Entry> entries = readEntries();
        boolean pruned = false;
        List<Entry> valid = new ArrayList<Entry>();
        for (Entry e : entries) {
            File bin = binFile(e.id);
            if (bin.exists() && !bin.isDirectory() && bin.length() >= 4136) {
                valid.add(e);
                out.add(new FilmLibrary.Film(KEY_PREFIX + e.id, e.name, CustomLuts.BRAND,
                        e.type, e.error, bin, bin.getAbsolutePath()));
            } else {
                pruned = true;
            }
        }
        if (pruned) {
            try {
                writeEntries(valid);
            } catch (IOException ignored) {
            }
        }
        Collections.sort(out, new Comparator<FilmLibrary.Film>() {
            public int compare(FilmLibrary.Film a, FilmLibrary.Film b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return out;
    }

    public synchronized int count() {
        int n = 0;
        for (Entry e : readEntries()) {
            File bin = binFile(e.id);
            if (bin.exists() && !bin.isDirectory()) n++;
        }
        return n;
    }

    public synchronized boolean isSavedOrDismissed(String label) {
        if (label == null || label.length() == 0) return false;
        String clean = sanitize(label);
        for (Entry e : readEntries()) {
            if (clean.equals(e.name) && binFile(e.id).exists()) return true;
        }
        return readDismissed().contains(clean);
    }

    public synchronized void saveFromBinFile(String id, String label, String type, float error, File srcBin) throws IOException {
        if (srcBin == null || !srcBin.exists()) throw new IOException("missing source bin");
        dir.mkdirs();
        File tmp = new File(dir, id + ".tmp");
        File dst = binFile(id);
        FileInputStream in = new FileInputStream(srcBin);
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            byte[] buf = new byte[4096];
            int r;
            while ((r = in.read(buf)) > 0) {
                out.write(buf, 0, r);
            }
        } finally {
            try { in.close(); } catch (IOException ignored) {}
            try { out.close(); } catch (IOException ignored) {}
        }
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            throw new IOException("could not commit internal LUT");
        }
        upsertEntry(new Entry(sanitize(id), sanitize(label), sanitize(type), error));
        removeDismissed(label);
    }

    public synchronized void saveFromLook(String id, String label, String type, float error, FilmLibrary.Look look) throws IOException {
        if (look == null) throw new IOException("null look");
        dir.mkdirs();
        File tmp = new File(dir, id + ".tmp");
        File dst = binFile(id);
        DataOutputStream dos = new DataOutputStream(new FileOutputStream(tmp));
        try {
            dos.writeInt(1);
            for (int i = 0; i < 1024; i++) dos.writeInt(look.gamma[i]);
            for (int i = 0; i < 9; i++) dos.writeInt(look.matrix[i]);
        } finally {
            dos.close();
        }
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            throw new IOException("could not commit internal LUT");
        }
        upsertEntry(new Entry(sanitize(id), sanitize(label), sanitize(type), error));
        removeDismissed(label);
    }

    public synchronized boolean deleteById(String fileKey) {
        if (fileKey == null || fileKey.length() == 0) return false;
        String targetId = fileKey.startsWith(KEY_PREFIX) ? fileKey.substring(KEY_PREFIX.length()) : fileKey;
        List<Entry> entries = readEntries();
        List<Entry> kept = new ArrayList<Entry>();
        String removedName = null;
        boolean found = false;
        for (Entry e : entries) {
            if (targetId.equals(e.id)) {
                found = true;
                removedName = e.name;
            } else {
                kept.add(e);
            }
        }
        File bin = binFile(targetId);
        if (bin.exists()) {
            bin.delete();
            found = true;
        }
        if (found) {
            try {
                writeEntries(kept);
            } catch (IOException ignored) {
            }
            if (removedName != null) addDismissed(removedName);
        }
        return found;
    }

    public synchronized int deleteAll() {
        List<Entry> entries = readEntries();
        Set<String> dismissed = readDismissed();
        int deleted = 0;
        for (Entry e : entries) {
            dismissed.add(e.name);
            File bin = binFile(e.id);
            if (bin.exists() && bin.delete()) deleted++;
        }
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.getName().endsWith(".bin") || f.getName().endsWith(".tmp")) {
                    if (f.delete()) deleted++;
                }
            }
        }
        try {
            writeEntries(new ArrayList<Entry>());
            writeDismissed(dismissed);
        } catch (IOException ignored) {
        }
        return Math.max(deleted, entries.size());
    }

    public synchronized void clearDismissed() {
        if (dismissedFile.exists()) dismissedFile.delete();
    }

    private File binFile(String id) {
        return new File(dir, sanitize(id) + ".bin");
    }

    private void upsertEntry(Entry next) throws IOException {
        List<Entry> entries = readEntries();
        boolean replaced = false;
        for (int i = 0; i < entries.size(); i++) {
            Entry cur = entries.get(i);
            if (cur.id.equals(next.id) || cur.name.equals(next.name)) {
                if (!cur.id.equals(next.id)) {
                    File oldBin = binFile(cur.id);
                    if (oldBin.exists()) oldBin.delete();
                }
                entries.set(i, next);
                replaced = true;
                break;
            }
        }
        if (!replaced) entries.add(next);
        writeEntries(entries);
    }

    private List<Entry> readEntries() {
        List<Entry> out = new ArrayList<Entry>();
        if (!indexFile.exists()) return out;
        try {
            BufferedReader br = new BufferedReader(new FileReader(indexFile));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    String[] p = line.split("\\|");
                    if (p.length < 4) continue;
                    float err = 5f;
                    try {
                        err = Float.parseFloat(p[3]);
                    } catch (NumberFormatException ignored) {
                    }
                    out.add(new Entry(p[0], p[1], p[2], err));
                }
            } finally {
                br.close();
            }
        } catch (IOException ignored) {
        }
        return out;
    }

    private void writeEntries(List<Entry> entries) throws IOException {
        dir.mkdirs();
        File tmp = new File(dir, "index.tmp");
        FileWriter w = new FileWriter(tmp);
        try {
            for (Entry e : entries) {
                w.write(e.id + "|" + e.name + "|" + e.type + "|" + e.error + "\n");
            }
        } finally {
            w.close();
        }
        if (indexFile.exists()) indexFile.delete();
        if (!tmp.renameTo(indexFile)) throw new IOException("could not update internal LUT index");
    }

    private Set<String> readDismissed() {
        Set<String> set = new LinkedHashSet<String>();
        if (!dismissedFile.exists()) return set;
        try {
            BufferedReader br = new BufferedReader(new FileReader(dismissedFile));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    String s = line.trim();
                    if (s.length() > 0) set.add(s);
                }
            } finally {
                br.close();
            }
        } catch (IOException ignored) {
        }
        return set;
    }

    private void addDismissed(String label) {
        Set<String> set = readDismissed();
        if (set.add(sanitize(label))) {
            try {
                writeDismissed(set);
            } catch (IOException ignored) {
            }
        }
    }

    private void removeDismissed(String label) {
        Set<String> set = readDismissed();
        if (set.remove(sanitize(label))) {
            try {
                writeDismissed(set);
            } catch (IOException ignored) {
            }
        }
    }

    private void writeDismissed(Set<String> set) throws IOException {
        dir.mkdirs();
        File tmp = new File(dir, "dismissed.tmp");
        FileWriter w = new FileWriter(tmp);
        try {
            for (String s : set) {
                w.write(s + "\n");
            }
        } finally {
            w.close();
        }
        if (dismissedFile.exists()) dismissedFile.delete();
        tmp.renameTo(dismissedFile);
    }

    private static String sanitize(String s) {
        if (s == null) return "";
        return s.replace('|', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }
}

