"""Run GhostReadRepair against deterministic Telegram replies and real SQLite.
From the repository root, use Python 3 and JDK 21 (or JAVA and ECJ_JAR).
The adapters supply queues, network, preferences and UI. No account is used.
"""
import os
import re
from pathlib import Path
import sqlite3
import subprocess
import tempfile

src = Path("TMessagesProj/src/main/java")
messenger = src / "org/telegram/messenger"
storage = (messenger / "MessagesStorage.java").read_text()
controller = (messenger / "MessagesController.java").read_text()
chat = (src / "org/telegram/ui/ChatActivity.java").read_text()
playback_start = chat.index("boolean wasUnreadMention =", chat.index("} else if (id == NotificationCenter.messagesReadContent)"))
playback_end = chat.index(";", playback_start) + 1
ui_playback = chat[playback_start:playback_end].replace("it.belloworld.mercurygram.", "")
# Same top + same number of message objects: processDialogsUpdate retains the
# current Dialog, even though its incoming counts are from the replaced DB row.
merge_start = controller.index('}', controller.index('FileLog.d("processDialogsUpdate dialog not null");')) + 1
merge_end = controller.index(';', controller.index('currentDialog.unread_count = value.unread_count;', merge_start)) + 1
retained_merge = controller[merge_start:merge_end]
snapshot_start = controller.index("        if (", controller.index("private void restoreDialogBadges("))
snapshot_end = controller.index("        if (MessageObject.hasUnreadReactions(message))", snapshot_start)
snapshot_mentions = controller[snapshot_start:snapshot_end]
badge_member = controller[controller.index("private record GhostBadgeMember"):controller.index("private void restoreDialogBadges(")]
filter_import_start = controller.index("if (pinnedRemoteDialogs.dialogs.contains(remoteDialog))")
filter_import_end = controller.index("}", filter_import_start)+1
filter_import = controller[filter_import_start:filter_import_end].replace("restoreDialogBadges(remoteDialog, message, chatsDict::get, usersDict.get(message.dialog_id), countedMentions)",
                                                                      "restoreMentions(currentAccount,remoteDialog,message,countedMentions)")
import_start = storage.index("                    if (it.belloworld.mercurygram.PlusReadLedger.seenMention(")
import_end = storage.index("                        ArrayList<Integer> ids = dialogMentionsIdsMap", import_start)
import_mentions = storage[import_start:import_end].replace("it.belloworld.mercurygram.", "")
import_mentions += "return true; } return false;"
ledger = (src / "it/belloworld/mercurygram/PlusReadLedger.java").read_text()
repair = (messenger / "GhostReadRepair.java").read_text()
delete_start = storage.index("private ArrayList<Long> markMessagesAsDeletedInternal(long dialogId, ArrayList<Integer>")
range_start = storage.index("private ArrayList<Long> markMessagesAsDeletedInternal(long channelId, int mid")
delete_parent = next(re.finditer(r"if \(read_state < 2[^\n]*\) \{\s+unread_count\[1\]\+\+;\s+\}", storage[delete_start:range_start])).group(0)
delete_range = next(re.finditer(r"if \(read_state < 2[^\n]*\) \{\s+unread_count\[1\]\+\+;\s+\}", storage[range_start:])).group(0)
delete_topic = next(re.finditer(r"if \(read_state < 2[^\n]*\) \{\s+count\[1\]\+\+;\s+\}", storage[delete_start:range_start])).group(0)
topic_badge_start = storage.index("ghostBadgeRead = cursor.intValue", delete_start)
topic_badge_calc = storage[topic_badge_start:storage.index(";", topic_badge_start)+1].replace("it.belloworld.mercurygram.", "")
delete_arithmetic = next(re.finditer(r"Math.max\(0, old_mentions_count - counts\[1\]\)", storage[delete_start:])).group(0)


def method(source, name):
    start = source.index(name)
    return source[start:source.index("\n    }", start) + 6]


# Exercise the exact production key format, membership and repair code.
adapters = """
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.io.*;
class Replay {
    static boolean hidden = true;
    static long owner = 42;
    static int point = 100;
    static int checks;
    static void expect(boolean b, String name) {
        if (!b) throw new AssertionError(name);
        checks++;
    }

    static class PlusGhost { static boolean readsHidden(int a, long d) { return hidden; } }
    static class PlusUtil {
        static final long NO_OWNER = 0;
        static long archiveOwner(int a) { return owner; }
        static boolean ownsArchive(int a, long o) { return o == owner; }
    }
    static class UserConfig {
        static UserConfig getInstance(int a) { return new UserConfig(); }
        long getClientUserId() { return owner; }
    }
    static class SharedPreferences extends HashMap<String, Integer> {
        Map<String, Integer> getAll() { return this; }
        int getInt(String k, int v) { return getOrDefault(k, v); }
    }
    static class PlusReadLedger {
        static SharedPreferences prefs = new SharedPreferences();
        static SharedPreferences eventPrefs() { return prefs; }
        static int get(int a, long d, long t) { return point; }
        static int get(String k) { return point; }
        static void forget(String k, int p) { point = 0; }
        static HashSet<String> seenScopes;
"""
adapters += "\n".join(method(ledger, sig) for sig in (
    "private static String key(", "private static String userKey(",
    "private static void indexReactionScope(", "public static synchronized boolean hasSeenEvents(",
    "private static String mentionKey(", "public static boolean seenMention(int", "public static boolean seenMentionRevision(", "public static boolean seenMentionBadgeRevision(",
    "private static String reactionIdentity(", "private static boolean completeReactionList(",
    "public static boolean onlySeenReactions(", "public static void clamp(int account, TLRPC.Dialog d, boolean")).replace("org.telegram.messenger.", "")
