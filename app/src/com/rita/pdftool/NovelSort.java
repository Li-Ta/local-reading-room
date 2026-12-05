package com.rita.pdftool;

import java.io.File;
import java.util.Comparator;

/** 小说书库文件和搜索结果共用的排序规则。 */
final class NovelSort {
    private NovelSort() { }

    static Comparator<File> comparator(int mode) {
        return (a, b) -> {
            String nameA = a.getName();
            String nameB = b.getName();
            int order = 0;
            if (mode == Prefs.NOVEL_SORT_TIME) {
                order = Long.compare(b.lastModified(), a.lastModified());
            } else if (mode == Prefs.NOVEL_SORT_FORMAT) {
                order = extension(nameA).compareToIgnoreCase(extension(nameB));
            }
            return order != 0 ? order : Util.naturalCompare(nameA, nameB);
        };
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1);
    }
}
