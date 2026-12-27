import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.regex.*;
import jdk.jfr.consumer.*;

/**
 * java -XX:ActiveProcessorCount=3 -Xmx768m scripts/AtmProfile.java client.jfr probe.txt outdir
 * Offline analysis. Only fixed categories, class/method symbols and aggregate numbers are written.
 * ExecutionSample and NativeMethodSample are separate. Allocation weight is an estimate.
 * "startup", "entry" and "reload_N" include their smaller subphases. Do not add these rows.
 * Event counts use the start instant. Durations are clipped to each window, including events
 * already running at its left edge. ClassLoad times can nest; thread_union_ms merges nested
 * events on the same thread. Parallel threads still overlap. JFR thresholds apply to waits/I/O.
 */
public final class AtmProfile {
    enum Site {
        all, class_loader, module_loader, class_init, jdk_reflection, lambda_link,
        module_layer_build, jdk_module_resolution, jdk_module_graph, transforming_loader,
        mixin_opcode, mixin_lookup, asm_class_reader, asm_read_code, union_byte_channel,
        transform, asm, mixin, access_transform, modlauncher, neoforge_loading, mod_discovery,
        secure_jar, archive, file, network, block_init_cache, block_rebuild, support,
        voxel_shape, voxel_join, voxel_optimize, voxel_initializers, lithium_shape, bitset_expand,
        items_init, registries, datafixer, serialization, gson, nbt, reload, client_assets,
        model, textures, shaders, recipes, advancements, worldgen, jei, kubejs, fastdfu,
        client_loop, server_loop
    }

