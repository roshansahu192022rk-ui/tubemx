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
    private ValueCallback<Uri[]> picker;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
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
                getWindow().getDecorView().setSystemUiVisibility(5894);
            }

            @Override
            public void onHideCustomView() {
                if (full == null) return;
                ((android.view.ViewGroup) full.getParent()).removeView(full);
                full = null;
                setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                getWindow().getDecorView().setSystemUiVisibility(0);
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
                    if (u.getPath().startsWith("/media/")) {
                        Uri c = Uri.parse("content://media/external/" + u.getPath().substring(7));
                        return new WebResourceResponse(getContentResolver().getType(c), null,
                                getContentResolver().openInputStream(c));
                    }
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
                        .put("url", "https://app.tubemx.local/media/" + kind + "/media/" + c.getLong(0)));
            }
        } catch (Exception e) {
            // permission nahi mili to list khali rahegi
        }
    }

    class Bridge {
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
