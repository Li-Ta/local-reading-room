package com.rita.pdftool;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import com.rita.pdftool.LibraryCheck.Entry;
import com.rita.pdftool.LibraryCheck.LocalFile;
import com.rita.pdftool.LibraryCheck.Monitor;
import com.rita.pdftool.LibraryCheck.Result;

/** One confirmed local path and one independent copy from the same full-digest group. */
final class DuplicateRemoval {
    enum Outcome { DELETED, CHANGED, DENIED }

    final Entry target, keep;
    private final String digest;
    private final AtomicBoolean pending = new AtomicBoolean(true);

    private DuplicateRemoval(Entry target, Entry keep, String digest) {
        this.target = target;
        this.keep = keep;
        this.digest = digest;
    }

    static DuplicateRemoval forFile(Result result, List<Entry> group, Entry target) {
        if (!group.contains(target) || !result.duplicates.contains(group)) return null;
        for (Entry other : group) {
            DuplicateRemoval request = pair(result, target, other);
            if (request != null) return request;
        }
        return null;
    }

    static DuplicateRemoval pair(Result result, Entry target, Entry keep) {
        String digest = result.digests.get(target);
        if (digest == null || !digest.equals(result.digests.get(keep))
                || !(target.source instanceof LocalFile) || !(keep.source instanceof LocalFile)
                || keep.identity.equals(target.identity) || keep.path.equals(target.path)) return null;
        return new DuplicateRemoval(target, keep, digest);
    }

    // Cancellation and the final unlink are mutually exclusive, even on a slow volume.
    boolean cancel() { return pending.compareAndSet(true, false); }

    Outcome execute(Monitor monitor) {
        return execute(monitor, new LibraryCheck(monitor));
    }

    Outcome execute(Monitor monitor, LibraryCheck check) {
        try {
            if (!digest.equals(check.fingerprint(keep, false, "核对保留文件"))
                    || !digest.equals(check.fingerprint(target, false, "核对待删文件"))
                    || !keep.source.unchanged() || !target.source.unchanged())
                return Outcome.CHANGED;
        } catch (IOException | SecurityException e) {
            return Outcome.CHANGED;
        }
        LibraryCheck.check(monitor);
        if (!pending.compareAndSet(true, false)) throw new java.util.concurrent.CancellationException();
        try {
            ((LocalFile)target.source).deleteFile();
            return Outcome.DELETED;
        } catch (IOException | SecurityException e) {
            return Outcome.DENIED;
        }
    }
}
