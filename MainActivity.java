package com.tubemx.pro;

import android.app.Activity;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.WindowManager;
import android.webkit.*;

// Capacitor www/ ko assets/public/ me copy karta hai
public class MainActivity extends Activity {
    private WebView web;
    private boolean immersive, videoFull;

    // phone ki file ko chhote local server se dete hain, taaki aage-peeche (seek) ho sake
    private final String key = java.util.UUID.randomUUID().toString();
    private int port;

    private void startServer() {
        try {
            java.net.ServerSocket server = new java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
            port = server.getLocalPort();
            new Thread(() -> {
                while (true) {
                    try {
                        java.net.Socket s = server.accept();
                        new Thread(() -> serve(s)).start();
                    } catch (java.io.IOException e) {
                        return;
                    }
                }
            }).start();
        } catch (java.io.IOException e) {
            port = 0;
        }
    }

    private void serve(java.net.Socket socket) {
        try (java.net.Socket s = socket) {
            java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(s.getInputStream()));
            String first = in.readLine(), line, range = null;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase(java.util.Locale.ROOT).startsWith("range:")) range = line.substring(6).trim();
            }
            if (first == null) return;
            String path = first.split(" ")[1];
            if (!path.matches("/" + key + "/(video|audio)/media/[0-9]+")) return;
            Uri file = Uri.parse("content://media/external/" + path.substring(key.length() + 2));
            try (android.os.ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(file, "r");
                 java.io.FileInputStream data = new java.io.FileInputStream(fd.getFileDescriptor())) {
                long size = fd.getStatSize(), from = 0, to = size - 1;
                if (range != null && range.startsWith("bytes=")) {
                    String[] p = range.substring(6).split("-", -1);
                    if (p[0].isEmpty()) {
                        from = Math.max(0, size - Long.parseLong(p[1]));
                    } else {
                        from = Long.parseLong(p[0]);
                        if (!p[1].isEmpty()) to = Math.min(to, Long.parseLong(p[1]));
                    }
                }
                String head = (range == null ? "HTTP/1.1 200 OK" : "HTTP/1.1 206 Partial Content")
                        + "\r\nContent-Type: " + getContentResolver().getType(file)
                        + "\r\nContent-Length: " + (to - from + 1)
                        + (range == null ? "" : "\r\nContent-Range: bytes " + from + "-" + to + "/" + size)
                        + "\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n";
                java.io.OutputStream out = s.getOutputStream();
                out.write(head.getBytes("UTF-8"));
                data.getChannel().position(from);
                byte[] buf = new byte[65536];
                long left = to - from + 1;
                int n;
                while (left > 0 && (n = data.read(buf, 0, (int) Math.min(buf.length, left))) > 0) {
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
        } catch (Exception e) {
            // player ne connection band kar diya (seek par aisa hota hai)
        }
    }

    private void bars() {
        getWindow().getDecorView().setSystemUiVisibility(immersive || videoFull ? 5894 : 0);
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) bars();
    }
    private ValueCallback<Uri[]> picker;

    @Override
    protected void onCreate(Bundle state) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar);
        super.onCreate(state);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF000000));
        getWindow().setStatusBarColor(0xFF000000);
        startServer();
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        web.setWebChromeClient(new WebChromeClient() {
            private android.view.View full;

            @Override
            public void onShowCustomView(android.view.View view, CustomViewCallback cb) {
                full = view;
                addContentView(view, new android.view.ViewGroup.LayoutParams(-1, -1));
                setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                videoFull = true;
                bars();
            }

            @Override
            public void onHideCustomView() {
                if (full == null) return;
                ((android.view.ViewGroup) full.getParent()).removeView(full);
                full = null;
                setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                videoFull = false;
                bars();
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
                if (!"app.tubemx.local".equals(u.getHost())) return null;
                try {
                    return new WebResourceResponse("text/html", "utf-8", getAssets().open("public/index.html"));
                } catch (Exception e) {
                    return null;
                }
            }
        });
        web.loadUrl("https://app.tubemx.local/index.html");
        setContentView(web);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req != 1 || picker == null) return;
        Uri[] out = null;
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

    private void addMedia(org.json.JSONArray out, Uri base, String kind) {
        String[] cols = {"_id", "_display_name", "duration"};
        try (android.database.Cursor c = getContentResolver().query(base, cols, null, null, "date_added DESC")) {
            while (c != null && c.moveToNext()) {
                out.put(new org.json.JSONObject()
                        .put("name", c.getString(1))
                        .put("duration", c.getLong(2) / 1000)
                        .put("type", kind)
                        .put("url", "http://127.0.0.1:" + port + "/" + key + "/" + kind + "/media/" + c.getLong(0)));
            }
        } catch (Exception e) {
            // permission nahi mili to list khali rahegi
        }
    }

    class Bridge {
        @JavascriptInterface
        public void setImmersive(boolean on) {
            runOnUiThread(() -> {
                immersive = on;
                bars();
            });
        }

        private final AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);

        @JavascriptInterface
        public void requestStoragePermission() {
            String[] need = android.os.Build.VERSION.SDK_INT >= 33
                    ? new String[]{"android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_AUDIO"}
                    : new String[]{"android.permission.READ_EXTERNAL_STORAGE"};
            if (checkSelfPermission(need[0]) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                runOnUiThread(() -> requestPermissions(need, 2));
            }
        }

        @JavascriptInterface
        public void scanLocalMedia() {
            new Thread(() -> {
                org.json.JSONArray out = new org.json.JSONArray();
                addMedia(out, android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video");
                addMedia(out, android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "audio");
                String js = "window.onLocalMediaScanned(" + org.json.JSONObject.quote(out.toString()) + ")";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            }).start();
        }

        @JavascriptInterface
        public void setBrightness(float v) {
            runOnUiThread(() -> {
                WindowManager.LayoutParams p = getWindow().getAttributes();
                p.screenBrightness = v;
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
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max), 0);
        }

        @JavascriptInterface
        public float getVolume() {
            return audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    / (float) audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        }
    }
}