adapters += """
    }
    static class GhostBadgeRead {
        static void count(MessagesController mc, long did, long topic, boolean mentions, int top,
                          TLRPC.messages_Messages first, java.util.function.BooleanSupplier active,
                          java.util.function.Consumer<Integer> complete) {
            // The multi-page scanner has its own controlled transport witness.
            complete.accept(-1);
        }
    }
    static class TLObject {}
    static class TLRPC {
        static class Dialog {
            long id = -5;
            int top_message=110, read_inbox_max_id=100, unread_count, unread_mentions_count, unread_reactions_count;
        }
        static class TL_dialog extends Dialog {}
        static class TL_forumTopic extends Dialog { boolean isShort; }
        static class Peer { long user_id=12; }
        static class InputPeer {}
        static class TL_inputPeerEmpty extends InputPeer {}
        static class TL_messageActionChatMigrateTo {}
        static class TL_messageActionChannelCreate {}
        static class TL_reactionEmoji { String emoticon = "heart"; }
        static class TL_reactionCustomEmoji { long document_id; }
        static class MessagePeerReaction {
            boolean unread=true;
            int date=234;
            Peer peer_id=new Peer();
            Object reaction=new TL_reactionEmoji();
        }
        static class ReactionCount { int count=1; }
        static class TL_messageReactions {
            boolean min, reactions_as_tags;
            List<ReactionCount> results = List.of(new ReactionCount());
            List<MessagePeerReaction> recent_reactions = List.of(new MessagePeerReaction());
        }
        static class Message {
            long did=-5, dialog_id=-5, topic;
            int id, edit_date, date=123;
            boolean mentioned, from_scheduled, out, media_unread=true, voice, round;
            Object action;
            TL_messageReactions reactions;
            Message(int id) { this.id=id; }
            static Message TLdeserialize(NativeByteBuffer data,int constructor,boolean strict){
                String[] fields=data.value.split(":");
                Message m=new Message(Integer.parseInt(fields[0]));
                m.date=Integer.parseInt(fields[1]); m.edit_date=Integer.parseInt(fields[2]);
                m.did=m.dialog_id=Long.parseLong(fields[3]); m.mentioned=true;m.voice=true;
                return m;
            }
        }
        static class TL_messageEmpty extends Message { TL_messageEmpty(){super(1);} }
        static class messages_Messages extends TLObject {
            int count, offset_id_offset, next_rate;
            boolean inexact;
            Object search_flood;
            ArrayList<Message> messages=new ArrayList<>();
            messages_Messages(Message... values) { messages.addAll(List.of(values)); count=values.length; }
        }
        static class TL_messages_messagesNotModified extends messages_Messages {}
        static class TL_messages_messages extends messages_Messages {}
        static class TL_messages_messages_layer215 extends messages_Messages {}
        static class Request extends TLObject { InputPeer peer; int limit,flags,top_msg_id,msg_id; }
        static class TL_messages_getUnreadMentions extends Request {}
        static class TL_messages_getUnreadReactions extends Request {}
        static class TL_messages_getHistory extends Request {}
        static class TL_messages_getReplies extends Request {}
    }
    static class MessageObject {
        final TLRPC.Message messageOwner;
        MessageObject(TLRPC.Message message){messageOwner=message;}
        boolean isContentUnread(){return messageOwner.media_unread;}
        static long getDialogId(TLRPC.Message m){return m.did;}
        static boolean isOut(TLRPC.Message m){return m.out;}
        static boolean isVoiceMessage(TLRPC.Message m){return m.voice;}
        static boolean isRoundVideoMessage(TLRPC.Message m){return m.round;}
    }
    static class DialogObject {
        static boolean isEncryptedDialog(long d){return false;}
        static long getPeerDialogId(TLRPC.Peer p){return p.user_id;}
    }
    static class AndroidUtilities {
        static List<Runnable> timers=new ArrayList<>();
        static void runOnUIThread(Runnable r){r.run();}
        static void runOnUIThread(Runnable r,int delay){timers.add(r);}
        static void cancelRunOnUIThread(Runnable r){timers.remove(r);}
    }
    static class SQLiteException extends Exception {}
    static class FileLog {static void e(Exception e){throw new AssertionError(e);}}
    static class NativeByteBuffer {
        final String value;
        NativeByteBuffer(String value){this.value=value;}
        int readInt32(boolean strict){return 0;}
        void reuse(){}
    }
    static class SQLiteCursor {
        final List<String[]> rows;
        int index=-1;
        SQLiteCursor(List<String[]> rows){this.rows=rows;}
        boolean next(){return ++index<rows.size();}
        int intValue(int i){return Integer.parseInt(rows.get(index)[i]);}
        long longValue(int i){return Long.parseLong(rows.get(index)[i]);}
        NativeByteBuffer byteBufferValue(int i){
            String value=rows.get(index)[i];return value.equals("null")?null:new NativeByteBuffer(value);
        }
        void dispose(){}
    }
    static class SQLiteDatabase {
        final Scanner input = new Scanner(System.in);
        Integer executeInt(String sql, Object... args) throws SQLiteException {
            System.out.print("SQL " + sql);
            for (Object arg:args) System.out.print("\\t" + arg);
            System.out.println();
            String v=input.nextLine();
            return v.equals("null") ? null : Integer.valueOf(v);
        }
        SQLiteCursor queryFinalized(String sql){
            System.out.println("ROWS "+sql);
            int size=Integer.parseInt(input.nextLine());
            List<String[]> rows=new ArrayList<>();
            for(int i=0;i<size;i++) rows.add(input.nextLine().split("\\t",-1));
            return new SQLiteCursor(rows);
        }
        SQLiteDatabase executeFast(String sql) throws SQLiteException {executeInt(sql);return this;}
        SQLiteDatabase stepThis(){return this;}
        void dispose(){}
    }
    static class MessagesStorage {
        final SQLiteDatabase db=new SQLiteDatabase();
        final SQLiteDatabase database=db;
        final MessagesStorage storageQueue=this;
        int currentAccount=0;
        MessagesController controller;
        MessagesController getMessagesController(){return controller;}
        void checkSQLException(Exception e){throw new AssertionError(e);}
        void updateFiltersReadCounter(Object counts,LongSparseIntArray mentions,boolean immediate){}

        SQLiteDatabase getDatabase(){return db;}
        MessagesStorage getStorageQueue(){return this;}
        void postRunnable(Runnable r){r.run();}
        void resetAllUnreadCounters(boolean b){}
"""
adapters += method(storage, "private boolean wasGhostMentionBadgeRead(").replace("it.belloworld.mercurygram.", "")
adapters += method(storage, "public void markMentionMessageAsRead(").replace("it.belloworld.mercurygram.", "")
adapters += method(storage, "private boolean deletedMentionWasGhostRead(").replace("it.belloworld.mercurygram.", "")
adapters += ("int deletionMentionDelta(SQLiteCursor cursor, boolean topic,boolean range) throws SQLiteException {"
             + "long did=cursor.longValue(0);int read_state=cursor.intValue(2);"
             + "if(cursor.intValue(3)!=0)return 0;"
             + "if(topic){int[] count={0,0};boolean ghostBadgeRead=false;"
             + "NativeByteBuffer data=cursor.byteBufferValue(1);"
             + "if(data!=null){TLRPC.Message message=TLRPC.Message.TLdeserialize(data,0,false);"
             + topic_badge_calc + "}"
             + delete_topic + "return count[1];}"
             + "Integer[] unread_count={0,0};if(range){" + delete_range + "}else{" + delete_parent + "}return unread_count[1];}\n")
