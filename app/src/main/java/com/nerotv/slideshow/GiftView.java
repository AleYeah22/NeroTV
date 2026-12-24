package com.nerotv.slideshow;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;
import android.view.View;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

/**
 * Christmas version of {@link ExplosionView}: a full-screen, see-through overlay where a present
 * bounces in, wiggles, and pops its lid off in a burst of confetti, with a pop-and-jingle sound
 * (res/raw/gift_sound, made by tools/make_gift_sound.py). Everything is drawn in code.
 */
public class GiftView extends View {

    private static final int MAX_AT_ONCE = 4;
    private static final int CONFETTI = 160;

    /** Timeline, in seconds from the press. */
    private static final float APPEAR = 0.35f;   // box bounces in
    private static final float POP = 0.65f;      // lid flies off, confetti bursts
    private static final float BOX_GONE = 1.25f; // box has faded away
    private static final float END = 3.4f;       // last confetti gone

    private static final int RED = 0xFFD3202E;
    private static final int RED_DARK = 0xFF9E1420;
    private static final int GOLD = 0xFFF5C542;
    private static final int GOLD_DARK = 0xFFC8952A;
    private static final int[] COLORS = {
            0xFFE53935, 0xFFC62828, 0xFF43A047, 0xFF1B8E3E, 0xFFFFD54F,
            0xFFF5C542, 0xFFFFFFFF, 0xFFCFD8DC, 0xFF29B6F6, 0xFFEC407A,
    };

    private final Random random = new Random();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashPaint = new Paint();
    private final RectF rect = new RectF();
    private final Path path = new Path();
    private final List<Gift> gifts = new ArrayList<>();

    private SoundPool sounds;
    private int soundId;
    private boolean soundReady;
    private View shakeTarget;

    private static final class Piece {
        float x, y, vx, vy, w, h, spin, spinSpeed, angle, wobble, life;
        int color;
        boolean round;
    }

    private static final class Gift {
        long start;
        float cx, cy, size, tilt;
        float lidVx, lidVy, lidSpin;
        Piece[] pieces;
    }

    public GiftView(Context context) {
        super(context);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);

