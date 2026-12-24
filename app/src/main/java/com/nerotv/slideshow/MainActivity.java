package com.nerotv.slideshow;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen photo slideshow for Android TV.
 *
 * Plays the photo library in the app's storage. Built-in photos (see convertPhotos in
 * app/build.gradle.kts) are copied into it once; phones add and delete photos (press UP for the QR code).
 *
 * Remote: RIGHT = next, LEFT = previous, OK = explosion (in December: a present with confetti),
 *         Play-Pause = pause / resume,
 *         UP or MENU = show / hide the "add photos from your phone" QR code (and the update option),
 *         DOWN = random order on / off.
 *
 * New versions on GitHub Releases are found by {@link Updater}: a badge shows above the date, and
 * the QR panel offers to install it.
 */
public class MainActivity extends Activity {

    private static final long SLIDE_DURATION_MS = 8000;
    private static final long UPLOAD_SETTLE_MS = 1500;
    /** How often the QR code gets a new key, and how often we check the TV's address. */
    private static final long QR_ROTATE_MS = 10 * 60 * 1000;
    private static final long QR_CHECK_MS = 30 * 1000;
    /** Background of the corner QR card. A bit darker than the other labels so phones can read it. */
    private static final int CORNER_QR_BG = 0x66000000;
    private static final String ASSET_DIR = "photos";

    /** Absolute paths of the photos in the library (built-in ones are copied in on first run). */
    private final List<String> photos = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService loader = Executors.newSingleThreadExecutor();

    private File uploadDir;
    private PhotoServer server;

    private SlideStage stage;
    /** Burn-in protection: slowly moves the photos and labels a few pixels. */
    private PixelShift pixelShift;
    private TextView status;
    private View qrPanel;
    private ExplosionView explosion;
    /** December's version of the explosion. */
    private GiftView gift;
    /** Debug builds only: force the present (true) or the explosion (false), from the launch intent. */
    private Boolean forceChristmas;

    /** How often to look for a new version on GitHub while the app is open. */
    private static final long UPDATE_CHECK_MS = 6 * 60 * 60 * 1000L;
    /** Newer version found on GitHub, or null. Main thread only. */
    private Updater.Release update;
    private long lastUpdateCheck;
    private TextView updateBadge;
    private View updateRow;
    private TextView updateTitle;
    private TextView updateAction;
    /** TV build (remote control) or tablet build (touch): changes the on-screen hints. */
    private static final boolean isTv = !BuildConfig.TABLET;
    private ImageView qrImage;
    private TextView qrUrl;
    private View cornerQrCard;
    private ImageView cornerQr;
    /** URL currently encoded in both QR codes (null when offline). */
    private String shownUrl;
    private long lastKeyRotation;
    private int index = -1;
    private int loadGeneration = 0;
    private boolean paused = false;
    private boolean resumed = false;
    /** Random order on/off (saved, and shared with the phone page). */
    private boolean shuffle;

    /** First photo of the current upload batch, and how many arrived. Main thread only. */
    private File firstNewUpload;
    private int newUploadCount;

