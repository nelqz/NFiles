package com.n.files;

import android.content.pm.PackageManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Privileged shell access for paths the app itself cannot read
 * (Android/data and Android/obb of other apps):
 *  1. root via `su` (rooted devices), or
 *  2. Shizuku (shell uid 2000 via the Shizuku server, after permission grant).
 * All methods may block; call from background threads only.
 */
public class PrivExec {

    public static final int MODE_UNCHECKED = -1;
    public static final int MODE_NONE = 0;
    public static final int MODE_ROOT = 1;
    public static final int MODE_SHIZUKU = 2;

    private static volatile int cachedMode = MODE_UNCHECKED;
    private static volatile long lastDetectAt;

    public static boolean isRestrictedPath(String absPath) {
        if (absPath == null) return false;
        return absPath.contains("/Android/data/") || absPath.endsWith("/Android/data")
                || absPath.contains("/Android/obb/") || absPath.endsWith("/Android/obb");
    }

    public static void resetCache() {
        cachedMode = MODE_UNCHECKED;
        lastDetectAt = 0;
    }

    private static final Object MODE_LOCK = new Object();

    public static int getMode() {
        int m = cachedMode;
        if (m == MODE_ROOT || m == MODE_SHIZUKU) return m;
        // MODE_NONE is not cached forever: Shizuku may have been started
        // after a previous check, so re-probe cheaply (binder ping only).
        // But full detection spawns `su -c id`, which can block for
        // seconds on prompt-happy devices — and it used to re-run on
        // EVERY call while Shizuku was running-but-unpermitted, making
        // every restricted-path op (delete/list/copy) take seconds.
        // Throttle full re-detection to once per 30s; resetCache() (the
        // Privileged-access dialog / permission callback) still forces
        // an immediate re-check.
        if (m == MODE_NONE && shizukuPing()
                && System.currentTimeMillis() - lastDetectAt > 30000) {
            m = MODE_UNCHECKED;
        }
        if (m != MODE_UNCHECKED) return m;
        synchronized (MODE_LOCK) {
            m = cachedMode;
            if (m == MODE_ROOT || m == MODE_SHIZUKU) return m;
            if (m == MODE_NONE
                    && System.currentTimeMillis() - lastDetectAt <= 30000) {
                return m;
            }
            m = detectMode();
            lastDetectAt = System.currentTimeMillis();
            cachedMode = m;
            return m;
        }
    }

    public static boolean available() {
        return getMode() != MODE_NONE;
    }

    /** Cached mode without triggering detection (safe on the UI thread). */
    public static int cachedMode() {
        return cachedMode;
    }

    public static boolean cachedAvailable() {
        int m = cachedMode;
        return m == MODE_ROOT || m == MODE_SHIZUKU;
    }

    private static int detectMode() {
        if (execIsRoot()) return MODE_ROOT;
        if (shizukuReady()) return MODE_SHIZUKU;
        return MODE_NONE;
    }

