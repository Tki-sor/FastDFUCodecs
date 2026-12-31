package dev.fastdfu.transform;

import java.io.*;
import java.lang.module.*;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;

import static dev.fastdfu.transform.CheckStarlight.bytes;
import static dev.fastdfu.transform.CheckStarlight.executable;
import static dev.fastdfu.transform.CheckStarlight.method;
import static dev.fastdfu.transform.CheckStarlight.next;
import static dev.fastdfu.transform.CheckStarlight.parse;
import static dev.fastdfu.transform.CheckStarlight.reject;
import static org.objectweb.asm.Opcodes.*;

/** Offline only. Parse the actual four callers, then run isolated test doubles in named modules.
 * No real Minecraft, NeoForge, Resourceful Lib, Handcrafted or Ad Astra class is run. */
public final class CheckResourceful {
    private static final String AD="earth/terrarium/adastra/common/registry/Mod";
    private static final String HC="earth/terrarium/handcrafted/common/registry/Mod";
    private static final Map<String,Integer> TARGETS=Map.of(AD+"Items",398,AD+"Blocks",328,HC+"Items",285,HC+"Blocks",267);
    private static final String BASE="com/teamresourceful/resourcefullib/common/registry/";
    private static final String API=BASE+"ResourcefulRegistry", FACADE=BASE+"ResourcefulRegistries";
    private static final String ROOT=BASE+"neoforge/NeoForgeResourcefulRegistry", CHILD=BASE+"ResourcefulRegistryChild";
    private static final String DEFERRED="net/neoforged/neoforge/registries/DeferredRegister";
    private static final String GUARD="dev/fastdfu/ResourcefulGuard";
    private static final String THIS=Type.getInternalName(CheckResourceful.class), PROBE=Type.getInternalName(Probe.class);
    private static final String OBJECT="Ljava/lang/Object;", STRING="Ljava/lang/String;", SUP="Ljava/util/function/Supplier;";
    private static final String REG="L"+API+";", FACTORY="fastdfu$factory", DISPATCH="fastdfu$dispatch";
    private static final String FAST="fastdfucodecs";
    private static String dotted(String name){return name.replace('/','.');}
    public static boolean target(String name){return TARGETS.containsKey(name.replace('.','/'));}
    private static void require(boolean ok,String what){if(!ok)throw new AssertionError(what);}
    private static boolean same(AbstractInsnNode a,AbstractInsnNode b){
        if(a.getOpcode()!=b.getOpcode())return false;
        if(a instanceof TypeInsnNode f && b instanceof TypeInsnNode g)return f.desc.equals(g.desc);
        if(a instanceof IntInsnNode f && b instanceof IntInsnNode g)return f.operand==g.operand;
        if(a instanceof InsnNode && b instanceof InsnNode)return true;
        return CheckStarlight.same(a,b);
    }
    private static boolean push(AbstractInsnNode i,int op,int value){
        return i instanceof IntInsnNode arg && arg.getOpcode()==op && arg.operand==value;
    }
    private record Provider(String field,int parent){}
    private record Slot(String id,String field,int receiver,Handle body,boolean hot,int offset){}
    private record Plan(String owner,List<Provider> graph,List<Slot> slots,List<Slot> hot,int firstChild,int leaf){}
    private static Plan plan(ClassNode owner){
        var ops=executable(method(owner,"<clinit>"));
        var graph=new ArrayList<Provider>();
        var index=new HashMap<String,Integer>();
        var slots=new ArrayList<Slot>();
        int firstChild=-1;
        for(int i=0;i<ops.size();i++){
            if(!(ops.get(i) instanceof MethodInsnNode m))continue;
            if(m.owner.equals(FACADE) && m.name.equals("create")){
                var dst=(FieldInsnNode)ops.get(i+1);
                int parent=ops.get(i-1) instanceof FieldInsnNode src?index.get(src.name):-1;
                if(parent>=0 && firstChild<0)firstChild=graph.size();
                require(index.put(dst.name,graph.size())==null,"repeated provider field");
                graph.add(new Provider(dst.name,parent));
            }else if(m.owner.equals(API)&&m.name.equals("register")){
                Handle h=ops.get(i-1) instanceof InvokeDynamicInsnNode site?(Handle)site.bsmArgs[1]:null;
                int start=i-(h==null?9:3);
                var src=(FieldInsnNode)ops.get(start);
                var key=(LdcInsnNode)ops.get(start+1);
                var dst=(FieldInsnNode)ops.get(i+1);
                slots.add(new Slot((String)key.cst,dst.name,index.get(src.name),h,h!=null&&!src.name.equals("TABS"),start));
            }
        }
        var hot=slots.stream().filter(Slot::hot).toList();
        var parents=new HashSet<Integer>();
        for(var p:graph)parents.add(p.parent);
        int leaf=hot.stream().mapToInt(Slot::receiver).filter(k->!parents.contains(k)).max().orElseThrow();
        require(firstChild==((HC+"Items").equals(owner.name)?2:1),"root count");
        require(hot.size()==TARGETS.get(owner.name),"static count");
        return new Plan(owner.name,graph,slots,hot,firstChild,leaf);
    }

