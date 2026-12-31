import java.io.*;
import java.nio.file.*;
import java.util.*;
import jdk.jfr.consumer.*;

/**
 * Offline analysis of JFR stacks using the same windows as AtmHotspots.
 * Each axis counts a stack at most once. Axes, and samples in simultaneous
 * threads, must not be summed to estimate a saving in wall-clock time.
 */
final class AtmResourceWork {
    private record Key(int window, String axis, String bucket, String thread) {}
    private static final class Sample {
        long hits, objects, weight, loads, clipped, transformed;
        long first = Long.MAX_VALUE, last;
        void classLoad(long start, long end, boolean transformedPath) {
            loads++;
            first = Math.min(first, start);
            last = Math.max(last,end);
            if (transformedPath) transformed++;
        }
        void add(long bytes, boolean cut) {
            if (bytes < 0) hits++;
            else {
                objects++;
                weight += bytes;
            }
            if (cut) clipped++;
        }
    }
    private final List<AtmHotspots.Window> windows;
    private final Map<Key,Sample> rows = new LinkedHashMap<>();
    private static final String PATH = "net.minecraft.server.packs.PathPackResources";
    private static final String UNION = "cpw.mods.niofs.union.UnionPath";
    private static final String JOINER = "com.google.common.base.Joiner";
    private static final String FILTER = "dev.latvian.mods.kubejs.recipe.filter.RegexIDFilter";
    private static final String RESOURCE = "net.minecraft.resources.ResourceLocation";

