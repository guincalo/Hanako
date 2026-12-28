package org.telegram.messenger;

import androidx.collection.LongSparseArray;
import it.belloworld.mercurygram.PlusGhost;
import it.belloworld.mercurygram.PlusReadLedger;
import it.belloworld.mercurygram.PlusUtil;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.SQLite.SQLiteException;
import org.telegram.SQLite.SQLitePreparedStatement;
import org.telegram.messenger.support.LongSparseIntArray;
import org.telegram.tgnet.TLRPC;

/** A peer snapshot may arrive after an update to the same message. The top ID alone is not a version. */
final class DialogReadRepair {
    record Counts(int top, int inbox, int outbox, int unread, int mentions, int reactions, int polls, int pts) {
        static Counts ui(TLRPC.Dialog d) {
            return d == null ? null : new Counts(d.top_message, d.read_inbox_max_id, d.read_outbox_max_id,
                    d.unread_count, d.unread_mentions_count, d.unread_reactions_count, d.unread_poll_votes_count, d.pts);
        }

        static Counts disk(SQLiteDatabase db, long did) throws SQLiteException {
            SQLiteCursor c = db.queryFinalized("SELECT last_mid,inbox_max,outbox_max,unread_count,unread_count_i,unread_reactions,unread_poll_votes,pts FROM dialogs WHERE did=?", did);
            try {
                return !c.next() ? null : new Counts(c.intValue(0), c.intValue(1), c.intValue(2), c.intValue(3),
                        c.intValue(4), c.intValue(5), c.intValue(6), c.intValue(7));
            } finally {
                c.dispose();
            }
        }
    }

    record LoadFence(long owner, long did, Counts ui, Counts disk) {
        static void capture(MessagesController mc, long did, Utilities.Callback<LoadFence> callback) {
            AndroidUtilities.runOnUIThread(() -> {
                long owner = PlusUtil.archiveOwner(mc.currentAccount);
                Counts ui = Counts.ui(mc.getDialog(did));
                MessagesStorage st = mc.getMessagesStorage();
                st.getStorageQueue().postRunnable(() -> {
                    LoadFence fence = null;
                    try { fence = new LoadFence(owner, did, ui, Counts.disk(st.getDatabase(), did)); }
                    catch (SQLiteException e) { FileLog.e(e); }
                    LoadFence result = fence;
                    AndroidUtilities.runOnUIThread(() -> callback.run(result));
                });
            });
        }

        boolean accepts(int account, Counts current, Counts expected, TLRPC.Dialog d) {
            return d.id == did && PlusUtil.ownsArchive(account, owner)
                    && java.util.Objects.equals(current, expected)
                    && (current == null || (current.top >= 0 && current.top <= d.top_message && current.pts <= d.pts));
        }
    }

    private final MessagesController mc;
    private final LongSparseArray<Integer> completed = new LongSparseArray<>();
    private long owner = PlusUtil.NO_OWNER;
    private volatile int generation;
    private boolean inFlight, pending;

    DialogReadRepair(MessagesController mc) { this.mc = mc; }

    /** Settings changes invalidate outstanding replies, including an OFF -> ON -> OFF cycle. */
    void settingsChanged() {
        AndroidUtilities.runOnUIThread(() -> {
            generation++;
            completed.clear();
            request();
        });
    }

