package org.telegram.messenger;

import it.belloworld.mercurygram.PlusGhost;
import it.belloworld.mercurygram.PlusReadLedger;
import it.belloworld.mercurygram.PlusUtil;

import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/** Read All in Ghost mode: retrieve membership, not a bulk server read. */
public final class GhostBadgeRead {
    static final int PAGE_SIZE = 100;
    private static final long TIMEOUT_MS = 15_000;

    private GhostBadgeRead() {}

    public static Runnable readAll(MessagesController mc, long did, long topic, boolean mentions,
                                   BooleanSupplier active, Consumer<Boolean> complete) {
        Scan scan = new Scan(mc, did, topic, mentions, true, 0, active, result -> {
            if (result >= 0) mc.ghostReadRepair.recountBadge(did, topic, mentions);
            complete.accept(result >= 0);
        });
        scan.start(null);
        return scan::cancel;
    }

    /** Continue a partial recount without pretending the first page was the full set. */
    static void count(MessagesController mc, long did, long topic, boolean mentions, int top,
                      TLRPC.messages_Messages first, BooleanSupplier active, Consumer<Integer> complete) {
        new Scan(mc, did, topic, mentions, false, top, active, complete).start(first);
    }

    /** Update only loaded copies of the exact revisions retained by the ledger. */
    public static void clampLoaded(MessagesController mc, long did, long topic, boolean mentions, MessageObject item) {
        if (item == null || item.currentAccount != mc.currentAccount || item.getDialogId() != did
                || item.scheduled || item.deleted || item.mgDeletedGhost || item.getId() != item.messageOwner.id) return;
        TLRPC.Message message = item.messageOwner;
        long scope = mc.getReactionTopicId(did, message);
        if (topic != 0 && scope != topic) return;
        if (mentions) {
            // The ledger distinguishes a bulk badge read from actual audio playback.
            if (PlusReadLedger.seenMention(mc.currentAccount, did, message)) {
                message.media_unread = false;
                item.forceUpdate = true;
            }
        } else {
            boolean unread = MessageObject.hasUnreadReactions(message);
            PlusReadLedger.clampReactions(mc.currentAccount, did, scope, message.id, message.reactions);
            if (unread && !MessageObject.hasUnreadReactions(message)) item.forceUpdate = true;
        }
    }

    private record Page(int total, int next, boolean done, ArrayList<Long> topics) {}

    /** Exact ordered pages only. An uncounted short page is the terminal vector. */
    private static Page checkedPage(TLRPC.messages_Messages result, long did, long topic, boolean mentions,
                                    int top, int offset, int consumed, int expected, ToLongFunction<TLRPC.Message> scope) {
        if (result == null || result instanceof TLRPC.TL_messages_messagesNotModified || result.messages == null
                || result.inexact || result.next_rate != 0 || result.search_flood != null) return null;
        // A slice may report the absolute position of its first member, including zero.
        if ((result.flags & TLObject.FLAG_2) != 0 && result.offset_id_offset != consumed) return null;
        final int size = result.messages.size();
        if (size > PAGE_SIZE || consumed > Integer.MAX_VALUE - size) return null;
        final int covered = consumed + size;
        final boolean uncounted = result instanceof TLRPC.TL_messages_messages
                || result instanceof TLRPC.TL_messages_messages_layer215;
        final int total = uncounted ? expected : result.count;
        if ((!uncounted && total < 0) || (expected >= 0 && total != expected)
                || (total >= 0 && (covered > total || (size == 0 && covered < total)))) return null;
        int next = offset;
        ArrayList<Long> topics = new ArrayList<>(size);
        for (TLRPC.Message item : result.messages) {
            if (item == null || item instanceof TLRPC.TL_messageEmpty || item.id <= 0
                    || (next != 0 && item.id >= next) || (top > 0 && item.id > top)
                    || item.from_scheduled || MessageObject.getDialogId(item) != did || (mentions && !item.mentioned)) return null;
            long actual = scope.applyAsLong(item);
            if (topic != 0 && actual != topic) return null;
            topics.add(actual);
            next = item.id;
        }
        // The uncounted wire variant has no promise of a total. A full page may
        // have a continuation. A counted slice must cover the advertised amount.
        boolean done = total >= 0 ? covered == total : size < PAGE_SIZE;
        return new Page(total, next, done, topics);
    }