adapters += ("int decrementDeletedBadge(int old_mentions_count,int delta){int[] counts={0,delta};return "
             + delete_arithmetic + ";}\n")
adapters += """
    }
    static class NotificationCenter {
        static int dialogsUnreadReactionsCounterChanged,updateMentionsCount,updateInterfaces,ghostHistoryCountChanged;
        void postNotificationName(Object... args){}
    }
    static class LongSparseIntArray extends HashMap<Long,Integer> {
        LongSparseIntArray(){this(16);} LongSparseIntArray(int n){}
        long keyAt(int i){return new ArrayList<Long>(keySet()).get(i);}
        int valueAt(int i){return get(keyAt(i));}
    }
    interface Reply {void deliver(TLObject response, Object error);}
    static class MessagesController {
        int currentAccount;
        static int UPDATE_MASK_READ_DIALOG_MESSAGE;
        Map<Long,Integer> dialogs_read_inbox_max=new HashMap<>();
        MessagesController dialogs_dict=this;
        TLRPC.Dialog d=new TLRPC.TL_dialog();
        TLRPC.TL_forumTopic t=new TLRPC.TL_forumTopic();
        MessagesStorage storage=new MessagesStorage();
        MessagesController(){storage.controller=this;}
        void processDialogsUpdateRead(LongSparseIntArray counts,LongSparseIntArray mentions){
            applyDialogsUpdateRead(counts,mentions);
        }
        Map<Class<?>,Reply> requests=new HashMap<>();
        MessagesController getTopicsController(){return this;}
        MessagesController getConnectionsManager(){return this;}
        MessagesStorage getMessagesStorage(){return storage;}
        NotificationCenter getNotificationCenter(){return new NotificationCenter();}
        void sendRequest(TLObject req,Reply cb){
            expect(req instanceof TLRPC.Request && requests.put(req.getClass(),cb)==null,"no duplicate or read RPC");
        }
        TLRPC.TL_messages_getUnreadReactions unreadReactionRequest(long d,long t){return new TLRPC.TL_messages_getUnreadReactions();}
        int size(){return 1;}
        long keyAt(int i){return -5;}
        TLRPC.Dialog getDialog(long id){return id==-5 ? d:null;}
        TLRPC.TL_forumTopic findTopic(long id, long topic){return t;}
        TLRPC.InputPeer getInputPeer(long id){return new TLRPC.InputPeer();}
        long getReactionTopicId(long did,TLRPC.Message m){return m.topic;}
        boolean isForum(long id){return false;}
        boolean isMonoForum(long id){return false;}
        ArrayList<TLRPC.TL_forumTopic> getTopics(long id){return null;}
        void updateReactionsUnread(long id,long topic,int n,boolean b){t.unread_reactions_count=n;}
        void updateMaxReadId(long id,long topic,int read,int count,int mentions){t.unread_count=count;}
        void updateMentionsUnread(long id,long topic,int count){t.unread_mentions_count=count;}
        void applyDialogsUpdateRead(LongSparseIntArray counts,LongSparseIntArray mentions){
            if (counts!=null) d.unread_count=counts.get(-5L);
            if (mentions!=null) d.unread_mentions_count=mentions.get(-5L);
        }
    }
"""
adapters += ("static void merge(boolean fromCache,boolean historyOnly,TLRPC.Dialog currentDialog,TLRPC.Dialog value){"
             + retained_merge + "}\n")