    AtmResourceWork(List<AtmHotspots.Window> windows) {
        this.windows = windows;
    }
    private Sample counter(int w, String axis, String bucket, String thread) {
        return rows.computeIfAbsent(new Key(w,axis,bucket,thread), k->new Sample());
    }
    void add(RecordedEvent e, int w, boolean cpu, boolean load) {
        String thread = AtmHotspots.role(cpu ? e.getThread("sampledThread") : e.getThread());
        if (load) {
            String name = e.getClass("loadedClass").getName();
            String group = switch(name) {
                case PATH -> "resources";
                case UNION -> "union_path";
                case JOINER -> "joiner";
                case FILTER -> "id_filter";
                case RESOURCE -> "resource_location";
                case "dev.fastdfu.transform.Plugin" -> "mod_plugin";
                case "org.spongepowered.asm.mixin.transformer.MixinProcessor" -> "mixin";
                default -> name.startsWith(PATH+"$$Lambda") ? "path_lambda" :
                        name.startsWith("earth.terrarium.adastra.common.registry.ModItems$$Lambda") ? "ad_items" :
                        name.startsWith("earth.terrarium.adastra.common.registry.ModBlocks$$Lambda") ? "ad_blocks" :
                        name.startsWith("earth.terrarium.handcrafted.common.registry.ModItems$$Lambda") ? "hand_items" :
                        name.startsWith("earth.terrarium.handcrafted.common.registry.ModBlocks$$Lambda") ? "hand_blocks" : null;
            };
            if (group!=null) {
                var origin=windows.get(0).start();
                long from=java.time.Duration.between(origin,e.getStartTime()).toMillis();
                long to=java.time.Duration.between(origin,e.getEndTime()).toMillis();
                boolean changed=false;
                var stack=e.getStackTrace();
                if(stack!=null) for(var f:stack.getFrames()) {
                    var method=f.getMethod();
                    if(method==null) continue;
                    String cls=method.getType().getName();
                    if(cls.endsWith(".TransformingClassLoader") ||
                       (cls.endsWith(".ClassTransformer") && method.getName().equals("transform"))) changed=true;
                }
                counter(w,"load",group,thread).classLoad(from,to,changed);
                var cl=e.getClass("loadedClass").getClassLoader();
                String kind=(cl==null||cl.getType()==null)?"bootstrap":cl.getType().getName();
                String category=kind.endsWith(".TransformingClassLoader")?"transforming":
                        kind.endsWith(".ModuleClassLoader")?"module":
                        kind.equals("bootstrap")?"bootstrap":kind.contains("AppClassLoader")?"system":"other";
                counter(w,"loader_"+category,group,thread).classLoad(from,to,changed);
            }
            return;
        }
        var trace = e.getStackTrace();
        if (trace == null || trace.getFrames().isEmpty()) return;
        boolean listing=false, callback=false, join=false, pack=false, id=false, path=false,
                zip=false, win=false, item=false, regex=false, resource=false, otherJoin=false,
                files=false, helper=false, manager=false, jlist=false, fettle=false, saw=false;
        String operation=null, match=null, caller=null;
        for (var frame: trace.getFrames()) {
            var m=frame.getMethod();
            if (m==null) continue;
            String type=m.getType().getName(), name=m.getName();
            if (type.equals(PATH)) {
                pack=true;
                listing |= name.equals("listPath") || name.startsWith("lambda$listPath$");
                callback |= name.startsWith("lambda$listPath$");
            } else if (type.equals(JOINER)) {
                join |= name.equals("join") || name.equals("appendTo") || name.equals("toString");
            } else if (type.equals(UNION)) {
                path=true;
                if (operation==null) operation=switch(name) {
                    case "toString" -> "render";
                    case "getName" -> "segment";
                    case "getNameCount" -> "size";
                    case "relativize" -> "relative";
                    case "resolve" -> "resolve";
                    case "normalize" -> "normalize";
                    case "<init>" -> "construct";
                    default -> "other";
                };
            } else if (type.equals("jdk.nio.zipfs.ZipPath")) zip=true;
            else if (type.equals("sun.nio.fs.WindowsPath")) win=true;
            else if (type.equals("java.lang.String")) otherJoin |= name.equals("join");
            else if (type.equals("java.nio.file.Files") || type.startsWith("java.nio.file.FileTree")) files=true;
            else if (type.equals(RESOURCE)) resource=true;
            else if (type.equals(FILTER)) id=true;
            else if (type.startsWith("java.util.regex.")) {
                regex=true;
                if (match==null) match=switch(name) {
                    case "matcher","<init>" -> "new_matcher";
                    case "match","matches" -> "test";
                    case "find","search" -> "find";
                    default -> "other";
                };
            } else if (type.startsWith("dev.fastdfu.") && (name.contains("oin") || type.contains("PackPath"))) helper=true;
            if (type.equals("net.minecraft.world.item.ItemStack")) item=true;
            if (type.equals("net.minecraft.world.item.crafting.RecipeManager")) {
                manager=true;
                jlist |= name.contains("getAllRecipesFor");
            }
            if (type.contains("fettle") && type.contains("RecipeIndex")) fettle=true;
            if (type.contains("sawmill")) saw=true;
            if (caller==null && pack && !type.equals(PATH)) {
                if (type.contains("MultiPackResourceManager")) caller="multi_pack";
                else if (type.contains("FallbackResourceManager")) caller="fallback";
                else if (type.contains("ResourceCache")) caller="cache";
                else if (type.contains("PackResources")) caller="pack";
            }
        }
        long bytes=cpu?-1:e.getLong("weight");
        boolean cut=trace.isTruncated();
        counter(w,"total","all",thread).add(bytes,cut);
        if (pack) {
            counter(w,"pack", !listing?"other":callback?"callback":"walk",thread).add(bytes,cut);
            counter(w,"pack_owner",caller==null?"other":caller,thread).add(bytes,cut);
        }
        if (listing) {
            String action = (helper?"helper":join?"joiner":resource?"resource_id":path?"path":
                    otherJoin?"string_join":files?"files":"other");
            counter(w,"list_work",action,thread).add(bytes,cut);
        }
        if (join) counter(w,"join_calls",callback?"callback":listing?"walk":"other",thread).add(bytes,cut);
        if (callback && join) {
            counter(w,"join_path",path?"union":zip?"zip":win?"windows":"not_seen",thread).add(bytes,cut);
            counter(w,"join_innermost",operation!=null?operation:otherJoin?"string_join":"other",thread).add(bytes,cut);
        }
        if (path) counter(w,"union",listing?(join?"pack_join":"pack_other"):pack?"pack_nonlist":"other",thread).add(bytes,cut);
        if (id) counter(w,"id_filter",regex?match:resource?"resource_id":"other",thread).add(bytes,cut);
        if (fettle) counter(w,"fettle",saw?"sawmill":jlist?"list":manager?"other_query":"unknown",thread).add(bytes,cut);
        if (manager) counter(w,"manager",fettle?"index":item?"item":"other",thread).add(bytes,cut);
    }
    void write(Path dest) throws IOException {
        var list=new ArrayList<>(rows.keySet());
        list.sort(Comparator.comparingInt(Key::window).thenComparing(Key::axis).thenComparing(Key::bucket).thenComparing(Key::thread));
        try(var out=Files.newBufferedWriter(dest)) {
            out.write("window,axis,bucket,thread,cpu_samples,allocation_samples,allocation_weight,loads,truncated_samples,first_ms,last_ms,transformer_frames\n");
            for (var k:list) {
                var s=rows.get(k);
                out.write(String.join(",",windows.get(k.window).name(),k.axis,k.bucket,k.thread)+","+
                        s.hits+","+s.objects+","+s.weight+","+s.loads+","+s.clipped+","+ (s.loads==0?"":s.first)+","+
                        (s.loads==0?"":s.last)+","+s.transformed+"\n");
            }
        }
    }
    public static void main(String[] args) throws Exception {
        if (args.length!=2) throw new IllegalArgumentException("trial-directory output.csv");
        var dir=Path.of(args[0]);
        var file=dir.resolve("client.jfr");
        var times=AtmHotspots.windows(dir,AtmHotspots.start(file));
        var stats = new AtmResourceWork(times);
        try(var reader=new RecordingFile(file)) {
            while(reader.hasMoreEvents()) {
                var e=reader.readEvent();
                String type=e.getEventType().getName();
                boolean cpu=type.equals("jdk.ExecutionSample"), load=type.equals("jdk.ClassLoad");
                if (!load && !cpu && !type.equals("jdk.ObjectAllocationSample")) continue;
                for (int i=0;i<times.size();i++) if(times.get(i).includes(e.getStartTime())) {
                    stats.add(e,i,cpu,load);
                    break;
                }
            }
        }
        stats.write(Path.of(args[1]));
    }
}
