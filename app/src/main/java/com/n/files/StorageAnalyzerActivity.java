package com.n.files;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/** Scan of internal storage: largest files + duplicate groups (same size & MD5). */
public class StorageAnalyzerActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private ListView listView;
    private TextView emptyView, subView;
    private View progressView;
    private RowListAdapter adapter;
    private volatile boolean destroyed;

    private static final int MAX_VISITED = 40000;
    private static final int MAX_HASHED = 1500;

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
        ((TextView) findViewById(R.id.screenTitle)).setText("Storage analyzer");
        subView.setText("Scanning internal storage…");
        ((ImageButton) findViewById(R.id.screenBack)).setColorFilter(Color.parseColor("#E8ECF1"));
        try {
            ((android.widget.ProgressBar) progressView).setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}
        ((ImageButton) findViewById(R.id.screenBack)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        adapter = new RowListAdapter(this);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                RowListAdapter.Entry e = adapter.getEntry(pos);
                if (e != null && e.item != null) FileOpener.open(StorageAnalyzerActivity.this, e.item);
            }
        });
        progressView.setVisibility(View.VISIBLE);
        scan();
    }

    private void scan() {
        new Thread(new Runnable() {
            @Override public void run() {
                final File home = Environment.getExternalStorageDirectory();
                final ArrayList<File> files = new ArrayList<File>();
                final int[] visited = {0};
                final int[] scannedTotal = {0};
                final long deadline = System.currentTimeMillis() + 45000;
                // internal + SD/USB volumes under /storage (per-volume visited cap)
                final ArrayList<File> roots = new ArrayList<File>();
                roots.add(home);
                File storage = new File("/storage");
                File[] vols = storage.listFiles();
                if (vols != null) {
                    for (File v : vols) {
                        String n = v.getName();
                        if (!v.isDirectory() || "emulated".equals(n) || "self".equals(n)) continue;
                        roots.add(v);
                    }
                }
                for (File root : roots) {
                    visited[0] = 0;
                    walk(root, root.equals(home), files, visited, deadline);
                    scannedTotal[0] += visited[0];
                }

                ArrayList<RowListAdapter.Entry> rows = new ArrayList<RowListAdapter.Entry>();

                // largest files
                ArrayList<File> bySize = new ArrayList<File>(files);
                Collections.sort(bySize, new Comparator<File>() {
                    @Override public int compare(File a, File b) {
                        long d = b.length() - a.length();
                        return d == 0 ? 0 : (d > 0 ? 1 : -1);
                    }
                });
                int top = Math.min(50, bySize.size());
                if (top > 0) {
                    rows.add(RowListAdapter.Entry.header("Largest files"));
                    for (int i = 0; i < top; i++) {
                        File f = bySize.get(i);
                        rows.add(new RowListAdapter.Entry(f.getName(),
                                FileOps.formatSize(f.length()) + "  ·  " + f.getAbsolutePath(),
                                new FileItem(f)));
                    }
                }

                // duplicates: same size, then same MD5
                HashMap<Long, ArrayList<File>> byLen = new HashMap<Long, ArrayList<File>>();
                for (File f : files) {
                    long len = f.length();
                    if (len <= 0 || len > 200L * 1024 * 1024) continue;
                    ArrayList<File> g = byLen.get(len);
                    if (g == null) { g = new ArrayList<File>(); byLen.put(len, g); }
                    g.add(f);
                }
                ArrayList<ArrayList<File>> dupGroups = new ArrayList<ArrayList<File>>();
                int hashed = 0;
                for (ArrayList<File> g : byLen.values()) {
                    if (g.size() < 2 || hashed >= MAX_HASHED) continue;
                    // The walk deadline was checked, but hashing (up to
                    // 1500 x 200MB files) was not: it could run for many
                    // minutes, long after the user left this screen.
                    if (destroyed || System.currentTimeMillis() > deadline) break;
                    HashMap<String, ArrayList<File>> byHash = new HashMap<String, ArrayList<File>>();
                    for (File f : g) {
                        if (hashed >= MAX_HASHED) break;
                        if (destroyed || System.currentTimeMillis() > deadline) break;
                        hashed++;
                        String h = md5(f);
                        if (h == null) continue;
                        ArrayList<File> hg = byHash.get(h);
                        if (hg == null) { hg = new ArrayList<File>(); byHash.put(h, hg); }
                        hg.add(f);
                    }
                    for (ArrayList<File> hg : byHash.values()) {
                        if (hg.size() > 1) dupGroups.add(hg);
                    }
                }
                Collections.sort(dupGroups, new Comparator<ArrayList<File>>() {
                    @Override public int compare(ArrayList<File> a, ArrayList<File> b) {
                        long d = b.get(0).length() * b.size() - a.get(0).length() * a.size();
                        return d == 0 ? 0 : (d > 0 ? 1 : -1);
                    }
                });
                int shownGroups = 0;
                long reclaimable = 0;
                for (ArrayList<File> g : dupGroups) {
                    if (shownGroups >= 20) break;
                    shownGroups++;
                    long sz = g.get(0).length();
                    reclaimable += sz * (g.size() - 1);
                    rows.add(RowListAdapter.Entry.header(
                            "Duplicates ×" + g.size() + "  ·  " + FileOps.formatSize(sz) + " each"));
                    for (File f : g) {
                        rows.add(new RowListAdapter.Entry(f.getName(), f.getAbsolutePath(), new FileItem(f)));
                    }
                }
                if (shownGroups == 0) {
                    rows.add(RowListAdapter.Entry.header("Duplicates"));
                    rows.add(new RowListAdapter.Entry("None found", "No identical files detected", null));
                }

                final ArrayList<RowListAdapter.Entry> result = rows;
                final int scanned = scannedTotal[0];
                final int rootCount = roots.size();
                final long rec = reclaimable;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        progressView.setVisibility(View.GONE);
                        adapter.setEntries(result);
                        String sub = scanned + " files scanned"
                                + (rootCount > 1 ? "  ·  " + rootCount + " volumes" : "");
                        if (rec > 0) sub += "  ·  " + FileOps.formatSize(rec) + " reclaimable";
                        subView.setText(sub);
                        if (result.isEmpty()) {
                            emptyView.setText("Nothing found to analyze.");
                            emptyView.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }
        }).start();
    }

    private void walk(File dir, boolean topLevel, List<File> out, int[] visited, long deadline) {
        if (visited[0] >= MAX_VISITED || System.currentTimeMillis() > deadline) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (visited[0] >= MAX_VISITED || System.currentTimeMillis() > deadline) return;
            String name = k.getName();
            if (".trash".equals(name)) continue;
            if (topLevel && "Android".equals(name)) continue; // app data: huge, low value here
            visited[0]++;
            if (destroyed) return;
            if (k.isDirectory() && !FileOps.isSymlink(k)) walk(k, false, out, visited, deadline);
            else if (k.isFile()) out.add(k);
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
    }

    private static String md5(File f) {
        InputStream in = null;
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            in = new FileInputStream(f);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) { try { in.close(); } catch (Exception ignored) {} }
        }
    }
}
