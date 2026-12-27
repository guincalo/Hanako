package it.belloworld.mercurygram;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.DispatchQueue;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.utils.proxy.ProxySettings;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;

public final class HanakoTelemetry {

    private static final String TAG = "HanakoTelemetry";
    private static final String PREFS = "hanako_telemetry";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_ENDPOINT = "endpoint";
    private static final String KEY_SECRET = "upload_key";
    private static final String KEY_INSTALL_ID = "install_id";
    private static final String KEY_LAST_UPLOAD_DAY = "last_upload_day";
    private static final String KEY_LAST_SNAPSHOT = "last_snapshot_ms";
    private static final long SNAPSHOT_EVERY_MS = 24L * 60 * 60 * 1000;
    private static final Pattern SAFE_ENUM = Pattern.compile("[A-Za-z0-9._:/-]{1,80}");
    private static final String DIR = "hanako_telemetry";
    private static final String PENDING = "pending.json";
    private static final String CRASH = "crash.json";
    private static final String FEEDBACK_RECEIPT = "X-Hanako-Feedback-Accepted";

    public static final int SCHEMA = 1;
    private static final int MAX_ERRORS = 50;
    private static final int MAX_FEEDBACK = 30;
    public static final int MAX_FEEDBACK_NOTE_LENGTH = 1500;
    private static final int MAX_FRAMES = 25;
    private static final int MAX_DAYS = 30;
    private static final int MAX_BODY = 256 * 1024;
    private static final int MAX_SAVED_BODY = 1024 * 1024;
    private static final long SAVE_DELAY_MS = 5000;
    private static final long AUTO_UPLOAD_INTERVAL_MS = 15 * 60 * 1000;

    // ---- feature names ----
    public static final String GHOST_TOGGLE = "ghost_toggle";
    public static final String GHOST_OPTION = "ghost_option";
    public static final String GHOST_EXCEPTION = "ghost_exception";
    public static final String BACKUP_CREATE = "backup_create";
    public static final String BACKUP_RESTORE = "backup_restore";
    public static final String CHAT_EXPORT = "chat_export";
    public static final String SETTINGS_SEARCH = "settings_search_open";
    public static final String SCHEDULED_SEND = "scheduled_send";
    public static final String MESSAGE_SHOT = "message_shot";
    public static final String DELETED_MEDIA_EXPORT = "deleted_media_export";
    public static final String MESSAGE_FILTER_ADD = "message_filter_add";
    public static final String USER_HIDE = "message_filter_user_hide";
    public static final String HUB_OPEN = "hub_open";
    public static final String DELETED_MEDIA_OPEN = "deleted_media_open";
    public static final String DELETED_MEDIA_VIEW = "deleted_media_view";
    public static final String EDIT_HISTORY_OPEN = "edit_history_open";
    public static final String VANISHED_CHATS_OPEN = "vanished_chats_open";
    public static final String GHOST_READ_RECEIPT_SENT = "ghost_read_receipt_sent";
    public static final String SEND_PROMPT_SHOWN = "send_prompt_shown";
    public static final String CHAT_MENU_GHOST_EXCEPTIONS = "chat_menu_ghost_exceptions";
    public static final String CHAT_MENU_SEND_READ = "chat_menu_send_read";
    public static final String CHAT_MENU_DELETED = "chat_menu_deleted";
    public static final String CHAT_MENU_DELETED_MEDIA = "chat_menu_deleted_media";
    public static final String CHAT_MENU_EXPORT = "chat_menu_export";
    public static final String MSG_MENU_FILTERS = "msg_menu_filters";
    // hanako 2.05 additions
    public static final String OFFLINE_CHAT_OPEN = "offline_chat_open";
    public static final String FLOOD_WAIT_HIT = "flood_wait_hit";
    public static final String CROSS_ACCOUNT_FWD = "cross_account_fwd";
    public static final String LOCAL_PIN = "local_pin";
    public static final String LOCAL_FOLDER = "local_folder";
    public static final String SEARCH_OPERATOR = "search_operator";
    public static final String COPY_CACHED_PATH = "copy_cached_path";
    public static final String EDIT_WHILE_SENDING = "edit_while_sending";
    public static final String FEEDBACK_ADDED = "feedback_added";

