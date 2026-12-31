package dev.fastdfu.transform;

import java.lang.reflect.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;
import java.util.zip.ZipFile;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;
import local.rules.RuleTree;
import static org.objectweb.asm.Opcodes.*;

/**
 * A private test harness. Keep register/put/duplicate handling and the actual TF
 * supplier dispatch bodies. Only substitute the game data classes, fields and executor.
 * Never start Minecraft, load the original mod, or initialize a real registry.
 */
public final class CheckRuleWrite {
    static final String GR="net/minecraft/world/level/GameRules", TF="twilightforest/init/TFGameRules";
    static final String BASE="dev/fastdfu/transform/CheckRuleWrite";
    static final String T="GAME_RULE_TYPES", MAP="Ljava/util/Map;";
    static final String PUT="(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
    static final String HELPER="dev/fastdfu/RuleWrites";
    static final String[] KEYS={"tfEnforcedProgression","playersTfPortalDefaultDelay","playersTfPortalCreativeDelay"};
    static final String SRG="97F8F91B475095519CD3441D98D79585CB3A771FCC82BC7C8D5554E62CB34570";
    static final String MERGED="1DCF80F62206663E1587D5A7403AF0F5D115527158305F12A78FD8FF3F9E6045";
    static final String TFHASH="91E1309528FC4F99D75966306F93D0D8B022666B995D2A96EA641802A4EB8F82";
    static int changed,rejected,duplicateTests,races,oldSurvivors,newSurvivors,stressPuts;
    static void fail(String why){throw new AssertionError(why);}
    static void require(boolean ok,String why){if(!ok)fail(why);}

