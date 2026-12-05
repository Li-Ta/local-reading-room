package com.rita.pdftool;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** 每份书库快照、每种排序只建一次索引。输入变化只过滤，不再逐次排序或读文件属性。 */
final class LibrarySearch {
    private Object snapshot;
    private int sort;
    private List<File> ordered;
    private String[] names;

    List<File> find(Object snapshot, int sort, List<File> files,
                    Consumer<List<File>> ordering, String query) {
        if (ordered == null || this.snapshot != snapshot || this.sort != sort) {
            this.snapshot = snapshot;
            this.sort = sort;
            ordered = new ArrayList<>(files);
            ordering.accept(ordered);
            names = new String[ordered.size()];
            for (int i = 0; i < names.length; i++) names[i] = lower(ordered.get(i).getName());
        }
        String needle = lower(query);
        List<File> result = new ArrayList<>();
        for (int i = 0; i < names.length; i++) if (names[i].contains(needle)) result.add(ordered.get(i));
        return result;
    }

    static boolean isWithin(File file, String directory) {
        if (directory == null || directory.isEmpty()) return true;
        String path = file.getAbsolutePath();
        return path.equals(directory) || path.startsWith(directory.endsWith(File.separator)
                ? directory : directory + File.separator);
    }

    void invalidate() { snapshot = null; ordered = null; names = null; }

    private static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
