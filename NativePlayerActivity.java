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
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.net.Uri;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Rational;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

// CineGlass Pro v16 — Dual-Mode Native Media3 + FFmpeg Player:
// 1. Zero-Copy SurfaceView (Standard 4K60) + True OpenGL ES 2.0 / GLSL Shader Surface (Vivid P3, HDR, 4K Sharpen)
// 2. Studio Music Portrait Player + Live Synced Lyrics (LRCLIB + Local .lrc)
// 3. Auto Online Subtitle Downloader (OpenSubtitles v1 REST API) + Embedded/External Subtitles + Font Size
// 4. Spatial 3D Surround / Theater / Dialogue Boost / 200% Boost + PiP + Service-Owned Background Play
public class NativePlayerActivity extends Activity implements MainActivity.PlayerUiListener {
    public static final String EXTRA_ATTACH_EXISTING = "attachExisting";

    private static final int REQ_SUBTITLE = 301;
    private static final int REQ_LRC_FILE = 302;
    private static final String ACTION_PIP_CMD = "com.cineglass.player.NATIVE_PIP_CMD";

    private AudioManager audioManager;

    private int fitMode = 0; // 0:Fit, 1:Fill/Crop, 2:Stretch, 3:16:9, 4:4:3
    private final String[] FIT_NAMES = {"Fit to Screen", "Fill / Crop", "Stretch", "16:9", "4:3"};
    private float zoomScale = 1f;
    private int colorModeIdx = 0;
    private final String[] COLOR_NAMES = {
            "Standard (0-Copy 60fps)",
            "Vivid P3 Pro (GLSL)",
            "Cinema HDR (GLSL)",
            "Ultra Sharp 4K (GLSL)",
            "Theater Reference (GLSL)",
            "Warm Natural (GLSL)",
            "Cool Crisp (GLSL)",
            "Night Eye Care (GLSL)",
            "High Contrast (GLSL)",
            "Noir B&W (GLSL)"
    };
    private final String[] FX_NAMES = {
            "Lossless Direct (Off)",
            "Spatial 3D Surround",
            "Theater Digital Surround",
            "Dialogue Boost",
            "Deep Bass Studio"
    };

    private boolean isLocked = false;
    private int unlockTaps = 0;
    private boolean controlsVisible = true;
    private boolean isSeekingVideo = false;
    private boolean isSeekingAudio = false;
    private boolean inPipMode = false;
    private boolean exitedPipRecently = false;
    private boolean lyricsVisible = false;
    private int brightPct = 70;
    private int volPct = 100;
    private float subSizeFraction = 0.0533f;
    private boolean receiverRegistered = false;
    private String lastLyricsTrackId = "";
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
    private SurfaceView surfaceView;
    private GLVideoView glVideoView;
    private SubtitleView subtitleView;
    private ProgressBar loadingSpinner;
    private FrameLayout videoOverlay;
    private TextView vTitleView, vCodecPill, vTimeCur, vTimeDur, vSpeedBtn, vFitBtn, vDecoderBtn, vSpatialBtn, osdView, unlockBtn;
    private Button vSongBtn, vVideoBtn, vPlayPauseBtn;
    private SeekBar vSeekBar;
    private LinearLayout brightHud, volHud;
    private View brightFill, volFill;
    private TextView brightValTxt, volValTxt;

    // Studio Music Portrait Mode Views
    private LinearLayout amRoot;
    private LinearLayout amArtSection, amLyricsSection, amLyricsContainer;
    private ScrollView amLyricsScroll;
    private ImageView amBigCover, amSmallCover;
    private TextView amBigTitle, amBigArtist, amSmallTitle, amSmallArtist;
    private TextView amTimeCur, amTimeRem, amQualityBadge, amLyricsStatus;
    private Button amSongBtn, amVideoBtn, amPlayPauseBtn;
    private TextView amLyricsTabBtn, amSpatialTabBtn;
    private LinearLayout amModeToggleWrap;
    private SeekBar amSeekBar, amVolBar;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideControlsRun = () -> setControlsVisible(false);
    private final Runnable hideOsdRun = () -> { if (osdView != null) osdView.setVisibility(View.GONE); };
    private final Runnable hideUnlockRun = () -> { if (unlockBtn != null) unlockBtn.setVisibility(View.GONE); unlockTaps = 0; };
    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            updateProgressAndLyrics();
            handler.postDelayed(this, 300);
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
    // TRUE OPENGL ES 2.0 / GLSL CUSTOM GPU VIDEO SHADER VIEW (ZERO-COPY 60FPS)
    // =========================================================================
    public interface OnGlSurfaceReady {
        void onSurfaceCreated(Surface surface);
    }

    static class GLVideoView extends GLSurfaceView implements GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {
        private static final String VERTEX_SHADER =
                "attribute vec4 aPos;\n" +
                "attribute vec4 aTex;\n" +
                "uniform mat4 uTexMat;\n" +
                "varying vec2 vTex;\n" +
                "void main() {\n" +
                "  gl_Position = aPos;\n" +
                "  vTex = (uTexMat * aTex).xy;\n" +
                "}\n";

        private static final String FRAGMENT_SHADER =
                "#extension GL_OES_EGL_image_external : require\n" +
                "precision mediump float;\n" +
                "varying vec2 vTex;\n" +
                "uniform samplerExternalOES sTex;\n" +
                "uniform int uMode;\n" +
                "uniform vec2 uTexel;\n" +
                "vec3 applyVibrance(vec3 c, float vib) {\n" +
                "  float mx = max(c.r, max(c.g, c.b));\n" +
                "  float avg = (c.r + c.g + c.b) / 3.0;\n" +
                "  float amt = (abs(mx - avg) * 2.0) * vib;\n" +
                "  // Protect skin-tone reds while making greens & blues vivid\n" +
                "  float skinMask = clamp((c.r - max(c.g, c.b)) * 3.0, 0.0, 1.0);\n" +
                "  amt *= (1.0 - skinMask * 0.65);\n" +
                "  return mix(c, vec3(mx), -amt);\n" +
                "}\n" +
                "void main() {\n" +
                "  vec4 px = texture2D(sTex, vTex);\n" +
                "  vec3 c = px.rgb;\n" +
                "  if (uMode == 1) {\n" +
                "    // Vivid P3 Pro: skin-safe vibrance + subtle micro-contrast\n" +
                "    c = applyVibrance(c, 0.36);\n" +
                "    c = (c - 0.5) * 1.07 + 0.508;\n" +
                "  } else if (uMode == 2) {\n" +
                "    // Cinema HDR: filmic S-curve tone mapping + rich shadows\n" +
                "    c = applyVibrance(c, 0.24);\n" +
                "    vec3 sCurve = c * c * (3.0 - 2.0 * c);\n" +
                "    c = mix(c, sCurve, 0.38);\n" +
                "    c = (c - 0.5) * 1.08 + 0.505;\n" +
                "  } else if (uMode == 3) {\n" +
                "    // Ultra Sharp 4K: 5-tap GPU Unsharp Mask\n" +
                "    vec3 blur = (texture2D(sTex, vTex + vec2(uTexel.x, 0.0)).rgb\n" +
                "               + texture2D(sTex, vTex - vec2(uTexel.x, 0.0)).rgb\n" +
                "               + texture2D(sTex, vTex + vec2(0.0, uTexel.y)).rgb\n" +
                "               + texture2D(sTex, vTex - vec2(0.0, uTexel.y)).rgb) * 0.25;\n" +
                "    c = c + (c - blur) * 0.65;\n" +
                "    c = applyVibrance(c, 0.16);\n" +
                "  } else if (uMode == 4) {\n" +
                "    // Theater Reference\n" +
                "    c = (c - 0.5) * 1.12 + 0.485;\n" +
                "    c = applyVibrance(c, 0.12);\n" +
                "  } else if (uMode == 5) {\n" +
                "    // Warm Natural\n" +
                "    c *= vec3(1.06, 1.01, 0.90);\n" +
                "  } else if (uMode == 6) {\n" +
                "    // Cool Crisp\n" +
                "    c *= vec3(0.94, 1.02, 1.10);\n" +
                "    c = (c - 0.5) * 1.06 + 0.5;\n" +
                "  } else if (uMode == 7) {\n" +
                "    // Night Eye Care (Blue Light Filter)\n" +
                "    c *= vec3(0.95, 0.85, 0.66);\n" +
                "  } else if (uMode == 8) {\n" +
                "    // High Contrast\n" +
                "    c = (c - 0.5) * 1.28 + 0.5;\n" +
                "  } else if (uMode == 9) {\n" +
                "    // Noir B&W\n" +
                "    float lum = dot(c, vec3(0.299, 0.587, 0.114));\n" +
                "    lum = (lum - 0.5) * 1.22 + 0.5;\n" +
                "    c = vec3(lum);\n" +
                "  }\n" +
                "  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);\n" +
                "}\n";

        private static final float[] QUAD = {
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f
        };

