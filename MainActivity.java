package com.cineglass.player;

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
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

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
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.upstream.DefaultAllocator;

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
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

// CineGlass Pro v19 — Butter-Smooth 4K60 Media3 + FFmpeg + 8-Profile Audio Format DSP Engine
// - Zero-Lag 4K60 Pipeline: 64MB Capped LoadControl + CLOSEST_SYNC Seeking + Sleep WebView during playback
// - 8 Audio Profiles: Auto Smart-Match, Hi-Res Lossless, Dolby Atmos 3D, Dolby Digital Theater,
//   AAC Studio Enhancer, Opus/MP3 Clarity Upscaler, Dialogue Clarity & Deep Bass Studio
// - Smart Call-Recording Filter so Music Library & Continue Playing Queue stay 100% pure songs
// - Native Shuffle, Repeat, Autoplay & Live LAN/Emby Scanner
public class MainActivity extends Activity {
    public static final String ACTION_MEDIA_CMD = "com.cineglass.player.MEDIA_CMD";
    public static final String EXTRA_CMD = "cmd";
    private static final int REQ_FILE_PICKER = 1;

    // 8 Dedicated Audio Codec & Enhancement Profiles
    public static final int FX_AUTO = 0;           // Auto Smart-Match (Adapts to FLAC/Dolby/AAC/Opus/MP3)
    public static final int FX_LOSSLESS = 1;       // Hi-Res Lossless Direct (FLAC / ALAC / WAV)
    public static final int FX_DOLBY_ATMOS = 2;    // Dolby Atmos • Spatial 3D
    public static final int FX_DOLBY_DIGITAL = 3;  // Dolby Digital • Theater (AC3 / E-AC3 / DTS)
    public static final int FX_AAC_STUDIO = 4;     // AAC Studio Enhancer (AAC / M4A)
    public static final int FX_OPUS_UPSCALE = 5;   // Opus / MP3 Clarity Upscaler (Opus / OGG / MP3)
    public static final int FX_VOCAL_DIALOG = 6;   // Dialogue Clarity
    public static final int FX_BASS_STUDIO = 7;    // Deep Bass Studio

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

    // Shared Service-Owned Engine State
    public static volatile ExoPlayer sharedPlayer;
    public static volatile int audioDelayMs = 0;

    /** + ms: awaaz der se (silence jodo); - ms: awaaz pehle (shuru ke sample chhodo). Seek par lagta hai. */
    static class DelayProcessor extends androidx.media3.common.audio.BaseAudioProcessor {
        private long pending; // frames
        @Override protected AudioFormat onConfigure(AudioFormat in) { return in; }
        @Override protected void onFlush() { pending = (long) audioDelayMs * inputAudioFormat.sampleRate / 1000; }
        @Override public void queueInput(java.nio.ByteBuffer in) {
            int frame = inputAudioFormat.bytesPerFrame;
            if (pending < 0) {
                int skip = (int) Math.min(-pending, in.remaining() / frame);
                in.position(in.position() + skip * frame);
                pending += skip;
            }
            int silence = pending > 0 ? (int) pending * frame : 0;
            pending = Math.min(pending, 0);
            if (silence + in.remaining() == 0) return;
            java.nio.ByteBuffer out = replaceOutputBuffer(silence + in.remaining());
            out.put(new byte[silence]);
            out.put(in);
            out.flip();
        }
    }
    public static final List<QueueTrack> sharedQueue = Collections.synchronizedList(new ArrayList<>());
    public static volatile int sharedQueueIndex = -1;
    public static volatile String sharedId = "";
    public static volatile String sharedUrl = "";
    public static volatile String sharedTitle = "CineGlass Pro";
    public static volatile String sharedArtist = "CineGlass Pro";
    public static volatile String sharedThumb = "";
    public static volatile Bitmap sharedArtwork = null;
    public static volatile String sharedArtworkUrl = "";
    public static volatile boolean sharedAudioOnly = false;
    public static volatile boolean sharedPrivateMode = false;
    public static volatile boolean sharedBgPlay = true;
    public static volatile boolean sharedAutoPip = true;
    public static volatile boolean sharedPreferFfmpeg = false;
    public static volatile boolean sharedShuffle = false;
    public static volatile boolean sharedAutoplay = true;
    public static volatile int sharedRepeatMode = Player.REPEAT_MODE_OFF;
    public static volatile int sharedSkipSec = 10;
    public static volatile int sharedFxMode = FX_AUTO;
    public static volatile int sharedEffectiveFxMode = FX_LOSSLESS;
    public static volatile int sharedVolBoostPct = 100;
    public static volatile float sharedSpeed = 1f;
    public static volatile int sharedVideoW = 16;
    public static volatile int sharedVideoH = 9;
    public static volatile float sharedPixelRatio = 1f;
    public static volatile Uri sharedExtSubUri = null;
    public static volatile String sharedExtSubMime = MimeTypes.APPLICATION_SUBRIP;
    public static volatile String sharedOpenSubApiKey = "";
    public static volatile long sharedSleepEndAt = 0;
    public static volatile boolean sharedSleepAtEnd = false;

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static final ExecutorService sharedPool = Executors.newCachedThreadPool();
    private static final Random rnd = new Random();

