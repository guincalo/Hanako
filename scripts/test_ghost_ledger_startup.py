#!/usr/bin/env python3
"""Replay production prune against a partly initialized, persisted second account.

This targets the source-visible startup interleaving, not an Android timing test.
"""
import os
from pathlib import Path
import subprocess,sys,tempfile
source_path=Path(sys.argv[1] if __name__ == "__main__" and len(sys.argv) > 1 else 'TMessagesProj/src/main/java/it/belloworld/mercurygram/PlusReadLedger.java')
prior=sys.argv;sys.argv=['startup',str(source_path)];ns={"__name__": "__main__"}
fixture=Path(__file__).with_name('test_ghost_ledger_retention.py').read_text()
exec(compile(fixture.split('with tempfile.TemporaryDirectory() as work:')[0],str(Path(__file__)), 'exec'),ns)
sys.argv=prior
java=ns['java']
if 'private static void indexReactionScope(' not in java:
    java=java[:-1]+ns['method']('private static void indexReactionScope(')+'\n}'
java=java.replace('return a==0 ? owner : NO_OWNER;', 'return a==0 ? owner : a==1 && UserConfig.secondLoaded ? -86 : NO_OWNER;')
start=java.index('    static class UserConfig {');end=java.index('    static class DialogObject',start)
java=java[:start]+'''    static class UserConfig {
        static final int MAX_ACCOUNT_COUNT=4;
        static boolean secondLoaded;
        final int slot;
        UserConfig(int a){slot=a;}
        static boolean hasStoredConfig(int a){return a==0||a==1;}
        static UserConfig getInstance(int a){return new UserConfig(a);}
        boolean isConfigLoaded(){return slot!=1||secondLoaded;}
    }
'''+java[end:]
start=java.index('    public static void main(String[] args)');end=java.index('\n    }',start)+6
java=java[:start]+r'''
    public static void main(String[] args) {
        points.data.put("u-84_5",17);points.data.put("u-86_6",29);
        points.data.put("u-88_7",31);points.data.put("malformed",1);
        recordReadPoint("u-84_8",40);
        check(points.getInt("u-86_6",0)==29,"first account read does not delete still-loading account marker");
        check(!pruned,"prune latch remains unset while stored account is loading");
        UserConfig.secondLoaded=true;
        recordReadPoint("u-84_9",45);
        check(points.getInt("u-86_6",0)==29,"second account marker survives eventual cleanup");
        check(pruned,"prune eventually runs once after accounts ready");
        check(!points.contains("u-88_7")&&!points.contains("malformed"),"actual absent owner and malformed marker still removed");
        check(points.getInt("u-84_8",0)==40&&points.getInt("u-84_9",0)==45,"both local reads remain recorded");
        System.out.println((checks-failures)+"/"+checks+" startup assertions");
        if(failures!=0)System.exit(1);
    }
'''+java[end:]
with tempfile.TemporaryDirectory() as td:
    p=Path(td)/'Witness.java';p.write_text(java);jvm=os.getenv('JAVA','java')
    subprocess.run([jvm,'-m','jdk.compiler/com.sun.tools.javac.Main','-source','17','-target','17','-Xlint:-options',str(p)],check=True)
    subprocess.run([jvm,'-cp',td,'Witness'],check=True)