        private final FloatBuffer vBuf;
        private final float[] texMat = new float[16];
        private int program, texId, aPosLoc, aTexLoc, uTexMatLoc, uModeLoc, uTexelLoc;
        private SurfaceTexture surfaceTexture;
        private Surface outputSurface;
        private volatile boolean frameAvailable = false;
        private volatile int shaderMode = 1;
        private volatile float texelX = 1f / 1920f, texelY = 1f / 1080f;
        private OnGlSurfaceReady readyCb;

        public GLVideoView(Context ctx, OnGlSurfaceReady cb) {
            super(ctx);
            readyCb = cb;
            setEGLContextClientVersion(2);
            setRenderer(this);
            setRenderMode(RENDERMODE_WHEN_DIRTY);
            vBuf = ByteBuffer.allocateDirect(QUAD.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            vBuf.put(QUAD).position(0);
        }

        public void setShaderMode(int mode) {
            shaderMode = mode;
            requestRender();
        }

        public Surface getVideoSurface() { return outputSurface; }

        public void setVideoResolution(int w, int h) {
            if (w > 0 && h > 0) {
                texelX = 1.0f / w;
                texelY = 1.0f / h;
            }
        }

        public void releaseResources() {
            if (outputSurface != null) { try { outputSurface.release(); } catch (Exception ignored) {} outputSurface = null; }
            if (surfaceTexture != null) { try { surfaceTexture.release(); } catch (Exception ignored) {} surfaceTexture = null; }
        }

        private int compile(int type, String src) {
            int s = GLES20.glCreateShader(type);
            GLES20.glShaderSource(s, src);
            GLES20.glCompileShader(s);
            return s;
        }

        @Override
        public void onSurfaceCreated(GL10 gl, EGLConfig config) {
            int vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
            int fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
            program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vs);
            GLES20.glAttachShader(program, fs);
            GLES20.glLinkProgram(program);

            aPosLoc = GLES20.glGetAttribLocation(program, "aPos");
            aTexLoc = GLES20.glGetAttribLocation(program, "aTex");
            uTexMatLoc = GLES20.glGetUniformLocation(program, "uTexMat");
            uModeLoc = GLES20.glGetUniformLocation(program, "uMode");
            uTexelLoc = GLES20.glGetUniformLocation(program, "uTexel");

            int[] t = new int[1];
            GLES20.glGenTextures(1, t, 0);
            texId = t[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            releaseResources();
            surfaceTexture = new SurfaceTexture(texId);
            surfaceTexture.setOnFrameAvailableListener(this);
            outputSurface = new Surface(surfaceTexture);
            if (readyCb != null) {
                final Surface sRef = outputSurface;
                post(() -> readyCb.onSurfaceCreated(sRef));
            }
        }

        @Override
        public void onSurfaceChanged(GL10 gl, int width, int height) {
            GLES20.glViewport(0, 0, width, height);
        }

        @Override
        public void onFrameAvailable(SurfaceTexture st) {
            frameAvailable = true;
            requestRender();
        }

        @Override
        public void onDrawFrame(GL10 gl) {
            synchronized (this) {
                if (frameAvailable && surfaceTexture != null) {
                    try {
                        surfaceTexture.updateTexImage();
                        surfaceTexture.getTransformMatrix(texMat);
                    } catch (Exception ignored) {}
                    frameAvailable = false;
                }
            }
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glUseProgram(program);

            vBuf.position(0);
            GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, vBuf);
            GLES20.glEnableVertexAttribArray(aPosLoc);
            vBuf.position(2);
            GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, vBuf);
            GLES20.glEnableVertexAttribArray(aTexLoc);

