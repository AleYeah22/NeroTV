package com.nerotv.slideshow;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import org.json.JSONArray;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Tiny local-network web server that lets a phone see, add and delete the TV's photos.
 * Every request must carry the secret key from the QR code (?k=...).
 */
public class PhotoServer {

    public interface Listener {
        /** Called on a background thread after a photo is added (file), or removed / reordered (null). */
        void onPhotosChanged(File added);

        /** Called on a background thread when the phone turns random order on or off. */
        void onShuffleChanged(boolean on);
    }

    private static final int MAX_UPLOAD_BYTES = 40 * 1024 * 1024;
    private static final int THUMB_SIZE = 360;
    static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9_.-]+\\.jpg");

    private final File dir;
    private final File thumbDir;
    private final String pageHtml;
    private final Listener listener;
    /** Key in the current QR code, and the one before it (still accepted, so open pages keep working). */
    private volatile String key;
    private volatile String previousKey;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private ServerSocket server;
    private volatile boolean running;

    public PhotoServer(File dir, String pageHtml, Listener listener) {
        this.dir = dir;
        this.pageHtml = pageHtml;
        this.listener = listener;
        this.key = newKey();
        this.previousKey = this.key;
        this.thumbDir = new File(dir.getParentFile(), "thumbs");
        dir.mkdirs();
        thumbDir.mkdirs();
    }

    private static String newKey() {
        byte[] b = new byte[6];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x));
        return sb.toString();
    }

    /**
     * Makes a new key for the QR code. Links from before the previous rotation stop working,
     * so only people who can currently see the TV can add photos.
     */
    public synchronized void rotateKey() {
        previousKey = key;
        key = newKey();
    }

    /** Starts listening; returns the URL to put in the QR code, or null if there is no network. */
    public synchronized String start() {
        if (running) return url();
        for (int port = 8080; port < 8100; port++) {
            try {
                server = new ServerSocket(port);
                break;
            } catch (IOException ignored) {
            }
        }
        if (server == null) return null;
        running = true;
        Thread t = new Thread(this::acceptLoop, "PhotoServer");
        t.setDaemon(true);
        t.start();
        return url();
    }

    public synchronized void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        server = null;
    }

    public void shutdown() {
        stop();
        pool.shutdownNow();
    }

    /** URL for the phone, e.g. http://192.168.68.68:8080/?k=abc123, or null if offline. */
    public synchronized String url() {
        String ip = localIp();
        if (ip == null || server == null) return null;
        return "http://" + ip + ":" + server.getLocalPort() + "/?k=" + key;
    }

    private static String localIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                pool.execute(() -> handle(s));
            } catch (Exception e) {
                if (!running) return;
            }
        }
    }

    // ---------------------------------------------------------------- HTTP

    private void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(30000);
            InputStream in = sock.getInputStream();
            OutputStream out = new BufferedOutputStream(sock.getOutputStream());

            String head = readHead(in);
            if (head == null) return;
            String[] lines = head.split("\r\n");
            String[] req = lines[0].split(" ");
            if (req.length < 2) return;
            String method = req[0];
            String target = req[1];
            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c > 0) headers.put(lines[i].substring(0, c).trim().toLowerCase(Locale.ROOT),
                        lines[i].substring(c + 1).trim());
            }

            String path = target;
            Map<String, String> query = new HashMap<>();
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                for (String kv : target.substring(q + 1).split("&")) {
                    int e = kv.indexOf('=');
                    if (e > 0) query.put(kv.substring(0, e),
                            URLDecoder.decode(kv.substring(e + 1), "UTF-8"));
                }
            }

            String k = query.get("k");
            if (k == null || !(k.equals(key) || k.equals(previousKey))) {
                send(out, 403, "text/plain", (BuildConfig.TABLET ? "Vuelve a escanear el código QR de la tablet." : "Vuelve a escanear el código QR de la TV.").getBytes(StandardCharsets.UTF_8));
                return;
            }

            if (method.equals("GET") && path.equals("/")) {
                send(out, 200, "text/html; charset=utf-8", pageHtml.getBytes(StandardCharsets.UTF_8));
            } else if (method.equals("GET") && path.equals("/api/photos")) {
                String json = "{\"photos\":" + listJson() + ",\"shuffle\":" + isShuffle(dir) + "}";
                send(out, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
            } else if (method.equals("GET") && path.startsWith("/thumb/")) {
                File f = safeFile(path.substring("/thumb/".length()));
                File t = f == null ? null : thumbnail(f);
                if (t == null) send(out, 404, "text/plain", new byte[0]);
                else sendFile(out, t);
            } else if (method.equals("GET") && path.startsWith("/photo/")) {
                File f = safeFile(path.substring("/photo/".length()));
                if (f == null) send(out, 404, "text/plain", new byte[0]);
                else sendFile(out, f);
            } else if (method.equals("POST") && path.equals("/api/upload")) {
                long len = parseLong(headers.get("content-length"));
                if (len <= 0 || len > MAX_UPLOAD_BYTES) {
                    send(out, 413, "text/plain", "La foto es demasiado grande".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                File f = receive(in, len);
                if (f != null) saveDate(f, headers.get("x-photo-date"));
                if (f == null) {
                    send(out, 400, "text/plain", "No se pudo subir la foto".getBytes(StandardCharsets.UTF_8));
                } else {
                    send(out, 200, "application/json",
                            ("{\"name\":\"" + f.getName() + "\"}").getBytes(StandardCharsets.UTF_8));
                    listener.onPhotosChanged(f);
                }
            } else if (method.equals("POST") && path.equals("/api/order")) {
                // Body: JSON array of photo names in the new order.
                long len = parseLong(headers.get("content-length"));
                if (len <= 0 || len > 1024 * 1024) {
                    send(out, 400, "text/plain", new byte[0]);
                    return;
                }
                byte[] body = new byte[(int) len];
                int got = 0;
                while (got < len) {
                    int n = in.read(body, got, (int) len - got);
                    if (n < 0) break;
                    got += n;
                }
                JSONArray arr = new JSONArray(new String(body, 0, got, StandardCharsets.UTF_8));
                List<String> names = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    String n = arr.optString(i);
                    if (safeFile(n) != null) names.add(n);
                }
                saveOrder(dir, names);
                send(out, 200, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
                listener.onPhotosChanged(null);
            } else if (method.equals("POST") && path.equals("/api/shuffle")) {
                boolean on = "1".equals(query.get("on"));
                setShuffle(dir, on);
                send(out, 200, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
                listener.onShuffleChanged(on);
            } else if (method.equals("POST") && path.equals("/api/delete")) {
                File f = safeFile(query.get("name"));
                if (f != null && f.delete()) {
                    new File(thumbDir, f.getName()).delete();
                    send(out, 200, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
                    listener.onPhotosChanged(null);
                } else {
                    send(out, 404, "text/plain", new byte[0]);
                }
            } else {
                send(out, 404, "text/plain", new byte[0]);
            }
        } catch (Exception ignored) {
        }
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0, b;
        while ((b = in.read()) != -1) {
            buf.write(b);
            if (buf.size() > 16384) return null;
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') state++;
            else state = (b == '\r') ? 1 : 0;
            if (state == 4) return buf.toString("ISO-8859-1");
        }
        return null;
    }

    private File receive(InputStream in, long len) throws IOException {
        File tmp = new File(dir, ".upload_" + Thread.currentThread().getId());
        try (OutputStream fo = new FileOutputStream(tmp)) {
            byte[] buf = new byte[64 * 1024];
            long left = len;
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) break;
                fo.write(buf, 0, n);
                left -= n;
            }
            if (left > 0) {
                tmp.delete();
                return null;
            }
        }
        File f;
        synchronized (this) {
            f = new File(dir, "phone_" + System.currentTimeMillis() + ".jpg");
            while (f.exists()) f = new File(dir, "phone_" + (System.currentTimeMillis() + 1) + ".jpg");
            if (!tmp.renameTo(f)) {
                tmp.delete();
                return null;
            }
        }
        return f;
    }

    /** Small cached JPEG for the phone's grid, with EXIF rotation applied. */
    private synchronized File thumbnail(File src) {
        File t = new File(thumbDir, src.getName());
        if (t.isFile() && t.lastModified() >= src.lastModified()) return t;
        Bitmap bmp = null;
        try {
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(src.getPath(), b);
            if (b.outWidth <= 0) return null;
            int sample = 1;
            while (Math.min(b.outWidth, b.outHeight) / (sample * 2) >= THUMB_SIZE) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            bmp = BitmapFactory.decodeFile(src.getPath(), o);
            if (bmp == null) return null;
            float scale = Math.min(1f, (float) THUMB_SIZE / Math.min(bmp.getWidth(), bmp.getHeight()));
            Matrix m = new Matrix();
            m.postScale(scale, scale);
            int rot = exifRotation(src);
            if (rot != 0) m.postRotate(rot);
            Bitmap scaled = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            try (OutputStream fo = new FileOutputStream(t)) {
                scaled.compress(Bitmap.CompressFormat.JPEG, 80, fo);
            }
            if (scaled != bmp) scaled.recycle();
            return t;
        } catch (Exception | OutOfMemoryError e) {
            t.delete();
            return null;
        } finally {
            if (bmp != null) bmp.recycle();
        }
    }

    private static final Pattern EXIF_DATE = Pattern.compile("\\d{4}:\\d{2}:\\d{2} \\d{2}:\\d{2}:\\d{2}");

    /** The phone re-encodes photos (dropping EXIF), so it sends the date taken in a header. */
    private static void saveDate(File f, String date) {
        if (date == null || !EXIF_DATE.matcher(date).matches()) return;
        try {
            ExifInterface exif = new ExifInterface(f.getPath());
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, date);
            exif.setAttribute(ExifInterface.TAG_DATETIME, date);
            exif.saveAttributes();
        } catch (Exception ignored) {
        }
    }

    static int exifRotation(File f) {
        try {
            int o = new ExifInterface(f.getPath()).getAttributeInt(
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

    private File safeFile(String name) {
        if (name == null || !SAFE_NAME.matcher(name).matches()) return null;
        File f = new File(dir, name);
        return f.isFile() ? f : null;
    }

    private String listJson() {
        File[] files = listPhotos(dir);
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < files.length; i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(files[i].getName()).append('"');
        }
        return sb.append(']').toString();
    }

    // ------------------------------------------------- order and shuffle (shared with the TV)

    private static final Object LIBRARY_LOCK = new Object();

    private static File orderFile(File dir) {
        return new File(dir.getParentFile(), "order.txt");
    }

    private static File shuffleFile(File dir) {
        return new File(dir.getParentFile(), "shuffle_on");
    }

    /**
     * Photos in slideshow order: the order saved from the phone, then any photos not in it
     * (new uploads) by name, which puts them at the end in the order they arrived.
     */
    public static File[] listPhotos(File dir) {
        File[] files = dir.listFiles((d, n) -> SAFE_NAME.matcher(n).matches());
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        Map<String, File> byName = new LinkedHashMap<>();
        for (File f : files) byName.put(f.getName(), f);

        List<File> ordered = new ArrayList<>();
        synchronized (LIBRARY_LOCK) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(orderFile(dir)), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    File f = byName.remove(line.trim());
                    if (f != null) ordered.add(f);
                }
            } catch (IOException ignored) {
                // No saved order yet.
            }
        }
        ordered.addAll(byName.values());
        return ordered.toArray(new File[0]);
    }

    public static void saveOrder(File dir, List<String> names) {
        synchronized (LIBRARY_LOCK) {
            File tmp = new File(dir.getParentFile(), "order.txt.tmp");
            try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                for (String n : names) w.write(n + "\n");
            } catch (IOException e) {
                tmp.delete();
                return;
            }
            tmp.renameTo(orderFile(dir));
        }
    }

    public static boolean isShuffle(File dir) {
        return shuffleFile(dir).exists();
    }

    public static void setShuffle(File dir, boolean on) {
        File f = shuffleFile(dir);
        try {
            if (on) f.createNewFile();
            else f.delete();
        } catch (IOException ignored) {
        }
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return -1;
        }
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + code + " " + (code == 200 ? "OK" : "Error") + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static void sendFile(OutputStream out, File f) throws IOException {
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: image/jpeg\r\n"
                + "Content-Length: " + f.length() + "\r\n"
                + "Cache-Control: max-age=86400\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        try (InputStream fi = new FileInputStream(f)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = fi.read(buf)) > 0) out.write(buf, 0, n);
        }
        out.flush();
    }
}
