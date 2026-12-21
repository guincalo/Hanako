package it.belloworld.mercurygram;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.LongSparseArray;
import android.util.SparseArray;
import android.util.SparseBooleanArray;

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

import java.io.File;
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
    // A replacement login gets a fresh cache. Loads already in flight
    // cannot populate the new owner's cache.
    private static final class Cache {
        final long owner;
        final LongSparseArray<List<Entry>> deleted = new LongSparseArray<>();
        final LongSparseArray<SparseArray<Long>> when = new LongSparseArray<>();
        final LongSparseArray<Set<Integer>> edited = new LongSparseArray<>();

        Cache(long owner) {
            this.owner = owner;
        }
    }

    private final Cache[] caches = new Cache[UserConfig.MAX_ACCOUNT_COUNT];

    private Cache cacheFor(int account) {
        long owner = PlusUtil.archiveOwner(account);
        if (owner == PlusUtil.NO_OWNER) return null;
        synchronized (cacheLock) {
            if (caches[account] == null || caches[account].owner != owner) {
                caches[account] = new Cache(owner);
            }
            return caches[account];
        }
    }

    public static class Entry {
        public final int kind;
        public final long dialogId;
        public final int mid;
        public final long whenMs;
        public final TLRPC.Message message;
        /** Saved copy of the media / video thumbnail, or null (may no longer exist). */
        public final String mediaPath;
        public final String thumbPath;
        // For the display cache, keep the original blob rather than a mutable message.
        private final byte[] snapshot;
        private final int snapshotId, replyToTopId, replyToId;

        Entry(int kind, long dialogId, int mid, long whenMs, TLRPC.Message message, String mediaPath, String thumbPath) {
            this(kind, dialogId, mid, whenMs, message, mediaPath, thumbPath, null);
        }

        private Entry(int kind, long dialogId, int mid, long whenMs, TLRPC.Message message, String mediaPath, String thumbPath, byte[] snapshot) {
            this.kind = kind;
            this.dialogId = dialogId;
            this.mid = mid;
            this.whenMs = whenMs;
            if (message != null) message.id = mid; // The SQLite row key is authoritative.
            this.message = snapshot == null ? message : null;
            this.mediaPath = mediaPath;
            this.thumbPath = thumbPath;
            this.snapshot = snapshot;
            snapshotId = snapshot == null ? 0 : message.id;
            TLRPC.MessageReplyHeader reply = snapshot == null ? null : message.reply_to;
            replyToTopId = reply == null ? 0 : reply.reply_to_top_id;
            replyToId = reply == null ? 0 : reply.reply_to_msg_id;
        }

        // Reuse the header from the validated snapshot, without retaining its mutable message.
        private boolean matchesArchiveThread(long threadMessageId) {
            return threadMessageId == 0 || snapshotId == threadMessageId
                    || replyToTopId == threadMessageId || replyToId == threadMessageId;
        }

        private TLRPC.Message newDisplayMessage() {
            TLRPC.Message copy = deserialize(snapshot);
            if (copy != null) {
                copy.id = mid;
                MgHistoryMedia.apply(copy, mediaPath, thumbPath);
            }
            return copy;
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
            super(ApplicationLoader.applicationContext, DB_NAME, null, DB_VERSION, HanakoLegacyArchive.PRESERVE_DAMAGED_ARCHIVE);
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

    /** {@link #isExcluded(long, TLRPC.Message)} plus the service-message exclusion. */
    public static boolean isExcluded(int account, long dialogId, TLRPC.Message message) {
        return isExcluded(dialogId, message) || MgDeletedRetention.skipMessage(account, dialogId, message);
    }

    /** Shared archive decision for persistent snapshots and live deleted rows. */
    public static int keepMaskForArchive(int account, long dialogId, TLRPC.Message message) {
        if (!UserConfig.getInstance(account).mg.savedMessagesHistory
                || isExcluded(account, dialogId, message) || !MgDeletedRetention.shouldSave(account, dialogId)) {
            return 0;
        }
        int keep = MgDeletedRetention.keepFor(account, dialogId, MgDeletedRetention.senderOf(dialogId, message));
        return MgDeletedRetention.keepsMessage(keep, message) ? keep : 0;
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

    static TLRPC.Message deserialize(byte[] bytes) {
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

    /** The old row can be Telegram's optimistic edit draft, with the original in its rollback data. */
    private static TLRPC.Message deserializeBeforeLocalEdit(byte[] bytes, long userId) {
        if (bytes == null) return null;
        NativeByteBuffer row = null;
        try {
            row = new NativeByteBuffer(bytes.length);
            row.writeBytes(bytes);
            row.buffer.rewind();
            TLRPC.Message old = TLRPC.Message.TLdeserialize(row, row.readInt32(true), true);
            old.send_state = MessageObject.MESSAGE_SEND_STATE_EDITING;
            old.readAttachPath(row, userId);
            String previous = old.params != null ? old.params.get("prevMedia") : null;
            if (previous == null) return null;
            SerializedData rollback = new SerializedData(android.util.Base64.decode(previous, android.util.Base64.DEFAULT));
            try {
                old.media = TLRPC.MessageMedia.TLdeserialize(rollback, rollback.readInt32(true), true);
                old.message = rollback.readString(true);
                old.attachPath = rollback.readString(true);
                int count = rollback.readInt32(true);
                if (count < 0 || count > rollback.remaining() / 4) return null;
                old.entities = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    old.entities.add(TLRPC.MessageEntity.TLdeserialize(rollback, rollback.readInt32(true), true));
                }
                old.flags |= TLRPC.MESSAGE_FLAG_HAS_MEDIA;
                if (count == 0) old.flags &= ~TLRPC.MESSAGE_FLAG_HAS_ENTITIES;
                else old.flags |= TLRPC.MESSAGE_FLAG_HAS_ENTITIES;
                old.send_state = MessageObject.MESSAGE_SEND_STATE_SENT;
                old.params = null;
                return old;
            } finally {
                rollback.cleanup();
            }
        } catch (Exception e) {
            // A malformed local rollback must not turn a draft into an archived revision.
            return null;
        } finally {
            if (row != null) row.reuse();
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
        if (!(mids instanceof RemoteDeletes)) return;
        RemoteDeletes event = (RemoteDeletes) mids;
        if (event.belongsTo(account)) archive(account, event.owner, dialogId, mids, true, null);
    }

    /** Tags only a server delete batch. All observers receive the same list, even after a UI delay. */
    public static final class RemoteDeletes extends ArrayList<Integer> {
        private final long owner;
        private final int account;

        public RemoteDeletes(int account) {
            this.account = account;
            owner = UserConfig.getInstance(account).mg.savedMessagesHistory ? PlusUtil.archiveOwner(account) : PlusUtil.NO_OWNER;
        }

        public boolean belongsTo(int account) {
            return this.account == account && PlusUtil.ownsArchive(account, owner);
        }
    }

    public void storeEditedMessages(int account, long dialogId, ArrayList<MessageObject> edits) {
        TLRPC.TL_messages_messages batch = new TLRPC.TL_messages_messages();
        // Catch-up can deliver several revisions of the same message in one update array.
        // Queue each repeated ID after the preceding replacement, not before the whole batch.
        SparseBooleanArray queued = edits.size() > 1 && UserConfig.getInstance(account).mg.savedMessagesHistory
                && MgDeletedRetention.shouldSave(account, dialogId) ? new SparseBooleanArray() : null;
        for (int i = 0; i < edits.size(); i++) {
            TLRPC.Message message = edits.get(i).messageOwner;
            if (queued != null) {
                if (queued.get(message.id)) {
                    storeEditBatch(account, dialogId, batch);
                    batch = new TLRPC.TL_messages_messages();
                    queued.clear();
                }
                queued.put(message.id, true);
            }
            batch.messages.add(message);
        }
        storeEditBatch(account, dialogId, batch);
    }

    private void storeEditBatch(int account, long dialogId, TLRPC.TL_messages_messages batch) {
        archiveEditsBefore(account, dialogId, batch.messages);
        MessagesStorage.getInstance(account).putMessages(batch, dialogId, -2, 0, false, 0, 0);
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
        archive(account, PlusUtil.archiveOwner(account), dialogId, mids, false, replacements);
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

    private static Pending makePending(long owner, long uid, TLRPC.Message message, byte[] bytes,
                                       long now, MgHistoryMedia.Plan plan, boolean runPlan, int note) {
        ContentValues cv = new ContentValues();
        cv.put("account", owner);
        cv.put("dialog_id", uid);
        cv.put("mid", message.id);
        cv.put("data", bytes);
        cv.put("when_ms", now);
        if (note != MgDeletedRetention.NOTE_KEPT) {
            cv.put("media_note", note);
        }
        if (plan != null) {
            cv.put("media_path", plan.mediaPath);
            if (plan.thumbPath != null && (runPlan || new File(plan.thumbPath).isFile())) {
                cv.put("thumb_path", plan.thumbPath);
            }
        }
        return new Pending(uid, cv, runPlan ? plan : null);
    }

    // Stock can cache a thread row without a main-history row. Prefer the latter;
    // if only topic copies exist, use the most recently inserted one, once.
    static String archiveQuery(long dialogId, String ids) {
        String filter = " WHERE mid IN(" + ids + ") AND ";
        String scope = "uid = " + dialogId;
        // Match Telegram's separate scopes for peerless deletes in its two caches.
        return "SELECT uid, data, send_state, mid FROM messages_v2" + filter + (dialogId != 0 ? scope : "is_channel = 0")
                + " UNION ALL SELECT uid, data, send_state, mid FROM messages_topics t" + filter + (dialogId != 0 ? scope : "uid > 0")
                + " AND NOT EXISTS (SELECT 1 FROM messages_v2 m WHERE m.mid=t.mid AND m.uid=t.uid)"
                + " AND t.rowid=(SELECT MAX(x.rowid) FROM messages_topics x WHERE x.mid=t.mid AND x.uid=t.uid)";
    }

    /**
     * @param replacements for edits, the new versions by mid: the old media is
     *                     only copied when the edit replaces it (otherwise the
     *                     current message still references the same file).
     */
    private void archive(int account, long owner, long dialogId, ArrayList<Integer> mids, boolean deleted,
                         SparseArray<TLRPC.Message> replacements) {
        if (!UserConfig.getInstance(account).mg.savedMessagesHistory || mids == null || mids.isEmpty()
                || DialogObject.isEncryptedDialog(dialogId)) {
            return;
        }
        final ArrayList<Integer> midsCopy = new ArrayList<>(mids);
        final MessagesStorage storage = MessagesStorage.getInstance(account);
        storage.getStorageQueue().postRunnable(() -> {
            if (!PlusUtil.ownsArchive(account, owner)) return;
            SQLiteCursor cursor = null;
            ArrayList<Pending> rows = new ArrayList<>();
            try {
                String ids = android.text.TextUtils.join(",", midsCopy);
                cursor = storage.getDatabase().queryFinalized(archiveQuery(dialogId, ids));
                long now = System.currentTimeMillis();
                while (cursor.next()) {
                    long uid = cursor.longValue(0);
                    byte[] bytes = cursor.byteArrayValue(1);
                    final boolean optimisticEdit = !deleted && cursor.intValue(2) == MessageObject.MESSAGE_SEND_STATE_EDITING;
                    TLRPC.Message message = optimisticEdit
                            ? deserializeBeforeLocalEdit(bytes, UserConfig.getInstance(account).getClientUserId())
                            : deserialize(bytes);
                    int mid = cursor.intValue(3);
                    if (message == null || message instanceof TLRPC.TL_messageEmpty || mid <= 0) continue;
                    message.id = mid; // An acknowledged row can still contain its temporary ID.
                    if (optimisticEdit) {
                        bytes = serialize(message);
                        if (bytes == null) continue;
                    }
                    final int keep = keepMaskForArchive(account, uid, message);
                    if (keep == 0) continue;
                    MgHistoryMedia.Plan plan = null;
                    // hanako 2.01: media rules; a message whose media is not kept says why
                    int note = MgHistoryMedia.hasSavableMedia(message)
                            ? MgDeletedRetention.mediaNote(account, uid, message, keep) : MgDeletedRetention.NOTE_KEPT;
                    if (note != MgDeletedRetention.NOTE_KEPT) {
                        // keep the text only
                    } else if (deleted) {
                        plan = MgHistoryMedia.plan(account, owner, uid, message, "d" + now);
                    } else {
                        TLRPC.Message replacement = replacements != null ? replacements.get(message.id) : null;
                        if (replacement == null || !MgHistoryMedia.sameMedia(message, replacement)) {
                            plan = MgHistoryMedia.plan(account, owner, uid, message, "e" + now);
                        }
                    }
                    rows.add(makePending(owner, uid, message, bytes, now, plan, true, note));
                }
            } catch (Exception e) {
                FileLog.e(e);
            } finally {
                if (cursor != null) {
                    cursor.dispose();
                }
            }
            storeBatch(account, owner, deleted ? TBL_DELETED : TBL_EDITED, rows);
        });
    }

    private static boolean canArchiveExpiring(int account, long owner, long dialogId, TLRPC.Message message) {
        if (!PlusUtil.ownsArchive(account, owner) || !UserConfig.getInstance(account).mg.savedMessagesHistory
                || isExcluded(account, dialogId, message) || !MgHistoryMedia.hasSavableMedia(message)
                || !MgDeletedRetention.shouldSave(account, dialogId)) {
            return false;
        }
        int keep = MgDeletedRetention.keepFor(account, dialogId, MgDeletedRetention.senderOf(dialogId, message));
        return MgDeletedRetention.mediaNote(account, dialogId, message, keep) == MgDeletedRetention.NOTE_KEPT;
    }

    /** Runs on the storage queue just before expiry. No text-only fallback for this media-only event. */
    public void archiveExpiringSync(int account, long owner, long dialogId, TLRPC.Message message) {
        try {
            if (!canArchiveExpiring(account, owner, dialogId, message)) return;
            byte[] bytes = serialize(message);
            if (bytes == null) return;
            long now = System.currentTimeMillis();
            MgHistoryMedia.Plan plan = MgHistoryMedia.plan(account, owner, dialogId, message, "x" + now);
            // Never reuse or clean up a previous entry on a timestamp collision.
            if (plan == null || new File(plan.mediaPath).exists()
                    || (plan.thumbPath != null && new File(plan.thumbPath).exists())
                    || !MgHistoryMedia.runCopy(plan)) return;
            boolean saved = false;
            try {
                if (!canArchiveExpiring(account, owner, dialogId, message)) return;
                ArrayList<Pending> rows = new ArrayList<>(1);
                rows.add(makePending(owner, dialogId, message, bytes, now, plan, false, MgDeletedRetention.NOTE_KEPT));
                saved = storeBatch(account, owner, TBL_EDITED, rows);
            } finally {
                if (!saved) MgHistoryMedia.deleteAsync(java.util.Arrays.asList(plan.mediaPath, plan.thumbPath));
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    /**
     * Inserts all rows of one archive call in a single transaction and prunes
     * each touched dialog once, then hands the media copies (for rows that were
     * actually inserted) and the files of pruned rows to MgHistoryMedia's queue.
     */
    private boolean storeBatch(int account, long owner, String table, ArrayList<Pending> rows) {
        if (rows == null || rows.isEmpty()) return false;
        boolean inserted = false;
        ArrayList<MgHistoryMedia.Plan> toCopy = new ArrayList<>();
        ArrayList<String> toDelete = new ArrayList<>();
        synchronized (writeLock) {
            if (!PlusUtil.ownsArchive(account, owner)) return false;
            try {
                android.database.sqlite.SQLiteDatabase db = dbHelper.getWritableDatabase();
                db.beginTransaction();
                try {
                    HashSet<Long> dialogs = new HashSet<>();
                    for (int i = 0; i < rows.size(); i++) {
                        Pending p = rows.get(i);
                        long rowId = db.insertWithOnConflict(table, null, p.cv,
                                android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE);
                        if (rowId != -1) {
                            inserted = true;
                            if (p.plan != null) toCopy.add(p.plan);
                        }
                        dialogs.add(p.dialogId);
                    }
                    for (Long did : dialogs) {
                        prune(db, table, owner, did, toDelete);
                    }
                    db.setTransactionSuccessful();
                    for (Long did : dialogs) {
                        invalidateDialogCache(owner, did);
                    }
                } finally {
                    db.endTransaction();
                }
            } catch (Exception e) {
                FileLog.e(e);
                return false;
            }
        }
        MgHistoryMedia.copyAsync(toCopy);
        MgHistoryMedia.deleteAsync(toDelete);
        return inserted;
    }

    private static void prune(android.database.sqlite.SQLiteDatabase db, String table, long owner, long dialogId,
                              ArrayList<String> filesOut) {
        // Walk the dialog index past the newest entries instead of materializing all retained rowids.
        // A whole batch can have the same timestamp; keep the same rows for file cleanup and deletion.
        String where = " WHERE rowid IN (SELECT rowid FROM " + table
                + " WHERE account=? AND dialog_id=? ORDER BY when_ms DESC, rowid DESC LIMIT -1 OFFSET " + MAX_PER_DIALOG + ")";
        String[] args = {Long.toString(owner), Long.toString(dialogId)};
        try (Cursor c = db.rawQuery("SELECT media_path, thumb_path FROM " + table + where, args)) {
            if (!c.moveToFirst()) return;
            do {
                if (!c.isNull(0)) filesOut.add(c.getString(0));
                if (!c.isNull(1)) filesOut.add(c.getString(1));
            } while (c.moveToNext());
        }
        db.execSQL("DELETE FROM " + table + where, args);
    }

    /** All saved entries (deleted + pre-edit) for a dialog, newest first. */
    public List<Entry> getEntries(int account, long dialogId) {
        return loadEntries(PlusUtil.archiveOwner(account), dialogId, true);
    }

    /**
     * Deleted-only entries with full message blobs, newest first. Drives the
     * cold-restart ghost re-injection in {@code ChatActivity}: the row is gone
     * from {@code messages_v2} once the upstream delete runs, so the only path
     * to bring the cell back is to rebuild a {@code MessageObject} from this blob.
     */
    private List<Entry> loadDeletedSnapshots(long owner, long dialogId) {
        List<Entry> out = loadEntries(owner, dialogId, false);
        out.sort((a, b) -> Integer.compare(b.mid, a.mid));
        return out;
    }

    // Cached snapshots are non-null and sorted by descending row ID.
    private static int firstSnapshotBefore(List<Entry> entries, int cutoff) {
        int lo = 0, hi = entries.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (entries.get(mid).mid >= cutoff) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private List<Entry> loadEntries(long owner, long dialogId, boolean includeEdited) {
        ArrayList<Entry> out = new ArrayList<>();
        synchronized (writeLock) {
            try {
                android.database.sqlite.SQLiteDatabase db = dbHelper.getReadableDatabase();
                loadKind(db, owner, dialogId, TBL_DELETED, KIND_DELETED, out, !includeEdited);
                if (includeEdited) {
                    loadKind(db, owner, dialogId, TBL_EDITED, KIND_EDITED, out, false);
                }
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
        out.sort((a, b) -> Long.compare(b.whenMs, a.whenMs));
        return out;
    }

    private void loadKind(android.database.sqlite.SQLiteDatabase db, long owner, long dialogId,
                          String table, int kind, List<Entry> out, boolean keepSnapshot) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT mid, when_ms, data, media_path, thumb_path FROM " + table
                            + " WHERE account=? AND dialog_id=? ORDER BY when_ms DESC LIMIT " + MAX_PER_DIALOG,
                    new String[]{Long.toString(owner), Long.toString(dialogId)});
            while (c.moveToNext()) {
                byte[] snapshot = c.getBlob(2);
                TLRPC.Message m = deserialize(snapshot);
                if (m != null) {
                    String mediaPath = c.isNull(3) ? null : c.getString(3);
                    String thumbPath = c.isNull(4) ? null : c.getString(4);
                    if (keepSnapshot) {
                        out.add(new Entry(kind, dialogId, c.getInt(0), c.getLong(1), m, mediaPath, thumbPath, snapshot));
                    } else {
                        MgHistoryMedia.apply(m, mediaPath, thumbPath);
                        out.add(new Entry(kind, dialogId, c.getInt(0), c.getLong(1), m, mediaPath, thumbPath));
                    }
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
    private Set<Integer> getMidsForDialog(long owner, long dialogId, boolean edited) {
        final String table = edited ? TBL_EDITED : TBL_DELETED;
        final String sql = "SELECT DISTINCT mid FROM " + table + " WHERE account=? AND dialog_id=?";
        HashSet<Integer> out = new HashSet<>();
        readCursor(sql, new String[]{Long.toString(owner), Long.toString(dialogId)}, c -> {
            while (c.moveToNext()) {
                out.add(c.getInt(0));
            }
        });
        return out;
    }

    /** Pre-edit versions of a single message, oldest first. */
    public List<Entry> getEditHistoryFor(int account, long dialogId, int mid) {
        final long owner = PlusUtil.archiveOwner(account);
        ArrayList<Entry> out = new ArrayList<>();
        final String sql = "SELECT when_ms, data, media_path, thumb_path FROM " + TBL_EDITED
                + " WHERE account=? AND dialog_id=? AND mid=? ORDER BY when_ms ASC, rowid ASC";
        readCursor(sql,
                new String[]{Long.toString(owner), Long.toString(dialogId), Integer.toString(mid)},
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

    /** Order explicit purges after already queued captures for the same account. */
    private void afterPendingArchive(int account, long owner, Runnable work) {
        if (!PlusUtil.ownsArchive(account, owner)) return;
        MessagesStorage.getInstance(account).getStorageQueue().postRunnable(() -> {
            if (PlusUtil.ownsArchive(account, owner)) work.run();
        });
    }

    /** Drop saved deleted messages the user removed from a chat themselves. */
    public void forgetDeleted(int account, long dialogId, Collection<Integer> mids) {
        final long owner = PlusUtil.archiveOwner(account);
        if (mids == null || mids.isEmpty()) {
            return;
        }
        final String ids = android.text.TextUtils.join(",", mids);
        afterPendingArchive(account, owner, () -> deleteWhereIn(TBL_DELETED,
                " WHERE account=? AND dialog_id=? AND mid IN (" + ids + ")",
                new String[]{Long.toString(owner), Long.toString(dialogId)}));
    }

    // plus f20 begin: saved deleted-media browser (PlusDeletedMedia)
    /**
     * Entries that have a saved media copy, newest first: deleted messages and,
     * when {@code includeEdited}, pre-edit / expired view-once versions.
     * {@code dialogId == 0} means every chat of the account. Call off the UI thread.
     */
    public List<Entry> getMediaEntries(int account, long dialogId, boolean includeEdited, int limit) {
        final long owner = PlusUtil.archiveOwner(account);
        ArrayList<Entry> out = new ArrayList<>();
        loadMediaKind(TBL_DELETED, KIND_DELETED, owner, dialogId, limit, out);
        if (includeEdited) {
            loadMediaKind(TBL_EDITED, KIND_EDITED, owner, dialogId, limit, out);
        }
        out.sort((a, b) -> Long.compare(b.whenMs, a.whenMs));
        return out;
    }

    private void loadMediaKind(String table, int kind, long owner, long dialogId, int limit, List<Entry> out) {
        String sql = "SELECT dialog_id, mid, when_ms, data, media_path, thumb_path FROM " + table
                + " WHERE account=? AND media_path IS NOT NULL" + (dialogId != 0 ? " AND dialog_id=?" : "")
                + " ORDER BY when_ms DESC LIMIT " + Math.max(1, limit);
        String[] args = dialogId != 0
                ? new String[]{Long.toString(owner), Long.toString(dialogId)}
                : new String[]{Long.toString(owner)};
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
        final long owner = PlusUtil.archiveOwner(account);
        if (mediaPath == null) {
            return;
        }
        final String table = kind == KIND_EDITED ? TBL_EDITED : TBL_DELETED;
        afterPendingArchive(account, owner, () -> {
            deleteWhereIn(table, " WHERE account=? AND dialog_id=? AND mid=? AND media_path=?",
                    new String[]{Long.toString(owner), Long.toString(dialogId), Integer.toString(mid), mediaPath});
            if (onDone != null) {
                onDone.run();
            }
        });
    }
    // plus f20 end

    // hanako 2.01 begin: storage limit, shared copies, one-time sticker/GIF cleanup
    private static volatile long lastCapCheck;

    /** Drops referenced paths from a proposed deletion batch. An unreadable archive permits no deletion. */
    void removeReferencedMediaPaths(Set<String> candidates) {
        if (candidates.isEmpty()) return;
        String where = " WHERE media_path IS NOT NULL OR thumb_path IS NOT NULL";
        synchronized (writeLock) {
            try {
                android.database.sqlite.SQLiteDatabase db = dbHelper.getReadableDatabase();
                for (String table : new String[]{TBL_DELETED, TBL_EDITED}) {
                    if (candidates.isEmpty()) break;
                    try (Cursor c = db.rawQuery("SELECT media_path, thumb_path FROM " + table + where, null)) {
                        while (!candidates.isEmpty() && c.moveToNext()) {
                            candidates.remove(c.getString(0));
                            candidates.remove(c.getString(1));
                        }
                    }
                }
            } catch (Exception e) {
                FileLog.e(e);
                candidates.clear();
            }
        }
    }

    private void forgetFile(android.database.sqlite.SQLiteDatabase db, String path, int note) {
        String[] a = {path};
        for (String t : new String[]{TBL_DELETED, TBL_EDITED}) {
            db.execSQL("UPDATE " + t + " SET media_path=NULL, media_note=" + note + " WHERE account<0 AND media_path=?", a);
            db.execSQL("UPDATE " + t + " SET thumb_path=NULL WHERE account<0 AND thumb_path=?", a);
        }
    }

    private static String mediaFileReferences(String table) {
        return "SELECT media_path AS path, account, when_ms FROM " + table + " WHERE media_path IS NOT NULL"
                + " UNION ALL SELECT thumb_path AS path, account, when_ms FROM " + table + " WHERE thumb_path IS NOT NULL";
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
        // Apply the bound to distinct, evictable files, not rows. Thousands of forwards may share
        // one file, and one unassigned (including NULL) reference is enough to protect it.
        readCursor("SELECT path FROM (" + mediaFileReferences(TBL_DELETED) + " UNION ALL " + mediaFileReferences(TBL_EDITED)
                + ") GROUP BY path HAVING MIN(CASE WHEN account<0 THEN 1 ELSE 0 END)=1"
                + " ORDER BY MIN(when_ms), path LIMIT 40000", new String[0], c -> {
            while (c.moveToNext()) paths.add(c.getString(0));
        });
        ArrayList<String> drop = new ArrayList<>();
        for (int i = 0; i < paths.size() && total > target; i++) {
            String p = paths.get(i);
            File f = MgHistoryMedia.ownedMediaFile(p);
            if (f == null) continue;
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
        final long owner = PlusUtil.archiveOwner(account);
        final int[] out = new int[MgDeletedRetention.NOTE_COUNT];
        String where = " WHERE account=? AND media_path IS NULL AND media_note>0" + (dialogId != 0 ? " AND dialog_id=?" : "")
                + " GROUP BY media_note";
        String[] args = dialogId != 0
                ? new String[]{Long.toString(owner), Long.toString(dialogId)}
                : new String[]{Long.toString(owner)};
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
    private int pruneDialog(int account, long owner, long dialogId) {
        if (!PlusUtil.ownsArchive(account, owner)) return 0;
        long cutoff = MgDeletedRetention.cutoffFor(account, dialogId, System.currentTimeMillis());
        if (cutoff <= 0) {
            return 0;
        }
        return deleteWhere(" WHERE account=? AND dialog_id=? AND when_ms<?",
                new String[]{Long.toString(owner), Long.toString(dialogId),
                        Long.toString(cutoff)});
    }

    /** Applies the retention rules to every saved chat of the account. Off the UI thread. */
    public void pruneByRetention(int account) {
        final long owner = PlusUtil.archiveOwner(account);
        HashSet<Long> dialogs = new HashSet<>();
        String[] args = {Long.toString(owner)};
        CursorBody collect = c -> {
            while (c.moveToNext()) {
                dialogs.add(c.getLong(0));
            }
        };
        readCursor("SELECT DISTINCT dialog_id FROM " + TBL_DELETED + " WHERE account=?", args, collect);
        readCursor("SELECT DISTINCT dialog_id FROM " + TBL_EDITED + " WHERE account=?", args, collect);
        for (Long did : dialogs) {
            pruneDialog(account, owner, did);
        }
    }

    /** Removes every saved copy (deleted and edits) of one chat, with its media. */
    public void clearDialog(int account, long dialogId, Runnable onDone) {
        final long owner = PlusUtil.archiveOwner(account);
        afterPendingArchive(account, owner, () -> {
            deleteWhere(" WHERE account=? AND dialog_id=?",
                    new String[]{Long.toString(owner), Long.toString(dialogId)});
            if (onDone != null) {
                onDone.run();
            }
        });
    }

    /** Removes one pre-edit version, identified by when it was saved. */
    public void forgetRevision(int account, long dialogId, int mid, long whenMs, Runnable onDone) {
        final long owner = PlusUtil.archiveOwner(account);
        afterPendingArchive(account, owner, () -> {
            deleteWhereIn(TBL_EDITED, " WHERE account=? AND dialog_id=? AND mid=? AND when_ms=?",
                    new String[]{Long.toString(owner), Long.toString(dialogId), Integer.toString(mid), Long.toString(whenMs)});
            if (onDone != null) {
                onDone.run();
            }
        });
    }

    /** {deleted rows, edited rows} for the account, or for one chat when dialogId != 0. Off the UI thread. */
    public int[] counts(int account, long dialogId) {
        final long owner = PlusUtil.archiveOwner(account);
        int[] out = new int[2];
        String where = " WHERE account=?" + (dialogId != 0 ? " AND dialog_id=?" : "");
        String[] args = dialogId != 0
                ? new String[]{Long.toString(owner), Long.toString(dialogId)}
                : new String[]{Long.toString(owner)};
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
        final long owner = PlusUtil.archiveOwner(account);
        Utilities.globalQueue.postRunnable(() -> {
            int[] c = counts(account, dialogId);
            org.telegram.messenger.AndroidUtilities.runOnUIThread(() -> {
                if (PlusUtil.ownsArchive(account, owner)) onResult.run(c);
            });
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

    /** Clears this owner's archive after pending captures. Completion runs off the UI thread. */
    public void clearAccount(int account, long owner, Runnable onDone) {
        afterPendingArchive(account, owner, () -> {
            deleteWhere(" WHERE account=?", new String[]{Long.toString(owner)});
            if (onDone != null) onDone.run();
        });
    }

    private void invalidateDialogCache(long owner, long dialogId) {
        synchronized (cacheLock) {
            for (Cache cache : caches) {
                if (cache != null && cache.owner == owner) {
                    cache.deleted.remove(dialogId);
                    cache.when.remove(dialogId);
                    cache.edited.remove(dialogId);
                }
            }
        }
    }

    private void clearAllCaches() {
        synchronized (cacheLock) {
            for (Cache cache : caches) {
                if (cache == null) continue;
                cache.deleted.clear();
                cache.when.clear();
                cache.edited.clear();
            }
        }
    }

    private List<Entry> getDeletedCached(int account, long dialogId) {
        Cache cache = cacheFor(account);
        if (cache == null || dialogId == 0) return Collections.emptyList();
        synchronized (cacheLock) {
            List<Entry> cached = cache.deleted.get(dialogId);
            if (cached != null) return cached;
        }
        // Keep the database snapshot and cache publication ordered with purge/invalidation.
        synchronized (writeLock) {
            if (!PlusUtil.ownsArchive(account, cache.owner)) return Collections.emptyList();
            // Another loader may have filled the same entry while this one waited.
            synchronized (cacheLock) {
                List<Entry> cached = cache.deleted.get(dialogId);
                if (cached != null) return cached;
            }
            pruneDialog(account, cache.owner, dialogId);
            List<Entry> loaded = Collections.unmodifiableList(loadDeletedSnapshots(cache.owner, dialogId));
            SparseArray<Long> whenMap = new SparseArray<>(loaded.size());
            for (Entry e : loaded) {
                whenMap.put(e.mid, e.whenMs);
            }
            if (!PlusUtil.ownsArchive(account, cache.owner)) return Collections.emptyList();
            synchronized (cacheLock) {
                cache.deleted.put(dialogId, loaded);
                cache.when.put(dialogId, whenMap);
            }
            return loaded;
        }
    }

    public boolean isEditedCached(int account, long dialogId, int mid) {
        Cache cache = cacheFor(account);
        if (cache == null || dialogId == 0 || mid == 0 || !UserConfig.getInstance(account).mg.savedMessagesHistory) {
            return false;
        }
        synchronized (cacheLock) {
            Set<Integer> cached = cache.edited.get(dialogId);
            if (cached != null) return cached.contains(mid);
        }
        synchronized (writeLock) {
            if (!PlusUtil.ownsArchive(account, cache.owner)) return false;
            synchronized (cacheLock) {
                Set<Integer> cached = cache.edited.get(dialogId);
                if (cached != null) return cached.contains(mid);
            }
            Set<Integer> loaded = getMidsForDialog(cache.owner, dialogId, true);
            if (!PlusUtil.ownsArchive(account, cache.owner)) return false;
            synchronized (cacheLock) {
                cache.edited.put(dialogId, loaded);
                return loaded.contains(mid);
            }
        }
    }

    public long deletedWhenMsIfGhost(int account, long dialogId, int mid) {
        if (mid == 0 || !PlusUtil.validAccount(account) || !UserConfig.getInstance(account).mg.savedMessagesHistory) {
            return 0L;
        }
        getDeletedCached(account, dialogId);
        Cache cache = cacheFor(account);
        if (cache == null) return 0L;
        synchronized (cacheLock) {
            SparseArray<Long> map = cache.when.get(dialogId);
            Long when = map != null ? map.get(mid) : null;
            return when != null ? when : 0L;
        }
    }

    public void addLiveGhost(int account, long dialogId, TLRPC.Message msg, long whenMs) {
        Cache cache = cacheFor(account);
        if (cache == null || msg == null) return;
        synchronized (cacheLock) {
            SparseArray<Long> map = cache.when.get(dialogId);
            if (map != null) map.put(msg.id, whenMs);
            cache.deleted.remove(dialogId);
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
        final long owner = PlusUtil.archiveOwner(account);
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
            if (loadType == 0 || loadType == 2) {
                lowerExclusive = 0;
                upperExclusive = maxId > 0 ? maxId : Integer.MAX_VALUE;
            } else if (loadType == 1) {
                lowerExclusive = Math.max(0, maxId);
                upperExclusive = Integer.MAX_VALUE;
            } else {
                return;
            }
        } else if (loadType == 1) {
            lowerExclusive = Math.max(0, maxId);
            boolean bottomReached = !isCache && origSize < count;
            upperExclusive = bottomReached ? Integer.MAX_VALUE : pageMaxPosId;
        } else if (loadType == 2) {
            boolean unreadCapped = maxId > 0 || (unreadCount > 0 && count > 0 && unreadCount >= count);
            upperExclusive = unreadCapped ? pageMaxPosId : Integer.MAX_VALUE;
            lowerExclusive = startReached ? 0 : (pageMinPosId < Integer.MAX_VALUE ? pageMinPosId : 0);
        } else if (loadType == 3 || loadType == 4) {
            upperExclusive = pageMaxPosId;
            lowerExclusive = isEnd ? 0 : (pageMinPosId < Integer.MAX_VALUE ? pageMinPosId : 0);
        } else {
            upperExclusive = maxId > 0 ? maxId : Integer.MAX_VALUE;
            lowerExclusive = startReached ? 0 : (pageMinPosId < Integer.MAX_VALUE ? pageMinPosId : 0);
        }
        if (upperExclusive <= lowerExclusive) {
            return;
        }
        ArrayList<TLRPC.Message> added = null;
        for (int i = firstSnapshotBefore(entries, upperExclusive), n = entries.size(); i < n; i++) {
            Entry e = entries.get(i);
            if (e.mid <= lowerExclusive) {
                break;
            }
            if (present.contains(e.mid) || !e.matchesArchiveThread(threadMessageId)) {
                continue;
            }
            TLRPC.Message m = e.newDisplayMessage();
            if (m == null || isExcluded(account, dialogId, m)) {
                continue;
            }
            if (added == null) {
                added = new ArrayList<>();
            }
            // The upstream cursor advances past this whole window, so truncating
            // it here drops the remaining retained rows. The cache is already
            // bounded by MAX_PER_DIALOG.
            added.add(m);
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
        if (!PlusUtil.ownsArchive(account, owner)) return;
        res.messages.clear();
        res.messages.addAll(merged);
    }

    /** One older page from the local snapshot; zero starts at the most recent row. */
    public void loadOfflineArchive(int account, long dialogId, long threadMessageId, int beforeMid, int limit,
                                   MessagesStorage storage, Utilities.Callback2<TLRPC.messages_Messages, ArrayList<MessageObject>> onLoaded) {
        final long owner = PlusUtil.archiveOwner(account);
        Utilities.globalQueue.postRunnable(() -> {
            TLRPC.TL_messages_messages res = new TLRPC.TL_messages_messages();
            ArrayList<MessageObject> objects = new ArrayList<>();
            if (PlusUtil.ownsArchive(account, owner) && dialogId != 0 && !DialogObject.isEncryptedDialog(dialogId)) {
                List<Entry> entries = getDeletedCached(account, dialogId);
                androidx.collection.LongSparseArray<TLRPC.User> usersDict = new androidx.collection.LongSparseArray<>();
                androidx.collection.LongSparseArray<TLRPC.Chat> chatsDict = new androidx.collection.LongSparseArray<>();
                for (int i = beforeMid > 0 ? firstSnapshotBefore(entries, beforeMid) : 0, n = entries.size(); i < n; i++) {
                    Entry e = entries.get(i);
                    if (!e.matchesArchiveThread(threadMessageId)) {
                        continue;
                    }
                    TLRPC.Message m = e.newDisplayMessage();
                    if (m == null || m.id <= 0 || isExcluded(account, dialogId, m)) {
                        continue;
                    }
                    res.messages.add(m);
                    if (res.messages.size() >= limit) {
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
                if (onLoaded != null && PlusUtil.ownsArchive(account, owner)) {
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
        var storageQueue = storage.getStorageQueue();
        Runnable loadPeers = () -> {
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
        };
        if (!storageQueue.postRunnable(loadPeers)) return;
        boolean complete = false;
        try {
            complete = latch.await(150, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignore) {
            Thread.currentThread().interrupt();
        }
        // Only a completed lookup published both lists. Don't run an abandoned queued lookup.
        if (!complete) {
            storageQueue.cancelRunnable(loadPeers);
            return;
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

    static String archiveDialogQuery(long dialogId) {
        // Topic caches may contain replies not present in the main dialog cache.
        return "SELECT mid, data FROM (SELECT mid, data FROM messages_v2 WHERE uid = " + dialogId + " AND mid > 0"
                + " UNION ALL SELECT t.mid, t.data FROM messages_topics t WHERE t.uid = " + dialogId + " AND t.mid > 0"
                + " AND NOT EXISTS (SELECT 1 FROM messages_v2 m WHERE m.mid=t.mid AND m.uid=t.uid)"
                + " AND t.rowid=(SELECT MAX(x.rowid) FROM messages_topics x WHERE x.mid=t.mid AND x.uid=t.uid))"
                + " ORDER BY mid DESC LIMIT " + MAX_PER_DIALOG;
    }

    /**
     * Snapshots all cached messages of a dialog on the serial storageQueue right before
     * server removal / ToS ban / wipe deletes {@code messages_v2}. Ensures Vanished chats
     * can open locally in full offline read-only mode.
     */
    public int archiveDialogSnapshotSync(int account, long owner, long dialogId, MessagesStorage storage) {
        if (storage == null || !PlusUtil.ownsArchive(account, owner) || dialogId == 0
                || DialogObject.isEncryptedDialog(dialogId)
                || !UserConfig.getInstance(account).mg.savedMessagesHistory
                || !MgDeletedRetention.shouldSave(account, dialogId)) {
            return 0;
        }
        SQLiteCursor cursor = null;
        ArrayList<Pending> rows = new ArrayList<>();
        try {
            cursor = storage.getDatabase().queryFinalized(archiveDialogQuery(dialogId));
            long now = System.currentTimeMillis();
            while (cursor.next()) {
                byte[] bytes = cursor.byteArrayValue(1);
                TLRPC.Message message = deserialize(bytes);
                if (message == null || isExcluded(account, dialogId, message)) {
                    continue;
                }
                message.id = cursor.intValue(0); // Keep the acknowledged row key and store the original blob.
                final int keep = MgDeletedRetention.keepFor(account, dialogId, MgDeletedRetention.senderOf(dialogId, message));
                if (!MgDeletedRetention.keepsMessage(keep, message)) {
                    continue;
                }
                int note = MgHistoryMedia.hasSavableMedia(message)
                        ? MgDeletedRetention.mediaNote(account, dialogId, message, keep) : MgDeletedRetention.NOTE_KEPT;
                MgHistoryMedia.Plan plan = note == MgDeletedRetention.NOTE_KEPT
                        ? MgHistoryMedia.plan(account, owner, dialogId, message, "v" + now) : null;
                rows.add(makePending(owner, dialogId, message, bytes, now, plan, true, note));
            }
        } catch (Exception e) {
            FileLog.e(e);
        } finally {
            if (cursor != null) {
                cursor.dispose();
            }
        }
        if (!rows.isEmpty()) {
            storeBatch(account, owner, TBL_DELETED, rows);
        }
        return rows.size();
    }
}
