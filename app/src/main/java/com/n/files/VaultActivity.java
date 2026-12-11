package com.n.files;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;

import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Encrypted vault: AES-GCM files under app storage, key from a vault password (PBKDF2). */
public class VaultActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private File vaultDir;
    private ListView listView;
    private TextView emptyView, subView, actionBtn;
    private View progressView;
    private RowListAdapter adapter;
    private SecretKey key;
    private volatile boolean destroyed;
    private final ArrayList<File> files = new ArrayList<File>();

    private interface VaultListener { boolean onPassword(String pw); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.list_screen);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.parseColor("#0A0A0A"));
            getWindow().setNavigationBarColor(Color.parseColor("#0A0A0A"));
        }
        vaultDir = new File(getExternalFilesDir(null), ".vault");
        vaultDir.mkdirs();

        listView = (ListView) findViewById(R.id.screenList);
        emptyView = (TextView) findViewById(R.id.screenEmpty);
        subView = (TextView) findViewById(R.id.screenSub);
        actionBtn = (TextView) findViewById(R.id.screenAction);
        progressView = findViewById(R.id.screenProgress);
        ((TextView) findViewById(R.id.screenTitle)).setText("Vault");
        ((ImageButton) findViewById(R.id.screenBack)).setColorFilter(Color.parseColor("#E8ECF1"));
        try {
            ((android.widget.ProgressBar) progressView).setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}
        ((ImageButton) findViewById(R.id.screenBack)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        actionBtn.setText("Add files");
        actionBtn.setTextColor(Color.parseColor("#E8ECF1"));
        actionBtn.setVisibility(View.GONE);
        actionBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickFiles(); }
        });

        adapter = new RowListAdapter(this);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                showEntryActions(files.get(pos));
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View view, int pos, long id) {
                showEntryActions(files.get(pos));
                return true;
            }
        });

        refreshList();
        if (!isInitialized()) {
            subView.setText("Set a vault password to begin");
            showVaultInput("Set vault password", "Create", new VaultListener() {
                @Override public boolean onPassword(String pw) {
                    if (pw.length() < 6) { toast("Use at least 6 characters"); return false; }
                    initVault(pw);
                    onUnlocked();
                    return true;
                }
            });
        } else {
            subView.setText("Locked");
            promptUnlock();
        }
    }

    private boolean isInitialized() {
        return getSharedPreferences("vault", MODE_PRIVATE).getString("salt", null) != null;
    }

    private SecretKey derive(String pw, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(pw.toCharArray(), salt, 60000, 256);
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] bits = f.generateSecret(spec).getEncoded();
            try {
                return new SecretKeySpec(bits, "AES"); // clones the array
            } finally {
                Arrays.fill(bits, (byte) 0);
            }
        } finally {
            spec.clearPassword();
        }
    }

    private byte[] encryptBytes(SecretKey k, byte[] data) throws Exception {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, k, new GCMParameterSpec(128, iv));
        byte[] ct = c.doFinal(data);
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return out;
    }

    private byte[] decryptBytes(SecretKey k, byte[] data) throws Exception {
        byte[] iv = Arrays.copyOfRange(data, 0, 12);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(128, iv));
        return c.doFinal(data, 12, data.length - 12);
    }

    private void initVault(String pw) {
        try {
            byte[] salt = new byte[16];
            new SecureRandom().nextBytes(salt);
            key = derive(pw, salt);
            byte[] check = encryptBytes(key, "NFILES_VAULT_OK".getBytes("UTF-8"));
            getSharedPreferences("vault", MODE_PRIVATE).edit()
                    .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                    .putString("check", Base64.encodeToString(check, Base64.NO_WRAP))
                    .apply();
        } catch (Exception e) {
            toast("Could not create vault");
        }
    }

    private boolean tryUnlock(String pw) {
        try {
            String saltB = getSharedPreferences("vault", MODE_PRIVATE).getString("salt", null);
            String checkB = getSharedPreferences("vault", MODE_PRIVATE).getString("check", null);
            if (saltB == null || checkB == null) return false;
            SecretKey k = derive(pw, Base64.decode(saltB, Base64.NO_WRAP));
            byte[] plain = decryptBytes(k, Base64.decode(checkB, Base64.NO_WRAP));
            if ("NFILES_VAULT_OK".equals(new String(plain, "UTF-8"))) {
                key = k;
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void promptUnlock() {
        showVaultInput("Unlock vault", "Unlock", new VaultListener() {
            @Override public boolean onPassword(String pw) {
                if (tryUnlock(pw)) {
                    onUnlocked();
                    return true;
                }
                toast("Wrong password");
                return false;
            }
        });
    }

    private void onUnlocked() {
        actionBtn.setVisibility(View.VISIBLE);
        refreshList();
    }

    private void refreshList() {
        files.clear();
        File[] kids = vaultDir.listFiles();
        if (kids != null) {
            for (File f : kids) if (f.isFile()) files.add(f);
        }
        Collections.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        ArrayList<RowListAdapter.Entry> rows = new ArrayList<RowListAdapter.Entry>();
        for (File f : files) {
            rows.add(new RowListAdapter.Entry(f.getName(),
                    FileOps.formatSize(f.length()) + "  ·  encrypted", new FileItem(f)));
        }
        adapter.setEntries(rows);
        if (rows.isEmpty()) {
            emptyView.setText(key == null ? "Locked" : "Vault is empty.\nTap Add files to encrypt something.");
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }
        subView.setText(key == null ? "Locked"
                : "Unlocked  ·  " + files.size() + (files.size() == 1 ? " file" : " files"));
    }

    // file crypto ---------------------------------------------------------

    private void encryptStream(InputStream in, File dest) throws Exception {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        OutputStream out = new FileOutputStream(dest);
        try {
            out.write(new byte[]{'N', 'V', '1', 0, (byte) iv.length});
            out.write(iv);
            CipherOutputStream cos = new CipherOutputStream(out, c);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) cos.write(buf, 0, n);
            cos.close();
        } finally {
            try { out.close(); } catch (Exception ignored) {}
        }
    }

    private void decryptStream(File src, File dest) throws Exception {
        InputStream in = new FileInputStream(src);
        try {
            byte[] header = new byte[5];
            int hread = 0;
            while (hread < 5) {
                int n = in.read(header, hread, 5 - hread);
                if (n < 0) throw new Exception("Not a vault file");
                hread += n;
            }
            if (header[0] != 'N' || header[1] != 'V' || header[2] != '1') {
                throw new Exception("Not a vault file");
            }
            int ivLen = header[4] & 0xFF;
            byte[] iv = new byte[ivLen];
            int read = 0;
            while (read < ivLen) {
                int n = in.read(iv, read, ivLen - read);
                if (n < 0) throw new Exception("Truncated vault file");
                read += n;
            }
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            // Drive the Cipher manually and call doFinal(): with
            // CipherInputStream the GCM tag was not reliably verified on
            // some Android versions, silently emitting garbage plaintext
            // for wrong-password/corrupt files. doFinal() throws
            // AEADBadTagException when the tag does not match.
            OutputStream out = new FileOutputStream(dest);
            boolean completed = false;
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    byte[] dec = c.update(buf, 0, n);
                    if (dec != null && dec.length > 0) out.write(dec);
                }
                byte[] fin = c.doFinal();
                if (fin != null && fin.length > 0) out.write(fin);
                out.flush();
                completed = true;
            } finally {
                try { out.close(); } catch (Exception ignored) {}
                if (!completed) dest.delete();
            }
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    // add files -----------------------------------------------------------

    private static final int REQ_ADD = 9202;

    private void pickFiles() {
        if (key == null) { promptUnlock(); return; }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_ADD);
        } catch (Exception e) {
            toast("No file picker available");
        }
    }

    private String queryName(Uri uri) {
        String name = null;
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        if (name == null || name.length() == 0) name = uri.getLastPathSegment();
        if (name == null || name.length() == 0) name = "file";
        return name.replace('/', '_').replace('\\', '_');
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_ADD || resultCode != RESULT_OK || data == null) return;
        final ArrayList<Uri> uris = new ArrayList<Uri>();
        if (data.getClipData() != null) {
            int count = data.getClipData().getItemCount();
            for (int i = 0; i < count; i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty() || key == null) return;
        progressView.setVisibility(View.VISIBLE);
        new Thread(new Runnable() {
            @Override public void run() {
                int ok = 0;
                for (Uri uri : uris) {
                    InputStream in = null;
                    File dest = null;
                    try {
                        in = getContentResolver().openInputStream(uri);
                        if (in == null) continue;
                        dest = FileOps.uniqueDest(vaultDir, queryName(uri));
                        encryptStream(in, dest);
                        ok++;
                    } catch (Exception e) {
                        if (dest != null) dest.delete();
                    } finally {
                        if (in != null) try { in.close(); } catch (Exception ignored) {}
                    }
                }
                final int done = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        progressView.setVisibility(View.GONE);
                        refreshList();
                        toast(done == 0 ? "Could not add files"
                                : "Added " + done + (done == 1 ? " file" : " files") + " to vault");
                    }
                });
            }
        }).start();
    }

    // entry actions -------------------------------------------------------

    private void showEntryActions(final File entry) {
        UiSheets.showActions(this, entry.getName(), FileOps.formatSize(entry.length()) + "  ·  encrypted",
                new String[]{"Open", "Download decrypted", "Delete permanently"}, 2,
                new UiSheets.Listener() {
                    @Override public void onPick(int i) {
                        if (i == 0) openEntry(entry, false);
                        else if (i == 1) openEntry(entry, true);
                        else confirmDelete(entry);
                    }
                });
    }

    private void openEntry(final File entry, final boolean toDownloads) {
        if (key == null) { promptUnlock(); return; }
        progressView.setVisibility(View.VISIBLE);
        new Thread(new Runnable() {
            @Override public void run() {
                File dest = null;
                boolean ok = true;
                try {
                    if (toDownloads) {
                        File dir = new File(Environment.getExternalStorageDirectory(), "Download");
                        dir.mkdirs();
                        dest = FileOps.uniqueDest(dir, entry.getName());
                    } else {
                        File dir = new File(getCacheDir(), "vault_open");
                        dir.mkdirs();
                        dest = new File(dir, entry.getName());
                        if (dest.exists()) dest.delete();
                    }
                    decryptStream(entry, dest);
                } catch (Exception e) {
                    ok = false;
                }
                final File result = dest;
                final boolean success = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        progressView.setVisibility(View.GONE);
                        if (!success || result == null || !result.isFile()) {
                            if (result != null) result.delete();
                            toast("Could not decrypt file");
                            return;
                        }
                        if (toDownloads) toast("Saved to " + result.getAbsolutePath());
                        else FileOpener.open(VaultActivity.this, new FileItem(result));
                    }
                });
            }
        }).start();
    }

    private void confirmDelete(final File entry) {
        UiSheets.showConfirm(this, "Delete permanently?",
                "\"" + entry.getName() + "\" will be removed from the vault forever.",
                "Delete", true, new Runnable() {
                    @Override public void run() {
                        entry.delete();
                        refreshList();
                        toast("Deleted");
                    }
                });
    }

    // password input dialog ----------------------------------------------

    private void showVaultInput(String title, String positive, final VaultListener listener) {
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
        t.setText(title);
        t.setTextSize(16);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setTextColor(Color.parseColor("#E8ECF1"));
        card.addView(t);

        final EditText input = new EditText(this);
        input.setHint("Password");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        input.setSingleLine(true);
        input.setTextSize(15);
        input.setTextColor(Color.parseColor("#E8ECF1"));
        input.setHintTextColor(Color.parseColor("#9A9A9A"));
        input.setBackgroundResource(R.drawable.bg_input);
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        input.setLayoutParams(lp);
        card.addView(input);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        foot.setPadding(0, dp(16), 0, 0);
        TextView cancel = new TextView(this);
        cancel.setText("Cancel");
        cancel.setTextSize(14);
        cancel.setTypeface(cancel.getTypeface(), android.graphics.Typeface.BOLD);
        cancel.setPadding(dp(18), dp(10), dp(18), dp(10));
        cancel.setTextColor(Color.parseColor("#8B96A5"));
        foot.addView(cancel);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });

        TextView ok = new TextView(this);
        ok.setText(positive);
        ok.setTextSize(14);
        ok.setTypeface(ok.getTypeface(), android.graphics.Typeface.BOLD);
        ok.setPadding(dp(18), dp(10), dp(18), dp(10));
        GradientDrawable og = new GradientDrawable();
        og.setCornerRadius(0);
        og.setColor(Color.parseColor("#E8ECF1"));
        ok.setBackgroundDrawable(og);
        ok.setTextColor(Color.parseColor("#0A0A0A"));
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okLp.leftMargin = dp(10);
        ok.setLayoutParams(okLp);
        foot.addView(ok);
        card.addView(foot);

        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener.onPassword(input.getText().toString())) d.dismiss();
            }
        });
        d.setContentView(card);
        // Cancelable (Back/outside tap): the old non-cancelable dialog with
        // no Cancel button trapped the user on this screen entirely.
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
        input.requestFocus();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        key = null; // drop key reference promptly
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
