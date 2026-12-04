package com.nerotv.slideshow;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Loads a photo for the slideshow: screen-sized bitmap, blurred background, and its date. */
final class PhotoDecoder {

    private PhotoDecoder() {
    }

    /** A photo ready to show: screen-sized bitmap, blurred background, and its date (or null). */
    static final class Decoded {
        final Bitmap photo;
        final Bitmap blur;
        final String date;

        Decoded(Bitmap photo, Bitmap blur, String date) {
            this.photo = photo;
            this.blur = blur;
            this.date = date;
        }
    }

    private static InputStream open(String item) throws IOException {
        return new FileInputStream(item);
    }

    /** Decodes a photo scaled down to roughly screen size, honouring EXIF rotation. Null if unreadable. */
    static Decoded decode(String item, int maxW, int maxH) {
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

    private static Bitmap decodeBitmap(String item, int maxW, int maxH) {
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
    private static String photoDate(String item) {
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

    private static int readRotation(String item) {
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
}
