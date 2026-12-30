package dev.fastdfu.transform;

import dev.fastdfu.RegistrySupplier;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;

import java.io.*;
import java.lang.module.*;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import java.util.function.*;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import static org.objectweb.asm.Opcodes.*;

/** Offline only. Read the two real callers as bytes, install only isolated stand-ins.
 * The class path must contain the candidate mod, ASM core/tree/commons and the exact ES jar.
 * No Minecraft classes or real Eternal Starlight classes are requested from the application loader.
 */
public final class CheckStarlight {
    static final String ROOT="cn/leolezury/eternalstarlight/";
    static final String REGISTER=ROOT+"common/platform/registry/RegistrationProvider";
    static final String RESULT=ROOT+"common/platform/registry/RegistryObject";
    static final String PROVIDER=ROOT+"neoforge/platform/ESNeoPlatform$NeoForgeRegistrationProvider";
    static final String THIS=Type.getInternalName(CheckStarlight.class);
    static final String ITEM=ROOT+"common/registry/ESItems";
    static final String BLOCK=ROOT+"common/registry/ESBlocks";
    static final String STRING="Ljava/lang/String;";
    static final String SUPPLIER="Ljava/util/function/Supplier;";
    static final String FACTORY="fastdfu$factory", DISPATCH="fastdfu$dispatch";
    private static void require(boolean ok,String label){if(!ok)throw new AssertionError(label);}
    private static String dotted(String n){return n.replace('/','.');}
    static ClassNode parse(byte[] b){
        var c=new ClassNode();
        new ClassReader(b).accept(c,ClassReader.SKIP_DEBUG);
        return c;
    }
    static byte[] bytes(ClassNode c){
        var w=new ClassWriter(0);
        c.accept(w);
        return w.toByteArray();
    }
    static MethodNode method(ClassNode c,String id){
        var selected=c.methods.stream().filter(m->m.name.equals(id)).toList();
        require(selected.size()==1,"unique method "+id);
        return selected.getFirst();
    }
    static List<AbstractInsnNode> executable(MethodNode m){
        return Arrays.stream(m.instructions.toArray()).filter(i->i.getOpcode()>=0).toList();
    }
    static AbstractInsnNode next(AbstractInsnNode i){
        do{i=i.getNext();}while(i!=null&&i.getOpcode()<0);
        return i;
    }
    static boolean same(AbstractInsnNode a,AbstractInsnNode b){
        if(a.getOpcode()!=b.getOpcode())return false;
        if(a instanceof FieldInsnNode f && b instanceof FieldInsnNode g)
            return f.owner.equals(g.owner)&&f.name.equals(g.name)&&f.desc.equals(g.desc);
        if(a instanceof MethodInsnNode f && b instanceof MethodInsnNode g)
            return f.owner.equals(g.owner)&&f.name.equals(g.name)&&f.desc.equals(g.desc)&&f.itf==g.itf;
        if(a instanceof LdcInsnNode f && b instanceof LdcInsnNode g)return f.cst.equals(g.cst);
        if(a instanceof InvokeDynamicInsnNode f && b instanceof InvokeDynamicInsnNode g)
            return f.name.equals(g.name)&&f.desc.equals(g.desc)&&f.bsm.equals(g.bsm)&&Arrays.equals(f.bsmArgs,g.bsmArgs);
        return a.getOpcode()==RETURN;
    }
    // Also callable from the existing real-class verifier for these two specific target names.
    public static void verifyEdits(ClassNode original,ClassNode changed,int n){
        require(n==(original.name.equals(ITEM)?1027:790),"exact site count");
        var before=executable(method(original,"<clinit>"));
        var body=method(changed,"<clinit>");
        var after=executable(body);
        for(int i=0;i<=4;i++)require(same(before.get(i),after.get(i)),"same provider lookup");
        var branches=after.stream().filter(JumpInsnNode.class::isInstance).map(JumpInsnNode.class::cast).toList();
        require(branches.size()==3 && branches.getFirst().getOpcode()==IFNULL
                && branches.get(1).getOpcode()==IFEQ && branches.getLast().getOpcode()==IF_ACMPNE
                && branches.stream().allMatch(b->b.label==branches.getFirst().label),"guard control flow");
        var table=executable(method(changed,DISPATCH)).stream().filter(TableSwitchInsnNode.class::isInstance)
                .map(TableSwitchInsnNode.class::cast).findFirst().orElseThrow();
        require(table.min==0 && table.max==n-1 && table.labels.size()==n,"dispatch indices");
        int j=after.indexOf(branches.getLast())+1;
        for(int k=0;k<n;k++){
            int i=4+5*k;
            if(k>0)require(same(before.get(i),after.get(j++)),"receiver "+k);
            require(same(before.get(i+1),after.get(j++)),"name "+k);
            var indy=(InvokeDynamicInsnNode)before.get(i+2);
            var target=(Handle)indy.bsmArgs[1];
            for(int arg=1;arg<=2;arg++)
                require(after.get(j++) instanceof LdcInsnNode ldc && ldc.cst.equals(indy.bsmArgs[arg])
                        && after.get(j++).getOpcode()==POP,"resolve "+k);
            require(after.get(j++) instanceof IntInsnNode push && push.getOpcode()==SIPUSH && push.operand==k,"slot "+k);
            require(after.get(j++) instanceof MethodInsnNode make && make.getOpcode()==INVOKESTATIC
                    && make.owner.equals(original.name)&&make.name.equals(FACTORY)&&make.desc.equals("(I)"+SUPPLIER),"factory "+k);
            require(same(before.get(i+3),after.get(j++))&&same(before.get(i+4),after.get(j++)),"original register/store "+k);
            var call=next(table.labels.get(k));
            require(call instanceof MethodInsnNode invoke && invoke.getOpcode()==INVOKESTATIC
                    && invoke.owner.equals(target.getOwner()) && invoke.name.equals(target.getName())
                    && invoke.desc.equals(target.getDesc()) && next(invoke).getOpcode()==ARETURN,"dispatch body "+k);
        }
        require(after.get(j++).getOpcode()==RETURN && after.get(j)==next(branches.getFirst().label),"hot return");
        for(int i=5;i<before.size();i++)require(same(before.get(i),after.get(j++)),"cold copy "+i);
        require(j==after.size(),"extra tail");
        // A write and parse checks the output budget. Invert the three intended changes on a fresh
        // copy so the caller can still use its input nodes to build executable fixture classes.
        var round=parse(bytes(changed));
        round.methods.removeIf(m->m.name.equals(FACTORY)||m.name.equals(DISPATCH));
        var left=parse(bytes(original));
        round.methods.set(round.methods.indexOf(method(round,"<clinit>")),method(left,"<clinit>"));
        require(Arrays.equals(bytes(round),bytes(left)),"unrelated methods changed");
    }