        sounds = new SoundPool.Builder()
                .setMaxStreams(MAX_AT_ONCE)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .build();
        sounds.setOnLoadCompleteListener((pool, id, status) -> soundReady = status == 0);
        soundId = sounds.load(context, R.raw.gift_sound, 1);
    }

    public void setShakeTarget(View v) {
        shakeTarget = v;
    }

    /** Each press adds another present at a slightly different spot and size. */
    public void explode() {
        int w = getWidth(), h = getHeight();
        explodeAt(w * (0.5f + (random.nextFloat() - 0.5f) * 0.3f),
                h * (0.55f + (random.nextFloat() - 0.5f) * 0.15f));
    }

    /** Present centred on ({@code x}, {@code y}), in this view's coordinates. */
    public void explodeAt(float x, float y) {
        if (soundReady) sounds.play(soundId, 1f, 1f, 1, 0, 1f);

        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        if (gifts.size() >= MAX_AT_ONCE) gifts.remove(0);

        Gift g = new Gift();
        g.start = SystemClock.uptimeMillis();
        g.cx = x;
        g.cy = y;
        g.size = h * (0.26f + random.nextFloat() * 0.06f);
        g.tilt = (random.nextFloat() - 0.5f) * 10f;
        g.lidVx = (random.nextFloat() - 0.5f) * h * 0.9f;
        g.lidVy = -h * (1.5f + random.nextFloat() * 0.4f);
        g.lidSpin = (random.nextBoolean() ? 1 : -1) * (260 + random.nextFloat() * 300);

        g.pieces = new Piece[CONFETTI];
        for (int i = 0; i < CONFETTI; i++) {
            Piece p = new Piece();
            // Mostly upward, fanning out like a fountain from the open box.
            double angle = -Math.PI / 2 + (random.nextGaussian() * 0.55);
            float speed = h * (0.9f + random.nextFloat() * 1.4f);
            p.x = g.cx + (random.nextFloat() - 0.5f) * g.size * 0.7f;
            p.y = g.cy - g.size * 0.35f;
            p.vx = (float) Math.cos(angle) * speed;
            p.vy = (float) Math.sin(angle) * speed;
            p.w = h * (0.012f + random.nextFloat() * 0.01f);
            p.h = p.w * (1.6f + random.nextFloat());
            p.round = random.nextFloat() < 0.2f;
            p.spin = random.nextFloat() * 6.28f;
            p.spinSpeed = 6 + random.nextFloat() * 10;
            p.angle = random.nextFloat() * 360;
            p.wobble = random.nextFloat() * 6.28f;
            p.life = 2.0f + random.nextFloat() * 0.9f;
            p.color = COLORS[random.nextInt(COLORS.length)];
            g.pieces[i] = p;
        }
        gifts.add(g);
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        float shake = 0f;
        int h = getHeight();

        Iterator<Gift> it = gifts.iterator();
        while (it.hasNext()) {
            Gift g = it.next();
            float t = (now - g.start) / 1000f;
            if (t > END) {
                it.remove();
                continue;
            }

            if (t < BOX_GONE) drawBox(canvas, g, t);

            if (t >= POP) {
                float tp = t - POP;
                drawConfetti(canvas, g, tp, h);

                // Golden flash and starburst at the moment the lid pops.
                if (tp < 0.18f) {
                    flashPaint.setColor(Color.argb((int) (90 * (1 - tp / 0.18f)), 255, 236, 170));
                    canvas.drawRect(0, 0, getWidth(), h, flashPaint);
                }
                if (tp < 0.4f) drawBurst(canvas, g, tp / 0.4f);
                if (tp < 0.25f) shake = Math.max(shake, 1 - tp / 0.25f);
            }
        }

        if (shakeTarget != null) {
            float amp = h * 0.007f * shake;
            shakeTarget.setTranslationX((random.nextFloat() - 0.5f) * 2 * amp);
            shakeTarget.setTranslationY((random.nextFloat() - 0.5f) * 2 * amp);
        }

        if (!gifts.isEmpty()) postInvalidateOnAnimation();
    }

    private void drawBox(Canvas canvas, Gift g, float t) {
        float s = g.size;
        // Scale: overshoot bounce in, a squash just before the pop, then shrink away.
        float scale;
        if (t < APPEAR) {
            float p = t / APPEAR;
            float c = 2.2f;
            float q = p - 1;
            scale = 1 + (c + 1) * q * q * q + c * q * q; // easeOutBack
        } else if (t < POP) {
            float p = (t - APPEAR) / (POP - APPEAR);
            scale = 1 - 0.06f * (float) Math.sin(p * Math.PI);
        } else {
            float p = (t - POP) / (BOX_GONE - POP);
            scale = 1 - 0.25f * p;
        }
        int alpha = t < POP ? 255 : (int) (255 * Math.max(0, 1 - (t - POP) / (BOX_GONE - POP)));
        float wiggle = t > APPEAR && t < POP
                ? (float) Math.sin((t - APPEAR) * 55) * 7f * (1 - (t - APPEAR) / (POP - APPEAR))
                : 0;

        canvas.save();
        canvas.translate(g.cx, g.cy);
        canvas.rotate(g.tilt + wiggle);
        canvas.scale(scale, scale);

        float bw = s, bh = s * 0.78f;       // box body
        float lw = s * 1.12f, lh = s * 0.22f; // lid
        float rib = s * 0.15f;                // ribbon width
        float bodyTop = -bh / 2 + lh * 0.5f;

        // Soft shadow.
        fill.setColor(Color.argb(alpha / 4, 0, 0, 0));
        rect.set(-bw * 0.55f, bh / 2 - s * 0.02f, bw * 0.55f, bh / 2 + s * 0.08f);
        canvas.drawOval(rect, fill);

        // Body.
        fill.setColor(withAlpha(RED, alpha));
        rect.set(-bw / 2, bodyTop, bw / 2, bh / 2);
        canvas.drawRoundRect(rect, s * 0.04f, s * 0.04f, fill);
        fill.setColor(withAlpha(RED_DARK, alpha));
        rect.set(bw * 0.18f, bodyTop, bw / 2, bh / 2);
        canvas.drawRect(rect, fill);
        // Vertical ribbon on the body.
        fill.setColor(withAlpha(GOLD, alpha));
        rect.set(-rib / 2, bodyTop, rib / 2, bh / 2);
        canvas.drawRect(rect, fill);
        fill.setColor(withAlpha(GOLD_DARK, alpha));
        rect.set(rib * 0.15f, bodyTop, rib / 2, bh / 2);
        canvas.drawRect(rect, fill);

        // Lid: sits on the box, then flies up and spins away.
        canvas.save();
        float lidY = bodyTop - lh / 2 + s * 0.02f;
        if (t >= POP) {
            float tp = t - POP;
            float gravity = getHeight() * 3.2f;
            canvas.translate(g.lidVx * tp / scale, (g.lidVy * tp + 0.5f * gravity * tp * tp) / scale);
            canvas.rotate(g.lidSpin * tp, 0, lidY);
        } else if (t > APPEAR) {
            // Lid rattles as the box wiggles.
            canvas.translate(0, -Math.abs(wiggle) * s * 0.004f);
        }
        drawLid(canvas, lw, lh, lidY, rib, s, alpha);
        canvas.restore();

        canvas.restore();
    }

    private void drawLid(Canvas canvas, float lw, float lh, float cy, float rib, float s, int alpha) {
        fill.setColor(withAlpha(RED, alpha));
        rect.set(-lw / 2, cy - lh / 2, lw / 2, cy + lh / 2);
        canvas.drawRoundRect(rect, s * 0.04f, s * 0.04f, fill);
        fill.setColor(withAlpha(RED_DARK, alpha));
        rect.set(-lw / 2, cy + lh * 0.2f, lw / 2, cy + lh / 2);
        canvas.drawRect(rect, fill);
        fill.setColor(withAlpha(GOLD, alpha));
        rect.set(-rib / 2, cy - lh / 2, rib / 2, cy + lh / 2);
        canvas.drawRect(rect, fill);

        // Bow: two loops and two tails on top of the lid.
        float top = cy - lh / 2;
        float loop = s * 0.24f;
        fill.setColor(withAlpha(GOLD, alpha));
        for (int side = -1; side <= 1; side += 2) {
            path.reset();
            path.moveTo(0, top);
            path.cubicTo(side * loop * 0.9f, top - loop * 1.1f,
                    side * loop * 1.5f, top - loop * 0.2f,
                    0, top);
            canvas.drawPath(path, fill);
            path.reset();
            path.moveTo(0, top);
            path.lineTo(side * loop * 0.55f, top + lh * 0.9f);
            path.lineTo(side * loop * 0.32f, top + lh * 0.75f);
            path.close();
            canvas.drawPath(path, fill);
        }
        stroke.setColor(withAlpha(GOLD_DARK, alpha));
        stroke.setStrokeWidth(s * 0.02f);
        for (int side = -1; side <= 1; side += 2) {
            path.reset();
            path.moveTo(0, top);
            path.cubicTo(side * loop * 0.9f, top - loop * 1.1f,
                    side * loop * 1.5f, top - loop * 0.2f,
                    0, top);
            canvas.drawPath(path, stroke);
        }
        fill.setColor(withAlpha(GOLD_DARK, alpha));
        canvas.drawCircle(0, top, s * 0.05f, fill);
    }

    /** Golden rays shooting out of the box opening. */
    private void drawBurst(Canvas canvas, Gift g, float p) {
        float cy = g.cy - g.size * 0.3f;
        stroke.setStrokeWidth(g.size * 0.03f * (1 - p) + 1);
        stroke.setColor(Color.argb((int) (220 * (1 - p)), 255, 230, 140));
        for (int i = 0; i < 12; i++) {
            double a = -Math.PI + Math.PI * (i + 0.5) / 12;
            float r0 = g.size * (0.2f + 0.9f * p);
            float r1 = r0 + g.size * 0.35f * (1 - p);
            canvas.drawLine(g.cx + (float) Math.cos(a) * r0, cy + (float) Math.sin(a) * r0,
                    g.cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1, stroke);
        }
    }

    private void drawConfetti(Canvas canvas, Gift g, float t, int h) {
        float gravity = h * 1.1f;
        float drag = 2.2f; // air resistance: pieces slow fast, then drift down
        float decay = (float) Math.exp(-drag * t);
        float travel = (1 - decay) / drag;
        float terminal = gravity / drag;
        for (Piece p : g.pieces) {
            if (t > p.life) continue;
            float x = p.x + p.vx * travel
                    + (float) Math.sin(p.wobble + t * 5) * h * 0.02f * Math.min(1, t * 2);
            float y = p.y + p.vy * travel + terminal * (t - travel);
            float fade = Math.min(1, (p.life - t) / 0.5f);
            fill.setColor(withAlpha(p.color, (int) (255 * fade)));

            canvas.save();
            canvas.translate(x, y);
            canvas.rotate(p.angle + t * 140);
            // 3D flip: the piece narrows and widens as it tumbles.
            float flip = (float) Math.cos(p.spin + t * p.spinSpeed);
            canvas.scale(Math.max(0.08f, Math.abs(flip)), 1);
            if (p.round) {
                canvas.drawCircle(0, 0, p.w * 0.6f, fill);
            } else {
                rect.set(-p.w / 2, -p.h / 2, p.w / 2, p.h / 2);
                canvas.drawRect(rect, fill);
            }
            canvas.restore();
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, alpha)) << 24);
    }

    public void release() {
        if (sounds != null) {
            sounds.release();
            sounds = null;
        }
    }
}
