package it.belloworld.mercurygram;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;

/**
 * hanako: remembers how far a chat was read locally while ghost mode hid the read receipt.
 * The server never learns about such a read, so later syncs (channelDifferenceTooLong,
 * resetDialogs, dialog pages, topic loads, mention recounts) bring the old unread counts back.
 * Every server-side dialog/topic passes through {@link #clamp}/{@link #clampTopic} before it
 * reaches memory or the DB. Keyed by Telegram user id and backend, never by account slot. An entry goes
 * away once the server has caught up (read on another device, ghost off, manual mark as read).
 */
public final class PlusReadLedger {

    private static final int MAX_KEYS = 500;
    private static boolean pruned;
    private static volatile long commentRevision;

    private PlusReadLedger() {
    }

    // UID-only legacy files cannot tell the production and test servers apart.
    // Keep them untouched; a guess here could hide an unrelated unread message.
    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("plus_read_ledger_v2", Context.MODE_PRIVATE);
    }

    private static String key(int account, long dialogId, long topicId) {
        return userKey(PlusUtil.archiveOwner(account), dialogId, topicId);
    }

    private static String userKey(long owner, long dialogId, long topicId) {
        if (owner == PlusUtil.NO_OWNER || dialogId == 0) {
            return null;
        }
        return "u" + owner + "_" + dialogId + (topicId != 0 ? "_t" + topicId : "");
    }

    /** Called from markDialogAsRead: remember a read the server will not hear about. */
    public static synchronized void record(int account, long dialogId, long topicId, int maxId) {
        if (maxId <= 0 || maxId == Integer.MAX_VALUE || DialogObject.isEncryptedDialog(dialogId)
                || !PlusGhost.readsHidden(account, dialogId)) {
            return;
        }
        // Forum topics and comment threads use positive message ids. Mono-forums use peer ids.
        if (topicId < 0 || (topicId != 0 && MessagesController.getInstance(account).isMonoForum(dialogId))) {
            return;
        }
        String k = key(account, dialogId, topicId);
        if (k == null) {
            return;
        }
        recordReadPoint(k, maxId);
    }

    /** The broadcast post and the linked discussion root use different message ids. */
    public static synchronized void recordCommentRead(int account, long broadcastId, long discussionId, int postId, int maxId) {
        if (broadcastId >= 0 || discussionId >= 0 || broadcastId == discussionId || postId <= 0
                || maxId <= 0 || maxId == Integer.MAX_VALUE || !PlusGhost.readsHidden(account, discussionId)) {
            return;
        }
        String k = commentKey(PlusUtil.archiveOwner(account), broadcastId, -discussionId, postId);
        if (k != null && recordReadPoint(k, maxId)) commentRevision++;
    }

    /** One per chat cell, UI thread only. Cache local progress, never the server's moving marker. */
    public static final class CommentMarker {
        private long revision = -1, owner, channel, discussion;
        private int post, local;
    }

    public static int commentReadMax(int account, long broadcastId, long discussionChannelId,
                                     int postId, int serverMax, CommentMarker marker) {
        // The persisted mark is local-only; normal reading must reflect the server.
        if (discussionChannelId <= 0 || !PlusGhost.readsHidden(account, -discussionChannelId)) return serverMax;
        long owner = PlusUtil.archiveOwner(account);
        if (owner == PlusUtil.NO_OWNER) return serverMax;
        long revision = commentRevision;
        if (marker != null && marker.revision == revision && marker.owner == owner && marker.channel == broadcastId
                && marker.discussion == discussionChannelId && marker.post == postId) {
            return Math.max(serverMax, marker.local);
        }
        String k = commentKey(owner, broadcastId, discussionChannelId, postId);
        if (k == null) return serverMax;
        int local = prefs().getInt(k, 0);
        if (marker != null) {
            marker.revision = revision;
            marker.owner = owner;
            marker.channel = broadcastId;
            marker.discussion = discussionChannelId;
            marker.post = postId;
            marker.local = local;
        }
        return Math.max(serverMax, local);
    }

    private static String commentKey(long owner, long broadcastId, long discussionChannelId, int postId) {
        if (broadcastId >= 0 || discussionChannelId <= 0 || postId <= 0) return null;
        String scope = userKey(owner, broadcastId, postId);
        return scope == null ? null : scope + "_comments" + discussionChannelId;
    }

    private static boolean recordReadPoint(String k, int maxId) {
        SharedPreferences p = prefs();
        boolean advanced = maxId > p.getInt(k, 0);
        if (advanced) {
            p.edit().putInt(k, maxId).apply();
        }
        prune(p);
        return advanced;
    }

    /**
     * Once per process: drop keys of accounts no longer signed in here, then keep at most
     * MAX_KEYS entries, dropping the lowest read ids (roughly the oldest) first.
     */
    private static void prune(SharedPreferences p) {
        if (pruned) {
            return;
        }
        pruned = true;
        HashSet<String> signedIn = new HashSet<>();
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            long owner = PlusUtil.archiveOwner(a);
            if (owner != PlusUtil.NO_OWNER) {
                signedIn.add("u" + owner + "_");
            }
        }
        if (signedIn.isEmpty()) {
            return;
        }
        SharedPreferences.Editor e = p.edit();
        ArrayList<Map.Entry<String, ?>> kept = new ArrayList<>();
        for (Map.Entry<String, ?> en : p.getAll().entrySet()) {
            String k = en.getKey();
            int cut = k.indexOf('_');
            if (cut < 0 || !signedIn.contains(k.substring(0, cut + 1)) || !(en.getValue() instanceof Integer)) {
                e.remove(k);
            } else {
                kept.add(en);
            }
        }
        if (kept.size() > MAX_KEYS) trim(e, kept);
        e.apply();
        commentRevision++; // pruning the shared ledger can evict a comment marker
    }

    private static void trim(SharedPreferences.Editor edit, ArrayList<Map.Entry<String, ?>> entries) {
        entries.sort((a, b) -> Integer.compare((Integer) a.getValue(), (Integer) b.getValue()));
        for (int i = 0; i < entries.size() - MAX_KEYS; i++) {
            edit.remove(entries.get(i).getKey());
        }
    }

    /** Highest locally read inbox id that the server does not know about, or 0. */
    public static int get(int account, long dialogId, long topicId) {
        return get(key(account, dialogId, topicId));
    }

    /** Only peer-level read points can affect a dialog counter. Never scan the whole dialog list. */
    public static androidx.collection.LongSparseArray<Integer> dialogPoints(int account) {
        androidx.collection.LongSparseArray<Integer> result = new androidx.collection.LongSparseArray<>();
        long owner = PlusUtil.archiveOwner(account);
        if (owner == PlusUtil.NO_OWNER) return result;
        String prefix = "u" + owner + "_";
        for (Map.Entry<String, ?> item : prefs().getAll().entrySet()) {
            String k = item.getKey();
            if (!(item.getValue() instanceof Integer point) || point <= 0 || !k.startsWith(prefix)
                    || k.indexOf('_', prefix.length()) >= 0) continue;
            try { result.put(Long.parseLong(k.substring(prefix.length())), point); }
            catch (NumberFormatException ignored) { }
        }
        // A reaction or mention can be the only pending local observation.
        for (String id : eventPrefs().getAll().keySet()) {
            int end = id.indexOf(':');
            if (end <= prefix.length() || !id.startsWith(prefix)) continue;
            try {
                long did = Long.parseLong(id.substring(prefix.length(), end));
                if (result.get(did) == null) result.put(did, 0);
            } catch (NumberFormatException ignored) { }
        }
        return result;
    }

    private static int get(String k) {
        return k == null ? 0 : prefs().getInt(k, 0);
    }

    // Retire only the exact owner and point we observed; a newer read may have raced the acknowledgement.
    private static synchronized void forget(String k, int point) {
        if (get(k) == point) prefs().edit().remove(k).apply();
    }

    private static SharedPreferences eventPrefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("plus_read_reactions_v2", Context.MODE_PRIVATE);
    }

    // Derived only from the bounded v2 event store, including upgrades from 2.07.
    // Avoid copying all preferences for every row of a dialog page.
    private static HashSet<String> seenScopes;

    public static synchronized boolean hasSeenEvents(int account, long did, long topic, boolean mentions) {
        String scope = key(account, did, mentions ? 0 : topic);
        if (scope == null) return false;
        if (seenScopes == null) {
            seenScopes = new HashSet<>();
            for (String id : eventPrefs().getAll().keySet()) {
                int end = id.indexOf(':');
                if (end < 0) continue;
                String prefix = id.substring(0, end);
                seenScopes.add(id.startsWith(":m:", end) ? prefix + ":m" : prefix);
            }
        }
        return seenScopes.contains(mentions ? scope + ":m" : scope);
    }

    // Mention and reaction receipts share the bounded, date-ordered event store.
    private static String mentionKey(int account, long did, TLRPC.Message message) {
        String scope = key(account, did, 0);
        return scope == null ? null : scope + ":m:" + message.id + ":" + message.edit_date;
    }

    public static synchronized void recordMention(int account, long did, TLRPC.Message message) {
        if (message.id <= 0 || message.date <= 0 || !PlusGhost.readsHidden(account, did)) return;
        String id = mentionKey(account, did, message);
        SharedPreferences p = eventPrefs();
        if (id == null || p.contains(id)) return;
        SharedPreferences.Editor edit = p.edit().putInt(id, message.date);
        Map<String, Object> seen = new java.util.HashMap<>(p.getAll());
        seen.put(id, message.date);
        if (seen.size() > MAX_KEYS) trim(edit, new ArrayList<>(seen.entrySet()));
        seenScopes = null;
        edit.apply();
    }

    // Separate pending native acknowledgements from the bounded display-suppression history.
    // Historical seen events are not migrated: messagesReadContent notifications also populate
    // that store, so its entries cannot establish an intentional local content-read here.
    private static SharedPreferences pendingMentionPrefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("plus_pending_mentions_v1", Context.MODE_PRIVATE);
    }

    public static final class PendingMention {
        private final String key;
        public final int id, editDate, date;
        PendingMention(String key, int id, int editDate, int date) {
            this.key = key;
            this.id = id;
            this.editDate = editDate;
            this.date = date;
        }
        public boolean matches(TLRPC.Message message) {
            return message != null && message.mentioned && message.id == id
                    && message.edit_date == editDate && message.date == date;
        }
    }

    /** Record explicit local content-read intent, not an incoming read notification.
     * Disk writes are on storage queue, ordered before a later reconciliation scan.
     */
    public static void recordPendingMention(int account, long did, TLRPC.Message message) {
        if (message == null || !message.mentioned || !message.media_unread || message.id <= 0
                || message.date <= 0 || !PlusGhost.readsHidden(account, did)
                || DialogObject.isEncryptedDialog(did)
                || org.telegram.messenger.MessageObject.getDialogId(message) != did) return;
        // These scopes have no automatic read-on-send path. Do not fill the
        // bounded pending queue with entries that can never be acknowledged.
        MessagesController mc = MessagesController.getInstance(account);
        if (did == UserConfig.getInstance(account).getClientUserId() || mc.isForum(did) || mc.isMonoForum(did)) return;
        long owner = PlusUtil.archiveOwner(account);
        String scope = userKey(owner, did, 0);
        if (scope == null) return;
        String id = scope + ":m:" + message.id + ":" + message.edit_date;
        int date = message.date;
        org.telegram.messenger.MessagesStorage.getInstance(account).getStorageQueue().postRunnable(() -> {
            if (!PlusUtil.ownsArchive(account, owner)) return;
            synchronized (PlusReadLedger.class) {
                SharedPreferences p = pendingMentionPrefs();
                // Do not silently evict pending events. Saturation is a diagnostic, not remote authority.
                if (!p.contains(id) && p.getAll().size() >= MAX_KEYS) {
                    org.telegram.messenger.FileLog.e("Hanako pending mention ledger full");
                    return;
                }
                if (!p.edit().putInt(id, date).commit()) {
                    org.telegram.messenger.FileLog.e("Hanako pending mention ledger write failed");
                }
            }
        });
    }

    // Storage queue only, with an owner check before reading this account's private state.
    public static synchronized ArrayList<PendingMention> pendingMentions(int account, long owner, long did) {
        ArrayList<PendingMention> result = new ArrayList<>();
        if (!PlusUtil.ownsArchive(account, owner)) return result;
        String scope = userKey(owner, did, 0);
        if (scope == null) return result;
        String prefix = scope + ":m:";
        for (Map.Entry<String, ?> entry : pendingMentionPrefs().getAll().entrySet()) {
            if (!entry.getKey().startsWith(prefix) || !(entry.getValue() instanceof Integer date) || date <= 0) continue;
            String[] parts = entry.getKey().substring(prefix.length()).split(":", -1);
            if (parts.length != 2) continue;
            try {
                int id = Integer.parseInt(parts[0]), edit = Integer.parseInt(parts[1]);
                if (id > 0) result.add(new PendingMention(entry.getKey(), id, edit, date));
            } catch (NumberFormatException ignored) { }
        }
        result.sort((a, b) -> Integer.compare(a.id, b.id));
        return result;
    }

    public static synchronized boolean stillPendingMention(int account, long owner, PendingMention item) {
        return PlusUtil.ownsArchive(account, owner) && pendingMentionPrefs().getInt(item.key, 0) == item.date;
    }

    /** Only after an actually admitted native message-content acknowledgement succeeds. */
    public static void retirePendingMentions(int account, long owner, ArrayList<PendingMention> acknowledged) {
        org.telegram.messenger.MessagesStorage.getInstance(account).getStorageQueue().postRunnable(() -> {
            if (!PlusUtil.ownsArchive(account, owner)) return;
            synchronized (PlusReadLedger.class) {
                SharedPreferences p = pendingMentionPrefs();
                SharedPreferences.Editor edit = p.edit();
                for (PendingMention item : acknowledged) {
                    if (p.getInt(item.key, 0) == item.date) edit.remove(item.key);
                }
                if (!edit.commit()) org.telegram.messenger.FileLog.e("Hanako pending mention acknowledgement write failed");
            }
        });
    }

    public static boolean seenMention(int account, long did, TLRPC.Message message) {
        return message.media_unread && seenMentionRevision(account, did, message);
    }

    /** getUnreadMentions already establishes membership even without the media flag. */
    public static boolean seenMentionRevision(int account, long did, TLRPC.Message message) {
        if (!message.mentioned || message.date <= 0 || !PlusGhost.readsHidden(account, did)) return false;
        String id = mentionKey(account, did, message);
        return id != null && eventPrefs().getInt(id, 0) == message.date;
    }

    private static String reactionKey(String scope, int mid, TLRPC.MessagePeerReaction event) {
        return event == null || !event.unread ? null : reactionIdentity(scope, mid, event);
    }

    private static String reactionIdentity(String scope, int mid, TLRPC.MessagePeerReaction event) {
        if (event == null || event.date <= 0) {
            return null;
        }
        long sender = DialogObject.getPeerDialogId(event.peer_id);
        if (sender == 0) {
            return null;
        }
        String action;
        if (event.reaction instanceof TLRPC.TL_reactionEmoji) {
            String emoji = ((TLRPC.TL_reactionEmoji) event.reaction).emoticon;
            if (emoji == null || emoji.isEmpty()) return null;
            action = "e" + emoji;
        } else if (event.reaction instanceof TLRPC.TL_reactionCustomEmoji) {
            long documentId = ((TLRPC.TL_reactionCustomEmoji) event.reaction).document_id;
            if (documentId == 0) return null;
            action = "c" + documentId;
        } else {
            return null; // No usable event identity; leave it unread.
        }
        return scope + ":" + mid + ":" + sender + ":" + event.date + ":" + action;
    }

    /** A reaction can arrive on an old message: retain event identity, not a message-id cutoff. */
    public static synchronized void recordReactions(int account, long dialogId, long topicId, int mid, TLRPC.TL_messageReactions reactions) {
        if (mid <= 0 || !PlusGhost.readsHidden(account, dialogId)) {
            return;
        }
        String scope = key(account, dialogId, topicId);
        if (scope == null || reactions == null || reactions.recent_reactions == null) {
            return;
        }
        SharedPreferences p = eventPrefs();
        Map<String, Object> seen = null;
        SharedPreferences.Editor edit = null;
        for (TLRPC.MessagePeerReaction reaction : reactions.recent_reactions) {
            String id = reactionKey(scope, mid, reaction);
            if (id == null) continue;
            // Read All visits every loaded message. Snapshot only on the first new event.
            if (seen == null) {
                if (p.contains(id)) continue;
                seen = new java.util.HashMap<>(p.getAll());
                edit = p.edit();
            }
            if (!seen.containsKey(id)) {
                seen.put(id, reaction.date);
                edit.putInt(id, reaction.date);
            }
        }
        if (seen == null) return;
        if (seen.size() > MAX_KEYS) trim(edit, new ArrayList<>(seen.entrySet()));
        seenScopes = null;
        edit.apply();
    }

    /** A stale mentions row can point at an already-clamped message or only a truncated seen event. */
    public static boolean hasNewUnreadReaction(int account, long dialogId, long topicId, TLRPC.Message message) {
        String scope = key(account, dialogId, topicId);
        TLRPC.TL_messageReactions reactions = message.reactions;
        if (scope == null || reactions == null || reactions.recent_reactions == null) return false;
        SharedPreferences p = eventPrefs();
        for (TLRPC.MessagePeerReaction event : reactions.recent_reactions) {
            if (event == null || !event.unread) continue;
            String id = reactionIdentity(scope, message.id, event);
            if (id == null || p.getInt(id, 0) != event.date) return true;
        }
        return false;
    }

    public static boolean onlySeenReactions(int account, long dialogId, long topicId, int mid, TLRPC.TL_messageReactions reactions) {
        if (mid <= 0 || !completeReactionList(reactions) || reactions.recent_reactions.isEmpty()) return false;
        String scope = key(account, dialogId, topicId);
        if (scope == null || !PlusGhost.readsHidden(account, dialogId)) return false;
        // A reaction we sent is not an incoming unread. On a clamped copy the other
        // peers still need their receipts; a newly arrived reaction on this same message wins.
        long self = UserConfig.getInstance(account).getClientUserId();
        boolean hasUnread = false;
        for (TLRPC.MessagePeerReaction event : reactions.recent_reactions) {
            if (event == null) return false;
            hasUnread |= event.unread;
        }
        SharedPreferences p = eventPrefs();
        HashSet<String> unique = new HashSet<>();
        for (TLRPC.MessagePeerReaction event : reactions.recent_reactions) {
            String id = reactionIdentity(scope, mid, event);
            if (id == null || !unique.add(id)) return false;
            boolean outgoing = !event.unread && self > 0 && event.peer_id != null && event.peer_id.user_id == self;
            if (!outgoing && (!hasUnread || event.unread) && p.getInt(id, 0) != event.date) return false;
        }
        return true;
    }

    private static boolean completeReactionList(TLRPC.TL_messageReactions reactions) {
        if (reactions == null || reactions.min || reactions.reactions_as_tags || reactions.results == null
                || reactions.recent_reactions == null) return false;
        int remaining = reactions.recent_reactions.size();
        for (TLRPC.ReactionCount result : reactions.results) {
            if (result == null || result.count <= 0 || result.count > remaining) return false;
            remaining -= result.count;
        }
        return remaining == 0;
    }

    /** In a live full update every unread flag was explicitly clear, including send-as-channel
     * echoes. This is not a cache/read receipt and does not hide a message in an unread page. */
    public static boolean readOnlyReactionUpdate(int account, long did, TLRPC.TL_messageReactions reactions) {
        if (!completeReactionList(reactions)) return false;
        boolean hidden = PlusGhost.readsHidden(account, did);
        long self = UserConfig.getInstance(account).getClientUserId();
        if (!hidden && (self <= 0 || reactions.recent_reactions.isEmpty())) return false;
        HashSet<String> ids = new HashSet<>();
        for (TLRPC.MessagePeerReaction event : reactions.recent_reactions) {
            if (event == null || event.unread) return false;
            // Keep normal reconciliation unless every listed reaction demonstrably came from us.
            if (!hidden && (event.peer_id == null || event.peer_id.user_id != self)) return false;
            String id = reactionIdentity("", 0, event);
            if (id == null || !ids.add(id)) return false;
        }
        return true;
    }

    /** Mask only replayed, fully identified events while read receipts are hidden. */
    public static void clampReactions(int account, long dialogId, long topicId, int mid, TLRPC.TL_messageReactions reactions) {
        if (mid <= 0 || reactions == null || reactions.recent_reactions == null || !PlusGhost.readsHidden(account, dialogId)) {
            return;
        }
        String scope = key(account, dialogId, topicId);
        if (scope == null) {
            return;
        }
        SharedPreferences p = eventPrefs();
        for (TLRPC.MessagePeerReaction reaction : reactions.recent_reactions) {
            String id = reactionKey(scope, mid, reaction);
            if (id != null && p.getInt(id, 0) == reaction.date) {
                reaction.unread = false;
            }
        }
    }

    /** Pull a server dialog up to the local read point.
     * Reaction totals are independent: new reactions can arrive on already-read messages.
     */
    public static void clamp(int account, TLRPC.Dialog d) {
        clamp(account, d, false);
    }

    /** The inbox point in a cached row may be our own local write, not a server acknowledgement. */
    public static void clamp(int account, TLRPC.Dialog d, boolean fromCache) {
        if (d == null || d.id == 0) {
            return;
        }
        String k = key(account, d.id, 0);
        int local = get(k);
        if (local == 0) {
            return;
        }
        if (!fromCache && d.read_inbox_max_id >= local) {
            forget(k, local);
            return;
        }
        if (!PlusGhost.readsHidden(account, d.id)) return;
        // Cache rows can contain our own point next to an older server counter.
        d.read_inbox_max_id = Math.max(d.read_inbox_max_id, local);
        if (d.top_message <= 0) return;
        if (d.top_message <= local) {
            d.unread_count = 0;
            // A mention can be edited in below the read point. Match its revision separately.
        } else {
            // ids are monotonic per channel / per account, so this is an upper bound for every chat type
            d.unread_count = Math.min(d.unread_count, d.top_message - local);
        }
    }

    /** Restore the local inbox point before a discussion chooses which replies to load. */
    public static synchronized int clampDiscussion(int account, TLRPC.TL_messages_discussionMessage discussion) {
        if (discussion == null || discussion.messages == null) {
            return 0;
        }
        // ChatActivity uses the last available message as the thread root.
        for (int i = discussion.messages.size() - 1; i >= 0; i--) {
            TLRPC.Message root = discussion.messages.get(i);
            if (root == null || root instanceof TLRPC.TL_messageEmpty) {
                continue;
            }
            if (root.id <= 0) {
                return 0;
            }
            long dialogId = DialogObject.getPeerDialogId(root.peer_id);
            String k = key(account, dialogId, root.id);
            int local = get(k);
            if (local == 0) {
                return 0;
            }
            if (discussion.read_inbox_max_id >= local) {
                forget(k, local);
                return 0;
            }
            if (!PlusGhost.readsHidden(account, dialogId)) return 0;
            discussion.read_inbox_max_id = local;
            if (discussion.max_id > 0) {
                discussion.unread_count = Math.min(discussion.unread_count, Math.max(0, discussion.max_id - local));
            }
            return local;
        }
        return 0;
    }

    /** Cached topic rows and storage callbacks cannot acknowledge hidden reads. */
    public static void clampTopic(int account, long dialogId, TLRPC.TL_forumTopic t, boolean fromCache) {
        if (t == null || t.id <= 0) {
            return;
        }
        String k = key(account, dialogId, t.id);
        int local = get(k);
        if (local == 0) {
            return;
        }
        if (!fromCache && t.read_inbox_max_id >= local) {
            forget(k, local);
            return;
        }
        if (!PlusGhost.readsHidden(account, dialogId)) return;
        t.read_inbox_max_id = Math.max(t.read_inbox_max_id, local);
        if (t.top_message <= 0) return;
        if (t.top_message <= local) {
            t.unread_count = 0;
        } else {
            t.unread_count = Math.min(t.unread_count, t.top_message - local);
        }
    }
}