    private record Slot(String id,String field,Handle body) {}
    static List<Slot> plan(ClassNode c){
        var ops=executable(method(c,"<clinit>"));
        var slots=new ArrayList<Slot>();
        for(int i=4;i<ops.size()-1;i+=5){
            var key=(LdcInsnNode)ops.get(i+1);
            var site=(InvokeDynamicInsnNode)ops.get(i+2);
            var store=(FieldInsnNode)ops.get(i+4);
            slots.add(new Slot((String)key.cst,store.name,(Handle)site.bsmArgs[1]));
        }
        return slots;
    }

    // Use the real initializer and dispatcher with only the platform lookup, return types
    // and factory bodies substituted. ASM must write the inserted frame as supplied.
    static byte[] standIn(ClassNode input,List<Slot> plan){
        var shell=new ClassNode();
        shell.visit(V21,ACC_PUBLIC|ACC_SUPER,input.name,null,"java/lang/Object",null);
        var names=new HashMap<String,String>();
        names.put(REGISTER,Type.getInternalName(Sink.class));
        names.put(RESULT,"java/lang/Object");
        for(var f:input.fields)shell.visitField(f.access,f.name,f.desc,null,null).visitEnd();
        var init=method(input,"<clinit>");
        var ops=executable(init);
        for(int i=0;i<3;i++)init.instructions.remove(ops.get(i));
        init.instructions.insert(new MethodInsnNode(INVOKESTATIC,THIS,"receiver","()L"+THIS+"$Sink;",false));
        shell.methods.add(init);
        for(var m:input.methods)if(m.name.equals(DISPATCH)||m.name.equals(FACTORY))shell.methods.add(m);
        Set<String> seen=new HashSet<>();
        for(int i=0;i<plan.size();i++){
            Handle h=plan.get(i).body;
            require(seen.add(h.getName()),"unique factory name");
            names.put(Type.getReturnType(h.getDesc()).getInternalName(),"java/lang/String");
            var m=shell.visitMethod(ACC_STATIC|ACC_PRIVATE|ACC_SYNTHETIC,h.getName(),h.getDesc(),null,null);
            m.visitCode();
            m.visitIntInsn(SIPUSH,i);
            m.visitMethodInsn(INVOKESTATIC,THIS,"produce","(I)"+STRING,false);
            m.visitInsn(ARETURN);
            m.visitMaxs(1,0);
            m.visitEnd();
        }
        var w=new ClassWriter(0);
        shell.accept(new ClassRemapper(w,new SimpleRemapper(names)));
        return w.toByteArray();
    }

