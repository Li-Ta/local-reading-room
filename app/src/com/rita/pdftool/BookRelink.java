package com.rita.pdftool;

import java.io.File;
import java.io.IOException;
import java.util.*;

/** Local, bounded, read-only candidate search. A filename is never proof of identity. */
final class BookRelink {
    private BookRelink() { }
    static final int LIMIT = 20000;

    static List<String> missing(BackupFormat.Backup backup) {
        Set<String> paths = new LinkedHashSet<>();
        paths.addAll(backup.pdfFavorites); paths.addAll(backup.comicFavorites); paths.addAll(backup.novelFavorites);
        paths.addAll(backup.recent); paths.addAll(backup.comicRecent); paths.addAll(backup.novelRecent);
        for (BackupFormat.BackupProgress p : backup.progresses) paths.add(p.path);
        List<String> result = new ArrayList<>();
        for (String path : paths) if (path != null && path.startsWith("/") && !new File(path).exists()) result.add(path);
        return result;
    }

    static boolean fits(String oldPath, File file) {
        if (file == null || !file.canRead() || !new File(oldPath).getName().equalsIgnoreCase(file.getName())) return false;
        return Util.isPdfName(oldPath) || Util.isNovelName(oldPath) || Util.isComicContainerName(oldPath)
                ? file.isFile() : file.isDirectory() && ImageFolder.isComicFolder(file);
    }

    static boolean fitsPicked(String old, File file, int scope) {
        if (file == null || !file.canRead()) return false;
        String name = file.getName();
        if (scope == Prefs.SCOPE_PDF) return file.isFile() && Util.isPdfName(old) && Util.isPdfName(name);
        if (scope == Prefs.SCOPE_NOVEL) {
            String oldName = old.toLowerCase(Locale.ROOT);
            return file.isFile() && Util.isNovelName(name)
                    && oldName.endsWith(".txt") == name.toLowerCase(Locale.ROOT).endsWith(".txt")
                    && Util.isNovelName(old);
        }
        return Util.isComicContainerName(old) ? file.isFile() && Util.isComicContainerName(name)
                : file.isDirectory() && ImageFolder.isComicFolder(file);
    }

    /** Match the finished scan snapshot only, so excluded files never become suggestions. */
    static Map<String, List<File>> fromScan(List<String> oldPaths, List<File> scanned) {
        Map<String, List<String>> wanted = new HashMap<>();
        Map<String, List<File>> found = new LinkedHashMap<>();
        for (String old : new LinkedHashSet<>(oldPaths)) {
            if (old != null && old.startsWith("/") && !new File(old).exists())
                wanted.computeIfAbsent(key(new File(old)), ignored -> new ArrayList<>()).add(old);
        }
        if (wanted.isEmpty()) return found;
        for (File file : scanned) {
            List<String> paths = wanted.get(key(file));
            if (paths != null) for (String old : paths) if (fits(old, file))
                found.computeIfAbsent(old, ignored -> new ArrayList<>()).add(file);
        }
        return found;
    }

    static Map<String, List<File>> collect(File root, List<String> unavailable) throws IOException {
        Map<String, List<String>> wanted = new HashMap<>();
        Map<String, List<File>> found = new LinkedHashMap<>();
        for (String path : unavailable) wanted.computeIfAbsent(key(new File(path)), k -> new ArrayList<>()).add(path);
        if (wanted.isEmpty()) return found;
        String base = root.getCanonicalPath();
        if (!root.isDirectory() || !root.canRead()) throw new IOException("无法读取所选目录");
        Deque<File> pending = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        pending.add(root);
        int count = 0;
        while (!pending.isEmpty() && count++ < LIMIT) {
            File file = pending.removeFirst();
            String path = file.getCanonicalPath();
            if ((!path.equals(base) && !path.startsWith(base + File.separator)) || !visited.add(path)) continue;
            List<String> wantedPaths = wanted.get(key(file));
            if (wantedPaths != null) for (String old : wantedPaths) if (fits(old, file))
                found.computeIfAbsent(old, k -> new ArrayList<>()).add(new File(path));
            if (file.isDirectory()) {
                File[] children = file.listFiles();
                if (children != null) for (File child : children) {
                    if (count + pending.size() >= LIMIT) break;
                    if (!child.getName().startsWith(".")) pending.addLast(child);
                }
            }
        }
        for (List<File> list : found.values()) list.sort(Comparator.comparing(File::getAbsolutePath));
        return found;
    }
    private static String key(File f) { return f.getName().toLowerCase(Locale.ROOT); }
}