            GLES20.glUniformMatrix4fv(uTexMatLoc, 1, false, texMat, 0);
            GLES20.glUniform1i(uModeLoc, shaderMode);
            GLES20.glUniform2f(uTexelLoc, texelX, texelY);

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar);
        super.onCreate(savedInstanceState);

        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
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
        attachVideoOutputSurface();
        refreshAllUI();
        handler.post(progressTick);
        scheduleHideControls();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        attachVideoOutputSurface();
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
        tv.setText(text); tv.setTextColor(Color.WHITE); tv.setTextSize(12f); tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER); tv.setPadding(dp(10), dp(7), dp(10), dp(7));
        tv.setBackground(pillBg(0x66000000, 18, 0x33FFFFFF));
        tv.setOnClickListener(onClick);
        return tv;
    }

    private Button makeSegBtn(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label); b.setAllCaps(false); b.setTextSize(11.5f); b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(11), dp(4), dp(11), dp(4));
        b.setMinimumWidth(0); b.setMinWidth(0); b.setMinimumHeight(0); b.setMinHeight(0);
        b.setOnClickListener(click);
        return b;
    }

    private void buildRootUI() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        buildVideoPlayerUI();
        buildStudioMusicUI();

        osdView = new TextView(this);
        osdView.setTextColor(Color.WHITE); osdView.setTextSize(14f); osdView.setTypeface(null, Typeface.BOLD);
        osdView.setPadding(dp(18), dp(9), dp(18), dp(9));
        osdView.setBackground(pillBg(0xCC121218, 24, 0x44FFFFFF));
        osdView.setVisibility(View.GONE);
        root.addView(osdView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        setContentView(root);
    }

    private void buildVideoPlayerUI() {
        videoRoot = new FrameLayout(this);
        videoRoot.setBackgroundColor(Color.BLACK);

        // 1. Zero-Copy Hardware Overlay SurfaceView (Default for 4K 60fps)
        surfaceView = new SurfaceView(this);
        videoRoot.addView(surfaceView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        // 2. OpenGL ES 2.0 / GLSL Shader Surface (Swapped in seamlessly for Vivid P3 / HDR / 4K Sharpen)
        glVideoView = new GLVideoView(this, surface -> {
            if (!MainActivity.sharedAudioOnly && colorModeIdx > 0 && getPlayer() != null) {
                getPlayer().setVideoSurface(surface);
            }
        });
        glVideoView.setVisibility(View.GONE);
        videoRoot.addView(glVideoView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        videoRoot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateVideoTransform());

        // 3. Native SubtitleView
        subtitleView = new SubtitleView(this);
        subtitleView.setUserDefaultStyle();
        subtitleView.setFractionalTextSize(subSizeFraction);
        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(-1, -1);
        subLp.bottomMargin = dp(24);
        videoRoot.addView(subtitleView, subLp);

        // 4. Buffering Spinner
        loadingSpinner = new ProgressBar(this);
        loadingSpinner.setVisibility(View.GONE);
        videoRoot.addView(loadingSpinner, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));

        // 5. Glass Overlay
        videoOverlay = new FrameLayout(this);
        videoOverlay.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xBB000000, 0x10000000, 0x14000000, 0xCC000000}));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(14), dp(12), dp(10));

        topBar.addView(makePillBtn("←", v -> minimizeAndKeepPlaying()));

        LinearLayout segWrap = new LinearLayout(this);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setBackground(pillBg(0x88000000, 20, 0x33FFFFFF));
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

        addRowGap(topBar, makePillBtn("♫ Audio", v -> showAudioTrackDialog()));
        addRowGap(topBar, makePillBtn("CC", v -> showSubtitleDialog()));
        vSpatialBtn = makePillBtn("3D", v -> showSpatialAudioDialog());
        addRowGap(topBar, vSpatialBtn);
        addRowGap(topBar, makePillBtn("GLSL", v -> showColorModeDialog()));
        addRowGap(topBar, makePillBtn("⧉", v -> triggerPiP()));
        addRowGap(topBar, makePillBtn("⚙", v -> showMoreMenuDialog()));
        videoOverlay.addView(topBar, new FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        TextView lockBtn = makePillBtn("🔒", v -> lockScreen());
        FrameLayout.LayoutParams lockLp = new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.START | Gravity.CENTER_VERTICAL);
        lockLp.leftMargin = dp(14);
        videoOverlay.addView(lockBtn, lockLp);

        LinearLayout centerRow = new LinearLayout(this);
        centerRow.setOrientation(LinearLayout.HORIZONTAL); centerRow.setGravity(Gravity.CENTER);
        Button prevBtn = makeCircleBtn("⏮", 46, v -> MainActivity.sendServiceCmd(this, "prev"));
        vPlayPauseBtn = makeCircleBtn("⏸", 62, v -> MainActivity.sendServiceCmd(this, "toggle"));
        Button nextBtn = makeCircleBtn("⏭", 46, v -> MainActivity.sendServiceCmd(this, "next"));
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(dp(62), dp(62));
        midLp.leftMargin = dp(24); midLp.rightMargin = dp(24);
        centerRow.addView(prevBtn, new LinearLayout.LayoutParams(dp(46), dp(46)));
        centerRow.addView(vPlayPauseBtn, midLp);
        centerRow.addView(nextBtn, new LinearLayout.LayoutParams(dp(46), dp(46)));
        videoOverlay.addView(centerRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout bottomWrap = new LinearLayout(this);
        bottomWrap.setOrientation(LinearLayout.VERTICAL);
        bottomWrap.setPadding(dp(14), dp(8), dp(14), dp(14));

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
        addRowGap(metaRow, vDecoderBtn);
        addRowGap(metaRow, vSpeedBtn);
        addRowGap(metaRow, vFitBtn);
        addRowGap(metaRow, makePillBtn("↻", v -> toggleOrientation()));
        bottomWrap.addView(metaRow);

        vSeekBar = new SeekBar(this);
        vSeekBar.setMax(1000);
        vSeekBar.getProgressDrawable().setTint(0xFFFF0033);
        vSeekBar.getThumb().setTint(0xFFFF0033);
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

        brightHud = buildVerticalHud("☀", true);
        volHud = buildVerticalHud("🔊", false);
        videoRoot.addView(brightHud, makeHudLp(Gravity.START));
        videoRoot.addView(volHud, makeHudLp(Gravity.END));

        unlockBtn = new TextView(this);
        unlockBtn.setText("🔒 Double-Tap to Unlock");
        unlockBtn.setTextColor(Color.WHITE); unlockBtn.setTextSize(12.5f); unlockBtn.setTypeface(null, Typeface.BOLD);
        unlockBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        unlockBtn.setBackground(pillBg(0xDD121218, 24, 0x55FFFFFF));
        unlockBtn.setVisibility(View.GONE);
        unlockBtn.setOnClickListener(v -> handleUnlockTap());
        FrameLayout.LayoutParams ulLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL);
        ulLp.leftMargin = dp(16);
        videoRoot.addView(unlockBtn, ulLp);

        root.addView(videoRoot, new FrameLayout.LayoutParams(-1, -1));
    }

    // =========================================================================
    // STUDIO MUSIC PORTRAIT INTERFACE + SYNCED LYRICS VIEW
    // =========================================================================
    private void buildStudioMusicUI() {
        amRoot = new LinearLayout(this);
        amRoot.setOrientation(LinearLayout.VERTICAL);
        amRoot.setPadding(dp(22), getStatusBarPx() + dp(10), dp(22), dp(22));
        amRoot.setBackground(makeStudioGradient(0xFF1F3047));
        amRoot.setVisibility(View.GONE);

        FrameLayout topHandleRow = new FrameLayout(this);
        TextView minBtn = makePillBtn("⌄", v -> minimizeAndKeepPlaying());
        minBtn.setBackground(pillBg(0x33FFFFFF, 18, 0));
        topHandleRow.addView(minBtn, new FrameLayout.LayoutParams(dp(36), dp(32), Gravity.START | Gravity.CENTER_VERTICAL));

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

        FrameLayout centerSwap = new FrameLayout(this);
        LinearLayout.LayoutParams swapLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        swapLp.topMargin = dp(12); swapLp.bottomMargin = dp(10);

        amArtSection = new LinearLayout(this);
        amArtSection.setOrientation(LinearLayout.VERTICAL);
        amArtSection.setGravity(Gravity.CENTER_HORIZONTAL);

        FrameLayout artWrap = new FrameLayout(this);
        amBigCover = new ImageView(this);
        amBigCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        amBigCover.setBackground(pillBg(0xFF141824, 18, 0x22FFFFFF));
        amBigCover.setClipToOutline(true);
        amBigCover.setElevation(dp(16));
        int artSize = Math.min(dp(310), getResources().getDisplayMetrics().widthPixels - dp(56));
        artWrap.addView(amBigCover, new FrameLayout.LayoutParams(artSize, artSize, Gravity.CENTER));
        amArtSection.addView(artWrap, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL); titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(0, dp(16), 0, dp(6));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        amBigTitle = new TextView(this);
        amBigTitle.setTextColor(Color.WHITE); amBigTitle.setTextSize(20f); amBigTitle.setTypeface(null, Typeface.BOLD);
        amBigTitle.setSingleLine(true); amBigTitle.setEllipsize(TextUtils.TruncateAt.MARQUEE); amBigTitle.setSelected(true);
        amBigArtist = new TextView(this);
        amBigArtist.setTextColor(0xBBFFFFFF); amBigArtist.setTextSize(15.5f); amBigArtist.setSingleLine(true); amBigArtist.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(amBigTitle); textCol.addView(amBigArtist);

        TextView moreAm1 = makeIconTxt("•••", 16f, v -> showMoreMenuDialog());
        moreAm1.setBackground(pillBg(0x28FFFFFF, 18, 0));
        moreAm1.setPadding(dp(10), dp(6), dp(10), dp(6));

        titleRow.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addRowGap(titleRow, moreAm1);
        amArtSection.addView(titleRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        centerSwap.addView(amArtSection, new FrameLayout.LayoutParams(-1, -1));

        // Synced Lyrics View
        amLyricsSection = new LinearLayout(this);
        amLyricsSection.setOrientation(LinearLayout.VERTICAL);
        amLyricsSection.setVisibility(View.GONE);

        LinearLayout smallHeader = new LinearLayout(this);
        smallHeader.setOrientation(LinearLayout.HORIZONTAL); smallHeader.setGravity(Gravity.CENTER_VERTICAL);
        smallHeader.setPadding(0, dp(4), 0, dp(14));

        amSmallCover = new ImageView(this);
        amSmallCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        amSmallCover.setBackground(pillBg(0xFF141824, 10, 0x22FFFFFF));
        amSmallCover.setClipToOutline(true);
        smallHeader.addView(amSmallCover, new LinearLayout.LayoutParams(dp(54), dp(54)));

        LinearLayout smCol = new LinearLayout(this);
        smCol.setOrientation(LinearLayout.VERTICAL);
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

        amLyricsScroll = new ScrollView(this);
        amLyricsScroll.setVerticalScrollBarEnabled(false);
        amLyricsScroll.setFadingEdgeLength(dp(36));
        amLyricsScroll.setVerticalFadingEdgeEnabled(true);

        amLyricsContainer = new LinearLayout(this);
        amLyricsContainer.setOrientation(LinearLayout.VERTICAL);
        amLyricsContainer.setPadding(dp(2), dp(24), dp(2), dp(140));

        amLyricsStatus = new TextView(this);
        amLyricsStatus.setText("Searching synced lyrics...");
        amLyricsStatus.setTextColor(0xAAFFFFFF); amLyricsStatus.setTextSize(18f); amLyricsStatus.setTypeface(null, Typeface.BOLD);
        amLyricsContainer.addView(amLyricsStatus);

        amLyricsScroll.addView(amLyricsContainer, new FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        amLyricsSection.addView(amLyricsScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        centerSwap.addView(amLyricsSection, new FrameLayout.LayoutParams(-1, -1));
        amRoot.addView(centerSwap, swapLp);

        amSeekBar = new SeekBar(this);
        amSeekBar.setMax(1000);
        amSeekBar.getProgressDrawable().setTint(Color.WHITE);
        amSeekBar.getThumb().setTint(Color.WHITE);
        amSeekBar.setPadding(0, dp(4), 0, dp(4));
        amSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                ExoPlayer ep = getPlayer();
                if (fromUser && ep != null && ep.getDuration() > 0) {
                    long t = (ep.getDuration() * p) / 1000L;
                    amTimeCur.setText(fmtTime(t));
                    amTimeRem.setText("-" + fmtTime(Math.max(0, ep.getDuration() - t)));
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
        timeBadgeRow.setPadding(0, dp(2), 0, dp(10));
        amTimeCur = new TextView(this); amTimeCur.setText("0:00"); amTimeCur.setTextColor(0xAAFFFFFF); amTimeCur.setTextSize(12f);
        amTimeRem = new TextView(this); amTimeRem.setText("-0:00"); amTimeRem.setTextColor(0xAAFFFFFF); amTimeRem.setTextSize(12f);

        amQualityBadge = new TextView(this);
        amQualityBadge.setText("∿ Lossless");
        amQualityBadge.setTextColor(0xEEFFFFFF); amQualityBadge.setTextSize(11.5f); amQualityBadge.setTypeface(null, Typeface.BOLD);
        amQualityBadge.setPadding(dp(10), dp(3), dp(10), dp(3));
        amQualityBadge.setBackground(pillBg(0x28FFFFFF, 8, 0x22FFFFFF));
        amQualityBadge.setOnClickListener(v -> showSpatialAudioDialog());

        timeBadgeRow.addView(amTimeCur, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL));
        timeBadgeRow.addView(amQualityBadge, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        timeBadgeRow.addView(amTimeRem, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
        amRoot.addView(timeBadgeRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout transRow = new LinearLayout(this);
        transRow.setOrientation(LinearLayout.HORIZONTAL); transRow.setGravity(Gravity.CENTER);
        transRow.setPadding(0, dp(6), 0, dp(14));

        Button amPrev = makeStudioTransBtn("⏮", 28f, v -> MainActivity.sendServiceCmd(this, "prev"));
        amPlayPauseBtn = makeStudioTransBtn("⏸", 40f, v -> MainActivity.sendServiceCmd(this, "toggle"));
        Button amNext = makeStudioTransBtn("⏭", 28f, v -> MainActivity.sendServiceCmd(this, "next"));
        LinearLayout.LayoutParams midTr = new LinearLayout.LayoutParams(dp(76), dp(62));
        midTr.leftMargin = dp(24); midTr.rightMargin = dp(24);
        transRow.addView(amPrev, new LinearLayout.LayoutParams(dp(60), dp(54)));
        transRow.addView(amPlayPauseBtn, midTr);
        transRow.addView(amNext, new LinearLayout.LayoutParams(dp(60), dp(54)));
        amRoot.addView(transRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout volRow = new LinearLayout(this);
        volRow.setOrientation(LinearLayout.HORIZONTAL); volRow.setGravity(Gravity.CENTER_VERTICAL);
        volRow.setPadding(0, dp(2), 0, dp(14));

        TextView vLow = makeIconTxt("🔈", 14f, v -> applyVolumeLevel(0));
        TextView vHigh = makeIconTxt("🔊", 15f, v -> applyVolumeLevel(100));
        amVolBar = new SeekBar(this);
        amVolBar.setMax(150);
        amVolBar.setProgress(Math.min(150, volPct));
        amVolBar.getProgressDrawable().setTint(0xDDFFFFFF);
        amVolBar.getThumb().setTint(Color.WHITE);
        amVolBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) { if (fromUser) applyVolumeLevel(p); }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) { if (volPct > 100) showOsd("Audio Boost: " + volPct + "%"); }
        });
        LinearLayout.LayoutParams vbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vbLp.leftMargin = dp(8); vbLp.rightMargin = dp(8);
        volRow.addView(vLow); volRow.addView(amVolBar, vbLp); volRow.addView(vHigh);
        amRoot.addView(volRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout botRow = new LinearLayout(this);
        botRow.setOrientation(LinearLayout.HORIZONTAL); botRow.setGravity(Gravity.CENTER);
        amLyricsTabBtn = makeFooterBtn("❝", v -> toggleLyricsView());
        amSpatialTabBtn = makeFooterBtn("◎", v -> showSpatialAudioDialog());
        TextView queueTabBtn = makeFooterBtn("☰", v -> showQueueDialog());
        botRow.addView(wrapWeight(amLyricsTabBtn));
        botRow.addView(wrapWeight(amSpatialTabBtn));
        botRow.addView(wrapWeight(queueTabBtn));
        amRoot.addView(botRow, new LinearLayout.LayoutParams(-1, dp(48)));

        root.addView(amRoot, new FrameLayout.LayoutParams(-1, -1));
    }

    private FrameLayout wrapWeight(View child) {
        FrameLayout f = new FrameLayout(this);
        f.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        f.addView(child, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));
        return f;
    }

    private TextView makeFooterBtn(String sym, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(sym); tv.setTextColor(0xDDFFFFFF); tv.setTextSize(20f);
        tv.setGravity(Gravity.CENTER); tv.setOnClickListener(click);
        return tv;
    }

    private Button makeStudioTransBtn(String sym, float sp, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(sym); b.setTextColor(Color.WHITE); b.setTextSize(sp);
        b.setGravity(Gravity.CENTER); b.setBackgroundColor(Color.TRANSPARENT); b.setPadding(0, 0, 0, 0);
        b.setOnClickListener(click);
        return b;
    }

    private TextView makeIconTxt(String txt, float sp, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(txt); tv.setTextColor(0xCCFFFFFF); tv.setTextSize(sp);
        tv.setGravity(Gravity.CENTER); tv.setOnClickListener(click);
        return tv;
    }

    private void addRowGap(LinearLayout parent, View child) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        parent.addView(child, lp);
    }

    private Button makeCircleBtn(String icon, int sizeDp, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(icon); b.setTextColor(Color.WHITE); b.setTextSize(sizeDp > 50 ? 22f : 16f);
        b.setGravity(Gravity.CENTER); b.setPadding(0, 0, 0, 0);
        b.setBackground(pillBg(0x77000000, sizeDp / 2, 0x33FFFFFF));
        b.setOnClickListener(click);
        return b;
    }

    private FrameLayout.LayoutParams makeHudLp(int grav) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(50), dp(185), grav | Gravity.CENTER_VERTICAL);
        lp.leftMargin = dp(18); lp.rightMargin = dp(18);
        return lp;
    }

    private LinearLayout buildVerticalHud(String icon, boolean isBright) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL); box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(6), dp(10), dp(6), dp(10));
        box.setBackground(pillBg(0xAA14141C, 26, 0x44FFFFFF));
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
        if (isBright) { brightFill = fill; brightValTxt = val; }
        else { volFill = fill; volValTxt = val; }
        return box;
    }

    private GradientDrawable makeStudioGradient(int baseColor) {
        int r = Color.red(baseColor), g = Color.green(baseColor), b = Color.blue(baseColor);
        int top = Color.rgb(Math.max(16, Math.min(95, (int) (r * 0.55f))),
                Math.max(20, Math.min(95, (int) (g * 0.55f))),
                Math.max(28, Math.min(115, (int) (b * 0.62f))));
        int mid = Color.rgb(Math.max(10, Math.min(62, (int) (r * 0.36f))),
                Math.max(12, Math.min(64, (int) (g * 0.36f))),
                Math.max(18, Math.min(82, (int) (b * 0.42f))));
        int bot = Color.rgb(Math.max(6, (int) (r * 0.18f)),
                Math.max(8, (int) (g * 0.18f)),
                Math.max(12, (int) (b * 0.22f)));
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, mid, bot});
    }

    private void updateStudioBackgroundFromArt(Bitmap bmp) {
        if (bmp == null || bmp == lastBgBmp) return;
        lastBgBmp = bmp;
        try {
            Bitmap small = Bitmap.createScaledBitmap(bmp, 8, 8, true);
            long r = 0, g = 0, b = 0; int cnt = 0;
            for (int x = 0; x < 8; x++) {
                for (int y = 0; y < 8; y++) {
                    int px = small.getPixel(x, y);
                    r += Color.red(px); g += Color.green(px); b += Color.blue(px); cnt++;
                }
            }
            small.recycle();
            if (cnt > 0) amRoot.setBackground(makeStudioGradient(Color.rgb((int) (r / cnt), (int) (g / cnt), (int) (b / cnt))));
        } catch (Exception ignored) {}
    }

    // =========================================================================
    // ZERO-COPY SURFACEVIEW <-> OPENGL ES 2.0 / GLSL SHADER SWITCHING
    // =========================================================================
    private void attachVideoOutputSurface() {
        ExoPlayer ep = getPlayer();
        if (ep == null) return;
        try {
            if (MainActivity.sharedAudioOnly) {
                ep.clearVideoSurface();
                surfaceView.setVisibility(View.GONE);
                glVideoView.setVisibility(View.GONE);
                return;
            }
            if (colorModeIdx == 0) {
                glVideoView.setVisibility(View.GONE);
                surfaceView.setVisibility(View.VISIBLE);
                ep.setVideoSurfaceView(surfaceView);
            } else {
                ep.clearVideoSurfaceView(surfaceView);
                surfaceView.setVisibility(View.GONE);
                glVideoView.setVisibility(View.VISIBLE);
                glVideoView.setShaderMode(colorModeIdx);
                glVideoView.setVideoResolution(MainActivity.sharedVideoW, MainActivity.sharedVideoH);
                Surface glSurf = glVideoView.getVideoSurface();
                if (glSurf != null) ep.setVideoSurface(glSurf);
            }
            updateVideoTransform();
        } catch (Exception ignored) {}
    }

    private void detachVideoOutputSurface() {
        ExoPlayer ep = getPlayer();
        if (ep == null) return;
        try { ep.clearVideoSurface(); } catch (Exception ignored) {}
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
            if (vidAspect > viewAspect) targetW = Math.round(vh * vidAspect);
            else targetH = Math.round(vw / vidAspect);
        } else if (fitMode != 2) {
            if (vidAspect > viewAspect) targetH = Math.round(vw / vidAspect);
            else targetW = Math.round(vh * vidAspect);
        }

        View activeSurface = (colorModeIdx == 0) ? surfaceView : glVideoView;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) activeSurface.getLayoutParams();
        if (lp.width != targetW || lp.height != targetH) {
            lp.width = targetW; lp.height = targetH; lp.gravity = Gravity.CENTER;
            activeSurface.setLayoutParams(lp);
        }
        activeSurface.setScaleX(zoomScale);
        activeSurface.setScaleY(zoomScale);
    }

    // =========================================================================
    // ONLINE SUBTITLE DOWNLOADER (OPENSUBTITLES V1 REST API + FONT SIZE)
    // =========================================================================
    private void showOnlineSubtitleDownloader() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(4));

        EditText queryEd = new EditText(this);
        queryEd.setText(cleanTitleForSearch(MainActivity.sharedTitle));
        queryEd.setHint("Movie / Show Name (e.g. Bahubali)");
        queryEd.setTextColor(Color.WHITE);
        queryEd.setHintTextColor(0xFF9CA3AF);
        box.addView(queryEd);

        EditText keyEd = new EditText(this);
        keyEd.setText(MainActivity.sharedOpenSubApiKey);
        keyEd.setHint("Free OpenSubtitles.com API Key (optional if saved)");
        keyEd.setTextColor(Color.WHITE);
        keyEd.setHintTextColor(0xFF9CA3AF);
        box.addView(keyEd);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Download Online Subtitles")
                .setView(box)
                .setPositiveButton("Hindi + English", (d, w) -> {
                    String q = queryEd.getText().toString().trim();
                    String k = keyEd.getText().toString().trim();
                    if (!k.isEmpty()) MainActivity.sharedOpenSubApiKey = k;
                    searchOpenSubtitlesAsync(q, "hi,en");
                })
                .setNeutralButton("Hindi Only", (d, w) -> {
                    String q = queryEd.getText().toString().trim();
                    String k = keyEd.getText().toString().trim();
                    if (!k.isEmpty()) MainActivity.sharedOpenSubApiKey = k;
                    searchOpenSubtitlesAsync(q, "hi");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void searchOpenSubtitlesAsync(String query, String langs) {
        if (query.isEmpty()) { showOsd("Enter a movie or video name"); return; }
        if (MainActivity.sharedOpenSubApiKey == null || MainActivity.sharedOpenSubApiKey.isEmpty()) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Free OpenSubtitles API Key Needed")
                    .setMessage("OpenSubtitles requires a free personal API Key:\n\n1. Create a free account at opensubtitles.com\n2. Go to Profile → API Consumers → Create Key\n3. Paste it in Settings → General → OpenSubtitles API Key (or in the search box).")
                    .setPositiveButton("OK", null).show();
            return;
        }
        showOsd("Searching OpenSubtitles...");
        new Thread(() -> {
            List<String> labels = new ArrayList<>();
            List<Integer> fileIds = new ArrayList<>();
            String errMsg = null;
            try {
                String u = "https://api.opensubtitles.com/api/v1/subtitles?query="
                        + URLEncoder.encode(query, "UTF-8") + "&languages=" + URLEncoder.encode(langs, "UTF-8");
                HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
                c.setRequestProperty("Api-Key", MainActivity.sharedOpenSubApiKey);
                c.setRequestProperty("User-Agent", "CineGlassPro v16.0");
                c.setRequestProperty("Accept", "application/json");
                c.setConnectTimeout(8000); c.setReadTimeout(8000);
                int code = c.getResponseCode();
                if (code == 200) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder(); String ln;
                    while ((ln = br.readLine()) != null) sb.append(ln);
                    br.close();
                    JSONArray data = new JSONObject(sb.toString()).optJSONArray("data");
                    if (data != null) {
                        for (int i = 0; i < Math.min(data.length(), 15); i++) {
                            JSONObject attr = data.getJSONObject(i).optJSONObject("attributes");
                            if (attr == null) continue;
                            JSONArray files = attr.optJSONArray("files");
                            if (files == null || files.length() == 0) continue;
                            int fid = files.getJSONObject(0).optInt("file_id", 0);
                            String fn = files.getJSONObject(0).optString("file_name", attr.optString("release", "Subtitle"));
                            String lg = attr.optString("language", "").toUpperCase(Locale.ROOT);
                            if (fid > 0) { labels.add("[" + lg + "] " + fn); fileIds.add(fid); }
                        }
                    }
                } else {
                    errMsg = "OpenSubtitles HTTP " + code + " (check API Key)";
                }
                c.disconnect();
            } catch (Exception e) { errMsg = "Network error: " + e.getMessage(); }

            final String fErr = errMsg;
            runOnUiThread(() -> {
                if (fErr != null) { Toast.makeText(this, fErr, Toast.LENGTH_LONG).show(); return; }
                if (labels.isEmpty()) { showOsd("No subtitles found for \"" + query + "\""); return; }
                new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Select Subtitle to Download")
                        .setItems(labels.toArray(new String[0]), (d, which) -> downloadOpenSubtitleFile(fileIds.get(which), labels.get(which)))
                        .setNegativeButton("Cancel", null).show();
            });
        }).start();
    }

    private void downloadOpenSubtitleFile(int fileId, String label) {
        showOsd("Downloading subtitle...");
        new Thread(() -> {
            File savedFile = null;
            String err = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("https://api.opensubtitles.com/api/v1/download").openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Api-Key", MainActivity.sharedOpenSubApiKey);
                c.setRequestProperty("User-Agent", "CineGlassPro v16.0");
                c.setRequestProperty("Content-Type", "application/json");
                c.setRequestProperty("Accept", "application/json");
                String body = "{\"file_id\":" + fileId + "}";
                try (OutputStream os = c.getOutputStream()) { os.write(body.getBytes("UTF-8")); }
                if (c.getResponseCode() == 200) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder(); String ln;
                    while ((ln = br.readLine()) != null) sb.append(ln);
                    br.close();
                    String link = new JSONObject(sb.toString()).optString("link", "");
                    if (!link.isEmpty()) {
                        File dir = new File(getCacheDir(), "subtitles");
                        if (!dir.exists()) dir.mkdirs();
                        File outF = new File(dir, "sub_" + fileId + ".srt");
                        HttpURLConnection dl = (HttpURLConnection) new URL(link).openConnection();
                        dl.setConnectTimeout(8000); dl.setReadTimeout(8000);
                        try (InputStream is = dl.getInputStream(); FileOutputStream fos = new FileOutputStream(outF)) {
                            byte[] buf = new byte[8192]; int n;
                            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
                        }
                        dl.disconnect();
                        savedFile = outF;
                    }
                } else { err = "Download HTTP " + c.getResponseCode(); }
                c.disconnect();
            } catch (Exception e) { err = e.getMessage(); }

            final File fOut = savedFile;
            final String fErr = err;
            runOnUiThread(() -> {
                if (fOut != null && fOut.exists()) {
                    MainActivity.sharedExtSubUri = Uri.fromFile(fOut);
                    MainActivity.sharedExtSubMime = MimeTypes.APPLICATION_SUBRIP;
                    ExoPlayer ep = getPlayer();
                    long pos = ep != null ? Math.max(0L, ep.getCurrentPosition()) : 0L;
                    MainActivity.MediaPlaybackService svc = MainActivity.getService();
                    if (svc != null) svc.prepareCurrentMedia(pos);
                    showOsd("Subtitle Applied: " + label);
                } else {
                    Toast.makeText(this, "Subtitle download failed: " + (fErr != null ? fErr : "Unknown"), Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    // =========================================================================
    // SYNCED LYRICS ENGINE (LRCLIB + LOCAL .LRC)
    // =========================================================================
    private void toggleLyricsView() {
        lyricsVisible = !lyricsVisible;
        amArtSection.setVisibility(lyricsVisible ? View.GONE : View.VISIBLE);
        amLyricsSection.setVisibility(lyricsVisible ? View.VISIBLE : View.GONE);
        amLyricsTabBtn.setBackground(lyricsVisible ? pillBg(0xFFFFFFFF, 22, 0) : null);
        amLyricsTabBtn.setTextColor(lyricsVisible ? Color.BLACK : 0xDDFFFFFF);
        if (lyricsVisible && !MainActivity.sharedId.equals(lastLyricsTrackId)) {
            fetchSyncedLyricsAuto(MainActivity.sharedTitle);
        }
    }

    private String cleanTitleForSearch(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("\\.[a-zA-Z0-9]{2,4}$", "");
        s = s.replaceAll("(?i)(mix\\s*-|8k|4k|uhd|remastered|full\\s*video\\s*song|full\\s*movie|in\\s*hindi|official\\s*video|lyrical|hd|1080p|2160p|720p|web-?dl|bluray|x264|x265|hevc|dolby\\s*atmos|lossless|hi-?res|\\[.*?\\]|\\(.*?\\))", " ");
        s = s.replaceAll("[|•_\\-]+", " ").replaceAll("\\s+", " ").trim();
        return s.length() > 60 ? s.substring(0, 60).trim() : s;
    }

    private void fetchSyncedLyricsAuto(String rawTitle) {
        lastLyricsTrackId = MainActivity.sharedId;
        lyricLines.clear(); lyricViews.clear(); activeLyricIdx = -1;
        amLyricsContainer.removeAllViews();
        amLyricsStatus.setText("Searching synced lyrics...");
        amLyricsContainer.addView(amLyricsStatus);

        final String query = cleanTitleForSearch(rawTitle);
        if (query.isEmpty()) { amLyricsStatus.setText("Tap 'Search / .lrc' above to search or load lyrics."); return; }
        new Thread(() -> {
            String lrcText = null, plainText = null;
            try {
                String urlStr = "https://lrclib.net/api/search?q=" + URLEncoder.encode(query, "UTF-8");
                HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
                c.setRequestProperty("User-Agent", "CineGlassPro/16.0");
                c.setConnectTimeout(6000); c.setReadTimeout(6000);
                if (c.getResponseCode() == 200) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder(); String ln;
                    while ((ln = br.readLine()) != null) sb.append(ln);
                    br.close();
                    JSONArray arr = new JSONArray(sb.toString());
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        String sync = o.optString("syncedLyrics", "");
                        if (!sync.isEmpty() && !"null".equals(sync)) { lrcText = sync; break; }
                        if (plainText == null) {
                            String pl = o.optString("plainLyrics", "");
                            if (!pl.isEmpty() && !"null".equals(pl)) plainText = pl;
                        }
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
                    amLyricsStatus.setText("Synced lyrics not found for:\n\"" + query + "\"\n\nTap 'Search / .lrc' above to try a shorter song name or load a local .lrc file.");
                    amLyricsContainer.addView(amLyricsStatus);
                }
            });
        }).start();
    }

    private void parseAndRenderLrc(String lrc) {
        lyricLines.clear(); lyricViews.clear(); activeLyricIdx = -1;
        amLyricsContainer.removeAllViews();
        Pattern p = Pattern.compile("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?\\]");
        for (String rawLine : lrc.split("\\r?\\n")) {
            Matcher m = p.matcher(rawLine);
            List<Long> times = new ArrayList<>();
            int lastEnd = 0;
            while (m.find()) {
                long min = Long.parseLong(m.group(1)), sec = Long.parseLong(m.group(2));
                String msStr = m.group(3); long ms = 0;
                if (msStr != null) {
                    if (msStr.length() == 1) ms = Long.parseLong(msStr) * 100;
                    else if (msStr.length() == 2) ms = Long.parseLong(msStr) * 10;
                    else ms = Long.parseLong(msStr);
                }
                times.add((min * 60 + sec) * 1000L + ms);
                lastEnd = m.end();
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
        lyricLines.clear(); lyricViews.clear();
        amLyricsContainer.removeAllViews();
        TextView tv = new TextView(this);
        tv.setText(plain); tv.setTextColor(0xDDFFFFFF); tv.setTextSize(19f);
        tv.setTypeface(null, Typeface.BOLD); tv.setLineSpacing(dp(8), 1.1f);
        amLyricsContainer.addView(tv);
    }

    private void highlightActiveLyric(long posMs) {
        if (!lyricsVisible || lyricLines.isEmpty()) return;
        int idx = -1;
        for (int i = 0; i < lyricLines.size(); i++) {
            if (lyricLines.get(i).timeMs <= posMs + 250) idx = i;
            else break;
        }
        if (idx == activeLyricIdx) return;
        if (activeLyricIdx >= 0 && activeLyricIdx < lyricViews.size()) {
            TextView old = lyricViews.get(activeLyricIdx);
            old.setTextColor(0x55FFFFFF); old.setTextSize(20f);
        }
        activeLyricIdx = idx;
        if (idx >= 0 && idx < lyricViews.size()) {
            TextView cur = lyricViews.get(idx);
            cur.setTextColor(Color.WHITE); cur.setTextSize(24f);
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
                        ed.setText(cleanTitleForSearch(MainActivity.sharedTitle));
                        ed.setTextColor(Color.WHITE);
                        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle("Enter Song Name")
                                .setView(ed)
                                .setPositiveButton("Search", (d2, w2) -> { lastLyricsTrackId = ""; fetchSyncedLyricsAuto(ed.getText().toString().trim()); })
                                .setNegativeButton("Cancel", null).show();
                    } else {
                        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        pick.addCategory(Intent.CATEGORY_OPENABLE);
                        pick.setType("*/*");
                        startActivityForResult(pick, REQ_LRC_FILE);
                    }
                }).show();
    }

    // =========================================================================
    // REFRESH UI, SPATIAL AUDIO, SUBTITLES, QUEUE & CODEC INFO
    // =========================================================================
    private void refreshAllUI() {
        ExoPlayer ep = getPlayer();
        boolean audioOnly = MainActivity.sharedAudioOnly;
        boolean playing = ep != null && ep.isPlaying();
        boolean hasVideoTrack = ep != null && ep.getVideoFormat() != null;

        videoRoot.setVisibility(audioOnly ? View.GONE : View.VISIBLE);
        amRoot.setVisibility(audioOnly ? View.VISIBLE : View.GONE);
        applySystemBars();

        vTitleView.setText(MainActivity.sharedTitle);
        vPlayPauseBtn.setText(playing ? "⏸" : "▶");
        vDecoderBtn.setText(MainActivity.sharedPreferFfmpeg ? "FFmpeg" : "HW+");
        vSpeedBtn.setText(MainActivity.sharedSpeed == 1f ? "1x" : MainActivity.sharedSpeed + "x");
        vSpatialBtn.setText(MainActivity.sharedFxMode == MainActivity.FX_SPATIAL_3D ? "3D ✓"
                : (MainActivity.sharedFxMode == MainActivity.FX_THEATER ? "Cinema ✓" : "3D"));
        vSpatialBtn.setTextColor(MainActivity.sharedFxMode != MainActivity.FX_OFF ? 0xFFFBBF24 : Color.WHITE);

        vSongBtn.setBackground(audioOnly ? pillBg(Color.WHITE, 18, 0) : null);
        vSongBtn.setTextColor(audioOnly ? Color.BLACK : 0xCCFFFFFF);
        vVideoBtn.setBackground(!audioOnly ? pillBg(Color.WHITE, 18, 0) : null);
        vVideoBtn.setTextColor(!audioOnly ? Color.BLACK : 0xCCFFFFFF);

        amBigTitle.setText(MainActivity.sharedTitle);
        amSmallTitle.setText(MainActivity.sharedTitle);
        amBigArtist.setText(MainActivity.sharedArtist);
        amSmallArtist.setText(MainActivity.sharedArtist);
        amPlayPauseBtn.setText(playing ? "⏸" : "▶");
        amSongBtn.setBackground(pillBg(Color.WHITE, 18, 0)); amSongBtn.setTextColor(Color.BLACK);
        amVideoBtn.setBackground(null); amVideoBtn.setTextColor(0xCCFFFFFF);
        amModeToggleWrap.setVisibility(hasVideoTrack ? View.VISIBLE : View.GONE);

        amSpatialTabBtn.setBackground(MainActivity.sharedFxMode != MainActivity.FX_OFF ? pillBg(0x44F59E0B, 22, 0x88F59E0B) : null);
        amSpatialTabBtn.setTextColor(MainActivity.sharedFxMode != MainActivity.FX_OFF ? 0xFFFBBF24 : 0xDDFFFFFF);

        Bitmap art = MainActivity.sharedArtwork;
        if (art != null) {
            amBigCover.setImageBitmap(art); amSmallCover.setImageBitmap(art);
            updateStudioBackgroundFromArt(art);
        } else {
            amBigCover.setImageResource(android.R.drawable.ic_media_play);
            amSmallCover.setImageResource(android.R.drawable.ic_media_play);
        }

        String audioBadge = "∿ Lossless";
        String vidCodec = "MEDIA3";
        if (ep != null) {
            Format vf = ep.getVideoFormat();
            Format af = ep.getAudioFormat();
            StringBuilder sb = new StringBuilder();
            if (vf != null && vf.height > 0) sb.append(vf.height >= 2160 ? "4K" : vf.height + "p");
            if (af != null && af.sampleMimeType != null) {
                String a = af.sampleMimeType.replace("audio/", "").toUpperCase(Locale.ROOT);
                if (a.equals("EAC3-JOC")) { a = "E-AC3 ATMOS"; audioBadge = "◎ Spatial E-AC3"; }
                else if (a.equals("EAC3")) { a = "E-AC3"; audioBadge = "◎ E-AC3 Surround"; }
                else if (a.equals("AC3")) { a = "AC3"; audioBadge = "◎ AC3 Surround"; }
                else if (a.contains("DTS")) { a = "DTS"; audioBadge = "◎ DTS Audio"; }
                else if (a.equals("FLAC") || a.equals("ALAC") || a.equals("RAW")) { audioBadge = "∿ Hi-Res Lossless"; }
                else if (a.equals("OPUS")) { audioBadge = "∿ Opus Hi-Res"; }
                if (sb.length() > 0) sb.append(" • ");
                sb.append(a);
                if (af.channelCount >= 6) sb.append(" 5.1");
            }
            if (sb.length() > 0) vidCodec = sb.toString();
        }
        if (MainActivity.sharedFxMode == MainActivity.FX_SPATIAL_3D) audioBadge = "◎ Spatial 3D";
        else if (MainActivity.sharedFxMode == MainActivity.FX_THEATER) audioBadge = "◎ Theater Surround";
        else if (MainActivity.sharedFxMode == MainActivity.FX_VOCAL_DIALOG) audioBadge = "🎙 Dialogue Boost";

        vCodecPill.setText(vidCodec);
        amQualityBadge.setText(audioBadge);

        if (audioOnly && lyricsVisible && !MainActivity.sharedId.equals(lastLyricsTrackId)) {
            fetchSyncedLyricsAuto(MainActivity.sharedTitle);
        }

        if (playing && !audioOnly) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        updatePipParamsSafe();
    }

    private void switchAudioOnlyMode(boolean audioOnly) {
        MainActivity.sharedAudioOnly = audioOnly;
        if (audioOnly) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        else setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        attachVideoOutputSurface();
        MainActivity.MediaPlaybackService svc = MainActivity.getService();
        if (svc != null) svc.refreshNotification(false);
        refreshAllUI();
        showOsd(audioOnly ? "Studio Music Mode" : "Video Mode");
    }

    private void showSpatialAudioDialog() {
        String[] items = {
                "∿ Lossless Direct (Bit-Clean, No DSP)",
                "◎ Spatial 3D Surround (Wide Soundstage)",
                "🎬 Theater Digital Surround (Cinema Punch)",
                "🎙 Dialogue Boost (Clear Vocals)",
                "🔊 Deep Bass Studio",
                "⚙ Open Phone System Audio / Atmos Settings"
        };
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Spatial 3D & Audio Enhancement")
                .setSingleChoiceItems(items, MainActivity.sharedFxMode, (d, which) -> {
                    d.dismiss();
                    if (which == 5) {
                        try { startActivity(new Intent(Settings.ACTION_SOUND_SETTINGS)); }
                        catch (Exception ignored) {}
                        return;
                    }
                    MainActivity.sharedFxMode = which;
                    MainActivity.MediaPlaybackService svc = MainActivity.getService();
                    if (svc != null) svc.applyAudioEffects();
                    refreshAllUI();
                    showOsd(FX_NAMES[which]);
                })
                .setNegativeButton("Close", null).show();
    }

    private void showQueueDialog() {
        List<String> names = new ArrayList<>();
        synchronized (MainActivity.sharedQueue) {
            for (int i = 0; i < MainActivity.sharedQueue.size(); i++) {
                MainActivity.QueueTrack t = MainActivity.sharedQueue.get(i);
                names.add(((i == MainActivity.sharedQueueIndex) ? "▶ " : "") + t.title);
            }
        }
        if (names.isEmpty()) { showOsd("Queue is empty"); return; }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Up Next Queue (" + names.size() + ")")
                .setItems(names.toArray(new String[0]), (d, which) -> {
                    MainActivity.MediaPlaybackService svc = MainActivity.getService();
                    if (svc != null) svc.playQueueIndex(which);
                })
                .setNegativeButton("Close", null).show();
    }

    private void showAudioTrackDialog() {
        ExoPlayer ep = getPlayer(); if (ep == null) return;
        Tracks tracks = ep.getCurrentTracks();
        List<String> labels = new ArrayList<>();
        List<Tracks.Group> groups = new ArrayList<>();
        List<Integer> idxs = new ArrayList<>();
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
                labels.add(lbl + " • " + mime + " " + ch);
                groups.add(g); idxs.add(i); num++;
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
                    showOsd("Audio: " + labels.get(which).split("•")[0].trim());
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void showSubtitleDialog() {
        ExoPlayer ep = getPlayer(); if (ep == null) return;
        Tracks tracks = ep.getCurrentTracks();
        List<String> labels = new ArrayList<>();
        List<Tracks.Group> groups = new ArrayList<>();
        List<Integer> idxs = new ArrayList<>();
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
        final int idxOnline = labels.size();
        labels.add("🌐 Download Online Subtitles (Hindi / English)");
        final int idxLocal = labels.size();
        labels.add("+ Load Local .srt / .vtt File");
        final int idxSize = labels.size();
        labels.add("Aa Subtitle Size");

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Subtitles (Embedded + Online)")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                    d.dismiss();
                    if (which == idxOnline) { showOnlineSubtitleDownloader(); }
                    else if (which == idxLocal) {
                        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        pick.addCategory(Intent.CATEGORY_OPENABLE);
                        pick.setType("*/*");
                        startActivityForResult(pick, REQ_SUBTITLE);
                    } else if (which == idxSize) {
                        String[] szNames = {"Small", "Normal", "Large", "Extra Large"};
                        float[] szVals = {0.042f, 0.0533f, 0.068f, 0.085f};
                        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle("Subtitle Font Size")
                                .setItems(szNames, (d2, w2) -> { subSizeFraction = szVals[w2]; subtitleView.setFractionalTextSize(subSizeFraction); showOsd("Subtitle Size: " + szNames[w2]); }).show();
                    } else if (which == 0) {
                        ep.setTrackSelectionParameters(ep.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
                        showOsd("Subtitles: Off");
                    } else {
                        TrackGroup tg = groups.get(which).getMediaTrackGroup();
                        ep.setTrackSelectionParameters(ep.getTrackSelectionParameters().buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                .addOverride(new TrackSelectionOverride(tg, idxs.get(which))).build());
                        showOsd("Subtitle: " + labels.get(which));
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void showColorModeDialog() {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("OpenGL / GLSL Video Shaders")
                .setSingleChoiceItems(COLOR_NAMES, colorModeIdx, (d, which) -> {
                    colorModeIdx = which;
                    attachVideoOutputSurface();
                    showOsd("Shader: " + COLOR_NAMES[which]);
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null).show();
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
                    ExoPlayer ep = getPlayer();
                    if (ep != null) ep.setPlaybackParameters(new PlaybackParameters(MainActivity.sharedSpeed));
                    vSpeedBtn.setText(MainActivity.sharedSpeed == 1f ? "1x" : MainActivity.sharedSpeed + "x");
                    showOsd("Speed: " + labels[which]);
                    d.dismiss();
                }).show();
    }

    private void showMoreMenuDialog() {
        ExoPlayer ep = getPlayer();
        boolean rep = ep != null && ep.getRepeatMode() == Player.REPEAT_MODE_ONE;
        String[] opts = {
                "◎ Spatial 3D & Audio FX (" + FX_NAMES[MainActivity.sharedFxMode] + ")",
                "✨ OpenGL / GLSL Video Shader (" + COLOR_NAMES[colorModeIdx] + ")",
                "🌐 Download Online Subtitles",
                "🔊 Audio Boost (" + volPct + "%)",
                "📺 Video Quality (HLS/DASH)",
                "🔁 Repeat One: " + (rep ? "ON" : "OFF"),
                "🎧 Background Play: " + (MainActivity.sharedBgPlay ? "ON" : "OFF"),
                "🌙 Sleep Timer",
                "🎛 Decoder: " + (MainActivity.sharedPreferFfmpeg ? "FFmpeg Prefer" : "HW+ Auto FFmpeg"),
                "ℹ Codec & Stream Info"
        };
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("CineGlass Pro v16 Settings")
                .setItems(opts, (d, which) -> {
                    switch (which) {
                        case 0: showSpatialAudioDialog(); break;
                        case 1: showColorModeDialog(); break;
                        case 2: showOnlineSubtitleDownloader(); break;
                        case 3:
                            volPct = volPct < 150 ? 150 : (volPct < 200 ? 200 : 100);
                            applyVolumeLevel(volPct);
                            showOsd("Audio Boost: " + volPct + "%");
                            break;
                        case 4: showVideoQualityDialog(); break;
                        case 5:
                            if (ep != null) {
                                boolean next = ep.getRepeatMode() != Player.REPEAT_MODE_ONE;
                                ep.setRepeatMode(next ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
                                showOsd("Repeat One: " + (next ? "ON" : "OFF"));
                            }
                            break;
                        case 6:
                            MainActivity.sharedBgPlay = !MainActivity.sharedBgPlay;
                            showOsd("Background Play: " + (MainActivity.sharedBgPlay ? "ON" : "OFF"));
                            break;
                        case 7: showSleepDialog(); break;
                        case 8: toggleDecoderMode(); break;
                        case 9: showCodecInfoDialog(); break;
                    }
                }).show();
    }

    private void showVideoQualityDialog() {
        ExoPlayer ep = getPlayer(); if (ep == null) return;
        Tracks tracks = ep.getCurrentTracks();
        List<String> labels = new ArrayList<>();
        List<Tracks.Group> groups = new ArrayList<>();
        List<Integer> idxs = new ArrayList<>();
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
                    ep.setTrackSelectionParameters(b.build());
                    showOsd("Quality: " + labels.get(which));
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
        Format vf = ep.getVideoFormat();
        Format af = ep.getAudioFormat();
        String fpsStr = (vf != null && vf.frameRate > 0) ? (Math.round(vf.frameRate) + "fps") : "Auto";
        String surfStr = (colorModeIdx == 0) ? "SurfaceView (0-Copy HW Overlay)" : "OpenGL ES 2.0 / GLSL Shader (" + COLOR_NAMES[colorModeIdx] + ")";
        String info = "Engine: Media3 ExoPlayer + Jellyfin FFmpeg\n"
                + "Render Pipeline: " + surfStr + "\n"
                + "Decoder: " + (MainActivity.sharedPreferFfmpeg ? "FFmpeg Prefer" : "HW+ Async MediaCodec + FFmpeg") + "\n"
                + "Audio FX: " + FX_NAMES[MainActivity.sharedFxMode] + "\n\n"
                + "Video: " + (vf != null ? (vf.width + "x" + vf.height + " @ " + fpsStr + "\nCodec: " + vf.sampleMimeType) : "Audio Only") + "\n\n"
                + "Audio: " + (af != null ? (af.sampleMimeType + " • " + af.channelCount + "ch • " + af.sampleRate + " Hz"
                + (af.bitrate > 0 ? " • " + (af.bitrate / 1000) + " kbps" : "")) : "None") + "\n"
                + "Volume / Boost: " + volPct + "%";
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Media & Codec Info")
                .setMessage(info)
                .setPositiveButton("OK", null).show();
    }

    private void toggleDecoderMode() {
        ExoPlayer ep = getPlayer();
        long pos = ep != null ? Math.max(0L, ep.getCurrentPosition()) : 0L;
        MainActivity.sharedPreferFfmpeg = !MainActivity.sharedPreferFfmpeg;
        MainActivity.MediaPlaybackService svc = MainActivity.getService();
        if (svc != null) { svc.rebuildPlayer(pos); attachVideoOutputSurface(); }
        showOsd(MainActivity.sharedPreferFfmpeg ? "Decoder: FFmpeg Prefer" : "Decoder: HW+ Async");
    }

    private void cycleFitMode() {
        fitMode = (fitMode + 1) % FIT_NAMES.length;
        zoomScale = 1f;
        vFitBtn.setText(fitMode == 0 ? "Fit" : FIT_NAMES[fitMode].split(" ")[0]);
        updateVideoTransform();
        showOsd(FIT_NAMES[fitMode]);
    }

    private void toggleOrientation() {
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        setRequestedOrientation(land ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    // =========================================================================
    // VIDEO GESTURES
    // =========================================================================
    private void setupVideoGestures() {
        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                if (isLocked || MainActivity.sharedAudioOnly) return false;
                zoomScale = Math.max(0.5f, Math.min(3.5f, zoomScale * d.getScaleFactor()));
                updateVideoTransform();
                showOsd("Zoom: " + Math.round(zoomScale * 100) + "%");
                return true;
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
                ep.setPlaybackParameters(new PlaybackParameters(2.0f));
                showOsd("2x Speed (Hold)");
            }
        });

        videoRoot.setOnTouchListener((v, e) -> {
            if (inPipMode || MainActivity.sharedAudioOnly) return false;
            scaleDetector.onTouchEvent(e);
            if (scaleDetector.isInProgress()) return true;
            gestureDetector.onTouchEvent(e);
            if (isLocked) return true;

            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    swipeMode = 0; swipeStartY = e.getY(); readHardwareState();
                    swipeStartVal = e.getX() < videoRoot.getWidth() / 2f ? brightPct : volPct;
                    break;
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
                    brightHud.setVisibility(View.GONE); volHud.setVisibility(View.GONE); swipeMode = 0;
                    break;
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
        WindowManager.LayoutParams p = getWindow().getAttributes();
        p.screenBrightness = brightPct / 100f;
        getWindow().setAttributes(p);
    }

    private void applyVolumeLevel(int pct) {
        volPct = Math.max(0, Math.min(200, pct));
        MainActivity.sharedVolBoostPct = volPct;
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
        if (vis) scheduleHideControls(); else handler.removeCallbacks(hideControlsRun);
    }

    private void scheduleHideControls() {
        handler.removeCallbacks(hideControlsRun);
        ExoPlayer ep = getPlayer();
        if (ep != null && ep.isPlaying() && !isSeekingVideo && !MainActivity.sharedAudioOnly) handler.postDelayed(hideControlsRun, 3800);
    }

    private void lockScreen() { isLocked = true; unlockTaps = 0; setControlsVisible(false); showUnlockBtn(); showOsd("Screen Locked"); }
    private void showUnlockBtn() { unlockBtn.setVisibility(View.VISIBLE); handler.removeCallbacks(hideUnlockRun); handler.postDelayed(hideUnlockRun, 3000); }
    private void handleUnlockTap() {
        unlockTaps++;
        if (unlockTaps >= 2) { isLocked = false; unlockTaps = 0; unlockBtn.setVisibility(View.GONE); setControlsVisible(true); showOsd("Unlocked"); }
        else {
            unlockBtn.setText("🔒 Tap again to Unlock");
            handler.removeCallbacks(hideUnlockRun);
            handler.postDelayed(() -> { unlockTaps = 0; unlockBtn.setText("🔒 Double-Tap to Unlock"); unlockBtn.setVisibility(View.GONE); }, 1300);
        }
    }

    private void showOsd(String msg) { osdView.setText(msg); osdView.setVisibility(View.VISIBLE); handler.removeCallbacks(hideOsdRun); handler.postDelayed(hideOsdRun, 1000); }

    private void updateProgressAndLyrics() {
        ExoPlayer ep = getPlayer(); if (ep == null) return;
        loadingSpinner.setVisibility((!MainActivity.sharedAudioOnly && ep.getPlaybackState() == Player.STATE_BUFFERING) ? View.VISIBLE : View.GONE);
        long dur = ep.getDuration(), pos = Math.max(0L, ep.getCurrentPosition()), buf = Math.max(0L, ep.getBufferedPosition());
        if (dur > 0) {
            int permille = (int) ((pos * 1000L) / dur), bufPermille = (int) ((buf * 1000L) / dur);
            if (!isSeekingVideo) { vTimeCur.setText(fmtTime(pos)); vTimeDur.setText(fmtTime(dur)); vSeekBar.setProgress(permille); vSeekBar.setSecondaryProgress(bufPermille); }
            if (!isSeekingAudio) { amTimeCur.setText(fmtTime(pos)); amTimeRem.setText("-" + fmtTime(Math.max(0L, dur - pos))); amSeekBar.setProgress(permille); }
        }
        highlightActiveLyric(pos);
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
        Intent i = new Intent(ACTION_PIP_CMD);
        i.setPackage(getPackageName()); i.putExtra(MainActivity.EXTRA_CMD, cmd);
        int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return new RemoteAction(Icon.createWithResource(this, iconRes), label, label, PendingIntent.getBroadcast(this, req, i, f));
    }

    private void updatePipParamsSafe() {
        if (Build.VERSION.SDK_INT < 26) return;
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
        MainActivity.notifyWebState();
        finish();
    }

    @Override public void onEngineStateChanged() { refreshAllUI(); }
    @Override public void onEngineVideoSize(int w, int h, float ratio) {
        if (glVideoView != null) glVideoView.setVideoResolution(w, h);
        updateVideoTransform(); updatePipParamsSafe();
    }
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
        applySystemBars();
    }

    @Override
    protected void onResume() {
        super.onResume();
        exitedPipRecently = false;
        if (glVideoView != null) glVideoView.onResume();
        MainActivity.setUiListener(this);
        attachVideoOutputSurface();
        refreshAllUI();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (glVideoView != null && !inPipMode) glVideoView.onPause();
        ExoPlayer ep = getPlayer();
        if (!inPipMode && !MainActivity.sharedBgPlay && !MainActivity.sharedAudioOnly && ep != null && ep.isPlaying()) ep.pause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (exitedPipRecently && !inPipMode && !MainActivity.sharedAudioOnly && !MainActivity.sharedBgPlay) {
            exitedPipRecently = false;
            ExoPlayer ep = getPlayer(); if (ep != null) ep.pause();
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
            ExoPlayer ep = getPlayer();
            long pos = ep != null ? Math.max(0L, ep.getCurrentPosition()) : 0L;
            MainActivity.MediaPlaybackService svc = MainActivity.getService();
            if (svc != null) svc.prepareCurrentMedia(pos);
            showOsd("Subtitle Loaded");
        } else if (req == REQ_LRC_FILE) {
            try (InputStream is = getContentResolver().openInputStream(uri);
                 BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"))) {
                StringBuilder sb = new StringBuilder(); String ln;
                while ((ln = br.readLine()) != null) sb.append(ln).append('\n');
                parseAndRenderLrc(sb.toString());
                showOsd("Synced Lyrics Loaded");
            } catch (Exception e) { showOsd("Failed to read .lrc file"); }
        }
    }

    @Override
    public void onBackPressed() {
        if (isLocked) { showUnlockBtn(); return; }
        if (MainActivity.sharedAudioOnly && lyricsVisible) { toggleLyricsView(); return; }
        minimizeAndKeepPlaying();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (receiverRegistered) {
            try { unregisterReceiver(pipReceiver); } catch (Exception ignored) {}
            receiverRegistered = false;
        }
        MainActivity.clearUiListener(this);
        detachVideoOutputSurface();
        if (glVideoView != null) glVideoView.releaseResources();
        MainActivity.notifyWebState();
        super.onDestroy();
    }
}
