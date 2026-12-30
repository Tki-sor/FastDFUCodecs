package dev.fastdfu.prefix;

import java.lang.reflect.*;
import java.lang.module.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import java.util.concurrent.atomic.AtomicLongArray;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;
import static dev.fastdfu.prefix.PrefixFilter.*;

/**
 * Runs entirely in a tool JVM. First verify each complete processor without
 * initializing it. Then exercise its real scan loops in memory without running
 * MixinService. The shortened methods are fixtures, not a game integration test.
 */
public final class CheckPrefix {
    private static void require(boolean ok){ if (!ok) throw new AssertionError(); }
    private static String dotted(String s){ return s.replace('/','.'); }
    private static byte[] read(JarFile j,String type) throws Exception {
        try (var in=j.getInputStream(j.getJarEntry(type+".class"))) { return in.readAllBytes(); }
    }
    private static ClassNode node(byte[] bytes) {
        var n=new ClassNode();
        new ClassReader(bytes).accept(n, ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        return n;
    }
    private static byte[] write(ClassNode n) {
        var w=new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        n.accept(w);
        return w.toByteArray();
    }
    static final class Isolated extends URLClassLoader {
        private final byte[] p,c;
        Isolated(URL url,byte[] p,byte[] c){super(new URL[]{url},CheckPrefix.class.getClassLoader());this.p=p;this.c=c;}
        @Override public Class<?> findClass(String name) throws ClassNotFoundException {
            if (name.equals(dotted(P))) return defineClass(name,p,0,p.length);
            if (name.equals(dotted(C))) return defineClass(name,c,0,c.length);
            return super.findClass(name);
        }
    }
    private static void verify(URL url,byte[] p,byte[] c) throws Exception {
        try (var loader=new Isolated(url,p,c)) {
            Class<?> processor=Class.forName(dotted(P),false,loader);
            Class<?> config=Class.forName(dotted(C),false,loader);
            require(processor.getClassLoader()==loader && config.getClassLoader()==loader);
            require(processor.getDeclaredMethods().length>5 && config.getDeclaredMethods().length>5);
        }
    }
    // The original module requires a full launcher graph. Exercise its own
    // ModuleReader behind a minimal named descriptor, never defining game classes.
    private static void named(Path path,byte[] p,byte[] pp,byte[] c,byte[] cc) throws Exception {
        var real=ModuleFinder.of(path).find("org.spongepowered.mixin").orElseThrow();
        var descriptor=ModuleDescriptor.newModule(real.descriptor().name())
                .packages(Set.of("org.spongepowered.asm.mixin.transformer")).build();
        var ref=new ModuleReference(descriptor,path.toUri()){
            @Override public ModuleReader open()throws java.io.IOException{return real.open();}
        };
        var finder=new ModuleFinder(){
            @Override public Optional<ModuleReference> find(String name){
                return name.equals(descriptor.name())?Optional.of(ref):Optional.empty();
            }
            @Override public Set<ModuleReference> findAll(){return Set.of(ref);}
        };
        var boot=ModuleLayer.boot();
        var cf=boot.configuration().resolve(finder,ModuleFinder.of(),Set.of(descriptor.name()));
        var layer=boot.defineModulesWithOneLoader(cf,CheckPrefix.class.getClassLoader());
        var m=layer.findModule(descriptor.name()).orElseThrow();
        var transformer=new EarlyAgent(false);
        require(Arrays.equals(pp,transformer.transform(m,m.getClassLoader(),P,null,null,p)));
        require(transformer.transform(m,m.getClassLoader(),C,null,null,p)==null);
        require(transformer.transform(m,m.getClassLoader(),C,null,null,priorTransform(c))==null);
        require(Arrays.equals(cc,transformer.transform(m,m.getClassLoader(),C,null,null,c)));
        require(transformer.transform(m,m.getClassLoader(),C,Object.class,null,c)==null);
        require(transformer.transform(m,CheckPrefix.class.getClassLoader(),C,null,null,c)==null);
        require(transformer.transform(m,m.getClassLoader(),P,Object.class,null,p)==null);
        require(transformer.transform(m,CheckPrefix.class.getClassLoader(),P,null,null,p)==null);
    }
    private static List<String> originalCalls(MethodNode m,boolean changed) {
        var calls=new ArrayList<String>();
        for(var op:m.instructions)if(op instanceof MethodInsnNode call){
            if(changed&&(call.owner.equals(P)||call.owner.equals(C))&&call.name.startsWith("fastdfu$")) {
                if(call.name.equals("fastdfu$filter") || call.name.equals("fastdfu$audit") || call.name.equals("fastdfu$negative"))
                    require(calls.removeLast().equals("java/util/List.size()I"));
                continue;
            }
            calls.add(call.owner+"."+call.name+call.desc);
        }
        return calls;
    }
    private static void preserveCalls(byte[] before,byte[] after) {
        var a=node(before);var b=node(after);
        int extra=a.name.equals(C)?2:b.methods.stream().anyMatch(m->m.name.equals("fastdfu$hit"))?8:7;
        require(a.methods.size()+extra==b.methods.size());
        for(var m:b.methods)if(m.name.startsWith("fastdfu$")){
            for(var op:m.instructions)if(op instanceof InvokeDynamicInsnNode indy){
                require(indy.bsmArgs[1] instanceof Handle h && h.getOwner().equals(P) &&
                        h.getName().equals("fastdfu$totals"));
            }
        }
        for(var m:a.methods){
            var n=b.methods.stream().filter(x->m.name.equals(x.name)&&m.desc.equals(x.desc)).findFirst().orElseThrow();
            require(m.access==n.access && m.tryCatchBlocks.size()==n.tryCatchBlocks.size());
            require(originalCalls(m,false).equals(originalCalls(n,true)));
        }
    }
    private static MethodNode method(ClassNode n,String name) {
        return n.methods.stream().filter(m->m.name.equals(name)).findFirst().orElseThrow();
    }
    private static void slice(MethodNode m,AbstractInsnNode from,AbstractInsnNode through,String descriptor,int exit) {
        var ins=m.instructions;
        while(ins.getFirst()!=from) ins.remove(ins.getFirst());
        while(ins.getLast()!=through) ins.remove(ins.getLast());
        ins.add(new InsnNode(exit));
        m.tryCatchBlocks.clear();
        m.desc=descriptor;
        m.signature=null;
        m.access=ACC_PUBLIC|(m.access&ACC_SYNCHRONIZED);
    }
    private static AbstractInsnNode field(MethodNode m,String field) {
        for(var x:m.instructions) if(x instanceof FieldInsnNode f && f.name.equals(field))return x;
        throw new AssertionError(field);
    }
    // The real config methods run unchanged. Add an offline constructor that
    // initializes only the fields they need, avoiding the global Mixin service.
    private static byte[] fixtureConfig(byte[] input) {
        var init=new MethodNode(ACC_PUBLIC,"<init>","(Ljava/lang/String;)V",null,null);
        init.visitVarInsn(ALOAD,0);
        init.visitMethodInsn(INVOKESPECIAL,"java/lang/Object","<init>","()V",false);
        init.visitVarInsn(ALOAD,0); init.visitVarInsn(ALOAD,1);
        init.visitFieldInsn(PUTFIELD,C,"mixinPackage","Ljava/lang/String;");
        init.visitVarInsn(ALOAD,0); init.visitTypeInsn(NEW,"java/util/HashMap"); init.visitInsn(DUP);
        init.visitMethodInsn(INVOKESPECIAL,"java/util/HashMap","<init>","()V",false);
        init.visitFieldInsn(PUTFIELD,C,"mixinMapping","Ljava/util/Map;");
        init.visitInsn(RETURN);
        // Original frames of unrelated methods need not be recomputed.
        var direct=new ClassReader(input);
        var writer=new ClassWriter(direct,ClassWriter.COMPUTE_MAXS);
        direct.accept(writer,0);
        init.accept(writer);
        // A second fixture-only constructor can accept a map whose put fails.
        var withMap=new MethodNode(ACC_PUBLIC,"<init>","(Ljava/lang/String;Ljava/util/Map;)V",null,null);
        withMap.visitVarInsn(ALOAD,0);
        withMap.visitMethodInsn(INVOKESPECIAL,"java/lang/Object","<init>","()V",false);
        withMap.visitVarInsn(ALOAD,0); withMap.visitVarInsn(ALOAD,1);
        withMap.visitFieldInsn(PUTFIELD,C,"mixinPackage","Ljava/lang/String;");
        withMap.visitVarInsn(ALOAD,0); withMap.visitVarInsn(ALOAD,2);
        withMap.visitFieldInsn(PUTFIELD,C,"mixinMapping","Ljava/util/Map;");
        withMap.visitInsn(RETURN);
        withMap.accept(writer);
        return writer.toByteArray();
    }
    // Retain the real target collection loop separately from the package loop.
    // Null and a non-null empty TreeSet have different downstream semantics.
    private static MethodNode fixtureCollector(byte[] input) {
        var a=method(node(input),"applyMixins");
        var hit=a.instructions.getFirst();
        while (!(hit instanceof MethodInsnNode call && call.name.equals("hasMixinsFor"))) hit=hit.getNext();
        var start=hit;
        while (!(start instanceof VarInsnNode v && v.getOpcode()==ASTORE && v.var==9)) start=start.getPrevious();
        require(start.getPrevious().getOpcode()==ACONST_NULL);
        var end=hit;
        while (end.getOpcode()!=IFNULL) end=end.getNext();
        require(end.getPrevious() instanceof VarInsnNode read && read.getOpcode()==ALOAD && read.var==9);
        slice(a,start.getPrevious(),end.getPrevious(),"(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",ARETURN);
        a.name="collect";
        return a;
    }
    private static byte[] fixtureProcessor(byte[] input,boolean changed) {
        var p=node(input);
        var a=method(p,"applyMixins");
        boolean filtered=p.methods.stream().anyMatch(m->m.name.equals("fastdfu$filter"));
        var start=field(a,filtered?F:"configs").getPrevious();
        var end=start;
        while (!(end instanceof MethodInsnNode call && call.name.equals("packageMatch"))) end=end.getNext();
        while (!(end instanceof JumpInsnNode jump && jump.getOpcode()==IFNULL && jump.getNext().getOpcode()==ALOAD
                && ((VarInsnNode)jump.getNext()).var==3)) end=end.getNext();
        slice(a,start.getPrevious().getPrevious(),end.getPrevious(),"(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",ARETURN);
        var q=method(p,"couldTransformClass");
        var first=field(q,filtered?F:"configs").getPrevious();
        var last=first;
        while (!(last.getOpcode()==IRETURN && last.getNext() instanceof LabelNode &&
                last.getPrevious() instanceof VarInsnNode v && v.var==3)) last=last.getNext();
        slice(q,first,last.getPrevious(),"(Ljava/lang/Object;Ljava/lang/String;)Z",IRETURN);
        // The fixture has no ReEntranceLock. Remove only its three pop sequences.
        int pops=0;
        for(var op:q.instructions.toArray())if(op instanceof FieldInsnNode f && f.name.equals("lock")){
            require(op.getNext() instanceof MethodInsnNode pop && pop.name.equals("pop")
                    && op.getNext().getNext().getOpcode()==POP);
            q.instructions.remove(op.getPrevious());
            q.instructions.remove(op.getNext().getNext()); q.instructions.remove(op.getNext());
            q.instructions.remove(op); pops++;
        }
        require(pops==3);
        var prep=method(p,"prepareConfigs");
        var firstPrep=field(prep,changed?F:"configs").getPrevious();
        if(changed) firstPrep=firstPrep.getPrevious();
        var tail=prep.instructions.getLast();
        while(tail.getOpcode()!=IRETURN)tail=tail.getPrevious();
        slice(prep,firstPrep,tail.getPrevious().getPrevious(),"()V",RETURN);
        var reload=method(p,"reload");
        if(changed) slice(reload,reload.instructions.getFirst(),field(reload,TargetPatch.HANDLE),"()V",RETURN);
        p.methods.removeIf(m->m!=a&&m!=q&&m!=prep&&(!changed||m!=reload)&&!m.name.startsWith("fastdfu$"));
        p.methods.add(fixtureCollector(input));
        var init=new MethodNode(ACC_PUBLIC,"<init>","(Ljava/util/List;Ljava/util/List;)V",null,null);
        init.visitVarInsn(ALOAD,0);
        init.visitMethodInsn(INVOKESPECIAL,"java/lang/Object","<init>","()V",false);
        for(int i=1;i<=2;i++){
            init.visitVarInsn(ALOAD,0); init.visitVarInsn(ALOAD,i);
            init.visitFieldInsn(PUTFIELD,P,i==1?"configs":"pendingConfigs","Ljava/util/List;");
        }
        init.visitInsn(RETURN); p.methods.add(init);
        return write(p);
    }
    static final class Observed extends ArrayList<Object> {
        Runnable duringPublish;
        @Override public boolean addAll(Collection<?> values){
            if(duringPublish!=null)duringPublish.run();
            return super.addAll(values);
        }
        @Override public void sort(Comparator<? super Object> order){
            if(duringPublish!=null)duringPublish.run();
            super.sort(order);
        }
    }
    static final class Test implements AutoCloseable {
        final Isolated loader;
        final Observed configs=new Observed();
        final List<Object> pending=new ArrayList<>();
        final Class<?> type,config;
        final Object processor;
        final Constructor<?> make;
        final Method apply,could,collect,prepare,getMixins,targets,filter,reload;
        final Field bits;
        static Method accessible(Class<?> c,String name,Class<?>... args) throws Exception {
            var m=c.getDeclaredMethod(name,args);m.setAccessible(true);return m;
        }
        Test(URL url,byte[] p,byte[] c,boolean changed) throws Exception {
            this(url,p,c,changed,false);
        }
        Test(URL url,byte[] p,byte[] c,boolean changed,boolean configFirst) throws Exception {
            loader=new Isolated(url,fixtureProcessor(p,changed),fixtureConfig(c));
            if(configFirst) Class.forName(dotted(C),true,loader);
            type=Class.forName(dotted(P),true,loader);
            config=Class.forName(dotted(C),true,loader);
            var construct=type.getConstructor(List.class,List.class);construct.setAccessible(true);
            processor=construct.newInstance(configs,pending);
            make=config.getConstructor(String.class);make.setAccessible(true);
            apply=accessible(type,"applyMixins",Object.class,String.class);
            could=accessible(type,"couldTransformClass",Object.class,String.class);
            collect=accessible(type,"collect",Object.class,String.class);
            prepare=accessible(type,"prepareConfigs");
            getMixins=accessible(config,"getMixinsFor",String.class);
            targets=accessible(config,"getTargetsSet");
            reload=changed?accessible(type,"reload"):null;
            bits=changed?type.getDeclaredField(F):null;
            if(changed){bits.setAccessible(true);require(Modifier.isVolatile(bits.getModifiers()));}
            filter=changed?accessible(type,"fastdfu$maybe",long[].class,int.class,String.class):null;
            configs.duringPublish=()->{
                try {
                    if(changed)require(bits.get(processor)==null && maybe("in.flight.Reentry"));
                    if (!configs.isEmpty()) {
                        getMixins.invoke(configs.getFirst(),"in.flight.Reentry");
                        require(collect("in.flight.Reentry")!=null);
                    }
                    if(changed)reentries++;
                }
                catch(Exception e){throw new AssertionError(e);}
            };
        }
        Object collect(String name)throws Exception{return collect.invoke(processor,null,name);}
        long[] stats()throws Exception{return (long[])bits.get(processor);}
        Field tableField()throws Exception{
            var field=config.getDeclaredField("fastdfu$targets_de67d6dc_v2");
            field.setAccessible(true);
            require(Modifier.isVolatile(field.getModifiers()) && Modifier.isStatic(field.getModifiers()));
            return field;
        }
        AtomicLongArray table()throws Exception{return (AtomicLongArray)tableField().get(null);}
        void add(String pkg)throws Exception{pending.add(make.newInstance(pkg));}
        void publish()throws Exception{prepare.invoke(processor);require(pending.isEmpty());}
        int winner(String name)throws Exception{
            Object found=apply.invoke(processor,null,name);
            if(found==null)return -1;
            for(int i=0;i<configs.size();i++)if(configs.get(i)==found)return i;
            throw new AssertionError();
        }
        boolean maybe(String name)throws Exception{return (boolean)filter.invoke(null,bits.get(processor),configs.size(),name);}
        boolean transforms(String name)throws Exception{return (boolean)could.invoke(processor,null,name);}
        @Override public void close() throws java.io.IOException{loader.close();}
    }
    static int checked,rejected,reentries;
    static void check(Test a,Test b,String name)throws Exception{
        int i=a.winner(name);
        require(i==b.winner(name) && a.transforms(name)==b.transforms(name));
        if(!b.maybe(name)){require(i==-1);rejected++;}
        checked++;
    }
    private static boolean set(AtomicLongArray table,String key) {
        int h=key.hashCode();
        return (table.get((h>>>6)&1023)&(1L<<(h&63)))!=0;
    }
    // Simulate another transformer's extra package alias. Only the in-memory
    // class being defined changes. The original module resource stays untouched.
    private static byte[] priorTransform(byte[] config) {
        var node=new ClassNode();
        new ClassReader(config).accept(node,0);
        var match=node.methods.stream().filter(m->m.name.equals("packageMatch")
                && m.desc.equals("(Ljava/lang/String;)Z")).findFirst().orElseThrow();
        int n=0;
        for(var op:match.instructions.toArray()){
            if(!(op instanceof VarInsnNode local && local.var==1 && local.getOpcode()==ALOAD)) continue;
            var lower=new InsnList();
            lower.add(new FieldInsnNode(GETSTATIC,"java/util/Locale","ROOT","Ljava/util/Locale;"));
            lower.add(new MethodInsnNode(INVOKEVIRTUAL,"java/lang/String","toLowerCase",
                    "(Ljava/util/Locale;)Ljava/lang/String;",false));
            match.instructions.insert(op,lower);
            n++;
        }
        if(n!=1) throw new AssertionError("Unexpected Mixin version");
        // A synthetic extra positive exercises the second scan independently.
        var has=method(node,"hasMixinsFor");
        var last=has.instructions.getLast();
        while (last.getOpcode()<0) last=last.getPrevious();
        require(last.getOpcode()==IRETURN);
        var extra=new InsnList();
        extra.add(new LdcInsnNode("modified.Target"));
        extra.add(new VarInsnNode(ALOAD,1));
        extra.add(new MethodInsnNode(INVOKEVIRTUAL,"java/lang/String","equals","(Ljava/lang/Object;)Z",false));
        extra.add(new InsnNode(IOR));
        has.instructions.insertBefore(last,extra);
        var out=new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(out);
        return out.toByteArray();
    }

    private static void liveDefinition(URL url,byte[] p,byte[] resource,byte[] filter,byte[] audit)throws Exception {
        var actual=priorTransform(resource);
        require(TargetPatch.config(actual)==null && apply(p,actual)==null);
        for (byte[] processor:new byte[][]{filter,audit}) {
            verify(url,processor,actual);
            for(boolean first:new boolean[]{false,true}){
                try(var baseline=new Test(url,p,actual,false,first);
                    var candidate=new Test(url,processor,actual,true,first)){
                    for(var t:new Test[]{baseline,candidate}){
                        t.add("demo.");t.publish();
                        require(t.winner("DEMO.Plugin")==0 && t.transforms("DEMO.Plugin"));
                        require(t.transforms("modified.Target") && t.collect("modified.Target").equals(Set.of()));
                        require(!t.transforms("unrelated.Key"));
                    }
                    require(candidate.stats()==null && candidate.maybe("DEMO.Plugin"));
                }
            }
        }
    }
    private static byte[] earlyWrite(byte[] cc) {
        // Force an early marker inside the fixture's C.<clinit>, before table creation.
        var config=new ClassNode();
        new ClassReader(cc).accept(config,0);
        var before=new InsnList();
        before.add(new LdcInsnNode("before.Publication"));
        before.add(new MethodInsnNode(INVOKESTATIC,C,"fastdfu$remember","(Ljava/lang/String;)V",false));
        method(config,"<clinit>").instructions.insert(before);
        var out=new ClassWriter(ClassWriter.COMPUTE_MAXS);
        config.accept(out);
        return out.toByteArray();
    }
    private static void sameWord(Test t) throws Exception {
        // Distinct maps. This checks the shared word, never races an unsafe HashMap.
        var gate=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var tasks=new ArrayList<java.util.concurrent.Future<?>>();
            for(int i=0;i<2;i++) {
                int slot=i;
                tasks.add(pool.submit(()->{
                    gate.await();
                    for(int v=64+slot;v<128;v+=2)
                        t.getMixins.invoke(t.configs.get(slot),String.valueOf((char)v));
                    return null;
                }));
            }
            gate.countDown();
            for(var task:tasks) task.get(5,java.util.concurrent.TimeUnit.SECONDS);
            require(t.table().get(1)==-1L);
        } finally { pool.shutdownNow(); }
    }
    @SuppressWarnings("unchecked")
    private static void liveChecks(URL url,byte[] p,byte[] c,byte[] pp,byte[] cc,byte[] audit) throws Exception {
        for (boolean configFirst:new boolean[]{false,true}) {
            for (int mode=0;mode<4;mode++) {
                boolean writer=(mode&1)!=0, reader=(mode&2)!=0;
                try(var a=new Test(url,p,c,false,configFirst);
                    var b=new Test(url,reader?pp:p,writer?cc:c,reader,configFirst)) {
                    for (var t:new Test[]{a,b}) {
                        t.add("one.mixin."); t.add("two.mixin.");
                        t.getMixins.invoke(t.pending.getFirst(),"early.Key"); t.publish();
                        require(t.transforms("early.Key") && t.collect("early.Key").equals(Set.of()));
                        require(!t.transforms("missing.Key") && t.collect("missing.Key")==null);
                        require(t.collect(null)==null);
                        t.getMixins.invoke(t.configs.getFirst(),new Object[]{null});
                        require(t.collect(null).equals(Set.of()));
                        t.getMixins.invoke(t.configs.getFirst(),"Aa");
                        require(t.transforms("Aa") && t.collect("Aa").equals(Set.of()));
                    }
                    if (writer) require(set(b.table(),"early.Key") && set(b.table(),"BB"));
                    if(reader)require((b.stats()!=null)==writer);
                    long old=reader&&writer?b.stats()[1029]:0;
                    require(!b.transforms("BB") && b.collect("BB")==null);
                    if (reader && writer) {
                        require(b.stats()[1029]==old && b.stats()[1030]==0);
                        require(old>=2 && b.stats()[1028]>old);
                    }
                    for (var t:new Test[]{a,b}) {
                        String key="late.Target";
                        require(t.collect(key)==null && !t.transforms(key));
                        for(int i=0;i<2;i++) ((List<String>)t.getMixins.invoke(t.configs.get(i),key))
                                .addAll(List.of("shared",i==0?"z":"a"));
                        require(t.transforms(key) && t.collect(key).toString().equals("[a, shared, z]"));
                        for(Object conf:t.configs) require(((Set<?>)t.targets.invoke(conf)).remove(key));
                        require(!t.transforms(key) && t.collect(key)==null);
                        t.getMixins.invoke(t.configs.getFirst(),key);
                        require(t.transforms(key) && t.collect(key).equals(Set.of()));
                        t.add("third.mixin.");
                        t.getMixins.invoke(t.pending.getFirst(),"pending.New");
                        require(!t.transforms("pending.New") && t.collect("pending.New")==null);
                        t.publish();
                        require(t.transforms("pending.New") && t.collect("pending.New").equals(Set.of()));
                    }
                    if (reader) {
                        b.reload.invoke(b.processor);
                        require(b.stats()==null);
                        b.getMixins.invoke(b.configs.getFirst(),"reloaded.Key");
                        require(b.transforms("reloaded.Key") && b.collect("reloaded.Key")!=null);
                        b.publish();
                        require(b.transforms("reloaded.Key") && b.collect("reloaded.Key")!=null);
                        require((b.stats()!=null)==writer);
                    }
                    if (writer) {
                        // A failing original map.put must still throw. Marking only adds false positives.
                        var make=b.config.getConstructor(String.class,Map.class);make.setAccessible(true);
                        var blocked=make.newInstance("fail.",Map.of());
                        try { b.getMixins.invoke(blocked,"failed.Put");throw new AssertionError(); }
                        catch (InvocationTargetException expected) {require(expected.getCause() instanceof UnsupportedOperationException);}
                        require(set(b.table(),"failed.Put") && !b.transforms("failed.Put") && b.collect("failed.Put")==null);
                    }
                }
            }
        }
        try (var t=new Test(url,pp,earlyWrite(cc),true)) {
            t.add("safe.mixin."); t.publish();
            require(t.table()==null);
            t.getMixins.invoke(t.configs.getFirst(),"reentrant.Target");
            require(t.transforms("reentrant.Target") && t.collect("reentrant.Target")!=null);
            require(t.stats()==null && t.maybe("never.Published"));
        }
        try (var t=new Test(url,pp,cc,true)) {
            t.add("a.mixin.");t.add("b.mixin.");t.publish();
            sameWord(t);
        }
        try (var left=new Test(url,pp,cc,true);var right=new Test(url,pp,cc,true,true)) {
            for (var t:new Test[]{left,right}) {t.add("only.mixin.");t.publish();}
            require(left.table()!=right.table());
            left.getMixins.invoke(left.configs.getFirst(),"private.Target");
            require(set(left.table(),"private.Target") && !set(right.table(),"private.Target"));
            require(left.transforms("private.Target") && !right.transforms("private.Target"));
            // Simulate an unavailable writer after successful binding. A stale copy is unsafe.
            long before=left.stats()[1025];
            left.tableField().set(null,null);
            // Neither guard may run once the writer has disabled the table.
            Arrays.fill(left.stats(),0,1024,0);
            require(left.winner("only.mixin.Plugin")==0 && left.transforms("only.mixin.Plugin"));
            require(left.stats()[1025]==before);
            left.getMixins.invoke(left.configs.getFirst(),"after.Disable");
            require(left.transforms("after.Disable") && left.collect("after.Disable")!=null && left.stats()[1031]>=2);
        }
        try (var t=new Test(url,audit,cc,true)) {
            t.add("one.mixin.");t.add("two.mixin.");t.publish();
            for(Object cfg:t.configs) t.getMixins.invoke(cfg,"broken.Key");
            t.table().set(("broken.Key".hashCode()>>>6)&1023,0);
            require(t.transforms("broken.Key") && t.collect("broken.Key").equals(Set.of()));
            require(t.stats()[1028]==2 && t.stats()[1029]==2 && t.stats()[1030]==2);
        }
        reentries=0;
    }
    public static void main(String[] args)throws Exception{
        Path path=Path.of(args[0]); URL url=path.toUri().toURL();
        byte[] p,c;
        try(var jar=new JarFile(path.toFile())){p=read(jar,P);c=read(jar,C);}
        byte[] pp=apply(p,c);
        require(pp!=null && apply(pp,c)==null);
        var badp=p.clone();badp[badp.length-1]^=1;
        var badc=c.clone();badc[badc.length-1]^=1;
        require(apply(badp,c)==null && apply(p,badc)==null && apply(null,c)==null && apply(p,null)==null);
        var transformer=new EarlyAgent(false);
        require(transformer.transform(CheckPrefix.class.getModule(),CheckPrefix.class.getClassLoader(),P,null,null,p)==null);
        var cc=TargetPatch.config(c);
        require(cc!=null && TargetPatch.config(cc)==null && TargetPatch.config(badc)==null && TargetPatch.config(null)==null);
        verify(url,p,c); verify(url,pp,c); named(path,p,pp,c,cc); preserveCalls(p,pp); preserveCalls(c,cc);
        verify(url,p,cc); verify(url,pp,cc);
        byte[] audit=apply(p,c,true);
        verify(url,audit,c); verify(url,audit,cc); preserveCalls(p,audit);
        liveDefinition(url,p,c,pp,audit);
        liveChecks(url,p,c,pp,cc,audit);
        try(var t=new Test(url,audit,cc,true)){
            t.add("org.mixin.");t.add("org.mixin.specific.");t.publish();
            var stats=(long[])t.bits.get(t.processor);
            require(t.winner("org.mixin.specific.Match")==1 && t.transforms("org.mixin.Match"));
            require(t.winner("elsewhere.Type")==-1 && !t.transforms("elsewhere.Type"));
            require(stats[1025]==4 && stats[1026]==2 && stats[1027]==0);
            // Deliberately damage ONLY this in-memory fixture's table. Even on both
            // false negatives the old scan must win and the counters must report it.
            Arrays.fill(stats,0,1024,0);
            require(t.winner("org.mixin.specific.Match")==1 && t.transforms("org.mixin.Match"));
            require(stats[1025]==6 && stats[1026]==4 && stats[1027]==2);
            reentries=0;
        }
        try(var a=new Test(url,p,c,false);var b=new Test(url,pp,cc,true)){
            for(var t:new Test[]{a,b}){
                for(String pkg:new String[]{null,"","dev.","dev.mine.","dev.mine.","Aa.","测试.名.","x.😀.","org.$ABC."})t.add(pkg);
                for(int i=0;i<384;i++)t.add("devx.mod"+i+".mixin.");
                t.publish();
            }
            require(b.bits.get(b.processor)!=null);
            require(b.winner("dev.mine.Entry")==3 && b.winner("dev.test.Entry")==2);
            require("Aa.".hashCode()=="BB.".hashCode() && b.maybe("BB.Item") && b.winner("BB.Item")==-1);
            for(String s:new String[]{"","dev","dev.","dev.mine.Entry","dev.minecraft.A","dev.mine.","测试.名.一","x.😀.Ab","x.😁.Ab","org.$ABC.Outer$Inner","other/name","BB.Item","Aa.Block"})check(a,b,s);
            var random=new Random(1808);
            for(int i=0;i<4000;i++) {
                int x=random.nextInt(520);
                check(a,b,(i%3==0?"devx.mod"+x+".mixin.":"net.any.mod"+x+".")+"Type"+i);
            }
            // MixinConfig.getMixinsFor can create a key at any time. An optimization
            // of the package loop must not skip that live second target scan.
            String target="other.late.Target";
            require(!b.maybe(target) && !b.transforms(target));
            long[] current=(long[])b.bits.get(b.processor);
            require(current[1025]>=current[1026] && current[1026]>0 && current[1027]==0);
            for(var t:new Test[]{a,b}) t.getMixins.invoke(t.configs.get(3),target);
            check(a,b,target);require(b.transforms(target));
            for(var t:new Test[]{a,b}) require(((Set<?>)t.targets.invoke(t.configs.get(3))).remove(target));
            check(a,b,target);require(!b.transforms(target));
            for(var t:new Test[]{a,b}) t.add("other.late.");
            check(a,b,target);require(!b.transforms(target));
            for(var t:new Test[]{a,b}) t.publish();
            check(a,b,target);require(b.transforms(target));
            b.reload.invoke(b.processor);require(b.bits.get(b.processor)==null);
            check(a,b,target);check(a,b,"com.absent.Class");
            for(var t:new Test[]{a,b})t.publish();
            require(b.bits.get(b.processor)!=null);
            for(var t:new Test[]{a,b})t.configs.add(t.make.newInstance("inflight."));
            require(b.maybe("inflight.Probe"));check(a,b,"inflight.Probe");
            for(var t:new Test[]{a,b}){t.add("unusual");t.publish();}
            require(b.bits.get(b.processor)==null);check(a,b,"unusualName");check(a,b,target);
            require(rejected>2000 && reentries==8);
        }
        System.out.println("jdk="+Runtime.version().feature()+" complete_processor_verify=8 sizes="+p.length+","+pp.length+","+audit.length+
                " differential="+checked+" rejected_by_prefix="+rejected+" reentries="+reentries+
                " mismatches=0 injected_mismatches_reported=2 target_injected=2 modified_definition=ok fallback=ok load_order=ok module_fixture=ok original_calls=ok live_targets=ok late_selection=ok reload=ok collisions=ok");
    }
}