    private static void tag(String c, String m, EnumSet<Site> sites) {
        if (c.equals("net.minecraft.client.Minecraft") && m.equals("run")) sites.add(Site.client_loop);
        if (c.equals("net.minecraft.server.MinecraftServer") && m.equals("runServer")) sites.add(Site.server_loop);
        if (m.equals("<clinit>")) sites.add(Site.class_init);
        if (c.contains("ModuleClassLoader") || c.contains("TransformingClassLoader")) {
            sites.add(Site.module_loader);
            sites.add(Site.class_loader);
        }
        if (c.equals("java.lang.ClassLoader") || c.startsWith("jdk.internal.loader.")
                || c.startsWith("java.net.URLClassLoader")) sites.add(Site.class_loader);
        if (c.startsWith("jdk.internal.reflect.") || c.startsWith("java.lang.reflect.")) sites.add(Site.jdk_reflection);
        if (c.startsWith("java.lang.invoke.")) sites.add(Site.lambda_link);
        if (c.equals("cpw.mods.modlauncher.ModuleLayerHandler") && m.equals("buildLayer")) sites.add(Site.module_layer_build);
        if (c.equals("java.lang.module.Resolver")) {
            sites.add(Site.jdk_module_resolution);
            if (m.equals("makeGraph")) sites.add(Site.jdk_module_graph);
        }
        if (c.endsWith(".TransformingClassLoader") && m.equals("maybeTransformClassBytes")) sites.add(Site.transforming_loader);
        if (c.equals("org.spongepowered.asm.util.Bytecode") && m.equals("getOpcodeName")) sites.add(Site.mixin_opcode);
        if (c.endsWith(".MixinConfig") && (m.equals("hasMixinsFor") || m.equals("packageMatch"))) sites.add(Site.mixin_lookup);
        if (c.equals("org.objectweb.asm.ClassReader")) {
            sites.add(Site.asm_class_reader);
            if (m.equals("readCode")) sites.add(Site.asm_read_code);
        }
        if (c.equals("cpw.mods.niofs.union.UnionFileSystem") && m.equals("byteChannel")) sites.add(Site.union_byte_channel);
        if (c.startsWith("org.objectweb.asm.")) { sites.add(Site.asm); sites.add(Site.transform); }
        if (c.startsWith("org.spongepowered.asm.")) { sites.add(Site.mixin); sites.add(Site.transform); }
        if (c.contains(".accesstransformer")) { sites.add(Site.access_transform); sites.add(Site.transform); }
        if (c.startsWith("cpw.mods.modlauncher.ClassTransformer") || c.startsWith("cpw.mods.modlauncher.TransformStore"))
            sites.add(Site.transform);
        if (c.startsWith("cpw.mods.modlauncher.")) sites.add(Site.modlauncher);
        if (c.startsWith("net.neoforged.fml.")) sites.add(Site.neoforge_loading);
        if (c.contains(".moddiscovery.") || c.contains(".jarjar.")) sites.add(Site.mod_discovery);
        if (c.startsWith("cpw.mods.jarhandling.") || c.startsWith("cpw.mods.niofs.")) sites.add(Site.secure_jar);
        if (c.startsWith("java.util.zip.") || c.startsWith("jdk.nio.zipfs.") || c.startsWith("java.util.jar.")) sites.add(Site.archive);
        if (c.startsWith("java.io.") || c.startsWith("sun.nio.fs.") || c.startsWith("java.nio.file.")
                || c.startsWith("sun.nio.ch.File")) sites.add(Site.file);
        if (c.startsWith("java.net.") || c.startsWith("sun.net.") || c.startsWith("jdk.internal.net.")
                || c.startsWith("io.netty.")) sites.add(Site.network);
        if (c.endsWith("BlockBehaviour$BlockStateBase") && m.equals("initCache")) sites.add(Site.block_init_cache);
        if (c.equals("net.minecraft.world.level.block.Blocks") && m.equals("rebuildCache")) sites.add(Site.block_rebuild);
        if (c.startsWith("net.minecraft.world.level.block.SupportType") && m.equals("isSupporting")) sites.add(Site.support);
        if (c.startsWith("net.minecraft.world.phys.shapes.")) {
            sites.add(Site.voxel_shape);
            if (c.endsWith(".BitSetDiscreteVoxelShape") && (m.equals("join") || m.startsWith("lambda$join$")))
                sites.add(Site.voxel_join);
            if (m.equals("optimize")) sites.add(Site.voxel_optimize);
        }
        if (m.equals("<clinit>") && c.endsWith("BlockShapes")) sites.add(Site.voxel_initializers);
        if (c.startsWith("net.caffeinemc.mods.lithium.common.shapes.")) sites.add(Site.lithium_shape);
        if (c.equals("java.util.BitSet") && m.equals("expandTo")) sites.add(Site.bitset_expand);
        if (c.equals("net.minecraft.world.item.Items") && m.equals("<clinit>")) sites.add(Site.items_init);
        if (c.startsWith("net.minecraft.resources.Registry") || c.startsWith("net.minecraft.core.registries.")
                || c.startsWith("net.neoforged.neoforge.registries.")) sites.add(Site.registries);
        if (c.startsWith("com.mojang.datafixers.") || c.startsWith("net.minecraft.util.datafix.")) sites.add(Site.datafixer);
        if (c.startsWith("com.mojang.serialization.")) sites.add(Site.serialization);
        if (c.startsWith("com.google.gson.")) sites.add(Site.gson);
        if (c.startsWith("net.minecraft.nbt.")) sites.add(Site.nbt);
        if (c.startsWith("net.minecraft.server.packs.") || c.startsWith("net.minecraft.server.ReloadableServer")
                || c.startsWith("net.minecraft.tags.TagLoader")) sites.add(Site.reload);
        if (c.startsWith("net.minecraft.client.resources.") || c.startsWith("net.neoforged.neoforge.client.")) sites.add(Site.client_assets);
        if (c.startsWith("net.minecraft.client.resources.model.") || c.startsWith("net.minecraft.client.renderer.block.model.")
                || c.startsWith("net.neoforged.neoforge.client.model.")) sites.add(Site.model);
        if (c.startsWith("net.minecraft.client.renderer.texture.") || c.startsWith("com.mojang.blaze3d.platform.NativeImage"))
            sites.add(Site.textures);
        if (c.startsWith("com.mojang.blaze3d.shaders.") || c.startsWith("net.minecraft.client.renderer.Shader")) sites.add(Site.shaders);
        if (c.startsWith("net.minecraft.world.item.crafting.")) sites.add(Site.recipes);
        if (c.startsWith("net.minecraft.advancements.") || c.startsWith("net.minecraft.server.ServerAdvancement")) sites.add(Site.advancements);
        if (c.startsWith("net.minecraft.world.level.levelgen.")) sites.add(Site.worldgen);
        if (c.startsWith("mezz.jei.")) sites.add(Site.jei);
        if (c.startsWith("dev.latvian.mods.")) sites.add(Site.kubejs);
        if (c.startsWith("dev.fastdfu.")) sites.add(Site.fastdfu);
    }

