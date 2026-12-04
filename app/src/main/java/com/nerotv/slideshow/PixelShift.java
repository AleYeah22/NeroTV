package com.nerotv.slideshow;

import android.animation.ValueAnimator;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;

/**
 * Burn-in protection: every {@link #STEP_MS} everything on screen glides a few pixels to the next
 * point on a small circle, so no pixel shows the same thing for hours.
 *
 * The photo layer moves with the labels but is also enlarged just enough that its edges never come
 * into view. The glide is slow, so the movement can't be seen.
 * Uses its own animator (not View.animate()), so it never clashes with the crossfades or the explosion shake.
 */
final class PixelShift {

    /** How far things move from their home position. */
    private static final float RADIUS_DP = 8;
    /** Points around the circle; one full orbit takes POSITIONS × STEP_MS (12 minutes). */
    private static final int POSITIONS = 8;
    private static final long STEP_MS = 90_000;
    private static final long GLIDE_MS = 4_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final View photos;
    private final View[] overlays;
    private final float radius;

    private int step;
    private float x, y;
    private ValueAnimator glide;
    private boolean running;

    private final Runnable next = new Runnable() {
        @Override
        public void run() {
            step = (step + 1) % POSITIONS;
            double angle = 2 * Math.PI * step / POSITIONS;
            glideTo((float) (radius * Math.cos(angle)), (float) (radius * Math.sin(angle)));
            handler.postDelayed(this, STEP_MS);
        }
    };

    /** @param photos full-screen photo layer (enlarged to hide its edges); @param overlays labels to move */
    PixelShift(View photos, View... overlays) {
        this.photos = photos;
        this.overlays = overlays;
        this.radius = RADIUS_DP * photos.getResources().getDisplayMetrics().density;

        // Enlarge the photo layer around its centre by just enough to cover a full shift on every side.
        photos.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l, h = b - t;
            if (w == 0 || h == 0) return;
            float scale = Math.max((w + 2 * radius) / w, (h + 2 * radius) / h);
            v.setPivotX(w / 2f);
            v.setPivotY(h / 2f);
            v.setScaleX(scale);
            v.setScaleY(scale);
        });
    }

    void start() {
        if (running) return;
        running = true;
        handler.postDelayed(next, STEP_MS);
    }

    void stop() {
        running = false;
        handler.removeCallbacks(next);
        if (glide != null) glide.cancel();
    }

    private void glideTo(float toX, float toY) {
        if (glide != null) glide.cancel();
        final float fromX = x, fromY = y;
        glide = ValueAnimator.ofFloat(0f, 1f);
        glide.setDuration(GLIDE_MS);
        glide.setInterpolator(new AccelerateDecelerateInterpolator());
        glide.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            apply(fromX + (toX - fromX) * f, fromY + (toY - fromY) * f);
        });
        glide.start();
    }

    private void apply(float nx, float ny) {
        x = nx;
        y = ny;
        photos.setTranslationX(nx);
        photos.setTranslationY(ny);
        for (View v : overlays) {
            v.setTranslationX(nx);
            v.setTranslationY(ny);
        }
    }
}
