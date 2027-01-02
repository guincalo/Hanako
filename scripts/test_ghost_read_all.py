#!/usr/bin/env python3
"""Replay the production Ghost Read All scanner with a held request and storage queue.

This proves membership and callback gates; PlusReadLedger's separate host test
checks exact identities and the preference commit. No Telegram account is used.
"""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path("TMessagesProj/src/main/java/org/telegram")
source = (root / "messenger/GhostBadgeRead.java").read_text()
chat = (root / "ui/ChatActivity.java").read_text()
assert "if (readAllGhostBadges(true)) return;" in chat
assert "if (readAllGhostBadges(false)) return;" in chat
assert "revision == (mentions ? mentionCountGeneration : reactionCountGeneration)" in chat
production = "static " + source[source.index("public final class GhostBadgeRead"):]

adapters = r"""
import java.util.*;
import java.util.function.*;
class Replay {
    static boolean hidden = true, active = true, canWrite = true;
    static long owner = 42;
    static int checks;
    static Set<String> seen = new HashSet<>();
    static int writes;
    static final class AndroidUtilities {
        static Runnable timer;
        static void runOnUIThread(Runnable r) { r.run(); }
        static void runOnUIThread(Runnable r, long delay) { timer = r; }
        static void cancelRunOnUIThread(Runnable r) { if (timer == r) timer = null; }
    }
    static final class PlusGhost {
        static boolean readsHidden(int a, long d) { return hidden; }
    }
    static final class PlusUtil {
        static long archiveOwner(int a) { return owner; }
        static boolean ownsArchive(int a, long o) { return owner == o; }
    }
    static class TLObject { static final int FLAG_2 = 4; }
    static class TLRPC {
        static class InputPeer {}
        static class TL_inputPeerEmpty extends InputPeer {}
        static class BadgeRequest extends TLObject { InputPeer peer; int offset_id, limit, flags, top_msg_id; }
        static class TL_messages_getUnreadMentions extends BadgeRequest {}
        static class TL_messages_getUnreadReactions extends BadgeRequest {}
        static class Message {
            long did = -5, topic;
            int id, edit_date = 1;
            boolean mentioned = true, from_scheduled, media_unread = true, voice, played;
            Reactions reactions = new Reactions();
            Message(int id) { this.id = id; }
        }
        static class Reactions {
            String id = "old";
            boolean unread = true;
        }
        static class TL_messageEmpty extends Message { TL_messageEmpty() { super(1); } }
        static class messages_Messages extends TLObject {
            ArrayList<Message> messages = new ArrayList<>();
            int next_rate, offset_id_offset, count, flags;
            Object search_flood;
            boolean inexact;
        }
        static class TL_messages_messages extends messages_Messages {}
        static class TL_messages_messages_layer215 extends messages_Messages {}
        static class TL_messages_messagesNotModified extends messages_Messages {}
    }
    static class DialogObject { static boolean isEncryptedDialog(long did) { return did == 0; } }
    static class MessageObject {
        int currentAccount;
        boolean scheduled, deleted, mgDeletedGhost, forceUpdate, voice, round;
        boolean isVoice() { return voice; }
        boolean isRoundVideo() { return round; }
        static boolean hasUnreadReactions(TLRPC.Message m) { return m.reactions.unread; }
        TLRPC.Message messageOwner;
        long getDialogId() { return messageOwner.did; }
        int getId() { return messageOwner.id; }
        static long getDialogId(TLRPC.Message m) { return m.did; }
    }
    static class PlusReadLedger {
        static String key(TLRPC.Message m, boolean mentions, long topic) {
            return m.did + ":" + m.id + ":" + (mentions ? "m:" + m.edit_date : "r:" + topic + ":" + m.reactions.id);
        }
        static boolean recordSeenPage(int account, long o, long did, boolean mentions,
                                      ArrayList<TLRPC.Message> messages, ArrayList<Long> topics) {
            if (o != owner || !hidden || !canWrite) return false;
            for (int i = 0; i < messages.size(); i++) seen.add(key(messages.get(i), mentions, topics.get(i)));
            writes++;
            return true;
        }
        static boolean seenMention(int a, long did, TLRPC.Message m) {
            return m.media_unread && (m.played || (!m.voice && seenMentionRevision(a, did, m)));
        }
        static boolean seenMentionRevision(int a, long did, TLRPC.Message m) { return seen.contains(key(m, true, 0)); }
        static boolean onlySeenReactions(int a, long did, long topic, int mid, TLRPC.Reactions reaction) {
            TLRPC.Message m = new TLRPC.Message(mid); m.did = did; m.reactions = reaction;
            return seen.contains(key(m, false, topic));
        }
        static void clampReactions(int a, long d, long t, int mid, TLRPC.Reactions reactions) {
            if (onlySeenReactions(a, d, t, mid, reactions)) reactions.unread = false;
        }
    }
    static class StorageQueue {
        ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        void postRunnable(Runnable task) { jobs.add(task); }
        void run() { jobs.remove().run(); }
    }
    static class MessagesStorage { StorageQueue q = new StorageQueue(); StorageQueue getStorageQueue() { return q; } }
    static class Network {
        record Pending(TLRPC.BadgeRequest req, BiConsumer<TLObject,Object> receiver) {}
        ArrayDeque<Pending> pending = new ArrayDeque<>();
        int count, cancelled;
        int sendRequest(TLObject req, BiConsumer<TLObject,Object> callback) {
            check(req instanceof TLRPC.BadgeRequest, "read-only request type");
            pending.add(new Pending((TLRPC.BadgeRequest) req, callback));
            return ++count;
        }
        void cancelRequest(int token, boolean notify) { cancelled = token; }
        void reply(TLObject value) { pending.remove().receiver.accept(value, null); }
    }
    static class GhostReadRepair {
        int recounts;
        void recountBadge(long did, long topic, boolean mentions) { recounts++; }
    }
    static class MessagesController {
        int currentAccount;
        final GhostReadRepair ghostReadRepair = new GhostReadRepair();
        final Network net = new Network();
        final MessagesStorage db = new MessagesStorage();
        Network getConnectionsManager() { return net; }
        MessagesStorage getMessagesStorage() { return db; }
        TLRPC.InputPeer getInputPeer(long did) { return new TLRPC.InputPeer(); }
        long getReactionTopicId(long did, TLRPC.Message message) { return message.topic; }
        boolean isMonoForum(long did) { return false; }
        TLRPC.TL_messages_getUnreadReactions unreadReactionRequest(long did, long topic) {
            var req = new TLRPC.TL_messages_getUnreadReactions(); req.peer = getInputPeer(did);
            req.top_msg_id = (int)topic; return req;
        }
    }
    static int verdict = -2;
    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }
    static TLRPC.messages_Messages page(int newest, int size, int total, int topic) {
        var res = new TLRPC.messages_Messages(); res.count = total;
        for (int id = newest; id > newest-size; id--) {
            TLRPC.Message msg = new TLRPC.Message(id); msg.topic = topic; res.messages.add(msg);
        }
        return res;
    }
    static MessagesController start(boolean mentions, int topic) {
        var mc = new MessagesController();
        verdict = -2; hidden = active = canWrite = true; owner = 42; writes = 0; seen.clear();
        GhostBadgeRead.readAll(mc, -5, topic, mentions, () -> active, result -> verdict = result ? 1 : 0);
        return mc;
    }
    static void testBodies() {
        var mc = start(true, 0);
        mc.net.reply(page(90, 46, 46, 0));
        check(verdict == -2 && seen.isEmpty() && mc.ghostReadRepair.recounts == 0, "queued durable write not a completed Read All");
        mc.db.q.run();
        check(verdict == 1 && seen.size() == 46 && writes == 1, "all 46 members, including offscreen, recorded once");
        check(mc.ghostReadRepair.recounts == 1 && mc.net.count == 1, "separate recount, no write RPC");
        var edited = page(90, 1, 1, 0); edited.messages.get(0).edit_date++;
        GhostBadgeRead.count(mc, -5, 0, true, 100, edited, () -> true, c -> verdict = c);
        check(verdict == 1, "new same-ID mention revision after Read All stays unread");
        var loadedMention = new MessageObject();
        loadedMention.messageOwner = new TLRPC.Message(90);
        GhostBadgeRead.clampLoaded(mc, -5, 0, true, loadedMention);
        check(!loadedMention.messageOwner.media_unread && loadedMention.forceUpdate, "loaded exact mention flag converges");
        var loadedEdit = new MessageObject();
        loadedEdit.messageOwner = edited.messages.get(0);
        GhostBadgeRead.clampLoaded(mc, -5, 0, true, loadedEdit);
        check(loadedEdit.messageOwner.media_unread, "loaded edited mention remains unread");
        var loadedVoice = new MessageObject();
        loadedVoice.messageOwner = new TLRPC.Message(90);
        loadedVoice.messageOwner.voice = true;
        GhostBadgeRead.clampLoaded(mc, -5, 0, true, loadedVoice);
        check(loadedVoice.messageOwner.media_unread, "mention read-all does not mark audio played");
        loadedVoice.messageOwner.played = true;
        GhostBadgeRead.clampLoaded(mc, -5, 0, true, loadedVoice);
        check(!loadedVoice.messageOwner.media_unread, "actual played audio survives stale loaded bit");

        mc = start(false, 8);
        mc.net.reply(page(20, 3, 3, 8)); mc.db.q.run();
        check(verdict == 1 && seen.size() == 3 && writes == 1, "3 offscreen hearts retained under exact topic");
        var reacted = page(20, 1, 1, 8); reacted.messages.get(0).reactions.id = "new";
        GhostBadgeRead.count(mc, -5, 8, false, 30, reacted, () -> true, c -> verdict = c);
        check(verdict == 1, "new same-ID reaction after Read All stays unread");
        GhostBadgeRead.count(mc, -5, 8, false, 30, page(20, 3, 3, 8), () -> true, c -> verdict = c);
        check(verdict == 0, "three exact replayed members remain seen");
        var loadedReaction = new MessageObject();
        loadedReaction.messageOwner = page(20, 1, 1, 8).messages.get(0);
        GhostBadgeRead.clampLoaded(mc, -5, 8, false, loadedReaction);
        check(!loadedReaction.messageOwner.reactions.unread && loadedReaction.forceUpdate, "loaded exact reaction flag converges");
        var newReaction = new MessageObject();
        newReaction.messageOwner = reacted.messages.get(0);
        GhostBadgeRead.clampLoaded(mc, -5, 8, false, newReaction);
        check(newReaction.messageOwner.reactions.unread, "loaded newer reaction remains unread");
        var otherTopic = new MessageObject();
        otherTopic.messageOwner = page(20, 1, 1, 9).messages.get(0);
        GhostBadgeRead.clampLoaded(mc, -5, 8, false, otherTopic);
        check(otherTopic.messageOwner.reactions.unread, "loaded sibling topic not masked");
        var deleted = new MessageObject();
        deleted.messageOwner = page(20, 1, 1, 8).messages.get(0);
        deleted.deleted = true;
        GhostBadgeRead.clampLoaded(mc, -5, 8, false, deleted);
        check(deleted.messageOwner.reactions.unread, "deleted loaded copy has no read authority");

        mc = start(true, 9);
        mc.net.reply(page(300, 100, 103, 9)); mc.db.q.run();
        check(verdict == -2 && seen.size() == 100, "first page cannot complete 103");
        check(mc.net.pending.element().req.offset_id == 201 && mc.net.pending.element().req.top_msg_id == 9, "next uses exclusive ID in same topic");
        mc.net.reply(page(200, 3, 103, 9)); mc.db.q.run();
        check(verdict == 1 && seen.size() == 103 && writes == 2, "pagination covers all 103, one commit per page");
        GhostBadgeRead.count(mc, -5, 9, true, 301, page(300, 100, 103, 9), () -> true, c -> verdict = c);
        check(mc.net.pending.element().req.offset_id == 201, "recount consumes the already-returned first page");
        mc.net.reply(page(200, 3, 103, 9));
        check(verdict == 0, "pagination recount reduces only exact seen revisions");

        // A slice may carry its absolute offset. Page two starts after the first 100.
        mc = start(false, 9);
        mc.net.reply(page(300, 100, 103, 9)); mc.db.q.run();
        var last = page(200, 3, 103, 9);
        last.flags |= 4; last.offset_id_offset = 100;
        mc.net.reply(last);
        check(verdict == -2 && mc.db.q.jobs.size() == 1, "contiguous explicit page position accepted");
        mc.db.q.run();
        check(verdict == 1 && seen.size() == 103, "all reactions persisted at explicit position");
        GhostBadgeRead.count(mc, -5, 9, false, 301, page(300, 100, 103, 9), () -> true, c -> verdict = c);
        mc.net.reply(last);
        check(verdict == 0, "explicit position also accepted during recount");
        for (int position : new int[]{0, 99, 101}) {
            mc = start(true, 9);
            mc.net.reply(page(300, 100, 103, 9)); mc.db.q.run();
            last.offset_id_offset = position;
            mc.net.reply(last);
            check(verdict == 0 && writes == 1 && seen.size() == 100, "skip or overlap rejected before writing");
        }

        mc = start(true, 8);
        mc.net.reply(page(300, 100, 103, 8)); mc.db.q.run();
        mc.net.reply(page(201, 3, 103, 8));
        check(verdict == 0 && seen.size() == 100 && mc.ghostReadRepair.recounts == 0, "duplicate across pages leaves unknown badge, earlier exact records valid");
        mc = start(false, 8);
        mc.net.reply(page(20, 2, 2, 9));
        check(verdict == 0 && writes == 0, "wrong topic never retained");
        mc = start(true, 0);
        var wrong = page(20, 2, 2, 0); wrong.messages.get(1).did = -9;
        mc.net.reply(wrong);
        check(verdict == 0 && writes == 0, "wrong dialog never retained");
        mc = start(true, 0);
        var bogus = page(20, 2, 2, 0); bogus.inexact = true;
        mc.net.reply(bogus);
        check(verdict == 0 && writes == 0, "inexact members cannot clear all");
        mc = start(true, 0);
        mc.net.reply(page(300, 100, 103, 0)); mc.db.q.run();
        mc.net.reply(page(200, 3, 104, 0));
        check(verdict == 0 && seen.size() == 100, "changed total aborts next page");
        mc = start(true, 0);
        mc.net.reply(page(20, 1, 1, 0)); canWrite = false; mc.db.q.run();
        check(verdict == 0 && mc.ghostReadRepair.recounts == 0, "failed persistence does not publish or recount zero");
        mc = start(true, 0);
        owner++;
        mc.net.reply(page(20, 1, 1, 0));
        check(verdict == 0 && writes == 0, "account switch discards late reply");
        mc = start(false, 8); active = false;
        mc.net.reply(page(20, 3, 3, 8));
        check(verdict == 0 && writes == 0, "same-count live replacement invalidates pending click");
        mc = start(false, 8); AndroidUtilities.timer.run();
        mc.net.reply(page(20, 3, 3, 8));
        check(verdict == 0 && writes == 0, "late reply after timeout has no effect");
        check(mc.net.cancelled == 1, "timeout cancels exact outstanding token");
        var closed = new MessagesController(); verdict = -2;
        Runnable cancel = GhostBadgeRead.readAll(closed, -5, 0, false, () -> true, result -> verdict = result ? 1 : 0);
        cancel.run();
        closed.net.reply(page(20, 1, 1, 0));
        check(closed.net.cancelled == 1 && verdict == -2 && writes == 0, "scope close cancels token without applying late reply");
        mc = start(true, 0);
        mc.net.reply(new TLRPC.TL_messages_messagesNotModified());
        check(verdict == 0 && mc.ghostReadRepair.recounts == 0, "not modified is not exact empty");
        mc = start(true, 0);
        mc.net.reply(page(0, 0, 0, 0));
        check(verdict == 1 && writes == 0 && mc.ghostReadRepair.recounts == 1, "exact empty still performs reconciled recount");
        System.out.println(checks + " Read All scanner checks passed");
    }
    public static void main(String[] args) { testBodies(); }
"""
with tempfile.TemporaryDirectory() as work:
    src = Path(work) / "Replay.java"
    src.write_text(adapters + production + "\n}\n")
    java = os.getenv("JAVA", "java")
    ecj = os.getenv("ECJ_JAR")
    compiler = [java, "-jar", ecj, "-17", "-nowarn"] if ecj else [java, "-m", "jdk.compiler/com.sun.tools.javac.Main", "-source", "17", "-target", "17", "-Xlint:-options"]
    subprocess.run(compiler + [str(src)], check=True)
    subprocess.run([java, "-cp", work, "Replay"], check=True)