    private static final Object lock = new Object();
    private static JSONObject pending;
    private static long diagnosticsVersion;
    private static long feedbackVersion;
    private static long nextAutomaticUploadAt;
    private static boolean automaticUploadQueued;
    private static boolean saveQueued;
    public static volatile String lastResult = "";

    private static final class Transport {
        static final DispatchQueue queue = new DispatchQueue("hanako-diagnostics");
    }

    private HanakoTelemetry() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled() {
        try {
            return prefs().getBoolean(KEY_ENABLED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean setEnabled(boolean value) {
        synchronized (lock) {
            if (value && !isEnabled() && !clearPending()) return false;
            prefs().edit().putBoolean(KEY_ENABLED, value).apply();
            return value || clearPending();
        }
    }

    public static String getEndpoint() {
        SharedPreferences p = prefs();
        if (p.contains(KEY_ENDPOINT)) return p.getString(KEY_ENDPOINT, "");
        String d = BuildConfig.HANAKO_TELEMETRY_ENDPOINT;
        return d != null && d.startsWith("https://") && d.length() <= 300 ? d : "";
    }

    public static boolean setEndpoint(String url) {
        String u = url == null ? "" : url.trim();
        if (!u.isEmpty() && (!u.startsWith("https://") || u.length() > 300)) return false;
        synchronized (lock) {
            if (!u.equals(getEndpoint())) {
                // A credential entered for one receiver must never follow a URL change.
                prefs().edit().putString(KEY_ENDPOINT, u).putString(KEY_SECRET, "").apply();
            }
            return true;
        }
    }

    public static boolean hasUploadKey() {
        return !TextUtils.isEmpty(uploadKey());
    }

    private static String uploadKey() {
        SharedPreferences p = prefs();
        if (p.contains(KEY_SECRET)) return p.getString(KEY_SECRET, "");
        String d = BuildConfig.HANAKO_TELEMETRY_KEY;
        return d == null ? "" : d;
    }

    public static void setUploadKey(String key) {
        synchronized (lock) {
            prefs().edit().putString(KEY_SECRET, key == null ? "" : key.trim()).apply();
        }
    }

    public static String installId() {
        SharedPreferences p = prefs();
        String id = p.getString(KEY_INSTALL_ID, "");
        if (id.length() != 32) {
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
            id = sb.toString();
            p.edit().putString(KEY_INSTALL_ID, id).apply();
        }
        return id;
    }

    public static void resetInstallId() {
        prefs().edit().remove(KEY_INSTALL_ID).apply();
    }

    public static void count(String feature) {
        if (feature == null) return;
        synchronized (lock) {
            if (!isEnabled()) return;
            try {
                JSONObject root = load();
                JSONObject days = root.getJSONObject("days");
                String day = today();
                JSONObject counts = days.optJSONObject(day);
                if (counts == null) {
                    counts = new JSONObject();
                    days.put(day, counts);
                    limitDays(root);
                }
                counts.put(feature, counts.optInt(feature, 0) + 1);
            } catch (Throwable t) {
                Log.w(TAG, "count failed");
                return;
            }
        }
        scheduleSave();
        maybeUpload();
    }

    public static void countPage(String pageName) {
        if (!TextUtils.isEmpty(pageName) && isSafeEnum(pageName)) {
            count("page_" + pageName);
        } else {
            count(HUB_OPEN);
        }
    }

    public enum FeedbackStatus { STORED, QUEUED, UNCONFIRMED, NOT_SAVED, QUEUE_FULL, CLEARED, NOTHING_PENDING }

    public interface FeedbackResult {
        void onResult(FeedbackStatus status);
    }

    public static String feedbackDraft(CharSequence note) {
        return note == null ? "" : note.toString().trim();
    }

    /** A note is saved before attempting delivery, independently of diagnostics consent. */
    public static void addFeedback(String screen, String note, FeedbackResult result) {
        String cleanNote = feedbackDraft(note);
        if (cleanNote.isEmpty() || cleanNote.length() > MAX_FEEDBACK_NOTE_LENGTH) {
            deliverFeedbackResult(result, FeedbackStatus.NOT_SAVED);
            return;
        }
        String cleanScreen = !TextUtils.isEmpty(screen) && isSafeEnum(screen) ? screen : "telemetry";
        long version;
        synchronized (lock) {
            version = feedbackVersion;
        }
        // Persist on the disk queue, without waiting behind a slow network request.
        Utilities.globalQueue.postRunnable(() -> {
            JSONObject entry;
            synchronized (lock) {
                if (version != feedbackVersion) {
                    deliverFeedbackResult(result, FeedbackStatus.CLEARED);
                    return;
                }
                try {
                    JSONArray notes = load().getJSONArray("feedback");
                    if (notes.length() >= MAX_FEEDBACK) {
                        deliverFeedbackResult(result, FeedbackStatus.QUEUE_FULL);
                        return;
                    }
                    entry = new JSONObject().put("date", today()).put("screen", cleanScreen).put("note", cleanNote);
                    notes.put(entry);
                    if (!save()) {
                        notes.remove(notes.length() - 1);
                        deliverFeedbackResult(result, FeedbackStatus.NOT_SAVED);
                        return;
                    }
                } catch (Exception e) {
                    deliverFeedbackResult(result, FeedbackStatus.NOT_SAVED);
                    return;
                }
            }
            sendFeedback(entry, version, result);
        });
    }

    public static void retryFeedback(FeedbackResult result) {
        long version;
        synchronized (lock) {
            version = feedbackVersion;
        }
        sendFeedback(null, version, result);
    }

    private static void sendFeedback(JSONObject note, long version, FeedbackResult result) {
        Transport.queue.postRunnable(() -> deliverFeedbackResult(result, upload(Upload.FEEDBACK, true, note, version)));
    }

    private static void deliverFeedbackResult(FeedbackResult callback, FeedbackStatus status) {
        if (callback != null) AndroidUtilities.runOnUIThread(() -> callback.onResult(status));
    }

    public static int pendingFeedbackCount() {
        synchronized (lock) {
            try {
                return load().getJSONArray("feedback").length();
            } catch (Exception e) {
                return 0;
            }
        }
    }

    public static boolean discardFeedback() {
        synchronized (lock) {
            try {
                JSONObject queue = load();
                JSONArray original = queue.getJSONArray("feedback");
                queue.put("feedback", new JSONArray());
                if (save()) {
                    feedbackVersion++;
                    return true;
                }
                queue.put("feedback", original);
            } catch (Exception e) {
                Log.w(TAG, "could not discard feedback");
            }
            return false;
        }
    }

    static boolean isSafeEnum(String s) {
        return s != null && SAFE_ENUM.matcher(s).matches();
    }

    public static void maybeSnapshot() {
        maybeSnapshot(false);
    }

    public static void maybeSnapshot(boolean force) {
        long version;
        synchronized (lock) {
            if (!isEnabled()) return;
            long now = System.currentTimeMillis();
            long last = prefs().getLong(KEY_LAST_SNAPSHOT, 0);
            if (!force && last > 0 && last <= now && now - last < SNAPSHOT_EVERY_MS) return;
            prefs().edit().putLong(KEY_LAST_SNAPSHOT, now).apply();
            version = diagnosticsVersion;
        }
        Utilities.globalQueue.postRunnable(() -> {
            collectSnapshot(version);
            scheduleSave();
            maybeUpload();
        });
    }

    private static void collectSnapshot(long version) {
        try {
            synchronized (lock) {
                if (!diagnosticsCurrent(version)) return;
            }
            JSONObject state = HanakoFeatureSnapshot.collect();
            synchronized (lock) {
                if (!diagnosticsCurrent(version)) return;
                JSONObject root = load();
                String day = today();
                JSONObject days = root.getJSONObject("days");
                if (!days.has(day)) days.put(day, new JSONObject());
                JSONObject states = root.optJSONObject("state");
                if (states == null) {
                    states = new JSONObject();
                    root.put("state", states);
                }
                states.put(day, state);
                limitDays(root);
            }
        } catch (Exception e) {
            Log.w(TAG, "snapshot failed");
        }
    }

    private static boolean diagnosticsCurrent(long version) {
        return version == diagnosticsVersion && isEnabled();
    }

    public static void searchOpen(BaseFragment from, BaseFragment page) {
        count(SETTINGS_SEARCH);
        from.presentFragment(page);
    }

    private static boolean isNoise(Throwable t) {
        String m = t.getMessage();
        return t instanceof org.telegram.tgnet.TLParseException && m != null && m.contains("magic cd78e586 ");
    }

    public static void caught(Throwable t) {
        if (t == null || !isEnabled() || isNoise(t)) return;
        try {
            JSONObject e = describe(t, "caught");
            synchronized (lock) {
                if (!isEnabled()) return;
                addError(load(), e);
            }
            scheduleSave();
        } catch (Throwable ignore) {
        }
    }

    public static void init() {
        try {
            final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, t) -> {
                try {
                    synchronized (lock) {
                        if (isEnabled()) {
                            writeFile(CRASH, describe(t, "crash").toString());
                        }
                    }
                } catch (Throwable ignore) {
                }
                if (previous != null) previous.uncaughtException(thread, t);
            });
            if (isEnabled()) {
                Utilities.globalQueue.postRunnable(() -> {
                    boolean crashed = takeCrash();
                    if (crashed) save();
                    maybeUpload(crashed);
                    maybeSnapshot(false);
                }, 30_000);
            }
        } catch (Throwable t) {
            Log.w(TAG, "init failed");
        }
    }

    private static boolean takeCrash() {
        synchronized (lock) {
            File f = file(CRASH);
            if (!isEnabled() || !f.isFile()) return false;
            try {
                addError(load(), HanakoTelemetryBatch.errorWithoutProse(new JSONObject(readFile(f))));
                return true;
            } catch (Throwable t) {
                return false;
            } finally {
                f.delete();
            }
        }
    }

    private static void addError(JSONObject root, JSONObject e) throws Exception {
        JSONArray errors = root.getJSONArray("errors");
        String key = e.optString("kind") + "|" + e.optString("class") + "|" + e.optString("date")
                + "|" + e.optJSONArray("stack");
        for (int i = 0; i < errors.length(); i++) {
            JSONObject o = errors.getJSONObject(i);
            String k = o.optString("kind") + "|" + o.optString("class") + "|" + o.optString("date")
                    + "|" + o.optJSONArray("stack");
            if (k.equals(key)) {
                o.put("count", o.optInt("count", 1) + 1);
                return;
            }
        }
        if (errors.length() >= MAX_ERRORS) return;
        e.put("count", 1);
        errors.put(e);
    }

    private static JSONObject describe(Throwable t, String kind) throws Exception {
        JSONObject e = new JSONObject();
        e.put("date", today());
        e.put("kind", kind);
        e.put("class", t.getClass().getName());
        e.put("message", "");
        JSONArray stack = new JSONArray();
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth < 4 && stack.length() < MAX_FRAMES) {
            if (depth > 0) stack.put("Caused by: " + cur.getClass().getName());
            for (StackTraceElement el : cur.getStackTrace()) {
                if (stack.length() >= MAX_FRAMES) break;
                stack.put(el.getClassName() + "." + el.getMethodName() + "(?:" + el.getLineNumber() + ")");
            }
            cur = cur.getCause() != cur ? cur.getCause() : null;
            depth++;
        }
        e.put("stack", stack);
        e.put("app_version", appVersion());
        e.put("android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        e.put("device", Build.MANUFACTURER + " " + Build.MODEL);
        return e;
    }

    private static File file(String name) {
        return new File(new File(ApplicationLoader.applicationContext.getFilesDir(), DIR), name);
    }

    private static String readFile(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            long size = f.length();
            if (size > MAX_SAVED_BODY) throw new IOException("Diagnostics file too large");
            byte[] buf = new byte[(int) size];
            int n = 0;
            int r;
            while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
            return new String(buf, 0, n, StandardCharsets.UTF_8);
        }
    }

