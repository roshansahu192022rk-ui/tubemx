package com.tubemx.pro;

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
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.audiofx.LoudnessEnhancer;
import android.net.Uri;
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
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.SubtitleView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

// TubeMX Pro v14 — Native AndroidX Media3 (ExoPlayer) + Jellyfin FFmpeg Decoder Player
// Supports 4K/8K HW MediaCodec + FFmpeg Software Audio (AC3, E-AC3, DTS, TrueHD, ALAC, FLAC, Opus),
// Dual-Audio Track Switch, Embedded + External Subtitles, GPU Color Modes, 200% LoudnessEnhancer,
// Hardware Brightness/Volume Gestures, Pinch-to-Zoom, Native PiP, Song|Video Switch & Background Play.
public class NativePlayerActivity extends Activity implements MainActivity.MediaCommandTarget {
    public static final String EXTRA_ID = "id";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_SUB = "sub";
    public static final String EXTRA_THUMB = "thumb";
    public static final String EXTRA_AUDIO_ONLY = "audioOnly";
    public static final String EXTRA_RESUME_SEC = "resumeSec";
    public static final String EXTRA_SKIP_SEC = "skipSec";
    public static final String EXTRA_BG_PLAY = "bgPlay";
    public static final String EXTRA_AUTO_PIP = "autoPip";
    public static final String EXTRA_PREFER_FFMPEG = "preferFfmpeg";

    public static final String RES_ID = "res_id";
    public static final String RES_POS = "res_pos";
    public static final String RES_DUR = "res_dur";
    public static final String RES_ACTION = "res_action";

    private static final int REQ_SUBTITLE = 301;
    private static final String ACTION_PIP_CMD = "com.tubemx.pro.NATIVE_PIP_CMD";

    // Media3 Player & Audio Boost
    private ExoPlayer player;
    private LoudnessEnhancer loudnessEnhancer;
    private AudioManager audioManager;

    // Input State
    private String itemId = "";
    private String mediaUrl = "";
    private String mediaTitle = "TubeMX Pro";
    private String mediaSub = "Media3 + FFmpeg";
    private String thumbUrl = "";
    private boolean isAudioOnly = false;
    private long resumeMs = 0;
    private int skipSec = 10;
    private boolean bgPlayEnabled = true;
    private boolean autoPipEnabled = true;
    private boolean preferFfmpeg = false;

    // Runtime Player State
    private int videoW = 16, videoH = 9;
    private float pixelRatio = 1f;
    private int fitMode = 0; // 0:Fit, 1:Fill/Crop, 2:Stretch, 3:16:9, 4:4:3
    private final String[] FIT_NAMES = {"Fit to Screen", "Fill / Crop", "Stretch", "16:9", "4:3"};
    private float zoomScale = 1f;
    private float playbackSpeed = 1f;
    private boolean isLocked = false;
    private int unlockTaps = 0;
    private boolean controlsVisible = true;
    private boolean isSeeking = false;
    private boolean inPipMode = false;
    private boolean exitedPipRecently = false;
    private boolean isInForeground = true;
    private int brightPct = 70;
    private int volPct = 100;
    private int colorModeIdx = 0;
    private Uri externalSubUri = null;
    private String externalSubMime = MimeTypes.APPLICATION_SUBRIP;
    private String resultAction = "close";
    private boolean receiverRegistered = false;
    private Bitmap artworkBmp = null;

    // Sleep Timer
    private long sleepEndAt = 0;
    private boolean sleepAtEnd = false;
    private final Runnable sleepFire = () -> {
        sleepEndAt = 0;
        if (player != null) player.pause();
        showOsd("Sleep Timer: Paused");
    };

    // GPU Hardware Color Modes (Display-P3 inspired, zero reddish skin oversaturation)
    private final String[] COLOR_NAMES = {
            "Standard", "Apple Vivid P3", "Apple TV HDR", "Dolby Cinema",
            "Warm Natural", "Cool Crisp", "Night Eye Care", "High Contrast", "Noir B&W"
    };

