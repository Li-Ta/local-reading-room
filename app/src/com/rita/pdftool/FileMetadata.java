package com.rita.pdftool;

import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/** Read slow metadata off the UI thread; -1 is unknown, not an empty file. */
final class FileMetadata {
    private static final Executor IO = Executors.newFixedThreadPool(2);
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private FileMetadata() { }

    static void loadSize(LongSupplier read, LongConsumer callback) {
        IO.execute(() -> {
            long size = read.getAsLong();
            UI.post(() -> callback.accept(size));
        });
    }
}
