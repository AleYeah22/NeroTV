package com.nerotv.slideshow;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The parts of the slideshow shared by the app and the screensaver: two photo slides that
 * crossfade, the "when it was taken" label, and the NeroTV badge.
 */
final class SlideStage {

    static final long FADE_DURATION_MS = 1200;

    private final Context context;
    /** Full-screen layer holding the two slides. */
    final FrameLayout photoLayer;
    /** Bottom-right date label; add it with {@link #dateLayoutParams()}. */
    final TextView dateLabel;

    private Slide front;
    private Slide back;

    SlideStage(Context context) {
        this.context = context;

        // Photos live in their own layer so the crossfade never covers the overlays.
        photoLayer = new FrameLayout(context);
        front = new Slide();
        back = new Slide();
        back.root.setAlpha(0f);
        photoLayer.addView(front.root, matchParent());
        photoLayer.addView(back.root, matchParent());

        dateLabel = new TextView(context);
        dateLabel.setTextColor(Color.WHITE);
        dateLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        dateLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        dateLabel.setShadowLayer(dp(3), 0, dp(1), 0xCC000000);
        dateLabel.setPadding(dp(18), dp(10), dp(18), dp(10));
        GradientDrawable dbg = new GradientDrawable();
        dbg.setColor(0x66000000);
        dbg.setCornerRadius(dp(40));
        dateLabel.setBackground(dbg);
        dateLabel.setVisibility(View.GONE);
    }

    FrameLayout.LayoutParams dateLayoutParams() {
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        dlp.rightMargin = dp(28);
        dlp.bottomMargin = dp(34);
        return dlp;
    }

    int dp(float v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }

    static FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
    }

    /** Empties both slides and hides the date. */
    void clear() {
        front.clear();
        back.clear();
        dateLabel.setVisibility(View.GONE);
    }

    /** Fades from the photo on screen to {@code d}, and swaps the date. */
    void crossfadeTo(PhotoDecoder.Decoded d) {
        back.root.animate().cancel();
        front.root.animate().cancel();
        back.set(d);
        back.root.setAlpha(0f);
        back.root.bringToFront();
        back.root.animate().alpha(1f).setDuration(FADE_DURATION_MS).start();

        Slide oldFront = front;
        front = back;
        back = oldFront;
        final Slide fading = back;
        // End action only runs if the fade completes (not when cancelled by a quick skip).
        fading.root.animate().alpha(0f).setDuration(FADE_DURATION_MS)
                .withEndAction(fading::clear)
                .start();

        // Swap the date with a quick fade.
        dateLabel.animate().cancel();
        if (d.date == null) {
            dateLabel.animate().alpha(0f).setDuration(FADE_DURATION_MS / 2)
                    .withEndAction(() -> dateLabel.setVisibility(View.GONE)).start();
        } else if (dateLabel.getVisibility() != View.VISIBLE) {
            dateLabel.setText(d.date);
            dateLabel.setAlpha(0f);
            dateLabel.setVisibility(View.VISIBLE);
            dateLabel.animate().alpha(1f).setDuration(FADE_DURATION_MS / 2).start();
        } else {
            dateLabel.animate().alpha(0f).setDuration(FADE_DURATION_MS / 2).withEndAction(() -> {
                dateLabel.setText(d.date);
                dateLabel.animate().alpha(1f).setDuration(FADE_DURATION_MS / 2).start();
            }).start();
        }
    }

    /** Bottom-left "NeroTV" badge: the dog drawing plus the name. */
    View newBrandBadge() {
        LinearLayout badge = new LinearLayout(context);
        badge.setOrientation(LinearLayout.HORIZONTAL);
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setPadding(dp(10), dp(6), dp(18), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x66000000);
        bg.setCornerRadius(dp(40));
        badge.setBackground(bg);

        ImageView logo = new ImageView(context);
        logo.setImageResource(R.drawable.nero_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        badge.addView(logo, new LinearLayout.LayoutParams(dp(56), dp(56)));

        TextView name = new TextView(context);
        name.setText("NeroTV");
        name.setTextColor(Color.WHITE);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 26);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setShadowLayer(dp(3), 0, dp(1), 0xCC000000);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.leftMargin = dp(8);
        badge.addView(name, nlp);
        return badge;
    }

    /** One full-screen slide: blurred, darkened copy of the photo behind the photo itself. */
    private final class Slide {
        final FrameLayout root = new FrameLayout(context);
        final ImageView blur = new ImageView(context);
        final ImageView photo = new ImageView(context);

        Slide() {
            blur.setScaleType(ImageView.ScaleType.CENTER_CROP);
            blur.setColorFilter(new PorterDuffColorFilter(0x73000000, PorterDuff.Mode.SRC_ATOP));
            photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            root.addView(blur, matchParent());
            root.addView(photo, matchParent());
        }

        void set(PhotoDecoder.Decoded d) {
            blur.setImageBitmap(d.blur);
            photo.setImageBitmap(d.photo);
        }

        void clear() {
            blur.setImageDrawable(null);
            photo.setImageDrawable(null);
        }
    }
}
