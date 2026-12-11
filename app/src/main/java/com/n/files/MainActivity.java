package com.n.files;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.EncryptionMethod;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_PERM = 42;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    private File home;
    private final ArrayList<String> stack = new ArrayList<String>();
    private List<FileItem> currentItems = new ArrayList<FileItem>();

    private boolean gridMode;
    private int sortMode;
    private boolean sortAsc = true;
    private boolean showHidden;
    private String searchFilter = "";
    private boolean searchOpen;
    private boolean loadedOnce;
    private boolean wasBlocked = true;
    private volatile int loadSeq;

    private final ArrayList<String> clipPaths = new ArrayList<String>();
    private boolean clipCut;
    private boolean selecting;
    private String anchorPath;
    private Dialog privDialog;
    private TextView privRootStatus, privShizukuStatus;
    private Dialog privPromptDialog;
    private TextView privPromptStatus;
    private boolean privPromptPing;
    private final java.util.HashSet<String> privPromptedKinds = new java.util.HashSet<String>();
    private boolean appLocked = true;
    private boolean lockShowing;
    private Dialog lockDialog;
    // Dialogs shown from background completions (progress/lock). Dismissed
    // in onDestroy so a finishing activity never leaks its window.
    private final ArrayList<Dialog> trackedDialogs = new ArrayList<Dialog>();
    private final Runnable pendingLoad = new Runnable() {
        @Override public void run() { loadCurrent(); }
    };
    // Kept in a field so it can be REMOVED in onDestroy. The old anonymous
    // listener was registered on every onCreate and never removed: Shizuku
    // retained every destroyed MainActivity instance forever.
    private final rikka.shizuku.Shizuku.OnRequestPermissionResultListener shizukuListener =
            new rikka.shizuku.Shizuku.OnRequestPermissionResultListener() {
                @Override public void onRequestPermissionResult(int requestCode, int grantResult) {
                    if (isDestroyed()) return;
                    PrivExec.resetCache();
                    toast(grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED
                            ? "Shizuku permission granted" : "Shizuku permission denied");
                    if (privDialog != null && privDialog.isShowing()) refreshPrivStatuses();
                    if (grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        if (privPromptDialog != null && privPromptDialog.isShowing()) privPromptDialog.dismiss();
                        if (PrivExec.isRestrictedPath(currentPath())) loadCurrent();
                    }
                }
            };

    private boolean alive() { return !isFinishing() && !isDestroyed(); }

    private void trackDialog(final Dialog d) {
        trackedDialogs.add(d);
        d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface dd) {
                trackedDialogs.remove(d);
                if (d == lockDialog) { lockDialog = null; lockShowing = false; }
            }
        });
    }

    @Override protected void onDestroy() {
        try {
            rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuListener);
        } catch (Throwable ignored) {}
        for (Dialog d : new ArrayList<Dialog>(trackedDialogs)) {
            try { d.dismiss(); } catch (Exception ignored) {}
        }
        trackedDialogs.clear();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
    private final java.util.HashMap<String, String> archivePasswords = new java.util.HashMap<String, String>();

    // views
    private ListView listView;
    private GridView gridView;
    private PullRefreshLayout pullRefresh;
    private FileAdapter adapter;
    private TextView titleView, subtitleView;
    private ImageButton backBtn, viewBtn;
    private View searchBar, emptyView, permView, pasteBar, progressView, fab, selectionBar;
    private EditText searchInput;
    private TextView emptyTitle, pasteText, selCount;
    private LinearLayout selActionsHolder;

    // ------------------------------------------------------------------ life

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.parseColor("#0A0A0A"));
            getWindow().setNavigationBarColor(Color.parseColor("#0A0A0A"));
        }
        // Force dark system bars regardless of device light/dark setting
        try {
            View decor = getWindow().getDecorView();
            int flags = decor.getSystemUiVisibility();
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility(flags);
        } catch (Exception ignored) {}

        try {
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuListener);
        } catch (Throwable ignored) {}

        prefs = getSharedPreferences("nfiles", MODE_PRIVATE);
        FileOps.setPendingDir(getExternalFilesDir(null));
        // Background startup cleanup: old Trash folder (removed feature),
        // plus temps from async deletes interrupted by process death.
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    File oldTrash = new File(getExternalFilesDir(null), ".trash");
                    if (oldTrash.exists()) FileOps.deleteRecursive(oldTrash);
                } catch (Exception ignored) {}
                try { FileOps.cleanupPendingDeletes(); } catch (Exception ignored) {}
            }
        }).start();
        gridMode = prefs.getBoolean("grid", false);
        sortMode = prefs.getInt("sort", FileOps.SORT_NAME);
        sortAsc = prefs.getBoolean("asc", true);
        showHidden = prefs.getBoolean("hidden", false);

        home = Environment.getExternalStorageDirectory();
        String homePath = home.getAbsolutePath();

        bindViews();
        setupToolbar();
        setupSearch();
        applyViewMode(false);

        stack.clear();
        String openPath = getIntent() == null ? null : getIntent().getStringExtra("open_path");
        if (openPath != null) {
            stack.addAll(buildChain(new File(openPath).getAbsolutePath()));
        } else {
            stack.add(homePath);
        }

        if (!hasAccess()) {
            if (Build.VERSION.SDK_INT < 30) {
                requestPermissions(new String[]{
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
            }
            showPermissionState();
        } else {
            loadCurrent();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String p = intent == null ? null : intent.getStringExtra("open_path");
        if (p != null) navigateToPath(p);
    }

    private void navigateToPath(String absPath) {
        if (absPath == null) return;
        if (selecting) exitSelection();
        closeSearchSilent();
        stack.clear();
        stack.addAll(buildChain(new File(absPath).getAbsolutePath()));
        loadCurrent();
    }

    private java.util.List<String> buildChain(String abs) {
        ArrayList<String> chain = new ArrayList<String>();
        String hp = home.getAbsolutePath();
        if (abs.equals(hp) || abs.startsWith(hp + "/")) {
            chain.add(hp);
            if (!abs.equals(hp)) {
                String rel = abs.substring(hp.length() + 1);
                StringBuilder cur = new StringBuilder(hp);
                for (String part : rel.split("/")) {
                    if (part.length() == 0) continue;
                    cur.append("/").append(part);
                    chain.add(cur.toString());
                }
            }
        } else {
            chain.add("/");
            StringBuilder cur = new StringBuilder();
            for (String part : abs.split("/")) {
                if (part.length() == 0) continue;
                cur.append("/").append(part);
                chain.add(cur.toString());
            }
            if (chain.size() == 1) chain.set(0, abs);
        }
        return chain;
    }

    @Override protected void onPause() {
        if (hasPin()) appLocked = true;
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (hasPin() && appLocked) showLockDialog();
        if (!hasAccess()) {
            showPermissionState();
        } else if (wasBlocked || !loadedOnce) {
            wasBlocked = false;
            hidePermissionState();
            loadCurrent();
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_PERM && hasAccess()) {
            wasBlocked = false;
            hidePermissionState();
            loadCurrent();
        } else if (code == REQ_PERM) {
            showPermissionState();
        }
    }

    @Override public void onBackPressed() {
        if (selecting) { exitSelection(); return; }
        if (searchOpen) { closeSearch(); return; }
        if (stack.size() > 1) {
            stack.remove(stack.size() - 1);
            loadCurrent();
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------ setup

    private void bindViews() {
        listView = (ListView) findViewById(R.id.list);
        gridView = (GridView) findViewById(R.id.grid);
        pullRefresh = (PullRefreshLayout) findViewById(R.id.pullRefresh);
        if (pullRefresh != null) {
            pullRefresh.setOnRefreshListener(new PullRefreshLayout.OnRefreshListener() {
                @Override public void onRefresh() { loadCurrent(true); }
            });
        }
        titleView = (TextView) findViewById(R.id.title);
        subtitleView = (TextView) findViewById(R.id.subtitle);
        backBtn = (ImageButton) findViewById(R.id.backBtn);
        viewBtn = (ImageButton) findViewById(R.id.viewBtn);
        searchBar = findViewById(R.id.searchBar);
        emptyView = findViewById(R.id.emptyView);
        permView = findViewById(R.id.permView);
        pasteBar = findViewById(R.id.pasteBar);
        progressView = findViewById(R.id.progress);
        fab = findViewById(R.id.fab);
        searchInput = (EditText) findViewById(R.id.searchInput);
        emptyTitle = (TextView) findViewById(R.id.emptyTitle);
        pasteText = (TextView) findViewById(R.id.pasteText);
        selectionBar = findViewById(R.id.selectionBar);
        selCount = (TextView) findViewById(R.id.selCount);
        selActionsHolder = (LinearLayout) findViewById(R.id.selActions);

        tintIcon((ImageButton) findViewById(R.id.searchBtn));
        tintIcon((ImageButton) findViewById(R.id.sortBtn));
        tintIcon(backBtn);
        tintIcon((ImageButton) findViewById(R.id.moreBtn));
        tintIcon(viewBtn);
        ((ImageButton) findViewById(R.id.searchClose)).setColorFilter(Color.parseColor("#8B96A5"));
        ((ImageButton) findViewById(R.id.pasteCancel)).setColorFilter(Color.parseColor("#8B96A5"));
        ((ImageButton) findViewById(R.id.selClose)).setColorFilter(Color.parseColor("#8B96A5"));
        try {
            ((ProgressBar) progressView).setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}
        ImageView fabIcon = (ImageView) ((ViewGroup) fab).getChildAt(0);
        fabIcon.setColorFilter(Color.parseColor("#C9D2DD"));
        ImageView permIcon = (ImageView) ((ViewGroup) ((ViewGroup) permView).getChildAt(0)).getChildAt(0);
        permIcon.setColorFilter(Color.parseColor("#E8ECF1"));
    }

    private void tintIcon(ImageButton b) { b.setColorFilter(Color.parseColor("#E8ECF1")); }

    private void setupToolbar() {
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onBackPressed(); }
        });
        ((ImageButton) findViewById(R.id.searchBtn)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSearch(); }
        });
        ((ImageButton) findViewById(R.id.sortBtn)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSortSheet(); }
        });
        viewBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                gridMode = !gridMode;
                prefs.edit().putBoolean("grid", gridMode).apply();
                applyViewMode(true);
            }
        });
        ((ImageButton) findViewById(R.id.moreBtn)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMoreSheet(); }
        });
        fab.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showCreateSheet(); }
        });
        ((Button) findViewById(R.id.grantBtn)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { requestAllFilesAccess(); }
        });
        ((Button) findViewById(R.id.pasteBtn)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pasteHere(); }
        });
        ((ImageButton) findViewById(R.id.pasteCancel)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { clipPaths.clear(); updatePasteBar(); }
        });
        ((ImageButton) findViewById(R.id.selClose)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exitSelection(); }
        });
    }

    private void setupSearch() {
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                searchFilter = s.toString();
                // Debounce: every keystroke used to spawn a listing thread.
                handler.removeCallbacks(pendingLoad);
                handler.postDelayed(pendingLoad, 150);
            }
        });
        searchInput.setOnEditorActionListener(new android.widget.TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent e) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    hideKeyboard();
                    return true;
                }
                return false;
            }
        });
        ((ImageButton) findViewById(R.id.searchClose)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeSearch(); }
        });
    }

    private void applyViewMode(boolean reload) {
        viewBtn.setImageResource(gridMode ? R.drawable.ic_list : R.drawable.ic_grid);
        viewBtn.setColorFilter(Color.parseColor("#E8ECF1"));
        HashSet<String> savedSel = adapter != null ? adapter.getSelectedPaths() : null;
        adapter = new FileAdapter(this, gridMode, new FileAdapter.Listener() {
            @Override public void onOpen(FileItem item) {
                if (selecting) toggleSelect(item); else openItem(item);
            }
            @Override public void onActions(FileItem item) {
                if (selecting) rangeSelect(item); else enterSelection(item);
            }
            @Override public void onMenu(FileItem item) {
                if (selecting) toggleSelect(item); else showItemSheet(item);
            }
        }, handler);
        adapter.setItems(currentItems);
        if (savedSel != null && !savedSel.isEmpty()) adapter.setSelectedPaths(savedSel);
        if (gridMode) {
            listView.setVisibility(View.GONE);
            gridView.setVisibility(View.VISIBLE);
            gridView.setAdapter(adapter);
        } else {
            gridView.setVisibility(View.GONE);
            listView.setVisibility(View.VISIBLE);
            listView.setAdapter(adapter);
        }
        if (reload) loadCurrent();
    }

    // ------------------------------------------------------------------ permission

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void showPermissionState() {
        if (pullRefresh != null) pullRefresh.setRefreshing(false);
        wasBlocked = true;
        permView.setVisibility(View.VISIBLE);
        listView.setVisibility(View.GONE);
        gridView.setVisibility(View.GONE);
        emptyView.setVisibility(View.GONE);
        fab.setVisibility(View.GONE);
    }

    private void hidePermissionState() {
        permView.setVisibility(View.GONE);
        fab.setVisibility(View.VISIBLE);
    }

    private void requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
                return;
            } catch (Exception ignored) {}
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception e) {
                toast("Open Settings → Apps → NFiles → All files access");
            }
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
        }
    }

    // ------------------------------------------------------------------ navigation

    private String currentPath() { return stack.isEmpty() ? home.getAbsolutePath() : stack.get(stack.size() - 1); }

    private void loadCurrent() { loadCurrent(false); }

    private void loadCurrent(boolean fromRefresh) {
        if (!hasAccess()) { showPermissionState(); return; }
        final String path = currentPath();
        final File dir = new File(path);
        final int seq = ++loadSeq;
        final boolean hidden = showHidden;
        final int sort = sortMode;
        final boolean asc = sortAsc;
        final String filter = searchOpen ? searchFilter : "";
        if (pullRefresh != null) pullRefresh.setRefreshing(fromRefresh);
        progressView.setVisibility(fromRefresh ? View.GONE : View.VISIBLE);
        new Thread(new Runnable() {
            @Override public void run() {
                final List<FileItem> result = FileOps.list(dir, hidden, sort, asc, filter);
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (!alive() || seq != loadSeq) return;
                        progressView.setVisibility(View.GONE);
                        if (pullRefresh != null) pullRefresh.setRefreshing(false);
                        currentItems = result;
                        loadedOnce = true;
                        if (adapter != null) adapter.setItems(result);
                        updateChrome(path, result.size());
                        maybePromptPrivileged();
                    }
                });
            }
        }).start();
    }

    private void updateChrome(String path, int count) {
        File dir = new File(path);
        String name = dir.getName();
        if (path.equals(home.getAbsolutePath())) {
            titleView.setText("Internal storage");
            subtitleView.setText(storageSummary());
        } else if ("/".equals(path)) {
            titleView.setText("Storage");
            subtitleView.setText(path);
        } else {
            titleView.setText(name.length() == 0 ? path : name);
            subtitleView.setText(path);
        }
        backBtn.setVisibility(stack.size() > 1 ? View.VISIBLE : View.GONE);
        boolean empty = count == 0;
        emptyView.setVisibility(empty && permView.getVisibility() != View.VISIBLE ? View.VISIBLE : View.GONE);
        if (empty) {
            emptyTitle.setText(searchFilter.length() > 0 && searchOpen ? "No matches" : "Empty folder");
        }
        if (selecting) {
            if (adapter == null || adapter.selectedCount() == 0) exitSelection();
            else buildSelectionBar();
        }
        updatePasteBar();
    }

    private String storageSummary() {
        try {
            StatFs fs = new StatFs(home.getAbsolutePath());
            long total = fs.getTotalBytes();
            long free = fs.getAvailableBytes();
            return FileOps.formatSize(free) + " free of " + FileOps.formatSize(total);
        } catch (Exception e) {
            return home.getAbsolutePath();
        }
    }

    // ------------------------------------------------------------------ search

    private void openSearch() {
        searchOpen = true;
        searchBar.setVisibility(View.VISIBLE);
        searchInput.requestFocus();
        showKeyboard();
    }

    private void closeSearch() {
        closeSearchSilent();
        searchInput.setText("");
        searchFilter = "";
        loadCurrent();
    }

    private void closeSearchSilent() {
        searchOpen = false;
        searchFilter = "";
        if (searchInput != null && searchInput.getText().length() > 0) searchInput.setText("");
        if (searchBar != null) searchBar.setVisibility(View.GONE);
        hideKeyboard();
    }

    private void showKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && getCurrentFocus() != null)
            imm.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
    }

    // ------------------------------------------------------------------ open / share

    private void openItem(FileItem item) {
        if (item.dir) {
            stack.add(item.path);
            closeSearchSilent();
            loadCurrent();
        } else if (PrivExec.isRestrictedPath(item.path) && PrivExec.cachedAvailable()) {
            FileOpener.open(this, item);
        } else if (FileOps.isEditableText(item)) {
            startEditor(item);
        } else if (FileOpener.isPreviewable(item)) {
            startPreview(item);
        } else {
            openFile(item);
        }
    }

    private void startEditor(FileItem item) {
        LibraryStore.recordRecent(this, item.path);
        Intent i = new Intent(this, TextEditorActivity.class);
        i.putExtra("path", item.path);
        startActivity(i);
    }

    private void startPreview(FileItem item) {
        LibraryStore.recordRecent(this, item.path);
        Intent i = new Intent(this, PreviewActivity.class);
        i.putExtra("path", item.path);
        startActivity(i);
    }

    private Uri uriOf(FileItem item) { return AppFileProvider.uriFor(item.file()); }

    private void openFile(FileItem item) {
        LibraryStore.recordRecent(this, item.path);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uriOf(item), FileOps.mimeOf(item.ext));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (Exception e) {
            toast("No app can open ." + (item.ext.length() == 0 ? "this file" : item.ext));
        }
    }

    private void shareFile(FileItem item) {
        Intent i = new Intent(Intent.ACTION_SEND);
        String mime = FileOps.mimeOf(item.ext);
        i.setType("*/*".equals(mime) ? "application/octet-stream" : mime);
        i.putExtra(Intent.EXTRA_STREAM, uriOf(item));
        i.putExtra(Intent.EXTRA_TEXT, item.name);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(i, "Share"));
        } catch (Exception e) {
            toast("No app can share this file");
        }
    }

    // ------------------------------------------------------------------ item actions

    private void showItemSheet(final FileItem item) {
        final ArrayList<String> labels = new ArrayList<String>();
        final ArrayList<Integer> actions = new ArrayList<Integer>(); // codes below
        // 0 open 1 share 2 copy 3 cut 4 rename 5 details 6 delete 7 compress 8 extract 9 edit
        labels.add("Open"); actions.add(0);
        if (!item.dir && FileOps.isEditableText(item)) { labels.add("Edit"); actions.add(9); }
        if (!item.dir) { labels.add("Share"); actions.add(1); }
        labels.add("Compress to ZIP"); actions.add(7);
        labels.add("Compress (password)…"); actions.add(15);
        labels.add("Compress to 7Z"); actions.add(17);
        labels.add("Compress to tar.gz"); actions.add(18);
        labels.add("Compress 7Z (password)…"); actions.add(19);
        if (!item.dir && isArchiveExt(item.ext)) { labels.add("Extract here"); actions.add(8); }
        labels.add("Copy path"); actions.add(10);
        if (!item.dir) { labels.add("Open with…"); actions.add(11); }
        labels.add("Home shortcut"); actions.add(12);
        labels.add(LibraryStore.isFavorite(this, item.path) ? "Remove from favorites" : "Add to favorites");
        actions.add(13);
        labels.add("Copy"); actions.add(2);
        labels.add("Cut / Move"); actions.add(3);
        labels.add("Rename"); actions.add(4);
        labels.add("Details"); actions.add(5);
        labels.add("Permissions"); actions.add(14);
        labels.add("Delete"); actions.add(6);
        boolean[] danger = new boolean[labels.size()];
        danger[labels.size() - 1] = true;

        showSheet(item.name, item.dir ? "Folder" : (item.ext.length() > 0 ? item.ext.toUpperCase(java.util.Locale.US) + " file" : "File"),
                labels.toArray(new String[labels.size()]), -1, danger,
                new SheetListener() {
                    @Override public void onPick(int idx) {
                        int a = actions.get(idx);
                        switch (a) {
                            case 0: openItem(item); break;
                            case 1: shareFile(item); break;
                            case 2: clipPaths.clear(); clipPaths.add(item.path); clipCut = false; updatePasteBar(); toast("Copied — navigate and tap Paste"); break;
                            case 3: clipPaths.clear(); clipPaths.add(item.path); clipCut = true; updatePasteBar(); toast("Cut — navigate and tap Paste"); break;
                            case 4: showRenameDialog(item); break;
                            case 5: showDetails(item); break;
                            case 6: showDeleteConfirm(item); break;
                            case 7: compressItem(item); break;
                            case 8: extractItem(item); break;
                            case 9: startEditor(item); break;
                            case 15: compressWithPassword(item); break;
                            case 17: compressArchiveNew(item, 0); break;
                            case 18: compressArchiveNew(item, 1); break;
                            case 19: compressArchiveNew(item, 2); break;
                            case 10: copyPathItem(item); break;
                            case 11: FileOpener.openWith(MainActivity.this, item); break;
                            case 12: addHomeShortcut(item); break;
                            case 13:
                                boolean fav = LibraryStore.toggleFavorite(MainActivity.this, item.path);
                                FavoritesWidgetProvider.updateAll(MainActivity.this);
                                toast(fav ? "Added to favorites" : "Removed from favorites");
                                break;
                            case 14: showPermissionsDialog(item); break;
                        }
                    }
                });
    }

    private void copyPathItem(FileItem item) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", item.path));
        toast("Path copied");
    }

    private void addHomeShortcut(FileItem item) {
        if (Build.VERSION.SDK_INT < 26) {
            toast("Home shortcuts need Android 8+");
            return;
        }
        try {
            ShortcutManager sm = (ShortcutManager) getSystemService(Context.SHORTCUT_SERVICE);
            if (sm == null || !sm.isRequestPinShortcutSupported()) {
                toast("Home shortcuts not supported by this launcher");
                return;
            }
            Intent act = new Intent(this, MainActivity.class);
            act.setAction(Intent.ACTION_VIEW);
            act.putExtra("open_path", item.path);
            ShortcutInfo info = new ShortcutInfo.Builder(this, "path_" + item.path.hashCode())
                    .setShortLabel(item.name)
                    .setLongLabel(item.name)
                    .setIcon(Icon.createWithResource(this, R.drawable.ic_launcher))
                    .setIntent(act)
                    .build();
            boolean ok = sm.requestPinShortcut(info, null);
            toast(ok ? "Shortcut requested" : "Could not add shortcut");
        } catch (Exception e) {
            toast("Could not add shortcut");
        }
    }

    private void showPermissionsDialog(final FileItem item) {
        int modeBits;
        try {
            modeBits = android.system.Os.stat(item.path).st_mode;
        } catch (Exception e) {
            toast("Could not read permissions");
            return;
        }
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.addView(sheetTitle("Permissions", item.path));
        final String[] names = {"Owner read", "Owner write", "Owner execute",
                "Group read", "Group write", "Group execute",
                "Other read", "Other write", "Other execute"};
        final int[] bits = {0400, 0200, 0100, 0040, 0020, 0010, 0004, 0002, 0001};
        final int[] curMode = {modeBits};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            TextView label = new TextView(this);
            label.setText(names[i]);
            label.setTextSize(14);
            label.setTextColor(Color.parseColor("#E8ECF1"));
            label.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(label);
            final TextView state = new TextView(this);
            state.setTextSize(13);
            state.setTypeface(state.getTypeface(), android.graphics.Typeface.BOLD);
            state.setPadding(dp(14), dp(7), dp(14), dp(7));
            row.addView(state);
            final Runnable refresh = new Runnable() {
                @Override public void run() {
                    boolean on = (curMode[0] & bits[idx]) != 0;
                    state.setText(on ? "On" : "Off");
                    state.setTextColor(Color.parseColor(on ? "#0A0A0A" : "#8B96A5"));
                    state.setBackground(roundRect(on ? 0xFFE8ECF1 : 0xFF242424,
                            on ? 0xFFE8ECF1 : 0xFF3D3D3D, 10));
                }
            };
            refresh.run();
            state.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    int newMode = (curMode[0] & bits[idx]) != 0
                            ? (curMode[0] & ~bits[idx]) : (curMode[0] | bits[idx]);
                    try {
                        android.system.Os.chmod(item.path, newMode);
                        curMode[0] = newMode;
                        refresh.run();
                    } catch (Exception e) {
                        toast("Permission change failed");
                    }
                }
            });
            card.addView(row);
        }
        TextView close = dialogButton("Close", false);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        LinearLayout foot = buttonRow();
        foot.addView(close);
        card.addView(foot);
        showCardDialog(d, card, true);
    }

    private void compressItem(final FileItem item) {
        File parent = item.file().getParentFile();
        if (parent == null) { toast("Cannot compress this item"); return; }
        final File dest = FileOps.uniqueDest(parent, item.name + ".zip");
        final Prog prog = showProg("Compressing…", true);
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                final int[] lastPct = {-1};
                try {
                    FileOps.zipTo(item.file(), dest, new FileOps.ProgressCb() {
                        @Override public boolean onProgress(long done, long total) {
                            int pct = total > 0 ? (int) (done * 100 / total) : 100;
                            if (pct != lastPct[0]) {
                                lastPct[0] = pct;
                                progSet(prog, "Compressing… " + pct + "%");
                            }
                            return !prog.cancelled;
                        }
                    });
                    ok = dest.isFile() && dest.length() > 0;
                } catch (Exception e) {
                    ok = false;
                }
                if (!ok) dest.delete();
                final boolean success = ok;
                final boolean cancelled = prog.cancelled;
                handler.post(new Runnable() {
                    @Override public void run() {
                        prog.dialog.dismiss();
                        toast(cancelled ? "Cancelled"
                                : success ? "Compressed to " + dest.getName() : "Compression failed");
                        loadCurrent();
                    }
                });
            }
        }).start();
    }

    private static boolean isArchiveExt(String ext) {
        return "zip".equals(ext) || "7z".equals(ext) || "rar".equals(ext)
                || "tar".equals(ext) || "tgz".equals(ext) || "gz".equals(ext)
                || "bz2".equals(ext) || "xz".equals(ext);
    }

    private void compressWithPassword(final FileItem item) {
        File parent = item.file().getParentFile();
        if (parent == null) { toast("Cannot compress this item"); return; }
        showPasswordDialog("Password for ZIP", "Create", new InputListener() {
            @Override public void onInput(String pw) {
                if (pw.length() == 0) { toast("Password is empty"); return; }
                File p = item.file().getParentFile();
                final File dest = FileOps.uniqueDest(p, item.name + ".zip");
                final Prog prog = showProg("Compressing…", false);
                final String password = pw;
                new Thread(new Runnable() {
                    @Override public void run() {
                        boolean added = false;
                        ZipFile zf = null;
                        try {
                            zf = new ZipFile(dest);
                            ZipParameters params = new ZipParameters();
                            params.setEncryptFiles(true);
                            params.setEncryptionMethod(EncryptionMethod.AES);
                            params.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
                            zf.setPassword(password.toCharArray());
                            if (item.dir) zf.addFolder(item.file(), params);
                            else zf.addFile(item.file(), params);
                            added = true;
                        } catch (Exception e) {
                            added = false;
                        } finally {
                            // zip4j writes the central directory on close():
                            // never closing it could leave a corrupt archive
                            // (and leaked the file descriptor until GC).
                            if (zf != null) { try { zf.close(); } catch (Exception ignored) {} }
                        }
                        boolean ok = added && dest.isFile() && dest.length() > 0;
                        if (!ok) dest.delete();
                        final boolean success = ok;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                prog.dialog.dismiss();
                                toast(success ? "Encrypted ZIP created: " + dest.getName() : "Compression failed");
                                loadCurrent();
                            }
                        });
                    }
                }).start();
            }
        });
    }

    private String archiveKey(File f) {
        try { return f.getCanonicalPath(); } catch (Exception e) { return f.getAbsolutePath(); }
    }

    /** kind 0 = 7Z plain, 1 = tar.gz, 2 = 7Z with password */
    private void compressArchiveNew(final FileItem item, final int kind) {
        File parent = item.file().getParentFile();
        if (parent == null) { toast("Cannot compress this item"); return; }
        if (kind == 2) {
            showPasswordDialog("Password for 7Z", "Create", new InputListener() {
                @Override public void onInput(String pw) {
                    if (pw.length() == 0) { toast("Password is empty"); return; }
                    startCompressArchive(item, kind, pw);
                }
            });
        } else {
            startCompressArchive(item, kind, null);
        }
    }

    private void startCompressArchive(final FileItem item, final int kind, final String pw) {
        File parent = item.file().getParentFile();
        final File dest = FileOps.uniqueDest(parent, item.name + (kind == 1 ? ".tar.gz" : ".7z"));
        final Prog prog = showProg("Compressing…", false);
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    if (kind == 1) FileOps.createTarGz(item.file(), dest);
                    else FileOps.create7z(item.file(), dest, pw);
                    ok = dest.isFile() && dest.length() > 0;
                } catch (Exception e) {
                    ok = false;
                }
                if (!ok) dest.delete();
                final boolean success = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        prog.dialog.dismiss();
                        toast(success ? "Created " + dest.getName() : "Compression failed");
                        loadCurrent();
                    }
                });
            }
        }).start();
    }

    private void extract7zWithPassword(final FileItem item, final File destDir, String pw) {
        final Prog prog = showProg("Extracting…", false);
        final String password = pw;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    FileOps.unzipArchive(item.file(), destDir, password);
                    ok = true;
                } catch (Exception e) {
                    ok = false;
                }
                if (!ok) FileOps.deleteRecursive(destDir);
                final boolean success = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        prog.dialog.dismiss();
                        if (success && password != null) {
                            archivePasswords.put(archiveKey(item.file()), password);
                        }
                        toast(success ? "Extracted to " + destDir.getName()
                                : "Extraction failed (wrong password?)");
                        loadCurrent();
                    }
                });
            }
        }).start();
    }

    private void extractZip4j(final FileItem item, final File destDir, String pw) {
        final Prog prog = showProg("Extracting…", false);
        final String password = pw;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                ZipFile zf = null;
                try {
                    zf = new ZipFile(item.file());
                    if (password != null) zf.setPassword(password.toCharArray());
                    destDir.mkdirs();
                    // Zip-slip pre-check: don't rely on zip4j's own handling
                    // of "../" entry names.
                    String destCanon = destDir.getCanonicalPath();
                    for (net.lingala.zip4j.model.FileHeader fh : zf.getFileHeaders()) {
                        String entryName = fh.getFileName().replace('\\', '/');
                        String outCanon = new File(destDir, entryName).getCanonicalPath();
                        if (!outCanon.equals(destCanon) && !outCanon.startsWith(destCanon + File.separator)) {
                            throw new java.io.IOException("Bad zip entry: " + entryName);
                        }
                    }
                    zf.extractAll(destDir.getAbsolutePath());
                    ok = true;
                } catch (Exception e) {
                    ok = false;
                } finally {
                    if (zf != null) { try { zf.close(); } catch (Exception ignored) {} }
                }
                if (!ok) FileOps.deleteRecursive(destDir);
                final boolean success = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        prog.dialog.dismiss();
                        if (success && password != null) archivePasswords.put(archiveKey(item.file()), password);
                        toast(success ? "Extracted to " + destDir.getName()
                                : "Extraction failed (wrong password?)");
                        loadCurrent();
                    }
                });
            }
        }).start();
    }

    private void extractItem(final FileItem item) {
        File parent = item.file().getParentFile();
        if (parent == null) { toast("Cannot extract here"); return; }
        String base = item.name;
        String lower = base.toLowerCase(java.util.Locale.US);
        if (lower.endsWith(".tar.gz")) base = base.substring(0, base.length() - 7);
        else if (lower.endsWith(".tar.bz2")) base = base.substring(0, base.length() - 8);
        else if (lower.endsWith(".tar.xz")) base = base.substring(0, base.length() - 7);
        else {
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
        }
        if (base.length() == 0) base = "extracted";
        final File destDir = FileOps.uniqueDest(parent, base);

        if ("zip".equals(item.ext)) {
            // encrypted zip? ask for password first (detection reads the header)
            final Prog prog = showProg("Extracting…", false);
            new Thread(new Runnable() {
                @Override public void run() {
                    boolean encrypted = false;
                    ZipFile probe = null;
                    try {
                        probe = new ZipFile(item.file());
                        encrypted = probe.isEncrypted();
                    } catch (Exception ignored) {
                    } finally {
                        if (probe != null) { try { probe.close(); } catch (Exception ignored) {} }
                    }
                    final boolean isEnc = encrypted;
                    handler.post(new Runnable() {
                        @Override public void run() {
                            if (!alive()) return;
                            prog.dialog.dismiss();
                            if (isEnc) {
                                String saved = archivePasswords.get(archiveKey(item.file()));
                                if (saved != null) {
                                    extractZip4j(item, destDir, saved);
                                } else {
                                    showPasswordDialog("ZIP password", "Extract", new InputListener() {
                                        @Override public void onInput(String pw) {
                                            extractZip4j(item, destDir, pw);
                                        }
                                    });
                                }
                            } else {
                                extractZip4j(item, destDir, null);
                            }
                        }
                    });
                }
            }).start();
            return;
        }

        final Dialog prog2 = showProgress("Extracting…");
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok;
                try {
                    FileOps.unzipArchive(item.file(), destDir);
                    ok = true;
                } catch (Exception e) {
                    ok = false;
                }
                if (!ok) FileOps.deleteRecursive(destDir);
                final boolean success = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (!alive()) return;
                        prog2.dismiss();
                        if (success) {
                            toast("Extracted to " + destDir.getName());
                            loadCurrent();
                        } else if ("7z".equals(item.ext)) {
                            String saved = archivePasswords.get(archiveKey(item.file()));
                            if (saved != null) {
                                extract7zWithPassword(item, destDir, saved);
                            } else {
                                showPasswordDialog("7Z password", "Extract", new InputListener() {
                                    @Override public void onInput(final String pw) {
                                        extract7zWithPassword(item, destDir, pw);
                                    }
                                });
                            }
                        } else {
                            toast("Extraction failed");
                            loadCurrent();
                        }
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ selection

    private void enterSelection(FileItem item) {
        if (adapter == null) return;
        selecting = true;
        anchorPath = item.path;
        closeSearchSilent();
        adapter.selectOnly(item);
        selectionBar.setVisibility(View.VISIBLE);
        buildSelectionBar();
        updatePasteBar();
    }

    private void exitSelection() {
        selecting = false;
        if (adapter != null) adapter.clearSelection();
        if (selectionBar != null) selectionBar.setVisibility(View.GONE);
        updatePasteBar();
    }

    /** Long-press while selecting: select everything between the anchor
     *  (first long-pressed item) and this item in the current list. */
    private void rangeSelect(FileItem item) {
        if (adapter == null) return;
        int anchorIdx = -1, targetIdx = -1;
        for (int i = 0; i < currentItems.size(); i++) {
            if (currentItems.get(i).path.equals(anchorPath)) anchorIdx = i;
            if (currentItems.get(i).path.equals(item.path)) targetIdx = i;
        }
        if (anchorIdx < 0 || targetIdx < 0) { toggleSelect(item); return; }
        int lo = Math.min(anchorIdx, targetIdx);
        int hi = Math.max(anchorIdx, targetIdx);
        adapter.selectAll(new ArrayList<FileItem>(currentItems.subList(lo, hi + 1)));
        buildSelectionBar();
    }

    private void toggleSelect(FileItem item) {
        if (adapter == null) return;
        adapter.toggle(item);
        if (adapter.selectedCount() == 0) exitSelection();
        else buildSelectionBar();
    }

    private ArrayList<FileItem> selectedItems() {
        ArrayList<FileItem> out = new ArrayList<FileItem>();
        if (adapter == null) return out;
        for (FileItem it : currentItems) if (adapter.isSelected(it)) out.add(it);
        return out;
    }

    private TextView selButton(String label, boolean danger, final Runnable action) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextSize(13);
        b.setTypeface(b.getTypeface(), android.graphics.Typeface.BOLD);
        b.setTextColor(Color.parseColor(danger ? "#FF6B5E" : "#C9D2DD"));
        b.setBackground(roundRect(danger ? 0xFF331B1B : 0xFF242424, danger ? 0xFF5A2A24 : 0xFF3D3D3D, 10));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        b.setLayoutParams(lp);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (action != null) action.run(); }
        });
        return b;
    }

    private void buildSelectionBar() {
        if (!selecting || adapter == null) return;
        final ArrayList<FileItem> sel = selectedItems();
        selCount.setText(adapter.selectedCount() + " selected");
        selActionsHolder.removeAllViews();
        boolean hasDir = false;
        for (FileItem it : sel) if (it.dir) hasDir = true;

        if (adapter.selectedCount() < currentItems.size()) {
            selActionsHolder.addView(selButton("Select all", false, new Runnable() {
                @Override public void run() { adapter.selectAll(currentItems); buildSelectionBar(); }
            }));
        }
        if (!sel.isEmpty() && !hasDir) {
            selActionsHolder.addView(selButton("Share", false, new Runnable() {
                @Override public void run() { shareSelected(sel); }
            }));
        }
        if (!sel.isEmpty()) {
            selActionsHolder.addView(selButton("Compress", false, new Runnable() {
                @Override public void run() { compressSelected(sel); }
            }));
            selActionsHolder.addView(selButton("Copy", false, new Runnable() {
                @Override public void run() { setClipboard(sel, false); }
            }));
            selActionsHolder.addView(selButton("Cut", false, new Runnable() {
                @Override public void run() { setClipboard(sel, true); }
            }));
            if (sel.size() > 1) {
                selActionsHolder.addView(selButton("Rename", false, new Runnable() {
                    @Override public void run() { showBatchRename(sel); }
                }));
            }
            if (sel.size() == 1) {
                final FileItem one = sel.get(0);
                selActionsHolder.addView(selButton("Open", false, new Runnable() {
                    @Override public void run() { exitSelection(); openItem(one); }
                }));
                selActionsHolder.addView(selButton("Rename", false, new Runnable() {
                    @Override public void run() { exitSelection(); showRenameDialog(one); }
                }));
                selActionsHolder.addView(selButton("Details", false, new Runnable() {
                    @Override public void run() { exitSelection(); showDetails(one); }
                }));
            }
            selActionsHolder.addView(selButton("Delete", true, new Runnable() {
                @Override public void run() { deleteSelected(sel); }
            }));
        }
    }

    private void setClipboard(List<FileItem> sel, boolean cut) {
        clipPaths.clear();
        for (FileItem it : sel) clipPaths.add(it.path);
        clipCut = cut;
        exitSelection();
        toast(clipPaths.size() + (clipPaths.size() == 1 ? " item" : " items")
                + (cut ? " cut" : " copied") + " — navigate and tap Paste");
    }

    private void shareSelected(List<FileItem> sel) {
        ArrayList<Uri> uris = new ArrayList<Uri>();
        String type = null;
        boolean mixed = false;
        for (FileItem it : sel) {
            uris.add(uriOf(it));
            String m = FileOps.mimeOf(it.ext);
            if (type == null) type = m;
            else if (!type.equals(m)) mixed = true;
        }
        Intent i = new Intent(Intent.ACTION_SEND_MULTIPLE);
        i.setType(mixed || type == null ? "*/*" : type);
        i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(i, "Share"));
        } catch (Exception e) {
            toast("No app can share these files");
        }
    }

    private void compressSelected(final List<FileItem> sel) {
        final Prog prog = showProg("Compressing…", true);
        new Thread(new Runnable() {
            @Override public void run() {
                // Measure each item once (the old code walked every tree
                // twice — and spawned `du` twice per restricted item).
                final long[] sizes = new long[sel.size()];
                long totalAll = 0;
                for (int i = 0; i < sel.size(); i++) {
                    sizes[i] = FileOps.dirSize(sel.get(i).file());
                    totalAll += sizes[i];
                }
                long base = 0;
                int okCount = 0;
                boolean cancelled = false;
                for (int idx = 0; idx < sel.size(); idx++) {
                    FileItem it = sel.get(idx);
                    if (prog.cancelled) { cancelled = true; break; }
                    File parent = it.file().getParentFile();
                    long itemSize = sizes[idx];
                    if (parent == null) { base += itemSize; continue; }
                    final File dest = FileOps.uniqueDest(parent, it.name + ".zip");
                    final long baseAt = base;
                    final long totalOne = itemSize;
                    final long totalAllF = totalAll;
                    final int[] lastPct = {-1};
                    try {
                        FileOps.zipTo(it.file(), dest, new FileOps.ProgressCb() {
                            @Override public boolean onProgress(long done, long total) {
                                long overall = baseAt + Math.min(done, totalOne);
                                int pct = totalAllF > 0 ? (int) (overall * 100 / totalAllF) : 100;
                                if (pct != lastPct[0]) {
                                    lastPct[0] = pct;
                                    progSet(prog, "Compressing… " + pct + "%");
                                }
                                return !prog.cancelled;
                            }
                        });
                        if (dest.isFile() && dest.length() > 0) okCount++;
                        else dest.delete();
                    } catch (Exception e) {
                        dest.delete();
                        if (prog.cancelled) cancelled = true;
                    }
                    base += itemSize;
                    if (cancelled) break;
                }
                final int done = okCount;
                final boolean wasCancelled = cancelled;
                handler.post(new Runnable() {
                    @Override public void run() {
                        prog.dialog.dismiss();
                        exitSelection();
                        toast(wasCancelled ? "Cancelled"
                                : done == 0 ? "Compression failed"
                                : "Compressed " + done + (done == 1 ? " item" : " items"));
                        loadCurrent();
                    }
                });
            }
        }).start();
    }

    /**
     * Drop deleted entries from the in-memory listing instead of a full
     * reload: loadCurrent() re-stats every sibling (FileItem calls
     * listFiles() on each folder just to count children), which on a
     * large folder through FUSE took longer than the delete itself.
     */
    private void removeFromListing(java.util.Collection<FileItem> gone) {
        if (adapter == null) { loadCurrent(); return; }
        currentItems = new ArrayList<FileItem>(currentItems);
        currentItems.removeAll(gone);
        adapter.setItems(currentItems);
        updateChrome(currentPath(), currentItems.size());
    }

    private void deleteSelected(final List<FileItem> sel) {
        String msg = sel.size() + (sel.size() == 1 ? " item" : " items")
                + " will be permanently deleted. This cannot be undone.";
        showConfirm("Delete permanently", msg, "Delete", true, new Runnable() {
            @Override public void run() {
                final Prog prog = showProg("Deleting…", false);
                new Thread(new Runnable() {
                    @Override public void run() {
                        boolean ok = true;
                        final ArrayList<FileItem> deleted = new ArrayList<FileItem>();
                        for (int i = 0; i < sel.size(); i++) {
                            if (FileOps.initiateDelete(sel.get(i).file())) deleted.add(sel.get(i));
                            else ok = false;
                            final int cur = i + 1;
                            progSet(prog, "Deleting… " + cur + "/" + sel.size());
                        }
                        final boolean success = ok;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                prog.dialog.dismiss();
                                exitSelection();
                                toast(success ? "Deleted" : "Some items could not be deleted");
                                removeFromListing(deleted);
                            }
                        });
                    }
                }).start();
            }
        });
    }

    private void updatePasteBar() {
        boolean pasteShown = !selecting && !clipPaths.isEmpty();
        pasteBar.setVisibility(pasteShown ? View.VISIBLE : View.GONE);
        if (pasteShown) {
            String label = clipPaths.size() == 1
                    ? new File(clipPaths.get(0)).getName()
                    : clipPaths.size() + " items";
            pasteText.setText((clipCut ? "Move: " : "Copy: ") + label);
        }
        // FAB sits centered above the pills: hidden while selecting,
        // raised clear of the paste pill when that is shown.
        if (fab != null) {
            if (selecting) {
                fab.setVisibility(View.GONE);
            } else if (permView != null && permView.getVisibility() != View.VISIBLE) {
                fab.setVisibility(View.VISIBLE);
            }
            try {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) fab.getLayoutParams();
                if (lp != null) {
                    lp.bottomMargin = dp(pasteShown ? 88 : 72);
                    fab.setLayoutParams(lp);
                }
            } catch (Exception ignored) {}
        }
    }

    private static boolean samePath(File a, File b) {
        try {
            return a.getCanonicalPath().equals(b.getCanonicalPath());
        } catch (Exception e) {
            return a.getAbsolutePath().equals(b.getAbsolutePath());
        }
    }

    // paste strategies: 0 keep both (rename), 1 replace, 2 skip conflicts
    private void pasteHere() {
        if (clipPaths.isEmpty()) return;
        final ArrayList<String> sources = new ArrayList<String>(clipPaths);
        final File destDir = new File(currentPath());
        ArrayList<String> conflicts = new ArrayList<String>();
        for (String p : sources) {
            File src = new File(p);
            File dest = new File(destDir, src.getName());
            if (dest.exists() && !samePath(dest, src)) conflicts.add(src.getName());
        }
        if (conflicts.isEmpty()) {
            startPaste(0, sources, destDir);
        } else {
            showConflictDialog(conflicts, sources, destDir);
        }
    }

    private void showConflictDialog(ArrayList<String> names, final ArrayList<String> sources, final File destDir) {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.addView(sheetTitle("Files already exist", null));
        StringBuilder sb = new StringBuilder();
        int show = Math.min(3, names.size());
        for (int i = 0; i < show; i++) {
            if (i > 0) sb.append(", ");
            sb.append(names.get(i));
        }
        if (names.size() > show) sb.append(" and ").append(names.size() - show).append(" more");
        TextView msg = new TextView(this);
        msg.setText(sb.toString() + " already exist here.");
        msg.setTextSize(14);
        msg.setTextColor(Color.parseColor("#AEB9C6"));
        msg.setPadding(0, dp(4), 0, 0);
        card.addView(msg);

        TextView skip = dialogButton("Skip", false);
        TextView replace = dialogButton("Replace", true);
        replace.setBackground(roundRect(0xFFFF6B5E, 0xFFFF6B5E, 11));
        replace.setTextColor(Color.WHITE);
        TextView keep = dialogButton("Keep both", true);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.leftMargin = dp(10);
        replace.setLayoutParams(lp1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.leftMargin = dp(10);
        keep.setLayoutParams(lp2);
        LinearLayout foot = buttonRow();
        foot.addView(skip);
        foot.addView(replace);
        foot.addView(keep);
        card.addView(foot);

        skip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); startPaste(2, sources, destDir); }
        });
        replace.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); startPaste(1, sources, destDir); }
        });
        keep.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); startPaste(0, sources, destDir); }
        });
        showCardDialog(d, card, true);
    }

    private void startPaste(final int strategy, final ArrayList<String> sources, final File destDir) {
        final boolean cut = clipCut; // captured: bg thread must not re-read the field
        final Prog prog = showProg(cut ? "Moving…" : "Copying…", true);
        new Thread(new Runnable() {
            @Override public void run() {
                long totalAll = 0;
                for (String p : sources) totalAll += FileOps.dirSize(new File(p));
                final long totalAllF = totalAll;
                long base = 0;
                boolean ok = true;
                boolean cancelled = false;
                final String verb = cut ? "Moving" : "Copying";
                for (String p : sources) {
                    if (prog.cancelled) { cancelled = true; break; }
                    File src = new File(p);
                    long itemSize = FileOps.dirSize(src);
                    if (!src.exists()) { ok = false; base += itemSize; continue; }
                    if (src.isDirectory() && destDir.getAbsolutePath().startsWith(src.getAbsolutePath() + "/")) {
                        ok = false; base += itemSize; continue;
                    }
                    if (cut && src.getParent() != null && src.getParent().equals(destDir.getAbsolutePath())) {
                        base += itemSize; continue; // already here
                    }
                    File dest;
                    if (strategy == 1) {
                        dest = new File(destDir, src.getName());
                        if (dest.exists() && !samePath(dest, src)) {
                            if (!FileOps.deleteRecursive(dest)) { ok = false; base += itemSize; continue; }
                        }
                    } else if (strategy == 2) {
                        dest = new File(destDir, src.getName());
                        if (dest.exists() && !samePath(dest, src)) { base += itemSize; continue; }
                    } else {
                        dest = FileOps.uniqueDest(destDir, src.getName());
                    }
                    final long baseAt = base;
                    final long totalOne = itemSize;
                    final int[] lastPct = {-1};
                    boolean one = false;
                    try {
                        FileOps.ProgressCb cb = new FileOps.ProgressCb() {
                            @Override public boolean onProgress(long done, long total) {
                                long overall = baseAt + Math.min(done, totalOne);
                                int pct = totalAllF > 0 ? (int) (overall * 100 / totalAllF) : 100;
                                if (pct != lastPct[0]) {
                                    lastPct[0] = pct;
                                    progSet(prog, verb + "… " + pct + "%");
                                }
                                return !prog.cancelled;
                            }
                        };
                        one = cut ? FileOps.moveRecursive(src, dest, cb)
                                : FileOps.copyRecursive(src, dest, cb);
                    } catch (Exception e) {
                        one = false;
                        if (prog.cancelled) cancelled = true;
                    }
                    if (!one) {
                        ok = false;
                        if (dest.exists() && !samePath(dest, src)) FileOps.deleteRecursive(dest);
                    }
                    base += itemSize;
                    if (cancelled) break;
                }
                final boolean success = ok;
                final boolean wasCancelled = cancelled;
                handler.post(new Runnable() {
                    @Override public void run() {
                        prog.dialog.dismiss();
                        if (wasCancelled) {
                            toast("Cancelled");
                        } else {
                            if (success && cut) clipPaths.clear();
                            toast(success ? "Done" : "Paste failed (some items)");
                        }
                        loadCurrent();
                    }
                });
            }
        }).start();
    }

    private void showRenameDialog(final FileItem item) {
        showInputDialog("Rename", "New name", item.name, "Rename", new InputListener() {
            @Override public void onInput(String value) {
                String name = value.trim();
                if (name.length() == 0 || name.contains("/") || name.contains("\\")) { toast("Invalid name"); return; }
                File dest = new File(item.file().getParentFile(), name);
                if (dest.exists()) { toast("That name already exists"); return; }
                final String newName = name;
                // Background: a restricted-path rename shells out to su/Shizuku
                // and must never block the UI thread.
                new Thread(new Runnable() {
                    @Override public void run() {
                        final boolean ok = FileOps.renameFile(item.file(), newName);
                        handler.post(new Runnable() {
                            @Override public void run() {
                                if (!alive()) return;
                                toast(ok ? "Renamed" : "Rename failed");
                                if (ok) loadCurrent();
                            }
                        });
                    }
                }).start();
            }
        });
    }

    private String applyBatchPattern(String pattern, int number, FileItem item) {
        String result;
        int hashStart = pattern.indexOf('#');
        if (hashStart >= 0) {
            int hashEnd = hashStart;
            while (hashEnd < pattern.length() && pattern.charAt(hashEnd) == '#') hashEnd++;
            int width = hashEnd - hashStart;
            String num = String.valueOf(number);
            while (num.length() < width) num = "0" + num;
            result = pattern.substring(0, hashStart) + num + pattern.substring(hashEnd);
        } else {
            result = pattern + " " + number;
        }
        result = result.trim();
        if (!result.contains(".") && !item.dir && item.ext.length() > 0) {
            result = result + "." + item.ext;
        }
        return result;
    }

    private void showBatchRename(final List<FileItem> sel) {
        showInputDialog("Rename items", "Pattern — # = number, e.g. photo_##", "item_#", "Rename", new InputListener() {
            @Override public void onInput(String value) {
                String pattern = value.trim();
                if (pattern.length() == 0 || pattern.contains("/") || pattern.contains("\\")) {
                    toast("Invalid pattern");
                    return;
                }
                HashSet<String> seen = new HashSet<String>();
                ArrayList<String> newNames = new ArrayList<String>();
                for (int i = 0; i < sel.size(); i++) {
                    String nn = applyBatchPattern(pattern, i + 1, sel.get(i));
                    if (nn.length() == 0 || nn.contains("/") || nn.contains("\\")) {
                        toast("Invalid name: " + nn);
                        return;
                    }
                    if (!seen.add(nn)) { toast("Duplicate name: " + nn); return; }
                    File dest = new File(sel.get(i).file().getParentFile(), nn);
                    if (dest.exists() && !samePath(dest, sel.get(i).file())) {
                        toast("Already exists: " + nn);
                        return;
                    }
                    newNames.add(nn);
                }
                final ArrayList<String> namesCopy = newNames;
                new Thread(new Runnable() {
                    @Override public void run() {
                        int ok = 0;
                        for (int i = 0; i < sel.size(); i++) {
                            if (FileOps.renameFile(sel.get(i).file(), namesCopy.get(i))) ok++;
                        }
                        final int done = ok;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                if (!alive()) return;
                                exitSelection();
                                toast("Renamed " + done + " of " + sel.size());
                                loadCurrent();
                            }
                        });
                    }
                }).start();
            }
        });
    }

    private void showDeleteConfirm(final FileItem item) {
        showConfirm("Delete permanently",
                "\"" + item.name + "\" will be permanently deleted." + (item.dir ? " Everything inside will be removed." : "") + " This cannot be undone.",
                "Delete", true, new Runnable() {
                    @Override public void run() {
                        final Prog prog = showProg("Deleting…", false);
                        new Thread(new Runnable() {
                            @Override public void run() {
                                final boolean ok = FileOps.initiateDelete(item.file());
                                handler.post(new Runnable() {
                                    @Override public void run() {
                                        prog.dialog.dismiss();
                                        toast(ok ? "Deleted" : "Could not delete");
                                        if (ok) {
                                            removeFromListing(java.util.Collections.singletonList(item));
                                        } else {
                                            loadCurrent();
                                        }
                                    }
                                });
                            }
                        }).start();
                    }
                });
    }

    private void showDetails(final FileItem item) {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.addView(sheetTitle("Details", item.path));
        final TextView sizeView = detailRow(card, "Size", item.dir ? "Calculating…" : (item.size > 0 ? FileOps.formatSize(item.size) : "0 B"));
        if (item.dir) {
            final TextView countView = detailRow(card, "Contents", "…");
            new Thread(new Runnable() {
                @Override public void run() {
                    final long sz = FileOps.dirSize(item.file());
                    final int cnt = FileOps.dirCount(item.file());
                    handler.post(new Runnable() {
                        @Override public void run() {
                            sizeView.setText(FileOps.formatSize(sz));
                            countView.setText(cnt + (cnt == 1 ? " item" : " items"));
                        }
                    });
                }
            }).start();
        }
        detailRow(card, "Type", item.dir ? "Folder" : FileOps.mimeOf(item.ext));
        detailRow(card, "Modified", FileOps.formatDate(item.modified));
        TextView close = dialogButton("Close", false);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        LinearLayout foot = buttonRow();
        foot.addView(close);
        card.addView(foot);
        showCardDialog(d, card, false);
    }

    // ------------------------------------------------------------------ create / more / sort

    private void showCreateSheet() {
        showSheet("Create new", null, new String[]{"New folder", "New file"}, -1, null,
                new SheetListener() {
                    @Override public void onPick(int i) {
                        if (i == 0) showCreateFolder();
                        else showCreateFile();
                    }
                });
    }

    private void showCreateFolder() {
        showInputDialog("New folder", "Folder name", "", "Create", new InputListener() {
            @Override public void onInput(String value) {
                String name = value.trim();
                if (name.length() == 0 || name.contains("/") || name.contains("\\")) { toast("Invalid name"); return; }
                final File f = new File(currentPath(), name);
                if (f.exists()) { toast("Already exists"); return; }
                if (PrivExec.isRestrictedPath(f.getAbsolutePath())) {
                    // mkdirs() through Java always fails in Android/data|obb;
                    // go privileged (off the UI thread — it shells out).
                    new Thread(new Runnable() {
                        @Override public void run() {
                            final boolean ok = PrivExec.mkdirs(f);
                            handler.post(new Runnable() {
                                @Override public void run() {
                                    if (!alive()) return;
                                    toast(ok ? "Folder created" : "Could not create folder");
                                    loadCurrent();
                                }
                            });
                        }
                    }).start();
                    return;
                }
                toast(f.mkdirs() ? "Folder created" : "Could not create folder");
                loadCurrent();
            }
        });
    }

    private void showCreateFile() {
        showInputDialog("New file", "File name, e.g. notes.txt", "", "Create", new InputListener() {
            @Override public void onInput(String value) {
                String name = value.trim();
                if (name.length() == 0 || name.contains("/") || name.contains("\\")) { toast("Invalid name"); return; }
                final File f = new File(currentPath(), name);
                if (f.exists()) { toast("Already exists"); return; }
                if (PrivExec.isRestrictedPath(f.getAbsolutePath())) {
                    new Thread(new Runnable() {
                        @Override public void run() {
                            final boolean ok = PrivExec.run("touch " + PrivExec.q(f.getAbsolutePath()), 30) != null;
                            handler.post(new Runnable() {
                                @Override public void run() {
                                    if (!alive()) return;
                                    toast(ok ? "File created" : "Could not create file");
                                    loadCurrent();
                                }
                            });
                        }
                    }).start();
                    return;
                }
                try {
                    boolean ok = f.createNewFile();
                    toast(ok ? "File created" : "Could not create file");
                } catch (Exception e) {
                    toast("Could not create file");
                }
                loadCurrent();
            }
        });
    }

    private void showSortSheet() {
        String[] labels = {"Name", "Size", "Date modified", "Type"};
        showSheet("Sort by", sortAsc ? "Ascending" : "Descending", labels, sortMode, null,
                new SheetListener() {
                    @Override public void onPick(int i) {
                        sortMode = i;
                        prefs.edit().putInt("sort", i).apply();
                        loadCurrent();
                    }
                });
    }

    private void showMoreSheet() {
        String order = sortAsc ? "Order: Ascending" : "Order: Descending";
        String hidden = showHidden ? "Hidden files  ✓" : "Hidden files";
        // codes: 0 refresh 1 folder 2 file 3 sort 4 order 5 hidden 6 info
        //        7 search 8 favorites 9 recents 11 locations 12 analyzer
        final ArrayList<String> labels = new ArrayList<String>();
        final ArrayList<Integer> actions = new ArrayList<Integer>();
        labels.add("Refresh"); actions.add(0);
        labels.add("New folder"); actions.add(1);
        labels.add("New file"); actions.add(2);
        labels.add("Sort by…"); actions.add(3);
        labels.add(order); actions.add(4);
        labels.add(hidden); actions.add(5);
        labels.add("Search everywhere"); actions.add(7);
        labels.add("Favorites"); actions.add(8);
        labels.add("Recents"); actions.add(9);
        labels.add("Storage locations"); actions.add(11);
        labels.add("Storage analyzer"); actions.add(12);
        labels.add("Network (FTP/SFTP)"); actions.add(13);
        labels.add("Privileged access"); actions.add(14);
        labels.add("Installed apps"); actions.add(15);
        labels.add("Security"); actions.add(16);
        labels.add("Storage info"); actions.add(6);
        showSheet("More", null, labels.toArray(new String[labels.size()]),
                -1, null, new SheetListener() {
                    @Override public void onPick(int idx) {
                        int a = actions.get(idx);
                        switch (a) {
                            case 0:
                                if (pullRefresh != null) pullRefresh.setRefreshing(true);
                                loadCurrent(true);
                                break;
                            case 1: showCreateFolder(); break;
                            case 2: showCreateFile(); break;
                            case 3: showSortSheet(); break;
                            case 4:
                                sortAsc = !sortAsc;
                                prefs.edit().putBoolean("asc", sortAsc).apply();
                                loadCurrent();
                                break;
                            case 5:
                                showHidden = !showHidden;
                                prefs.edit().putBoolean("hidden", showHidden).apply();
                                loadCurrent();
                                break;
                            case 6: showStorageInfo(); break;
                            case 7: startActivity(new Intent(MainActivity.this, SearchActivity.class)); break;
                            case 8: openLibrary("fav"); break;
                            case 9: openLibrary("recent"); break;
                            case 11: showLocationsSheet(); break;
                            case 12: startActivity(new Intent(MainActivity.this, StorageAnalyzerActivity.class)); break;
                            case 13: startActivity(new Intent(MainActivity.this, NetworkActivity.class)); break;
                            case 14: showPrivilegedDialog(); break;
                            case 15: startActivity(new Intent(MainActivity.this, AppsActivity.class)); break;
                            case 16: showSecuritySheet(); break;
                        }
                    }
                });
    }

    private void openLibrary(String mode) {
        Intent i = new Intent(this, LibraryActivity.class);
        i.putExtra("mode", mode);
        startActivity(i);
    }

    private void refreshPrivStatuses() {
        if (privRootStatus == null || privShizukuStatus == null) return;
        privRootStatus.setText("Root (su): checking…");
        privShizukuStatus.setText("Shizuku: checking…");
        new Thread(new Runnable() {
            @Override public void run() {
                boolean root = PrivExec.execIsRoot();
                boolean ping = PrivExec.shizukuPing();
                int perm = PrivExec.shizukuPermission();
                PrivExec.resetCache();
                PrivExec.getMode(); // refresh cache (runs on this bg thread)
                final String rootTxt = root ? "Root (su): available ✓" : "Root (su): not available";
                final String shizTxt = !ping
                        ? "Shizuku: not running — open the Shizuku app first"
                        : perm == android.content.pm.PackageManager.PERMISSION_GRANTED
                            ? "Shizuku: permission granted ✓"
                            : "Shizuku: running — permission needed";
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (privRootStatus != null) privRootStatus.setText(rootTxt);
                        if (privShizukuStatus != null) privShizukuStatus.setText(shizTxt);
                    }
                });
            }
        }).start();
    }

    /** When entering Android/data or Android/obb without root/Shizuku, prompt once per kind. */
    private void maybePromptPrivileged() {
        if (!alive()) return;
        final String cur = currentPath();
        if (!PrivExec.isRestrictedPath(cur)) return;
        int mode = PrivExec.cachedMode();
        if (mode == PrivExec.MODE_ROOT || mode == PrivExec.MODE_SHIZUKU) return;
        if (mode == PrivExec.MODE_UNCHECKED) {
            new Thread(new Runnable() {
                @Override public void run() {
                    PrivExec.getMode();
                    handler.post(new Runnable() {
                        @Override public void run() { maybePromptPrivileged(); }
                    });
                }
            }).start();
            return;
        }
        String kind = cur.contains("/Android/data") ? "data" : "obb";
        if (!privPromptedKinds.add(kind)) return; // already prompted this session
        showPrivilegedPrompt(kind);
    }

    private void showPrivilegedPrompt(final String kind) {
        privPromptPing = false;
        privPromptDialog = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        String label = "data".equals(kind) ? "Android/data" : "Android/obb";
        card.addView(sheetTitle(label + " is restricted", "Root or Shizuku needed"));
        TextView desc = new TextView(this);
        desc.setText("Android blocks access to this folder. Grant Shizuku permission (or use a rooted device) and the manager can browse, open and copy files here.");
        desc.setTextSize(13);
        desc.setTextColor(Color.parseColor("#AEB9C6"));
        desc.setPadding(0, dp(8), 0, dp(10));
        card.addView(desc);
        privPromptStatus = new TextView(this);
        privPromptStatus.setText("Checking Shizuku…");
        privPromptStatus.setTextSize(14);
        privPromptStatus.setTextColor(Color.parseColor("#E8ECF1"));
        privPromptStatus.setPadding(0, dp(2), 0, dp(2));
        card.addView(privPromptStatus);

        TextView use = dialogButton("Use Shizuku", true);
        TextView recheck = dialogButton("Re-check", false);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.leftMargin = dp(10);
        recheck.setLayoutParams(lp1);
        LinearLayout foot = buttonRow();
        foot.addView(use);
        foot.addView(recheck);
        card.addView(foot);

        use.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!privPromptPing) {
                    Intent launch = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                    if (launch != null) startActivity(launch);
                    else toast("Shizuku app not found — install it, start the service, then try again");
                } else {
                    PrivExec.requestShizukuPermission(7001);
                    toast("Approve the request in Shizuku");
                }
            }
        });
        recheck.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (privPromptStatus != null) privPromptStatus.setText("Checking…");
                new Thread(new Runnable() {
                    @Override public void run() {
                        PrivExec.resetCache();
                        int mode = PrivExec.getMode();
                        final boolean ok = mode == PrivExec.MODE_ROOT || mode == PrivExec.MODE_SHIZUKU;
                        final boolean ping = PrivExec.shizukuPing();
                        privPromptPing = ping;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                if (ok) {
                                    if (privPromptDialog != null) privPromptDialog.dismiss();
                                    loadCurrent();
                                } else if (privPromptStatus != null) {
                                    privPromptStatus.setText(ping
                                            ? "Still no permission. Tap Use Shizuku to grant it."
                                            : "Still unavailable. Start Shizuku, then tap Use Shizuku.");
                                }
                            }
                        });
                    }
                }).start();
            }
        });
        privPromptDialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface d) {
                privPromptDialog = null;
                privPromptStatus = null;
            }
        });
        showCardDialog(privPromptDialog, card, true);

        new Thread(new Runnable() {
            @Override public void run() {
                final boolean ping = PrivExec.shizukuPing();
                privPromptPing = ping;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (privPromptStatus != null) {
                            privPromptStatus.setText(ping
                                    ? "Shizuku is running. Tap Use Shizuku to grant permission."
                                    : "Shizuku is not running. Tap Use Shizuku to open it.");
                        }
                    }
                });
            }
        }).start();
    }

    private void showPrivilegedDialog() {
        privDialog = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.addView(sheetTitle("Privileged access", "Root / Shizuku for Android/data and obb"));
        TextView desc = new TextView(this);
        desc.setText("With root (su) or Shizuku permission, the manager can list, open, copy, move and delete files inside Android/data and Android/obb. It is used automatically when you open those folders.");
        desc.setTextSize(13);
        desc.setTextColor(Color.parseColor("#AEB9C6"));
        desc.setPadding(0, dp(8), 0, dp(10));
        card.addView(desc);
        privRootStatus = new TextView(this);
        privRootStatus.setTextSize(14);
        privRootStatus.setTextColor(Color.parseColor("#E8ECF1"));
        privRootStatus.setPadding(0, dp(2), 0, dp(2));
        card.addView(privRootStatus);
        privShizukuStatus = new TextView(this);
        privShizukuStatus.setTextSize(14);
        privShizukuStatus.setTextColor(Color.parseColor("#E8ECF1"));
        privShizukuStatus.setPadding(0, dp(2), 0, dp(2));
        card.addView(privShizukuStatus);

        TextView request = dialogButton("Request Shizuku", true);
        TextView recheck = dialogButton("Re-check", false);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.leftMargin = dp(10);
        recheck.setLayoutParams(lp1);
        LinearLayout foot = buttonRow();
        foot.addView(request);
        foot.addView(recheck);
        card.addView(foot);

        request.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                PrivExec.requestShizukuPermission(7001);
                toast("Approve the request in the Shizuku app");
            }
        });
        recheck.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { refreshPrivStatuses(); }
        });
        privDialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface d) {
                privDialog = null;
                privRootStatus = null;
                privShizukuStatus = null;
            }
        });
        showCardDialog(privDialog, card, true);
        refreshPrivStatuses();
    }

    private void showLocationsSheet() {
        final ArrayList<String> labels = new ArrayList<String>();
        final ArrayList<String> paths = new ArrayList<String>();
        labels.add("Internal storage"); paths.add(home.getAbsolutePath());
        File storage = new File("/storage");
        File[] vols = storage.listFiles();
        if (vols != null) {
            for (File v : vols) {
                String n = v.getName();
                if (!v.isDirectory() || "emulated".equals(n) || "self".equals(n)) continue;
                labels.add("Card / USB · " + n);
                paths.add(v.getAbsolutePath());
            }
        }
        labels.add("Root (/)"); paths.add("/");
        showSheet("Storage locations", "Internal, cards and system root",
                labels.toArray(new String[labels.size()]), -1, null, new SheetListener() {
                    @Override public void onPick(int i) {
                        navigateToPath(paths.get(i));
                    }
                });
    }

    private void showStorageInfo() {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.addView(sheetTitle("Storage", "Internal storage"));
        try {
            StatFs fs = new StatFs(home.getAbsolutePath());
            long total = fs.getTotalBytes(), free = fs.getAvailableBytes();
            detailRow(card, "Total", FileOps.formatSize(total));
            detailRow(card, "Used", FileOps.formatSize(total - free));
            detailRow(card, "Free", FileOps.formatSize(free));
        } catch (Exception e) {
            detailRow(card, "Path", home.getAbsolutePath());
        }
        TextView close = dialogButton("Close", false);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        LinearLayout foot = buttonRow();
        foot.addView(close);
        card.addView(foot);
        showCardDialog(d, card, false);
    }

    // ------------------------------------------------------------------ custom dialogs

    private interface SheetListener { void onPick(int index); }
    private interface InputListener { void onInput(String value); }

    private LinearLayout sheetCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(14), dp(20), dp(16));
        card.setBackground(roundRect(0xFF171717, 0xFF2B2B2B, 18));
        return card;
    }

    private View sheetTitle(String title, String subtitle) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        View handle = new View(this);
        handle.setBackground(roundRect(0xFF3D3D3D, 0xFF3D3D3D, 3));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(dp(36), dp(4));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.bottomMargin = dp(14);
        handle.setLayoutParams(hp);
        wrap.addView(handle);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(16);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setTextColor(Color.parseColor("#E8ECF1"));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        wrap.addView(t);
        if (subtitle != null) {
            TextView s = new TextView(this);
            s.setText(subtitle);
            s.setTextSize(12);
            s.setTextColor(Color.parseColor("#8B96A5"));
            s.setSingleLine(true);
            s.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            s.setPadding(0, dp(2), 0, dp(4));
            wrap.addView(s);
        }
        return wrap;
    }

    private void showSheet(String title, String subtitle, final String[] labels, int checked,
                           boolean[] danger, final SheetListener listener) {
        final Dialog d = new Dialog(this, R.style.SheetDialog);
        LinearLayout card = sheetCard();
        card.setBackground(topRounded(0xFF171717, 0xFF2B2B2B, 20));
        card.addView(sheetTitle(title, subtitle));
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout pinned = null; // last danger row (Delete) stays visible below the scroll area
        final ArrayList<View> animRows = new ArrayList<View>();
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setAlpha(0f);
            row.setTranslationY(dp(10));
            animRows.add(row);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(6), dp(10), dp(6), dp(10));
            row.setBackgroundResource(R.drawable.ripple_row);
            TextView label = new TextView(this);
            label.setText(labels[i]);
            label.setTextSize(15);
            label.setTextColor(Color.parseColor(danger != null && danger[i] ? "#FF6B5E" : "#E8ECF1"));
            label.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(label);
            if (checked == i) {
                ImageView check = new ImageView(this);
                check.setImageResource(R.drawable.ic_check);
                check.setColorFilter(Color.parseColor("#E8ECF1"));
                row.addView(check);
            }
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    d.dismiss();
                    if (listener != null) listener.onPick(idx);
                }
            });
            if (danger != null && danger[i] && i == labels.length - 1) pinned = row;
            else listBox.addView(row);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(listBox);
        int scrollCount = pinned != null ? labels.length - 1 : labels.length;
        int desired = scrollCount * dp(41);
        int cap = (int) (getResources().getDisplayMetrics().heightPixels * 0.52f);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.min(desired, cap));
        sv.setLayoutParams(svLp);
        card.addView(sv);
        if (pinned != null) {
            View divider = new View(this);
            divider.setBackgroundColor(Color.parseColor("#2B2B2B"));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
            dlp.topMargin = dp(6);
            divider.setLayoutParams(dlp);
            card.addView(divider);
            card.addView(pinned);
        }
        d.setContentView(card);
        Window w = d.getWindow();
        if (w != null) {
            // Transparent window background: without this the platform dialog
            // panel (white) shows above/behind the rounded sheet card.
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            if (w.getDecorView() != null) w.getDecorView().setBackgroundColor(Color.TRANSPARENT);
            w.setGravity(Gravity.CENTER);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = getResources().getDisplayMetrics().widthPixels - dp(32);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.dimAmount = 0.55f;
            w.setAttributes(lp);
        }
        d.show();
        for (int i = 0; i < animRows.size(); i++) {
            View r = animRows.get(i);
            r.animate().alpha(1f).translationY(0f).setStartDelay(i * 28L).setDuration(180).start();
        }
    }

    private TextView detailRow(LinearLayout parent, String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(7), 0, dp(7));
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(13);
        l.setTextColor(Color.parseColor("#8B96A5"));
        l.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(l);
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(13);
        v.setTextColor(Color.parseColor("#E8ECF1"));
        v.setGravity(Gravity.END);
        row.addView(v);
        parent.addView(row);
        return v;
    }

    private LinearLayout buttonRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        row.setPadding(0, dp(14), 0, 0);
        return row;
    }

    private TextView dialogButton(String text, boolean primary) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(14);
        b.setTypeface(b.getTypeface(), android.graphics.Typeface.BOLD);
        b.setPadding(dp(18), dp(10), dp(18), dp(10));
        if (primary) {
            b.setBackground(roundRect(0xFFE8ECF1, 0xFFE8ECF1, 11));
            b.setTextColor(Color.parseColor("#0A0A0A"));
        } else {
            b.setTextColor(Color.parseColor("#8B96A5"));
        }
        return b;
    }

    private void showCardDialog(Dialog d, View content, boolean cancelable) {
        d.setContentView(content);
        d.setCancelable(cancelable);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = (int) (getResources().getDisplayMetrics().widthPixels - dp(40));
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
        }
        d.show();
    }

    private void showInputDialog(String title, String hint, String initial, String positive, final InputListener cb) {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.addView(sheetTitle(title, null));
        final EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(initial);
        input.setTextSize(15);
        input.setSingleLine(true);
        input.setTextColor(Color.parseColor("#E8ECF1"));
        input.setHintTextColor(Color.parseColor("#697586"));
        input.setBackgroundResource(R.drawable.bg_input);
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        input.setLayoutParams(lp);
        card.addView(input);

        TextView cancel = dialogButton("Cancel", false);
        TextView ok = dialogButton(positive, true);
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okLp.leftMargin = dp(10);
        ok.setLayoutParams(okLp);
        LinearLayout foot = buttonRow();
        foot.addView(cancel);
        foot.addView(ok);
        card.addView(foot);

        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String val = input.getText().toString();
                d.dismiss();
                if (cb != null) cb.onInput(val);
            }
        });
        showCardDialog(d, card, true);
        input.setSelection(input.getText().length());
        handler.post(new Runnable() {
            @Override public void run() {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void showPasswordDialog(String title, String positive, final InputListener cb) {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.addView(sheetTitle(title, null));
        final EditText input = new EditText(this);
        input.setHint("Password");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        input.setTextSize(15);
        input.setSingleLine(true);
        input.setTextColor(Color.parseColor("#E8ECF1"));
        input.setHintTextColor(Color.parseColor("#697586"));
        input.setBackgroundResource(R.drawable.bg_input);
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        input.setLayoutParams(lp);
        card.addView(input);
        TextView cancel = dialogButton("Cancel", false);
        TextView ok = dialogButton(positive, true);
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okLp.leftMargin = dp(10);
        ok.setLayoutParams(okLp);
        LinearLayout foot = buttonRow();
        foot.addView(cancel);
        foot.addView(ok);
        card.addView(foot);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String val = input.getText().toString();
                d.dismiss();
                if (cb != null) cb.onInput(val);
            }
        });
        showCardDialog(d, card, true);
        handler.post(new Runnable() {
            @Override public void run() {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    // ------------------------------------------------------------------ app lock (PIN)

    private boolean hasPin() {
        return prefs != null && prefs.getString("pin_hash", null) != null;
    }

    private String pinHash(String pin, byte[] salt) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            md.update(salt);
            byte[] h = md.digest(pin.getBytes("UTF-8"));
            return android.util.Base64.encodeToString(h, android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    private boolean pinMatches(String pin) {
        try {
            String saltB = prefs.getString("pin_salt", null);
            String hashB = prefs.getString("pin_hash", null);
            if (saltB == null || hashB == null) return false;
            byte[] salt = android.util.Base64.decode(saltB, android.util.Base64.NO_WRAP);
            String computed = pinHash(pin, salt);
            return computed != null && computed.equals(hashB);
        } catch (Exception e) {
            return false;
        }
    }

    private void setPin(String pin) {
        byte[] salt = new byte[16];
        new java.security.SecureRandom().nextBytes(salt);
        prefs.edit()
                .putString("pin_salt", android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP))
                .putString("pin_hash", pinHash(pin, salt))
                .apply();
    }

    private boolean validPin(String pin) {
        if (pin == null || pin.length() < 4 || pin.length() > 8) return false;
        for (int i = 0; i < pin.length(); i++) if (!Character.isDigit(pin.charAt(i))) return false;
        return true;
    }

    private void showPinDialog(String title, String positive, final InputListener cb) {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.addView(sheetTitle(title, null));
        final EditText input = new EditText(this);
        input.setHint("4–8 digit PIN");
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        input.setTextSize(18);
        input.setSingleLine(true);
        input.setGravity(Gravity.CENTER);
        input.setTextColor(Color.parseColor("#E8ECF1"));
        input.setHintTextColor(Color.parseColor("#697586"));
        input.setBackgroundResource(R.drawable.bg_input);
        input.setPadding(dp(14), dp(14), dp(14), dp(14));
        android.text.InputFilter[] filters = {new android.text.InputFilter.LengthFilter(8)};
        input.setFilters(filters);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        input.setLayoutParams(lp);
        card.addView(input);
        TextView cancel = dialogButton("Cancel", false);
        TextView ok = dialogButton(positive, true);
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okLp.leftMargin = dp(10);
        ok.setLayoutParams(okLp);
        LinearLayout foot = buttonRow();
        foot.addView(cancel);
        foot.addView(ok);
        card.addView(foot);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String val = input.getText().toString();
                d.dismiss();
                if (cb != null) cb.onInput(val);
            }
        });
        showCardDialog(d, card, true);
        handler.post(new Runnable() {
            @Override public void run() {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void showLockDialog() {
        if (lockShowing || !hasPin()) return;
        lockShowing = true;
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.addView(sheetTitle("Locked", "Enter your PIN"));
        final EditText input = new EditText(this);
        input.setHint("PIN");
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        input.setTextSize(20);
        input.setSingleLine(true);
        input.setGravity(Gravity.CENTER);
        input.setTextColor(Color.parseColor("#E8ECF1"));
        input.setHintTextColor(Color.parseColor("#697586"));
        input.setBackgroundResource(R.drawable.bg_input);
        input.setPadding(dp(14), dp(14), dp(14), dp(14));
        android.text.InputFilter[] filters = {new android.text.InputFilter.LengthFilter(8)};
        input.setFilters(filters);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        input.setLayoutParams(lp);
        card.addView(input);
        TextView ok = dialogButton("Unlock", true);
        LinearLayout foot = buttonRow();
        foot.addView(ok);
        card.addView(foot);
        final Runnable tryUnlock = new Runnable() {
            @Override public void run() {
                if (pinMatches(input.getText().toString())) {
                    appLocked = false;
                    d.dismiss();
                } else {
                    input.setText("");
                    toast("Wrong PIN");
                }
            }
        };
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { tryUnlock.run(); }
        });
        input.setOnEditorActionListener(new android.widget.TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent e) {
                tryUnlock.run();
                return true;
            }
        });
        lockDialog = d;
        trackDialog(d); // also clears lockShowing/lockDialog on dismiss
        showCardDialog(d, card, false);
        handler.post(new Runnable() {
            @Override public void run() {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void showSecuritySheet() {
        final ArrayList<String> labels = new ArrayList<String>();
        final ArrayList<Integer> codes = new ArrayList<Integer>();
        final boolean has = hasPin();
        labels.add(has ? "Change PIN" : "Set PIN"); codes.add(0);
        if (has) { labels.add("Disable PIN"); codes.add(1); }
        labels.add("Encrypted vault"); codes.add(2);
        showSheet("Security", null, labels.toArray(new String[labels.size()]), -1, null,
                new SheetListener() {
                    @Override public void onPick(int idx) {
                        int code = codes.get(idx);
                        if (code == 2) {
                            startActivity(new Intent(MainActivity.this, VaultActivity.class));
                        } else if (code == 1) {
                            showPinDialog("Current PIN", "Verify", new InputListener() {
                                @Override public void onInput(String val) {
                                    if (!pinMatches(val)) { toast("Wrong PIN"); return; }
                                    prefs.edit().remove("pin_hash").remove("pin_salt").apply();
                                    appLocked = false;
                                    toast("PIN disabled");
                                }
                            });
                        } else {
                            final Runnable askNew = new Runnable() {
                                @Override public void run() {
                                    showPinDialog("New PIN", "Set", new InputListener() {
                                        @Override public void onInput(String val) {
                                            if (!validPin(val)) { toast("PIN must be 4–8 digits"); return; }
                                            setPin(val);
                                            toast("PIN set");
                                        }
                                    });
                                }
                            };
                            if (has) {
                                showPinDialog("Current PIN", "Verify", new InputListener() {
                                    @Override public void onInput(String val) {
                                        if (!pinMatches(val)) { toast("Wrong PIN"); return; }
                                        askNew.run();
                                    }
                                });
                            } else {
                                askNew.run();
                            }
                        }
                    }
                });
    }

    private void showConfirm(String title, String message, String positive, boolean danger, final Runnable action) {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.addView(sheetTitle(title, null));
        TextView msg = new TextView(this);
        msg.setText(message);
        msg.setTextSize(14);
        msg.setTextColor(Color.parseColor("#AEB9C6"));
        msg.setPadding(0, dp(4), 0, 0);
        card.addView(msg);
        TextView cancel = dialogButton("Cancel", false);
        TextView ok = dialogButton(positive, true);
        if (danger) {
            ok.setBackground(roundRect(0xFFFF6B5E, 0xFFFF6B5E, 11));
            ok.setTextColor(Color.WHITE);
        }
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okLp.leftMargin = dp(10);
        ok.setLayoutParams(okLp);
        LinearLayout foot = buttonRow();
        foot.addView(cancel);
        foot.addView(ok);
        card.addView(foot);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                d.dismiss();
                if (action != null) action.run();
            }
        });
        showCardDialog(d, card, true);
    }

    private static class Prog {
        Dialog dialog;
        TextView label;
        volatile boolean cancelled;
    }

    private Prog showProg(String label, boolean allowCancel) {
        final Prog p = new Prog();
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ProgressBar pb = new ProgressBar(this);
        try {
            pb.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}
        row.addView(pb);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(14);
        t.setTextColor(Color.parseColor("#E8ECF1"));
        t.setPadding(dp(14), 0, 0, 0);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        t.setLayoutParams(tlp);
        row.addView(t);
        card.addView(row);
        if (allowCancel) {
            TextView cancel = new TextView(this);
            cancel.setText("Cancel");
            cancel.setTextSize(14);
            cancel.setTypeface(cancel.getTypeface(), android.graphics.Typeface.BOLD);
            cancel.setTextColor(Color.parseColor("#FF6B5E"));
            cancel.setPadding(dp(12), dp(10), dp(12), dp(10));
            cancel.setGravity(Gravity.END);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.topMargin = dp(8);
            cancel.setLayoutParams(clp);
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    p.cancelled = true;
                    p.label.setText("Cancelling…");
                }
            });
            card.addView(cancel);
        }
        p.label = t;
        p.dialog = d;
        trackDialog(d);
        showCardDialog(d, card, false);
        return p;
    }

    private void progSet(final Prog p, final String text) {
        handler.post(new Runnable() {
            @Override public void run() {
                if (p.label != null) p.label.setText(text);
            }
        });
    }

    private Dialog showProgress(String label) {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = sheetCard();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        ProgressBar pb = new ProgressBar(this);
        try {
            pb.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}
        card.addView(pb);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(14);
        t.setTextColor(Color.parseColor("#E8ECF1"));
        t.setPadding(dp(14), 0, 0, 0);
        card.addView(t);
        trackDialog(d);
        showCardDialog(d, card, false);
        return d;
    }

    // ------------------------------------------------------------------ util

    private GradientDrawable roundRect(int fill, int stroke, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setStroke(dp(1), stroke);
        g.setCornerRadius(0); // sharp edges theme
        return g;
    }

    private GradientDrawable topRounded(int fill, int stroke, int radiusDp) {
        GradientDrawable g = roundRect(fill, stroke, radiusDp);
        g.setCornerRadii(new float[]{0, 0, 0, 0, 0, 0, 0, 0}); // sharp edges theme
        return g;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
