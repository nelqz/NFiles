package com.n.files;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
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

/** Global recursive search across internal storage + attached volumes. */
public class SearchActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private ListView listView;
    private TextView emptyView, subView;
    private View progressView;
    private RowListAdapter adapter;
    private volatile int seq;
    private volatile boolean destroyed;
    private final Runnable pendingSearch = new Runnable() {
        @Override public void run() { runSearch(); }
    };

    private static final int MAX_RESULTS = 800;
    private static final int MAX_VISITED = 80000;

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
        ((TextView) findViewById(R.id.screenTitle)).setText("Search everywhere");
        subView.setText("Type to search all storage");
        ((ImageButton) findViewById(R.id.screenBack)).setColorFilter(Color.parseColor("#E8ECF1"));
        try {
            ((android.widget.ProgressBar) progressView).setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}

        View searchBar = findViewById(R.id.screenSearchBar);
        searchBar.setVisibility(View.VISIBLE);
        final EditText input = (EditText) findViewById(R.id.screenSearch);
        input.requestFocus();
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }
        }, 200);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                handler.removeCallbacks(pendingSearch);
                handler.postDelayed(pendingSearch, 350);
            }
        });
        ((ImageButton) findViewById(R.id.screenBack)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });

        adapter = new RowListAdapter(this);
        listView.setAdapter(adapter);
        emptyView.setText("Type above to search files and folders\nin internal storage and SD cards.");
        emptyView.setVisibility(View.VISIBLE);

        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                RowListAdapter.Entry e = adapter.getEntry(pos);
                if (e != null && e.item != null) FileOpener.open(SearchActivity.this, e.item);
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View view, int pos, long id) {
                final RowListAdapter.Entry e = adapter.getEntry(pos);
                if (e == null || e.item == null) return true;
                UiSheets.showActions(SearchActivity.this, e.item.name, e.item.path,
                        new String[]{"Open", "Copy path"}, -1, new UiSheets.Listener() {
                            @Override public void onPick(int i) {
                                if (i == 0) FileOpener.open(SearchActivity.this, e.item);
                                else {
                                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", e.item.path));
                                    toast("Path copied");
                                }
                            }
                        });
                return true;
            }
        });
        // stash input in a field via tag on the list for runSearch()
        listView.setTag(input);
    }

    private void runSearch() {
        final EditText input = (EditText) listView.getTag();
        final String q = input == null ? "" : input.getText().toString().trim().toLowerCase(Locale.US);
        final int mySeq = ++seq;
        if (q.length() == 0) {
            progressView.setVisibility(View.GONE);
            adapter.setEntries(new ArrayList<RowListAdapter.Entry>());
            emptyView.setText("Type above to search files and folders\nin internal storage and SD cards.");
            emptyView.setVisibility(View.VISIBLE);
            subView.setText("Type to search all storage");
            return;
        }
        progressView.setVisibility(View.VISIBLE);
        emptyView.setVisibility(View.GONE);
        new Thread(new Runnable() {
            @Override public void run() {
                final ArrayList<File> hits = new ArrayList<File>();
                final int[] visited = {0};
                try {
                    for (File root : searchRoots()) {
                        walk(root, q, hits, visited);
                        if (destroyed || hits.size() >= MAX_RESULTS || visited[0] >= MAX_VISITED) break;
                    }
                } catch (Throwable ignored) {
                    // e.g. StackOverflowError on a pathological tree: keep
                    // whatever was found instead of dying with spinner on.
                }
                Collections.sort(hits, new Comparator<File>() {
                    @Override public int compare(File a, File b) {
                        if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                        return a.getName().compareToIgnoreCase(b.getName());
                    }
                });
                final ArrayList<RowListAdapter.Entry> rows = new ArrayList<RowListAdapter.Entry>();
                for (File f : hits) {
                    FileItem it = new FileItem(f);
                    String meta = f.isDirectory()
                            ? f.getAbsolutePath()
                            : FileOps.formatSize(it.size) + "  ·  " + f.getAbsolutePath();
                    rows.add(new RowListAdapter.Entry(it.name, meta, it));
                }
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed || mySeq != seq) return;
                        progressView.setVisibility(View.GONE);
                        adapter.setEntries(rows);
                        if (rows.isEmpty()) {
                            emptyView.setText("No matches for \"" + q + "\"");
                            emptyView.setVisibility(View.VISIBLE);
                        }
                        subView.setText(rows.size() + (rows.size() == 1 ? " result" : " results")
                                + "  ·  " + visited[0] + " scanned");
                    }
                });
            }
        }).start();
    }

    private ArrayList<File> searchRoots() {
        ArrayList<File> roots = new ArrayList<File>();
        roots.add(Environment.getExternalStorageDirectory());
        File storage = new File("/storage");
        File[] vols = storage.listFiles();
        if (vols != null) {
            for (File v : vols) {
                String n = v.getName();
                if (!v.isDirectory() || "emulated".equals(n) || "self".equals(n)) continue;
                if (!roots.contains(v)) roots.add(v);
            }
        }
        return roots;
    }

    private void walk(File dir, String q, List<File> hits, int[] visited) {
        if (hits.size() >= MAX_RESULTS || visited[0] >= MAX_VISITED) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (hits.size() >= MAX_RESULTS || visited[0] >= MAX_VISITED) return;
            if (destroyed) return;
            visited[0]++;
            String name = k.getName();
            if (".trash".equals(name)) continue;
            if (name.toLowerCase(Locale.US).contains(q)) hits.add(k);
            // Don't follow symlinked dirs (loops); depth is bounded by
            // MAX_VISITED regardless.
            if (k.isDirectory() && !FileOps.isSymlink(k)) walk(k, q, hits, visited);
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        seq++;
        handler.removeCallbacks(pendingSearch);
        super.onDestroy();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
