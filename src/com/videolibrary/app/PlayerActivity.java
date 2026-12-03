package com.videolibrary.app;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.util.Rational;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pantalla del reproductor: imagen, controles, gestos, bloqueo y PiP. La reproducción vive en
 * {@link PlaybackService}, así el sonido puede seguir con la pantalla apagada (modo audio) o en la TV.
 */
public class PlayerActivity extends Activity implements PlaybackService.Listener {

    static final String EXTRA_URIS = "uris";
    static final String EXTRA_TITLES = "titles";
    static final String EXTRA_PATHS = "paths";
    static final String EXTRA_INDEX = "index";

    private static final String ACTION_PIP = "com.videolibrary.app.PIP";
    private static final int REQ_SUB = 10;
    private static final int ASPECT_FIT = 0, ASPECT_FILL = 1, ASPECT_STRETCH = 2, ASPECT_ORIGINAL = 3;
    private static final String[] ASPECT_NAMES = {"Ajustar", "Rellenar", "Estirar", "Original"};
    private static final float[] SPEEDS = {0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private Prefs prefs;
    private AudioManager audio;

    private FrameLayout root;
    private SurfaceView surface;
    private View controls, topBar, bottomBar, centerBar, resumeBox, modeOverlay;
    private TextView titleV, queueInfo, timeCur, timeTotal, subsV, gestureV, resumeText, resumeBtn, modeText, modeSub;
    private ImageButton btnPlay, btnPrev, btnNext, btnUnlock, btnQueue, btnCast, btnAudioMode;
    private ImageView loading, subsImg, modeIcon;
    private WavyProgress seek;
    private GradientDrawable playShape;
    private ObjectAnimator loadingAnim;

    private PlaybackService svc;
    private boolean bound;
    /** Cola recibida por el intent, pendiente de entregar al servicio. */
    private List<String> pUris, pTitles, pPaths;
    private int pIndex;

    private int videoW, videoH;
    private int aspect = ASPECT_FIT;
    private boolean locked;
    private boolean controlsVisible = true;
    private boolean orientationSet;
    private boolean lastPlaying;

    // ------------------------------------------------------------------ ciclo de vida

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().getAttributes().layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        setContentView(R.layout.player);
        bindViews();
        hideSystemBars();
        readIntent(getIntent());
        Intent si = new Intent(this, PlaybackService.class);
        startService(si);
        bindService(si, connection, Context.BIND_AUTO_CREATE);
        registerReceiver(pipReceiver, new IntentFilter(ACTION_PIP), Context.RECEIVER_NOT_EXPORTED);
    }

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder b) {
            svc = ((PlaybackService.LocalBinder) b).service();
            bound = true;
            svc.setListener(PlayerActivity.this);
            svc.player().setVideoSurfaceHolder(surface.getHolder());
            svc.setVideoVisible(true);
            if (pUris != null) {
                svc.setQueue(pUris, pTitles, pPaths, pIndex);
                pUris = null;
            } else if (!svc.hasQueue()) {
                finish();
                return;
            } else {
                onItemChanged();
            }
            applySubtitleStyle();
            onStateChanged();
            setControls(true, true);
            tick.run();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            svc = null;
            bound = false;
        }
    };

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (readIntent(intent) && svc != null) {
            orientationSet = false;
            svc.setQueue(pUris, pTitles, pPaths, pIndex);
            pUris = null;
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (svc != null) {
            svc.setVideoVisible(true);
            onStateChanged();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (svc == null || isChangingConfigurations()) return;
        if (svc.backgroundAllowed()) {
            // Sigue sonando: la imagen se desactiva para ahorrar batería hasta volver
            svc.setVideoVisible(false);
        } else {
            svc.pause();
        }
        svc.saveProgress(true);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        main.removeCallbacksAndMessages(null);
        try {
            unregisterReceiver(pipReceiver);
        } catch (Exception ignored) {
        }
        if (svc != null) {
            svc.player().clearVideoSurfaceHolder(surface.getHolder());
            svc.setListener(null);
            if (isFinishing() && !keepPlayingAfterClose()) svc.shutdown();
            else if (isFinishing()) svc.setVideoVisible(false);
        }
        if (bound) unbindService(connection);
        bound = false;
    }

    /** Al cerrar el reproductor sigue sonando si se está enviando a la TV o en modo audio. */
    private boolean keepPlayingAfterClose() {
        return svc != null && (svc.isCasting() || (svc.audioMode() && svc.isPlaying()));
    }

    @Override
    public void onBackPressed() {
        if (locked) {
            flashUnlock();
            return;
        }
        if (svc != null && svc.audioMode() && svc.isPlaying())
            Toast.makeText(this, "Sigue sonando · controles en la notificación", Toast.LENGTH_SHORT).show();
        super.onBackPressed();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        root.post(this::layoutSurface);
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration cfg) {
        super.onPictureInPictureModeChanged(inPip, cfg);
        if (inPip) {
            setControls(false, false);
            resumeBox.setVisibility(View.GONE);
            gestureV.setVisibility(View.GONE);
            btnUnlock.setVisibility(View.GONE);
            subsV.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        } else {
            applySubSize();
            hideSystemBars();
        }
        root.post(this::layoutSurface);
    }

    // ------------------------------------------------------------------ intent / cola

    private boolean readIntent(Intent intent) {
        String[] u = intent.getStringArrayExtra(EXTRA_URIS);
        if (u != null && u.length > 0) {
            String[] t = intent.getStringArrayExtra(EXTRA_TITLES);
            String[] p = intent.getStringArrayExtra(EXTRA_PATHS);
            pUris = new ArrayList<>();
            pTitles = new ArrayList<>();
            pPaths = new ArrayList<>();
            for (int i = 0; i < u.length; i++) {
                pUris.add(u[i]);
                pTitles.add(t != null && i < t.length && t[i] != null ? t[i] : "Vídeo");
                pPaths.add(p != null && i < p.length ? p[i] : null);
            }
            pIndex = Math.max(0, Math.min(u.length - 1, intent.getIntExtra(EXTRA_INDEX, 0)));
            intent.removeExtra(EXTRA_URIS);
            return true;
        }
        Uri data = intent.getData();
        if (data == null) return false;
        pUris = new ArrayList<>();
        pTitles = new ArrayList<>();
        pPaths = new ArrayList<>();
        pUris.add(data.toString());
        pTitles.add(displayName(data));
        pPaths.add("file".equals(data.getScheme()) ? data.getPath() : null);
        pIndex = 0;
        intent.setData(null);
        return true;
    }

    private String displayName(Uri u) {
        if (ContentResolver.SCHEME_CONTENT.equals(u.getScheme())) {
            try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
            } catch (Exception ignored) {
            }
        }
        String last = u.getLastPathSegment();
        return last != null ? Uri.decode(last) : "Vídeo";
    }

    private void updateTitle() {
        if (svc == null || !svc.hasQueue()) return;
        titleV.setText(svc.currentTitle());
        int n = svc.uris.size();
        boolean multi = n > 1;
        queueInfo.setVisibility(multi || svc.isCasting() ? View.VISIBLE : View.GONE);
        queueInfo.setText(svc.isCasting() ? "En " + svc.castName() + (multi ? "  ·  " + (svc.index + 1) + " de " + n : "")
                : (svc.index + 1) + " de " + n);
        setEnabledAlpha(btnPrev, multi && svc.index > 0);
        setEnabledAlpha(btnNext, multi && svc.index < n - 1);
        btnQueue.setVisibility(multi ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------------ vistas

    private void bindViews() {
        root = findViewById(R.id.player_root);
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) v.post(this::layoutSurface);
        });
        surface = findViewById(R.id.surface);
        controls = findViewById(R.id.controls);
        topBar = findViewById(R.id.top_bar);
        bottomBar = findViewById(R.id.bottom_bar);
        centerBar = findViewById(R.id.center_bar);
        resumeBox = findViewById(R.id.resume_box);
        resumeText = findViewById(R.id.resume_text);
        resumeBtn = findViewById(R.id.resume_btn);
        modeOverlay = findViewById(R.id.mode_overlay);
        modeText = findViewById(R.id.mode_text);
        modeSub = findViewById(R.id.mode_sub);
        modeIcon = findViewById(R.id.mode_icon);
        titleV = findViewById(R.id.title);
        queueInfo = findViewById(R.id.queue_info);
        timeCur = findViewById(R.id.time_cur);
        timeTotal = findViewById(R.id.time_total);
        subsV = findViewById(R.id.subs);
        subsImg = findViewById(R.id.subs_img);
        gestureV = findViewById(R.id.gesture);
        btnPlay = findViewById(R.id.btn_play);
        btnPrev = findViewById(R.id.btn_prev);
        btnNext = findViewById(R.id.btn_next);
        btnUnlock = findViewById(R.id.btn_unlock);
        btnQueue = findViewById(R.id.btn_queue);
        btnCast = findViewById(R.id.btn_cast);
        btnAudioMode = findViewById(R.id.btn_audio_mode);
        loading = findViewById(R.id.loading);
        seek = findViewById(R.id.seek);

        applySubSize();

        playShape = new GradientDrawable();
        playShape.setColor(getColor(R.color.primary_container));
        playShape.setCornerRadius(dp(44));
        btnPlay.setBackground(playShape);

        seek.setInteractive(true);
        seek.setColors(0xFFFFFFFF, 0x66FFFFFF);
        seek.setStroke(4);
        seek.setListener(new WavyProgress.Listener() {
            @Override
            public void onSeekStart() {
                main.removeCallbacks(hideControls);
            }

            @Override
            public void onSeekChange(float f) {
                if (svc != null && svc.duration() > 0) timeCur.setText(fmt((long) (f * svc.duration())));
            }

            @Override
            public void onSeekEnd(float f) {
                if (svc != null && svc.duration() > 0) seekTo((long) (f * svc.duration()));
                scheduleHide();
            }
        });

        findViewById(R.id.btn_back).setOnClickListener(v -> onBackPressed());
        btnPlay.setOnClickListener(v -> togglePlay());
        findViewById(R.id.btn_rew).setOnClickListener(v -> seekBy(-prefs.seekSeconds() * 1000L));
        findViewById(R.id.btn_fwd).setOnClickListener(v -> seekBy(prefs.seekSeconds() * 1000L));
        btnPrev.setOnClickListener(v -> {
            if (svc != null) svc.playIndex(svc.index - 1);
        });
        btnNext.setOnClickListener(v -> {
            if (svc != null) svc.next();
        });
        findViewById(R.id.btn_audio).setOnClickListener(v -> chooseAudio());
        findViewById(R.id.btn_subs).setOnClickListener(v -> chooseSubs());
        findViewById(R.id.btn_speed).setOnClickListener(v -> chooseSpeed());
        btnQueue.setOnClickListener(v -> chooseQueue());
        btnCast.setOnClickListener(v -> chooseCast());
        btnAudioMode.setOnClickListener(v -> toggleAudioMode());
        findViewById(R.id.btn_lock).setOnClickListener(v -> lock());
        btnUnlock.setOnClickListener(v -> unlock());
        findViewById(R.id.btn_aspect).setOnClickListener(v -> {
            aspect = (aspect + 1) % 4;
            layoutSurface();
            showGesture(R.drawable.ic_aspect, ASPECT_NAMES[aspect]);
            scheduleHide();
        });
        findViewById(R.id.btn_rotate).setOnClickListener(v -> {
            boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            setRequestedOrientation(landscape ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            orientationSet = true;
            scheduleHide();
        });
        findViewById(R.id.btn_pip).setOnClickListener(v -> enterPip());

        for (int id : new int[]{R.id.btn_audio, R.id.btn_subs, R.id.btn_speed, R.id.btn_queue, R.id.btn_lock,
                R.id.btn_aspect, R.id.btn_rotate, R.id.btn_pip, R.id.btn_cast, R.id.btn_audio_mode}) {
            findViewById(id).setOnLongClickListener(v -> {
                Toast.makeText(this, v.getContentDescription(), Toast.LENGTH_SHORT).show();
                return true;
            });
        }

        setupGestures();

        root.setOnApplyWindowInsetsListener((v, ins) -> {
            Insets b = ins.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            topBar.setPadding(dp(8) + b.left, b.top, dp(8) + b.right, 0);
            bottomBar.setPadding(dp(20) + b.left, 0, dp(20) + b.right, dp(8) + b.bottom);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) subsV.getLayoutParams();
            lp.bottomMargin = dp(36) + b.bottom;
            subsV.setLayoutParams(lp);
            FrameLayout.LayoutParams lp2 = (FrameLayout.LayoutParams) subsImg.getLayoutParams();
            lp2.bottomMargin = dp(24) + b.bottom;
            subsImg.setLayoutParams(lp2);
            return WindowInsets.CONSUMED;
        });
    }

    private void applySubSize() {
        int s = prefs.subSize();
        subsV.setTextSize(TypedValue.COMPLEX_UNIT_SP, s == 0 ? 16 : s == 2 ? 26 : 20);
    }

    private void applySubtitleStyle() {
        subsV.setBackgroundColor(0x00000000);
    }

    private void hideSystemBars() {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.hide(WindowInsets.Type.systemBars());
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    // ------------------------------------------------------------------ eventos del servicio

    @Override
    public void onStateChanged() {
        if (svc == null) return;
        boolean playing = svc.isPlaying();
        showLoading(svc.isBuffering() && !svc.audioMode());
        long d = svc.duration();
        timeTotal.setText(d > 0 ? fmt(d) : "--:--");
        if (playing != lastPlaying) {
            lastPlaying = playing;
            updatePlayButton();
            scheduleHide();
        }
        // En modo audio o en la TV la pantalla puede apagarse
        root.setKeepScreenOn(playing && !svc.audioMode() && !svc.isCasting());
        updateModeOverlay();
        updateTitle();
        updatePipParams();
    }

    @Override
    public void onItemChanged() {
        orientationSet = false;
        subsV.setText("");
        subsImg.setVisibility(View.GONE);
        resumeBox.setVisibility(View.GONE);
        updateTitle();
        updatePlayButton();
        setControls(true, true);
    }

    @Override
    public void onVideoSize(int w, int h, float ratio) {
        videoW = Math.round(w * (ratio > 0 ? ratio : 1f));
        videoH = h;
        layoutSurface();
        applyAutoOrientation();
        updatePipParams();
    }

    @Override
    public void onCues(CueGroup group) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        Cue bitmapCue = null;
        for (Cue c : group.cues) {
            if (c.bitmap != null) {
                bitmapCue = c;
            } else if (c.text != null) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(c.text);
            }
        }
        subsV.setText(sb);
        if (bitmapCue != null && root.getWidth() > 0) {
            subsImg.setImageBitmap(bitmapCue.bitmap);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) subsImg.getLayoutParams();
            float size = bitmapCue.size != Cue.DIMEN_UNSET ? bitmapCue.size : 0.8f;
            int base = surface.getWidth() > 0 ? surface.getWidth() : root.getWidth();
            lp.width = Math.round(base * size);
            subsImg.setLayoutParams(lp);
            subsImg.setVisibility(View.VISIBLE);
        } else {
            subsImg.setVisibility(View.GONE);
        }
    }

    @Override
    public void onError(String message) {
        showLoading(false);
        if (isFinishing() || svc == null) return;
        final String uri = svc.currentUri();
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("No se puede reproducir")
                .setMessage(message + "\n\n" + svc.currentTitle())
                .setNegativeButton("Cerrar", (d, w) -> {
                    if (svc != null && svc.uris.size() == 1 && !svc.isCasting()) finish();
                });
        if (uri != null && !uri.startsWith("file:") && !svc.isCasting()) {
            final String open = uri.startsWith("smb://") ? SmbProxy.get(this).url(uri) : uri;
            b.setPositiveButton("Abrir con otra app", (d, w) -> {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(Uri.parse(open), "video/*");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    startActivity(Intent.createChooser(i, "Abrir con"));
                    finish();
                } catch (Exception ignored) {
                }
            });
        }
        if (svc.index < svc.uris.size() - 1) b.setNeutralButton("Siguiente", (d, w) -> svc.next());
        b.show();
    }

    @Override
    public void onResumeInfo(boolean resumed, long savedPos) {
        showResumeBox(resumed, savedPos);
    }

    @Override
    public void onTracksInfo(String warning) {
        Toast.makeText(this, warning, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onFinished() {
        finish();
    }

    // ------------------------------------------------------------------ reproducción

    private void togglePlay() {
        if (svc == null) return;
        svc.toggle();
        scheduleHide();
    }

    private void updatePlayButton() {
        boolean playing = svc != null && svc.isPlaying();
        btnPlay.setImageResource(playing ? R.drawable.ic_pause_big : R.drawable.ic_play_big);
        float target = dp(playing ? 28 : 44);
        ValueAnimator a = ValueAnimator.ofFloat(playShape.getCornerRadius(), target);
        a.setDuration(350);
        a.setInterpolator(new OvershootInterpolator(1.6f));
        a.addUpdateListener(an -> playShape.setCornerRadius((float) an.getAnimatedValue()));
        a.start();
        seek.setAnimating(playing);
    }

    private void seekBy(long delta) {
        if (svc == null) return;
        svc.seekBy(delta);
        showGesture(delta < 0 ? R.drawable.ic_rewind : R.drawable.ic_forward,
                (delta < 0 ? "−" : "+") + Math.abs(delta / 1000) + " s");
        scheduleHide();
    }

    private void seekTo(long t) {
        if (svc == null) return;
        svc.seekTo(t);
        long d = svc.duration();
        seek.setProgress(d > 0 ? (float) t / d : 0);
        timeCur.setText(fmt(t));
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            main.removeCallbacks(this);
            if (svc == null) return;
            long pos = svc.position(), dur = svc.duration();
            if (!seek.isDragging()) {
                seek.setProgress(dur > 0 ? (float) pos / dur : 0);
                timeCur.setText(fmt(pos));
            }
            seek.setSecondary(svc.buffered());
            main.postDelayed(this, 250);
        }
    };

    // ------------------------------------------------------------------ modo audio y TV

    private void toggleAudioMode() {
        if (svc == null) return;
        boolean on = !svc.audioMode();
        svc.setAudioMode(on);
        showGesture(on ? R.drawable.ic_headphones : R.drawable.ic_movie, on ? "Modo audio" : "Vídeo");
        if (on) Toast.makeText(this, "Puedes apagar la pantalla o salir: el sonido sigue", Toast.LENGTH_SHORT).show();
        scheduleHide();
    }

    private void updateModeOverlay() {
        if (svc == null) return;
        boolean audioMode = svc.audioMode(), casting = svc.isCasting();
        btnAudioMode.setImageTintList(ColorStateList.valueOf(audioMode ? getColor(R.color.primary_container) : 0xFFFFFFFF));
        btnCast.setImageResource(casting ? R.drawable.ic_cast_connected : R.drawable.ic_cast);
        btnCast.setImageTintList(ColorStateList.valueOf(casting ? getColor(R.color.primary_container) : 0xFFFFFFFF));
        if (casting || audioMode) {
            modeOverlay.setVisibility(View.VISIBLE);
            modeIcon.setImageResource(casting ? R.drawable.ic_cast_connected : R.drawable.ic_headphones);
            modeText.setText(casting ? "Reproduciendo en " + svc.castName() : "Modo audio");
            modeSub.setText(casting ? "Usa estos controles o los de la notificación"
                    : "Puedes apagar la pantalla: el sonido sigue");
            // Sin imagen: pantalla negra (el vídeo no se decodifica, ahorra batería)
            surface.setVisibility(View.INVISIBLE);
            subsV.setVisibility(View.GONE);
        } else {
            modeOverlay.setVisibility(View.GONE);
            surface.setVisibility(View.VISIBLE);
            subsV.setVisibility(View.VISIBLE);
        }
    }

    private void chooseCast() {
        if (svc == null) return;
        if (svc.isCasting()) {
            new AlertDialog.Builder(this).setTitle(svc.castName())
                    .setMessage("El vídeo se está viendo en la TV.")
                    .setPositiveButton("Dejar de enviar", (d, w) -> {
                        svc.stopCasting();
                        updateTitle();
                    })
                    .setNegativeButton("Cerrar", null).show();
            return;
        }
        // Diálogo propio (rótulo + lista): un AlertDialog con mensaje no enseña la lista
        final List<CastClient.Device> devices = new ArrayList<>();
        final ArrayAdapter<CastClient.Device> ad = new ArrayAdapter<CastClient.Device>(this,
                android.R.layout.simple_list_item_2, android.R.id.text1, devices) {
            @Override
            public View getView(int pos, View cv, android.view.ViewGroup parent) {
                View v = super.getView(pos, cv, parent);
                CastClient.Device d = getItem(pos);
                ((TextView) v.findViewById(android.R.id.text2)).setText(
                        (d.model != null && !d.model.isEmpty() ? d.model + "  ·  " : "") + d.host);
                return v;
            }
        };
        float dp = getResources().getDisplayMetrics().density;
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        final TextView status = new TextView(this);
        status.setText("Buscando Chromecast y TV con Google TV en tu red…");
        status.setTextSize(15);
        status.setPadding(Math.round(24 * dp), Math.round(8 * dp), Math.round(24 * dp), Math.round(8 * dp));
        box.addView(status);
        final android.widget.ListView lv = new android.widget.ListView(this);
        lv.setAdapter(ad);
        box.addView(lv, new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        final AlertDialog dlg = new AlertDialog.Builder(this).setTitle("Enviar a la TV")
                .setView(box)
                .setNegativeButton("Cancelar", null).create();
        lv.setOnItemClickListener((p, v, w, id) -> {
            dlg.dismiss();
            CastClient.Device dev = devices.get(w);
            if (svc.castTo(dev)) {
                Toast.makeText(this, "Conectando con " + dev.name + "…", Toast.LENGTH_SHORT).show();
                updateTitle();
            } else {
                Toast.makeText(this, "Conéctate a una Wi-Fi para enviar a la TV", Toast.LENGTH_LONG).show();
            }
        });
        dlg.setOnDismissListener(d -> CastClient.stopDiscovery(this));
        dlg.show();
        CastClient.discover(this, list -> {
            devices.clear();
            devices.addAll(list);
            ad.notifyDataSetChanged();
            status.setText(devices.size() == 1 ? "1 dispositivo encontrado · sigue buscando…"
                    : devices.size() + " dispositivos encontrados · sigue buscando…");
        }, 10000);
        main.postDelayed(() -> {
            if (!dlg.isShowing()) return;
            status.setText(devices.isEmpty()
                    ? "No se encontró ningún Chromecast. Comprueba que esté encendido y en la misma Wi-Fi."
                    : "Elige dónde verlo");
        }, 10000);
    }

    // ------------------------------------------------------------------ tamaño de imagen

    private void layoutSurface() {
        int cw = root.getWidth(), ch = root.getHeight();
        if (cw == 0 || ch == 0 || videoW == 0 || videoH == 0) return;
        int w, h;
        float va = (float) videoW / videoH, ca = (float) cw / ch;
        switch (aspect) {
            case ASPECT_FILL:
                if (va > ca) {
                    h = ch;
                    w = Math.round(ch * va);
                } else {
                    w = cw;
                    h = Math.round(cw / va);
                }
                break;
            case ASPECT_STRETCH:
                w = cw;
                h = ch;
                break;
            case ASPECT_ORIGINAL:
                w = Math.min(videoW, cw * 3);
                h = Math.min(videoH, ch * 3);
                break;
            default:
                if (va > ca) {
                    w = cw;
                    h = Math.round(cw / va);
                } else {
                    h = ch;
                    w = Math.round(ch * va);
                }
        }
        surface.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
    }

    private void applyAutoOrientation() {
        if (orientationSet || !prefs.autoRotate() || videoW == 0 || isInPictureInPictureMode()) return;
        orientationSet = true;
        setRequestedOrientation(videoW >= videoH ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
    }

    // ------------------------------------------------------------------ controles

    private final Runnable hideControls = () -> setControls(false, true);

    private void scheduleHide() {
        main.removeCallbacks(hideControls);
        if (svc != null && svc.isPlaying() && !svc.audioMode() && !svc.isCasting())
            main.postDelayed(hideControls, 3500);
    }

    private void setControls(boolean show, boolean animate) {
        controlsVisible = show && !locked;
        main.removeCallbacks(hideControls);
        if (controlsVisible) {
            controls.setVisibility(View.VISIBLE);
            if (animate) {
                controls.setAlpha(0f);
                controls.animate().alpha(1f).setDuration(180).start();
                centerBar.setScaleX(0.85f);
                centerBar.setScaleY(0.85f);
                centerBar.animate().scaleX(1f).scaleY(1f).setDuration(380)
                        .setInterpolator(new OvershootInterpolator(1.6f)).start();
            } else {
                controls.setAlpha(1f);
            }
            scheduleHide();
        } else {
            if (animate) {
                controls.animate().alpha(0f).setDuration(200)
                        .withEndAction(() -> {
                            if (!controlsVisible) controls.setVisibility(View.GONE);
                        }).start();
            } else {
                controls.setVisibility(View.GONE);
            }
            hideSystemBars();
        }
    }

    private void lock() {
        locked = true;
        setControls(false, true);
        flashUnlock();
        Toast.makeText(this, "Pantalla bloqueada", Toast.LENGTH_SHORT).show();
    }

    private void unlock() {
        locked = false;
        btnUnlock.setVisibility(View.GONE);
        setControls(true, true);
    }

    private final Runnable hideUnlock = () -> btnUnlock.animate().alpha(0f).setDuration(250)
            .withEndAction(() -> btnUnlock.setVisibility(View.GONE)).start();

    private void flashUnlock() {
        btnUnlock.setVisibility(View.VISIBLE);
        btnUnlock.setAlpha(1f);
        main.removeCallbacks(hideUnlock);
        main.postDelayed(hideUnlock, 2500);
    }

    private final Runnable hideGesture = () -> gestureV.animate().alpha(0f).setDuration(200)
            .withEndAction(() -> gestureV.setVisibility(View.GONE)).start();

    private void showGesture(int icon, String text) {
        gestureV.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        gestureV.setText(text);
        if (gestureV.getVisibility() != View.VISIBLE) {
            gestureV.setVisibility(View.VISIBLE);
            gestureV.setScaleX(0.8f);
            gestureV.setScaleY(0.8f);
            gestureV.animate().scaleX(1f).scaleY(1f).setDuration(300)
                    .setInterpolator(new OvershootInterpolator(2f)).start();
        }
        gestureV.animate().cancel();
        gestureV.setAlpha(1f);
        main.removeCallbacks(hideGesture);
        main.postDelayed(hideGesture, 700);
    }

    private void showLoading(boolean show) {
        if (show) {
            loading.setVisibility(View.VISIBLE);
            if (loadingAnim == null) {
                loadingAnim = ObjectAnimator.ofFloat(loading, View.ROTATION, 0f, 360f);
                loadingAnim.setDuration(1400);
                loadingAnim.setRepeatCount(ValueAnimator.INFINITE);
                loadingAnim.setInterpolator(new LinearInterpolator());
            }
            if (!loadingAnim.isStarted()) loadingAnim.start();
        } else {
            loading.setVisibility(View.GONE);
            if (loadingAnim != null) loadingAnim.cancel();
        }
    }

    private final Runnable hideResume = () -> resumeBox.animate().alpha(0f).translationY(-dp(20)).setDuration(250)
            .withEndAction(() -> resumeBox.setVisibility(View.GONE)).start();

    private void showResumeBox(boolean resumed, final long savedPos) {
        if (resumed) {
            resumeText.setText("Reanudado en " + fmt(savedPos));
            resumeBtn.setText("Desde el principio");
            resumeBtn.setOnClickListener(v -> {
                seekTo(0);
                hideResume.run();
            });
        } else {
            resumeText.setText("Visto hasta " + fmt(savedPos));
            resumeBtn.setText("Continuar");
            resumeBtn.setOnClickListener(v -> {
                seekTo(savedPos);
                hideResume.run();
            });
        }
        resumeBox.setVisibility(View.VISIBLE);
        resumeBox.setAlpha(0f);
        resumeBox.setTranslationY(-dp(20));
        resumeBox.animate().alpha(1f).translationY(0).setDuration(350)
                .setInterpolator(new OvershootInterpolator(1.4f)).start();
        main.removeCallbacks(hideResume);
        main.postDelayed(hideResume, 7000);
    }

    // ------------------------------------------------------------------ gestos

    private static final int G_NONE = 0, G_SEEK = 1, G_BRIGHT = 2, G_VOLUME = 3;
    private int gestureMode;
    private long gestureStartPos, gestureTarget;
    private float gestureStartValue;

    private void setupGestures() {
        final GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                gestureMode = G_NONE;
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (locked) flashUnlock();
                else setControls(!controlsVisible, true);
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (locked || svc == null) return true;
                float w = root.getWidth();
                long step = prefs.seekSeconds() * 1000L;
                if (e.getX() < w / 3) seekBy(-step);
                else if (e.getX() > w * 2 / 3) seekBy(step);
                else togglePlay();
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (locked || e1 == null || svc == null) return false;
                float w = root.getWidth(), h = root.getHeight();
                if (e1.getX() < dp(28) || e1.getX() > w - dp(28) || e1.getY() < dp(56) || e1.getY() > h - dp(56))
                    return false;
                float totalX = e2.getX() - e1.getX(), totalY = e2.getY() - e1.getY();
                if (gestureMode == G_NONE) {
                    if (Math.abs(totalX) > Math.abs(totalY)) {
                        if (svc.duration() <= 0) return false;
                        gestureMode = G_SEEK;
                        gestureStartPos = svc.position();
                    } else if (e1.getX() < w / 2) {
                        gestureMode = G_BRIGHT;
                        float b = getWindow().getAttributes().screenBrightness;
                        if (b < 0) {
                            try {
                                b = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS) / 255f;
                            } catch (Exception ex) {
                                b = 0.5f;
                            }
                        }
                        gestureStartValue = b;
                    } else {
                        gestureMode = G_VOLUME;
                        gestureStartValue = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                    }
                }
                if (gestureMode == G_SEEK) {
                    long dur = svc.duration();
                    long range = Math.min(Math.max(dur, 60000), 180000);
                    gestureTarget = Math.max(0, Math.min(dur, gestureStartPos + (long) (totalX / w * range)));
                    long diff = gestureTarget - gestureStartPos;
                    showGesture(diff < 0 ? R.drawable.ic_rewind : R.drawable.ic_forward,
                            fmt(gestureTarget) + "  (" + (diff < 0 ? "−" : "+") + fmt(Math.abs(diff)) + ")");
                } else if (gestureMode == G_BRIGHT) {
                    float b = Math.max(0.01f, Math.min(1f, gestureStartValue - totalY / h * 1.2f));
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = b;
                    getWindow().setAttributes(lp);
                    showGesture(R.drawable.ic_brightness, Math.round(b * 100) + " %");
                } else if (gestureMode == G_VOLUME) {
                    int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    int v = Math.round(Math.max(0, Math.min(max, gestureStartValue - totalY / h * max * 1.2f)));
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
                    showGesture(R.drawable.ic_volume, Math.round(100f * v / max) + " %");
                }
                return true;
            }
        });
        View touch = findViewById(R.id.touch);
        touch.setOnTouchListener((v, e) -> {
            boolean r = gd.onTouchEvent(e);
            int a = e.getActionMasked();
            if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) && gestureMode == G_SEEK) {
                seekTo(gestureTarget);
                gestureMode = G_NONE;
            }
            return r;
        });
    }

    // ------------------------------------------------------------------ diálogos

    private void chooseSpeed() {
        if (svc == null) return;
        String[] labels = new String[SPEEDS.length];
        int checked = 3;
        for (int i = 0; i < SPEEDS.length; i++) {
            labels[i] = String.format(Locale.getDefault(), "%.2gx", SPEEDS[i]).replace(".", ",");
            if (SPEEDS[i] == 1f) labels[i] = "Normal (1x)";
            if (Math.abs(SPEEDS[i] - svc.speed()) < 0.01f) checked = i;
        }
        new AlertDialog.Builder(this).setTitle("Velocidad")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    svc.setSpeed(SPEEDS[w]);
                    showGesture(R.drawable.ic_speed, labels[w]);
                    d.dismiss();
                }).show();
    }

    private void chooseAudio() {
        if (svc == null) return;
        final List<PlaybackService.TrackOption> tracks = svc.tracks(C.TRACK_TYPE_AUDIO);
        if (tracks.isEmpty()) {
            Toast.makeText(this, "No hay pistas de audio", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[tracks.size()];
        int checked = -1;
        for (int i = 0; i < tracks.size(); i++) {
            labels[i] = tracks.get(i).label;
            if (tracks.get(i).selected) checked = i;
        }
        new AlertDialog.Builder(this).setTitle("Pista de audio")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    PlaybackService.TrackOption o = tracks.get(w);
                    if (!o.supported) {
                        Toast.makeText(this, "Este teléfono no puede decodificar esa pista", Toast.LENGTH_LONG).show();
                    } else {
                        svc.selectTrack(o);
                    }
                    d.dismiss();
                }).show();
    }

    private void chooseSubs() {
        if (svc == null) return;
        final List<PlaybackService.TrackOption> tracks = svc.tracks(C.TRACK_TYPE_TEXT);
        final List<String> labels = new ArrayList<>();
        labels.add("Desactivados");
        int checked = 0;
        for (int i = 0; i < tracks.size(); i++) {
            labels.add(tracks.get(i).label);
            if (tracks.get(i).selected) checked = i + 1;
        }
        labels.add("Cargar archivo .srt…");
        final int loadIdx = labels.size() - 1;
        new AlertDialog.Builder(this).setTitle("Subtítulos")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, w) -> {
                    d.dismiss();
                    if (w == loadIdx) {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/x-subrip", "text/plain",
                                "application/octet-stream", "text/*"});
                        try {
                            startActivityForResult(i, REQ_SUB);
                        } catch (Exception e) {
                            Toast.makeText(this, "No hay explorador de archivos", Toast.LENGTH_SHORT).show();
                        }
                    } else if (w == 0) {
                        svc.disableSubtitles();
                        subsV.setText("");
                        subsImg.setVisibility(View.GONE);
                    } else {
                        PlaybackService.TrackOption o = tracks.get(w - 1);
                        if (!o.supported) Toast.makeText(this, "Formato de subtítulos no compatible", Toast.LENGTH_LONG).show();
                        else svc.selectTrack(o);
                    }
                }).show();
    }

    private void chooseQueue() {
        if (svc == null) return;
        String[] labels = svc.titles.toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle("Cola de reproducción")
                .setSingleChoiceItems(labels, svc.index, (d, w) -> {
                    d.dismiss();
                    if (w != svc.index) svc.playIndex(w);
                }).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SUB && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri u = data.getData();
            io.execute(() -> {
                File f = PlaybackService.copyAsUtf8(this, u, null);
                main.post(() -> {
                    if (f != null && svc != null) {
                        svc.addSubtitle(f.getAbsolutePath());
                        Toast.makeText(this, "Subtítulos cargados", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this, "No se pudieron cargar los subtítulos", Toast.LENGTH_SHORT).show();
                    }
                });
            });
        }
    }

    // ------------------------------------------------------------------ PiP

    private PictureInPictureParams buildPipParams() {
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
        if (videoW > 0 && videoH > 0) {
            Rational r = new Rational(videoW, videoH);
            float f = r.floatValue();
            if (f > 2.39f) r = new Rational(239, 100);
            else if (f < 1 / 2.39f) r = new Rational(100, 239);
            b.setAspectRatio(r);
        }
        boolean playing = svc != null && svc.isPlaying();
        List<RemoteAction> actions = new ArrayList<>();
        actions.add(action(R.drawable.ic_rewind, "Retroceder", "rew", 1));
        actions.add(action(playing ? R.drawable.ic_pause : R.drawable.ic_play, playing ? "Pausar" : "Reproducir",
                "toggle", 2));
        actions.add(action(R.drawable.ic_forward, "Avanzar", "fwd", 3));
        b.setActions(actions);
        boolean pipOk = svc != null && !svc.audioMode() && !svc.isCasting();
        b.setAutoEnterEnabled(prefs.autoPip() && playing && pipOk);
        b.setSeamlessResizeEnabled(true);
        return b.build();
    }

    private RemoteAction action(int icon, String title, String cmd, int req) {
        Intent i = new Intent(ACTION_PIP).setPackage(getPackageName()).putExtra("cmd", cmd);
        PendingIntent pi = PendingIntent.getBroadcast(this, req, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new RemoteAction(Icon.createWithResource(this, icon), title, title, pi);
    }

    private void updatePipParams() {
        try {
            setPictureInPictureParams(buildPipParams());
        } catch (Exception ignored) {
        }
    }

    private void enterPip() {
        try {
            enterPictureInPictureMode(buildPipParams());
        } catch (Exception e) {
            Toast.makeText(this, "Ventana flotante no disponible", Toast.LENGTH_SHORT).show();
        }
    }

    private final BroadcastReceiver pipReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String cmd = i.getStringExtra("cmd");
            if ("toggle".equals(cmd)) togglePlay();
            else if ("rew".equals(cmd)) seekBy(-prefs.seekSeconds() * 1000L);
            else if ("fwd".equals(cmd)) seekBy(prefs.seekSeconds() * 1000L);
        }
    };

    // ------------------------------------------------------------------ utilidades

    private void setEnabledAlpha(View v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.35f);
    }

    static String fmt(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec)
                : String.format(Locale.ROOT, "%d:%02d", m, sec);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
