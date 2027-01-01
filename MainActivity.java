package com.tubemx.pro;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// TubeMX Pro v12 Native Shell:
// - High-Bitrate Local HTTP Range Server (256KB buffer + thread pool) for 4K/8K, FLAC, Opus, ALAC/M4A
// - Real MediaStore Video Thumbnails + Real Folder Names + File Size
// - Hardware Brightness & Volume Sync + Edge-to-Edge Dual Ambient Status Bar
// - Built-in Web Browser with Automatic Video/Audio Stream Sniffer
public class MainActivity extends Activity {
    private FrameLayout rootLayout;
    private WebView web;
    private View customFullView;
    private WebChromeClient.CustomViewCallback customFullCb;
    private boolean immersive, videoFull;
    private ValueCallback<Uri[]> picker;

    // Built-in Browser Overlay + Stream Sniffer
    private FrameLayout browserOverlay;
    private WebView browserWeb;
    private EditText browserUrlInput;
    private Button sniffPlayBtn;
    private String lastSniffedUrl = null;
    private String lastSniffedTitle = null;

    // Local HTTP Range Server
    private final String key = UUID.randomUUID().toString();
    private int port;
    private final ExecutorService serverPool = Executors.newCachedThreadPool();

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

            // Serve MediaStore Video Thumbnails: /<key>/thumb/video/<id>
            if (path.matches("/" + key + "/thumb/video/[0-9]+")) {
                String idStr = path.substring(path.lastIndexOf('/') + 1);
                Uri file = Uri.parse("content://media/external/video/media/" + idStr);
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

            // Serve Full-Quality Video / Hi-Res Audio with Byte-Range Seeking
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
                byte[] buf = new byte[262144]; // 256KB buffer for high-bitrate 4K/8K & Hi-Res FLAC
                long left = to - from + 1;
                int n;
                while (left > 0 && (n = data.read(buf, 0, (int) Math.min(buf.length, left))) > 0) {
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
        } catch (Exception ignored) {
            // Player closed connection on seek
        }
    }

    private byte[] loadThumbJpeg(Uri file) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                Bitmap bmp = getContentResolver().loadThumbnail(file, new Size(360, 202), null);
                if (bmp != null) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.JPEG, 76, baos);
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
                        .put("url", "http://127.0.0.1:" + port + "/" + key + "/" + kind + "/media/" + id);
                if ("video".equals(kind)) {
                    obj.put("thumb", "http://127.0.0.1:" + port + "/" + key + "/thumb/video/" + id);
                }
                out.put(obj);
            }
        } catch (Exception ignored) {
            // Permission not granted yet
        }
    }

    class Bridge {
        private final AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);

        @JavascriptInterface
        public int getStatusBarHeight() {
            return Math.round(getStatusBarPx() / getResources().getDisplayMetrics().density);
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
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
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
            String[] need = Build.VERSION.SDK_INT >= 33
                    ? new String[]{"android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_AUDIO"}
                    : new String[]{"android.permission.READ_EXTERNAL_STORAGE"};
            boolean missing = false;
            for (String p : need) {
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing = true;
            }
            if (missing) {
                runOnUiThread(() -> requestPermissions(need, 2));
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
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(0, Math.min(max, Math.round(v * max))), 0);
        }

        @JavascriptInterface
        public float getVolume() {
            int max = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            return audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) max;
        }
    }
}