    static byte[] raw(String file,String owner,String expected)throws Exception{
        try(var z=new ZipFile(file)){
            var entry=z.getEntry(owner+".class");
            require(entry!=null&&entry.getSize()>0&&entry.getSize()<100000,"fixture");
            try(var in=z.getInputStream(entry)){
                byte[] content=in.readNBytes(100001);
                String got=HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
                require(expected.equals(got),"fixture hash");
                return content;
            }
        }
    }
    static ClassNode read(byte[] bytes){
        var node=new ClassNode();
        new ClassReader(bytes).accept(node,0);
        return node;
    }
    static byte[] signature(ClassNode node){
        var w=new ClassWriter(0);
        node.accept(w);
        return w.toByteArray();
    }
    static MethodNode find(ClassNode node,String name){
        return node.methods.stream().filter(m->name.equals(m.name)).findFirst().orElseThrow();
    }
    static FieldNode types(ClassNode node){
        return node.fields.stream().filter(f->f.name.equals(T)).findFirst().orElseThrow();
    }
    static MethodInsnNode put(ClassNode node){
        MethodInsnNode only=null;
        for(var i:find(node,"register").instructions){
            if(i instanceof MethodInsnNode m&&m.name.equals("put")){
                require(only==null,"multiple puts");
                only=m;
            }
        }
        return Objects.requireNonNull(only);
    }
    static FieldInsnNode initStore(ClassNode n){
        for(var i:find(n,"<clinit>").instructions)
            if(i instanceof FieldInsnNode f&&f.getOpcode()==PUTSTATIC&&f.name.equals(T))return f;
        throw new AssertionError("clinit");
    }
    static AbstractInsnNode before(AbstractInsnNode n){
        do{n=n.getPrevious();}while(n!=null&&n.getOpcode()<0);
        return n;
    }
    static void reject(ClassNode node){
        byte[] start=signature(node);
        try {RuleWritePatch.apply(node);fail("accepted altered input");}
        catch(IllegalStateException expected){}
        require(Arrays.equals(signature(node),start),"rejection changed tree");
        rejected++;
    }
    static ClassNode transform(byte[] bytes,boolean forcePublic){
        var node=read(bytes);
        var reg=find(node,"register");
        if(forcePublic)reg.access=ACC_PUBLIC|ACC_STATIC;
        var expected=signature(node);
        var first=put(node);
        require(first.owner.equals("java/util/Map")&&first.desc.equals(PUT)&&first.getOpcode()==INVOKEINTERFACE&&first.itf,"original");
        RuleWritePatch.apply(node);
        var target=put(node);
        require(target.getOpcode()==INVOKESTATIC&&!target.itf&&target.owner.equals(HELPER)
                &&target.desc.equals("("+MAP+PUT.substring(1)),"rewritten");
        reg.instructions.set(target,first);
        require(Arrays.equals(signature(node),expected),"changed more than one instruction");
        reg.instructions.set(first,target);
        reject(node);
        changed++;
        return node;
    }
    static void rejectVariants(byte[] bytes){
        var n=read(bytes); n.name+="Other";reject(n);
        n=read(bytes);n.version=V17;reject(n);
        n=read(bytes);n.access=ACC_PUBLIC|ACC_ABSTRACT|ACC_INTERFACE;reject(n);
        n=read(bytes);types(n).access&=~ACC_FINAL;reject(n);
        n=read(bytes);types(n).access&=~ACC_STATIC;reject(n);
        n=read(bytes);types(n).desc="Ljava/util/TreeMap;";reject(n);
        n=read(bytes);n.fields.remove(types(n));reject(n);
        n=read(bytes);n.fields.add(types(n));reject(n);
        n=read(bytes);find(n,"register").name="other";reject(n);
        n=read(bytes);find(n,"register").access|=ACC_SYNCHRONIZED;reject(n);
        n=read(bytes);find(n,"register").desc="()V";reject(n);
        n=read(bytes);n.methods.add(find(n,"register"));reject(n);
        n=read(bytes);find(n,"register").instructions.insert(new InsnNode(NOP));reject(n);
        n=read(bytes);put(n).name="putIfAbsent";reject(n);
        n=read(bytes);put(n).owner="custom/Registry";reject(n);
        n=read(bytes);put(n).itf=false;reject(n);
        n=read(bytes);initStore(n).owner="custom/Registry";reject(n);
        n=read(bytes);((MethodInsnNode)before(initStore(n))).name="newOther";reject(n);
        n=read(bytes);find(n,"register").instructions.insert(new FieldInsnNode(PUTSTATIC,GR,T,MAP));reject(n);
        n=read(bytes);((MethodInsnNode)before(before(initStore(n)))).name="other";reject(n);
        n=read(bytes);((MethodInsnNode)before(before(initStore(n)))).itf=false;reject(n);
        n=read(bytes);((MethodInsnNode)before(before(initStore(n)))).owner="custom/Comparator";reject(n);
        n=read(bytes);var fn=(InvokeDynamicInsnNode)before(before(before(initStore(n))));
        fn.bsmArgs[1]=new Handle(H_INVOKESTATIC,GR,"other","(L"+GR+"$Key;)Ljava/lang/String;",false);reject(n);
        n=read(bytes);find(n,"lambda$static$0").instructions.insert(new InsnNode(NOP));reject(n);
        n=read(bytes);find(n,"lambda$static$0").desc="(Ljava/lang/Object;)Ljava/lang/String;";reject(n);
        n=read(bytes);var r=find(n,"register");
        var at=new LabelNode();var end=new LabelNode();var handler=new LabelNode();
        r.instructions.insert(at);r.instructions.add(end);r.instructions.add(handler);r.instructions.add(new InsnNode(ATHROW));
        r.tryCatchBlocks.add(new TryCatchBlockNode(at,end,handler,"java/lang/Throwable"));reject(n);
    }