    /** Check both arms, every dispatch entry, all unchanged instructions and all unrelated members. */
    public static void verifyEdits(ClassNode source,ClassNode changed,int n){
        Plan p=plan(source);
        var before=executable(method(source,"<clinit>"));
        var after=executable(method(changed,"<clinit>"));
        var table=executable(method(changed,DISPATCH)).stream().filter(TableSwitchInsnNode.class::isInstance)
                .map(TableSwitchInsnNode.class::cast).findFirst().orElseThrow();
        require(n==p.hot.size() && table.min==0 && table.max==n-1 && table.labels.size()==n,"dispatch range");
        int start=p.hot.getFirst().offset, stop=start+5*n;
        int j=0;
        for(;j<start;j++)require(same(before.get(j),after.get(j)),"initializers and early tab "+j);
        for(String name:List.of(source.name,API,FACADE))
            require(after.get(j++) instanceof LdcInsnNode c && Type.getObjectType(name).equals(c.cst),"guard class");
        int providers=p.graph.size();
        require(push(after.get(j++),BIPUSH,providers) && after.get(j++) instanceof TypeInsnNode array
                && array.getOpcode()==ANEWARRAY && array.desc.equals("java/lang/Object"),"receiver array");
        for(int i=0;i<providers;i++){
            require(after.get(j++).getOpcode()==DUP && push(after.get(j++),BIPUSH,i)
                    && after.get(j++) instanceof FieldInsnNode f && f.getOpcode()==GETSTATIC
                    && f.owner.equals(source.name) && f.name.equals(p.graph.get(i).field) && f.desc.equals(REG)
                    && after.get(j++).getOpcode()==AASTORE,"receiver "+i);
        }
        require(push(after.get(j++),BIPUSH,providers) && push(after.get(j++),NEWARRAY,T_INT),"parent array");
        for(int i=0;i<providers;i++)
            require(after.get(j++).getOpcode()==DUP && push(after.get(j++),BIPUSH,i)
                    && push(after.get(j++),BIPUSH,p.graph.get(i).parent) && after.get(j++).getOpcode()==IASTORE,"parent "+i);
        require(after.get(j++) instanceof MethodInsnNode check && check.owner.equals(GUARD)
                && check.name.equals("matches") && check.getOpcode()==INVOKESTATIC,"receiver guard");
        var cold=(JumpInsnNode)after.get(j++);
        require(cold.getOpcode()==IFEQ,"guard polarity");
        for(int k=0;k<n;k++){
            int i=start+5*k;
            require(same(before.get(i),after.get(j++)) && same(before.get(i+1),after.get(j++)),"receiver/key "+k);
            var indy=(InvokeDynamicInsnNode)before.get(i+2);
            for(int a=1;a<=2;a++)
                require(after.get(j++) instanceof LdcInsnNode ldc && ldc.cst.equals(indy.bsmArgs[a])
                        && after.get(j++).getOpcode()==POP,"resolution order "+k);
            require(push(after.get(j++),SIPUSH,k) && after.get(j++) instanceof MethodInsnNode make
                    && make.owner.equals(source.name) && make.name.equals(FACTORY)
                    && make.getOpcode()==INVOKESTATIC && make.desc.equals("(I)"+SUP),"factory "+k);
            require(same(before.get(i+3),after.get(j++)) && same(before.get(i+4),after.get(j++)),"registration/store "+k);
            Handle h=p.hot.get(k).body;
            require(next(table.labels.get(k)) instanceof MethodInsnNode target && target.getOpcode()==INVOKESTATIC
                    && target.owner.equals(h.getOwner()) && target.name.equals(h.getName()) && target.desc.equals(h.getDesc())
                    && next(target).getOpcode()==ARETURN,"body "+k);
        }
        var join=(JumpInsnNode)after.get(j++);
        require(join.getOpcode()==GOTO && next(cold.label)==after.get(j),"cold target");
        for(int i=start;i<stop;i++)require(same(before.get(i),after.get(j++)),"fallback indy arm "+i);
        require(next(join.label)==after.get(j),"join target");
        for(int i=stop;i<before.size();i++)require(same(before.get(i),after.get(j++)),"spawn egg tail "+i);
        require(j==after.size(),"unexpected tail");
        var round=parse(bytes(changed));
        var old=parse(bytes(source));
        round.methods.removeIf(m->m.name.equals(FACTORY)||m.name.equals(DISPATCH));
        round.methods.set(round.methods.indexOf(method(round,"<clinit>")),method(old,"<clinit>"));
        require(Arrays.equals(bytes(round),bytes(old)),"unrelated edits");
    }

