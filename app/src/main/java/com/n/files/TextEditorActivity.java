package com.n.files;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Spannable;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TextEditorActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private File file;
    private EditText input;
    private TextView titleView, metaView, saveBtn, gutter;
    private View progressView, gutterWrap;
    private ImageButton undoBtn, redoBtn;
    private boolean loading = true;
    private boolean dirty;
    private boolean saving;
    private boolean wrap;
    private String charset = "UTF-8";
    // Undo coalescing: `undoBase` is the text to push at the next 800ms
    // boundary. The old code pushed a FULL copy of the document on every
    // keystroke (up to 40 x 2MB = ~80MB retained).
    private String undoBase = "";
    private String savedText = "";
    private long lastUndoPushAt;
    private boolean applyingHistory;
    private final ArrayDeque<String> undoStack = new ArrayDeque<String>();
    private final ArrayDeque<String> redoStack = new ArrayDeque<String>();
    private File draftFile;
    private boolean draftOffered;
    private volatile boolean destroyed;
    private volatile int loadSeq;
    private final Object draftLock = new Object();
    private int draftGen;
    private Runnable draftPending;
    private final Runnable gutterPending = new Runnable() {
        @Override public void run() { updateGutter(); }
    };

    private void pushUndo(String text) {
        undoStack.push(text);
        // Cap both depth and total retained chars (oldest dropped first).
        while (undoStack.size() > 25) undoStack.removeLast();
        long total = 0;
        for (String s : undoStack) total += s.length();
        while (total > 8000000L && undoStack.size() > 1) {
            total -= undoStack.removeLast().length();
        }
    }

    private void scheduleDraftSave() {
        if (destroyed) return;
        if (draftPending != null) handler.removeCallbacks(draftPending);
        final int gen;
        synchronized (draftLock) { gen = ++draftGen; }
        draftPending = new Runnable() {
            @Override public void run() {
                final String snapshot = input.getText().toString();
                final File target = draftFile;
                if (target == null) return;
                new Thread(new Runnable() {
                    @Override public void run() {
                        // Serialised with clearDraft() and generation-checked,
                        // so a stale writer can neither resurrect a cleared
                        // draft nor overwrite a newer one out of order.
                        synchronized (draftLock) {
                            if (gen != draftGen) return;
                            java.io.OutputStream out = null;
                            try {
                                out = new java.io.FileOutputStream(target);
                                out.write(snapshot.getBytes("UTF-8"));
                                out.flush();
                            } catch (Exception ignored) {
                            } finally {
                                if (out != null) try { out.close(); } catch (Exception ignored) {}
                            }
                        }
                    }
                }).start();
            }
        };
        handler.postDelayed(draftPending, 900);
    }

    private void clearDraft() {
        if (draftPending != null) handler.removeCallbacks(draftPending);
        synchronized (draftLock) {
            draftGen++;
            try {
                if (draftFile != null) draftFile.delete();
            } catch (Exception ignored) {}
        }
    }

    private void scheduleGutterUpdate() {
        handler.removeCallbacks(gutterPending);
        handler.postDelayed(gutterPending, 120);
    }

    private static final String[] ENCODINGS = {"UTF-8", "ISO-8859-1", "UTF-16LE", "UTF-16BE"};

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.editor);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.parseColor("#0A0A0A"));
            getWindow().setNavigationBarColor(Color.parseColor("#0A0A0A"));
        }
        try {
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                    & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        } catch (Exception ignored) {}

        String path = getIntent() == null ? null : getIntent().getStringExtra("path");
        if (path == null) { finish(); return; }
        file = new File(path);
        if (!file.isFile()) { toast("File not found"); finish(); return; }
        if (file.length() > FileOps.MAX_EDIT_BYTES) {
            toast("Too large to edit (" + FileOps.formatSize(file.length()) + ")");
            finish();
            return;
        }
        draftFile = new File(getCacheDir(),
                "draft_" + Integer.toHexString(file.getAbsolutePath().hashCode()) + ".txt");

        input = (EditText) findViewById(R.id.edInput);
        titleView = (TextView) findViewById(R.id.edTitle);
        metaView = (TextView) findViewById(R.id.edMeta);
        saveBtn = (TextView) findViewById(R.id.edSave);
        progressView = findViewById(R.id.edProgress);
        gutter = (TextView) findViewById(R.id.edGutter);
        gutterWrap = findViewById(R.id.edGutterWrap);
        undoBtn = (ImageButton) findViewById(R.id.edUndo);
        redoBtn = (ImageButton) findViewById(R.id.edRedo);
        int tint = Color.parseColor("#E8ECF1");
        ((ImageButton) findViewById(R.id.edBack)).setColorFilter(tint);
        undoBtn.setColorFilter(tint);
        redoBtn.setColorFilter(tint);
        ((ImageButton) findViewById(R.id.edMore)).setColorFilter(tint);
        try {
            ((android.widget.ProgressBar) progressView).setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}

        titleView.setText(file.getName());
        updateMeta();
        try { input.setHorizontallyScrolling(!wrap); } catch (Exception ignored) {}

        if (Build.VERSION.SDK_INT >= 23) {
            try {
                input.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                    @Override public void onScrollChange(View v, int sx, int sy, int osx, int osy) {
                        if (!wrap) gutter.setTranslationY(-sy);
                    }
                });
            } catch (Exception ignored) {}
        }

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (!loading) {
                    dirty = true;
                    if (applyingHistory) {
                        undoBase = s.toString();
                    } else {
                        long now = System.currentTimeMillis();
                        if (now - lastUndoPushAt >= 800) {
                            pushUndo(undoBase);
                            redoStack.clear();
                            lastUndoPushAt = now;
                        }
                        undoBase = s.toString();
                    }
                }
                if (!loading && dirty) scheduleDraftSave();
                updateSaveUi();
                updateHistoryUi();
                scheduleGutterUpdate();
            }
        });
        input.setOnKeyListener(new View.OnKeyListener() {
            @Override public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_S && event.isCtrlPressed()) {
                        save();
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_Z && event.isCtrlPressed()) {
                        if (event.isShiftPressed()) redo(); else undo();
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_Y && event.isCtrlPressed()) {
                        redo();
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_TAB) {
                        int pos = Math.max(0, input.getSelectionStart());
                        input.getText().insert(pos, "\t");
                        return true;
                    }
                }
                return false;
            }
        });
        ((ImageButton) findViewById(R.id.edBack)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onBackPressed(); }
        });
        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { save(); }
        });
        undoBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { undo(); }
        });
        redoBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { redo(); }
        });
        ((ImageButton) findViewById(R.id.edMore)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showEditorMenu(); }
        });
        updateSaveUi();
        updateHistoryUi();
        loadFile();
    }

    private void updateMeta() {
        metaView.setText(file.getAbsolutePath() + "  ·  " + FileOps.formatSize(file.length())
                + "  ·  " + charset);
    }

    // ------------------------------------------------------------------ load/save

    private void loadFile() {
        progressView.setVisibility(View.VISIBLE);
        final int mySeq = ++loadSeq;
        final File f = file;
        new Thread(new Runnable() {
            @Override public void run() {
                String text = null;
                String detected = charset;
                try {
                    InputStream in = new FileInputStream(f);
                    try {
                        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[32 * 1024];
                        int n;
                        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                        byte[] bytes = out.toByteArray();
                        int off = 0;
                        String cs = charset;
                        if (bytes.length >= 2 && ((bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF
                                || (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE)) {
                            cs = "UTF-16"; // BOM decides endianness
                        } else if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
                            off = 3;
                            cs = "UTF-8";
                        }
                        detected = cs;
                        text = new String(bytes, off, bytes.length - off, cs);
                        if (text.length() > 0 && text.charAt(0) == '\uFEFF') text = text.substring(1);
                    } finally {
                        try { in.close(); } catch (Exception ignored) {}
                    }
                } catch (Exception e) {
                    text = null;
                }
                final String result = text;
                final String detectedCs = detected;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed || mySeq != loadSeq) return;
                        progressView.setVisibility(View.GONE);
                        if (result == null) {
                            toast("Could not open file");
                            finish();
                            return;
                        }
                        charset = detectedCs;
                        loading = true;
                        input.setText(result);
                        input.setSelection(0);
                        loading = false;
                        undoBase = result;
                        savedText = result;
                        lastUndoPushAt = System.currentTimeMillis();
                        undoStack.clear();
                        redoStack.clear();
                        dirty = false;
                        gutter.setTranslationY(0);
                        updateMeta();
                        updateSaveUi();
                        updateHistoryUi();
                        updateGutter();
                        applyHighlight();
                        if (!draftOffered) {
                            draftOffered = true;
                            offerDraftRestore(result);
                        }
                    }
                });
            }
        }).start();
    }

    private void offerDraftRestore(final String loadedText) {
        if (draftFile == null || !draftFile.isFile()) return;
        if (draftFile.lastModified() <= file.lastModified()) return;
        new Thread(new Runnable() {
            @Override public void run() {
                String draft = null;
                try {
                    java.io.InputStream in = new java.io.FileInputStream(draftFile);
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    in.close();
                    draft = new String(out.toByteArray(), "UTF-8");
                } catch (Exception ignored) {}
                final String draftText = draft;
                if (draftText == null || draftText.equals(loadedText)) return;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        UiSheets.showConfirm(TextEditorActivity.this, "Restore draft?",
                                "An autosaved draft from last session is newer than this file.",
                                "Restore", false, new Runnable() {
                                    @Override public void run() {
                                        applyingHistory = true;
                                        input.setText(draftText);
                                        input.setSelection(draftText.length());
                                        applyingHistory = false;
                                        undoBase = draftText;
                                        lastUndoPushAt = System.currentTimeMillis();
                                        dirty = !draftText.equals(savedText);
                                        updateSaveUi();
                                        updateHistoryUi();
                                        updateGutter();
                                        applyHighlight();
                                        scheduleDraftSave();
                                    }
                                });
                    }
                });
            }
        }).start();
    }

    private void save() {
        if (saving) return;
        if (!dirty) { toast("No changes"); return; }
        final String snapshot = input.getText().toString();
        saving = true;
        updateSaveUi();
        final File f = file;
        final String cs = charset;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                // Write to a temp file in the same directory, then rename
                // over the original: a crash/power loss mid-write can no
                // longer truncate the user's file to empty/partial.
                File tmp = null;
                try {
                    File parent = f.getParentFile();
                    tmp = new File(parent == null ? new File("/") : parent,
                            "." + f.getName() + ".tmp-nfiles");
                    OutputStream out = null;
                    try {
                        out = new FileOutputStream(tmp);
                        out.write(snapshot.getBytes(cs));
                        out.flush();
                    } finally {
                        if (out != null) { try { out.close(); } catch (Exception ignored) {} }
                    }
                    try {
                        android.system.Os.chmod(tmp.getAbsolutePath(),
                                android.system.Os.stat(f.getAbsolutePath()).st_mode & 0777);
                    } catch (Exception ignored) {}
                    if (tmp.renameTo(f)) {
                        ok = true;
                    } else {
                        tmp.delete();
                        OutputStream out2 = null;
                        try {
                            out2 = new FileOutputStream(f);
                            out2.write(snapshot.getBytes(cs));
                            out2.flush();
                            ok = true;
                        } finally {
                            if (out2 != null) { try { out2.close(); } catch (Exception ignored) {} }
                        }
                    }
                } catch (Exception e) {
                    ok = false;
                } finally {
                    if (!ok && tmp != null) tmp.delete();
                }
                final boolean success = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) { saving = false; return; }
                        saving = false;
                        if (success) {
                            savedText = snapshot;
                            dirty = !input.getText().toString().equals(snapshot);
                            if (!dirty) clearDraft();
                            updateMeta();
                            toast("Saved");
                        } else {
                            dirty = true;
                            toast("Save failed");
                        }
                        updateSaveUi();
                    }
                });
            }
        }).start();
    }

    private void updateSaveUi() {
        saveBtn.setAlpha(dirty && !saving ? 1f : 0.4f);
        saveBtn.setText(saving ? "Saving…" : "Save");
    }

    private void updateHistoryUi() {
        undoBtn.setAlpha(undoStack.isEmpty() ? 0.35f : 1f);
        redoBtn.setAlpha(redoStack.isEmpty() ? 0.35f : 1f);
    }

    // ------------------------------------------------------------------ undo / redo

    private void undo() {
        if (undoStack.isEmpty()) { toast("Nothing to undo"); return; }
        redoStack.push(input.getText().toString());
        String prev = undoStack.pop();
        applyingHistory = true;
        input.setText(prev);
        input.setSelection(prev.length());
        applyingHistory = false;
        undoBase = prev;
        lastUndoPushAt = System.currentTimeMillis();
        dirty = !prev.equals(savedText);
        if (dirty) scheduleDraftSave();
        updateSaveUi();
        updateHistoryUi();
        updateGutter();
        applyHighlight();
    }

    private void redo() {
        if (redoStack.isEmpty()) { toast("Nothing to redo"); return; }
        pushUndo(input.getText().toString());
        String next = redoStack.pop();
        applyingHistory = true;
        input.setText(next);
        input.setSelection(next.length());
        applyingHistory = false;
        undoBase = next;
        lastUndoPushAt = System.currentTimeMillis();
        dirty = !next.equals(savedText);
        if (dirty) scheduleDraftSave();
        updateSaveUi();
        updateHistoryUi();
        updateGutter();
        applyHighlight();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        loadSeq++;
        if (draftPending != null) handler.removeCallbacks(draftPending);
        handler.removeCallbacks(gutterPending);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ gutter

    private void updateGutter() {
        if (gutter == null) return;
        if (wrap) {
            gutterWrap.setVisibility(View.GONE);
            return;
        }
        gutterWrap.setVisibility(View.VISIBLE);
        CharSequence t = input.getText();
        int lines = 1;
        for (int i = 0; i < t.length(); i++) if (t.charAt(i) == '\n') lines++;
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= lines; i++) {
            if (i > 1) sb.append('\n');
            sb.append(i);
        }
        gutter.setText(sb.toString());
        android.graphics.Paint.FontMetrics fm = input.getPaint().getFontMetrics();
        int lh = (int) (fm.descent - fm.ascent + fm.leading + 0.5f);
        if (lh <= 0) lh = dp(19);
        ViewGroup.LayoutParams lp = gutter.getLayoutParams();
        lp.height = lines * lh + dp(28);
        gutter.setLayoutParams(lp);
    }

    // ------------------------------------------------------------------ menu

    private void showEditorMenu() {
        String[] labels = {
                "Find & replace…",
                "Go to line…",
                "Encoding: " + charset + " (tap to change)",
                wrap ? "Word wrap: On" : "Word wrap: Off"
        };
        UiSheets.showActions(this, file.getName(), "Editor", labels, -1, new UiSheets.Listener() {
            @Override public void onPick(int i) {
                if (i == 0) showFindReplace();
                else if (i == 1) showGoToLine();
                else if (i == 2) cycleEncoding();
                else toggleWrap();
            }
        });
    }

    private void showGoToLine() {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(18), dp(20), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(0);
        bg.setColor(Color.parseColor("#171717"));
        bg.setStroke(dp(1), Color.parseColor("#2B2B2B"));
        card.setBackgroundDrawable(bg);
        TextView t = new TextView(this);
        t.setText("Go to line");
        t.setTextSize(16);
        t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setTextColor(Color.parseColor("#E8ECF1"));
        card.addView(t);
        final EditText lineInput = field(card, "Line number");
        lineInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        row.setPadding(0, dp(16), 0, 0);
        TextView go = footButton("Go", true);
        row.addView(go);
        card.addView(row);
        go.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String val = lineInput.getText().toString().trim();
                d.dismiss();
                try {
                    gotoLine(Integer.parseInt(val));
                } catch (Exception e) {
                    toast("Invalid line number");
                }
            }
        });
        d.setContentView(card);
        d.setCancelable(true);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            android.view.WindowManager.LayoutParams p = w.getAttributes();
            p.width = (int) (getResources().getDisplayMetrics().widthPixels - dp(48));
            p.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            w.setAttributes(p);
        }
        d.show();
        lineInput.requestFocus();
    }

    private void gotoLine(int line) {
        String text = input.getText().toString();
        int total = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') total++;
        if (line < 1) line = 1;
        if (line > total) line = total;
        int offset = 0;
        int current = 1;
        while (current < line && offset < text.length()) {
            if (text.charAt(offset) == '\n') current++;
            offset++;
        }
        input.requestFocus();
        input.setSelection(offset);
        final int target = offset;
        input.post(new Runnable() {
            @Override public void run() {
                try {
                    android.text.Layout layout = input.getLayout();
                    if (layout != null) {
                        int y = layout.getLineTop(layout.getLineForOffset(target));
                        input.scrollTo(input.getScrollX(), Math.max(0, y - dp(40)));
                    }
                } catch (Exception ignored) {}
            }
        });
    }

    private void toggleWrap() {
        wrap = !wrap;
        try {
            input.setHorizontallyScrolling(!wrap);
        } catch (Exception ignored) {}
        gutter.setTranslationY(0);
        updateGutter();
        toast(wrap ? "Word wrap on" : "Word wrap off");
    }

    private void cycleEncoding() {
        int idx = -1;
        for (int i = 0; i < ENCODINGS.length; i++) if (ENCODINGS[i].equals(charset)) idx = i;
        final String next = ENCODINGS[(idx + 1) % ENCODINGS.length];
        Runnable go = new Runnable() {
            @Override public void run() {
                charset = next;
                loadFile();
            }
        };
        if (dirty) {
            UiSheets.showConfirm(this, "Reload file?",
                    "Unsaved changes will be lost.", "Reload", true, go);
        } else {
            go.run();
        }
    }

    // ------------------------------------------------------------------ find & replace

    private void showFindReplace() {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(18), dp(20), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(0);
        bg.setColor(Color.parseColor("#171717"));
        bg.setStroke(dp(1), Color.parseColor("#2B2B2B"));
        card.setBackgroundDrawable(bg);

        TextView t = new TextView(this);
        t.setText("Find & replace");
        t.setTextSize(16);
        t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setTextColor(Color.parseColor("#E8ECF1"));
        card.addView(t);

        final EditText find = field(card, "Find");
        final EditText repl = field(card, "Replace with");

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        row.setPadding(0, dp(16), 0, 0);
        TextView findBtn = footButton("Find next", true);
        TextView replaceBtn = footButton("Replace", false);
        TextView allBtn = footButton("Replace all", false);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.leftMargin = dp(10);
        replaceBtn.setLayoutParams(lp1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.leftMargin = dp(10);
        allBtn.setLayoutParams(lp2);
        row.addView(findBtn);
        row.addView(replaceBtn);
        row.addView(allBtn);
        card.addView(row);

        findBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { findNext(find.getText().toString(), false); }
        });
        replaceBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String q = find.getText().toString();
                String r = repl.getText().toString();
                if (q.length() == 0) return;
                int s = input.getSelectionStart(), e = input.getSelectionEnd();
                String sel = (s >= 0 && e > s && e <= input.getText().length())
                        ? input.getText().toString().substring(s, e) : "";
                if (!sel.equals(q)) {
                    if (findNext(q, false) < 0) return;
                    s = input.getSelectionStart();
                    e = input.getSelectionEnd();
                }
                input.getText().replace(s, e, r);
                input.setSelection(s + r.length());
                applyHighlight();
            }
        });
        allBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String q = find.getText().toString();
                String r = repl.getText().toString();
                if (q.length() == 0) return;
                String text = input.getText().toString();
                int count = 0;
                int idx = 0;
                while (true) {
                    int at = text.indexOf(q, idx);
                    if (at < 0) break;
                    count++;
                    idx = at + Math.max(1, q.length());
                }
                if (count == 0) { toast("Not found"); return; }
                pushUndo(text); // replace-all is a single undo step
                redoStack.clear();
                lastUndoPushAt = System.currentTimeMillis(); // suppress watcher push
                input.setText(text.replace(q, r));
                undoBase = input.getText().toString();
                input.setSelection(0);
                applyHighlight();
                toast("Replaced " + count);
            }
        });

        d.setContentView(card);
        d.setCancelable(true);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            android.view.WindowManager.LayoutParams p = w.getAttributes();
            p.width = (int) (getResources().getDisplayMetrics().widthPixels - dp(48));
            p.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            w.setAttributes(p);
        }
        d.show();
        find.requestFocus();
    }

    private EditText field(LinearLayout parent, String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(14);
        e.setTextColor(Color.parseColor("#E8ECF1"));
        e.setHintTextColor(Color.parseColor("#697586"));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(0);
        bg.setColor(Color.parseColor("#242424"));
        bg.setStroke(dp(1), Color.parseColor("#3D3D3D"));
        e.setBackgroundDrawable(bg);
        e.setPadding(dp(14), dp(11), dp(14), dp(11));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        e.setLayoutParams(lp);
        parent.addView(e);
        return e;
    }

    private int findNext(String q, boolean fromStart) {
        if (q == null || q.length() == 0) return -1;
        String text = input.getText().toString();
        int from = fromStart ? 0 : Math.max(0, input.getSelectionEnd());
        int idx = text.indexOf(q, from);
        if (idx < 0) idx = text.indexOf(q, 0);
        if (idx < 0) {
            toast("Not found");
            return -1;
        }
        input.setSelection(idx, idx + q.length());
        input.requestFocus();
        return idx;
    }

    // ------------------------------------------------------------------ highlighting

    private void applyHighlight() {
        try {
            Editable e = input.getText();
            int len = e.length();
            if (len == 0 || len > 200000) return;
            ForegroundColorSpan[] old = e.getSpans(0, len, ForegroundColorSpan.class);
            for (ForegroundColorSpan s : old) e.removeSpan(s);
            StyleSpan[] oldStyles = e.getSpans(0, len, StyleSpan.class);
            for (StyleSpan s : oldStyles) e.removeSpan(s);

            String ext = "";
            String name = file.getName().toLowerCase();
            int dot = name.lastIndexOf('.');
            if (dot > 0) ext = name.substring(dot + 1);

            boolean cLike = ext.equals("java") || ext.equals("c") || ext.equals("h")
                    || ext.equals("cpp") || ext.equals("hpp") || ext.equals("cs")
                    || ext.equals("js") || ext.equals("ts") || ext.equals("jsx")
                    || ext.equals("tsx") || ext.equals("kt") || ext.equals("kts")
                    || ext.equals("go") || ext.equals("rs") || ext.equals("swift")
                    || ext.equals("scala") || ext.equals("php") || ext.equals("css")
                    || ext.equals("scss") || ext.equals("dart") || ext.equals("groovy");
            boolean hashComment = ext.equals("py") || ext.equals("sh") || ext.equals("rb")
                    || ext.equals("pl") || ext.equals("yaml") || ext.equals("yml")
                    || ext.equals("toml") || ext.equals("ini") || ext.equals("r")
                    || ext.equals("bash") || ext.equals("zsh") || ext.equals("conf")
                    || ext.equals("properties");

            int commentColor = Color.parseColor("#697586");
            int stringColor = Color.parseColor("#FFC75F");
            int numberColor = Color.parseColor("#FF9966");
            int keywordColor = Color.parseColor("#E8ECF1");

            if (cLike) {
                spanPattern(e, "/\\*[\\s\\S]*?\\*/", commentColor, true);
                spanPattern(e, "//[^\\n]*", commentColor, true);
            }
            if (ext.equals("lua") || ext.equals("sql")) {
                spanPattern(e, "--[^\\n]*", commentColor, true);
            }
            if (hashComment) {
                spanPattern(e, "#[^\\n]*", commentColor, true);
            }
            if (ext.equals("html") || ext.equals("xml") || ext.equals("htm")) {
                spanPattern(e, "<!--[\\s\\S]*?-->", commentColor, true);
            }
            spanPattern(e, "\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|`(?:\\\\.|[^`\\\\])*`",
                    stringColor, false);
            spanPattern(e, "\\b\\d+(?:\\.\\d+)?\\b", numberColor, false);
            spanPattern(e, "\\b(public|private|protected|static|final|class|interface|extends|implements|"
                    + "return|if|else|for|while|new|import|package|void|int|long|double|float|boolean|"
                    + "char|byte|short|this|super|try|catch|finally|throw|throws|switch|case|break|"
                    + "continue|default|do|instanceof|var|val|fun|func|def|function|let|const|async|"
                    + "await|yield|enum|struct|typedef|sizeof|unsigned|signed|volatile|abstract|override|"
                    + "synchronized|transient|native|goto|in|of|is|as|type|namespace|using|include|from|"
                    + "print|echo|pass|lambda|with|del|global|nonlocal|assert|raise|except|elif|"
                    + "module|export|go|defer|chan|range|map|select|fallthrough)\\b",
                    keywordColor, false);
        } catch (Exception ignored) {}
    }

    private void spanPattern(Editable e, String regex, int color, boolean italic) {
        Pattern p = Pattern.compile(regex);
        Matcher m = p.matcher(e);
        while (m.find()) {
            e.setSpan(new ForegroundColorSpan(color), m.start(), m.end(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (italic) {
                e.setSpan(new StyleSpan(Typeface.ITALIC), m.start(), m.end(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
    }

    // ------------------------------------------------------------------ back / dialog / util

    @Override public void onBackPressed() {
        if (dirty) showDiscardConfirm();
        else super.onBackPressed();
    }

    private void showDiscardConfirm() {
        final Dialog d = new Dialog(this, R.style.CardDialog);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(18), dp(20), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(0);
        bg.setColor(Color.parseColor("#171717"));
        bg.setStroke(dp(1), Color.parseColor("#2B2B2B"));
        card.setBackgroundDrawable(bg);

        TextView t = new TextView(this);
        t.setText("Discard changes?");
        t.setTextSize(16);
        t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setTextColor(Color.parseColor("#E8ECF1"));
        card.addView(t);

        TextView msg = new TextView(this);
        msg.setText("You have unsaved changes in " + file.getName() + ".");
        msg.setTextSize(14);
        msg.setTextColor(Color.parseColor("#AEB9C6"));
        msg.setPadding(0, dp(8), 0, 0);
        card.addView(msg);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        foot.setPadding(0, dp(16), 0, 0);

        TextView keep = footButton("Keep editing", false);
        TextView discard = footButton("Discard", true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(10);
        discard.setLayoutParams(lp);
        foot.addView(keep);
        foot.addView(discard);
        card.addView(foot);

        keep.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        discard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); dirty = false; clearDraft(); finish(); }
        });

        d.setContentView(card);
        d.setCancelable(true);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            android.view.WindowManager.LayoutParams p = w.getAttributes();
            p.width = (int) (getResources().getDisplayMetrics().widthPixels - dp(48));
            p.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            w.setAttributes(p);
        }
        d.show();
    }

    private TextView footButton(String text, boolean danger) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(14);
        b.setTypeface(b.getTypeface(), Typeface.BOLD);
        b.setPadding(dp(18), dp(10), dp(18), dp(10));
        if (danger) {
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(0);
            g.setColor(Color.parseColor("#FF6B5E"));
            b.setBackgroundDrawable(g);
            b.setTextColor(Color.WHITE);
        } else {
            b.setTextColor(Color.parseColor("#8B96A5"));
        }
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