    public static void setUiListener(PlayerUiListener listener) { activeUiListener = listener; }
    public static void clearUiListener(PlayerUiListener listener) { if (activeUiListener == listener) activeUiListener = null; }
    public static MediaPlaybackService getService() { return activeService; }

    public static int resolveEffectiveFx(Format af, int requestedMode) {
        if (requestedMode != FX_AUTO) return requestedMode;
        if (af == null || af.sampleMimeType == null) return FX_LOSSLESS;
        String m = af.sampleMimeType.toLowerCase(Locale.ROOT);
        if (m.contains("eac3-joc")) return FX_DOLBY_ATMOS;
        if (m.contains("ac3") || m.contains("eac3") || m.contains("dts") || m.contains("truehd")) return FX_DOLBY_DIGITAL;
        if (m.contains("flac") || m.contains("alac") || m.contains("raw") || m.contains("wav") || m.contains("pcm")) return FX_LOSSLESS;
        if (m.contains("mp4a") || m.contains("aac")) return FX_AAC_STUDIO;
        if (m.contains("opus") || m.contains("vorbis") || m.contains("ogg") || m.contains("mpeg")) return FX_OPUS_UPSCALE;
        return FX_LOSSLESS;
    }

    public static void notifyWebState(boolean forceEvenIfPlayerVisible) {
        // Keep Chromium WebView 100% asleep during 4K60 foreground video playback!
        if (!forceEvenIfPlayerVisible && activeUiListener != null) return;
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
                    .put("title", sharedPrivateMode ? "Private Vault Media" : sharedTitle)
                    .put("artist", sharedPrivateMode ? "Locked Vault" : sharedArtist)
                    .put("thumb", sharedPrivateMode ? "" : sharedThumb)
                    .put("playing", playing)
                    .put("audioOnly", sharedAudioOnly)
                    .put("privateMode", sharedPrivateMode)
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
                                              boolean autoPip, boolean preferFfmpeg, int fxMode,
                                              boolean privateMode, String osApiKey) {
        sharedId = id != null ? id : "";
        sharedUrl = url != null ? url : "";
        sharedTitle = (title != null && !title.isEmpty()) ? title : "CineGlass Pro";
        sharedArtist = (artist != null && !artist.isEmpty()) ? artist : "CineGlass Pro";
        sharedThumb = thumb != null ? thumb : "";
        sharedAudioOnly = audioOnly;
        sharedPrivateMode = privateMode;
        sharedSkipSec = Math.max(5, skipSec);
        sharedBgPlay = bgPlay;
        sharedAutoPip = autoPip;
        sharedPreferFfmpeg = preferFfmpeg;
        sharedFxMode = fxMode;
        sharedOpenSubApiKey = osApiKey != null ? osApiKey : "";
        sharedExtSubUri = null;

        synchronized (sharedQueue) {
            sharedQueueIndex = -1;
            for (int i = 0; i < sharedQueue.size(); i++) {
                if (sharedId.equals(sharedQueue.get(i).id)) { sharedQueueIndex = i; break; }
            }
        }

        long resumeMs = Math.max(0L, Math.round(resumeSec * 1000.0));
        MediaPlaybackService existingSvc = activeService;
        if (existingSvc != null) {
            existingSvc.prepareCurrentMedia(resumeMs);
        }
        Intent svc = new Intent(ctx, MediaPlaybackService.class);
        svc.setAction(existingSvc != null ? "ENSURE_FG" : "PLAY_TRACK");
        svc.putExtra("resumeMs", resumeMs);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc);
            else ctx.startService(svc);
        } catch (Exception e) {
            try { ctx.startService(svc); } catch (Exception ignored) {}
        }
    }

    public static void sendServiceCmd(Context ctx, String cmd) {
        MediaPlaybackService svc = activeService;
        if (svc != null) { svc.handleCommand(cmd); return; }
        if ("stop".equals(cmd)) return;
        try {
            Intent i = new Intent(ctx, MediaPlaybackService.class);
            i.setAction(ACTION_MEDIA_CMD);
            i.putExtra(EXTRA_CMD, cmd);
            ctx.startService(i);
        } catch (Exception ignored) {}
    }

    // =========================================================================
    // MAIN ACTIVITY SHELL (WEBVIEW + LOCAL THUMB SERVER + LAN SCANNER)
    // =========================================================================
    private FrameLayout rootLayout;
    private WebView web;
    private View customFullView;
    private WebChromeClient.CustomViewCallback customFullCb;
    private boolean immersive, videoFull;
    private ValueCallback<Uri[]> picker;
    private AudioManager audioManager;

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

            if (path.matches("/" + key + "/thumb/doc/[A-Za-z0-9_-]+")) {
                byte[] jpg = docThumb(Uri.parse(new String(android.util.Base64.decode(
                        path.substring(path.lastIndexOf('/') + 1), android.util.Base64.URL_SAFE), "UTF-8")));
                OutputStream out = s.getOutputStream();
                out.write(((jpg == null ? "HTTP/1.1 404 Not Found\r\nContent-Length: 0" : "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + jpg.length)
                        + "\r\nCache-Control: max-age=86400\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                if (jpg != null) out.write(jpg);
                out.flush();
                return;
            }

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

    // pen drive / folder ki file ka thumbnail: ek baar banta hai, phir cache se
    private synchronized byte[] docThumb(Uri file) {
        java.io.File cached = new java.io.File(getCacheDir(), "th_" + Integer.toHexString(file.toString().hashCode()) + ".jpg");
        if (cached.exists()) {
            try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(cached))) {
                byte[] b = new byte[(int) cached.length()];
                in.readFully(b);
                return b;
            } catch (Exception ignored) {}
        }
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(this, file);
            byte[] art = r.getEmbeddedPicture();
            Bitmap bmp = art != null ? android.graphics.BitmapFactory.decodeByteArray(art, 0, art.length)
                    : r.getFrameAtTime(10_000_000L);
            if (bmp == null) return null;
            int w = Math.min(480, bmp.getWidth());
            Bitmap small = Bitmap.createScaledBitmap(bmp, w, Math.max(1, bmp.getHeight() * w / bmp.getWidth()), true);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 80, baos);
            try (java.io.FileOutputStream f = new java.io.FileOutputStream(cached)) { f.write(baos.toByteArray()); }
            return baos.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) {}
        }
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

    private String getLocalWifiIpv4() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip != null && (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172."))) return ip;
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void scanLanServersAsync() {
        sharedPool.execute(() -> {
            String myIp = getLocalWifiIpv4();
            JSONArray found = new JSONArray();
            if (myIp == null) {
                runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window.onLanScanResult && window.onLanScanResult('[]','')", null); });
                return;
            }
            String prefix = myIp.substring(0, myIp.lastIndexOf('.') + 1);
            int[] ports = {8096, 8920, 32400, 8080, 8000, 8200};
            String[] names = {"Emby / Jellyfin", "Emby / Jellyfin HTTPS", "Plex Media Server", "HTTP Media Server", "Local Stream Server", "DLNA / MiniDLNA"};

            ExecutorService scanPool = Executors.newFixedThreadPool(48);
            CountDownLatch latch = new CountDownLatch(254);
            List<JSONObject> results = Collections.synchronizedList(new ArrayList<>());

            for (int host = 1; host <= 254; host++) {
                final String ip = prefix + host;
                scanPool.execute(() -> {
                    try {
                        for (int pIdx = 0; pIdx < ports.length; pIdx++) {
                            int pt = ports[pIdx];
                            try (Socket sock = new Socket()) {
                                sock.connect(new InetSocketAddress(ip, pt), 160);
                                String scheme = (pt == 8920) ? "https" : "http";
                                String baseUrl = scheme + "://" + ip + ":" + pt;
                                String svcName = names[pIdx];
                                String serverKind = (pt == 8096 || pt == 8920) ? "emby" : (pt == 32400 ? "plex" : "http");
                                if ("emby".equals(serverKind)) {
                                    String probed = probeEmbyOrJellyfin(baseUrl);
                                    if (probed != null) svcName = probed;
                                }
                                results.add(new JSONObject().put("ip", ip).put("port", pt).put("url", baseUrl).put("name", svcName).put("kind", serverKind));
                            } catch (Exception ignored) {}
                        }
                    } finally { latch.countDown(); }
                });
            }

            try { latch.await(8, TimeUnit.SECONDS); } catch (Exception ignored) {}
            scanPool.shutdownNow();
            for (JSONObject o : results) found.put(o);
            String js = "window.onLanScanResult && window.onLanScanResult(" + JSONObject.quote(found.toString()) + "," + JSONObject.quote(myIp) + ")";
            runOnUiThread(() -> { if (web != null) web.evaluateJavascript(js, null); });
        });
    }

    private String probeEmbyOrJellyfin(String baseUrl) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(baseUrl + "/System/Info/Public").openConnection();
            c.setConnectTimeout(600); c.setReadTimeout(600);
            if (c.getResponseCode() == 200) {
                BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder(); String ln;
                while ((ln = br.readLine()) != null) sb.append(ln);
                br.close();
                JSONObject info = new JSONObject(sb.toString());
                String sName = info.optString("ServerName", "");
                String prod = info.optString("ProductName", "Media Server");
                return !sName.isEmpty() ? (sName + " (" + prod + ")") : prod;
            }
            c.disconnect();
        } catch (Exception ignored) {}
        return null;
    }

    private int getStatusBarPx() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return resId > 0 ? getResources().getDimensionPixelSize(resId) : 0;
    }

    private void bars() {
        int flags = (immersive || videoFull) ? 5894 : (View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    private void exitCustomFullscreen() {
        if (customFullView == null) return;
        rootLayout.removeView(customFullView);
        customFullView = null;
        if (customFullCb != null) { try { customFullCb.onCustomViewHidden(); } catch (Exception ignored) {} customFullCb = null; }
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        videoFull = false; bars();
    }

    @Override public void onWindowFocusChanged(boolean focus) { super.onWindowFocusChanged(focus); if (focus) bars(); }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) { web.onResume(); web.resumeTimers(); }
        bars();
        notifyWebState(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) { web.onPause(); web.pauseTimers(); }
    }

    @Override
    protected void onDestroy() {
        if (activeMain == this) activeMain = null;
        super.onDestroy();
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
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        CookieManager.getInstance().setAcceptCookie(true);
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
                i.setType("*/*"); i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(i, REQ_FILE_PICKER);
                return true;
            }
        });

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!"cineglass.app".equals(u.getHost())) return null;
                try { return new WebResourceResponse("text/html", "utf-8", getAssets().open("public/index.html")); }
                catch (Exception e) { return null; }
            }
        });

        rootLayout.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(rootLayout);
        web.loadUrl("https://cineglass.app/index.html");
        CastHelper.init(this);
        if (state == null) handleShared(getIntent());
    }

    @Override
    public void onBackPressed() {
        if (videoFull && customFullView != null) { exitCustomFullscreen(); return; }
        web.evaluateJavascript("window.handleAndroidBack ? window.handleAndroidBack() : false", res -> {
            if (!"true".equals(res)) runOnUiThread(() -> MainActivity.super.onBackPressed());
        });
    }

    // ===== Gallery/File Manager se "Share" ya "Open with" =====
    private static final int REQ_TREE = 7311;

    private String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) {}
        String last = u.getLastPathSegment();
        return last != null ? last : "Video";
    }

    @SuppressWarnings("deprecation")
    private void handleShared(Intent in) {
        if (in == null || in.getAction() == null || (in.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_VIEW.equals(in.getAction()) && in.getData() != null) {
            uris.add(in.getData());
        } else if (Intent.ACTION_SEND.equals(in.getAction())) {
            Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())) {
            ArrayList<Uri> many = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (many != null) uris.addAll(many);
        }
        if (uris.isEmpty()) return;

        List<QueueTrack> list = new ArrayList<>();
        for (Uri u : uris) {
            QueueTrack t = new QueueTrack();
            String type = getContentResolver().getType(u);
            if (type == null) type = in.getType();
            String name = displayName(u);
            t.id = "share-" + u;
            t.url = u.toString();
            t.title = name;
            t.artist = "";
            t.folder = "Shared";
            t.format = "MEDIA";
            t.thumb = "";
            t.isAudio = type != null && type.startsWith("audio/");
            list.add(t);
        }
        synchronized (sharedQueue) { sharedQueue.clear(); sharedQueue.addAll(list); }
        QueueTrack f = list.get(0);
        startPlaybackInService(this, f.id, f.url, f.title, "", "", f.isAudio, 0, 10,
                true, false, false, sharedFxMode, false, "");
        Intent player = new Intent(this, NativePlayerActivity.class);
        player.putExtra(NativePlayerActivity.EXTRA_ATTACH_EXISTING, true);
        startActivity(player);
        setIntent(new Intent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShared(intent);
    }

    // ===== Pen drive / SD card / koi bhi folder =====
    private void addSavedFolders(JSONArray out) {
        for (android.content.UriPermission p : getContentResolver().getPersistedUriPermissions()) {
            Uri tree = p.getUri();
            if (!p.isReadPermission() || !android.provider.DocumentsContract.isTreeUri(tree)) continue;
            try {
                walk(out, tree, android.provider.DocumentsContract.getTreeDocumentId(tree), "USB / Folder", 0);
            } catch (Exception ignored) {
                // pen drive nikali hui hai
            }
        }
    }

    private void walk(JSONArray out, Uri tree, String docId, String folder, int depth) throws Exception {
        if (depth > 8 || out.length() > 20000) return;
        Uri kids = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        try (Cursor c = getContentResolver().query(kids, new String[]{"document_id", "_display_name", "mime_type", "_size"}, null, null, null)) {
            while (c != null && c.moveToNext()) {
                String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                if (id == null || name == null || name.startsWith(".")) continue;
                if (android.provider.DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    walk(out, tree, id, name, depth + 1);
                    continue;
                }
                String low = name.toLowerCase(Locale.ROOT);
                boolean video = (mime != null && mime.startsWith("video/")) || low.matches(".*\\.(mkv|mp4|webm|avi|mov|ts|m4v|3gp|flv)");
                boolean audio = !video && ((mime != null && mime.startsWith("audio/")) || low.matches(".*\\.(mp3|flac|m4a|aac|wav|opus|ogg)"));
                if (!video && !audio) continue;
                out.put(new JSONObject()
                        .put("name", name)
                        .put("duration", "--:--")
                        .put("size", fmtBytes(c.getLong(3)))
                        .put("sizeBytes", c.getLong(3))
                        .put("folder", folder)
                        .put("type", video ? "video" : "audio")
                        .put("url", android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id).toString())
                        .put("thumb", "http://127.0.0.1:" + port + "/" + key + "/thumb/doc/" + android.util.Base64.encodeToString(
                                android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id).toString().getBytes("UTF-8"),
                                android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING)));
            }
        }
    }

    // ===== Delete / Rename =====
    private static final int REQ_FILE = 7322;
    private Uri pendingUri;
    private String pendingName;

    private void changeFile(String url, String newName) {
        pendingUri = Uri.parse(url);
        pendingName = newName;
        try {
            if ("media".equals(pendingUri.getAuthority()) && Build.VERSION.SDK_INT >= 30) {
                List<Uri> one = java.util.Collections.singletonList(pendingUri);
                android.app.PendingIntent ask = newName == null
                        ? android.provider.MediaStore.createDeleteRequest(getContentResolver(), one)
                        : android.provider.MediaStore.createWriteRequest(getContentResolver(), one);
                startIntentSenderForResult(ask.getIntentSender(), REQ_FILE, null, 0, 0, 0);
                return;
            }
            if (android.provider.DocumentsContract.isDocumentUri(this, pendingUri)) {
                if (newName == null) android.provider.DocumentsContract.deleteDocument(getContentResolver(), pendingUri);
                else android.provider.DocumentsContract.renameDocument(getContentResolver(), pendingUri, newName);
            } else if (newName == null) {
                getContentResolver().delete(pendingUri, null, null);
            } else {
                applyRename();
            }
            fileDone(true);
        } catch (Exception e) {
            fileDone(false);
        }
    }

    private void applyRename() {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put("_display_name", pendingName);
        getContentResolver().update(pendingUri, v, null, null);
    }

    private void fileDone(boolean ok) {
        android.widget.Toast.makeText(this, ok ? "Ho gaya" : "Nahi ho paya. Folder dobara jodein.", android.widget.Toast.LENGTH_SHORT).show();
        if (ok) new Bridge().scanLocalMedia();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_FILE) {
            if (res != RESULT_OK) return;
            try {
                if (pendingName != null) applyRename();
                fileDone(true);
            } catch (Exception e) {
                fileDone(false);
            }
            return;
        }
        if (req == REQ_TREE) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                getContentResolver().takePersistableUriPermission(data.getData(), Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                new Bridge().scanLocalMedia();
            }
            return;
        }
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

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) { new Bridge().scanLocalMedia(); }

    private String fmtBytes(long b) {
        if (b <= 0) return "Local";
        if (b < 1024L * 1024L) return String.format(Locale.US, "%.0f KB", b / 1024.0);
        if (b < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0));
    }

    private boolean isCallRecordingOrVoiceNote(String name, String folder, long durSec) {
        String n = name != null ? name.toLowerCase(Locale.ROOT) : "";
        String f = folder != null ? folder.toLowerCase(Locale.ROOT) : "";
        if (n.startsWith("call ") || n.startsWith("call_") || n.contains("call recording") || n.startsWith("ptt-") || n.startsWith("aud-20")) return true;
        if (f.contains("call") || f.contains("record") || f.contains("voice") || f.contains("whatsapp voice")
                || f.contains("whatsapp audio") || f.contains("ringtone") || f.contains("alarm") || f.contains("notification")) return true;
        return durSec > 0 && durSec < 12;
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
                boolean isRec = false;
                if (isAudio) {
                    String a = c.getString(5);
                    String alb = c.getString(6);
                    if (a != null && !a.isEmpty() && !"<unknown>".equalsIgnoreCase(a)) artist = a;
                    else if (alb != null && !alb.isEmpty() && !"<unknown>".equalsIgnoreCase(alb)) artist = alb;
                    isRec = isCallRecordingOrVoiceNote(name, folder, durSec);
                }
                JSONObject obj = new JSONObject()
                        .put("name", name)
                        .put("duration", durSec)
                        .put("size", fmtBytes(sz))
                        .put("sizeBytes", sz)
                        .put("folder", folder != null && !folder.isEmpty() ? folder : "Phone Storage")
                        .put("artist", artist)
                        .put("isRecording", isRec)
                        .put("type", kind)
                        .put("contentUri", "content://media/external/" + kind + "/media/" + id)
                        .put("url", "http://127.0.0.1:" + port + "/" + key + "/" + kind + "/media/" + id)
                        .put("thumb", "http://127.0.0.1:" + port + "/" + key + "/thumb/" + kind + "/" + id);
                out.put(obj);
            }
        } catch (Exception ignored) {}
    }

    // =========================================================================
    // SERVICE-OWNED MEDIA3 EXOPLAYER + FFMPEG + 8-PROFILE AUDIO DSP SERVICE
    // =========================================================================
    public static class MediaPlaybackService extends Service {
        private static final String CH_ID = "cineglass_playback_ch";
        private static final int NOTIF_ID = 4201;

        private MediaSession mediaSession;
        private PowerManager.WakeLock wakeLock;
        private NotificationManager notifManager;
        private String lastNotifKey = "";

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

            mediaSession = new MediaSession(this, "CineGlassSession");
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
                        notifyWebState(false);
                    }
                }
            });
            mediaSession.setActive(true);

            try {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CineGlass::BgPlayback");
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

            DefaultRenderersFactory rf = new DefaultRenderersFactory(this) {
                        @Override
                        protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(Context c, boolean floatOut, boolean trackParams) {
                            return new androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(c)
                                    .setEnableFloatOutput(floatOut)
                                    .setEnableAudioTrackPlaybackParams(trackParams)
                                    .setAudioProcessors(new androidx.media3.common.audio.AudioProcessor[]{new DelayProcessor()})
                                    .build();
                        }
                    }
                    .setExtensionRendererMode(sharedPreferFfmpeg
                            ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                            : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                    .setEnableDecoderFallback(true);

            // Ultra-Smooth 4K 60fps Local & LAN LoadControl (64MB cap, 64KB allocator, instant 250ms start)
            DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                    .setAllocator(new DefaultAllocator(true, 65536))
                    .setBufferDurationsMs(5000, 20000, 250, 500)
                    .setTargetBufferBytes(64 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build();

            DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setConnectTimeoutMs(8000)
                    .setReadTimeoutMs(8000)
                    .setUserAgent("CineGlassPro/19.0 (Android)");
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

            // Butter-smooth seeking & seamless frame-rate pacing for 4K 60fps
            p.setSeekParameters(SeekParameters.CLOSEST_SYNC);
            p.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS);
            p.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT);
            p.setWakeMode(C.WAKE_MODE_LOCAL);
            p.setRepeatMode(sharedRepeatMode);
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
                        } else if (sharedRepeatMode == Player.REPEAT_MODE_ONE) {
                            p.seekTo(0); p.play();
                        } else if (sharedAutoplay) {
                            playRelativeTrack(1);
                        }
                    }
                    notifyAllListeners();
                }

                @Override public void onIsPlayingChanged(boolean isPlaying) { refreshNotification(false); notifyAllListeners(); }
                @Override public void onAudioSessionIdChanged(int audioSessionId) { bindAudioEffects(audioSessionId); }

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

                @Override public void onCues(CueGroup cueGroup) { PlayerUiListener ui = activeUiListener; if (ui != null) ui.onEngineCues(cueGroup); }
                @Override public void onTracksChanged(Tracks tracks) { applyAudioEffects(); notifyAllListeners(); }
                @Override public void onRenderedFirstFrame() { notifyAllListeners(); }

                @Override
                public void onPlayerError(PlaybackException error) {
                    if (sharedPreferFfmpeg) {
                        android.widget.Toast.makeText(getApplicationContext(), "Ye file nahi chal payi: " + error.getErrorCodeName(),
                                android.widget.Toast.LENGTH_LONG).show();
                    }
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
            if (u == null || u.isEmpty()) { sharedArtwork = null; sharedArtworkUrl = ""; return; }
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
                    mainHandler.post(() -> { refreshNotification(false); notifyAllListeners(); });
                }
            });
        }

        public void playRelativeTrack(int delta) {
            QueueTrack nextTrack = null;
            synchronized (sharedQueue) {
                int sz = sharedQueue.size();
                if (sz == 0) return;
                if (sharedQueueIndex < 0) sharedQueueIndex = 0;
                if (sharedShuffle && sz > 1 && delta > 0) {
                    int cand = sharedQueueIndex;
                    for (int t = 0; t < 6 && cand == sharedQueueIndex; t++) cand = rnd.nextInt(sz);
                    sharedQueueIndex = cand;
                } else {
                    sharedQueueIndex = (sharedQueueIndex + delta + sz) % sz;
                }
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
        // 8-PROFILE FORMAT-AWARE AUDIO DSP ENGINE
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
            Format af = (sharedPlayer != null) ? sharedPlayer.getAudioFormat() : null;
            int eff = resolveEffectiveFx(af, sharedFxMode);
            sharedEffectiveFxMode = eff;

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

            if (virtualizer != null) {
                try {
                    if (eff == FX_DOLBY_ATMOS) { virtualizer.setStrength((short) 860); virtualizer.setEnabled(true); }
                    else if (eff == FX_DOLBY_DIGITAL) { virtualizer.setStrength((short) 660); virtualizer.setEnabled(true); }
                    else if (eff == FX_OPUS_UPSCALE) { virtualizer.setStrength((short) 360); virtualizer.setEnabled(true); }
                    else if (eff == FX_AAC_STUDIO) { virtualizer.setStrength((short) 240); virtualizer.setEnabled(true); }
                    else { virtualizer.setStrength((short) 0); virtualizer.setEnabled(false); }
                } catch (Exception ignored) {}
            }

            if (bassBoost != null) {
                try {
                    if (eff == FX_DOLBY_ATMOS) { bassBoost.setStrength((short) 360); bassBoost.setEnabled(true); }
                    else if (eff == FX_DOLBY_DIGITAL) { bassBoost.setStrength((short) 520); bassBoost.setEnabled(true); }
                    else if (eff == FX_AAC_STUDIO) { bassBoost.setStrength((short) 240); bassBoost.setEnabled(true); }
                    else if (eff == FX_OPUS_UPSCALE) { bassBoost.setStrength((short) 280); bassBoost.setEnabled(true); }
                    else if (eff == FX_BASS_STUDIO) { bassBoost.setStrength((short) 780); bassBoost.setEnabled(true); }
                    else { bassBoost.setStrength((short) 0); bassBoost.setEnabled(false); }
                } catch (Exception ignored) {}
            }

            if (equalizer != null) {
                try {
                    if (eff == FX_LOSSLESS) {
                        equalizer.setEnabled(false);
                    } else {
                        short bands = equalizer.getNumberOfBands();
                        short[] range = equalizer.getBandLevelRange();
                        short minL = range[0], maxL = range[1];
                        for (short b = 0; b < bands; b++) {
                            int freqHz = equalizer.getCenterFreq(b) / 1000;
                            int targetMb = 0;
                            if (eff == FX_DOLBY_ATMOS) {
                                if (freqHz <= 120) targetMb = 300;
                                else if (freqHz <= 400) targetMb = 120;
                                else if (freqHz <= 1500) targetMb = 180;
                                else if (freqHz <= 5000) targetMb = 380;
                                else targetMb = 480;
                            } else if (eff == FX_DOLBY_DIGITAL) {
                                if (freqHz <= 120) targetMb = 450;
                                else if (freqHz <= 500) targetMb = 150;
                                else if (freqHz <= 3500) targetMb = 320;
                                else targetMb = 280;
                            } else if (eff == FX_AAC_STUDIO) {
                                // Restores AAC upper-air sheen & warm tight low-end
                                if (freqHz <= 120) targetMb = 220;
                                else if (freqHz <= 500) targetMb = 80;
                                else if (freqHz <= 2500) targetMb = 150;
                                else if (freqHz <= 6000) targetMb = 280;
                                else targetMb = 420;
                            } else if (eff == FX_OPUS_UPSCALE) {
                                // Restores crisp vocal & treble harmonics for compressed Opus/MP3
                                if (freqHz <= 120) targetMb = 260;
                                else if (freqHz <= 500) targetMb = 60;
                                else if (freqHz <= 2500) targetMb = 260;
                                else if (freqHz <= 6000) targetMb = 420;
                                else targetMb = 520;
                            } else if (eff == FX_VOCAL_DIALOG) {
                                if (freqHz <= 150) targetMb = -250;
                                else if (freqHz <= 600) targetMb = 80;
                                else if (freqHz <= 4000) targetMb = 520;
                                else targetMb = 180;
                            } else if (eff == FX_BASS_STUDIO) {
                                if (freqHz <= 150) targetMb = 640;
                                else if (freqHz <= 450) targetMb = 360;
                                else if (freqHz <= 2000) targetMb = 50;
                                else targetMb = 220;
                            }
                            equalizer.setBandLevel(b, (short) Math.max(minL, Math.min(maxL, targetMb)));
                        }
                        equalizer.setEnabled(true);
                    }
                } catch (Exception ignored) {}
            }
        }

        private void releaseAudioEffects() {
            if (loudnessEnhancer != null) { try { loudnessEnhancer.release(); } catch (Exception ignored) {} loudnessEnhancer = null; }
            if (virtualizer != null) { try { virtualizer.release(); } catch (Exception ignored) {} virtualizer = null; }
            if (bassBoost != null) { try { bassBoost.release(); } catch (Exception ignored) {} bassBoost = null; }
            if (equalizer != null) { try { equalizer.release(); } catch (Exception ignored) {} equalizer = null; }
        }

        public void setSleepTimer(int minutes) {
            mainHandler.removeCallbacks(sleepFire);
            sharedSleepAtEnd = false; sharedSleepEndAt = 0;
            if (minutes == -1) sharedSleepAtEnd = true;
            else if (minutes > 0) {
                sharedSleepEndAt = System.currentTimeMillis() + minutes * 60000L;
                mainHandler.postDelayed(sleepFire, minutes * 60000L);
            }
        }

        public void handleCommand(String cmd) {
            if (cmd == null) return;
            if ("play".equals(cmd)) { if (sharedPlayer != null) sharedPlayer.play(); }
            else if ("pause".equals(cmd)) { if (sharedPlayer != null) sharedPlayer.pause(); }
            else if ("toggle".equals(cmd)) {
                if (sharedPlayer != null) { if (sharedPlayer.isPlaying()) sharedPlayer.pause(); else sharedPlayer.play(); }
            } else if ("next".equals(cmd)) { playRelativeTrack(1); }
            else if ("prev".equals(cmd)) {
                if (sharedPlayer != null && sharedPlayer.getCurrentPosition() > 3500) sharedPlayer.seekTo(0);
                else playRelativeTrack(-1);
            } else if ("stop".equals(cmd)) { stopAndReleaseAll(); }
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
            notifyWebState(false);
        }

        @Override
        public int onStartCommand(Intent intent, int flags, int startId) {
            if (intent != null) {
                String act = intent.getAction();
                if ("PLAY_TRACK".equals(act)) {
                    prepareCurrentMedia(intent.getLongExtra("resumeMs", 0L));
                    return START_STICKY;
                } else if ("ENSURE_FG".equals(act)) {
                    refreshNotification(true);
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

            String nTitle = sharedPrivateMode ? "Private Vault Media" : sharedTitle;
            String nSub = sharedPrivateMode ? "CineGlass Vault" : sharedArtist;
            Bitmap nArt = sharedPrivateMode ? null : sharedArtwork;

            String nKey = nTitle + "|" + nSub + "|" + playing + "|" + sharedEffectiveFxMode + "|" + (nArt != null ? nArt.hashCode() : 0);
            if (mustStartFg || !nKey.equals(lastNotifKey)) {
                lastNotifKey = nKey;
                Notification notif = buildNotification(nTitle, nSub, playing, nArt);
                try {
                    if (mustStartFg) {
                        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                        else startForeground(NOTIF_ID, notif);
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
            String safeTitle = sharedPrivateMode ? "Private Vault Media" : (sharedTitle != null ? sharedTitle : "CineGlass Pro");
            String safeSub = sharedPrivateMode ? "CineGlass Vault" : (sharedArtist != null ? sharedArtist : "CineGlass Pro");
            if (!sharedPrivateMode) {
                if (sharedEffectiveFxMode == FX_DOLBY_ATMOS) safeSub = safeSub + " • Dolby Atmos";
                else if (sharedEffectiveFxMode == FX_DOLBY_DIGITAL) safeSub = safeSub + " • Dolby Digital";
                else if (sharedEffectiveFxMode == FX_AAC_STUDIO) safeSub = safeSub + " • AAC Studio";
                else if (sharedEffectiveFxMode == FX_OPUS_UPSCALE) safeSub = safeSub + " • Opus Clarity";
            }
            MediaMetadata.Builder mb = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, safeTitle)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, safeTitle)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, safeSub)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, safeSub);
            if (dur > 0) mb.putLong(MediaMetadata.METADATA_KEY_DURATION, dur);
            if (!sharedPrivateMode && sharedArtwork != null) {
                mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, sharedArtwork);
                mb.putBitmap(MediaMetadata.METADATA_KEY_ART, sharedArtwork);
            }
            mediaSession.setMetadata(mb.build());

            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP;
            mediaSession.setPlaybackState(new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, pos, playing ? sharedSpeed : 0f)
                    .build());
        }

        private PendingIntent svcAction(String cmd, int req) {
            Intent i = new Intent(this, MediaPlaybackService.class);
            i.setAction(ACTION_MEDIA_CMD);
            i.putExtra(EXTRA_CMD, cmd);
            int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            return PendingIntent.getService(this, req, i, f);
        }

        private Notification buildNotification(String title, String sub, boolean playing, Bitmap art) {
            Intent openIntent = new Intent(this, NativePlayerActivity.class);
            openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            openIntent.putExtra(NativePlayerActivity.EXTRA_ATTACH_EXISTING, true);
            int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent contentPi = PendingIntent.getActivity(this, 10, openIntent, f);

            Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CH_ID) : new Notification.Builder(this);
            nb.setContentTitle(title != null ? title : "CineGlass Pro")
                    .setContentText(sub != null ? sub : "Background Play")
                    .setSmallIcon(playing ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause)
                    .setContentIntent(contentPi)
                    .setCategory(Notification.CATEGORY_TRANSPORT)
                    .setOngoing(playing)
                    .setVisibility(sharedPrivateMode ? Notification.VISIBILITY_PRIVATE : Notification.VISIBILITY_PUBLIC)
                    .setShowWhen(false)
                    .addAction(android.R.drawable.ic_media_previous, "Prev", svcAction("prev", 21))
                    .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                            playing ? "Pause" : "Play", svcAction("toggle", 22))
                    .addAction(android.R.drawable.ic_media_next, "Next", svcAction("next", 23))
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", svcAction("stop", 24));
            if (art != null) nb.setLargeIcon(art);
            nb.setStyle(new Notification.MediaStyle()
                    .setMediaSession(mediaSession.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
            return nb.build();
        }

        @Override public void onTaskRemoved(Intent rootIntent) { if (!sharedBgPlay) stopAndReleaseAll(); super.onTaskRemoved(rootIntent); }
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
        @JavascriptInterface public boolean hasNativeMedia3() { return true; }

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

        @JavascriptInterface public void scanLanNetwork() { scanLanServersAsync(); }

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
                synchronized (sharedQueue) { sharedQueue.clear(); sharedQueue.addAll(list); }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void openNativePlayer(String id, String url, String title, String artist, String thumbUrl,
                                     boolean audioOnly, double resumeSec, int skipSec,
                                     boolean bgPlay, boolean autoPip, boolean preferFfmpeg,
                                     int fxMode, boolean privateMode, String osApiKey) {
            runOnUiThread(() -> {
                startPlaybackInService(MainActivity.this, id, url, title, artist, thumbUrl,
                        audioOnly, resumeSec, skipSec, bgPlay, autoPip, preferFfmpeg, fxMode, privateMode, osApiKey);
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

        @JavascriptInterface public void nativeMediaCommand(String cmd) { runOnUiThread(() -> sendServiceCmd(MainActivity.this, cmd)); }

        @JavascriptInterface
        public void setAudioFxMode(int mode) {
            sharedFxMode = mode;
            runOnUiThread(() -> { MediaPlaybackService svc = activeService; if (svc != null) { svc.applyAudioEffects(); svc.refreshNotification(false); } });
        }

        @JavascriptInterface public void setOpenSubApiKey(String key) { sharedOpenSubApiKey = key != null ? key.trim() : ""; }

        @JavascriptInterface
        public void openSystemSoundSettings() {
            runOnUiThread(() -> { try { startActivity(new Intent(Settings.ACTION_SOUND_SETTINGS)); } catch (Exception ignored) {} });
        }

        @JavascriptInterface public int getStatusBarHeight() { return Math.round(getStatusBarPx() / getResources().getDisplayMetrics().density); }

        @JavascriptInterface
        public boolean supportsPiP() {
            return Build.VERSION.SDK_INT >= 26 && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
        }

        @JavascriptInterface public void setImmersive(boolean on) { runOnUiThread(() -> { immersive = on; bars(); }); }

        @JavascriptInterface
        public void setKeepScreenOn(boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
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
                addSavedFolders(out);
                String js = "window.onLocalMediaScanned(" + JSONObject.quote(out.toString()) + ")";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            });
        }

        @JavascriptInterface
        public void pickFolder() {
            runOnUiThread(() -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_TREE));
        }

        @JavascriptInterface
        public void openCast() {
            runOnUiThread(() -> CastHelper.show(MainActivity.this));
        }

        @JavascriptInterface
        public void changeFile(String url, String newName) {
            runOnUiThread(() -> MainActivity.this.changeFile(url, newName == null || newName.isEmpty() ? null : newName));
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
