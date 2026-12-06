package com.rita.pdftool;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Shared local/SAF directory access for browsing, search and episode navigation. */
final class VideoDirectory {
    private static final String EXTERNAL_STORAGE = "com.android.externalstorage.documents";
    private static final String[] COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE};

    static final class Child {
        final Uri uri;
        final String name;
        final boolean folder;
        final long modified, bytes;

        Child(Uri uri, String name, boolean folder, long modified, long bytes) {
            this.uri = uri;
            this.name = name;
            this.folder = folder;
            this.modified = modified;
            this.bytes = bytes;
        }
    }

    private VideoDirectory() { }

    static Uri root(Uri tree) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
    }

    static List<Child> children(Context context, Uri parent, Map<String, String> blocked,
                                BooleanSupplier cancelled) throws IOException {
        List<Child> children = new ArrayList<>();
        if (VideoFolderBlocks.blocks(parent, blocked)) return children;
        if (VideoHistory.isLocalFile(parent)) {
            if (!Util.hasAllFiles(context)) throw new SecurityException("Storage access required");
            File[] files = new File(parent.getPath()).listFiles();
            if (files == null) throw new IOException("No directory listing");
            for (File file : files) {
                if (cancelled.getAsBoolean()) break;
                String name = file.getName();
                if (name.startsWith(".") || !file.getCanonicalFile().equals(file.getAbsoluteFile())) continue;
                boolean dir = file.isDirectory();
                Uri child = Uri.fromFile(file);
                if (dir ? !VideoFolderBlocks.blocks(child, blocked) : file.isFile() && VideoFormats.accepts(name, null))
                    children.add(new Child(child, name, dir, file.lastModified(), dir ? -1 : file.length()));
            }
            return children;
        }
        // https://developer.android.com/reference/android/provider/DocumentsContract#buildChildDocumentsUriUsingTree(android.net.Uri,java.lang.String)
        Uri query = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent));
        try (Cursor cursor = context.getContentResolver().query(query, COLUMNS, null, null, null)) {
            if (cursor == null) throw new IOException("No directory listing");
            while (!cancelled.getAsBoolean() && cursor.moveToNext()) {
                String id = cursor.getString(0), name = cursor.getString(1), mime = cursor.getString(2);
                if (id == null || name == null || name.startsWith(".")) continue;
                // ExternalStorageProvider can keep the old display name for a hidden trash file.
                if (EXTERNAL_STORAGE.equals(parent.getAuthority())
                        && id.startsWith(".", Math.max(id.lastIndexOf('/'), id.indexOf(':')) + 1)) continue;
                boolean dir = Document.MIME_TYPE_DIR.equals(mime);
                Uri child = DocumentsContract.buildDocumentUriUsingTree(parent, id);
                if (dir ? !VideoFolderBlocks.blocks(child, blocked) : VideoFormats.accepts(name, mime))
                    children.add(new Child(child, name, dir, cursor.getLong(3), cursor.isNull(4) ? -1 : cursor.getLong(4)));
            }
        }
        return children;
    }

    static final class Neighbors {
        Child previous, next;
        List<Uri> ordered;
    }

    static int compareVideos(String nameA, long modifiedA, long bytesA,
                             String nameB, long modifiedB, long bytesB, int sortMode) {
        int bySort = sortMode == 1 ? Long.compare(modifiedB, modifiedA)
                : sortMode == 2 ? VideoFormats.extension(nameA).compareTo(VideoFormats.extension(nameB))
                : sortMode == 3 ? Long.compare(bytesB, bytesA) : 0;
        return bySort != 0 ? bySort : Util.naturalCompare(nameA, nameB);
    }

    static Neighbors neighbors(Context context, Uri parent, Uri video) throws IOException {
        return neighbors(context, parent, video, new VideoPrefs(context).sort());
    }

    static Neighbors neighbors(Context context, Uri parent, Uri video, int sortMode) throws IOException {
        return neighbors(children(context, parent, new VideoFolderBlocks(context).entries(),
                () -> Thread.currentThread().isInterrupted()), video, sortMode);
    }

    static Neighbors neighbors(List<Child> entries, Uri video) {
        return neighbors(entries, video, 0);
    }

    static Neighbors neighbors(List<Child> entries, Uri video, int sortMode) {
        List<Child> raw = new ArrayList<>();
        for (Child child : entries) if (!child.folder) raw.add(child);
        raw.sort((a, b) -> {
            int order = compareVideos(a.name, a.modified, a.bytes, b.name, b.modified, b.bytes, sortMode);
            return order != 0 ? order : a.uri.toString().compareTo(b.uri.toString());
        });
        List<Child> files = new ArrayList<>(raw.size());
        List<Uri> ordered = new ArrayList<>(raw.size());
        for (Child child : raw) {
            boolean duplicate = false;
            for (Child existing : files) {
                if (VideoHistory.same(existing.uri, child.uri)) { duplicate = true; break; }
            }
            if (!duplicate) {
                files.add(child);
                ordered.add(child.uri);
            }
        }
        Neighbors result = new Neighbors();
        result.ordered = ordered;
        for (int i = 0; i < files.size(); i++) if (VideoHistory.same(video, files.get(i).uri)) {
            if (i > 0) result.previous = files.get(i - 1);
            if (i + 1 < files.size()) result.next = files.get(i + 1);
            break;
        }
        return result;
    }

    static Uri[] adjacentInList(List<Uri> ordered, Uri current) {
        if (ordered == null || ordered.isEmpty() || current == null) return null;
        for (int i = 0; i < ordered.size(); i++) {
            if (VideoHistory.same(current, ordered.get(i))) {
                Uri prev = i > 0 ? ordered.get(i - 1) : null;
                Uri next = i + 1 < ordered.size() ? ordered.get(i + 1) : null;
                return new Uri[]{prev, next};
            }
        }
        return null;
    }

    static Uri parentOf(Uri video) {
        if (VideoHistory.isLocalFile(video)) {
            File parent = new File(video.getPath()).getParentFile();
            return parent == null ? null : Uri.fromFile(parent);
        }
        // ExternalStorageProvider uses volume:relative/path. Other providers' IDs are opaque;
        // their real parent is passed by the shelf, not guessed by splitting the ID.
        if (!EXTERNAL_STORAGE.equals(video.getAuthority())
                || !DocumentsContract.isTreeUri(video)) return null;
        try {
            String id = DocumentsContract.getDocumentId(video);
            int colon = id.indexOf(':'), slash = id.lastIndexOf('/');
            if (colon < 0) return null;
            String parent = id.substring(0, slash > colon ? slash : colon + 1);
            return DocumentsContract.buildDocumentUriUsingTree(video, parent);
        } catch (IllegalArgumentException ignored) { return null; }
    }

    static String pathLabel(String label) {
        return label == null || label.isEmpty() ? "视频库根目录" : label.replace("/storage/emulated/0", "内部存储");
    }
}
