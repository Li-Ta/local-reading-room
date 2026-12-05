package com.rita.pdftool;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Tracks additions to SAF directories whose provider may report old or unknown timestamps. */
final class VideoFolderAdditions {
    private final SharedPreferences snapshots;

    VideoFolderAdditions(Context context) {
        snapshots = context.getSharedPreferences("video_library_additions", Context.MODE_PRIVATE);
    }

    Scan beginScan() { return new Scan(); }

    final class Scan {
        private final SharedPreferences.Editor updates = snapshots.edit();
        private boolean changed;

        Set<String> record(Uri folder, List<VideoDirectory.Child> children, boolean addedFolder) {
            String folderKey = Prefs.keyOf(folder.toString());
            String knownKey = "known_" + folderKey;
            String addedKey = "added_" + folderKey;
            Set<String> known = snapshots.getStringSet(knownKey, null);
            Set<String> previouslyAdded = snapshots.getStringSet(addedKey, Collections.emptySet());
            Set<String> current = new HashSet<>();
            for (VideoDirectory.Child child : children) current.add(child.uri.toString());

            Set<String> added = new HashSet<>(current);
            if (known == null) {
                // Record the initial directory as a baseline unless it was just added to a known parent.
                if (!addedFolder) added.clear();
            } else {
                added.removeAll(known);
                added.addAll(previouslyAdded);
                added.retainAll(current);
            }
            if (!current.equals(known) || !added.equals(previouslyAdded)) {
                updates.putStringSet(knownKey, current).putStringSet(addedKey, added);
                changed = true;
            }
            return added;
        }

        void save() {
            if (changed) updates.apply();
        }
    }
}
