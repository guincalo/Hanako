#!/usr/bin/env python3
"""Stage->UI and UI->idle delayed delivery witnesses using production method bodies."""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path("TMessagesProj/src/main/java")
chat = (root / "org/telegram/ui/ChatActivity.java").read_text()
ledger = (root / "it/belloworld/mercurygram/PlusReadLedger.java").read_text()
badge = (root / "org/telegram/messenger/GhostBadgeRead.java").read_text()
assert "&& it.belloworld.mercurygram.PlusReadLedger.hasNewUnreadReaction(currentAccount, did, (long) args[4], msgId, reactions)" in chat


def method(source, signature):
    start = source.index(signature)
    return source[start:source.index("\n    }", start) + 6]


java = r"""
import java.util.*;
class Replay {
    static boolean hidden = true;
    static int checks;
    static void check(boolean b,String label) { if (!b) throw new AssertionError(label); checks++; }
    static class PlusGhost { static boolean readsHidden(int a,long did){return hidden;} }
    static class DialogObject { static long getPeerDialogId(TLRPC.Peer p){return p==null?0:p.user_id;} }
    static class SharedPreferences extends HashMap<String,Integer> { int getInt(String k,int d){return getOrDefault(k,d);} }
    static class TLRPC {
        static class Peer { long user_id=12; }
        static class TL_reactionEmoji { String emoticon = "heart"; }
        static class TL_reactionCustomEmoji { long document_id; }
        static class MessagePeerReaction { boolean unread=true; int date=123; Peer peer_id=new Peer(); Object reaction=new TL_reactionEmoji();}
        static class TL_messageReactions { ArrayList<MessagePeerReaction> recent_reactions=new ArrayList<>(List.of(new MessagePeerReaction())); }
        static class Message { int id=5; boolean media_unread=true; TL_messageReactions reactions=new TL_messageReactions(); }
    }
    static class MessageObject {
        int currentAccount;
        boolean scheduled,deleted,mgDeletedGhost,forceUpdate,reactionsChanged;
        TLRPC.Message messageOwner=new TLRPC.Message();
        long getDialogId(){return -5;}
        int getId(){return messageOwner.id;}
        boolean isVoice(){return false;}
        boolean isRoundVideo(){return false;}
        static boolean hasUnreadReactions(TLRPC.Message m){return m.reactions.recent_reactions.stream().anyMatch(x->x.unread);}
        static void updateReactions(TLRPC.Message m, TLRPC.TL_messageReactions r){m.reactions=r;}
    }
    static class MessagesController {
        int currentAccount;
        long getReactionTopicId(long did,TLRPC.Message m){return 9;}
    }
    MessagesController getMessagesController(){return new MessagesController();}
    static class PlusReadLedger {
        static SharedPreferences p=new SharedPreferences();
        static SharedPreferences eventPrefs(){return p;}
        static String key(int a,long did,long topic){return a + ":" + did + ":" + topic;}
        static boolean seenMention(int a,long did,TLRPC.Message m){return false;}
        static void localRead(TLRPC.TL_messageReactions r) {
            for (var event : r.recent_reactions) if (event.unread) p.put(reactionIdentity(key(0,-5,9),5,event),event.date);
        }
"""
java += "\n".join(method(ledger, sig) for sig in (
    "private static String reactionKey(",
    "private static String reactionIdentity(",
    "public static boolean hasNewUnreadReaction(int account, long dialogId, long topicId, int mid",
    "public static void clampReactions(",
))
java += "\n}\nstatic class GhostBadgeRead {\n" + method(badge, "public static void clampLoaded(") + "\n}\n"
java += method(chat, "private boolean applyReactionUpdate(").replace("org.telegram.messenger.GhostBadgeRead","GhostBadgeRead")
java += r"""
    static void testBodies() {
        var replay = new Replay();
        var wire = new TLRPC.TL_messageReactions();
        check(PlusReadLedger.hasNewUnreadReaction(0,-5,9,5,wire), "raw payload initially fresh on stage queue");
        PlusReadLedger.localRead(new TLRPC.TL_messageReactions()); // older UI copy read before the queued callback
        check(!PlusReadLedger.hasNewUnreadReaction(0,-5,9,5,wire), "late exact echo cannot raise fresh badge after UI read");
        var target = new MessageObject();
        check(replay.applyReactionUpdate(target,-5,wire), "valid delayed payload delivered");
        check(!MessageObject.hasUnreadReactions(target.messageOwner), "deferred display rechecks local proof before resurrecting event");
        var old = new TLRPC.TL_messageReactions();
        old.recent_reactions.get(0).date++;
        check(PlusReadLedger.hasNewUnreadReaction(0,-5,9,5,old), "new revision still fresh at first UI boundary");
        PlusReadLedger.localRead(old); // another local read after UI notification, before doOnIdle callback
        check(replay.applyReactionUpdate(target,-5,old), "deferred callback really runs");
        check(!MessageObject.hasUnreadReactions(target.messageOwner), "read occurring between UI stages still wins");
        var newOne = new TLRPC.TL_messageReactions();
        newOne.recent_reactions.get(0).date += 2;
        check(replay.applyReactionUpdate(target,-5,newOne) && MessageObject.hasUnreadReactions(target.messageOwner), "genuinely new reaction on same message survives");
        hidden = false;
        check(replay.applyReactionUpdate(target,-5,new TLRPC.TL_messageReactions()) && MessageObject.hasUnreadReactions(target.messageOwner), "normal mode retains native flags");
        target.deleted = true;
        check(!replay.applyReactionUpdate(target,-5,wire), "deleted object never rehydrated");
        System.out.println(checks + " reaction delivery race checks passed");
    }
    public static void main(String[] args) { testBodies(); }
}
"""
with tempfile.TemporaryDirectory() as work:
    src = Path(work) / "Replay.java"
    src.write_text(java)
    jvm = os.getenv("JAVA", "java")
    ecj = os.getenv("ECJ_JAR")
    compiler = [jvm, "-jar", ecj, "-17", "-nowarn"] if ecj else [jvm, "-m", "jdk.compiler/com.sun.tools.javac.Main", "-source", "17", "-target", "17", "-Xlint:-options"]
    subprocess.run(compiler + [str(src)], check=True)
    subprocess.run([jvm, "-cp", work, "Replay"], check=True)
