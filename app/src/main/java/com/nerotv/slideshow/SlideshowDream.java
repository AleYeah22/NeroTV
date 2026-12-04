package com.nerotv.slideshow;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.service.dreams.DreamService;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Screensaver ("daydream"): plays the same photo library as the app, in the saved order
 * (or random, if random order is on), with the date and the NeroTV badge.
 * Any button on the remote closes it. The phone upload server does not run here.
 */
public class SlideshowDream extends DreamService {

    private static final long SLIDE_DURATION_MS = 8000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<String> photos = new ArrayList<>();
    private ExecutorService loader;
    private SlideStage stage;
    private TextView empty;
    /** Burn-in protection: slowly moves the photos and labels a few pixels. */
    private PixelShift pixelShift;
    private File uploadDir;
    private int index = -1;
    private int generation = 0;
    private boolean running;

    private final Runnable advance = this::showNext;

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false); // any key wakes the TV up
        setFullscreen(true);
        setScreenBright(true);

        uploadDir = new File(getFilesDir(), "uploads");
        stage = new SlideStage(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.addView(stage.photoLayer, SlideStage.matchParent());
        root.addView(stage.dateLabel, stage.dateLayoutParams());

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        blp.leftMargin = stage.dp(28);
        blp.bottomMargin = stage.dp(24);
        View badge = stage.newBrandBadge();
        root.addView(badge, blp);

        empty = new TextView(this);
        empty.setText("Abre NeroTV para agregar fotos");
        empty.setTextColor(0xCCFFFFFF);
        empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        empty.setVisibility(TextView.GONE);
        root.addView(empty, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        pixelShift = new PixelShift(stage.photoLayer, badge, stage.dateLabel, empty);
        setContentView(root);
    }

    @Override
    public void onDreamingStarted() {
        super.onDreamingStarted();
        running = true;
        pixelShift.start();
        loader = Executors.newSingleThreadExecutor();
        index = -1;
        photos.clear();
        showNext();
    }

    @Override
    public void onDreamingStopped() {
        super.onDreamingStopped();
        running = false;
        if (pixelShift != null) pixelShift.stop();
        generation++;
        handler.removeCallbacksAndMessages(null);
        if (loader != null) loader.shutdownNow();
    }

    @Override
    public void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        handler.removeCallbacksAndMessages(null);
        if (loader != null) loader.shutdownNow();
        if (stage != null) stage.clear();
    }

    /** Rebuilds the playlist from the library, so phone changes show up on the next round. */
    private void reloadPlaylist() {
        String current = (index >= 0 && index < photos.size()) ? photos.get(index) : null;
        photos.clear();
        for (File f : PhotoServer.listPhotos(uploadDir)) photos.add(f.getAbsolutePath());
        if (PhotoServer.isShuffle(uploadDir)) {
            Collections.shuffle(photos);
            // Don't show the same photo twice in a row across rounds.
            if (current != null && photos.size() > 1 && photos.get(0).equals(current)) {
                photos.remove(0);
                photos.add(current);
            }
        }
        index = -1;
    }

    private void showNext() {
        if (!running) return;
        handler.removeCallbacks(advance);
        if (photos.isEmpty() || index >= photos.size() - 1) reloadPlaylist();
        if (photos.isEmpty()) {
            stage.clear();
            empty.setVisibility(TextView.VISIBLE);
            handler.postDelayed(advance, SLIDE_DURATION_MS); // check again later
            return;
        }
        empty.setVisibility(TextView.GONE);
        index++;
        final String item = photos.get(index);
        final int gen = ++generation;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        final int maxW = dm.widthPixels;
        final int maxH = dm.heightPixels;
        loader.execute(() -> {
            PhotoDecoder.Decoded d = PhotoDecoder.decode(item, maxW, maxH);
            handler.post(() -> {
                if (!running || gen != generation) return;
                if (d != null) {
                    stage.crossfadeTo(d);
                    handler.postDelayed(advance, SLIDE_DURATION_MS);
                } else {
                    // Unreadable (or just deleted): skip it.
                    handler.postDelayed(advance, 500);
                }
            });
        });
    }
}
