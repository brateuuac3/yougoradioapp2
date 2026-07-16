package net.yougoradio.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import org.json.JSONArray;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PlaybackNotificationService extends Service {
    public static final String ACTION_UPDATE = "net.yougoradio.app.UPDATE_MEDIA";
    public static final String ACTION_PLAY_STATION = "net.yougoradio.app.PLAY_STATION";
    public static final String ACTION_SET_VOLUME = "net.yougoradio.app.SET_VOLUME";
    public static final String ACTION_MEDIA_COMMAND = "net.yougoradio.app.MEDIA_COMMAND";
    public static final String ACTION_PLAYBACK_STATE = "net.yougoradio.app.PLAYBACK_STATE";

    public static final String EXTRA_NAME = "station_name";
    public static final String EXTRA_COUNTRY = "station_country";
    public static final String EXTRA_LOGO = "station_logo";
    public static final String EXTRA_PLAYING = "is_playing";
    public static final String EXTRA_STREAM_URL = "stream_url";
    public static final String EXTRA_STREAM_URLS = "stream_urls";
    public static final String EXTRA_VOLUME = "volume";
    public static final String EXTRA_STATUS = "status";
    public static final String EXTRA_MESSAGE = "message";
    public static final String EXTRA_COMMAND = "media_command";

    public static final String COMMAND_PLAY = "play";
    public static final String COMMAND_PAUSE = "pause";
    public static final String COMMAND_PREVIOUS = "previous";
    public static final String COMMAND_NEXT = "next";

    private static final String CHANNEL_ID = "yougoradio_playback";
    private static final int NOTIFICATION_ID = 1402;
    private static final int MAX_RECOVERY = 3;

    private MediaSession mediaSession;
    private ExoPlayer player;
    private String stationName = "YouGo Radio";
    private String stationCountry = "";
    private String currentLogoUrl = "";
    private boolean playing;
    private float volume = 1f;
    private Bitmap artwork;
    private Bitmap defaultArtwork;
    private final List<String> streamUrls = new ArrayList<>();
    private int streamIndex;
    private int recoveryRound;
    private final ExecutorService artworkExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        defaultArtwork = BitmapFactory.decodeResource(getResources(), R.drawable.app_icon);
        artwork = defaultArtwork;

        mediaSession = new MediaSession(this, "YouGoRadioPlayback");
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { handlePlay(); }
            @Override public void onPause() { handlePause(); }
            @Override public void onSkipToPrevious() { dispatchNavigation(COMMAND_PREVIOUS); }
            @Override public void onSkipToNext() { dispatchNavigation(COMMAND_NEXT); }
        });
        mediaSession.setActive(true);

        player = new ExoPlayer.Builder(this).build();
        player.setVolume(volume);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_BUFFERING) {
                    sendState("loading", "");
                    updateNotification();
                } else if (playbackState == Player.STATE_READY) {
                    recoveryRound = 0;
                    playing = player.isPlaying();
                    sendState(playing ? "playing" : "paused", "");
                    updateNotification();
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                playing = isPlaying;
                sendState(isPlaying ? "playing" : "paused", "");
                updateNotification();
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                handleStreamError();
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_PLAY_STATION.equals(action)) {
                updateStationInfo(intent);
                setStreamUrls(intent);
                playStream(0);
            } else if (ACTION_UPDATE.equals(action)) {
                updateStationInfo(intent);
                playing = intent.getBooleanExtra(EXTRA_PLAYING, playing);
            } else if (ACTION_SET_VOLUME.equals(action)) {
                volume = clamp(intent.getFloatExtra(EXTRA_VOLUME, volume));
                if (player != null) player.setVolume(volume);
            } else if (COMMAND_PLAY.equals(action)) {
                handlePlay();
            } else if (COMMAND_PAUSE.equals(action)) {
                handlePause();
            } else if (COMMAND_PREVIOUS.equals(action) || COMMAND_NEXT.equals(action)) {
                dispatchNavigation(action);
            }
        }
        updateSession();
        startForeground(NOTIFICATION_ID, buildNotification());
        return START_STICKY;
    }

    private void updateStationInfo(Intent intent) {
        stationName = safe(intent.getStringExtra(EXTRA_NAME), stationName);
        stationCountry = safe(intent.getStringExtra(EXTRA_COUNTRY), stationCountry);
        String logoUrl = safe(intent.getStringExtra(EXTRA_LOGO), "");
        if (!logoUrl.equals(currentLogoUrl)) {
            currentLogoUrl = logoUrl;
            artwork = defaultArtwork;
            loadStationArtwork(logoUrl);
        }
    }

    private void setStreamUrls(Intent intent) {
        Set<String> ordered = new LinkedHashSet<>();
        String primary = safe(intent.getStringExtra(EXTRA_STREAM_URL), "");
        if (!primary.isEmpty()) ordered.add(primary);
        String json = safe(intent.getStringExtra(EXTRA_STREAM_URLS), "[]");
        try {
            JSONArray array = new JSONArray(json);
            for (int index = 0; index < array.length(); index++) {
                String value = array.optString(index, "");
                if (value.startsWith("http://") || value.startsWith("https://")) ordered.add(value);
            }
        } catch (Exception ignored) {
            // Ako JSON nije ispravan, koristi se barem primarni URL.
        }
        streamUrls.clear();
        streamUrls.addAll(ordered);
        streamIndex = 0;
        recoveryRound = 0;
    }

    private void playStream(int index) {
        if (player == null) return;
        if (streamUrls.isEmpty()) {
            playing = false;
            sendState("error", "Stanica trenutno nije dostupna");
            updateNotification();
            return;
        }
        streamIndex = Math.max(0, Math.min(index, streamUrls.size() - 1));
        String streamUrl = streamUrls.get(streamIndex);
        sendState(recoveryRound > 0 || streamIndex > 0 ? "reconnecting" : "loading", "");
        MediaItem.Builder item = new MediaItem.Builder()
                .setUri(streamUrl)
                .setMediaMetadata(new androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(stationName)
                        .setArtist(stationCountry.isEmpty() ? "YouGo Radio" : stationCountry)
                        .setArtworkUri(currentLogoUrl.isEmpty() ? null : Uri.parse(currentLogoUrl))
                        .build());
        player.setMediaItem(item.build());
        player.prepare();
        player.play();
        playing = true;
        updateNotification();
    }

    private void handlePlay() {
        if (player == null) return;
        if (player.getCurrentMediaItem() == null && !streamUrls.isEmpty()) {
            playStream(streamIndex);
            return;
        }
        player.play();
        playing = true;
        sendState("playing", "");
        updateNotification();
    }

    private void handlePause() {
        if (player != null) player.pause();
        playing = false;
        sendState("paused", "");
        updateNotification();
    }

    private void handleStreamError() {
        playing = false;
        if (streamIndex + 1 < streamUrls.size()) {
            sendState("reconnecting", "");
            mainHandler.postDelayed(() -> playStream(streamIndex + 1), 900);
            return;
        }
        if (recoveryRound < MAX_RECOVERY) {
            recoveryRound++;
            sendState("reconnecting", "");
            long delay = Math.min(1200L + recoveryRound * 900L, 4200L);
            mainHandler.postDelayed(() -> playStream(0), delay);
            return;
        }
        sendState("error", "Stanica trenutno nije dostupna");
        updateNotification();
    }

    private void dispatchNavigation(String command) {
        Intent message = new Intent(ACTION_MEDIA_COMMAND)
                .setPackage(getPackageName())
                .putExtra(EXTRA_COMMAND, command);
        sendBroadcast(message);
    }

    private void sendState(String status, String message) {
        Intent state = new Intent(ACTION_PLAYBACK_STATE)
                .setPackage(getPackageName())
                .putExtra(EXTRA_STATUS, status)
                .putExtra(EXTRA_MESSAGE, message);
        sendBroadcast(state);
    }

    private void loadStationArtwork(String logoUrl) {
        if (logoUrl.isEmpty() || !logoUrl.startsWith("https://")) return;
        artworkExecutor.execute(() -> {
            Bitmap loaded = null;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(logoUrl).openConnection();
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(8000);
                connection.setInstanceFollowRedirects(true);
                connection.setRequestProperty("User-Agent", "YouGoRadioAndroid/1.0");
                try (InputStream stream = connection.getInputStream()) {
                    loaded = BitmapFactory.decodeStream(stream);
                }
            } catch (Exception ignored) {
                // Ako logo nije dostupan, ostaje zlatna YouGoRadio ikona.
            } finally {
                if (connection != null) connection.disconnect();
            }
            Bitmap result = loaded;
            if (result == null) return;
            mainHandler.post(() -> {
                if (!logoUrl.equals(currentLogoUrl) || mediaSession == null) return;
                artwork = result;
                updateNotification();
            });
        });
    }

    private void updateNotification() {
        updateSession();
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification());
    }

    private void updateSession() {
        if (mediaSession == null) return;
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SKIP_TO_NEXT;
        int state = playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        mediaSession.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, playing ? 1f : 0f)
                .build());
        mediaSession.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, stationName)
                .putString(MediaMetadata.METADATA_KEY_ARTIST,
                        stationCountry.isEmpty() ? "YouGo Radio" : stationCountry)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
                .build());
    }

    private Notification buildNotification() {
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 20, open, pendingFlags());
        builder.setSmallIcon(R.drawable.ic_notification)
                .setLargeIcon(artwork)
                .setContentTitle(stationName)
                .setContentText(playing ? "Uživo" : "Pauzirano")
                .setContentIntent(contentIntent)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setOngoing(playing)
                .setShowWhen(false)
                .addAction(android.R.drawable.ic_media_previous, "Prethodna",
                        commandIntent(COMMAND_PREVIOUS, 21))
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "Pauziraj" : "Pokreni",
                        commandIntent(playing ? COMMAND_PAUSE : COMMAND_PLAY, 22))
                .addAction(android.R.drawable.ic_media_next, "Sljedeća",
                        commandIntent(COMMAND_NEXT, 23))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        return builder.build();
    }

    private PendingIntent commandIntent(String command, int requestCode) {
        Intent intent = new Intent(this, PlaybackNotificationService.class).setAction(command);
        return PendingIntent.getService(this, requestCode, intent, pendingFlags());
    }

    private int pendingFlags() {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return flags;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Radio player", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Kontrole trenutno aktivne YouGo Radio stanice");
        channel.setSound(null, null);
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.createNotificationChannel(channel);
    }

    private static String safe(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value;
    }

    private static float clamp(float value) {
        if (Float.isNaN(value)) return 1f;
        return Math.max(0f, Math.min(1f, value));
    }

    @Override
    public void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        artworkExecutor.shutdownNow();
        if (player != null) {
            player.release();
            player = null;
        }
        if (mediaSession != null) {
            mediaSession.release();
            mediaSession = null;
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