    // UI Views
    private FrameLayout root;
    private TextureView videoView;
    private SubtitleView subtitleView;
    private ProgressBar loadingSpinner;
    private LinearLayout audioOnlyOverlay;
    private ImageView audioCoverImg;
    private TextView audioCodecBadge, audioTitleTxt;
    private FrameLayout overlay;
    private TextView titleView, codecPill, timeCur, timeDur, speedBtn, fitBtn, decoderBtn, osdView, unlockBtn;
    private Button songModeBtn, videoModeBtn, playPauseBtn;
    private SeekBar seekBar;
    private LinearLayout brightHud, volHud;
    private View brightFill, volFill;
    private TextView brightValTxt, volValTxt;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideControlsRun = () -> setControlsVisible(false);
    private final Runnable hideOsdRun = () -> { if (osdView != null) osdView.setVisibility(View.GONE); };
    private final Runnable hideUnlockRun = () -> { if (unlockBtn != null) unlockBtn.setVisibility(View.GONE); unlockTaps = 0; };
    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            updateProgressUI();
            handler.postDelayed(this, 500);
        }
    };

    // Gesture Detectors
    private GestureDetector gestureDetector;
    private ScaleGestureDetector scaleDetector;
    private int swipeMode = 0; // 0:none, 1:bright, 2:vol, 3:hold2x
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
            if (cmd != null) onMediaCommand(cmd);
        }
    };

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void applyImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(5894);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar);
        super.onCreate(savedInstanceState);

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
        applyImmersive();

        readIntent(getIntent());
        readInitialHardwareState();
        buildUI();
        setupGestures();

        IntentFilter f = new IntentFilter(ACTION_PIP_CMD);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pipReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(pipReceiver, f);
        receiverRegistered = true;

        MainActivity.registerMediaTarget(this);
        loadArtworkAsync(thumbUrl);
        initExoPlayer(resumeMs);
        setAudioOnlyMode(isAudioOnly, false);
        handler.post(progressTick);
        scheduleHideControls();
    }

    private void readIntent(Intent i) {
        if (i == null) return;
        itemId = i.getStringExtra(EXTRA_ID) != null ? i.getStringExtra(EXTRA_ID) : "";
        mediaUrl = i.getStringExtra(EXTRA_URL) != null ? i.getStringExtra(EXTRA_URL) : "";
        mediaTitle = i.getStringExtra(EXTRA_TITLE) != null ? i.getStringExtra(EXTRA_TITLE) : "TubeMX Pro";
        mediaSub = i.getStringExtra(EXTRA_SUB) != null ? i.getStringExtra(EXTRA_SUB) : "Media3 + FFmpeg";
        thumbUrl = i.getStringExtra(EXTRA_THUMB) != null ? i.getStringExtra(EXTRA_THUMB) : "";
        isAudioOnly = i.getBooleanExtra(EXTRA_AUDIO_ONLY, false);
        resumeMs = Math.max(0L, Math.round(i.getDoubleExtra(EXTRA_RESUME_SEC, 0.0) * 1000.0));
        skipSec = Math.max(5, i.getIntExtra(EXTRA_SKIP_SEC, 10));
        bgPlayEnabled = i.getBooleanExtra(EXTRA_BG_PLAY, true);
        autoPipEnabled = i.getBooleanExtra(EXTRA_AUTO_PIP, true);
        preferFfmpeg = i.getBooleanExtra(EXTRA_PREFER_FFMPEG, false);
    }

    private void readInitialHardwareState() {
        try {
            float own = getWindow().getAttributes().screenBrightness;
            float sys = own >= 0 ? own : (Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 140) / 255f);
            brightPct = Math.max(5, Math.min(100, Math.round(sys * 100f)));
        } catch (Exception ignored) { brightPct = 70; }
        try {
            int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            volPct = Math.round((cur / (float) max) * 100f);
        } catch (Exception ignored) { volPct = 100; }
    }

    // =========================================================================
    // BUILD YOUTUBE GLASS + MX PLAYER NATIVE INTERFACE (ZERO XML)
    // =========================================================================
    private GradientDrawable pillBg(int color, int radiusDp, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) d.setStroke(dp(1), strokeColor);
        return d;
    }

    private TextView makePillBtn(String text, View.OnClickListener onClick) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(12.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(11), dp(7), dp(11), dp(7));
        tv.setBackground(pillBg(0x66000000, 18, 0x33FFFFFF));
        tv.setOnClickListener(onClick);
        return tv;
    }

    private void buildUI() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // 1. Hardware-Accelerated TextureView for ExoPlayer (supports GPU ColorMatrix + Zoom/Fit)
        videoView = new TextureView(this);
        FrameLayout.LayoutParams vLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        root.addView(videoView, vLp);
        videoView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateVideoTransform());

        // 2. Native Media3 SubtitleView (supports MKV/MP4 embedded + .srt/.vtt/.ass)
        subtitleView = new SubtitleView(this);
        subtitleView.setUserDefaultStyle();
        subtitleView.setUserDefaultTextSize();
        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        subLp.bottomMargin = dp(24);
        root.addView(subtitleView, subLp);

        // 3. Opaque Song / Audio-Only Stage (Zero video bleed)
        audioOnlyOverlay = new LinearLayout(this);
        audioOnlyOverlay.setOrientation(LinearLayout.VERTICAL);
        audioOnlyOverlay.setGravity(Gravity.CENTER);
        audioOnlyOverlay.setBackgroundColor(0xFF0A0A0F);
        audioOnlyOverlay.setPadding(dp(24), dp(24), dp(24), dp(24));
        audioOnlyOverlay.setVisibility(View.GONE);

        audioCoverImg = new ImageView(this);
        audioCoverImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        audioCoverImg.setBackground(pillBg(0xFF1D1D28, 18, 0x33FFFFFF));
        audioCoverImg.setClipToOutline(true);
        LinearLayout.LayoutParams covLp = new LinearLayout.LayoutParams(dp(120), dp(120));
        covLp.bottomMargin = dp(14);
        audioOnlyOverlay.addView(audioCoverImg, covLp);

        audioCodecBadge = new TextView(this);
        audioCodecBadge.setText("MEDIA3 + FFMPEG • HI-RES AUDIO");
        audioCodecBadge.setTextColor(0xFFFBBF24);
        audioCodecBadge.setTextSize(11f);
        audioCodecBadge.setTypeface(null, Typeface.BOLD);
        audioCodecBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        audioCodecBadge.setBackground(pillBg(0x33F59E0B, 14, 0x66F59E0B));
        audioOnlyOverlay.addView(audioCodecBadge);

        audioTitleTxt = new TextView(this);
        audioTitleTxt.setText(mediaTitle);
        audioTitleTxt.setTextColor(Color.WHITE);
        audioTitleTxt.setTextSize(16f);
        audioTitleTxt.setTypeface(null, Typeface.BOLD);
        audioTitleTxt.setGravity(Gravity.CENTER);
        audioTitleTxt.setMaxLines(2);
        audioTitleTxt.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams atLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        atLp.topMargin = dp(10);
        audioOnlyOverlay.addView(audioTitleTxt, atLp);
        root.addView(audioOnlyOverlay, new FrameLayout.LayoutParams(-1, -1));

        // 4. Buffering Spinner
        loadingSpinner = new ProgressBar(this);
        loadingSpinner.setVisibility(View.VISIBLE);
        root.addView(loadingSpinner, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));

        // 5. YouTube Glass Overlay
        overlay = new FrameLayout(this);
        GradientDrawable scrim = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xBB000000, 0x12000000, 0x18000000, 0xCC000000});
        overlay.setBackground(scrim);

        // Top Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(14), dp(12), dp(10));

        TextView backBtn = makePillBtn("←", v -> finishWithResult("close"));
        topBar.addView(backBtn);

        // Song | Video Segmented Toggle
        LinearLayout segWrap = new LinearLayout(this);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setBackground(pillBg(0x88000000, 20, 0x33FFFFFF));
        segWrap.setPadding(dp(2), dp(2), dp(2), dp(2));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.leftMargin = dp(8);

        songModeBtn = makeSegBtn("Song", v -> setAudioOnlyMode(true, true));
        videoModeBtn = makeSegBtn("Video", v -> setAudioOnlyMode(false, true));
        segWrap.addView(songModeBtn);
        segWrap.addView(videoModeBtn);
        topBar.addView(segWrap, segLp);

        titleView = new TextView(this);
        titleView.setText(mediaTitle);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(14f);
        titleView.setTypeface(null, Typeface.BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(10);
        tLp.rightMargin = dp(8);
        topBar.addView(titleView, tLp);

        TextView audioTrackBtn = makePillBtn("♫ Audio", v -> showAudioTrackDialog());
        TextView subTrackBtn = makePillBtn("CC", v -> showSubtitleDialog());
        TextView colorBtn = makePillBtn("✨", v -> showColorModeDialog());
        TextView pipBtn = makePillBtn("⧉", v -> triggerPiP());
        TextView moreBtn = makePillBtn("⚙", v -> showMoreMenuDialog());

        addTopSpacing(topBar, audioTrackBtn);
        addTopSpacing(topBar, subTrackBtn);
        addTopSpacing(topBar, colorBtn);
        addTopSpacing(topBar, pipBtn);
        addTopSpacing(topBar, moreBtn);

        overlay.addView(topBar, new FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Center Controls (Lock on Left + Prev / Play-Pause / Next)
        TextView lockBtn = makePillBtn("🔒", v -> lockScreen());
        FrameLayout.LayoutParams lockLp = new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.START | Gravity.CENTER_VERTICAL);
        lockLp.leftMargin = dp(14);
        overlay.addView(lockBtn, lockLp);

        LinearLayout centerRow = new LinearLayout(this);
        centerRow.setOrientation(LinearLayout.HORIZONTAL);
        centerRow.setGravity(Gravity.CENTER);

        Button prevBtn = makeCircleBtn("⏮", 46, v -> finishWithResult("prev"));
        playPauseBtn = makeCircleBtn("⏸", 62, v -> togglePlay());
        Button nextBtn = makeCircleBtn("⏭", 46, v -> finishWithResult("next"));

        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(dp(62), dp(62));
        midLp.leftMargin = dp(24);
        midLp.rightMargin = dp(24);
        centerRow.addView(prevBtn, new LinearLayout.LayoutParams(dp(46), dp(46)));
        centerRow.addView(playPauseBtn, midLp);
        centerRow.addView(nextBtn, new LinearLayout.LayoutParams(dp(46), dp(46)));
        overlay.addView(centerRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Bottom Controls (Time + Pills + Red YouTube Seekbar)
        LinearLayout bottomWrap = new LinearLayout(this);
        bottomWrap.setOrientation(LinearLayout.VERTICAL);
        bottomWrap.setPadding(dp(14), dp(8), dp(14), dp(14));

        LinearLayout metaRow = new LinearLayout(this);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);

        timeCur = new TextView(this);
        timeCur.setText("0:00");
        timeCur.setTextColor(Color.WHITE);
        timeCur.setTextSize(12.5f);
        timeCur.setTypeface(null, Typeface.BOLD);

        TextView slash = new TextView(this);
        slash.setText(" / ");
        slash.setTextColor(0xAAFFFFFF);
        slash.setTextSize(12f);

        timeDur = new TextView(this);
        timeDur.setText("0:00");
        timeDur.setTextColor(0xDDFFFFFF);
        timeDur.setTextSize(12.5f);

        codecPill = new TextView(this);
        codecPill.setText("MEDIA3");
        codecPill.setTextColor(0xFFFBBF24);
        codecPill.setTextSize(10.5f);
        codecPill.setTypeface(null, Typeface.BOLD);
        codecPill.setPadding(dp(7), dp(2), dp(7), dp(2));
        codecPill.setBackground(pillBg(0x33F59E0B, 8, 0x55F59E0B));
        codecPill.setOnClickListener(v -> showCodecInfoDialog());
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cpLp.leftMargin = dp(10);

        View spacer = new View(this);
        metaRow.addView(timeCur);
        metaRow.addView(slash);
        metaRow.addView(timeDur);
        metaRow.addView(codecPill, cpLp);
        metaRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        decoderBtn = makePillBtn(preferFfmpeg ? "FFmpeg" : "HW+", v -> toggleDecoderMode());
        speedBtn = makePillBtn("1x", v -> showSpeedDialog());
        fitBtn = makePillBtn("Fit", v -> cycleFitMode());
        TextView rotBtn = makePillBtn("↻", v -> toggleOrientation());

        addTopSpacing(metaRow, decoderBtn);
        addTopSpacing(metaRow, speedBtn);
        addTopSpacing(metaRow, fitBtn);
        addTopSpacing(metaRow, rotBtn);
        bottomWrap.addView(metaRow);

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.getProgressDrawable().setTint(0xFFFF0033);
        seekBar.getThumb().setTint(0xFFFF0033);
        seekBar.setPadding(dp(4), dp(8), dp(4), dp(4));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && player != null && player.getDuration() > 0) {
                    long target = (player.getDuration() * progress) / 1000L;
                    timeCur.setText(fmtTime(target));
                    showOsd(fmtTime(target));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { isSeeking = true; handler.removeCallbacks(hideControlsRun); }
            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                if (player != null && player.getDuration() > 0) {
                    long target = (player.getDuration() * sb.getProgress()) / 1000L;
                    player.seekTo(target);
                }
                isSeeking = false;
                scheduleHideControls();
                syncServiceState();
            }
        });
        bottomWrap.addView(seekBar, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        overlay.addView(bottomWrap, new FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        // 6. Center Frosted OSD Pill
        osdView = new TextView(this);
        osdView.setTextColor(Color.WHITE);
        osdView.setTextSize(14f);
        osdView.setTypeface(null, Typeface.BOLD);
        osdView.setPadding(dp(18), dp(9), dp(18), dp(9));
        osdView.setBackground(pillBg(0xCC121218, 24, 0x44FFFFFF));
        osdView.setVisibility(View.GONE);
        root.addView(osdView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // 7. Brightness (Left) & Volume (Right) Frosted Vertical HUDs
        brightHud = buildVerticalHud("☀", true);
        volHud = buildVerticalHud("🔊", false);
        root.addView(brightHud, makeHudLp(Gravity.START));
        root.addView(volHud, makeHudLp(Gravity.END));

        // 8. Floating Double-Tap Unlock Button
        unlockBtn = new TextView(this);
        unlockBtn.setText("🔒 Double-Tap to Unlock");
        unlockBtn.setTextColor(Color.WHITE);
        unlockBtn.setTextSize(12.5f);
        unlockBtn.setTypeface(null, Typeface.BOLD);
        unlockBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        unlockBtn.setBackground(pillBg(0xDD121218, 24, 0x55FFFFFF));
        unlockBtn.setVisibility(View.GONE);
        unlockBtn.setOnClickListener(v -> handleUnlockTap());
        FrameLayout.LayoutParams ulLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL);
        ulLp.leftMargin = dp(16);
        root.addView(unlockBtn, ulLp);

        setContentView(root);
    }

    private void addTopSpacing(LinearLayout parent, View child) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        parent.addView(child, lp);
    }

    private Button makeSegBtn(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(11.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(11), dp(4), dp(11), dp(4));
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        b.setOnClickListener(click);
        return b;
    }

    private Button makeCircleBtn(String icon, int sizeDp, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(icon);
        b.setTextColor(Color.WHITE);
        b.setTextSize(sizeDp > 50 ? 22f : 16f);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, 0, 0, 0);
        b.setBackground(pillBg(0x77000000, sizeDp / 2, 0x33FFFFFF));
        b.setOnClickListener(click);
        return b;
    }

    private FrameLayout.LayoutParams makeHudLp(int grav) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(50), dp(185), grav | Gravity.CENTER_VERTICAL);
        lp.leftMargin = dp(18);
        lp.rightMargin = dp(18);
        return lp;
    }

    private LinearLayout buildVerticalHud(String icon, boolean isBright) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(6), dp(10), dp(6), dp(10));
        box.setBackground(pillBg(0xAA14141C, 26, 0x44FFFFFF));
        box.setVisibility(View.GONE);

        TextView ic = new TextView(this);
        ic.setText(icon);
        ic.setTextSize(14f);
        ic.setTextColor(isBright ? 0xFFFACC15 : Color.WHITE);
        box.addView(ic);

        FrameLayout track = new FrameLayout(this);
        track.setBackground(pillBg(0x33FFFFFF, 6, 0));
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(dp(8), 0, 1f);
        trLp.topMargin = dp(8);
        trLp.bottomMargin = dp(8);

        View fill = new View(this);
        fill.setBackground(pillBg(Color.WHITE, 6, 0));
        track.addView(fill, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50), Gravity.BOTTOM));
        box.addView(track, trLp);

        TextView val = new TextView(this);
        val.setText("100%");
        val.setTextColor(Color.WHITE);
        val.setTextSize(10f);
        val.setTypeface(null, Typeface.BOLD);
        box.addView(val);

        if (isBright) { brightFill = fill; brightValTxt = val; }
        else { volFill = fill; volValTxt = val; }
        return box;
    }

    // =========================================================================
    // INITIALIZE MEDIA3 EXOPLAYER + JELLYFIN FFMPEG AUDIO DECODER
    // =========================================================================
    private void initExoPlayer(long startPosMs) {
        releaseExoPlayer();

        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(this)
                .setExtensionRendererMode(preferFfmpeg
                        ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                        : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true);

        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36");
        DefaultDataSource.Factory dataSourceFactory = new DefaultDataSource.Factory(this, httpFactory);

        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.CONTENT_TYPE_MOVIE)
                .build();

        player = new ExoPlayer.Builder(this, renderersFactory)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory))
                .setAudioAttributes(attrs, true)
                .setHandleAudioBecomingNoisy(true)
                .build();

        player.setVideoTextureView(videoView);
        player.setPlaybackParameters(new PlaybackParameters(playbackSpeed));

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                loadingSpinner.setVisibility(state == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                if (state == Player.STATE_READY) {
                    updateCodecBadge();
                    bindLoudnessEnhancer(player.getAudioSessionId());
                    syncServiceState();
                    updatePipParamsSafe();
                } else if (state == Player.STATE_ENDED) {
                    if (sleepAtEnd) {
                        sleepAtEnd = false;
                        player.pause();
                        showOsd("Sleep Timer: Paused");
                    } else if (player.getRepeatMode() != Player.REPEAT_MODE_ONE) {
                        finishWithResult("next");
                    }
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                playPauseBtn.setText(isPlaying ? "⏸" : "▶");
                updateKeepScreenOn();
                syncServiceState();
                updatePipParamsSafe();
                if (isPlaying) scheduleHideControls();
                else handler.removeCallbacks(hideControlsRun);
            }

            @Override
            public void onAudioSessionIdChanged(int audioSessionId) {
                bindLoudnessEnhancer(audioSessionId);
            }

            @Override
            public void onVideoSizeChanged(VideoSize size) {
                if (size.width > 0 && size.height > 0) {
                    videoW = size.width;
                    videoH = size.height;
                    pixelRatio = size.pixelWidthHeightRatio > 0 ? size.pixelWidthHeightRatio : 1f;
                    updateVideoTransform();
                    updateCodecBadge();
                    updatePipParamsSafe();
                }
            }

            @Override
            public void onCues(CueGroup cueGroup) {
                subtitleView.setCues(cueGroup.cues);
            }

            @Override
            public void onTracksChanged(Tracks tracks) {
                updateCodecBadge();
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                loadingSpinner.setVisibility(View.GONE);
                if (!preferFfmpeg) {
                    // Auto-retry with FFmpeg Prefer mode if hardware codec fails!
                    preferFfmpeg = true;
                    decoderBtn.setText("FFmpeg");
                    showOsd("Retrying with FFmpeg Decoder...");
                    long pos = player != null ? Math.max(0, player.getCurrentPosition()) : startPosMs;
                    handler.postDelayed(() -> initExoPlayer(pos), 150);
                } else {
                    Toast.makeText(NativePlayerActivity.this,
                            "Playback error: " + error.getErrorCodeName(), Toast.LENGTH_LONG).show();
                }
            }
        });

        MediaItem.Builder mb = new MediaItem.Builder().setUri(Uri.parse(mediaUrl));
        String low = mediaUrl.toLowerCase(Locale.ROOT).split("\\?")[0];
        if (low.endsWith(".m3u8")) mb.setMimeType(MimeTypes.APPLICATION_M3U8);
        else if (low.endsWith(".mpd")) mb.setMimeType(MimeTypes.APPLICATION_MPD);

        if (externalSubUri != null) {
            MediaItem.SubtitleConfiguration subCfg = new MediaItem.SubtitleConfiguration.Builder(externalSubUri)
                    .setMimeType(externalSubMime)
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build();
            mb.setSubtitleConfigurations(Collections.singletonList(subCfg));
        }

        player.setMediaItem(mb.build(), startPosMs > 3000 ? startPosMs : C.TIME_UNSET);
        player.prepare();
        player.play();
    }

    private void releaseExoPlayer() {
        releaseLoudnessEnhancer();
        if (player != null) {
            try { player.clearVideoTextureView(videoView); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
    }

    private void bindLoudnessEnhancer(int sessionId) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return;
        releaseLoudnessEnhancer();
        try {
            loudnessEnhancer = new LoudnessEnhancer(sessionId);
            applyAudioBoost();
        } catch (Exception ignored) {
            loudnessEnhancer = null;
        }
    }

    private void releaseLoudnessEnhancer() {
        if (loudnessEnhancer != null) {
            try { loudnessEnhancer.release(); } catch (Exception ignored) {}
            loudnessEnhancer = null;
        }
    }

    private void applyAudioBoost() {
        if (loudnessEnhancer == null) return;
        try {
            if (volPct > 100) {
                int gainMb = Math.round(((volPct - 100) / 100f) * 1500f);
                loudnessEnhancer.setTargetGain(gainMb);
                loudnessEnhancer.setEnabled(true);
            } else {
                loudnessEnhancer.setTargetGain(0);
                loudnessEnhancer.setEnabled(false);
            }
        } catch (Exception ignored) {}
    }

    private void toggleDecoderMode() {
        long pos = player != null ? Math.max(0, player.getCurrentPosition()) : 0;
        preferFfmpeg = !preferFfmpeg;
        decoderBtn.setText(preferFfmpeg ? "FFmpeg" : "HW+");
        showOsd(preferFfmpeg ? "Decoder: FFmpeg Prefer" : "Decoder: HW+ Auto FFmpeg");
        initExoPlayer(pos);
    }

    private void updateCodecBadge() {
        if (player == null) return;
        Format vf = player.getVideoFormat();
        Format af = player.getAudioFormat();
        StringBuilder sb = new StringBuilder();
        if (vf != null && vf.height > 0) {
            sb.append(vf.height >= 2160 ? "4K" : vf.height + "p");
        }
        if (af != null && af.sampleMimeType != null) {
            String a = af.sampleMimeType.replace("audio/", "").toUpperCase(Locale.ROOT);
            if (a.equals("EAC3") || a.equals("EAC3-JOC")) a = "DOLBY E-AC3";
            else if (a.equals("AC3")) a = "DOLBY AC3";
            else if (a.equals("VND.DTS") || a.contains("DTS")) a = "DTS";
            else if (a.equals("MP4A-LATM") || a.equals("AAC")) a = "AAC";
            if (sb.length() > 0) sb.append(" • ");
            sb.append(a);
            if (af.channelCount >= 6) sb.append(" 5.1");
        }
        String label = sb.length() > 0 ? sb.toString() : "MEDIA3 + FFMPEG";
        codecPill.setText(label);
        audioCodecBadge.setText(label + " • MEDIA3");
    }

    // =========================================================================
    // VIDEO ASPECT FIT, PINCH ZOOM & GPU HARDWARE COLOR MODES
    // =========================================================================
    private void updateVideoTransform() {
        int vw = videoView.getWidth();
        int vh = videoView.getHeight();
        if (vw <= 0 || vh <= 0 || videoW <= 0 || videoH <= 0) return;

        float vidAspect = (videoW * pixelRatio) / (float) videoH;
        if (fitMode == 3) vidAspect = 16f / 9f;
        else if (fitMode == 4) vidAspect = 4f / 3f;

        float viewAspect = vw / (float) vh;
        float sx = 1f, sy = 1f;

        if (fitMode == 2) {
            // Stretch to fill
            sx = 1f; sy = 1f;
        } else if (fitMode == 1) {
            // Fill / Crop
            if (vidAspect > viewAspect) sx = vidAspect / viewAspect;
            else sy = viewAspect / vidAspect;
        } else {
            // Fit to Screen (or forced 16:9 / 4:3 fit)
            if (vidAspect > viewAspect) sy = viewAspect / vidAspect;
            else sx = vidAspect / viewAspect;
        }

        sx *= zoomScale;
        sy *= zoomScale;

        Matrix m = new Matrix();
        m.setScale(sx, sy, vw / 2f, vh / 2f);
        videoView.setTransform(m);
    }

    private void cycleFitMode() {
        fitMode = (fitMode + 1) % FIT_NAMES.length;
        zoomScale = 1f;
        fitBtn.setText(fitMode == 0 ? "Fit" : FIT_NAMES[fitMode].split(" ")[0]);
        updateVideoTransform();
        showOsd(FIT_NAMES[fitMode]);
    }

    private void applyColorMode(int idx) {
        colorModeIdx = idx;
        if (idx == 0) {
            videoView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            return;
        }
        ColorMatrix cm = new ColorMatrix();
        switch (idx) {
            case 1: // Apple Vivid P3 (protects skin reds, boosts greens/blues + micro contrast)
                cm.set(new float[]{
                        1.06f, -0.02f, -0.02f, 0, 2,
                        -0.03f, 1.15f, -0.03f, 0, 2,
                        -0.03f, -0.02f, 1.18f, 0, 3,
                        0, 0, 0, 1, 0});
                break;
            case 2: // Apple TV HDR
                cm.set(new float[]{
                        1.10f, -0.02f, -0.02f, 0, -4,
                        -0.02f, 1.15f, -0.02f, 0, -4,
                        -0.02f, -0.02f, 1.16f, 0, -2,
                        0, 0, 0, 1, 0});
                break;
            case 3: // Dolby Cinema
                cm.set(new float[]{
                        1.06f, 0, 0, 0, -6,
                        0, 1.09f, 0, 0, -6,
                        0, 0, 1.08f, 0, -5,
                        0, 0, 0, 1, 0});
                break;
            case 4: // Warm Natural
                cm.set(new float[]{
                        1.08f, 0, 0, 0, 4,
                        0, 1.02f, 0, 0, 1,
                        0, 0, 0.90f, 0, 0,
                        0, 0, 0, 1, 0});
                break;
            case 5: // Cool Crisp
                cm.set(new float[]{
                        0.95f, 0, 0, 0, 0,
                        0, 1.03f, 0, 0, 1,
                        0, 0, 1.12f, 0, 4,
                        0, 0, 0, 1, 0});
                break;
            case 6: // Night Eye Care
                cm.set(new float[]{
                        0.94f, 0, 0, 0, 0,
                        0, 0.86f, 0, 0, 0,
                        0, 0, 0.70f, 0, 0,
                        0, 0, 0, 1, 0});
                break;
            case 7: // High Contrast
                cm.set(new float[]{
                        1.26f, 0, 0, 0, -22,
                        0, 1.26f, 0, 0, -22,
                        0, 0, 1.26f, 0, -22,
                        0, 0, 0, 1, 0});
                break;
            case 8: // Noir B&W
                cm.setSaturation(0f);
                break;
        }
        Paint p = new Paint();
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        videoView.setLayerType(View.LAYER_TYPE_HARDWARE, p);
    }

    // =========================================================================
    // DIALOGS: DUAL AUDIO TRACKS, EMBEDDED/EXTERNAL SUBTITLES, QUALITY, COLOR, SPEED
    // =========================================================================
    private void showAudioTrackDialog() {
        if (player == null) return;
        Tracks tracks = player.getCurrentTracks();
        List<String> labels = new ArrayList<>();
        List<Tracks.Group> groups = new ArrayList<>();
        List<Integer> trackIndices = new ArrayList<>();
        int checked = 0;

        int num = 1;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                String lang = f.language != null ? new Locale(f.language).getDisplayLanguage() : "Track " + num;
                String lbl = (f.label != null && !f.label.isEmpty()) ? f.label : lang;
                String mime = f.sampleMimeType != null ? f.sampleMimeType.replace("audio/", "").toUpperCase(Locale.ROOT) : "";
                String ch = f.channelCount > 0 ? (f.channelCount + "ch") : "";
                String sr = f.sampleRate > 0 ? ((f.sampleRate / 1000) + "kHz") : "";
                String sup = g.isTrackSupported(i) ? "" : " [Unsupported]";
                if (g.isTrackSelected(i)) checked = labels.size();
                labels.add(lbl + " • " + mime + " " + ch + " " + sr + sup);
                groups.add(g);
                trackIndices.add(i);
                num++;
            }
        }
        if (labels.isEmpty()) { showOsd("No extra audio tracks found"); return; }

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Audio Track (Dual Audio / FFmpeg)")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                    TrackGroup tg = groups.get(which).getMediaTrackGroup();
                    TrackSelectionParameters params = player.getTrackSelectionParameters().buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                            .addOverride(new TrackSelectionOverride(tg, trackIndices.get(which)))
                            .build();
                    player.setTrackSelectionParameters(params);
                    showOsd("Audio: " + labels.get(which).split("•")[0].trim());
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showSubtitleDialog() {
        if (player == null) return;
        Tracks tracks = player.getCurrentTracks();
        List<String> labels = new ArrayList<>();
        List<Tracks.Group> groups = new ArrayList<>();
        List<Integer> trackIndices = new ArrayList<>();

        labels.add("Off (Disable Subtitles)");
        groups.add(null);
        trackIndices.add(-1);

        int checked = 0;
        int num = 1;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_TEXT) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                String lang = f.language != null ? new Locale(f.language).getDisplayLanguage() : "Subtitle " + num;
                String lbl = (f.label != null && !f.label.isEmpty()) ? f.label : lang;
                if (g.isTrackSelected(i)) checked = labels.size();
                labels.add(lbl);
                groups.add(g);
                trackIndices.add(i);
                num++;
            }
        }
        labels.add("+ Load External .srt / .vtt File");

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Subtitles (Embedded + External)")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                    d.dismiss();
                    if (which == labels.size() - 1) {
                        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        pick.addCategory(Intent.CATEGORY_OPENABLE);
                        pick.setType("*/*");
                        startActivityForResult(pick, REQ_SUBTITLE);
                    } else if (which == 0) {
                        TrackSelectionParameters params = player.getTrackSelectionParameters().buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build();
                        player.setTrackSelectionParameters(params);
                        showOsd("Subtitles: Off");
                    } else {
                        TrackGroup tg = groups.get(which).getMediaTrackGroup();
                        TrackSelectionParameters params = player.getTrackSelectionParameters().buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                .addOverride(new TrackSelectionOverride(tg, trackIndices.get(which)))
                                .build();
                        player.setTrackSelectionParameters(params);
                        showOsd("Subtitle: " + labels.get(which));
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showColorModeDialog() {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("GPU Color Mode")
                .setSingleChoiceItems(COLOR_NAMES, colorModeIdx, (d, which) -> {
                    applyColorMode(which);
                    showOsd("Color: " + COLOR_NAMES[which]);
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showSpeedDialog() {
        final float[] speeds = {0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f};
        String[] labels = {"0.25x", "0.5x", "0.75x", "1x (Normal)", "1.25x", "1.5x", "2x", "3x", "4x"};
        int checked = 3;
        for (int i = 0; i < speeds.length; i++) if (Math.abs(speeds[i] - playbackSpeed) < 0.01f) checked = i;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Playback Speed")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    playbackSpeed = speeds[which];
                    if (player != null) player.setPlaybackParameters(new PlaybackParameters(playbackSpeed));
                    speedBtn.setText(playbackSpeed == 1f ? "1x" : playbackSpeed + "x");
                    showOsd("Speed: " + labels[which]);
                    d.dismiss();
                })
                .show();
    }

    private void showMoreMenuDialog() {
        boolean rep = player != null && player.getRepeatMode() == Player.REPEAT_MODE_ONE;
        String[] opts = {
                "Video Quality (HLS/DASH)",
                "Audio Boost (Current: " + volPct + "%)",
                "Repeat One: " + (rep ? "ON" : "OFF"),
                "Background Play: " + (bgPlayEnabled ? "ON" : "OFF"),
                "Sleep Timer",
                "Decoder: " + (preferFfmpeg ? "FFmpeg Prefer" : "HW+ Auto FFmpeg"),
                "Codec & Stream Info"
        };
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Media3 + FFmpeg Settings")
                .setItems(opts, (d, which) -> {
                    switch (which) {
                        case 0: showVideoQualityDialog(); break;
                        case 1:
                            volPct = volPct < 150 ? 150 : (volPct < 200 ? 200 : 100);
                            applyVolumeLevel(volPct);
                            showOsd("Audio Boost: " + volPct + "%");
                            break;
                        case 2:
                            if (player != null) {
                                boolean next = player.getRepeatMode() != Player.REPEAT_MODE_ONE;
                                player.setRepeatMode(next ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
                                showOsd("Repeat One: " + (next ? "ON" : "OFF"));
                            }
                            break;
                        case 3:
                            bgPlayEnabled = !bgPlayEnabled;
                            syncServiceState();
                            showOsd("Background Play: " + (bgPlayEnabled ? "ON" : "OFF"));
                            break;
                        case 4: showSleepDialog(); break;
                        case 5: toggleDecoderMode(); break;
                        case 6: showCodecInfoDialog(); break;
                    }
                })
                .show();
    }

    private void showVideoQualityDialog() {
        if (player == null) return;
        Tracks tracks = player.getCurrentTracks();
        List<String> labels = new ArrayList<>();
        List<Tracks.Group> groups = new ArrayList<>();
        List<Integer> indices = new ArrayList<>();
        labels.add("Auto (Recommended)");
        groups.add(null);
        indices.add(-1);
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                if (f.height > 0) {
                    String br = f.bitrate > 0 ? String.format(Locale.US, " • %.1f Mbps", f.bitrate / 1_000_000f) : "";
                    labels.add(f.height + "p" + br + (g.isTrackSelected(i) ? " ✓" : ""));
                    groups.add(g);
                    indices.add(i);
                }
            }
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Video Quality")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_VIDEO);
                    if (which > 0) b.addOverride(new TrackSelectionOverride(groups.get(which).getMediaTrackGroup(), indices.get(which)));
                    player.setTrackSelectionParameters(b.build());
                    showOsd("Quality: " + labels.get(which));
                })
                .show();
    }

    private void showSleepDialog() {
        String[] labels = {"Off", "10 min", "15 min", "30 min", "60 min", "End of Track"};
        int[] mins = {0, 10, 15, 30, 60, -1};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Sleep Timer")
                .setItems(labels, (d, which) -> {
                    handler.removeCallbacks(sleepFire);
                    sleepAtEnd = false;
                    sleepEndAt = 0;
                    if (mins[which] == -1) { sleepAtEnd = true; showOsd("Sleep: End of Track"); }
                    else if (mins[which] > 0) {
                        sleepEndAt = System.currentTimeMillis() + mins[which] * 60000L;
                        handler.postDelayed(sleepFire, mins[which] * 60000L);
                        showOsd("Sleep Timer: " + mins[which] + " min");
                    } else { showOsd("Sleep Timer: Off"); }
                })
                .show();
    }

    private void showCodecInfoDialog() {
        if (player == null) return;
        Format vf = player.getVideoFormat();
        Format af = player.getAudioFormat();
        String info = "Engine: AndroidX Media3 ExoPlayer + Jellyfin FFmpeg\n"
                + "Decoder Mode: " + (preferFfmpeg ? "FFmpeg Prefer" : "HW+ Auto FFmpeg Fallback") + "\n\n"
                + "Video: " + (vf != null ? (vf.width + "x" + vf.height + " @ " + Math.round(Math.max(0, vf.frameRate)) + "fps\nCodec: " + vf.sampleMimeType + " (" + vf.codecs + ")") : "Audio Only") + "\n\n"
                + "Audio: " + (af != null ? (af.sampleMimeType + " • " + af.channelCount + "ch • " + af.sampleRate + " Hz"
                + (af.bitrate > 0 ? " • " + (af.bitrate / 1000) + " kbps" : "")) : "None") + "\n"
                + "Volume / Boost: " + volPct + "%";
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Media & Codec Info")
                .setMessage(info)
                .setPositiveButton("OK", null)
                .show();
    }

    // =========================================================================
    // GESTURES: 1-TAP, DOUBLE-TAP ±10s, HOLD 2x, SWIPE BRIGHT/VOL, PINCH ZOOM
    // =========================================================================
    private void setupGestures() {
        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                if (isLocked || isAudioOnly) return false;
                zoomScale = Math.max(0.5f, Math.min(3.5f, zoomScale * d.getScaleFactor()));
                updateVideoTransform();
                showOsd("Zoom: " + Math.round(zoomScale * 100) + "%");
                return true;
            }
        });

        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (isLocked) { showUnlockBtn(); return true; }
                setControlsVisible(!controlsVisible);
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (isLocked || player == null) return true;
                float rel = e.getX() / Math.max(1f, root.getWidth());
                if (rel < 0.35f) skipBy(-skipSec);
                else if (rel > 0.65f) skipBy(skipSec);
                else togglePlay();
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                if (isLocked || player == null || !player.isPlaying() || swipeMode != 0) return;
                swipeMode = 3;
                speedBeforeHold = playbackSpeed;
                player.setPlaybackParameters(new PlaybackParameters(2.0f));
                showOsd("2x Speed (Hold)");
            }
        });

        root.setOnTouchListener((v, e) -> {
            if (inPipMode) return false;
            scaleDetector.onTouchEvent(e);
            if (scaleDetector.isInProgress()) return true;
            gestureDetector.onTouchEvent(e);

            if (isLocked) return true;

            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    swipeMode = 0;
                    swipeStartY = e.getY();
                    readInitialHardwareState();
                    swipeStartVal = e.getX() < root.getWidth() / 2f ? brightPct : volPct;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (e.getPointerCount() == 1 && swipeMode != 3) {
                        float dy = swipeStartY - e.getY();
                        if (swipeMode == 0 && Math.abs(dy) > dp(22)) {
                            swipeMode = e.getX() < root.getWidth() / 2f ? 1 : 2;
                        }
                        if (swipeMode == 1) {
                            int b = Math.max(2, Math.min(100, swipeStartVal + Math.round((dy / Math.max(1f, root.getHeight())) * 130f)));
                            applyBrightnessLevel(b);
                            showHud(brightHud, brightFill, brightValTxt, b, 100);
                        } else if (swipeMode == 2) {
                            int vol = Math.max(0, Math.min(200, swipeStartVal + Math.round((dy / Math.max(1f, root.getHeight())) * 180f)));
                            applyVolumeLevel(vol);
                            showHud(volHud, volFill, volValTxt, vol, 200);
                        }
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (swipeMode == 3 && player != null) {
                        player.setPlaybackParameters(new PlaybackParameters(speedBeforeHold));
                        showOsd("Speed: " + speedBeforeHold + "x");
                    }
                    brightHud.setVisibility(View.GONE);
                    volHud.setVisibility(View.GONE);
                    swipeMode = 0;
                    break;
            }
            return true;
        });
    }

    private void showHud(LinearLayout hud, View fill, TextView txt, int val, int max) {
        hud.setVisibility(View.VISIBLE);
        txt.setText(val + "%");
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
        if (audioManager != null) {
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int target = Math.round((Math.min(100, volPct) / 100f) * max);
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(0, Math.min(max, target)), 0);
        }
        applyAudioBoost();
    }

    private void skipBy(int sec) {
        if (player == null) return;
        long dur = player.getDuration();
        long pos = Math.max(0, player.getCurrentPosition() + sec * 1000L);
        if (dur > 0) pos = Math.min(dur, pos);
        player.seekTo(pos);
        accumSkip = (accumSkip != 0 && ((accumSkip > 0) == (sec > 0))) ? accumSkip + sec : sec;
        showOsd((accumSkip > 0 ? "+" : "") + accumSkip + "s");
        handler.removeCallbacks(resetAccumSkip);
        handler.postDelayed(resetAccumSkip, 700);
        syncServiceState();
    }

    // =========================================================================
    // SONG|VIDEO MODE, LOCK, PiP, BACKGROUND SERVICE & LIFECYCLE
    // =========================================================================
    private void setAudioOnlyMode(boolean on, boolean notify) {
        isAudioOnly = on;
        audioOnlyOverlay.setVisibility(on ? View.VISIBLE : View.GONE);
        videoView.setVisibility(on ? View.INVISIBLE : View.VISIBLE);
        subtitleView.setVisibility(on ? View.GONE : View.VISIBLE);

        songModeBtn.setBackground(on ? pillBg(Color.WHITE, 18, 0) : null);
        songModeBtn.setTextColor(on ? Color.BLACK : 0xCCFFFFFF);
        videoModeBtn.setBackground(!on ? pillBg(Color.WHITE, 18, 0) : null);
        videoModeBtn.setTextColor(!on ? Color.BLACK : 0xCCFFFFFF);

        updateKeepScreenOn();
        syncServiceState();
        updatePipParamsSafe();
        if (notify) showOsd(on ? "Song Mode (Background Audio)" : "Video Mode");
    }

    private void updateKeepScreenOn() {
        boolean on = player != null && player.isPlaying() && !isAudioOnly;
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void togglePlay() {
        if (player == null) return;
        if (player.isPlaying()) player.pause();
        else player.play();
    }

    private void toggleOrientation() {
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        setRequestedOrientation(land ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    private void setControlsVisible(boolean vis) {
        controlsVisible = vis;
        overlay.setVisibility(vis ? View.VISIBLE : View.GONE);
        if (vis) scheduleHideControls();
        else handler.removeCallbacks(hideControlsRun);
    }

    private void scheduleHideControls() {
        handler.removeCallbacks(hideControlsRun);
        if (player != null && player.isPlaying() && !isSeeking) {
            handler.postDelayed(hideControlsRun, 3800);
        }
    }

    private void lockScreen() {
        isLocked = true; unlockTaps = 0;
        setControlsVisible(false);
        showUnlockBtn();
        showOsd("Screen Locked");
    }

    private void showUnlockBtn() {
        unlockBtn.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideUnlockRun);
        handler.postDelayed(hideUnlockRun, 3000);
    }

    private void handleUnlockTap() {
        unlockTaps++;
        if (unlockTaps >= 2) {
            isLocked = false; unlockTaps = 0;
            unlockBtn.setVisibility(View.GONE);
            setControlsVisible(true);
            showOsd("Unlocked");
        } else {
            unlockBtn.setText("🔒 Tap again to Unlock");
            handler.removeCallbacks(hideUnlockRun);
            handler.postDelayed(() -> {
                unlockTaps = 0;
                unlockBtn.setText("🔒 Double-Tap to Unlock");
                unlockBtn.setVisibility(View.GONE);
            }, 1300);
        }
    }

    private void showOsd(String msg) {
        osdView.setText(msg);
        osdView.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideOsdRun);
        handler.postDelayed(hideOsdRun, 1000);
    }

    private void updateProgressUI() {
        if (player == null || isSeeking) return;
        long dur = player.getDuration();
        long pos = player.getCurrentPosition();
        long buf = player.getBufferedPosition();
        if (dur > 0) {
            timeCur.setText(fmtTime(pos));
            timeDur.setText(fmtTime(dur));
            seekBar.setProgress((int) ((pos * 1000L) / dur));
            seekBar.setSecondaryProgress((int) ((buf * 1000L) / dur));
        }
    }

    private String fmtTime(long ms) {
        if (ms <= 0) return "0:00";
        long s = ms / 1000L;
        long h = s / 3600L, m = (s % 3600L) / 60L, sec = s % 60L;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
                : String.format(Locale.US, "%d:%02d", m, sec);
    }

    // =========================================================================
    // NATIVE PiP & UNIFIED FOREGROUND MEDIA SERVICE SYNC
    // =========================================================================
    private PictureInPictureParams buildPipParams() {
        if (Build.VERSION.SDK_INT < 26) return null;
        int w = videoW > 0 ? videoW : 16, h = videoH > 0 ? videoH : 9;
        float ratio = (float) w / (float) h;
        if (ratio < 0.42f) { w = 42; h = 100; }
        else if (ratio > 2.38f) { w = 238; h = 100; }

        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(w, h));
        boolean playing = player != null && player.isPlaying();
        List<RemoteAction> acts = new ArrayList<>();
        acts.add(makePipAction(android.R.drawable.ic_media_previous, "Prev", "prev", 201));
        acts.add(makePipAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                playing ? "Pause" : "Play", "toggle", 202));
        acts.add(makePipAction(android.R.drawable.ic_media_next, "Next", "next", 203));
        b.setActions(acts);

        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(playing && !isAudioOnly && autoPipEnabled);
            b.setSeamlessResizeEnabled(true);
        }
        return b.build();
    }

    private RemoteAction makePipAction(int iconRes, String label, String cmd, int req) {
        Intent i = new Intent(ACTION_PIP_CMD);
        i.setPackage(getPackageName());
        i.putExtra(MainActivity.EXTRA_CMD, cmd);
        int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return new RemoteAction(Icon.createWithResource(this, iconRes), label, label, PendingIntent.getBroadcast(this, req, i, f));
    }

    private void updatePipParamsSafe() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                PictureInPictureParams p = buildPipParams();
                if (p != null) setPictureInPictureParams(p);
            }
        } catch (Exception ignored) {}
    }

    private void triggerPiP() {
        if (isAudioOnly) {
            syncServiceState();
            moveTaskToBack(true);
            return;
        }
        if (Build.VERSION.SDK_INT < 26) {
            Toast.makeText(this, "PiP requires Android 8.0+", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            PictureInPictureParams p = buildPipParams();
            if (p != null) enterPictureInPictureMode(p);
        } catch (Exception e) {
            Toast.makeText(this, "Enable Picture-in-Picture in App Settings", Toast.LENGTH_SHORT).show();
        }
    }

    private void syncServiceState() {
        if (player == null) return;
        boolean playing = player.isPlaying();
        long dur = Math.max(0L, player.getDuration());
        long pos = Math.max(0L, player.getCurrentPosition());
        MainActivity.updateExternalMediaService(
                this, mediaTitle, mediaSub + (isAudioOnly ? " • Song Mode" : " • Media3"),
                playing, dur, pos, artworkBmp, bgPlayEnabled || inPipMode, isInForeground || inPipMode);
    }

    private void loadArtworkAsync(String urlStr) {
        if (urlStr == null || urlStr.isEmpty()) return;
        new Thread(() -> {
            try {
                if (urlStr.startsWith("http://") || urlStr.startsWith("https://")) {
                    HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
                    c.setConnectTimeout(2500); c.setReadTimeout(2500);
                    try (InputStream is = c.getInputStream()) { artworkBmp = BitmapFactory.decodeStream(is); }
                    c.disconnect();
                }
            } catch (Exception ignored) {}
            if (artworkBmp != null) {
                runOnUiThread(() -> {
                    audioCoverImg.setImageBitmap(artworkBmp);
                    syncServiceState();
                });
            }
        }).start();
    }

    @Override
    public void onMediaCommand(String cmd) {
        runOnUiThread(() -> {
            if ("play".equals(cmd)) { if (player != null) player.play(); }
            else if ("pause".equals(cmd)) { if (player != null) player.pause(); }
            else if ("toggle".equals(cmd)) { togglePlay(); }
            else if ("next".equals(cmd)) { finishWithResult("next"); }
            else if ("prev".equals(cmd)) { finishWithResult("prev"); }
            else if ("stop".equals(cmd)) { finishWithResult("close"); }
        });
    }

    @Override
    public void onMediaSeek(long posMs) {
        runOnUiThread(() -> {
            if (player != null) {
                player.seekTo(Math.max(0L, posMs));
                syncServiceState();
            }
        });
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (player != null && player.isPlaying() && !isAudioOnly && autoPipEnabled) {
            if (Build.VERSION.SDK_INT >= 26 && Build.VERSION.SDK_INT < 31) triggerPiP();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPip, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPip, newConfig);
        inPipMode = isInPip;
        if (!isInPip) exitedPipRecently = true;
        overlay.setVisibility(isInPip ? View.GONE : (controlsVisible ? View.VISIBLE : View.GONE));
        osdView.setVisibility(View.GONE);
        applyImmersive();
    }

    @Override
    protected void onResume() {
        super.onResume();
        isInForeground = true;
        exitedPipRecently = false;
        MainActivity.registerMediaTarget(this);
        applyImmersive();
    }

    @Override
    protected void onPause() {
        super.onPause();
        isInForeground = false;
        if (!inPipMode && !bgPlayEnabled && player != null && player.isPlaying()) {
            player.pause();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (exitedPipRecently && !inPipMode && !isAudioOnly) {
            exitedPipRecently = false;
            if (player != null) player.pause();
            MainActivity.stopExternalMediaService(this);
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_SUBTITLE && res == RESULT_OK && data != null && data.getData() != null) {
            externalSubUri = data.getData();
            String s = externalSubUri.toString().toLowerCase(Locale.ROOT);
            externalSubMime = s.endsWith(".vtt") ? MimeTypes.TEXT_VTT : MimeTypes.APPLICATION_SUBRIP;
            long pos = player != null ? Math.max(0L, player.getCurrentPosition()) : 0L;
            initExoPlayer(pos);
            showOsd("External Subtitle Loaded");
        }
    }

    @Override
    public void onBackPressed() {
        if (isLocked) { showUnlockBtn(); return; }
        finishWithResult("close");
    }

    private void finishWithResult(String action) {
        resultAction = action;
        long pos = player != null ? Math.max(0L, player.getCurrentPosition()) : 0L;
        long dur = player != null ? Math.max(0L, player.getDuration()) : 0L;
        Intent out = new Intent();
        out.putExtra(RES_ID, itemId);
        out.putExtra(RES_POS, pos / 1000.0);
        out.putExtra(RES_DUR, dur / 1000.0);
        out.putExtra(RES_ACTION, resultAction);
        setResult(RESULT_OK, out);
        finish();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (receiverRegistered) {
            try { unregisterReceiver(pipReceiver); } catch (Exception ignored) {}
            receiverRegistered = false;
        }
        MainActivity.unregisterMediaTarget(this);
        MainActivity.stopExternalMediaService(this);
        releaseExoPlayer();
        super.onDestroy();
    }
}