    // Keep the transformed initializer, its stack-map frames, both paths and the dispatcher.
    // Replace only game class references, supplier bodies and the external spawn egg factory.
    private static byte[] shell(ClassNode input,Plan plan){
        var shell=new ClassNode();
        shell.visit(V21,ACC_PUBLIC|ACC_SUPER,input.name,null,"java/lang/Object",null);
        var types=new HashMap<String,String>();
        types.put(BASE+"RegistryEntry","java/lang/Object");
        types.put("net/minecraft/core/Registry","java/lang/Object");
        for(var f:input.fields)shell.visitField(f.access,f.name,f.desc,null,null).visitEnd();
        var init=method(input,"<clinit>");
        var ops=executable(init);
        int egg=plan.hot.size();
        for(int i=0;i<ops.size();i++){
            if(ops.get(i) instanceof FieldInsnNode f && f.owner.equals("net/minecraft/core/registries/BuiltInRegistries"))
                init.instructions.set(f,new InsnNode(ACONST_NULL));
            if(ops.get(i) instanceof MethodInsnNode m && m.name.equals("createSpawnEggItem")){
                for(int k=i-6;k<i;k++)init.instructions.remove(ops.get(k));
                init.instructions.insertBefore(m,new IntInsnNode(SIPUSH,egg++));
                init.instructions.set(m,new MethodInsnNode(INVOKESTATIC,THIS,"egg","(I)"+SUP,false));
            }
        }
        shell.methods.add(init);
        for(var m:input.methods)if(m.name.equals(FACTORY)||m.name.equals(DISPATCH))shell.methods.add(m);
        var used=new HashSet<String>();
        for(int k=0;k<plan.slots.size();k++){
            Handle body=plan.slots.get(k).body;
            if(body==null)continue;
            require(used.add(body.getName()),"repeated body name");
            types.put(Type.getReturnType(body.getDesc()).getInternalName(),"java/lang/String");
            var m=shell.visitMethod(ACC_PRIVATE|ACC_STATIC|ACC_SYNTHETIC,body.getName(),body.getDesc(),null,null);
            m.visitCode();m.visitIntInsn(SIPUSH,k);
            m.visitMethodInsn(INVOKESTATIC,THIS,"produce","(I)"+STRING,false);
            m.visitInsn(ARETURN);m.visitMaxs(1,0);m.visitEnd();
        }
        var w=new ClassWriter(0);
        shell.accept(new ClassRemapper(w,new SimpleRemapper(types)));
        return w.toByteArray();
    }
    private static byte[] api(){
        var w=new ClassWriter(0);
        w.visit(V21,ACC_PUBLIC|ACC_INTERFACE|ACC_ABSTRACT,API,null,"java/lang/Object",null);
        w.visitMethod(ACC_PUBLIC|ACC_ABSTRACT,"register","("+STRING+SUP+")"+OBJECT,null,null).visitEnd();
        w.visitEnd();return w.toByteArray();
    }
    private static byte[] facade(){
        var w=new ClassWriter(0);
        w.visit(V21,ACC_PUBLIC|ACC_SUPER,FACADE,null,"java/lang/Object",null);
        for(boolean root:new boolean[]{true,false}){
            var m=w.visitMethod(ACC_PUBLIC|ACC_STATIC,"create","("+(root?OBJECT+STRING:REG)+")"+REG,null,null);
            m.visitCode();m.visitVarInsn(ALOAD,0);
            if(root)m.visitVarInsn(ALOAD,1);else m.visitInsn(ACONST_NULL);
            m.visitMethodInsn(INVOKESTATIC,THIS,"create","("+OBJECT+STRING+")"+OBJECT,false);
            m.visitTypeInsn(CHECKCAST,API);m.visitInsn(ARETURN);m.visitMaxs(2,root?2:1);m.visitEnd();
        }
        w.visitEnd();return w.toByteArray();
    }
    private static byte[] deferred(String name,String parent){
        var w=new ClassWriter(0);
        w.visit(V21,ACC_PUBLIC|ACC_SUPER,name,null,parent,null);
        var m=w.visitMethod(ACC_PUBLIC,"<init>","()V",null,null);
        m.visitCode();m.visitVarInsn(ALOAD,0);m.visitMethodInsn(INVOKESPECIAL,parent,"<init>","()V",false);
        m.visitInsn(RETURN);m.visitMaxs(1,1);m.visitEnd();w.visitEnd();
        return w.toByteArray();
    }
    private static byte[] impl(String name,boolean child){
        String field=child?"parent":"register",desc=child?REG:"L"+DEFERRED+";";
        var w=new ClassWriter(0);
        w.visit(V21,ACC_PUBLIC|ACC_SUPER,name,null,PROBE,new String[]{API});
        w.visitField(ACC_PRIVATE|ACC_FINAL,field,desc,null,null).visitEnd();
        var m=w.visitMethod(ACC_PUBLIC,"<init>","("+desc+")V",null,null);
        m.visitCode();m.visitVarInsn(ALOAD,0);
        if(child){m.visitVarInsn(ALOAD,1);m.visitTypeInsn(CHECKCAST,PROBE);}
        else m.visitInsn(ACONST_NULL);
        m.visitMethodInsn(INVOKESPECIAL,PROBE,"<init>","(L"+PROBE+";)V",false);
        m.visitVarInsn(ALOAD,0);m.visitVarInsn(ALOAD,1);m.visitFieldInsn(PUTFIELD,name,field,desc);
        m.visitInsn(RETURN);m.visitMaxs(2,2);m.visitEnd();w.visitEnd();return w.toByteArray();
    }