    static String symbol(String name) {
        int hidden=name.indexOf('/');
        if (hidden>=0) name=name.substring(0,hidden);
        int suffix=name.indexOf("+0x");
        if (suffix>=0) name=name.substring(0,suffix);
        return name;
    }

    static String owner(String name) {
        if (name.contains("$$Lambda")) return "generated_lambda";
        if (name.startsWith("[")) return "array";
        int n=name.indexOf('.');
        if (n<0) return "other";
        int p=name.indexOf('.',n+1);
        if (p<0) return name.substring(0,n);
        String prefix=name.substring(0,p);
        if (prefix.equals("net.minecraft") || prefix.equals("net.neoforged") || prefix.equals("cpw.mods")
                || prefix.equals("com.mojang") || prefix.equals("org.spongepowered")) {
            int q=name.indexOf('.',p+1);
            if (q>0) return name.substring(0,q);
        }
        return prefix;
    }

    static String role(RecordedThread t) {
        if (t==null || t.getJavaName()==null) return "unknown";
        String n=t.getJavaName();
        if (n.equals("main")) return "main";
        if (n.equals("Render thread")) return "render";
        if (n.equals("Server thread")) return "server";
        if (n.startsWith("modloading")) return "modloading";
        if (n.startsWith("Worker-")) return "worker";
        if (n.startsWith("ForkJoin")) return "forkjoin";
        if (n.startsWith("JFR ")) return "jfr";
        return "other";
    }

    static final class Frame {
        final String id;
        final EnumSet<Site> sites=EnumSet.noneOf(Site.class);
        final boolean jdk;
        Frame(RecordedMethod method) {
            String c=symbol(method.getType().getName()), m=method.getName();
            id=c+"."+m;
            tag(c,m,sites);
            jdk=c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.") || c.startsWith("com.sun.");
        }
    }
    static final Map<RecordedMethod,Frame> frameCache=new IdentityHashMap<>();
    static final class Stack {
        EnumSet<Site> sites=EnumSet.of(Site.all);
        String top="unavailable", caller, init, transform, loader, opcodeParent, voxelCaller;
        boolean truncated;
        Stack(RecordedStackTrace trace) {
            if (trace==null) return;
            truncated=trace.isTruncated();
            for (var f:trace.getFrames()) {
                var method=f.getMethod();
                if (method==null) continue;
                Frame a=frameCache.computeIfAbsent(method,Frame::new);
                if (top.equals("unavailable")) top=a.id;
                if (caller==null && !a.jdk) caller=a.id;
                if (init==null && a.sites.contains(Site.class_init)) init=a.id;
                if (transform==null && a.sites.contains(Site.transform)) transform=a.id;
                if (loader==null && a.sites.contains(Site.class_loader)) loader=a.id;
                if (opcodeParent==null && sites.contains(Site.mixin_opcode) && !a.sites.contains(Site.mixin_opcode))
                    opcodeParent=a.id;
                if (voxelCaller==null && sites.contains(Site.voxel_join) && !a.jdk
                        && !a.sites.contains(Site.voxel_shape) && !a.sites.contains(Site.lithium_shape)) voxelCaller=a.id;
                sites.addAll(a.sites);
            }
            if (caller==null) caller=top;
        }
    }

