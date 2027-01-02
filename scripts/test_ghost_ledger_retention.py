#!/usr/bin/env python3
"""Replay persistent Ghost read facts across unrelated reads and a process restart.

Runs production ledger methods against a file-backed preferences adapter and a
small Telegram data model, without a network or account. Run from repo root.
"""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import sys

source = Path(sys.argv[1] if __name__ == "__main__" and len(sys.argv) > 1 else
              "TMessagesProj/src/main/java/it/belloworld/mercurygram/PlusReadLedger.java").read_text()


def method(signature):
    start = source.index(signature)
    return source[start:source.index("\n    }", start) + 6]


methods = [
    "private static String key(", "private static String userKey(",
    "private static boolean recordReadPoint(", "private static void prune(",
    "private static void trim(", "private static int get(String",
    "private static synchronized void forget(",
    "private static void indexReactionScope(", "public static synchronized boolean hasSeenEvents(",
    "private static String mentionKey(", "public static synchronized void recordMention(",
    "public static boolean seenMentionRevision(", "private static String reactionKey(",
    "private static String reactionIdentity(", "public static synchronized void recordReactions(",
    "public static void clampReactions(", "public static void clamp(int account, TLRPC.Dialog d, boolean",
]
body = "\n".join(method(m) for m in methods if m in source)
constants = "\n".join(re.findall(r"^\s*private static final int MAX_\w+ = \d+;", source, re.M))
java = r"""
import java.util.*;
import java.io.*;
public class Witness {
    static boolean pruned;
    static long commentRevision;
    static long owner = -84;
    static boolean hidden = true;
    static int checks, failures, eventSnapshots;
    static HashSet<String> seenScopes;
    static SharedPreferences points = new SharedPreferences(), events = new SharedPreferences();
    static SharedPreferences prefs(){return points;}
    static SharedPreferences eventPrefs(){return events;}
    static class PlusUtil {
        static final long NO_OWNER=Long.MIN_VALUE;
        static long archiveOwner(int a){return a==0 ? owner : NO_OWNER;}
    }
    static class PlusGhost {static boolean readsHidden(int a,long d){return hidden;}}
    static class UserConfig {
        static final int MAX_ACCOUNT_COUNT=4;
        static boolean hasStoredConfig(int a){return a==0;}
        static UserConfig getInstance(int a){return new UserConfig();}
        boolean isConfigLoaded(){return true;}
    }
    static class DialogObject {static long getPeerDialogId(Long p){return p==null?0:p;}}
    static class TLRPC {
        static class Message {int id,date,edit_date; boolean mentioned=true;}
        static class Dialog {long id; int top_message,read_inbox_max_id,unread_count;}
        static class MessagePeerReaction {boolean unread=true; int date; Long peer_id=101L; Object reaction;}
        static class TL_reactionEmoji {String emoticon;}
        static class TL_reactionCustomEmoji {long document_id;}
        static class TL_messageReactions {ArrayList<MessagePeerReaction> recent_reactions=new ArrayList<>();}
    }
    static class SharedPreferences {
        Map<String,Integer> data=new HashMap<>();
        Map<String,?> getAll(){if(this==events)eventSnapshots++;return new HashMap<>(data);}
        int getInt(String k,int d){return data.getOrDefault(k,d);}
        boolean contains(String k){return data.containsKey(k);}
        Editor edit(){return new Editor();}
        class Editor {
            Map<String,Integer> puts=new HashMap<>();
            Set<String> removals=new HashSet<>();
            Editor putInt(String k,int v){puts.put(k,v);return this;}
            Editor remove(String k){removals.add(k);return this;}
            void apply(){for(String k:removals)data.remove(k);data.putAll(puts);}
        }
    }
    static TLRPC.Message mention(int id,int date,int edit){
        var m=new TLRPC.Message();m.id=id;m.date=date;m.edit_date=edit;return m;
    }
    static TLRPC.TL_messageReactions reaction(int date,String emoji){
        var r=new TLRPC.MessagePeerReaction();r.date=date;
        var e=new TLRPC.TL_reactionEmoji();e.emoticon=emoji;r.reaction=e;
        var rs=new TLRPC.TL_messageReactions();rs.recent_reactions.add(r);return rs;
    }
    static TLRPC.Dialog dialog(long did,int max,int top,int count){
        var d=new TLRPC.Dialog();d.id=did;d.top_message=top;d.read_inbox_max_id=max;d.unread_count=count;return d;
    }
    static void check(boolean ok,String name){checks++;if(!ok){failures++;System.out.println("FAIL "+name);}else System.out.println("PASS "+name);}
    static void save(String path) throws Exception {
        try(var out=new ObjectOutputStream(new FileOutputStream(path))){out.writeObject(points.data);out.writeObject(events.data);}
    }
    @SuppressWarnings("unchecked")
    static void load(String path) throws Exception {
        try(var in=new ObjectInputStream(new FileInputStream(path))){points.data=(Map<String,Integer>)in.readObject();events.data=(Map<String,Integer>)in.readObject();}
    }
    static void seed(String path) throws Exception {
        check(!hasSeenEvents(0,5,0,true),"initial empty scope index");
        recordMention(0,5,mention(33,100,0));
        check(hasSeenEvents(0,5,0,true),"mention index tracks new scope");
        recordReactions(0,6,0,42,reaction(101,"heart"));
        check(hasSeenEvents(0,6,0,false),"reaction index tracks new scope");
        recordReactions(0,-50,21,42,reaction(101,"heart"));
        check(hasSeenEvents(0,-50,0,false),"topic receipt schedules aggregate refresh while warm");
        check(!hasSeenEvents(0,-50,22,false),"unrelated topic not scheduled");
        recordReadPoint(key(0,5,0),17);
        int before=eventSnapshots;
        for(int i=0;i<650;i++){
            recordMention(0,1000+i,mention(1,1000+i,0));
            recordReactions(0,2000+i,0,1,reaction(2000+i,"heart"));
            recordReadPoint(key(0,3000+i,0),10000+i);
        }
        check(eventSnapshots==before,"new event writes do not copy the whole old store");
        check(seenMentionRevision(0,5,mention(33,100,0)),"old mention survives 1300 unrelated events");
        var old=reaction(101,"heart");clampReactions(0,6,0,42,old);
        check(!old.recent_reactions.get(0).unread,"old reaction survives 1300 unrelated events");
        save(path);
    }
    static void resume(String path) throws Exception {
        load(path);
        check(hasSeenEvents(0,-50,0,false),"topic receipt schedules aggregate refresh across restart");
        recordReadPoint(key(0,9000,0),30000); // first local read in a fresh JVM
        check(get(key(0,5,0))==17,"low read point survives cold-start pruning across 651 peers");
        check(hasSeenEvents(0,5,0,true),"scope index reconstructed after restart");
        check(hasSeenEvents(0,6,0,false),"reaction index reconstructed after restart");
        check(seenMentionRevision(0,5,mention(33,100,0)),"old mention still suppressed after restart");
        var old=reaction(101,"heart");clampReactions(0,6,0,42,old);
        check(!old.recent_reactions.get(0).unread,"old reaction still suppressed after restart");
        check(!seenMentionRevision(0,5,mention(33,100,1)),"edited mention stays unread");
        var next=reaction(102,"heart");clampReactions(0,6,0,42,next);
        check(next.recent_reactions.get(0).unread,"new reaction on old message stays unread");
        var different=reaction(101,"star");clampReactions(0,6,0,42,different);
        check(different.recent_reactions.get(0).unread,"different reaction identity stays unread");
        var other=reaction(101,"heart");clampReactions(0,7,0,42,other);
        check(other.recent_reactions.get(0).unread,"different dialog stays unread");
        hidden=false;var normal=reaction(101,"heart");clampReactions(0,6,0,42,normal);
        check(normal.recent_reactions.get(0).unread,"normal mode follows server");
        hidden=true;owner=-86;
        check(!seenMentionRevision(0,5,mention(33,100,0)),"different owner stays unread");
        owner=-84;
        var cached=dialog(5,17,17,4);clamp(0,cached,true);
        check(cached.unread_count==0 && get(key(0,5,0))==17,"cached local point cannot retire itself");
        var stale=dialog(5,8,17,9);clamp(0,stale,false);
        check(stale.unread_count==0 && get(key(0,5,0))==17,"late remote snapshot retains locally read point");
        var ack=dialog(5,17,17,0);clamp(0,ack,false);
        check(get(key(0,5,0))==0,"actual server catch-up retires point");
    }
    public static void main(String[] args) throws Exception {
        if(args[0].equals("seed"))seed(args[1]);else resume(args[1]);
        System.out.println((checks-failures)+"/"+checks+" assertions");
        if(failures!=0)System.exit(1);
    }
"""
java += constants + "\n" + body + "\n}"
with tempfile.TemporaryDirectory() as work:
    work = Path(work)
    path = work / "Witness.java"
    path.write_text(java)
    jvm = os.getenv("JAVA", "java")
    ecj = os.getenv("ECJ_JAR")
    compiler = [jvm, "-jar", ecj, "-17", "-nowarn"] if ecj else [jvm,"-m","jdk.compiler/com.sun.tools.javac.Main","-source","17","-target","17","-Xlint:-options"]
    subprocess.run(compiler+[str(path)],check=True)
    state = work / "prefs.bin"
    outcomes = [subprocess.run([jvm,"-cp",str(work),"Witness",phase,str(state)]).returncode for phase in ("seed","resume")]
    if any(outcomes): raise SystemExit(1)
