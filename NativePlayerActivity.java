package com.cineglass.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.Rational;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.text.CueGroup;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.SubtitleView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// CineGlass Pro v19 — Butter-Smooth 4K60 Video + Apple Music Continue Playing + 8-Format Audio Studio
// 1. Official Media3 SurfaceView (Standard 0-Copy) + TextureView.setLayerPaint() (9 GPU Color Modes, ZERO black screens!)
// 2. 8 Graphical Audio Codec Profiles (Auto Smart, Lossless FLAC/ALAC, Dolby Atmos 3D, Dolby Digital Theater,
//    AAC Studio, Opus/MP3 Clarity Upscaler, Dialogue Clarity, Deep Bass Studio) + Live Stream Inspector
// 3. Apple Music-Style In-Player "Continue Playing" Queue View (Art Thumbnails, Shuffle/Repeat/Autoplay, Live Output Device)
// 4. Premium Vector Canvas Play/Pause/Prev/Next Controls + Animated Graphical Audio Banner
public class NativePlayerActivity extends Activity implements MainActivity.PlayerUiListener {
    public static final String EXTRA_ATTACH_EXISTING = "attachExisting";

    private static final int REQ_SUBTITLE = 301;
    private static final int REQ_LRC_FILE = 302;
    private static final String ACTION_PIP_CMD = "com.cineglass.player.NATIVE_PIP_CMD";

    private AudioManager audioManager;
    private final ExecutorService thumbPool = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> thumbCache = new LruCache<String, Bitmap>(64) {
        @Override protected int sizeOf(String key, Bitmap value) { return 1; }
    };

    private int fitMode = 0; // 0:Fit, 1:Fill/Crop, 2:Stretch, 3:16:9, 4:4:3
    private final String[] FIT_NAMES = {"Fit to Screen", "Fill / Crop", "Stretch", "16:9", "4:3"};
    private float zoomScale = 1f;
    private int colorModeIdx = 0;
    private final String[] COLOR_NAMES = {
            "Standard (0-Copy 60fps)",
            "Vivid P3 Pro",
            "Cinema HDR",
            "Ultra Clarity 4K",
            "Theater Reference",
            "Warm Natural",
            "Cool Crisp",
            "Night Eye Care",
            "High Contrast",
            "Noir B&W"
    };
    private final String[] COLOR_DESCS = {
            "Direct hardware scanout • Max battery & 4K60 speed",
            "Skin-safe wide-gamut vibrance + micro-contrast",
            "Rich dynamic HDR contrast & deep OLED blacks",
            "Crisp bright-edge contrast & highlight detail lift",
            "Balanced dark-room cinema contrast & natural tones",
            "Soft golden warmth for movies & dramas",
            "Crisp cool daylight tone & bright highlights",
            "Warm blue-light filter for comfortable night viewing",
            "Punchy deep shadows & bold AMOLED pop",
            "Classic high-contrast monochrome cinema look"
    };

    // 8 Graphical Audio Codec & Enhancement Profiles
    private final String[] FX_TITLES = {
            "AUTO SMART AUDIO",
            "HI-RES LOSSLESS",
            "DOLBY ATMOS • SPATIAL 3D",
            "DOLBY DIGITAL • THEATER",
            "AAC STUDIO ENHANCER",
            "OPUS / MP3 CLARITY",
            "DIALOGUE CLARITY",
            "DEEP BASS STUDIO"
    };
    private final String[] FX_FORMATS = {
            "Auto-detects FLAC • Dolby • AAC • Opus • MP3",
            "FLAC • ALAC • WAV • 24-bit PCM (Bit-Perfect)",
            "E-AC3-JOC • Spatial 360° Soundstage + Air",
            "AC3 • E-AC3 • DTS 5.1 • Cinema Surround",
            "AAC-LC • M4A • Restores High-End Air & Warmth",
            "OPUS • OGG • MP3 • Upscaled Clarity & Width",
            "Crystal Vocal Isolation • Clear Speech",
            "Sub-Harmonic Deep Bass Punch"
    };
    private final int[] FX_COLORS = {
            0xFF818CF8, // Auto Indigo
            0xFFFBBF24, // Lossless Gold
            0xFF38BDF8, // Atmos Cyan-Blue
            0xFFFB923C, // Dolby Digital Amber
            0xFFC084FC, // AAC Studio Violet
            0xFF2DD4BF, // Opus Clarity Teal
            0xFF34D399, // Dialogue Mint
            0xFFF43F5E  // Bass Crimson
    };

    private boolean isLocked = false;
    private int unlockTaps = 0;
    private boolean controlsVisible = true;
    private boolean isSeekingVideo = false;
    private boolean isSeekingAudio = false;
    private boolean inPipMode = false;
    private boolean exitedPipRecently = false;
    private int amCenterMode = 0; // 0:Art, 1:Synced Lyrics, 2:Continue Playing Queue
    private int brightPct = 70;
    private int volPct = 100;
    private float subSizeFraction = 0.0533f;
    private boolean receiverRegistered = false;
    private String lastLyricsTrackId = "";
    private String lastBannerTrackId = "";
    private String lastPipKey = "";
    private int lastQueueRenderedIdx = -2;
    private int lastQueueSize = -1;
    private Bitmap lastBgBmp = null;

    // Synced Lyrics Data
    private static class LyricLine {
        final long timeMs;
        final String text;
        LyricLine(long t, String s) { timeMs = t; text = s; }
    }
    private final List<LyricLine> lyricLines = new ArrayList<>();
    private final List<TextView> lyricViews = new ArrayList<>();
    private int activeLyricIdx = -1;

    // Root & Video Mode Views
    private FrameLayout root;
    private FrameLayout videoRoot;
    private FrameLayout surfaceHost;
    private SurfaceView surfaceView;
    private GlVideoView textureView;
    private ExoPlayer boundPlayer = null;
    private boolean boundAudioOnly = false;
    private int boundSurfaceKind = 0; // 0:none, 1:SurfaceView, 2:TextureView
    private SubtitleView subtitleView;
    private ProgressBar loadingSpinner;
    private FrameLayout videoOverlay;
    private TextView vTitleView, vCodecPill, vTimeCur, vTimeDur, vSpeedBtn, vFitBtn, vDecoderBtn, vSpatialBtn, vColorBtn, osdView, unlockBtn;
    private Button vSongBtn, vVideoBtn;
    private VectorIconView vPlayPauseBtn, amPlayPauseBtn;
    private SeekBar vSeekBar;
    private LinearLayout brightHud, volHud;
    private View brightFill, volFill;
    private TextView brightValTxt, volValTxt;

    // Graphical Audio Banner + Glass Bottom Sheet
    private LinearLayout audioBanner;
    private AudioEmblemView bannerEmblem;
    private TextView bannerTitle, bannerSub, bannerTag;
    private FrameLayout glassSheetBackdrop;
    private LinearLayout glassSheetCard, glassSheetBody;
    private TextView glassSheetTitle;

