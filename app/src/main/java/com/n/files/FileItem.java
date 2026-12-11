package com.n.files;

import java.io.File;

public class FileItem {
    public final String name;
    public final String path;
    public final boolean dir;
    public final long size;
    public final long modified;
    public final int childCount; // -1 for files, else immediate child count
    public final String ext; // lower-case, no dot, "" if none

    public FileItem(File f) {
        this.name = f.getName();
        this.path = f.getAbsolutePath();
        this.dir = f.isDirectory();
        this.size = dir ? 0 : f.length();
        this.modified = f.lastModified();
        if (dir) {
            File[] kids = f.listFiles();
            this.childCount = kids == null ? 0 : kids.length;
        } else {
            this.childCount = -1;
        }
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        this.ext = (dot > 0 && dot < n.length() - 1) ? n.substring(dot + 1).toLowerCase(java.util.Locale.US) : "";
    }

    /** For privileged listings where stat-through-Java is denied. */
    public FileItem(String absPath, boolean isDir, long sizeBytes, long modifiedMs) {
        File f = new File(absPath);
        this.name = f.getName();
        this.path = absPath;
        this.dir = isDir;
        this.size = isDir ? 0 : sizeBytes;
        this.modified = modifiedMs;
        this.childCount = -1;
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        this.ext = (dot > 0 && dot < n.length() - 1) ? n.substring(dot + 1).toLowerCase(java.util.Locale.US) : "";
    }

    public File file() { return new File(path); }
}