    private static final class Scan {
        final MessagesController mc;
        final int account, top;
        final long did, topic, owner;
        final boolean mentions, record;
        final BooleanSupplier active;
        final Consumer<Integer> complete;
        final Runnable timeout = () -> finish(-1);
        int expected = -1, consumed, unread, requestToken;
        boolean finished;

        Scan(MessagesController mc, long did, long topic, boolean mentions, boolean record, int top,
             BooleanSupplier active, Consumer<Integer> complete) {
            this.mc = mc;
            this.account = mc.currentAccount;
            this.owner = PlusUtil.archiveOwner(account);
            this.did = did;
            this.topic = topic;
            this.mentions = mentions;
            this.record = record;
            this.top = top;
            this.active = active;
            this.complete = complete;
        }

        boolean current() {
            return !finished && active.getAsBoolean() && PlusUtil.ownsArchive(account, owner)
                    && PlusGhost.readsHidden(account, did);
        }

        void start(TLRPC.messages_Messages first) {
            if (did == 0 || DialogObject.isEncryptedDialog(did) || topic < 0 || topic > Integer.MAX_VALUE
                    || mc.isMonoForum(did) || !current()) {
                finish(-1);
                return;
            }
            AndroidUtilities.runOnUIThread(timeout, TIMEOUT_MS);
            if (first == null) request(0);
            else receive(0, first);
        }

        void request(int offset) {
            if (!current()) { finish(-1); return; }
            TLRPC.InputPeer peer = mc.getInputPeer(did);
            if (peer == null || peer instanceof TLRPC.TL_inputPeerEmpty) { finish(-1); return; }
            TLObject request;
            if (mentions) {
                TLRPC.TL_messages_getUnreadMentions req = new TLRPC.TL_messages_getUnreadMentions();
                req.peer = peer;
                req.offset_id = offset;
                req.limit = PAGE_SIZE;
                if (topic != 0) { req.flags |= 1; req.top_msg_id = (int) topic; }
                request = req;
            } else {
                TLRPC.TL_messages_getUnreadReactions req = mc.unreadReactionRequest(did, topic);
                req.offset_id = offset;
                req.limit = PAGE_SIZE;
                request = req;
            }
            requestToken = mc.getConnectionsManager().sendRequest(request, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
                if (finished) return;
                requestToken = 0;
                if (!current() || error != null || !(response instanceof TLRPC.messages_Messages result)) {
                    finish(-1);
                    return;
                }
                receive(offset, result);
            }));
        }

        void receive(int offset, TLRPC.messages_Messages result) {
            Page page = checkedPage(result, did, topic, mentions, top, offset, consumed, expected,
                    message -> mc.getReactionTopicId(did, message));
            if (page == null) { finish(-1); return; }
            expected = page.total;
            consumed += result.messages.size();
            if (record && !result.messages.isEmpty()) {
                // Hold just this page while the existing storage queue flushes one editor.
                mc.getMessagesStorage().getStorageQueue().postRunnable(() -> {
                    boolean written = PlusReadLedger.recordSeenPage(account, owner, did, mentions, result.messages, page.topics);
                    AndroidUtilities.runOnUIThread(() -> {
                        if (!written || !current()) { finish(-1); return; }
                        advance(page);
                    });
                });
                return;
            }
            if (!record) {
                for (int i = 0; i < result.messages.size(); ++i) {
                    TLRPC.Message item = result.messages.get(i);
                    if (!(mentions ? PlusReadLedger.seenMentionRevision(account, did, item)
                            : PlusReadLedger.onlySeenReactions(account, did, page.topics.get(i), item.id, item.reactions))) unread++;
                }
            }
            advance(page);
        }

        void advance(Page page) {
            if (page.done) finish(unread);
            else request(page.next);
        }

        void finish(int result) {
            if (finished) return;
            cancel();
            complete.accept(result);
        }

        void cancel() {
            if (finished) return;
            finished = true;
            AndroidUtilities.cancelRunOnUIThread(timeout);
            if (requestToken != 0) {
                mc.getConnectionsManager().cancelRequest(requestToken, true);
                requestToken = 0;
            }
        }
    }
}
