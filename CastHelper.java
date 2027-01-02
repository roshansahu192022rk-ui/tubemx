package com.cineglass.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.mediarouter.media.MediaRouteSelector;
import androidx.mediarouter.media.MediaRouter;
import com.google.android.gms.cast.*;
import com.google.android.gms.cast.framework.*;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import java.io.*;
import java.net.*;
import java.util.*;

/** Google Cast: TV dhoondhna, phone ki file Wi-Fi par dena, aur TV ke controls. */
public class CastHelper {

    public static class Options implements OptionsProvider {
        @Override public CastOptions getCastOptions(Context c) {
            return new CastOptions.Builder()
                    .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID).build();
        }
        @Override public List<SessionProvider> getAdditionalSessionProviders(Context c) { return null; }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final String key = UUID.randomUUID().toString();
    private static Context app;
    private static MediaRouter router;
    private static MediaRouteSelector selector;
    private static CastContext cast;
    private static ServerSocket server;
    private static volatile Uri served;
    private static String sent = "";

    public static void init(Context context) {
        if (cast != null) return;
        app = context.getApplicationContext();
        try {
            cast = CastContext.getSharedInstance(app);
            router = MediaRouter.getInstance(app);
            selector = new MediaRouteSelector.Builder().addControlCategory(CastMediaControlIntent
                    .categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)).build();
            router.addCallback(selector, new MediaRouter.Callback() {}, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY);
            main.post(watch);
        } catch (Exception e) {
            cast = null; // Google Play Services nahi hai
        }
    }

    private static CastSession session() {
        CastSession s = cast == null ? null : cast.getSessionManager().getCurrentCastSession();
        return s != null && s.isConnected() ? s : null;
    }

    // phone par jo chal raha hai, TV par bhej do
    private static final Runnable watch = new Runnable() {
        @Override public void run() {
            try {
                CastSession s = session();
                if (s == null) sent = "";
                else send(s);
            } catch (Exception ignored) {}
            main.postDelayed(this, 1500);
        }
    };

    private static void send(CastSession s) {
        ExoPlayer p = MainActivity.sharedPlayer;
        RemoteMediaClient client = s.getRemoteMediaClient();
        if (p == null || client == null) return;
        MediaItem item = p.getCurrentMediaItem();
        if (item == null || item.localConfiguration == null) return;
        if (p.getPlayWhenReady()) p.pause();
        Uri uri = item.localConfiguration.uri;
        if (uri.toString().equals(sent)) return;

        String name = String.valueOf(uri.getLastPathSegment()), title = name, mime = null;
        boolean audio = false;
        synchronized (MainActivity.sharedQueue) {
            for (MainActivity.QueueTrack t : MainActivity.sharedQueue) {
                if (uri.toString().equals(t.url) || uri.equals(Uri.parse(t.url))) { title = t.title; audio = t.isAudio; break; }
            }
        }
        String url = uri.toString();
        if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme())) {
            served = uri.getScheme() == null ? Uri.fromFile(new File(url)) : uri;
            mime = app.getContentResolver().getType(served);
            url = serve();
            if (url == null) { toast("Wi-Fi se judiye"); return; }
        }
        String low = (title + " " + name).toLowerCase(Locale.ROOT);
        if (low.contains(".m3u8")) mime = "application/x-mpegURL";
        else if (low.contains(".mpd")) mime = "application/dash+xml";
        else if (mime == null || mime.contains("matroska")) {
            mime = low.contains(".webm") || low.contains(".mkv") ? "video/webm" : audio ? "audio/mpeg" : "video/mp4";
        }
        MediaMetadata meta = new MediaMetadata(audio ? MediaMetadata.MEDIA_TYPE_MUSIC_TRACK : MediaMetadata.MEDIA_TYPE_MOVIE);
        meta.putString(MediaMetadata.KEY_TITLE, title);
        MediaInfo info = new MediaInfo.Builder(url).setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(mime).setMetadata(meta).build();
        client.load(new MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(true)
                .setCurrentTime(p.getCurrentPosition()).build());
        sent = uri.toString();
        toast("TV par bheja: " + title);
    }

    private static void toast(String m) { Toast.makeText(app, m, Toast.LENGTH_SHORT).show(); }

    public static void show(final Activity a) {
        init(a);
        if (cast == null) { Toast.makeText(a, "Is phone me Google Cast uplabdh nahi hai", Toast.LENGTH_LONG).show(); return; }
        final CastSession s = session();
        final List<String> names = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        if (s != null && s.getRemoteMediaClient() != null) {
            final RemoteMediaClient c = s.getRemoteMediaClient();
            names.add("⏯  Play / Pause"); acts.add(() -> { if (c.isPlaying()) c.pause(); else c.play(); });
            names.add("⏪  10 second peeche"); acts.add(() -> seek(c, -10000));
            names.add("⏩  10 second aage"); acts.add(() -> seek(c, 10000));
            names.add("⏹  TV band karein"); acts.add(() -> {
                long at = c.getApproximateStreamPosition();
                cast.getSessionManager().endCurrentSession(true);
                if (MainActivity.sharedPlayer != null) MainActivity.sharedPlayer.seekTo(at);
            });
        } else {
            for (final MediaRouter.RouteInfo r : router.getRoutes()) {
                if (!r.isDefault() && r.matchesSelector(selector)) {
                    names.add("📺  " + r.getName()); acts.add(() -> router.selectRoute(r));
                }
            }
        }
        AlertDialog.Builder b = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(s != null ? "TV: " + s.getCastDevice().getFriendlyName() : "TV chunein");
        if (names.isEmpty()) b.setMessage("TV dhoondh rahe hain. Phone aur TV ek hi Wi-Fi par rakhein.")
                .setPositiveButton("Dobara dekhein", (d, w) -> main.postDelayed(() -> show(a), 1500));
        else b.setItems(names.toArray(new String[0]), (d, w) -> acts.get(w).run());
        b.setNegativeButton("Bandh", null).show();
    }

    private static void seek(RemoteMediaClient c, long by) {
        c.seek(new MediaSeekOptions.Builder().setPosition(Math.max(0, c.getApproximateStreamPosition() + by)).build());
    }

    // ===== Wi-Fi file server (seek ke liye Range support) =====
    private static String serve() {
        try {
            String ip = null;
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress ad : Collections.list(n.getInetAddresses())) {
                    if (ad instanceof Inet4Address && ad.isSiteLocalAddress() && (ip == null || n.getName().startsWith("wlan"))) ip = ad.getHostAddress();
                }
            }
            if (ip == null) return null;
            if (server == null) {
                server = new ServerSocket(0);
                new Thread(() -> {
                    while (true) {
                        try {
                            final Socket s = server.accept();
                            new Thread(() -> answer(s)).start();
                        } catch (IOException e) { return; }
                    }
                }).start();
            }
            return "http://" + ip + ":" + server.getLocalPort() + "/" + key + "/" + System.currentTimeMillis();
        } catch (IOException e) { return null; }
    }

    private static void answer(Socket socket) {
        try (Socket s = socket) {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
            String first = in.readLine(), line, range = null;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase(Locale.ROOT).startsWith("range:")) range = line.substring(6).trim();
            }
            Uri file = served;
            if (first == null || file == null || !first.contains("/" + key + "/")) return;
            try (android.os.ParcelFileDescriptor fd = app.getContentResolver().openFileDescriptor(file, "r");
                 FileInputStream data = new FileInputStream(fd.getFileDescriptor())) {
                long size = fd.getStatSize(), from = 0, to = size - 1;
                if (range != null && range.startsWith("bytes=")) {
                    String[] p = range.substring(6).split("-", -1);
                    if (p[0].isEmpty()) from = Math.max(0, size - Long.parseLong(p[1]));
                    else {
                        from = Long.parseLong(p[0]);
                        if (!p[1].isEmpty()) to = Math.min(to, Long.parseLong(p[1]));
                    }
                }
                String type = app.getContentResolver().getType(file);
                OutputStream out = s.getOutputStream();
                out.write(((range == null ? "HTTP/1.1 200 OK" : "HTTP/1.1 206 Partial Content")
                        + "\r\nContent-Type: " + (type == null ? "video/mp4" : type)
                        + "\r\nContent-Length: " + (to - from + 1)
                        + (range == null ? "" : "\r\nContent-Range: bytes " + from + "-" + to + "/" + size)
                        + "\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                if (first.startsWith("HEAD")) return;
                data.getChannel().position(from);
                byte[] buf = new byte[262144];
                long left = to - from + 1;
                int n;
                while (left > 0 && (n = data.read(buf, 0, (int) Math.min(buf.length, left))) > 0) {
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
        } catch (Exception ignored) {
            // TV ne connection band kiya
        }
    }
}
