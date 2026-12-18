package com.rita.pdftool;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import com.rita.pdftool.LibraryCheck.Entry;
import com.rita.pdftool.LibraryCheck.Monitor;
import com.rita.pdftool.LibraryCheck.Result;

/** A reviewable selection of exact local groups. A read-only group is left intact. */
final class DuplicateBatch {
    private static final Comparator<Entry> PREFERENCE = Comparator
            .comparingInt((Entry e) -> e.favorite ? 0 : 1)
            .thenComparingInt(e -> e.unread ? 1 : 0)
            .thenComparingInt(e -> e.name.length())
            .thenComparing(e -> e.path);

    static final class Group {
        final List<Entry> files;
        Entry keep;
        boolean selected = true;

        Group(List<Entry> files) {
            this.files = files;
            keep = Collections.min(files, PREFERENCE);
        }
    }

    final List<Group> groups = new ArrayList<>();
    final int skipped;
    private final Result scan;

    DuplicateBatch(Result scan) {
        this.scan = scan;
        for (List<Entry> files : scan.duplicates) {
            if (allLocal(files)) groups.add(new Group(files));
        }
        skipped = scan.duplicates.size() - groups.size();
    }

    private static boolean allLocal(List<Entry> files) {
        for (Entry file : files) if (!(file.source instanceof LibraryCheck.LocalFile)) return false;
        return files.size() >= 2;
    }

    /** Freeze the exact paths shown in the confirmation. Never re-elect a missing keeper. */
    Job prepare() {
        Job job = new Job();
        for (Group group : groups) {
            if (!group.selected) continue;
            if (group.files.size() < 2 || !group.files.contains(group.keep)) return null;
            job.groupCount++;
            for (Entry file : group.files) {
                if (file == group.keep) continue;
                DuplicateRemoval request = DuplicateRemoval.pair(scan, file, group.keep);
                if (request == null) return null;
                job.requests.add(request);
                job.bytes += file.bytes;
                if (file.favorite || !file.unread) job.withRecords++;
            }
        }
        return job;
    }

    static final class Job {
        private final List<DuplicateRemoval> requests = new ArrayList<>();
        int groupCount, withRecords;
        long bytes;
        final Set<Entry> removed = new LinkedHashSet<>();
        long deletedBytes;
        int changed, denied;
        private volatile boolean stopping;
        private volatile DuplicateRemoval current;

        int count() { return requests.size(); }
        int done() { return removed.size() + changed + denied; }

        void cancel() {
            stopping = true;
            DuplicateRemoval request = current;
            if (request != null) request.cancel();
        }

        void execute(Monitor progress, BooleanSupplier hasAccess) {
            Monitor monitor = new Monitor() {
                public boolean cancelled() { return stopping || progress.cancelled(); }
                public void progress(String label, int done, int total) { progress.progress(label, done, total); }
            };
            LibraryCheck check = new LibraryCheck(monitor);
            try {
                for (DuplicateRemoval request : requests) {
                    current = request;
                    LibraryCheck.check(monitor);
                    if (!hasAccess.getAsBoolean()) {
                        denied += count() - done();
                        break;
                    }
                    DuplicateRemoval.Outcome outcome = request.execute(monitor, check);
                    if (outcome == DuplicateRemoval.Outcome.DELETED) {
                        removed.add(request.target);
                        deletedBytes += request.target.bytes;
                    } else if (outcome == DuplicateRemoval.Outcome.CHANGED) changed++;
                    else denied++;
                }
            } catch (CancellationException cancelled) {
                // Keep all successes, including an unlink that had already begun when stopped.
            } finally {
                current = null;
            }
        }
    }
}
