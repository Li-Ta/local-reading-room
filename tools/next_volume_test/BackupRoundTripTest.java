package com.rita.pdftool;

import android.content.SharedPreferences;
import java.lang.reflect.*;
import java.util.*;

/** Exercise production export/merge with in-memory preferences (no Android runtime). */
public final class BackupRoundTripTest {
    private static SharedPreferences memory() {
        Map<String,Object> data = new HashMap<>();
        Object[] editor = new Object[1];
        editor[0] = Proxy.newProxyInstance(BackupRoundTripTest.class.getClassLoader(), new Class[]{SharedPreferences.Editor.class}, (p,m,a) -> {
            String n=m.getName();
            if(n.startsWith("put")){data.put((String)a[0],a[1]);return editor[0];}
            if(n.equals("remove")){data.remove(a[0]);return editor[0];}
            if(n.equals("clear")){data.clear();return editor[0];}
            return n.equals("commit") ? true : null;
        });
        return (SharedPreferences)Proxy.newProxyInstance(BackupRoundTripTest.class.getClassLoader(), new Class[]{SharedPreferences.class}, (p,m,a) -> {
            String n=m.getName();
            if(n.equals("edit"))return editor[0];
            if(n.equals("getAll"))return new HashMap<>(data);
            if(n.equals("contains"))return data.containsKey(a[0]);
            if(n.startsWith("get"))return data.containsKey(a[0])?data.get(a[0]):a[1];
            return null;
        });
    }
    private static void fresh() throws Exception { Field field=Prefs.class.getDeclaredField("sp");field.setAccessible(true);field.set(null,memory()); }
    private static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);System.out.println("PASS "+label);}
    public static void main(String[] args) throws Exception {
        fresh();
        String[] paths={"/audit/history.pdf","/audit/progress.pdf","/audit/book.txt"};
        for(String path:paths){Prefs.setProgress(path,2,10,0.5f);Prefs.addReadSeconds(path,42);Prefs.setOpenTime(path,123);Prefs.markRead(path);}
        Prefs.removeProgress(paths[0]);
        BackupFormat.Backup backup=Prefs.exportBackup();check(backup.progresses.size()==3,"source export includes history-only record");
        fresh();
        int generation = Prefs.progressVersion();
        Prefs.MergeResult preview = Prefs.previewBackup(backup);
        check(preview.progressUpdated == 2 && Prefs.progressVersion() == generation
                && Prefs.exportBackup().progresses.isEmpty(), "preview predicts changes without writing records");
        Prefs.mergeBackup(backup);
        BackupFormat.Backup restored=Prefs.exportBackup();check(restored.progresses.size()==3,"all imported paths are exportable again");
        check(Prefs.getReadSeconds(paths[0])==42&&Prefs.getOpenTime(paths[0])==123&&Prefs.isRead(paths[0]),"history metadata preserved");
        check(Prefs.getProgress(paths[0])==null,"history-only record does not invent progress");
        Prefs.mergeBackup(backup);check(Prefs.exportBackup().progresses.size()==3,"import is idempotent");
        check(Prefs.previewBackup(backup).progressKept == 2, "preview counts existing progress kept");
        clearReadingHistory();
    }

    private static void clearReadingHistory() throws Exception {
        fresh();
        String pdf = "/audit/clear.pdf", comic = "/audit/clear.cbz", novel = "/audit/clear.txt";
        Prefs.setRecentRaw(Prefs.joinPathList(Collections.singletonList(pdf)));
        Prefs.setComicRecentRaw(Prefs.joinPathList(Collections.singletonList(comic)));
        Prefs.setNovelRecentRaw(Prefs.joinPathList(Collections.singletonList(novel)));
        for (String path : new String[]{pdf, comic, novel}) Prefs.setProgress(path, 3, 10, 0.5f);
        Prefs.setNovelPosition(novel, Prefs.getProgress(novel), new Prefs.NovelPosition(0, 1, 100, .8f, true));
        Prefs.toggleFav(Prefs.FAV_SCOPE_COMIC, comic);
        Prefs.clearAllProgress();
        check(Prefs.getRecentRaw().isEmpty() && Prefs.getComicRecentRaw().isEmpty()
                && Prefs.getNovelRecentRaw().isEmpty(), "clearing reading history removes all three recent lists");
        for (String path : new String[]{pdf, comic, novel}) check(Prefs.getProgress(path) == null, "clears progress for " + path);
        check(Prefs.getNovelPosition(novel) == null, "clears novel completion");
        check(Prefs.isFav(Prefs.FAV_SCOPE_COMIC, comic), "clearing reading history preserves favorites");
    }
}
