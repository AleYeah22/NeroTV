package com.nerotv.slideshow;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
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
 * Remote: RIGHT = next, LEFT = previous, OK = explosion, Play-Pause = pause / resume,
 *         UP or MENU = show / hide the "add photos from your phone" QR code,
 *         DOWN = random order on / off.
 */
public class MainActivity extends Activity {

    private static final long SLIDE_DURATION_MS = 8000;
    private static final long FADE_DURATION_MS = 1200;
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

    private Slide front;
    private Slide back;
    private TextView dateLabel;
    private TextView status;
    private View qrPanel;
    private ExplosionView explosion;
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
        server = new PhotoServer(uploadDir, readRawText(R.raw.upload), new PhotoServer.Listener() {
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

        // Photos live in their own layer so the crossfade never covers the overlays.
        FrameLayout photoLayer = new FrameLayout(this);
        front = new Slide();
        back = new Slide();
        back.root.setAlpha(0f);
        photoLayer.addView(front.root, matchParent());
        photoLayer.addView(back.root, matchParent());
        root.addView(photoLayer, matchParent());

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
        corner.addView(newBrandBadge(), blp);
        root.addView(corner, newBadgeLayoutParams());

        // Bottom-right: when the photo was taken.
        dateLabel = new TextView(this);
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
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        dlp.rightMargin = dp(28);
        dlp.bottomMargin = dp(34);
        root.addView(dateLabel, dlp);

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

        // Explosions play on top of everything; the UI underneath shakes.
        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        stage.addView(root, matchParent());
        explosion = new ExplosionView(this);
        explosion.setShakeTarget(root);
        stage.addView(explosion, matchParent());
        setContentView(stage);
        // Copy any new built-in photos into the library first, then start the slideshow.
        loader.execute(() -> {
            importBundledPhotos();
            handler.post(() -> {
                reloadPhotos(null); // starts the slideshow if there are photos
                if (!photos.isEmpty()) {
                    showStatus("Presiona ▲ en el control para agregar o quitar fotos desde tu celular", 6000);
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
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacks(qrTick);
        server.stop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        hideSystemUi();
        if (!photos.isEmpty() && !paused) scheduleNext();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        handler.removeCallbacks(advance);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        server.shutdown();
        explosion.release();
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
        return new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
    }

    /** One full-screen slide: blurred, darkened copy of the photo behind the photo itself. */
    private final class Slide {
        final FrameLayout root = new FrameLayout(MainActivity.this);
        final ImageView blur = new ImageView(MainActivity.this);
        final ImageView photo = newImageView();

        Slide() {
            blur.setScaleType(ImageView.ScaleType.CENTER_CROP);
            blur.setColorFilter(new PorterDuffColorFilter(0x73000000, PorterDuff.Mode.SRC_ATOP));
            root.addView(blur, matchParent());
            root.addView(photo, matchParent());
        }

        void set(Decoded d) {
            blur.setImageBitmap(d.blur);
            photo.setImageBitmap(d.photo);
        }

        void clear() {
            blur.setImageDrawable(null);
            photo.setImageDrawable(null);
        }
    }

    /** A photo ready to show: screen-sized bitmap, blurred background, and its date (or null). */
    private static final class Decoded {
        final Bitmap photo;
        final Bitmap blur;
        final String date;

        Decoded(Bitmap photo, Bitmap blur, String date) {
            this.photo = photo;
            this.blur = blur;
            this.date = date;
        }
    }

    private ImageView newImageView() {
        ImageView v = new ImageView(this);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setLayoutParams(matchParent());
        return v;
    }

    /** Bottom-left "NeroTV" badge: the dog drawing plus the name. */
    private View newBrandBadge() {
        LinearLayout badge = new LinearLayout(this);
        badge.setOrientation(LinearLayout.HORIZONTAL);
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setPadding(dp(10), dp(6), dp(18), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x66000000);
        bg.setCornerRadius(dp(40));
        badge.setBackground(bg);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.nero_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        badge.addView(logo, new LinearLayout.LayoutParams(dp(56), dp(56)));

        TextView name = new TextView(this);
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
        steps.setText("1.  Conecta tu celular al mismo Wi-Fi que la TV\n"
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
        close.setText("Presiona ATRÁS para cerrar");
        close.setTextColor(0xFFA87A50);
        close.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        close.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(12);
        text.addView(close, clp);

        dim.addView(card, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        return dim;
    }

    private void showQr() {
        server.start();
        refreshQr();
        if (shownUrl == null) {
            showStatus("La TV no está conectada a una red", 4000);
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
            front.clear();
            back.clear();
            dateLabel.setVisibility(View.GONE);
            showStatus("Todavía no hay fotos. Presiona ▲ para agregarlas desde tu celular", 0);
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
            Decoded d = decode(item, maxW, maxH);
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
                crossfadeTo(d);
                scheduleNext();
            });
        });
    }

    private void crossfadeTo(Decoded d) {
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

    // --------------------------------------------------------------- decoding

    private InputStream open(String item) throws IOException {
        return new FileInputStream(item);
    }

    /** Decodes a photo scaled down to roughly screen size, honouring EXIF rotation. */
    private Decoded decode(String item, int maxW, int maxH) {
        Bitmap photo = decodeBitmap(item, maxW, maxH);
        if (photo == null) return null;
        Bitmap blur;
        try {
            blur = blurred(photo);
        } catch (Exception | OutOfMemoryError e) {
            blur = null;
        }
        return new Decoded(photo, blur, photoDate(item));
    }

    private Bitmap decodeBitmap(String item, int maxW, int maxH) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = open(item)) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int rotation = readRotation(item);
            int w = bounds.outWidth, h = bounds.outHeight;
            if (rotation == 90 || rotation == 270) { int t = w; w = h; h = t; }

            int sample = 1;
            while (w / (sample * 2) >= maxW || h / (sample * 2) >= maxH) sample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp;
            try (InputStream in = open(item)) {
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bmp == null || rotation == 0) return bmp;

            Matrix m = new Matrix();
            m.postRotate(rotation);
            Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (rotated != bmp) bmp.recycle();
            return rotated;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /**
     * A soft, blurred version of the photo for the background: shrink it a lot, then box-blur
     * three times (≈ gaussian). The ImageView scales it back up smoothly.
     */
    private static Bitmap blurred(Bitmap src) {
        int w = 64;
        int h = Math.max(1, Math.round(64f * src.getHeight() / src.getWidth()));
        Bitmap small = Bitmap.createScaledBitmap(src, w, h, true);
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != src) small.recycle();
        int[] tmp = new int[w * h];
        for (int pass = 0; pass < 3; pass++) {
            boxBlur(px, tmp, w, h, 3, true);
            boxBlur(tmp, px, w, h, 3, false);
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    /** One box-blur pass along rows (horizontal) or columns, clamping at the edges. */
    private static void boxBlur(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int len = horizontal ? w : h, lines = horizontal ? h : w, div = 2 * r + 1;
        for (int line = 0; line < lines; line++) {
            int sr = 0, sg = 0, sb = 0;
            for (int k = -r; k <= r; k++) {
                int c = in[idx(Math.min(Math.max(k, 0), len - 1), line, w, horizontal)];
                sr += (c >> 16) & 0xFF; sg += (c >> 8) & 0xFF; sb += c & 0xFF;
            }
            for (int i = 0; i < len; i++) {
                out[idx(i, line, w, horizontal)] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int cOut = in[idx(Math.max(i - r, 0), line, w, horizontal)];
                int cIn = in[idx(Math.min(i + r + 1, len - 1), line, w, horizontal)];
                sr += ((cIn >> 16) & 0xFF) - ((cOut >> 16) & 0xFF);
                sg += ((cIn >> 8) & 0xFF) - ((cOut >> 8) & 0xFF);
                sb += (cIn & 0xFF) - (cOut & 0xFF);
            }
        }
    }

    private static int idx(int pos, int line, int w, boolean horizontal) {
        return horizontal ? line * w + pos : pos * w + line;
    }

    private static final Locale SPANISH = new Locale("es");

    /** "3 de agosto de 2026 · 12:23" from the photo's EXIF, or null if it has no date. */
    private String photoDate(String item) {
        try (InputStream in = open(item)) {
            ExifInterface exif = new ExifInterface(in);
            String raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (raw == null) raw = exif.getAttribute(ExifInterface.TAG_DATETIME);
            if (raw == null) return null;
            SimpleDateFormat parse = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT);
            Date when = parse.parse(raw.trim());
            if (when == null) return null;
            return new SimpleDateFormat("d 'de' MMMM 'de' yyyy  ·  HH:mm", SPANISH).format(when);
        } catch (Exception e) {
            return null;
        }
    }

    private int readRotation(String item) {
        try (InputStream in = open(item)) {
            int o = new ExifInterface(in).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            switch (o) {
                case ExifInterface.ORIENTATION_ROTATE_90: return 90;
                case ExifInterface.ORIENTATION_ROTATE_180: return 180;
                case ExifInterface.ORIENTATION_ROTATE_270: return 270;
                default: return 0;
            }
        } catch (Exception e) {
            return 0;
        }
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
                if (qrOpen) hideQr();
                else if (event.getRepeatCount() == 0) explosion.explode();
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