    private final Runnable advance = () -> show(+1);
    private final Runnable hideStatus = () -> status.setVisibility(View.GONE);
    private final Runnable applyUploads = this::applyUploads;
    private final Runnable updateCheck = new Runnable() {
        @Override
        public void run() {
            lastUpdateCheck = System.currentTimeMillis();
            new Thread(() -> {
                Updater.Release r = Updater.check();
                handler.post(() -> setUpdate(r));
            }, "NeroTV-UpdateCheck").start();
            handler.postDelayed(this, UPDATE_CHECK_MS);
        }
    };
    private final Runnable qrTick = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            if (now - lastKeyRotation >= QR_ROTATE_MS) {
                if (lastKeyRotation != 0) server.rotateKey();
                lastKeyRotation = now;
            }
            refreshQr();
            handler.postDelayed(this, QR_CHECK_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        uploadDir = new File(getFilesDir(), "uploads");
        shuffle = PhotoServer.isShuffle(uploadDir);
        server = new PhotoServer(uploadDir, readRawText(R.raw.upload).replace("__DEVICE__", isTv ? "la TV" : "la tablet"), new PhotoServer.Listener() {
            @Override
            public void onPhotosChanged(File added) {
                handler.post(() -> {
                    if (added != null) {
                        if (firstNewUpload == null) firstNewUpload = added;
                        newUploadCount++;
                        handler.removeCallbacks(applyUploads);
                        handler.postDelayed(applyUploads, UPLOAD_SETTLE_MS);
                    } else {
                        reloadPhotos(null);
                    }
                });
            }

            @Override
            public void onShuffleChanged(boolean on) {
                handler.post(() -> setShuffle(on, false));
            }
        });

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        stage = new SlideStage(this);
        root.addView(stage.photoLayer, matchParent());

        // Bottom-left: small always-visible QR code, with the NeroTV badge below it.
        LinearLayout corner = new LinearLayout(this);
        corner.setOrientation(LinearLayout.VERTICAL);
        corner.setGravity(Gravity.START);
        cornerQrCard = newCornerQr();
        corner.addView(cornerQrCard, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        corner.addView(stage.newBrandBadge(), blp);
        root.addView(corner, newBadgeLayoutParams());

        // Bottom-right: "update available" (when there is one) above when the photo was taken.
        LinearLayout bottomRight = new LinearLayout(this);
        bottomRight.setOrientation(LinearLayout.VERTICAL);
        bottomRight.setGravity(Gravity.END);
        updateBadge = newUpdateBadge();
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ulp.bottomMargin = dp(10);
        ulp.gravity = Gravity.END;
        bottomRight.addView(updateBadge, ulp);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.gravity = Gravity.END;
        bottomRight.addView(stage.dateLabel, dlp);
        root.addView(bottomRight, stage.dateLayoutParams());

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        status.setPadding(dp(20), dp(10), dp(20), dp(10));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(0x99000000);
        sbg.setCornerRadius(dp(24));
        status.setBackground(sbg);
        status.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(28); // top, so it never covers the corner labels
        root.addView(status, lp);

        qrPanel = newQrPanel();
        qrPanel.setVisibility(View.GONE);
        root.addView(qrPanel, matchParent());

        pixelShift = new PixelShift(this.stage.photoLayer, corner, bottomRight, status);

        // Explosions play on top of everything; the UI underneath shakes.
        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        stage.addView(root, matchParent());
        explosion = new ExplosionView(this);
        explosion.setShakeTarget(root);
        stage.addView(explosion, matchParent());
        gift = new GiftView(this);
        gift.setShakeTarget(root);
        stage.addView(gift, matchParent());
        if (BuildConfig.DEBUG && getIntent().hasExtra("xmas")) {
            forceChristmas = getIntent().getBooleanExtra("xmas", true);
        }
        setContentView(stage);
        // Copy any new built-in photos into the library first, then start the slideshow.
        loader.execute(() -> {
            importBundledPhotos();
            handler.post(() -> {
                reloadPhotos(null); // starts the slideshow if there are photos
                if (!photos.isEmpty()) {
                    showStatus(isTv
                            ? "Presiona ▲ en el control para agregar o quitar fotos desde tu celular"
                            : "Desliza hacia arriba para agregar o quitar fotos desde tu celular", 6000);
                }
            });
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        server.start();
        handler.removeCallbacks(qrTick);
        handler.post(qrTick);
        Updater.listener = (text, sticky) -> {
            if (text == null) handler.post(hideStatus);
            else showStatus(text, sticky ? 0 : 5000);
        };
        handler.removeCallbacks(updateCheck);
        long wait = lastUpdateCheck + UPDATE_CHECK_MS - System.currentTimeMillis();
        handler.postDelayed(updateCheck, Math.max(0, wait));
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacks(qrTick);
        handler.removeCallbacks(updateCheck);
        Updater.listener = null;
        server.stop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        hideSystemUi();
        pixelShift.start();
        if (!photos.isEmpty() && !paused) scheduleNext();
        if (update != null && Updater.permissionJustGranted(this)) Updater.install(this, update);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        pixelShift.stop();
        handler.removeCallbacks(advance);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        server.shutdown();
        explosion.release();
        gift.release();
        loader.shutdownNow();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    // ------------------------------------------------------------------ views

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static FrameLayout.LayoutParams matchParent() {
        return SlideStage.matchParent();
    }

    /** Small card (same see-through black as the other labels) with a white QR code and "Agrega fotos". */
    private View newCornerQr() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(10), dp(10), dp(10), dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CORNER_QR_BG);
        bg.setCornerRadius(dp(18));
        card.setBackground(bg);

        cornerQr = new ImageView(this);
        card.addView(cornerQr, new LinearLayout.LayoutParams(dp(92), dp(92)));

        TextView caption = new TextView(this);
        caption.setText("Agrega fotos");
        caption.setTextColor(Color.WHITE);
        caption.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        caption.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        caption.setShadowLayer(dp(3), 0, dp(1), 0xCC000000);
        caption.setGravity(Gravity.CENTER);
        card.addView(caption);
        card.setVisibility(View.GONE); // shown once there's a network address
        return card;
    }

    private FrameLayout.LayoutParams newBadgeLayoutParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        lp.leftMargin = dp(28);
        lp.bottomMargin = dp(24);
        return lp;
    }

    /** Dimmed full-screen panel with a QR code that opens the upload page on a phone. */
    private View newQrPanel() {
        FrameLayout dim = new FrameLayout(this);
        dim.setBackgroundColor(0xCC000000);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(28), dp(28), dp(36), dp(28));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(24));
        card.setBackground(bg);