    // Studio Music Portrait Mode Views (3 Center Modes: Art | Lyrics | Continue Playing Queue)
    private LinearLayout amRoot;
    private LinearLayout amArtSection, amLyricsSection, amLyricsContainer;
    private LinearLayout amQueueSection, amQueueListContainer;
    private ScrollView amLyricsScroll, amQueueScroll;
    private ImageView amBigCover, amSmallCover, amQueueCover;
    private TextView amBigTitle, amBigArtist, amSmallTitle, amSmallArtist, amQueueTitle, amQueueArtist;
    private TextView amTimeCur, amTimeRem, amQualityBadge, amLyricsStatus, amOutputTxt;
    private TextView amShufflePill, amRepeatPill, amAutoplayPill;
    private Button amSongBtn, amVideoBtn;
    private VectorIconView amLyricsTabBtn, amSpatialTabBtn, amQueueTabBtn;
    private LinearLayout amModeToggleWrap;
    private SeekBar amSeekBar, amVolBar;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideControlsRun = () -> setControlsVisible(false);
    private final Runnable hideOsdRun = () -> { if (osdView != null) osdView.setVisibility(View.GONE); };
    private final Runnable hideBannerRun = () -> hideAudioBanner();
    private final Runnable hideUnlockRun = () -> { if (unlockBtn != null) unlockBtn.setVisibility(View.GONE); unlockTaps = 0; };
    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            updateProgressAndLyrics();
            int delay = (MainActivity.sharedAudioOnly && amCenterMode == 1) ? 160 : 500;
            handler.postDelayed(this, delay);
        }
    };

    private GestureDetector gestureDetector;
    private ScaleGestureDetector scaleDetector;
    private int swipeMode = 0;
    private float swipeStartY = 0;
    private int swipeStartVal = 0;
    private float speedBeforeHold = 1f;
    private int accumSkip = 0;
    private final Runnable resetAccumSkip = () -> accumSkip = 0;

    private final BroadcastReceiver pipReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            String cmd = intent.getStringExtra(MainActivity.EXTRA_CMD);
            if (cmd != null) MainActivity.sendServiceCmd(NativePlayerActivity.this, cmd);
        }
    };

    // =========================================================================
    // 1. PREMIUM VECTOR CANVAS ICON BUTTON
    // =========================================================================
    static final int IC_PLAY = 1, IC_PAUSE = 2, IC_PREV = 3, IC_NEXT = 4, IC_BACK = 5,
            IC_LOCK = 6, IC_PIP = 7, IC_ROTATE = 8, IC_SETTINGS = 9, IC_LYRICS = 10,
            IC_SPATIAL = 11, IC_QUEUE = 12, IC_VOL_LOW = 13, IC_VOL_HIGH = 14, IC_MINIMIZE = 15;

    static class VectorIconView extends View {
        private int iconType;
        private int iconColor = Color.WHITE;
        private float iconScale = 0.50f;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        public VectorIconView(Context ctx, int type, int color, float scale) {
            super(ctx);
            this.iconType = type; this.iconColor = color; this.iconScale = scale;
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            setClickable(true);
        }

        public void setIconType(int type) { if (this.iconType != type) { this.iconType = type; invalidate(); } }
        public void setIconColor(int color) { if (this.iconColor != color) { this.iconColor = color; invalidate(); } }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                animate().scaleX(0.86f).scaleY(0.86f).setDuration(80).start();
            } else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                animate().scaleX(1f).scaleY(1f).setDuration(140).setInterpolator(new OvershootInterpolator(1.6f)).start();
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float w = getWidth(), h = getHeight(), s = Math.min(w, h) * iconScale;
            float cx = w * 0.5f, cy = h * 0.5f, r = s * 0.5f, sw = Math.max(2.4f, s * 0.115f);
            fillPaint.setColor(iconColor); strokePaint.setColor(iconColor); strokePaint.setStrokeWidth(sw);
            path.reset();

            switch (iconType) {
                case IC_PLAY: {
                    float ox = s * 0.06f;
                    path.moveTo(cx - r * 0.68f + ox, cy - r * 0.84f);
                    path.lineTo(cx + r * 0.88f + ox, cy);
                    path.lineTo(cx - r * 0.68f + ox, cy + r * 0.84f);
                    path.close();
                    fillPaint.setPathEffect(new android.graphics.CornerPathEffect(s * 0.14f));
                    c.drawPath(path, fillPaint);
                    fillPaint.setPathEffect(null);
                    break;
                }
                case IC_PAUSE: {
                    float barW = s * 0.25f, barH = s * 0.82f, gap = s * 0.16f, rad = barW * 0.45f;
                    rect.set(cx - gap * 0.5f - barW, cy - barH * 0.5f, cx - gap * 0.5f, cy + barH * 0.5f);
                    c.drawRoundRect(rect, rad, rad, fillPaint);
                    rect.set(cx + gap * 0.5f, cy - barH * 0.5f, cx + gap * 0.5f + barW, cy + barH * 0.5f);
                    c.drawRoundRect(rect, rad, rad, fillPaint);
                    break;
                }
                case IC_PREV: {
                    float barW = s * 0.15f, barH = s * 0.72f;
                    rect.set(cx - r * 0.78f, cy - barH * 0.5f, cx - r * 0.78f + barW, cy + barH * 0.5f);
                    c.drawRoundRect(rect, barW * 0.5f, barW * 0.5f, fillPaint);
                    path.moveTo(cx + r * 0.75f, cy - r * 0.68f); path.lineTo(cx - r * 0.42f, cy); path.lineTo(cx + r * 0.75f, cy + r * 0.68f); path.close();
                    fillPaint.setPathEffect(new android.graphics.CornerPathEffect(s * 0.10f));
                    c.drawPath(path, fillPaint); fillPaint.setPathEffect(null);
                    break;
                }
                case IC_NEXT: {
                    float barW = s * 0.15f, barH = s * 0.72f;
                    rect.set(cx + r * 0.78f - barW, cy - barH * 0.5f, cx + r * 0.78f, cy + barH * 0.5f);
                    c.drawRoundRect(rect, barW * 0.5f, barW * 0.5f, fillPaint);
                    path.moveTo(cx - r * 0.75f, cy - r * 0.68f); path.lineTo(cx + r * 0.42f, cy); path.lineTo(cx - r * 0.75f, cy + r * 0.68f); path.close();
                    fillPaint.setPathEffect(new android.graphics.CornerPathEffect(s * 0.10f));
                    c.drawPath(path, fillPaint); fillPaint.setPathEffect(null);
                    break;
                }
                case IC_BACK:
                    path.moveTo(cx + r * 0.35f, cy - r * 0.62f); path.lineTo(cx - r * 0.35f, cy); path.lineTo(cx + r * 0.35f, cy + r * 0.62f);
                    c.drawPath(path, strokePaint); break;
                case IC_MINIMIZE:
                    path.moveTo(cx - r * 0.62f, cy - r * 0.22f); path.lineTo(cx, cy + r * 0.36f); path.lineTo(cx + r * 0.62f, cy - r * 0.22f);
                    c.drawPath(path, strokePaint); break;
                case IC_LOCK:
                    rect.set(cx - r * 0.64f, cy - r * 0.12f, cx + r * 0.64f, cy + r * 0.76f);
                    c.drawRoundRect(rect, r * 0.22f, r * 0.22f, strokePaint);
                    rect.set(cx - r * 0.38f, cy - r * 0.72f, cx + r * 0.38f, cy + r * 0.18f);
                    c.drawArc(rect, 180, 180, false, strokePaint);
                    c.drawCircle(cx, cy + r * 0.32f, sw * 0.55f, fillPaint); break;
                case IC_PIP:
                    rect.set(cx - r * 0.84f, cy - r * 0.62f, cx + r * 0.84f, cy + r * 0.62f);
                    c.drawRoundRect(rect, r * 0.20f, r * 0.20f, strokePaint);
                    rect.set(cx + r * 0.04f, cy + r * 0.02f, cx + r * 0.66f, cy + r * 0.44f);
                    c.drawRoundRect(rect, r * 0.12f, r * 0.12f, fillPaint); break;
                case IC_ROTATE:
                    rect.set(cx - r * 0.66f, cy - r * 0.66f, cx + r * 0.66f, cy + r * 0.66f);
                    c.drawArc(rect, -60, 285, false, strokePaint);
                    path.moveTo(cx + r * 0.22f, cy - r * 0.86f); path.lineTo(cx + r * 0.68f, cy - r * 0.54f); path.lineTo(cx + r * 0.18f, cy - r * 0.34f);
                    c.drawPath(path, strokePaint); break;
                case IC_SETTINGS:
                    c.drawCircle(cx, cy, r * 0.34f, strokePaint);
                    for (int i = 0; i < 8; i++) {
                        double ang = Math.toRadians(i * 45);
                        c.drawLine(cx + (float) Math.cos(ang) * r * 0.58f, cy + (float) Math.sin(ang) * r * 0.58f,
                                cx + (float) Math.cos(ang) * r * 0.84f, cy + (float) Math.sin(ang) * r * 0.84f, strokePaint);
                    }
                    break;
                case IC_LYRICS:
                    rect.set(cx - r * 0.78f, cy - r * 0.64f, cx + r * 0.78f, cy + r * 0.46f);
                    c.drawRoundRect(rect, r * 0.26f, r * 0.26f, strokePaint);
                    c.drawLine(cx - r * 0.36f, cy + r * 0.46f, cx - r * 0.56f, cy + r * 0.78f, strokePaint);
                    c.drawCircle(cx - r * 0.22f, cy - r * 0.10f, sw * 0.65f, fillPaint);
                    c.drawCircle(cx + r * 0.22f, cy - r * 0.10f, sw * 0.65f, fillPaint); break;
                case IC_SPATIAL:
                    c.drawCircle(cx, cy, r * 0.20f, fillPaint);
                    rect.set(cx - r * 0.52f, cy - r * 0.52f, cx + r * 0.52f, cy + r * 0.52f);
                    c.drawArc(rect, -50, 100, false, strokePaint); c.drawArc(rect, 130, 100, false, strokePaint);
                    rect.set(cx - r * 0.86f, cy - r * 0.86f, cx + r * 0.86f, cy + r * 0.86f);
                    c.drawArc(rect, -48, 96, false, strokePaint); c.drawArc(rect, 132, 96, false, strokePaint); break;
                case IC_QUEUE:
                    c.drawLine(cx - r * 0.75f, cy - r * 0.46f, cx + r * 0.75f, cy - r * 0.46f, strokePaint);
                    c.drawLine(cx - r * 0.75f, cy, cx + r * 0.75f, cy, strokePaint);
                    c.drawLine(cx - r * 0.75f, cy + r * 0.46f, cx + r * 0.40f, cy + r * 0.46f, strokePaint); break;
                case IC_VOL_LOW:
                case IC_VOL_HIGH:
                    path.moveTo(cx - r * 0.75f, cy - r * 0.28f); path.lineTo(cx - r * 0.35f, cy - r * 0.28f);
                    path.lineTo(cx + r * 0.10f, cy - r * 0.66f); path.lineTo(cx + r * 0.10f, cy + r * 0.66f);
                    path.lineTo(cx - r * 0.35f, cy + r * 0.28f); path.lineTo(cx - r * 0.75f, cy + r * 0.28f); path.close();
                    c.drawPath(path, fillPaint);
                    if (iconType == IC_VOL_HIGH) {
                        rect.set(cx - r * 0.18f, cy - r * 0.44f, cx + r * 0.56f, cy + r * 0.44f);
                        c.drawArc(rect, -48, 96, false, strokePaint);
                        rect.set(cx - r * 0.08f, cy - r * 0.76f, cx + r * 0.88f, cy + r * 0.76f);
                        c.drawArc(rect, -48, 96, false, strokePaint);
                    }
                    break;
            }
        }
    }

    // =========================================================================
    // 2. 8-FORMAT GRAPHICAL AUDIO EMBLEM VIEW (DISTINCT GRAPHIC PER FORMAT!)
    // =========================================================================
    /** GPU renderer: decoder -> OES texture -> colour shader -> screen. Mode change = naya uniform, koi rebuild nahi. */
    static class GlVideoView extends android.opengl.GLSurfaceView implements android.opengl.GLSurfaceView.Renderer {
        interface Ready { void onSurface(android.view.Surface s); }
        private final java.nio.FloatBuffer quad;
        private final float[] st = new float[16];
        private final Ready ready;
        private volatile float[] mat = {1,0,0, 0,1,0, 0,0,1}, off = {0,0,0};
        private volatile float sharp = 0f;
        private android.graphics.SurfaceTexture tex;
        private android.view.Surface surface;
        private int program, texId, aPos, uSt, uMat, uOff, uSharp, uTexel, width = 1, height = 1;

        GlVideoView(android.content.Context c, Ready r) {
            super(c);
            ready = r;
            quad = java.nio.ByteBuffer.allocateDirect(32).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
            quad.put(new float[]{-1,-1, 1,-1, -1,1, 1,1}).position(0);
            setEGLContextClientVersion(2);
            setRenderer(this);
            setRenderMode(RENDERMODE_WHEN_DIRTY);
        }

        /** 4x5 Android ColorMatrix values (offsets 0..255). */
        void setColor(float[] a, float sharpness) {
            mat = new float[]{a[0],a[5],a[10], a[1],a[6],a[11], a[2],a[7],a[12]};
            off = new float[]{a[4] / 255f, a[9] / 255f, a[14] / 255f};
            sharp = sharpness;
            requestRender();
        }

        private static int shader(int type, String src) {
            int s = android.opengl.GLES20.glCreateShader(type);
            android.opengl.GLES20.glShaderSource(s, src);
            android.opengl.GLES20.glCompileShader(s);
            return s;
        }

        @Override
        public void onSurfaceCreated(javax.microedition.khronos.opengles.GL10 gl, javax.microedition.khronos.egl.EGLConfig cfg) {
            program = android.opengl.GLES20.glCreateProgram();
            android.opengl.GLES20.glAttachShader(program, shader(android.opengl.GLES20.GL_VERTEX_SHADER,
                    "attribute vec2 p; uniform mat4 st; varying vec2 v;"
                    + "void main(){ gl_Position=vec4(p,0.0,1.0); v=(st*vec4(p*0.5+0.5,0.0,1.0)).xy; }"));
            android.opengl.GLES20.glAttachShader(program, shader(android.opengl.GLES20.GL_FRAGMENT_SHADER,
                    "#extension GL_OES_EGL_image_external : require\n"
                    + "precision mediump float; varying vec2 v; uniform samplerExternalOES t;"
                    + "uniform mat3 m; uniform vec3 o; uniform float s; uniform vec2 px;"
                    + "void main(){ vec3 c=texture2D(t,v).rgb;"
                    + "if(s>0.0){ vec3 n=texture2D(t,v+vec2(px.x,0.0)).rgb+texture2D(t,v-vec2(px.x,0.0)).rgb"
                    + "+texture2D(t,v+vec2(0.0,px.y)).rgb+texture2D(t,v-vec2(0.0,px.y)).rgb; c+=(c*4.0-n)*s; }"
                    + "gl_FragColor=vec4(clamp(m*c+o,0.0,1.0),1.0); }"));
            android.opengl.GLES20.glLinkProgram(program);
            aPos = android.opengl.GLES20.glGetAttribLocation(program, "p");
            uSt = android.opengl.GLES20.glGetUniformLocation(program, "st");
            uMat = android.opengl.GLES20.glGetUniformLocation(program, "m");
            uOff = android.opengl.GLES20.glGetUniformLocation(program, "o");
            uSharp = android.opengl.GLES20.glGetUniformLocation(program, "s");
            uTexel = android.opengl.GLES20.glGetUniformLocation(program, "px");
            int[] ids = new int[1];
            android.opengl.GLES20.glGenTextures(1, ids, 0);
            texId = ids[0];
            android.opengl.GLES20.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
            android.opengl.GLES20.glTexParameteri(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, android.opengl.GLES20.GL_TEXTURE_MIN_FILTER, android.opengl.GLES20.GL_LINEAR);
            android.opengl.GLES20.glTexParameteri(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, android.opengl.GLES20.GL_TEXTURE_MAG_FILTER, android.opengl.GLES20.GL_LINEAR);
            tex = new android.graphics.SurfaceTexture(texId);
            tex.setOnFrameAvailableListener(x -> requestRender());
            final android.view.Surface fresh = new android.view.Surface(tex);
            surface = fresh;
            post(() -> ready.onSurface(fresh));
        }

        @Override
        public void onSurfaceChanged(javax.microedition.khronos.opengles.GL10 gl, int w, int h) {
            width = w; height = h;
            android.opengl.GLES20.glViewport(0, 0, w, h);
        }

        @Override
        public void onDrawFrame(javax.microedition.khronos.opengles.GL10 gl) {
            tex.updateTexImage();
            tex.getTransformMatrix(st);
            android.opengl.GLES20.glUseProgram(program);
            android.opengl.GLES20.glUniformMatrix4fv(uSt, 1, false, st, 0);
            android.opengl.GLES20.glUniformMatrix3fv(uMat, 1, false, mat, 0);
            android.opengl.GLES20.glUniform3fv(uOff, 1, off, 0);
            android.opengl.GLES20.glUniform1f(uSharp, sharp);
            android.opengl.GLES20.glUniform2f(uTexel, 1f / width, 1f / height);
            android.opengl.GLES20.glEnableVertexAttribArray(aPos);
            android.opengl.GLES20.glVertexAttribPointer(aPos, 2, android.opengl.GLES20.GL_FLOAT, false, 0, quad);
            android.opengl.GLES20.glDrawArrays(android.opengl.GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }

        android.view.Surface current() { return surface; }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (surface != null) { surface.release(); surface = null; }
            if (tex != null) tex.release();
        }
    }

    /** Chalte hue equalizer bars (sirf active audio card par). */
    static class EqBarsView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        EqBarsView(Context c, int color) { super(c); paint.setColor(color); }
        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth() / 9f, h = getHeight();
            double t = android.os.SystemClock.uptimeMillis() / 160.0;
            for (int i = 0; i < 5; i++) {
                float bar = h * (0.25f + 0.75f * (float) Math.abs(Math.sin(t + i * 1.3)));
                canvas.drawRoundRect(new RectF(i * 2 * w, h - bar, i * 2 * w + w, h), w / 2, w / 2, paint);
            }
            postInvalidateDelayed(50);
        }
    }

    static class AudioEmblemView extends View {
        private int mode = MainActivity.FX_AUTO;
        private int accent = 0xFF818CF8;
        private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final Path path = new Path();

        public AudioEmblemView(Context ctx) {
            super(ctx);
            pStroke.setStyle(Paint.Style.STROKE);
            pStroke.setStrokeCap(Paint.Cap.ROUND);
            pStroke.setStrokeJoin(Paint.Join.ROUND);
            pFill.setStyle(Paint.Style.FILL);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        }

        public void setMode(int mode, int accentColor) {
            this.mode = mode; this.accent = accentColor; invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float w = getWidth(), h = getHeight(), cx = w * 0.5f, cy = h * 0.5f, r = Math.min(w, h) * 0.45f;

            pFill.setColor((accent & 0x00FFFFFF) | 0x28000000);
            c.drawCircle(cx, cy, r, pFill);
            pStroke.setColor((accent & 0x00FFFFFF) | 0x90000000);
            pStroke.setStrokeWidth(Math.max(2f, r * 0.08f));
            c.drawCircle(cx, cy, r, pStroke);

            pStroke.setColor(accent); pFill.setColor(accent);
            pStroke.setStrokeWidth(Math.max(2.5f, r * 0.13f));
            path.reset();

            if (mode == MainActivity.FX_AUTO) {
                // AUTO SMART: 4-point AI star + acoustic arc
                path.moveTo(cx, cy - r * 0.58f);
                path.quadTo(cx, cy, cx + r * 0.58f, cy);
                path.quadTo(cx, cy, cx, cy + r * 0.58f);
                path.quadTo(cx, cy, cx - r * 0.58f, cy);
                path.quadTo(cx, cy, cx, cy - r * 0.58f);
                path.close();
                c.drawPath(path, pFill);
                pFill.setColor(Color.WHITE);
                c.drawCircle(cx, cy, r * 0.15f, pFill);
            } else if (mode == MainActivity.FX_LOSSLESS) {
                // LOSSLESS: Twin harmonic sine waves
                for (int wave = 0; wave < 2; wave++) {
                    path.reset();
                    float amp = r * (wave == 0 ? 0.38f : 0.22f);
                    float phase = wave == 0 ? 0f : 1.1f;
                    pStroke.setColor(wave == 0 ? accent : Color.WHITE);
                    for (int i = 0; i <= 24; i++) {
                        float t = i / 24f;
                        float x = cx - r * 0.62f + t * (r * 1.24f);
                        float y = cy + (float) Math.sin(t * Math.PI * 3.0 + phase) * amp;
                        if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                    }
                    c.drawPath(path, pStroke);
                }
            } else if (mode == MainActivity.FX_DOLBY_ATMOS) {
                // DOLBY ATMOS: 360° acoustic rings + center listener
                c.drawCircle(cx, cy, r * 0.18f, pFill);
                rf.set(cx - r * 0.45f, cy - r * 0.45f, cx + r * 0.45f, cy + r * 0.45f);
                c.drawArc(rf, -55, 110, false, pStroke); c.drawArc(rf, 125, 110, false, pStroke);
                pStroke.setColor(Color.WHITE);
                rf.set(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.72f);
                c.drawArc(rf, -42, 84, false, pStroke); c.drawArc(rf, 138, 84, false, pStroke); c.drawArc(rf, 238, 64, false, pStroke);
            } else if (mode == MainActivity.FX_DOLBY_DIGITAL) {
                // DOLBY DIGITAL THEATER: Dual opposed D-arcs
                rf.set(cx - r * 0.68f, cy - r * 0.42f, cx - r * 0.04f, cy + r * 0.42f);
                c.drawArc(rf, -90, 180, false, pStroke);
                c.drawLine(cx - r * 0.36f, cy - r * 0.42f, cx - r * 0.36f, cy + r * 0.42f, pStroke);
                rf.set(cx + r * 0.04f, cy - r * 0.42f, cx + r * 0.68f, cy + r * 0.42f);
                c.drawArc(rf, 90, 180, false, pStroke);
                c.drawLine(cx + r * 0.36f, cy - r * 0.42f, cx + r * 0.36f, cy + r * 0.42f, pStroke);
            } else if (mode == MainActivity.FX_AAC_STUDIO) {
                // AAC STUDIO: Crisp "AAC" emblem with upward crystal lift arc
                pText.setColor(Color.WHITE); pText.setTextSize(r * 0.56f);
                c.drawText("AAC", cx, cy + r * 0.22f, pText);
                rf.set(cx - r * 0.55f, cy - r * 0.68f, cx + r * 0.55f, cy + r * 0.05f);
                c.drawArc(rf, 210, 120, false, pStroke);
            } else if (mode == MainActivity.FX_OPUS_UPSCALE) {
                // OPUS / MP3 UPSCALER: Rising harmonic steps + HD lift arrow
                float[] hs = {0.26f, 0.44f, 0.64f, 0.84f};
                float step = r * 0.30f;
                for (int i = 0; i < hs.length; i++) {
                    float bx = cx - r * 0.45f + i * step;
                    pStroke.setColor(i == 3 ? Color.WHITE : accent);
                    c.drawLine(bx, cy + r * 0.42f, bx, cy + r * 0.42f - r * hs[i], pStroke);
                }
            } else if (mode == MainActivity.FX_VOCAL_DIALOG) {
                float[] hs = {0.28f, 0.56f, 0.78f, 0.52f, 0.30f};
                float step = r * 0.28f;
                for (int i = 0; i < hs.length; i++) {
                    float bx = cx + (i - 2) * step;
                    c.drawLine(bx, cy - r * hs[i] * 0.5f, bx, cy + r * hs[i] * 0.5f, pStroke);
                }
            } else {
                c.drawCircle(cx, cy, r * 0.26f, pFill);
                pStroke.setColor(Color.WHITE); c.drawCircle(cx, cy, r * 0.50f, pStroke);
                pStroke.setColor(accent); c.drawCircle(cx, cy, r * 0.72f, pStroke);
            }
        }
    }

    // =========================================================================
    // LIFECYCLE & HELPERS
    // =========================================================================
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private int getStatusBarPx() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return resId > 0 ? getResources().getDimensionPixelSize(resId) : dp(28);
    }

    private void applySystemBars() {
        if (MainActivity.sharedAudioOnly && !inPipMode) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(5894);
        }
    }

    private ExoPlayer getPlayer() { return MainActivity.sharedPlayer; }

    private String detectOutputDeviceName() {
        try {
            if (Build.VERSION.SDK_INT >= 23 && audioManager != null) {
                AudioDeviceInfo[] devs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
                for (AudioDeviceInfo d : devs) {
                    int t = d.getType();
                    if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLE_HEADSET || t == AudioDeviceInfo.TYPE_BLE_SPEAKER) {
                        CharSequence pn = d.getProductName();
                        if (pn != null && pn.length() > 0) return "Playing on " + pn;
                        return "Playing on Bluetooth Audio";
                    }
                }
                for (AudioDeviceInfo d : devs) {
                    int t = d.getType();
                    if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_USB_HEADSET) {
                        return "Playing on Wired Headphones";
                    }
                }
            }
        } catch (Exception ignored) {}
        return "Playing on Phone Speaker";
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar);
        super.onCreate(savedInstanceState);

        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        readHardwareState();
        buildRootUI();
        setupVideoGestures();

        IntentFilter f = new IntentFilter(ACTION_PIP_CMD);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pipReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(pipReceiver, f);
        receiverRegistered = true;

        MainActivity.setUiListener(this);
        attachVideoOutputSurface(false);
        refreshAllUI();
        handler.post(progressTick);
        scheduleHideControls();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        attachVideoOutputSurface(false);
        refreshAllUI();
    }

    private void readHardwareState() {
        try {
            float own = getWindow().getAttributes().screenBrightness;
            float sys = own >= 0 ? own : (Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 140) / 255f);
            brightPct = Math.max(5, Math.min(100, Math.round(sys * 100f)));
        } catch (Exception ignored) { brightPct = 70; }
        try {
            int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int hw = Math.round((cur / (float) max) * 100f);
            volPct = (MainActivity.sharedVolBoostPct > 100 && hw >= 98) ? MainActivity.sharedVolBoostPct : hw;
        } catch (Exception ignored) { volPct = 100; }
    }

    private GradientDrawable pillBg(int color, int radiusDp, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) d.setStroke(dp(1), strokeColor);
        return d;
    }

    private TextView makePillBtn(String text, View.OnClickListener onClick) {
        TextView tv = new TextView(this);
        tv.setText(text); tv.setTextColor(Color.WHITE); tv.setTextSize(11.8f); tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER); tv.setPadding(dp(10), dp(7), dp(10), dp(7));
        tv.setBackground(pillBg(0x660B0C12, 18, 0x38FFFFFF));
        tv.setOnClickListener(onClick);
        return tv;
    }

    private VectorIconView makeGlassIconBtn(int iconType, int sizeDp, float iconScale, int bgColor, int strokeColor, View.OnClickListener click) {
        VectorIconView v = new VectorIconView(this, iconType, Color.WHITE, iconScale);
        if (bgColor != 0 || strokeColor != 0) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(bgColor); bg.setCornerRadius(dp(sizeDp / 2));
            if (strokeColor != 0) bg.setStroke(dp(1), strokeColor);
            v.setBackground(bg);
        }
        v.setOnClickListener(click);
        return v;
    }

    private Button makeSegBtn(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label); b.setAllCaps(false); b.setTextSize(11.5f); b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(11), dp(4), dp(11), dp(4));
        b.setMinimumWidth(0); b.setMinWidth(0); b.setMinimumHeight(0); b.setMinHeight(0);
        b.setOnClickListener(click);
        return b;
    }

    // =========================================================================
    // BUILD ROOT UI + VIDEO PLAYER + APPLE MUSIC UI (ART / LYRICS / CONTINUE PLAYING)
    // =========================================================================
    private void buildRootUI() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.TRANSPARENT);

        buildVideoPlayerUI();
        buildStudioMusicUI();
        buildGraphicalAudioBanner();
        buildGlassBottomSheet();

        osdView = new TextView(this);
        osdView.setTextColor(Color.WHITE); osdView.setTextSize(13.5f); osdView.setTypeface(null, Typeface.BOLD);
        osdView.setPadding(dp(18), dp(9), dp(18), dp(9));
        osdView.setBackground(pillBg(0xD810121A, 24, 0x44FFFFFF));
        osdView.setVisibility(View.GONE);
        root.addView(osdView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        setContentView(root);
    }

    private void buildGraphicalAudioBanner() {
        audioBanner = new LinearLayout(this);
        audioBanner.setOrientation(LinearLayout.HORIZONTAL);
        audioBanner.setGravity(Gravity.CENTER_VERTICAL);
        audioBanner.setPadding(dp(12), dp(10), dp(14), dp(10));
        audioBanner.setBackground(pillBg(0xEE0D0F18, 22, 0x66FBBF24));
        audioBanner.setElevation(dp(14));
        audioBanner.setVisibility(View.GONE);
        audioBanner.setOnClickListener(v -> { hideAudioBanner(); showAudioStudioSheet(); });

        bannerEmblem = new AudioEmblemView(this);
        audioBanner.addView(bannerEmblem, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout txtCol = new LinearLayout(this);
        txtCol.setOrientation(LinearLayout.VERTICAL);
        bannerTitle = new TextView(this);
        bannerTitle.setTextColor(Color.WHITE); bannerTitle.setTextSize(12.2f); bannerTitle.setTypeface(null, Typeface.BOLD);
        bannerTitle.setLetterSpacing(0.05f); bannerTitle.setSingleLine(true);

        bannerSub = new TextView(this);
        bannerSub.setTextColor(0xCCFFFFFF); bannerSub.setTextSize(11f);
        bannerSub.setSingleLine(true); bannerSub.setEllipsize(TextUtils.TruncateAt.END);
        txtCol.addView(bannerTitle); txtCol.addView(bannerSub);

        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.leftMargin = dp(11); tcLp.rightMargin = dp(8);
        audioBanner.addView(txtCol, tcLp);

        bannerTag = new TextView(this);
        bannerTag.setText("ACTIVE"); bannerTag.setTextSize(9.5f); bannerTag.setTypeface(null, Typeface.BOLD);
        bannerTag.setPadding(dp(8), dp(3), dp(8), dp(3));
        audioBanner.addView(bannerTag);

        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        bLp.topMargin = getStatusBarPx() + dp(12); bLp.leftMargin = dp(16); bLp.rightMargin = dp(16);
        audioBanner.setMinimumWidth(dp(265));
        root.addView(audioBanner, bLp);
    }

    private void showGraphicalAudioBanner(int fxMode) {
        if (inPipMode || audioBanner == null) return;
        ExoPlayer ep = getPlayer();
        Format af = ep != null ? ep.getAudioFormat() : null;
        int eff = MainActivity.resolveEffectiveFx(af, fxMode);
        int safeEff = Math.max(0, Math.min(FX_TITLES.length - 1, eff));
        int accent = FX_COLORS[safeEff];

        bannerEmblem.setMode(safeEff, accent);
        bannerTitle.setText(FX_TITLES[safeEff]);
        bannerTitle.setTextColor(accent);

        String codecSub = FX_FORMATS[safeEff];
        if (af != null) {
            String mime = af.sampleMimeType != null ? af.sampleMimeType.replace("audio/", "").toUpperCase(Locale.ROOT) : "AUDIO";
            if (mime.equals("EAC3-JOC")) mime = "E-AC3 ATMOS";
            else if (mime.equals("EAC3")) mime = "DOLBY DIGITAL+";
            else if (mime.equals("AC3")) mime = "DOLBY DIGITAL";
            else if (mime.equals("MP4A-LATM")) mime = "AAC";
            String sr = af.sampleRate > 0 ? String.format(Locale.US, "%.1fkHz", af.sampleRate / 1000f) : "";
            String ch = af.channelCount >= 6 ? "5.1ch" : (af.channelCount > 0 ? af.channelCount + "ch" : "");
            String br = af.bitrate > 0 ? (" • " + (af.bitrate / 1000) + "kbps") : "";
            codecSub = mime + " " + sr + " " + ch + br;
        }
        bannerSub.setText(codecSub.trim());

        bannerTag.setText(fxMode == MainActivity.FX_AUTO ? "AUTO" : (safeEff == MainActivity.FX_LOSSLESS ? "HI-RES" : "ON"));
        bannerTag.setTextColor(Color.BLACK);
        bannerTag.setBackground(pillBg(accent, 10, 0));

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xEE0C0E16); cardBg.setCornerRadius(dp(22));
        cardBg.setStroke(dp(1), (accent & 0x00FFFFFF) | 0x88000000);
        audioBanner.setBackground(cardBg);

        audioBanner.animate().cancel();
        audioBanner.setVisibility(View.VISIBLE);
        audioBanner.setAlpha(0f); audioBanner.setTranslationY(-dp(70));
        audioBanner.animate().alpha(1f).translationY(0f).setDuration(280).setInterpolator(new DecelerateInterpolator(2.0f)).start();

        handler.removeCallbacks(hideBannerRun);
        handler.postDelayed(hideBannerRun, 3100);
    }

    private void hideAudioBanner() {
        if (audioBanner == null || audioBanner.getVisibility() != View.VISIBLE) return;
        audioBanner.animate().alpha(0f).translationY(-dp(60)).setDuration(220)
                .withEndAction(() -> audioBanner.setVisibility(View.GONE)).start();
    }

    private void buildGlassBottomSheet() {
        glassSheetBackdrop = new FrameLayout(this);
        glassSheetBackdrop.setBackgroundColor(0x88000000);
        glassSheetBackdrop.setVisibility(View.GONE);
        glassSheetBackdrop.setOnClickListener(v -> closeGlassSheet());

        glassSheetCard = new LinearLayout(this);
        glassSheetCard.setOrientation(LinearLayout.VERTICAL);
        glassSheetCard.setBackground(pillBg(0xF611131C, 24, 0x38FFFFFF));
        glassSheetCard.setPadding(dp(16), dp(10), dp(16), dp(18));
        glassSheetCard.setClickable(true);

        View handle = new View(this);
        handle.setBackground(pillBg(0x55FFFFFF, 4, 0));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(40), dp(4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL; hLp.bottomMargin = dp(10);
        glassSheetCard.addView(handle, hLp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL);
        glassSheetTitle = new TextView(this);
        glassSheetTitle.setTextColor(Color.WHITE); glassSheetTitle.setTextSize(16f); glassSheetTitle.setTypeface(null, Typeface.BOLD);
        TextView closeX = makePillBtn("✕", v -> closeGlassSheet());
        head.addView(glassSheetTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(closeX);
        glassSheetCard.addView(head, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        glassSheetBody = new LinearLayout(this);
        glassSheetBody.setOrientation(LinearLayout.VERTICAL);
        glassSheetBody.setPadding(0, dp(10), 0, dp(4));
        sv.addView(glassSheetBody, new FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
        svLp.topMargin = dp(4);
        glassSheetCard.addView(sv, svLp);

        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cLp.leftMargin = dp(12); cLp.rightMargin = dp(12); cLp.bottomMargin = dp(12);
        glassSheetBackdrop.addView(glassSheetCard, cLp);
        root.addView(glassSheetBackdrop, new FrameLayout.LayoutParams(-1, -1));
    }

    private void openGlassSheet(String title) {
        glassSheetTitle.setText(title);
        glassSheetBody.removeAllViews();
        glassSheetBackdrop.setVisibility(View.VISIBLE);
        glassSheetCard.setTranslationY(dp(80)); glassSheetCard.setAlpha(0f);
        glassSheetCard.animate().translationY(0f).alpha(1f).setDuration(200).setInterpolator(new DecelerateInterpolator()).start();
    }

    private void closeGlassSheet() { if (glassSheetBackdrop != null) glassSheetBackdrop.setVisibility(View.GONE); }

    private void buildVideoPlayerUI() {
        videoRoot = new FrameLayout(this);
        videoRoot.setBackgroundColor(Color.TRANSPARENT);

        surfaceHost = new FrameLayout(this);
        surfaceHost.setBackgroundColor(Color.TRANSPARENT);
        videoRoot.addView(surfaceHost, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        videoRoot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateVideoTransform());

        subtitleView = new SubtitleView(this);
        subtitleView.setUserDefaultStyle();
        subtitleView.setFractionalTextSize(subSizeFraction);
        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(-1, -1);
        subLp.bottomMargin = dp(24);
        videoRoot.addView(subtitleView, subLp);

        loadingSpinner = new ProgressBar(this);
        loadingSpinner.setVisibility(View.GONE);
        videoRoot.addView(loadingSpinner, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));

        videoOverlay = new FrameLayout(this);
        videoOverlay.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xC4000000, 0x0C000000, 0x10000000, 0xD2000000}));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL); topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(14), dp(12), dp(10));

        VectorIconView backBtn = makeGlassIconBtn(IC_BACK, 36, 0.48f, 0x660B0C12, 0x33FFFFFF, v -> minimizeAndKeepPlaying());
        topBar.addView(backBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout segWrap = new LinearLayout(this);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setBackground(pillBg(0x880B0C12, 20, 0x33FFFFFF));
        segWrap.setPadding(dp(2), dp(2), dp(2), dp(2));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.leftMargin = dp(8);
        vSongBtn = makeSegBtn("Song", v -> switchAudioOnlyMode(true));
        vVideoBtn = makeSegBtn("Video", v -> switchAudioOnlyMode(false));
        segWrap.addView(vSongBtn); segWrap.addView(vVideoBtn);
        topBar.addView(segWrap, segLp);

        vTitleView = new TextView(this);
        vTitleView.setTextColor(Color.WHITE); vTitleView.setTextSize(14f); vTitleView.setTypeface(null, Typeface.BOLD);
        vTitleView.setSingleLine(true); vTitleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(10); tLp.rightMargin = dp(6);
        topBar.addView(vTitleView, tLp);
        topBar.addView(makePillBtn("📺", v -> CastHelper.show(this)));
        topBar.addView(makePillBtn("⋯", v -> showTools()));

        addRowGap(topBar, makePillBtn("Audio", v -> showAudioTrackDialog()));
        addRowGap(topBar, makePillBtn("CC", v -> showSubtitleDialog()));
        vSpatialBtn = makePillBtn("Auto", v -> showAudioStudioSheet());
        addRowGap(topBar, vSpatialBtn);
        vColorBtn = makePillBtn("Color", v -> showColorModeSheet());
        addRowGap(topBar, vColorBtn);
        addRowGapSize(topBar, makeGlassIconBtn(IC_PIP, 34, 0.56f, 0x660B0C12, 0x33FFFFFF, v -> triggerPiP()), 34);
        addRowGapSize(topBar, makeGlassIconBtn(IC_SETTINGS, 34, 0.54f, 0x660B0C12, 0x33FFFFFF, v -> showMoreMenuDialog()), 34);
        videoOverlay.addView(topBar, new FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        VectorIconView lockBtn = makeGlassIconBtn(IC_LOCK, 42, 0.48f, 0x660B0C12, 0x38FFFFFF, v -> lockScreen());
        FrameLayout.LayoutParams lockLp = new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.START | Gravity.CENTER_VERTICAL);
        lockLp.leftMargin = dp(14);
        videoOverlay.addView(lockBtn, lockLp);

        LinearLayout centerRow = new LinearLayout(this);
        centerRow.setOrientation(LinearLayout.HORIZONTAL); centerRow.setGravity(Gravity.CENTER);
        VectorIconView prevBtn = makeGlassIconBtn(IC_PREV, 48, 0.46f, 0x550B0C12, 0x38FFFFFF, v -> MainActivity.sendServiceCmd(this, "prev"));
        vPlayPauseBtn = makeGlassIconBtn(IC_PAUSE, 68, 0.48f, 0x770B0C14, 0x66FFFFFF, v -> MainActivity.sendServiceCmd(this, "toggle"));
        vPlayPauseBtn.setElevation(dp(10));
        VectorIconView nextBtn = makeGlassIconBtn(IC_NEXT, 48, 0.46f, 0x550B0C12, 0x38FFFFFF, v -> MainActivity.sendServiceCmd(this, "next"));
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(dp(68), dp(68));
        midLp.leftMargin = dp(28); midLp.rightMargin = dp(28);
        centerRow.addView(prevBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
        centerRow.addView(vPlayPauseBtn, midLp);
        centerRow.addView(nextBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
        videoOverlay.addView(centerRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout bottomWrap = new LinearLayout(this);
        bottomWrap.setOrientation(LinearLayout.VERTICAL); bottomWrap.setPadding(dp(14), dp(8), dp(14), dp(14));

        LinearLayout metaRow = new LinearLayout(this);
        metaRow.setOrientation(LinearLayout.HORIZONTAL); metaRow.setGravity(Gravity.CENTER_VERTICAL);
        vTimeCur = new TextView(this); vTimeCur.setText("0:00"); vTimeCur.setTextColor(Color.WHITE); vTimeCur.setTextSize(12.5f); vTimeCur.setTypeface(null, Typeface.BOLD);
        TextView slash = new TextView(this); slash.setText(" / "); slash.setTextColor(0xAAFFFFFF); slash.setTextSize(12f);
        vTimeDur = new TextView(this); vTimeDur.setText("0:00"); vTimeDur.setTextColor(0xDDFFFFFF); vTimeDur.setTextSize(12.5f);

        vCodecPill = new TextView(this);
        vCodecPill.setText("MEDIA3"); vCodecPill.setTextColor(0xFFFBBF24); vCodecPill.setTextSize(10.5f); vCodecPill.setTypeface(null, Typeface.BOLD);
        vCodecPill.setPadding(dp(7), dp(2), dp(7), dp(2));
        vCodecPill.setBackground(pillBg(0x33F59E0B, 8, 0x55F59E0B));
        vCodecPill.setOnClickListener(v -> showCodecInfoDialog());
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cpLp.leftMargin = dp(10);

        metaRow.addView(vTimeCur); metaRow.addView(slash); metaRow.addView(vTimeDur); metaRow.addView(vCodecPill, cpLp);
        metaRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        vDecoderBtn = makePillBtn("HW+", v -> toggleDecoderMode());
        vSpeedBtn = makePillBtn("1x", v -> showSpeedDialog());
        vFitBtn = makePillBtn("Fit", v -> cycleFitMode());
        addRowGap(metaRow, vDecoderBtn); addRowGap(metaRow, vSpeedBtn); addRowGap(metaRow, vFitBtn);
        addRowGapSize(metaRow, makeGlassIconBtn(IC_ROTATE, 34, 0.52f, 0x660B0C12, 0x33FFFFFF, v -> toggleOrientation()), 34);
        bottomWrap.addView(metaRow);

        vSeekBar = new SeekBar(this);
        vSeekBar.setMax(1000); vSeekBar.getProgressDrawable().setTint(0xFFFF0033); vSeekBar.getThumb().setTint(0xFFFF0033);
        vSeekBar.setPadding(dp(4), dp(8), dp(4), dp(4));
        vSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                ExoPlayer ep = getPlayer();
                if (fromUser && ep != null && ep.getDuration() > 0) {
                    long t = (ep.getDuration() * p) / 1000L;
                    vTimeCur.setText(fmtTime(t)); showOsd(fmtTime(t));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { isSeekingVideo = true; handler.removeCallbacks(hideControlsRun); }
            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                ExoPlayer ep = getPlayer();
                if (ep != null && ep.getDuration() > 0) ep.seekTo((ep.getDuration() * sb.getProgress()) / 1000L);
                isSeekingVideo = false; scheduleHideControls();
            }
        });
        bottomWrap.addView(vSeekBar, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        videoOverlay.addView(bottomWrap, new FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        videoRoot.addView(videoOverlay, new FrameLayout.LayoutParams(-1, -1));

        brightHud = buildVerticalHud("☀", true); volHud = buildVerticalHud("🔊", false);
        videoRoot.addView(brightHud, makeHudLp(Gravity.START)); videoRoot.addView(volHud, makeHudLp(Gravity.END));

        unlockBtn = new TextView(this);
        unlockBtn.setText("Double-Tap to Unlock"); unlockBtn.setTextColor(Color.WHITE); unlockBtn.setTextSize(12.5f); unlockBtn.setTypeface(null, Typeface.BOLD);
        unlockBtn.setPadding(dp(16), dp(10), dp(16), dp(10)); unlockBtn.setBackground(pillBg(0xDD121218, 24, 0x55FFFFFF));
        unlockBtn.setVisibility(View.GONE); unlockBtn.setOnClickListener(v -> handleUnlockTap());
        FrameLayout.LayoutParams ulLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL);
        ulLp.leftMargin = dp(16);
        videoRoot.addView(unlockBtn, ulLp);

        root.addView(videoRoot, new FrameLayout.LayoutParams(-1, -1));
    }

    // =========================================================================
    // APPLE MUSIC STYLE PORTRAIT UI (ART | SYNCED LYRICS | CONTINUE PLAYING)
    // =========================================================================
    private void buildStudioMusicUI() {
        amRoot = new LinearLayout(this);
        amRoot.setOrientation(LinearLayout.VERTICAL);
        amRoot.setPadding(dp(22), getStatusBarPx() + dp(8), dp(22), dp(14));
        amRoot.setBackground(makeStudioGradient(0xFF1F3047));
        amRoot.setVisibility(View.GONE);

        // Top Handle Bar
        FrameLayout topHandleRow = new FrameLayout(this);
        VectorIconView minBtn = makeGlassIconBtn(IC_MINIMIZE, 34, 0.50f, 0x30FFFFFF, 0, v -> minimizeAndKeepPlaying());
        topHandleRow.addView(minBtn, new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.START | Gravity.CENTER_VERTICAL));

        View handlePill = new View(this);
        handlePill.setBackground(pillBg(0x55FFFFFF, 4, 0));
        topHandleRow.addView(handlePill, new FrameLayout.LayoutParams(dp(40), dp(5), Gravity.CENTER));

        amModeToggleWrap = new LinearLayout(this);
        amModeToggleWrap.setOrientation(LinearLayout.HORIZONTAL);
        amModeToggleWrap.setBackground(pillBg(0x44000000, 18, 0x33FFFFFF));
        amModeToggleWrap.setPadding(dp(2), dp(2), dp(2), dp(2));
        amSongBtn = makeSegBtn("Song", v -> switchAudioOnlyMode(true));
        amVideoBtn = makeSegBtn("Video", v -> switchAudioOnlyMode(false));
        amModeToggleWrap.addView(amSongBtn); amModeToggleWrap.addView(amVideoBtn);
        topHandleRow.addView(amModeToggleWrap, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
        amRoot.addView(topHandleRow, new LinearLayout.LayoutParams(-1, dp(36)));

        // Center Swap Container (Mode 0: Album Art | Mode 1: Synced Lyrics | Mode 2: Continue Playing Queue)
        FrameLayout centerSwap = new FrameLayout(this);
        LinearLayout.LayoutParams swapLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        swapLp.topMargin = dp(10); swapLp.bottomMargin = dp(8);

        // [MODE 0] Album Art View
        amArtSection = new LinearLayout(this);
        amArtSection.setOrientation(LinearLayout.VERTICAL);
        amArtSection.setGravity(Gravity.CENTER_HORIZONTAL);

        FrameLayout artWrap = new FrameLayout(this);
        amBigCover = new ImageView(this);
        amBigCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        amBigCover.setBackground(pillBg(0xFF141824, 18, 0x22FFFFFF));
        amBigCover.setClipToOutline(true); amBigCover.setElevation(dp(16));
        int artSize = Math.min(dp(304), getResources().getDisplayMetrics().widthPixels - dp(56));
        artWrap.addView(amBigCover, new FrameLayout.LayoutParams(artSize, artSize, Gravity.CENTER));
        amArtSection.addView(artWrap, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL); titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(0, dp(14), 0, dp(6));

        LinearLayout textCol = new LinearLayout(this); textCol.setOrientation(LinearLayout.VERTICAL);
        amBigTitle = new TextView(this);
        amBigTitle.setTextColor(Color.WHITE); amBigTitle.setTextSize(20f); amBigTitle.setTypeface(null, Typeface.BOLD);
        amBigTitle.setSingleLine(true); amBigTitle.setEllipsize(TextUtils.TruncateAt.MARQUEE); amBigTitle.setSelected(true);
        amBigArtist = new TextView(this);
        amBigArtist.setTextColor(0xBBFFFFFF); amBigArtist.setTextSize(15.5f); amBigArtist.setSingleLine(true); amBigArtist.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(amBigTitle); textCol.addView(amBigArtist);

        TextView moreAm1 = makePillBtn("•••", v -> showMoreMenuDialog());
        moreAm1.setBackground(pillBg(0x28FFFFFF, 18, 0));
        titleRow.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addRowGap(titleRow, moreAm1);
        amArtSection.addView(titleRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        centerSwap.addView(amArtSection, new FrameLayout.LayoutParams(-1, -1));

        // [MODE 1] Synced Lyrics View
        amLyricsSection = new LinearLayout(this);
        amLyricsSection.setOrientation(LinearLayout.VERTICAL); amLyricsSection.setVisibility(View.GONE);

        LinearLayout smallHeader = new LinearLayout(this);
        smallHeader.setOrientation(LinearLayout.HORIZONTAL); smallHeader.setGravity(Gravity.CENTER_VERTICAL);
        smallHeader.setPadding(0, dp(2), 0, dp(12));
        amSmallCover = new ImageView(this); amSmallCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        amSmallCover.setBackground(pillBg(0xFF141824, 10, 0x22FFFFFF)); amSmallCover.setClipToOutline(true);
        smallHeader.addView(amSmallCover, new LinearLayout.LayoutParams(dp(54), dp(54)));

        LinearLayout smCol = new LinearLayout(this); smCol.setOrientation(LinearLayout.VERTICAL);
        amSmallTitle = new TextView(this); amSmallTitle.setTextColor(Color.WHITE); amSmallTitle.setTextSize(16f); amSmallTitle.setTypeface(null, Typeface.BOLD); amSmallTitle.setSingleLine(true); amSmallTitle.setEllipsize(TextUtils.TruncateAt.END);
        amSmallArtist = new TextView(this); amSmallArtist.setTextColor(0xBBFFFFFF); amSmallArtist.setTextSize(13.5f); amSmallArtist.setSingleLine(true); amSmallArtist.setEllipsize(TextUtils.TruncateAt.END);
        smCol.addView(amSmallTitle); smCol.addView(amSmallArtist);
        LinearLayout.LayoutParams smLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        smLp.leftMargin = dp(12); smLp.rightMargin = dp(8);
        smallHeader.addView(smCol, smLp);

        TextView lrcPickBtn = makePillBtn("Search / .lrc", v -> showLyricsOptionsDialog());
        lrcPickBtn.setBackground(pillBg(0x2AFFFFFF, 16, 0x33FFFFFF));
        smallHeader.addView(lrcPickBtn);
        amLyricsSection.addView(smallHeader, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        amLyricsScroll = new ScrollView(this); amLyricsScroll.setVerticalScrollBarEnabled(false);
        amLyricsScroll.setFadingEdgeLength(dp(36)); amLyricsScroll.setVerticalFadingEdgeEnabled(true);
        amLyricsContainer = new LinearLayout(this); amLyricsContainer.setOrientation(LinearLayout.VERTICAL);
        amLyricsContainer.setPadding(dp(2), dp(24), dp(2), dp(140));
        amLyricsStatus = new TextView(this); amLyricsStatus.setText("Searching synced lyrics...");
        amLyricsStatus.setTextColor(0xAAFFFFFF); amLyricsStatus.setTextSize(18f); amLyricsStatus.setTypeface(null, Typeface.BOLD);
        amLyricsContainer.addView(amLyricsStatus);
        amLyricsScroll.addView(amLyricsContainer, new FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        amLyricsSection.addView(amLyricsScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        centerSwap.addView(amLyricsSection, new FrameLayout.LayoutParams(-1, -1));

        // [MODE 2] APPLE MUSIC "CONTINUE PLAYING" IN-PLAYER QUEUE VIEW
        amQueueSection = new LinearLayout(this);
        amQueueSection.setOrientation(LinearLayout.VERTICAL); amQueueSection.setVisibility(View.GONE);

        LinearLayout qTopHeader = new LinearLayout(this);
        qTopHeader.setOrientation(LinearLayout.HORIZONTAL); qTopHeader.setGravity(Gravity.CENTER_VERTICAL);
        qTopHeader.setPadding(0, dp(2), 0, dp(14));
        amQueueCover = new ImageView(this); amQueueCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        amQueueCover.setBackground(pillBg(0xFF141824, 10, 0x22FFFFFF)); amQueueCover.setClipToOutline(true);
        qTopHeader.addView(amQueueCover, new LinearLayout.LayoutParams(dp(54), dp(54)));

        LinearLayout qCol = new LinearLayout(this); qCol.setOrientation(LinearLayout.VERTICAL);
        amQueueTitle = new TextView(this); amQueueTitle.setTextColor(Color.WHITE); amQueueTitle.setTextSize(16.5f); amQueueTitle.setTypeface(null, Typeface.BOLD); amQueueTitle.setSingleLine(true); amQueueTitle.setEllipsize(TextUtils.TruncateAt.END);
        amQueueArtist = new TextView(this); amQueueArtist.setTextColor(0xBBFFFFFF); amQueueArtist.setTextSize(13.5f); amQueueArtist.setSingleLine(true); amQueueArtist.setEllipsize(TextUtils.TruncateAt.END);
        qCol.addView(amQueueTitle); qCol.addView(amQueueArtist);
        LinearLayout.LayoutParams qColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        qColLp.leftMargin = dp(12); qColLp.rightMargin = dp(8);
        qTopHeader.addView(qCol, qColLp);

        TextView qMore = makePillBtn("•••", v -> showMoreMenuDialog());
        qMore.setBackground(pillBg(0x28FFFFFF, 18, 0));
        qTopHeader.addView(qMore);
        amQueueSection.addView(qTopHeader, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        // "Continue Playing" Heading + Autoplay Subtitle + Shuffle/Repeat/Autoplay Pills
        LinearLayout qActionRow = new LinearLayout(this);
        qActionRow.setOrientation(LinearLayout.HORIZONTAL); qActionRow.setGravity(Gravity.CENTER_VERTICAL);
        qActionRow.setPadding(0, dp(2), 0, dp(10));

        LinearLayout qHeadCol = new LinearLayout(this); qHeadCol.setOrientation(LinearLayout.VERTICAL);
        TextView cpHead = new TextView(this); cpHead.setText("Continue Playing"); cpHead.setTextColor(Color.WHITE); cpHead.setTextSize(18.5f); cpHead.setTypeface(null, Typeface.BOLD);
        TextView cpSub = new TextView(this); cpSub.setText("Autoplay from your Library"); cpSub.setTextColor(0x99FFFFFF); cpSub.setTextSize(12.5f);
        qHeadCol.addView(cpHead); qHeadCol.addView(cpSub);
        qActionRow.addView(qHeadCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        amShufflePill = makePillBtn("🔀", v -> { MainActivity.sharedShuffle = !MainActivity.sharedShuffle; refreshQueuePills(); showOsd("Shuffle: " + (MainActivity.sharedShuffle ? "ON" : "OFF")); });
        amRepeatPill = makePillBtn("🔁", v -> {
            ExoPlayer ep = getPlayer();
            MainActivity.sharedRepeatMode = (MainActivity.sharedRepeatMode == Player.REPEAT_MODE_ONE) ? Player.REPEAT_MODE_OFF : Player.REPEAT_MODE_ONE;
            if (ep != null) ep.setRepeatMode(MainActivity.sharedRepeatMode);
            refreshQueuePills(); showOsd("Repeat One: " + (MainActivity.sharedRepeatMode == Player.REPEAT_MODE_ONE ? "ON" : "OFF"));
        });
        amAutoplayPill = makePillBtn("∞", v -> { MainActivity.sharedAutoplay = !MainActivity.sharedAutoplay; refreshQueuePills(); showOsd("Autoplay: " + (MainActivity.sharedAutoplay ? "ON" : "OFF")); });
        addRowGap(qActionRow, amShufflePill);
        addRowGap(qActionRow, amRepeatPill);
        addRowGap(qActionRow, amAutoplayPill);
        amQueueSection.addView(qActionRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        amQueueScroll = new ScrollView(this); amQueueScroll.setVerticalScrollBarEnabled(false);
        amQueueScroll.setFadingEdgeLength(dp(24)); amQueueScroll.setVerticalFadingEdgeEnabled(true);
        amQueueListContainer = new LinearLayout(this); amQueueListContainer.setOrientation(LinearLayout.VERTICAL);
        amQueueListContainer.setPadding(0, dp(2), 0, dp(24));
        amQueueScroll.addView(amQueueListContainer, new FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        amQueueSection.addView(amQueueScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        centerSwap.addView(amQueueSection, new FrameLayout.LayoutParams(-1, -1));

        amRoot.addView(centerSwap, swapLp);

        // Seekbar + Time + Audio Codec Pill
        amSeekBar = new SeekBar(this);
        amSeekBar.setMax(1000); amSeekBar.getProgressDrawable().setTint(Color.WHITE); amSeekBar.getThumb().setTint(Color.WHITE);
        amSeekBar.setPadding(0, dp(4), 0, dp(4));
        amSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                ExoPlayer ep = getPlayer();
                if (fromUser && ep != null && ep.getDuration() > 0) {
                    long t = (ep.getDuration() * p) / 1000L;
                    amTimeCur.setText(fmtTime(t)); amTimeRem.setText("-" + fmtTime(Math.max(0, ep.getDuration() - t)));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { isSeekingAudio = true; }
            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                ExoPlayer ep = getPlayer();
                if (ep != null && ep.getDuration() > 0) ep.seekTo((ep.getDuration() * sb.getProgress()) / 1000L);
                isSeekingAudio = false;
            }
        });
        amRoot.addView(amSeekBar, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout timeBadgeRow = new FrameLayout(this);
        timeBadgeRow.setPadding(0, dp(2), 0, dp(8));
        amTimeCur = new TextView(this); amTimeCur.setText("0:00"); amTimeCur.setTextColor(0xAAFFFFFF); amTimeCur.setTextSize(12f);
        amTimeRem = new TextView(this); amTimeRem.setText("-0:00"); amTimeRem.setTextColor(0xAAFFFFFF); amTimeRem.setTextSize(12f);

        amQualityBadge = new TextView(this);
        amQualityBadge.setText("∿ Lossless"); amQualityBadge.setTextColor(0xEEFFFFFF); amQualityBadge.setTextSize(11.5f); amQualityBadge.setTypeface(null, Typeface.BOLD);
        amQualityBadge.setPadding(dp(11), dp(4), dp(11), dp(4));
        amQualityBadge.setBackground(pillBg(0x28FFFFFF, 10, 0x33FFFFFF));
        amQualityBadge.setOnClickListener(v -> showAudioStudioSheet());

        timeBadgeRow.addView(amTimeCur, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL));
        timeBadgeRow.addView(amQualityBadge, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        timeBadgeRow.addView(amTimeRem, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
        amRoot.addView(timeBadgeRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Big Crisp Vector Transport Controls
        LinearLayout transRow = new LinearLayout(this);
        transRow.setOrientation(LinearLayout.HORIZONTAL); transRow.setGravity(Gravity.CENTER);
        transRow.setPadding(0, dp(4), 0, dp(10));
        VectorIconView amPrev = makeGlassIconBtn(IC_PREV, 54, 0.54f, 0, 0, v -> MainActivity.sendServiceCmd(this, "prev"));
        amPlayPauseBtn = makeGlassIconBtn(IC_PAUSE, 68, 0.62f, 0x24FFFFFF, 0x33FFFFFF, v -> MainActivity.sendServiceCmd(this, "toggle"));
        VectorIconView amNext = makeGlassIconBtn(IC_NEXT, 54, 0.54f, 0, 0, v -> MainActivity.sendServiceCmd(this, "next"));
        LinearLayout.LayoutParams midTr = new LinearLayout.LayoutParams(dp(68), dp(68));
        midTr.leftMargin = dp(28); midTr.rightMargin = dp(28);
        transRow.addView(amPrev, new LinearLayout.LayoutParams(dp(54), dp(54)));
        transRow.addView(amPlayPauseBtn, midTr);
        transRow.addView(amNext, new LinearLayout.LayoutParams(dp(54), dp(54)));
        amRoot.addView(transRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Volume Bar
        LinearLayout volRow = new LinearLayout(this);
        volRow.setOrientation(LinearLayout.HORIZONTAL); volRow.setGravity(Gravity.CENTER_VERTICAL);
        volRow.setPadding(0, dp(2), 0, dp(10));
        VectorIconView vLow = makeGlassIconBtn(IC_VOL_LOW, 24, 0.72f, 0, 0, v -> applyVolumeLevel(0));
        VectorIconView vHigh = makeGlassIconBtn(IC_VOL_HIGH, 24, 0.78f, 0, 0, v -> applyVolumeLevel(100));
        vLow.setIconColor(0xAAFFFFFF); vHigh.setIconColor(0xCCFFFFFF);
        amVolBar = new SeekBar(this);
        amVolBar.setMax(150); amVolBar.setProgress(Math.min(150, volPct));
        amVolBar.getProgressDrawable().setTint(0xDDFFFFFF); amVolBar.getThumb().setTint(Color.WHITE);
        amVolBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) { if (fromUser) applyVolumeLevel(p); }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) { if (volPct > 100) showOsd("Audio Boost: " + volPct + "%"); }
        });
        LinearLayout.LayoutParams vbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vbLp.leftMargin = dp(8); vbLp.rightMargin = dp(8);
        volRow.addView(vLow, new LinearLayout.LayoutParams(dp(24), dp(24)));
        volRow.addView(amVolBar, vbLp);
        volRow.addView(vHigh, new LinearLayout.LayoutParams(dp(24), dp(24)));
        amRoot.addView(volRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Bottom 3 Icons (Lyrics | Audio Studio | Continue Playing Queue)
        LinearLayout botRow = new LinearLayout(this);
        botRow.setOrientation(LinearLayout.HORIZONTAL); botRow.setGravity(Gravity.CENTER);
        amLyricsTabBtn = makeGlassIconBtn(IC_LYRICS, 44, 0.52f, 0, 0, v -> setAmCenterMode(amCenterMode == 1 ? 0 : 1));
        amSpatialTabBtn = makeGlassIconBtn(IC_SPATIAL, 44, 0.56f, 0, 0, v -> showAudioStudioSheet());
        amQueueTabBtn = makeGlassIconBtn(IC_QUEUE, 44, 0.52f, 0, 0, v -> setAmCenterMode(amCenterMode == 2 ? 0 : 2));
        botRow.addView(wrapWeight(amLyricsTabBtn));
        botRow.addView(wrapWeight(amSpatialTabBtn));
        botRow.addView(wrapWeight(amQueueTabBtn));
        amRoot.addView(botRow, new LinearLayout.LayoutParams(-1, dp(46)));

        // Live Audio Output Device Line (just like Apple Music bottom footer!)
        amOutputTxt = new TextView(this);
        amOutputTxt.setText("◎ " + detectOutputDeviceName());
        amOutputTxt.setTextColor(0xCCFFFFFF);
        amOutputTxt.setTextSize(12f);
        amOutputTxt.setTypeface(null, Typeface.BOLD);
        amOutputTxt.setGravity(Gravity.CENTER);
        amOutputTxt.setPadding(0, dp(4), 0, dp(2));
        amOutputTxt.setOnClickListener(v -> showAudioStudioSheet());
        amRoot.addView(amOutputTxt, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(amRoot, new FrameLayout.LayoutParams(-1, -1));
    }

    private void setAmCenterMode(int mode) {
        amCenterMode = mode;
        amArtSection.setVisibility(mode == 0 ? View.VISIBLE : View.GONE);
        amLyricsSection.setVisibility(mode == 1 ? View.VISIBLE : View.GONE);
        amQueueSection.setVisibility(mode == 2 ? View.VISIBLE : View.GONE);

        amLyricsTabBtn.setBackground(mode == 1 ? pillBg(0xFFFFFFFF, 22, 0) : null);
        amLyricsTabBtn.setIconColor(mode == 1 ? Color.BLACK : Color.WHITE);
        amQueueTabBtn.setBackground(mode == 2 ? pillBg(0x38FFFFFF, 22, 0x55FFFFFF) : null);
        amQueueTabBtn.setIconColor(Color.WHITE);

        if (mode == 1 && !MainActivity.sharedId.equals(lastLyricsTrackId)) fetchSyncedLyricsAuto(MainActivity.sharedTitle);
        if (mode == 2) renderContinuePlayingQueue(true);
    }

    private void refreshQueuePills() {
        if (amShufflePill == null) return;
        amShufflePill.setBackground(pillBg(MainActivity.sharedShuffle ? 0xFFFFFFFF : 0x26FFFFFF, 16, 0));
        amShufflePill.setTextColor(MainActivity.sharedShuffle ? Color.BLACK : Color.WHITE);
        boolean rep = MainActivity.sharedRepeatMode == Player.REPEAT_MODE_ONE;
        amRepeatPill.setBackground(pillBg(rep ? 0xFFFFFFFF : 0x26FFFFFF, 16, 0));
        amRepeatPill.setTextColor(rep ? Color.BLACK : Color.WHITE);
        amAutoplayPill.setBackground(pillBg(MainActivity.sharedAutoplay ? 0xFFFFFFFF : 0x26FFFFFF, 16, 0));
        amAutoplayPill.setTextColor(MainActivity.sharedAutoplay ? Color.BLACK : Color.WHITE);
    }

    private void renderContinuePlayingQueue(boolean force) {
        if (amQueueListContainer == null) return;
        int curIdx = MainActivity.sharedQueueIndex;
        int qSize = MainActivity.sharedQueue.size();
        if (!force && curIdx == lastQueueRenderedIdx && qSize == lastQueueSize) return;
        lastQueueRenderedIdx = curIdx; lastQueueSize = qSize;

        refreshQueuePills();
        amQueueListContainer.removeAllViews();

        List<MainActivity.QueueTrack> snap;
        synchronized (MainActivity.sharedQueue) { snap = new ArrayList<>(MainActivity.sharedQueue); }
        if (snap.isEmpty()) {
            TextView emp = new TextView(this);
            emp.setText("No songs in queue yet."); emp.setTextColor(0x99FFFFFF); emp.setTextSize(14f);
            emp.setPadding(0, dp(24), 0, dp(24));
            amQueueListContainer.addView(emp);
            return;
        }

        // Show upcoming songs first (starting from current + 1, wrapping around, up to 80 clean items)
        int start = Math.max(0, curIdx);
        int limit = Math.min(snap.size(), 80);
        for (int offset = 1; offset <= limit; offset++) {
            final int idx = (start + offset) % snap.size();
            if (idx == curIdx && snap.size() > 1) continue;
            final MainActivity.QueueTrack tr = snap.get(idx);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(7), dp(4), dp(7));
            row.setOnClickListener(v -> {
                MainActivity.MediaPlaybackService svc = MainActivity.getService();
                if (svc != null) svc.playQueueIndex(idx);
            });

            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(pillBg(0x33000000, 10, 0x22FFFFFF));
            thumb.setClipToOutline(true);
            thumb.setImageResource(android.R.drawable.ic_media_play);
            loadCachedThumb(tr.thumb, thumb);
            row.addView(thumb, new LinearLayout.LayoutParams(dp(48), dp(48)));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView t1 = new TextView(this);
            t1.setText(tr.title); t1.setTextColor(Color.WHITE); t1.setTextSize(15f); t1.setTypeface(null, Typeface.BOLD);
            t1.setSingleLine(true); t1.setEllipsize(TextUtils.TruncateAt.END);
            TextView t2 = new TextView(this);
            String sub = (tr.artist != null && !tr.artist.isEmpty()) ? tr.artist : tr.folder;
            t2.setText(sub + (tr.format != null && !tr.format.isEmpty() ? (" • " + tr.format) : ""));
            t2.setTextColor(0x99FFFFFF); t2.setTextSize(12.5f);
            t2.setSingleLine(true); t2.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(t1); col.addView(t2);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cLp.leftMargin = dp(12); cLp.rightMargin = dp(10);
            row.addView(col, cLp);

            TextView handle = new TextView(this);
            handle.setText("≡"); handle.setTextColor(0x66FFFFFF); handle.setTextSize(20f);
            row.addView(handle);

            amQueueListContainer.addView(row, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void loadCachedThumb(final String url, final ImageView iv) {
        if (url == null || url.isEmpty()) return;
        Bitmap cached = thumbCache.get(url);
        if (cached != null) { iv.setImageBitmap(cached); return; }
        iv.setTag(url);
        thumbPool.execute(() -> {
            Bitmap bmp = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(2000); c.setReadTimeout(2000);
                try (InputStream is = c.getInputStream()) {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = 2;
                    bmp = BitmapFactory.decodeStream(is, null, opts);
                }
                c.disconnect();
            } catch (Exception ignored) {}
            if (bmp != null) {
                thumbCache.put(url, bmp);
                final Bitmap fBmp = bmp;
                handler.post(() -> { if (url.equals(iv.getTag())) iv.setImageBitmap(fBmp); });
            }
        });
    }

    private FrameLayout wrapWeight(View child) {
        FrameLayout f = new FrameLayout(this);
        f.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        f.addView(child, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));
        return f;
    }

    private void addRowGap(LinearLayout parent, View child) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6); parent.addView(child, lp);
    }

    private void addRowGapSize(LinearLayout parent, View child, int sizeDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        lp.leftMargin = dp(6); parent.addView(child, lp);
    }

    private FrameLayout.LayoutParams makeHudLp(int grav) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(50), dp(185), grav | Gravity.CENTER_VERTICAL);
        lp.leftMargin = dp(18); lp.rightMargin = dp(18); return lp;
    }

    private LinearLayout buildVerticalHud(String icon, boolean isBright) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL); box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(6), dp(10), dp(6), dp(10)); box.setBackground(pillBg(0xAA14141C, 26, 0x44FFFFFF));
        box.setVisibility(View.GONE);
        TextView ic = new TextView(this); ic.setText(icon); ic.setTextSize(14f); ic.setTextColor(isBright ? 0xFFFACC15 : Color.WHITE);
        box.addView(ic);
        FrameLayout track = new FrameLayout(this); track.setBackground(pillBg(0x33FFFFFF, 6, 0));
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(dp(8), 0, 1f);
        trLp.topMargin = dp(8); trLp.bottomMargin = dp(8);
        View fill = new View(this); fill.setBackground(pillBg(Color.WHITE, 6, 0));
        track.addView(fill, new FrameLayout.LayoutParams(-1, dp(50), Gravity.BOTTOM));
        box.addView(track, trLp);
        TextView val = new TextView(this); val.setText("100%"); val.setTextColor(Color.WHITE); val.setTextSize(10f); val.setTypeface(null, Typeface.BOLD);
        box.addView(val);
        if (isBright) { brightFill = fill; brightValTxt = val; } else { volFill = fill; volValTxt = val; }
        return box;
    }

    private GradientDrawable makeStudioGradient(int baseColor) {
        int r = Color.red(baseColor), g = Color.green(baseColor), b = Color.blue(baseColor);
        int top = Color.rgb(Math.max(16, Math.min(95, (int) (r * 0.55f))), Math.max(20, Math.min(95, (int) (g * 0.55f))), Math.max(28, Math.min(115, (int) (b * 0.62f))));
        int mid = Color.rgb(Math.max(10, Math.min(62, (int) (r * 0.36f))), Math.max(12, Math.min(64, (int) (g * 0.36f))), Math.max(18, Math.min(82, (int) (b * 0.42f))));
        int bot = Color.rgb(Math.max(6, (int) (r * 0.18f)), Math.max(8, (int) (g * 0.18f)), Math.max(12, (int) (b * 0.22f)));
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, mid, bot});
    }

    private void updateStudioBackgroundFromArt(Bitmap bmp) {
        if (bmp == null || bmp == lastBgBmp) return;
        lastBgBmp = bmp;
        try {
            Bitmap small = Bitmap.createScaledBitmap(bmp, 8, 8, true);
            long r = 0, g = 0, b = 0; int cnt = 0;
            for (int x = 0; x < 8; x++) for (int y = 0; y < 8; y++) {
                int px = small.getPixel(x, y); r += Color.red(px); g += Color.green(px); b += Color.blue(px); cnt++;
            }
            small.recycle();
            if (cnt > 0) amRoot.setBackground(makeStudioGradient(Color.rgb((int) (r / cnt), (int) (g / cnt), (int) (b / cnt))));
        } catch (Exception ignored) {}
    }

    // =========================================================================
    // ROCK-SOLID MEDIA3 SURFACE MANAGER (ZERO BLACK SCREENS ON ALL 10 MODES!)
    // - Mode 0 (Standard): Zero-Copy SurfaceView (max 4K60 speed)
    // - Modes 1..9 (Vivid P3, HDR, Clarity...): Official TextureView + setLayerPaint()
    //   (NEVER calls setLayerType on TextureView -> 100% compatible with One UI / Vulkan!)
    // =========================================================================
    private void clearMountedSurface(ExoPlayer ep) {
        if (ep != null) {
            try {
                if (surfaceView != null) ep.clearVideoSurfaceView(surfaceView);
                
                ep.clearVideoSurface();
            } catch (Exception ignored) {}
        }
        surfaceView = null;
        textureView = null;
        boundSurfaceKind = 0;
        if (surfaceHost != null) surfaceHost.removeAllViews();
    }

    private void attachVideoOutputSurface(boolean forceRebind) {
        ExoPlayer ep = getPlayer();
        if (ep == null || surfaceHost == null) return;
        try {
            boolean audioOnly = MainActivity.sharedAudioOnly;
            boundPlayer = ep; boundAudioOnly = audioOnly;

            if (audioOnly) { clearMountedSurface(ep); return; }

            if (colorModeIdx == 0) {
                if (!forceRebind && boundSurfaceKind == 1 && surfaceView != null) {
                    ep.setVideoSurfaceView(surfaceView);
                    updateVideoTransform();
                    return;
                }
                clearMountedSurface(ep);
                surfaceView = new SurfaceView(this);
                surfaceHost.addView(surfaceView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
                boundSurfaceKind = 1;
                ep.setVideoSurfaceView(surfaceView);
                updateVideoTransform();
            } else {
                if (!forceRebind && boundSurfaceKind == 2 && textureView != null) {
                    applyTextureColorFilter(colorModeIdx);
                    if (textureView.current() != null) ep.setVideoSurface(textureView.current());
                    updateVideoTransform();
                    return;
                }
                clearMountedSurface(ep);
                textureView = new GlVideoView(this, ready -> {
                    ExoPlayer p = getPlayer();
                    if (p != null && colorModeIdx != 0) { p.setVideoSurface(ready); p.seekTo(p.getCurrentPosition()); }
                });
                surfaceHost.addView(textureView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
                boundSurfaceKind = 2;
                applyTextureColorFilter(colorModeIdx);
                updateVideoTransform();
            }
        } catch (Exception ignored) {}
    }

    private void applyTextureColorFilter(int idx) {
        if (textureView == null) return;
        if (idx == 0) return;
        ColorMatrix cm = new ColorMatrix();
        switch (idx) {
            case 1: cm.set(new float[]{1.07f,-0.02f,-0.02f,0f,3f, -0.03f,1.17f,-0.03f,0f,3f, -0.03f,-0.02f,1.20f,0f,4f, 0f,0f,0f,1f,0f}); break;
            case 2: cm.set(new float[]{1.14f,-0.02f,-0.02f,0f,-8f, -0.02f,1.18f,-0.02f,0f,-8f, -0.02f,-0.02f,1.20f,0f,-6f, 0f,0f,0f,1f,0f}); break;
            case 3: cm.set(new float[]{1.12f,-0.01f,-0.01f,0f,2f, -0.01f,1.14f,-0.01f,0f,2f, -0.01f,-0.01f,1.15f,0f,3f, 0f,0f,0f,1f,0f}); break;
            case 4: cm.set(new float[]{1.08f,0f,0f,0f,-7f, 0f,1.10f,0f,0f,-7f, 0f,0f,1.09f,0f,-6f, 0f,0f,0f,1f,0f}); break;
            case 5: cm.set(new float[]{1.09f,0f,0f,0f,4f, 0f,1.03f,0f,0f,1f, 0f,0f,0.88f,0f,0f, 0f,0f,0f,1f,0f}); break;
            case 6: cm.set(new float[]{0.94f,0f,0f,0f,0f, 0f,1.04f,0f,0f,2f, 0f,0f,1.14f,0f,5f, 0f,0f,0f,1f,0f}); break;
            case 7: cm.set(new float[]{0.95f,0f,0f,0f,0f, 0f,0.86f,0f,0f,0f, 0f,0f,0.66f,0f,0f, 0f,0f,0f,1f,0f}); break;
            case 8: cm.set(new float[]{1.28f,0f,0f,0f,-24f, 0f,1.28f,0f,0f,-24f, 0f,0f,1.28f,0f,-24f, 0f,0f,0f,1f,0f}); break;
            case 9:
                cm.setSaturation(0f);
                cm.postConcat(new ColorMatrix(new float[]{1.22f,0f,0f,0f,-18f, 0f,1.22f,0f,0f,-18f, 0f,0f,1.22f,0f,-18f, 0f,0f,0f,1f,0f}));
                break;
        }
        textureView.setColor(cm.getArray(), idx == 3 ? 0.18f : 0f);
    }

    private void updateVideoTransform() {
        int vw = videoRoot.getWidth(), vh = videoRoot.getHeight();
        int vidW = MainActivity.sharedVideoW, vidH = MainActivity.sharedVideoH;
        if (vw <= 0 || vh <= 0 || vidW <= 0 || vidH <= 0) return;

        float vidAspect = (vidW * MainActivity.sharedPixelRatio) / (float) vidH;
        if (fitMode == 3) vidAspect = 16f / 9f;
        else if (fitMode == 4) vidAspect = 4f / 3f;
        float viewAspect = vw / (float) vh;

        int targetW = vw, targetH = vh;
        if (fitMode == 1) {
            if (vidAspect > viewAspect) targetW = Math.round(vh * vidAspect); else targetH = Math.round(vw / vidAspect);
        } else if (fitMode != 2) {
            if (vidAspect > viewAspect) targetH = Math.round(vw / vidAspect); else targetW = Math.round(vh * vidAspect);
        }

        View activeSurface = (colorModeIdx == 0) ? surfaceView : textureView;
        if (activeSurface == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) activeSurface.getLayoutParams();
        if (lp != null && (lp.width != targetW || lp.height != targetH)) {
            lp.width = targetW; lp.height = targetH; lp.gravity = Gravity.CENTER;
            activeSurface.setLayoutParams(lp);
        }
        activeSurface.setScaleX(zoomScale);
        activeSurface.setScaleY(zoomScale);
    }

    // =========================================================================
    // GRAPHICAL AUDIO FORMAT & ENHANCEMENT STUDIO SHEET (ALL SUPPORTED CODECS)
    // =========================================================================
    private void showAudioStudioSheet() {
        openGlassSheet("Audio Format Studio & Enhancement");

        // 1. Live Detected Stream Card (Shows real current track format, sample rate, channels & bitrate!)
        ExoPlayer ep = getPlayer();
        Format af = ep != null ? ep.getAudioFormat() : null;
        int eff = MainActivity.resolveEffectiveFx(af, MainActivity.sharedFxMode);
        int effCol = FX_COLORS[Math.max(0, Math.min(FX_COLORS.length - 1, eff))];

        LinearLayout liveCard = new LinearLayout(this);
        liveCard.setOrientation(LinearLayout.VERTICAL);
        liveCard.setPadding(dp(14), dp(11), dp(14), dp(11));
        liveCard.setBackground(pillBg((effCol & 0x00FFFFFF) | 0x20000000, 16, effCol));

        TextView liveLbl = new TextView(this);
        liveLbl.setText("NOW PLAYING AUDIO STREAM");
        liveLbl.setTextColor(effCol); liveLbl.setTextSize(10f); liveLbl.setTypeface(null, Typeface.BOLD); liveLbl.setLetterSpacing(0.08f);
        liveCard.addView(liveLbl);

        String specLine = "Ready • Supports FLAC, ALAC, WAV, AC3, E-AC3, DTS, AAC, Opus, MP3";
        if (af != null) {
            String mime = af.sampleMimeType != null ? af.sampleMimeType.replace("audio/", "").toUpperCase(Locale.ROOT) : "AUDIO";
            if (mime.equals("EAC3-JOC")) mime = "DOLBY ATMOS (E-AC3-JOC)";
            else if (mime.equals("EAC3")) mime = "DOLBY DIGITAL+ (E-AC3)";
            else if (mime.equals("AC3")) mime = "DOLBY DIGITAL (AC3)";
            else if (mime.equals("MP4A-LATM")) mime = "AAC-LC";
            String sr = af.sampleRate > 0 ? String.format(Locale.US, "%.1f kHz", af.sampleRate / 1000f) : "";
            String ch = af.channelCount >= 6 ? "5.1 Surround" : (af.channelCount == 2 ? "Stereo 2ch" : (af.channelCount > 0 ? af.channelCount + "ch" : ""));
            String br = af.bitrate > 0 ? ((af.bitrate / 1000) + " kbps") : "Variable";
            specLine = mime + " • " + sr + " • " + ch + " • " + br;
        }
        TextView liveSpec = new TextView(this);
        liveSpec.setText(specLine); liveSpec.setTextColor(Color.WHITE); liveSpec.setTextSize(12.5f); liveSpec.setTypeface(null, Typeface.BOLD);
        liveSpec.setPadding(0, dp(3), 0, 0);
        liveCard.addView(liveSpec);

        LinearLayout.LayoutParams lcLp = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
        lcLp.bottomMargin = dp(10);
        glassSheetBody.addView(liveCard, lcLp);

        // 2. All 8 Graphical Format & Enhancement Cards
        for (int i = 0; i < FX_TITLES.length; i++) {
            final int modeIdx = i;
            boolean active = (MainActivity.sharedFxMode == i);
            int accent = FX_COLORS[i];

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(14), dp(10));
            row.setBackground(pillBg(active ? ((accent & 0x00FFFFFF) | 0x24000000) : 0x12FFFFFF, 16, active ? accent : 0x18FFFFFF));
            row.setOnClickListener(v -> {
                MainActivity.sharedFxMode = modeIdx;
                MainActivity.MediaPlaybackService svc = MainActivity.getService();
                if (svc != null) { svc.applyAudioEffects(); svc.refreshNotification(false); }
                closeGlassSheet();
                refreshAllUI();
                showGraphicalAudioBanner(modeIdx);
            });

            AudioEmblemView emb = new AudioEmblemView(this);
            emb.setMode(i, accent);
            row.addView(emb, new LinearLayout.LayoutParams(dp(40), dp(40)));

            LinearLayout col = new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
            TextView t1 = new TextView(this);
            t1.setText(FX_TITLES[i]); t1.setTextColor(active ? accent : Color.WHITE); t1.setTextSize(13f); t1.setTypeface(null, Typeface.BOLD);
            TextView t2 = new TextView(this);
            t2.setText(FX_FORMATS[i]); t2.setTextColor(0xAAFFFFFF); t2.setTextSize(11.2f);
            col.addView(t1); col.addView(t2);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cLp.leftMargin = dp(12);
            row.addView(col, cLp);

            if (active) {
                TextView chk = new TextView(this);
                chk.setText("ACTIVE"); chk.setTextColor(Color.BLACK); chk.setTextSize(9.5f); chk.setTypeface(null, Typeface.BOLD);
                chk.setPadding(dp(8), dp(3), dp(8), dp(3)); chk.setBackground(pillBg(accent, 10, 0));
                row.addView(chk);
                LinearLayout.LayoutParams eq = new LinearLayout.LayoutParams(dp(26), dp(22));
                eq.leftMargin = dp(8);
                row.addView(new EqBarsView(this, accent), eq);
                GradientDrawable glow = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{(accent & 0x00FFFFFF) | 0x66000000, 0x14FFFFFF});
                glow.setCornerRadius(dp(16));
                glow.setStroke(dp(1), accent);
                row.setBackground(glow);
            }

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(7);
            glassSheetBody.addView(row, rLp);
        }

        TextView sysBtn = makePillBtn("Open Phone System Dolby Atmos / Sound Settings", v -> {
            closeGlassSheet();
            try { startActivity(new Intent(Settings.ACTION_SOUND_SETTINGS)); } catch (Exception ignored) {}
        });
        sysBtn.setPadding(dp(14), dp(12), dp(14), dp(12));
        sysBtn.setBackground(pillBg(0x22FFFFFF, 16, 0x33FFFFFF));
        glassSheetBody.addView(sysBtn, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void showColorModeSheet() {
        openGlassSheet("GPU Picture & Color Modes");
        for (int i = 0; i < COLOR_NAMES.length; i++) {
            final int idx = i;
            boolean active = (colorModeIdx == i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(11), dp(14), dp(11));
            row.setBackground(pillBg(active ? 0x30FF0033 : 0x12FFFFFF, 16, active ? 0xFFFF0033 : 0x18FFFFFF));
            row.setOnClickListener(v -> {
                boolean surfaceChanged = (colorModeIdx == 0) != (idx == 0);
                colorModeIdx = idx;
                closeGlassSheet();
                attachVideoOutputSurface(surfaceChanged);
                refreshAllUI();
                showOsd("Picture: " + COLOR_NAMES[idx]);
            });

            LinearLayout col = new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
            TextView t1 = new TextView(this);
            t1.setText(COLOR_NAMES[i]); t1.setTextColor(active ? 0xFFFF4D6D : Color.WHITE); t1.setTextSize(13.5f); t1.setTypeface(null, Typeface.BOLD);
            TextView t2 = new TextView(this);
            t2.setText(COLOR_DESCS[i]); t2.setTextColor(0xAAFFFFFF); t2.setTextSize(11.5f);
            col.addView(t1); col.addView(t2);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (active) {
                TextView chk = new TextView(this);
                chk.setText("ON"); chk.setTextColor(Color.WHITE); chk.setTextSize(10f); chk.setTypeface(null, Typeface.BOLD);
                chk.setPadding(dp(9), dp(3), dp(9), dp(3)); chk.setBackground(pillBg(0xFFFF0033, 10, 0));
                row.addView(chk);
            }

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(7);
            glassSheetBody.addView(row, rLp);
        }
    }

    // =========================================================================
    // SUBTITLES & SYNCED LYRICS
    // =========================================================================
    private void showOnlineSubtitleDownloader() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL); box.setPadding(dp(18), dp(10), dp(18), dp(4));
        EditText queryEd = new EditText(this);
        queryEd.setText(cleanTitleForSearch(MainActivity.sharedTitle));
        queryEd.setHint("Movie / Show Name"); queryEd.setTextColor(Color.WHITE); queryEd.setHintTextColor(0xFF9CA3AF);
        box.addView(queryEd);
        EditText keyEd = new EditText(this);
        keyEd.setText(MainActivity.sharedOpenSubApiKey);
        keyEd.setHint("Free OpenSubtitles.com API Key"); keyEd.setTextColor(Color.WHITE); keyEd.setHintTextColor(0xFF9CA3AF);
        box.addView(keyEd);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Download Online Subtitles").setView(box)
                .setPositiveButton("Hindi + English", (d, w) -> {
                    String q = queryEd.getText().toString().trim(), k = keyEd.getText().toString().trim();
                    if (!k.isEmpty()) MainActivity.sharedOpenSubApiKey = k;
                    searchOpenSubtitlesAsync(q, "hi,en");
                })
                .setNeutralButton("Hindi Only", (d, w) -> {
                    String q = queryEd.getText().toString().trim(), k = keyEd.getText().toString().trim();
                    if (!k.isEmpty()) MainActivity.sharedOpenSubApiKey = k;
                    searchOpenSubtitlesAsync(q, "hi");
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void searchOpenSubtitlesAsync(String query, String langs) {
        if (query.isEmpty()) { showOsd("Enter a movie or video name"); return; }
        if (MainActivity.sharedOpenSubApiKey == null || MainActivity.sharedOpenSubApiKey.isEmpty()) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Free OpenSubtitles API Key Needed")
                    .setMessage("1. Create a free account at opensubtitles.com\n2. Go to Profile → API Consumers → Create Key\n3. Paste it in Settings → General → OpenSubtitles API Key.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        showOsd("Searching OpenSubtitles...");
        new Thread(() -> {
            List<String> labels = new ArrayList<>(); List<Integer> fileIds = new ArrayList<>(); String errMsg = null;
            try {
                String u = "https://api.opensubtitles.com/api/v1/subtitles?query=" + URLEncoder.encode(query, "UTF-8") + "&languages=" + URLEncoder.encode(langs, "UTF-8");
                HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
                c.setRequestProperty("Api-Key", MainActivity.sharedOpenSubApiKey);
                c.setRequestProperty("User-Agent", "CineGlassPro v19.0");
                c.setRequestProperty("Accept", "application/json");
                c.setConnectTimeout(8000); c.setReadTimeout(8000);
                if (c.getResponseCode() == 200) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder(); String ln; while ((ln = br.readLine()) != null) sb.append(ln); br.close();
                    JSONArray data = new JSONObject(sb.toString()).optJSONArray("data");
                    if (data != null) for (int i = 0; i < Math.min(data.length(), 15); i++) {
                        JSONObject attr = data.getJSONObject(i).optJSONObject("attributes");
                        if (attr == null) continue;
                        JSONArray files = attr.optJSONArray("files");
                        if (files == null || files.length() == 0) continue;
                        int fid = files.getJSONObject(0).optInt("file_id", 0);
                        String fn = files.getJSONObject(0).optString("file_name", attr.optString("release", "Subtitle"));
                        String lg = attr.optString("language", "").toUpperCase(Locale.ROOT);
                        if (fid > 0) { labels.add("[" + lg + "] " + fn); fileIds.add(fid); }
                    }
                } else errMsg = "OpenSubtitles HTTP " + c.getResponseCode();
                c.disconnect();
            } catch (Exception e) { errMsg = "Network error: " + e.getMessage(); }
            final String fErr = errMsg;
            runOnUiThread(() -> {
                if (fErr != null) { Toast.makeText(this, fErr, Toast.LENGTH_LONG).show(); return; }
                if (labels.isEmpty()) { showOsd("No subtitles found"); return; }
                new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Select Subtitle")
                        .setItems(labels.toArray(new String[0]), (d, which) -> downloadOpenSubtitleFile(fileIds.get(which), labels.get(which)))
                        .setNegativeButton("Cancel", null).show();
            });
        }).start();
    }

    private void downloadOpenSubtitleFile(int fileId, String label) {
        showOsd("Downloading subtitle...");
        new Thread(() -> {
            File savedFile = null; String err = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("https://api.opensubtitles.com/api/v1/download").openConnection();
                c.setRequestMethod("POST"); c.setDoOutput(true);
                c.setRequestProperty("Api-Key", MainActivity.sharedOpenSubApiKey);
                c.setRequestProperty("User-Agent", "CineGlassPro v19.0");
                c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("Accept", "application/json");
                try (OutputStream os = c.getOutputStream()) { os.write(("{\"file_id\":" + fileId + "}").getBytes("UTF-8")); }
                if (c.getResponseCode() == 200) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder(); String ln; while ((ln = br.readLine()) != null) sb.append(ln); br.close();
                    String link = new JSONObject(sb.toString()).optString("link", "");
                    if (!link.isEmpty()) {
                        File dir = new File(getCacheDir(), "subtitles"); if (!dir.exists()) dir.mkdirs();
                        File outF = new File(dir, "sub_" + fileId + ".srt");
                        HttpURLConnection dl = (HttpURLConnection) new URL(link).openConnection();
                        dl.setConnectTimeout(8000); dl.setReadTimeout(8000);
                        try (InputStream is = dl.getInputStream(); FileOutputStream fos = new FileOutputStream(outF)) {
                            byte[] buf = new byte[8192]; int n; while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
                        }
                        dl.disconnect(); savedFile = outF;
                    }
                } else err = "Download HTTP " + c.getResponseCode();
                c.disconnect();
            } catch (Exception e) { err = e.getMessage(); }
            final File fOut = savedFile; final String fErr = err;
            runOnUiThread(() -> {
                if (fOut != null && fOut.exists()) {
                    MainActivity.sharedExtSubUri = Uri.fromFile(fOut);
                    MainActivity.sharedExtSubMime = MimeTypes.APPLICATION_SUBRIP;
                    ExoPlayer ep = getPlayer(); long pos = ep != null ? Math.max(0L, ep.getCurrentPosition()) : 0L;
                    MainActivity.MediaPlaybackService svc = MainActivity.getService();
                    if (svc != null) svc.prepareCurrentMedia(pos);
                    showOsd("Subtitle Applied: " + label);
                } else Toast.makeText(this, "Download failed: " + (fErr != null ? fErr : "Error"), Toast.LENGTH_LONG).show();
            });
        }).start();
    }

    // ===== Tools: A-B repeat, screenshot, live caption =====
    private long loopA = -1, loopB = -1;
    private String loopMedia = "";
    private final Runnable loopTick = new Runnable() {
        @Override public void run() {
            ExoPlayer p = getPlayer();
            if (p == null || loopB < 0 || !loopMedia.equals(String.valueOf(MainActivity.sharedId))) { loopA = loopB = -1; return; }
            if (p.getCurrentPosition() >= loopB || p.getCurrentPosition() < loopA - 1500) p.seekTo(loopA);
            handler.postDelayed(this, 200);
        }
    };

    private void showTools() {
        String ab = loopA < 0 ? "A-B repeat: shuru (A) yahan" : loopB < 0 ? "A-B repeat: khatam (B) yahan" : "A-B repeat band karein";
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setItems(new String[]{ab, "Screenshot lein", "Live Caption (auto subtitle)", "Audio delay: " + MainActivity.audioDelayMs + " ms"}, (d, which) -> {
                    if (which == 0) markLoop();
                    else if (which == 1) takeScreenshot();
                    else if (which == 2) openLiveCaption();
                    else pickDelay();
                }).show();
    }

    private void pickDelay() {
        final int[] ms = {-1000, -500, -300, -200, -100, 0, 100, 200, 300, 500, 1000};
        String[] names = new String[ms.length];
        for (int i = 0; i < ms.length; i++) names[i] = ms[i] == 0 ? "Normal" : ms[i] > 0 ? "Awaaz " + ms[i] + " ms der se" : "Awaaz " + -ms[i] + " ms pehle";
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Audio delay")
                .setItems(names, (d, w) -> {
                    MainActivity.audioDelayMs = ms[w];
                    ExoPlayer p = getPlayer();
                    if (p != null) p.seekTo(p.getCurrentPosition());
                    showOsd(names[w]);
                }).show();
    }

    private void markLoop() {
        ExoPlayer p = getPlayer();
        if (p == null) return;
        if (!loopMedia.equals(String.valueOf(MainActivity.sharedId))) loopA = loopB = -1;
        if (loopA < 0) { loopA = p.getCurrentPosition(); loopMedia = String.valueOf(MainActivity.sharedId); showOsd("A set hua"); }
        else if (loopB < 0 && p.getCurrentPosition() > loopA + 1000) { loopB = p.getCurrentPosition(); handler.post(loopTick); showOsd("A-B repeat chalu"); }
        else { loopA = loopB = -1; handler.removeCallbacks(loopTick); showOsd("A-B repeat band"); }
    }

    private void takeScreenshot() {
        android.view.SurfaceView view = colorModeIdx == 0 ? surfaceView : textureView;
        if (view == null || view.getWidth() == 0) { showOsd("Video nahi mila"); return; }
        final android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(view.getWidth(), view.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        android.view.PixelCopy.request(view, bmp, result -> {
            if (result != android.view.PixelCopy.SUCCESS) { showOsd("Screenshot nahi ho paya"); return; }
            try {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put("_display_name", "CineGlass_" + System.currentTimeMillis() + ".jpg");
                v.put("mime_type", "image/jpeg");
                if (android.os.Build.VERSION.SDK_INT >= 29) v.put("relative_path", "Pictures/CineGlass");
                android.net.Uri u = getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                try (java.io.OutputStream out = getContentResolver().openOutputStream(u)) {
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, out);
                }
                showOsd("Screenshot Gallery me save hua");
            } catch (Exception e) {
                showOsd("Screenshot save nahi hua");
            }
        }, handler);
    }

    private void openLiveCaption() {
        try {
            startActivity(new android.content.Intent("com.android.settings.action.live_caption"));
        } catch (Exception e) {
            android.widget.Toast.makeText(this, "Volume button dabakar Live Caption icon dhoondhein", android.widget.Toast.LENGTH_LONG).show();
            startActivity(new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
        }
    }

    private String cleanTitleForSearch(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("\\.[a-zA-Z0-9]{2,4}$", "");
        // shuru ka track number ("01 - ", "12. ", "[3] ", "05 ") hatao; "3 Idiots" ya "1917" jaise naam rehne do
        s = s.replaceFirst("^\\s*(\\[\\d{1,3}\\]|\\d{1,3}(\\s*[.)_]|\\s+-|-(?=\\s))|0\\d\\s)[\\s.\\-]*(?=\\D)", "");
        s = s.replaceAll("(?i)(mix\\s*-|8k|4k|uhd|remastered|full\\s*video\\s*song|full\\s*movie|in\\s*hindi|official\\s*video|lyrical|hd|1080p|2160p|720p|web-?dl|bluray|x264|x265|hevc|dolby\\s*atmos|lossless|hi-?res|\\[.*?\\]|\\(.*?\\))", " ");
        s = s.replaceAll("[|•_\\-]+", " ").replaceAll("\\s+", " ").trim();
        return s.length() > 60 ? s.substring(0, 60).trim() : s;
    }

    private void fetchSyncedLyricsAuto(String rawTitle) {
        lastLyricsTrackId = MainActivity.sharedId;
        lyricLines.clear(); lyricViews.clear(); activeLyricIdx = -1;
        amLyricsContainer.removeAllViews(); amLyricsStatus.setText("Searching synced lyrics...");
        amLyricsContainer.addView(amLyricsStatus);
        final String query = cleanTitleForSearch(rawTitle);
        if (query.isEmpty()) { amLyricsStatus.setText("Tap 'Search / .lrc' above to search or load lyrics."); return; }
        new Thread(() -> {
            String lrcText = null, plainText = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("https://lrclib.net/api/search?q=" + URLEncoder.encode(query, "UTF-8")).openConnection();
                c.setRequestProperty("User-Agent", "CineGlassPro/19.0");
                c.setConnectTimeout(6000); c.setReadTimeout(6000);
                if (c.getResponseCode() == 200) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder(); String ln; while ((ln = br.readLine()) != null) sb.append(ln); br.close();
                    JSONArray arr = new JSONArray(sb.toString());
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        String sync = o.optString("syncedLyrics", "");
                        if (!sync.isEmpty() && !"null".equals(sync)) { lrcText = sync; break; }
                        if (plainText == null) { String pl = o.optString("plainLyrics", ""); if (!pl.isEmpty() && !"null".equals(pl)) plainText = pl; }
                    }
                }
                c.disconnect();
            } catch (Exception ignored) {}
            final String fLrc = lrcText, fPlain = plainText;
            runOnUiThread(() -> {
                if (fLrc != null) parseAndRenderLrc(fLrc);
                else if (fPlain != null) renderPlainLyrics(fPlain);
                else {
                    amLyricsContainer.removeAllViews();
                    amLyricsStatus.setText("Synced lyrics not found for:\n\"" + query + "\"\n\nTap 'Search / .lrc' above to search a shorter title or load a local .lrc file.");
                    amLyricsContainer.addView(amLyricsStatus);
                }
            });
        }).start();
    }

    private void parseAndRenderLrc(String lrc) {
        lyricLines.clear(); lyricViews.clear(); activeLyricIdx = -1; amLyricsContainer.removeAllViews();
        Pattern p = Pattern.compile("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?\\]");
        for (String rawLine : lrc.split("\\r?\\n")) {
            Matcher m = p.matcher(rawLine); List<Long> times = new ArrayList<>(); int lastEnd = 0;
            while (m.find()) {
                long min = Long.parseLong(m.group(1)), sec = Long.parseLong(m.group(2));
                String msStr = m.group(3); long ms = 0;
                if (msStr != null) {
                    if (msStr.length() == 1) ms = Long.parseLong(msStr) * 100;
                    else if (msStr.length() == 2) ms = Long.parseLong(msStr) * 10;
                    else ms = Long.parseLong(msStr);
                }
                times.add((min * 60 + sec) * 1000L + ms); lastEnd = m.end();
            }
            String txt = rawLine.substring(lastEnd).trim();
            if (!times.isEmpty() && !txt.isEmpty()) for (Long t : times) lyricLines.add(new LyricLine(t, txt));
        }
        Collections.sort(lyricLines, (a, b) -> Long.compare(a.timeMs, b.timeMs));
        if (lyricLines.isEmpty()) { renderPlainLyrics(lrc); return; }
        for (int i = 0; i < lyricLines.size(); i++) {
            final LyricLine ll = lyricLines.get(i);
            TextView tv = new TextView(this);
            tv.setText(ll.text); tv.setTextColor(0x55FFFFFF); tv.setTextSize(20f);
            tv.setTypeface(null, Typeface.BOLD); tv.setLineSpacing(dp(4), 1.05f); tv.setPadding(0, dp(11), 0, dp(11));
            tv.setOnClickListener(v -> { ExoPlayer ep = getPlayer(); if (ep != null) { ep.seekTo(ll.timeMs); ep.play(); } });
            lyricViews.add(tv); amLyricsContainer.addView(tv);
        }
    }

    private void renderPlainLyrics(String plain) {
        lyricLines.clear(); lyricViews.clear(); amLyricsContainer.removeAllViews();
        TextView tv = new TextView(this); tv.setText(plain); tv.setTextColor(0xDDFFFFFF); tv.setTextSize(19f);
        tv.setTypeface(null, Typeface.BOLD); tv.setLineSpacing(dp(8), 1.1f); amLyricsContainer.addView(tv);
    }

    private void highlightActiveLyric(long posMs) {
        if (amCenterMode != 1 || lyricLines.isEmpty()) return;
        int idx = -1;
        for (int i = 0; i < lyricLines.size(); i++) { if (lyricLines.get(i).timeMs <= posMs + 250) idx = i; else break; }
        if (idx == activeLyricIdx) return;
        if (activeLyricIdx >= 0 && activeLyricIdx < lyricViews.size()) {
            TextView old = lyricViews.get(activeLyricIdx); old.setTextColor(0x55FFFFFF); old.setTextSize(20f);
        }
        activeLyricIdx = idx;
        if (idx >= 0 && idx < lyricViews.size()) {
            TextView cur = lyricViews.get(idx); cur.setTextColor(Color.WHITE); cur.setTextSize(24f);
            amLyricsScroll.smoothScrollTo(0, Math.max(0, cur.getTop() - (amLyricsScroll.getHeight() / 3)));
        }
    }

    private void showLyricsOptionsDialog() {
        String[] opts = {"Search Online Synced Lyrics (Custom Name)", "Load Local .lrc / .srt File"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Synced Lyrics")
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        EditText ed = new EditText(this);
                        ed.setText(cleanTitleForSearch(MainActivity.sharedTitle)); ed.setTextColor(Color.WHITE);
                        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle("Enter Song Name").setView(ed)
                                .setPositiveButton("Search", (d2, w2) -> { lastLyricsTrackId = ""; fetchSyncedLyricsAuto(ed.getText().toString().trim()); })
                                .setNegativeButton("Cancel", null).show();
                    } else {
                        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        pick.addCategory(Intent.CATEGORY_OPENABLE); pick.setType("*/*");
                        startActivityForResult(pick, REQ_LRC_FILE);
                    }
                }).show();
    }

    // =========================================================================
    // REFRESH UI & DIALOGS
    // =========================================================================
    private void refreshAllUI() {
        ExoPlayer ep = getPlayer();
        boolean audioOnly = MainActivity.sharedAudioOnly;
        if (ep != null && (ep != boundPlayer || audioOnly != boundAudioOnly || (!audioOnly && boundSurfaceKind == 0))) {
            attachVideoOutputSurface(true);
        }
        boolean playing = ep != null && ep.isPlaying();
        Format vf = ep != null ? ep.getVideoFormat() : null;
        Format af = ep != null ? ep.getAudioFormat() : null;
        boolean hasVideoTrack = vf != null;

        videoRoot.setVisibility(audioOnly ? View.GONE : View.VISIBLE);
        amRoot.setVisibility(audioOnly ? View.VISIBLE : View.GONE);
        applySystemBars();

        int eff = MainActivity.resolveEffectiveFx(af, MainActivity.sharedFxMode);
        int effCol = FX_COLORS[Math.max(0, Math.min(FX_COLORS.length - 1, eff))];

        // Video Mode UI
        vTitleView.setText(MainActivity.sharedTitle);
        vPlayPauseBtn.setIconType(playing ? IC_PAUSE : IC_PLAY);
        vDecoderBtn.setText(MainActivity.sharedPreferFfmpeg ? "FFmpeg" : "HW+");
        vSpeedBtn.setText(MainActivity.sharedSpeed == 1f ? "1x" : MainActivity.sharedSpeed + "x");
        String[] shortFx = {"Auto", "Lossless", "Atmos", "Dolby", "AAC+", "Opus+", "Vocal", "Bass"};
        vSpatialBtn.setText(shortFx[Math.max(0, Math.min(shortFx.length - 1, MainActivity.sharedFxMode))]);
        vSpatialBtn.setTextColor(effCol);
        vColorBtn.setText(colorModeIdx == 0 ? "Color" : COLOR_NAMES[colorModeIdx].split(" ")[0] + " ✓");
        vColorBtn.setTextColor(colorModeIdx == 0 ? Color.WHITE : 0xFFFF4D6D);

        vSongBtn.setBackground(audioOnly ? pillBg(Color.WHITE, 18, 0) : null); vSongBtn.setTextColor(audioOnly ? Color.BLACK : 0xCCFFFFFF);
        vVideoBtn.setBackground(!audioOnly ? pillBg(Color.WHITE, 18, 0) : null); vVideoBtn.setTextColor(!audioOnly ? Color.BLACK : 0xCCFFFFFF);

        // Studio Music UI
        amBigTitle.setText(MainActivity.sharedTitle); amSmallTitle.setText(MainActivity.sharedTitle); amQueueTitle.setText(MainActivity.sharedTitle);
        amBigArtist.setText(MainActivity.sharedArtist); amSmallArtist.setText(MainActivity.sharedArtist); amQueueArtist.setText(MainActivity.sharedArtist);
        amPlayPauseBtn.setIconType(playing ? IC_PAUSE : IC_PLAY);
        amSongBtn.setBackground(pillBg(Color.WHITE, 18, 0)); amSongBtn.setTextColor(Color.BLACK);
        amVideoBtn.setBackground(null); amVideoBtn.setTextColor(0xCCFFFFFF);
        amModeToggleWrap.setVisibility(hasVideoTrack ? View.VISIBLE : View.GONE);
        amOutputTxt.setText("◎ " + detectOutputDeviceName());

        amSpatialTabBtn.setBackground(MainActivity.sharedFxMode != MainActivity.FX_AUTO ? pillBg((effCol & 0x00FFFFFF) | 0x33000000, 22, effCol) : null);
        amSpatialTabBtn.setIconColor(MainActivity.sharedFxMode != MainActivity.FX_AUTO ? effCol : Color.WHITE);

        Bitmap art = MainActivity.sharedArtwork;
        if (art != null) {
            amBigCover.setImageBitmap(art); amSmallCover.setImageBitmap(art); amQueueCover.setImageBitmap(art);
            updateStudioBackgroundFromArt(art);
        } else {
            amBigCover.setImageResource(android.R.drawable.ic_media_play);
            amSmallCover.setImageResource(android.R.drawable.ic_media_play);
            amQueueCover.setImageResource(android.R.drawable.ic_media_play);
        }

        String audioBadge = "∿ Lossless";
        String vidCodec = "MEDIA3";
        if (ep != null) {
            StringBuilder sb = new StringBuilder();
            if (vf != null && vf.height > 0) sb.append(vf.height >= 2160 ? "4K" : vf.height + "p");
            if (af != null && af.sampleMimeType != null) {
                String a = af.sampleMimeType.replace("audio/", "").toUpperCase(Locale.ROOT);
                if (a.equals("EAC3-JOC")) { a = "DOLBY ATMOS"; audioBadge = "◎ Dolby Atmos"; }
                else if (a.equals("EAC3")) { a = "DOLBY DIGITAL+"; audioBadge = "◎ Dolby Digital+"; }
                else if (a.equals("AC3")) { a = "DOLBY DIGITAL"; audioBadge = "◎ Dolby Digital"; }
                else if (a.contains("DTS")) { a = "DTS"; audioBadge = "◎ DTS Audio"; }
                else if (a.equals("FLAC") || a.equals("ALAC") || a.equals("RAW")) { audioBadge = "∿ Hi-Res Lossless"; }
                else if (a.equals("MP4A-LATM") || a.equals("AAC")) { a = "AAC"; audioBadge = "✦ AAC Studio"; }
                else if (a.equals("OPUS")) { audioBadge = "✦ Opus Clarity"; }
                else if (a.equals("MPEG")) { a = "MP3"; audioBadge = "✦ MP3 Clarity"; }
                if (sb.length() > 0) sb.append(" • ");
                sb.append(a);
                if (af.channelCount >= 6) sb.append(" 5.1");
            }
            if (sb.length() > 0) vidCodec = sb.toString();

            if (ep.getPlaybackState() == Player.STATE_READY && !MainActivity.sharedId.equals(lastBannerTrackId)) {
                lastBannerTrackId = MainActivity.sharedId;
                showGraphicalAudioBanner(MainActivity.sharedFxMode);
            }
        }
        if (MainActivity.sharedFxMode != MainActivity.FX_AUTO) {
            if (eff == MainActivity.FX_LOSSLESS) audioBadge = "∿ Hi-Res Lossless";
            else if (eff == MainActivity.FX_DOLBY_ATMOS) audioBadge = "◎ Dolby Atmos 3D";
            else if (eff == MainActivity.FX_DOLBY_DIGITAL) audioBadge = "🎬 Dolby Digital";
            else if (eff == MainActivity.FX_AAC_STUDIO) audioBadge = "✦ AAC Studio";
            else if (eff == MainActivity.FX_OPUS_UPSCALE) audioBadge = "✦ Opus / MP3 HD";
            else if (eff == MainActivity.FX_VOCAL_DIALOG) audioBadge = "🎙 Dialogue Clarity";
            else if (eff == MainActivity.FX_BASS_STUDIO) audioBadge = "🔊 Deep Bass Studio";
        }

        vCodecPill.setText(vidCodec);
        amQualityBadge.setText(audioBadge);
        amQualityBadge.setTextColor(effCol);

        if (audioOnly && amCenterMode == 1 && !MainActivity.sharedId.equals(lastLyricsTrackId)) fetchSyncedLyricsAuto(MainActivity.sharedTitle);
        if (audioOnly && amCenterMode == 2) renderContinuePlayingQueue(false);

        if (playing && !audioOnly) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        updatePipParamsIfChanged(playing, audioOnly);
    }

    private void switchAudioOnlyMode(boolean audioOnly) {
        MainActivity.sharedAudioOnly = audioOnly;
        if (audioOnly) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        else setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        attachVideoOutputSurface(true);
        MainActivity.MediaPlaybackService svc = MainActivity.getService();
        if (svc != null) svc.refreshNotification(false);
        refreshAllUI();
        showGraphicalAudioBanner(MainActivity.sharedFxMode);
    }

    private void showAudioTrackDialog() {
        ExoPlayer ep = getPlayer(); if (ep == null) return;
        Tracks tracks = ep.getCurrentTracks();
        List<String> labels = new ArrayList<>(); List<Tracks.Group> groups = new ArrayList<>(); List<Integer> idxs = new ArrayList<>();
        int checked = 0, num = 1;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                String lang = f.language != null ? new Locale(f.language).getDisplayLanguage() : "Track " + num;
                String lbl = (f.label != null && !f.label.isEmpty()) ? f.label : lang;
                String mime = f.sampleMimeType != null ? f.sampleMimeType.replace("audio/", "").toUpperCase(Locale.ROOT) : "";
                String ch = f.channelCount > 0 ? (f.channelCount + "ch") : "";
                if (g.isTrackSelected(i)) checked = labels.size();
                labels.add(lbl + " • " + mime + " " + ch); groups.add(g); idxs.add(i); num++;
            }
        }
        if (labels.isEmpty()) { showOsd("Single audio track"); return; }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Audio Track (Dual Audio / FFmpeg)")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                    TrackGroup tg = groups.get(which).getMediaTrackGroup();
                    ep.setTrackSelectionParameters(ep.getTrackSelectionParameters().buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                            .addOverride(new TrackSelectionOverride(tg, idxs.get(which))).build());
                    showOsd("Audio: " + labels.get(which).split("•")[0].trim()); d.dismiss();
                }).setNegativeButton("Cancel", null).show();
    }

    private void showSubtitleDialog() {
        ExoPlayer ep = getPlayer(); if (ep == null) return;
        Tracks tracks = ep.getCurrentTracks();
        List<String> labels = new ArrayList<>(); List<Tracks.Group> groups = new ArrayList<>(); List<Integer> idxs = new ArrayList<>();
        labels.add("Off (Disable Subtitles)"); groups.add(null); idxs.add(-1);
        int checked = 0, num = 1;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_TEXT) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                String lang = f.language != null ? new Locale(f.language).getDisplayLanguage() : "Subtitle " + num;
                String lbl = (f.label != null && !f.label.isEmpty()) ? f.label : lang;
                if (g.isTrackSelected(i)) checked = labels.size();
                labels.add(lbl); groups.add(g); idxs.add(i); num++;
            }
        }
        final int idxOnline = labels.size(); labels.add("Download Online Subtitles (Hindi / English)");
        final int idxLocal = labels.size(); labels.add("+ Load Local .srt / .vtt File");
        final int idxSize = labels.size(); labels.add("Aa Subtitle Font Size");

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Subtitles (Embedded + Online)")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                    d.dismiss();
                    if (which == idxOnline) showOnlineSubtitleDownloader();
                    else if (which == idxLocal) {
                        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        pick.addCategory(Intent.CATEGORY_OPENABLE); pick.setType("*/*");
                        startActivityForResult(pick, REQ_SUBTITLE);
                    } else if (which == idxSize) {
                        String[] szNames = {"Small", "Normal", "Large", "Extra Large"};
                        float[] szVals = {0.042f, 0.0533f, 0.068f, 0.085f};
                        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle("Subtitle Font Size")
                                .setItems(szNames, (d2, w2) -> { subSizeFraction = szVals[w2]; subtitleView.setFractionalTextSize(subSizeFraction); showOsd("Size: " + szNames[w2]); }).show();
                    } else if (which == 0) {
                        ep.setTrackSelectionParameters(ep.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
                        showOsd("Subtitles: Off");
                    } else {
                        TrackGroup tg = groups.get(which).getMediaTrackGroup();
                        ep.setTrackSelectionParameters(ep.getTrackSelectionParameters().buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                .addOverride(new TrackSelectionOverride(tg, idxs.get(which))).build());
                        showOsd("Subtitle: " + labels.get(which));
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void showSpeedDialog() {
        final float[] speeds = {0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f};
        String[] labels = {"0.25x", "0.5x", "0.75x", "1x (Normal)", "1.25x", "1.5x", "2x", "3x", "4x"};
        int checked = 3;
        for (int i = 0; i < speeds.length; i++) if (Math.abs(speeds[i] - MainActivity.sharedSpeed) < 0.01f) checked = i;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Playback Speed")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    MainActivity.sharedSpeed = speeds[which];
                    ExoPlayer ep = getPlayer(); if (ep != null) ep.setPlaybackParameters(new PlaybackParameters(MainActivity.sharedSpeed));
                    vSpeedBtn.setText(MainActivity.sharedSpeed == 1f ? "1x" : MainActivity.sharedSpeed + "x");
                    showOsd("Speed: " + labels[which]); d.dismiss();
                }).show();
    }

    private void showMoreMenuDialog() {
        ExoPlayer ep = getPlayer();
        boolean rep = MainActivity.sharedRepeatMode == Player.REPEAT_MODE_ONE;
        String[] opts = {
                "Audio Format Studio (" + FX_TITLES[MainActivity.sharedFxMode] + ")",
                "Picture & Color Mode (" + COLOR_NAMES[colorModeIdx] + ")",
                "Download Online Subtitles",
                "Audio Boost (" + volPct + "%)",
                "Video Quality (HLS/DASH)",
                "Repeat One: " + (rep ? "ON" : "OFF"),
                "Background Play: " + (MainActivity.sharedBgPlay ? "ON" : "OFF"),
                "Sleep Timer",
                "Decoder: " + (MainActivity.sharedPreferFfmpeg ? "FFmpeg Prefer" : "HW+ Auto FFmpeg"),
                "Codec & Stream Info"
        };
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("CineGlass Pro v19 Settings")
                .setItems(opts, (d, which) -> {
                    switch (which) {
                        case 0: showAudioStudioSheet(); break;
                        case 1: showColorModeSheet(); break;
                        case 2: showOnlineSubtitleDownloader(); break;
                        case 3:
                            volPct = volPct < 150 ? 150 : (volPct < 200 ? 200 : 100);
                            applyVolumeLevel(volPct); showOsd("Audio Boost: " + volPct + "%"); break;
                        case 4: showVideoQualityDialog(); break;
                        case 5:
                            MainActivity.sharedRepeatMode = rep ? Player.REPEAT_MODE_OFF : Player.REPEAT_MODE_ONE;
                            if (ep != null) ep.setRepeatMode(MainActivity.sharedRepeatMode);
                            refreshQueuePills(); showOsd("Repeat One: " + (!rep ? "ON" : "OFF")); break;
                        case 6:
                            MainActivity.sharedBgPlay = !MainActivity.sharedBgPlay;
                            showOsd("Background Play: " + (MainActivity.sharedBgPlay ? "ON" : "OFF")); break;
                        case 7: showSleepDialog(); break;
                        case 8: toggleDecoderMode(); break;
                        case 9: showCodecInfoDialog(); break;
                    }
                }).show();
    }

    private void showVideoQualityDialog() {
        ExoPlayer ep = getPlayer(); if (ep == null) return;
        Tracks tracks = ep.getCurrentTracks();
        List<String> labels = new ArrayList<>(); List<Tracks.Group> groups = new ArrayList<>(); List<Integer> idxs = new ArrayList<>();
        labels.add("Auto (Recommended)"); groups.add(null); idxs.add(-1);
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                if (f.height > 0) {
                    String br = f.bitrate > 0 ? String.format(Locale.US, " • %.1f Mbps", f.bitrate / 1_000_000f) : "";
                    labels.add(f.height + "p" + br + (g.isTrackSelected(i) ? " ✓" : ""));
                    groups.add(g); idxs.add(i);
                }
            }
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Video Quality")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    TrackSelectionParameters.Builder b = ep.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO);
                    if (which > 0) b.addOverride(new TrackSelectionOverride(groups.get(which).getMediaTrackGroup(), idxs.get(which)));
                    ep.setTrackSelectionParameters(b.build()); showOsd("Quality: " + labels.get(which));
                }).show();
    }

    private void showSleepDialog() {
        String[] labels = {"Off", "10 min", "15 min", "30 min", "60 min", "End of Track"};
        int[] mins = {0, 10, 15, 30, 60, -1};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Sleep Timer")
                .setItems(labels, (d, which) -> {
                    MainActivity.MediaPlaybackService svc = MainActivity.getService();
                    if (svc != null) svc.setSleepTimer(mins[which]);
                    showOsd("Sleep Timer: " + labels[which]);
                }).show();
    }

    private void showCodecInfoDialog() {
        ExoPlayer ep = getPlayer(); if (ep == null) return;
        Format vf = ep.getVideoFormat(), af = ep.getAudioFormat();
        String fpsStr = (vf != null && vf.frameRate > 0) ? (Math.round(vf.frameRate) + "fps") : "Auto";
        String surfStr = (colorModeIdx == 0) ? "SurfaceView (0-Copy HW Overlay)" : "TextureView GPU LayerPaint (" + COLOR_NAMES[colorModeIdx] + ")";
        int eff = MainActivity.resolveEffectiveFx(af, MainActivity.sharedFxMode);
        String info = "Engine: Media3 ExoPlayer + Jellyfin FFmpeg\n"
                + "Render Pipeline: " + surfStr + "\n"
                + "Decoder: " + (MainActivity.sharedPreferFfmpeg ? "FFmpeg Prefer" : "HW+ Auto FFmpeg") + "\n"
                + "Audio Profile: " + FX_TITLES[MainActivity.sharedFxMode]
                + (MainActivity.sharedFxMode == MainActivity.FX_AUTO ? " -> " + FX_TITLES[eff] : "") + "\n\n"
                + "Video: " + (vf != null ? (vf.width + "x" + vf.height + " @ " + fpsStr + "\nCodec: " + vf.sampleMimeType) : "Audio Only") + "\n\n"
                + "Audio: " + (af != null ? (af.sampleMimeType + " • " + af.channelCount + "ch • " + af.sampleRate + " Hz"
                + (af.bitrate > 0 ? " • " + (af.bitrate / 1000) + " kbps" : "")) : "None") + "\n"
                + "Volume / Boost: " + volPct + "%";
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Media & Codec Info").setMessage(info).setPositiveButton("OK", null).show();
    }

    private void toggleDecoderMode() {
        ExoPlayer ep = getPlayer(); long pos = ep != null ? Math.max(0L, ep.getCurrentPosition()) : 0L;
        MainActivity.sharedPreferFfmpeg = !MainActivity.sharedPreferFfmpeg;
        MainActivity.MediaPlaybackService svc = MainActivity.getService();
        if (svc != null) { svc.rebuildPlayer(pos); attachVideoOutputSurface(true); }
        showOsd(MainActivity.sharedPreferFfmpeg ? "Decoder: FFmpeg Prefer" : "Decoder: HW+ Auto");
    }

    private void cycleFitMode() {
        fitMode = (fitMode + 1) % FIT_NAMES.length; zoomScale = 1f;
        vFitBtn.setText(fitMode == 0 ? "Fit" : FIT_NAMES[fitMode].split(" ")[0]);
        updateVideoTransform(); showOsd(FIT_NAMES[fitMode]);
    }

    private void toggleOrientation() {
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        setRequestedOrientation(land ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    // =========================================================================
    // GESTURES & ZERO-JANK PROGRESS LOOP
    // =========================================================================
    private void setupVideoGestures() {
        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                if (isLocked || MainActivity.sharedAudioOnly) return false;
                zoomScale = Math.max(0.5f, Math.min(3.5f, zoomScale * d.getScaleFactor()));
                updateVideoTransform(); showOsd("Zoom: " + Math.round(zoomScale * 100) + "%"); return true;
            }
        });

        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { if (isLocked) { showUnlockBtn(); return true; } setControlsVisible(!controlsVisible); return true; }
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (isLocked || getPlayer() == null) return true;
                float rel = e.getX() / Math.max(1f, videoRoot.getWidth());
                if (rel < 0.35f) skipBy(-MainActivity.sharedSkipSec);
                else if (rel > 0.65f) skipBy(MainActivity.sharedSkipSec);
                else MainActivity.sendServiceCmd(NativePlayerActivity.this, "toggle");
                return true;
            }
            @Override
            public void onLongPress(MotionEvent e) {
                ExoPlayer ep = getPlayer();
                if (isLocked || ep == null || !ep.isPlaying() || swipeMode != 0) return;
                swipeMode = 3; speedBeforeHold = MainActivity.sharedSpeed;
                ep.setPlaybackParameters(new PlaybackParameters(2.0f)); showOsd("2x Speed (Hold)");
            }
        });

        videoRoot.setOnTouchListener((v, e) -> {
            if (inPipMode || MainActivity.sharedAudioOnly) return false;
            scaleDetector.onTouchEvent(e); if (scaleDetector.isInProgress()) return true;
            gestureDetector.onTouchEvent(e); if (isLocked) return true;

            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    swipeMode = 0; swipeStartY = e.getY(); readHardwareState();
                    swipeStartVal = e.getX() < videoRoot.getWidth() / 2f ? brightPct : volPct; break;
                case MotionEvent.ACTION_MOVE:
                    if (e.getPointerCount() == 1 && swipeMode != 3) {
                        float dy = swipeStartY - e.getY();
                        if (swipeMode == 0 && Math.abs(dy) > dp(22)) swipeMode = e.getX() < videoRoot.getWidth() / 2f ? 1 : 2;
                        if (swipeMode == 1) {
                            int b = Math.max(2, Math.min(100, swipeStartVal + Math.round((dy / Math.max(1f, videoRoot.getHeight())) * 130f)));
                            applyBrightnessLevel(b); showHud(brightHud, brightFill, brightValTxt, b, 100);
                        } else if (swipeMode == 2) {
                            int vol = Math.max(0, Math.min(200, swipeStartVal + Math.round((dy / Math.max(1f, videoRoot.getHeight())) * 180f)));
                            applyVolumeLevel(vol); showHud(volHud, volFill, volValTxt, vol, 200);
                        }
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    ExoPlayer ep = getPlayer();
                    if (swipeMode == 3 && ep != null) { ep.setPlaybackParameters(new PlaybackParameters(speedBeforeHold)); showOsd("Speed: " + speedBeforeHold + "x"); }
                    brightHud.setVisibility(View.GONE); volHud.setVisibility(View.GONE); swipeMode = 0; break;
            }
            return true;
        });
    }

    private void showHud(LinearLayout hud, View fill, TextView txt, int val, int max) {
        hud.setVisibility(View.VISIBLE); txt.setText(val + "%");
        ViewGroup parent = (ViewGroup) fill.getParent();
        int trackH = parent.getHeight() > 0 ? parent.getHeight() : dp(120);
        ViewGroup.LayoutParams lp = fill.getLayoutParams();
        lp.height = Math.max(dp(4), Math.round((Math.min(val, max) / (float) max) * trackH));
        fill.setLayoutParams(lp);
    }

    private void applyBrightnessLevel(int pct) {
        brightPct = Math.max(2, Math.min(100, pct));
        WindowManager.LayoutParams p = getWindow().getAttributes(); p.screenBrightness = brightPct / 100f; getWindow().setAttributes(p);
    }

    private void applyVolumeLevel(int pct) {
        volPct = Math.max(0, Math.min(200, pct)); MainActivity.sharedVolBoostPct = volPct;
        if (audioManager != null) {
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(0, Math.min(max, Math.round((Math.min(100, volPct) / 100f) * max))), 0);
        }
        if (amVolBar != null && !amVolBar.isPressed()) amVolBar.setProgress(Math.min(150, volPct));
        MainActivity.MediaPlaybackService svc = MainActivity.getService();
        if (svc != null) svc.applyAudioEffects();
    }

    private void skipBy(int sec) {
        ExoPlayer ep = getPlayer(); if (ep == null) return;
        long dur = ep.getDuration(), pos = Math.max(0L, ep.getCurrentPosition() + sec * 1000L);
        if (dur > 0) pos = Math.min(dur, pos);
        ep.seekTo(pos);
        accumSkip = (accumSkip != 0 && ((accumSkip > 0) == (sec > 0))) ? accumSkip + sec : sec;
        showOsd((accumSkip > 0 ? "+" : "") + accumSkip + "s");
        handler.removeCallbacks(resetAccumSkip); handler.postDelayed(resetAccumSkip, 700);
    }

    private void setControlsVisible(boolean vis) {
        controlsVisible = vis; videoOverlay.setVisibility(vis ? View.VISIBLE : View.GONE);
        if (vis) { updateProgressAndLyrics(); scheduleHideControls(); } else handler.removeCallbacks(hideControlsRun);
    }

    private void scheduleHideControls() {
        handler.removeCallbacks(hideControlsRun);
        ExoPlayer ep = getPlayer();
        if (ep != null && ep.isPlaying() && !isSeekingVideo && !MainActivity.sharedAudioOnly) handler.postDelayed(hideControlsRun, 3600);
    }

    private void lockScreen() { isLocked = true; unlockTaps = 0; setControlsVisible(false); showUnlockBtn(); showOsd("Screen Locked"); }
    private void showUnlockBtn() { unlockBtn.setVisibility(View.VISIBLE); handler.removeCallbacks(hideUnlockRun); handler.postDelayed(hideUnlockRun, 3000); }
    private void handleUnlockTap() {
        unlockTaps++;
        if (unlockTaps >= 2) { isLocked = false; unlockTaps = 0; unlockBtn.setVisibility(View.GONE); setControlsVisible(true); showOsd("Unlocked"); }
        else {
            unlockBtn.setText("Tap again to Unlock");
            handler.removeCallbacks(hideUnlockRun);
            handler.postDelayed(() -> { unlockTaps = 0; unlockBtn.setText("Double-Tap to Unlock"); unlockBtn.setVisibility(View.GONE); }, 1300);
        }
    }

    private void showOsd(String msg) { osdView.setText(msg); osdView.setVisibility(View.VISIBLE); handler.removeCallbacks(hideOsdRun); handler.postDelayed(hideOsdRun, 1000); }

    private void updateProgressAndLyrics() {
        ExoPlayer ep = getPlayer(); if (ep == null) return;
        boolean audioOnly = MainActivity.sharedAudioOnly;
        int spinVis = (!audioOnly && ep.getPlaybackState() == Player.STATE_BUFFERING) ? View.VISIBLE : View.GONE;
        if (loadingSpinner.getVisibility() != spinVis) loadingSpinner.setVisibility(spinVis);

        if (!audioOnly && (!controlsVisible || inPipMode)) return;

        long dur = ep.getDuration(), pos = Math.max(0L, ep.getCurrentPosition()), buf = Math.max(0L, ep.getBufferedPosition());
        if (dur > 0) {
            int permille = (int) ((pos * 1000L) / dur);
            if (!audioOnly && !isSeekingVideo) {
                vTimeCur.setText(fmtTime(pos)); vTimeDur.setText(fmtTime(dur));
                vSeekBar.setProgress(permille); vSeekBar.setSecondaryProgress((int) ((buf * 1000L) / dur));
            } else if (audioOnly && !isSeekingAudio) {
                amTimeCur.setText(fmtTime(pos)); amTimeRem.setText("-" + fmtTime(Math.max(0L, dur - pos)));
                amSeekBar.setProgress(permille);
            }
        }
        if (audioOnly) highlightActiveLyric(pos);
    }

    private String fmtTime(long ms) {
        if (ms <= 0) return "0:00";
        long s = ms / 1000L, h = s / 3600L, m = (s % 3600L) / 60L, sec = s % 60L;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec) : String.format(Locale.US, "%d:%02d", m, sec);
    }

    private PictureInPictureParams buildPipParams() {
        if (Build.VERSION.SDK_INT < 26) return null;
        int w = MainActivity.sharedVideoW > 0 ? MainActivity.sharedVideoW : 16, h = MainActivity.sharedVideoH > 0 ? MainActivity.sharedVideoH : 9;
        float ratio = (float) w / (float) h;
        if (ratio < 0.42f) { w = 42; h = 100; } else if (ratio > 2.38f) { w = 238; h = 100; }
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder().setAspectRatio(new Rational(w, h));
        ExoPlayer ep = getPlayer(); boolean playing = ep != null && ep.isPlaying();
        List<RemoteAction> acts = new ArrayList<>();
        acts.add(makePipAction(android.R.drawable.ic_media_previous, "Prev", "prev", 201));
        acts.add(makePipAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, playing ? "Pause" : "Play", "toggle", 202));
        acts.add(makePipAction(android.R.drawable.ic_media_next, "Next", "next", 203));
        b.setActions(acts);
        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(playing && !MainActivity.sharedAudioOnly && MainActivity.sharedAutoPip);
            b.setSeamlessResizeEnabled(true);
        }
        return b.build();
    }

    private RemoteAction makePipAction(int iconRes, String label, String cmd, int req) {
        Intent i = new Intent(ACTION_PIP_CMD); i.setPackage(getPackageName()); i.putExtra(MainActivity.EXTRA_CMD, cmd);
        int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return new RemoteAction(Icon.createWithResource(this, iconRes), label, label, PendingIntent.getBroadcast(this, req, i, f));
    }

    private void updatePipParamsIfChanged(boolean playing, boolean audioOnly) {
        if (Build.VERSION.SDK_INT < 26) return;
        String key = playing + "|" + audioOnly + "|" + MainActivity.sharedVideoW + "x" + MainActivity.sharedVideoH + "|" + MainActivity.sharedAutoPip;
        if (key.equals(lastPipKey)) return;
        lastPipKey = key;
        try {
            if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                PictureInPictureParams p = buildPipParams(); if (p != null) setPictureInPictureParams(p);
            }
        } catch (Exception ignored) {}
    }

    private void triggerPiP() {
        if (MainActivity.sharedAudioOnly) { moveTaskToBack(true); return; }
        if (Build.VERSION.SDK_INT < 26) { Toast.makeText(this, "PiP requires Android 8.0+", Toast.LENGTH_SHORT).show(); return; }
        try { PictureInPictureParams p = buildPipParams(); if (p != null) enterPictureInPictureMode(p); }
        catch (Exception e) { Toast.makeText(this, "Enable PiP in App Settings", Toast.LENGTH_SHORT).show(); }
    }

    private void minimizeAndKeepPlaying() {
        if (!MainActivity.sharedBgPlay && !MainActivity.sharedAudioOnly) MainActivity.sendServiceCmd(this, "pause");
        MainActivity.notifyWebState(true);
        finish();
    }

    @Override public void onEngineStateChanged() { refreshAllUI(); }
    @Override public void onEngineVideoSize(int w, int h, float ratio) { updateVideoTransform(); lastPipKey = ""; updatePipParamsIfChanged(getPlayer() != null && getPlayer().isPlaying(), MainActivity.sharedAudioOnly); }
    @Override public void onEngineCues(CueGroup cues) { subtitleView.setCues(cues.cues); }
    @Override public void onEngineError(String message, boolean retriedFfmpeg) {
        if (retriedFfmpeg) showOsd("Retrying with FFmpeg Decoder...");
        else Toast.makeText(this, "Playback error: " + message, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        ExoPlayer ep = getPlayer();
        if (ep != null && ep.isPlaying() && !MainActivity.sharedAudioOnly && MainActivity.sharedAutoPip) {
            if (Build.VERSION.SDK_INT >= 26 && Build.VERSION.SDK_INT < 31) triggerPiP();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPip, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPip, newConfig);
        inPipMode = isInPip; if (!isInPip) exitedPipRecently = true;
        videoOverlay.setVisibility(isInPip ? View.GONE : (controlsVisible ? View.VISIBLE : View.GONE));
        osdView.setVisibility(View.GONE);
        if (isInPip) { closeGlassSheet(); hideAudioBanner(); }
        applySystemBars();
    }

    @Override
    protected void onResume() {
        super.onResume(); exitedPipRecently = false;
        MainActivity.setUiListener(this);
        attachVideoOutputSurface(false);
        refreshAllUI();
    }

    @Override
    protected void onPause() {
        super.onPause();
        ExoPlayer ep = getPlayer();
        if (!inPipMode && !MainActivity.sharedBgPlay && !MainActivity.sharedAudioOnly && ep != null && ep.isPlaying()) ep.pause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (exitedPipRecently && !inPipMode && !MainActivity.sharedAudioOnly && !MainActivity.sharedBgPlay) {
            exitedPipRecently = false; ExoPlayer ep = getPlayer(); if (ep != null) ep.pause();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_SUBTITLE) {
            MainActivity.sharedExtSubUri = uri;
            String s = uri.toString().toLowerCase(Locale.ROOT);
            MainActivity.sharedExtSubMime = s.endsWith(".vtt") ? MimeTypes.TEXT_VTT : MimeTypes.APPLICATION_SUBRIP;
            ExoPlayer ep = getPlayer(); long pos = ep != null ? Math.max(0L, ep.getCurrentPosition()) : 0L;
            MainActivity.MediaPlaybackService svc = MainActivity.getService();
            if (svc != null) svc.prepareCurrentMedia(pos);
            showOsd("Subtitle Loaded");
        } else if (req == REQ_LRC_FILE) {
            try (InputStream is = getContentResolver().openInputStream(uri);
                 BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"))) {
                StringBuilder sb = new StringBuilder(); String ln; while ((ln = br.readLine()) != null) sb.append(ln).append('\n');
                parseAndRenderLrc(sb.toString()); showOsd("Synced Lyrics Loaded");
            } catch (Exception e) { showOsd("Failed to read .lrc file"); }
        }
    }

    @Override
    public void onBackPressed() {
        if (glassSheetBackdrop != null && glassSheetBackdrop.getVisibility() == View.VISIBLE) { closeGlassSheet(); return; }
        if (isLocked) { showUnlockBtn(); return; }
        if (MainActivity.sharedAudioOnly && amCenterMode != 0) { setAmCenterMode(0); return; }
        minimizeAndKeepPlaying();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        thumbPool.shutdownNow();
        if (receiverRegistered) { try { unregisterReceiver(pipReceiver); } catch (Exception ignored) {} receiverRegistered = false; }
        MainActivity.clearUiListener(this);
        clearMountedSurface(getPlayer());
        MainActivity.notifyWebState(true);
        super.onDestroy();
    }
}
