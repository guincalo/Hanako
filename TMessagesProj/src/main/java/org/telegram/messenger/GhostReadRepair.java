package org.telegram.messenger;

import it.belloworld.mercurygram.PlusGhost;
import it.belloworld.mercurygram.PlusReadLedger;
import it.belloworld.mercurygram.PlusUtil;

import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.SQLite.SQLiteException;
import org.telegram.messenger.support.LongSparseIntArray;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.concurrent.ConcurrentHashMap;

/** Reconcile imported counters with hidden reads. Never sends a read receipt.
 * Only imports, explicit recounts and settings changes schedule work. */
final class GhostReadRepair {
    enum Kind { HISTORY, MENTIONS, REACTIONS }
    private record Key(long did, long topic, Kind kind) {}
    private record Snapshot(long owner, int top, int inbox, int count, int point) {}

    private final MessagesController mc;
    private final int account;
    // Keep at most one queued refresh per counter. A new import supersedes an
    // old reply even if the two totals happen to be equal.
    private final LinkedHashMap<Key, Snapshot> queue = new LinkedHashMap<>();
    private final ConcurrentHashMap<Key, Snapshot> running = new ConcurrentHashMap<>();
    private final HashSet<Key> busy = new HashSet<>();
    private static final int LIMIT = 100;

    GhostReadRepair(MessagesController mc) {
        this.mc = mc;
        account = mc.currentAccount;
    }

    void settingsChanged() {
        queue.clear();
        running.clear();
        for (int i = 0; i < mc.dialogs_dict.size(); i++) {
            long did = mc.dialogs_dict.keyAt(i);
            check(did, 0);
            if (did < 0 && mc.isForum(did)) {
                ArrayList<TLRPC.TL_forumTopic> topics = mc.getTopicsController().getTopics(-did);
                if (topics != null) for (TLRPC.TL_forumTopic t : topics) check(did, t.id);
            }
        }
    }

    void recountMentions(long did) {
        recountBadge(did, 0, true);
    }

    void recountBadge(long did, long topic, boolean mentions) {
        Key key = new Key(did, topic, mentions ? Kind.MENTIONS : Kind.REACTIONS);
        Snapshot s = snapshot(key);
        if (s == null || !PlusGhost.readsHidden(account, did)) return;
        queue.put(key, s);
        running.remove(key);
        drain();
    }

    void check(long did, long topic) {
        if (did == 0 || DialogObject.isEncryptedDialog(did) || topic < 0 || topic > Integer.MAX_VALUE
                || !PlusGhost.readsHidden(account, did) || mc.isMonoForum(did)) return;
        for (Kind kind : Kind.values()) {
            Key key = new Key(did, topic, kind);
            Snapshot s = snapshot(key);
            queue.remove(key);
            running.remove(key);
            if (s == null || s.owner == PlusUtil.NO_OWNER || s.top <= 0) continue;
            if (kind == Kind.HISTORY) {
                if (s.point <= 0 || (s.count == 0 && s.inbox >= s.point)
                        || (topic == 0 && mc.isForum(did))) continue;
            } else if (s.count <= 0 || !PlusReadLedger.hasSeenEvents(account, did, topic, kind == Kind.MENTIONS)) {
                continue;
            }
            queue.put(key, s);
        }
        drain();
    }

    private Snapshot snapshot(Key key) {
        long owner = PlusUtil.archiveOwner(account);
        int point = PlusReadLedger.get(account, key.did, key.topic);
        if (key.topic == 0) {
            TLRPC.Dialog d = mc.getDialog(key.did);
            if (!(d instanceof TLRPC.TL_dialog)) return null;
            return new Snapshot(owner, d.top_message, d.read_inbox_max_id, switch (key.kind) {
                case HISTORY -> d.unread_count;
                case MENTIONS -> d.unread_mentions_count;
                case REACTIONS -> d.unread_reactions_count;
            }, point);
        }
        TLRPC.TL_forumTopic t = mc.getTopicsController().findTopic(-key.did, key.topic);
        if (t == null || t.isShort) return null;
        return new Snapshot(owner, t.top_message, t.read_inbox_max_id, switch (key.kind) {
            case HISTORY -> t.unread_count;
            case MENTIONS -> t.unread_mentions_count;
            case REACTIONS -> t.unread_reactions_count;
        }, point);
    }

    private boolean current(Key key, Snapshot s) {
        return running.get(key) == s && PlusUtil.ownsArchive(account, s.owner)
                && PlusGhost.readsHidden(account, key.did)
                && PlusReadLedger.get(account, key.did, key.topic) == s.point;
    }