    static final class Stats {
        long cpu,nativeSamples,objects,bytes,cut,loads,loadTime,readWrite,socket,park,sleep,monitor,ioBytes;
        long first=Long.MAX_VALUE,last;
    }
    static final class Time {
        long count,nanos,max;
        void add(long ns,boolean start) {
            if (start) count++;
            nanos+=ns;
            max=Math.max(ns,max);
        }
    }

    record Span(long lo,long hi) {}
    static final class Loads {
        final Time total=new Time();
        final List<Span> spans=new ArrayList<>();
        void add(long lo,long hi,boolean start) {
            total.add(hi-lo,start);
            spans.add(new Span(lo,hi));
        }
        long union() {
            spans.sort(Comparator.comparingLong(Span::lo));
            long end=0,sum=0;
            for (Span s:spans) {
                sum+=Math.max(0,s.hi-Math.max(end,s.lo));
                end=Math.max(end,s.hi);
            }
            return sum;
        }
    }

    record Wait(String type,String role,String caller) {}
    record Load(String role, long thread) {}
    static final class Phase {
        final String name;
        final long begin,end;
        final Map<Site,Stats> markers=new EnumMap<>(Site.class);
        final Map<String,Stats> roles=new TreeMap<>();
        final Map<String,Map<Site,Stats>> byThread=new TreeMap<>();
        final Map<String,Map<String,Long>> hot=new TreeMap<>();
        final Map<Wait,Time> waits=new HashMap<>();
        final Map<Load,Loads> loads=new HashMap<>();
        final Map<String,Time> classes=new HashMap<>(),packages=new HashMap<>();
        final Map<String,Time> pauses=new TreeMap<>();
        Phase(String name,long begin,long end) {
            this.name=name; this.begin=begin; this.end=end;
            markers.put(Site.all,new Stats());
        }
        void add(String kind,String symbol,long value) {
            if (symbol!=null) hot.computeIfAbsent(kind,k->new HashMap<>()).merge(symbol,value,Long::sum);
        }
        void event(RecordedEvent e,String type,long lo,long hi,Stack stack) {
            boolean start=lo>=begin;
            long from=Math.max(lo,begin),to=Math.min(hi,end),ns=to-from;
            if (type.equals("GCPhasePause") || type.equals("Compilation")) {
                pauses.computeIfAbsent(type,k->new Time()).add(ns,start);
                return;
            }
            RecordedThread thread=type.endsWith("Sample") && !type.equals("ObjectAllocationSample") ? e.getThread("sampledThread") : e.getThread();
            String role=role(thread);
            long weight=0,bytes=0;
            switch (type) {
                case "ExecutionSample" -> {
                    add("cpu_leaf",stack.top,1);
                    add("cpu_innermost_clinit",stack.init,1);
                    add("cpu_innermost_transform",stack.transform,1);
                    add("cpu_innermost_loader",stack.loader,1);
                    add("cpu_opcode_caller",stack.opcodeParent,1);
                    add("cpu_voxel_join_caller",stack.voxelCaller,1);
                    add("cpu_innermost_nonjdk",stack.caller,1);
                }
                case "NativeMethodSample" -> add("native_leaf",stack.top,1);
                case "ObjectAllocationSample" -> {
                    weight=e.getLong("weight");
                    add("alloc_object_B",symbol(e.getClass("objectClass").getName()),weight);
                    add("alloc_leaf_B",stack.top,weight);
                    add("alloc_innermost_clinit_B",stack.init,weight);
                    add("alloc_opcode_caller_B",stack.opcodeParent,weight);
                    add("alloc_voxel_join_caller_B",stack.voxelCaller,weight);
                    add("alloc_innermost_nonjdk_B",stack.caller,weight);
                }
                case "ClassLoad" -> {
                    String id=symbol(e.getClass("loadedClass").getName());
                    classes.computeIfAbsent(id,k->new Time()).add(ns,start);
                    packages.computeIfAbsent(owner(id),k->new Time()).add(ns,start);
                    loads.computeIfAbsent(new Load(role,thread==null ? -1 : thread.getId()), k->new Loads()).add(from,to,start);
                }
                default -> {
                    if (start && e.hasField("bytesRead")) bytes=Math.max(0,e.getLong("bytesRead"));
                    if (start && e.hasField("bytesWritten")) bytes=Math.max(0,e.getLong("bytesWritten"));
                    waits.computeIfAbsent(new Wait(type,role,stack.caller==null ? "unavailable" : stack.caller),k->new Time()).add(ns,start);
                }
            }
            for (Site site:stack.sites)
                record(markers.computeIfAbsent(site,k->new Stats()),type,start,from,ns,bytes,weight,stack.truncated);
            if (type.equals("ExecutionSample") || type.equals("ObjectAllocationSample")) {
                var tags=byThread.computeIfAbsent(role,k->new EnumMap<>(Site.class));
                for (Site site:stack.sites)
                    record(tags.computeIfAbsent(site,k->new Stats()),type,start,from,ns,bytes,weight,stack.truncated);
            }
            record(roles.computeIfAbsent(role,k->new Stats()),type,start,from,ns,bytes,weight,stack.truncated);
        }
        void record(Stats s,String type,boolean start,long from,long ns,long bytes,long weight,boolean cut) {
            s.ioBytes+=bytes;
            switch(type) {
                case "ExecutionSample" -> {
                    s.cpu++;
                    if(cut) s.cut++;
                    s.first=Math.min(s.first,from);
                    s.last=Math.max(s.last,from);
                }
                case "NativeMethodSample" -> s.nativeSamples++;
                case "ObjectAllocationSample" -> {s.objects++;s.bytes+=weight;}
                case "ClassLoad" -> {if(start)s.loads++; s.loadTime+=ns;}
                case "FileRead","FileWrite" -> s.readWrite+=ns;
                case "SocketRead","SocketWrite" -> s.socket+=ns;
                case "ThreadPark" -> s.park+=ns;
                case "ThreadSleep" -> s.sleep+=ns;
                case "JavaMonitorWait","JavaMonitorEnter" -> s.monitor+=ns;
            }
        }
    }