    private enum Mode {
        NORMAL, EARLY, FAIL_REGISTER, OTHER_ROOT, OTHER_CHILD, OTHER_MODULE, OTHER_CALLER,
        OTHER_LIBRARY, SPLIT_LOADERS, CLOSED, ALIAS, WRONG_PARENT, SUBTYPE, NULL_RECEIVER, SHARED_DELEGATE
    }
    private static Run active;
    private static final class Run {
        final Plan plan;final Mode mode;final boolean fast;
        final ArrayList<Object> values=new ArrayList<>(),holders=new ArrayList<>();
        final ArrayList<String> order=new ArrayList<>();
        final ArrayList<Integer> path=new ArrayList<>(),calls=new ArrayList<>();
        final ArrayList<Supplier<?>> suppliers=new ArrayList<>();
        final Set<Supplier<?>> distinct=Collections.newSetFromMap(new IdentityHashMap<>());
        final IllegalArgumentException failure=new IllegalArgumentException("fixture");
        final int[] counts;
        final int last;
        Class<?> root,child,delegate,wrapper,caller;
        Object shared;
        int depth;
        Run(Plan p,Mode m,boolean patched){
            plan=p;mode=m;counts=new int[p.slots.size()];last=p.slots.indexOf(p.hot.getLast());
            fast=patched && (m==Mode.NORMAL || m==Mode.EARLY || m==Mode.FAIL_REGISTER);
        }
    }
    public static Object create(Object parent,String namespace)throws ReflectiveOperationException{
        var r=active;
        int i=r.values.size();
        var p=r.plan.graph.get(i);
        boolean root=p.parent<0;
        require(root==(namespace!=null),"factory overload");
        if(root)require(namespace.equals(r.plan.owner.startsWith(AD)?"ad_astra":"handcrafted"),"namespace");
        else require(parent==r.values.get(p.parent),"wrong creation chain");
        Object value;
        int second=r.plan.firstChild+1;
        if(r.mode==Mode.NULL_RECEIVER && i==r.plan.leaf)value=null;
        else if(r.mode==Mode.ALIAS && i==second)value=r.values.get(i-1);
        else if(root){
            if(r.mode!=Mode.SHARED_DELEGATE || r.shared==null)r.shared=r.delegate.getConstructor().newInstance();
            value=r.root.getConstructors()[0].newInstance(r.shared);
        }else{
            if(r.mode==Mode.WRONG_PARENT && i==second)parent=r.values.get(i-1);
            value=r.child.getConstructors()[0].newInstance(parent);
        }
        r.values.add(value);
        return value;
    }
    public static String produce(int i){
        var r=active;
        r.calls.add(i);
        int n=r.counts[i]++;
        int last=r.last;
        if(i==last)throw r.failure;
        if(i==last-1)return null;
        return i+"/"+n;
    }
    public static Supplier<?> egg(int i){return ()->produce(i);}
    public static class Probe {
        private final Probe next;
        public Probe(Probe next){this.next=next;}
        public final Object register(String id,Supplier<?> supplier){
            Run r=active;
            if(r.depth==0){
                int i=r.order.size();
                var slot=r.plan.slots.get(i);
                require(this==r.values.get(slot.receiver) && id.equals(slot.id),"receiver/order "+i);
                require(r.distinct.add(supplier),"supplier alias "+i);
                if(slot.body!=null){
                    if(r.fast && slot.hot)require(supplier.getClass()==r.wrapper,"expected wrapper "+i);
                    else require(supplier.getClass().isHidden() && supplier.getClass().getNestHost()==r.caller,
                            "expected original indy "+i);
                }else require(supplier.getClass().getNestHost()==CheckResourceful.class,"spawn egg rewritten");
                r.order.add(id);
                r.suppliers.add(supplier);
                if(r.mode==Mode.FAIL_REGISTER && i==13)throw r.failure;
                if(r.mode==Mode.EARLY && i==7)require("7/0".equals(supplier.get()),"immediate request");
            }else require(supplier==r.suppliers.getLast() && id.equals(r.order.getLast()),"changed forwarding");
            r.path.add(r.values.indexOf(this));
            r.depth++;
            Object result=next==null?new Object():next.register(id,supplier);
            if(--r.depth==0)r.holders.add(result);
            return result;
        }
    }

