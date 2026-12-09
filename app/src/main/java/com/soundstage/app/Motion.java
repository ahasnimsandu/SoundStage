package com.soundstage.app;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.widget.TextView;

/**
 * Motion primitives shared by every animated surface in the app.
 *
 * <p>All entrances are split into two animators on purpose: opacity uses a
 * decelerating ease so alpha never exceeds 1, while position and scale use the
 * analytic spring below so they overshoot by a pixel or two and settle. That
 * split is what makes a rise feel weighted rather than linear-faded.
 */
final class Motion {

    private Motion() {
    }

    /**
     * Analytic step response of an under-damped spring, normalised to t=0..1.
     * Used where a raw {@link android.animation.ValueAnimator} needs the same
     * feel as the canvas springs.
     */
    static final class SpringOut implements Interpolator {
        private final float omega;
        private final float zeta;

        SpringOut(float omega, float zeta) {
            this.omega = omega;
            this.zeta = zeta;
        }

        @Override
        public float getInterpolation(float t) {
            if (t <= 0f) return 0f;
            if (t >= 1f) return 1f;
            double wd = omega * Math.sqrt(Math.max(0.0001f, 1f - zeta * zeta));
            double e = Math.exp(-zeta * omega * t);
            double x = 1.0 - e * (Math.cos(wd * t) + (zeta * omega / wd) * Math.sin(wd * t));
            return (float) x;
        }
    }

    /** A soft settle for things that should not overshoot (values, labels). */
    static final class Settle implements Interpolator {
        @Override
        public float getInterpolation(float t) {
            if (t <= 0f) return 0f;
            if (t >= 1f) return 1f;
            double wd = 7.4;
            double e = Math.exp(-5.2 * t);
            return (float) (1.0 - e * (Math.cos(wd * t) + (5.2 / wd) * Math.sin(wd * t)));
        }
    }

    /**
     * False when the user (or the system) has animations switched off or scaled
     * down. Callers then set their final state directly instead of fading in
     * from zero and flashing.
     */
    static boolean animationsEnabled(Context ctx) {
        try {
            float scale = Settings.Global.getFloat(ctx.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            return scale > 0.01f;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * Entrance: rise into place, softly scale up, fade in. All three land on
     * slightly different curves so nothing arrives in a block.
     */
    static void riseIn(View v, int dyPx, float fromScale, long delay, long duration) {
        if (v == null) return;

        v.setAlpha(0f);
        v.setTranslationY(dyPx);
        v.setScaleX(fromScale);
        v.setScaleY(fromScale);

        ObjectAnimator alpha = ObjectAnimator.ofFloat(v, View.ALPHA, 0f, 1f);
        alpha.setDuration(Math.max(120L, (long) (duration * 0.62f)));
        alpha.setInterpolator(new DecelerateInterpolator(2.2f));

        ObjectAnimator slide = ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, dyPx, 0f);
        slide.setDuration(duration);
        slide.setInterpolator(new SpringOut(9.2f, 0.72f));

        ObjectAnimator sx = ObjectAnimator.ofFloat(v, View.SCALE_X, fromScale, 1f);
        sx.setDuration(duration);
        sx.setInterpolator(new SpringOut(9.2f, 0.72f));

        ObjectAnimator sy = ObjectAnimator.ofFloat(v, View.SCALE_Y, fromScale, 1f);
        sy.setDuration(duration);
        sy.setInterpolator(new SpringOut(9.2f, 0.72f));

        AnimatorSet set = new AnimatorSet();
        set.playTogether(alpha, slide, sx, sy);
        set.setStartDelay(delay);
        set.start();
    }

    /** Where a rise should land if animations are off. */
    static void settle(View v) {
        if (v == null) return;
        v.setAlpha(1f);
        v.setTranslationY(0f);
        v.setScaleX(1f);
        v.setScaleY(1f);
    }

    static void cancel(View v) {
        if (v == null) return;
        v.animate().cancel();
    }

    /**
     * Press feedback. A control should answer the finger before the action
     * lands: it dips under the touch and springs back on release, so a tap
     * feels heard even when the work it starts takes a moment.
     */
    static void press(View v) {
        if (v == null) return;
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    scaleTo(view, 0.93f, 150L);
                } else if (action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL) {
                    scaleTo(view, 1f, 340L);
                }
                return false; // never swallow the click
            }
        });
    }

    private static void scaleTo(View v, float s, long ms) {
        v.animate().cancel();
        v.animate()
                .scaleX(s)
                .scaleY(s)
                .setDuration(ms)
                .setInterpolator(new SpringOut(14.0f, 0.62f))
                .start();
    }

    /**
     * Replaces a label's text and lets it settle back to full strength, so a
     * changed value reads as fresh ink rather than a hard swap. Skipped when
     * the text is unchanged, which is most polls.
     */
    static void fadeSwap(TextView v, CharSequence text, float targetAlpha) {
        if (v == null) return;
        if (TextUtils.equals(v.getText(), text)) return;
        v.setText(text);
        v.animate().cancel();
        v.setAlpha(targetAlpha * 0.35f);
        v.animate()
                .alpha(targetAlpha)
                .setDuration(240L)
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .start();
    }

    /**
     * Reveals a block that arrived after the screen was already up (the first
     * real reading, the cell card). Content that appears this way has to travel
     * into place; fading in from nothing at the same size reads as a glitch.
     */
    static void revealIn(View v, int dyPx, float fromScale, long delay, long duration) {
        if (v == null) return;

        v.animate().cancel();
        v.setTranslationY(dyPx);
        v.setScaleX(fromScale);
        v.setScaleY(fromScale);
        v.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(delay)
                .setDuration(duration)
                .setInterpolator(new SpringOut(9.0f, 0.78f))
                .start();

        // Opacity gets its own decelerating animator: a spring here would push
        // alpha past 1 and the frame would clamp it, which reads as a flicker.
        v.setAlpha(0f);
        ObjectAnimator fade = ObjectAnimator.ofFloat(v, View.ALPHA, 0f, 1f);
        fade.setStartDelay(delay);
        fade.setDuration(Math.max(160L, (long) (duration * 0.55f)));
        fade.setInterpolator(new DecelerateInterpolator(2.0f));
        fade.start();
    }

    /** Small elastic pop, used when a readout changes. */
    static void pop(View v, float amount, long ms) {
        if (v == null) return;
        v.animate().cancel();
        v.setScaleX(amount);
        v.setScaleY(amount);
        v.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(ms)
                .setInterpolator(new SpringOut(11.5f, 0.58f))
                .start();
    }
}
