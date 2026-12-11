package com.n.files;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import java.io.File;

/** Shared file-open routing used by Main/Search/Library/Analyzer activities:
 *  folders -> Main with open_path, text -> editor, media/pdf -> preview,
 *  everything else -> system viewer. Records recents. */
public class FileOpener {

    public static boolean isPreviewable(FileItem item) {
        if (item == null || item.dir) return false;
        int c = FileOps.category(item.ext, false);
        if (c == 1 || c == 2 || c == 3 || c == 4) return true; // image, video, audio, pdf
        return "epub".equals(item.ext) || "docx".equals(item.ext)
                || "xlsx".equals(item.ext) || "pptx".equals(item.ext);
    }

    public static void open(Context ctx, FileItem item) {
        if (item == null) return;
        if (item.dir) {
            openFolder(ctx, item.path);
            return;
        }
        LibraryStore.recordRecent(ctx, item.path);
        if (PrivExec.isRestrictedPath(item.path) && PrivExec.cachedAvailable()) {
            // Android/data|obb: copy out with privileges, then open the copy
            Toast.makeText(ctx, "Copying…", Toast.LENGTH_SHORT).show();
            final File src = item.file();
            final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
            new Thread(new Runnable() {
                @Override public void run() {
                    final File dest = PrivExec.copyOut(ctx, src);
                    main.post(new Runnable() {
                        @Override public void run() {
                            // The originating activity may have been finished
                            // while the privileged copy ran; starting another
                            // activity from it would leak/crash.
                            if (ctx instanceof Activity) {
                                Activity a = (Activity) ctx;
                                if (a.isFinishing() || a.isDestroyed()) return;
                            }
                            if (dest != null) open(ctx, new FileItem(dest));
                            else Toast.makeText(ctx, "Could not access file (root/Shizuku)", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }).start();
            return;
        }
        if (FileOps.isEditableText(item)) {
            Intent i = new Intent(ctx, TextEditorActivity.class);
            i.putExtra("path", item.path);
            ctx.startActivity(i);
        } else if (isPreviewable(item)) {
            Intent i = new Intent(ctx, PreviewActivity.class);
            i.putExtra("path", item.path);
            ctx.startActivity(i);
        } else {
            openExternal(ctx, item);
        }
    }

    public static void openFolder(Context ctx, String path) {
        Intent i = new Intent(ctx, MainActivity.class);
        i.putExtra("open_path", path);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        ctx.startActivity(i);
        if (ctx instanceof Activity) ((Activity) ctx).finish();
    }

    public static void openExternal(Context ctx, FileItem item) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(AppFileProvider.uriFor(item.file()), FileOps.mimeOf(item.ext));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            ctx.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(ctx, "No app can open ." + (item.ext.length() == 0 ? "this file" : item.ext),
                    Toast.LENGTH_SHORT).show();
        }
    }

    public static void openWith(Context ctx, FileItem item) {
        LibraryStore.recordRecent(ctx, item.path);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(AppFileProvider.uriFor(item.file()), FileOps.mimeOf(item.ext));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            ctx.startActivity(Intent.createChooser(i, "Open with"));
        } catch (Exception e) {
            Toast.makeText(ctx, "No app can open this file", Toast.LENGTH_SHORT).show();
        }
    }

    public static void share(Context ctx, FileItem item) {
        Intent i = new Intent(Intent.ACTION_SEND);
        String mime = FileOps.mimeOf(item.ext);
        i.setType("*/*".equals(mime) ? "application/octet-stream" : mime);
        i.putExtra(Intent.EXTRA_STREAM, AppFileProvider.uriFor(item.file()));
        i.putExtra(Intent.EXTRA_TEXT, item.name);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            ctx.startActivity(Intent.createChooser(i, "Share"));
        } catch (Exception e) {
            Toast.makeText(ctx, "No app can share this file", Toast.LENGTH_SHORT).show();
        }
    }

    public static File fileOf(String path) { return new File(path); }
}
