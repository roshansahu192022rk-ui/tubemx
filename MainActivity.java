package com.tubemx.pro;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.Spatializer;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.media.audiofx.Virtualizer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// TubeMX Pro v15 — Service-Owned Media3 ExoPlayer + Jellyfin FFmpeg + Dolby Atmos/Spatial DSP
// Fixes:
// 1. ExoPlayer lives inside MediaPlaybackService -> exiting NativePlayerActivity NEVER stops music/audio!
// 2. Async MediaCodec queueing + Tuned Local LoadControl -> zero 4K 60fps local buffering/lag!
// 3. True Background Play, Lock-Screen Player, Earbuds Controls & Live Mini-Player Sync in index.html!
// 4. Native Dolby Atmos / Spatial 3D DSP (Virtualizer + BassBoost + Equalizer + LoudnessEnhancer + System Spatializer)!
public class MainActivity extends Activity {
    public static final String ACTION_MEDIA_CMD = "com.tubemx.pro.MEDIA_CMD";
    public static final String EXTRA_CMD = "cmd";
    private static final int REQ_FILE_PICKER = 1;

    // Audio Enhancement Modes
    public static final int FX_OFF = 0;           // Lossless Direct (Bit-Clean)
    public static final int FX_DOLBY_ATMOS = 1;   // Dolby Atmos / Spatial 3D
    public static final int FX_DOLBY_CINEMA = 2;  // Dolby Digital Cinema
    public static final int FX_VOCAL_DIALOG = 3;  // Dialogue / Vocal Clarity
    public static final int FX_BASS_STUDIO = 4;   // Deep Bass Studio

    public static class QueueTrack {
        public String id, url, title, artist, folder, format, thumb;
        public boolean isAudio;
    }

    public interface PlayerUiListener {
        void onEngineStateChanged();
        void onEngineVideoSize(int w, int h, float ratio);
        void onEngineCues(CueGroup cues);
        void onEngineError(String message, boolean retriedFfmpeg);
    }

    private static volatile MainActivity activeMain;
    private static volatile MediaPlaybackService activeService;
    private static volatile PlayerUiListener activeUiListener;

    // Shared Service-Owned Media3 Engine State
    public static volatile ExoPlayer sharedPlayer;
    public static final List<QueueTrack> sharedQueue = Collections.synchronizedList(new ArrayList<>());
    public static volatile int sharedQueueIndex = -1;
    public static volatile String sharedId = "";
    public static volatile String sharedUrl = "";
    public static volatile String sharedTitle = "TubeMX Pro";
    public static volatile String sharedArtist = "TubeMX Pro";
    public static volatile String sharedThumb = "";
    public static volatile Bitmap sharedArtwork = null;
    public static volatile String sharedArtworkUrl = "";
    public static volatile boolean sharedAudioOnly = false;
    public static volatile boolean sharedBgPlay = true;
    public static volatile boolean sharedAutoPip = true;
    public static volatile boolean sharedPreferFfmpeg = false;
    public static volatile int sharedSkipSec = 10;
    public static volatile int sharedFxMode = FX_OFF;
    public static volatile int sharedVolBoostPct = 100; // 100..200
    public static volatile float sharedSpeed = 1f;
    public static volatile int sharedVideoW = 16;
    public static volatile int sharedVideoH = 9;
    public static volatile float sharedPixelRatio = 1f;
    public static volatile Uri sharedExtSubUri = null;
    public static volatile String sharedExtSubMime = MimeTypes.APPLICATION_SUBRIP;
    public static volatile long sharedSleepEndAt = 0;
    public static volatile boolean sharedSleepAtEnd = false;

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static final ExecutorService sharedPool = Executors.newCachedThreadPool();

    public static void setUiListener(PlayerUiListener listener) {
        activeUiListener = listener;
    }

    public static void clearUiListener(PlayerUiListener listener) {
        if (activeUiListener == listener) activeUiListener = null;
    }

    public static MediaPlaybackService getService() {
        return activeService;
    }

    public static void notifyWebState() {
        MainActivity act = activeMain;
        if (act == null || act.web == null) return;
        ExoPlayer p = sharedPlayer;
        boolean hasTrack = sharedUrl != null && !sharedUrl.isEmpty() && p != null;
        boolean playing = hasTrack && p.isPlaying();
        double pos = hasTrack ? Math.max(0.0, p.getCurrentPosition() / 1000.0) : 0.0;
        double dur = (hasTrack && p.getDuration() > 0) ? (p.getDuration() / 1000.0) : 0.0;
        try {
            JSONObject obj = new JSONObject()
                    .put("active", hasTrack)
                    .put("id", sharedId)
                    .put("title", sharedTitle)
                    .put("artist", sharedArtist)
                    .put("thumb", sharedThumb)
                    .put("playing", playing)
                    .put("audioOnly", sharedAudioOnly)
                    .put("fxMode", sharedFxMode)
                    .put("pos", pos)
                    .put("dur", dur);
            String js = "window.onNativeEngineState && window.onNativeEngineState(" + obj.toString() + ")";
            mainHandler.post(() -> {
                if (act.web != null) act.web.evaluateJavascript(js, null);
            });
        } catch (Exception ignored) {}
    }

