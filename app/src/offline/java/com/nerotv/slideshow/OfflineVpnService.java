package com.nerotv.slideshow;

import android.content.Intent;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.IOException;

/**
 * "Offline mode" for a dedicated tablet: a local VPN that captures all internet-bound traffic and drops it,
 * while local-network addresses stay outside the VPN so phones on the same Wi-Fi can still reach the upload page.
 *
 * Off unless enabled with adb (nothing in the app starts it, so TVs are unaffected):
 *   adb shell appops set com.nerotv.slideshow ACTIVATE_VPN allow
 *   adb shell settings put secure always_on_vpn_app com.nerotv.slideshow
 *   adb shell settings put secure always_on_vpn_lockdown 1
 *   adb reboot
 * Lockdown makes Android block every other app if this VPN is ever down, so traffic never leaks.
 * To turn it off: set always_on_vpn_app to "" and always_on_vpn_lockdown to 0, then reboot.
 */
public class OfflineVpnService extends VpnService {

    /** Ranges that stay on the real network: private LANs, link-local, loopback, multicast (mDNS), broadcast. */
    private static final long[][] LOCAL = {
            cidr(10, 0, 0, 0, 8),
            cidr(127, 0, 0, 0, 8),
            cidr(169, 254, 0, 0, 16),
            cidr(172, 16, 0, 0, 12),
            cidr(192, 168, 0, 0, 16),
            cidr(224, 0, 0, 0, 4),
            cidr(240, 0, 0, 0, 4),
    };

    private ParcelFileDescriptor tun;
    private Thread drain;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (tun == null) start();
        return START_STICKY;
    }

    private void start() {
        Builder b = new Builder()
                .setSession("NeroTV sin internet")
                .setBlocking(true)
                .addAddress("100.64.0.1", 32)
                .addAddress("fd00:6e65:726f::1", 128)
                // DNS goes into the VPN too, so name lookups don't reach the internet either.
                .addDnsServer("100.64.0.2")
                .addRoute("2000::", 3); // all global IPv6
        addPublicRoutes(b, 0L, 0);
        try {
            tun = b.establish();
        } catch (Exception e) {
            tun = null;
        }
        if (tun == null) { // not allowed to run as a VPN (see the class comment)
            stopSelf();
            return;
        }
        // Read and discard every packet: nothing that enters the VPN ever leaves the tablet.
        final ParcelFileDescriptor fd = tun;
        drain = new Thread(() -> {
            byte[] buf = new byte[32767];
            try (FileInputStream in = new FileInputStream(fd.getFileDescriptor())) {
                while (!Thread.currentThread().isInterrupted()) {
                    if (in.read(buf) < 0) break;
                }
            } catch (IOException ignored) {
            }
        }, "OfflineVpnDrain");
        drain.setDaemon(true);
        drain.start();
    }

    /** Adds routes covering every IPv4 address except the {@link #LOCAL} ranges, by splitting blocks in half. */
    private static void addPublicRoutes(Builder b, long base, int prefix) {
        long size = 1L << (32 - prefix);
        long end = base + size - 1;
        boolean overlaps = false;
        for (long[] r : LOCAL) {
            long rEnd = r[0] + r[1] - 1;
            if (base >= r[0] && end <= rEnd) return; // entirely local: leave it on the real network
            if (base <= rEnd && end >= r[0]) overlaps = true;
        }
        if (!overlaps) {
            b.addRoute(ip(base), prefix);
            return;
        }
        addPublicRoutes(b, base, prefix + 1);
        addPublicRoutes(b, base + size / 2, prefix + 1);
    }

    private static long[] cidr(int a, int b, int c, int d, int prefix) {
        return new long[]{((long) a << 24) | (b << 16) | (c << 8) | d, 1L << (32 - prefix)};
    }

    private static String ip(long v) {
        return ((v >> 24) & 255) + "." + ((v >> 16) & 255) + "." + ((v >> 8) & 255) + "." + (v & 255);
    }

    @Override
    public void onRevoke() {
        stop();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stop();
        super.onDestroy();
    }

    private void stop() {
        if (drain != null) drain.interrupt();
        drain = null;
        if (tun != null) {
            try {
                tun.close();
            } catch (IOException ignored) {
            }
            tun = null;
        }
    }
}