    public static final class Category {}
    public static final class Type {}
    public static final class Key {
        final String id;
        final Category cat;
        public Key(String id,Category cat){this.id=id;this.cat=cat;}
        @Override public int hashCode(){return id.hashCode();}
        @Override public boolean equals(Object o){return o instanceof Key k&&id.equals(k.id);}
    }
    public static final class Workers {
        static volatile ExecutorService exec;
        public static ExecutorService backgroundExecutor(){return Objects.requireNonNull(exec);}
    }
    static final class Loader extends ClassLoader {
        Loader(){super(CheckRuleWrite.class.getClassLoader());}
        Class<?> define(byte[] bytes){return defineClass(null,bytes,0,bytes.length);}
    }
    static Class<?> fixture(ClassNode from,boolean tf,Loader loader) {
        String game=BASE+"FixtureGame",forest=BASE+"FixtureForest";
        var mapping=Map.of(GR,game,GR+"$Key",BASE+"$Key",GR+"$Category",BASE+"$Category",
                GR+"$Type",BASE+"$Type",TF,forest,"net/minecraft/Util",BASE+"$Workers");
        var selected=new ClassNode();
        selected.visit(V21,ACC_PUBLIC|ACC_SUPER,from.name,null,"java/lang/Object",null);
        selected.visitField(ACC_PUBLIC|ACC_STATIC,tf?"GAME_RULES":T,tf?"Ljava/util/Set;":MAP,null,null).visitEnd();
        int count=0;
        for(var method:from.methods) {
            if(!method.name.equals("register")&&!(tf&&method.name.startsWith("lambda$register$")))continue;
            if(method.name.equals("register"))method.access=ACC_PUBLIC|ACC_STATIC;
            selected.methods.add(method);
            count++;
        }
        require(count==(tf?4:1),"copied bodies");
        var w=new ClassWriter(0);
        selected.accept(new ClassRemapper(w,new SimpleRemapper(mapping)));
        return loader.define(w.toByteArray());
    }
    static final class Subject {
        final Class<?> game,forest;
        final Method add,defer,dispatch;
        final java.lang.reflect.Field table,all;
        final boolean fast;
        Subject(byte[] gameCode,byte[] forestCode,boolean fast)throws Exception{
            this.fast=fast;
            var loader=new Loader();
            game=fixture(fast?transform(gameCode,false):read(gameCode),false,loader);
            forest=fixture(read(forestCode),true,loader);
            add=game.getMethod("register",String.class,Category.class,Type.class);
            defer=forest.getMethod("register",String.class,Category.class,Type.class);
            dispatch=forest.getMethod("register");
            table=game.getField(T);
            all=forest.getField("GAME_RULES");
        }
        void reset(Map<?,?> map)throws Exception{
            table.set(null,map);
            all.set(null,new HashSet<>());
        }
        Key put(String name,Category c,Type type)throws Throwable{
            try{return (Key)add.invoke(null,name,c,type);}
            catch(InvocationTargetException failure){throw failure.getCause();}
        }
        Supplier<?> schedule(String name,Category c,Type type)throws Exception{
            return (Supplier<?>)defer.invoke(null,name,c,type);
        }
    }

