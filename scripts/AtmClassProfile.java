import java.nio.file.*;
import java.time.*;
import java.util.*;
import jdk.jfr.consumer.*;

/** JFR startup excluding post-menu diagnostics. Counts class loads, never treats nested durations as wall time. */
class AtmClassProfile {
    static final String[] SYMBOLS={
        "cpw.mods.modlauncher.ClassTransformer.transform",
        "org.objectweb.asm.ClassReader.readCode",
        "org.spongepowered.asm.mixin.transformer.MixinConfig.hasMixinsFor",
        "org.spongepowered.asm.mixin.transformer.MixinConfig.packageMatch",
        "org.spongepowered.asm.util.Bytecode.getOpcodeName",
        "java.lang.invoke.LambdaMetafactory.metafactory",
        "java.lang.invoke.InnerClassLambdaMetafactory.generateInnerClass",
        "dev.fastdfu.transform.FactoryPatch.apply",
        "dev.fastdfu.transform.ModelPatch.apply",
        "dev.fastdfu.ModelVariants$Rows.get",
        "org.embeddedt.modernfix.neoforge.dynresources.ModelLocationBuilder.generateForBlock",
        "org.embeddedt.modernfix.neoforge.dynresources.ModelBakeEventHelper.<init>",
        "net.neoforged.neoforge.client.ClientHooks.onModifyBakingResult"
    };

    record Counts(long n,long nanos) {
        Counts add(Counts c){return new Counts(n+c.n,nanos+c.nanos);}
    }
    static final Counts ZERO=new Counts(0,0);
    static void scan(Path dir,String version,Properties classes,java.io.PrintWriter out) throws Exception {
        long end=Files.readAllLines(dir.resolve("probe.txt")).stream()
                .filter(x->x.matches("[0-9]+ menu")).mapToLong(s->Long.parseLong(s.split(" ")[0])).findFirst().orElseThrow();
        Path recording=dir.resolve("client.jfr");
        Instant start=null;
        try(var f=new RecordingFile(recording)) {
            while(f.hasMoreEvents()){
                var e=f.readEvent();
                if(e.getEventType().getName().equals("jdk.JVMInformation")){
                    start=e.getInstant("jvmStartTime");break;
                }
            }
        }
        if(start==null)throw new IllegalArgumentException("Missing start");
        var stop=start.plusMillis(end);
        var classEvents=new TreeMap<String,Counts>();
        var cpu=new TreeMap<String,Long>();
        var alloc=new TreeMap<String,Long>();
        for(var label:SYMBOLS){cpu.put(label,0L);alloc.put(label,0L);}
        for(var label:classes.stringPropertyNames())classEvents.put("owner."+label,ZERO);
        long samples=0,weight=0;
        try(var f=new RecordingFile(recording)){
            while(f.hasMoreEvents()) {
                var e=f.readEvent();
                if(e.getStartTime().isBefore(start)||!e.getStartTime().isBefore(stop))continue;
                String t=e.getEventType().getName();
                if(t.equals("jdk.ClassLoad")) {
                    var cls=e.getClass("loadedClass");
                    String name=cls.getName();
                    int pos=name.indexOf("$$Lambda");
                    var c=new Counts(1,e.getDuration().toNanos());
                    classEvents.merge("all",c,Counts::add);
                    if(pos>0) {
                        classEvents.merge("lambda",c,Counts::add);
                        String owner=name.substring(0,pos);
                        if(classes.containsKey(owner)){
                            classEvents.merge("pinned_lambda",c,Counts::add);
                            classEvents.merge("owner."+owner,c,Counts::add);
                        }
                    }
                    continue;
                }
                boolean exec=t.equals("jdk.ExecutionSample");
                if(!exec&&!t.equals("jdk.ObjectAllocationSample"))continue;
                var stack=e.getStackTrace();
                if(stack==null)continue;
                long amount=exec?1:e.getLong("weight");
                if(exec)samples++;else weight+=amount;
                var map=exec?cpu:alloc;
                Set<String> found=new HashSet<>();
                for(var f0:stack.getFrames()){
                    var m=f0.getMethod();if(m==null)continue;
                    String key=m.getType().getName()+"."+m.getName();
                    if(map.containsKey(key)&&found.add(key))map.merge(key,amount,Long::sum);
                }
            }
        }
        if(classEvents.getOrDefault("pinned_lambda",ZERO).n==0||samples<1)
            throw new IllegalStateException("Missing class load or execution data");
        for(var e:classEvents.entrySet())out.println(version+",class_load,"+e.getKey()+","+e.getValue().n+","+e.getValue().nanos);
        out.println(version+",cpu,TOTAL,"+samples+",");
        out.println(version+",alloc_B,TOTAL,"+weight+",");
        for(String key:SYMBOLS){
            out.println(version+",cpu,"+key+","+cpu.get(key)+",");
            out.println(version+",alloc_B,"+key+","+alloc.get(key)+",");
        }
        System.out.println(version+" menu_ms="+end+" cpu="+samples+" loads="+classEvents.get("all").n+
                " lambdas="+classEvents.get("lambda").n+" pinned="+classEvents.get("pinned_lambda").n);
    }
    public static void main(String[] args)throws Exception{
        var pins=new Properties();
        try(var reader=Files.newBufferedReader(Path.of(args[1]))) {pins.load(reader);}
        try(var out=new java.io.PrintWriter(Files.newBufferedWriter(Path.of(args[2])))) {
            out.println("version,event,category,value,inclusive_ns");
            if(args[0].equals("--survey")){
                if(args.length<5 || args.length%2==0)throw new IllegalArgumentException("Pass a label and trial path per recording");
                for(int i=3;i<args.length;i+=2){
                    if(!args[i].matches("[a-zA-Z0-9._-]+"))throw new IllegalArgumentException("Invalid label");
                    scan(Path.of(args[i+1]),args[i],pins,out);
                }
            }else for(int v:new int[]{5,6})scan(Path.of(args[0],"diag"+v),"0.1."+v,pins,out);
            if(out.checkError())throw new java.io.IOException("Writing class counts");
        }
    }
}