adapters += badge_member
adapters += ("static void restoreMentions(int currentAccount,TLRPC.Dialog dialog,TLRPC.Message message,HashSet<GhostBadgeMember> countedMentions){"
             + snapshot_mentions + "}\n")
adapters += ("static class Pinned {List<TLRPC.Dialog> dialogs=new ArrayList<>();}"
             + "static void pinnedMentions(int currentAccount,Pinned pinnedRemoteDialogs,TLRPC.Dialog remoteDialog,TLRPC.Message message,HashSet<GhostBadgeMember> countedMentions){"
             + filter_import + "}\n")
adapters += ("static boolean newMention(int currentAccount,boolean ifNoLastMessage,TLRPC.Message message){"
             + import_mentions + "}\n")
adapters += ("static boolean uiPlay(int currentAccount,long dialog_id,MessageObject currentMessage){"
             + ui_playback + "return wasUnreadMention;}\n")
production = "static " + repair[repair.index("final class GhostReadRepair"):]
tests = """
    static TLRPC.Message mention(int id){
        TLRPC.Message m=new TLRPC.Message(id); m.mentioned=true; return m;
    }
    static final Class<?> mentions=TLRPC.TL_messages_getUnreadMentions.class;
    static final Class<?> heart=TLRPC.TL_messages_getUnreadReactions.class;
    static final Class<?> history=TLRPC.TL_messages_getHistory.class;
    public static void main(String[] args) throws Exception {
        MessagesController mc=new MessagesController();
        GhostReadRepair repair=new GhostReadRepair(mc);
        SQLiteDatabase db=mc.storage.db;
        TLRPC.Dialog d=mc.d;
        TLRPC.messages_Messages old=new TLRPC.messages_Messages();
        for (int id=100;id>73;id--) {
            old.messages.add(mention(id));
            PlusReadLedger.prefs.put("u42_-5:m:"+id+":0",123);
        }
        old.count=27;
        TLRPC.Message reaction=new TLRPC.Message(30);
        reaction.reactions=new TLRPC.TL_messageReactions();
        PlusReadLedger.prefs.put("u42_-5:30:12:234:eheart",234);
        d.unread_count=28; d.unread_mentions_count=27; d.unread_reactions_count=1;
        d.read_inbox_max_id=73;
        PlusReadLedger.clamp(0,d,false);
        expect(point==100 && d.read_inbox_max_id==100,"2.07 local read survives refresh");
        db.executeInt("INSERT INTO dialogs(did,last_mid,inbox_max,unread_count,unread_count_i,unread_reactions) VALUES(-5,110,100,10,27,1)");
        db.executeInt("INSERT INTO messages_v2(uid,mid,out,read_state) VALUES(-5,110,0,0)");
        db.executeInt("INSERT INTO messages_holes VALUES(-5,0,110)");
        repair.check(-5,0);
        expect(mc.requests.size()==3,"target only conflicting counts");
        mc.requests.remove(mentions).deliver(old,null);
        mc.requests.remove(heart).deliver(new TLRPC.messages_Messages(reaction),null);
        mc.requests.remove(history).deliver(new TLRPC.messages_Messages(new TLRPC.Message(110),mention(100)),null);
        expect(d.unread_count==1 && d.unread_mentions_count==0 && d.unread_reactions_count==0,"27 old mentions, one new plain message");
        expect(db.executeInt("SELECT unread_count+unread_count_i+unread_reactions FROM dialogs")==1,"disk agrees");
        db.executeInt("DELETE FROM messages_holes");
        db.executeInt("INSERT INTO messages_v2(uid,mid,out,read_state) VALUES(-5,100,0,1),(-5,101,0,0),(-5,103,1,1),(-5,105,0,2)");
        db.executeInt("UPDATE dialogs SET unread_count=10, unread_count_i=28, unread_reactions=1");
        d.unread_count=10; d.unread_mentions_count=28; d.unread_reactions_count=1;
        PlusReadLedger.seenScopes=null;
        repair=new GhostReadRepair(mc);
        repair.check(-5,0);
        expect(d.unread_count==3 && !mc.requests.containsKey(history),"restart, complete cache, three incoming");
        old.messages.add(0,mention(110)); old.count++;
        mc.requests.remove(mentions).deliver(old,null);
        expect(d.unread_mentions_count==1,"one new mention");
        reaction.reactions.recent_reactions.get(0).date++;
        mc.requests.remove(heart).deliver(new TLRPC.messages_Messages(reaction),null);
        expect(d.unread_reactions_count==1,"new reaction on old message");
        d.unread_reactions_count=0;
        db.executeInt("UPDATE dialogs SET unread_reactions=0");
        var one=new TLRPC.messages_Messages(mention(100));
        var edit=new TLRPC.messages_Messages(mention(100)); edit.messages.get(0).edit_date++;
        repair.check(-5,0);
        Reply stale=mc.requests.remove(mentions);
        repair.check(-5,0);
        stale.deliver(one,null);
        mc.requests.remove(mentions).deliver(edit,null);
        expect(d.unread_mentions_count==1,"same total, edited mention replaces seen item");
        repair.check(-5,0);
        db.executeInt("UPDATE dialogs SET unread_count_i=2");
        mc.requests.remove(mentions).deliver(one,null);
        expect(d.unread_mentions_count==1 && db.executeInt("SELECT unread_count_i FROM dialogs")==2,"stale disk write rejected");
        db.executeInt("UPDATE dialogs SET unread_count_i=1");
        repair.check(-5,0);
        Reply late=mc.requests.remove(mentions);
        AndroidUtilities.timers.remove(0).run();
        repair.check(-5,0);
        late.deliver(one,null);
        mc.requests.remove(mentions).deliver(null,new Object());
        expect(d.unread_mentions_count==1,"timeout, late callback and error preserve count");
        Random rng=new Random(208);
        for(int i=0;i<200;i++) {
            repair.check(-5,0);
            Reply cb=mc.requests.remove(mentions);
            int kind=rng.nextInt(8);
            var reply=new TLRPC.messages_Messages(mention(100));
            switch(kind) {
                case 0 -> owner++;
                case 1 -> hidden=false;
                case 2 -> point++;
                case 3 -> d.top_message++;
                case 4 -> reply.inexact=true;
                case 5 -> reply.count=2;
                case 6 -> reply.messages.get(0).did=-6;
                case 7 -> {reply.messages.add(mention(100));reply.count++;}
            }
            cb.deliver(reply,null);
            expect(d.unread_mentions_count==1 && db.executeInt("SELECT unread_count_i FROM dialogs")==1,"stale or incomplete reply "+kind);
            hidden=true; point=100; owner=42; d.top_message=110;
        }
        db.executeInt("INSERT INTO topics(did,topic_id,top_message,max_read_id,unread_count,unread_mentions,unread_reactions) VALUES(-5,8,110,100,0,1,0)");
        mc.t.unread_mentions_count=1;
        repair.check(-5,8);
        mc.requests.remove(mentions).deliver(one,null);
        expect(mc.t.unread_mentions_count==1,"wrong topic");
        one.messages.get(0).topic=8;
        repair.check(-5,8);
        mc.requests.remove(mentions).deliver(one,null);
        expect(mc.t.unread_mentions_count==0 && d.unread_mentions_count==1 && db.executeInt("SELECT unread_mentions FROM topics")==0,"topic scoped");
        var partial=new TLRPC.messages_Messages(new TLRPC.Message(110));
        partial.count=500;
        expect(GhostReadRepair.count(mc,-5,0,GhostReadRepair.Kind.HISTORY,110,100,partial)==-1,"history must reach boundary");
        partial.messages.add(new TLRPC.Message(100));
        expect(GhostReadRepair.count(mc,-5,0,GhostReadRepair.Kind.HISTORY,110,100,partial)==1,"history coverage despite older pages");
        partial.messages.get(0).out=true;
        expect(GhostReadRepair.count(mc,-5,0,GhostReadRepair.Kind.HISTORY,110,100,partial)==0,"outgoing top");
        reaction.reactions.min=true;
        expect(GhostReadRepair.count(mc,-5,0,GhostReadRepair.Kind.REACTIONS,110,100,new TLRPC.messages_Messages(reaction))==1,"partial reactions never hidden");
        expect(GhostReadRepair.count(mc,-5,0,GhostReadRepair.Kind.MENTIONS,110,100,new TLRPC.TL_messages_messagesNotModified())==-1,"not modified is not empty");
        hidden=false;
        repair.settingsChanged();
        expect(mc.requests.isEmpty(),"normal reading does not trigger Ghost lookups");
        hidden=true;
        repair.settingsChanged();
        mc.requests.remove(mentions).deliver(new TLRPC.messages_Messages(),null);
        expect(d.unread_mentions_count==0,"server caught up, deleted mentions");
        PlusReadLedger.clamp(0,d,true);
        expect(point==100,"cache is not an acknowledgement");
        PlusReadLedger.clamp(0,d,false);
        expect(point==0,"server read through local point");
        // Peer-wide refresh after restart: all recorded reactions belong to
        // topics, and the snapshot's top message contains none of them.
        point=0; d.unread_count=0; d.unread_mentions_count=0; d.unread_reactions_count=4;
        db.executeInt("UPDATE dialogs SET unread_count=0,unread_count_i=0,unread_reactions=4,inbox_max=100,last_mid=110");
        PlusReadLedger.prefs.clear(); PlusReadLedger.seenScopes=null;
        var page=new TLRPC.messages_Messages();
        for(int i=0;i<4;i++){
            var m=new TLRPC.Message(90-i); m.topic=8+i;
            m.reactions=new TLRPC.TL_messageReactions();
            page.messages.add(m);
            if(i<3) PlusReadLedger.prefs.put("u42_-5_t"+m.topic+":"+m.id+":12:234:eheart",234);
        }
        page.count=4;
        repair.check(-5,0);
        expect(mc.requests.containsKey(heart),"peer-wide counter sees topic-only receipts on restart");
        mc.requests.remove(heart).deliver(page,null);
        expect(d.unread_reactions_count==1 && db.executeInt("SELECT unread_reactions FROM dialogs")==1,
               "aggregate recount excludes three seen topic hearts and preserves fourth new heart");
        expect(!PlusReadLedger.hasSeenEvents(0,-5,11,false) && !PlusReadLedger.hasSeenEvents(0,-6,0,false),
               "parent eligibility does not widen individual identities to another topic or peer");
        // A channel difference with an unchanged top still persists a newer
        // inbox position. Replaying only the server events here would pass.
        var raw=new TLRPC.TL_dialog(); raw.top_message=d.top_message=110;
        raw.read_inbox_max_id=100; d.read_inbox_max_id=76;
        d.unread_reactions_count=raw.unread_reactions_count=3;
        d.unread_mentions_count=raw.unread_mentions_count=46;
        PlusReadLedger.prefs.clear(); PlusReadLedger.seenScopes=null;
        var knownM=new TLRPC.messages_Messages(); var knownR=new TLRPC.messages_Messages();
        for(int i=1;i<=46;i++){
            knownM.messages.add(mention(i));
            PlusReadLedger.prefs.put("u42_-5:m:"+i+":0",123);
            if(i<=3){
                var r=new TLRPC.Message(i); r.reactions=new TLRPC.TL_messageReactions(); knownR.messages.add(r);
                PlusReadLedger.prefs.put("u42_-5:"+i+":12:234:eheart",234);
            }
        }
        knownM.count=46; knownR.count=3;
        db.executeInt("UPDATE dialogs SET unread_count=0,unread_count_i=46,unread_reactions=3,last_mid=110,inbox_max=100");
        merge(true,false,d,raw); repair.check(-5,0);
        mc.requests.remove(mentions).deliver(knownM,null);
        mc.requests.remove(heart).deliver(knownR,null);
        expect(d.unread_reactions_count==0 && d.unread_mentions_count==0 &&
               db.executeInt("SELECT unread_count_i+unread_reactions FROM dialogs")==0,
               "retained dialog after same-top channel refresh accepts both proven membership corrections");
        d.read_inbox_max_id=104; merge(true,false,d,raw);
        expect(d.read_inbox_max_id==104,"older cache point cannot roll back current point");
        d.read_inbox_max_id=76; merge(false,true,d,raw);
        expect(d.read_inbox_max_id==76,"history-only refresh is not a newer read");
        // The exact same seen badge must not reappear in imported totals,
        // or mark unplayed audio/video content as played.
        PlusReadLedger.prefs.clear(); hidden=true;
        var voice=mention(12); voice.voice=true;
        var round=mention(13); round.round=true;
        var plain=mention(14);
        var fresh=mention(15); fresh.voice=true;
        var played=mention(16); played.voice=true;
        for(var item:List.of(voice,round,plain))
            PlusReadLedger.prefs.put("u42_-5:m:"+item.id+":0:badge",123);
        PlusReadLedger.prefs.put("u42_-5:m:16:0",123);
        d.unread_mentions_count=5;
        var duplicate=mention(12);duplicate.voice=true;
        var rawMembers=List.of(voice,round,plain,fresh,played,voice,duplicate);
        var countedMentions=conflictingMentionMembers(rawMembers);
        for(var item:rawMembers) restoreMentions(0,d,item,countedMentions);
        expect(d.unread_mentions_count==1,"bulk badge reads count down even for voice/video");
        expect(voice.media_unread && round.media_unread && fresh.media_unread,"unplayed content stays unplayed");
        expect(!plain.media_unread && !played.media_unread,"plain and actual content-read suppression");
        expect(d.unread_mentions_count==1 && duplicate.media_unread,"duplicate voice from merged response cannot spend unrelated new badge");
        var editedVoice=mention(12);editedVoice.voice=true;editedVoice.edit_date=1;
        d.unread_mentions_count=2;
        for(var order:List.of(List.of(voice,editedVoice),List.of(editedVoice,voice))){
            var ambiguous=conflictingMentionMembers(order);
            for(var item:order) restoreMentions(0,d,item,ambiguous);
            expect(d.unread_mentions_count==2,"conflicting revisions defer to exact recount in either vector order");
        }
        d.unread_mentions_count=1;
        var other=new TLRPC.TL_dialog();other.id=-6;other.unread_mentions_count=1;
        var otherVoice=mention(12);otherVoice.voice=true;otherVoice.did=otherVoice.dialog_id=-6;
        PlusReadLedger.prefs.put("u42_-6:m:12:0:badge",123);
        restoreMentions(0,other,otherVoice,countedMentions);
        expect(other.unread_mentions_count==0 && otherVoice.media_unread,"same message ID in different dialog is a separate badge");
        var cachedPinned=new Pinned();
        pinnedMentions(0,cachedPinned,d,voice,new HashSet<GhostBadgeMember>());
        expect(d.unread_mentions_count==1,"cache-pinned total cannot be decremented by unrelated remote message array");
        cachedPinned.dialogs.add(d);d.unread_mentions_count=2;
        pinnedMentions(0,cachedPinned,d,voice,new HashSet<GhostBadgeMember>());
        expect(d.unread_mentions_count==1,"actual remote-pinned aggregate projects voice badges");
        for(var item:List.of(voice,round,plain,fresh,played)) item.media_unread=true;
        expect(!newMention(0,false,voice) && voice.media_unread,"seen voice is not a new mention");
        expect(!newMention(0,false,round) && round.media_unread,"seen round is not a new mention");
        expect(!newMention(0,false,plain) && !plain.media_unread,"seen text clamped in new import");
        expect(!newMention(0,false,played) && !played.media_unread,"played voice clamped in new import");
        expect(newMention(0,false,fresh),"fresh unplayed voice is a new mention");
        voice.edit_date=1;
        expect(newMention(0,false,voice) && voice.media_unread,"edited voice gets new badge");
        d.unread_mentions_count=1; round.media_unread=false;restoreMentions(0,d,round,new HashSet<GhostBadgeMember>());
        expect(d.unread_mentions_count==1,"already clear media bit is not double-subtracted");
        hidden=false; voice.edit_date=0;
        expect(newMention(0,false,voice) && voice.media_unread,"normal mode follows server");
        hidden=true;
        // Exact storage mark on content playback; keep an unrelated new @
        // after Read All has removed a voice badge but left its media unread.
        db.executeInt("DELETE FROM messages_v2");
        db.executeInt("DELETE FROM messages_topics");
        db.executeInt("UPDATE dialogs SET unread_count_i=1");
        db.executeInt("UPDATE topics SET unread_mentions=1");
        d.unread_mentions_count=mc.t.unread_mentions_count=1;
        PlusReadLedger.prefs.clear(); PlusReadLedger.seenScopes=null;
        PlusReadLedger.prefs.put("u42_-5:m:12:0:badge",123);
        // Actual playback may add the content receipt before storage runs.
        PlusReadLedger.prefs.put("u42_-5:m:12:0",123);
        db.executeInt("INSERT INTO messages_v2(uid,mid,read_state,mention,data) VALUES(-5,12,1,1,'12:123:0:-5'),(-5,15,1,1,'15:123:0:-5')");
        db.executeInt("INSERT INTO messages_topics(uid,topic_id,mid,read_state,mention,data) VALUES(-5,8,12,1,1,'12:123:0:-5'),(-5,8,15,1,1,'15:123:0:-5')");
        voice.edit_date=0;
        expect(!uiPlay(0,-5,new MessageObject(voice)),"topic UI playback does not spend the old bulk-cleared badge");
        mc.storage.markMentionMessageAsRead(-5,12);
        expect(d.unread_mentions_count==1 && mc.t.unread_mentions_count==1
                && db.executeInt("SELECT unread_count_i FROM dialogs")==1
                && db.executeInt("SELECT unread_mentions FROM topics")==1,"playback preserves unrelated new badge after bulk Read All");
        expect(db.executeInt("SELECT read_state FROM messages_v2 WHERE mid=12")==3
                && db.executeInt("SELECT read_state FROM messages_topics WHERE mid=12")==3,"actual content-read still persists");
        PlusReadLedger.prefs.put("u42_-5:m:15:0",123);
        expect(uiPlay(0,-5,new MessageObject(fresh)),"fresh content-read receipt does not suppress its own UI decrement");
        voice.edit_date=1;
        expect(uiPlay(0,-5,new MessageObject(voice)),"new mention revision remains a badge on playback");
        mc.storage.markMentionMessageAsRead(-5,15);
        expect(d.unread_mentions_count==0 && mc.t.unread_mentions_count==0
                && db.executeInt("SELECT unread_count_i FROM dialogs")==0
                && db.executeInt("SELECT unread_mentions FROM topics")==0,"actual previously unseen voice consumes own badge despite content receipt");
        db.executeInt("UPDATE dialogs SET unread_count_i=1");
        db.executeInt("UPDATE topics SET unread_mentions=1");
        d.unread_mentions_count=mc.t.unread_mentions_count=1;
        db.executeInt("UPDATE messages_topics SET read_state=1,data='12:123:1:-5' WHERE mid=12");
        db.executeInt("DELETE FROM messages_v2 WHERE mid=12");
        voice.edit_date=0;
        expect(!uiPlay(0,-5,new MessageObject(voice)),"topic UI playback does not spend the old bulk-cleared badge");
        mc.storage.markMentionMessageAsRead(-5,12);
        expect(d.unread_mentions_count==0 && mc.t.unread_mentions_count==0,"edited topic-only revision consumes its own new badge");
        // Delete a bulk-cleared voice in both copies while an unrelated new @
        // remains. These are the exact parent/topic/range count predicates,
        // followed by the production subtraction and real SQLite counters.
        for(int variant=0;variant<5;variant++){
            db.executeInt("DELETE FROM messages_v2");db.executeInt("DELETE FROM messages_topics");
            PlusReadLedger.prefs.clear();PlusReadLedger.seenScopes=null;
            // Variant 0: exact :badge; 1: actual content receipt only;
            // 2: old :badge but changed revision; 3: normal mode;
            // 4: old upstream nonmention read-state behavior is unchanged.
            if(variant==1)PlusReadLedger.prefs.put("u42_-5:m:12:0",123);
            else PlusReadLedger.prefs.put("u42_-5:m:12:0:badge",123);
            hidden=variant!=3;
            int edited=variant==2?1:0, mentioned=variant==4?0:1;
            String value="'12:123:"+edited+":-5'";
            db.executeInt("INSERT INTO messages_v2(uid,mid,read_state,out,mention,data) VALUES(-5,12,1,0,"+mentioned+","+value+")");
            db.executeInt("INSERT INTO messages_topics(uid,topic_id,mid,read_state,out,mention,data) VALUES(-5,8,12,1,0,"+mentioned+","+value+")");
            for(int path=0;path<3;path++){
                boolean topic=path==1, range=path==2;
                String table=topic?"messages_topics":"messages_v2";
                String counterTable=topic?"topics":"dialogs", counter=topic?"unread_mentions":"unread_count_i";
                db.executeInt("UPDATE "+counterTable+" SET "+counter+"=1");
                var cur=db.queryFinalized("SELECT uid,data,read_state,out,mention,mid FROM "+table+" WHERE uid=-5 AND mid=12");
                expect(cur.next(),"deletion row present");
                int delta=mc.storage.deletionMentionDelta(cur,topic,range);
                int next=mc.storage.decrementDeletedBadge(1,delta);
                db.executeInt("UPDATE "+counterTable+" SET "+counter+"="+next);
                expect(db.executeInt("SELECT "+counter+" FROM "+counterTable)==(variant==0?1:0),
                       "deletion path "+path+" preserves only exact bulk-cleared badge, case "+variant);
            }
        }
        hidden=true;
        System.out.println(checks+" counter checks passed");
    }
}
"""

