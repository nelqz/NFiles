package com.n.files;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Installed apps manager: open, app info, extract APK, data folder, uninstall. */
public class AppsActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable pendingFilter = new Runnable() {
        @Override public void run() { applyFilter(); }
    };
    private ListView listView;
    private TextView emptyView, subView;
    private View progressView;
    private RowListAdapter adapter;
    private EditText searchInput;
    private final ArrayList<RowListAdapter.Entry> allRows = new ArrayList<RowListAdapter.Entry>();
    private boolean loading = true;
    private volatile boolean destroyed;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.list_screen);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.parseColor("#0A0A0A"));
            getWindow().setNavigationBarColor(Color.parseColor("#0A0A0A"));
        }
        listView = (ListView) findViewById(R.id.screenList);
        emptyView = (TextView) findViewById(R.id.screenEmpty);
        subView = (TextView) findViewById(R.id.screenSub);
        progressView = findViewById(R.id.screenProgress);
        ((TextView) findViewById(R.id.screenTitle)).setText("Installed apps");
        subView.setText("Loading apps…");
        ((ImageButton) findViewById(R.id.screenBack)).setColorFilter(Color.parseColor("#E8ECF1"));
        try {
            ((android.widget.ProgressBar) progressView).setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}
        ((ImageButton) findViewById(R.id.screenBack)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        findViewById(R.id.screenSearchBar).setVisibility(View.VISIBLE);
        searchInput = (EditText) findViewById(R.id.screenSearch);
        searchInput.setHint("Search apps");
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                handler.removeCallbacks(pendingFilter);
                handler.postDelayed(pendingFilter, 200);
            }
        });

        adapter = new RowListAdapter(this);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                showAppActions((ApplicationInfo) adapter.getEntry(pos).tag);
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View view, int pos, long id) {
                showAppActions((ApplicationInfo) adapter.getEntry(pos).tag);
                return true;
            }
        });
        progressView.setVisibility(View.VISIBLE);
        loadApps();
    }

    private void loadApps() {
        new Thread(new Runnable() {
            @Override public void run() {
                final ArrayList<RowListAdapter.Entry> rows = new ArrayList<RowListAdapter.Entry>();
                try {
                    PackageManager pm = getPackageManager();
                    List<ApplicationInfo> apps = pm.getInstalledApplications(0);
                    for (ApplicationInfo ai : apps) {
                        if (destroyed) break;
                        String label = pm.getApplicationLabel(ai).toString();
                        Drawable icon = null;
                        try { icon = pm.getApplicationIcon(ai); } catch (Exception ignored) {}
                        String version = "";
                        try {
                            PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                            if (pi.versionName != null) version = pi.versionName;
                        } catch (Exception ignored) {}
                        boolean system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                        String sub = ai.packageName
                                + (version.length() > 0 ? "  ·  v" + version : "")
                                + (system ? "  ·  system" : "");
                        RowListAdapter.Entry e = new RowListAdapter.Entry(label, sub, null);
                        e.tag = ai;
                        e.icon = icon;
                        rows.add(e);
                    }
                    Collections.sort(rows, new Comparator<RowListAdapter.Entry>() {
                        @Override public int compare(RowListAdapter.Entry a, RowListAdapter.Entry b) {
                            return a.title.compareToIgnoreCase(b.title);
                        }
                    });
                } catch (Exception ignored) {}
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        loading = false;
                        progressView.setVisibility(View.GONE);
                        allRows.clear();
                        allRows.addAll(rows);
                        subView.setText(rows.size() + " apps");
                        applyFilter();
                    }
                });
            }
        }).start();
    }

    private void applyFilter() {
        if (loading) return;
        String q = searchInput == null ? "" : searchInput.getText().toString().trim().toLowerCase(Locale.US);
        ArrayList<RowListAdapter.Entry> filtered = new ArrayList<RowListAdapter.Entry>();
        for (RowListAdapter.Entry e : allRows) {
            if (q.length() == 0
                    || e.title.toLowerCase(Locale.US).contains(q)
                    || ((ApplicationInfo) e.tag).packageName.toLowerCase(Locale.US).contains(q)) {
                filtered.add(e);
            }
        }
        adapter.setEntries(filtered);
        if (filtered.isEmpty()) {
            emptyView.setText(q.length() == 0 ? "No apps found." : "No apps match \"" + q + "\"");
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }
        subView.setText(filtered.size() + " of " + allRows.size() + " apps");
    }

    private void showAppActions(final ApplicationInfo ai) {
        if (ai == null) return;
        final PackageManager pm = getPackageManager();
        final String label = pm.getApplicationLabel(ai).toString();
        final ArrayList<String> labels = new ArrayList<String>();
        final ArrayList<Integer> codes = new ArrayList<Integer>();
        if (pm.getLaunchIntentForPackage(ai.packageName) != null) { labels.add("Open app"); codes.add(0); }
        labels.add("App info"); codes.add(1);
        labels.add("Extract APK"); codes.add(2);
        labels.add("Open data folder"); codes.add(3);
        labels.add("Uninstall"); codes.add(4);

        UiSheets.showActions(this, label, ai.packageName,
                labels.toArray(new String[labels.size()]), labels.size() - 1, new UiSheets.Listener() {
                    @Override public void onPick(int idx) {
                        int code = codes.get(idx);
                        if (code == 0) {
                            Intent launch = pm.getLaunchIntentForPackage(ai.packageName);
                            if (launch != null) startActivity(launch);
                        } else if (code == 1) {
                            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                            i.setData(Uri.fromParts("package", ai.packageName, null));
                            try { startActivity(i); } catch (Exception e) { toast("Could not open app info"); }
                        } else if (code == 2) {
                            extractApk(ai, label);
                        } else if (code == 3) {
                            FileOpener.openFolder(AppsActivity.this,
                                    "/storage/emulated/0/Android/data/" + ai.packageName);
                        } else if (code == 4) {
                            Intent i = new Intent(Intent.ACTION_DELETE,
                                    Uri.fromParts("package", ai.packageName, null));
                            try { startActivity(i); } catch (Exception e) { toast("Could not open uninstall"); }
                        }
                    }
                });
    }

    private void extractApk(final ApplicationInfo ai, String label) {
        final File dir = new File(Environment.getExternalStorageDirectory(), "Download");
        dir.mkdirs();
        progressView.setVisibility(View.VISIBLE);
        subView.setText("Extracting APK…");
        new Thread(new Runnable() {
            @Override public void run() {
                int copied = 0;
                final ArrayList<File> sources = new ArrayList<File>();
                if (ai.sourceDir != null) sources.add(new File(ai.sourceDir));
                if (ai.splitSourceDirs != null) {
                    for (String s : ai.splitSourceDirs) sources.add(new File(s));
                }
                String base = label.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
                if (base.length() == 0) base = ai.packageName;
                for (int i = 0; i < sources.size(); i++) {
                    File src = sources.get(i);
                    if (!src.isFile()) continue;
                    String outName = i == 0
                            ? base + ".apk"
                            : base + "_split" + i + ".apk";
                    File dest = FileOps.uniqueDest(dir, outName);
                    try {
                        if (FileOps.copyRecursive(src, dest)) copied++;
                        else dest.delete();
                    } catch (Exception e) {
                        dest.delete();
                    }
                }
                final int count = copied;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        progressView.setVisibility(View.GONE);
                        subView.setText(allRows.size() + " apps");
                        toast(count == 0 ? "Extract failed"
                                : "Saved " + count + " APK file" + (count == 1 ? "" : "s") + " to Download");
                    }
                });
            }
        }).start();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        handler.removeCallbacks(pendingFilter);
        super.onDestroy();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
