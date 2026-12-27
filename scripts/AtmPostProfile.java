import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.time.*;
import jdk.jfr.consumer.*;

/** JDK 25. Arguments: client.jfr latest.log output.csv. Counts inclusive, each method once per sample. */
final class AtmPostProfile {
    record Key(String thread,String what,String symbol){}
    static Map<Key,Long> data=new HashMap<>();
    static void add(String t,String k,String s,long n) {data.merge(new Key(t,k,s),n,Long::sum);}
    static String group(String name) {
        if(name==null)return "vm";
        if(name.startsWith("modloading-sync"))return "sync";
        if(name.startsWith("modloading"))return "mod";
        if(name.startsWith("Render thread") || name.equals("main"))return "main";
        if(name.startsWith("Worker-ResourceReload"))return "assets";
        if(name.startsWith("Worker-"))return "worker";
        if(name.startsWith("ForkJoin"))return "fork";
        return "other";
    }
    public static void main(String[] args)throws Exception{
        Pattern timestamp=Pattern.compile("(\\d\\d:\\d\\d:\\d\\d\\.\\d{3})\\]");
        LocalTime start=null,end=null;
        for(String line:Files.readAllLines(Path.of(args[1]))) {
            var m=timestamp.matcher(line);
            if(!m.find())continue;
            if(line.contains("Vanilla bootstrap took"))start=LocalTime.parse(m.group(1));
            if(line.contains("Game took"))end=LocalTime.parse(m.group(1));
        }
        if(start==null||end==null)throw new IOException("Need a complete single-run log");
        long span=Duration.between(start,end).toMillis();
        if(span<=0||span>900_000)throw new IOException("Bad benchmark window");
        Instant a=null,b=null;
        try(var file=new RecordingFile(Path.of(args[0]))){
            while(file.hasMoreEvents()){
                var e=file.readEvent();
                if(a==null){
                    a=e.getStartTime().atZone(ZoneId.systemDefault()).with(start).toInstant();
                    b=a.plusMillis(span);
                }
                var name=e.getEventType().getName();
                boolean exec=name.equals("jdk.ExecutionSample"), alloc=name.equals("jdk.ObjectAllocationSample");
                boolean nat=name.equals("jdk.NativeMethodSample");
                if((exec||alloc||nat) && (e.getStartTime().isBefore(a)||!e.getStartTime().isBefore(b))) continue;
                if(!exec&&!alloc&&!nat) {
                    if(!e.getEndTime().isAfter(a)||!e.getStartTime().isBefore(b))continue;
                    if(!Set.of("jdk.SocketRead","jdk.ThreadPark","jdk.JavaMonitorEnter","jdk.FileRead","jdk.JavaMonitorWait","jdk.ThreadSleep","jdk.GCPhasePause").contains(name))continue;
                    long dur=Duration.between(e.getStartTime().isBefore(a)?a:e.getStartTime(),e.getEndTime().isAfter(b)?b:e.getEndTime()).toMillis();
                    if(dur<1)continue;
                    String t=e.getThread()==null?"vm":group(e.getThread().getJavaName());
                    add(t,"wait_ms",name,dur);
                    if(dur>=20 && e.getStackTrace()!=null){
                        for(var f:e.getStackTrace().getFrames()){
                            var method=f.getMethod();if(method==null)continue;
                            var c=method.getType().getName();
                            if(c.startsWith("java.")||c.startsWith("jdk.")||c.startsWith("sun."))continue;
                            add(t,"wait_site_ms",name+" "+c+"."+method.getName(),dur);break;
                        }
                    }
                    continue;
                }
                var thread=alloc?e.getThread():e.getThread("sampledThread");
                if(thread==null||thread.getJavaName()==null||e.getStackTrace()==null)continue;
                String t=group(thread.getJavaName()),k=exec?"cpu":nat?"native":"alloc_B";
                long n=alloc?e.getLong("weight"):1;
                add(t,k,"TOTAL",n);
                var seen=new HashSet<String>();
                boolean top=true,app=true;
                for(var f:e.getStackTrace().getFrames()){
                    var m=f.getMethod();if(m==null)continue;
                    String c=m.getType().getName(),s=c+"."+m.getName();
                    if(!seen.add(s))continue;
                    if(alloc && s.equals("net.minecraft.resources.ResourceLocation.validPathChar"))
                        add(t,"path_object_B",e.getClass("objectClass").getName(),n);
                    if(top){add(t,k+"_leaf",s,n);top=false;}
                    if(app && !c.startsWith("java.")&&!c.startsWith("jdk.")&&!c.startsWith("sun.")&&!c.startsWith("com.sun.")){
                        add(t,k+"_app",s,n);app=false;
                    }
                    add(t,k,s,n);
                }
            }
        }
        try(var w=Files.newBufferedWriter(Path.of(args[2]))){
            w.write("thread,metric,method,value\n");
            var entries=new ArrayList<>(data.entrySet());
            entries.sort(Map.Entry.<Key,Long>comparingByValue().reversed());
            for(var entry:entries){
                var key=entry.getKey();
                if (key.symbol.contains("$$Lambda")) continue;
                w.write(key.thread+","+key.what+","+key.symbol.replace(',','_')+","+entry.getValue()+"\n");
            }
        }
        System.out.println("post_ms="+span);
    }
}
