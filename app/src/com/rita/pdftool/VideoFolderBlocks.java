package com.rita.pdftool;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.util.Map;
import java.util.TreeMap;

/** A separate, reversible video-library filter. It never touches files or URI grants. */
final class VideoFolderBlocks {
    private final SharedPreferences prefs;

    VideoFolderBlocks(Context context) {
        prefs = context.getSharedPreferences("video_folder_blocks", Context.MODE_PRIVATE);
    }

    Map<String, String> entries() {
        Map<String, String> entries = new TreeMap<>();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (entry.getValue() instanceof String) entries.put(entry.getKey(), (String) entry.getValue());
        }
        return entries;
    }

    void add(String key, String name) { prefs.edit().putString(key, name).apply(); }
    void remove(String key) { prefs.edit().remove(key).apply(); }

    static String key(Uri uri) {
        String path = LocalDocuments.path(uri, false);
        if (path != null) return "path:" + path;
        // Document IDs are opaque except for providers explicitly mapped by LocalDocuments.
        // https://developer.android.com/reference/android/provider/DocumentsContract.Document#COLUMN_DOCUMENT_ID
        try { return "document:" + uri.getAuthority() + ":" + DocumentsContract.getDocumentId(uri); }
        catch (IllegalArgumentException e) { return "uri:" + uri; }
    }

    static boolean blocksPath(String absolutePath, Map<String, String> entries) {
        for (String key : entries.keySet()) {
            if (!key.startsWith("path:")) continue;
            String parent = key.substring(5);
            if (absolutePath.equals(parent) || absolutePath.startsWith(parent + "/")) return true;
        }
        return false;
    }

    static boolean blocks(Uri uri, Map<String, String> entries) {
        if (entries.isEmpty()) return false;
        String key = key(uri);
        return key.startsWith("path:") ? blocksPath(key.substring(5), entries) : entries.containsKey(key);
    }
}
