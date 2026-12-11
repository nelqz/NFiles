package com.n.files;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;

/** Favorites / Recents screens. Mode via intent extra "mode". */
public class LibraryActivity extends Activity {

    private String mode;
    private ListView listView;
    private TextView emptyView, actionBtn;
    private RowListAdapter adapter;
    private final ArrayList<RowListAdapter.Entry> rows = new ArrayList<RowListAdapter.Entry>();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.list_screen);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.parseColor("#0A0A0A"));
            getWindow().setNavigationBarColor(Color.parseColor("#0A0A0A"));
        }
        mode = getIntent() == null ? null : getIntent().getStringExtra("mode");
        if (mode == null) mode = "fav";

        listView = (ListView) findViewById(R.id.screenList);
        emptyView = (TextView) findViewById(R.id.screenEmpty);
        actionBtn = (TextView) findViewById(R.id.screenAction);
        ((ImageButton) findViewById(R.id.screenBack)).setColorFilter(Color.parseColor("#E8ECF1"));
        TextView title = (TextView) findViewById(R.id.screenTitle);
        TextView sub = (TextView) findViewById(R.id.screenSub);
        try {
            ((android.widget.ProgressBar) findViewById(R.id.screenProgress)).setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}

        if ("recent".equals(mode)) {
            title.setText("Recents");
            sub.setText("Recently opened files");
            actionBtn.setVisibility(View.VISIBLE);
            actionBtn.setText("Clear");
            actionBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    LibraryStore.clearRecents(LibraryActivity.this);
                    reload();
                    toast("Recents cleared");
                }
            });
        } else {
            title.setText("Favorites");
            sub.setText("Starred folders and files");
        }

        ((ImageButton) findViewById(R.id.screenBack)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });

        adapter = new RowListAdapter(this);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                RowListAdapter.Entry e = rows.get(pos);
                if (e.item != null) FileOpener.open(LibraryActivity.this, e.item);
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View view, int pos, long id) {
                showPathActions(rows.get(pos).item);
                return true;
            }
        });
        reload();
    }

    @Override protected void onResume() {
        super.onResume();
        if (adapter != null) reload();
    }

    private void reload() {
        rows.clear();
        if ("recent".equals(mode)) {
            for (String p : LibraryStore.getRecents(this)) {
                File f = new File(p);
                if (!f.exists()) continue;
                FileItem it = new FileItem(f);
                rows.add(new RowListAdapter.Entry(it.name, p, it));
            }
            emptyView.setText("No recent files yet.\nOpen a file to see it here.");
        } else {
            for (String p : LibraryStore.getFavorites(this)) {
                File f = new File(p);
                if (!f.exists()) continue;
                FileItem it = new FileItem(f);
                rows.add(new RowListAdapter.Entry(it.name, p, it));
            }
            emptyView.setText("No favorites yet.\nOpen an item's menu and choose Add to favorites.");
        }
        adapter.setEntries(new ArrayList<RowListAdapter.Entry>(rows));
        emptyView.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void showPathActions(final FileItem item) {
        if (item == null) return;
        final boolean favMode = "fav".equals(mode);
        String removeLabel = favMode ? "Remove favorite" : "Remove from recents";
        String[] labels = {"Open", "Copy path", removeLabel};
        UiSheets.showActions(this, item.name, item.path, labels, 2, new UiSheets.Listener() {
            @Override public void onPick(int i) {
                if (i == 0) FileOpener.open(LibraryActivity.this, item);
                else if (i == 1) copyPath(item.path);
                else {
                    if (favMode) LibraryStore.removeFavorite(LibraryActivity.this, item.path);
                    else LibraryStore.removeRecent(LibraryActivity.this, item.path);
                    reload();
                    toast("Removed");
                }
            }
        });
    }

    private void copyPath(String path) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", path));
        toast("Path copied");
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