    private void drain() {
        while (!queue.isEmpty() && busy.size() < 3) {
            Key next = null;
            for (Key k : queue.keySet()) {
                if (!busy.contains(k)) { next = k; break; }
            }
            if (next == null) return;
            Key key = next;
            Snapshot s = queue.remove(key);
            if (!s.equals(snapshot(key)) || !PlusGhost.readsHidden(account, key.did)) continue;
            busy.add(key);
            running.put(key, s);
            if (key.kind == Kind.HISTORY) {
                mc.getMessagesStorage().getStorageQueue().postRunnable(() -> {
                    int local = -1;
                    try {
                        if (current(key, s)) local = cachedHistory(mc.getMessagesStorage().getDatabase(), key, s);
                    } catch (SQLiteException e) { FileLog.e(e); }
                    int count = local;
                    AndroidUtilities.runOnUIThread(() -> {
                        if (count < 0) request(key, s);
                        else accept(key, s, count);
                    });
                });
            } else {
                request(key, s);
            }
        }
    }

    // Only trust a cached interval when both ends are present and Telegram
    // has no unresolved hole in between. IDs can skip and include outgoing mail.
    private static int cachedHistory(SQLiteDatabase db, Key key, Snapshot s) throws SQLiteException {
        if (s.top <= s.point) return 0;
        boolean topic = key.topic != 0;
        String rows = (topic ? "messages_topics" : "messages_v2") + " WHERE uid=" + key.did
                + (topic ? " AND topic_id=" + key.topic : "");
        String holes = (topic ? "messages_holes_topics" : "messages_holes") + " WHERE uid=" + key.did
                + (topic ? " AND topic_id=" + key.topic : "");
        if (db.executeInt("SELECT 1 FROM " + holes + " AND start < ? AND end > ? LIMIT 1", s.top, s.point) != null
                || db.executeInt("SELECT count(*) FROM " + rows + " AND mid IN (?,?)", s.point, s.top) != 2) return -1;
        return db.executeInt("SELECT count(*) FROM " + rows + " AND mid > ? AND mid <= ? AND out=0 AND read_state IN (0,2)", s.point, s.top);
    }

