import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import jdk.jfr.consumer.*;

/**
 * Startup-only JFR analysis. Compile together with AtmHotspots.java.
 * Run with <trial-dir> <output.csv>. Only fixed labels leave the recording.
 * Each registry_get sample belongs to exactly one requester and to zero or
 * more nested stack categories. Do not add categories across or within
 * stack tags. Caller means the frame just outside the innermost lookup,
 * excluding its synthetic bridge. A truncated stack can hide the caller.
 */
final class AtmDynamicWork {
    private static final String MF="org.embeddedt.modernfix.";
    private static final String BAKE=MF+"neoforge.dynresources.ModelBakeEventHelper";
    private static final String REGISTRY=BAKE+"$EmulatedModelRegistry";
    private static final String MODEL="net.minecraft.client.resources.model.";
    private static final String BUS="net.neoforged.bus.";
    private static final Set<String> STARTUP=Set.of("loader","vanilla","registration","models","atlas","finishing");
    private final SortedMap<String,long[]> rows=new TreeMap<>();

    private static String requester(String cls,String method) {
        if (cls.equals("xfacthd.framedblocks.client.modelwrapping.ModelWrappingManager")
                && method.equals("handleAll")) return "framed_blocks";
        if (cls.equals("ca.teamdman.sfm.client.registry.SFMBlockModelWrappers")
                && method.equals("onModelBakeEvent")) return "sfm";
        if (cls.equals("com.simibubi.create.foundation.model.ModelSwapper")
                && method.equals("swapModels")) return "create";
        if (cls.startsWith(BAKE+"$DynamicModelEntrySet")) return "entry_set";
        if (cls.equals(REGISTRY) && method.equals("replaceAll")) return "replace_all";
        if (cls.startsWith("com.blakebr0.mysticalagriculture.")) return "mystical_agriculture";
        if (cls.startsWith("twilightforest.")) return "twilight_forest";
        return "other";
    }
    private static String outsideLock(String cls,String method) {
        if (cls.equals(BUS+"EventListenerFactory") && method.equals("getEventListenerFactory"))
            return "listener_factory";
        if (cls.equals(BUS+"EventBus") && method.equals("getListenerList")) return "event_list";
        return "other";
    }

    private void add(String key, long weight, boolean truncated) {
        long[] values=rows.computeIfAbsent(key,k->new long[4]);
        if (weight<0) values[0]++;
        else {values[1]++; values[2]+=weight;}
        if (truncated) values[3]++;
    }

    private void consume(RecordedEvent event,String stage,boolean exec) {
        var trace=event.getStackTrace();
        if (trace==null || trace.getFrames().isEmpty()) return;
        boolean lookup=false,view=false;
        boolean delegate=false,dynamic=false,ctm=false,dependencies=false,resource=false,athena=false,log=false;
        String caller=null,bus=null;
        for (var frame:trace.getFrames()) {
            RecordedMethod m=frame.getMethod();
            if (m==null) continue;
            String cls=m.getType().getName(),method=m.getName();
            if (cls.equals(BUS+"LockHelper")) {
                if (method.equals("getReadMap")) view=true;
            } else if (view && bus==null) bus=outsideLock(cls,method);
            if (cls.equals(REGISTRY) && method.equals("get")) {
                lookup=true;
            } else if (lookup) {
                if (caller==null) caller=requester(cls,method);
            } else {
                if (cls.equals(MF+"util.DynamicOverridableMap") && method.equals("get")) delegate=true;
                if (cls.equals(MODEL+"ModelBakery") && method.equals("loadBakedModelDynamic")) dynamic=true;
                if (cls.equals("team.chisel.ctm.client.util.TextureMetadataHandler")
                        && method.equals("onBakedModelLoad")) ctm=true;
                if (cls.equals("net.minecraft.client.renderer.block.model.MultiVariant")
                        && method.equals("getDependencies")) dependencies=true;
                if (cls.startsWith("net.minecraft.server.packs.") || cls.startsWith("cpw.mods.niofs.")) resource=true;
                if (cls.contains(".athena.") || method.contains("$athena$")) athena=true;
                if (cls.startsWith("org.apache.logging.") || cls.startsWith("org.slf4j.")) log=true;
            }
        }
        if (!view && !lookup) return;
        String role=AtmHotspots.role(exec?event.getThread("sampledThread"):event.getThread());
        String prefix=stage+","+role+",";
        long weight=exec?-1:event.getLong("weight");
        boolean cut=trace.isTruncated();
        if (view) add(prefix+"bus_read_view,"+(bus==null?"unknown":bus),weight,cut);
        if (!lookup) return;
        add(prefix+"registry_get,all",weight,cut);
        add(prefix+"requester,"+(caller==null?"unknown":caller),weight,cut);
        if (delegate) add(prefix+"stack,dynamic_map",weight,cut);
        if (dynamic) add(prefix+"stack,dynamic_bake",weight,cut);
        if (ctm) add(prefix+"stack,ctm_callback",weight,cut);
        if (dependencies) add(prefix+"stack,multi_dependencies",weight,cut);
        if (dependencies && ctm) add(prefix+"stack,multi_inside_ctm",weight,cut);
        if (resource) add(prefix+"stack,pack_or_union",weight,cut);
        if (athena) add(prefix+"stack,athena",weight,cut);
        if (log) add(prefix+"stack,logging",weight,cut);
    }

    private void inspect(Path trial,Path out) throws IOException {
        Path file=trial.resolve("client.jfr");
        var windows=AtmHotspots.windows(trial,AtmHotspots.start(file)).stream()
                .filter(w->STARTUP.contains(w.name())).toList();
        if (windows.size()!=STARTUP.size()) throw new IllegalArgumentException("Incomplete startup");
        try (var recording=new RecordingFile(file)) {
            while (recording.hasMoreEvents()) {
                var e=recording.readEvent();
                String type=e.getEventType().getName();
                boolean exec=type.equals("jdk.ExecutionSample");
                if (!exec && !type.equals("jdk.ObjectAllocationSample")) continue;
                for (var w:windows) if (w.includes(e.getStartTime())) {
                    consume(e,w.name(),exec);
                    break;
                }
            }
        }
        long[] registry=new long[4],callers=new long[4];
        var csv=new ArrayList<String>();
        csv.add("phase,role,axis,bucket,cpu_samples,alloc_samples,alloc_bytes,truncated");
        for (var row:rows.entrySet()) {
            String key=row.getKey();
            long[] v=row.getValue();
            if (!key.matches("[a-z_]+(,[a-z_]+){3}")) throw new IllegalArgumentException("Invalid category");
            if (key.contains(",registry_get,")) for (int i=0;i<4;i++) registry[i]+=v[i];
            if (key.contains(",requester,")) for (int i=0;i<4;i++) callers[i]+=v[i];
            csv.add(key+","+v[0]+","+v[1]+","+v[2]+","+v[3]);
        }
        if (!Arrays.equals(registry,callers)) throw new IllegalStateException("Missing caller counts");
        Files.write(out,csv);
        System.out.println("Dynamic registry CPU samples="+registry[0]+" allocation samples="+registry[1]);
    }

    public static void main(String[] args) throws IOException {
        if (args.length!=2) throw new IllegalArgumentException("Expected a trial and an output file");
        new AtmDynamicWork().inspect(Path.of(args[0]),Path.of(args[1]));
    }
}
