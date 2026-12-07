package it.belloworld.mercurygram;

import android.text.TextUtils;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Flood-wait tracker: records the last 16 FLOOD_WAIT errors with method name and shows a live
 * countdown toast instead of failing silently.
 */
public final class HnkFloodLog {

    public static final class Entry {
        public final long atMs;
        public final String method;
        public final int seconds;
        public final String raw;

        Entry(long atMs, String method, int seconds, String raw) {
            this.atMs = atMs;
            this.method = method;
            this.seconds = seconds;
            this.raw = raw;
        }
    }

    private static final int CAP = 16;
    private static final Entry[] ring = new Entry[CAP];
    private static int head;
    private static int total;
    private static long lastToastMs;

    private HnkFloodLog() {
    }

    public static synchronized void record(String method, String errorText) {
        if (errorText == null || !errorText.startsWith("FLOOD_WAIT_")) {
            return;
        }
        int sec = 0;
        try {
            sec = Integer.parseInt(errorText.substring("FLOOD_WAIT_".length()).trim());
        } catch (NumberFormatException ignore) {
        }
        if (sec <= 0) return;
        String cleanMethod = TextUtils.isEmpty(method) ? "rpc" : method.replace("TL_", "").replace('_', '.');
        ring[head] = new Entry(System.currentTimeMillis(), cleanMethod, sec, errorText);
        head = (head + 1) % CAP;
        total++;
        HanakoTelemetry.count(HanakoTelemetry.FLOOD_WAIT_HIT);
        showCountdown(cleanMethod, sec);
    }

    private static void showCountdown(String method, int seconds) {
        long now = System.currentTimeMillis();
        if (now - lastToastMs < 4000) return;
        lastToastMs = now;
        AndroidUtilities.runOnUIThread(() -> {
            try {
                String msg = LocaleController.formatString(R.string.HnkFloodWaitToast, method, formatDuration(seconds));
                Toast.makeText(ApplicationLoader.applicationContext, msg, Toast.LENGTH_LONG).show();
            } catch (Throwable ignore) {
            }
        });
    }

    public static String formatDuration(int sec) {
        if (sec < 60) return sec + "s";
        if (sec < 3600) return (sec / 60) + "m " + (sec % 60) + "s";
        return (sec / 3600) + "h " + ((sec % 3600) / 60) + "m";
    }

    public static synchronized int count() {
        return Math.min(total, CAP);
    }

    public static synchronized List<Entry> snapshot() {
        int n = Math.min(total, CAP);
        ArrayList<Entry> out = new ArrayList<>(n);
        for (int i = 1; i <= n; i++) {
            int idx = (head - i + CAP) % CAP;
            if (ring[idx] != null) out.add(ring[idx]);
        }
        return out;
    }

    public static String formatReport() {
        List<Entry> list = snapshot();
        if (list.isEmpty()) return "No FLOOD_WAIT hits recorded this session.";
        SimpleDateFormat df = new SimpleDateFormat("HH:mm:ss", Locale.US);
        StringBuilder sb = new StringBuilder();
        for (Entry e : list) {
            sb.append(df.format(new Date(e.atMs))).append(" · ").append(e.method)
                    .append(" · ").append(formatDuration(e.seconds)).append('\n');
        }
        return sb.toString().trim();
    }
}
