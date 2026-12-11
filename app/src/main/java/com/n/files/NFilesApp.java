package com.n.files;

import android.app.Application;

public class NFilesApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        // Shizuku initializes automatically via its ShizukuProvider
        // (declared by the provider library manifest). Root (su)
        // fallback in PrivExec works independently of Shizuku.
    }
}