    private static final class Marker extends RuntimeException {}
    static class Unknown extends TreeMap<Object,Object>{
        Object key,value,old;
        long calls;
        Thread thread;
        RuntimeException fail;
        @Override public Object put(Object k,Object v){
            require(!Thread.holdsLock(this),"unexpected lock on subtype");
            thread=Thread.currentThread();key=k;value=v;calls++;
            if(fail!=null)throw fail;
            return old;
        }
        @Override public Object get(Object key){throw new AssertionError("get instead of put");}
        @Override public boolean containsKey(Object key){throw new AssertionError("contains instead of put");}
    }
    static String sequential(Subject s)throws Throwable{
        final Thread original=Thread.currentThread();
        var cat=new Category();var newerCat=new Category();
        var a=new Type();var b=new Type();
        final Object[] ref={null};
        final boolean[] writing={true};
        var seen=new AtomicInteger();
        var map=new TreeMap<Key,Type>((l,r)->{
            require(Thread.currentThread()==original,"wrong thread");
            require(!Thread.holdsLock(s.game),"locked GameRules");
            if(writing[0])require(Thread.holdsLock(ref[0])==s.fast,"wrong monitor");
            seen.incrementAndGet();return l.id.compareTo(r.id);
        });
        ref[0]=map;s.reset(map);
        Key first=s.put("same",cat,a);
        require(first.cat==cat&&first.id.equals("same")&&map.firstKey()==first&&map.firstEntry().getValue()==a,"new entry identity");
        String problem;
        try{s.put("same",newerCat,b);throw new AssertionError("duplicate accepted");}
        catch(IllegalStateException duplicate){problem=duplicate.getMessage();}
        require(problem!=null&&problem.contains("same")&&map.size()==1&&map.firstKey()==first
                &&map.firstKey().cat==cat&&map.firstEntry().getValue()==b,"duplicate did not replace value");
        duplicateTests++;
        Key maybe=s.put("other",null,null);
        Key next=s.put("other",cat,a);
        writing[0]=false;
        require(maybe!=next&&maybe.cat==null&&map.firstKey()==maybe&&map.size()==2&&map.get(next)==a&&seen.get()>0,
                "null previous is not a duplicate");
        Unknown unknown=new Unknown();
        s.reset(unknown);
        Key actual=s.put("unknown",cat,a);
        require(actual==unknown.key&&a==unknown.value&&unknown.thread==original&&unknown.calls==1,"subtype bypass");
        unknown.old=new Object();
        try{s.put("bad-old",cat,b);fail("lost old type cast");}
        catch(ClassCastException expected){}
        var boom=new Marker();unknown.fail=boom;
        try{s.put("other",cat,b);fail("subtype failed silently");}
        catch(Marker got){require(boom==got&&unknown.calls==3,"exception identity");}
        var bad=new TreeMap<Key,Type>((l,r)->{throw boom;});
        s.reset(bad);
        try{s.put("bad",cat,b);fail("comparator failed silently");}
        catch(Marker got){require(got==boom&&!Thread.holdsLock(bad),"comparator exception identity");}
        s.reset(new IdentityHashMap<>());
        Key k=s.put("id",cat,a),q=s.put("id",cat,b);
        require(k!=q&&((Map<?,?>)s.table.get(null)).size()==2,"identity map semantics");
        s.reset(Map.of());
        try{s.put("frozen",cat,b);fail("immutable map accepted");}
        catch(UnsupportedOperationException expected){}
        s.reset(null);
        try{s.put("null",cat,b);fail("null map accepted");}
        catch(NullPointerException expected){}
        return problem;
    }

