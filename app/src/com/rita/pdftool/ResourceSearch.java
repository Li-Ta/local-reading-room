package com.rita.pdftool;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/** Immutable search keys for a single, already ordered resource snapshot. */
final class ResourceSearch<T> {
    private final List<T> items;
    private final String[] keys;
    private final int[] kinds;

    ResourceSearch(List<T> ordered, Function<T,String> label, ToIntFunction<T> kind) {
        items = new ArrayList<>(ordered);
        keys = new String[items.size()];
        kinds = new int[items.size()];
        for (int i = 0; i < items.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            T item = items.get(i);
            keys[i] = label.apply(item).toLowerCase(Locale.ROOT);
            kinds[i] = kind.applyAsInt(item);
        }
    }

    List<T> find(String text, int kind) {
        String needle = text.trim().toLowerCase(Locale.ROOT);
        List<T> found = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if ((i & 255) == 0 && Thread.currentThread().isInterrupted()) throw new CancellationException();
            if ((kind < 0 || kind == kinds[i]) && keys[i].contains(needle)) found.add(items.get(i));
        }
        return found;
    }
}
