package com.rita.pdftool;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/** Read-only checks. Only a full digest and stable metadata qualify a file as a duplicate. */
final class LibraryCheck {
    interface Source {
        InputStream open() throws IOException;
        boolean unchanged() throws IOException;
    }
    interface LocalFile extends Source {
        void deleteFile() throws IOException;
    }
    interface Monitor {
        boolean cancelled();
        void progress(String label, int done, int total);
    }
    static final class Entry {
        final String identity, name, path;
        final int kind;
        final long bytes;
        final Source source; // null for an image-folder volume
        boolean unread, favorite;
        String progress = "";
        Entry(String identity, String name, String path, int kind, long bytes, Source source) {
            this.identity = identity;
            this.name = name;
            this.path = path;
            this.kind = kind;
            this.bytes = bytes;
            this.source = source;
        }
    }
    static final class Result {
        final List<List<Entry>> duplicates = new ArrayList<>();
        // Only confirmed duplicates retain their scan-time digest for explicit removal.
        final Map<Entry,String> digests = new HashMap<>();
        final List<List<Entry>> similar = new ArrayList<>();
        final Map<Entry,String> issues = new LinkedHashMap<>();
        long redundant;
        int skippedFolders, skippedSize;

        /** Apply all successful deletions in one pass, without rehashing unrelated files. */
        void forget(Set<Entry> removed) {
            if (removed.isEmpty()) return;
            for (Entry file : removed) {
                digests.remove(file);
                issues.remove(file);
            }
            redundant = 0;
            duplicates.removeIf(group -> {
                group.removeIf(removed::contains);
                if (group.size() >= 2) {
                    redundant += extra(group);
                    return false;
                }
                for (Entry single : group) digests.remove(single);
                return true;
            });
            duplicates.sort((a,b) -> Long.compare(extra(b), extra(a)));
            similar.removeIf(names -> {
                if (!names.removeIf(removed::contains)) return false;
                if (names.size() < 2) return true;
                String first = digests.get(names.get(0));
                return first != null && names.stream().allMatch(e -> first.equals(digests.get(e)));
            });
        }
    }
    private static final Pattern COPY = Pattern.compile(
            "(?:[\\s_.-]*(?:副本|copy|复件)(?:[\\s_-]*\\d+)?|\\s*[（(]\\d+[）)])+$");
    private static final Pattern SPACE = Pattern.compile("[\\s_.-]+");
    private static String similarName(Entry entry) {
        String name = entry.name.toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot > 0 && entry.source != null) name = name.substring(0, dot);
        name = SPACE.matcher(COPY.matcher(name).replaceFirst("")).replaceAll("");
        return name.isEmpty() ? "" : entry.kind + ":" + name;
    }

    static void check(Monitor monitor) {
        if (monitor.cancelled() || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }
    private final byte[] buffer = new byte[65536];
    private final Monitor monitor;
    private final MessageDigest sha;
    LibraryCheck(Monitor monitor) {
        this.monitor = monitor;
        try { sha = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static <K> void add(Map<K,List<Entry>> groups, K key, Entry entry) {
        groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry);
    }

    Result analyze(List<Entry> files, boolean inspectHeaders) {
        Result result = new Result();
        Map<Long,List<Entry>> sizes = new LinkedHashMap<>();
        Map<String,List<Entry>> names = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        int done = 0;
        for (Entry file : files) {
            check(monitor);
            if (!seen.add(file.identity)) continue;
            String name = similarName(file);
            if (!name.isEmpty()) add(names, name, file);
            if (file.source == null) { result.skippedFolders++; continue; }
            if (file.bytes == 0) { result.issues.put(file, "空文件"); continue; }
            if (file.bytes < 0) result.skippedSize++;
            else add(sizes, file.bytes, file);
            if (inspectHeaders) {
                monitor.progress("检查文件头", ++done, files.size());
                try { inspect(file, result); }
                catch (IOException | SecurityException e) { result.issues.put(file, "读取失败或授权失效"); }
            }
        }
        List<Entry> candidates = new ArrayList<>();
        for (List<Entry> group : sizes.values()) if (group.size() > 1) candidates.addAll(group);
        // Sample large candidates first. Files smaller than a buffer need just one pass.
        Map<String,List<Entry>> samples = new LinkedHashMap<>();
        Map<String,List<Entry>> full = new LinkedHashMap<>();
        done = 0;
        for (Entry file : candidates) {
            check(monitor);
            monitor.progress("筛选同大小文件", ++done, candidates.size());
            boolean large = file.bytes > buffer.length;
            digest(file, large, large ? samples : full, result);
        }
        candidates.clear();
        for (List<Entry> group : samples.values()) if (group.size() > 1) candidates.addAll(group);
        done = 0;
        for (Entry file : candidates) {
            check(monitor);
            monitor.progress("校验完整内容", ++done, candidates.size());
            digest(file, false, full, result);
        }
        Map<Entry,List<Entry>> matched = new HashMap<>();
        for (Map.Entry<String,List<Entry>> match : full.entrySet()) {
            List<Entry> group = match.getValue();
            if (group.size() < 2) continue;
            for (Iterator<Entry> it = group.iterator(); it.hasNext();) {
                check(monitor);
                Entry file = it.next();
                try { if (file.source.unchanged()) continue; }
                catch (IOException | SecurityException ignored) { }
                result.issues.put(file, "文件已变动或不可读");
                it.remove();
            }
            if (group.size() < 2) continue;
            result.duplicates.add(group);
            result.redundant += extra(group);
            for (Entry file : group) {
                matched.put(file, group);
                result.digests.put(file, match.getKey());
            }
        }
        result.duplicates.sort((a,b) -> Long.compare(extra(b), extra(a)));
        for (List<Entry> group : names.values()) {
            if (group.size() < 2) continue;
            List<Entry> first = matched.get(group.get(0));
            if (first == null || !group.stream().allMatch(e -> matched.get(e) == first))
                result.similar.add(group);
        }
        return result;
    }

    static long extra(List<Entry> group) {
        return (group.size() - 1L) * group.get(0).bytes;
    }

    private void digest(Entry file, boolean sample, Map<String,List<Entry>> groups, Result result) {
        try {
            add(groups, fingerprint(file, sample, null), file);
        } catch (IOException | SecurityException e) {
            result.issues.put(file, "文件变动、读取不完整或授权失效");
        }
    }

    String fingerprint(Entry file, boolean sample, String progress) throws IOException {
        check(monitor);
        if (!file.source.unchanged()) throw new IOException();
        sha.reset();
        long left = sample ? 8192 : file.bytes;
        try (InputStream in = file.source.open()) {
            while (left > 0) {
                check(monitor);
                int n = in.read(buffer, 0, (int)Math.min(buffer.length, left));
                if (n <= 0) throw new IOException();
                sha.update(buffer, 0, n);
                left -= n;
                if (progress != null)
                    monitor.progress(progress, (int)(100.0 * (file.bytes - left) / file.bytes), 100);
            }
            if (!sample && in.read() != -1) throw new IOException();
        }
        if (!file.source.unchanged()) throw new IOException();
        return file.bytes + ":" + Arrays.toString(sha.digest());
    }

    private void inspect(Entry file, Result result) throws IOException {
        int len = 0;
        try (InputStream in = file.source.open()) {
            while (len < 1024) {
                check(monitor);
                int n = in.read(buffer, len, 1024 - len);
                if (n <= 0) break;
                len += n;
            }
        }
        String name = file.name.toLowerCase(Locale.ROOT);
        if (len == 0) result.issues.put(file, "无法读取内容");
        else if (name.endsWith(".pdf") && !new String(buffer, 0, len,
                java.nio.charset.StandardCharsets.ISO_8859_1).contains("%PDF-")
                || (name.endsWith(".epub") || name.endsWith(".cbz") || name.endsWith(".zip"))
                && (len < 4 || buffer[0] != 'P' || buffer[1] != 'K')
                || (name.endsWith(".7z") || name.endsWith(".cb7"))
                && (len < 6 || buffer[0] != '7' || buffer[1] != 'z')
                || (name.endsWith(".rar") || name.endsWith(".cbr"))
                && (len < 7 || buffer[0] != 'R' || buffer[1] != 'a' || buffer[2] != 'r'))
            result.issues.put(file, "文件头与扩展名不符，请核对");
    }
}
