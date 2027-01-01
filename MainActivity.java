package com.tubemx.pro;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Rational;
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
import android.widget.Toast;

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
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// TubeMX Pro v13.1 Native Shell:
// - True Background Play (BackgroundWebView + Foreground MediaPlaybackService + WakeLock)
// - Native Android Picture-in-Picture (PiP) with Dynamic Aspect Ratio & RemoteActions
// - Samsung One UI / Android 13-16 Lock-Screen & Now-Bar MediaSession Controls (Zero Flicker)
// - Bluetooth/Earbuds Controls + Auto-Pause on Disconnect/Calls (AudioFocus)
// - High-Bitrate Local HTTP Range Server (256KB buffer) + Video & Audio Album Art Thumbnails
// - Hardware Brightness/Volume Sync + Built-in Web Browser with Stream Sniffer
public class MainActivity extends Activity {
    public static final String ACTION_MEDIA_CMD = "com.tubemx.pro.MEDIA_CMD";
    public static final String EXTRA_CMD = "cmd";

    private static volatile MainActivity activeInstance;
    private static volatile MediaPlaybackService activeService;

    private FrameLayout rootLayout;
    private BackgroundWebView web;
    private View customFullView;
    private WebChromeClient.CustomViewCallback customFullCb;
    private boolean immersive, videoFull;
    private ValueCallback<Uri[]> picker;

    // Playback, Background Play & PiP State
    private volatile boolean isMediaPlaying = false;
    private volatile boolean isAudioOnly = false;
    private volatile boolean bgPlayEnabled = true;
    private volatile boolean autoPipEnabled = true;
    private volatile boolean inPipMode = false;
    private volatile boolean exitedPipRecently = false;
    private volatile boolean isInForeground = true;
    private volatile int mediaWidth = 16;
    private volatile int mediaHeight = 9;
    private volatile String curTitle = "TubeMX Pro";
    private volatile String curSub = "Playing media";
    private volatile String curThumbUrl = "";
    private volatile long curDurationMs = 0;
    private volatile long curPositionMs = 0;
    private volatile Bitmap curArtwork = null;
    private volatile String curArtworkUrl = "";

    // AudioFocus & Earbuds Disconnect Handling
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean hasAudioFocus = false;
    private boolean mediaReceiversRegistered = false;

    // Built-in Browser Overlay + Stream Sniffer
    private FrameLayout browserOverlay;
    private WebView browserWeb;
    private EditText browserUrlInput;
    private Button sniffPlayBtn;
    private String lastSniffedUrl = null;
    private String lastSniffedTitle = null;

    // High-Bitrate Local HTTP Range Server
    private final String key = UUID.randomUUID().toString();
    private int port;
    private final ExecutorService serverPool = Executors.newCachedThreadPool();

