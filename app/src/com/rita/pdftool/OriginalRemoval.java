package com.rita.pdftool;

import java.io.IOException;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import com.rita.pdftool.LibraryCheck.Entry;
import com.rita.pdftool.LibraryCheck.LocalFile;

/** Only explicitly chosen regular files. Never expand a directory or infer targets from names. */
final class OriginalRemoval {
    final List<Entry> targets;
    final Set<Entry> removed = new LinkedHashSet<>();
    int denied, changed, kinds;
    long bytes;
    int favorites;
    private volatile boolean stopped;

    OriginalRemoval(Collection<Entry> selection) {
        List<Entry> files = new ArrayList<>();
        Set<String> identities = new HashSet<>();
        for (Entry file : selection) {
            if (!(file.source instanceof LocalFile) || !identities.add(file.identity))
                throw new IllegalArgumentException("Expected distinct local files");
            files.add(file);
            bytes += Math.max(0, file.bytes);
            if (file.favorite) favorites++;
        }
        targets = Collections.unmodifiableList(files);
    }

    void stop() { stopped = true; }
    int pending() { return targets.size() - removed.size() - denied - changed; }

    void execute(BooleanSupplier access, IntConsumer progress) {
        for (Entry file : targets) {
            if (stopped || Thread.currentThread().isInterrupted()) break;
            progress.accept(targets.size() - pending() + 1);
            try {
                if (!access.getAsBoolean()) { denied += pending(); break; }
                if (!file.source.unchanged()) { changed++; continue; }
            } catch (IOException | SecurityException e) {
                changed++;
                continue;
            }
            if (stopped || Thread.currentThread().isInterrupted()) break;
            try {
                ((LocalFile)file.source).deleteFile();
                removed.add(file);
                kinds |= 1 << file.kind;
            } catch (IOException | SecurityException e) { denied++; }
        }
    }
}
