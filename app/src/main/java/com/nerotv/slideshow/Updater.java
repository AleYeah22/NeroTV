package com.nerotv.slideshow;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Finds a newer NeroTV on the project's GitHub Releases and installs it from inside the app.
 *
 * The check reads the latest release, compares its tag (v1.3) with this build's version, and
 * picks the APK for this build: NeroTV-v1.3-tv.apk, -tablet.apk or -tablet-offline.apk.
 * The install streams the APK into a {@link PackageInstaller} session; Android then shows its
 * own "update this app?" prompt. Any failure while checking is silent (no internet, rate limit,
 * offline mode); failures while installing are reported through {@link Listener#onStatus}.
 */
final class Updater {

    private static final String TAG = "NeroTV.Updater";
    private static final String API = "https://api.github.com/repos/" + BuildConfig.UPDATE_REPO + "/releases/latest";
    /** Asset name ending for this build, e.g. "-tv.apk" or "-tablet-offline.apk". */
    static final String ASSET_SUFFIX = BuildConfig.ASSET_DEVICE + BuildConfig.ASSET_NETWORK + ".apk";

    /** A release newer than this build, with the APK that matches it. */
    static final class Release {
        final String version;
        final String apkUrl;
        final long size;

        Release(String version, String apkUrl, long size) {
            this.version = version;
            this.apkUrl = apkUrl;
            this.size = size;
        }
    }

    interface Listener {
        /** A message for the user (null hides it); {@code sticky} messages stay until replaced. */
        void onStatus(String text, boolean sticky);
    }

    /** Where install results from {@link UpdateReceiver} are shown. Set while the app is open. */
    static volatile Listener listener;
    private static volatile boolean installing;
    /**
     * When we sent the user to allow installs (saved, because Android kills the app when that
     * permission changes). The update continues on its own if they come back within this time.
     */
    private static final String PREFS = "updater";
    private static final String ASKED_AT = "askedPermissionAt";
    private static final long PERMISSION_GRACE_MS = 30 * 60 * 1000L;

    private static final Handler main = new Handler(Looper.getMainLooper());

    private Updater() {
    }

    /** Blocking; call off the main thread. Returns null if there's nothing newer (or on any error). */
    static Release check() {
        HttpURLConnection c = null;
        try {
            c = open(API);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            if (c.getResponseCode() != 200) {
                Log.i(TAG, "check: HTTP " + c.getResponseCode());
                return null;
            }
            JSONObject json = new JSONObject(readAll(c.getInputStream()));
            if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null;
            String version = json.optString("tag_name", "").replaceFirst("^[vV]", "");
            if (compareVersions(version, BuildConfig.VERSION_NAME) <= 0) return null;
            JSONArray assets = json.optJSONArray("assets");
            if (assets == null) return null;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.optString("name").endsWith(ASSET_SUFFIX)) {
                    return new Release(version, a.getString("browser_download_url"), a.optLong("size", -1));
                }
            }
            Log.i(TAG, "check: v" + version + " has no asset ending in " + ASSET_SUFFIX);
            return null;
        } catch (Exception e) {
            Log.i(TAG, "check failed: " + e);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 1.10 > 1.9 > 1.2.1 > 1.2; non-numeric parts count as 0. */
    static int compareVersions(String a, String b) {
        String[] x = a.split("[.\\-]"), y = b.split("[.\\-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? parseInt(x[i]) : 0;
            int q = i < y.length ? parseInt(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.replaceAll("\\D.*$", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Downloads {@code r} and hands it to Android's installer. Progress and errors go to
     * {@link #listener}. Must be called on the main thread.
     */
    static void install(Activity activity, Release r) {
        if (installing) return;
        Context app = activity.getApplicationContext();

        // Android 8+: the user must allow NeroTV to install apps, once.
        if (Build.VERSION.SDK_INT >= 26 && !app.getPackageManager().canRequestPackageInstalls()) {
            status("Activa NeroTV en la lista y vuelve a abrir NeroTV", true);
            try {
                // For a result, so the settings screen opens in NeroTV's task and BACK returns here.
                activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + app.getPackageName())), 0);
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putLong(ASKED_AT, System.currentTimeMillis()).apply();
            } catch (ActivityNotFoundException e) {
                // Some TVs have no such screen: it can be allowed with
                // adb shell appops set com.nerotv.slideshow REQUEST_INSTALL_PACKAGES allow
                status("Este equipo no permite que NeroTV instale actualizaciones", true);
            }
            return;
        }

        installing = true;
        status("Descargando actualización…", true);
        new Thread(() -> {
            try {
                download(app, r);
            } catch (Exception e) {
                Log.w(TAG, "install failed", e);
                installing = false;
                status("No se pudo descargar la actualización", false);
            }
        }, "NeroTV-Update").start();
    }

    /**
     * Call when the app is back in front with an update known: returns true if the user was just
     * sent to allow installs and did, so the update should start now.
     */
    static boolean permissionJustGranted(Context context) {
        android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long asked = prefs.getLong(ASKED_AT, 0);
        if (asked == 0) return false;
        prefs.edit().remove(ASKED_AT).apply();
        if (System.currentTimeMillis() - asked > PERMISSION_GRACE_MS) return false;
        boolean ok = Build.VERSION.SDK_INT < 26 || context.getPackageManager().canRequestPackageInstalls();
        if (!ok) status("Sin permiso para instalar: la actualización quedó pendiente", false);
        return ok;
    }

    private static void download(Context app, Release r) throws Exception {
        PackageInstaller pi = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(app.getPackageName());
        if (r.size > 0) params.setSize(r.size); // lets Android check free space against the real size
        if (Build.VERSION.SDK_INT >= 31) {
            // Once NeroTV installed itself, later updates can skip the prompt on Android 12+.
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int id = pi.createSession(params);
        PackageInstaller.Session session = pi.openSession(id);
        HttpURLConnection c = null;
        try {
            c = open(r.apkUrl);
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : r.size;
            try (InputStream in = c.getInputStream();
                 OutputStream out = session.openWrite("NeroTV.apk", 0, total > 0 ? total : -1)) {
                byte[] b = new byte[64 * 1024];
                long done = 0;
                int lastPct = -1, k;
                while ((k = in.read(b)) > 0) {
                    out.write(b, 0, k);
                    done += k;
                    if (total > 0) {
                        int pct = (int) (done * 100 / total);
                        if (pct != lastPct) {
                            lastPct = pct;
                            status("Descargando actualización… " + pct + "%", true);
                        }
                    }
                }
                session.fsync(out);
            }
            status("Instalando la actualización…", true);
            Intent done = new Intent(app, UpdateReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pending = PendingIntent.getBroadcast(app, id, done, flags);
            session.commit(pending.getIntentSender());
        } catch (Exception e) {
            session.abandon();
            throw e;
        } finally {
            session.close();
            if (c != null) c.disconnect();
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(30_000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "NeroTV/" + BuildConfig.VERSION_NAME);
        return c;
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int k;
            while ((k = s.read(b)) > 0) out.write(b, 0, k);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static void status(String text, boolean sticky) {
        main.post(() -> {
            Listener l = listener;
            if (l != null) l.onStatus(text, sticky);
        });
    }

    /** After an update, starts the slideshow again (the installer leaves the TV on its home screen). */
    public static final class RestartReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) return;
            try {
                context.startActivity(new Intent(context, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) {
                Log.i(TAG, "could not restart after update: " + e);
            }
        }
    }

    /** Receives the installer's result: shows Android's confirmation prompt, or reports a failure. */
    public static final class UpdateReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            int code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        context.startActivity(confirm);
                        status(null, false);
                        return;
                    } catch (Exception e) {
                        Log.w(TAG, "could not open the install prompt", e);
                    }
                }
                code = PackageInstaller.STATUS_FAILURE;
            }
            installing = false;
            if (code == PackageInstaller.STATUS_SUCCESS) return; // the app restarts as the new version
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Log.w(TAG, "install status " + code + ": " + msg);
            status(code == PackageInstaller.STATUS_FAILURE_ABORTED
                    ? "Actualización cancelada"
                    : code == PackageInstaller.STATUS_FAILURE_CONFLICT || code == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
                    ? "No se pudo actualizar: desinstala NeroTV e instala la versión nueva"
                    : "No se pudo actualizar", false);
        }
    }
}