    public interface Sink {Object register(String id, Supplier<?> s);}
    private static Run active;
    public static Sink receiver(){return active.provider;}
    public static String produce(int slot){
        var r=active;
        r.invocations.add(slot);
        int n=r.calls[slot]++;
        if(slot==r.slots.size()-1)throw r.failure;
        if(slot==r.slots.size()-2)return null;
        return slot+"/"+n;
    }
    public static class Probe implements Sink {
        public final Object register(String id,Supplier<?> s){
            Run r=active;
            int i=r.order.size();
            require(this==r.provider && r.slots.get(i).id.equals(id),"order or receiver "+i);
            require(r.distinct.add(s),"aliased supplier "+i);
            require((s.getClass()==RegistrySupplier.class)==r.expectFast,"unexpected provider path "+i);
            r.order.add(id);
            r.suppliers.add(s);
            if(r.mode==Mode.FAIL && i==13)throw r.failure;
            if(r.mode==Mode.EARLY && i==7)require("7/0".equals(s.get()),"immediate call during registration");
            Object result=new Object();
            r.holders.add(result);
            return result;
        }
    }
    enum Mode { NORMAL, OTHER_NAME, OTHER_MODULE, NULL_PROVIDER, FAIL, EARLY }
    static final class Run {
        final List<Slot> slots;
        final boolean expectFast;
        final Mode mode;
        Sink provider;
        final List<String> order=new ArrayList<>();
        final List<Integer> invocations=new ArrayList<>();
        final List<Supplier<?>> suppliers=new ArrayList<>();
        final List<Object> holders=new ArrayList<>();
        final Set<Object> distinct=Collections.newSetFromMap(new IdentityHashMap<>());
        final int[] calls;
        final IllegalArgumentException failure=new IllegalArgumentException("fixture");
        Run(List<Slot> slots,Mode mode,boolean patched){
            this.slots=slots;this.mode=mode;this.calls=new int[slots.size()];
            expectFast=patched && mode!=Mode.OTHER_NAME && mode!=Mode.OTHER_MODULE && mode!=Mode.NULL_PROVIDER;
        }
    }
    private record Result(List<String> order,List<Integer> calls,String failure) {}
    static byte[] fakeProvider(String name){
        String base=Type.getInternalName(Probe.class);
        var w=new ClassWriter(0);
        w.visit(V21,ACC_SUPER,name,null,base,null);
        var m=w.visitMethod(ACC_PUBLIC,"<init>","()V",null,null);
        m.visitCode();m.visitVarInsn(ALOAD,0);
        m.visitMethodInsn(INVOKESPECIAL,base,"<init>","()V",false);
        m.visitInsn(RETURN);m.visitMaxs(1,1);m.visitEnd();w.visitEnd();
        return w.toByteArray();
    }

