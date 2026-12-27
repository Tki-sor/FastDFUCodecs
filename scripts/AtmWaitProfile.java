import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import jdk.jfr.consumer.*;

/**
 * Offline JFR wait accounting for ATM10. Usage: java scripts/AtmWaitProfile.java
 * waits.csv none pathToFirstRecording 0.1.7 pathToSecondRecording
 *
 * Each input directory contains client.jfr and probe.txt. Only completed JFR events
 * above the recording thresholds are visible. A park on a future identifies its
 * waiter, not the task that will complete it. I/O duration includes work in the OS.
 * "total" summarizes the corresponding "site" rows. Durations on different threads
 * can run concurrently. Do not add totals to sites or infer wall time across roles.
 * Thread counts refer to observed waits only. A zero total is not proof a thread
 * never ran. Use one reader JDK for all cases, since JFR clock conversion can
 * shift the fraction of a wait on a millisecond probe boundary.
 */
final class AtmWaitProfile {
    static final List<String> ROLES=List.of("client","server","mod_sync","datafix");
    static final Set<String> EVENTS=Set.of("jdk.ThreadPark","jdk.JavaMonitorEnter",
            "jdk.JavaMonitorWait","jdk.ThreadSleep","jdk.SocketRead","jdk.SocketWrite",
            "jdk.FileRead","jdk.FileWrite");
    static final Pattern SYMBOL=Pattern.compile("[A-Za-z_$][A-Za-z0-9_$.]*");
    record Site(String event,String reason,String caller){}
    record Span(long thread,long begin,long end,Site site){}

    static String role(RecordedThread thread){
        if(thread==null || thread.getJavaName()==null)return null;
        // The original main thread is renamed during client setup.
        return switch(thread.getJavaName()){
            case "main","Render thread" -> "client";
            case "Server thread" -> "server";
            case "modloading-sync-worker" -> "mod_sync";
            case "Datafixer Bootstrap" -> "datafix";
            default -> null;
        };
    }

    // Export only a Java symbol and a line number. Never serialize event payloads,
    // raw stacks, thread names, lock identities, file paths or network endpoints.
    static Site site(RecordedEvent event){
        String reason="other",caller="unknown";
        var trace=event.getStackTrace();
        if(trace!=null)for(var frame:trace.getFrames()){
            var m=frame.getMethod();
            if(m==null)continue;
            String type=m.getType().getName(),method=m.getName();
            if(type.equals("java.util.concurrent.CompletableFuture") &&
                    (method.equals("join")||method.equals("get")))reason="CompletableFuture."+method;
            if(type.startsWith("java.") || type.startsWith("javax.") || type.startsWith("jdk.")
                    || type.startsWith("sun.") || type.startsWith("com.sun."))continue;
            int lambda=type.indexOf("$$Lambda");
            if(lambda>=0)type=type.substring(0,lambda)+"$$Lambda";
            int hidden=type.indexOf(".0x");
            if(hidden>=0)type=type.substring(0,hidden);
            if(!SYMBOL.matcher(type).matches() || !(SYMBOL.matcher(method).matches() ||
                    method.equals("<clinit>") || method.equals("<init>")))continue;
            caller=type+"."+method+(frame.getLineNumber()>0?":"+frame.getLineNumber():"");
            break;
        }
        return new Site(event.getEventType().getName(),reason,caller);
    }

    static final class Counts {
        final Set<Long> threads=new HashSet<>();
        long events,elapsed,max;
        void add(long thread,long ns){
            threads.add(thread);
            events++;
            elapsed+=ns;
            max=Math.max(max,ns);
        }
        void write(PrintWriter out,String prefix,String scope,Site site){
            out.printf(Locale.ROOT,"%s,%s,%s,%s,%s,%d,%d,%.6f,%.6f%n",prefix,scope,
                    site.event,site.reason,site.caller,threads.size(),events,elapsed/1e6,max/1e6);
        }
    }

