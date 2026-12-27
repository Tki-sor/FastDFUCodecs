import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import jdk.jfr.consumer.*;

/** Context for diagnostic runs only. Do not combine these with the unprofiled timing series. */
class AtmSystemProfile {
    record Phase(String label,Instant start,Instant stop){}
    static final class Data {
        double machine,jvm,pauses,longest;
        long loadTicks,collections,compilations,maxBefore,maxAfter;
        void collect(RecordedEvent event){
            switch(event.getEventType().getName()){
                case "jdk.CPULoad" -> {
                    float user=event.getFloat("jvmUser"),system=event.getFloat("jvmSystem");
                    float total=event.getFloat("machineTotal");
                    if(user<0||system<0||total<0)return;
                    loadTicks++;
                    machine+=total;jvm+=user+system;
                }
                case "jdk.GarbageCollection" -> {
                    collections++;
                    pauses+=event.getDuration("sumOfPauses").toNanos()/1e6;
                    longest=Math.max(longest,event.getDuration("longestPause").toNanos()/1e6);
                }
                case "jdk.GCHeapSummary" -> {
                    long used=event.getLong("heapUsed");
                    String when=event.getString("when");
                    if("Before GC".equals(when))maxBefore=Math.max(used,maxBefore);
                    if("After GC".equals(when))maxAfter=Math.max(used,maxAfter);
                }
                case "jdk.Compilation" -> compilations++;
            }
        }
        void print(PrintWriter out,String version,Phase phase){
            if(loadTicks==0)throw new IllegalStateException("Missing CPU samples");
            out.printf(Locale.ROOT,"%s,%s,%d,%d,%.3f,%.3f,%.3f,%d,%.3f,%.3f,%d,%d,%d%n",
                    version,phase.label,phase.stop.toEpochMilli()-phase.start.toEpochMilli(),loadTicks,
                    100*machine/loadTicks,100*jvm/loadTicks,100*(machine-jvm)/loadTicks,
                    collections,pauses,longest,maxBefore,maxAfter,compilations);
        }
    }
    static void read(Path dir,String label,PrintWriter out)throws Exception{
        if(!label.matches("[a-zA-Z0-9._-]+"))throw new IllegalArgumentException("Invalid label");
        Path file=dir.resolve("client.jfr");
        Instant start=null;
        try(var recording=new RecordingFile(file)){
            while(recording.hasMoreEvents()){
                var e=recording.readEvent();
                if(e.getEventType().getName().equals("jdk.JVMInformation")){
                    start=e.getInstant("jvmStartTime");
                    break;
                }
            }
        }
        if(start==null)throw new IllegalStateException("No JVM start time");
        var stamps=new HashMap<String,Instant>();
        for(String line:Files.readAllLines(dir.resolve("probe.txt"))){
            var v=line.split(" ",3);
            if(v.length>=2&&v[0].matches("[0-9]+"))stamps.putIfAbsent(v[1],start.plusMillis(Long.parseLong(v[0])));
        }
        var phases=new LinkedHashMap<Phase,Data>();
        phases.put(new Phase("menu",start,stamps.get("menu")),new Data());
        if(stamps.containsKey("ready"))phases.put(new Phase("entry",stamps.get("open"),stamps.get("ready")),new Data());
        if(stamps.containsKey("reload_client"))phases.put(new Phase("reload",stamps.get("reload_request"),stamps.get("reload_client")),new Data());
        try(var recording=new RecordingFile(file)){
            while(recording.hasMoreEvents()){
                var e=recording.readEvent();
                switch(e.getEventType().getName()){
                    case "jdk.CPULoad","jdk.GarbageCollection","jdk.GCHeapSummary","jdk.Compilation" -> {}
                    default -> {continue;}
                }
                Instant at=e.getStartTime();
                for(var entry:phases.entrySet()){
                    var p=entry.getKey();
                    if(!at.isBefore(p.start)&&at.isBefore(p.stop)){entry.getValue().collect(e);break;}
                }
            }
        }
        phases.forEach((p,d)->d.print(out,label,p));
    }
    public static void main(String[] args)throws Exception{
        if(args.length<3||args.length%2==0)throw new IllegalArgumentException("Output CSV followed by label/path pairs");
        try(var out=new PrintWriter(Files.newBufferedWriter(Path.of(args[0])))){
            out.println("version,phase,duration_ms,cpu_samples,machine_pct,jvm_pct,other_pct,gc_count,gc_sum_pause_ms,gc_longest_ms,peak_before_gc_B,peak_after_gc_B,jit_events");
            for(int i=1;i<args.length;i+=2)read(Path.of(args[i+1]),args[i],out);
            if(out.checkError())throw new IOException("Profile output failure");
        }
    }
}
