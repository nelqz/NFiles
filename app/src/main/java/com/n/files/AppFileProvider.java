package com.n.files;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Locale;

/**
 * Minimal framework-only replacement for androidx FileProvider.
 * URI: content://com.n.files.files/f/<absolute path>
 * Only serves paths under external storage roots.
 */
public class AppFileProvider extends ContentProvider {

    public static final String AUTHORITY = "com.n.files.files";

    public static Uri uriFor(File f) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("f")
                .appendPath(f.getAbsolutePath())
                .build();
    }

    private File fileFrom(Uri uri) {
        String path = uri.getPath(); // /f/storage/emulated/0/...
        if (path == null) return null;
        if (path.startsWith("/f/")) path = path.substring(2);
        else if (path.equals("/f")) path = "/";
        File f = new File(path);
        // Canonicalise first: a granted URI recipient could append
        // "/../../etc/..." — getAbsolutePath() keeps ".." segments, which
        // would pass a naive prefix check and escape the allowed roots.
        String abs;
        try {
            abs = f.getCanonicalPath();
        } catch (Exception e) {
            return null;
        }
        File canon = new File(abs);
        // Allowed roots
        String ext = Environment.getExternalStorageDirectory().getAbsolutePath();
        String[] roots = {ext, "/storage", "/sdcard"};
        for (String r : roots) {
            String root;
            try { root = new File(r).getCanonicalPath(); } catch (Exception e) { root = r; }
            if (abs.equals(root) || abs.startsWith(root + "/")) return canon;
        }
        if (getContext() != null) {
            File cache = getContext().getCacheDir();
            if (cache != null && under(abs, cache.getAbsolutePath())) return canon;
            File[] dirs = getContext().getExternalFilesDirs(null);
            if (dirs != null) for (File d : dirs) {
                if (d != null && under(abs, d.getAbsolutePath())) return canon;
            }
            File files = getContext().getFilesDir();
            if (files != null && under(abs, files.getAbsolutePath())) return canon;
        }
        return null;
    }

    private static boolean under(String abs, String root) {
        String r;
        try { r = new File(root).getCanonicalPath(); } catch (Exception e) { r = root; }
        return abs.equals(r) || abs.startsWith(r + "/");
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) {
        File f = fileFrom(uri);
        if (f == null) return null;
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        if (dot < 0) return "application/octet-stream";
        String ext = name.substring(dot + 1).toLowerCase(Locale.US);
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return mime == null ? "application/octet-stream" : mime;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) {
        File f = fileFrom(uri);
        if (f == null || !f.exists()) return null;
        MatrixCursor c = new MatrixCursor(new String[]{
                OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, "_id"});
        c.addRow(new Object[]{f.getName(), f.length(), 1});
        return c;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = fileFrom(uri);
        if (f == null) throw new FileNotFoundException("Not allowed: " + uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode));
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }
}