    static final class Window {
        final String phase;
        final long start,stop;
        final Map<String,List<Span>> spans=new HashMap<>();
        Window(String phase,long start,long stop){
            if(start<0 || stop<=start)throw new IllegalArgumentException("Invalid "+phase+" markers");
            this.phase=phase;this.start=start;this.stop=stop;
        }
        void add(String role,long id,long begin,long end,RecordedEvent event){
            long a=Math.max(start,begin),b=Math.min(stop,end);
            if(a<b)spans.computeIfAbsent(role,k->new ArrayList<>()).add(new Span(id,a,b,site(event)));
        }
        void print(PrintWriter out,String label){
            for(String role:ROLES){
                var rows=spans.getOrDefault(role,new ArrayList<>());
                // JFR events need not be in start order. Give the earlier interval
                // priority, choosing the outer event on an exact start-time tie.
                rows.sort(Comparator.comparingLong(Span::thread).thenComparingLong(Span::begin)
                        .thenComparing(Comparator.comparingLong(Span::end).reversed()));
                Counts total=new Counts();
                Map<Site,Counts> sites=new LinkedHashMap<>();
                long previous=-1,cursor=start;
                for(Span s:rows){
                    if(previous!=s.thread){previous=s.thread;cursor=start;}
                    if(s.end<=cursor)continue;
                    long ns=s.end-Math.max(cursor,s.begin);
                    cursor=s.end;
                    total.add(s.thread,ns);
                    sites.computeIfAbsent(s.site,k->new Counts()).add(s.thread,ns);
                }
                String prefix=label+","+phase+","+((stop-start)/1_000_000)+","+role;
                total.write(out,prefix,"total",new Site("all","all","all"));
                sites.entrySet().stream().sorted(Comparator.comparingLong(
                        (Map.Entry<Site,Counts> entry)->entry.getValue().elapsed).reversed())
                        .forEach(e->e.getValue().write(out,prefix,"site",e.getKey()));
            }
        }
    }

    static Instant jvmStart(Path file)throws IOException{
        try(var recording=new RecordingFile(file)){
            while(recording.hasMoreEvents()){
                var e=recording.readEvent();
                if(e.getEventType().getName().equals("jdk.JVMInformation"))return e.getInstant("jvmStartTime");
            }
        }
        throw new IOException("Missing JVM start time");
    }
    static List<Window> windows(Path probe)throws IOException{
        var t=new HashMap<String,Long>();
        for(String line:Files.readAllLines(probe)){
            var v=line.split(" ",3);
            if(v.length>=2 && v[0].matches("[0-9]+"))
                t.putIfAbsent(v[1],Math.multiplyExact(Long.parseLong(v[0]),1_000_000L));
        }
        var result=new ArrayList<Window>();
        result.add(new Window("menu",0,t.getOrDefault("menu",-1L)));
        if(t.containsKey("ready"))result.add(new Window("entry",t.getOrDefault("open",-1L),t.get("ready")));
        if(t.containsKey("reload_client"))
            result.add(new Window("reload",t.getOrDefault("reload_request",-1L),t.get("reload_client")));
        for(int i=1;i<result.size();i++)if(result.get(i).start<result.get(i-1).stop)
            throw new IOException("Overlapping probe windows");
        return result;
    }
    static void read(PrintWriter out,String label,Path dir)throws IOException{
        if(!label.matches("[a-zA-Z0-9][a-zA-Z0-9._-]*"))throw new IllegalArgumentException("Invalid label");
        Path file=dir.resolve("client.jfr");
        Instant start=jvmStart(file);
        var windows=windows(dir.resolve("probe.txt"));
        try(var recording=new RecordingFile(file)){
            while(recording.hasMoreEvents()){
                var e=recording.readEvent();
                if(!EVENTS.contains(e.getEventType().getName()))continue;
                var thread=e.getThread();
                String role=role(thread);
                if(role==null || thread.getJavaThreadId()<=0)continue;
                long a=Duration.between(start,e.getStartTime()).toNanos();
                long b=Duration.between(start,e.getEndTime()).toNanos();
                for(var w:windows)w.add(role,thread.getJavaThreadId(),a,b,e);
            }
        }
        for(var w:windows)w.print(out,label);
    }
    public static void main(String[] args)throws IOException{
        if(args.length<3 || args.length%2==0)
            throw new IllegalArgumentException("Expected output CSV and label/directory pairs");
        try(var out=new PrintWriter(Files.newBufferedWriter(Path.of(args[0])))){
            out.println("version,phase,phase_ms,role,scope,event,reason,caller,threads,count,total_ms,longest_ms");
            for(int i=1;i<args.length;i+=2)read(out,args[i],Path.of(args[i+1]));
            if(out.checkError())throw new IOException("Wait summary write failed");
        }
    }
}