    static final class Calls extends AbstractExecutorService {
        private final CountDownLatch ready=new CountDownLatch(3),go=new CountDownLatch(1),done=new CountDownLatch(3);
        final AtomicReference<Throwable> failure=new AtomicReference<>();
        final Set<Thread> executing=ConcurrentHashMap.newKeySet();
        final Thread owner=Thread.currentThread();
        private final AtomicInteger submitted=new AtomicInteger();
        private final ExecutorService pool=Executors.newFixedThreadPool(3,
                Thread.ofPlatform().daemon().name("rule-check-",0).factory());
        @Override public void execute(Runnable body){
            require(owner==Thread.currentThread()&&submitted.incrementAndGet()<=3,"supplier scheduling");
            pool.execute(()->{
                executing.add(Thread.currentThread());
                ready.countDown();
                try {require(go.await(5,TimeUnit.SECONDS),"dispatch release");body.run();}
                catch(Throwable ex){failure.compareAndSet(null,ex);}
                finally{done.countDown();}
            });
        }
        void joinJobs()throws Exception{
            require(submitted.get()==3&&ready.await(5,TimeUnit.SECONDS),"three worker tasks");
            go.countDown();require(done.await(7,TimeUnit.SECONDS),"worker timeout");
            if(failure.get()!=null)throw new AssertionError(failure.get());
            require(executing.size()==3,"three workers");
        }
        @Override public void shutdown(){pool.shutdown();}
        @Override public List<Runnable> shutdownNow(){return pool.shutdownNow();}
        @Override public boolean isShutdown(){return pool.isShutdown();}
        @Override public boolean isTerminated(){return pool.isTerminated();}
        @Override public boolean awaitTermination(long n,TimeUnit u)throws InterruptedException{
            return pool.awaitTermination(n,u);
        }
    }
    // Deliberate schedule: let all unsynchronized workers pass the empty-root
    // check of TreeMap.put, then release their first comparisons together.
    // This demonstrates a lost insertion; it does not claim to recreate the ATM crash.
    static void threeSuppliers(Subject s,int round)throws Exception{
        var workers=new Calls();
        var meter=new AtomicInteger();
        var lockEntries=new AtomicInteger();
        var crossing=new CyclicBarrier(3);
        var refs=new Object[1];
        var inCompare=ConcurrentHashMap.<Thread>newKeySet();
        var map=new TreeMap<Key,Type>((x,y)->{
            Thread t=Thread.currentThread();
            require(t!=workers.owner&&workers.executing.contains(t),"callback thread");
            inCompare.add(t);
            boolean owned=Thread.holdsLock(refs[0]);
            require(owned==s.fast&&!Thread.holdsLock(s.game),"supplier lock scope");
            if(owned)lockEntries.incrementAndGet();
            meter.incrementAndGet();
            if(!owned&&x==y){
                try{crossing.await(4,TimeUnit.SECONDS);}
                catch(Exception problem){throw new AssertionError(problem);}
            }
            return x.id.compareTo(y.id);
        });
        refs[0]=map;
        s.reset(map);
        Workers.exec=workers;
        try{
            var suppliers=new Supplier<?>[3];
            var categories=new Category[3];var values=new Type[3];
            for(int i=0;i<3;i++){
                categories[i]=new Category();values[i]=new Type();
                suppliers[i]=s.schedule(KEYS[(i+round)%3],categories[i],values[i]);
            }
            require(meter.get()==0,"eager call");
            s.dispatch.invoke(null);
            require(meter.get()==0,"task not deferred");
            workers.joinJobs();
            require(inCompare.equals(workers.executing),"changed worker identity");
            int before=meter.get();
            require(before>=3&&(s.fast?lockEntries.get()==before:lockEntries.get()==0),"wrong comparator");
            Key[] made=new Key[3];
            for(int i=0;i<3;i++){
                var madeKey=(Key)suppliers[i].get();
                require(madeKey==suppliers[i].get()&&madeKey.cat==categories[i]
                        &&madeKey.id.equals(KEYS[(i+round)%3]),"memoized key");
                made[i]=madeKey;
            }
            require(meter.get()==before,"resumed registration");
            Object scan=RuleTree.scan(map);
            require(scan instanceof Object[],"tree shape");
            Object[] elements=(Object[])scan;
            int hits=0;
            for(int x=0;x<elements.length;x+=2){
                int i=0;
                while(i<3&&made[i]!=elements[x])i++;
                require(i<3&&values[i]==elements[x+1],"key/value identity");
                hits++;
            }
            if(s.fast){require(hits==3,"missing guarded registration");newSurvivors+=hits;}
            else{require(hits==1,"negative control schedule");oldSurvivors+=hits;}
            races++;
        }finally{workers.shutdownNow();Workers.exec=null;}
    }
    static void populated(Subject s)throws Throwable{
        require(s.fast,"no unbounded concurrent baseline");
        var ref=new Object[1];
        var map=new TreeMap<Key,Type>((a,b)->{
            require(Thread.holdsLock(ref[0])&&!Thread.holdsLock(s.game),"stress lock scope");
            return a.id.compareTo(b.id);
        });
        ref[0]=map;
        s.reset(map);
        var cat=new Category();
        var expected=new ConcurrentHashMap<String,Object[]>();
        for(int i=0;i<64;i++){
            String id="seed"+i;
            var value=new Type();
            Key key=s.put(id,cat,value);
            expected.put(id,new Object[]{key,value});
        }
        int n=6,width=512;
        var pool=Executors.newFixedThreadPool(n,Thread.ofPlatform().daemon().name("rule-stress-",0).factory());
        try{
            var start=new CyclicBarrier(n);
            var tasks=new ArrayList<Future<?>>();
            for(int i=0;i<n;i++){
                int offset=i;
                tasks.add(pool.submit(()->{
                    start.await(4,TimeUnit.SECONDS);
                    for(int k=0;k<width;k++){
                        String id="rule"+(k*n+offset);
                        var value=new Type();
                        Key key;
                        try{key=s.put(id,cat,value);}catch(Throwable failure){throw new AssertionError(failure);}
                        require(expected.put(id,new Object[]{key,value})==null,"duplicate input");
                    }
                    return null;
                }));
            }
            for(var t:tasks)t.get(10,TimeUnit.SECONDS);
            Object scan=RuleTree.scan(map);
            require(scan instanceof Object[]&&((Object[])scan).length==2*(64+n*width),"stress size");
            var entries=(Object[])scan;
            String last=null;
            for(int i=0;i<entries.length;i+=2){
                var key=(Key)entries[i];
                var e=expected.remove(key.id);
                require((last==null||last.compareTo(key.id)<0)&&e[0]==key&&e[1]==entries[i+1],"stress order or identity");
                last=key.id;
            }
            require(expected.isEmpty(),"lost entry");
            stressPuts+=n*width;
        }finally{pool.shutdownNow();}
    }
    static void duplicateWriters(Subject s)throws Throwable{
        require(s.fast,"no concurrent unguarded duplicates");
        final int count=6;
        final String id="same-concurrent";
        var ref=new Object[1];
        var first=new AtomicReference<Key>();
        var last=new AtomicReference<Type>();
        var active=new ThreadLocal<Type>();
        var map=new TreeMap<Key,Type>((a,b)->{
            require(Thread.holdsLock(ref[0])&&!Thread.holdsLock(s.game),"duplicate lock scope");
            first.compareAndSet(null,a);
            last.set(Objects.requireNonNull(active.get()));
            return a.id.compareTo(b.id);
        });
        ref[0]=map;
        s.reset(map);
        var pool=Executors.newFixedThreadPool(count,Thread.ofPlatform().daemon().name("rule-conflict-",0).factory());
        var accepted=new AtomicReference<Key>();
        var initial=new AtomicReference<Type>();
        var rejected=new AtomicInteger();
        try{
            var start=new CyclicBarrier(count);
            var tasks=new ArrayList<Future<?>>();
            for(int i=0;i<count;i++)tasks.add(pool.submit(()->{
                Type value=new Type();active.set(value);
                start.await(4,TimeUnit.SECONDS);
                try{
                    Key k=s.put(id,new Category(),value);
                    require(accepted.compareAndSet(null,k),"two successful inserts");
                    initial.set(value);
                }catch(IllegalStateException duplicate){
                    require(duplicate.getMessage().contains(id),"wrong duplicate error");
                    rejected.incrementAndGet();
                }catch(Throwable failure){throw new AssertionError(failure);}
                finally{active.remove();}
                return null;
            }));
            for(var task:tasks)task.get(10,TimeUnit.SECONDS);
            Object scan=RuleTree.scan(map);
            require(scan instanceof Object[] e&&e.length==2&&e[0]==first.get()&&e[0]==accepted.get()
                    &&e[1]==last.get()&&e[1]!=initial.get()&&rejected.get()==count-1,
                    "must keep first key and last value even after duplicate errors");
        }finally{pool.shutdownNow();}
    }
    public static void main(String[] args)throws Throwable{
        String mode=args[0];
        byte[] game=raw(args[1],GR,mode.equals("merged")?MERGED:SRG);
        if(!mode.equals("srg")&&!mode.equals("merged")){
            require(!RuleWritePatch.available(),"unexpected availability");
            reject(read(game));
            System.out.println("rule_write="+mode+" unavailable=ok unchanged=ok");return;
        }
        byte[] tf=raw(args[2],TF,TFHASH);
        require(RuleWritePatch.available(),"patch not available");
        transform(game,true);
        rejectVariants(game);
        var old=new Subject(game,tf,false);
        var next=new Subject(game,tf,true);
        require(sequential(old).equals(sequential(next)),"duplicate message");
        for(int r=0;r<6;r++){
            threeSuppliers(old,r);
            threeSuppliers(next,r);
        }
        populated(next);
        duplicateWriters(next);
        System.out.println("rule_write="+mode+" changed="+changed+" rejected="+rejected+" duplicate="+duplicateTests
            +" supplier_runs="+races+" negative_survivors="+oldSurvivors+" guarded_survivors="+newSurvivors
            +" concurrent_unique="+stressPuts+" concurrent_duplicate=5 order=ok identities=ok thread=ok unknown=ok errors=ok");
    }
}
