import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import jdk.jfr.consumer.*;

/** Offline ATM10 diagnosis. Never save JVM args, file names or arbitrary JFR field contents. */
final class AtmWorkload {
    record Window(String name, Instant start, Instant end) {}
    static final class Totals {
        long cpu,bytes;
        void add(boolean exec,long cost) { if(exec)cpu+=cost;else bytes+=cost; }
    }
    static final class Phase {
        final String name;
        final Map<String,Map<String,Totals>> counts=new TreeMap<>();
        Phase(String name){this.name=name;}
        void merge(Phase part){
            part.counts.forEach((axis,rows)->rows.forEach((symbol,source)->{
                var target=counts.computeIfAbsent(axis,key->new HashMap<>()).computeIfAbsent(symbol,key->new Totals());
                target.cpu+=source.cpu;
                target.bytes+=source.bytes;
            }));
        }
        void add(String axis,String symbol,boolean exec,long cost) {
            counts.computeIfAbsent(axis,s->new HashMap<>()).computeIfAbsent(symbol,s->new Totals()).add(exec,cost);
        }
        static String clean(String x) {return x.replace(',','_').replace('\n','_').replace('\r','_');}
        // Hidden-class addresses change on every JVM launch. Collapse these
        // before aggregation so the same code is counted together across loaders.
        static String owner(String type) {
            int lambda=type.indexOf("$$Lambda");
            if(lambda>=0)return type.substring(0,lambda)+"$$Lambda";
            int at=type.indexOf("0x");
            if(at>0 && (type.charAt(at-1)=='.' || type.charAt(at-1)=='+' || type.charAt(at-1)=='/'))
                return type.substring(0,at-1);
            return type;
        }
        void dump(PrintWriter out) {
            for(var group:counts.entrySet()) {
                var all=group.getValue();
                var names=new LinkedHashSet<String>();
                for(boolean cpu:new boolean[]{true,false})
                    all.entrySet().stream().sorted(Comparator.<Map.Entry<String,Totals>>comparingLong(
                            e->cpu?e.getValue().cpu:e.getValue().bytes).reversed().thenComparing(Map.Entry::getKey))
                        .limit(120).forEach(e->names.add(e.getKey()));
                for(String symbol:names){
                    var totals=all.get(symbol);
                    out.println(name+","+group.getKey()+","+clean(symbol)+","+totals.cpu+","+totals.bytes);
                }
            }
        }
        static boolean jdk(String symbol){
            return symbol.startsWith("java.")||symbol.startsWith("jdk.")||symbol.startsWith("sun.")||
                   symbol.startsWith("com.sun.")||symbol.startsWith("javax.");
        }
        void sample(RecordedEvent e,boolean exec){
            var trace=e.getStackTrace();
            if(trace==null||trace.getFrames().isEmpty())return;
            long cost=exec?1:e.getLong("weight");
            String object=exec?"":owner(e.getClass("objectClass").getName());
            var path=new ArrayList<String>(trace.getFrames().size());
            String nearest=null,firstJei=null;
            boolean transform=false, opcode=false, json=false, standard=false, channel=false, tooltip=false;
            boolean loading=false, initializer=false, models=false, mip=false,linear=false,palette=false;
            boolean mixin=false,registry=false,rhino=false,kube=false,voxel=false,modelSet=false;
            String initializerName=null;
            for(var frame:trace.getFrames()){
                var m=frame.getMethod();if(m==null)continue;
                String type=owner(m.getType().getName());
                String fn=type+"."+m.getName();path.add(fn);
                if(nearest==null&&!jdk(fn))nearest=fn;
                if(firstJei==null&&fn.startsWith("mezz.jei."))firstJei=fn;
                transform|=fn.equals("cpw.mods.modlauncher.ClassTransformer.transform");
                opcode|=fn.equals("org.spongepowered.asm.util.Bytecode.getOpcodeName");
                json|=fn.equals("net.minecraft.server.packs.resources.Resource.fastdfu$openJson");
                standard|=fn.equals("net.minecraft.server.packs.resources.Resource.openAsReader");
                channel|=fn.equals("cpw.mods.niofs.union.UnionFileSystem.byteChannel");
                tooltip|=fn.equals("mezz.jei.library.render.ItemStackRenderer.getTooltip");
                loading|=m.getName().equals("loadClass")&&type.contains("ClassLoader");
                initializer|=m.getName().equals("<clinit>");
                if(initializerName==null && m.getName().equals("<clinit>"))initializerName=type;
                mixin|=type.startsWith("org.spongepowered.asm.mixin.transformer.");
                registry|=fn.equals("net.neoforged.neoforge.registries.GameData.postRegisterEvents");
                rhino|=type.startsWith("dev.latvian.mods.rhino.");
                kube|=type.startsWith("dev.latvian.mods.kubejs.");
                voxel|=type.startsWith("dev.fastdfu.VoxelCache");
                modelSet|=type.startsWith("dev.fastdfu.ModelLocations");
                models|=type.startsWith("org.embeddedt.modernfix.neoforge.dynresources.");
                mip|=type.equals("net.minecraft.client.renderer.texture.MipmapGenerator");
                linear|=fn.equals("net.caffeinemc.mods.sodium.client.util.color.ColorSRGB.linearToSrgb");
                palette|=type.equals("dev.fastdfu.MipColors");
            }
            if(path.isEmpty())return;
            add("all","total",exec,cost);
            if(nearest!=null)add("innermost",nearest,exec,cost);
            if(!exec)add("allocated",object,exec,cost);
            if(loading)add("all","classloader",exec,cost);
            if(initializer)add("all","static_initializer",exec,cost);
            // Disjoint buckets count a shared stack only once. The full inclusive
            // counters are kept separately, since an initializer can load classes.
            add("class_partition",transform?"transform":loading?"other_loading":
                    initializer?"other_initializer":"other",exec,cost);
            if(initializerName!=null)add("initializer_nearest",initializerName,exec,cost);
            if(mixin)add("all","mixin_transformer",exec,cost);
            if(registry)add("all","registry_events",exec,cost);
            if(kube)add("all","kubejs",exec,cost);
            if(rhino)add("all","rhino",exec,cost);
            if(voxel)add("all","voxel_cache",exec,cost);
            if(modelSet)add("all","modernfix_set",exec,cost);
            if(models)add("all","modernfix_models",exec,cost);
            if(mip)add("all","mipmaps",exec,cost);
            if(palette)add("all","cached_rgb",exec,cost);
            if(linear) {
                add("all","sodium_linear",exec,cost);
                int i=path.indexOf("net.caffeinemc.mods.sodium.client.util.color.ColorSRGB.linearToSrgb");
                add("linear_caller",String.join(" <- ",path.subList(i,Math.min(i+5,path.size()))),exec,cost);
            }
            if(json||standard||channel){
                if(json)add("all","json_reader",exec,cost);
                if(standard)add("all","default_reader",exec,cost);
                if(channel)add("all","union_channel",exec,cost);
                for(int i=0;i<path.size();i++){
                    String fn=path.get(i);
                    if(fn.equals("net.minecraft.server.packs.resources.Resource.fastdfu$openJson")||
                            fn.equals("net.minecraft.server.packs.resources.Resource.openAsReader")||
                            fn.equals("cpw.mods.niofs.union.UnionFileSystem.byteChannel")){
                        String key=fn.substring(fn.lastIndexOf('.')+1);
                        add(key+"_caller",String.join(" <- ",path.subList(i,Math.min(i+4,path.size()))),exec,cost);
                        if(!exec)add(key+"_objects",object,exec,cost);
                        if(nearest!=null)add(key+"_owner",nearest,exec,cost);
                    }
                }
            }
            if(opcode) {
                add("all","opcode",exec,cost);
                int p=path.indexOf("org.spongepowered.asm.util.Bytecode.getOpcodeName");
                add("opcode_caller",String.join(" <- ",path.subList(p+1,Math.min(p+5,path.size()))),exec,cost);
            }
            if(transform) {
                add("transform_leaf",path.getFirst(),exec,cost);
                if(nearest!=null)add("transform_owner",nearest,exec,cost);
                add("all","transform",exec,cost);
            }
            if(firstJei==null)return;
            add("all","jei",exec,cost);
            if(tooltip)add("all","jei_tooltip",exec,cost);
            add("jei_leaf",path.getFirst(),exec,cost);
            add("jei_owner",nearest,exec,cost);
            add("jei_nearest",firstJei,exec,cost);
            if(!exec)add("jei_objects",object,exec,cost);
            var unique=new HashSet<String>();
            for(String fn:path)if(unique.add(fn)){
                add("jei_stack",fn,exec,cost);
                if(tooltip)add("tooltip_stack",fn,exec,cost);
            }
            int at=path.indexOf(firstJei);
            add("jei_call",String.join(" <- ",path.subList(Math.max(0,at-1),Math.min(path.size(),at+3))),exec,cost);
        }
    }
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]),file=dir.resolve("client.jfr");
        Instant start=null;
        try(var jfr=new RecordingFile(file)){
            while(jfr.hasMoreEvents()){
                var e=jfr.readEvent();
                if(e.getEventType().getName().equals("jdk.JVMInformation")){start=e.getInstant("jvmStartTime");break;}
            }
        }
        if(start==null)throw new IOException("Missing startup information");
        var stamps=new HashMap<String,Instant>();
        for(String line:Files.readAllLines(dir.resolve("probe.txt"))){
            var x=line.split(" ",3);
            if(x.length>=2&&x[0].matches("[0-9]+"))stamps.putIfAbsent(x[1],start.plusMillis(Long.parseLong(x[0])));
        }
        var phases=new LinkedHashMap<Window,Phase>();
        phases.put(new Window("menu",start,Objects.requireNonNull(stamps.get("menu"))),new Phase("menu"));
        if(stamps.containsKey("ready"))phases.put(new Window("entry",stamps.get("open"),stamps.get("ready")),new Phase("entry"));
        var reload=new Phase("reload");
        if(stamps.containsKey("reload_client")){
            var request=stamps.get("reload_request");
            var server=stamps.get("reload_server");
            var client=stamps.get("reload_client");
            if(server==null)phases.put(new Window("reload",request,client),reload);
            else{
                if(server.isBefore(request)||client.isBefore(server))throw new IOException("Reload markers out of order");
                // Both windows cover all JVM threads. The first includes queueing,
                // the second includes any work after server completion.
                phases.put(new Window("request_to_server",request,server),new Phase("request_to_server"));
                phases.put(new Window("after_server",server,client),new Phase("after_server"));
            }
        }
        try(var jfr=new RecordingFile(file)){
            while(jfr.hasMoreEvents()){
                var e=jfr.readEvent();String t=e.getEventType().getName();
                boolean exec=t.equals("jdk.ExecutionSample");
                if(!exec&&!t.equals("jdk.ObjectAllocationSample"))continue;
                var instant=e.getStartTime();
                for(var entry:phases.entrySet()){
                    var w=entry.getKey();
                    if(!instant.isBefore(w.start())&&instant.isBefore(w.end())){entry.getValue().sample(e,exec);break;}
                }
            }
        }
        try(var out=new PrintWriter(Files.newBufferedWriter(Path.of(args[1])))){
            out.println("phase,axis,symbol,cpu,alloc_bytes");
            for(var p:phases.values()){
                p.dump(out);
                if(p.name.equals("request_to_server")||p.name.equals("after_server"))reload.merge(p);
            }
            if(!phases.containsValue(reload)&&!reload.counts.isEmpty())reload.dump(out);
            if(out.checkError())throw new IOException("Writing summary");
        }
    }
}
