package com.soundstage.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * Keeps the renderer alive when the screen is off.
 *
 * <p>Playback runs here, in a media foreground service, so closing the app or
 * turning the screen off does not cut the sound. The notification carries play,
 * pause and stop, and the media session answers headset buttons. The activity
 * only binds for control and reads the position back; it never owns the audio.
 */
public final class PlaybackService extends Service implements PcmPlayer.Listener {

    private static final String TAG = "PlaybackService";

    static final String ACTION_OPEN = "com.soundstage.app.action.OPEN";
    static final String ACTION_TOGGLE = "com.soundstage.app.action.TOGGLE";
    static final String ACTION_STOP = "com.soundstage.app.action.STOP";
    static final String ACTION_LIVE = "com.soundstage.app.action.LIVE";
    static final String EXTRA_URI = "uri";
    static final String EXTRA_RESULT_CODE = "resultCode";
    static final String EXTRA_DATA = "data";

    private static final String CHANNEL = "playback";
    private static final int NOTIF_ID = 7;

    private final IBinder binder = new Local();
    private final Binaural binaural = new Binaural();

    private PcmPlayer player;
    private LiveCapture live;
    private MediaSession session;
    private Uri current;
    private volatile long durationMs;
    private volatile String lastError;
    private volatile boolean ended;
    private boolean foreground;

    final class Local extends Binder {
        PlaybackService service() {
            return PlaybackService.this;
        }
    }

    // ------------------------------------------------------------ lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        player = new PcmPlayer(getApplicationContext(), binaural);
        player.setListener(this);

        createChannel();