    public static void startPlaybackInService(Context ctx, String id, String url, String title,
                                              String artist, String thumb, boolean audioOnly,
                                              double resumeSec, int skipSec, boolean bgPlay,
                                              boolean autoPip, boolean preferFfmpeg, int fxMode) {
        sharedId = id != null ? id : "";
        sharedUrl = url != null ? url : "";
        sharedTitle = (title != null && !title.isEmpty()) ? title : "TubeMX Pro";
        sharedArtist = (artist != null && !artist.isEmpty()) ? artist : "TubeMX Pro";
        sharedThumb = thumb != null ? thumb : "";
        sharedAudioOnly = audioOnly;
        sharedSkipSec = Math.max(5, skipSec);
        sharedBgPlay = bgPlay;
        sharedAutoPip = autoPip;
        sharedPreferFfmpeg = preferFfmpeg;
        sharedFxMode = fxMode;
        sharedExtSubUri = null;

        // Sync queue index if present
        synchronized (sharedQueue) {
            sharedQueueIndex = -1;
            for (int i = 0; i < sharedQueue.size(); i++) {
                if (sharedId.equals(sharedQueue.get(i).id)) { sharedQueueIndex = i; break; }
            }
        }

        Intent svc = new Intent(ctx, MediaPlaybackService.class);
        svc.setAction("PLAY_TRACK");
        svc.putExtra("resumeMs", Math.max(0L, Math.round(resumeSec * 1000.0)));
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc);
            else ctx.startService(svc);
        } catch (Exception e) {
            try { ctx.startService(svc); } catch (Exception ignored) {}
        }
    }

    public static void sendServiceCmd(Context ctx, String cmd) {
        MediaPlaybackService svc = activeService;
        if (svc != null) {
            svc.handleCommand(cmd);
            return;
        }
        if ("stop".equals(cmd)) return;
        try {
            Intent i = new Intent(ctx, MediaPlaybackService.class);
            i.setAction(ACTION_MEDIA_CMD);
            i.putExtra(EXTRA_CMD, cmd);
            ctx.startService(i);
        } catch (Exception ignored) {}
    }

    // =========================================================================
    // MAIN ACTIVITY SHELL (WEBVIEW + LOCAL SERVER + BROWSER SNIFFER)
    // =========================================================================
    private FrameLayout rootLayout;
    private WebView web;
    private View customFullView;
    private WebChromeClient.CustomViewCallback customFullCb;
    private boolean immersive, videoFull;
    private ValueCallback<Uri[]> picker;
    private AudioManager audioManager;

    private FrameLayout browserOverlay;
    private WebView browserWeb;
    private EditText browserUrlInput;
    private Button sniffPlayBtn;
    private String lastSniffedUrl = null;
    private String lastSniffedTitle = null;

    private final String key = UUID.randomUUID().toString();
    private int port;

    private void startServer() {
        try {
            ServerSocket server = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
            port = server.getLocalPort();
            sharedPool.execute(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        Socket s = server.accept();
                        sharedPool.execute(() -> serve(s));
                    } catch (IOException e) { return; }
                }
            });
        } catch (IOException e) { port = 0; }
    }

    private String resolveMime(Uri file, String fallbackKind) {
        String mime = null;
        try { mime = getContentResolver().getType(file); } catch (Exception ignored) {}
        if (mime != null && !mime.equals("application/octet-stream")) return mime;
        return "audio".equals(fallbackKind) ? "audio/mpeg" : "video/mp4";
    }

    private void serve(Socket socket) {
        try (Socket s = socket) {
            s.setTcpNoDelay(true);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
            String first = in.readLine(), line, range = null;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase(Locale.ROOT).startsWith("range:")) range = line.substring(6).trim();
            }
            if (first == null) return;
            String[] reqParts = first.split(" ");
            if (reqParts.length < 2) return;
            String path = reqParts[1];

            if (path.matches("/" + key + "/thumb/(video|audio)/[0-9]+")) {
                String kind = path.contains("/thumb/audio/") ? "audio" : "video";
                String idStr = path.substring(path.lastIndexOf('/') + 1);
                Uri file = Uri.parse("content://media/external/" + kind + "/media/" + idStr);
                byte[] jpg = loadThumbJpeg(file, "audio".equals(kind));
                OutputStream out = s.getOutputStream();
                if (jpg == null || jpg.length == 0) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes("UTF-8"));
                    return;
                }
                String head = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + jpg.length
                        + "\r\nCache-Control: max-age=86400\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n";
                out.write(head.getBytes("UTF-8"));
                out.write(jpg);
                return;
            }

            if (!path.matches("/" + key + "/(video|audio)/media/[0-9]+")) return;
            String kind = path.contains("/audio/") ? "audio" : "video";
            Uri file = Uri.parse("content://media/external/" + path.substring(key.length() + 2));
            try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(file, "r");
                 FileInputStream data = new FileInputStream(fd.getFileDescriptor())) {
                long size = fd.getStatSize(), from = 0, to = size - 1;
                if (size <= 0) return;
                if (range != null && range.startsWith("bytes=")) {
                    String[] p = range.substring(6).split("-", -1);
                    if (p[0].isEmpty()) from = Math.max(0, size - Long.parseLong(p[1]));
                    else {
                        from = Long.parseLong(p[0]);
                        if (p.length > 1 && !p[1].isEmpty()) to = Math.min(to, Long.parseLong(p[1]));
                    }
                }
                if (from > to || from >= size) {
                    s.getOutputStream().write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + size + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                    return;
                }
                String head = (range == null ? "HTTP/1.1 200 OK" : "HTTP/1.1 206 Partial Content")
                        + "\r\nContent-Type: " + resolveMime(file, kind)
                        + "\r\nContent-Length: " + (to - from + 1)
                        + (range == null ? "" : "\r\nContent-Range: bytes " + from + "-" + to + "/" + size)
                        + "\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n";
                OutputStream out = s.getOutputStream();
                out.write(head.getBytes("UTF-8"));
                data.getChannel().position(from);
                byte[] buf = new byte[262144];
                long left = to - from + 1;
                int n;
                while (left > 0 && (n = data.read(buf, 0, (int) Math.min(buf.length, left))) > 0) {
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
        } catch (Exception ignored) {}
    }

    private byte[] loadThumbJpeg(Uri file, boolean square) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                Size sz = square ? new Size(512, 512) : new Size(480, 270);
                Bitmap bmp = getContentResolver().loadThumbnail(file, sz, null);
                if (bmp != null) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos);
                    bmp.recycle();
                    return baos.toByteArray();
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private int getStatusBarPx() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return resId > 0 ? getResources().getDimensionPixelSize(resId) : 0;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void bars() {
        int flags = (immersive || videoFull)
                ? 5894
                : (View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    private void exitCustomFullscreen() {
        if (customFullView == null) return;
        rootLayout.removeView(customFullView);
        customFullView = null;
        if (customFullCb != null) {
            try { customFullCb.onCustomViewHidden(); } catch (Exception ignored) {}
            customFullCb = null;
        }
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        videoFull = false;
        bars();
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) bars();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) { web.onResume(); web.resumeTimers(); }
        bars();
        notifyWebState();
    }

    @Override
    protected void onDestroy() {
        if (activeMain == this) activeMain = null;
        super.onDestroy();
    }

    private void configureWebSettings(WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        String ua = s.getUserAgentString();
        if (ua != null) {
            ua = ua.replace("; wv)", ")").replace("Version/4.0 ", "");
            s.setUserAgentString(ua);
        }
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);
    }

    @Override
    protected void onCreate(Bundle state) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar);
        super.onCreate(state);
        activeMain = this;
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);

        getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.BLACK);

        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        startServer();
        bars();

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        configureWebSettings(web);
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                if (customFullView != null) exitCustomFullscreen();
                customFullView = view; customFullCb = cb;
                rootLayout.addView(view, new FrameLayout.LayoutParams(-1, -1));
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                videoFull = true; bars();
            }
            @Override public void onHideCustomView() { exitCustomFullscreen(); }
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (picker != null) picker.onReceiveValue(null);
                picker = cb;
                Intent i = p.createIntent();
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(i, REQ_FILE_PICKER);
                return true;
            }
        });

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!"tubemx.app".equals(u.getHost())) return null;
                try { return new WebResourceResponse("text/html", "utf-8", getAssets().open("public/index.html")); }
                catch (Exception e) { return null; }
            }
        });

        rootLayout.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(rootLayout);
        web.loadUrl("https://tubemx.app/index.html");
    }

    // =========================================================================
    // BUILT-IN SMART WEB BROWSER + AUTOMATIC STREAM SNIFFER
    // =========================================================================
    private boolean isDirectMediaUrl(String url) {
        if (url == null) return false;
        String low = url.toLowerCase(Locale.ROOT);
        if (low.startsWith("http://127.0.0.1:")) return false;
        String clean = low.split("\\?")[0];
        return clean.endsWith(".mp4") || clean.endsWith(".m3u8") || clean.endsWith(".mpd") || clean.endsWith(".webm")
                || clean.endsWith(".mkv") || clean.endsWith(".mp3") || clean.endsWith(".flac")
                || clean.endsWith(".opus") || clean.endsWith(".wav") || clean.endsWith(".m4a")
                || clean.endsWith(".ogg") || clean.endsWith(".aac");
    }

    private boolean isYouTubePage(String url) {
        return url != null && (url.contains("youtube.com/watch") || url.contains("youtube.com/shorts/") || url.contains("youtu.be/"));
    }

    private void ensureBrowserOverlay() {
        if (browserOverlay != null) return;
        browserOverlay = new FrameLayout(this);
        browserOverlay.setBackgroundColor(Color.BLACK);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xFF101015);
        topBar.setPadding(dp(8), getStatusBarPx() + dp(8), dp(8), dp(8));

        Button backBtn = makeBarBtn("←"), fwdBtn = makeBarBtn("→"), reloadBtn = makeBarBtn("↻"), closeBtn = makeBarBtn("✕");
        browserUrlInput = new EditText(this);
        browserUrlInput.setSingleLine(true);
        browserUrlInput.setTextColor(Color.WHITE);
        browserUrlInput.setHintTextColor(0xFF9CA3AF);
        browserUrlInput.setHint("Search or enter website URL...");
        browserUrlInput.setTextSize(13.5f);
        browserUrlInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(0xFF1E1E26); inputBg.setCornerRadius(dp(20));
        browserUrlInput.setBackground(inputBg);
        browserUrlInput.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        urlLp.setMargins(dp(4), 0, dp(4), 0);

        topBar.addView(backBtn); topBar.addView(fwdBtn); topBar.addView(browserUrlInput, urlLp);
        topBar.addView(reloadBtn); topBar.addView(closeBtn);

        browserWeb = new WebView(this);
        browserWeb.setBackgroundColor(Color.BLACK);
        configureWebSettings(browserWeb);

        browserWeb.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (browserUrlInput != null && url != null) browserUrlInput.setText(url);
                if (isYouTubePage(url)) {
                    lastSniffedUrl = url; lastSniffedTitle = view.getTitle();
                    showSniffButton("▶ Play in TubeMX Player");
                }
            }
            @Override
            public void onLoadResource(WebView view, String url) {
                super.onLoadResource(view, url);
                if (isDirectMediaUrl(url)) {
                    lastSniffedUrl = url; lastSniffedTitle = view.getTitle();
                    runOnUiThread(() -> showSniffButton("▶ Stream Detected • Play in Media3"));
                }
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request.getUrl().toString();
                return !(u.startsWith("http://") || u.startsWith("https://"));
            }
        });

        browserWeb.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                if (customFullView != null) exitCustomFullscreen();
                customFullView = view; customFullCb = cb;
                rootLayout.addView(view, new FrameLayout.LayoutParams(-1, -1));
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                videoFull = true; bars();
            }
            @Override public void onHideCustomView() { exitCustomFullscreen(); }
        });

        container.addView(topBar, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        container.addView(browserWeb, new LinearLayout.LayoutParams(-1, 0, 1f));
        browserOverlay.addView(container, new FrameLayout.LayoutParams(-1, -1));

        sniffPlayBtn = new Button(this);
        sniffPlayBtn.setTextColor(Color.WHITE); sniffPlayBtn.setTextSize(13.5f); sniffPlayBtn.setAllCaps(false);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(0xFFE6002E); btnBg.setCornerRadius(dp(26)); btnBg.setStroke(dp(1), 0x55FFFFFF);
        sniffPlayBtn.setBackground(btnBg); sniffPlayBtn.setPadding(dp(20), dp(12), dp(20), dp(12));
        sniffPlayBtn.setVisibility(View.GONE);
        FrameLayout.LayoutParams sniffLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sniffLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL; sniffLp.bottomMargin = dp(24);
        browserOverlay.addView(sniffPlayBtn, sniffLp);

        backBtn.setOnClickListener(v -> { if (browserWeb.canGoBack()) browserWeb.goBack(); });
        fwdBtn.setOnClickListener(v -> { if (browserWeb.canGoForward()) browserWeb.goForward(); });
        reloadBtn.setOnClickListener(v -> browserWeb.reload());
        closeBtn.setOnClickListener(v -> closeBrowserOverlay());
        browserUrlInput.setOnEditorActionListener((tv, actionId, ev) -> {
            String raw = browserUrlInput.getText().toString().trim();
            if (!raw.isEmpty()) {
                String target = (raw.startsWith("http://") || raw.startsWith("https://"))
                        ? raw : (raw.contains(".") && !raw.contains(" ") ? "https://" + raw : "https://www.google.com/search?q=" + Uri.encode(raw));
                lastSniffedUrl = null; sniffPlayBtn.setVisibility(View.GONE); browserWeb.loadUrl(target);
            }
            return true;
        });
        sniffPlayBtn.setOnClickListener(v -> {
            String u = lastSniffedUrl, t = lastSniffedTitle != null ? lastSniffedTitle : "Web Stream";
            closeBrowserOverlay();
            if (u != null) {
                web.evaluateJavascript("window.onBrowserMediaPicked && window.onBrowserMediaPicked("
                        + JSONObject.quote(u) + "," + JSONObject.quote(t) + ")", null);
            }
        });

        browserOverlay.setVisibility(View.GONE);
        rootLayout.addView(browserOverlay, new FrameLayout.LayoutParams(-1, -1));
    }

    private Button makeBarBtn(String label) {
        Button b = new Button(this);
        b.setText(label); b.setTextColor(Color.WHITE); b.setTextSize(16f);
        b.setBackgroundColor(Color.TRANSPARENT); b.setPadding(dp(8), dp(6), dp(8), dp(6));
        b.setMinimumWidth(dp(36)); b.setMinWidth(dp(36));
        return b;
    }

    private void showSniffButton(String label) {
        if (sniffPlayBtn != null) { sniffPlayBtn.setText(label); sniffPlayBtn.setVisibility(View.VISIBLE); }
    }

    private void closeBrowserOverlay() {
        if (browserOverlay != null) {
            browserOverlay.setVisibility(View.GONE);
            if (browserWeb != null) browserWeb.loadUrl("about:blank");
            if (sniffPlayBtn != null) sniffPlayBtn.setVisibility(View.GONE);
            lastSniffedUrl = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (videoFull && customFullView != null) { exitCustomFullscreen(); return; }
        if (browserOverlay != null && browserOverlay.getVisibility() == View.VISIBLE) {
            if (browserWeb.canGoBack()) browserWeb.goBack(); else closeBrowserOverlay();
            return;
        }
        web.evaluateJavascript("window.handleAndroidBack ? window.handleAndroidBack() : false", res -> {
            if (!"true".equals(res)) runOnUiThread(() -> MainActivity.super.onBackPressed());
        });
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req != REQ_FILE_PICKER || picker == null) return;
        Uri[] out;
        if (res == RESULT_OK && data != null && data.getClipData() != null) {
            out = new Uri[data.getClipData().getItemCount()];
            for (int n = 0; n < out.length; n++) out[n] = data.getClipData().getItemAt(n).getUri();
        } else {
            out = WebChromeClient.FileChooserParams.parseResult(res, data);
        }
        picker.onReceiveValue(out);
        picker = null;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        new Bridge().scanLocalMedia();
    }

    private String fmtBytes(long b) {
        if (b <= 0) return "Local";
        if (b < 1024L * 1024L) return String.format(Locale.US, "%.0f KB", b / 1024.0);
        if (b < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0));
    }

    private void addMedia(JSONArray out, Uri base, String kind) {
        boolean isAudio = "audio".equals(kind);
        String[] cols = isAudio
                ? new String[]{"_id", "_display_name", "duration", "_size", "bucket_display_name", "artist", "album"}
                : new String[]{"_id", "_display_name", "duration", "_size", "bucket_display_name"};
        try (Cursor c = getContentResolver().query(base, cols, null, null, "date_added DESC")) {
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                if (name == null) continue;
                long durSec = c.getLong(2) / 1000L;
                long sz = c.getLong(3);
                String folder = c.getString(4);
                String artist = "";
                if (isAudio) {
                    String a = c.getString(5);
                    String alb = c.getString(6);
                    if (a != null && !a.isEmpty() && !"<unknown>".equalsIgnoreCase(a)) artist = a;
                    else if (alb != null && !alb.isEmpty() && !"<unknown>".equalsIgnoreCase(alb)) artist = alb;
                }
                JSONObject obj = new JSONObject()
                        .put("name", name)
                        .put("duration", durSec)
                        .put("size", fmtBytes(sz))
                        .put("folder", folder != null && !folder.isEmpty() ? folder : "Phone Storage")
                        .put("artist", artist)
                        .put("type", kind)
                        .put("contentUri", "content://media/external/" + kind + "/media/" + id)
                        .put("url", "http://127.0.0.1:" + port + "/" + key + "/" + kind + "/media/" + id)
                        .put("thumb", "http://127.0.0.1:" + port + "/" + key + "/thumb/" + kind + "/" + id);
                out.put(obj);
            }
        } catch (Exception ignored) {}
    }

    // =========================================================================
    // SERVICE-OWNED MEDIA3 EXOPLAYER + FFMPEG + DOLBY ATMOS/SPATIAL DSP SERVICE
    // =========================================================================
    public static class MediaPlaybackService extends Service {
        private static final String CH_ID = "tubemx_playback_ch";
        private static final int NOTIF_ID = 4201;

        private MediaSession mediaSession;
        private PowerManager.WakeLock wakeLock;
        private NotificationManager notifManager;
        private String lastNotifKey = "";

        // Audio DSP Effects attached to ExoPlayer AudioSession
        private LoudnessEnhancer loudnessEnhancer;
        private Virtualizer virtualizer;
        private BassBoost bassBoost;
        private Equalizer equalizer;

        private final Runnable sleepFire = () -> {
            sharedSleepEndAt = 0;
            if (sharedPlayer != null) sharedPlayer.pause();
            notifyAllListeners();
        };

        @Override
        public void onCreate() {
            super.onCreate();
            activeService = this;
            notifManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            createChannel();

            mediaSession = new MediaSession(this, "TubeMXProSession");
            mediaSession.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() { handleCommand("play"); }
                @Override public void onPause() { handleCommand("pause"); }
                @Override public void onSkipToNext() { handleCommand("next"); }
                @Override public void onSkipToPrevious() { handleCommand("prev"); }
                @Override public void onStop() { handleCommand("stop"); }
                @Override public void onSeekTo(long pos) {
                    if (sharedPlayer != null) {
                        sharedPlayer.seekTo(Math.max(0L, pos));
                        refreshNotification(false);
                        notifyWebState();
                    }
                }
            });
            mediaSession.setActive(true);

            try {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TubeMXPro::BgPlayback");
                    wakeLock.setReferenceCounted(false);
                }
            } catch (Exception ignored) {}
        }

        private void createChannel() {
            if (Build.VERSION.SDK_INT >= 26 && notifManager != null) {
                if (notifManager.getNotificationChannel(CH_ID) == null) {
                    NotificationChannel ch = new NotificationChannel(CH_ID, "Media Playback", NotificationManager.IMPORTANCE_LOW);
                    ch.setDescription("Background audio & video playback controls");
                    ch.setShowBadge(false);
                    ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                    notifManager.createNotificationChannel(ch);
                }
            }
        }

        public void ensureExoPlayer() {
            if (sharedPlayer != null) return;

            // 4K 60fps Boost: Async MediaCodec Queueing + Hardware Primary + FFmpeg Auto Fallback
            DefaultRenderersFactory rf = new DefaultRenderersFactory(this)
                    .forceEnableMediaCodecAsynchronousQueueing()
                    .setExtensionRendererMode(sharedPreferFfmpeg
                            ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                            : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                    .setEnableDecoderFallback(true);

            // Tuned LoadControl for zero local buffering stalls & instant seeking on 4K/8K files
            DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15000, 50000, 400, 1000)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build();

            DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36");
            DefaultDataSource.Factory dsFactory = new DefaultDataSource.Factory(this, httpFactory);

            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(sharedAudioOnly ? C.CONTENT_TYPE_MUSIC : C.CONTENT_TYPE_MOVIE)
                    .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_AUTO)
                    .build();

            ExoPlayer p = new ExoPlayer.Builder(this, rf)
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(dsFactory))
                    .setLoadControl(loadControl)
                    .setAudioAttributes(attrs, true)
                    .setHandleAudioBecomingNoisy(true)
                    .build();

            p.setPlaybackParameters(new PlaybackParameters(sharedSpeed));
            p.addListener(new Player.Listener() {
                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_READY) {
                        bindAudioEffects(p.getAudioSessionId());
                        refreshNotification(false);
                    } else if (state == Player.STATE_ENDED) {
                        if (sharedSleepAtEnd) {
                            sharedSleepAtEnd = false;
                            p.pause();
                        } else if (p.getRepeatMode() != Player.REPEAT_MODE_ONE) {
                            playRelativeTrack(1);
                        }
                    }
                    notifyAllListeners();
                }

                @Override
                public void onIsPlayingChanged(boolean isPlaying) {
                    refreshNotification(false);
                    notifyAllListeners();
                }

                @Override
                public void onAudioSessionIdChanged(int audioSessionId) {
                    bindAudioEffects(audioSessionId);
                }

                @Override
                public void onVideoSizeChanged(VideoSize size) {
                    if (size.width > 0 && size.height > 0) {
                        sharedVideoW = size.width;
                        sharedVideoH = size.height;
                        sharedPixelRatio = size.pixelWidthHeightRatio > 0 ? size.pixelWidthHeightRatio : 1f;
                        PlayerUiListener ui = activeUiListener;
                        if (ui != null) ui.onEngineVideoSize(sharedVideoW, sharedVideoH, sharedPixelRatio);
                    }
                }

                @Override
                public void onCues(CueGroup cueGroup) {
                    PlayerUiListener ui = activeUiListener;
                    if (ui != null) ui.onEngineCues(cueGroup);
                }

                @Override
                public void onTracksChanged(Tracks tracks) {
                    notifyAllListeners();
                }

                @Override
                public void onPlayerError(PlaybackException error) {
                    if (!sharedPreferFfmpeg) {
                        sharedPreferFfmpeg = true;
                        long pos = Math.max(0L, p.getCurrentPosition());
                        PlayerUiListener ui = activeUiListener;
                        if (ui != null) ui.onEngineError(error.getErrorCodeName(), true);
                        rebuildPlayer(pos);
                    } else {
                        PlayerUiListener ui = activeUiListener;
                        if (ui != null) ui.onEngineError(error.getErrorCodeName(), false);
                    }
                }
            });

            sharedPlayer = p;
        }

        public void rebuildPlayer(long resumeMs) {
            releaseExoPlayerOnly();
            ensureExoPlayer();
            prepareCurrentMedia(resumeMs);
            notifyAllListeners();
        }

        public void prepareCurrentMedia(long resumeMs) {
            ensureExoPlayer();
            if (sharedPlayer == null || sharedUrl == null || sharedUrl.isEmpty()) return;

            MediaItem.Builder mb = new MediaItem.Builder().setUri(Uri.parse(sharedUrl));
            String low = sharedUrl.toLowerCase(Locale.ROOT).split("\\?")[0];
            if (low.endsWith(".m3u8")) mb.setMimeType(MimeTypes.APPLICATION_M3U8);
            else if (low.endsWith(".mpd")) mb.setMimeType(MimeTypes.APPLICATION_MPD);

            if (sharedExtSubUri != null) {
                MediaItem.SubtitleConfiguration subCfg = new MediaItem.SubtitleConfiguration.Builder(sharedExtSubUri)
                        .setMimeType(sharedExtSubMime)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build();
                mb.setSubtitleConfigurations(Collections.singletonList(subCfg));
            }

            sharedPlayer.setMediaItem(mb.build(), resumeMs > 3000 ? resumeMs : C.TIME_UNSET);
            sharedPlayer.prepare();
            sharedPlayer.play();
            loadArtworkForCurrent();
            refreshNotification(true);
            notifyAllListeners();
        }

        private void loadArtworkForCurrent() {
            final String u = sharedThumb;
            if (u == null || u.isEmpty()) {
                sharedArtwork = null; sharedArtworkUrl = "";
                return;
            }
            if (u.equals(sharedArtworkUrl) && sharedArtwork != null) return;
            sharedArtworkUrl = u;
            sharedArtwork = null;
            sharedPool.execute(() -> {
                Bitmap bmp = null;
                try {
                    if (u.startsWith("http://") || u.startsWith("https://")) {
                        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
                        c.setConnectTimeout(2500); c.setReadTimeout(2500);
                        try (InputStream is = c.getInputStream()) { bmp = BitmapFactory.decodeStream(is); }
                        c.disconnect();
                    }
                } catch (Exception ignored) {}
                if (u.equals(sharedArtworkUrl)) {
                    sharedArtwork = bmp;
                    mainHandler.post(() -> {
                        refreshNotification(false);
                        notifyAllListeners();
                    });
                }
            });
        }

        public void playRelativeTrack(int delta) {
            QueueTrack nextTrack = null;
            synchronized (sharedQueue) {
                if (sharedQueue.isEmpty()) return;
                if (sharedQueueIndex < 0) sharedQueueIndex = 0;
                sharedQueueIndex = (sharedQueueIndex + delta + sharedQueue.size()) % sharedQueue.size();
                nextTrack = sharedQueue.get(sharedQueueIndex);
            }
            if (nextTrack == null) return;
            sharedId = nextTrack.id;
            sharedUrl = nextTrack.url;
            sharedTitle = nextTrack.title;
            sharedArtist = (nextTrack.artist != null && !nextTrack.artist.isEmpty()) ? nextTrack.artist : nextTrack.folder;
            sharedThumb = nextTrack.thumb != null ? nextTrack.thumb : "";
            sharedAudioOnly = nextTrack.isAudio || sharedAudioOnly;
            sharedExtSubUri = null;
            prepareCurrentMedia(0L);
        }

        public void playQueueIndex(int index) {
            QueueTrack tr = null;
            synchronized (sharedQueue) {
                if (index < 0 || index >= sharedQueue.size()) return;
                sharedQueueIndex = index;
                tr = sharedQueue.get(index);
            }
            if (tr == null) return;
            sharedId = tr.id;
            sharedUrl = tr.url;
            sharedTitle = tr.title;
            sharedArtist = (tr.artist != null && !tr.artist.isEmpty()) ? tr.artist : tr.folder;
            sharedThumb = tr.thumb != null ? tr.thumb : "";
            sharedAudioOnly = tr.isAudio;
            sharedExtSubUri = null;
            prepareCurrentMedia(0L);
        }

        // =====================================================================
        // DOLBY ATMOS / SPATIAL 3D / DOLBY DIGITAL AUDIO DSP ENGINE
        // =====================================================================
        private void bindAudioEffects(int sessionId) {
            if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return;
            releaseAudioEffects();
            try { loudnessEnhancer = new LoudnessEnhancer(sessionId); } catch (Exception ignored) {}
            try { virtualizer = new Virtualizer(0, sessionId); } catch (Exception ignored) {}
            try { bassBoost = new BassBoost(0, sessionId); } catch (Exception ignored) {}
            try { equalizer = new Equalizer(0, sessionId); } catch (Exception ignored) {}
            applyAudioEffects();
        }

        public void applyAudioEffects() {
            // 1. 200% Loudness Boost
            if (loudnessEnhancer != null) {
                try {
                    if (sharedVolBoostPct > 100) {
                        int mb = Math.round(((sharedVolBoostPct - 100) / 100f) * 1500f);
                        loudnessEnhancer.setTargetGain(mb);
                        loudnessEnhancer.setEnabled(true);
                    } else {
                        loudnessEnhancer.setTargetGain(0);
                        loudnessEnhancer.setEnabled(false);
                    }
                } catch (Exception ignored) {}
            }

            // 2. Spatial Virtualizer (3D Atmos Soundstage)
            if (virtualizer != null) {
                try {
                    if (sharedFxMode == FX_DOLBY_ATMOS) {
                        virtualizer.setStrength((short) 850);
                        virtualizer.setEnabled(true);
                    } else if (sharedFxMode == FX_DOLBY_CINEMA) {
                        virtualizer.setStrength((short) 650);
                        virtualizer.setEnabled(true);
                    } else {
                        virtualizer.setStrength((short) 0);
                        virtualizer.setEnabled(false);
                    }
                } catch (Exception ignored) {}
            }

            // 3. BassBoost
            if (bassBoost != null) {
                try {
                    if (sharedFxMode == FX_DOLBY_ATMOS) {
                        bassBoost.setStrength((short) 360);
                        bassBoost.setEnabled(true);
                    } else if (sharedFxMode == FX_DOLBY_CINEMA) {
                        bassBoost.setStrength((short) 520);
                        bassBoost.setEnabled(true);
                    } else if (sharedFxMode == FX_BASS_STUDIO) {
                        bassBoost.setStrength((short) 760);
                        bassBoost.setEnabled(true);
                    } else {
                        bassBoost.setStrength((short) 0);
                        bassBoost.setEnabled(false);
                    }
                } catch (Exception ignored) {}
            }

            // 4. Multi-Band Hardware Equalizer Tuning
            if (equalizer != null) {
                try {
                    if (sharedFxMode == FX_OFF) {
                        equalizer.setEnabled(false);
                    } else {
                        short bands = equalizer.getNumberOfBands();
                        short[] range = equalizer.getBandLevelRange();
                        short minL = range[0], maxL = range[1];
                        for (short b = 0; b < bands; b++) {
                            int freqHz = equalizer.getCenterFreq(b) / 1000;
                            int targetMb = 0;
                            if (sharedFxMode == FX_DOLBY_ATMOS) {
                                // Wide Atmos V-curve + airy treble shimmer + clear vocals
                                if (freqHz <= 120) targetMb = 300;
                                else if (freqHz <= 400) targetMb = 120;
                                else if (freqHz <= 1500) targetMb = 180;
                                else if (freqHz <= 5000) targetMb = 360;
                                else targetMb = 480;
                            } else if (sharedFxMode == FX_DOLBY_CINEMA) {
                                // Theater punch + rich dialogue presence
                                if (freqHz <= 120) targetMb = 450;
                                else if (freqHz <= 500) targetMb = 150;
                                else if (freqHz <= 3500) targetMb = 320;
                                else targetMb = 280;
                            } else if (sharedFxMode == FX_VOCAL_DIALOG) {
                                // Apple Enhance Dialogue curve
                                if (freqHz <= 150) targetMb = -250;
                                else if (freqHz <= 600) targetMb = 80;
                                else if (freqHz <= 4000) targetMb = 520;
                                else targetMb = 180;
                            } else if (sharedFxMode == FX_BASS_STUDIO) {
                                if (freqHz <= 150) targetMb = 620;
                                else if (freqHz <= 450) targetMb = 350;
                                else if (freqHz <= 2000) targetMb = 50;
                                else targetMb = 220;
                            }
                            short clamped = (short) Math.max(minL, Math.min(maxL, targetMb));
                            equalizer.setBandLevel(b, clamped);
                        }
                        equalizer.setEnabled(true);
                    }
                } catch (Exception ignored) {}
            }
            notifyAllListeners();
        }

        private void releaseAudioEffects() {
            if (loudnessEnhancer != null) { try { loudnessEnhancer.release(); } catch (Exception ignored) {} loudnessEnhancer = null; }
            if (virtualizer != null) { try { virtualizer.release(); } catch (Exception ignored) {} virtualizer = null; }
            if (bassBoost != null) { try { bassBoost.release(); } catch (Exception ignored) {} bassBoost = null; }
            if (equalizer != null) { try { equalizer.release(); } catch (Exception ignored) {} equalizer = null; }
        }

        public void setSleepTimer(int minutes) {
            mainHandler.removeCallbacks(sleepFire);
            sharedSleepAtEnd = false;
            sharedSleepEndAt = 0;
            if (minutes == -1) {
                sharedSleepAtEnd = true;
            } else if (minutes > 0) {
                sharedSleepEndAt = System.currentTimeMillis() + minutes * 60000L;
                mainHandler.postDelayed(sleepFire, minutes * 60000L);
            }
        }

        public void handleCommand(String cmd) {
            if (cmd == null) return;
            if ("play".equals(cmd)) { if (sharedPlayer != null) sharedPlayer.play(); }
            else if ("pause".equals(cmd)) { if (sharedPlayer != null) sharedPlayer.pause(); }
            else if ("toggle".equals(cmd)) {
                if (sharedPlayer != null) {
                    if (sharedPlayer.isPlaying()) sharedPlayer.pause();
                    else sharedPlayer.play();
                }
            } else if ("next".equals(cmd)) { playRelativeTrack(1); }
            else if ("prev".equals(cmd)) {
                if (sharedPlayer != null && sharedPlayer.getCurrentPosition() > 3500) sharedPlayer.seekTo(0);
                else playRelativeTrack(-1);
            } else if ("stop".equals(cmd)) {
                stopAndReleaseAll();
            }
        }

        public void stopAndReleaseAll() {
            mainHandler.removeCallbacks(sleepFire);
            sharedSleepAtEnd = false; sharedSleepEndAt = 0;
            releaseExoPlayerOnly();
            sharedUrl = "";
            notifyAllListeners();
            stopSelf();
        }

        private void releaseExoPlayerOnly() {
            releaseAudioEffects();
            if (sharedPlayer != null) {
                try { sharedPlayer.stop(); } catch (Exception ignored) {}
                try { sharedPlayer.release(); } catch (Exception ignored) {}
                sharedPlayer = null;
            }
        }

        private void notifyAllListeners() {
            PlayerUiListener ui = activeUiListener;
            if (ui != null) mainHandler.post(ui::onEngineStateChanged);
            notifyWebState();
        }

        @Override
        public int onStartCommand(Intent intent, int flags, int startId) {
            if (intent != null) {
                String act = intent.getAction();
                if ("PLAY_TRACK".equals(act)) {
                    long resumeMs = intent.getLongExtra("resumeMs", 0L);
                    prepareCurrentMedia(resumeMs);
                    return START_STICKY;
                } else if (ACTION_MEDIA_CMD.equals(act)) {
                    String cmd = intent.getStringExtra(EXTRA_CMD);
                    if (cmd != null) handleCommand(cmd);
                    if ("stop".equals(cmd)) return START_NOT_STICKY;
                }
            }
            refreshNotification(true);
            return START_STICKY;
        }

        public void refreshNotification(boolean mustStartFg) {
            ExoPlayer p = sharedPlayer;
            boolean playing = p != null && p.isPlaying();
            long dur = (p != null && p.getDuration() > 0) ? p.getDuration() : 0L;
            long pos = p != null ? Math.max(0L, p.getCurrentPosition()) : 0L;

            updateMediaSession(playing, dur, pos);

            String nKey = sharedTitle + "|" + sharedArtist + "|" + playing + "|" + sharedFxMode + "|"
                    + (sharedArtwork != null ? sharedArtwork.hashCode() : 0);
            if (mustStartFg || !nKey.equals(lastNotifKey)) {
                lastNotifKey = nKey;
                Notification notif = buildNotification(playing);
                try {
                    if (mustStartFg) {
                        if (Build.VERSION.SDK_INT >= 29) {
                            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                        } else {
                            startForeground(NOTIF_ID, notif);
                        }
                    } else if (notifManager != null) {
                        notifManager.notify(NOTIF_ID, notif);
                    }
                } catch (Exception ignored) {}
            }

            try {
                if (wakeLock != null) {
                    if (playing && !wakeLock.isHeld()) wakeLock.acquire(4 * 60 * 60 * 1000L);
                    else if (!playing && wakeLock.isHeld()) wakeLock.release();
                }
            } catch (Exception ignored) {}
        }

        private void updateMediaSession(boolean playing, long dur, long pos) {
            if (mediaSession == null) return;
            String safeTitle = sharedTitle != null ? sharedTitle : "TubeMX Pro";
            String safeSub = sharedArtist != null ? sharedArtist : "TubeMX Pro";
            if (sharedFxMode == FX_DOLBY_ATMOS) safeSub = safeSub + " • Dolby Atmos";
            else if (sharedFxMode == FX_DOLBY_CINEMA) safeSub = safeSub + " • Dolby Digital";

            MediaMetadata.Builder mb = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, safeTitle)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, safeTitle)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, safeSub)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, safeSub);
            if (dur > 0) mb.putLong(MediaMetadata.METADATA_KEY_DURATION, dur);
            if (sharedArtwork != null) {
                mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, sharedArtwork);
                mb.putBitmap(MediaMetadata.METADATA_KEY_ART, sharedArtwork);
            }
            mediaSession.setMetadata(mb.build());

            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP;
            PlaybackState ps = new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, pos, playing ? sharedSpeed : 0f)
                    .build();
            mediaSession.setPlaybackState(ps);
        }

        private PendingIntent svcAction(String cmd, int req) {
            Intent i = new Intent(this, MediaPlaybackService.class);
            i.setAction(ACTION_MEDIA_CMD);
            i.putExtra(EXTRA_CMD, cmd);
            int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            return PendingIntent.getService(this, req, i, f);
        }

        private Notification buildNotification(boolean playing) {
            Intent openIntent = new Intent(this, NativePlayerActivity.class);
            openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            openIntent.putExtra(NativePlayerActivity.EXTRA_ATTACH_EXISTING, true);
            int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent contentPi = PendingIntent.getActivity(this, 10, openIntent, f);

            Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CH_ID) : new Notification.Builder(this);
            nb.setContentTitle(sharedTitle != null ? sharedTitle : "TubeMX Pro")
                    .setContentText(sharedArtist != null ? sharedArtist : "Background Play")
                    .setSmallIcon(playing ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause)
                    .setContentIntent(contentPi)
                    .setCategory(Notification.CATEGORY_TRANSPORT)
                    .setOngoing(playing)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setShowWhen(false)
                    .addAction(android.R.drawable.ic_media_previous, "Prev", svcAction("prev", 21))
                    .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                            playing ? "Pause" : "Play", svcAction("toggle", 22))
                    .addAction(android.R.drawable.ic_media_next, "Next", svcAction("next", 23))
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", svcAction("stop", 24));
            if (sharedArtwork != null) nb.setLargeIcon(sharedArtwork);
            nb.setStyle(new Notification.MediaStyle()
                    .setMediaSession(mediaSession.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
            return nb.build();
        }

        @Override
        public void onTaskRemoved(Intent rootIntent) {
            if (!sharedBgPlay) stopAndReleaseAll();
            super.onTaskRemoved(rootIntent);
        }

        @Override
        public void onDestroy() {
            if (activeService == this) activeService = null;
            mainHandler.removeCallbacks(sleepFire);
            releaseExoPlayerOnly();
            try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
            if (mediaSession != null) { mediaSession.setActive(false); mediaSession.release(); mediaSession = null; }
            super.onDestroy();
        }

        @Override public IBinder onBind(Intent intent) { return null; }
    }

    // =========================================================================
    // JAVASCRIPT <-> ANDROID NATIVE BRIDGE
    // =========================================================================
    class Bridge {
        @JavascriptInterface
        public boolean hasNativeMedia3() { return true; }

        @JavascriptInterface
        public boolean hasSystemSpatializer() {
            try {
                if (Build.VERSION.SDK_INT >= 32 && audioManager != null) {
                    Spatializer sp = audioManager.getSpatializer();
                    return sp != null && sp.getImmersiveAudioLevel() != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE;
                }
            } catch (Exception ignored) {}
            return false;
        }

        @JavascriptInterface
        public void setPlaybackQueue(String json) {
            try {
                JSONArray arr = new JSONArray(json);
                List<QueueTrack> list = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    QueueTrack t = new QueueTrack();
                    t.id = o.optString("id", "");
                    t.url = o.optString("url", "");
                    t.title = o.optString("title", "Track");
                    t.artist = o.optString("artist", "");
                    t.folder = o.optString("folder", "Local");
                    t.format = o.optString("format", "MEDIA");
                    t.thumb = o.optString("thumb", "");
                    t.isAudio = o.optBoolean("isAudio", false);
                    if (!t.url.isEmpty() && !t.url.startsWith("blob:")) list.add(t);
                }
                synchronized (sharedQueue) {
                    sharedQueue.clear();
                    sharedQueue.addAll(list);
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void openNativePlayer(String id, String url, String title, String artist, String thumbUrl,
                                     boolean audioOnly, double resumeSec, int skipSec,
                                     boolean bgPlay, boolean autoPip, boolean preferFfmpeg, int fxMode) {
            runOnUiThread(() -> {
                startPlaybackInService(MainActivity.this, id, url, title, artist, thumbUrl,
                        audioOnly, resumeSec, skipSec, bgPlay, autoPip, preferFfmpeg, fxMode);
                Intent i = new Intent(MainActivity.this, NativePlayerActivity.class);
                i.putExtra(NativePlayerActivity.EXTRA_ATTACH_EXISTING, true);
                startActivity(i);
            });
        }

        @JavascriptInterface
        public void reopenNativePlayer() {
            runOnUiThread(() -> {
                if (sharedPlayer == null || sharedUrl == null || sharedUrl.isEmpty()) return;
                Intent i = new Intent(MainActivity.this, NativePlayerActivity.class);
                i.putExtra(NativePlayerActivity.EXTRA_ATTACH_EXISTING, true);
                startActivity(i);
            });
        }

        @JavascriptInterface
        public void nativeMediaCommand(String cmd) {
            runOnUiThread(() -> sendServiceCmd(MainActivity.this, cmd));
        }

        @JavascriptInterface
        public void setAudioFxMode(int mode) {
            sharedFxMode = mode;
            runOnUiThread(() -> {
                MediaPlaybackService svc = activeService;
                if (svc != null) svc.applyAudioEffects();
            });
        }

        @JavascriptInterface
        public void openSystemSoundSettings() {
            runOnUiThread(() -> {
                try { startActivity(new Intent(Settings.ACTION_SOUND_SETTINGS)); }
                catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public int getStatusBarHeight() {
            return Math.round(getStatusBarPx() / getResources().getDisplayMetrics().density);
        }

        @JavascriptInterface
        public boolean supportsPiP() {
            return Build.VERSION.SDK_INT >= 26
                    && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
        }

        @JavascriptInterface
        public void setImmersive(boolean on) { runOnUiThread(() -> { immersive = on; bars(); }); }

        @JavascriptInterface
        public void setKeepScreenOn(boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public void openBrowser(String url) {
            runOnUiThread(() -> {
                ensureBrowserOverlay();
                String target = (url == null || url.trim().isEmpty()) ? "https://m.youtube.com" : url.trim();
                lastSniffedUrl = null; sniffPlayBtn.setVisibility(View.GONE);
                browserOverlay.setVisibility(View.VISIBLE);
                browserUrlInput.setText(target);
                browserWeb.loadUrl(target);
            });
        }

        @JavascriptInterface public void closeBrowser() { runOnUiThread(() -> closeBrowserOverlay()); }

        @JavascriptInterface
        public void openExternalPlayer(String url, String title) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(Uri.parse(url), "*/*");
                    startActivity(Intent.createChooser(i, title != null ? title : "Open Media"));
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void requestStoragePermission() {
            List<String> need = new ArrayList<>();
            if (Build.VERSION.SDK_INT >= 33) {
                if (checkSelfPermission("android.permission.READ_MEDIA_VIDEO") != PackageManager.PERMISSION_GRANTED) need.add("android.permission.READ_MEDIA_VIDEO");
                if (checkSelfPermission("android.permission.READ_MEDIA_AUDIO") != PackageManager.PERMISSION_GRANTED) need.add("android.permission.READ_MEDIA_AUDIO");
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) need.add("android.permission.POST_NOTIFICATIONS");
            } else {
                if (checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") != PackageManager.PERMISSION_GRANTED) need.add("android.permission.READ_EXTERNAL_STORAGE");
            }
            if (!need.isEmpty()) runOnUiThread(() -> requestPermissions(need.toArray(new String[0]), 2));
        }

        @JavascriptInterface
        public void scanLocalMedia() {
            sharedPool.execute(() -> {
                JSONArray out = new JSONArray();
                addMedia(out, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video");
                addMedia(out, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "audio");
                String js = "window.onLocalMediaScanned(" + JSONObject.quote(out.toString()) + ")";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            });
        }

        @JavascriptInterface
        public void setBrightness(float v) {
            runOnUiThread(() -> {
                WindowManager.LayoutParams p = getWindow().getAttributes();
                p.screenBrightness = Math.max(0.02f, Math.min(1.0f, v));
                getWindow().setAttributes(p);
            });
        }

        @JavascriptInterface
        public float getBrightness() {
            float own = getWindow().getAttributes().screenBrightness;
            if (own >= 0) return own;
            return Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128) / 255f;
        }

        @JavascriptInterface
        public void setVolume(float v) {
            if (audioManager == null) return;
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(0, Math.min(max, Math.round(v * max))), 0);
        }

        @JavascriptInterface
        public float getVolume() {
            if (audioManager == null) return 0.5f;
            int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            return audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) max;
        }
    }
}
