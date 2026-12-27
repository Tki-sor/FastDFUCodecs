import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.regex.*;
import jdk.jfr.consumer.*;

/**
 * Offline only. java scripts/AtmHotspots.java <trials/N> <file.csv>
 * Match startup log times in the recording machine's time zone. Each sample counts once
 * per reported breakdown. Different breakdowns and lock durations overlap.
 * Never write arbitrary event values, filenames, arguments, lock IDs or thread names.
 */
final class AtmHotspots {
    static final Pattern TIME=Pattern.compile("(\\d\\d:\\d\\d:\\d\\d\\.\\d{3})\\]");
    record Window(String name,Instant start,Instant end) {
        Window {
            if(start==null||end==null||end.isBefore(start))throw new IllegalArgumentException("Invalid "+name+" window");
        }
        boolean includes(Instant point){return !point.isBefore(start)&&point.isBefore(end);}
    }
    static Instant start(Path file)throws IOException{
        try(var jfr=new RecordingFile(file)){
            while(jfr.hasMoreEvents()){
                var event=jfr.readEvent();
                if(event.getEventType().getName().equals("jdk.JVMInformation"))return event.getInstant("jvmStartTime");
            }
        }
        throw new IOException("Missing JFR start");
    }
    static List<Window> windows(Path trial,Instant start)throws IOException{
        var times=new HashMap<String,Instant>();
        for(var s:Files.readAllLines(trial.resolve("probe.txt"))){
            var fields=s.split(" ",3);
            if(fields.length>=2 && fields[0].matches("[0-9]+"))
                times.putIfAbsent(fields[1],start.plusMillis(Long.parseLong(fields[0])));
        }
        var markers=Map.of("launch","Launching target '","bootstrap","Vanilla bootstrap took ",
                           "resources","Reloading ResourceManager:","models","Dynamic model bakery loading finished,",
                           "atlas","minecraft:textures/atlas/blocks.png-atlas");
        var local=start.atZone(ZoneId.systemDefault());
        try(var log=Files.newBufferedReader(trial.resolve("latest.log"))){
            for(String line;(line=log.readLine())!=null;){
                for(var entry:markers.entrySet()){
                    if(times.containsKey(entry.getKey())||!line.contains(entry.getValue()))continue;
                    var time=TIME.matcher(line);
                    if(!time.find())throw new IOException("Missing timestamp for "+entry.getKey());
                    var at=local.with(LocalTime.parse(time.group(1)));
                    if(at.toInstant().isBefore(start))at=at.plusDays(1);
                    times.put(entry.getKey(),at.toInstant());
                }
                if(times.keySet().containsAll(markers.keySet()))break;
            }
        }
        var windows=new ArrayList<Window>();
        Instant last=start;
        String[] boundaries={"launch","bootstrap","resources","models","atlas","menu"};
        String[] stages={"loader","vanilla","registration","models","atlas","finishing"};
        for(int i=0;i<boundaries.length;i++){
            var end=times.get(boundaries[i]);
            windows.add(new Window(stages[i],last,end));
            last=end;
        }
        if(times.containsKey("ready"))windows.add(new Window("entry",times.get("open"),times.get("ready")));
        if(times.containsKey("reload_client")){
            windows.add(new Window("server",times.get("reload_request"),times.get("reload_server")));
            windows.add(new Window("client",times.get("reload_server"),times.get("reload_client")));
        }
        return windows;
    }
    static String role(RecordedThread t){
        if(t==null||t.getJavaName()==null)return "other";
        String s=t.getJavaName();
        if(s.equals("main")||s.equals("Render thread"))return "client";
        if(s.equals("Server thread"))return "server";
        if(s.equals("Datafixer Bootstrap"))return "dfu";
        if(s.startsWith("modloading-sync"))return "sync";
        if(s.startsWith("modloading"))return "modloading";
        if(s.startsWith("ForkJoinPool"))return "forkjoin";
        if(s.startsWith("Worker-ResourceReload"))return "resources";
        if(s.startsWith("Worker-"))return "worker";
        return "other";
    }
    record Key(Window window,String axis,String group,String role){}
    static final class Count {
        long cpu,allocations,weight,locks,nanos,max,loads;
        final Set<Long> monitors=new HashSet<>();
        void sample(long bytes){
            if(bytes<0)cpu++;
            else{allocations++;weight+=bytes;}
        }
        void lock(long ns,long id){
            locks++;nanos+=ns;max=Math.max(max,ns);monitors.add(id);
        }
    }
    static final Map<Key,Count> counters=new LinkedHashMap<>();
    static Count row(Window w,String axis,String group,String role){
        return counters.computeIfAbsent(new Key(w,axis,group,role),key->new Count());
    }
    static final String FS="cpw.mods.niofs.union.UnionFileSystem";
    static final String MC="net.minecraft.";
    static final String MIX="org.spongepowered.asm.mixin.transformer.";
    static final String MODERN="org.embeddedt.modernfix.neoforge.dynresources.";
    static final String MODS="net.neoforged.fml.loading.";
    static final String ES="cn.leolezury.eternalstarlight.common.registry.";
    static void event(RecordedEvent e,Window w,String event){
        boolean wait=event.equals("jdk.JavaMonitorEnter");
        boolean exec=event.equals("jdk.ExecutionSample");
        var who=role(exec?e.getThread("sampledThread"):e.getThread());
        if(event.equals("jdk.ClassLoad")){
            String name=e.getClass("loadedClass").getName();
            String group=name.contains("$$Lambda")?"lambda":name.startsWith(MC)?"minecraft":
                    name.startsWith("java.")||name.startsWith("jdk.")?"runtime":"other";
            row(w,"classes",group,who).loads++;
            if(name.startsWith(ES+"ESBlocks$$Lambda") || name.startsWith(ES+"ESItems$$Lambda"))
                row(w,"starlight_lambda",name.startsWith(ES+"ESBlocks")?"blocks":"items",who).loads++;
            return;
        }
        var trace=e.getStackTrace();
        if(trace==null||trace.getFrames().isEmpty())return;
        String monitor=null;
        boolean scan=false,zip=false,buffer=false,channel=false,stream=false,cp=false,trans=false,init=false,
                json=false,pack=false,jei=false,render=false,modern=false,grid=false,asm=false,atlas=false,tag=false,
                modelRows=false,jeiTooltip=false,ingredient=false,worldgen=false,kube=false,recipes=false;
        String stage=null,mixin=null,inner=null,modelSource=null;
        String fettle=null,component=null,request=null,recipeStep=null;
        boolean serverThread=who.equals("server");
        boolean callerOfList=false;
        boolean modelIterator=false,modelSet=false,generate=false,modelFilter=false,lower=false,assembly=false,
                keyBuilder=false,modelInit=false,classResource=false;
        for(var f:trace.getFrames()){
            var m=f.getMethod();if(m==null)continue;
            String type=m.getType().getName(),name=m.getName();
            if(type.equals(MODS+"ModDirTransformerDiscoverer")&&name.equals("scan"))scan=true;
            if(wait){
                if(type.equals(FS+"Provider")&&
                        (name.equals("newFileSystemInternal")||name.equals("removeFileSystem")))monitor=name;
                continue;
            }
            if(type.equals(FS)){
                channel|=name.equals("byteChannel");
                stream|=name.equals("buildInputStream");
            }
            if(type.equals("jdk.nio.zipfs.ZipFileSystem")&&name.equals("newByteChannel"))zip=true;
            if(type.equals("java.io.InputStream")&&(name.equals("readAllBytes")||name.equals("readNBytes")))buffer=true;
            if(type.startsWith("cpw.mods.jarhandling.") || type.startsWith("cpw.mods.cl.") ||
                    type.startsWith("cpw.mods.modlauncher.") || type.startsWith("jdk.internal.loader."))classResource=true;
            if(name.equals("loadClass")&&type.contains("ClassLoader"))cp=true;
            if(name.equals("<clinit>"))init=true;
            if(type.startsWith(MC+"server.packs.")){
                pack=true;
                json|=name.equals("fastdfu$openJson");
            }
            if(type.equals("cpw.mods.modlauncher.ClassTransformer")&&name.equals("transform"))trans=true;
            if(type.startsWith("org.objectweb.asm.ClassReader"))asm=true;
            if(mixin==null){
                if(type.equals("org.spongepowered.asm.util.Bytecode")&&name.equals("getOpcodeName"))mixin="opcode";
                if(type.equals(MIX+"MixinConfig")&&name.equals("hasMixinsFor"))mixin="has_target";
                if(type.equals(MIX+"MixinConfig")&&name.equals("packageMatch"))mixin="package";
                if(type.equals(MIX+"MixinProcessor")&&name.startsWith("fastdfu$"))mixin="prefilter";
            }
            if(type.startsWith(MODERN))modern=true;
            if(type.startsWith(MODERN+"ModelBakeEventHelper$DynamicModelEntrySet"))modelIterator=true;
            if(type.equals(MODERN+"ModelBakeEventHelper")){
                modelInit|=name.equals("<init>")||name.startsWith("lambda$new$");
                modelFilter|=name.startsWith("lambda$wrapRegistry$");
            }
            if(type.startsWith(MODERN+"ModelLocationBuilder"))generate=true;
            if(type.startsWith("dev.fastdfu.ModelLocations"))modelSet=true;
            if(type.equals(MC+"client.resources.model.ModelResourceLocation")){
                lower|=name.equals("lowercaseVariant");
                keyBuilder|=name.equals("<init>");
            }
            if(type.startsWith("it.unimi.dsi.fastutil.objects.ObjectOpenHashSet"))assembly=true;
            if(modelSource==null){
                if(type.startsWith("xfacthd.framedblocks."))modelSource="framedblocks";
                else if(type.startsWith("ca.teamdman.sfm."))modelSource="sfm";
                else if(type.startsWith("com.simibubi.create."))modelSource="create";
                else if(type.startsWith("cn.leolezury.eternalstarlight."))modelSource="starlight";
                else if(type.startsWith("com.refinedmods.refinedstorage."))modelSource="refinedstorage";
            }
            if(type.startsWith("dev.fastdfu.ModelVariants"))modelRows=true;
            if(type.startsWith(MC+"world.phys.shapes."))grid=true;
            if(type.startsWith(MC+"client.renderer.texture."))atlas=true;
            if(type.startsWith("mezz.jei.")){
                jei=true;
                if(name.equals("getTooltip"))jeiTooltip=true;
            }
            if(type.startsWith("dev.latvian.mods.kubejs."))kube=true;
            if(serverThread && recipeStep==null){
                if(type.equals("com.supermartijn642.core.registry.RegistryUtil") &&
                        (name.equals("isValidNamespace") || name.equals("isValidPath")))recipeStep="identifier";
                else if(type.equals("dev.latvian.mods.kubejs.recipe.filter.RegexIDFilter"))recipeStep="id_filter";
                else if(type.equals("dev.uncandango.kubejstweaks.kubejs.event.PreRecipeEventJS"))
                    recipeStep=name.contains("filterRegex")?"pre_regex":"pre_event";
                else if(type.startsWith("com.almostreliable.unified.unification.recipe."))
                    recipeStep="unify_recipes";
            }
            if(type.startsWith(MC+"world.level.levelgen."))worldgen=true;
            if(type.startsWith(MC+"world.item.crafting.Ingredient"))ingredient=true;
            if(type.startsWith(MC+"tags."))tag=true;
            if(type.startsWith(MC+"world.item.crafting.RecipeManager"))recipes=true;
            // Per-axis buckets are exclusive. A TypeIndex operation can also be
            // nested in build(), so retain the innermost operation on the stack.
            if(fettle==null && type.equals("com.tkisor.fettle.recipe.RecipeIndex$TypeIndex")){
                fettle=switch(name) {
                    case "mark","finish","candidates" -> name;
                    default -> "other";
                };
            }
            if(fettle==null && type.equals("com.tkisor.fettle.recipe.RecipeIndex") && name.equals("build"))fettle="build";
            // Use the closest public lookup above the index. Keep names out of
            // the report, including synthetic classes and runtime addresses.
            if(fettle!=null && request==null){
                if(callerOfList){
                    request=type.equals("dev.qther.ars_unification.ArsUnification") ? switch(name){
                        case "crushRecipesIngredientSet" -> "list_ars_crush";
                        case "cutRecipesIngredientSet" -> "list_ars_cut";
                        case "pressRecipesIngredientSet" -> "list_ars_press";
                        default -> "list_other";
                    } : "list_other";
                } else if(type.equals(MC+"world.item.crafting.RecipeManager")){
                    if(name.equals("getAllRecipesFor"))callerOfList=true;
                    else if(name.equals("getRecipeFor"))request="single";
                }
            }
            if(component==null){
                if(type.equals(MC+"core.component.PatchedDataComponentMap")&&name.equals("ensureMapOwnership"))component="ownership";
                else if(type.equals("io.wispforest.owo.ext.DerivedComponentMap")&&name.equals("<init>"))component="derived";
                else if(type.equals(MC+"world.item.ItemStack")&&name.equals("<init>"))component="new_stack";
                else if(type.equals(MC+"world.item.crafting.Ingredient$TagValue")&&name.equals("getItems"))component="tag_items";
            }
            if(type.startsWith(MC+"client.renderer."))render=true;
            if(inner==null && !type.startsWith("jdk.") && !type.startsWith("java.") && !type.startsWith("sun.")
                    && !type.startsWith("com.sun.") && !type.startsWith("javax.")){
                inner=type.equals(FS)?"union_fs":type.startsWith("org.objectweb.asm.")?"asm":
                        type.startsWith(MIX)?"mixin":type.startsWith("dev.fastdfu.")?"fastdfu":
                        type.startsWith(MC+"world.phys.shapes.")?"shapes":type.startsWith("mezz.jei.")?"jei":
                        type.startsWith("malte0811.ferritecore.")?"ferrite":type.startsWith("org.embeddedt.modernfix.")?"modernfix":
                        type.startsWith("xfacthd.framedblocks.")?"framedblocks":type.startsWith(MC)?"minecraft":"other";
            }
        }
        if(wait){
            if(monitor==null)return;
            long id=e.getLong("address");
            long duration=Duration.between(e.getStartTime().isBefore(w.start)?w.start:e.getStartTime(),
                    e.getEndTime().isAfter(w.end)?w.end:e.getEndTime()).toNanos();
            if(duration<=0)return;
            row(w,"union_wait",monitor,who).lock(duration,id);
            row(w,"union_origin",scan?"mod_scan":"other",who).lock(duration,id);
            row(w,"union_owner",role(e.getThread("previousOwner")),who).lock(duration,id);
            row(w,"union_total","any",who).lock(duration,id);
            return;
        }
        long size=exec?-1:e.getLong("weight");
        row(w,"samples","any",who).sample(size);
        stage=trans?"transform":cp?"other_loading":init?"other_initialization":modern?"modernfix_models":
                grid?"voxel":atlas?"textures":worldgen?"worldgen":jei?"jei":kube?"kubejs":recipes?"recipes":
                ingredient?"ingredient":tag?"tags":json?"json":pack?"pack":render?"renderer":"other";
        row(w,"partition",stage,who).sample(size);
        // Subdivide only the integrated server thread. A sample is counted
        // once here irrespective of the number of recipe callbacks in it.
        if(serverThread){
            String work=fettle!=null?"index":recipeStep!=null?recipeStep:kube?"kube_other":
                    recipes?"recipe_manager":ingredient?"ingredient":worldgen?"worldgen":pack?"resources":"other";
            row(w,"server_work",work,who).sample(size);
        }
        if(fettle!=null){
            row(w,"recipe_index",fettle,who).sample(size);
            row(w,"recipe_request",request!=null ? request : callerOfList ? "list_unknown" : "unknown",who).sample(size);
        }
        if(component!=null)row(w,"item_components",component,who).sample(size);
        if(fettle!=null && component!=null)
            row(w,"recipe_index_components",component,who).sample(size);
        if(channel){
            String access=json?"json":pack?"pack":scan?"mod_scan":trans?"transform":
                    cp?"load_class":classResource?"module_or_jar":stream?"build_stream":"other";
            row(w,"union_access",access,who).sample(size);
            if(zip&&buffer){
                row(w,"union_read_all",access,who).sample(size);
                // Keep load and transform flags even if a pack, JSON or
                // service scan also appears higher in this stack.
                row(w,"union_loader_intersection",trans?(cp?"both":"transform"):cp?"load_class":"neither",who)
                        .sample(size);
            }
            row(w,"union_buffer",zip&&buffer?"zip_read_all":zip?"zip_other":"other",who).sample(size);
            if(!exec)row(w,"union_type",e.getClass("objectClass").getName().equals("[B")?"byte_array":"other",who).sample(size);
        }
        if(trans)row(w,"transform",mixin!=null?mixin:asm?"asm_read":"other",who).sample(size);
        if(modern || modelRows || modelSet){
            row(w,"models",modelRows?"variants":(inner==null?"runtime":inner),who).sample(size);
            row(w,"model_work",modelRows?"variants":lower?"lowercase":keyBuilder?"construct_key":
                    modelSet&&assembly?"insert":modelIterator?"entry":modelFilter?"visibility_filter":
                    generate?"generate":modelSet?"keys":modelInit?"other_init":"other",who).sample(size);
            row(w,"model_stack",modelSource!=null?modelSource:modelInit?"helper_init":"other",who).sample(size);
        }
        if(jei)row(w,"jei",jeiTooltip?"tooltip":ingredient?"ingredient":"other",who).sample(size);
    }
    static void write(Path file)throws IOException{
        try(var out=new PrintWriter(Files.newBufferedWriter(file))){
            out.println("window,window_ms,axis,group,thread,cpu_samples,allocation_samples,allocation_weight,loads,waits,monitor_count,wait_ms,max_wait_ms");
            var entries=new ArrayList<>(counters.entrySet());
            entries.sort(Map.Entry.comparingByKey(Comparator.comparing((Key key)->key.window.start)
                    .thenComparing(Key::axis).thenComparing(Key::group).thenComparing(Key::role)));
            for(var entry:entries){
                var k=entry.getKey();var c=entry.getValue();
                out.printf(Locale.ROOT,"%s,%d,%s,%s,%s,%d,%d,%d,%d,%d,%d,%.6f,%.6f%n",k.window.name,
                        Duration.between(k.window.start,k.window.end).toMillis(),k.axis,k.group,k.role,c.cpu,
                        c.allocations,c.weight,c.loads,c.locks,c.monitors.size(),c.nanos/1e6,c.max/1e6);
            }
            if(out.checkError())throw new IOException("Output error");
        }
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=2)throw new IllegalArgumentException("Trials directory and output CSV required");
        var trial=Path.of(args[0]);var file=trial.resolve("client.jfr");
        var windows=windows(trial,start(file));
        try(var jfr=new RecordingFile(file)){
            while(jfr.hasMoreEvents()){
                var e=jfr.readEvent();
                String type=e.getEventType().getName();
                if(!type.equals("jdk.ClassLoad")&&!type.equals("jdk.ObjectAllocationSample")
                        &&!type.equals("jdk.ExecutionSample")&&!type.equals("jdk.JavaMonitorEnter"))continue;
                for(var w:windows){
                    if(type.equals("jdk.JavaMonitorEnter")){
                        if(e.getEndTime().isAfter(w.start)&&e.getStartTime().isBefore(w.end))event(e,w,type);
                    }else if(w.includes(e.getStartTime())){event(e,w,type);break;}
                }
            }
        }
        for(var w:windows){
            long count=counters.entrySet().stream().filter(x->x.getKey().window.equals(w)
                    &&x.getKey().axis.equals("samples")).mapToLong(x->x.getValue().cpu).sum();
            System.out.printf(Locale.ROOT,"%s ms=%d cpu_samples=%d%n",w.name,Duration.between(w.start,w.end).toMillis(),count);
        }
        write(Path.of(args[1]));
    }
}
