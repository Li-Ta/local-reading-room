package com.rita.pdftool;

import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Immutable PDF shelf order. Only the opaque cache key goes into saved instance state. */
final class ReadOrderStore {
    private static final long MAX_AGE = 7L * 24 * 60 * 60 * 1000;

    private ReadOrderStore() { }

    static String save(File cache, String directory, List<String> order) {
        if (cache == null || order.isEmpty()) return null;
        File root = new File(cache, "pdf-order");
        String key = UUID.randomUUID().toString();
        File target = new File(root, key);
        try {
            if (!root.isDirectory() && !root.mkdirs()) return null;
            File[] old = root.listFiles();
            long threshold = System.currentTimeMillis() - MAX_AGE;
            if (old != null) for (File f : old) if (f.lastModified() < threshold) f.delete();
            // The key becomes visible to the activity only after closing the stream.
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(target)))) {
                out.writeUTF(directory);
                out.writeInt(order.size());
                for (String path : order) out.writeUTF(new File(path).getName());
            }
            return key;
        } catch (IOException | SecurityException ignored) {
            try { target.delete(); } catch (SecurityException unavailable) { }
            return null;
        }
    }

    static ArrayList<String> load(File cache, String directory, String key) {
        if (cache == null || key == null || !key.matches("[a-f0-9-]{36}")) return null;
        File target = new File(new File(cache, "pdf-order"), key);
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(target)))) {
            if (!directory.equals(in.readUTF())) return null;
            int count = in.readInt();
            if (count <= 0 || count > target.length() / 3) return null;
            ArrayList<String> order = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                if (name.isEmpty() || name.equals(".") || name.equals("..")
                        || !name.equals(new File(name).getName())) return null;
                order.add(new File(directory, name).getAbsolutePath());
            }
            return order;
        } catch (IOException | SecurityException ignored) {
            return null; // Cache eviction or partial write. Rebuild from the directory.
        }
    }
}
