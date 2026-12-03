package com.videolibrary.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.ThumbnailUtils;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Size;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.CueGroup;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Reproducción en un servicio (motor Media3/ExoPlayer): la pantalla del reproductor solo muestra la imagen,
 * así el sonido puede seguir con la pantalla apagada o fuera de la app ("modo audio"), con controles en la
 * notificación y en la pantalla de bloqueo. También envía el vídeo a un Chromecast.
 */
public class PlaybackService extends Service {

    static final String ACTION_TOGGLE = "com.videolibrary.app.TOGGLE";
    static final String ACTION_NEXT = "com.videolibrary.app.NEXT";
    static final String ACTION_PREV = "com.videolibrary.app.PREV";
    static final String ACTION_REW = "com.videolibrary.app.REW";
    static final String ACTION_FWD = "com.videolibrary.app.FWD";
    static final String ACTION_CLOSE = "com.videolibrary.app.CLOSE";

    private static final String CHANNEL = "playback";
    private static final int NOTIF_ID = 7;

    /** Lo que la pantalla del reproductor necesita saber. Todo se llama en el hilo principal. */
    interface Listener {
        void onStateChanged();

        void onItemChanged();

        void onVideoSize(int w, int h, float pixelRatio);

        void onCues(CueGroup cues);

        void onError(String message);

        void onResumeInfo(boolean resumed, long savedPos);

        void onTracksInfo(String warning);

        void onFinished();
    }

    final class LocalBinder extends Binder {
        PlaybackService service() {
            return PlaybackService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private Prefs prefs;
    private Db db;
    private ExoPlayer player;
    private MediaSession session;
    private Listener listener;

    final List<String> uris = new ArrayList<>();
    final List<String> titles = new ArrayList<>();
    final List<String> paths = new ArrayList<>();
    int index;

    private boolean audioMode;
    private boolean videoVisible = true;
    private boolean foreground;
    private boolean ended;
    private long lastSave;
    private float speed = 1f;
    private String externalSub;
    private Bitmap art;
    private String artFor;

    private CastClient cast;
    private String castName;

    // ------------------------------------------------------------------ ciclo de vida

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        db = Db.get(this);
        DefaultRenderersFactory rf = new DefaultRenderersFactory(this).setEnableDecoderFallback(true);
        player = new ExoPlayer.Builder(this, rf)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build();
        String lang = Locale.getDefault().getLanguage();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setPreferredAudioLanguage(lang)
                .setPreferredTextLanguage(lang)
                .build());
        player.addListener(playerListener);

