package it.belloworld.mercurygram;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.SystemClock;
import android.util.LongSparseArray;
import android.util.SparseArray;
import android.util.SparseLongArray;

import org.telegram.SQLite.SQLiteCursor;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Mercurygram "saved message history" — keeps a local copy of messages the
 * server reports deleted, plus pre-edit versions of edited messages, so that
 * e.g. a scammer cannot retract a message before it is seen.
 *
 * <p>Stored in a dedicated SQLite database ({@code mg_message_history.db}),
 * separate from Telegram's {@code cache4.db}, so clearing the Telegram cache
 * does not wipe saved entries.</p>
 *
 * <p>Media of archived messages (photo, video + thumb, voice, round video,
 * GIF, sticker, file) is copied into app-private storage by
 * {@link MgHistoryMedia}; the copy's path is stored with the entry
 * ({@code media_path}, {@code thumb_path}) and applied when the entry is read.</p>
 *
 * <p>Personal build: self-destructing / view-once media is archived too (when
 * deleted, or when it expires after viewing). Secret chats are still never
 * archived. The feature is per-account ({@code UserConfig.mg.savedMessagesHistory}).</p>
 */
public class MgMessageHistory {

    public static final int KIND_DELETED = 0;
    public static final int KIND_EDITED = 1;

    private static final String DB_NAME = "mg_message_history.db";
    private static final int DB_VERSION = 4;
    private static final String TBL_DELETED = "deleted_messages";
    private static final String TBL_EDITED = "edited_messages";
    // Cap rows kept per (account, dialog) so an active deleter cannot grow the DB unbounded.
    private static final int MAX_PER_DIALOG = 2000;

    private static final Object writeLock = new Object();
    private static final Object cacheLock = new Object();
    private static volatile MgMessageHistory instance;

    private final DbHelper dbHelper;
    @SuppressWarnings("unchecked")
    private final LongSparseArray<List<Entry>>[] deletedCache = new LongSparseArray[UserConfig.MAX_ACCOUNT_COUNT];
    @SuppressWarnings("unchecked")
    private final LongSparseArray<SparseArray<Long>>[] deletedWhenCache = new LongSparseArray[UserConfig.MAX_ACCOUNT_COUNT];
    @SuppressWarnings("unchecked")
    private final LongSparseArray<Set<Integer>>[] editedMidsCache = new LongSparseArray[UserConfig.MAX_ACCOUNT_COUNT];

    public static class Entry {
        public final int kind;
        public final long dialogId;
        public final int mid;
        public final long whenMs;
        public final TLRPC.Message message;
        /** Saved copy of the media / video thumbnail, or null (may no longer exist). */
        public final String mediaPath;
        public final String thumbPath;

        Entry(int kind, long dialogId, int mid, long whenMs, TLRPC.Message message, String mediaPath, String thumbPath) {
            this.kind = kind;
            this.dialogId = dialogId;
            this.mid = mid;
            this.whenMs = whenMs;
            this.message = message;
            this.mediaPath = mediaPath;
            this.thumbPath = thumbPath;
        }
    }

    public static MgMessageHistory getInstance() {
        MgMessageHistory local = instance;
        if (local == null) {
            synchronized (MgMessageHistory.class) {
                local = instance;
                if (local == null) {
                    local = instance = new MgMessageHistory();
                }
            }
        }
        return local;
    }

    private MgMessageHistory() {
        dbHelper = new DbHelper();
    }

    private static class DbHelper extends SQLiteOpenHelper {
        DbHelper() {
            super(ApplicationLoader.applicationContext, DB_NAME, null, DB_VERSION);
        }

        @Override
        public void onCreate(android.database.sqlite.SQLiteDatabase db) {
            // A message is deleted once → PK dedups. Pre-edit versions accumulate
            // (every retraction must survive), so the edited table has no PK.
            db.execSQL("CREATE TABLE " + TBL_DELETED + " (" +
                    "account INTEGER, dialog_id INTEGER, mid INTEGER, data BLOB, when_ms INTEGER, " +
                    "media_path TEXT, thumb_path TEXT, media_note INTEGER DEFAULT 0, " +
                    "PRIMARY KEY(account, dialog_id, mid))");
            db.execSQL("CREATE TABLE " + TBL_EDITED + " (" +
                    "account INTEGER, dialog_id INTEGER, mid INTEGER, data BLOB, when_ms INTEGER, " +
                    "media_path TEXT, thumb_path TEXT, media_note INTEGER DEFAULT 0)");
            db.execSQL("CREATE INDEX idx_deleted_dialog ON " + TBL_DELETED + "(account, dialog_id, when_ms)");
            db.execSQL("CREATE INDEX idx_edited_dialog ON " + TBL_EDITED + "(account, dialog_id, when_ms)");
            createMediaIndexes(db);
        }

        // hanako 2.01: media copies are shared between rows (one file per photo / document id),
        // so deletes look up whether another row still points at a file.
        private static void createMediaIndexes(android.database.sqlite.SQLiteDatabase db) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_deleted_media ON " + TBL_DELETED + "(media_path)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_edited_media ON " + TBL_EDITED + "(media_path)");
        }

