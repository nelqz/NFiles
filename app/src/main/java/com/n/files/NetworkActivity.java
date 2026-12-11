package com.n.files;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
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

import com.jcraft.jsch.Channel;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;

import jcifs.smb.SmbFile;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Properties;
import java.util.Vector;

/** FTP / SFTP browser: connect, browse, download to Downloads, delete remote. */
public class NetworkActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());

    private static class RemoteEntry {
        String name, path;
        boolean dir;
        long size, time;
    }

    private interface RemoteClient {
        ArrayList<RemoteEntry> list(String path) throws Exception;
        void download(String path, File dest) throws Exception;
        void upload(InputStream in, String remotePath) throws Exception;
        void delete(RemoteEntry e) throws Exception;
        void disconnect();
        default void cancelPrompt() {}
    }

    /** Percent-encode each path segment (spaces/#/% in names broke URLs). */
    private static String encodePath(String p) {
        String[] seg = p.split("/", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < seg.length; i++) {
            if (i > 0) sb.append('/');
            try {
                sb.append(java.net.URLEncoder.encode(seg[i], "UTF-8").replace("+", "%20"));
            } catch (Exception e) {
                sb.append(seg[i]);
            }
        }
        return sb.toString();
    }

    private static String joinPath(String dir, String name) {
        if (dir == null || dir.length() == 0 || "/".equals(dir)) return "/" + name;
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }

    private static class FtpClient implements RemoteClient {
        private final FTPClient ftp = new FTPClient();
        FtpClient(String host, int port, String user, String pass) throws Exception {
            ftp.setControlEncoding("UTF-8");
            ftp.setConnectTimeout(15000);
            ftp.setDataTimeout(60000);
            try {
                ftp.connect(host, port);
                ftp.login(user, pass);
                ftp.setFileType(FTP.BINARY_FILE_TYPE);
                ftp.enterLocalPassiveMode();
            } catch (Exception e) {
                // Constructor failure used to leak the connected socket:
                // the caller never receives the client to disconnect.
                try { ftp.disconnect(); } catch (Exception ignored) {}
                throw e;
            }
        }
        @Override public ArrayList<RemoteEntry> list(String path) throws Exception {
            FTPFile[] arr = ftp.listFiles(path);
            ArrayList<RemoteEntry> out = new ArrayList<RemoteEntry>();
            if (arr != null) {
                for (FTPFile f : arr) {
                    if (".".equals(f.getName()) || "..".equals(f.getName())) continue;
                    RemoteEntry e = new RemoteEntry();
                    e.name = f.getName();
                    e.path = joinPath(path, e.name);
                    e.dir = f.isDirectory();
                    e.size = f.getSize();
                    e.time = f.getTimestamp() == null ? 0 : f.getTimestamp().getTimeInMillis();
                    out.add(e);
                }
            }
            return out;
        }
        @Override public void download(String path, File dest) throws Exception {
            ftp.enterLocalPassiveMode();
            OutputStream out = new FileOutputStream(dest);
            boolean ok;
            try {
                ok = ftp.retrieveFile(path, out);
            } finally {
                try { out.close(); } catch (Exception ignored) {}
            }
            if (!ok) throw new Exception("Download failed: " + ftp.getReplyString());
        }
        @Override public void upload(InputStream in, String remotePath) throws Exception {
            ftp.enterLocalPassiveMode();
            if (!ftp.storeFile(remotePath, in)) throw new Exception("Upload failed: " + ftp.getReplyString());
        }
        @Override public void delete(RemoteEntry e) throws Exception {
            boolean ok = e.dir ? ftp.removeDirectory(e.path) : ftp.deleteFile(e.path);
            if (!ok) throw new Exception("Delete failed");
        }
        @Override public void disconnect() {
            try { ftp.logout(); } catch (Exception ignored) {}
            try { ftp.disconnect(); } catch (Exception ignored) {}
        }
    }

    /** Trust-on-first-use host key store (host|base64key per line). */
    private static class TofuRepo implements HostKeyRepository {
        private final File store;
        private final HashMap<String, String> known = new HashMap<String, String>(); // host|b64 -> type

        TofuRepo(File store) {
            this.store = store;
            try {
                if (store.isFile()) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(
                            new java.io.FileInputStream(store), "UTF-8"));
                    String line;
                    while ((line = br.readLine()) != null) {
                        int a = line.indexOf('|');
                        int b = a < 0 ? -1 : line.indexOf('|', a + 1);
                        if (a > 0 && b > a) {
                            known.put(line.substring(0, a) + "|" + line.substring(a + 1, b),
                                    line.substring(b + 1));
                        }
                    }
                    br.close();
                }
            } catch (Exception ignored) {}
        }

        private static String b64(byte[] key) {
            return android.util.Base64.encodeToString(key, android.util.Base64.NO_WRAP);
        }

        @Override public String getKnownHostsRepositoryID() {
            return "NFilesTOFU";
        }

        @Override public int check(String host, byte[] key) {
            if (known.containsKey(host + "|" + b64(key))) return 2; // ADDED
            // Host known but key differs: report UNKNOWN_CHANGED (1) so
            // JSch warns properly instead of treating it as a first visit.
            for (String k : known.keySet()) {
                int sep = k.indexOf('|');
                if (sep > 0 && k.substring(0, sep).equals(host)) return 1;
            }
            return 0; // UNKNOWN
        }

        @Override public void remove(String host, String type) {
            ArrayList<String> drop = new ArrayList<String>();
            for (String k : known.keySet()) {
                int sep = k.indexOf('|');
                if (sep > 0 && k.substring(0, sep).equals(host) && type.equals(known.get(k))) drop.add(k);
            }
            for (String k : drop) known.remove(k);
            persist();
        }

        @Override public HostKey[] getHostKey() {
            ArrayList<HostKey> list = new ArrayList<HostKey>();
            for (String k : known.keySet()) {
                int sep = k.indexOf('|');
                if (sep < 0) continue;
                try {
                    list.add(new HostKey(k.substring(0, sep),
                            android.util.Base64.decode(k.substring(sep + 1), android.util.Base64.NO_WRAP)));
                } catch (Exception ignored) {}
            }
            return list.toArray(new HostKey[list.size()]);
        }

        @Override public HostKey[] getHostKey(String host, String type) {
            ArrayList<HostKey> list = new ArrayList<HostKey>();
            for (String k : known.keySet()) {
                int sep = k.indexOf('|');
                if (sep < 0) continue;
                if (k.substring(0, sep).equals(host) && type.equals(known.get(k))) {
                    try {
                        list.add(new HostKey(host,
                                android.util.Base64.decode(k.substring(sep + 1), android.util.Base64.NO_WRAP)));
                    } catch (Exception ignored) {}
                }
            }
            return list.isEmpty() ? null : list.toArray(new HostKey[list.size()]);
        }

        @Override public void add(HostKey key, com.jcraft.jsch.UserInfo ui) {
            String kb;
            try {
                kb = b64(android.util.Base64.decode(key.getKey(), android.util.Base64.NO_WRAP));
            } catch (Exception e) {
                kb = key.getKey();
            }
            known.put(key.getHost() + "|" + kb, key.getType());
            persist();
        }

        @Override public void remove(String host, String type, byte[] key) {
            known.remove(host + "|" + b64(key));
            persist();
        }

        private void persist() {
            try {
                FileOutputStream out = new FileOutputStream(store);
                for (String k : known.keySet()) {
                    int sep = k.indexOf('|');
                    out.write((k.substring(0, sep) + "|" + k.substring(sep + 1) + "|"
                            + known.get(k) + "\n").getBytes("UTF-8"));
                }
                out.close();
            } catch (Exception ignored) {}
        }
    }

    /** Interactive trust prompt: JSch calls promptYesNo on the connect thread;
     *  we show a dialog on the UI thread and block until the user answers. */
    private static class TofuUserInfo implements com.jcraft.jsch.UserInfo {
        private final android.content.Context ctx;
        private final String password;
        private final String passphrase;
        private volatile Dialog dialog;
        private volatile java.util.concurrent.CountDownLatch latch;

        TofuUserInfo(android.content.Context ctx, String password, String passphrase) {
            this.ctx = ctx;
            this.password = password;
            this.passphrase = passphrase;
        }

        /** Called from Activity.onDestroy: unblock the connect thread and
         *  drop the dialog instead of hanging up to 120s (leaking the
         *  whole activity + session) behind a dead window. */
        void cancel() {
            final Dialog d = dialog;
            if (d != null) {
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override public void run() {
                        try { d.dismiss(); } catch (Exception ignored) {}
                    }
                });
            }
            java.util.concurrent.CountDownLatch l = latch;
            if (l != null) l.countDown();
        }

        @Override public String getPassword() { return password; }
        @Override public boolean promptPassword(String message) { return password != null; }
        @Override public String getPassphrase() { return passphrase; }
        @Override public boolean promptPassphrase(String message) { return passphrase != null; }
        @Override public void showMessage(String message) {}

        @Override public boolean promptYesNo(final String message) {
            final boolean[] answer = {false};
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            this.latch = latch;
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override public void run() {
                    final Dialog d = new Dialog(ctx, R.style.CardDialog);
                    dialog = d;
                    LinearLayout card = new LinearLayout(ctx);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setPadding(40, 36, 40, 32);
                    GradientDrawable bg = new GradientDrawable();
                    bg.setCornerRadius(0);
                    bg.setColor(Color.parseColor("#171717"));
                    bg.setStroke(2, Color.parseColor("#2B2B2B"));
                    card.setBackgroundDrawable(bg);
                    TextView t = new TextView(ctx);
                    t.setText("Unknown host key");
                    t.setTextSize(16);
                    t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
                    t.setTextColor(Color.parseColor("#E8ECF1"));
                    card.addView(t);
                    TextView msg = new TextView(ctx);
                    msg.setText(message);
                    msg.setTextSize(13);
                    msg.setTextColor(Color.parseColor("#AEB9C6"));
                    msg.setPadding(0, 12, 0, 0);
                    card.addView(msg);
                    LinearLayout foot = new LinearLayout(ctx);
                    foot.setOrientation(LinearLayout.HORIZONTAL);
                    foot.setGravity(Gravity.END);
                    foot.setPadding(0, 28, 0, 0);
                    TextView no = new TextView(ctx);
                    no.setText("Don't trust");
                    no.setTextSize(14);
                    no.setTypeface(no.getTypeface(), android.graphics.Typeface.BOLD);
                    no.setPadding(28, 16, 28, 16);
                    no.setTextColor(Color.parseColor("#8B96A5"));
                    TextView yes = new TextView(ctx);
                    yes.setText("Trust");
                    yes.setTextSize(14);
                    yes.setTypeface(yes.getTypeface(), android.graphics.Typeface.BOLD);
                    yes.setPadding(28, 16, 28, 16);
                    GradientDrawable yg = new GradientDrawable();
                    yg.setCornerRadius(0);
                    yg.setColor(Color.parseColor("#E8ECF1"));
                    yes.setBackgroundDrawable(yg);
                    yes.setTextColor(Color.parseColor("#0A0A0A"));
                    LinearLayout.LayoutParams ylp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    ylp.leftMargin = 16;
                    yes.setLayoutParams(ylp);
                    foot.addView(no);
                    foot.addView(yes);
                    card.addView(foot);
                    no.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            answer[0] = false;
                            d.dismiss();
                            latch.countDown();
                        }
                    });
                    yes.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            answer[0] = true;
                            d.dismiss();
                            latch.countDown();
                        }
                    });
                    d.setContentView(card);
                    d.setCancelable(false);
                    android.view.Window w = d.getWindow();
                    if (w != null) {
                        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
                        android.view.WindowManager.LayoutParams p = w.getAttributes();
                        p.width = (int) (ctx.getResources().getDisplayMetrics().widthPixels - 96);
                        p.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                        w.setAttributes(p);
                    }
                    d.show();
                }
            });
            try {
                latch.await(120, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception ignored) {}
            return answer[0];
        }
    }

    private static class SftpClient implements RemoteClient {
        private final Session session;
        private final ChannelSftp sftp;
        private final TofuUserInfo userInfo;

        SftpClient(android.content.Context ctx, String host, int port, String user, String pass, String keyPath, TofuRepo repo, TofuUserInfo ui) throws Exception {
            JSch jsch = new JSch();
            if (repo != null) {
                jsch.setHostKeyRepository(repo);
            }
            session = jsch.getSession(user, host, port);
            Properties cfg = new Properties();
            cfg.put("StrictHostKeyChecking", repo != null ? "ask" : "no");
            session.setConfig(cfg);
            // Passed in (not created here) so the activity can cancel a
            // pending prompt even while connect() is still running and
            // no client instance exists yet.
            userInfo = ui;
            if (userInfo != null) {
                session.setUserInfo(userInfo);
            }
            if (keyPath != null) {
                if (pass != null && pass.length() > 0) jsch.addIdentity(keyPath, pass);
                else jsch.addIdentity(keyPath);
            } else {
                session.setPassword(pass);
            }
            try {
                session.connect(15000);
                Channel ch = session.openChannel("sftp");
                ch.connect(15000);
                sftp = (ChannelSftp) ch;
            } catch (Exception e) {
                // Don't leak a connected session when channel setup fails.
                try { session.disconnect(); } catch (Exception ignored) {}
                throw e;
            }
        }

        @Override public void cancelPrompt() {
            if (userInfo != null) userInfo.cancel();
        }
        @Override public ArrayList<RemoteEntry> list(String path) throws Exception {
            ArrayList<RemoteEntry> out = new ArrayList<RemoteEntry>();
            Vector<?> v = sftp.ls(path);
            if (v != null) {
                for (Object o : v) {
                    ChannelSftp.LsEntry le = (ChannelSftp.LsEntry) o;
                    String name = le.getFilename();
                    if (".".equals(name) || "..".equals(name)) continue;
                    RemoteEntry e = new RemoteEntry();
                    e.name = name;
                    e.path = joinPath(path, name);
                    e.dir = le.getAttrs().isDir();
                    e.size = le.getAttrs().getSize();
                    e.time = le.getAttrs().getMTime() * 1000L;
                    out.add(e);
                }
            }
            return out;
        }
        @Override public void download(String path, File dest) throws Exception {
            sftp.get(path, dest.getAbsolutePath());
        }
        @Override public void upload(InputStream in, String remotePath) throws Exception {
            sftp.put(in, remotePath);
        }
        @Override public void delete(RemoteEntry e) throws Exception {
            if (e.dir) sftp.rmdir(e.path);
            else sftp.rm(e.path);
        }
        @Override public void disconnect() {
            try { sftp.disconnect(); } catch (Exception ignored) {}
            try { session.disconnect(); } catch (Exception ignored) {}
        }
    }

    private static class SmbClient implements RemoteClient {
        private final String base; // smb://[user:pass@]host:port

        SmbClient(String host, int port, String user, String pass) {
            StringBuilder sb = new StringBuilder("smb://");
            if (user != null && user.length() > 0) {
                sb.append(enc(user));
                if (pass != null && pass.length() > 0) sb.append(':').append(enc(pass));
                sb.append('@');
            }
            sb.append(host).append(':').append(port);
            base = sb.toString();
        }

        private static String enc(String s) {
            try {
                return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
            } catch (Exception e) {
                return s;
            }
        }

        private String url(String path, boolean dir) {
            String p = path.startsWith("/") ? path : "/" + path;
            String u = base + encodePath(p);
            if (dir && !u.endsWith("/")) u += "/";
            return u;
        }

        private static void copyStream(InputStream in, OutputStream out) throws Exception {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.flush();
        }

        @Override public ArrayList<RemoteEntry> list(String path) throws Exception {
            ArrayList<RemoteEntry> out = new ArrayList<RemoteEntry>();
            SmbFile dir = new SmbFile(url(path, true));
            SmbFile[] kids = dir.listFiles();
            if (kids != null) {
                for (SmbFile k : kids) {
                    String name = k.getName();
                    if (name.endsWith("/")) name = name.substring(0, name.length() - 1);
                    RemoteEntry e = new RemoteEntry();
                    e.name = name;
                    e.path = joinPath(path, name);
                    e.dir = k.isDirectory();
                    e.size = e.dir ? 0 : k.length();
                    e.time = k.lastModified();
                    out.add(e);
                }
            }
            return out;
        }

        @Override public void download(String path, File dest) throws Exception {
            SmbFile f = new SmbFile(url(path, false));
            InputStream in = f.getInputStream();
            OutputStream out = new FileOutputStream(dest);
            try {
                copyStream(in, out);
            } finally {
                try { in.close(); } catch (Exception ignored) {}
                try { out.close(); } catch (Exception ignored) {}
            }
        }

        @Override public void upload(InputStream in, String remotePath) throws Exception {
            SmbFile f = new SmbFile(url(remotePath, false));
            OutputStream out = f.getOutputStream();
            try {
                copyStream(in, out);
            } finally {
                try { out.close(); } catch (Exception ignored) {}
            }
        }

        @Override public void delete(RemoteEntry e) throws Exception {
            new SmbFile(url(e.path, e.dir)).delete();
        }

        @Override public void disconnect() {}
    }

    private static class WebDavClient implements RemoteClient {
        private final String base; // scheme://host[:port][/prefix]
        private final String authHeader;

        WebDavClient(String host, int port, String user, String pass) {
            String h = host.trim();
            if (h.startsWith("http://") || h.startsWith("https://")) {
                base = h.endsWith("/") ? h.substring(0, h.length() - 1) : h;
            } else {
                base = "http://" + h + ":" + port;
            }
            authHeader = (user != null && user.length() > 0)
                    ? "Basic " + android.util.Base64.encodeToString(
                            (user + ":" + (pass == null ? "" : pass)).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            android.util.Base64.NO_WRAP)
                    : null;
        }

        private HttpURLConnection open(String path, String method) throws Exception {
            String u = base + encodePath(path.startsWith("/") ? path : "/" + path);
            HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
            c.setRequestMethod(method);
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            if (authHeader != null) c.setRequestProperty("Authorization", authHeader);
            return c;
        }

        private static void checkOk(HttpURLConnection c) throws Exception {
            int code = c.getResponseCode();
            if (code >= 400) {
                String msg = "";
                try {
                    InputStream es = c.getErrorStream();
                    if (es != null) {
                        ByteArrayOutputStreamHack bos = new ByteArrayOutputStreamHack();
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = es.read(buf)) != -1 && bos.size() < 8192) bos.write(buf, 0, n);
                        msg = bos.toString("UTF-8").trim();
                    }
                } catch (Exception ignored) {}
                throw new Exception("HTTP " + code + (msg.length() > 0 ? ": " + msg : ""));
            }
        }

        // tiny local byte sink (avoid extra import churn)
        private static class ByteArrayOutputStreamHack extends java.io.ByteArrayOutputStream {}

        private static long parseHttpDate(String s) {
            if (s == null) return 0;
            try {
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                        "EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US);
                return f.parse(s).getTime();
            } catch (Exception e) {
                return 0;
            }
        }

        @Override public ArrayList<RemoteEntry> list(String path) throws Exception {
            String p = path.endsWith("/") ? path : path + "/";
            HttpURLConnection c = open(p, "PROPFIND");
            c.setRequestProperty("Depth", "1");
            c.setRequestProperty("Content-Type", "application/xml; charset=utf-8");
            c.setDoOutput(true);
            String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                    + "<D:propfind xmlns:D=\"DAV:\"><D:prop>"
                    + "<D:resourcetype/><D:getcontentlength/><D:getlastmodified/>"
                    + "</D:prop></D:propfind>";
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.close();
            checkOk(c);
            ArrayList<RemoteEntry> out = new ArrayList<RemoteEntry>();
            org.xmlpull.v1.XmlPullParserFactory xpf = org.xmlpull.v1.XmlPullParserFactory.newInstance();
            xpf.setNamespaceAware(true);
            XmlPullParser xpp = xpf.newPullParser();
            InputStream in = c.getInputStream();
            try {
            xpp.setInput(in, null);
            String href = null;
            boolean collection = false;
            long size = 0, time = 0;
            int event = xpp.getEventType();
            boolean first = true;
            while (event != XmlPullParser.END_DOCUMENT) {
                String tag = xpp.getName();
                if (event == XmlPullParser.START_TAG && tag != null) {
                    if ("response".equals(tag)) {
                        href = null; collection = false; size = 0; time = 0;
                    } else if ("collection".equals(tag)) {
                        collection = true;
                    } else if ("href".equals(tag) || "getcontentlength".equals(tag)
                            || "getlastmodified".equals(tag)) {
                        String text = xpp.nextText();
                        if ("href".equals(tag)) href = text;
                        else if ("getcontentlength".equals(tag)) {
                            try { size = Long.parseLong(text.trim()); } catch (Exception ignored) {}
                        } else {
                            time = parseHttpDate(text == null ? null : text.trim());
                        }
                        event = xpp.getEventType();
                        continue;
                    }
                } else if (event == XmlPullParser.END_TAG && "response".equals(tag) && href != null) {
                    if (!first) {
                        String decoded = URLDecoder.decode(href, "UTF-8");
                        String trimmed = decoded.endsWith("/") && decoded.length() > 1
                                ? decoded.substring(0, decoded.length() - 1) : decoded;
                        String name = trimmed.substring(trimmed.lastIndexOf('/') + 1);
                        if (name.length() > 0) {
                            RemoteEntry e = new RemoteEntry();
                            e.name = name;
                            e.path = joinPath(path, name);
                            e.dir = collection;
                            e.size = collection ? 0 : size;
                            e.time = time;
                            out.add(e);
                        }
                    }
                    first = false;
                    href = null;
                }
                event = xpp.next();
            }
            return out;
            } finally {
                try { in.close(); } catch (Exception ignored) {}
                c.disconnect();
            }
        }

        @Override public void download(String path, File dest) throws Exception {
            HttpURLConnection c = open(path, "GET");
            checkOk(c);
            InputStream in = c.getInputStream();
            OutputStream out = new FileOutputStream(dest);
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                out.flush();
            } finally {
                try { in.close(); } catch (Exception ignored) {}
                try { out.close(); } catch (Exception ignored) {}
                c.disconnect();
            }
        }

        @Override public void upload(InputStream in, String remotePath) throws Exception {
            HttpURLConnection c = open(remotePath, "PUT");
            c.setDoOutput(true);
            c.setChunkedStreamingMode(64 * 1024);
            OutputStream out = c.getOutputStream();
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                out.flush();
            } finally {
                try { out.close(); } catch (Exception ignored) {}
            }
            checkOk(c);
        }

        @Override public void delete(RemoteEntry e) throws Exception {
            HttpURLConnection c = open(e.path, "DELETE");
            checkOk(c);
        }

        @Override public void disconnect() {}
    }

    private static class DropboxClient implements RemoteClient {
        private final String token;

        DropboxClient(String token) {
            this.token = token == null ? "" : token.trim();
        }

        private static String dropPath(String path) {
            return "/".equals(path) ? "" : path;
        }

        private HttpURLConnection openApi(String endpoint, boolean contentApi) throws Exception {
            String u = (contentApi ? "https://content.dropboxapi.com/2/" : "https://api.dropboxapi.com/2/")
                    + endpoint;
            HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setRequestProperty("Authorization", "Bearer " + token);
            return c;
        }

        private static String readBody(HttpURLConnection c) throws Exception {
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return "";
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            return sb.toString();
        }

        private static void checkOk(HttpURLConnection c) throws Exception {
            int code = c.getResponseCode();
            if (code >= 400) {
                String msg = "";
                try { msg = readBody(c); } catch (Exception ignored) {}
                throw new Exception("Dropbox HTTP " + code + (msg.length() > 0 ? ": " + msg : ""));
            }
        }

        private JSONObject postJson(String endpoint, JSONObject body) throws Exception {
            HttpURLConnection c = openApi(endpoint, false);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            OutputStream os = c.getOutputStream();
            os.write(body.toString().getBytes("UTF-8"));
            os.close();
            checkOk(c);
            String text = readBody(c);
            return new JSONObject(text);
        }

        private static long parseIso(String s) {
            if (s == null) return 0;
            try {
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
                f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                return f.parse(s).getTime();
            } catch (Exception e) {
                return 0;
            }
        }

        @Override public ArrayList<RemoteEntry> list(String path) throws Exception {
            ArrayList<RemoteEntry> out = new ArrayList<RemoteEntry>();
            JSONObject body = new JSONObject();
            body.put("path", dropPath(path));
            body.put("recursive", false);
            JSONObject resp = postJson("files/list_folder", body);
            while (true) {
                JSONArray entries = resp.optJSONArray("entries");
                if (entries != null) {
                    for (int i = 0; i < entries.length(); i++) {
                        JSONObject en = entries.getJSONObject(i);
                        RemoteEntry e = new RemoteEntry();
                        e.name = en.optString("name");
                        e.path = en.optString("path_display");
                        e.dir = "folder".equals(en.optString(".tag"));
                        e.size = en.optLong("size", 0);
                        e.time = parseIso(en.has("server_modified")
                                ? en.optString("server_modified") : en.optString("client_modified"));
                        out.add(e);
                    }
                }
                if (!resp.optBoolean("has_more")) break;
                JSONObject cont = new JSONObject();
                cont.put("cursor", resp.optString("cursor"));
                resp = postJson("files/list_folder/continue", cont);
            }
            return out;
        }

        @Override public void download(String path, File dest) throws Exception {
            HttpURLConnection c = openApi("files/download", true);
            JSONObject arg = new JSONObject();
            arg.put("path", path);
            c.setRequestProperty("Dropbox-API-Arg", arg.toString());
            checkOk(c);
            InputStream in = c.getInputStream();
            OutputStream out = new FileOutputStream(dest);
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                out.flush();
            } finally {
                try { in.close(); } catch (Exception ignored) {}
                try { out.close(); } catch (Exception ignored) {}
            }
        }

        @Override public void upload(InputStream in, String remotePath) throws Exception {
            HttpURLConnection c = openApi("files/upload", true);
            JSONObject arg = new JSONObject();
            arg.put("path", remotePath);
            arg.put("mode", "overwrite");
            arg.put("autorename", true);
            c.setRequestProperty("Dropbox-API-Arg", arg.toString());
            c.setDoOutput(true);
            c.setChunkedStreamingMode(64 * 1024);
            OutputStream out = c.getOutputStream();
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                out.flush();
            } finally {
                try { out.close(); } catch (Exception ignored) {}
            }
            checkOk(c);
        }

        @Override public void delete(RemoteEntry e) throws Exception {
            JSONObject body = new JSONObject();
            body.put("path", e.path);
            postJson("files/delete_v2", body);
        }

        @Override public void disconnect() {}
    }

    // views / state
    private EditText hostInput, portInput, userInput, passInput;
    private TextView typeToggle, authToggle, keyBtn, connectBtn, subView, emptyView, actionBtn, uploadBtn;
    private View authRow;
    private String authMode = "Password";
    private String keyPath;
    private TofuRepo tofuRepo;
    private static final String[] TYPES = {"FTP", "SFTP", "SMB", "WebDAV", "Dropbox"};
    private View formView, progressView;
    private ListView listView;
    private RowListAdapter adapter;
    private String type = "FTP";
    private RemoteClient client;
    private String hostLabel = "";
    private final ArrayList<String> stack = new ArrayList<String>();
    private final ArrayList<RemoteEntry> current = new ArrayList<RemoteEntry>();
    private volatile int seq;
    private volatile boolean destroyed;
    private volatile boolean connecting;
    private volatile TofuUserInfo pendingUserInfo;
    // FTP/SFTP clients are not thread-safe: never run two ops at once.
    private volatile boolean opBusy;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.network);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.parseColor("#0A0A0A"));
            getWindow().setNavigationBarColor(Color.parseColor("#0A0A0A"));
        }
        hostInput = (EditText) findViewById(R.id.netHost);
        portInput = (EditText) findViewById(R.id.netPort);
        userInput = (EditText) findViewById(R.id.netUser);
        passInput = (EditText) findViewById(R.id.netPass);
        typeToggle = (TextView) findViewById(R.id.netTypeToggle);
        authToggle = (TextView) findViewById(R.id.netAuthToggle);
        keyBtn = (TextView) findViewById(R.id.netKeyBtn);
        authRow = findViewById(R.id.netAuthRow);
        uploadBtn = (TextView) findViewById(R.id.netUpload);
        connectBtn = (TextView) findViewById(R.id.netConnect);
        subView = (TextView) findViewById(R.id.netSub);
        emptyView = (TextView) findViewById(R.id.netEmpty);
        actionBtn = (TextView) findViewById(R.id.netAction);
        formView = findViewById(R.id.netForm);
        progressView = findViewById(R.id.netProgress);
        listView = (ListView) findViewById(R.id.netList);
        ((ImageButton) findViewById(R.id.netBack)).setColorFilter(Color.parseColor("#E8ECF1"));
        try {
            ((android.widget.ProgressBar) progressView).setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}

        SharedPreferences p = getSharedPreferences("network", MODE_PRIVATE);
        hostInput.setText(p.getString("host", ""));
        userInput.setText(p.getString("user", ""));
        portInput.setText(p.getString("port", "21"));
        type = p.getString("type", "FTP");
        refreshTypeUi();

        typeToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int idx = 0;
                for (int i = 0; i < TYPES.length; i++) if (TYPES[i].equals(type)) idx = i;
                setType(TYPES[(idx + 1) % TYPES.length]);
            }
        });
        authToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                authMode = "Password".equals(authMode) ? "SSH Key" : "Password";
                refreshTypeUi();
            }
        });
        keyBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickKeyFile(); }
        });
        uploadBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickUpload(); }
        });
        connectBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { connect(); }
        });
        passInput.setOnEditorActionListener(new android.widget.TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent e) {
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                    connect();
                    return true;
                }
                return false;
            }
        });
        ((ImageButton) findViewById(R.id.netBack)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onBackPressed(); }
        });
        actionBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { disconnectUi(); }
        });

        adapter = new RowListAdapter(this);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                RemoteEntry e = current.get(pos);
                if (e.dir) {
                    if (opBusy) { toast("Busy — wait for the current transfer"); return; }
                    stack.add(e.path);
                    loadCurrent();
                } else {
                    showFileActions(e);
                }
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View view, int pos, long id) {
                showFileActions(current.get(pos));
                return true;
            }
        });
    }

    private void setType(String t) {
        type = t;
        portInput.setText("FTP".equals(t) ? "21" : ("SMB".equals(t) ? "445"
                : ("WebDAV".equals(t) ? "80" : ("Dropbox".equals(t) ? "443" : "22"))));
        refreshTypeUi();
    }

    private void refreshTypeUi() {
        typeToggle.setText(type);
        pill(typeToggle, true);
        pill(authToggle, true);
        authToggle.setText("Auth: " + authMode);
        boolean sftp = "SFTP".equals(type);
        authRow.setVisibility(sftp ? View.VISIBLE : View.GONE);
        keyBtn.setVisibility(sftp && "SSH Key".equals(authMode) ? View.VISIBLE : View.GONE);
        if ("Dropbox".equals(type)) {
            hostInput.setHint("Ignored (host)");
            userInput.setHint("Ignored");
            passInput.setHint("Dropbox access token");
        } else {
            hostInput.setHint("WebDAV".equals(type) ? "Host or URL (e.g. https://dav.example.com)" : "Host or IP (e.g. 192.168.1.10)");
            userInput.setHint("Username");
            passInput.setHint(sftp && "SSH Key".equals(authMode) ? "Key passphrase (optional)" : "Password");
        }
    }

    private static final int REQ_KEY = 9203;

    private void pickKeyFile() {
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_KEY);
        } catch (Exception e) {
            toast("No file picker available");
        }
    }

    private void pill(TextView v, boolean active) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(active ? 0xFFE8ECF1 : 0xFF242424);
        g.setStroke(dp(1), active ? 0xFFE8ECF1 : 0xFF3D3D3D);
        g.setCornerRadius(0);
        v.setBackgroundDrawable(g);
        v.setTextColor(Color.parseColor(active ? "#0A0A0A" : "#8B96A5"));
    }

    private void connect() {
        if (client != null || connecting) return;
        final String useType = type; // capture: field may change on UI thread later
        final String host = hostInput.getText().toString().trim();
        final String user = userInput.getText().toString().trim();
        final String pass = passInput.getText().toString();
        String portStr = portInput.getText().toString().trim();
        if (host.length() == 0 && !"Dropbox".equals(type)) { toast("Enter a host or IP"); return; }
        if ("Dropbox".equals(type) && pass.trim().length() == 0) { toast("Enter a Dropbox access token"); return; }
        if ("SFTP".equals(type) && "SSH Key".equals(authMode) && keyPath == null) {
            toast("Choose a key file first");
            return;
        }
        int port;
        try {
            int defPort = "FTP".equals(type) ? 21 : ("SMB".equals(type) ? 445
                    : ("WebDAV".equals(type) ? 80 : ("Dropbox".equals(type) ? 443 : 22)));
            port = portStr.length() == 0 ? defPort : Integer.parseInt(portStr);
        } catch (Exception e) {
            toast("Invalid port");
            return;
        }
        final int usePort = port;
        connecting = true;
        connectBtn.setText("Connecting…");
        connectBtn.setEnabled(false);
        progressView.setVisibility(View.VISIBLE);
        new Thread(new Runnable() {
            @Override public void run() {
                RemoteClient c = null;
                String error = null;
                try {
                    if ("FTP".equals(useType)) {
                        c = new FtpClient(host, usePort, user, pass);
                    } else if ("SMB".equals(useType)) {
                        c = new SmbClient(host, usePort, user, pass);
                    } else if ("WebDAV".equals(useType)) {
                        c = new WebDavClient(host, usePort, user, pass);
                    } else if ("Dropbox".equals(useType)) {
                        c = new DropboxClient(pass);
                    } else {
                        tofuRepo = new TofuRepo(new File(getFilesDir(), "known_hosts_tofu"));
                        pendingUserInfo = new TofuUserInfo(NetworkActivity.this, pass, pass);
                        c = new SftpClient(NetworkActivity.this, host, usePort, user, pass,
                                "SSH Key".equals(authMode) ? keyPath : null, tofuRepo, pendingUserInfo);
                    }
                } catch (Exception e) {
                    error = e.getMessage() == null ? "Connection failed" : e.getMessage();
                    if (c != null) c.disconnect();
                    c = null;
                }
                final RemoteClient created = c;
                final String err = error;
                handler.post(new Runnable() {
                    @Override public void run() {
                        connecting = false;
                        if (destroyed) {
                            if (created != null) created.disconnect();
                            return;
                        }
                        progressView.setVisibility(View.GONE);
                        connectBtn.setEnabled(true);
                        connectBtn.setText("Connect");
                        if (created == null) {
                            toast("Connect failed" + (err != null ? ": " + err : ""));
                            return;
                        }
                        client = created;
                        hostLabel = host;
                        getSharedPreferences("network", MODE_PRIVATE).edit()
                                .putString("host", host).putString("user", user)
                                .putString("port", String.valueOf(usePort))
                                .putString("type", useType).apply();
                        formView.setVisibility(View.GONE);
                        actionBtn.setVisibility(View.VISIBLE);
                        uploadBtn.setVisibility(View.VISIBLE);
                        stack.clear();
                        stack.add("/");
                        loadCurrent();
                    }
                });
            }
        }).start();
    }

    private String currentPath() {
        return stack.isEmpty() ? "/" : stack.get(stack.size() - 1);
    }

    private void updateSub() {
        subView.setText(hostLabel + "  ·  " + currentPath());
    }

    private void loadCurrent() {
        if (client == null || destroyed) return;
        if (opBusy) { toast("Busy — wait for the current transfer"); return; }
        opBusy = true;
        final RemoteClient c = client;
        final String path = currentPath();
        final int mySeq = ++seq;
        progressView.setVisibility(View.VISIBLE);
        emptyView.setVisibility(View.GONE);
        updateSub();
        new Thread(new Runnable() {
            @Override public void run() {
                ArrayList<RemoteEntry> entries = null;
                String error = null;
                try {
                    entries = c.list(path);
                } catch (Exception e) {
                    error = e.getMessage();
                }
                final ArrayList<RemoteEntry> result = entries;
                final String err = error;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (mySeq != seq) return; // newer op owns opBusy
                        opBusy = false;
                        if (destroyed) return;
                        progressView.setVisibility(View.GONE);
                        if (result == null) {
                            toast("Could not list folder" + (err != null ? ": " + err : ""));
                            current.clear();
                            adapter.setEntries(new ArrayList<RowListAdapter.Entry>());
                            return;
                        }
                        Collections.sort(result, new Comparator<RemoteEntry>() {
                            @Override public int compare(RemoteEntry a, RemoteEntry b) {
                                if (a.dir != b.dir) return a.dir ? -1 : 1;
                                return a.name.compareToIgnoreCase(b.name);
                            }
                        });
                        current.clear();
                        current.addAll(result);
                        ArrayList<RowListAdapter.Entry> rows = new ArrayList<RowListAdapter.Entry>();
                        for (RemoteEntry e : result) {
                            String meta = e.dir
                                    ? "Folder  ·  " + FileOps.formatDate(e.time)
                                    : FileOps.formatSize(e.size) + "  ·  " + FileOps.formatDate(e.time);
                            RowListAdapter.Entry row = new RowListAdapter.Entry(e.name, meta, null);
                            row.tag = e;
                            rows.add(row);
                        }
                        adapter.setEntries(rows);
                        if (rows.isEmpty()) {
                            emptyView.setText("Empty folder");
                            emptyView.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }
        }).start();
    }

    private void showFileActions(final RemoteEntry e) {
        if (e.dir) {
            UiSheets.showActions(this, e.name, e.path,
                    new String[]{"Open folder", "Copy path"}, -1, new UiSheets.Listener() {
                        @Override public void onPick(int i) {
                            if (i == 0) {
                                if (opBusy) { toast("Busy — wait for the current transfer"); return; }
                                stack.add(e.path); loadCurrent();
                            }
                            else copyPath(e.path);
                        }
                    });
        } else {
            UiSheets.showActions(this, e.name, e.path,
                    new String[]{"Download", "Copy path", "Delete remote"}, 2, new UiSheets.Listener() {
                        @Override public void onPick(int i) {
                            if (i == 0) download(e);
                            else if (i == 1) copyPath(e.path);
                            else confirmDelete(e);
                        }
                    });
        }
    }

    private void download(final RemoteEntry e) {
        if (client == null) return;
        if (opBusy) { toast("Busy — wait for the current transfer"); return; }
        opBusy = true;
        final RemoteClient c = client;
        final File dir = new File(Environment.getExternalStorageDirectory(), "Download");
        dir.mkdirs();
        final File dest = FileOps.uniqueDest(dir, e.name);
        subView.setText("Downloading " + e.name + "…");
        progressView.setVisibility(View.VISIBLE);
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = true;
                try {
                    c.download(e.path, dest);
                } catch (Exception ex) {
                    ok = false;
                }
                final boolean success = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        opBusy = false;
                        if (destroyed) return;
                        progressView.setVisibility(View.GONE);
                        updateSub();
                        if (success) toast("Downloaded to " + dest.getAbsolutePath());
                        else { dest.delete(); toast("Download failed"); }
                    }
                });
            }
        }).start();
    }

    private void confirmDelete(final RemoteEntry e) {
        UiSheets.showConfirm(this, "Delete remote?",
                "\"" + e.name + "\" will be deleted on the server.", "Delete", true, new Runnable() {
                    @Override public void run() {
                        if (client == null) return;
                        if (opBusy) { toast("Busy — wait for the current transfer"); return; }
                        opBusy = true;
                        final RemoteClient c = client;
                        progressView.setVisibility(View.VISIBLE);
                        new Thread(new Runnable() {
                            @Override public void run() {
                                boolean ok = true;
                                try { c.delete(e); } catch (Exception ex) { ok = false; }
                                final boolean success = ok;
                                handler.post(new Runnable() {
                                    @Override public void run() {
                                        opBusy = false;
                                        if (destroyed) return;
                                        progressView.setVisibility(View.GONE);
                                        toast(success ? "Deleted" : "Delete failed");
                                        if (success) loadCurrent();
                                    }
                                });
                            }
                        }).start();
                    }
                });
    }

    private static final int REQ_UPLOAD = 9101;

    private void pickUpload() {
        if (client == null) return;
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_UPLOAD);
        } catch (Exception e) {
            toast("No file picker available");
        }
    }

    private String queryDisplayName(android.net.Uri uri) {
        String name = null;
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        if (name == null || name.length() == 0) {
            name = uri.getLastPathSegment();
        }
        if (name == null || name.length() == 0) name = "upload";
        return name.replace('/', '_').replace('\\', '_');
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_KEY) {
            if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
            final android.net.Uri keyUri = data.getData();
            new Thread(new Runnable() {
                @Override public void run() {
                    InputStream in = null;
                    boolean ok = false;
                    try {
                        in = getContentResolver().openInputStream(keyUri);
                        File dest = new File(getCacheDir(), "id_key");
                        OutputStream out = new FileOutputStream(dest);
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                        out.close();
                        keyPath = dest.getAbsolutePath();
                        ok = true;
                    } catch (Exception ignored) {
                    } finally {
                        if (in != null) try { in.close(); } catch (Exception ignored) {}
                    }
                    final boolean saved = ok;
                    handler.post(new Runnable() {
                        @Override public void run() {
                            if (destroyed) return;
                            if (saved) {
                                keyBtn.setText("Key file ✓");
                                toast("SSH key saved");
                            } else {
                                toast("Could not read key file");
                            }
                        }
                    });
                }
            }).start();
            return;
        }
        if (requestCode != REQ_UPLOAD || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (client == null) return;
        if (opBusy) { toast("Busy — wait for the current transfer"); return; }
        opBusy = true;
        final android.net.Uri uri = data.getData();
        final String name = queryDisplayName(uri);
        final RemoteClient c = client;
        final String remotePath = joinPath(currentPath(), name);
        subView.setText("Uploading " + name + "…");
        progressView.setVisibility(View.VISIBLE);
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = true;
                InputStream in = null;
                try {
                    in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new Exception("Cannot open file");
                    c.upload(in, remotePath);
                } catch (Exception e) {
                    ok = false;
                } finally {
                    if (in != null) try { in.close(); } catch (Exception ignored) {}
                }
                final boolean success = ok;
                if (!success) {
                    try {
                        RemoteEntry e = new RemoteEntry();
                        e.path = remotePath;
                        e.name = name;
                        c.delete(e);
                    } catch (Exception ignored) {}
                }
                handler.post(new Runnable() {
                    @Override public void run() {
                        opBusy = false;
                        if (destroyed) return;
                        progressView.setVisibility(View.GONE);
                        updateSub();
                        toast(success ? "Uploaded " + name : "Upload failed");
                        if (success) loadCurrent();
                    }
                });
            }
        }).start();
    }

    private void disconnectUi() {
        final RemoteClient c = client;
        client = null;
        stack.clear();
        current.clear();
        adapter.setEntries(new ArrayList<RowListAdapter.Entry>());
        formView.setVisibility(View.VISIBLE);
        actionBtn.setVisibility(View.GONE);
        uploadBtn.setVisibility(View.GONE);
        subView.setText("Not connected");
        emptyView.setText("Enter server details and tap Connect.\nFTP port 21 · SFTP port 22");
        emptyView.setVisibility(View.VISIBLE);
        if (c != null) {
            new Thread(new Runnable() {
                @Override public void run() { c.disconnect(); }
            }).start();
        }
    }

    @Override public void onBackPressed() {
        if (client != null && stack.size() > 1 && opBusy) {
            toast("Busy — wait for the current transfer");
            return;
        }
        if (client != null && stack.size() > 1) {
            stack.remove(stack.size() - 1);
            loadCurrent();
        } else {
            super.onBackPressed();
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        seq++; // invalidate in-flight list callbacks
        if (pendingUserInfo != null) pendingUserInfo.cancel();
        if (client != null) {
            final RemoteClient c = client;
            client = null;
            c.cancelPrompt(); // unblock a pending host-key trust dialog
            new Thread(new Runnable() {
                @Override public void run() { c.disconnect(); }
            }).start();
        }
        super.onDestroy();
    }

    private void copyPath(String path) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", path));
        toast("Path copied");
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    // referenced to keep InputType import used by layouts on some toolchains
    @SuppressWarnings("unused")
    private static final int UNUSED_INPUT_TYPE = InputType.TYPE_CLASS_TEXT;
    @SuppressWarnings("unused")
    private static final int UNUSED_GROUP = ViewGroup.LayoutParams.MATCH_PARENT;
}
