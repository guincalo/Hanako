#!/usr/bin/env python3
"""Compile production Read-All ledger methods; replay exact identities and disk-failure results.

Uses the existing narrow host data model, extended with separate volatile/durable
preference maps. This is not an Android filesystem or lifecycle test.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
source_path=Path(sys.argv[1] if __name__ == "__main__" and len(sys.argv) > 1 else 'TMessagesProj/src/main/java/it/belloworld/mercurygram/PlusReadLedger.java')
prior=sys.argv
sys.argv=['batch-test',str(source_path)]
ns={"__name__": "__main__"}
fixture=Path(__file__).with_name('test_ghost_ledger_retention.py').read_text()
exec(compile(fixture.split('with tempfile.TemporaryDirectory() as work:')[0],str(Path(__file__)), 'exec'),ns)
sys.argv=prior
java=ns['java']
record_sig='public static synchronized boolean recordSeenPage(' if 'public static synchronized boolean recordSeenPage(' in ns['source'] else 'public static boolean recordSeenPage('
for signature in ['private static void indexReactionScope(', 'private static boolean completeReactionList(', record_sig, 'public static boolean seenMention(', 'public static boolean onlySeenReactions(']:
    if signature not in java: java=java[:-1]+ns['method'](signature)+'\n}'
java=java.replace('org.telegram.messenger.MessageObject.','MessageObject.').replace('event.peer_id.user_id','event.peer_id').replace('PlusReadLedger.class','Witness.class')
java=java.replace('static final int MAX_ACCOUNT_COUNT=4;', 'static final int MAX_ACCOUNT_COUNT=4; long getClientUserId(){return 42;}')
java=java.replace('static long archiveOwner(int a){return a==0 ? owner : NO_OWNER;}','static long archiveOwner(int a){return a==0 ? owner : NO_OWNER;}\n        static boolean ownsArchive(int a,long o){return o!=NO_OWNER && archiveOwner(a)==o;}')
java=java.replace('static class DialogObject {','static class MessageObject {static long getDialogId(TLRPC.Message m){return m.did;} static boolean isVoiceMessage(TLRPC.Message m){return m.voice;} static boolean isRoundVideoMessage(TLRPC.Message m){return m.round;}}\n    static class DialogObject {static boolean isEncryptedDialog(long d){return d==Long.MIN_VALUE;}')
java=java.replace('static class Message {int id,date,edit_date; boolean mentioned=true;}','static class Message {int id,date,edit_date; long did=5; boolean mentioned=true,media_unread=true,voice,round; TL_messageReactions reactions;}\n        static class TL_messageEmpty extends Message {}\n        static class ReactionCount {int count=1;}')
java=java.replace('static class TL_messageReactions {ArrayList','static class TL_messageReactions {boolean min,reactions_as_tags; ArrayList<ReactionCount> results=new ArrayList<>(List.of(new ReactionCount())); ArrayList')
java=java.replace('Map<String,Integer> data=new HashMap<>();','Map<String,Integer> data=new HashMap<>(),disk=new HashMap<>(); boolean failCommit,swapOwner; int commits; java.util.concurrent.CountDownLatch entered,release;')
java=java.replace('void apply(){for(String k:removals)data.remove(k);data.putAll(puts);}','void apply(){for(String k:removals)data.remove(k);data.putAll(puts);}\n            boolean commit(){apply();commits++; if(entered!=null){entered.countDown();try{release.await();}catch(InterruptedException e){throw new RuntimeException(e);}} if(swapOwner)owner=-86; if(failCommit)return false; disk=new HashMap<>(data);return true;}')
start=java.index('    public static void main(String[] args)')
end=java.index('\n    }',start)+6
java=java[:start]+r'''
    static ArrayList<TLRPC.Message> page(TLRPC.Message... ms){return new ArrayList<>(List.of(ms));}
    static ArrayList<Long> topics(Long... ts){return new ArrayList<>(List.of(ts));}
    static boolean write(boolean mentions,ArrayList<TLRPC.Message> ms,ArrayList<Long> ts){return recordSeenPage(0,-84,5,mentions,ms,ts);}
    static TLRPC.Message reacted(int mid,int date){var m=mention(mid,100,0);m.reactions=reaction(date,"heart");return m;}
    static void fresh(){owner=-84; hidden=true;seenScopes=new HashSet<>();events=new SharedPreferences();}
    public static void main(String[] args) throws Exception {
        fresh();var mentions=new ArrayList<TLRPC.Message>();var ts=new ArrayList<Long>();
        for(int i=1;i<=46;i++){mentions.add(mention(i,100+i,0));ts.add(0L);}
        check(write(true,mentions,ts),"46 mentions persist together");
        check(events.commits==1 && events.disk.size()==46,"one durable commit for entire mention page");
        check(hasSeenEvents(0,5,0,true),"batch updates mention scope index");
        check(write(false,page(reacted(47,147),reacted(48,148),reacted(49,149)),topics(12L,12L,13L)),"three hearts persist under their topics");
        check(events.commits==2 && events.disk.size()==49,"reaction page uses one additional commit");
        check(hasSeenEvents(0,5,12,false)&&hasSeenEvents(0,5,0,false),"topic and dialog-wide reaction indices updated");
        events.data=new HashMap<>(events.disk);seenScopes=null;
        check(seenMentionRevision(0,5,mention(1,101,0)),"mention exact revision survives durable reload");
        check(!seenMentionRevision(0,5,mention(1,101,1)),"new edit remains unread");
        var old=reaction(147,"heart");clampReactions(0,5,12,47,old);
        check(!old.recent_reactions.get(0).unread,"old topic heart remains read");
        var newer=reaction(150,"heart");clampReactions(0,5,12,47,newer);
        check(newer.recent_reactions.get(0).unread,"new heart remains unread on same message");
        var other=reaction(147,"heart");clampReactions(0,5,13,47,other);
        check(other.recent_reactions.get(0).unread,"other topic does not inherit suppression");
        fresh();events.failCommit=true;
        check(!write(true,page(mention(1,101,0)),topics(0L)),"failed disk write is reported");
        check(events.disk.isEmpty()&&!events.data.isEmpty(),"failed commit explicitly leaves volatile-only facts");
        events.failCommit=false;
        check(write(true,page(mention(1,101,0)),topics(0L)) && events.commits==2 && events.disk.size()==1,"identical retry flushes previously failed commit");
        fresh();owner=-86;
        check(!write(true,page(mention(1,101,0)),topics(0L))&&events.commits==0,"stale owner performs no write");
        fresh();events.swapOwner=true;
        check(!write(true,page(mention(1,101,0)),topics(0L))&&events.disk.containsKey("u-84_5:m:1:0:badge"),"owner switch at commit cannot publish for new owner");
        fresh();hidden=false;
        check(!write(true,page(mention(1,101,0)),topics(0L))&&events.commits==0,"normal mode performs no Ghost write");
        fresh();var wrong=mention(2,102,0);wrong.did=6;
        check(!write(true,page(mention(1,101,0),wrong),topics(0L,0L))&&events.commits==0&&events.data.isEmpty(),"foreign member aborts whole page before commit");
        check(!write(true,page(mention(1,101,0)),topics()),"misaligned scope list rejected");
        check(!write(true,page(mention(1,101,0)),topics(-2L)),"negative peer-like topic rejected");
        check(!write(true,page(mention(1,101,0),mention(1,101,0)),topics(0L,0L)),"duplicate message rejected");
        var broken=reacted(1,101);broken.reactions.results.get(0).count=2;
        check(!write(false,page(broken),topics(0L))&&events.commits==1&&events.disk.size()==1,"truncated row persists known event but cannot claim completeness");
        fresh();
        broken=reacted(1,101);broken.reactions.recent_reactions.get(0).date=0;
        check(!write(false,page(broken),topics(0L))&&events.disk.isEmpty(),"unidentifiable reaction cannot claim completeness or hide unknown event");
        fresh();
        broken=reacted(1,101);broken.reactions.recent_reactions.add(broken.reactions.recent_reactions.get(0));broken.reactions.results.get(0).count=2;
        check(!write(false,page(broken),topics(0L))&&events.disk.size()==1,"duplicate event cannot manufacture complete page");
        fresh();
        broken=reacted(1,101);broken.reactions.recent_reactions.get(0).unread=false;
        check(!write(false,page(broken),topics(0L))&&events.disk.isEmpty(),"unread-page row with no unread flags or prior fact is incomplete");
        broken.reactions.recent_reactions.get(0).unread=true;
        check(write(false,page(broken),topics(0L)),"identified incoming reaction establishes exact proof");
        broken.reactions.recent_reactions.get(0).unread=false;
        check(write(false,page(broken),topics(0L)),"previous exact proof settles later flagless reaction row");
        var empty=reacted(2,102);empty.reactions.recent_reactions.clear();empty.reactions.results.clear();
        check(!write(false,page(empty),topics(0L)),"empty reaction row does not manufacture unread identity");
        fresh();var voice=mention(1,101,0);voice.voice=true;
        var round=mention(2,102,0);round.round=true;
        var plain=mention(3,103,0);
        check(write(true,page(voice,round,plain),topics(0L,0L,0L)),"bulk voice round and plain badges stored");
        events.data=new HashMap<>(events.disk);seenScopes=null;
        check(seenMentionRevision(0,5,voice)&&seenMentionRevision(0,5,round),"voice and round badge facts survive reload");
        check(!seenMention(0,5,voice)&&!seenMention(0,5,round),"bulk badge fact cannot mark unplayed voice or round content played");
        check(seenMention(0,5,plain),"plain mention content bit follows badge read");
        recordMention(0,5,voice);recordMention(0,5,round);
        events.disk=new HashMap<>(events.data);events.data=new HashMap<>(events.disk);seenScopes=null;
        check(seenMention(0,5,voice)&&seenMention(0,5,round),"actual local playback fact still suppresses voice and round after reload");
        voice.edit_date=1;
        check(!seenMention(0,5,voice)&&!seenMentionRevision(0,5,voice),"edited voice revision remains new");
        fresh();events.entered=new java.util.concurrent.CountDownLatch(1);events.release=new java.util.concurrent.CountDownLatch(1);
        var failure=new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread writer=new Thread(()->{try{write(true,page(mention(4,104,0)),topics(0L));}catch(Throwable e){failure.set(e);}});
        writer.start();check(events.entered.await(2,java.util.concurrent.TimeUnit.SECONDS),"writer reached disk barrier");
        Thread reader=new Thread(()->hasSeenEvents(0,5,0,true));reader.start();reader.join(1000);
        boolean readerFinished=!reader.isAlive();events.release.countDown();writer.join();reader.join();
        check(readerFinished&&failure.get()==null,"slow durable write does not hold UI ledger monitor");
        System.out.println((checks-failures)+"/"+checks+" batch assertions");
        if(failures!=0)System.exit(1);
    }
'''+java[end:]
with tempfile.TemporaryDirectory() as td:
    p=Path(td)/'Witness.java';p.write_text(java)
    jvm=os.getenv('JAVA','java')
    subprocess.run([jvm,'-m','jdk.compiler/com.sun.tools.javac.Main','-source','17','-target','17','-Xlint:-options',str(p)],check=True)
    subprocess.run([jvm,'-cp',td,'Witness'],check=True)