        @Override
        public void onUpgrade(android.database.sqlite.SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                // v2: saved media copies (MgHistoryMedia).
                db.execSQL("ALTER TABLE " + TBL_DELETED + " ADD COLUMN media_path TEXT");
                db.execSQL("ALTER TABLE " + TBL_DELETED + " ADD COLUMN thumb_path TEXT");
                db.execSQL("ALTER TABLE " + TBL_EDITED + " ADD COLUMN media_path TEXT");
                db.execSQL("ALTER TABLE " + TBL_EDITED + " ADD COLUMN thumb_path TEXT");
            }
            if (oldVersion < 3) {
                createMediaIndexes(db);
            }
            if (oldVersion < 4) {
                // v4 (hanako 2.01): why a message's media was not kept (MgDeletedRetention.NOTE_*).
                db.execSQL("ALTER TABLE " + TBL_DELETED + " ADD COLUMN media_note INTEGER DEFAULT 0");
                db.execSQL("ALTER TABLE " + TBL_EDITED + " ADD COLUMN media_note INTEGER DEFAULT 0");
            }
        }
    }

    /**
     * Messages that are never persisted nor kept as an inline ghost: secret
     * chats. Self-destructing / view-once messages used to be excluded here
     * (api/terms §1.4); this personal build saves them on purpose. Shared by
     * the archive path and the ChatActivity ghost path so the rule cannot drift.
     */
    public static boolean isExcluded(long dialogId, TLRPC.Message message) {
        return DialogObject.isEncryptedDialog(dialogId)
                || message == null;
    }

    /** {@link #isExcluded(long, TLRPC.Message)} plus the junk rule (service messages, bots in groups). */
    public static boolean isExcluded(int account, long dialogId, TLRPC.Message message) {
        return isExcluded(dialogId, message) || MgDeletedRetention.skipMessage(account, dialogId, message);
    }

    private static byte[] serialize(TLRPC.Message message) {
        try {
            SerializedData data = new SerializedData(message.getObjectSize());
            message.serializeToStream(data);
            byte[] bytes = data.toByteArray();
            data.cleanup();
            return bytes;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    private static TLRPC.Message deserialize(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        NativeByteBuffer nbb = null;
        try {
            nbb = new NativeByteBuffer(bytes.length);
            nbb.writeBytes(bytes);
            nbb.buffer.rewind();
            return TLRPC.Message.TLdeserialize(nbb, nbb.readInt32(false), false);
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        } finally {
            if (nbb != null) {
                nbb.reuse();
            }
        }
    }

    /**
     * Archive messages about to be deleted by the server. Must be called
     * <b>before</b> {@code MessagesStorage.markMessagesAsDeleted}; it enqueues
     * its read on the same (serial) storage queue so it observes the rows
     * before the upstream delete runs.
     */
    public void archiveDeleted(int account, long dialogId, ArrayList<Integer> mids) {
        if (!UserConfig.getInstance(account).mg.savedMessagesHistory || mids == null || mids.isEmpty()) {
            return;
        }
        markRemote(dialogId, mids);
        archive(account, dialogId, mids, true, null);
    }

    // Keeps remote deleted mids briefly per (account, dialogKey) so multiple open ChatActivity fragments
    // (chat + topic/preview/parent) see the same server delete without racing to consume it.
    private static final long REMOTE_TTL_MS = 10_000L;
    private final LongSparseArray<SparseLongArray> remotePending = new LongSparseArray<>();

    public void markRemote(long dialogId, Collection<Integer> mids) {
        if (mids == null || mids.isEmpty()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        synchronized (remotePending) {
            if (remotePending.size() > 256) {
                remotePending.clear();
            }
            SparseLongArray map = remotePending.get(dialogId);
            if (map == null) {
                map = new SparseLongArray();
                remotePending.put(dialogId, map);
            } else {
                for (int i = map.size() - 1; i >= 0; i--) {
                    if (now - map.valueAt(i) > REMOTE_TTL_MS) {
                        map.removeAt(i);
                    }
                }
            }
            for (Integer mid : mids) {
                if (mid != null && mid > 0) {
                    map.put(mid, now);
                }
            }
        }
    }

    /** Returns live server-deleted mids for this key within the active window (non-destructive across observers). */
    public Set<Integer> takeRemote(long dialogId) {
        long now = SystemClock.elapsedRealtime();
        synchronized (remotePending) {
            SparseLongArray map = remotePending.get(dialogId);
            if (map == null || map.size() == 0) {
                return Collections.emptySet();
            }
            HashSet<Integer> out = new HashSet<>(map.size());
            for (int i = map.size() - 1; i >= 0; i--) {
                if (now - map.valueAt(i) > REMOTE_TTL_MS) {
                    map.removeAt(i);
                } else {
                    out.add(map.keyAt(i));
                }
            }
            return out;
        }
    }

    /**
     * Archive the current (pre-edit) version of messages about to be replaced
     * by an edit. Must be called <b>before</b>
     * {@code MessagesStorage.putMessages(..., mode=-2, ...)}.
     */
    public void archiveEditsBefore(int account, long dialogId, ArrayList<TLRPC.Message> newMessages) {
        if (!UserConfig.getInstance(account).mg.savedMessagesHistory || newMessages == null || newMessages.isEmpty()) {
            return;
        }
        ArrayList<Integer> mids = new ArrayList<>(newMessages.size());
        SparseArray<TLRPC.Message> replacements = new SparseArray<>(newMessages.size());
        for (int a = 0; a < newMessages.size(); a++) {
            TLRPC.Message m = newMessages.get(a);
            if (m != null) {
                mids.add(m.id);
                replacements.put(m.id, m);
            }
        }
        archive(account, dialogId, mids, false, replacements);
    }

    /** One row to insert, with the media copy to run once the insert sticks. */
    private static final class Pending {
        final long dialogId;
        final ContentValues cv;
        final MgHistoryMedia.Plan plan;

        Pending(long dialogId, ContentValues cv, MgHistoryMedia.Plan plan) {
            this.dialogId = dialogId;
            this.cv = cv;
            this.plan = plan;
        }
    }

    private static Pending makePending(int account, long uid, TLRPC.Message message, byte[] bytes,
                                       long now, MgHistoryMedia.Plan plan, boolean runPlan, int note) {
        ContentValues cv = new ContentValues();
        cv.put("account", account);
        cv.put("dialog_id", uid);
        cv.put("mid", message.id);
        cv.put("data", bytes);
        cv.put("when_ms", now);
        if (note != MgDeletedRetention.NOTE_KEPT) {
            cv.put("media_note", note);
        }
        if (plan != null) {
            cv.put("media_path", plan.mediaPath);
            if (plan.thumbPath != null) {
                cv.put("thumb_path", plan.thumbPath);
            }
        }
        return new Pending(uid, cv, runPlan ? plan : null);
    }

    /**
     * @param replacements for edits, the new versions by mid: the old media is
     *                     only copied when the edit replaces it (otherwise the
     *                     current message still references the same file).
     */
    private void archive(int account, long dialogId, ArrayList<Integer> mids, boolean deleted,
                         SparseArray<TLRPC.Message> replacements) {
        if (!UserConfig.getInstance(account).mg.savedMessagesHistory || mids == null || mids.isEmpty()
                || DialogObject.isEncryptedDialog(dialogId)) {
            return;
        }
        final ArrayList<Integer> midsCopy = new ArrayList<>(mids);
        final MessagesStorage storage = MessagesStorage.getInstance(account);
        storage.getStorageQueue().postRunnable(() -> {
            SQLiteCursor cursor = null;
            ArrayList<Pending> rows = new ArrayList<>();
            try {
                String ids = android.text.TextUtils.join(",", midsCopy);
                String where = dialogId != 0
                        ? String.format(Locale.US, "uid = %d", dialogId)
                        : "is_channel = 0";
                cursor = storage.getDatabase().queryFinalized(String.format(Locale.US,
                        "SELECT uid, data FROM messages_v2 WHERE mid IN(%s) AND %s", ids, where));
                long now = System.currentTimeMillis();
                while (cursor.next()) {
                    long uid = cursor.longValue(0);
                    byte[] bytes = cursor.byteArrayValue(1);
                    TLRPC.Message message = deserialize(bytes);
                    if (message == null || message.id <= 0 || isExcluded(account, uid, message)
                            || !MgDeletedRetention.shouldSave(account, uid)) { // hanako: retention "Don't save"
                        continue;
                    }
                    // hanako 2.02: keep rules per chat / person
                    final int keep = MgDeletedRetention.keepFor(account, uid, MgDeletedRetention.senderOf(uid, message));
                    if (!MgDeletedRetention.keepsMessage(keep, message)) {
                        continue;
                    }
                    MgHistoryMedia.Plan plan = null;
                    // hanako 2.01: media rules; a message whose media is not kept says why
                    int note = MgHistoryMedia.hasSavableMedia(message)
                            ? MgDeletedRetention.mediaNote(account, uid, message, keep) : MgDeletedRetention.NOTE_KEPT;
                    if (note != MgDeletedRetention.NOTE_KEPT) {
                        // keep the text only
                    } else if (deleted) {
                        plan = MgHistoryMedia.plan(account, uid, message, "d" + now);
                    } else {
                        TLRPC.Message replacement = replacements != null ? replacements.get(message.id) : null;
                        if (replacement == null || !MgHistoryMedia.sameMedia(message, replacement)) {
                            plan = MgHistoryMedia.plan(account, uid, message, "e" + now);
                        }
                    }
                    rows.add(makePending(account, uid, message, bytes, now, plan, true, note));
                }
            } catch (Exception e) {
                FileLog.e(e);
            } finally {
                if (cursor != null) {
                    cursor.dispose();
                }
            }
            storeBatch(account, deleted ? TBL_DELETED : TBL_EDITED, rows);
        });
    }

    /**
     * Self-destructing (view-once / timed) media is about to be emptied after it
     * was viewed ({@code MessagesStorage.emptyMessagesMedia}). Runs <b>on the
     * storage queue</b>, before the cached file is queued for deletion: copies
     * the media synchronously (one message) and keeps the pre-expiry version as
     * an edit-history entry of the message (the message itself stays, empty).
     */
    public void archiveExpiringSync(int account, long dialogId, TLRPC.Message message) {
        if (!UserConfig.getInstance(account).mg.savedMessagesHistory || message == null
                || DialogObject.isEncryptedDialog(dialogId) || !MgHistoryMedia.hasSavableMedia(message)
                || !MgDeletedRetention.shouldSave(account, dialogId) // hanako: retention "Don't save"
                || (MgDeletedRetention.keepFor(account, dialogId, MgDeletedRetention.senderOf(dialogId, message)) & MgDeletedRetention.mediaKind(message)) == 0) { // hanako 2.02: keep rules
            return;
        }
        try {
            byte[] bytes = serialize(message);
            if (bytes == null) {
                return;
            }
            long now = System.currentTimeMillis();
            MgHistoryMedia.Plan plan = MgHistoryMedia.plan(account, dialogId, message, "x" + now);
            MgHistoryMedia.runCopy(plan);
            ArrayList<Pending> rows = new ArrayList<>(1);
            rows.add(makePending(account, dialogId, message, bytes, now, plan, false, MgDeletedRetention.NOTE_KEPT));
            storeBatch(account, TBL_EDITED, rows);
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    /**
     * Inserts all rows of one archive call in a single transaction and prunes
     * each touched dialog once, then hands the media copies (for rows that were
     * actually inserted) and the files of pruned rows to MgHistoryMedia's queue.
     */
    private void storeBatch(int account, String table, ArrayList<Pending> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        ArrayList<MgHistoryMedia.Plan> toCopy = new ArrayList<>();
        ArrayList<String> toDelete = new ArrayList<>();
        synchronized (writeLock) {
            try {
                android.database.sqlite.SQLiteDatabase db = dbHelper.getWritableDatabase();
                db.beginTransaction();
                try {
                    HashSet<Long> dialogs = new HashSet<>();
                    for (int i = 0; i < rows.size(); i++) {
                        Pending p = rows.get(i);
                        long rowId = db.insertWithOnConflict(table, null, p.cv,
                                android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE);
                        if (rowId != -1 && p.plan != null) {
                            toCopy.add(p.plan);
                        }
                        dialogs.add(p.dialogId);
                    }
                    for (Long did : dialogs) {
                        prune(db, table, account, did, toDelete);
                    }
                    db.setTransactionSuccessful();
                    for (Long did : dialogs) {
                        invalidateDialogCache(account, did);
                    }
                } finally {
                    db.endTransaction();
                }
            } catch (Exception e) {
                FileLog.e(e);
                toCopy.clear();
                toDelete.clear();
            }
        }
        MgHistoryMedia.copyAsync(toCopy);
        MgHistoryMedia.deleteAsync(toDelete);
    }

    private static final String PRUNE_WHERE = " WHERE account=? AND dialog_id=? AND rowid NOT IN "
            + "(SELECT rowid FROM %1$s WHERE account=? AND dialog_id=? ORDER BY when_ms DESC LIMIT " + MAX_PER_DIALOG + ")";

    private static void prune(android.database.sqlite.SQLiteDatabase db, String table, int account, long dialogId,
                              ArrayList<String> filesOut) {
        String where = String.format(Locale.US, PRUNE_WHERE, table);
        String[] args = new String[]{Integer.toString(account), Long.toString(dialogId),
                Integer.toString(account), Long.toString(dialogId)};
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT media_path, thumb_path FROM " + table + where, args);
            while (c.moveToNext()) {
                if (!c.isNull(0)) {
                    filesOut.add(c.getString(0));
                }
                if (!c.isNull(1)) {
                    filesOut.add(c.getString(1));
                }
            }
        } finally {
            if (c != null) {
                c.close();
            }
        }
        db.execSQL("DELETE FROM " + table + where, args);
    }

    /** All saved entries (deleted + pre-edit) for a dialog, newest first. */
    public List<Entry> getEntries(int account, long dialogId) {
        return loadEntries(account, dialogId, true, true);
    }

    /**
     * Deleted-only entries with full message blobs, newest first. Drives the
     * cold-restart ghost re-injection in {@code ChatActivity}: the row is gone
     * from {@code messages_v2} once the upstream delete runs, so the only path
     * to bring the cell back is to rebuild a {@code MessageObject} from this blob.
     */
    public List<Entry> getDeletedEntries(int account, long dialogId) {
        List<Entry> out = loadEntries(account, dialogId, true, false);
        out.sort((a, b) -> Integer.compare(b.mid, a.mid));
        return out;
    }

    private List<Entry> loadEntries(int account, long dialogId, boolean includeDeleted, boolean includeEdited) {
        ArrayList<Entry> out = new ArrayList<>();
        synchronized (writeLock) {
            try {
                android.database.sqlite.SQLiteDatabase db = dbHelper.getReadableDatabase();
                if (includeDeleted) {
                    loadKind(db, account, dialogId, TBL_DELETED, KIND_DELETED, out);
                }
                if (includeEdited) {
                    loadKind(db, account, dialogId, TBL_EDITED, KIND_EDITED, out);
                }
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
        out.sort((a, b) -> Long.compare(b.whenMs, a.whenMs));
        return out;
    }

    private void loadKind(android.database.sqlite.SQLiteDatabase db, int account, long dialogId,
                          String table, int kind, List<Entry> out) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT mid, when_ms, data, media_path, thumb_path FROM " + table
                            + " WHERE account=? AND dialog_id=? ORDER BY when_ms DESC LIMIT " + MAX_PER_DIALOG,
                    new String[]{Integer.toString(account), Long.toString(dialogId)});
            while (c.moveToNext()) {
                TLRPC.Message m = deserialize(c.getBlob(2));
                if (m != null) {
                    String mediaPath = c.isNull(3) ? null : c.getString(3);
                    String thumbPath = c.isNull(4) ? null : c.getString(4);
                    MgHistoryMedia.apply(m, mediaPath, thumbPath);
                    out.add(new Entry(kind, dialogId, c.getInt(0), c.getLong(1), m, mediaPath, thumbPath));
                }
            }
        } catch (Exception e) {
            FileLog.e(e);
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Exception ignore) {
                }
            }
        }
    }

    /**
     * Distinct message IDs for a dialog in the given table (deleted or edited).
     * Used to prime per-chat in-memory caches so the long-press menu and the
     * chat-load ghost pass do not hit SQLite per row.
     */
    public Set<Integer> getMidsForDialog(int account, long dialogId, boolean edited) {
        final String table = edited ? TBL_EDITED : TBL_DELETED;
        final String sql = "SELECT DISTINCT mid FROM " + table + " WHERE account=? AND dialog_id=?";
        HashSet<Integer> out = new HashSet<>();
        readCursor(sql, new String[]{Integer.toString(account), Long.toString(dialogId)}, c -> {
            while (c.moveToNext()) {
                out.add(c.getInt(0));
            }
        });
        return out;
    }

    /** Pre-edit versions of a single message, oldest first. */
    public List<Entry> getEditHistoryFor(int account, long dialogId, int mid) {
        ArrayList<Entry> out = new ArrayList<>();
        final String sql = "SELECT when_ms, data, media_path, thumb_path FROM " + TBL_EDITED
                + " WHERE account=? AND dialog_id=? AND mid=? ORDER BY when_ms ASC";
        readCursor(sql,
                new String[]{Integer.toString(account), Long.toString(dialogId), Integer.toString(mid)},
                c -> {
                    while (c.moveToNext()) {
                        TLRPC.Message m = deserialize(c.getBlob(1));
                        if (m != null) {
                            String mediaPath = c.isNull(2) ? null : c.getString(2);
                            String thumbPath = c.isNull(3) ? null : c.getString(3);
                            MgHistoryMedia.apply(m, mediaPath, thumbPath);
                            out.add(new Entry(KIND_EDITED, dialogId, mid, c.getLong(0), m, mediaPath, thumbPath));
                        }
                    }
                });
        return out;
    }

    private interface CursorBody {
        void consume(Cursor c) throws Exception;
    }

    private void readCursor(String sql, String[] args, CursorBody body) {
        synchronized (writeLock) {
            Cursor c = null;
            try {
                c = dbHelper.getReadableDatabase().rawQuery(sql, args);
                body.consume(c);
            } catch (Exception e) {
                FileLog.e(e);
            } finally {
                if (c != null) {
                    try {
                        c.close();
                    } catch (Exception ignore) {
                    }
                }
            }
        }
    }

    /** Drop saved deleted messages the user removed from a chat themselves. */
    public void forgetDeleted(int account, long dialogId, Collection<Integer> mids) {
        if (mids == null || mids.isEmpty()) {
            return;
        }
        final String ids = android.text.TextUtils.join(",", mids);
        Utilities.globalQueue.postRunnable(() -> {
            ArrayList<String> files = new ArrayList<>();
            synchronized (writeLock) {
                Cursor c = null;
                try {
                    android.database.sqlite.SQLiteDatabase db = dbHelper.getWritableDatabase();
                    c = db.rawQuery("SELECT media_path, thumb_path FROM " + TBL_DELETED
                                    + " WHERE account=? AND dialog_id=? AND mid IN (" + ids + ")",
                            new String[]{Integer.toString(account), Long.toString(dialogId)});
                    while (c.moveToNext()) {
                        if (!c.isNull(0)) {
                            files.add(c.getString(0));
                        }
                        if (!c.isNull(1)) {
                            files.add(c.getString(1));
                        }
                    }
                    c.close();
                    c = null;
                    db.execSQL("DELETE FROM " + TBL_DELETED
                                    + " WHERE account=? AND dialog_id=? AND mid IN (" + ids + ")",
                            new Object[]{account, dialogId});
                } catch (Exception e) {
                    FileLog.e(e);
                    files.clear();
                } finally {
                    if (c != null) {
                        try {
                            c.close();
                        } catch (Exception ignore) {
                        }
                    }
                }
            }
            invalidateDialogCache(account, dialogId);
            MgHistoryMedia.deleteAsync(files);
        });
    }

    // plus f20 begin: saved deleted-media browser (PlusDeletedMedia)
    /**
     * Entries that have a saved media copy, newest first: deleted messages and,
     * when {@code includeEdited}, pre-edit / expired view-once versions.
     * {@code dialogId == 0} means every chat of the account. Call off the UI thread.
     */
    public List<Entry> getMediaEntries(int account, long dialogId, boolean includeEdited, int limit) {
        ArrayList<Entry> out = new ArrayList<>();
        loadMediaKind(TBL_DELETED, KIND_DELETED, account, dialogId, limit, out);
        if (includeEdited) {
            loadMediaKind(TBL_EDITED, KIND_EDITED, account, dialogId, limit, out);
        }
        out.sort((a, b) -> Long.compare(b.whenMs, a.whenMs));
        return out;
    }

    private void loadMediaKind(String table, int kind, int account, long dialogId, int limit, List<Entry> out) {
        String sql = "SELECT dialog_id, mid, when_ms, data, media_path, thumb_path FROM " + table
                + " WHERE account=? AND media_path IS NOT NULL" + (dialogId != 0 ? " AND dialog_id=?" : "")
                + " ORDER BY when_ms DESC LIMIT " + Math.max(1, limit);
        String[] args = dialogId != 0
                ? new String[]{Integer.toString(account), Long.toString(dialogId)}
                : new String[]{Integer.toString(account)};
        readCursor(sql, args, c -> {
            while (c.moveToNext()) {
                TLRPC.Message m = deserialize(c.getBlob(3));
                if (m == null) {
                    continue;
                }
                String mediaPath = c.isNull(4) ? null : c.getString(4);
                String thumbPath = c.isNull(5) ? null : c.getString(5);
                MgHistoryMedia.apply(m, mediaPath, thumbPath);
                out.add(new Entry(kind, c.getLong(0), c.getInt(1), c.getLong(2), m, mediaPath, thumbPath));
            }
        });
    }

    /**
     * Drops one saved entry, identified by its media copy, and deletes its files.
     * {@code onDone} runs on a background queue once the row is gone.
     */
    public void forgetMediaEntry(int account, int kind, long dialogId, int mid, String mediaPath, Runnable onDone) {
        if (mediaPath == null) {
            return;
        }
        final String table = kind == KIND_EDITED ? TBL_EDITED : TBL_DELETED;
        Utilities.globalQueue.postRunnable(() -> {
            ArrayList<String> files = new ArrayList<>();
            String where = " WHERE account=? AND dialog_id=? AND mid=? AND media_path=?";
            String[] args = {Integer.toString(account), Long.toString(dialogId), Integer.toString(mid), mediaPath};
            synchronized (writeLock) {
                Cursor c = null;
                try {
                    android.database.sqlite.SQLiteDatabase db = dbHelper.getWritableDatabase();
                    c = db.rawQuery("SELECT media_path, thumb_path FROM " + table + where, args);
                    while (c.moveToNext()) {
                        if (!c.isNull(0)) {
                            files.add(c.getString(0));
                        }
                        if (!c.isNull(1)) {
                            files.add(c.getString(1));
                        }
                    }
                    c.close();
                    c = null;
                    db.execSQL("DELETE FROM " + table + where, args);
                } catch (Exception e) {
                    FileLog.e(e);
                    files.clear();
                } finally {
                    if (c != null) {
                        try {
                            c.close();
                        } catch (Exception ignore) {
                        }
                    }
                }
            }
            MgHistoryMedia.deleteAsync(files);
            if (onDone != null) {
                onDone.run();
            }
        });
    }
    // plus f20 end

    // hanako 2.01 begin: storage limit, shared copies, one-time sticker/GIF cleanup
    private static volatile long lastCapCheck;

    /** True when any row still points at this file (media or thumb). Off the UI thread. */
    public boolean isReferenced(String path) {
        final boolean[] found = {false};
        String[] args = {path, path};
        CursorBody body = c -> found[0] |= c.moveToFirst();
        readCursor("SELECT 1 FROM " + TBL_DELETED + " WHERE media_path=? OR thumb_path=? LIMIT 1", args, body);
        if (!found[0]) {
            readCursor("SELECT 1 FROM " + TBL_EDITED + " WHERE media_path=? OR thumb_path=? LIMIT 1", args, body);
        }
        return found[0];
    }

    private void forgetFile(android.database.sqlite.SQLiteDatabase db, String path, int note) {
        String[] a = {path};
        for (String t : new String[]{TBL_DELETED, TBL_EDITED}) {
            db.execSQL("UPDATE " + t + " SET media_path=NULL, media_note=" + note + " WHERE media_path=?", a);
            db.execSQL("UPDATE " + t + " SET thumb_path=NULL WHERE thumb_path=?", a);
        }
    }

    /**
     * Drops the oldest media copies while the folder is over the storage limit (the messages
     * themselves stay). At most every 5 minutes unless forced. Off the UI thread.
     */
    public void enforceMediaCap(boolean force) {
        long cap = MgDeletedRetention.getMediaCap();
        long now = System.currentTimeMillis();
        if (cap <= 0 || (!force && now - lastCapCheck < 5 * 60 * 1000L)) {
            return;
        }
        lastCapCheck = now;
        java.io.File[] files = MgHistoryMedia.getDir().listFiles();
        if (files == null) {
            return;
        }
        long total = 0;
        for (java.io.File f : files) {
            total += f.length();
        }
        if (total <= cap) {
            return;
        }
        final long target = cap - cap / 10;
        ArrayList<String> paths = new ArrayList<>();
        CursorBody collect = c -> {
            while (c.moveToNext()) {
                if (!c.isNull(0)) paths.add(c.getString(0));
                if (!c.isNull(1)) paths.add(c.getString(1));
            }
        };
        readCursor("SELECT media_path, thumb_path, when_ms FROM " + TBL_DELETED + " WHERE media_path IS NOT NULL"
                + " UNION ALL SELECT media_path, thumb_path, when_ms FROM " + TBL_EDITED + " WHERE media_path IS NOT NULL"
                + " ORDER BY when_ms ASC LIMIT 20000", new String[0], collect);
        ArrayList<String> drop = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        for (int i = 0; i < paths.size() && total > target; i++) {
            String p = paths.get(i);
            if (!seen.add(p)) {
                continue;
            }
            java.io.File f = new java.io.File(p);
            total -= f.length();
            drop.add(p);
        }
        if (drop.isEmpty()) {
            return;
        }
        synchronized (writeLock) {
            try {
                android.database.sqlite.SQLiteDatabase db = dbHelper.getWritableDatabase();
                db.beginTransaction();
                try {
                    for (int i = 0; i < drop.size(); i++) {
                        forgetFile(db, drop.get(i), MgDeletedRetention.NOTE_PRUNED);
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } catch (Exception e) {
                FileLog.e(e);
                return;
            }
        }
        MgHistoryMedia.deleteAsync(drop);
    }

    /**
     * Copies that could not be made (the file was never downloaded): the rows forget the path
     * and say why. Off the UI thread.
     */
    public void markNotDownloaded(ArrayList<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        synchronized (writeLock) {
            try {
                android.database.sqlite.SQLiteDatabase db = dbHelper.getWritableDatabase();
                db.beginTransaction();
                try {
                    for (int i = 0; i < paths.size(); i++) {
                        if (!new java.io.File(paths.get(i)).isFile()) {
                            forgetFile(db, paths.get(i), MgDeletedRetention.NOTE_NOT_DOWNLOADED);
                        }
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
    }

    /**
     * Messages of one chat (0 = all chats) whose media was not kept, counted by reason
     * (index = MgDeletedRetention.NOTE_*). Off the UI thread.
     */
    public int[] countNotKept(int account, long dialogId) {
        final int[] out = new int[MgDeletedRetention.NOTE_COUNT];
        String where = " WHERE account=? AND media_path IS NULL AND media_note>0" + (dialogId != 0 ? " AND dialog_id=?" : "")
                + " GROUP BY media_note";
        String[] args = dialogId != 0
                ? new String[]{Integer.toString(account), Long.toString(dialogId)}
                : new String[]{Integer.toString(account)};
        CursorBody body = c -> {
            while (c.moveToNext()) {
                int n = c.getInt(0);
                if (n > 0 && n < out.length) {
                    out[n] += c.getInt(1);
                }
            }
        };
        readCursor("SELECT media_note, COUNT(*) FROM " + TBL_DELETED + where, args, body);
        readCursor("SELECT media_note, COUNT(*) FROM " + TBL_EDITED + where, args, body);
        return out;
    }
    // hanako 2.01 end

    // hanako begin: retention (MgDeletedRetention), per-chat clear, revision delete, stats
    /**
     * Drops this dialog's copies that are past its retention period. Returns
     * the number of rows removed. Call off the UI thread.
     */
    public int pruneDialog(int account, long dialogId) {
        long cutoff = MgDeletedRetention.cutoffFor(account, dialogId, System.currentTimeMillis());
        if (cutoff <= 0) {
            return 0;
        }
        return deleteWhere(" WHERE account=? AND dialog_id=? AND when_ms<?",
                new String[]{Integer.toString(account), Long.toString(dialogId),
                        Long.toString(cutoff)});
    }

    /** Applies the retention rules to every saved chat of the account. Off the UI thread. */
    public void pruneByRetention(int account) {
        HashSet<Long> dialogs = new HashSet<>();
        String[] args = {Integer.toString(account)};
        CursorBody collect = c -> {
            while (c.moveToNext()) {
                dialogs.add(c.getLong(0));
            }
        };
        readCursor("SELECT DISTINCT dialog_id FROM " + TBL_DELETED + " WHERE account=?", args, collect);
        readCursor("SELECT DISTINCT dialog_id FROM " + TBL_EDITED + " WHERE account=?", args, collect);
        for (Long did : dialogs) {
            pruneDialog(account, did);
        }
    }

    /** Removes every saved copy (deleted and edits) of one chat, with its media. */
    public void clearDialog(int account, long dialogId, Runnable onDone) {
        Utilities.globalQueue.postRunnable(() -> {
            deleteWhere(" WHERE account=? AND dialog_id=?",
                    new String[]{Integer.toString(account), Long.toString(dialogId)});
            if (onDone != null) {
                onDone.run();
            }
        });
    }

    /** Removes one pre-edit version, identified by when it was saved. */
    public void forgetRevision(int account, long dialogId, int mid, long whenMs, Runnable onDone) {
        Utilities.globalQueue.postRunnable(() -> {
            deleteWhereIn(TBL_EDITED, " WHERE account=? AND dialog_id=? AND mid=? AND when_ms=?",
                    new String[]{Integer.toString(account), Long.toString(dialogId), Integer.toString(mid), Long.toString(whenMs)});
            if (onDone != null) {
                onDone.run();
            }
        });
    }

    /** {deleted rows, edited rows} for the account, or for one chat when dialogId != 0. Off the UI thread. */
    public int[] counts(int account, long dialogId) {
        int[] out = new int[2];
        String where = " WHERE account=?" + (dialogId != 0 ? " AND dialog_id=?" : "");
        String[] args = dialogId != 0
                ? new String[]{Integer.toString(account), Long.toString(dialogId)}
                : new String[]{Integer.toString(account)};
        readCursor("SELECT COUNT(*) FROM " + TBL_DELETED + where, args, c -> {
            if (c.moveToFirst()) {
                out[0] = c.getInt(0);
            }
        });
        readCursor("SELECT COUNT(*) FROM " + TBL_EDITED + where, args, c -> {
            if (c.moveToFirst()) {
                out[1] = c.getInt(0);
            }
        });
        return out;
    }

    /** {@link #counts} off the UI thread, result delivered on the UI thread. */
    public void countsAsync(int account, long dialogId, org.telegram.messenger.Utilities.Callback<int[]> onResult) {
        Utilities.globalQueue.postRunnable(() -> {
            int[] c = counts(account, dialogId);
            org.telegram.messenger.AndroidUtilities.runOnUIThread(() -> onResult.run(c));
        });
    }

    /** Deletes matching rows from both tables and their media files. */
    private int deleteWhere(String where, String[] args) {
        return deleteWhereIn(TBL_DELETED, where, args) + deleteWhereIn(TBL_EDITED, where, args);
    }

    private int deleteWhereIn(String table, String where, String[] args) {
        ArrayList<String> files = new ArrayList<>();
        int removed = 0;
        synchronized (writeLock) {
            Cursor c = null;
            try {
                android.database.sqlite.SQLiteDatabase db = dbHelper.getWritableDatabase();
                c = db.rawQuery("SELECT media_path, thumb_path FROM " + table + where, args);
                while (c.moveToNext()) {
                    if (!c.isNull(0)) {
                        files.add(c.getString(0));
                    }
                    if (!c.isNull(1)) {
                        files.add(c.getString(1));
                    }
                }
                c.close();
                c = null;
                removed = db.delete(table, where.replaceFirst("^ WHERE ", ""), args);
                if (removed > 0) {
                    clearAllCaches();
                }
            } catch (Exception e) {
                FileLog.e(e);
                files.clear();
            } finally {
                if (c != null) {
                    try {
                        c.close();
                    } catch (Exception ignore) {
                    }
                }
            }
        }
        MgHistoryMedia.deleteAsync(files);
        return removed;
    }
    // hanako end

    public void clearAll() {
        synchronized (writeLock) {
            try {
                android.database.sqlite.SQLiteDatabase db = dbHelper.getWritableDatabase();
                db.delete(TBL_DELETED, null, null);
                db.delete(TBL_EDITED, null, null);
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
        clearAllCaches();
        MgHistoryMedia.deleteAllAsync();
    }

    private void invalidateDialogCache(int account, long dialogId) {
        if (!PlusUtil.validAccount(account)) {
            return;
        }
        synchronized (cacheLock) {
            if (deletedCache[account] != null) deletedCache[account].remove(dialogId);
            if (deletedWhenCache[account] != null) deletedWhenCache[account].remove(dialogId);
            if (editedMidsCache[account] != null) editedMidsCache[account].remove(dialogId);
        }
    }

    private void clearAllCaches() {
        synchronized (cacheLock) {
            for (int i = 0; i < UserConfig.MAX_ACCOUNT_COUNT; i++) {
                if (deletedCache[i] != null) deletedCache[i].clear();
                if (deletedWhenCache[i] != null) deletedWhenCache[i].clear();
                if (editedMidsCache[i] != null) editedMidsCache[i].clear();
            }
        }
    }

    private List<Entry> getDeletedCached(int account, long dialogId) {
        if (!PlusUtil.validAccount(account) || dialogId == 0) {
            return Collections.emptyList();
        }
        synchronized (cacheLock) {
            if (deletedCache[account] != null) {
                List<Entry> cached = deletedCache[account].get(dialogId);
                if (cached != null) {
                    return cached;
                }
            }
        }
        pruneDialog(account, dialogId);
        List<Entry> loaded = Collections.unmodifiableList(getDeletedEntries(account, dialogId));
        SparseArray<Long> whenMap = new SparseArray<>(loaded.size());
        for (int i = 0; i < loaded.size(); i++) {
            Entry e = loaded.get(i);
            if (e != null) {
                whenMap.put(e.mid, e.whenMs);
            }
        }
        synchronized (cacheLock) {
            if (deletedCache[account] == null) {
                deletedCache[account] = new LongSparseArray<>();
            }
            if (deletedWhenCache[account] == null) {
                deletedWhenCache[account] = new LongSparseArray<>();
            }
            deletedCache[account].put(dialogId, loaded);
            deletedWhenCache[account].put(dialogId, whenMap);
        }
        return loaded;
    }

    private Set<Integer> getEditedCached(int account, long dialogId) {
        if (!PlusUtil.validAccount(account) || dialogId == 0) {
            return Collections.emptySet();
        }
        synchronized (cacheLock) {
            if (editedMidsCache[account] != null) {
                Set<Integer> cached = editedMidsCache[account].get(dialogId);
                if (cached != null) {
                    return cached;
                }
            }
        }
        Set<Integer> loaded = Collections.unmodifiableSet(getMidsForDialog(account, dialogId, true));
        synchronized (cacheLock) {
            if (editedMidsCache[account] == null) {
                editedMidsCache[account] = new LongSparseArray<>();
            }
            editedMidsCache[account].put(dialogId, loaded);
        }
        return loaded;
    }

    public boolean isDeletedCached(int account, long dialogId, int mid) {
        return deletedWhenMsIfGhost(account, dialogId, mid) > 0;
    }

    public boolean isEditedCached(int account, long dialogId, int mid) {
        return mid != 0 && PlusUtil.validAccount(account) && UserConfig.getInstance(account).mg.savedMessagesHistory
                && getEditedCached(account, dialogId).contains(mid);
    }

    public long deletedWhenMsIfGhost(int account, long dialogId, int mid) {
        if (mid == 0 || !PlusUtil.validAccount(account) || !UserConfig.getInstance(account).mg.savedMessagesHistory) {
            return 0L;
        }
        getDeletedCached(account, dialogId);
        synchronized (cacheLock) {
            if (deletedWhenCache[account] == null) {
                return 0L;
            }
            SparseArray<Long> map = deletedWhenCache[account].get(dialogId);
            Long when = map != null ? map.get(mid) : null;
            return when != null ? when : 0L;
        }
    }

    public boolean hasArchivedDeleted(int account, long dialogId) {
        return !getDeletedCached(account, dialogId).isEmpty();
    }

    public void addLiveGhost(int account, long dialogId, TLRPC.Message msg, long whenMs) {
        if (msg == null || !PlusUtil.validAccount(account)) {
            return;
        }
        synchronized (cacheLock) {
            if (deletedWhenCache[account] == null) {
                deletedWhenCache[account] = new LongSparseArray<>();
            }
            SparseArray<Long> map = deletedWhenCache[account].get(dialogId);
            if (map != null) {
                map.put(msg.id, whenMs);
            }
            if (deletedCache[account] != null) {
                deletedCache[account].remove(dialogId);
            }
        }
    }

    public void addLiveEdited(int account, long dialogId, int mid) {
        if (mid == 0 || !PlusUtil.validAccount(account)) {
            return;
        }
        synchronized (cacheLock) {
            if (editedMidsCache[account] != null) {
                Set<Integer> old = editedMidsCache[account].get(dialogId);
                if (old != null && !old.contains(mid)) {
                    HashSet<Integer> next = new HashSet<>(old);
                    next.add(mid);
                    editedMidsCache[account].put(dialogId, Collections.unmodifiableSet(next));
                }
            }
        }
    }

    /**
     * Merges archived deleted ghost messages directly into {@code res.messages} on the
     * loader thread before {@link MessageObject} construction and UI dispatch, so chats and
     * topics render deleted bubbles on frame 1 with zero flicker.
     */
    public void mergeIntoLoadedMessages(int account, long dialogId, long threadMessageId,
                                        int mode, int loadType, int offsetDate, int maxId, int count, int unreadCount,
                                        boolean isCache, boolean isEnd,
                                        TLRPC.messages_Messages res, androidx.collection.LongSparseArray<TLRPC.User> usersDict,
                                        androidx.collection.LongSparseArray<TLRPC.Chat> chatsDict, MessagesStorage storage) {
        if (mode != 0 || res == null || !PlusUtil.validAccount(account)
                || !UserConfig.getInstance(account).mg.savedMessagesHistory
                || DialogObject.isEncryptedDialog(dialogId)) {
            return;
        }
        List<Entry> entries = getDeletedCached(account, dialogId);
        if (entries.isEmpty()) {
            return;
        }
        final int origSize = res.messages.size();
        int pageMinPosId = Integer.MAX_VALUE;
        int pageMaxPosId = 0;
        HashSet<Integer> present = new HashSet<>(origSize);
        for (int i = 0; i < origSize; i++) {
            TLRPC.Message m = res.messages.get(i);
            if (m != null) {
                present.add(m.id);
                if (m.id > 0) {
                    if (m.id < pageMinPosId) pageMinPosId = m.id;
                    if (m.id > pageMaxPosId) pageMaxPosId = m.id;
                }
            }
        }
        final int lowerExclusive;
        final int upperExclusive;
        final boolean startReached = isEnd || (!isCache && (loadType == 0 || loadType == 2) && origSize < count);
        if (origSize == 0) {
            if (loadType == 0) {
                lowerExclusive = 0;
                upperExclusive = maxId > 0 ? maxId : Integer.MAX_VALUE;
            } else if (loadType == 1) {
                lowerExclusive = Math.max(0, maxId);
                upperExclusive = Integer.MAX_VALUE;
            } else if (loadType == 2) {
                lowerExclusive = 0;
                upperExclusive = maxId > 0 ? maxId : Integer.MAX_VALUE;
            } else {
                return;
            }
        } else if (loadType == 1) {
            lowerExclusive = Math.max(0, maxId);
            boolean bottomReached = !isCache && origSize < count;
            upperExclusive = bottomReached ? Integer.MAX_VALUE : (pageMaxPosId > 0 ? pageMaxPosId : 0);
        } else if (loadType == 2) {
            boolean unreadCapped = maxId > 0 || (unreadCount > 0 && count > 0 && unreadCount >= count);
            upperExclusive = unreadCapped ? (pageMaxPosId > 0 ? pageMaxPosId : 0) : Integer.MAX_VALUE;
            lowerExclusive = startReached ? 0 : (pageMinPosId < Integer.MAX_VALUE ? pageMinPosId : 0);
        } else if (loadType == 3 || loadType == 4) {
            upperExclusive = pageMaxPosId > 0 ? pageMaxPosId : 0;
            lowerExclusive = isEnd ? 0 : (pageMinPosId < Integer.MAX_VALUE ? pageMinPosId : 0);
        } else {
            upperExclusive = maxId > 0 ? maxId : Integer.MAX_VALUE;
            lowerExclusive = startReached ? 0 : (pageMinPosId < Integer.MAX_VALUE ? pageMinPosId : 0);
        }
        if (upperExclusive <= lowerExclusive) {
            return;
        }
        ArrayList<TLRPC.Message> added = null;
        for (int i = 0, n = entries.size(); i < n; i++) {
            Entry e = entries.get(i);
            TLRPC.Message m = e != null ? e.message : null;
            if (m == null || m.id <= 0) {
                continue;
            }
            if (m.id >= upperExclusive) {
                continue;
            }
            if (m.id <= lowerExclusive) {
                break;
            }
            if (present.contains(m.id) || isExcluded(account, dialogId, m)) {
                continue;
            }
            if (threadMessageId != 0) {
                boolean matchTopic = m.id == threadMessageId || (m.reply_to != null
                        && (m.reply_to.reply_to_top_id == threadMessageId || m.reply_to.reply_to_msg_id == threadMessageId));
                if (!matchTopic) {
                    continue;
                }
            }
            if (added == null) {
                added = new ArrayList<>();
            }
            added.add(m);
            if (added.size() >= 250) {
                break;
            }
        }
        if (added == null || added.isEmpty()) {
            return;
        }
        resolvePeers(account, added, res, usersDict, chatsDict, storage);
        added.sort((a, b) -> Integer.compare(b.id, a.id));
        ArrayList<TLRPC.Message> merged = new ArrayList<>(origSize + added.size());
        int ai = 0;
        for (int i = 0; i < origSize; i++) {
            TLRPC.Message orig = res.messages.get(i);
            if (orig != null && orig.id > 0) {
                while (ai < added.size() && added.get(ai).id > orig.id) {
                    merged.add(added.get(ai++));
                }
            }
            merged.add(orig);
        }
        while (ai < added.size()) {
            merged.add(added.get(ai++));
        }
        res.messages.clear();
        res.messages.addAll(merged);
    }

    public void loadOfflineArchive(int account, long dialogId, long threadMessageId, MessagesStorage storage,
                                   org.telegram.messenger.Utilities.Callback2<TLRPC.messages_Messages, ArrayList<MessageObject>> onLoaded) {
        Utilities.globalQueue.postRunnable(() -> {
            TLRPC.TL_messages_messages res = new TLRPC.TL_messages_messages();
            ArrayList<MessageObject> objects = new ArrayList<>();
            if (PlusUtil.validAccount(account) && dialogId != 0 && !DialogObject.isEncryptedDialog(dialogId)) {
                List<Entry> entries = getDeletedCached(account, dialogId);
                androidx.collection.LongSparseArray<TLRPC.User> usersDict = new androidx.collection.LongSparseArray<>();
                androidx.collection.LongSparseArray<TLRPC.Chat> chatsDict = new androidx.collection.LongSparseArray<>();
                for (int i = 0, n = entries.size(); i < n; i++) {
                    Entry e = entries.get(i);
                    TLRPC.Message m = e != null ? e.message : null;
                    if (m == null || m.id <= 0 || isExcluded(account, dialogId, m)) {
                        continue;
                    }
                    if (threadMessageId != 0) {
                        boolean matchTopic = m.id == threadMessageId || (m.reply_to != null
                                && (m.reply_to.reply_to_top_id == threadMessageId || m.reply_to.reply_to_msg_id == threadMessageId));
                        if (!matchTopic) {
                            continue;
                        }
                    }
                    res.messages.add(m);
                    if (res.messages.size() >= 500) {
                        break;
                    }
                }
                if (!res.messages.isEmpty()) {
                    resolvePeers(account, res.messages, res, usersDict, chatsDict, storage);
                    for (int i = 0; i < res.messages.size(); i++) {
                        TLRPC.Message m = res.messages.get(i);
                        m.dialog_id = dialogId;
                        MessageObject mo = new MessageObject(account, m, usersDict, chatsDict, true, false, false);
                        long whenMs = deletedWhenMsIfGhost(account, dialogId, m.id);
                        if (whenMs > 0) {
                            mo.mgDeletedGhost = true;
                            mo.mgDeletedWhenMs = whenMs;
                            PlusDeletedReactions.onGhost(mo);
                        }
                        objects.add(mo);
                    }
                    org.telegram.messenger.FileLoader.getInstance(account).checkMediaExistance(objects);
                }
            }
            org.telegram.messenger.AndroidUtilities.runOnUIThread(() -> {
                if (onLoaded != null) {
                    onLoaded.run(res, objects);
                }
            });
        });
    }

    private static void resolvePeers(int account, List<TLRPC.Message> msgs, TLRPC.messages_Messages res,
                                     androidx.collection.LongSparseArray<TLRPC.User> usersDict, androidx.collection.LongSparseArray<TLRPC.Chat> chatsDict,
                                     MessagesStorage storage) {
        HashSet<Long> needUsers = new HashSet<>();
        HashSet<Long> needChats = new HashSet<>();
        MessagesController mc = MessagesController.getInstance(account);
        for (int i = 0, n = msgs.size(); i < n; i++) {
            TLRPC.Message m = msgs.get(i);
            collectOnePeer(mc, MessageObject.getPeerId(m.from_id), usersDict, chatsDict, res, needUsers, needChats);
            if (m.fwd_from != null) {
                collectOnePeer(mc, MessageObject.getPeerId(m.fwd_from.from_id), usersDict, chatsDict, res, needUsers, needChats);
                collectOnePeer(mc, MessageObject.getPeerId(m.fwd_from.saved_from_peer), usersDict, chatsDict, res, needUsers, needChats);
            }
            if (m.via_bot_id != 0) {
                collectOnePeer(mc, m.via_bot_id, usersDict, chatsDict, res, needUsers, needChats);
            }
        }
        if (storage == null || (needUsers.isEmpty() && needChats.isEmpty())) {
            return;
        }
        final ArrayList<TLRPC.User> dbUsers = new ArrayList<>();
        final ArrayList<TLRPC.Chat> dbChats = new ArrayList<>();
        CountDownLatch latch = new CountDownLatch(1);
        storage.getStorageQueue().postRunnable(() -> {
            try {
                if (!needUsers.isEmpty()) {
                    storage.getUsersInternal(needUsers, dbUsers);
                }
                if (!needChats.isEmpty()) {
                    storage.getChatsInternal(android.text.TextUtils.join(",", needChats), dbChats);
                }
            } catch (Exception e) {
                FileLog.e(e);
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(150, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignore) {
            Thread.currentThread().interrupt();
        }
        for (int i = 0; i < dbUsers.size(); i++) {
            TLRPC.User u = dbUsers.get(i);
            if (u != null && usersDict.get(u.id) == null) {
                usersDict.put(u.id, u);
                res.users.add(u);
            }
        }
        for (int i = 0; i < dbChats.size(); i++) {
            TLRPC.Chat c = dbChats.get(i);
            if (c != null && chatsDict.get(c.id) == null) {
                chatsDict.put(c.id, c);
                res.chats.add(c);
            }
        }
    }

    private static void collectOnePeer(MessagesController mc, long peerId,
                                       androidx.collection.LongSparseArray<TLRPC.User> usersDict, androidx.collection.LongSparseArray<TLRPC.Chat> chatsDict,
                                       TLRPC.messages_Messages res, Set<Long> needUsers, Set<Long> needChats) {
        if (peerId > 0) {
            if (usersDict.get(peerId) == null) {
                TLRPC.User u = mc.getUser(peerId);
                if (u != null) {
                    usersDict.put(u.id, u);
                    res.users.add(u);
                } else {
                    needUsers.add(peerId);
                }
            }
        } else if (peerId < 0) {
            long chatId = -peerId;
            if (chatsDict.get(chatId) == null) {
                TLRPC.Chat c = mc.getChat(chatId);
                if (c != null) {
                    chatsDict.put(c.id, c);
                    res.chats.add(c);
                } else {
                    needChats.add(chatId);
                }
            }
        }
    }

    /**
     * Snapshots all cached messages of a dialog on the serial storageQueue right before
     * server removal / ToS ban / wipe deletes {@code messages_v2}. Ensures Vanished chats
     * can open locally in full offline read-only mode.
     */
    public int archiveDialogSnapshotSync(int account, long dialogId, MessagesStorage storage) {
        if (storage == null || !PlusUtil.validAccount(account) || dialogId == 0
                || DialogObject.isEncryptedDialog(dialogId)
                || !UserConfig.getInstance(account).mg.savedMessagesHistory
                || !MgDeletedRetention.shouldSave(account, dialogId)) {
            return 0;
        }
        SQLiteCursor cursor = null;
        ArrayList<Pending> rows = new ArrayList<>();
        try {
            cursor = storage.getDatabase().queryFinalized(String.format(Locale.US,
                    "SELECT data FROM messages_v2 WHERE uid = %d AND mid > 0 ORDER BY mid DESC LIMIT %d",
                    dialogId, MAX_PER_DIALOG));
            long now = System.currentTimeMillis();
            while (cursor.next()) {
                byte[] bytes = cursor.byteArrayValue(0);
                TLRPC.Message message = deserialize(bytes);
                if (message == null || isExcluded(account, dialogId, message)) {
                    continue;
                }
                final int keep = MgDeletedRetention.keepFor(account, dialogId, MgDeletedRetention.senderOf(dialogId, message));
                if (!MgDeletedRetention.keepsMessage(keep, message)) {
                    continue;
                }
                int note = MgHistoryMedia.hasSavableMedia(message)
                        ? MgDeletedRetention.mediaNote(account, dialogId, message, keep) : MgDeletedRetention.NOTE_KEPT;
                MgHistoryMedia.Plan plan = note == MgDeletedRetention.NOTE_KEPT
                        ? MgHistoryMedia.plan(account, dialogId, message, "v" + now) : null;
                rows.add(makePending(account, dialogId, message, bytes, now, plan, true, note));
            }
        } catch (Exception e) {
            FileLog.e(e);
        } finally {
            if (cursor != null) {
                cursor.dispose();
            }
        }
        if (!rows.isEmpty()) {
            storeBatch(account, TBL_DELETED, rows);
        }
        return rows.size();
    }
}