    private static ModuleReference module(String name,Map<String,byte[]> files){
        var packages=new HashSet<String>();
        for(String path:files.keySet())packages.add(dotted(path.substring(0,path.lastIndexOf('/'))));
        var descriptor=ModuleDescriptor.newModule(name).packages(packages).build();
        return new ModuleReference(descriptor,URI.create("memory:/"+name)){
            @Override public ModuleReader open(){
                return new ModuleReader(){
                    public Optional<URI> find(String path){
                        return files.containsKey(path)?Optional.of(URI.create("memory:/"+path)):Optional.empty();
                    }
                    public Optional<InputStream> open(String path){
                        return Optional.ofNullable(files.get(path)).map(ByteArrayInputStream::new);
                    }
                    public Optional<ByteBuffer> read(String path){
                        return Optional.ofNullable(files.get(path)).map(ByteBuffer::wrap);
                    }
                    public Stream<String> list(){return files.keySet().stream();}
                    public void close(){}
                };
            }
        };
    }
    // The split-module case deliberately keeps the same defining loader and provider
    // binary name. A guard that only checked name or loader would take the wrong path.
    private static Result run(String owner,byte[] code,List<Slot> slots,Mode mode,boolean patched)throws Exception {
        var r=new Run(slots,mode,patched);
        active=r;
        String impl=mode==Mode.OTHER_NAME?PROVIDER+"Alternate":PROVIDER;
        var files=new HashMap<String,byte[]>();
        files.put(owner+".class",code);
        var refs=new HashMap<String,ModuleReference>();
        if(mode==Mode.OTHER_MODULE)
            refs.put("alternate.provider",module("alternate.provider",Map.of(impl+".class",fakeProvider(impl))));
        else files.put(impl+".class",fakeProvider(impl));
        refs.put("eternal_starlight",module("eternal_starlight",files));
        ModuleFinder finder=new ModuleFinder(){
            public Optional<ModuleReference> find(String name){return Optional.ofNullable(refs.get(name));}
            public Set<ModuleReference> findAll(){return Set.copyOf(refs.values());}
        };
        var boot=ModuleLayer.boot();
        var cf=boot.configuration().resolve(finder,ModuleFinder.of(),refs.keySet());
        var blocker=new ClassLoader(CheckStarlight.class.getClassLoader()){
            @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException{
                if(name.startsWith("net.minecraft.")||name.startsWith("net.neoforged.")
                        ||name.startsWith("cn.leolezury."))throw new ClassNotFoundException("fixture isolation "+name);
                return super.loadClass(name,resolve);
            }
        };
        var ctrl=ModuleLayer.defineModulesWithOneLoader(cf,List.of(boot),blocker);
        var host=CheckStarlight.class.getModule();
        for(var m:ctrl.layer().modules()){
            ctrl.addReads(m,host);
            for(String p:m.getPackages())ctrl.addOpens(m,p,host);
        }
        var loader=ctrl.layer().findLoader("eternal_starlight");
        var registry=Class.forName(dotted(owner),false,loader);
        var type=Class.forName(dotted(impl),false,loader);
        require(registry.getClassLoader()==loader && type.getClassLoader()==loader,"controlled loader");
        require(registry.getModule().isNamed() && type.getModule().isNamed()
                && (type.getModule()==registry.getModule())==(mode!=Mode.OTHER_MODULE),"controlled module identity");
        if(mode!=Mode.NULL_PROVIDER){
            var create=type.getDeclaredConstructor();
            create.setAccessible(true);
            r.provider=(Sink)create.newInstance();
        }
        try{
            Class.forName(dotted(owner),true,loader);
            require(mode!=Mode.NULL_PROVIDER && mode!=Mode.FAIL,"exception swallowed");
        }catch(ExceptionInInitializerError failed){
            if(mode==Mode.NULL_PROVIDER)
                require(failed.getCause() instanceof NullPointerException && r.order.isEmpty(),"null receiver");
            else if(mode==Mode.FAIL)
                require(failed.getCause()==r.failure && r.order.size()==14,"thrown registration");
            else throw failed;
            require(r.invocations.isEmpty(),"eager call on failed initialization");
            return new Result(r.order,r.invocations,failed.getCause().getClass().getName());
        }
        require(r.order.size()==slots.size() && r.distinct.size()==slots.size(),"number of registrations");
        require(r.invocations.equals(mode==Mode.EARLY?List.of(7):List.of()),"eager registration");
        for(int i=0;i<slots.size();i++)
            require(registry.getField(slots.get(i).field).get(null)==r.holders.get(i),"wrong holder "+i);
        for(int pass=0;pass<2;pass++)for(int i=slots.size()-1;i>=0;i--){
            var s=r.suppliers.get(i);
            int previous=r.calls[i];
            if(i==slots.size()-1){
                try{s.get();throw new AssertionError("suppressed failure");}
                catch(IllegalArgumentException expected){require(expected==r.failure,"wrong failure identity");}
            }else{
                Object value=s.get();
                require(Objects.equals(value,i==slots.size()-2?null:i+"/"+previous),"wrong value "+i);
            }
            require(r.calls[i]==previous+1,"unexpected memoization or extra call "+i);
        }
        return new Result(r.order,r.invocations,"");
    }