        qrImage = new ImageView(this);
        card.addView(qrImage, new LinearLayout.LayoutParams(dp(240), dp(240)));

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(300),
                LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(28);
        card.addView(text, tlp);

        TextView title = new TextView(this);
        title.setText("Administra las fotos desde tu celular");
        title.setTextColor(0xFF181412);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        text.addView(title);

        TextView steps = new TextView(this);
        steps.setText("1.  Conecta tu celular al mismo Wi-Fi que " + (isTv ? "la TV" : "la tablet") + "\n"
                + "2.  Escanea este código con la cámara del celular\n"
                + "3.  Agrega fotos nuevas o borra las que no quieras");
        steps.setTextColor(0xFF4A403A);
        steps.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        steps.setLineSpacing(dp(6), 1f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(14);
        text.addView(steps, slp);

        qrUrl = new TextView(this);
        qrUrl.setTextColor(0xFF8A7D75);
        qrUrl.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ulp.topMargin = dp(16);
        text.addView(qrUrl, ulp);

        TextView close = new TextView(this);
        close.setText(isTv ? "Presiona ATRÁS para cerrar" : "Toca la pantalla para cerrar");
        close.setTextColor(0xFFA87A50);
        close.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        close.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(12);
        text.addView(close, clp);

        // Shown only when a new version is available.
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(14));
        GradientDrawable rbg = new GradientDrawable();
        rbg.setColor(0xFFFFF4DC);
        rbg.setStroke(dp(2), 0xFFE8B84A);
        rbg.setCornerRadius(dp(14));
        row.setBackground(rbg);
        updateTitle = new TextView(this);
        updateTitle.setTextColor(0xFF181412);
        updateTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        updateTitle.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(updateTitle);
        updateAction = new TextView(this);
        updateAction.setText(isTv ? "Presiona OK para actualizar" : "Toca aquí para actualizar");
        updateAction.setTextColor(Color.WHITE);
        updateAction.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        updateAction.setTypeface(Typeface.DEFAULT_BOLD);
        updateAction.setPadding(dp(16), dp(8), dp(16), dp(8));
        GradientDrawable abg = new GradientDrawable();
        abg.setColor(0xFFC8952A);
        abg.setCornerRadius(dp(20));
        updateAction.setBackground(abg);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(8);
        row.addView(updateAction, alp);
        updateRow = row;
        updateRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(18);
        text.addView(updateRow, rlp);

        dim.addView(card, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        return dim;
    }

    /** Small gold pill shown above the date when a new version is available. */
    private TextView newUpdateBadge() {
        TextView b = new TextView(this);
        b.setText("⬆  Actualización disponible");
        b.setTextColor(0xFFFFE7A8);
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setShadowLayer(dp(3), 0, dp(1), 0xCC000000);
        b.setPadding(dp(16), dp(7), dp(16), dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x80000000);
        bg.setStroke(dp(1), 0xAAE8B84A);
        bg.setCornerRadius(dp(40));
        b.setBackground(bg);
        b.setVisibility(View.GONE);
        return b;
    }

