"""Compile the edited Java methods against deterministic local storage/transport stand-ins.
Not a full Android compile or real Telegram test."""
from pathlib import Path
import subprocess,os,tempfile
p=Path("TMessagesProj/src/main/java")
g=(p/"it/belloworld/mercurygram/PlusGhost.java").read_text()
m=(p/"org/telegram/messenger/MessagesController.java").read_text()
l=(p/"it/belloworld/mercurygram/PlusReadLedger.java").read_text()
s=(p/"org/telegram/messenger/MessagesStorage.java").read_text()
c=(p/"org/telegram/ui/ChatActivity.java").read_text()
def method(s,start):
    a=s.index(start); b=s.index("{",a); depth=1; i=b+1
    while depth:
        depth+=(s[i]=="{")-(s[i]=="}"); i+=1
    return s[a:i]
def strip(s):
    return s.replace("org.telegram.messenger.","").replace("it.belloworld.mercurygram.","")
dispatch=g[g.index("ConfirmedRead read = confirmedReads.get(o);"):g.index("if (o == null || !validAccount(account) || !isEnabled(account))",g.index("ConfirmedRead read = confirmedReads.get(o);"))]
badge=m[m.index("if (historyOnly && currentDialog != null)"):m.index("ArrayList<MessageObject> newMsgs = new_dialogMessage.get(value.id);",m.index("if (historyOnly && currentDialog != null)"))]
assert "processDialogsUpdate(dialogs, null, false, true);" in m
assert "processDialogsUpdate(dialogsRes, encChats, fromCache, false);" in m
assert "readNow(account, readDialog)" not in method(g,"public static RequestDelegate wrapCompletion(")
assert "allowReads(" not in method(g,"private static void acknowledgeRecordedHistory(")
assert "readNow(int account" in g and "allowReads(account, dialogId, MANUAL_READ_WINDOW_MS)" in g
assert c.count("PlusReadLedger.recordPendingMention(")==3
assert m.count("PlusReadLedger.recordPendingMention(")==1
# incoming messagesReadContent notification isn't treated as new local intent
assert "recordPendingMention" not in c[c.index("} else if (id == NotificationCenter.messagesReadContent)"):c.index("} else if (id ==",c.index("} else if (id == NotificationCenter.messagesReadContent)")+10)]
stub=r'''
import java.util.*;
import java.util.function.Consumer;
public class Witness {
 static int OPT_READS=1,OPT_READ_ON_SEND=2,OPT_ONLINE=3,OFFLINE_DELAY_MS=1;
 static long owner=41, point=17;
 static boolean enabled=true, opt=true, forum=false;
 static long did=5;
 static TLObject sent; static RequestDelegate callback;
 static final ArrayList<TLObject> requests=new ArrayList<>();
 static final Map<TLObject,ConfirmedRead> confirmedReads=new WeakHashMap<>();
 static final Map<String,Object> pendingMentionsInFlight=new HashMap<>(); static final long MENTION_RECEIPT_LEASE_MS=120000L;
 static final long[] lastActivityAt={0};
 static boolean validAccount(int a){return a==0;} static boolean isEnabled(int a){return enabled;}
 static boolean active(int a,int o){return enabled;} static boolean isHidden(int a,int o){return o!=OPT_ONLINE && opt;}
 static long interactionDialogId(TLObject o){return did;} static boolean isActivityRequest(TLObject o){return false;}
 static void markMaybeOnline(int a){} static void scheduleOffline(int a,int b){}
 static class SystemClock {static long elapsedRealtime(){return 0;}}
 static class AndroidUtilities {
  static ArrayList<Runnable> timers=new ArrayList<>();
  static void runOnUIThread(Runnable r){r.run();}
  static void runOnUIThread(Runnable r,long ms){timers.add(r);}
  static void cancelRunOnUIThread(Runnable r){timers.remove(r);}
  static void expire(){var due=new ArrayList<>(timers);timers.clear();for(var r:due)r.run();}
 }
 static class PlusUtil {static long archiveOwner(int a){return owner;} static boolean ownsArchive(int a,long o){return o==owner;}}
 static class PlusGhost {static boolean readsHidden(int a,long d){return enabled && opt;}}
 static class FileLog {static void e(String s){}}
 static class Context {static final int MODE_PRIVATE=0;}
 static class ApplicationLoader {static App applicationContext=new App();}
 static class App {
  SharedPreferences prefs=new SharedPreferences();
  SharedPreferences getSharedPreferences(String name,int mode){return prefs;}
 }
 static class SharedPreferences {
  Map<String,Integer> data=new HashMap<>();
  Map<String,?> getAll(){return new HashMap<>(data);}
  boolean contains(String k){return data.containsKey(k);}
  int getInt(String k,int d){return data.getOrDefault(k,d);}
  Editor edit(){return new Editor();}
  class Editor {
   Map<String,Integer> puts=new HashMap<>(); Set<String> removes=new HashSet<>();
   Editor putInt(String k,int v){puts.put(k,v);return this;}
   Editor remove(String k){removes.add(k);return this;}
   boolean commit(){data.keySet().removeAll(removes);data.putAll(puts);return true;}
  }
 }
 static class PlusReadLedger {
  static int MAX_PENDING_MENTIONS=500;
  static int get(int a,long d,long t){return d==did?(int)point:0;}
  static String userKey(long o,long d,long t){return d==0?null:"u"+o+"_"+d;}
'''
ledger=strip("\n".join(method(l,x) for x in ["private static SharedPreferences pendingMentionPrefs(","public static final class PendingMention","public static void recordPendingMention(","public static synchronized ArrayList<PendingMention> pendingMentions(","public static synchronized boolean stillPendingMention(","public static void retirePendingMentions("]))
storage=r'''
 }
 static class DialogObject {static boolean isEncryptedDialog(long d){return d==99;}}
 static class UserConfig {static UserConfig getInstance(int a){return new UserConfig();} long getClientUserId(){return 44;}}
 static class TLObject {}
 interface RequestDelegate {void run(TLObject r,Object e);}
 static class TLRPC {
  static class Message {int id,edit_date,date; long dialog_id; boolean mentioned,media_unread;}
  static class InputPeer {long id;}
  static class TL_inputPeerUser extends InputPeer {} static class TL_inputPeerChat extends InputPeer {}
  static class TL_inputPeerChannel extends InputPeer {}
  static class InputChannel {long channel_id;}
  static class TL_channels_readHistory extends TLObject {InputChannel channel;int max_id;}
  static class TL_messages_readHistory extends TLObject {InputPeer peer;int max_id;}
  static class TL_messages_affectedMessages extends TLObject {int pts,pts_count;}
  static class TL_messages_readMessageContents extends TLObject {ArrayList<Integer> id=new ArrayList<>();}
  static class TL_channels_readMessageContents extends TLObject {InputChannel channel;ArrayList<Integer> id=new ArrayList<>();}
  static class TL_boolTrue extends TLObject {}
 }
 static class MessageObject {
  TLRPC.Message messageOwner;boolean deleted;
  int getId(){return messageOwner.id;}
  static long getDialogId(TLRPC.Message m){return m.dialog_id;}
 }
 static class Queue {void postRunnable(Runnable r){r.run();}}
 static class MessagesStorage {
  static final MessagesStorage instance=new MessagesStorage();int currentAccount=0;
  static MessagesStorage getInstance(int a){return instance;}
  Queue storageQueue=new Queue();Queue getStorageQueue(){return storageQueue;}
  Map<String,TLRPC.Message> cached=new HashMap<>();
  TLRPC.Message getMessageInternal(long d,int mid){return cached.get(d+":"+mid);}
'''
match=strip(method(s,"public void matchPendingMentionReads("))
transport=r'''
 }
 static long peerDialogId(TLRPC.InputPeer p){return p.id;}
 static class MessagesController {
  static MessagesController instance=new MessagesController();
  static MessagesController getInstance(int a){return instance;}
  Map<Long,ArrayList<MessageObject>> dialogMessage=new HashMap<>();
  boolean isForum(long d){return forum;} boolean isMonoForum(long d){return false;}
  TLRPC.InputPeer getInputPeer(long d){TLRPC.InputPeer p=d<0?new TLRPC.TL_inputPeerChannel():new TLRPC.TL_inputPeerUser();p.id=d;return p;}
  TLRPC.InputChannel getInputChannel(long d){var ch=new TLRPC.InputChannel();ch.channel_id=d;return ch;}
  void processNewDifferenceParams(int a,int b,int c,int d){}
 }
 static class ConnectionsManager {
  static ConnectionsManager getInstance(int a){return new ConnectionsManager();}
  void sendRequest(TLObject req,RequestDelegate cb){sent=req;callback=cb;requests.add(req);}
 }
 static void noteContentRead(long d,TLRPC.TL_messages_readMessageContents r){}
 static boolean drop(TLObject o,RequestDelegate cb){return true;}
'''
methods=strip("\n".join(method(g,x) for x in ["private static final class ConfirmedRead","private static final class ReadIntent","public static RequestDelegate wrapCompletion(","private static void acknowledgeRecordedHistory(","private static void acknowledgeRecordedMentions("]))
boundary="static boolean dispatch(int account,TLObject o,RequestDelegate onComplete){"+dispatch+"return true;}\n static class Dialog {boolean unread_mark; int unread_count,read_inbox_max_id,read_outbox_max_id,unread_poll_votes_count,unread_mentions_count,unread_reactions_count;}\n static void badges(boolean historyOnly,Dialog currentDialog,Dialog value){"+badge+"}\n"
tests=r'''
 static int checks=0;
 static void check(boolean b,String why){checks++;if(!b)throw new AssertionError(why);}
 static TLRPC.Message msg(long d,int id,int edit){
  var m=new TLRPC.Message();m.id=id;m.date=100+id;m.edit_date=edit;m.dialog_id=d;m.mentioned=true;m.media_unread=true;return m;
 }
 static void record(TLRPC.Message m){PlusReadLedger.recordPendingMention(0,m.dialog_id,m);MessagesStorage.instance.cached.put(m.dialog_id+":"+m.id,m);}
 static int pending(long d){return PlusReadLedger.pendingMentions(0,owner,d).size();}
 static void reset(){sent=null;requests.clear();}
 public static void main(String[] args){
  TLObject write=new TLObject();RequestDelegate noop=(r,e)->{};
  check(wrapCompletion(0,write,null)==null && sent==null,"no callback sends no receipt");
  wrapCompletion(0,write,noop).run(null,null);check(sent==null,"no response");
  wrapCompletion(0,write,noop).run(new TLObject(),new Object());check(sent==null,"error");
  var old=wrapCompletion(0,write,noop);owner=42;old.run(new TLObject(),null);check(sent==null,"owner changed");
  forum=true;wrapCompletion(0,write,noop).run(new TLObject(),null);check(sent==null,"forum");
  forum=false;point=0;wrapCompletion(0,write,noop).run(new TLObject(),null);check(sent==null,"no ledger");
  point=17;wrapCompletion(0,write,noop).run(new TLObject(),null);
  check(sent instanceof TLRPC.TL_messages_readHistory,"exact native history");
  check(((TLRPC.TL_messages_readHistory)sent).max_id==17,"recorded watermark");
  var one=sent;check(!dispatch(0,one,callback),"confirmed dispatch");
  check(dispatch(0,one,callback),"exactly once permission");
  check(dispatch(0,new TLObject(),callback),"unrelated request not admitted");
  wrapCompletion(0,write,noop).run(new TLObject(),null);owner=43;
  check(dispatch(0,sent,callback),"owner changed before dispatch");
  check(point==17,"pending retained without genuine sync");
  Dialog stale=new Dialog();stale.unread_count=27;stale.unread_poll_votes_count=5;stale.unread_mentions_count=27;stale.unread_reactions_count=8;
  Dialog present=new Dialog();present.read_inbox_max_id=150;present.unread_mark=true;present.unread_mentions_count=0;present.unread_reactions_count=2;
  badges(true,present,stale);check(stale.unread_mentions_count==0 && stale.unread_reactions_count==2,"history-only stale snapshot");
  check(stale.unread_count==0 && stale.unread_poll_votes_count==0 && stale.unread_mark && stale.read_inbox_max_id==150,"history preserves read progress");
  stale.unread_mentions_count=27;badges(false,present,stale);check(stale.unread_mentions_count==27,"normal server update unchanged");
  point=0;reset();
  forum=true;record(msg(-7,1,1));forum=false;record(msg(44,1,1));
  check(pending(-7)==0 && pending(44)==0,"excluded chats do not fill the pending queue");
  record(msg(5,1,1)); record(msg(5,2,1));record(msg(6,3,1));
  MessagesStorage.instance.cached.put("5:2",msg(5,2,2));
  MessagesStorage.instance.cached.put("5:4",msg(5,4,0)); // unseen, not recorded
  check(pending(5)==2 && pending(6)==1,"durable exact local records + chat isolation");
  owner=44;check(pending(5)==0,"other owner separate");owner=43;
  wrapCompletion(0,write,noop).run(new TLObject(),null);
  check(sent instanceof TLRPC.TL_messages_readMessageContents,"message-specific native request");
  check(((TLRPC.TL_messages_readMessageContents)sent).id.equals(List.of(1)),"changed and unseen excluded");
  var receipt=sent;var cb=callback;
  wrapCompletion(0,write,noop).run(new TLObject(),null);
  check(requests.size()==1,"concurrent confirmation cannot duplicate in-flight ID");
  check(!dispatch(0,receipt,cb),"specific native content dispatch");
  cb.run(null,new Object());check(pending(5)==2,"failed acknowledgement retained");
  reset();wrapCompletion(0,write,noop).run(new TLObject(),null);
  check(!dispatch(0,sent,callback),"new explicit interaction retry");
  var fake=new TLRPC.TL_messages_affectedMessages();fake.pts=-1;
  callback.run(fake,null);check(pending(5)==2,"negative pts fake result not acknowledgement");
  reset();wrapCompletion(0,write,noop).run(new TLObject(),null);
  check(!dispatch(0,sent,callback),"exact read allowed");
  var accepted=new TLRPC.TL_messages_affectedMessages();accepted.pts=12;
  callback.run(accepted,null);check(pending(5)==1 && pending(6)==1,"only genuinely acked ID retired");
  reset();wrapCompletion(0,write,noop).run(new TLObject(),null);check(sent==null,"changed version retained but skipped");
  did=-8;record(msg(-8,9,0));
  wrapCompletion(0,write,noop).run(new TLObject(),null);
  check(sent instanceof TLRPC.TL_channels_readMessageContents,"channel native request");
  var channelReq=sent;var channelCb=callback;opt=false;
  check(dispatch(0,channelReq,channelCb),"changed policy prevents dispatch");
  channelCb.run(new TLRPC.TL_boolTrue(),null);check(pending(-8)==1,"synthetic channel true cannot retire never-admitted ID");
  opt=true;reset();wrapCompletion(0,write,noop).run(new TLObject(),null);
  check(!dispatch(0,sent,callback),"genuine channel dispatch");
  callback.run(new TLRPC.TL_boolTrue(),null);check(pending(-8)==0,"native channel true retires exact ID");
  did=10;reset();record(msg(10,11,0));point=13;
  var delayed=wrapCompletion(0,write,noop);
  record(msg(10,12,0));point=20;delayed.run(new TLObject(),null);
  check(requests.size()==2 && ((TLRPC.TL_messages_readHistory)requests.get(0)).max_id==13,"history frozen at dispatch");
  check(((TLRPC.TL_messages_readMessageContents)sent).id.equals(List.of(11)),"later read not included");
  var retry=sent;var retryCb=callback;
  check(!dispatch(0,retry,retryCb),"initial one-shot admission");
  check(dispatch(0,retry,retryCb),"reinitialized connection cannot resend");
  retryCb.run(accepted,null);check(pending(10)==2,"fake replay callback cannot acknowledge earlier admission");
  did=12;point=0;reset();record(msg(12,21,0));
  wrapCompletion(0,write,noop).run(new TLObject(),null);
  var late=sent;var lateCb=callback;check(!dispatch(0,late,lateCb),"old request actually admitted");
  int beforeExpiry=requests.size();AndroidUtilities.expire();
  check(requests.size()==beforeExpiry && pending(12)==1,"lease expiry neither submits nor retires");
  wrapCompletion(0,write,noop).run(new TLObject(),null);
  var newer=sent;var newerCb=callback;check(newer!=late && !dispatch(0,newer,newerCb),"later confirmed interaction can reconcile");
  lateCb.run(null,new Object());check(pending(12)==1,"late uncertain result retains pending");
  int afterLate=requests.size();wrapCompletion(0,write,noop).run(new TLObject(),null);
  check(requests.size()==afterLate,"older result cannot release newer lease");
  newerCb.run(accepted,null);check(pending(12)==0,"new genuine acknowledgement retires exact pending");
  System.out.println(checks+" extracted Java assertions pass; Android integration not executed");
 }
}
'''
with tempfile.TemporaryDirectory() as tmp:
    j=Path(tmp)/"Witness.java"
    j.write_text(stub+ledger+storage+match+transport+methods+boundary+tests)
    java=os.environ.get("JAVA","java")
    ecj=os.environ.get("ECJ_JAR")
    compiler=([java,"-jar",ecj,"-17","-nowarn"] if ecj else
              [java,"-m","jdk.compiler/com.sun.tools.javac.Main","-source","17","-target","17","-Xlint:-options"])
    subprocess.run(compiler+[str(j)],check=True)
    subprocess.run([java,"-cp",tmp,"Witness"],check=True)