    private static void writeFile(String name, String data) throws Exception {
        byte[] content = data.getBytes(StandardCharsets.UTF_8);
        if (content.length > MAX_SAVED_BODY) throw new IOException("Diagnostics file too large");
        File f = file(name);
        File parent = f.getParentFile();
        if (!parent.mkdirs() && !parent.isDirectory()) throw new IOException("Could not create diagnostics directory");
        File tmp = new File(parent, name + ".tmp");
        try {
            try (OutputStream out = new FileOutputStream(tmp)) {
                out.write(content);
            }
            if (!tmp.renameTo(f)) throw new IOException("Could not save diagnostics");
        } finally {
            tmp.delete();
        }
    }

    private static JSONObject load() throws Exception {
        if (pending != null) return pending;
        JSONObject p = null;
        File f = file(PENDING);
        if (f.isFile()) {
            try {
                p = new JSONObject(readFile(f));
            } catch (Throwable t) {
                p = null;
            }
        }
        if (p == null) p = new JSONObject();
        if (p.optJSONObject("days") == null) p.put("days", new JSONObject());
        if (p.optJSONArray("errors") == null) p.put("errors", new JSONArray());
        if (p.optJSONArray("feedback") == null) p.put("feedback", new JSONArray());
        // Migrate old records before they can be saved again or sent to a receiver.
        JSONArray oldErrors = p.getJSONArray("errors");
        JSONArray cleanErrors = new JSONArray();
        for (int i = 0; i < oldErrors.length(); ++i) {
            JSONObject old = oldErrors.optJSONObject(i);
            if (old != null) cleanErrors.put(HanakoTelemetryBatch.errorWithoutProse(old));
        }
        p.put("errors", cleanErrors);
        pending = p;
        return p;
    }

