import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import jdk.jfr.consumer.*;

/**
 * Offline companion to AtmHotspots.java, Java 21+. Compile both sources together.
 * Reads JFR events only, never exports file names, thread names or stack text.
 * A count is the number of visible events that overlap a phase. For cross-phase
 * events only the intersecting duration is counted. Multiple threads can overlap.
 * The union is elapsed time covered by any reported event of the same category.
 * JFR thresholds and truncated stacks can hide short or deep calls. In particular
 * the absence of a captured force or park does not imply no disk or server work.
 */
final class AtmStorageWork {
    enum Bucket {
        force_all, force_scan_close, force_region_other, force_unknown,
        park_server_structure, park_server_map_loot, park_async_structure,
        force_during_server_map_park
    }
    record Span(long start, long end) {
        Span {
            if (start>=end) throw new IllegalArgumentException("Empty time interval");
        }
        long duration() { return end-start; }
    }
    static List<Span> union(List<Span> intervals) {
        var result=new ArrayList<Span>();
        for (Span n:intervals.stream().sorted(Comparator.comparingLong(Span::start)).toList()) {
            if (result.isEmpty() || n.start>result.getLast().end) result.add(n);
            else {
                var p=result.removeLast();
                result.add(new Span(p.start,Math.max(n.end,p.end)));
            }
        }
        return result;
    }
    static List<Span> intersect(List<Span> a,List<Span> b) {
        var result=new ArrayList<Span>();
        int i=0,j=0;
        while(i<a.size() && j<b.size()) {
            Span x=a.get(i),y=b.get(j);
            long lo=Math.max(x.start,y.start),hi=Math.min(x.end,y.end);
            if (lo<hi) result.add(new Span(lo,hi));
            if (x.end<y.end) i++;
            else j++;
        }
        return result;
    }
    static long sum(List<Span> intervals) {
        return intervals.stream().mapToLong(Span::duration).sum();
    }
    static Span clip(AtmHotspots.Window w,Instant start,Instant end) {
        long lo=Math.max(0,Duration.between(w.start(),start).toNanos());
        long hi=Duration.between(w.start(),end.isAfter(w.end())?w.end():end).toNanos();
        return lo<hi?new Span(lo,hi):null;
    }

    static final class Phase {
        final AtmHotspots.Window w;
        final Map<Bucket,List<Span>> durations=new EnumMap<>(Bucket.class);
        Phase(AtmHotspots.Window w) {
            this.w=w;
            for (var bucket:Bucket.values()) durations.put(bucket,new ArrayList<>());
        }
        void event(RecordedEvent e,boolean force) {
            Span s=clip(w,e.getStartTime(),e.getEndTime());
            if (s==null) return;
            var stack=e.getStackTrace();
            if (force) {
                durations.get(Bucket.force_all).add(s);
                if (stack==null || stack.getFrames().isEmpty()) {
                    durations.get(Bucket.force_unknown).add(s);
                    return;
                }
            }
            if (stack==null) return;
            boolean closed=false,lookup=false,scan=false,check=false,map=false,loot=false,async=false;
            for (var frame:stack.getFrames()) {
                var method=frame.getMethod();
                if (method==null) continue;
                String type=method.getType().getName(), name=method.getName();
                if (force) {
                    if (type.equals("net.minecraft.world.level.chunk.storage.RegionFile"))
                        closed |= name.equals("close");
                    if (type.equals("net.minecraft.world.level.chunk.storage.RegionFileStorage")) {
                        lookup |= name.equals("getRegionFile");
                        scan |= name.equals("scanChunk");
                    }
                } else {
                    check |= type.equals("net.minecraft.world.level.levelgen.structure.StructureCheck") &&
                            name.equals("tryLoadFromStorage");
                    map |= type.equals("net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction") &&
                            name.equals("run");
                    loot |= type.equals("cy.jdkdigital.jeistuff.recipe.LootRecipes") &&
                            name.equals("applyLootModifiers");
                    async |= type.equals("com.telepathicgrunt.repurposedstructures.utils.AsyncLocator");
                }
            }
            if (force && closed) {
                durations.get(lookup && scan ? Bucket.force_scan_close : Bucket.force_region_other).add(s);
            } else if (!force && check) {
                if ("server".equals(AtmHotspots.role(e.getThread()))) {
                    durations.get(Bucket.park_server_structure).add(s);
                    if (map && loot) durations.get(Bucket.park_server_map_loot).add(s);
                }
                if (async) durations.get(Bucket.park_async_structure).add(s);
            }
        }
        void write(List<String> rows) {
            var overlap=intersect(union(durations.get(Bucket.force_scan_close)),
                    union(durations.get(Bucket.park_server_map_loot)));
            durations.put(Bucket.force_during_server_map_park,overlap);
            for (var entry:durations.entrySet()) {
                var a=entry.getValue();
                long n=sum(a),elapsed=sum(union(a)),max=a.stream().mapToLong(Span::duration).max().orElse(0L);
                rows.add(String.format(Locale.ROOT,"%s,%s,%d,%.3f,%.3f,%.3f,%.3f",w.name(),
                        entry.getKey(),a.size(),n/1e6,elapsed/1e6,max/1e6,
                        Duration.between(w.start(),w.end()).toNanos()/1e6));
            }
        }
    }

    static void check() {
        var a=union(List.of(new Span(7,10),new Span(1,7),new Span(2,4),new Span(13,20)));
        var b=union(List.of(new Span(0,1),new Span(3,6),new Span(8,14),new Span(15,22)));
        if (sum(a)!=16 || !intersect(a,b).equals(List.of(new Span(3,6),new Span(8,10),
                new Span(13,14),new Span(15,20))) || !intersect(a,List.of()).isEmpty())
            throw new AssertionError("Time union mismatch");
        var t=Instant.EPOCH;
        var w=new AtmHotspots.Window("bounds",t,t.plusNanos(100));
        if (!new Span(0,100).equals(clip(w,t.minusNanos(1),t.plusNanos(101))) ||
                clip(w,t.minusNanos(30),t)!=null || clip(w,t.plusNanos(100),t.plusNanos(200))!=null)
            throw new AssertionError("Phase clipping mismatch");
    }

    public static void main(String[] args) throws Exception {
        check();
        if (args.length==0) return;
        if (args.length!=2) throw new IllegalArgumentException("Trial directory and output CSV required");
        Path trial=Path.of(args[0]),file=trial.resolve("client.jfr");
        var phases=AtmHotspots.windows(trial,AtmHotspots.start(file)).stream()
                .filter(w->Set.of("entry","server","client").contains(w.name())).map(Phase::new).toList();
        if (phases.size()!=3) throw new IllegalArgumentException("Expected complete diagnostic world run");
        try (var recording=new RecordingFile(file)) {
            while(recording.hasMoreEvents()) {
                var e=recording.readEvent();
                String type=e.getEventType().getName();
                boolean force=type.equals("jdk.FileForce");
                if (!force && !type.equals("jdk.ThreadPark")) continue;
                for (var p:phases) p.event(e,force);
            }
        }
        var rows=new ArrayList<String>();
        rows.add("phase,bucket,count,total_ms,union_ms,max_ms,phase_ms");
        for (var p:phases) p.write(rows);
        Files.write(Path.of(args[1]),rows);
    }
}