    // Custom WebView that keeps HTML5 audio/video alive when screen locks or app is backgrounded
    class BackgroundWebView extends WebView {
        public BackgroundWebView(Context ctx) {
            super(ctx);
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            if (visibility != View.VISIBLE && bgPlayEnabled && isMediaPlaying) {
                super.onWindowVisibilityChanged(View.VISIBLE);
                return;
            }
            super.onWindowVisibilityChanged(visibility);
        }
    }

    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> {
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            dispatchJsMediaCmd("pause");
        }
    };

    private final BroadcastReceiver mediaCmdReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(act)) {
                if (isMediaPlaying) dispatchJsMediaCmd("pause");
                return;
            }
            if (ACTION_MEDIA_CMD.equals(act)) {
                String cmd = intent.getStringExtra(EXTRA_CMD);
                if (cmd != null) dispatchJsMediaCmd(cmd);
            }
        }
    };

    private void requestFocusIfNeeded() {
        if (audioManager == null || hasAudioFocus) return;
        try {
            int res;
            if (Build.VERSION.SDK_INT >= 26) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build();
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(focusListener)
                        .build();
                res = audioManager.requestAudioFocus(focusRequest);
            } else {
                res = audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
            hasAudioFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        } catch (Exception ignored) {}
    }

    private void abandonFocus() {
        if (audioManager == null || !hasAudioFocus) return;
        try {
            if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } else {
                audioManager.abandonAudioFocus(focusListener);
            }
        } catch (Exception ignored) {}
        hasAudioFocus = false;
    }

    public void dispatchJsMediaCmd(String cmd) {
        runOnUiThread(() -> {
            if (web == null) return;
            if ("stop".equals(cmd)) {
                isMediaPlaying = false;
                stopBgService();
                abandonFocus();
            }
            web.evaluateJavascript("window.onNativeMediaCommand && window.onNativeMediaCommand(" + JSONObject.quote(cmd) + ")", null);
        });
    }

    public void dispatchJsSeek(long posMs) {
        runOnUiThread(() -> {
            if (web == null) return;
            web.evaluateJavascript("window.onNativeMediaSeek && window.onNativeMediaSeek(" + (posMs / 1000.0) + ")", null);
        });
    }

    private void startOrUpdateBgService() {
        if (!bgPlayEnabled && !inPipMode) {
            stopBgService();
            return;
        }
        // If service is already running, update MediaSession & notification in-place (zero flicker)
        MediaPlaybackService svcRef = activeService;
        if (svcRef != null) {
            svcRef.refreshFromActivity(this);
            return;
        }
        // Only start a new Foreground Service while app is visible/foreground (Android 12+ rule)
        if (!isInForeground && !inPipMode) return;
        try {
            Intent svc = new Intent(this, MediaPlaybackService.class);
            svc.putExtra("title", curTitle);
            svc.putExtra("sub", curSub);
            svc.putExtra("playing", isMediaPlaying);
            svc.putExtra("duration", curDurationMs);
            svc.putExtra("position", curPositionMs);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
            else startService(svc);
        } catch (Exception ignored) {}
    }

    private void stopBgService() {
        try {
            stopService(new Intent(this, MediaPlaybackService.class));
        } catch (Exception ignored) {}
    }

    private void loadArtworkAsync(String urlStr) {
        if (urlStr == null || urlStr.isEmpty() || urlStr.equals(curArtworkUrl)) return;
        curArtworkUrl = urlStr;
        serverPool.execute(() -> {
            Bitmap bmp = null;
            try {
                if (urlStr.startsWith("http://") || urlStr.startsWith("https://")) {
                    HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                    conn.setConnectTimeout(2500);
                    conn.setReadTimeout(2500);
                    try (InputStream is = conn.getInputStream()) {
                        bmp = BitmapFactory.decodeStream(is);
                    }
                    conn.disconnect();
                }
            } catch (Exception ignored) {}
            curArtwork = bmp;
            if (isMediaPlaying || bgPlayEnabled) {
                runOnUiThread(this::startOrUpdateBgService);
            }
        });
    }

    private PictureInPictureParams buildPipParams() {
        if (Build.VERSION.SDK_INT < 26) return null;
        int w = mediaWidth > 0 ? mediaWidth : 16;
        int h = mediaHeight > 0 ? mediaHeight : 9;
        float ratio = (float) w / (float) h;
        if (ratio < 0.42f) { w = 42; h = 100; }
        else if (ratio > 2.38f) { w = 238; h = 100; }

        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(w, h));

        List<RemoteAction> actions = new ArrayList<>();
        actions.add(makePipAction(android.R.drawable.ic_media_previous, "Previous", "prev", 101));
        actions.add(makePipAction(
                isMediaPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                isMediaPlaying ? "Pause" : "Play", "toggle", 102));
        actions.add(makePipAction(android.R.drawable.ic_media_next, "Next", "next", 103));
        b.setActions(actions);

        if (Build.VERSION.SDK_INT >= 31) {
            boolean canAuto = isMediaPlaying && !isAudioOnly && autoPipEnabled
                    && (browserOverlay == null || browserOverlay.getVisibility() != View.VISIBLE);
            b.setAutoEnterEnabled(canAuto);
            b.setSeamlessResizeEnabled(true);
        }
        return b.build();
    }

    private RemoteAction makePipAction(int iconRes, String label, String cmd, int reqCode) {
        Intent i = new Intent(ACTION_MEDIA_CMD);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_CMD, cmd);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getBroadcast(this, reqCode, i, flags);
        return new RemoteAction(Icon.createWithResource(this, iconRes), label, label, pi);
    }

    private void updatePipParamsSafe() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                PictureInPictureParams params = buildPipParams();
                if (params != null) setPictureInPictureParams(params);
            }
        } catch (Exception ignored) {}
    }

    private boolean enterPipNow(boolean userTriggered) {
        if (Build.VERSION.SDK_INT < 26) {
            if (userTriggered) Toast.makeText(this, "PiP requires Android 8.0+", Toast.LENGTH_SHORT).show();
            return false;
        }
        try {
            if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                if (userTriggered) Toast.makeText(this, "PiP not supported on this device", Toast.LENGTH_SHORT).show();
                return false;
            }
            PictureInPictureParams params = buildPipParams();
            if (params == null) return false;
            boolean ok = enterPictureInPictureMode(params);
            if (!ok && userTriggered) {
                Toast.makeText(this, "Allow Picture-in-Picture in App Settings", Toast.LENGTH_SHORT).show();
            }
            return ok;
        } catch (Exception e) {
            if (userTriggered) {
                Toast.makeText(this, "PiP unavailable: check App Info > Picture-in-picture", Toast.LENGTH_SHORT).show();
            }
            return false;
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (isMediaPlaying && !isAudioOnly && autoPipEnabled
                && (browserOverlay == null || browserOverlay.getVisibility() != View.VISIBLE)) {
            if (Build.VERSION.SDK_INT >= 26 && Build.VERSION.SDK_INT < 31) {
                enterPipNow(false);
            }
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPip, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPip, newConfig);
        inPipMode = isInPip;
        if (!isInPip) exitedPipRecently = true;
        if (web != null) {
            web.evaluateJavascript("window.onPipModeChanged && window.onPipModeChanged(" + isInPip + ")", null);
        }
        bars();
        if (isInPip) startOrUpdateBgService();
    }

    @Override
    protected void onResume() {
        super.onResume();
        isInForeground = true;
        exitedPipRecently = false;
        if (web != null) {
            web.onResume();
            web.resumeTimers();
        }
        bars();
    }

    @Override
    protected void onPause() {
        super.onPause();
        isInForeground = false;
        if (!inPipMode && !(bgPlayEnabled && isMediaPlaying)) {
            if (web != null) web.onPause();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (exitedPipRecently && !inPipMode) {
            exitedPipRecently = false;
            if (!isAudioOnly) {
                dispatchJsMediaCmd("pause");
                stopBgService();
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (mediaReceiversRegistered) {
            try { unregisterReceiver(mediaCmdReceiver); } catch (Exception ignored) {}
            mediaReceiversRegistered = false;
        }
        abandonFocus();
        stopBgService();
        if (activeInstance == this) activeInstance = null;
        super.onDestroy();
    }

    // =========================================================================
    // HIGH-BITRATE LOCAL HTTP RANGE SERVER (256KB BUFFER + VIDEO/AUDIO THUMBS)
    // =========================================================================
    private void startServer() {
        try {
            ServerSocket server = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
            port = server.getLocalPort();
            serverPool.execute(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        Socket s = server.accept();
                        serverPool.execute(() -> serve(s));
                    } catch (IOException e) {
                        return;
                    }
                }
            });
        } catch (IOException e) {
            port = 0;
        }
    }

    private String resolveMime(Uri file, String fallbackKind) {
        String mime = null;
        try { mime = getContentResolver().getType(file); } catch (Exception ignored) {}
        if (mime != null && !mime.equals("application/octet-stream")) return mime;
        try (Cursor c = getContentResolver().query(file, new String[]{"_display_name"}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null) {
                    String low = name.toLowerCase(Locale.ROOT);
                    if (low.endsWith(".flac")) return "audio/flac";
                    if (low.endsWith(".m4a") || low.endsWith(".alac")) return "audio/mp4";
                    if (low.endsWith(".opus") || low.endsWith(".ogg")) return "audio/ogg";
                    if (low.endsWith(".wav")) return "audio/wav";
                    if (low.endsWith(".mp3")) return "audio/mpeg";
                    if (low.endsWith(".aac")) return "audio/aac";
                    if (low.endsWith(".webm")) return "video/webm";
                    if (low.endsWith(".mkv")) return "video/x-matroska";
                    if (low.endsWith(".mp4") || low.endsWith(".m4v") || low.endsWith(".mov")) return "video/mp4";
                }
            }
        } catch (Exception ignored) {}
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

            // Serve Video & Audio Album-Art Thumbnails: /<key>/thumb/(video|audio)/<id>
            if (path.matches("/" + key + "/thumb/(video|audio)/[0-9]+")) {
                String kind = path.contains("/thumb/audio/") ? "audio" : "video";
                String idStr = path.substring(path.lastIndexOf('/') + 1);
                Uri file = Uri.parse("content://media/external/" + kind + "/media/" + idStr);
                byte[] jpg = loadThumbJpeg(file);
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
                    if (p[0].isEmpty()) {
                        from = Math.max(0, size - Long.parseLong(p[1]));
                    } else {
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

    private byte[] loadThumbJpeg(Uri file) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                Bitmap bmp = getContentResolver().loadThumbnail(file, new Size(360, 202), null);
                if (bmp != null) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.JPEG, 78, baos);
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

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void bars() {
        int flags = (immersive || videoFull || inPipMode)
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
        activeInstance = this;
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

        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_MEDIA_CMD);
        filter.addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(mediaCmdReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(mediaCmdReceiver, filter);
        }
        mediaReceiversRegistered = true;

        startServer();
        bars();

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);

        web = new BackgroundWebView(this);
        web.setBackgroundColor(Color.BLACK);
        configureWebSettings(web);
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                if (customFullView != null) exitCustomFullscreen();
                customFullView = view;
                customFullCb = cb;
                rootLayout.addView(view, new FrameLayout.LayoutParams(-1, -1));
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                videoFull = true;
                bars();
            }

            @Override
            public void onHideCustomView() {
                exitCustomFullscreen();
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (picker != null) picker.onReceiveValue(null);
                picker = cb;
                Intent i = p.createIntent();
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(i, 1);
                return true;
            }
        });

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!"tubemx.app".equals(u.getHost())) return null;
                try {
                    return new WebResourceResponse("text/html", "utf-8", getAssets().open("public/index.html"));
                } catch (Exception e) {
                    return null;
                }
            }
        });

        rootLayout.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(rootLayout);
        web.loadUrl("https://tubemx.app/index.html");
    }

    // =========================================================================
    // BUILT-IN SMART WEB BROWSER + AUTOMATIC VIDEO/AUDIO STREAM SNIFFER
    // =========================================================================
    private boolean isDirectMediaUrl(String url) {
        if (url == null) return false;
        String low = url.toLowerCase(Locale.ROOT);
        if (low.startsWith("http://127.0.0.1:")) return false;
        String clean = low.split("\\?")[0];
        return clean.endsWith(".mp4") || clean.endsWith(".m3u8") || clean.endsWith(".webm")
                || clean.endsWith(".mkv") || clean.endsWith(".mp3") || clean.endsWith(".flac")
                || clean.endsWith(".opus") || clean.endsWith(".wav") || clean.endsWith(".m4a")
                || clean.endsWith(".ogg") || clean.endsWith(".aac");
    }

    private boolean isYouTubePage(String url) {
        if (url == null) return false;
        return url.contains("youtube.com/watch") || url.contains("youtube.com/shorts/") || url.contains("youtu.be/");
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

        Button backBtn = makeBarBtn("←");
        Button fwdBtn = makeBarBtn("→");
        Button reloadBtn = makeBarBtn("↻");
        Button closeBtn = makeBarBtn("✕");

        browserUrlInput = new EditText(this);
        browserUrlInput.setSingleLine(true);
        browserUrlInput.setTextColor(Color.WHITE);
        browserUrlInput.setHintTextColor(0xFF9CA3AF);
        browserUrlInput.setHint("Search or enter website URL...");
        browserUrlInput.setTextSize(13.5f);
        browserUrlInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(0xFF1E1E26);
        inputBg.setCornerRadius(dp(20));
        browserUrlInput.setBackground(inputBg);
        browserUrlInput.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        urlLp.setMargins(dp(4), 0, dp(4), 0);

        topBar.addView(backBtn);
        topBar.addView(fwdBtn);
        topBar.addView(browserUrlInput, urlLp);
        topBar.addView(reloadBtn);
        topBar.addView(closeBtn);

        browserWeb = new WebView(this);
        browserWeb.setBackgroundColor(Color.BLACK);
        configureWebSettings(browserWeb);

        browserWeb.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (browserUrlInput != null && url != null) browserUrlInput.setText(url);
                if (isYouTubePage(url)) {
                    lastSniffedUrl = url;
                    lastSniffedTitle = view.getTitle();
                    showSniffButton("▶ Play in TubeMX Player");
                }
            }

            @Override
            public void onLoadResource(WebView view, String url) {
                super.onLoadResource(view, url);
                if (isDirectMediaUrl(url)) {
                    lastSniffedUrl = url;
                    lastSniffedTitle = view.getTitle();
                    runOnUiThread(() -> showSniffButton("▶ Stream Detected • Play in TubeMX"));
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
                customFullView = view;
                customFullCb = cb;
                rootLayout.addView(view, new FrameLayout.LayoutParams(-1, -1));
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                videoFull = true;
                bars();
            }

            @Override
            public void onHideCustomView() {
                exitCustomFullscreen();
            }
        });

        container.addView(topBar, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        container.addView(browserWeb, new LinearLayout.LayoutParams(-1, 0, 1f));
        browserOverlay.addView(container, new FrameLayout.LayoutParams(-1, -1));

        sniffPlayBtn = new Button(this);
        sniffPlayBtn.setTextColor(Color.WHITE);
        sniffPlayBtn.setTextSize(13.5f);
        sniffPlayBtn.setAllCaps(false);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(0xFFE6002E);
        btnBg.setCornerRadius(dp(26));
        btnBg.setStroke(dp(1), 0x55FFFFFF);
        sniffPlayBtn.setBackground(btnBg);
        sniffPlayBtn.setPadding(dp(20), dp(12), dp(20), dp(12));
        sniffPlayBtn.setVisibility(View.GONE);

        FrameLayout.LayoutParams sniffLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sniffLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        sniffLp.bottomMargin = dp(24);
        browserOverlay.addView(sniffPlayBtn, sniffLp);

        backBtn.setOnClickListener(v -> { if (browserWeb.canGoBack()) browserWeb.goBack(); });
        fwdBtn.setOnClickListener(v -> { if (browserWeb.canGoForward()) browserWeb.goForward(); });
        reloadBtn.setOnClickListener(v -> browserWeb.reload());
        closeBtn.setOnClickListener(v -> closeBrowserOverlay());
        browserUrlInput.setOnEditorActionListener((tv, actionId, ev) -> {
            String raw = browserUrlInput.getText().toString().trim();
            if (!raw.isEmpty()) {
                String target = (raw.startsWith("http://") || raw.startsWith("https://"))
                        ? raw
                        : (raw.contains(".") && !raw.contains(" ") ? "https://" + raw : "https://www.google.com/search?q=" + Uri.encode(raw));
                lastSniffedUrl = null;
                sniffPlayBtn.setVisibility(View.GONE);
                browserWeb.loadUrl(target);
            }
            return true;
        });

        sniffPlayBtn.setOnClickListener(v -> {
            String urlToSend = lastSniffedUrl;
            String titleToSend = lastSniffedTitle != null ? lastSniffedTitle : "Web Stream";
            closeBrowserOverlay();
            if (urlToSend != null) {
                String js = "window.onBrowserMediaPicked && window.onBrowserMediaPicked("
                        + JSONObject.quote(urlToSend) + "," + JSONObject.quote(titleToSend) + ")";
                web.evaluateJavascript(js, null);
            }
        });

        browserOverlay.setVisibility(View.GONE);
        rootLayout.addView(browserOverlay, new FrameLayout.LayoutParams(-1, -1));
    }

    private Button makeBarBtn(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(16f);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setPadding(dp(8), dp(6), dp(8), dp(6));
        b.setMinimumWidth(dp(36));
        b.setMinWidth(dp(36));
        return b;
    }

    private void showSniffButton(String label) {
        if (sniffPlayBtn != null) {
            sniffPlayBtn.setText(label);
            sniffPlayBtn.setVisibility(View.VISIBLE);
        }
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
        if (videoFull && customFullView != null) {
            exitCustomFullscreen();
            return;
        }
        if (browserOverlay != null && browserOverlay.getVisibility() == View.VISIBLE) {
            if (browserWeb.canGoBack()) browserWeb.goBack();
            else closeBrowserOverlay();
            return;
        }
        web.evaluateJavascript("window.handleAndroidBack ? window.handleAndroidBack() : false", res -> {
            if (!"true".equals(res)) {
                runOnUiThread(() -> MainActivity.super.onBackPressed());
            }
        });
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req != 1 || picker == null) return;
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
        String[] cols = {"_id", "_display_name", "duration", "_size", "bucket_display_name"};
        try (Cursor c = getContentResolver().query(base, cols, null, null, "date_added DESC")) {
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                if (name == null) continue;
                long durSec = c.getLong(2) / 1000L;
                long sz = c.getLong(3);
                String folder = c.getString(4);
                JSONObject obj = new JSONObject()
                        .put("name", name)
                        .put("duration", durSec)
                        .put("size", fmtBytes(sz))
                        .put("folder", folder != null && !folder.isEmpty() ? folder : "Phone Storage")
                        .put("type", kind)
                        .put("url", "http://127.0.0.1:" + port + "/" + key + "/" + kind + "/media/" + id)
                        .put("thumb", "http://127.0.0.1:" + port + "/" + key + "/thumb/" + kind + "/" + id);
                out.put(obj);
            }
        } catch (Exception ignored) {}
    }

    // =========================================================================
    // FOREGROUND MEDIA PLAYBACK SERVICE (LOCK-SCREEN & NOTIFICATION PLAYER)
    // =========================================================================
    public static class MediaPlaybackService extends Service {
        private static final String CH_ID = "tubemx_playback_ch";
        private static final int NOTIF_ID = 4201;

        private MediaSession mediaSession;
        private PowerManager.WakeLock wakeLock;
        private NotificationManager notifManager;
        private String lastNotifKey = "";

        @Override
        public void onCreate() {
            super.onCreate();
            activeService = this;
            notifManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            createChannel();
            mediaSession = new MediaSession(this, "TubeMXProSession");
            mediaSession.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() { forward("play"); }
                @Override public void onPause() { forward("pause"); }
                @Override public void onSkipToNext() { forward("next"); }
                @Override public void onSkipToPrevious() { forward("prev"); }
                @Override public void onStop() { forward("stop"); stopSelf(); }
                @Override public void onSeekTo(long pos) {
                    MainActivity act = activeInstance;
                    if (act != null) act.dispatchJsSeek(pos);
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

        private void forward(String cmd) {
            MainActivity act = activeInstance;
            if (act != null) act.dispatchJsMediaCmd(cmd);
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

        public void refreshFromActivity(MainActivity act) {
            if (act == null) return;
            updateAll(act.curTitle, act.curSub, act.isMediaPlaying, act.curDurationMs, act.curPositionMs, act.curArtwork, false);
        }

        @Override
        public int onStartCommand(Intent intent, int flags, int startId) {
            if (intent != null && ACTION_MEDIA_CMD.equals(intent.getAction())) {
                String cmd = intent.getStringExtra(EXTRA_CMD);
                if ("stop".equals(cmd)) {
                    forward("stop");
                    stopSelf();
                    return START_NOT_STICKY;
                }
                if (cmd != null) forward(cmd);
            }

            MainActivity act = activeInstance;
            String title = intent != null && intent.hasExtra("title") ? intent.getStringExtra("title") : (act != null ? act.curTitle : "TubeMX Pro");
            String sub = intent != null && intent.hasExtra("sub") ? intent.getStringExtra("sub") : (act != null ? act.curSub : "Playing media");
            boolean playing = intent != null && intent.hasExtra("playing") ? intent.getBooleanExtra("playing", false) : (act != null && act.isMediaPlaying);
            long dur = intent != null && intent.hasExtra("duration") ? intent.getLongExtra("duration", 0) : (act != null ? act.curDurationMs : 0);
            long pos = intent != null && intent.hasExtra("position") ? intent.getLongExtra("position", 0) : (act != null ? act.curPositionMs : 0);
            Bitmap art = act != null ? act.curArtwork : null;

            updateAll(title, sub, playing, dur, pos, art, true);
            return START_NOT_STICKY;
        }

        private void updateAll(String title, String sub, boolean playing, long dur, long pos, Bitmap art, boolean mustStartForeground) {
            updateSession(title, sub, playing, dur, pos, art);

            String nKey = title + "|" + sub + "|" + playing + "|" + (art != null ? art.hashCode() : 0);
            if (mustStartForeground || !nKey.equals(lastNotifKey)) {
                lastNotifKey = nKey;
                Notification notif = buildNotification(title, sub, playing, art);
                try {
                    if (mustStartForeground) {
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

        private void updateSession(String title, String sub, boolean playing, long dur, long pos, Bitmap art) {
            if (mediaSession == null) return;
            String safeTitle = title != null ? title : "TubeMX Pro";
            String safeSub = sub != null ? sub : "TubeMX Pro";
            MediaMetadata.Builder mb = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, safeTitle)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, safeTitle)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, safeSub)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, safeSub);
            if (dur > 0) mb.putLong(MediaMetadata.METADATA_KEY_DURATION, dur);
            if (art != null) {
                mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
                mb.putBitmap(MediaMetadata.METADATA_KEY_ART, art);
            }
            mediaSession.setMetadata(mb.build());

            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP;
            PlaybackState ps = new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, pos, playing ? 1f : 0f)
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

        private Notification buildNotification(String title, String sub, boolean playing, Bitmap art) {
            Intent openIntent = new Intent(this, MainActivity.class);
            openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent contentPi = PendingIntent.getActivity(this, 10, openIntent, f);

            Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CH_ID)
                    : new Notification.Builder(this);

            nb.setContentTitle(title != null ? title : "TubeMX Pro")
                    .setContentText(sub != null ? sub : "Background Play")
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

            if (art != null) nb.setLargeIcon(art);
            Notification.MediaStyle style = new Notification.MediaStyle()
                    .setMediaSession(mediaSession.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2);
            nb.setStyle(style);
            return nb.build();
        }

        @Override
        public void onTaskRemoved(Intent rootIntent) {
            stopSelf();
            super.onTaskRemoved(rootIntent);
        }

        @Override
        public void onDestroy() {
            if (activeService == this) activeService = null;
            try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
            if (mediaSession != null) {
                mediaSession.setActive(false);
                mediaSession.release();
                mediaSession = null;
            }
            super.onDestroy();
        }

        @Override
        public IBinder onBind(Intent intent) {
            return null;
        }
    }

    // =========================================================================
    // JAVASCRIPT <-> ANDROID NATIVE BRIDGE
    // =========================================================================
    class Bridge {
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
        public void enterPiP() {
            runOnUiThread(() -> {
                if (isAudioOnly) {
                    startOrUpdateBgService();
                    moveTaskToBack(true);
                } else {
                    enterPipNow(true);
                }
            });
        }

        @JavascriptInterface
        public void updatePlaybackState(String title, String sub, String thumbUrl,
                                        boolean playing, boolean audioOnlyMode,
                                        double durSec, double posSec,
                                        int vidW, int vidH,
                                        boolean bgOn, boolean autoPipOn) {
            curTitle = (title != null && !title.isEmpty()) ? title : "TubeMX Pro";
            curSub = (sub != null && !sub.isEmpty()) ? sub : "TubeMX Pro";
            curThumbUrl = thumbUrl != null ? thumbUrl : "";
            isMediaPlaying = playing;
            isAudioOnly = audioOnlyMode;
            curDurationMs = durSec > 0 ? Math.round(durSec * 1000.0) : 0;
            curPositionMs = posSec >= 0 ? Math.round(posSec * 1000.0) : 0;
            if (vidW > 0 && vidH > 0) { mediaWidth = vidW; mediaHeight = vidH; }
            bgPlayEnabled = bgOn;
            autoPipEnabled = autoPipOn;

            if (!curThumbUrl.isEmpty() && !curThumbUrl.equals(curArtworkUrl)) {
                loadArtworkAsync(curThumbUrl);
            } else if (curThumbUrl.isEmpty()) {
                curArtwork = null;
                curArtworkUrl = "";
            }

            runOnUiThread(() -> {
                if (playing) requestFocusIfNeeded();
                updatePipParamsSafe();
                if (playing || activeService != null) {
                    startOrUpdateBgService();
                }
            });
        }

        @JavascriptInterface
        public void stopBackgroundPlayback() {
            isMediaPlaying = false;
            runOnUiThread(() -> {
                updatePipParamsSafe();
                stopBgService();
                abandonFocus();
            });
        }

        @JavascriptInterface
        public void setImmersive(boolean on) {
            runOnUiThread(() -> {
                immersive = on;
                bars();
            });
        }

        @JavascriptInterface
        public void setKeepScreenOn(boolean on) {
            runOnUiThread(() -> {
                if (on && !isAudioOnly) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public void openBrowser(String url) {
            runOnUiThread(() -> {
                ensureBrowserOverlay();
                String target = (url == null || url.trim().isEmpty()) ? "https://m.youtube.com" : url.trim();
                lastSniffedUrl = null;
                sniffPlayBtn.setVisibility(View.GONE);
                browserOverlay.setVisibility(View.VISIBLE);
                browserUrlInput.setText(target);
                browserWeb.loadUrl(target);
            });
        }

        @JavascriptInterface
        public void closeBrowser() {
            runOnUiThread(() -> closeBrowserOverlay());
        }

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
                if (checkSelfPermission("android.permission.READ_MEDIA_VIDEO") != PackageManager.PERMISSION_GRANTED)
                    need.add("android.permission.READ_MEDIA_VIDEO");
                if (checkSelfPermission("android.permission.READ_MEDIA_AUDIO") != PackageManager.PERMISSION_GRANTED)
                    need.add("android.permission.READ_MEDIA_AUDIO");
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
                    need.add("android.permission.POST_NOTIFICATIONS");
            } else {
                if (checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") != PackageManager.PERMISSION_GRANTED)
                    need.add("android.permission.READ_EXTERNAL_STORAGE");
            }
            if (!need.isEmpty()) {
                runOnUiThread(() -> requestPermissions(need.toArray(new String[0]), 2));
            }
        }

        @JavascriptInterface
        public void scanLocalMedia() {
            serverPool.execute(() -> {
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
