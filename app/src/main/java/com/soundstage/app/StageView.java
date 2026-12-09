package com.soundstage.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

/**
 * The stage, drawn.
 *
 * <p>A head at the bottom, two sources on an arc, and the lines that join them.
 * The arc is the stage width, the pair rotates with head tracking, and turning
 * bypass on pulls both sources onto the centre line and fades them, because
 * that is what bypass does: no stage at all.
 *
 * <p>Every change is a spring, so a preset or a head turn lands with weight.
 */
public final class StageView extends View {

    private static final int ACCENT = 0xFF7BE3B6;
    private static final int INK = 0xFFF2F3F7;
    private static final int DIM = 0xFF69727F;
    private static final int HAIR = 0xFF232A33;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path head = new Path();

    private final Spring spread = new Spring(9f, 0.92f);
    private final Spring yaw = new Spring(8f, 0.95f);
    private final Spring wet = new Spring(6f, 0.9f);
    private final Spring reveal = new Spring(7f, 0.85f);

    private float density;
    private long lastMs;
    private boolean playing;

    public StageView(Context context) {
        this(context, null);
    }

    public StageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        spread.snap(45f);
        yaw.snap(0f);
        wet.snap(1f);
        reveal.snap(0f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
    }

    void setSpread(float degrees) {
        spread.target = degrees;
        postInvalidateOnAnimation();
    }

    void setYaw(float degrees) {
        yaw.target = degrees;
        postInvalidateOnAnimation();
    }

    void setBypass(boolean bypass) {
        wet.target = bypass ? 0f : 1f;
        postInvalidateOnAnimation();
    }

    void setPlaying(boolean playing) {
        if (this.playing == playing) return;
        this.playing = playing;
        postInvalidateOnAnimation();
    }

    void enter() {
        reveal.target = 1f;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 8f || h <= 8f) return;

        long now = SystemClock.uptimeMillis();
        if (lastMs == 0L) lastMs = now;
        float dt = (now - lastMs) / 1000f;
        lastMs = now;
        if (dt < 0f) dt = 0f;
        if (dt > 0.05f) dt = 0.05f;

        boolean moving = false;
        Spring[] springs = {spread, yaw, wet, reveal};
        for (Spring s : springs) {
            s.step(dt);
            if (s.isMoving(0.01f)) moving = true;
        }

        float cx = w * 0.5f;
        float cy = h * 0.78f;
        float R = Math.min(w * 0.40f, h * 0.62f);

        float a = clamp01(reveal.pos);
        float wetNow = clamp01(wet.pos);
        float arc = Math.abs(spread.pos);
        arc = Math.min(85f, arc);

        // Faint front arc and two inner arcs: the stage floor.
        p.setStyle(Paint.Style.STROKE);
        for (int i = 1; i <= 3; i++) {
            float rr = R * (i / 3f);
            p.setStrokeWidth(0.8f * density);
            p.setColor(alpha(HAIR, (int) (210 * a)));
            c.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, -90f - 70f, 140f, false, p);
        }

        // Head: a small circle with a nose, so "front" is obvious.
        float headR = 11f * density * (0.9f + 0.1f * a);
        p.setStyle(Paint.Style.FILL);
        p.setColor(alpha(INK, (int) (150 * a)));
        c.drawCircle(cx, cy, headR, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.6f * density);
        p.setColor(alpha(INK, (int) (110 * a)));
        head.reset();
        head.moveTo(cx, cy - headR * 2.1f);
        head.lineTo(cx + headR * 0.62f, cy - headR * 1.35f);
        head.lineTo(cx - headR * 0.62f, cy - headR * 1.35f);
        head.close();
        c.drawPath(head, p);

        // Bypass: one straight line, no stage.
        if (wetNow < 0.999f) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.4f * density);
            p.setColor(alpha(DIM, (int) (140 * (1f - wetNow) * a)));
            c.drawLine(cx, cy - headR * 2.0f, cx, cy - R, p);

            p.setStyle(Paint.Style.FILL);
            p.setColor(alpha(DIM, (int) (200 * (1f - wetNow) * a)));
            c.drawCircle(cx, cy - R, 3.4f * density, p);
        }

        // The two sources.
        float yawNow = yaw.pos;
        drawSource(c, cx, cy, R, -arc + yawNow, wetNow, a, "L");
        drawSource(c, cx, cy, R, arc + yawNow, wetNow, a, "R");

        // A slow pulse from the head while sound is playing.
        if (playing && a > 0.5f) {
            float t = (now % 2600L) / 2600f;
            float rr = headR * (1.2f + 3.4f * t);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.2f * density);
            p.setColor(alpha(ACCENT, (int) (60 * (1f - t))));
            c.drawCircle(cx, cy, rr, p);
            moving = true;
        }

        if (moving) postInvalidateOnAnimation();
    }

    private void drawSource(Canvas c, float cx, float cy, float R,
            float angleDeg, float wetNow, float a, String label) {
        if (wetNow <= 0.01f) return;
        double ang = Math.toRadians(angleDeg);
        float x = cx + (float) Math.sin(ang) * R;
        float y = cy - (float) Math.cos(ang) * R;

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.2f * density);
        p.setColor(alpha(ACCENT, (int) (70 * wetNow * a)));
        c.drawLine(cx, cy - headR(), x, y, p);

        p.setStyle(Paint.Style.FILL);
        p.setColor(alpha(ACCENT, (int) (34 * wetNow * a)));
        c.drawCircle(x, y, 10f * density, p);
        p.setColor(alpha(ACCENT, (int) (240 * wetNow * a)));
        c.drawCircle(x, y, 4f * density, p);

        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(9f * density);
        p.setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                android.graphics.Typeface.NORMAL));
        p.setColor(alpha(INK, (int) (150 * wetNow * a)));
        c.drawText(label, x, y - 12f * density, p);
    }

    private float headR() {
        return 13f * density;
    }

    private static float clamp01(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }

    private static int alpha(int color, int a) {
        if (a < 0) a = 0;
        if (a > 255) a = 255;
        return (color & 0x00FFFFFF) | (a << 24);
    }
}
