package com.rita.pdftool;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import java.io.File;

final class LocalDocuments {
    private LocalDocuments() { }
    static boolean comicMime(String mime) {
        if (mime == null) return false;
        switch (mime.split(";", 2)[0].trim().toLowerCase(java.util.Locale.ROOT)) {
            case "application/zip":
            case "application/x-zip-compressed":
            case "application/x-cbz":
            case "application/vnd.comicbook+zip":
            case "application/x-7z-compressed":
            case "application/x-rar-compressed":
            case "application/vnd.rar":
            case "application/x-cbr":
            case "application/vnd.comicbook-rar":
                return true;
            default: return false;
        }
    }

    static String displayName(Context ctx, Uri uri) {
        try (android.database.Cursor cursor = ctx.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) return cursor.getString(0);
        } catch (RuntimeException ignored) { }
        return uri.getLastPathSegment();
    }
    /** Only the external-storage provider has a documented local volume/path form. */
    static String path(Uri uri, boolean tree) {
        if (uri == null) return null;
        if (!tree && "file".equals(uri.getScheme())) return Util.canonicalPath(uri.getPath());
        try {
            String id;
            if ("com.android.externalstorage.documents".equals(uri.getAuthority()))
                id = tree ? DocumentsContract.getTreeDocumentId(uri) : DocumentsContract.getDocumentId(uri);
            else if (!tree && "com.android.providers.downloads.documents".equals(uri.getAuthority())) {
                id = DocumentsContract.getDocumentId(uri);
                if (id.startsWith("raw:/")) return Util.canonicalPath(id.substring(4));
                return null;
            } else return null;
            int comma = id.indexOf(':');
            if (comma < 0) return null;
            String volume = id.substring(0, comma);
            File root = "primary".equalsIgnoreCase(volume) ? Environment.getExternalStorageDirectory()
                    : volume.matches("[A-Fa-f0-9]{4}-[A-Fa-f0-9]{4}") ? new File("/storage", volume) : null;
            if (root == null) return null;
            String canonicalRoot = root.getCanonicalPath();
            String target = new File(root, id.substring(comma + 1)).getCanonicalPath();
            return target.equals(canonicalRoot) || target.startsWith(canonicalRoot + "/") ? target : null;
        } catch (Exception ignored) { return null; }
    }
}