    /** Shows or hides the update badge and the QR panel's update option. */
    private void setUpdate(Updater.Release r) {
        boolean wasNone = update == null;
        update = r;
        updateBadge.setVisibility(r == null ? View.GONE : View.VISIBLE);
        updateRow.setVisibility(r == null ? View.GONE : View.VISIBLE);
        if (r == null) return;
        updateTitle.setText("Nueva versión " + r.version + " disponible");
        if (resumed && Updater.permissionJustGranted(this)) {
            Updater.install(this, r); // reopened after allowing installs: carry on
            return;
        }
        if (wasNone && qrPanel.getVisibility() != View.VISIBLE) {
            showStatus(isTv
                    ? "Hay una actualización: presiona ▲ en el control"
                    : "Hay una actualización: desliza hacia arriba", 6000);
        }
    }

    private void startUpdate() {
        hideQr();
        if (update != null) Updater.install(this, update);
    }

    /** OK / double-tap: a present with confetti in December, the explosion the rest of the year. */
    private boolean isChristmas() {
        if (forceChristmas != null) return forceChristmas;
        return Calendar.getInstance().get(Calendar.MONTH) == Calendar.DECEMBER;
    }

    private void celebrate() {
        if (isChristmas()) gift.explode(); else explosion.explode();
    }

    /** At screen coordinates ({@code rawX}, {@code rawY}), e.g. where the user tapped. */
    private void celebrateAt(float rawX, float rawY) {
        View v = isChristmas() ? gift : explosion;
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        if (v == gift) gift.explodeAt(rawX - at[0], rawY - at[1]);
        else explosion.explodeAt(rawX - at[0], rawY - at[1]);
    }

    private void showQr() {
        server.start();
        refreshQr();
        if (shownUrl == null) {
            showStatus(isTv ? "La TV no está conectada a una red" : "La tablet no está conectada a una red", 4000);
            return;
        }
        qrPanel.setVisibility(View.VISIBLE);
        qrPanel.bringToFront();
    }

    /** Re-draws both QR codes if the URL changed (new key, or the TV got a new address). */
    private void refreshQr() {
        String url = server.url();
        if (url == null) {
            shownUrl = null;
            cornerQrCard.setVisibility(View.GONE);
            return;
        }
        if (url.equals(shownUrl)) return;
        Bitmap big = makeQr(url, 480, Color.BLACK, Color.WHITE);
        // White code on a clear background, so the card's see-through black shows behind it.
        Bitmap small = makeQr(url, dp(92), Color.WHITE, Color.TRANSPARENT);
        if (big == null || small == null) return;
        shownUrl = url;
        qrImage.setImageBitmap(big);
        qrUrl.setText(url);
        cornerQr.setImageBitmap(small);
        cornerQrCard.setVisibility(View.VISIBLE);
    }

    private void hideQr() {
        qrPanel.setVisibility(View.GONE);
    }

