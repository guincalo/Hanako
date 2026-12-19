#!/usr/bin/env python3
"""Replay real controller callbacks with an offline transport; try every response ordering, not a live account."""
import subprocess
import tempfile
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = (root / "TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java").read_text()


def method(name):
    start = src.index(name)
    return src[start:src.index("\n    }", start) + 6].replace("it.belloworld.mercurygram.PlusUtil.", "Owners.").replace("it.belloworld.mercurygram.PlusGhost.", "PlusGhost.")


java = """import java.util.*; import java.util.concurrent.*; import java.util.function.*;
public class Run {
  static class PlusGhost {static boolean hidden=true;static boolean readsHidden(int a,long did){return hidden;}}
  static class Peer {long id; Peer(long k){id=k;}}
  static class Owners {static long id=-22; static boolean ownsArchive(int a,long owner){return owner==id;}}
  static class DialogObject {static long getPeerDialogId(Peer p){return p==null?0:p.id;}}
  static class TLRPC {
    static class Dialog { Peer peer; long id; int unread_reactions_count; }
    static class TL_messages_getPeerDialogs {ArrayList<TL_inputDialogPeer> peers=new ArrayList<>();}
    static class TL_inputDialogPeer {Peer peer;}
    static class TL_messages_peerDialogs { ArrayList<Dialog> dialogs=new ArrayList<>(); }
    static class TL_messages_getSavedDialogsByID {Peer parent_peer;ArrayList<Peer> ids=new ArrayList<>();}
    static class savedDialog {Peer peer;int unread_reactions_count;}
    static class TL_messages_savedDialogs {ArrayList<savedDialog> dialogs=new ArrayList<>();}
    static class TL_forumTopic {int id,unread_reactions_count;}
    static class TL_forumTopicDeleted extends TL_forumTopic {}
    static class TL_messages_forumTopics {ArrayList<TL_forumTopic> topics=new ArrayList<>();}
  }
  static class TL_forum {static class TL_messages_getForumTopicsByID {Object peer;ArrayList<Integer> topics=new ArrayList<>();}}
  static class MessagesStorage {record TopicKey(long dialogId,long topicId){static TopicKey of(long d,long t){return new TopicKey(d,t);}}}
  static class AndroidUtilities {static void runOnUIThread(Runnable r){r.run();}}
  static class NotificationCenter {static int dialogsUnreadReactionsCounterChanged=1;}
  static class Bus {int count=-1; long did; void postNotificationName(Object... args){did=(long)args[1];count=(int)args[3];}}
  static class Disk {Map<MessagesStorage.TopicKey,Integer> counts=new HashMap<>();
    void updateDialogUnreadReactions(long d,long t,int n,boolean add){counts.merge(MessagesStorage.TopicKey.of(d,t),n,(a,b)->add?a+b:b);}
    void updateUnreadReactionsCount(long d,long t,int n){updateDialogUnreadReactions(d,t,n,false);}
  }
  static class Topics {Map<MessagesStorage.TopicKey,TLRPC.TL_forumTopic> values=new HashMap<>();
    TLRPC.TL_forumTopic findTopic(long id,long t){return values.get(MessagesStorage.TopicKey.of(-id,t));}
    int updateReactionsUnread(long d,long t,int n,boolean diff){var k=MessagesStorage.TopicKey.of(d,t);var v=values.computeIfAbsent(k,z->new TLRPC.TL_forumTopic());return v.unread_reactions_count=diff?v.unread_reactions_count+n:n;}
  }
  static class Net {ArrayList<BiConsumer<Object,Object>> pending=new ArrayList<>();
    void sendRequest(Object req,BiConsumer<Object,Object> cb){pending.add(cb);}}
  static final class ConnectionsManager {static Net getInstance(int a){throw new AssertionError();}}
  int currentAccount=0;Net net=new Net();Disk storage=new Disk();Topics topicsController=new Topics();Bus bus=new Bus();
  Map<Long,TLRPC.Dialog> dialogs_dict=new HashMap<>(); Net getConnectionsManager(){return net;}
  Disk getMessagesStorage(){return storage;} Topics getTopicsController(){return topicsController;}
  Bus getNotificationCenter(){return bus;} Run getMessagesController(){return this;}
  Peer getInputPeer(long d){return new Peer(d);} boolean isForum(long d){return d==-12;}boolean isMonoForum(long d){return d==-13;}
  final ConcurrentHashMap<MessagesStorage.TopicKey,Object> pendingReactionCounts=new ConcurrentHashMap<>();
""" + method("private void checkUnreadReactionsInternal2(") + method("void onGhostReactionReadCommitted(") + """
  void submit(long d,long t,boolean absolute,boolean delta,int amount){
    checkUnreadReactionsInternal2(Owners.id,d,t,absolute,delta,amount,new ArrayList<>());}
  TLRPC.TL_messages_peerDialogs reply(long d,int n){var result=new TLRPC.TL_messages_peerDialogs();
    var one=new TLRPC.Dialog();one.peer=new Peer(d);one.unread_reactions_count=n;result.dialogs.add(one);return result;}
  TLRPC.TL_messages_forumTopics forum(int t,int n){var result=new TLRPC.TL_messages_forumTopics(); var one=new TLRPC.TL_forumTopic();
    one.id=t;one.unread_reactions_count=n;result.topics.add(one);return result;}
  TLRPC.TL_messages_savedDialogs saved(long t,int n){var result=new TLRPC.TL_messages_savedDialogs();var one=new TLRPC.savedDialog();
    one.peer=new Peer(t);one.unread_reactions_count=n;result.dialogs.add(one);return result;}
  int disk(long d,long t){return storage.counts.getOrDefault(MessagesStorage.TopicKey.of(d,t),-1);}
  static int checks;static void check(boolean ok,String name){if(!ok)throw new AssertionError(name);checks++;}
  void run(){
    var d=new TLRPC.Dialog();d.unread_reactions_count=3;dialogs_dict.put(10L,d);
    submit(10,0,true,false,0);submit(10,0,true,false,0);
    net.pending.get(1).accept(reply(10,4),null);net.pending.get(0).accept(reply(10,11),null);
    check(d.unread_reactions_count==4 && disk(10,0)==4,"late raw 11 may not replace 4");
    submit(10,0,true,false,0);onGhostReactionReadCommitted(10,0,4);net.pending.get(2).accept(reply(10,11),null);
    check(d.unread_reactions_count==3,"local read survives old raw snapshot");
    submit(10,0,true,false,0);Owners.id--;net.pending.get(3).accept(reply(10,11),null);
    check(d.unread_reactions_count==3 && disk(10,0)==4,"same slot new backend cannot receive old count");
    submit(10,0,true,false,0);net.pending.get(4).accept(reply(9,11),null);
    check(d.unread_reactions_count==3,"wrong dialog refused");
    submit(10,0,true,false,0);net.pending.get(5).accept(new TLRPC.TL_messages_peerDialogs(),null);
    check(d.unread_reactions_count==3,"missing dialog is not confirmed empty");
    submit(10,0,true,false,0);net.pending.get(6).accept(reply(10,0),null);
    check(d.unread_reactions_count==0 && disk(10,0)==0,"exact genuine zero accepted");
    submit(-12,5,true,false,0);submit(-12,6,true,false,0);
    net.pending.get(8).accept(forum(6,7),null);net.pending.get(7).accept(forum(5,2),null);
    check(disk(-12,5)==2 && disk(-12,6)==7,"sibling topics independent");
    submit(-12,5,true,false,0);net.pending.get(9).accept(forum(6,11),null);check(disk(-12,5)==2,"wrong forum topic");
    submit(-13,-89,true,false,0);net.pending.get(10).accept(saved(-88,11),null);check(disk(-13,-89)==-1,"wrong saved peer");
    submit(-13,-89,true,false,0);net.pending.get(11).accept(saved(-89,3),null);check(disk(-13,-89)==3,"exact saved peer");
    submit(11,0,true,false,0);submit(11,0,false,true,1);
    check(net.pending.size()==14,"delta cannot replace a missing baseline");net.pending.get(12).accept(reply(11,11),null);
    check(disk(11,0)==-1,"superseded baseline is not committed");net.pending.get(13).accept(reply(11,12),null);
    check(disk(11,0)==12,"cold cache receives both original and newer unread");
    submit(10,0,false,true,1);check(d.unread_reactions_count==1 && disk(10,0)==1,"warm positive delta unchanged");
    submit(10,0,true,false,0);net.pending.get(14).accept(null,"timeout");
    check(d.unread_reactions_count==1 && pendingReactionCounts.isEmpty(),"failed requests retire without changing counts");
    var group=new TLRPC.Dialog(); dialogs_dict.put(-18L,group);submit(-18,0,false,true,1);
    check(bus.did==-18 && bus.count==1 && disk(-18,0)==1,"Ghost ordinary-channel badge hears the same live delta as private chats");
    submit(-18,0,false,true,-1);check(bus.count==0 && disk(-18,0)==0,"Ghost ordinary-channel badge clears");
    PlusGhost.hidden=false;bus.count=-1;submit(-18,0,false,true,1);
    check(bus.count==-1 && disk(-18,0)==1,"ordinary non-Ghost channel retains existing notification path");
    System.out.println(checks+" callback ordering/response identity controls passed");
  } public static void main(String[] args){new Run().run();}
}"""
with tempfile.TemporaryDirectory() as td:
    path = Path(td, "Run.java")
    path.write_text(java)
    subprocess.run(["java", "-m", "jdk.compiler/com.sun.tools.javac.Main", "-source", "17", "-target", "17", "-d", td, str(path)], check=True)
    subprocess.run(["java", "-cp", td, "Run"], check=True)