    // Called on the UI thread after a settings change or a cold cache page. No mark-as-read RPC.
    void request() {
        final int account = mc.currentAccount;
        final long who = PlusUtil.archiveOwner(account);
        if (who == PlusUtil.NO_OWNER) return;
        if (who != owner) {
            owner = who;
            generation++;
            completed.clear();
        }
        if (inFlight) { pending = true; return; }
        final int gen = generation;
        LongSparseArray<Counts> before = new LongSparseArray<>();
        LongSparseArray<Integer> points = new LongSparseArray<>(), inboxAtRequest = new LongSparseArray<>();
        TLRPC.TL_messages_getPeerDialogs req = new TLRPC.TL_messages_getPeerDialogs();
        boolean more = false;
        LongSparseArray<Integer> ledger = PlusReadLedger.dialogPoints(account);
        for (int i = 0; i < ledger.size(); i++) {
            TLRPC.Dialog d = mc.getDialog(ledger.keyAt(i));
            if (!(d instanceof TLRPC.TL_dialog) || DialogObject.isEncryptedDialog(d.id) || d.top_message <= 0) continue;
            int local = ledger.valueAt(i);
            if (local <= 0 || java.util.Objects.equals(completed.get(d.id), local) || PlusGhost.readsHidden(account, d.id)) continue;
            TLRPC.InputPeer peer = mc.getInputPeer(d.id);
            if (peer == null || peer instanceof TLRPC.TL_inputPeerEmpty ||
                    ((peer instanceof TLRPC.TL_inputPeerChannel || peer instanceof TLRPC.TL_inputPeerUser) && peer.access_hash == 0)) continue;
            if (req.peers.size() == 100) { more = true; break; }
            TLRPC.TL_inputDialogPeer p = new TLRPC.TL_inputDialogPeer();
            p.peer = peer;
            req.peers.add(p);
            before.put(d.id, Counts.ui(d));
            points.put(d.id, local);
            inboxAtRequest.put(d.id, mc.dialogs_read_inbox_max.get(d.id));
        }
        if (req.peers.isEmpty()) return;
        inFlight = true;
        final boolean hasMore = more;
        MessagesStorage st = mc.getMessagesStorage();
        st.getStorageQueue().postRunnable(() -> {
            LongSparseArray<Counts> disk = new LongSparseArray<>();
            try {
                for (int i = 0; i < before.size(); i++) {
                    long did = before.keyAt(i);
                    disk.put(did, Counts.disk(st.getDatabase(), did));
                }
            } catch (Exception e) {
                FileLog.e(e);
                AndroidUtilities.runOnUIThread(() -> finish(false));
                return;
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (!current(who, gen)) { finish(false); return; }
                mc.getConnectionsManager().sendRequest(req, (obj, error) -> AndroidUtilities.runOnUIThread(() -> {
                    if (!(obj instanceof TLRPC.TL_messages_peerDialogs res) || !current(who, gen)) {
                        finish(false);
                        return;
                    }
                    LongSparseArray<TLRPC.Dialog> accepted = new LongSparseArray<>();
                    for (TLRPC.Dialog d : res.dialogs) {
                        DialogObject.initDialog(d);
                        Counts b = before.get(d.id), old = disk.get(d.id);
                        // Different tops require ordinary message/history loading, not counter-only repair.
                        if (b == null || old == null || b.top != d.top_message || old.top != d.top_message
                                || (d.peer.channel_id == 0 && (res.state == null || res.state.pts < st.getLastPtsValue()))
                                || d.pts < old.pts || !b.equals(Counts.ui(mc.getDialog(d.id)))
                                || !eligible(account, d.id, points.get(d.id))) continue;
                        accepted.put(d.id, d);
                    }
                    st.getStorageQueue().postRunnable(() -> {
                        LongSparseArray<TLRPC.Dialog> written = new LongSparseArray<>();
                        try {
                            SQLiteDatabase db = st.getDatabase();
                            for (int i = 0; i < accepted.size(); i++) {
                                TLRPC.Dialog d = accepted.valueAt(i);
                                if (!current(who, gen) || !eligible(account, d.id, points.get(d.id)) ||
                                        !java.util.Objects.equals(inboxAtRequest.get(d.id), mc.dialogs_read_inbox_max.get(d.id)) ||
                                        (d.peer.channel_id == 0 && (res.state == null || res.state.pts < st.getLastPtsValue())) ||
                                        !disk.get(d.id).equals(Counts.disk(db, d.id))) continue;
                                // Same serial writer as Telegram's live updates. Change only authoritative counter columns.
                                write(db, d, res);
                                written.put(d.id, d);
                            }
                            if (written.size() > 0) st.resetAllUnreadCounters(false);
                        } catch (Exception e) { FileLog.e(e); }
                        AndroidUtilities.runOnUIThread(() -> {
                            if (!current(who, gen)) { finish(false); return; }
                            LongSparseIntArray counts = new LongSparseIntArray(), mentions = new LongSparseIntArray();
                            for (int i = 0; i < written.size(); i++) {
                                TLRPC.Dialog d = written.valueAt(i), live = mc.getDialog(d.id);
                                if (!before.get(d.id).equals(Counts.ui(live)) || !eligible(account, d.id, points.get(d.id))) continue;
                                Integer seen = inboxAtRequest.get(d.id);
                                // Native incoming reads can advance the concurrent map before the UI callback.
                                boolean updated = seen == null ? mc.dialogs_read_inbox_max.putIfAbsent(d.id, d.read_inbox_max_id) == null
                                        : mc.dialogs_read_inbox_max.replace(d.id, seen, d.read_inbox_max_id);
                                if (!updated) continue;
                                live.read_inbox_max_id = d.read_inbox_max_id;
                                java.util.ArrayList<MessageObject> liveMessages = mc.dialogMessage.get(d.id);
                                if (liveMessages != null) {
                                    for (MessageObject m : liveMessages) {
                                        if (m != null && isReturnedIncoming(res, d.id, m.getId()))
                                            m.messageOwner.unread = m.getId() > d.read_inbox_max_id;
                                    }
                                }
                                counts.put(d.id, d.unread_count);
                                mentions.put(d.id, d.unread_mentions_count);
                                completed.put(d.id, points.get(d.id));
                            }
                            if (counts.size() != 0) mc.applyDialogsUpdateRead(counts, mentions);
                            finish(hasMore && counts.size() == before.size());
                        });
                    });
                }));
            });
        });
    }

    private static boolean ordinaryMessage(TLRPC.Message m, long did) {
        return !m.out && m.id > 0 && MessageObject.getDialogId(m) == did
                && !(m.action instanceof TLRPC.TL_messageActionChatMigrateTo)
                && !(m.action instanceof TLRPC.TL_messageActionChannelCreate);
    }

    private static boolean isReturnedIncoming(TLRPC.TL_messages_peerDialogs res, long did, int mid) {
        for (TLRPC.Message m : res.messages) if (m.id == mid && ordinaryMessage(m, did)) return true;
        return false;
    }

    // Only the messages actually present in this reply carry current per-message evidence.
    // Preserve independent content-read bits. Unknown gaps/history are left to ordinary history loading.
    private static void write(SQLiteDatabase db, TLRPC.Dialog d, TLRPC.TL_messages_peerDialogs res) throws SQLiteException {
        db.executeFast("SAVEPOINT hanako_read_repair").stepThis().dispose();
        boolean ok = false;
        try {
            SQLitePreparedStatement s = db.executeFast("UPDATE dialogs SET inbox_max=?, unread_count=?, unread_count_i=? WHERE did=?");
            try {
                s.bindInteger(1, d.read_inbox_max_id);
                s.bindInteger(2, d.unread_count);
                s.bindInteger(3, d.unread_mentions_count);
                s.bindLong(4, d.id);
                s.step();
            } finally { s.dispose(); }
            s = db.executeFast("UPDATE messages_v2 SET read_state=(read_state & ~1) | ? WHERE uid=? AND mid=? AND out=0");
            try {
                for (TLRPC.Message m : res.messages) {
                    if (!ordinaryMessage(m, d.id)) continue;
                    s.requery();
                    s.bindInteger(1, m.id <= d.read_inbox_max_id ? 1 : 0);
                    s.bindLong(2, d.id);
                    s.bindInteger(3, m.id);
                    s.step();
                }
            } finally { s.dispose(); }
            ok = true;
        } finally {
            if (!ok) db.executeFast("ROLLBACK TO hanako_read_repair").stepThis().dispose();
            db.executeFast("RELEASE hanako_read_repair").stepThis().dispose();
        }
    }

    private boolean current(long who, int gen) {
        return generation == gen && PlusUtil.ownsArchive(mc.currentAccount, who);
    }

    private static boolean eligible(int account, long did, int point) {
        return !PlusGhost.readsHidden(account, did) && PlusReadLedger.get(account, did, 0) == point;
    }

    private void finish(boolean more) {
        inFlight = false;
        if (pending || more) { pending = false; request(); }
    }
}