    private void request(Key key, Snapshot s) {
        if (!current(key, s) || !s.equals(snapshot(key))) { finish(key, s); return; }
        TLRPC.InputPeer peer = mc.getInputPeer(key.did);
        if (peer == null || peer instanceof TLRPC.TL_inputPeerEmpty) { finish(key, s); return; }
        TLObject req;
        if (key.kind == Kind.MENTIONS) {
            TLRPC.TL_messages_getUnreadMentions mentions = new TLRPC.TL_messages_getUnreadMentions();
            mentions.peer = peer;
            mentions.limit = LIMIT;
            if (key.topic != 0) { mentions.flags |= 1; mentions.top_msg_id = (int) key.topic; }
            req = mentions;
        } else if (key.kind == Kind.REACTIONS) {
            TLRPC.TL_messages_getUnreadReactions reactions = mc.unreadReactionRequest(key.did, key.topic);
            reactions.limit = LIMIT;
            req = reactions;
        } else if (key.topic == 0) {
            TLRPC.TL_messages_getHistory history = new TLRPC.TL_messages_getHistory();
            history.peer = peer;
            history.limit = Math.min(LIMIT, s.top - s.point + 1);
            req = history;
        } else {
            TLRPC.TL_messages_getReplies replies = new TLRPC.TL_messages_getReplies();
            replies.peer = peer;
            replies.msg_id = (int) key.topic;
            replies.limit = Math.min(LIMIT, s.top - s.point + 1);
            req = replies;
        }
        boolean[] done = {false};
        Runnable timeout = () -> {
            done[0] = true;
            finish(key, s);
        };
        AndroidUtilities.runOnUIThread(timeout, 15_000);
        mc.getConnectionsManager().sendRequest(req, (obj, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (done[0]) return;
            done[0] = true;
            AndroidUtilities.cancelRunOnUIThread(timeout);
            if (!current(key, s) || error != null || !(obj instanceof TLRPC.messages_Messages result)) {
                finish(key, s);
                return;
            }
            int count = count(mc, key.did, key.topic, key.kind, s.top, s.point, result);
            if (count < 0 && key.kind != Kind.HISTORY && result.messages != null && !result.messages.isEmpty()
                    && (result.count > result.messages.size() || result.messages.size() == LIMIT)) {
                GhostBadgeRead.count(mc, key.did, key.topic, key.kind == Kind.MENTIONS, s.top, result,
                        () -> current(key, s) && s.equals(snapshot(key)), value -> accept(key, s, value));
                return;
            }
            accept(key, s, count);
        }));
    }

    /** -1 means incomplete evidence. Never infer membership from an earlier equal total. */
    static int count(MessagesController mc, long did, long topic, Kind kind, int top, int point,
                     TLRPC.messages_Messages result) {
        if (result.inexact || result instanceof TLRPC.TL_messages_messagesNotModified || result.messages == null
                || result.next_rate != 0 || result.search_flood != null || result.offset_id_offset != 0) return -1;
        int size = result.messages.size();
        boolean uncounted = result instanceof TLRPC.TL_messages_messages
                || result instanceof TLRPC.TL_messages_messages_layer215;
        boolean complete = uncounted ? (kind == Kind.HISTORY || size < LIMIT) : result.count == size;
        if (kind != Kind.HISTORY && !complete) return -1;
        if (kind == Kind.HISTORY && (size == 0 || point <= 0)) return -1;
        HashSet<Integer> ids = new HashSet<>();
        int count = 0, previous = 0;
        for (TLRPC.Message m : result.messages) {
            if (m == null || m.id <= 0 || m instanceof TLRPC.TL_messageEmpty
                    || MessageObject.getDialogId(m) != did || !ids.add(m.id)) return -1;
            long scope = mc.getReactionTopicId(did, m);
            if (topic != 0 && scope != topic) return -1;
            if (kind == Kind.HISTORY) {
                if (previous == 0 ? m.id != top : m.id >= previous) return -1;
                if (m.id <= point) return count;
                previous = m.id;
                if (!MessageObject.isOut(m) && !m.from_scheduled
                        && !(m.action instanceof TLRPC.TL_messageActionChatMigrateTo)
                        && !(m.action instanceof TLRPC.TL_messageActionChannelCreate)) count++;
            } else if (kind == Kind.MENTIONS) {
                if (!m.mentioned || m.id > top) return -1;
                if (!PlusReadLedger.seenMentionRevision(mc.currentAccount, did, m)) count++;
            } else {
                if (m.id > top) return -1;
                if (!PlusReadLedger.onlySeenReactions(mc.currentAccount, did, scope, m.id, m.reactions)) count++;
            }
        }
        return complete ? count : -1;
    }

    private void accept(Key key, Snapshot s, int count) {
        if (!current(key, s) || !s.equals(snapshot(key)) || count < 0) { finish(key, s); return; }
        // History includes service messages. Never exceed Telegram's own unread total.
        int next = key.kind == Kind.HISTORY ? Math.min(count, s.count) : count;
        int inbox = key.kind == Kind.HISTORY ? Math.max(s.inbox, s.point) : s.inbox;
        if (next == s.count && inbox == s.inbox) { finish(key, s); return; }
        MessagesStorage storage = mc.getMessagesStorage();
        storage.getStorageQueue().postRunnable(() -> {
            boolean written = false;
            try {
                if (current(key, s)) {
                    written = write(storage.getDatabase(), key, s, next, inbox);
                    if (written && key.topic == 0 && key.kind != Kind.REACTIONS) storage.resetAllUnreadCounters(false);
                }
            } catch (Exception e) { FileLog.e(e); }
            boolean applied = written;
            AndroidUtilities.runOnUIThread(() -> {
                if (applied && current(key, s) && s.equals(snapshot(key))) {
                    publish(key, next, inbox);
                    if (inbox != s.inbox) check(key.did, key.topic);
                }
                finish(key, s);
            });
        });
    }

    private static boolean write(SQLiteDatabase db, Key key, Snapshot s, int count, int inbox) throws SQLiteException {
        boolean topic = key.topic != 0;
        String field = switch (key.kind) {
            case HISTORY -> "unread_count";
            case MENTIONS -> topic ? "unread_mentions" : "unread_count_i";
            case REACTIONS -> "unread_reactions";
        };
        String where = topic ? " WHERE did=" + key.did + " AND topic_id=" + key.topic + " AND top_message="
                : " WHERE did=" + key.did + " AND last_mid=";
        String read = topic ? "max_read_id" : "inbox_max";
        db.executeFast("UPDATE " + (topic ? "topics" : "dialogs") + " SET " + field + "=" + count
                + (key.kind == Kind.HISTORY ? "," + read + "=" + inbox : "")
                + where + s.top + " AND " + field + "=" + s.count + " AND " + read + "=" + s.inbox).stepThis().dispose();
        return db.executeInt("SELECT changes()") == 1;
    }

    private void publish(Key key, int count, int inbox) {
        long did = key.did, topic = key.topic;
        NotificationCenter nc = mc.getNotificationCenter();
        if (key.kind == Kind.REACTIONS) {
            if (topic == 0) mc.getDialog(did).unread_reactions_count = count;
            else mc.getTopicsController().updateReactionsUnread(did, topic, count, false);
            nc.postNotificationName(NotificationCenter.dialogsUnreadReactionsCounterChanged, did, topic, count, null);
        } else if (topic != 0) {
            if (key.kind == Kind.HISTORY) mc.getTopicsController().updateMaxReadId(-did, topic, inbox, count, -1);
            else {
                mc.getTopicsController().updateMentionsUnread(did, topic, count);
                nc.postNotificationName(NotificationCenter.updateMentionsCount, did, topic, count);
            }
        } else {
            LongSparseIntArray values = new LongSparseIntArray(1);
            values.put(did, count);
            if (key.kind == Kind.HISTORY) {
                mc.getDialog(did).read_inbox_max_id = inbox;
                mc.dialogs_read_inbox_max.merge(did, inbox, Math::max);
                mc.applyDialogsUpdateRead(values, null);
            } else mc.applyDialogsUpdateRead(null, values);
        }
        if (key.kind == Kind.HISTORY)
            nc.postNotificationName(NotificationCenter.ghostHistoryCountChanged, did, topic, count);
        nc.postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_READ_DIALOG_MESSAGE);
    }

    private void finish(Key key, Snapshot s) {
        busy.remove(key);
        if (running.get(key) == s) running.remove(key);
        drain();
    }
}
