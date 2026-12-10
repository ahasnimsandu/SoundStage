package com.soundstage.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

/**
 * One screen: the stage, a player for the files you open here, the renderer
 * controls, and what the phone itself can do.
 *
 * <p>Playback lives in {@link PlaybackService}, so the sound keeps going when
 * this screen goes away. The activity binds for control and reads the position
 * back on a timer; it never holds the audio.
 *
 * <p>The honest boundary is written on the screen: Android does not let an app
 * process another app's audio, so Spotify and Apple Music cannot be routed
 * through this renderer.
 */
public final class MainActivity extends Activity implements View.OnClickListener,
        CompoundButton.OnCheckedChangeListener, SeekBar.OnSeekBarChangeListener,
        SensorEventListener {

    private static final int REQ_OPEN = 41;
    private static final int REQ_NOTIF = 42;
    private static final int REQ_CAPTURE = 43;
    private static final int REQ_MIC = 44;
    private static final String PREFS = "soundstage";
    private static final long TICK_MS = 250L;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private PlaybackService service;
    private boolean bound;
    private boolean dragging;

    private SensorManager sensors;
    private final float[] rotMatrix = new float[9];
    private final float[] angles = new float[3];
    private float yawRef = Float.NaN;

    private StageView stage;
    private TextView tvNote;
    private TextView tvRoute;
    private TextView tvBuffer;
    private TextView tvSpatial;
    private TextView tvHead;
    private TextView tvFile;
    private TextView tvPos;
    private TextView tvWidth;
    private TextView tvRoom;
    private TextView chipNarrow;
    private TextView chipNatural;
    private TextView chipWide;
    private Button btnOpen;
    private Button btnPlay;
    private Button btnStop;
    private Button btnLive;
    private SeekBar seek;
    private SeekBar sbWidth;
    private SeekBar sbRoom;
    private Switch swBypass;

    private SharedPreferences prefs;
    private int activePreset;          // 0 none, 1 narrow, 2 natural, 3 wide
    private String shownName = "";

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            if (!(binder instanceof PlaybackService.Local)) return;
            service = ((PlaybackService.Local) binder).service();
            bound = true;
            applySavedToService();
            if (service.hasFile()) {
                String fileName = service.fileName();
                if (fileName != null && !fileName.equals(shownName)) {
                    shownName = fileName;
                    tvFile.setText(fileName);
                }
                btnPlay.setEnabled(true);
                btnStop.setEnabled(true);
            }
            handler.removeCallbacks(tick);
            handler.post(tick);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bound = false;
            service = null;
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            syncFromService();
            if (bound) handler.postDelayed(this, TICK_MS);
        }
    };

    // ------------------------------------------------------------ setup

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);

        stage = (StageView) findViewById(R.id.stage);
        tvNote = (TextView) findViewById(R.id.tv_note);
        tvRoute = (TextView) findViewById(R.id.tv_route);
        tvBuffer = (TextView) findViewById(R.id.tv_buffer);
        tvSpatial = (TextView) findViewById(R.id.tv_spatial);
        tvHead = (TextView) findViewById(R.id.tv_head);
        tvFile = (TextView) findViewById(R.id.tv_file);
        tvPos = (TextView) findViewById(R.id.tv_pos);
        tvWidth = (TextView) findViewById(R.id.tv_width);
        tvRoom = (TextView) findViewById(R.id.tv_room);
        chipNarrow = (TextView) findViewById(R.id.btn_narrow);
        chipNatural = (TextView) findViewById(R.id.btn_natural);
        chipWide = (TextView) findViewById(R.id.btn_wide);
        btnOpen = (Button) findViewById(R.id.btn_open);
        btnPlay = (Button) findViewById(R.id.btn_play);
        btnStop = (Button) findViewById(R.id.btn_stop);
        btnLive = (Button) findViewById(R.id.btn_live);
        seek = (SeekBar) findViewById(R.id.seek);
        sbWidth = (SeekBar) findViewById(R.id.sb_width);
        sbRoom = (SeekBar) findViewById(R.id.sb_room);
        swBypass = (Switch) findViewById(R.id.sw_bypass);

        sbWidth.setProgress(prefs.getInt("width", 45));
        sbRoom.setProgress(prefs.getInt("room", 35));
        swBypass.setChecked(prefs.getBoolean("bypass", true));

        btnOpen.setOnClickListener(this);
        btnPlay.setOnClickListener(this);
        btnStop.setOnClickListener(this);
        btnLive.setOnClickListener(this);
        chipNarrow.setOnClickListener(this);
        chipNatural.setOnClickListener(this);
        chipWide.setOnClickListener(this);
        swBypass.setOnCheckedChangeListener(this);
        sbWidth.setOnSeekBarChangeListener(this);
        sbRoom.setOnSeekBarChangeListener(this);
        seek.setOnSeekBarChangeListener(this);

        for (View v : new View[]{btnOpen, btnPlay, btnStop, btnLive,
                chipNarrow, chipNatural, chipWide}) {
            Motion.press(v);
        }

        stage.setSpread(sbWidth.getProgress());
        stage.setBypass(swBypass.isChecked());
        stage.setYaw(0f);
        updateWidthLabel();
        updateRoomLabel();
        paintChips(0);

        btnPlay.setEnabled(false);
        btnStop.setEnabled(false);

        Capabilities caps = Capabilities.read(this);
        tvRoute.setText(caps.route);
        tvBuffer.setText(caps.buffer);
        tvSpatial.setText(caps.spatial);
        tvHead.setText(caps.head);

        sensors = (SensorManager) getSystemService(SENSOR_SERVICE);

        enter();
    }

    private void enter() {
        View[] header = {findViewById(R.id.tv_kicker), findViewById(R.id.tv_title),
                tvNote};
        View[] cards = {findViewById(R.id.card_stage), findViewById(R.id.card_player),
                findViewById(R.id.card_render), findViewById(R.id.card_phone)};

        boolean animate = Motion.animationsEnabled(this);
        for (int i = 0; i < header.length; i++) {
            if (animate) Motion.riseIn(header[i], dp(10), 0.99f, 40L * i, 460L);
            else Motion.settle(header[i]);
        }
        for (int i = 0; i < cards.length; i++) {
            if (animate) Motion.riseIn(cards[i], dp(22), 0.975f, 110L + 70L * i, 560L);
            else Motion.settle(cards[i]);
        }
        if (animate) {
            stage.post(new Runnable() {
                @Override
                public void run() {
                    stage.enter();
                }
            });
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindService(new Intent(this, PlaybackService.class), connection, BIND_AUTO_CREATE);
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacks(tick);
        if (bound) {
            try {
                unbindService(connection);
            } catch (Throwable ignored) {
                // already gone
            }
            bound = false;
            service = null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        yawRef = Float.NaN;
        if (bound && service != null) service.binaural().resetTracking();
        stage.setYaw(0f);
        if (sensors != null) {
            Sensor rv = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            if (rv != null) {
                sensors.registerListener(this, rv, SensorManager.SENSOR_DELAY_GAME);
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Playback belongs to the service: leaving the screen does not stop it.
        if (sensors != null) sensors.unregisterListener(this);
    }

    // ------------------------------------------------------------ clicks

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.btn_open) {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("audio/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_OPEN);
        } else if (id == R.id.btn_play) {
            if (!bound || service == null) return;
            if (!service.hasFile()) {
                onClick(btnOpen);
                return;
            }
            if (service.isLive()) {
                service.stopPlayback();
                clearPlayerCard();
                return;
            }
            if (service.isPlaying()) service.pause();
            else service.play();
            Motion.pop(v, 0.94f, 320L);
            syncFromService();
        } else if (id == R.id.btn_live) {
            if (bound && service != null && service.isLive()) {
                service.stopPlayback();
                clearPlayerCard();
            } else {
                startLiveCapture();
            }
        } else if (id == R.id.btn_stop) {
            if (bound && service != null) service.stopPlayback();
            clearPlayerCard();
        } else if (id == R.id.btn_narrow) {
            applyPreset(1, 20, 12);
        } else if (id == R.id.btn_natural) {
            applyPreset(2, 45, 35);
        } else if (id == R.id.btn_wide) {
            applyPreset(3, 72, 55);
        }
    }

    private void clearPlayerCard() {
        tvFile.setText("No file open");
        shownName = "";
        seek.setProgress(0);
        seek.setMax(100);
        tvPos.setText("00:00 / 00:00");
        btnPlay.setEnabled(false);
        btnStop.setEnabled(false);
        Motion.fadeSwap(btnPlay, "Play", 1f);
        stage.setPlaying(false);
    }

    /**
     * Live capture: Android hands the app a screen/audio capture grant, and the
     * service turns it into an audio source. Nothing is read from the mic, but
     * AudioRecord needs the microphone permission to exist at all.
     */
    private void startLiveCapture() {
        if (Build.VERSION.SDK_INT < 29) {
            showNote("Live capture needs Android 10 or newer.");
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        android.media.projection.MediaProjectionManager mgr =
                (android.media.projection.MediaProjectionManager)
                        getSystemService(MEDIA_PROJECTION_SERVICE);
        if (mgr == null) {
            showNote("This phone has no capture service.");
            return;
        }
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    private void showNote(String message) {
        tvNote.setTextColor(0xFF9AA0AE);
        Motion.fadeSwap(tvNote, message, 1f);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] perms, int[] grants) {
        if (request != REQ_MIC) return;
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            startLiveCapture();
        } else {
            showNote("Capture needs the microphone permission, even though nothing is recorded from the mic.");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == REQ_CAPTURE) {
            if (result != RESULT_OK || data == null) {
                showNote("Capture was not allowed.");
                return;
            }
            shownName = "Live capture \u00b7 app audio";
            tvFile.setText(shownName);
            seek.setMax(100);
            seek.setProgress(0);
            seek.setEnabled(false);
            tvPos.setText("live");
            btnStop.setEnabled(true);
            tvNote.setTextColor(0xFF9AA0AE);

            askNotifications();

            Intent i = new Intent(this, PlaybackService.class);
            i.setAction(PlaybackService.ACTION_LIVE);
            i.putExtra(PlaybackService.EXTRA_RESULT_CODE, result);
            i.putExtra(PlaybackService.EXTRA_DATA, data);
            startService(i);
            return;
        }
        if (request != REQ_OPEN) return;
        if (result != RESULT_OK || data == null || data.getData() == null) return;

        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) {
            // some providers do not offer a durable grant; the read grant holds
        }

        shownName = displayName(uri);
        tvFile.setText(shownName);
        seek.setEnabled(true);
        tvPos.setText("00:00 / 00:00");
        seek.setProgress(0);
        btnPlay.setEnabled(true);
        btnStop.setEnabled(true);
        tvNote.setTextColor(0xFF9AA0AE);

        askNotifications();

        Intent i = new Intent(this, PlaybackService.class);
        i.setAction(PlaybackService.ACTION_OPEN);
        i.putExtra(PlaybackService.EXTRA_URI, uri.toString());
        startService(i);
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return;
        requestPermissions(
                new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
    }

    private String displayName(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                    null, null, null);
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && name.length() > 0) return name;
            }
        } catch (Throwable ignored) {
            // fall through to the path
        } finally {
            if (c != null) c.close();
        }
        String path = uri.getLastPathSegment();
        return path == null ? "Audio file" : path;
    }

    // ------------------------------------------------------------ renderer

    private void applySavedToService() {
        if (!bound || service == null) return;
        Binaural b = service.binaural();
        b.setBypass(swBypass.isChecked());
        b.setSpread(sbWidth.getProgress());
        b.setRoom(sbRoom.getProgress() / 100f);
    }

    @Override
    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
        prefs.edit().putBoolean("bypass", isChecked).apply();
        stage.setBypass(isChecked);
        if (bound && service != null) service.binaural().setBypass(isChecked);
        Motion.pop(findViewById(R.id.sw_bypass), 0.985f, 280L);
    }

    @Override
    public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
        if (bar == sbWidth) {
            if (bound && service != null) service.binaural().setSpread(progress);
            stage.setSpread(progress);
            updateWidthLabel();
            if (fromUser) paintChips(0);
            prefs.edit().putInt("width", progress).apply();
        } else if (bar == sbRoom) {
            if (bound && service != null) service.binaural().setRoom(progress / 100f);
            updateRoomLabel();
            if (fromUser) paintChips(0);
            prefs.edit().putInt("room", progress).apply();
        } else if (bar == seek && fromUser) {
            long dur = bound && service != null ? service.duration() : 0L;
            tvPos.setText(format(progress * 1000L) + " / " + format(dur));
        }
    }

    @Override
    public void onStartTrackingTouch(SeekBar bar) {
        if (bar == seek) dragging = true;
    }

    @Override
    public void onStopTrackingTouch(SeekBar bar) {
        if (bar != seek) return;
        dragging = false;
        if (bound && service != null && service.hasFile()) {
            service.seekTo(bar.getProgress() * 1000L);
        }
    }

    private void applyPreset(int which, int width, int room) {
        paintChips(which);
        animateSlider(sbWidth, width);
        animateSlider(sbRoom, room);
    }

    private void animateSlider(SeekBar bar, int target) {
        int from = bar.getProgress();
        if (from == target) return;
        final ValueAnimator a = ValueAnimator.ofInt(from, target);
        a.setDuration(360L);
        a.setInterpolator(new Motion.Settle());
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator anim) {
                if (bar == seek) return;
                bar.setProgress((Integer) anim.getAnimatedValue());
            }
        });
        a.start();
    }

    private void paintChips(int which) {
        activePreset = which;
        chipNarrow.setBackground(chip(which == 1));
        chipNatural.setBackground(chip(which == 2));
        chipWide.setBackground(chip(which == 3));
    }

    private Drawable chip(boolean active) {
        float d = getResources().getDisplayMetrics().density;
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(12f * d);
        g.setColor(active ? 0xFF2A2A2E : 0xFF1A1A1E);
        g.setStroke(Math.max(1, Math.round(d)), active ? 0xFFF6F6F7 : 0xFF2C2C31);
        return g;
    }

    private void updateWidthLabel() {
        Motion.fadeSwap(tvWidth, "Stage width " + sbWidth.getProgress() + "\u00b0", 1f);
    }

    private void updateRoomLabel() {
        Motion.fadeSwap(tvRoom, "Room " + sbRoom.getProgress() + "%", 1f);
    }

    private void showError(String message) {
        tvNote.setTextColor(0xFFF87171);
        Motion.fadeSwap(tvNote, message, 1f);
        stage.setPlaying(false);
        btnPlay.setEnabled(false);
        btnStop.setEnabled(true);
    }

    // ------------------------------------------------------------ state

    private void syncFromService() {
        if (!bound || service == null) return;

        boolean playing = service.isPlaying();
        boolean hasFile = service.hasFile();
        long dur = service.duration();
        long pos = service.position();

        if (hasFile != btnPlay.isEnabled()) {
            btnPlay.setEnabled(hasFile);
            btnStop.setEnabled(hasFile);
        }
        if (hasFile && !btnStop.isEnabled()) btnStop.setEnabled(true);

        boolean live = service.isLive();
        if (live) {
            if (!"Live capture \u00b7 app audio".equals(shownName)) {
                shownName = "Live capture \u00b7 app audio";
                tvFile.setText(shownName);
            }
            Motion.fadeSwap(btnPlay, "Stop", 1f);
            btnPlay.setEnabled(true);
            btnStop.setEnabled(true);
            seek.setEnabled(false);
        } else {
            Motion.fadeSwap(btnPlay, playing ? "Pause" : "Play", 1f);
        }
        stage.setPlaying(playing);

        if (dur > 0L) {
            int secs = (int) (dur / 1000L);
            if (seek.getMax() != secs) seek.setMax(secs);
        }
        if (!dragging) {
            int at = (int) (pos / 1000L);
            if (seek.getProgress() != at) seek.setProgress(at);
            Motion.fadeSwap(tvPos, format(pos) + " / " + format(dur), 1f);
        }

        String err = service.error();
        if (err != null) showError(err);
    }

    private static String format(long ms) {
        if (ms <= 0L) return "00:00";
        long s = ms / 1000L;
        return String.format(Locale.US, "%02d:%02d", s / 60L, s % 60L);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------ head tracking

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (e == null || e.sensor == null || e.values == null) return;
        if (e.sensor.getType() != Sensor.TYPE_ROTATION_VECTOR) return;
        try {
            SensorManager.getRotationMatrixFromVector(rotMatrix, e.values);
            SensorManager.getOrientation(rotMatrix, angles);
            float azimuth = (float) Math.toDegrees(angles[0]);
            if (Float.isNaN(yawRef)) {
                yawRef = azimuth;
                return;
            }
            float delta = azimuth - yawRef;
            if (delta > 180f) delta -= 360f;
            if (delta < -180f) delta += 360f;
            stage.setYaw(delta);
            if (bound && service != null) service.binaural().setYaw(delta);
        } catch (Throwable ignored) {
            // a bad sensor frame is not worth a crash
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