    private static Bitmap makeQr(String text, int size, int dark, int light) {
        try {
            Map<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints);
            int w = m.getWidth(), h = m.getHeight();
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    px[y * w + x] = m.get(x, y) ? dark : light;
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null;
        }
    }

    private String readRawText(int id) {
        try (InputStream in = getResources().openRawResource(id)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        } catch (IOException e) {
            return "";
        }
    }

    // ---------------------------------------------------------------- loading

    /**
     * Rebuilds the playlist (bundled + uploaded). Keeps showing the current photo where possible;
     * if {@code jumpTo} is given, shows that photo next.
     */
    private void reloadPhotos(File jumpTo) {
        String current = (index >= 0 && index < photos.size()) ? photos.get(index) : null;
        boolean wasEmpty = photos.isEmpty();

        List<String> library = libraryOrder();
        if (!shuffle) {
            photos.clear();
            photos.addAll(library);
        } else if (wasEmpty) {
            photos.clear();
            photos.addAll(library);
            Collections.shuffle(photos);
        } else {
            // Keep the current random order; drop deleted photos and add new ones at the end.
            List<String> next = new ArrayList<>();
            for (String p : photos) if (library.contains(p)) next.add(p);
            for (String p : library) if (!next.contains(p)) next.add(p);
            photos.clear();
            photos.addAll(next);
        }

        if (photos.isEmpty()) {
            index = -1;
            handler.removeCallbacks(advance);
            stage.clear();
            showStatus(isTv
                    ? "Todavía no hay fotos. Presiona ▲ para agregarlas desde tu celular"
                    : "Todavía no hay fotos. Desliza hacia arriba para agregarlas desde tu celular", 0);
            return;
        }

        if (jumpTo != null && photos.contains(jumpTo.getAbsolutePath())) {
            index = photos.indexOf(jumpTo.getAbsolutePath()) - 1;
            show(+1);
        } else if (wasEmpty) {
            start();
        } else {
            int i = current == null ? -1 : photos.indexOf(current);
            if (i >= 0) {
                index = i;
            } else {
                // The photo on screen was deleted: move on to the next one.
                index = Math.min(Math.max(index, 0), photos.size()) - 1;
                show(+1);
            }
        }
    }

    /**
     * Copies built-in photos (assets/photos) into the library the phone manages, once each.
     * Names already imported are remembered, so a photo deleted from the phone stays deleted.
     */
    private void importBundledPhotos() {
        File record = new File(getFilesDir(), "imported_bundled_photos.txt");
        Set<String> done = new HashSet<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(record), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) done.add(line);
        } catch (IOException ignored) {
        }

        String[] names;
        try {
            names = getAssets().list(ASSET_DIR);
        } catch (IOException e) {
            return;
        }
        if (names == null) return;
        Arrays.sort(names);
        uploadDir.mkdirs();
        for (String n : names) {
            if (!isImageName(n) || done.contains(n)) continue;
            // "b_" sorts before "phone_", so built-in photos play before phone uploads.
            String safe = "b_" + n.substring(0, n.lastIndexOf('.')).replaceAll("[^A-Za-z0-9_.-]", "_") + ".jpg";
            File dest = new File(uploadDir, safe);
            File tmp = new File(uploadDir, ".import_tmp");
            try (InputStream in = getAssets().open(ASSET_DIR + "/" + n);
                 OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int k;
                while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
            } catch (IOException e) {
                tmp.delete();
                continue;
            }
            if (!tmp.renameTo(dest)) {
                tmp.delete();
                continue;
            }
            try (Writer w = new OutputStreamWriter(new FileOutputStream(record, true), StandardCharsets.UTF_8)) {
                w.write(n + "\n");
            } catch (IOException ignored) {
            }
        }
    }

    private List<String> libraryOrder() {
        List<String> list = new ArrayList<>();
        for (File f : PhotoServer.listPhotos(uploadDir)) list.add(f.getAbsolutePath());
        return list;
    }

    /**
     * Turns random order on or off without changing the photo on screen.
     * {@code fromRemote}: saves the setting (the phone page saves it itself).
     */
    private void setShuffle(boolean on, boolean fromRemote) {
        if (fromRemote) PhotoServer.setShuffle(uploadDir, on);
        boolean changed = on != shuffle;
        shuffle = on;
        showStatus(on ? "Orden aleatorio activado" : "Orden aleatorio desactivado", 3000);
        if (!changed || photos.isEmpty()) return;

        String current = (index >= 0 && index < photos.size()) ? photos.get(index) : null;
        List<String> library = libraryOrder();
        photos.clear();
        photos.addAll(library);
        if (on) {
            Collections.shuffle(photos);
            if (current != null && photos.remove(current)) photos.add(0, current);
            index = current != null ? 0 : -1;
        } else {
            index = current != null ? photos.indexOf(current) : -1;
        }
    }

    private void applyUploads() {
        File first = firstNewUpload;
        int count = newUploadCount;
        firstNewUpload = null;
        newUploadCount = 0;
        hideQr();
        reloadPhotos(first);
        showStatus(count == 1 ? "Se agregó 1 foto nueva desde tu celular"
                : "Se agregaron " + count + " fotos nuevas desde tu celular", 4000);
    }

    private static boolean isImageName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".webp") || n.endsWith(".gif") || n.endsWith(".bmp");
    }

    // -------------------------------------------------------------- slideshow

    private void start() {
        status.setVisibility(View.GONE);
        index = -1;
        show(+1);
    }

    private void scheduleNext() {
        handler.removeCallbacks(advance);
        if (resumed && !paused) handler.postDelayed(advance, SLIDE_DURATION_MS);
    }

    private void show(int delta) {
        if (photos.isEmpty()) return;
        handler.removeCallbacks(advance);
        // In random order, reshuffle at the end of each round (without repeating the current photo).
        if (shuffle && delta > 0 && photos.size() > 2 && index == photos.size() - 1) {
            String current = photos.get(index);
            Collections.shuffle(photos);
            photos.remove(current);
            photos.add(0, current);
            index = 0;
        }
        index = ((index + delta) % photos.size() + photos.size()) % photos.size();
        final String item = photos.get(index);
        final int generation = ++loadGeneration;

        DisplayMetrics dm = getResources().getDisplayMetrics();
        final int maxW = dm.widthPixels;
        final int maxH = dm.heightPixels;

        loader.execute(() -> {
            PhotoDecoder.Decoded d = PhotoDecoder.decode(item, maxW, maxH);
            handler.post(() -> {
                if (generation != loadGeneration || isFinishing()) return;
                if (d == null) {
                    // Unreadable file: drop it and move on.
                    int i = photos.indexOf(item);
                    if (i >= 0) {
                        photos.remove(i);
                        if (i <= index) index--;
                    }
                    if (photos.isEmpty()) {
                        showStatus("No se pudo abrir ninguna foto.", 0);
                    } else {
                        show(+1);
                    }
                    return;
                }
                stage.crossfadeTo(d);
                scheduleNext();
            });
        });
    }

    // ------------------------------------------------------------------ touch

    /** Tablet gestures (tablet builds only), mapped onto the same actions as the remote buttons. */
    private GestureDetector gestures;

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (isTv) return super.dispatchTouchEvent(ev);
        if (gestures == null) {
            gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onDown(MotionEvent e) {
                    return true;
                }

                @Override
                public boolean onSingleTapConfirmed(MotionEvent e) {
                    if (qrPanel.getVisibility() == View.VISIBLE && update != null
                            && isInside(updateRow, e.getRawX(), e.getRawY())) {
                        startUpdate();
                        return true;
                    }
                    return press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
                }

                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    if (qrPanel.getVisibility() == View.VISIBLE) return press(KeyEvent.KEYCODE_DPAD_CENTER);
                    // The blast (or present) appears under the finger.
                    celebrateAt(e.getRawX(), e.getRawY());
                    return true;
                }

                @Override
                public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                    if (e1 == null) return false;
                    float dx = e2.getX() - e1.getX();
                    float dy = e2.getY() - e1.getY();
                    if (Math.max(Math.abs(dx), Math.abs(dy)) < dp(48)) return false;
                    if (Math.abs(dx) > Math.abs(dy)) {
                        return press(dx < 0 ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT);
                    }
                    return press(dy < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
                }
            });
        }
        gestures.onTouchEvent(ev);
        return true;
    }

    private static boolean isInside(View v, float rawX, float rawY) {
        if (v.getVisibility() != View.VISIBLE) return false;
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        return rawX >= at[0] && rawX < at[0] + v.getWidth() && rawY >= at[1] && rawY < at[1] + v.getHeight();
    }

    private boolean press(int keyCode) {
        return onKeyDown(keyCode, new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
    }

    // ----------------------------------------------------------------- remote

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        boolean qrOpen = qrPanel.getVisibility() == View.VISIBLE;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_MENU:
                if (qrOpen) hideQr(); else showQr();
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (qrOpen) {
                    hideQr();
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (qrOpen) hideQr();
                else setShuffle(!shuffle, true);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (qrOpen) return true;
                show(+1);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (qrOpen) return true;
                show(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (qrOpen && update != null && isTv) startUpdate();
                else if (qrOpen) hideQr();
                else if (event.getRepeatCount() == 0) celebrate();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (qrOpen) {
                    hideQr();
                    return true;
                }
                if (photos.isEmpty()) return true;
                paused = !paused;
                if (paused) {
                    handler.removeCallbacks(advance);
                    showStatus("En pausa  (" + (index + 1) + " / " + photos.size() + ")", 0);
                } else {
                    showStatus("Reproduciendo", 2000);
                    scheduleNext();
                }
                return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    /** Shows a message at the bottom; hides it after {@code durationMs}, or never if 0. */
    private void showStatus(String text, long durationMs) {
        handler.removeCallbacks(hideStatus);
        status.setText(text);
        status.setVisibility(View.VISIBLE);
        if (durationMs > 0) handler.postDelayed(hideStatus, durationMs);
    }
}
