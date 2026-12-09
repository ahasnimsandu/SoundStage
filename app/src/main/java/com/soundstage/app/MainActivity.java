package com.soundstage.app;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

/**
 * One screen: what the phone can do, a player for the files you open here, and
 * the controls of the renderer.
 *
 * <p>The honest boundary is written on the screen: Android does not let an app
 * process another app's audio, so Spotify and Apple Music cannot be routed
 * through this renderer. What it does process, it processes with a real head
 * model and a bypass that is the original samples.
 */
public final class MainActivity extends Activity implements View.OnClickListener,
        CompoundButton.OnCheckedChangeListener, SeekBar.OnSeekBarChangeListener,
        PcmPlayer.Listener, SensorEventListener {

    private static final int REQ_OPEN = 41;

    private final Binaural binaural = new Binaural();
    private PcmPlayer player;

    private SensorManager sensors;
    private final float[] rotMatrix = new float[9];
    private final float[] angles = new float[3];
    private float yawRef = Float.NaN;

    private TextView tvNote;
    private TextView tvRoute;
    private TextView tvBuffer;
    private TextView tvSpatial;
    private TextView tvHead;
    private TextView tvFile;
    private TextView tvPos;
    private TextView tvWidth;
    private TextView tvRoom;
    private Button btnPlay;
    private SeekBar sbWidth;
    private SeekBar sbRoom;
    private Switch swBypass;

    private long durationMs;
    private Uri lastUri;
    private boolean ended;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_main);

        tvNote = (TextView) findViewById(R.id.tv_note);
        tvRoute = (TextView) findViewById(R.id.tv_route);
        tvBuffer = (TextView) findViewById(R.id.tv_buffer);
        tvSpatial = (TextView) findViewById(R.id.tv_spatial);
        tvHead = (TextView) findViewById(R.id.tv_head);
        tvFile = (TextView) findViewById(R.id.tv_file);
        tvPos = (TextView) findViewById(R.id.tv_pos);
        tvWidth = (TextView) findViewById(R.id.tv_width);
        tvRoom = (TextView) findViewById(R.id.tv_room);
        btnPlay = (Button) findViewById(R.id.btn_play);
        sbWidth = (SeekBar) findViewById(R.id.sb_width);
        sbRoom = (SeekBar) findViewById(R.id.sb_room);
        swBypass = (Switch) findViewById(R.id.sw_bypass);

        findViewById(R.id.btn_open).setOnClickListener(this);
        btnPlay.setOnClickListener(this);
        swBypass.setOnCheckedChangeListener(this);
        sbWidth.setOnSeekBarChangeListener(this);
        sbRoom.setOnSeekBarChangeListener(this);

        player = new PcmPlayer(getApplicationContext(), binaural);
        player.setListener(this);

        binaural.setBypass(swBypass.isChecked());
        binaural.setSpread(sbWidth.getProgress());
        binaural.setRoom(sbRoom.getProgress() / 100f);
        updateWidthLabel();
        updateRoomLabel();

        Capabilities caps = Capabilities.read(this);
        tvRoute.setText(caps.route);
        tvBuffer.setText(caps.buffer);
        tvSpatial.setText(caps.spatial);
        tvHead.setText(caps.head);

        sensors = (SensorManager) getSystemService(SENSOR_SERVICE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        yawRef = Float.NaN;
        binaural.resetTracking();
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
        if (player != null) player.pause();
        btnPlay.setText("Play");
        if (sensors != null) sensors.unregisterListener(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (player != null) player.stop();
    }

    // ------------------------------------------------------------ controls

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
            if (player.isPlaying()) {
                player.pause();
                btnPlay.setText("Play");
            } else if (ended && lastUri != null) {
                ended = false;
                player.open(lastUri);
                btnPlay.setText("Pause");
            } else {
                player.play();
                btnPlay.setText("Pause");
            }
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != REQ_OPEN) return;
        if (result != RESULT_OK || data == null || data.getData() == null) return;

        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) {
            // some providers do not offer a durable grant; the read grant still holds
        }

        lastUri = uri;
        ended = false;
        tvFile.setText(displayName(uri));
        tvPos.setText("00:00 / 00:00");
        btnPlay.setEnabled(true);
        btnPlay.setText("Pause");
        player.open(uri);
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

    @Override
    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
        binaural.setBypass(isChecked);
    }

    @Override
    public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
        if (seekBar == sbWidth) {
            binaural.setSpread(progress);
            updateWidthLabel();
        } else if (seekBar == sbRoom) {
            binaural.setRoom(progress / 100f);
            updateRoomLabel();
        }
    }

    @Override
    public void onStartTrackingTouch(SeekBar seekBar) {
    }

    @Override
    public void onStopTrackingTouch(SeekBar seekBar) {
    }

    private void updateWidthLabel() {
        tvWidth.setText("Stage width " + sbWidth.getProgress() + "\u00b0");
    }

    private void updateRoomLabel() {
        tvRoom.setText("Room " + sbRoom.getProgress() + "%");
    }

    // ------------------------------------------------------------ player events

    @Override
    public void onReady(long duration) {
        durationMs = duration;
        tvPos.setText("00:00 / " + format(durationMs));
    }

    @Override
    public void onProgress(long position) {
        tvPos.setText(format(position) + " / " + format(durationMs));
    }

    @Override
    public void onError(String message) {
        tvNote.setText(message);
        tvNote.setTextColor(0xFFF87171);
        btnPlay.setText("Play");
        btnPlay.setEnabled(false);
        ended = true;
    }

    @Override
    public void onEnded() {
        ended = true;
        btnPlay.setText("Play");
        tvPos.setText("00:00 / " + format(durationMs));
    }

    private static String format(long ms) {
        if (ms <= 0L) return "00:00";
        long s = ms / 1000L;
        return String.format(Locale.US, "%02d:%02d", s / 60L, s % 60L);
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
            binaural.setYaw(delta);
        } catch (Throwable ignored) {
            // a bad sensor frame is not worth a crash
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