    public static boolean execIsRoot() {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
            String out = readAll(p, 4);
            return out != null && out.contains("uid=0");
        } catch (Throwable t) {
            return false;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    /** True if the Shizuku server is running (regardless of our permission). */
    public static boolean shizukuPing() {
        try {
            return rikka.shizuku.Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean shizukuReady() {
        try {
            return rikka.shizuku.Shizuku.pingBinder()
                    && rikka.shizuku.Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static int shizukuPermission() {
        try {
            return rikka.shizuku.Shizuku.checkSelfPermission();
        } catch (Throwable t) {
            return PackageManager.PERMISSION_DENIED;
        }
    }

    public static void requestShizukuPermission(int requestCode) {
        try {
            rikka.shizuku.Shizuku.requestPermission(requestCode);
        } catch (Throwable ignored) {}
    }

    /** Run a shell command with privileges. Returns stdout+stderr, or null on failure/timeout. */
    public static String run(String cmd, int timeoutSec) {
        int mode = getMode();
        if (mode == MODE_NONE) return null;
        Process p = null;
        try {
            if (mode == MODE_ROOT) {
                p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            } else {
                p = newShizukuProcess(cmd);
            }
            return readAll(p, timeoutSec);
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    /** Shizuku.newProcess is not public in api 13.1.5; invoke it reflectively
     *  (same-classloader access, so setAccessible works on ART). */
    private static Process newShizukuProcess(String cmd) throws Exception {
        java.lang.reflect.Method m = rikka.shizuku.Shizuku.class.getDeclaredMethod(
                "newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        return (Process) m.invoke(null, new String[]{"sh", "-c", cmd}, null, "/sdcard");
    }

    private static String readAll(Process p, int timeoutSec) {
        final StringBuilder sb = new StringBuilder();
        final BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
        Thread reader = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String line;
                    while ((line = br.readLine()) != null) {
                        synchronized (sb) {
                            sb.append(line).append('\n');
                            if (sb.length() > 4 * 1024 * 1024) break;
                        }
                    }
                } catch (Exception ignored) {}
            }
        });
        reader.setDaemon(true);
        reader.start();
        try {
            boolean done = p.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!done) {
                try { p.destroy(); } catch (Throwable ignored) {}
                try { br.close(); } catch (Exception ignored) {} // unblock reader
                return null;
            }
        } catch (Exception e) {
            try { br.close(); } catch (Exception ignored) {}
            return null;
        }
        try { reader.join(1000); } catch (Exception ignored) {}
        int rc;
        try { rc = p.exitValue(); } catch (Exception e) { rc = -1; }
        // Any non-zero exit is a failure, even if stderr text was captured:
        // callers treat non-null as success (cp/mv/rm), so error output
        // must never be mistaken for success.
        if (rc != 0) return null;
        synchronized (sb) {
            return sb.toString();
        }
    }

    static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** List a directory with privileges. Returns null if unavailable/failed. */
    public static List<FileItem> listDir(File dir) {
        if (getMode() == MODE_NONE) return null;
        String cmd = "find " + q(dir.getAbsolutePath())
                + " -maxdepth 1 ! -path " + q(dir.getAbsolutePath())
                + " -printf '%y\t%s\t%T@\t%f\t%p\n'";
        String out = run(cmd, 30);
        if (out == null) return null;
        ArrayList<FileItem> items = new ArrayList<FileItem>();
        for (String line : out.split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length < 5) continue;
            try {
                boolean isDir = "d".equals(f[0]);
                long size = (long) Double.parseDouble(f[1]);
                long modified = (long) (Double.parseDouble(f[2]) * 1000.0);
                String path = f[4];
                items.add(new FileItem(path, isDir, isDir ? 0 : size, modified));
            } catch (Exception ignored) {}
        }
        return items.isEmpty() ? null : items;
    }

    /** Recursive size via du, or -1 if unavailable. */
    public static long dirSize(File f) {
        String out = run("du -sb " + q(f.getAbsolutePath()) + " 2>/dev/null | cut -f1", 30);
        if (out == null) return -1;
        try {
            String first = out.trim().split("\\s+")[0];
            return Long.parseLong(first);
        } catch (Exception e) {
            return -1;
        }
    }

    public static boolean copyRecursive(File src, File dest) {
        String parent = dest.getParent();
        if (parent != null) run("mkdir -p " + q(parent), 30);
        String out = run("cp -r " + q(src.getAbsolutePath()) + " " + q(dest.getAbsolutePath()), 600);
        return out != null;
    }

    public static boolean move(File src, File dest) {
        String parent = dest.getParent();
        if (parent != null) run("mkdir -p " + q(parent), 30);
        String out = run("mv " + q(src.getAbsolutePath()) + " " + q(dest.getAbsolutePath()), 600);
        if (out == null) return false;
        // mv exited 0: success. (Operator precedence in the old version
        // returned true whenever dest had pre-existed, even on failure.)
        return dest.exists() || !src.exists();
    }

    /** mkdir -p with privileges. Returns true on success. */
    public static boolean mkdirs(File dir) {
        if (dir == null) return false;
        if (dir.isDirectory()) return true;
        return run("mkdir -p " + q(dir.getAbsolutePath()), 60) != null;
    }

    public static boolean deleteRecursive(File f) {
        String out = run("rm -rf -- " + q(f.getAbsolutePath()), 300);
        return out != null;
    }

    /** Copy a restricted file out to a readable location (cache). Returns dest or null. */
    public static File copyOut(android.content.Context ctx, File src) {
        File dir = new File(ctx.getCacheDir(), "priv");
        if (!dir.mkdirs() && !dir.isDirectory()) return null;
        // Avoid collisions between same-named files from different folders.
        String tag = Integer.toHexString(src.getAbsolutePath().hashCode());
        File dest = new File(dir, tag + "_" + src.getName());
        String out = run("cp " + q(src.getAbsolutePath()) + " " + q(dest.getAbsolutePath()), 600);
        if (out == null || !dest.isFile()) return null;
        return dest;
    }
}
