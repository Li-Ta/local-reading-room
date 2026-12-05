package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.*;
import java.io.*;
import java.lang.reflect.*;

/** Runs in an isolated shell process, never opens the installed app's preferences/files. */
public final class RegressionTest {
    private static String dir;
    private static Handler ui;
    private static Context context;
    private static int passed;
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        passed++; System.out.println("PASS " + label);
    }
    private static int maps(String path) throws IOException {
        int count = 0;
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/maps"))) {
            String line; while ((line = reader.readLine()) != null) if (line.contains(path)) count++;
        }
        return count;
    }
    private static Object field(Object value, String name) throws Exception {
        Field field = value.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(value);
    }
    private static void nativeSmoke() throws Exception {
        check(RustBridge.available(), "Rust library loads");
        long handle = RustBridge.nativeOpen(dir + "/normal.pdf", "");
        check(handle != 0, "normal PDF opens");
        try {
            check(RustBridge.nativePageCount(handle) == 40, "normal PDF has 40 pages");
            Bitmap bitmap = Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888);
            try { check(RustBridge.nativeRenderToBitmap(handle, 0, bitmap) == 0, "native PDF rendering"); }
            finally { bitmap.recycle(); }
        } finally { RustBridge.nativeClose(handle); }
        for (String file : new String[]{"outline-direct.pdf", "outline-named.pdf", "outline-legacy.pdf"}) {
            handle = RustBridge.nativeOpen(dir + "/" + file, "");
            check(handle != 0, file + " opens");
            try {
                String[] titles = new String[4]; int[] pages = new int[4], depths = new int[4];
                check(RustBridge.nativeOutline(handle,titles,pages,depths) == 1 && pages[0] == 0, file + " jumps to page 1");
            } finally { RustBridge.nativeClose(handle); }
        }
        check(UnrarBridge.available(), "16 KiB UnRAR library loads on 4 KiB phone");
        handle = UnrarBridge.nativeOpen(dir + "/three-pages.cbr");
        check(handle != 0, "RAR opens");
        try {
            check(UnrarBridge.nativeCount(handle) == 3, "RAR has 3 entries");
            for (int i=0;i<3;i++) {
                File file = new File(dir,"rar-page-"+i);
                check(UnrarBridge.nativeExtract(handle,i,file.getPath()) == 0 && file.length() > 8,"RAR sequential extract "+i);
            }
            File back = new File(dir,"rar-page-back-0");
            check(UnrarBridge.nativeExtract(handle,0,back.getPath()) == 0 && back.length() > 8,"RAR backward seek extract 0");
            File skip = new File(dir,"rar-page-skip-2");
            check(UnrarBridge.nativeExtract(handle,2,skip.getPath()) == 0 && skip.length() > 8,"RAR forward skip extract 2");
        } finally { UnrarBridge.nativeClose(handle); }
    }
    private static PdfView view() { PdfView view = new PdfView(context); view.layout(0,0,540,960); return view; }
    private static void queuedClose() throws Exception {
        String file=dir+"/normal.pdf";
        PdfView view=view();
        view.open(file);
        Thread worker=(Thread)field(view,"renderThread");
        long end=SystemClock.uptimeMillis()+5000;
        while(SystemClock.uptimeMillis()<end){
            if(RustBridge.nativeActiveCount()>0 && (worker.getState()==Thread.State.WAITING || worker.getState()==Thread.State.TIMED_WAITING))break;
            Thread.sleep(10);
        }
        check(RustBridge.nativeActiveCount()>0,"opening completed before UI callback delivery");
        view.close(); worker.join(5000);
        check(!worker.isAlive(),"cancelled renderer exits");
        check(RustBridge.nativeActiveCount()==0 && maps(file)==0,"cancelled open releases native doc before UI delivery");
        // Reuse the same View before the old callback runs; it must not change the new opening state.
        view.open(file);
        ui.post(() -> {
            try {
                check(view.getPageCount()==40 || (Boolean)field(view,"opening"),"stale callback leaves the new open intact");
                Thread current=(Thread)field(view,"renderThread");view.close();current.join(5000);
                check(RustBridge.nativeActiveCount()==0 && maps(file)==0,"stale callback and replacement both release native docs");immediateClose();
            } catch(Throwable error){fail(error);}
        });
    }
    private static void immediateClose() throws Exception {
        for(int i=0;i<12;i++){
            PdfView view=view();view.open(dir+"/normal.pdf");Thread thread=(Thread)field(view,"renderThread");
            view.close();thread.join(5000);check(!thread.isAlive(),"immediate close worker exits "+i);
        }
        ui.post(() -> {
            try { check(RustBridge.nativeActiveCount()==0 && maps(dir+"/normal.pdf")==0,"repeated immediate closes release all native docs"); acceptedOpen(); }
            catch(Throwable error){fail(error);}
        });
    }
    private static void acceptedOpen() {
        PdfView view=view();view.open(dir+"/normal.pdf");
        awaitAccepted(view,SystemClock.uptimeMillis()+10000);
    }
    private static void awaitAccepted(PdfView view,long deadline) {
        ui.postDelayed(() -> {
            try {
                if(view.getPageCount()==0 && SystemClock.uptimeMillis()<deadline){awaitAccepted(view,deadline);return;}
                check(view.getPageCount()==40,"normal open callback is accepted");
                Thread worker=(Thread)field(view,"renderThread");view.close();worker.join(5000);
                check(!worker.isAlive()&&RustBridge.nativeActiveCount()==0&&maps(dir+"/normal.pdf")==0,"accepted engine closes exactly once");
                System.out.println("DEVICE REGRESSION COMPLETE: "+passed+" checks plus EPUB/backup suites");System.exit(0);
            } catch(Throwable error){fail(error);}
        },25);
    }
    private static void fail(Throwable error){error.printStackTrace();System.exit(1);}
    public static void main(String[] args) throws Exception {
        dir=args[0];Looper.prepareMainLooper();ui=new Handler(Looper.getMainLooper());
        Class<?> activityThread=Class.forName("android.app.ActivityThread");
        Object system=activityThread.getMethod("systemMain").invoke(null);
        context=(Context)activityThread.getMethod("getSystemContext").invoke(system);
        EpubRegressionTest.main(new String[]{dir});
        BackupRoundTripTest.main(new String[0]);
        // Parse/serialize the actual backup on Android's org.json as well.
        BackupFormat.Backup original=Prefs.exportBackup();
        BackupFormat.Backup decoded=Prefs.parseBackup(BackupFormat.toJson(original, "本地阅览室"));
        check(decoded.progresses.size()==original.progresses.size(),"Android JSON backup roundtrip");
        nativeSmoke();queuedClose();
        ui.postDelayed(() -> fail(new AssertionError("device suite timed out")),20000);
        Looper.loop();
    }
}
