package com.rita.pdftool;

import android.graphics.pdf.PdfRenderer;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 独立只读句柄，不抢占正在渲染的 PdfView 引擎。 */
final class PdfTextSearch {
    private PdfTextSearch() { }

    static List<ReaderSearch.Hit> find(String path, String password, String query) throws Exception {
        // https://developer.android.com/reference/android/graphics/pdf/PdfRenderer.Page#searchText(java.lang.String)
        if (Build.VERSION.SDK_INT < 35) throw new UnsupportedOperationException();
        return Api35.find(path, password, query);
    }

    private static final class Api35 {
        static List<ReaderSearch.Hit> find(String path, String password, String query) throws Exception {
            List<ReaderSearch.Hit> hits = new ArrayList<>();
            // api-guard: 35
            try (PdfRenderer renderer = openRenderer(path, password)) {
                for (int i = 0; i < renderer.getPageCount() && hits.size() < ReaderSearch.LIMIT
                        && !Thread.currentThread().isInterrupted(); i++) {
                    try (PdfRenderer.Page page = renderer.openPage(i)) {
                        int matches = page.searchText(query).size();
                        if (matches > 0) hits.add(new ReaderSearch.Hit(i, 0, "第 " + (i + 1) + " 页 · " + matches + " 处匹配"));
                    }
                }
            }
            return hits;
        }

        private static PdfRenderer openRenderer(String path, String password) throws java.io.IOException {
            ParcelFileDescriptor fd = ParcelFileDescriptor.open(new File(path), ParcelFileDescriptor.MODE_READ_ONLY);
            try {
                // api-guard: 35. PdfRenderer 在构造成功后接管 fd。
                return new PdfRenderer(fd, new android.graphics.pdf.LoadParams.Builder().setPassword(password).build());
            } catch (java.io.IOException | RuntimeException failure) {
                try { fd.close(); } catch (java.io.IOException close) { failure.addSuppressed(close); }
                throw failure;
            }
        }
    }
}