    private static void scheduleSave() {
        synchronized (lock) {
            if (saveQueued) return;
            saveQueued = true;
        }
        Utilities.globalQueue.postRunnable(() -> {
            synchronized (lock) {
                saveQueued = false;
                save();
            }
        }, SAVE_DELAY_MS);
    }

    private static boolean save() {
        synchronized (lock) {
            if (pending == null) return true;
            try {
                writeFile(PENDING, pending.toString());
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "save failed");
                return false;
            }
        }
    }

    private static void limitDays(JSONObject queue) throws Exception {
        JSONObject days = queue.getJSONObject("days");
        JSONObject states = queue.optJSONObject("state");
        while (days.length() > MAX_DAYS) {
            Iterator<String> dates = days.keys();
            String oldest = dates.next();
            while (dates.hasNext()) {
                String date = dates.next();
                if (date.compareTo(oldest) < 0) oldest = date;
            }
            days.remove(oldest);
            if (states != null) states.remove(oldest);
        }
    }

    public static boolean clearPending() {
        synchronized (lock) {
            diagnosticsVersion++;
            nextAutomaticUploadAt = 0;
            prefs().edit().remove(KEY_LAST_SNAPSHOT).remove(KEY_LAST_UPLOAD_DAY).apply();
            lastResult = "";
            File crash = file(CRASH);
            File crashTemp = file(CRASH + ".tmp");
            boolean crashCleared = !crash.exists() || crash.delete();
            boolean tempCleared = (!crashTemp.exists() || crashTemp.delete());
            File pendingTemp = file(PENDING + ".tmp");
            tempCleared &= !pendingTemp.exists() || pendingTemp.delete();
            try {
                JSONObject queue = load();
                queue.put("days", new JSONObject()).put("errors", new JSONArray());
                queue.remove("state");
                return (!file(PENDING).exists() || save()) && crashCleared && tempCleared;
            } catch (Exception e) {
                return false;
            }
        }
    }

    public static final class UsageSummary {
        public final long events, errors;
        public final int days;

        private UsageSummary(long events, long errors, int days) {
            this.events = events;
            this.errors = errors;
            this.days = days;
        }
    }

    public static UsageSummary pendingUsageSummary() {
        synchronized (lock) {
            if (!isEnabled()) return new UsageSummary(0, 0, 0);
            try {
                JSONObject queue = load();
                JSONObject days = queue.getJSONObject("days");
                long events = 0;
                long errors = 0;
                for (Iterator<String> d = days.keys(); d.hasNext();) {
                    JSONObject counts = days.getJSONObject(d.next());
                    for (Iterator<String> c = counts.keys(); c.hasNext();) {
                        events += counts.optInt(c.next(), 0);
                    }
                }
                JSONArray errorRecords = queue.getJSONArray("errors");
                for (int i = 0; i < errorRecords.length(); ++i) errors += errorRecords.getJSONObject(i).optInt("count", 1);
                File crash = file(CRASH);
                if (crash.isFile()) errors++;
                return new UsageSummary(events, errors, days.length());
            } catch (Exception e) {
                return new UsageSummary(0, 0, 0);
            }
        }
    }

    private static void maybeUpload() {
        maybeUpload(false);
    }

    private static void maybeUpload(boolean includeToday) {
        long version;
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            if (automaticUploadQueued || now < nextAutomaticUploadAt) return;
            nextAutomaticUploadAt = now + AUTO_UPLOAD_INTERVAL_MS;
            if (!isEnabled() || TextUtils.isEmpty(getEndpoint())
                    || (!includeToday && today().equals(prefs().getString(KEY_LAST_UPLOAD_DAY, "")))) return;
            automaticUploadQueued = true;
            version = diagnosticsVersion;
        }
        Transport.queue.postRunnable(() -> {
            try {
                upload(Upload.DIAGNOSTICS, includeToday, null, version);
            } finally {
                synchronized (lock) {
                    automaticUploadQueued = false;
                    if (version == diagnosticsVersion) {
                        nextAutomaticUploadAt = SystemClock.elapsedRealtime() + AUTO_UPLOAD_INTERVAL_MS;
                    }
                }
            }
        });
    }

    private enum Upload { DIAGNOSTICS, FEEDBACK }

    private static boolean uploadCurrent(Upload kind, long version) {
        return kind == Upload.DIAGNOSTICS ? diagnosticsCurrent(version) : version == feedbackVersion;
    }

    private static void diagnosticResult(Upload kind, long version, String result) {
        synchronized (lock) {
            if (kind == Upload.DIAGNOSTICS && diagnosticsCurrent(version)) lastResult = result;
        }
    }

    private static FeedbackStatus upload(Upload kind, boolean includeToday, JSONObject note, long version) {
        HttpURLConnection c = null;
        boolean attempted = false;
        String today = today();
        try {
            HanakoTelemetryBatch batch;
            boolean diagnostics = kind == Upload.DIAGNOSTICS;
            synchronized (lock) {
                if (!uploadCurrent(kind, version)) return FeedbackStatus.CLEARED;
                if (diagnostics && !includeToday && today.equals(prefs().getString(KEY_LAST_UPLOAD_DAY, ""))) {
                    return FeedbackStatus.NOTHING_PENDING;
                }
                batch = new HanakoTelemetryBatch(load(), diagnostics, includeToday, !diagnostics, note, today, MAX_DAYS);
            }
            JSONObject payload = batch.data;
            int sentNotes = payload.getJSONArray("feedback").length();
            if (payload.getJSONArray("days").length() == 0 && payload.getJSONArray("errors").length() == 0 && sentNotes == 0) {
                diagnosticResult(kind, version, "nothing pending");
                return note == null ? FeedbackStatus.NOTHING_PENDING : FeedbackStatus.CLEARED;
            }
            String endpoint, key;
            synchronized (lock) {
                endpoint = getEndpoint();
                key = uploadKey();
            }
            if (!endpoint.startsWith("https://")) {
                diagnosticResult(kind, version, "no endpoint");
                return FeedbackStatus.QUEUED;
            }
            Proxy proxy = proxyForUpload();
            if (proxy == null) {
                diagnosticResult(kind, version, "proxy");
                return FeedbackStatus.QUEUED;
            }
            payload.put("schema", SCHEMA)
                    .put("app_version", appVersion())
                    .put("android", diagnostics ? Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")" : "")
                    .put("device", diagnostics ? Build.MANUFACTURER + " " + Build.MODEL : "")
                    .put("sent_day", today);
            synchronized (lock) {
                if (!uploadCurrent(kind, version)) return FeedbackStatus.CLEARED;
                payload.put("install_id", diagnostics ? installId() : "");
            }
            byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
            while (body.length > MAX_BODY && batch.reduceErrors()) {
                body = payload.toString().getBytes(StandardCharsets.UTF_8);
            }
            if (body.length > MAX_BODY) {
                diagnosticResult(kind, version, "payload too large");
                return FeedbackStatus.QUEUED;
            }
            c = (HttpURLConnection) new URL(endpoint).openConnection(proxy);
            c.setConnectTimeout(15_000);
            c.setReadTimeout(15_000);
            c.setInstanceFollowRedirects(false);
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", "Hanako");
            if (!key.isEmpty()) c.setRequestProperty("X-Hanako-Key", key);
            c.setFixedLengthStreamingMode(body.length);
            synchronized (lock) {
                if (!uploadCurrent(kind, version)) return FeedbackStatus.CLEARED;
            }
            try (OutputStream out = c.getOutputStream()) {
                attempted = true;
                out.write(body);
            }
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                diagnosticResult(kind, version, "http " + code);
                return failedUpload(kind, version, code >= 500);
            }
            boolean receipt = sentNotes > 0 && Integer.toString(sentNotes).equals(c.getHeaderField(FEEDBACK_RECEIPT));
            synchronized (lock) {
                if (!uploadCurrent(kind, version)) return FeedbackStatus.CLEARED;
                batch.acknowledge(pending, receipt);
                if (diagnostics || receipt) {
                    if (!save()) scheduleSave();
                    if (diagnostics) prefs().edit().putString(KEY_LAST_UPLOAD_DAY, today).apply();
                }
            }
            diagnosticResult(kind, version, "ok");
            return diagnostics || receipt ? FeedbackStatus.STORED : FeedbackStatus.UNCONFIRMED;
        } catch (Exception e) {
            diagnosticResult(kind, version, e.getClass().getSimpleName());
            Log.w(TAG, "upload failed: " + e.getClass().getSimpleName());
            return failedUpload(kind, version, attempted);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static FeedbackStatus failedUpload(Upload kind, long version, boolean attempted) {
        synchronized (lock) {
            if (!uploadCurrent(kind, version)) return FeedbackStatus.CLEARED;
            return attempted ? FeedbackStatus.UNCONFIRMED : FeedbackStatus.QUEUED;
        }
    }

    public static void uploadNow(Runnable done) {
        long version;
        synchronized (lock) {
            version = diagnosticsVersion;
        }
        Transport.queue.postRunnable(() -> {
            collectSnapshot(version);
            synchronized (lock) {
                if (diagnosticsCurrent(version) && takeCrash()) save();
            }
            upload(Upload.DIAGNOSTICS, true, null, version);
            if (done != null) AndroidUtilities.runOnUIThread(done);
        });
    }

    static Proxy proxyForUpload() {
        boolean proxyOn = SharedConfig.isProxyEnabled();
        if (!proxyOn) {
            return Proxy.NO_PROXY;
        }
        ProxySettings s = SharedConfig.currentProxy != null ? SharedConfig.currentProxy.settings : null;
        if (s == null || s.getType() != ProxySettings.Type.SOCKS5) return null;
        if (!TextUtils.isEmpty(s.getUser()) || !TextUtils.isEmpty(s.getPassword())) return null;
        if (TextUtils.isEmpty(s.getAddress()) || s.getPort() <= 0) return null;
        return new Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(s.getAddress(), s.getPort()));
    }

    private static String today() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    public static String appVersion() {
        String base = "";
        try {
            Context ctx = ApplicationLoader.applicationContext;
            base = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Throwable ignore) {
        }
        String abi = "";
        try {
            abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "";
        } catch (Throwable ignore) {
        }
        String hanako = BuildConfig.HANAKO_VERSION;
        String v = hanako == null || hanako.isEmpty() ? base : hanako + " (" + base + ")";
        return abi.isEmpty() ? v : v + " " + abi;
    }
}
