package com.rita.pdftool;

import android.view.View;
import android.widget.AbsListView;
import android.widget.ListAdapter;

import java.io.File;

/** 按书或目录路径恢复位置；排序、切换排布和刷新后不依赖旧下标。 */
final class ShelfAnchor {
    private final String path;
    private final int top;

    private ShelfAnchor(String path, int top) { this.path = path; this.top = top; }

    static ShelfAnchor capture(AbsListView list, String preferred) {
        if (list == null || list.getChildCount() == 0 || list.getAdapter() == null) return null;
        ListAdapter adapter = list.getAdapter();
        int first = list.getFirstVisiblePosition();
        for (int i = 0; preferred != null && i < list.getChildCount(); i++) {
            int position = first + i;
            if (position < adapter.getCount() && represents(adapter.getItem(position), preferred)) {
                return new ShelfAnchor(preferred, list.getChildAt(i).getTop() - list.getPaddingTop());
            }
        }
        if (preferred != null) return new ShelfAnchor(preferred, 0);
        if (first >= adapter.getCount()) return null;
        String key = key(adapter.getItem(first));
        return key == null ? null : new ShelfAnchor(key, list.getChildAt(0).getTop() - list.getPaddingTop());
    }

    static ShelfAnchor folder(String directory) { return new ShelfAnchor(directory, 0); }

    boolean restore(AbsListView list) {
        if (list == null || list.getVisibility() != View.VISIBLE || list.getAdapter() == null) return false;
        ListAdapter adapter = list.getAdapter();
        for (int i = 0; i < adapter.getCount(); i++) {
            if (!represents(adapter.getItem(i), path)) continue;
            // https://developer.android.com/reference/android/widget/AbsListView#setSelectionFromTop(int,int)
            list.setSelectionFromTop(i, top);
            return true;
        }
        return false;
    }

    private static String key(Object row) {
        if (row instanceof File) return ((File) row).getAbsolutePath();
        if (row instanceof HomeView.Item) return ((HomeView.Item) row).path;
        if (row instanceof PdfGrouping.Group) return ((PdfGrouping.Group) row).path;
        if (row instanceof PdfGrouping.Series) {
            PdfGrouping.Series series = (PdfGrouping.Series) row;
            return series.files.isEmpty() ? null : series.files.get(0).getAbsolutePath();
        }
        return null;
    }

    private static boolean represents(Object row, String path) {
        if (path.equals(key(row))) return true;
        if (row instanceof PdfGrouping.Series) for (File file : ((PdfGrouping.Series) row).files) {
            if (path.equals(file.getAbsolutePath())) return true;
        }
        return false;
    }
}