    static void reject(byte[] input,Consumer<ClassNode> mutate){
        var n=parse(input);
        mutate.accept(n);
        byte[] before=bytes(n);
        try{FactoryPatch.apply(n);throw new AssertionError("unsupported mutation accepted");}
        catch(IllegalStateException expected){require(Arrays.equals(before,bytes(n)),"partial change on rejection");}
    }
    static void negatives(byte[] b){
        reject(b,c->method(c,"<clinit>").instructions.insert(new InsnNode(NOP)));
        reject(b,c->c.fields.getFirst().access&=~ACC_FINAL);
        reject(b,c->{
            var ops=executable(method(c,"<clinit>"));
            ((LdcInsnNode)ops.get(10)).cst=((LdcInsnNode)ops.get(5)).cst;
        });
        reject(b,c->((FieldInsnNode)executable(method(c,"<clinit>")).get(4)).name="FOREIGN");
        reject(b,c->((MethodInsnNode)executable(method(c,"<clinit>")).get(7)).owner="example/OtherProvider");
        reject(b,c->((InvokeDynamicInsnNode)executable(method(c,"<clinit>")).get(6)).desc="(I)"+SUPPLIER);
    }

    public static void main(String[] args)throws Exception {
        if(args[0].equals("unavailable")){
            for(String owner:List.of(ITEM,BLOCK))
                require(!FactoryPatch.available(dotted(owner)),"missing or modified platform still available");
            System.out.println("ok unavailable");
            return;
        }
        for(String conflict:List.of(REGISTER,ROOT+"common/platform/ESPlatform",
                ROOT+"neoforge/platform/ESNeoPlatform", PROVIDER, PROVIDER+"$1",
                "net/neoforged/neoforge/registries/DeferredRegister")){
            require(StarlightFactory.conflicts(dotted(conflict)) && StarlightFactory.conflicts(conflict),"conflicting target");
            require(!StarlightFactory.conflicts(dotted(conflict)+"Extra"),"unrelated target");
        }
        int total=0,pairs=0;
        try(var jar=new ZipFile(Path.of(args[0]).toFile())){
            for(String owner:List.of(ITEM,BLOCK)){
                require(FactoryPatch.available(dotted(owner)),"pins and resources "+owner);
                byte[] raw;
                try(var in=jar.getInputStream(Objects.requireNonNull(jar.getEntry(owner+".class")))){
                    raw=in.readAllBytes();
                }
                try(var in=CheckStarlight.class.getResourceAsStream("/"+owner+".class")){
                    require(in!=null && Arrays.equals(raw,in.readAllBytes()),"wrong target jar on classpath");
                }
                negatives(raw);
                var a=parse(raw);var b=parse(raw);
                var slots=plan(a);
                var count=FactoryPatch.apply(b);
                verifyEdits(a,b,count);
                reject(bytes(b),c->{});
                var vanilla=standIn(a,slots);
                var candidate=standIn(b,slots);
                for(var mode:Mode.values()){
                    var left=run(owner,vanilla,slots,mode,false);
                    var right=run(owner,candidate,slots,mode,true);
                    require(left.equals(right),owner+" "+mode);
                    pairs++;
                }
                active=null;
                total+=count;
                System.out.println(owner+" sites="+count+" differential_modes="+Mode.values().length+" mismatches=0");
            }
        }
        require(total==1817 && pairs==12,"fixture coverage");
        System.out.println("sites="+total+" pairs="+pairs+" rejected=14 same_module=ok split_modules=ok wrong_name=ok"
                +" lazy=ok early=ok null_provider=ok error=ok distinct=ok repeated=ok holders=ok");
    }
}
