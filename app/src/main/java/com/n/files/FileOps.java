package com.n.files;

import android.webkit.MimeTypeMap;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.ArchiveStreamFactory;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class FileOps {

    // sort modes
    public static final int SORT_NAME = 0;
    public static final int SORT_SIZE = 1;
    public static final int SORT_DATE = 2;
    public static final int SORT_TYPE = 3;

    // SimpleDateFormat is not thread-safe; this is called from UI and
    // background threads, so keep one instance per thread.
    private static final ThreadLocal<SimpleDateFormat> DATE_FMT = new ThreadLocal<SimpleDateFormat>() {
        @Override protected SimpleDateFormat initialValue() {
            return new SimpleDateFormat("d MMM yyyy", Locale.US);
        }
    };

    /** A symlink must never be recursed into: loops would spin forever
     *  (StackOverflow), and deleteRecursive would erase the target's
     *  contents instead of just removing the link. */
    static boolean isSymlink(File f) {
        try {
            return java.nio.file.Files.isSymbolicLink(f.toPath());
        } catch (Throwable t) {
            return false;
        }
    }

    public static List<FileItem> list(File dir, boolean showHidden, int sortMode, boolean asc, String filter) {
        List<FileItem> out = new ArrayList<FileItem>();
        if (dir == null) return out;
        String q = filter == null ? "" : filter.trim().toLowerCase(Locale.US);
        boolean restricted = PrivExec.isRestrictedPath(dir.getAbsolutePath());
        File[] files = restricted ? null : dir.listFiles();
        if (restricted || files == null) {
            // Android/data or obb, or unreadable dir: retry with root/Shizuku privileges
            List<FileItem> priv = PrivExec.listDir(dir);
            if (priv != null) {
                for (FileItem it : priv) {
                    if (!showHidden && it.name.startsWith(".")) continue;
                    if (q.length() > 0 && !it.name.toLowerCase(Locale.US).contains(q)) continue;
                    out.add(it);
                }
                sortItems(out, sortMode, asc);
                return out;
            }
            if (files == null) return out; // genuinely empty or no privilege available
        }
        for (File f : files) {
            String n = f.getName();
            if (!showHidden && n.startsWith(".")) continue;
            if (q.length() > 0 && !n.toLowerCase(Locale.US).contains(q)) continue;
            out.add(new FileItem(f));
        }
        sortItems(out, sortMode, asc);
        return out;
    }

    private static void sortItems(List<FileItem> out, final int sortMode, final boolean asc) {
        Collections.sort(out, new Comparator<FileItem>() {
            @Override public int compare(FileItem x, FileItem y) {
                if (x.dir != y.dir) return x.dir ? -1 : 1; // folders first, always
                int c;
                switch (sortMode) {
                    case SORT_SIZE: c = x.size == y.size ? 0 : (x.size < y.size ? -1 : 1); break;
                    case SORT_DATE: c = x.modified == y.modified ? 0 : (x.modified < y.modified ? -1 : 1); break;
                    case SORT_TYPE: c = x.ext.compareTo(y.ext); if (c == 0) c = x.name.compareToIgnoreCase(y.name); break;
                    default: c = x.name.compareToIgnoreCase(y.name);
                }
                return asc ? c : -c;
            }
        });
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int u = -1;
        do { v /= 1024; u++; } while (v >= 1024 && u < units.length - 1);
        return String.format(Locale.US, "%.1f %s", v, units[u]);
    }

    public static String formatDate(long millis) {
        if (millis <= 0) return "";
        return DATE_FMT.get().format(new Date(millis));
    }

    public static String mimeOf(String ext) {
        if (ext == null || ext.length() == 0) return "*/*";
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.US));
        return m == null ? "application/octet-stream" : m;
    }

    public static int category(String ext, boolean dir) {
        // 0 folder, 1 image, 2 video, 3 audio, 4 pdf, 5 doc, 6 archive, 7 code, 8 apk, 9 other
        if (dir) return 0;
        if (ext == null) return 9;
        if (isOne(ext, "jpg","jpeg","png","gif","webp","bmp","svg","heic","heif")) return 1;
        if (isOne(ext, "mp4","mkv","avi","mov","webm","3gp","m4v")) return 2;
        if (isOne(ext, "mp3","wav","ogg","flac","aac","m4a","opus")) return 3;
        if ("pdf".equals(ext)) return 4;
        if (isOne(ext, "doc","docx","xls","xlsx","ppt","pptx","odt","txt","rtf","csv")) return 5;
        if (isOne(ext, "zip","rar","7z","tar","gz","bz2","xz")) return 6;
        if ("apk".equals(ext)) return 8;
        if (isOne(ext, "java","kt","py","js","ts","c","cpp","h","json","xml","html","css","sh","go","rs")) return 7;
        return 9;
    }

    public static boolean isImageExt(String ext) { return category(ext, false) == 1; }

    public static final long MAX_EDIT_BYTES = 2L * 1024 * 1024;

    private static boolean isOne2(String e, String... all) {
        for (String s : all) if (s.equals(e)) return true;
        return false;
    }

    /** True if the file should be opened in the built-in text editor.
     *  Binary/package/media/document formats are excluded even if their
     *  bytes happen to contain no NULs; known text types are allowed;
     *  anything else is sniffed (first 1 KB must not contain NUL). */
    public static boolean isEditableText(FileItem item) {
        if (item == null || item.dir) return false;
        if (item.size > MAX_EDIT_BYTES) return false;
        String e = item.ext == null ? "" : item.ext;
        if (isOne2(e,
                "apk","dex","jar","class","so","o","a","exe","dll","bin",
                "zip","rar","7z","tar","gz","bz2","xz","iso","img",
                "jpg","jpeg","png","gif","webp","bmp","svg","heic","bmp","tif","tiff","ico",
                "mp4","mkv","avi","mov","webm","3gp","m4v",
                "mp3","wav","ogg","flac","aac","m4a","opus",
                "pdf","doc","docx","xls","xlsx","ppt","pptx","odt","ods","odp","epub",
                "ttf","otf","woff","woff2","eot",
                "db","sqlite","sqlite3","dump")) {
            return false;
        }
        if (isOne2(e,
                "txt","text","log","md","markdown","json","xml","html","htm",
                "css","scss","less","js","ts","jsx","tsx","mjs","cjs",
                "java","kt","kts","py","rb","php","c","h","cpp","hpp","cc","cs",
                "go","rs","sh","bash","zsh","fish","sql","yaml","yml","toml",
                "ini","cfg","conf","properties","gradle","cmake","csv","tsv",
                "dart","swift","pl","pm","lua","r","scala","clj","hs","ml",
                "vue","svelte","env","dockerfile","makefile","bat","cmd","ps1",
                "asm","s","vim","el","lisp","proto","graphql","tf","hcl")) {
            return true;
        }
        String mime = mimeOf(e);
        if (mime.startsWith("text/")) return true;
        // Unknown / no extension: sniff content.
        InputStream in = null;
        try {
            in = new FileInputStream(new File(item.path));
            byte[] buf = new byte[1024];
            int n = in.read(buf);
            if (n <= 0) return true; // empty file
            for (int i = 0; i < n; i++) if (buf[i] == 0) return false;
            return true;
        } catch (IOException ex) {
            return false;
        } finally {
            closeQuietly(in);
        }
    }

    private static boolean isOne(String e, String... all) {
        for (String s : all) if (s.equals(e)) return true;
        return false;
    }

    /** Returns a non-existing destination: name.ext, "name (1).ext", ... */
    public static File uniqueDest(File dir, String name) {
        File dest = new File(dir, name);
        if (!dest.exists()) return dest;
        String base = name, suffix = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) { base = name.substring(0, dot); suffix = name.substring(dot); }
        for (int i = 1; i < 10000; i++) {
            dest = new File(dir, base + " (" + i + ")" + suffix);
            if (!dest.exists()) return dest;
        }
        return dest;
    }

    // Unix file-type bits in StructStat.st_mode.
    private static final int S_IFMT = 0170000;
    private static final int S_IFDIR = 0040000;

    /**
     * Delete a file or tree. Fast path is plain unlink/rmdir: one lstat
     * per entry (the old code did a NIO symlink check + isDirectory()
     * stat + File.delete per entry — 3 FUSE round-trips per file).
     * Removing a single file is one unlink regardless of its size.
     * Only if the plain attempt fails on a restricted path do we fall
     * back to a privileged `rm -rf` process (spawning su/Shizuku for
     * every delete was the slow path).
     */
    public static boolean deleteRecursive(File f) {
        if (f == null) return false;
        if (deletePlain(f)) return true;
        if (PrivExec.isRestrictedPath(f.getAbsolutePath())) {
            return PrivExec.deleteRecursive(f);
        }
        return false;
    }

    private static boolean deletePlain(File root) {
        // Iterative post-order: collect entries parent-first (one lstat
        // each), then unlink in reverse so children go before parents.
        // No recursion (deep trees can't StackOverflow) and symlinks are
        // unlinked, never descended into (lstat doesn't follow them).
        ArrayList<File> order = new ArrayList<File>();
        ArrayList<File> stack = new ArrayList<File>();
        stack.add(root);
        boolean ok = true;
        while (!stack.isEmpty()) {
            File cur = stack.remove(stack.size() - 1);
            boolean isDir = false;
            try {
                isDir = (android.system.Os.lstat(cur.getAbsolutePath()).st_mode & S_IFMT) == S_IFDIR;
            } catch (Throwable t) {
                // Vanished between listing and delete: nothing to do.
                // Any other error: fall through and let unlink/rmdir fail below.
                if (t instanceof android.system.ErrnoException
                        && ((android.system.ErrnoException) t).errno == 2 /* ENOENT */) {
                    continue;
                }
            }
            order.add(cur);
            if (isDir) {
                File[] kids = cur.listFiles();
                if (kids == null) {
                    ok = false; // unreadable (e.g. restricted): caller may fall back
                } else {
                    for (File k : kids) stack.add(k);
                }
            }
        }
        for (int i = order.size() - 1; i >= 0; i--) {
            File cur = order.get(i);
            // Os.unlink/rmdir aren't in the public SDK stubs; File.delete()
            // issues the same unlink/rmdir syscall underneath.
            if (!cur.delete()) ok = false;
        }
        return ok;
    }

    // ------------------------------------------------------------------ async delete
    // Unlinking a large file is NOT instant on many devices: through FUSE
    // it synchronously runs MediaProvider bookkeeping and the kernel
    // frees/trim the file's blocks (f2fs segment cleaning, exFAT FAT-chain
    // freeing) before unlink returns — seconds for a 153MB file, scaling
    // with size. Renaming within the same directory is a pure metadata
    // operation and returns immediately. So for user-initiated deletes we
    // rename to a hidden temp name in the same folder (the item vanishes
    // from the listing at once) and unlink on a background thread. This
    // is still a permanent delete — nothing is retained like a trash bin;
    // temps whose unlink was interrupted by process death are recorded
    // in pending_deletes.txt and removed on next launch.

    private static volatile File pendingDir;
    private static final Object PENDING_LOCK = new Object();
    private static final java.util.concurrent.ExecutorService DELETE_POOL =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "nfiles-delete");
                    t.setDaemon(true);
                    return t;
                }
            });

    /** Directory holding pending_deletes.txt (app-private). Set once at startup. */
    public static void setPendingDir(File dir) { pendingDir = dir; }

    private static File pendingFile() {
        File d = pendingDir;
        return d == null ? null : new File(d, "pending_deletes.txt");
    }

    private static void recordPending(File tmp) {
        File list = pendingFile();
        if (list == null) return;
        synchronized (PENDING_LOCK) {
            OutputStream out = null;
            try {
                out = new FileOutputStream(list, true);
                out.write((tmp.getAbsolutePath() + "\n").getBytes("UTF-8"));
                out.flush();
            } catch (Exception ignored) {
            } finally {
                closeQuietly(out);
            }
        }
    }

    private static void appendPending(java.util.List<String> paths) {
        File list = pendingFile();
        if (list == null || paths.isEmpty()) return;
        synchronized (PENDING_LOCK) {
            OutputStream out = null;
            try {
                out = new FileOutputStream(list, true);
                for (String p : paths) out.write((p + "\n").getBytes("UTF-8"));
                out.flush();
            } catch (Exception ignored) {
            } finally {
                closeQuietly(out);
            }
        }
    }

    /**
     * User-initiated delete: returns true when the item is gone from its
     * original name (renamed away, unlink finishing in the background)
     * or fully deleted synchronously. Internal callers that need the
     * blocks freed before continuing (paste-replace, extract cleanup,
     * move fallback) keep using {@link #deleteRecursive(File)}.
     */
    public static boolean initiateDelete(File f) {
        if (f == null) return false;
        // Restricted paths can't be renamed through plain Java either;
        // privileged rm -rf stays synchronous there.
        if (PrivExec.isRestrictedPath(f.getAbsolutePath())) {
            return deleteRecursive(f);
        }
        File parent = f.getParentFile();
        if (parent == null) return deleteRecursive(f);
        File tmp = null;
        for (int i = 0; i < 100; i++) {
            tmp = new File(parent, ".nfiles-del-" + System.nanoTime() + "-" + i);
            if (!tmp.exists()) break;
        }
        if (tmp != null && f.renameTo(tmp)) {
            recordPending(tmp);
            final File t = tmp;
            DELETE_POOL.execute(new Runnable() {
                @Override public void run() {
                    if (!deletePlain(t) && PrivExec.isRestrictedPath(t.getAbsolutePath())) {
                        PrivExec.deleteRecursive(t);
                    }
                    // Success or not, the pending entry is re-processed
                    // (and the list truncated) on next launch.
                }
            });
            return true;
        }
        return deleteRecursive(f);
    }

    /** Remove temps left by deletes interrupted by process death. Call from a background thread. */
    public static void cleanupPendingDeletes() {
        File list = pendingFile();
        if (list == null || !list.isFile()) return;
        ArrayList<String> paths = new ArrayList<String>();
        synchronized (PENDING_LOCK) {
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(list), "UTF-8"));
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.length() > 0) paths.add(line);
                }
            } catch (Exception ignored) {
            } finally {
                closeQuietly(br);
            }
            // Truncate BEFORE deleting, so entries appended during cleanup survive.
            try { new FileOutputStream(list, false).close(); } catch (Exception ignored) {}
        }
        ArrayList<String> failed = new ArrayList<String>();
        for (String p : paths) {
            File t = new File(p);
            boolean ok;
            try { ok = !t.exists() || deletePlain(t); }
            catch (Throwable th) { ok = false; }
            if (!ok && PrivExec.isRestrictedPath(p)) {
                ok = PrivExec.deleteRecursive(t);
            }
            if (!ok) failed.add(p);
        }
        appendPending(failed); // retry next launch
    }

    public static long dirSize(File f) {
        if (f == null) return 0;
        if (PrivExec.isRestrictedPath(f.getAbsolutePath())) {
            long ps = PrivExec.dirSize(f);
            if (ps >= 0) return ps;
        }
        if (!f.exists()) return 0;
        if (isSymlink(f)) {
            try { return android.system.Os.lstat(f.getAbsolutePath()).st_size; }
            catch (Throwable t) { return 0; }
        }
        if (!f.isDirectory()) return f.length();
        long total = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) total += dirSize(k);
        return total;
    }

    public static int dirCount(File f) {
        if (f == null || !f.isDirectory()) return -1;
        File[] kids = f.listFiles();
        return kids == null ? 0 : kids.length;
    }

    public interface ProgressCb {
        /** @return false to cancel (throws IOException "cancelled") */
        boolean onProgress(long done, long total);
    }

    /** Copy file/dir recursively. Returns false on first failure. */
    public static boolean copyRecursive(File src, File dest) throws IOException {
        return copyRecursive(src, dest, (ProgressCb) null);
    }

    public static boolean copyRecursive(File src, File dest, ProgressCb cb) throws IOException {
        if (PrivExec.isRestrictedPath(src.getAbsolutePath()) || PrivExec.isRestrictedPath(dest.getAbsolutePath())) {
            long total = cb != null ? dirSize(src) : 0;
            boolean ok = PrivExec.copyRecursive(src, dest);
            if (ok && cb != null) cb.onProgress(total, total);
            return ok;
        }
        long total = cb != null ? dirSize(src) : 0;
        long[] done = {0};
        if (cb != null && !cb.onProgress(0, total)) throw new IOException("cancelled");
        return copyRecursive(src, dest, cb, total, done);
    }

    private static boolean copyRecursive(File src, File dest, ProgressCb cb, long total, long[] done) throws IOException {
        // Symlinked dir: copy as a plain file (target contents), never recurse.
        if (src.isDirectory() && !isSymlink(src)) {
            if (!dest.mkdirs() && !dest.isDirectory()) return false;
            File[] kids = src.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    if (!copyRecursive(k, new File(dest, k.getName()), cb, total, done)) return false;
                }
            }
            return true;
        }
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(dest, false);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (cb != null) {
                    done[0] += n;
                    if (!cb.onProgress(done[0], total)) throw new IOException("cancelled");
                }
            }
            out.flush();
            return true;
        } finally {
            closeQuietly(in); closeQuietly(out);
        }
    }

    /** Move: rename if possible, else copy + delete. */
    public static boolean moveRecursive(File src, File dest) {
        return moveRecursive(src, dest, null);
    }

    public static boolean moveRecursive(File src, File dest, ProgressCb cb) {
        if (PrivExec.isRestrictedPath(src.getAbsolutePath()) || PrivExec.isRestrictedPath(dest.getAbsolutePath())) {
            boolean ok = PrivExec.move(src, dest);
            if (ok && cb != null) cb.onProgress(1, 1);
            return ok;
        }
        if (src.renameTo(dest)) {
            if (cb != null) cb.onProgress(1, 1);
            return true;
        }
        try {
            if (!copyRecursive(src, dest, cb)) return false;
        } catch (IOException e) {
            return false;
        }
        return deleteRecursive(src);
    }

    public static boolean renameFile(File src, String newName) {
        if (src == null || src.getParentFile() == null) return false;
        File dest = new File(src.getParentFile(), newName);
        if (PrivExec.isRestrictedPath(src.getAbsolutePath())) {
            return PrivExec.move(src, dest);
        }
        return src.renameTo(dest);
    }

    /** Compress a file or folder (recursively) into destZip. */
    public static void zipTo(File src, File destZip) throws IOException {
        zipTo(src, destZip, null);
    }

    public static void zipTo(File src, File destZip, ProgressCb cb) throws IOException {
        long total = cb != null ? dirSize(src) : 0;
        long[] done = {0};
        ZipOutputStream zos = null;
        try {
            zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(destZip)));
            addToZip(src, src.getName(), zos, cb, total, done);
            zos.flush();
        } finally {
            closeQuietly(zos);
        }
    }

    private static void addToZip(File f, String pathInZip, ZipOutputStream zos,
                                 ProgressCb cb, long total, long[] done) throws IOException {
        if (f.isDirectory() && !isSymlink(f)) {
            zos.putNextEntry(new ZipEntry(pathInZip + "/"));
            zos.closeEntry();
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) addToZip(k, pathInZip + "/" + k.getName(), zos, cb, total, done);
            }
            return;
        }
        zos.putNextEntry(new ZipEntry(pathInZip));
        InputStream in = null;
        try {
            in = new BufferedInputStream(new FileInputStream(f));
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                zos.write(buf, 0, n);
                if (cb != null) {
                    done[0] += n;
                    if (!cb.onProgress(done[0], total)) throw new IOException("cancelled");
                }
            }
        } finally {
            closeQuietly(in);
        }
        zos.closeEntry();
    }

    /** Extract zip into destDir (created, must be writable). Zip-Slip guarded. */
    public static void unzipTo(File zip, File destDir) throws IOException {
        if (!destDir.mkdirs() && !destDir.isDirectory()) throw new IOException("Cannot create folder");
        String destCanon = destDir.getCanonicalPath();
        ZipInputStream zis = null;
        try {
            zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)));
            ZipEntry e;
            byte[] buf = new byte[64 * 1024];
            while ((e = zis.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                File out = new File(destDir, name);
                String outCanon = out.getCanonicalPath();
                if (!outCanon.equals(destCanon) && !outCanon.startsWith(destCanon + File.separator)) {
                    throw new IOException("Bad zip entry: " + e.getName());
                }
                if (e.isDirectory() || name.endsWith("/")) {
                    out.mkdirs();
                } else {
                    File parent = out.getParentFile();
                    if (parent != null) parent.mkdirs();
                    OutputStream os = null;
                    try {
                        os = new BufferedOutputStream(new FileOutputStream(out));
                        int n;
                        while ((n = zis.read(buf)) != -1) os.write(buf, 0, n);
                    } finally {
                        closeQuietly(os);
                    }
                }
                zis.closeEntry();
            }
        } finally {
            closeQuietly(zis);
        }
    }

    /** Extract any archive commons-compress understands by magic bytes
     *  (7z, rar, tar, tar.gz, tar.bz2, tar.xz, ar, cpio, jar...).
     *  Zip-Slip guarded. Plain zip also works here. */
    public static void unzipArchive(File archive, File destDir) throws IOException {
        unzipArchive(archive, destDir, null);
    }

    public static void unzipArchive(File archive, File destDir, String password) throws IOException {
        if (!destDir.mkdirs() && !destDir.isDirectory()) throw new IOException("Cannot create folder");
        if (password != null) {
            unzip7zWithPassword(archive, destDir, password);
            return;
        }
        String destCanon = destDir.getCanonicalPath();
        ArchiveInputStream in = null;
        BufferedInputStream bis = null;
        try {
            bis = new BufferedInputStream(new FileInputStream(archive));
            in = new ArchiveStreamFactory().createArchiveInputStream(bis);
            byte[] buf = new byte[64 * 1024];
            ArchiveEntry e;
            while ((e = in.getNextEntry()) != null) {
                // Never materialise tar links: a later entry could then
                // write through the link and escape destDir (zip-slip).
                if (e instanceof TarArchiveEntry) {
                    TarArchiveEntry te = (TarArchiveEntry) e;
                    if (te.isSymbolicLink() || te.isLink()) continue;
                }
                String name = e.getName().replace('\\', '/');
                File out = new File(destDir, name);
                String outCanon = out.getCanonicalPath();
                if (!outCanon.equals(destCanon) && !outCanon.startsWith(destCanon + File.separator)) {
                    throw new IOException("Bad entry: " + e.getName());
                }
                if (e.isDirectory() || name.endsWith("/")) {
                    out.mkdirs();
                } else {
                    File parent = out.getParentFile();
                    if (parent != null) parent.mkdirs();
                    OutputStream os = null;
                    try {
                        os = new BufferedOutputStream(new FileOutputStream(out));
                        int n;
                        while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
                    } finally {
                        closeQuietly(os);
                    }
                }
            }
        } catch (IOException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IOException(ex.getMessage() == null ? "Unsupported archive" : ex.getMessage());
        } finally {
            closeQuietly(in);
            closeQuietly(bis); // leaked when createArchiveInputStream threw
        }
    }

    private static void unzip7zWithPassword(File archive, File destDir, String password) throws IOException {
        String destCanon = destDir.getCanonicalPath();
        org.apache.commons.compress.archivers.sevenz.SevenZFile sevenZ =
                new org.apache.commons.compress.archivers.sevenz.SevenZFile(archive, password.toCharArray());
        try {
            byte[] buf = new byte[64 * 1024];
            SevenZArchiveEntry e;
            while ((e = sevenZ.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                File out = new File(destDir, name);
                String outCanon = out.getCanonicalPath();
                if (!outCanon.equals(destCanon) && !outCanon.startsWith(destCanon + File.separator)) {
                    throw new IOException("Bad entry: " + e.getName());
                }
                if (e.isDirectory()) {
                    out.mkdirs();
                } else {
                    File parent = out.getParentFile();
                    if (parent != null) parent.mkdirs();
                    InputStream in = sevenZ.getInputStream(e);
                    OutputStream os = null;
                    try {
                        os = new BufferedOutputStream(new FileOutputStream(out));
                        int n;
                        while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
                    } finally {
                        closeQuietly(os);
                        closeQuietly(in);
                    }
                }
            }
        } finally {
            sevenZ.close();
        }
    }

    // ------------------------------------------------------------------ archive creation

    public static void create7z(File src, File dest, String password) throws IOException {
        SevenZOutputFile out = password == null
                ? new SevenZOutputFile(dest)
                : new SevenZOutputFile(dest, password.toCharArray());
        try {
            add7z(src, src.getName(), out);
        } finally {
            out.close();
        }
    }

    private static void add7z(File f, String entryName, SevenZOutputFile out) throws IOException {
        SevenZArchiveEntry e = out.createArchiveEntry(f, entryName);
        out.putArchiveEntry(e);
        if (f.isFile()) {
            InputStream in = null;
            try {
                in = new BufferedInputStream(new FileInputStream(f));
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            } finally {
                closeQuietly(in);
            }
        }
        out.closeArchiveEntry();
        if (f.isDirectory() && !isSymlink(f)) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File kid : kids) add7z(kid, entryName + "/" + kid.getName(), out);
            }
        }
    }

    public static void createTarGz(File src, File dest) throws IOException {
        TarArchiveOutputStream out = new TarArchiveOutputStream(
                new GzipCompressorOutputStream(new BufferedOutputStream(new FileOutputStream(dest))), "UTF-8");
        try {
            addTar(src, src.getName(), out);
        } finally {
            out.close();
        }
    }

    private static void addTar(File f, String entryName, TarArchiveOutputStream out) throws IOException {
        TarArchiveEntry e = new TarArchiveEntry(f, entryName);
        out.putArchiveEntry(e);
        if (f.isFile()) {
            InputStream in = null;
            try {
                in = new BufferedInputStream(new FileInputStream(f));
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            } finally {
                closeQuietly(in);
            }
        }
        out.closeArchiveEntry();
        if (f.isDirectory() && !isSymlink(f)) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File kid : kids) addTar(kid, entryName + "/" + kid.getName(), out);
            }
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) { try { c.close(); } catch (IOException ignored) {} }
    }
}