        session = new MediaSession(this, "Vídeo");
        session.setCallback(sessionCallback);
        session.setSessionActivity(openPlayerIntent());
        session.setActive(true);

        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Reproducción", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Controles mientras se reproduce un vídeo o su audio");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null ? intent.getAction() : null;
        if (ACTION_TOGGLE.equals(a)) toggle();
        else if (ACTION_NEXT.equals(a)) next();
        else if (ACTION_PREV.equals(a)) prev();
        else if (ACTION_REW.equals(a)) seekBy(-prefs.seekSeconds() * 1000L);
        else if (ACTION_FWD.equals(a)) seekBy(prefs.seekSeconds() * 1000L);
        else if (ACTION_CLOSE.equals(a)) {
            shutdown();
            if (listener != null) listener.onFinished();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!isPlaying()) shutdown();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        saveProgress(false);
        main.removeCallbacksAndMessages(null);
        if (cast != null) {
            cast.stop();
            cast = null;
            SmbProxy.get(this).stopLan();
        }
        player.release();
        session.release();
        super.onDestroy();
    }

    /** Detiene todo y cierra el servicio. */
    void shutdown() {
        saveProgress(false);
        if (cast != null) {
            cast.stop();
            cast = null;
            SmbProxy.get(this).stopLan();
        }
        player.stop();
        stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
        getSystemService(NotificationManager.class).cancel(NOTIF_ID);
        stopSelf();
    }

    void setListener(Listener l) {
        listener = l;
    }

    // ------------------------------------------------------------------ cola

    /** Carga una cola nueva y empieza a reproducir. */
    void setQueue(List<String> u, List<String> t, List<String> p, int idx) {
        saveProgress(false);
        uris.clear();
        titles.clear();
        paths.clear();
        uris.addAll(u);
        titles.addAll(t);
        paths.addAll(p);
        index = Math.max(0, Math.min(u.size() - 1, idx));
        openCurrent(-1, true);
    }

    boolean hasQueue() {
        return !uris.isEmpty();
    }

    String currentUri() {
        return uris.isEmpty() ? null : uris.get(index);
    }

    String currentTitle() {
        return titles.isEmpty() ? "" : titles.get(index);
    }

    void playIndex(int i) {
        if (i < 0 || i >= uris.size()) return;
        saveProgress(false);
        index = i;
        openCurrent(-1, true);
    }

    void next() {
        if (index < uris.size() - 1) playIndex(index + 1);
    }

    void prev() {
        if (position() > 5000 || index == 0) seekTo(0);
        else playIndex(index - 1);
    }

    private static String playable(Context c, String uri) {
        return uri.startsWith("smb://") ? SmbProxy.get(c).url(uri) : uri;
    }

    private void openCurrent(long startPos, boolean play) {
        ended = false;
        externalSub = null;
        String uri = uris.get(index);
        long start = startPos;
        boolean showResume = false;
        long saved = 0;
        if (start < 0) {
            start = 0;
            Db.Progress pr = db.progress(uri);
            if (pr != null && !pr.watched && pr.position > 5000
                    && (pr.duration <= 0 || pr.position < pr.duration - 10000)) {
                saved = pr.position;
                int mode = prefs.resumeMode();
                if (mode == Prefs.RESUME_AUTO) {
                    start = saved;
                    showResume = true;
                } else if (mode == Prefs.RESUME_ASK) {
                    showResume = true;
                }
            }
        }
        if (cast != null) {
            castLoad(start);
        } else {
            String sub = prefs.autoSubs() ? findSubtitle(paths.get(index)) : null;
            externalSub = sub;
            player.setMediaItem(buildItem(uri, sub), start);
            player.setPlaybackParameters(new PlaybackParameters(speed));
            player.prepare();
            player.setPlayWhenReady(play);
        }
        updateSession();
        loadArt();
        if (listener != null) {
            listener.onItemChanged();
            if (showResume) {
                final boolean resumed = start > 0;
                final long sp = saved;
                main.post(() -> {
                    if (listener != null) listener.onResumeInfo(resumed, sp);
                });
            }
        }
        main.removeCallbacks(ticker);
        main.post(ticker);
    }

    private MediaItem buildItem(String uri, String subPath) {
        MediaItem.Builder b = new MediaItem.Builder().setUri(Uri.parse(playable(this, uri))).setMediaId(uri);
        if (subPath != null) {
            b.setSubtitleConfigurations(Collections.singletonList(
                    new MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(new File(subPath)))
                            .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                            .setLanguage(Locale.getDefault().getLanguage())
                            .setLabel("Archivo .srt")
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .build()));
        }
        return b.build();
    }

    /** Añade un .srt elegido por el usuario (se recarga el vídeo en la misma posición). */
    void addSubtitle(String utf8Path) {
        if (uris.isEmpty() || cast != null) return;
        long pos = player.getCurrentPosition();
        boolean play = player.getPlayWhenReady();
        externalSub = utf8Path;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build());
        player.setMediaItem(buildItem(uris.get(index), utf8Path), pos);
        player.prepare();
        player.setPlayWhenReady(play);
    }

    private String findSubtitle(String path) {
        if (path == null || !android.os.Environment.isExternalStorageManager()) return null;
        int dot = path.lastIndexOf('.');
        String base = dot > 0 ? path.substring(0, dot) : path;
        for (String suf : new String[]{".srt", ".es.srt", ".spa.srt", ".spanish.srt", ".esp.srt"}) {
            File f = new File(base + suf);
            if (f.isFile() && f.length() < 4 * 1024 * 1024) {
                File conv = copyAsUtf8(this, null, f);
                if (conv != null) return conv.getAbsolutePath();
            }
        }
        return null;
    }

    /** Copia un .srt a la caché en UTF-8 (convierte desde Windows-1252 si hace falta). */
    static File copyAsUtf8(Context ctx, Uri uri, File file) {
        try {
            byte[] data;
            InputStream in = uri != null ? ctx.getContentResolver().openInputStream(uri) : new java.io.FileInputStream(file);
            if (in == null) return null;
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                data = bos.toByteArray();
            } finally {
                in.close();
            }
            String text;
            try {
                text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
            } catch (CharacterCodingException e) {
                text = new String(data, Charset.forName("windows-1252"));
            }
            if (text.startsWith("﻿")) text = text.substring(1);
            File out = new File(ctx.getCacheDir(), "sub_" + System.nanoTime() + ".srt");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(text.getBytes(StandardCharsets.UTF_8));
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ control

    ExoPlayer player() {
        return player;
    }

    boolean isPlaying() {
        if (cast != null) return cast.isPlaying();
        return player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED
                && player.getPlaybackState() != Player.STATE_IDLE;
    }

    boolean isBuffering() {
        if (cast != null) return "BUFFERING".equals(cast.state);
        return player.getPlaybackState() == Player.STATE_BUFFERING;
    }

    boolean isReady() {
        if (cast != null) return cast.durationMs > 0;
        int s = player.getPlaybackState();
        return s == Player.STATE_READY || s == Player.STATE_BUFFERING || s == Player.STATE_ENDED;
    }

    long position() {
        if (cast != null) return Math.max(0, cast.currentPosition());
        return Math.max(0, player.getCurrentPosition());
    }

    long duration() {
        if (cast != null) return cast.durationMs;
        long d = player.getDuration();
        return d == C.TIME_UNSET ? -1 : d;
    }

    float buffered() {
        if (cast != null) return 0;
        return player.getBufferedPercentage() / 100f;
    }

    void play() {
        if (cast != null) {
            cast.play();
        } else {
            if (player.getPlaybackState() == Player.STATE_ENDED) player.seekTo(0);
            if (player.getPlaybackState() == Player.STATE_IDLE) player.prepare();
            player.play();
        }
        changed();
    }

    void pause() {
        if (cast != null) cast.pause();
        else player.pause();
        saveProgress(true);
        changed();
    }

    void toggle() {
        if (isPlaying()) pause();
        else play();
    }

    void seekTo(long ms) {
        if (cast != null) cast.seek(ms);
        else player.seekTo(ms);
        changed();
    }

    void seekBy(long delta) {
        long d = duration();
        long t = Math.max(0, position() + delta);
        if (d > 0) t = Math.min(d, t);
        seekTo(t);
    }

    void setSpeed(float s) {
        speed = s;
        player.setPlaybackParameters(new PlaybackParameters(s));
        changed();
    }

    float speed() {
        return speed;
    }

    // ------------------------------------------------------------------ modo audio y segundo plano

    /** Modo audio: se desactiva la imagen (ahorra batería) y el sonido sigue con la pantalla apagada. */
    void setAudioMode(boolean on) {
        audioMode = on;
        applyVideoTrack();
        changed();
    }

    boolean audioMode() {
        return audioMode;
    }

    /** La pantalla del reproductor se ve (true) o está oculta (false). */
    void setVideoVisible(boolean visible) {
        videoVisible = visible;
        applyVideoTrack();
    }

    private void applyVideoTrack() {
        boolean disable = audioMode || !videoVisible;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, disable).build());
    }

    /** ¿Puede seguir sonando fuera de la pantalla del reproductor? */
    boolean backgroundAllowed() {
        return prefs.backgroundAudio() || audioMode || cast != null;
    }

    // ------------------------------------------------------------------ pistas

    static final class TrackOption {
        String label;
        Tracks.Group group;
        int track;
        boolean selected, supported;
    }

    List<TrackOption> tracks(int type) {
        List<TrackOption> out = new ArrayList<>();
        int n = 0;
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != type) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                TrackOption o = new TrackOption();
                o.group = g;
                o.track = i;
                o.selected = g.isTrackSelected(i);
                o.supported = g.isTrackSupported(i);
                o.label = describe(f, ++n, type == C.TRACK_TYPE_AUDIO ? "Pista" : "Subtítulo");
                if (!o.supported) o.label += "  (no compatible)";
                out.add(o);
            }
        }
        return out;
    }

    private static String describe(Format f, int n, String prefix) {
        StringBuilder sb = new StringBuilder();
        if (f.label != null && !f.label.isEmpty()) sb.append(f.label);
        String lang = f.language;
        if (lang != null && !lang.isEmpty() && !"und".equals(lang)) {
            String disp = new Locale(lang).getDisplayLanguage();
            if (!disp.isEmpty()) disp = Character.toUpperCase(disp.charAt(0)) + disp.substring(1);
            if (sb.indexOf(disp) < 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(disp.isEmpty() ? lang : disp);
            }
        }
        if (sb.length() == 0) sb.append(prefix).append(' ').append(n);
        String codec = codecName(f.sampleMimeType);
        if (f.channelCount > 0) codec += (codec.isEmpty() ? "" : " ") + channels(f.channelCount);
        if (!codec.isEmpty()) sb.append("  ·  ").append(codec);
        return sb.toString();
    }

    private static String channels(int c) {
        return c == 1 ? "mono" : c == 2 ? "estéreo" : c == 6 ? "5.1" : c == 8 ? "7.1" : c + " canales";
    }

    static String codecName(String mime) {
        if (mime == null) return "";
        switch (mime) {
            case MimeTypes.AUDIO_AAC: return "AAC";
            case MimeTypes.AUDIO_AC3: return "Dolby Digital";
            case MimeTypes.AUDIO_E_AC3: case MimeTypes.AUDIO_E_AC3_JOC: return "Dolby Digital Plus";
            case MimeTypes.AUDIO_TRUEHD: return "Dolby TrueHD";
            case MimeTypes.AUDIO_DTS: case MimeTypes.AUDIO_DTS_HD: case MimeTypes.AUDIO_DTS_EXPRESS: return "DTS";
            case MimeTypes.AUDIO_MPEG: return "MP3";
            case MimeTypes.AUDIO_OPUS: return "Opus";
            case MimeTypes.AUDIO_VORBIS: return "Vorbis";
            case MimeTypes.AUDIO_FLAC: return "FLAC";
            case MimeTypes.TEXT_SSA: return "ASS";
            case MimeTypes.APPLICATION_SUBRIP: return "SRT";
            case MimeTypes.APPLICATION_PGS: return "PGS";
            case MimeTypes.TEXT_VTT: return "WebVTT";
            case MimeTypes.APPLICATION_VOBSUB: return "VobSub";
            default: return "";
        }
    }

    void selectTrack(TrackOption o) {
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setOverrideForType(new TrackSelectionOverride(o.group.getMediaTrackGroup(), o.track))
                .setTrackTypeDisabled(o.group.getType(), false).build());
    }

    void disableSubtitles() {
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
    }

    // ------------------------------------------------------------------ Chromecast

    boolean isCasting() {
        return cast != null;
    }

    String castName() {
        return castName;
    }

    /** Envía el vídeo actual a un Chromecast, desde la posición actual. */
    boolean castTo(CastClient.Device d) {
        if (uris.isEmpty()) return false;
        long pos = position();
        player.pause();
        if (cast != null) cast.stop();
        castName = d.name;
        cast = new CastClient(d, castListener);
        if (!castLoad(pos)) {
            cast.close();
            cast = null;
            return false;
        }
        changed();
        return true;
    }

    private boolean castLoad(long start) {
        String uri = uris.get(index);
        String url = uri.startsWith("http") ? uri : SmbProxy.get(this).lanUrl(uri);
        if (url == null) return false;
        String mime = SmbProxy.mime(Uri.parse(uri).getLastPathSegment() != null
                ? Uri.parse(uri).getLastPathSegment() : uri);
        cast.load(url, mime, titles.get(index), start);
        return true;
    }

    /** Vuelve a reproducir en el teléfono desde donde iba la TV. */
    void stopCasting() {
        if (cast == null) return;
        long pos = cast.currentPosition();
        boolean wasPlaying = cast.isPlaying();
        cast.stop();
        cast = null;
        castName = null;
        SmbProxy.get(this).stopLan();
        resumeLocal(pos, wasPlaying);
        changed();
    }

    /** Vuelve al reproductor del teléfono en el vídeo actual de la cola (la TV pudo pasar al siguiente). */
    private void resumeLocal(long pos, boolean play) {
        MediaItem cur = player.getCurrentMediaItem();
        String uri = uris.get(index);
        if (cur == null || !uri.equals(cur.mediaId)) {
            player.setMediaItem(buildItem(uri, null), Math.max(0, pos));
        } else {
            player.seekTo(Math.max(0, pos));
        }
        if (player.getPlaybackState() == Player.STATE_IDLE) player.prepare();
        player.setPlayWhenReady(play);
    }

    private final CastClient.Listener castListener = new CastClient.Listener() {
        @Override
        public void onStatus(String state, long pos, long dur, String idleReason) {
            if ("IDLE".equals(state) && "FINISHED".equals(idleReason)) {
                db.saveProgress(uris.get(index), titles.get(index), 0, dur, true, paths.get(index));
                if (prefs.continuous() && index < uris.size() - 1) playIndex(index + 1);
            } else if ("IDLE".equals(state) && "ERROR".equals(idleReason)) {
                if (listener != null) listener.onError("El televisor no puede reproducir este formato de vídeo.");
            }
            changed();
        }

        @Override
        public void onDisconnected(String reason) {
            if (cast == null) return;
            long pos = cast.currentPosition();
            cast = null;
            castName = null;
            SmbProxy.get(PlaybackService.this).stopLan();
            resumeLocal(pos, false);
            if (listener != null) listener.onError(reason);
            changed();
        }
    };

    // ------------------------------------------------------------------ eventos del reproductor

    private final Player.Listener playerListener = new Player.Listener() {
        @Override
        public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_ENDED && !ended) {
                ended = true;
                long dur = duration();
                db.saveProgress(uris.get(index), titles.get(index), 0, dur, true, paths.get(index));
                if (prefs.continuous() && index < uris.size() - 1) {
                    playIndex(index + 1);
                    return;
                }
            }
            changed();
        }

        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            if (!isPlaying) saveProgress(true);
            changed();
        }

        @Override
        public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
            changed();
        }

        @Override
        public void onVideoSizeChanged(VideoSize v) {
            if (listener != null && v.width > 0) listener.onVideoSize(v.width, v.height, v.pixelWidthHeightRatio);
        }

        @Override
        public void onCues(CueGroup cues) {
            if (listener != null) listener.onCues(cues);
        }

        @Override
        public void onTracksChanged(Tracks tracks) {
            boolean hasAudio = false, anySupported = false;
            String codec = "";
            for (Tracks.Group g : tracks.getGroups()) {
                if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
                for (int i = 0; i < g.length; i++) {
                    hasAudio = true;
                    if (g.isTrackSupported(i)) anySupported = true;
                    else if (codec.isEmpty()) codec = codecName(g.getTrackFormat(i).sampleMimeType);
                }
            }
            if (listener != null && hasAudio && !anySupported) {
                listener.onTracksInfo("Este teléfono no puede decodificar el audio"
                        + (codec.isEmpty() ? "" : " (" + codec + ")") + " de este vídeo: se verá sin sonido.");
            }
        }

        @Override
        public void onPlayerError(PlaybackException error) {
            if (listener != null) listener.onError(friendly(error));
        }
    };

    private static String friendly(PlaybackException e) {
        switch (e.errorCode) {
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
                return "No se pudo conectar con el servidor. Comprueba la Wi-Fi.";
            case PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND:
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS:
                return "El archivo ya no está disponible.";
            case PlaybackException.ERROR_CODE_IO_NO_PERMISSION:
                return "No hay permiso para leer este archivo.";
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED:
                return "Este formato de archivo no es compatible o el archivo está dañado.";
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
                return "Este teléfono no puede decodificar el vídeo (códec o resolución no compatibles).";
            default:
                return "No se puede reproducir este vídeo.";
        }
    }

    private void changed() {
        updateSession();
        updateNotification();
        if (listener != null) listener.onStateChanged();
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            main.removeCallbacks(this);
            if (uris.isEmpty()) return;
            if (isPlaying() && System.currentTimeMillis() - lastSave > 5000) saveProgress(true);
            if (cast != null && listener != null) listener.onStateChanged();
            main.postDelayed(this, 1000);
        }
    };

    void saveProgress(boolean async) {
        if (uris.isEmpty() || !isReady()) return;
        final long pos = position(), dur = duration();
        if (pos <= 0 && dur <= 0) return;
        lastSave = System.currentTimeMillis();
        final boolean watched = dur > 0 && pos > dur * 0.95;
        final String uri = uris.get(index), title = titles.get(index), extra = paths.get(index);
        Runnable r = () -> db.saveProgress(uri, title, pos, dur, watched, extra);
        if (async) io.execute(r);
        else r.run();
    }

    // ------------------------------------------------------------------ sesión multimedia y notificación

    private final MediaSession.Callback sessionCallback = new MediaSession.Callback() {
        @Override
        public void onPlay() {
            play();
        }

        @Override
        public void onPause() {
            pause();
        }

        @Override
        public void onSkipToNext() {
            next();
        }

        @Override
        public void onSkipToPrevious() {
            prev();
        }

        @Override
        public void onSeekTo(long pos) {
            seekTo(pos);
        }

        @Override
        public void onFastForward() {
            seekBy(prefs.seekSeconds() * 1000L);
        }

        @Override
        public void onRewind() {
            seekBy(-prefs.seekSeconds() * 1000L);
        }

        @Override
        public void onStop() {
            shutdown();
            if (listener != null) listener.onFinished();
        }
    };

    private void updateSession() {
        if (uris.isEmpty()) return;
        int st = isBuffering() ? PlaybackState.STATE_BUFFERING : isPlaying() ? PlaybackState.STATE_PLAYING
                : PlaybackState.STATE_PAUSED;
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND
                | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        if (index < uris.size() - 1) actions |= PlaybackState.ACTION_SKIP_TO_NEXT;
        session.setPlaybackState(new PlaybackState.Builder()
                .setState(st, position(), isPlaying() ? speed : 0f)
                .setActions(actions).build());
        MediaMetadata.Builder mb = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, titles.get(index))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, cast != null ? "En " + castName
                        : uris.size() > 1 ? (index + 1) + " de " + uris.size() : "Vídeo")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, Math.max(0, duration()));
        if (art != null) mb.putBitmap(MediaMetadata.METADATA_KEY_ART, art);
        session.setMetadata(mb.build());
    }

    private PendingIntent openPlayerIntent() {
        Intent i = new Intent(this, PlayerActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification.Action action(int icon, String title, String act) {
        PendingIntent pi = PendingIntent.getService(this, act.hashCode(),
                new Intent(this, PlaybackService.class).setAction(act),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), title, pi).build();
    }

    private void updateNotification() {
        if (uris.isEmpty()) return;
        boolean playing = isPlaying();
        // Solo hay notificación cuando el sonido puede seguir fuera de la app
        if (!backgroundAllowed() && !foreground) return;
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(titles.get(index))
                .setContentText(cast != null ? "Reproduciendo en " + castName
                        : audioMode ? "Modo audio" : (uris.size() > 1 ? (index + 1) + " de " + uris.size() : "Vídeo"))
                .setContentIntent(openPlayerIntent())
                .setDeleteIntent(PendingIntent.getService(this, 99,
                        new Intent(this, PlaybackService.class).setAction(ACTION_CLOSE), PendingIntent.FLAG_IMMUTABLE))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(playing)
                .addAction(action(R.drawable.ic_skip_prev, "Anterior", ACTION_PREV))
                .addAction(action(R.drawable.ic_rewind, "Retroceder", ACTION_REW))
                .addAction(action(playing ? R.drawable.ic_pause : R.drawable.ic_play, playing ? "Pausar" : "Reproducir",
                        ACTION_TOGGLE))
                .addAction(action(R.drawable.ic_forward, "Avanzar", ACTION_FWD))
                .addAction(action(R.drawable.ic_close, "Cerrar", ACTION_CLOSE))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(1, 2, 3));
        if (art != null) b.setLargeIcon(art);
        Notification n = b.build();
        if (playing) {
            try {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                foreground = true;
            } catch (Exception e) {
                getSystemService(NotificationManager.class).notify(NOTIF_ID, n);
            }
        } else {
            if (foreground) {
                stopForeground(STOP_FOREGROUND_DETACH);
                foreground = false;
            }
            getSystemService(NotificationManager.class).notify(NOTIF_ID, n);
        }
    }

    /** Quita la notificación si no hace falta (se ve la pantalla del reproductor y no hay segundo plano). */
    void hideNotificationIfIdle() {
        if (!isPlaying()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            foreground = false;
            getSystemService(NotificationManager.class).cancel(NOTIF_ID);
        }
    }

    private void loadArt() {
        final String uri = uris.get(index);
        final String path = paths.get(index);
        if (uri.equals(artFor)) return;
        artFor = uri;
        art = null;
        io.execute(() -> {
            Bitmap bm = null;
            try {
                if (uri.startsWith("content://media/")) {
                    bm = getContentResolver().loadThumbnail(Uri.parse(uri), new Size(512, 512), null);
                } else if (path != null && path.startsWith("/")) {
                    bm = ThumbnailUtils.createVideoThumbnail(new File(path), new Size(512, 512), null);
                } else {
                    bm = ThumbLoader.diskCached(this, uri.startsWith("smb://") ? "f:" + uri
                            : path != null ? "u:" + path : null);
                }
            } catch (Throwable ignored) {
            }
            final Bitmap result = bm;
            main.post(() -> {
                if (uri.equals(artFor)) {
                    art = result;
                    updateSession();
                    if (foreground) updateNotification();
                }
            });
        });
    }
}
