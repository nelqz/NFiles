package com.n.files;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.pdf.PdfRenderer;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.MediaController;
import android.widget.SeekBar;
import android.webkit.WebView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class PreviewActivity extends Activity implements ScaleGestureDetector.OnScaleGestureListener {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FileItem item;
    private int category;

    private ImageView imageView, pdfView;
    private VideoView videoView;
    private View audioBox, pdfBar, progressView, textScroll;
    private TextView pageLabel, textView, audioTitleView;
    private ImageButton playBtn;
    private SeekBar seekBar;
    private TextView timeView;
    private WebView webView;
    private ImageView zoomTarget;
    private final ArrayList<File> playlist = new ArrayList<File>();
    private int playlistIndex = 0;
    private boolean autoPlayNext;
    private boolean seekUpdaterRunning;
    private final ArrayList<File> epubFiles = new ArrayList<File>();
    private volatile boolean destroyed;
    private volatile int audioSeq;

    // image zoom/pan
    private ScaleGestureDetector scaleDetector;
    private float imgScale = 1f;
    private float lastTouchX, lastTouchY;

    // audio
    private MediaPlayer player;
    private final Runnable seekUpdater = new Runnable() {
        @Override public void run() {
            if (destroyed) { seekUpdaterRunning = false; return; }
            if (player != null) {
                try {
                    if (player.isPlaying()) {
                        seekBar.setProgress(player.getCurrentPosition());
                        timeView.setText(fmtTime(player.getCurrentPosition())
                                + " / " + fmtTime(player.getDuration()));
                    }
                } catch (Exception ignored) {}
            }
            handler.postDelayed(this, 500);
        }
    };

    // pdf
    private PdfRenderer pdfRenderer;
    private ParcelFileDescriptor pdfFd;
    private PdfRenderer.Page currentPage;
    private int pdfIndex = 0;
    private int pdfCount = 0;
    private boolean pdfRendering = false;
    private Bitmap pdfBitmap;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.preview);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.parseColor("#0A0A0A"));
            getWindow().setNavigationBarColor(Color.parseColor("#0A0A0A"));
        }
        String path = getIntent() == null ? null : getIntent().getStringExtra("path");
        if (path == null) { finish(); return; }
        File f = new File(path);
        if (!f.isFile()) { toast("File not found"); finish(); return; }
        item = new FileItem(f);
        category = FileOps.category(item.ext, false);
        LibraryStore.recordRecent(this, item.path);

        imageView = (ImageView) findViewById(R.id.pvImage);
        pdfView = (ImageView) findViewById(R.id.pvPdf);
        videoView = (VideoView) findViewById(R.id.pvVideo);
        audioBox = findViewById(R.id.pvAudioBox);
        pdfBar = findViewById(R.id.pvPdfBar);
        pageLabel = (TextView) findViewById(R.id.pvPageLabel);
        playBtn = (ImageButton) findViewById(R.id.pvPlay);
        seekBar = (SeekBar) findViewById(R.id.pvSeek);
        timeView = (TextView) findViewById(R.id.pvTime);
        webView = (WebView) findViewById(R.id.pvWeb);
        textScroll = findViewById(R.id.pvTextScroll);
        textView = (TextView) findViewById(R.id.pvText);
        audioTitleView = (TextView) findViewById(R.id.pvAudioTitle);
        progressView = findViewById(R.id.pvProgress);
        ((TextView) findViewById(R.id.pvTitle)).setText(item.name);
        ((TextView) findViewById(R.id.pvMeta)).setText(
                item.path + "  ·  " + FileOps.formatSize(item.size));
        ((TextView) findViewById(R.id.pvAudioTitle)).setText(item.name);
        ((ImageView) ((android.view.ViewGroup) audioBox).getChildAt(0))
                .setColorFilter(Color.parseColor("#FF7A90"));

        int tint = Color.parseColor("#E8ECF1");
        ((ImageButton) findViewById(R.id.pvBack)).setColorFilter(tint);
        ((ImageButton) findViewById(R.id.pvShare)).setColorFilter(tint);
        ((ImageButton) findViewById(R.id.pvExternal)).setColorFilter(tint);
        ((ImageButton) findViewById(R.id.pvPrevPage)).setColorFilter(tint);
        ((ImageButton) findViewById(R.id.pvNextPage)).setColorFilter(tint);
        ((ImageButton) findViewById(R.id.pvPrevSong)).setColorFilter(tint);
        ((ImageButton) findViewById(R.id.pvNextSong)).setColorFilter(tint);
        playBtn.setColorFilter(Color.parseColor("#E8ECF1"));
        try {
            ((android.widget.ProgressBar) progressView).setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}

        ((ImageButton) findViewById(R.id.pvBack)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        ((ImageButton) findViewById(R.id.pvShare)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { FileOpener.share(PreviewActivity.this, item); }
        });
        ((ImageButton) findViewById(R.id.pvExternal)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { FileOpener.openExternal(PreviewActivity.this, item); }
        });

        if ("epub".equals(item.ext)) setupEpub();
        else if ("docx".equals(item.ext) || "xlsx".equals(item.ext) || "pptx".equals(item.ext)) setupOfficeText();
        else if (category == 1) setupImage();
        else if (category == 2) setupVideo();
        else if (category == 3) setupAudio();
        else if (category == 4) setupPdf();
        else { toast("No preview for this file"); finish(); }
    }

    // -------- image --------

    @Override public boolean onScale(ScaleGestureDetector det) {
        if (zoomTarget == null) return false;
        imgScale *= det.getScaleFactor();
        if (imgScale < 0.5f) imgScale = 0.5f;
        if (imgScale > 6f) imgScale = 6f;
        if (imgScale < 1.05f) {
            zoomTarget.setTranslationX(0);
            zoomTarget.setTranslationY(0);
            if (imgScale < 1f) imgScale = 1f;
        }
        zoomTarget.setScaleX(imgScale);
        zoomTarget.setScaleY(imgScale);
        return true;
    }

    private void resetZoom() {
        imgScale = 1f;
        if (zoomTarget != null) {
            zoomTarget.setScaleX(1f);
            zoomTarget.setScaleY(1f);
            zoomTarget.setTranslationX(0);
            zoomTarget.setTranslationY(0);
        }
    }

    private void attachZoom(final ImageView target) {
        zoomTarget = target;
        resetZoom();
        scaleDetector = new ScaleGestureDetector(this, this);
        final GestureDetector doubleTap = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTap(MotionEvent e) {
                resetZoom();
                return true;
            }
        });
        target.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                scaleDetector.onTouchEvent(ev);
                doubleTap.onTouchEvent(ev);
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        lastTouchX = ev.getX(); lastTouchY = ev.getY();
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (imgScale > 1.05f && scaleDetector != null && !scaleDetector.isInProgress()) {
                            float nx = clamp(target.getTranslationX() + (ev.getX() - lastTouchX), -600, 600);
                            float ny = clamp(target.getTranslationY() + (ev.getY() - lastTouchY), -600, 600);
                            target.setTranslationX(nx);
                            target.setTranslationY(ny);
                        }
                        lastTouchX = ev.getX(); lastTouchY = ev.getY();
                        break;
                }
                return true;
            }
        });
    }

    @Override public boolean onScaleBegin(ScaleGestureDetector det) { return true; }

    @Override public void onScaleEnd(ScaleGestureDetector det) {}

    private void setupImage() {
        imageView.setVisibility(View.VISIBLE);
        progressView.setVisibility(View.VISIBLE);
        attachZoom(imageView);
        final String path = item.path;
        final boolean isGif = "gif".equals(item.ext);
        new Thread(new Runnable() {
            @Override public void run() {
                Drawable animated = null;
                if (isGif && Build.VERSION.SDK_INT >= 26) {
                    try {
                        animated = ImageDecoder.decodeDrawable(
                                ImageDecoder.createSource(new File(path)));
                        if (!(animated instanceof AnimatedImageDrawable)) animated = null;
                    } catch (Exception ignored) {
                        animated = null;
                    }
                }
                final Bitmap bmp = animated == null ? ThumbCache.decodeSampled(path, 2048) : null;
                final Drawable animResult = animated;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) {
                            if (animResult instanceof AnimatedImageDrawable) {
                                try { ((AnimatedImageDrawable) animResult).stop(); } catch (Exception ignored) {}
                            }
                            if (bmp != null) bmp.recycle();
                            return;
                        }
                        progressView.setVisibility(View.GONE);
                        if (animResult != null) {
                            imageView.setImageDrawable(animResult);
                            ((AnimatedImageDrawable) animResult).start();
                        } else if (bmp != null) {
                            imageView.setImageBitmap(bmp);
                        } else {
                            toast("Could not load image");
                        }
                    }
                });
            }
        }).start();
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // -------- video --------

    private void setupVideo() {
        videoView.setVisibility(View.VISIBLE);
        MediaController mc = new MediaController(this);
        mc.setAnchorView(videoView);
        videoView.setMediaController(mc);
        videoView.setVideoURI(AppFileProvider.uriFor(item.file()));
        videoView.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override public void onPrepared(MediaPlayer mp) {
                progressView.setVisibility(View.GONE);
                videoView.start();
            }
        });
        videoView.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override public boolean onError(MediaPlayer mp, int what, int extra) {
                progressView.setVisibility(View.GONE);
                toast("Could not play this video");
                return true;
            }
        });
        progressView.setVisibility(View.VISIBLE);
    }

    // -------- audio --------

    private void setupAudio() {
        audioBox.setVisibility(View.VISIBLE);
        playBtn.setEnabled(false);
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        ((ImageButton) findViewById(R.id.pvPrevSong)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchTrack(playlistIndex - 1); }
        });
        ((ImageButton) findViewById(R.id.pvNextSong)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchTrack(playlistIndex + 1); }
        });
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {}
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                if (player != null) {
                    try { player.seekTo(sb.getProgress()); } catch (Exception ignored) {}
                }
            }
        });
        // playlist = audio files in the same folder, name-sorted
        playlist.clear();
        playlistIndex = 0;
        File parent = item.file().getParentFile();
        File[] kids = parent == null ? null : parent.listFiles();
        if (kids != null) {
            for (File f : kids) {
                if (f.isFile() && FileOps.category(new FileItem(f).ext, false) == 3) {
                    if (f.getAbsolutePath().equals(item.path)) playlistIndex = playlist.size();
                    playlist.add(f);
                }
            }
            Collections.sort(playlist, new Comparator<File>() {
                @Override public int compare(File a, File b) {
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            });
            for (int i = 0; i < playlist.size(); i++) {
                if (playlist.get(i).getAbsolutePath().equals(item.path)) playlistIndex = i;
            }
        }
        if (playlist.isEmpty()) playlist.add(item.file());
        loadAudioTrack(item.file(), false);
    }

    private void switchTrack(int idx) {
        if (playlist.size() <= 1) return;
        int n = playlist.size();
        playlistIndex = ((idx % n) + n) % n;
        loadAudioTrack(playlist.get(playlistIndex), true);
    }

    private void loadAudioTrack(final File track, final boolean autoplay) {
        progressView.setVisibility(View.VISIBLE);
        playBtn.setEnabled(false);
        playBtn.setImageResource(R.drawable.ic_play);
        audioTitleView.setText(track.getName());
        if (player != null) {
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
        final String path = track.getAbsolutePath();
        final int mySeq = ++audioSeq;
        new Thread(new Runnable() {
            @Override public void run() {
                final MediaPlayer mp = new MediaPlayer();
                boolean ok = true;
                try {
                    mp.setDataSource(path);
                    mp.prepare();
                } catch (Exception e) {
                    ok = false;
                }
                final boolean success = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        // Superseded by a newer track (or activity died while
                        // preparing): this player must not become `player`,
                        // or it leaks and/or plays the wrong track.
                        if (destroyed || mySeq != audioSeq) {
                            try { mp.release(); } catch (Exception ignored) {}
                            if (mySeq == audioSeq) progressView.setVisibility(View.GONE);
                            return;
                        }
                        progressView.setVisibility(View.GONE);
                        if (!success) {
                            try { mp.release(); } catch (Exception ignored) {}
                            toast("Could not play this audio");
                            return;
                        }
                        player = mp;
                        seekBar.setMax(mp.getDuration());
                        seekBar.setProgress(0);
                        timeView.setText("0:00 / " + fmtTime(mp.getDuration()));
                        playBtn.setEnabled(true);
                        mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                            @Override public void onCompletion(MediaPlayer m) {
                                if (playlist.size() > 1) {
                                    switchTrack(playlistIndex + 1);
                                } else {
                                    playBtn.setImageResource(R.drawable.ic_play);
                                }
                            }
                        });
                        if (autoplay) {
                            try {
                                mp.start();
                                playBtn.setImageResource(R.drawable.ic_pause);
                            } catch (Exception ignored) {}
                        }
                        if (!seekUpdaterRunning) {
                            seekUpdaterRunning = true;
                            handler.post(seekUpdater);
                        }
                    }
                });
            }
        }).start();
    }

    private void togglePlay() {
        if (player == null) return;
        try {
            if (player.isPlaying()) {
                player.pause();
                playBtn.setImageResource(R.drawable.ic_play);
            } else {
                player.start();
                playBtn.setImageResource(R.drawable.ic_pause);
            }
        } catch (Exception ignored) {}
    }

    // -------- pdf --------

    private void setupPdf() {
        pdfView.setVisibility(View.VISIBLE);
        pdfBar.setVisibility(View.VISIBLE);
        attachZoom(pdfView);
        progressView.setVisibility(View.VISIBLE);
        ((ImageButton) findViewById(R.id.pvPrevPage)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!pdfRendering && pdfIndex > 0) { pdfIndex--; renderPdfPage(); }
            }
        });
        ((ImageButton) findViewById(R.id.pvNextPage)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!pdfRendering && pdfIndex < pdfCount - 1) { pdfIndex++; renderPdfPage(); }
            }
        });
        final File f = item.file();
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = true;
                try {
                    pdfFd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                    pdfRenderer = new PdfRenderer(pdfFd);
                    pdfCount = pdfRenderer.getPageCount();
                    if (pdfCount <= 0) ok = false;
                } catch (Exception e) {
                    ok = false;
                }
                final boolean success = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        if (!success) {
                            progressView.setVisibility(View.GONE);
                            toast("Could not open PDF");
                            return;
                        }
                        renderPdfPage();
                    }
                });
            }
        }).start();
    }

    private void renderPdfPage() {
        if (destroyed || pdfRenderer == null || pdfRendering) return;
        pdfRendering = true;
        final int index = pdfIndex;
        progressView.setVisibility(View.VISIBLE);
        new Thread(new Runnable() {
            @Override public void run() {
                Bitmap bmp = null;
                try {
                    if (currentPage != null) { currentPage.close(); currentPage = null; }
                    PdfRenderer.Page page = pdfRenderer.openPage(index);
                    currentPage = page;
                    int w = 1200;
                    int h = (int) (page.getHeight() * (w / (float) page.getWidth()));
                    if (h < 1) h = 1;
                    if (h > 3200) { h = 3200; w = (int) (page.getWidth() * (h / (float) page.getHeight())); }
                    bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    Canvas c = new Canvas(bmp);
                    c.drawColor(Color.WHITE);
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                } catch (Exception e) {
                    bmp = null;
                }
                final Bitmap result = bmp;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) {
                            pdfRendering = false;
                            if (result != null) result.recycle();
                            return;
                        }
                        pdfRendering = false;
                        progressView.setVisibility(View.GONE);
                        if (result != null) {
                            resetZoom();
                            Bitmap old = pdfBitmap;
                            pdfView.setImageBitmap(result);
                            pdfBitmap = result;
                            if (old != null && old != result) old.recycle();
                            pageLabel.setText((index + 1) + " / " + pdfCount);
                        } else {
                            toast("Could not render page");
                        }
                    }
                });
            }
        }).start();
    }

    // -------- epub / office text --------

    private void setupEpub() {
        webView.setVisibility(View.VISIBLE);
        pdfBar.setVisibility(View.VISIBLE);
        progressView.setVisibility(View.VISIBLE);
        ((ImageButton) findViewById(R.id.pvPrevPage)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (pdfIndex > 0) { pdfIndex--; renderEpubChapter(); }
            }
        });
        ((ImageButton) findViewById(R.id.pvNextPage)).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (pdfIndex < epubFiles.size() - 1) { pdfIndex++; renderEpubChapter(); }
            }
        });
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = true;
                try {
                    // Include size+mtime: reusing a path-hash-only dir served a
                    // previous version's chapters forever after the book changed.
                    File dir = new File(getCacheDir(), "epub_" + item.path.hashCode()
                            + "_" + item.size + "_" + item.modified);
                    if (!dir.isDirectory()) FileOps.unzipArchive(item.file(), dir);
                    epubFiles.clear();
                    collectHtml(dir, epubFiles);
                    Collections.sort(epubFiles, new Comparator<File>() {
                        @Override public int compare(File a, File b) {
                            return a.getAbsolutePath().compareToIgnoreCase(b.getAbsolutePath());
                        }
                    });
                    if (epubFiles.isEmpty()) ok = false;
                } catch (Exception e) {
                    ok = false;
                }
                final boolean success = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        progressView.setVisibility(View.GONE);
                        if (!success) {
                            toast("Could not open EPUB");
                            return;
                        }
                        pdfCount = epubFiles.size();
                        pdfIndex = 0;
                        renderEpubChapter();
                    }
                });
            }
        }).start();
    }

    private static void collectHtml(File dir, ArrayList<File> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) {
                collectHtml(f, out);
            } else {
                String n = f.getName().toLowerCase();
                if (n.endsWith(".xhtml") || n.endsWith(".html") || n.endsWith(".htm")) out.add(f);
            }
        }
    }

    private void renderEpubChapter() {
        if (pdfIndex < 0 || pdfIndex >= epubFiles.size()) return;
        File chapter = epubFiles.get(pdfIndex);
        webView.loadUrl(android.net.Uri.fromFile(chapter).toString());
        pageLabel.setText("Chapter " + (pdfIndex + 1) + " / " + epubFiles.size());
    }

    private void setupOfficeText() {
        textScroll.setVisibility(View.VISIBLE);
        progressView.setVisibility(View.VISIBLE);
        new Thread(new Runnable() {
            @Override public void run() {
                String text = null;
                ZipFile zip = null;
                try {
                    zip = new ZipFile(item.file());
                    StringBuilder sb = new StringBuilder();
                    ArrayList<String> names = new ArrayList<String>();
                    Enumeration<? extends ZipEntry> en = zip.entries();
                    while (en.hasMoreElements()) names.add(en.nextElement().getName());
                    Collections.sort(names);
                    for (String name : names) {
                        boolean wanted;
                        if ("docx".equals(item.ext)) {
                            wanted = name.equals("word/document.xml");
                        } else if ("xlsx".equals(item.ext)) {
                            wanted = name.equals("xl/sharedStrings.xml")
                                    || (name.startsWith("xl/worksheets/") && name.endsWith(".xml"));
                        } else {
                            wanted = name.startsWith("ppt/slides/slide") && name.endsWith(".xml");
                        }
                        if (!wanted) continue;
                        ZipEntry entry = zip.getEntry(name);
                        InputStream in = zip.getInputStream(entry);
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                        in.close();
                        String stripped = stripXml(new String(bos.toByteArray(), "UTF-8"));
                        if (stripped.length() > 0) {
                            if (sb.length() > 0) sb.append("\n\n");
                            sb.append(stripped);
                        }
                    }
                    text = sb.toString();
                } catch (Exception e) {
                    text = null;
                } finally {
                    if (zip != null) try { zip.close(); } catch (Exception ignored) {}
                }
                final String result = text;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        progressView.setVisibility(View.GONE);
                        if (result == null || result.length() == 0) {
                            toast("Could not read document");
                            return;
                        }
                        textView.setText(result);
                    }
                });
            }
        }).start();
    }

    private static String stripXml(String xml) {
        String s = xml.replaceAll("(?i)</(w:p|a:p|row|si|c|t|p)>", "\n");
        s = s.replaceAll("<[^>]+>", " ");
        s = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&nbsp;", " ").replace("&amp;", "&");
        s = s.replaceAll("[ \\t]+", " ");
        s = s.replaceAll(" *\n *", "\n");
        s = s.replaceAll("\n{3,}", "\n\n");
        return s.trim();
    }

    // -------- lifecycle / util --------

    @Override protected void onDestroy() {
        destroyed = true;
        audioSeq++; // invalidate any in-flight track preparation
        handler.removeCallbacks(seekUpdater);
        if (player != null) {
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
        try { if (videoView != null) videoView.stopPlayback(); } catch (Exception ignored) {}
        try {
            if (imageView != null && imageView.getDrawable() instanceof AnimatedImageDrawable) {
                ((AnimatedImageDrawable) imageView.getDrawable()).stop();
            }
            if (imageView != null) imageView.setImageDrawable(null);
        } catch (Exception ignored) {}
        try { if (webView != null) webView.destroy(); } catch (Exception ignored) {}
        try { if (currentPage != null) currentPage.close(); } catch (Exception ignored) {}
        try { if (pdfRenderer != null) pdfRenderer.close(); } catch (Exception ignored) {}
        try { if (pdfFd != null) pdfFd.close(); } catch (Exception ignored) {}
        // Detach before recycling, or the view may draw a recycled bitmap.
        try { if (pdfView != null) pdfView.setImageBitmap(null); } catch (Exception ignored) {}
        if (pdfBitmap != null) pdfBitmap.recycle();
        super.onDestroy();
    }

    private static String fmtTime(int ms) {
        int s = ms / 1000;
        int m = s / 60;
        s = s % 60;
        return m + ":" + (s < 10 ? "0" : "") + s;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
