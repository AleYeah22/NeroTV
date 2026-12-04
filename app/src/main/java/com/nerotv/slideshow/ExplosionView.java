package com.nerotv.slideshow;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;
import android.view.View;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

/**
 * Full-screen, see-through overlay that plays a fireball explosion with a sound effect.
 * The fireball is a sequence of transparent frames (assets/explosion, made by
 * tools/make_explosion.py); the flash, shockwave, sparks and screen shake are drawn in code.
 */
public class ExplosionView extends View {

    private static final String FRAME_DIR = "explosion";
    private static final int FPS = 30;
    private static final int MAX_AT_ONCE = 4;

    private final Random random = new Random();
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint flashPaint = new Paint();
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sparkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final List<Blast> blasts = new ArrayList<>();

    private volatile Bitmap[] frames;
    private SoundPool sounds;
    private int soundId;
    private boolean soundReady;
    /** The view to shake (the whole UI). */
    private View shakeTarget;

    private static final class Spark {
        float x, y, vx, vy, life;
    }

    private static final class Blast {
        long start;
        float cx, cy, size, rotation;
        boolean flip;
        Spark[] sparks;
    }

    public ExplosionView(Context context) {
        super(context);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
        ringPaint.setStyle(Paint.Style.STROKE);
        sparkPaint.setStrokeCap(Paint.Cap.ROUND);

        sounds = new SoundPool.Builder()
                .setMaxStreams(MAX_AT_ONCE)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .build();
        sounds.setOnLoadCompleteListener((pool, id, status) -> soundReady = status == 0);
        soundId = sounds.load(context, R.raw.explosion_sound, 1);

        // Decode the fireball frames in the background so the first press is instant.
        Thread t = new Thread(this::loadFrames, "ExplosionFrames");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    public void setShakeTarget(View v) {
        shakeTarget = v;
    }

    private void loadFrames() {
        try {
            String[] names = getContext().getAssets().list(FRAME_DIR);
            if (names == null) return;
            Arrays.sort(names);
            List<Bitmap> list = new ArrayList<>();
            for (String n : names) {
                try (InputStream in = getContext().getAssets().open(FRAME_DIR + "/" + n)) {
                    Bitmap b = BitmapFactory.decodeStream(in);
                    if (b != null) list.add(b);
                }
            }
            frames = list.toArray(new Bitmap[0]);
        } catch (Exception | OutOfMemoryError ignored) {
        }
    }

    /** Boom. Each press adds another explosion at a slightly different spot, size and angle. */
    public void explode() {
        int w = getWidth(), h = getHeight();
        explodeAt(w * (0.5f + (random.nextFloat() - 0.5f) * 0.3f),
                h * (0.5f + (random.nextFloat() - 0.5f) * 0.2f));
    }

    /** Boom centred on ({@code x}, {@code y}), in this view's coordinates (e.g. where the user tapped). */
    public void explodeAt(float x, float y) {
        if (soundReady) sounds.play(soundId, 1f, 1f, 1, 0, 1f);

        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        if (blasts.size() >= MAX_AT_ONCE) blasts.remove(0);

        Blast b = new Blast();
        b.start = SystemClock.uptimeMillis();
        b.cx = x;
        b.cy = y;
        b.size = h * (1.05f + random.nextFloat() * 0.3f);
        b.rotation = random.nextFloat() * 360f;
        b.flip = random.nextBoolean();
        b.sparks = new Spark[36];
        for (int i = 0; i < b.sparks.length; i++) {
            Spark s = new Spark();
            double angle = random.nextDouble() * Math.PI * 2;
            float speed = h * (0.6f + random.nextFloat() * 1.1f); // px per second
            s.x = b.cx;
            s.y = b.cy;
            s.vx = (float) Math.cos(angle) * speed;
            s.vy = (float) Math.sin(angle) * speed - h * 0.2f;
            s.life = 0.5f + random.nextFloat() * 0.6f;
            b.sparks[i] = s;
        }
        blasts.add(b);
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        Bitmap[] fr = frames;
        int frameCount = fr == null ? 0 : fr.length;
        long fireballMs = Math.max(1200, frameCount * 1000L / FPS);
        float shake = 0f;

        Iterator<Blast> it = blasts.iterator();
        while (it.hasNext()) {
            Blast b = it.next();
            float t = (now - b.start) / 1000f;
            if (t * 1000 > fireballMs) {
                it.remove();
                continue;
            }

            // Shockwave ring.
            if (t < 0.45f) {
                float p = t / 0.45f;
                ringPaint.setStrokeWidth(getHeight() * 0.03f * (1 - p) + 2);
                ringPaint.setColor(Color.argb((int) (170 * (1 - p)), 255, 235, 200));
                canvas.drawCircle(b.cx, b.cy, b.size * 0.75f * (float) Math.sqrt(p), ringPaint);
            }

            // Fireball frame.
            if (frameCount > 0) {
                int i = Math.min(frameCount - 1, (int) (t * FPS));
                Bitmap f = fr[i];
                canvas.save();
                canvas.translate(b.cx, b.cy);
                canvas.rotate(b.rotation);
                if (b.flip) canvas.scale(-1, 1);
                float half = b.size / 2;
                rect.set(-half, -half, half, half);
                canvas.drawBitmap(f, null, rect, bitmapPaint);
                canvas.restore();
            }

            // Sparks: fly out, fall, fade.
            for (Spark s : b.sparks) {
                if (t > s.life) continue;
                float fade = 1 - t / s.life;
                float x = s.x + s.vx * t;
                float y = s.y + s.vy * t + 0.5f * getHeight() * 1.4f * t * t;
                float tail = 0.035f;
                float px = s.x + s.vx * (t - tail);
                float py = s.y + s.vy * (t - tail) + 0.5f * getHeight() * 1.4f * (t - tail) * (t - tail);
                sparkPaint.setStrokeWidth(getHeight() * 0.006f + 1);
                sparkPaint.setColor(Color.argb((int) (255 * fade), 255, 200 + (int) (55 * fade), (int) (120 * fade)));
                canvas.drawLine(px, py, x, y, sparkPaint);
            }

            // White flash right at the start.
            if (t < 0.15f) {
                flashPaint.setColor(Color.argb((int) (150 * (1 - t / 0.15f)), 255, 245, 225));
                canvas.drawRect(0, 0, getWidth(), getHeight(), flashPaint);
            }

            if (t < 0.4f) shake = Math.max(shake, 1 - t / 0.4f);
        }

        if (shakeTarget != null) {
            float amp = getHeight() * 0.018f * shake;
            shakeTarget.setTranslationX((random.nextFloat() - 0.5f) * 2 * amp);
            shakeTarget.setTranslationY((random.nextFloat() - 0.5f) * 2 * amp);
        }

        if (!blasts.isEmpty()) postInvalidateOnAnimation();
    }

    public void release() {
        if (sounds != null) {
            sounds.release();
            sounds = null;
        }
    }
}