    private static ModuleReference module(String name,Map<String,byte[]> files,String... requires){
        var packages=new HashSet<String>();
        for(String path:files.keySet())packages.add(dotted(path.substring(0,path.lastIndexOf('/'))));
        var descriptor=ModuleDescriptor.newModule(name);
        packages.forEach(descriptor::exports);
        for(String dependency:requires)descriptor.requires(dependency);
        return new ModuleReference(descriptor.build(),URI.create("memory:/"+name)){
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
    private static byte[] resource(String path)throws IOException{
        try(var in=CheckResourceful.class.getResourceAsStream("/"+path)){
            return Objects.requireNonNull(in,"missing "+path).readAllBytes();
        }
    }
    private static void install(Run r,byte[] code)throws Exception{
        String root=r.mode==Mode.OTHER_ROOT?ROOT+"Alternate":ROOT;
        String child=r.mode==Mode.OTHER_CHILD?CHILD+"Alternate":CHILD;
        String caller=r.mode==Mode.OTHER_CALLER?"alternate.caller":r.plan.owner.startsWith(AD)?"ad_astra":"handcrafted";
        String api=r.mode==Mode.OTHER_LIBRARY?"alternate.library":"resourcefullib";
        String impl=r.mode==Mode.OTHER_MODULE?"alternate.provider":api;
        var refs=new HashMap<String,ModuleReference>();
        var providers=new HashMap<String,byte[]>();
        providers.put(API+".class",api());
        providers.put(FACADE+".class",facade());
        providers.put(child+".class",impl(child,true));
        if(r.mode==Mode.OTHER_MODULE)
            refs.put(impl,module(impl,Map.of(root+".class",impl(root,false)),api,"neoforge"));
        else providers.put(root+".class",impl(root,false));
        refs.put(api,module(api,providers,"neoforge"));
        var helpers=new HashMap<String,byte[]>();
        for(String simple:List.of("Options","Stats","RegistrySupplier","ResourcefulGuard")){
            String path="dev/fastdfu/"+simple+".class";
            helpers.put(path,resource(path));
        }
        refs.put(FAST,module(FAST,helpers));
        refs.put("neoforge",module("neoforge",Map.of(
                DEFERRED+".class",deferred(DEFERRED,"java/lang/Object"),
                DEFERRED+"Alternate.class",deferred(DEFERRED+"Alternate",DEFERRED))));
        refs.put(caller,module(caller,Map.of(r.plan.owner+".class",code),api,FAST));
        ModuleFinder finder=new ModuleFinder(){
            public Optional<ModuleReference> find(String n){return Optional.ofNullable(refs.get(n));}
            public Set<ModuleReference> findAll(){return Set.copyOf(refs.values());}
        };
        ModuleLayer boot=ModuleLayer.boot();
        var cfg=boot.configuration().resolve(finder,ModuleFinder.of(),refs.keySet());
        var blocker=new ClassLoader(CheckResourceful.class.getClassLoader()){
            @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException{
                if(name.startsWith("earth.terrarium.") || name.startsWith("com.teamresourceful.")
                        || name.startsWith("net.minecraft.") || name.startsWith("net.neoforged.")
                        || name.startsWith("dev.fastdfu.") && !name.startsWith("dev.fastdfu.transform."))
                    throw new ClassNotFoundException("fixture isolation "+name);
                return super.loadClass(name,resolve);
            }
        };
        var ctrl=r.mode==Mode.SPLIT_LOADERS?ModuleLayer.defineModulesWithManyLoaders(cfg,List.of(boot),blocker)
                :ModuleLayer.defineModulesWithOneLoader(cfg,List.of(boot),blocker);
        var layer=ctrl.layer();
        var fast=layer.findModule(FAST).orElseThrow();
        for(var m:layer.modules()){
            ctrl.addReads(m,CheckResourceful.class.getModule());
            if(r.mode!=Mode.CLOSED && m.getName().equals(api))
                for(String p:m.getPackages())ctrl.addOpens(m,p,fast);
        }
        r.root=Class.forName(dotted(root),false,layer.findLoader(impl));
        r.child=Class.forName(dotted(child),false,layer.findLoader(api));
        r.delegate=Class.forName(dotted(DEFERRED)+(r.mode==Mode.SUBTYPE?"Alternate":""),false,layer.findLoader("neoforge"));
        r.wrapper=Class.forName("dev.fastdfu.RegistrySupplier",false,layer.findLoader(FAST));
        r.caller=Class.forName(dotted(r.plan.owner),false,layer.findLoader(caller));
        require(r.wrapper.getModule()==fast && r.caller.getModule().getLayer()==layer,"fixture isolation");
        require((r.caller.getClassLoader()==r.root.getClassLoader())==(r.mode!=Mode.SPLIT_LOADERS),"loader topology");
        require((r.root.getModule()==r.child.getModule())==(r.mode!=Mode.OTHER_MODULE),"module topology");
    }

    private record Result(List<String> order,List<Integer> path,List<Integer> calls,String error){}
    private static Result run(Plan p,byte[] code,Mode mode,boolean patched)throws Exception{
        var r=new Run(p,mode,patched);active=r;
        install(r,code);
        try{
            Class.forName(dotted(p.owner),true,r.caller.getClassLoader());
            require(mode!=Mode.FAIL_REGISTER && mode!=Mode.NULL_RECEIVER,"error suppressed");
        }catch(ExceptionInInitializerError failed){
            Throwable cause=failed.getCause();
            if(mode==Mode.FAIL_REGISTER)require(cause==r.failure && r.order.size()==14,"changed exception");
            else if(mode==Mode.NULL_RECEIVER)
                require(cause instanceof NullPointerException && p.slots.get(r.order.size()).receiver==p.leaf,"null receiver");
            else throw failed;
            require(r.calls.isEmpty(),"supplier invoked before failing registration");
            return new Result(r.order,r.path,r.calls,cause.getClass().getName());
        }
        require(r.order.size()==p.slots.size() && r.distinct.size()==p.slots.size(),"registration count");
        require(r.calls.equals(mode==Mode.EARLY?List.of(7):List.of()),"eager supplier");
        for(int i=0;i<p.graph.size();i++)
            require(r.caller.getField(p.graph.get(i).field).get(null)==r.values.get(i),"receiver field "+i);
        for(int i=0;i<p.slots.size();i++)
            require(r.caller.getField(p.slots.get(i).field).get(null)==r.holders.get(i),"holder field "+i);
        for(int pass=0;pass<2;pass++)for(int i=p.slots.size()-1;i>=0;i--){
            var supplier=r.suppliers.get(i);
            int old=r.counts[i];
            if(i==r.last){
                try{supplier.get();throw new AssertionError("suppressed failure");}
                catch(IllegalArgumentException expected){require(expected==r.failure,"exception identity");}
            }else require(Objects.equals(supplier.get(),i==r.last-1?null:i+"/"+old),"value "+i);
            require(r.counts[i]==old+1,"extra invocation or memoization "+i);
        }
        return new Result(r.order,r.path,r.calls,"");
    }

    private static List<AbstractInsnNode> init(ClassNode c){return executable(method(c,"<clinit>"));}
    private static void negatives(byte[] raw,Plan p){
        int i=p.hot.getFirst().offset;
        reject(raw,c->c.name+="Alias");
        reject(raw,c->c.fields.getFirst().access&=~ACC_FINAL);
        reject(raw,c->method(c,"<clinit>").instructions.insert(new InsnNode(NOP)));
        reject(raw,c->((MethodInsnNode)init(c).get(2)).owner+="$Alias");
        reject(raw,c->((MethodInsnNode)init(c).get(i+3)).name="registerHolder");
        reject(raw,c->((MethodInsnNode)init(c).get(i+3)).owner+="$Alias");
        reject(raw,c->((InvokeDynamicInsnNode)init(c).get(i+2)).desc="(I)"+SUP);
        reject(raw,c->((LdcInsnNode)init(c).get(i+1)).cst="other_id");
        reject(raw,c->{
            var ops=init(c);
            var getter=(FieldInsnNode)ops.get(i);
            getter.name=p.graph.getFirst().field.equals(getter.name)?p.graph.getLast().field:p.graph.getFirst().field;
        });
        reject(raw,c->{
            var ops=init(c);
            var first=(FieldInsnNode)ops.get(i+4);var second=(FieldInsnNode)ops.get(i+9);
            String temp=first.name;first.name=second.name;second.name=temp;
        });
        reject(raw,c->{
            var ops=init(c);
            var x=(InvokeDynamicInsnNode)ops.get(i+2);var y=(InvokeDynamicInsnNode)ops.get(i+7);
            Object[] args=x.bsmArgs;x.bsmArgs=y.bsmArgs;y.bsmArgs=args;
        });
        reject(raw,c->{
            var ops=init(c);
            var x=(InvokeDynamicInsnNode)ops.get(i+2);var y=(InvokeDynamicInsnNode)ops.get(i+7);
            x.bsmArgs=y.bsmArgs;
        });
        reject(raw,c->{
            var ops=init(c);
            int second=(p.firstChild==2?13:4)+3;
            ((FieldInsnNode)ops.get(second)).name=p.graph.get(p.firstChild).field;
        });
        reject(raw,c->{
            var h=p.hot.getFirst().body;
            method(c,h.getName()).instructions.insert(new InsnNode(NOP));
        });
    }
    public static void main(String[] args)throws Exception{
        if(args[0].equals("unavailable")){
            for(String owner:TARGETS.keySet()){
                require(!FactoryPatch.available(dotted(owner)),"unverified "+owner);
                if(CheckResourceful.class.getResource("/"+owner+".class")!=null)
                    reject(resource(owner+".class"),c->{});
            }
            System.out.println("Resourceful Lib targets unavailable as expected");return;
        }
        for(String name:List.of(API,FACADE,ROOT,CHILD,BASE+"RegistryEntries",BASE+"RegistryEntry",
                BASE+"neoforge/ResourcefulRegistriesImpl",BASE+"neoforge/NeoForgeRegistryEntry",DEFERRED)){
            require(ResourcefulFactory.conflicts(name) && ResourcefulFactory.conflicts(dotted(name)),"conflict "+name);
            require(!ResourcefulFactory.conflicts(name+"Other"),"overbroad conflict");
        }
        int total=0,pairs=0;
        for(String owner:new TreeSet<>(TARGETS.keySet())){
            require(FactoryPatch.available(dotted(owner)),"missing or changed pins "+owner);
            byte[] raw=resource(owner+".class");
            String jar=owner.startsWith(AD)?"adastra-1.21.1-1.16.26-neoforge.jar":"handcrafted-neoforge-1.21.1-4.0.3.jar";
            try(var zip=new ZipFile(Path.of(args[0],jar).toFile());
                    var in=zip.getInputStream(Objects.requireNonNull(zip.getEntry(owner+".class")))){
                require(Arrays.equals(raw,in.readAllBytes()),"wrong classpath asset "+owner);
            }
            var source=parse(raw);var changed=parse(raw);var p=plan(source);
            negatives(raw,p);
            int n=FactoryPatch.apply(changed);
            verifyEdits(source,changed,n);
            reject(bytes(changed),c->{});
            byte[] vanilla=shell(source,p),candidate=shell(changed,p);
            int modes=0;
            for(var mode:Mode.values()){
                if(mode==Mode.SHARED_DELEGATE && p.firstChild!=2)continue;
                try{
                    var a=run(p,vanilla,mode,false);
                    var b=run(p,candidate,mode,true);
                    require(a.equals(b),"different order, parent path, invocation log or failure");
                }catch(Throwable failed){
                    throw new AssertionError(owner+" "+mode,failed);
                }finally{active=null;}
                pairs++;modes++;
            }
            System.out.println(owner+" sites="+n+" providers="+p.graph.size()+" pairs="+modes+" mismatches=0");
            total+=n;
        }
        require(total==1278 && pairs==57,"coverage");
        System.out.println("sites="+total+" pairs="+pairs+" rejected=60 early_tab=1 spawn_eggs=12"
                +" original_indy=ok aliases=ok module=ok loader=ok closed=ok lazy=ok order=ok calls=ok holders=ok");
    }
}