    static final Set<String> TYPES=Set.of("ExecutionSample","NativeMethodSample","ObjectAllocationSample",
        "ClassLoad","FileRead","FileWrite","SocketRead","SocketWrite","ThreadPark","ThreadSleep",
        "JavaMonitorEnter","JavaMonitorWait","GCPhasePause","Compilation");
    static final long MS=1_000_000;
    static final List<Phase> phases=new ArrayList<>();
    static Instant start;
    static long stop;
    static void range(String name, long a,long b) {
        if (a<0 || b<=a || a>=stop) return;
        phases.add(new Phase(b>stop?name+"_partial":name,a,Math.min(b,stop)));
    }

    static void locate(Path jfr,Path probe) throws IOException {
        Instant last=Instant.MIN;
        try(var reader=new RecordingFile(jfr)) {
            while(reader.hasMoreEvents()) {
                var e=reader.readEvent();
                if(e.getEndTime().isAfter(last)) last=e.getEndTime();
                if(e.getEventType().getName().equals("jdk.JVMInformation")) start=e.getInstant("jvmStartTime");
            }
        }
        if (start==null) throw new IOException("Missing jdk.JVMInformation");
        stop=Duration.between(start,last).toNanos()+1;
        var events=new HashMap<String,Long>();
        Pattern marks=Pattern.compile("(\\d+) (constructor|menu|open|world_present|ready|reload_request|reload_server|reload_client)\\b(?: round=(\\d+))?.*");
        if (Files.exists(probe)) for(String line:Files.readAllLines(probe)) {
            Matcher m=marks.matcher(line);
            if (!m.matches()) continue;
            long ns=Long.parseLong(m.group(1))*MS;
            if (ns>=stop) continue;
            String key=m.group(2)+(m.group(3)==null?"":"_"+m.group(3));
            if(events.putIfAbsent(key,ns)!=null) throw new IOException("Repeated probe marker "+key);
        }
        long menu=events.getOrDefault("menu",stop+1),ctor=events.getOrDefault("constructor",-1L);
        range("startup",0,menu);
        range("through_constructor",0,ctor);
        range("constructor_to_menu",ctor,menu);
        long open=events.getOrDefault("open",-1L);
        long world=events.getOrDefault("world_present",-1L),ready=events.getOrDefault("ready",stop+1);
        range("entry",open,ready);
        range("entry_to_world",open,world);
        range("world_to_ready",world,ready);
        for(int i=1; events.containsKey("reload_request_"+i); i++) {
            long req=events.get("reload_request_"+i);
            long server=events.getOrDefault("reload_server_"+i,stop+1);
            long client=events.getOrDefault("reload_client_"+i,stop+1);
            range("reload_"+i,req,client);
            range("reload_"+i+"_server",req,server);
            range("reload_"+i+"_sync",server,client);
        }
    }