        session = new MediaSession(this, "SoundStage");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                play();
            }

            @Override
            public void onPause() {
                pause();
            }

            @Override
            public void onStop() {
                stopPlayback();
            }

            @Override
            public void onSeekTo(long pos) {
                seekTo(pos);
            }
        });
        session.setActive(true);
        updateSession(PlaybackState.STATE_NONE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            String action = intent.getAction();
            if (ACTION_OPEN.equals(action)) {
                String s = intent.getStringExtra(EXTRA_URI);
                if (s != null) open(Uri.parse(s));
            } else if (ACTION_TOGGLE.equals(action)) {
                if (isLive()) stopPlayback();
                else if (player != null && player.isPlaying()) pause();
                else play();
            } else if (ACTION_STOP.equals(action)) {
                stopPlayback();
            } else if (ACTION_LIVE.equals(action)) {
                int code = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
                Intent data = intent.getParcelableExtra(EXTRA_DATA);
                startLive(code, data);
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        endLive();
        if (player != null) player.stop();
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------ control

    void open(Uri uri) {
        current = uri;
        durationMs = 0L;
        lastError = null;
        ended = false;
        ensureForeground("Preparing");
        player.open(uri);
        updateSession(PlaybackState.STATE_BUFFERING);
    }

    void play() {
        if (current == null || player == null) return;
        if (ended) {
            // The decoder reached the end; start the file again from the top.
            ended = false;
            ensureForeground("Playing");
            player.open(current);
            updateSession(PlaybackState.STATE_BUFFERING);
            refreshNotification();
            return;
        }
        ensureForeground("Playing");
        player.play();
        updateSession(PlaybackState.STATE_PLAYING);
        refreshNotification();
    }

    void pause() {
        if (isLive()) {
            stopPlayback();
            return;
        }
        if (player == null) return;
        player.pause();
        updateSession(PlaybackState.STATE_PAUSED);
        refreshNotification();
    }

    void seekTo(long ms) {
        if (current == null || player == null) return;
        boolean wasPlaying = player.isPlaying();
        ended = false;
        player.open(current, ms);
        if (!wasPlaying) player.pause();
        updateSession(wasPlaying
                ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED);
    }

    void stopPlayback() {
        endLive();
        if (player != null) player.stop();
        current = null;
        durationMs = 0L;
        updateSession(PlaybackState.STATE_STOPPED);
        stopForeground(true);
        foreground = false;
        stopSelf();
    }

    // ------------------------------------------------------------ live capture

    /**
     * Renders the phone's own playback instead of a file. This is how another
     * app's sound reaches the renderer: the user grants screen/audio capture,
     * and the projection becomes the audio source.
     */
    void startLive(int resultCode, Intent data) {
        if (data == null) return;
        if (player != null) player.stop();
        endLive();
        current = null;
        durationMs = 0L;
        lastError = null;
        ended = false;

        ensureForeground("Live capture",
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);

        LiveCapture capture = new LiveCapture(this, binaural);
        live = capture;
        boolean ok = capture.start(resultCode, data, new LiveCapture.Listener() {
            @Override
            public void onLiveError(String message) {
                lastError = message;
                live = null;
                updateSession(PlaybackState.STATE_ERROR);
                refreshNotification();
            }
        });
        if (!ok) live = null;
        updateSession(ok ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_ERROR);
        refreshNotification();
    }

    private void endLive() {
        LiveCapture c = live;
        live = null;
        if (c != null) c.stop();
    }

    boolean isLive() {
        return live != null && live.isRunning();
    }

    boolean hasFile() {
        return current != null;
    }

    boolean isPlaying() {
        if (isLive()) return true;
        return player != null && player.isPlaying();
    }

    long position() {
        return player == null ? 0L : player.positionMs();
    }

    long duration() {
        return durationMs;
    }

    String error() {
        return lastError;
    }

    Binaural binaural() {
        return binaural;
    }

    // ------------------------------------------------------------ player events

    @Override
    public void onReady(long duration) {
        durationMs = duration;
        updateSession(isPlaying()
                ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED);
    }

    @Override
    public void onProgress(long position) {
        // The activity polls the position; nothing to push from here.
    }

    @Override
    public void onError(String message) {
        lastError = message;
        updateSession(PlaybackState.STATE_ERROR);
        stopForeground(true);
        foreground = false;
        refreshNotification();
    }

    @Override
    public void onEnded() {
        ended = true;
        updateSession(PlaybackState.STATE_STOPPED);
        refreshNotification();
    }

    String fileName() {
        return current == null ? null : current.getLastPathSegment();
    }

    /** Tag title, when the file carries one; used for the card and the session. */
    String liveLabel() {
        return isLive() ? "Live capture \u00b7 app audio" : null;
    }

    // ------------------------------------------------------------ session

    private void updateSession(int state) {
        if (session == null) return;
        PlaybackState.Builder b = new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY
                        | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_STOP
                        | PlaybackState.ACTION_SEEK_TO);
        long pos = player == null ? 0L : player.positionMs();
        b.setState(state, pos, player != null && player.isPlaying() ? 1f : 0f);
        session.setPlaybackState(b.build());

        if (current != null) {
            String title = current.getLastPathSegment();
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE,
                            title == null ? "SoundStage" : title)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                    .build());
        }
    }

    // ------------------------------------------------------------ notification

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Playback",
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Playback controls");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private void ensureForeground(String text) {
        ensureForeground(text, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
    }

    private void ensureForeground(String text, int type) {
        Notification n = buildNotification(text);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, type);
            } else {
                startForeground(NOTIF_ID, n);
            }
            foreground = true;
        } catch (Throwable t) {
            // A background start can be refused; playback still works while the
            // app is on screen, so this is not fatal.
            Log.w(TAG, "foreground start refused", t);
        }
    }

    private void refreshNotification() {
        if (!foreground) return;
        NotificationManager nm =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification(
                isPlaying() ? "Playing" : "Paused"));
    }

    private Notification buildNotification(String text) {
        Intent openApp = new Intent(this, MainActivity.class);
        openApp.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        boolean playing = isPlaying();

        PendingIntent toggle = PendingIntent.getService(this, 1,
                new Intent(this, PlaybackService.class).setAction(ACTION_TOGGLE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 2,
                new Intent(this, PlaybackService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Action playPause = new Notification.Action.Builder(
                Icon.createWithResource(this, playing
                        ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play),
                playing ? "Pause" : "Play", toggle).build();
        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "Stop", stop).build();

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);

        b.setSmallIcon(R.drawable.ic_note)
                .setContentTitle("SoundStage")
                .setContentText(text)
                .setContentIntent(content)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(playPause)
                .addAction(stopAction);

        if (session != null) {
            b.setStyle(new Notification.MediaStyle()
                    .setMediaSession(session.getSessionToken())
                    .setShowActionsInCompactView(0, 1));
        }
        if (isLive()) {
            b.setContentText("Rendering the phone's own playback");
            b.setOngoing(true);
        }
        return b.build();
    }
}