with tempfile.TemporaryDirectory() as work, sqlite3.connect(":memory:") as db:
    for name in ("dialogs", "messages_v2", "messages_holes", "topics", "messages_topics", "messages_holes_topics"):
        ddl = storage[storage.index("CREATE TABLE " + name + "("):].split('"', 1)[0]
        db.execute(ddl)
    file = Path(work) / "Replay.java"
    file.write_text(adapters + production + tests)
    java = os.getenv("JAVA", "java")
    ecj = os.getenv("ECJ_JAR")
    compiler = [java, "-jar", ecj, "-17", "-nowarn"] if ecj else [java, "-m", "jdk.compiler/com.sun.tools.javac.Main", "-source", "17", "-target", "17", "-Xlint:-options"]
    subprocess.run(compiler + [str(file)], check=True)
    with subprocess.Popen([java, "-cp", work, "Replay"], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          text=True) as proc:
        for line in proc.stdout:
            if line.startswith("SQL "):
                query, *params = line[4:].rstrip().split("\t")
                row = db.execute(query, tuple(map(int, params))).fetchone()
                print(row[0] if row else "null", file=proc.stdin, flush=True)
            elif line.startswith("ROWS "):
                rows = db.execute(line[5:].rstrip()).fetchall()
                print(len(rows), file=proc.stdin, flush=True)
                for row in rows:
                    print("\t".join("null" if v is None else str(v) for v in row), file=proc.stdin, flush=True)
            else:
                print(line, end="")
        if proc.wait():
            raise SystemExit(1)