    static void scan(Path file) throws IOException {
        try(var r=new RecordingFile(file)) {
            while(r.hasMoreEvents()) {
                var e=r.readEvent();
                String type=e.getEventType().getName();
                if (!type.startsWith("jdk.") || !TYPES.contains(type=type.substring(4))) continue;
                long lo=Duration.between(start,e.getStartTime()).toNanos();
                long hi=lo+e.getDuration().toNanos();
                Stack stack=null;
                for (var p:phases) if (lo<p.end && (hi>p.begin || lo>=p.begin)) {
                    if (stack==null) {
                        if (frameCache.size()>50000) frameCache.clear();
                        stack=new Stack(e.getStackTrace());
                    }
                    p.event(e,type,lo,hi,stack);
                }
            }
        }
    }

    static String ms(long ns) {
        return String.format(Locale.ROOT,"%.3f",ns/1e6);
    }
    static void row(BufferedWriter w,Object... fields) throws IOException {
        boolean first=true;
        for(Object f:fields) {
            if(!first)w.write(',');
            String cell=f.toString();
            if (cell.indexOf(',')>=0||cell.indexOf('"')>=0) cell="\""+cell.replace("\"","\"\"")+"\"";
            w.write(cell);
            first=false;
        }
        w.write('\n');
    }
    static void stats(BufferedWriter w,Phase p,String kind,Object tag,Stats s) throws IOException {
        row(w,p.name,kind,tag,s.cpu,s.cut,s.nativeSamples,s.objects,s.bytes,s.loads,ms(s.loadTime),
            ms(s.readWrite),ms(s.socket),s.ioBytes,ms(s.park),ms(s.sleep),ms(s.monitor),
            s.cpu==0?"":ms(s.first),s.cpu==0?"":ms(s.last));
    }
    static <K extends Comparable<K>> List<Map.Entry<K,Time>> top(Map<K,Time> map,int count) {
        return map.entrySet().stream().sorted(Comparator.<Map.Entry<K,Time>>comparingLong(a->-a.getValue().nanos)
            .thenComparing(Map.Entry::getKey)).limit(count).toList();
    }
    static void write(Path dir) throws IOException {
        Files.createDirectories(dir);
        try (var summary=Files.newBufferedWriter(dir.resolve("phases.csv"));
             var marks=Files.newBufferedWriter(dir.resolve("markers.csv"));
             var threads=Files.newBufferedWriter(dir.resolve("thread_slices.csv"));
             var hot=Files.newBufferedWriter(dir.resolve("hot.csv"));
             var waits=Files.newBufferedWriter(dir.resolve("waits.csv"));
             var classes=Files.newBufferedWriter(dir.resolve("classes.csv"))) {
            summary.write("phase,start_ms,end_ms,elapsed_ms,cpu_samples,native_samples,alloc_samples,alloc_B,class_loads,class_inclusive_ms,class_thread_union_ms,gc_pause_ms,compilation_ms\n");
            threads.write("phase,thread_group,marker,cpu_samples,truncated_cpu,alloc_samples,alloc_B\n");
            marks.write("phase,kind,marker,cpu_samples,truncated_cpu,native_samples,alloc_samples,alloc_B,class_loads,class_inclusive_ms,file_ms,socket_ms,io_B,park_ms,sleep_ms,monitor_ms,first_cpu_ms,last_cpu_ms\n");
            hot.write("phase,metric,symbol,value\n");
            waits.write("phase,event,thread_group,innermost_nonjdk_or_leaf,count,total_ms,max_ms\n");
            classes.write("phase,kind,group,count,inclusive_ms,max_ms,thread_union_ms\n");
            for (Phase p:phases) {
                var a=p.markers.get(Site.all);
                var byRole=new TreeMap<String,Time>();
                var union=new TreeMap<String,Long>();
                for (var item:p.loads.entrySet()) {
                    String role=item.getKey().role;
                    Time t=byRole.computeIfAbsent(role,k->new Time()), u=item.getValue().total;
                    t.count+=u.count; t.nanos+=u.nanos; t.max=Math.max(t.max,u.max);
                    union.merge(role,item.getValue().union(),Long::sum);
                }
                row(summary,p.name,ms(p.begin),ms(p.end),ms(p.end-p.begin),a.cpu,a.nativeSamples,a.objects,a.bytes,
                    a.loads,ms(a.loadTime),ms(union.values().stream().mapToLong(x->x).sum()),
                    ms(p.pauses.getOrDefault("GCPhasePause",new Time()).nanos),ms(p.pauses.getOrDefault("Compilation",new Time()).nanos));
                for(var item:p.markers.entrySet()) stats(marks,p,"inclusive",item.getKey(),item.getValue());
                for(var item:p.roles.entrySet()) stats(marks,p,"thread_group",item.getKey(),item.getValue());
                for(var group:p.byThread.entrySet()) {
                    for(var item:group.getValue().entrySet()) {
                        var data=item.getValue();
                        row(threads,p.name,group.getKey(),item.getKey(),data.cpu,data.cut,data.objects,data.bytes);
                    }
                }
                for(var metric:p.hot.entrySet()) {
                    var ranked=metric.getValue().entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue()
                            .reversed().thenComparing(Map.Entry::getKey)).limit(20).toList();
                    for (var item:ranked) row(hot,p.name,metric.getKey(),item.getKey(),item.getValue());
                }
                var groups=new TreeMap<String,Integer>();
                for(var item:p.waits.entrySet().stream().sorted(Comparator.<Map.Entry<Wait,Time>>comparingLong(x->-x.getValue().nanos)
                        .thenComparing(x->x.getKey().toString())).toList()) {
                    Wait w=item.getKey(); Time t=item.getValue();
                    if (groups.merge(w.type,1,Integer::sum)<=16)
                        row(waits,p.name,w.type,w.role,w.caller,t.count,ms(t.nanos),ms(t.max));
                }
                for(String kind:List.of("thread_group","package","class")) {
                    var map=switch (kind) {case "thread_group"->byRole;case "package"->p.packages;default->p.classes;};
                    for(var item:top(map,30)) {
                        String id=item.getKey(); Time t=item.getValue();
                        row(classes,p.name,kind,id,t.count,ms(t.nanos),ms(t.max),map==byRole?ms(union.get(id)):"");
                    }
                }
                System.out.println(p.name+" elapsed_ms="+ms(p.end-p.begin)+" cpu="+a.cpu+" class_loads="+a.loads);
            }
        }
    }
    public static void main(String[] args) throws IOException {
        if(args.length!=3) throw new IllegalArgumentException("Usage: AtmProfile.java recording.jfr probe.txt output_directory");
        Path recording=Path.of(args[0]);
        locate(recording,Path.of(args[1]));
        scan(recording);
        write(Path.of(args[2]));
    }
}
