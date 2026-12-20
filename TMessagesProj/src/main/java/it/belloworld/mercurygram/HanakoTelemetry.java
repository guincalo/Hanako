package it.belloworld.mercurygram;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.Utilities;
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
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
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
    private static final String BATCH_ID_HEADER = "X-Hanako-Batch-Id";

    public static final int SCHEMA = 1;
    private static final int MAX_ERRORS = 50;
    private static final int MAX_FEEDBACK = 30;
    public static final int MAX_FEEDBACK_NOTE_LENGTH = 1500;
    private static final int MAX_FRAMES = 25;
    private static final int MAX_DAYS = 30;
    private static final int MAX_BODY = 256 * 1024;
    private static final int MAX_SAVED_BODY = 1024 * 1024;
    private static final long SAVE_DELAY_MS = 5000;

    // ---- feature names ----
    public static final String GHOST_TOGGLE = "ghost_toggle";
    public static final String GHOST_OPTION = "ghost_option";
    public static final String GHOST_EXCEPTION = "ghost_exception";
    public static final String BACKUP_CREATE = "backup_create";
    public static final String BACKUP_RESTORE = "backup_restore";
    public static final String CHAT_EXPORT = "chat_export";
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
    private static long queueVersion;
    private static boolean saveQueued;
    private static boolean uploading;
    private static byte[] feedbackRetryDigest;
    private static String feedbackRetryId;
    public static volatile String lastResult = "";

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

    public static void setEnabled(boolean value) {
        synchronized (lock) {
            prefs().edit().putBoolean(KEY_ENABLED, value).apply();
            if (!value) clearPending();
        }
    }

    public static String getEndpoint() {
        SharedPreferences p = prefs();
        if (p.contains(KEY_ENDPOINT)) return p.getString(KEY_ENDPOINT, "");
        return publicEndpoint(BuildConfig.HANAKO_TELEMETRY_ENDPOINT);
    }

    private static String publicEndpoint(String value) {
        if (value == null || value.length() > 300) return "";
        try {
            URI uri = new URI(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null ? value : "";
        } catch (URISyntaxException e) {
            return "";
        }
    }

    public static boolean setEndpoint(String url) {
        String u = url == null ? "" : url.trim();
        boolean ok = u.isEmpty() || (u.startsWith("https://") && u.length() <= 300);
        synchronized (lock) {
            prefs().edit().putString(KEY_ENDPOINT, ok ? u : "").apply();
            clearFeedbackRetry();
        }
        return ok;
    }

    public static boolean hasUploadKey() {
        return !TextUtils.isEmpty(uploadKey(getEndpoint()));
    }

    private static String uploadKey(String endpoint) {
        SharedPreferences p = prefs();
        String custom = p.getString(KEY_ENDPOINT, "");
        return !TextUtils.isEmpty(custom) && custom.equals(endpoint)
                ? p.getString(KEY_SECRET, "") : "";
    }

    public static void setUploadKey(String key) {
        synchronized (lock) {
            prefs().edit().putString(KEY_SECRET, key == null ? "" : key.trim()).apply();
            clearFeedbackRetry();
        }
    }

    private static void clearFeedbackRetry() {
        feedbackRetryDigest = null;
        feedbackRetryId = null;
    }

    // Only the most recent explicit feedback attempt, in memory. A receipt ends the attempt.
    private static String feedbackBatchId(String endpoint, String key, byte[] body) throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] destination = digest.digest(endpoint.getBytes(StandardCharsets.UTF_8));
        digest.update(destination);
        byte[] binding = digest.digest(key.getBytes(StandardCharsets.UTF_8));
        digest.update(binding);
        byte[] fingerprint = digest.digest(body);
        if (!Arrays.equals(feedbackRetryDigest, fingerprint)) {
            feedbackRetryDigest = fingerprint;
            feedbackRetryId = UUID.randomUUID().toString().replace("-", "");
        }
        return feedbackRetryId;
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
                JSONObject days = load().getJSONObject("days");
                String day = today();
                JSONObject counts = days.optJSONObject(day);
                if (counts == null) {
                    counts = new JSONObject();
                    days.put(day, counts);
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

    public enum FeedbackStatus { STORED, QUEUED, UNCONFIRMED, NOT_SAVED, QUEUE_FULL, CLEARED }

    public interface FeedbackResult {
        void onResult(FeedbackStatus status);
    }

    // Match the receiver's Python str.strip() for feedback, independent of Android's Unicode version.
    private static boolean isFeedbackSpace(char c) {
        return (c >= '\t' && c <= '\r') || (c >= 0x1c && c <= ' ')
                || c == 0x85 || c == 0xa0 || c == 0x1680
                || (c >= 0x2000 && c <= 0x200a) || c == 0x2028 || c == 0x2029
                || c == 0x202f || c == 0x205f || c == 0x3000;
    }

    private static String trimFeedbackSpace(String text) {
        int start = 0, end = text.length();
        while (start < end && isFeedbackSpace(text.charAt(start))) ++start;
        while (end > start && isFeedbackSpace(text.charAt(end - 1))) --end;
        return text.substring(start, end);
    }

    public static String feedbackDraft(CharSequence note) {
        return note == null ? "" : trimFeedbackSpace(note.toString().trim());
    }

    /** A manually submitted note is separate from consent to passive diagnostics. */
    public static void addFeedback(String screen, String note, FeedbackResult result) {
        String cleanNote = feedbackDraft(note);
        if (cleanNote.isEmpty() || cleanNote.length() > MAX_FEEDBACK_NOTE_LENGTH) {
            if (result != null) AndroidUtilities.runOnUIThread(() -> result.onResult(FeedbackStatus.NOT_SAVED));
            return;
        }
        String cleanScreen = !TextUtils.isEmpty(screen) && isSafeEnum(screen) ? screen : "telemetry";
        long version;
        synchronized (lock) {
            version = queueVersion;
        }
        Utilities.globalQueue.postRunnable(() -> {
            FeedbackStatus status = sendFeedback(cleanScreen, cleanNote, version);
            if (result != null) AndroidUtilities.runOnUIThread(() -> result.onResult(status));
        });
    }

    private static FeedbackStatus sendFeedback(String screen, String note, long version) {
        JSONObject entry;
        JSONObject queue;
        synchronized (lock) {
            if (queueVersion != version) return FeedbackStatus.CLEARED;
            try {
                queue = load();
                JSONArray feedback = queue.getJSONArray("feedback");
                if (feedback.length() >= MAX_FEEDBACK) return FeedbackStatus.QUEUE_FULL;
                entry = new JSONObject().put("date", today()).put("screen", screen).put("note", note);
                feedback.put(entry);
                if (!save()) {
                    feedback.remove(feedback.length() - 1);
                    return FeedbackStatus.NOT_SAVED;
                }
            } catch (Throwable t) {
                Log.w(TAG, "addFeedback failed");
                return FeedbackStatus.NOT_SAVED;
            }
            count(FEEDBACK_ADDED);
        }
        UploadAcceptance sent = upload(true, true);
        boolean included = sent != null && sent.batch.includesFeedback(entry);
        if (included && sent.feedbackStored) return FeedbackStatus.STORED;
        synchronized (lock) {
            if (pending != queue) return FeedbackStatus.CLEARED;
            return included ? FeedbackStatus.UNCONFIRMED : FeedbackStatus.QUEUED;
        }
    }

    static boolean isSafeEnum(String s) {
        return s != null && SAFE_ENUM.matcher(s).matches();
    }

    public static void maybeSnapshot() {
        maybeSnapshot(false);
    }

    public static void maybeSnapshot(boolean force) {
        try {
            if (!isEnabled()) return;
            long now = System.currentTimeMillis();
            long last = prefs().getLong(KEY_LAST_SNAPSHOT, 0);
            if (!force && last > 0 && last <= now && now - last < SNAPSHOT_EVERY_MS) return;
            prefs().edit().putLong(KEY_LAST_SNAPSHOT, now).apply();
            Utilities.globalQueue.postRunnable(() -> {
                try {
                    JSONObject state = HanakoFeatureSnapshot.collect();
                    synchronized (lock) {
                        if (!isEnabled()) return;
                        JSONObject root = load();
                        String day = today();
                        JSONObject days = root.getJSONObject("days");
                        if (days.optJSONObject(day) == null) days.put(day, new JSONObject());
                        JSONObject states = root.optJSONObject("state");
                        if (states == null) {
                            states = new JSONObject();
                            root.put("state", states);
                        }
                        states.put(day, state);
                    }
                    scheduleSave();
                    maybeUpload();
                } catch (Throwable t) {
                    Log.w(TAG, "snapshot failed");
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "snapshot failed");
        }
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
                    if (crashed) {
                        save();
                        upload(true, false);
                    } else {
                        maybeUpload();
                    }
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
                addError(load(), new JSONObject(readFile(f)));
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

    private static final Pattern URL_LIKE = Pattern.compile("(?i)\\b[a-z][a-z0-9+.-]*://\\S+");
    private static final Pattern PATH = Pattern.compile("(?:/[^/\\n:]+){2,}/?");
    private static final Pattern FILE_NAME = Pattern.compile("(?i)[^\\s/:]+\\.(?:jpe?g|png|gif|webp|heic|mp4|webm|mov|mkv|ogg|oga|opus|mp3|m4a|wav|pdf|zip|rar|7z|apk|txt|json|html?|tgs|docx?|xlsx?|pptx?|csv)\\b");
    private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[a-zA-Z]{2,}");
    private static final Pattern USERNAME = Pattern.compile("@[A-Za-z][A-Za-z0-9_]{3,31}");
    private static final Pattern PHONE = Pattern.compile("\\+?\\d[\\d ()\\-]{6,}\\d");
    private static final Pattern LONG_DIGITS = Pattern.compile("\\d{6,}");
    private static final Pattern QUOTED = Pattern.compile("([\"'«]).{1,200}?([\"'»])");

    public static String scrub(String s) {
        if (s == null) return "";
        String r = s;
        r = URL_LIKE.matcher(r).replaceAll("<uri>");
        r = EMAIL.matcher(r).replaceAll("<email>");
        r = USERNAME.matcher(r).replaceAll("<user>");
        r = PATH.matcher(r).replaceAll("<path>");
        r = FILE_NAME.matcher(r).replaceAll("<file>");
        r = PHONE.matcher(r).replaceAll("<phone>");
        r = LONG_DIGITS.matcher(r).replaceAll("<n>");
        r = QUOTED.matcher(r).replaceAll("$1<text>$2");
        if (r.length() > 300) r = r.substring(0, 300) + "…";
        return r;
    }

    private static JSONObject describe(Throwable t, String kind) throws Exception {
        JSONObject e = new JSONObject();
        e.put("date", today());
        e.put("kind", kind);
        e.put("class", t.getClass().getName());
        e.put("message", scrub(t.getMessage()));
        JSONArray stack = new JSONArray();
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth < 4 && stack.length() < MAX_FRAMES) {
            if (depth > 0) stack.put("Caused by: " + cur.getClass().getName() + ": " + scrub(cur.getMessage()));
            for (StackTraceElement el : cur.getStackTrace()) {
                if (stack.length() >= MAX_FRAMES) break;
                stack.put(scrub(el.getClassName() + "." + el.getMethodName()
                        + "(" + (el.getFileName() != null ? el.getFileName() : "?") + ":" + el.getLineNumber() + ")"));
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
        File dir = new File(ApplicationLoader.applicationContext.getFilesDir(), DIR);
        if (!dir.isDirectory()) dir.mkdirs();
        return new File(dir, name);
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
        File tmp = new File(f.getParentFile(), name + ".tmp");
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
        JSONArray feedback = p.optJSONArray("feedback");
        if (feedback == null) p.put("feedback", new JSONArray());
        pending = p;
        if (feedback != null) {
            boolean removed = false;
            // Old builds queued Unicode-only blanks that the receiver does not count in its receipt.
            for (int i = feedback.length() - 1; i >= 0; --i) {
                JSONObject entry = feedback.optJSONObject(i);
                Object note = entry == null ? null : entry.opt("note");
                if (note instanceof String && trimFeedbackSpace((String) note).isEmpty()) {
                    feedback.remove(i);
                    removed = true;
                }
            }
            if (removed) scheduleSave();
        }
        return p;
    }

    private static void scheduleSave() {
        synchronized (lock) {
            if (saveQueued) return;
            saveQueued = true;
        }
        Utilities.globalQueue.postRunnable(HanakoTelemetry::save, SAVE_DELAY_MS);
    }

    private static boolean save() {
        synchronized (lock) {
            saveQueued = false;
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

    public static void clearPending() {
        synchronized (lock) {
            ++queueVersion;
            clearFeedbackRetry();
            pending = null;
            file(PENDING).delete();
            file(CRASH).delete();
            file(PENDING + ".tmp").delete();
            file(CRASH + ".tmp").delete();
        }
    }

    public static JSONObject buildPayload() {
        return buildPayload(false);
    }

    public static JSONObject buildPayload(boolean includeToday) {
        try {
            return buildBatch(includeToday, true, today()).data;
        } catch (Throwable t) {
            return null;
        }
    }

    private static HanakoTelemetryBatch buildBatch(boolean includeToday, boolean includeFeedback, String today) throws Exception {
        HanakoTelemetryBatch batch;
        synchronized (lock) {
            batch = new HanakoTelemetryBatch(load(), isEnabled(), includeToday, includeFeedback, today, MAX_DAYS);
        }
        batch.data.put("schema", SCHEMA);
        batch.data.put("install_id", installId());
        batch.data.put("app_version", appVersion());
        batch.data.put("android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        batch.data.put("device", Build.MANUFACTURER + " " + Build.MODEL);
        batch.data.put("sent_day", today);
        return batch;
    }

    private static void maybeUpload() {
        if (!isEnabled() || TextUtils.isEmpty(getEndpoint())) return;
        if (today().equals(prefs().getString(KEY_LAST_UPLOAD_DAY, ""))) return;
        Utilities.globalQueue.postRunnable(() -> upload(false, false));
    }

    private static final class UploadAcceptance {
        final HanakoTelemetryBatch batch;
        final boolean feedbackStored;

        UploadAcceptance(HanakoTelemetryBatch batch, boolean feedbackStored) {
            this.batch = batch;
            this.feedbackStored = feedbackStored;
        }
    }

    private static UploadAcceptance upload(boolean forceNow, boolean includeFeedback) {
        if (!isEnabled() && (!includeFeedback || !hasPendingFeedback())) return null;
        String endpoint = getEndpoint();
        if (!endpoint.startsWith("https://")) return null;
        String today = today();
        if (!forceNow && today.equals(prefs().getString(KEY_LAST_UPLOAD_DAY, ""))) return null;
        synchronized (lock) {
            if (uploading) return null;
            uploading = true;
        }
        HttpURLConnection c = null;
        UploadAcceptance accepted = null;
        try {
            HanakoTelemetryBatch batch = buildBatch(forceNow, includeFeedback, today);
            JSONObject payload = batch.data;
            boolean emptyDays = payload.getJSONArray("days").length() == 0;
            boolean emptyErrors = payload.getJSONArray("errors").length() == 0;
            int sentNotes = payload.getJSONArray("feedback").length();
            if (emptyDays && emptyErrors && sentNotes == 0) {
                prefs().edit().putString(KEY_LAST_UPLOAD_DAY, today).apply();
                lastResult = "nothing pending";
                return null;
            }
            Proxy proxy = proxyForUpload();
            if (proxy == null) {
                lastResult = "proxy";
                return null;
            }
            byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
            while (body.length > MAX_BODY && batch.reduceErrors()) {
                body = payload.toString().getBytes(StandardCharsets.UTF_8);
            }
            if (body.length > MAX_BODY) {
                lastResult = "payload too large";
                return null;
            }
            c = (HttpURLConnection) new URL(endpoint).openConnection(proxy);
            c.setConnectTimeout(15_000);
            c.setReadTimeout(15_000);
            c.setInstanceFollowRedirects(false);
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", "Hanako");
            c.setFixedLengthStreamingMode(body.length);
            String batchId = null;
            synchronized (lock) {
                if (!endpoint.equals(getEndpoint()) || !batch.canSend(pending, isEnabled())) return null;
                String key = uploadKey(endpoint);
                if (!key.isEmpty()) {
                    c.setRequestProperty("X-Hanako-Key", key);
                    if (sentNotes > 0) {
                        batchId = feedbackBatchId(endpoint, key, body);
                        c.setRequestProperty(BATCH_ID_HEADER, batchId);
                    }
                }
            }
            try (OutputStream out = c.getOutputStream()) {
                out.write(body);
            }
            int code = c.getResponseCode();
            if (code >= 200 && code < 300) {
                boolean receipt = sentNotes > 0 && Integer.toString(sentNotes).equals(c.getHeaderField(FEEDBACK_RECEIPT));
                accepted = new UploadAcceptance(batch, receipt);
                synchronized (lock) {
                    if (receipt && batchId != null && batchId.equals(feedbackRetryId)) clearFeedbackRetry();
                    if (batch.canSend(pending, isEnabled())) {
                        batch.acknowledge(pending, receipt);
                        save();
                        prefs().edit().putString(KEY_LAST_UPLOAD_DAY, today).apply();
                    }
                }
                lastResult = sentNotes > 0 && !receipt ? "feedback unconfirmed" : "ok";
            } else {
                lastResult = "http " + code;
            }
        } catch (Throwable t) {
            lastResult = t.getClass().getSimpleName();
            Log.w(TAG, "upload failed: " + t.getClass().getSimpleName());
        } finally {
            if (c != null) c.disconnect();
            synchronized (lock) {
                uploading = false;
            }
        }
        return accepted;
    }

    private static boolean hasPendingFeedback() {
        synchronized (lock) {
            try {
                return load().optJSONArray("feedback") != null && load().optJSONArray("feedback").length() > 0;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    public static void uploadNow(Runnable done) {
        Utilities.globalQueue.postRunnable(() -> {
            if (isEnabled()) {
                try {
                    JSONObject state = HanakoFeatureSnapshot.collect();
                    synchronized (lock) {
                        if (isEnabled()) {
                            JSONObject root = load();
                            String day = today();
                            if (root.getJSONObject("days").optJSONObject(day) == null) {
                                root.getJSONObject("days").put(day, new JSONObject());
                            }
                            JSONObject states = root.optJSONObject("state");
                            if (states == null) {
                                states = new JSONObject();
                                root.put("state", states);
                            }
                            states.put(day, state);
                        }
                    }
                } catch (Throwable ignore) {
                }
            }
            upload(true, true);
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
