package dev.fastdfu.transform;

import com.google.common.collect.ImmutableList;
import dev.fastdfu.InventoryParts;
import net.minecraft.core.NonNullList;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

import java.lang.invoke.*;
import java.lang.management.ManagementFactory;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import static org.objectweb.asm.Opcodes.*;

/**
 * Extract the real Inventory.getItem into a minimal class of the same name.
 * NonNullList and Guava are real. ItemStack is an inert identity token shared
 * by both loaders. The game, its registries and its event bus never start.
 */
final class CheckInventory extends ClassLoader {
    static final String OWNER="net/minecraft/world/entity/player/Inventory";
    static final String STACK="net/minecraft/world/item/ItemStack";
    static final String LIST="Ljava/util/List;";
    static final String GET="(I)L"+STACK+";";
    static final Object[] tokens=new Object[64];
    static final List<String> trace=new ArrayList<>();
    static int calls,refused,fast,slow;
    static volatile Object sink;
    static void check(boolean value,String msg){if(!value)throw new AssertionError(msg);}
    CheckInventory(ClassLoader parent){super(parent);}
    Class<?> define(ClassWriter c){byte[] raw=c.toByteArray();return defineClass(null,raw,0,raw.length);}
    void tokens()throws Exception{
        ClassWriter c=new ClassWriter(0);
        c.visit(V21,ACC_PUBLIC|ACC_SUPER,STACK,null,"java/lang/Object",null);
        c.visitField(ACC_PUBLIC|ACC_STATIC,"EMPTY","L"+STACK+";",null,null).visitEnd();
        var init=c.visitMethod(ACC_PUBLIC,"<init>","()V",null,null);
        init.visitCode();init.visitVarInsn(ALOAD,0);
        init.visitMethodInsn(INVOKESPECIAL,"java/lang/Object","<init>","()V",false);
        init.visitInsn(RETURN);init.visitMaxs(1,1);init.visitEnd();c.visitEnd();
        Class<?> type=define(c);
        for(int i=0;i<tokens.length;i++)tokens[i]=type.getConstructor().newInstance();
        type.getField("EMPTY").set(null,tokens[0]);
    }
    static ClassNode read(int flags)throws Exception{
        try(var in=CheckInventory.class.getResourceAsStream("/"+OWNER+".class")){
            var c=new ClassNode();new ClassReader(in).accept(c,flags);return c;
        }
    }
    static MethodNode lookup(ClassNode c){
        return c.methods.stream().filter(m->m.name.equals("getItem")&&m.desc.equals(GET)).findFirst().orElseThrow();
    }
    static byte[] encoded(ClassNode c){
        var out=new ClassWriter(0);c.accept(out);return out.toByteArray();
    }
    static void reject(int flags,Consumer<ClassNode> edit)throws Exception{
        var c=read(flags);edit.accept(c);var before=encoded(c);
        try{InventoryPatch.apply(c);throw new AssertionError("Unsupported input accepted");}
        catch(IllegalStateException expected){check(Arrays.equals(before,encoded(c)),"Partial transformation");refused++;}
    }
    static void negative(int flags)throws Exception{
        reject(flags,c->c.name+="$Other");
        reject(flags,c->c.version=V20);
        reject(flags,c->c.methods.remove(lookup(c)));
        reject(flags,c->c.methods.add(lookup(c)));
        reject(flags,c->lookup(c).access|=ACC_SYNCHRONIZED);
        reject(flags,c->lookup(c).maxStack=1);
        reject(flags,c->lookup(c).maxLocals=4);
        reject(flags|ClassReader.SKIP_FRAMES,c->{});
        reject(flags,c->{
            // Split vanilla's append [List, Iterator] after ASTORE 2. This is a
            // valid frame layout with exactly the same executable instructions.
            var list=lookup(c).instructions;
            var store=Arrays.stream(list.toArray()).filter(i->i.getOpcode()==ASTORE).findFirst().orElseThrow();
            check(((VarInsnNode)store).var==2,"Missing list store");
            var original=(FrameNode)Arrays.stream(list.toArray()).filter(i->i instanceof FrameNode).findFirst().orElseThrow();
            if(flags==0){
                check(original.type==F_APPEND && original.local.equals(List.of("java/util/List","java/util/Iterator")),
                        "Unexpected original frame");
                original.local.remove(0);
                list.insert(store,new FrameNode(F_APPEND,1,new Object[]{"java/util/List"},0,null));
            }else{
                list.insert(store,new FrameNode(F_NEW,3,new Object[]{OWNER,INTEGER,"java/util/List"},0,null));
            }
        });
        var mixed=read(flags);
        var body=lookup(mixed);
        var frame=(FrameNode)Arrays.stream(body.instructions.toArray()).filter(i->i instanceof FrameNode).findFirst().orElseThrow();
        frame.type=frame.type==F_NEW?F_FULL:F_NEW;
        var sequence=body.instructions.toArray();
        try{InventoryPatch.apply(mixed);throw new AssertionError("Mixed frame types accepted");}
        catch(IllegalStateException expected){check(Arrays.equals(sequence,body.instructions.toArray()),"Mixed frames modified");refused++;}
        reject(flags,c->c.fields.removeIf(f->f.name.equals("compartments")));
        reject(flags,c->c.fields.stream().filter(f->f.name.equals("compartments")).forEach(f->f.access|=ACC_STATIC));
        reject(flags,c->c.fields.stream().filter(f->f.name.equals("compartments")).forEach(f->f.desc="Ljava/util/Set;"));
        int n=(int)Arrays.stream(lookup(read(flags)).instructions.toArray()).filter(a->a.getOpcode()>=0).count();
        for(int i=0;i<n;i++){
            int index=i;
            reject(flags,c->{var m=lookup(c);
                var op=Arrays.stream(m.instructions.toArray()).filter(a->a.getOpcode()>=0).skip(index).findFirst().orElseThrow();
                m.instructions.insertBefore(op,new InsnNode(NOP));});
        }
    }
    record Inv(Class<?> type,MethodHandle method){
        MethodHandle bind(List<?> parts)throws Exception{return method.bindTo(type.getConstructor(List.class).newInstance(parts));}
    }
    Inv fixture(int flags,boolean patch)throws Exception{
        var all=read(flags);
        if(patch){
            // Unrelated methods may have other mixins.
            all.methods.stream().filter(m->m.name.equals("tick")).forEach(m->m.instructions.insert(new InsnNode(NOP)));
            InventoryPatch.apply(all);
            var before=encoded(all);
            try{InventoryPatch.apply(all);throw new AssertionError("Duplicate accepted");}
            catch(IllegalStateException expected){check(Arrays.equals(before,encoded(all)),"Duplicate modified");refused++;}
        }
        var c=new ClassWriter(0);
        c.visit(V21,ACC_PUBLIC|ACC_SUPER,OWNER,null,"java/lang/Object",null);
        c.visitField(ACC_PRIVATE|ACC_FINAL,"compartments",LIST,null,null).visitEnd();
        var init=c.visitMethod(ACC_PUBLIC,"<init>","("+LIST+")V",null,null);
        init.visitCode();init.visitVarInsn(ALOAD,0);
        init.visitMethodInsn(INVOKESPECIAL,"java/lang/Object","<init>","()V",false);
        init.visitVarInsn(ALOAD,0);init.visitVarInsn(ALOAD,1);
        init.visitFieldInsn(PUTFIELD,OWNER,"compartments",LIST);
        init.visitInsn(RETURN);init.visitMaxs(2,2);init.visitEnd();
        lookup(all).accept(c);
        c.visitEnd();
        var type=define(c);
        var mh=MethodHandles.publicLookup().unreflect(type.getMethod("getItem",int.class))
                .asType(MethodType.methodType(Object.class,Object.class,int.class));
        return new Inv(type,mh);
    }
    static final class Observed extends NonNullList<Object>{
        final int id,mode;
        int calls;
        Observed(int id,int size,int mode){
            super(new ArrayList<>(Collections.nCopies(size,tokens[id+1])),null);
            this.id=id;this.mode=mode;
        }
        @Override public int size(){
            trace.add("s"+id);
            if(mode==1&&++calls==2)return super.size()+1;
            if(mode==2&&++calls==2)throw new ArithmeticException("size");
            if(mode==3&&++calls==2)return Integer.MIN_VALUE;
            return super.size();
        }
        @Override public Object get(int slot){
            trace.add("g"+id+"="+slot);
            if(mode==4)throw new IllegalStateException("get");
            if(mode==5)return "bad";
            if(mode==6)return null;
            return super.get(slot);
        }
    }
    static final class Odd extends AbstractList<Object>{
        final boolean fail;
        Odd(boolean fail){this.fail=fail;}
        public int size(){throw new AssertionError("Unexpected size");}
        public Object get(int i){throw new AssertionError("Unexpected index");}
        public Iterator<Object> iterator(){
            trace.add("iter");
            if(fail)throw new IllegalArgumentException("iter");
            return List.<Object>of(new Observed(2,3,1),new Observed(1,4,0)).iterator();
        }
    }
    record Outcome(Object result,Class<?> error,String message,List<String> trace){}
    static Outcome invoke(Inv inv,Supplier<List<?>> supplier,int index)throws Throwable{
        List<?> parts=supplier.get();
        var m=inv.bind(parts);
        trace.clear();
        try{return new Outcome((Object)m.invokeExact(index),null,null,List.copyOf(trace));}
        catch(RuntimeException ex){return new Outcome(null,ex.getClass(),ex.getMessage(),List.copyOf(trace));}
    }
    static void test(Inv a,Inv b,Supplier<List<?>> parts,int index)throws Throwable{
        var x=invoke(a,parts,index);
        var y=invoke(b,parts,index);
        if(!x.equals(y))throw new AssertionError("index="+index+" "+x+" vs "+y);
        if(InventoryParts.indexed(parts.get()))fast++;else slow++;
        calls++;
    }
    static void exercise(Inv a,Inv b)throws Throwable{
        for(int index:new int[]{-1,-30,Integer.MIN_VALUE,0,1,2,3,5,7,10,20,35,36,37,39,40,41,42,43,100,Integer.MAX_VALUE}){
            test(a,b,()->null,index);
            test(a,b,()->new Odd(false),index);
            test(a,b,()->new Odd(true),index);
            test(a,b,()->List.of(new Observed(0,5,0)),index);
            test(a,b,()->ImmutableList.of(),index);
            test(a,b,()->ImmutableList.of(new Observed(1,4,0)),index);
            test(a,b,()->ImmutableList.of(new Observed(0,1,0),"bad"),index);
            test(a,b,()->ImmutableList.of(new Observed(0,1,0),new Observed(1,1,0)).reverse(),index);
            test(a,b,()->Arrays.asList(new Observed(1,4,0),null),index);
            for(int mode=0;mode<=6;mode++){
                int f=mode;
                for(int n:new int[]{0,1,3,9,36})
                    test(a,b,()->ImmutableList.of(new Observed(0,n,f),new Observed(1,4,f),new Observed(2,1,f)),index);
            }
        }
        var r=new Random(413);
        for(int i=0;i<300;i++){
            int[] sizes=r.ints(r.nextInt(10),0,18).toArray();
            test(a,b,()->{var parts=ImmutableList.builder();for(int j=0;j<sizes.length;j++)parts.add(new Observed(j,sizes[j],0));return parts.build();},r.nextInt(100)-5);
        }
        var inner=NonNullList.create();
        List<?> moving=ImmutableList.of(inner,new Observed(1,2,0),new Observed(2,1,0));
        for(int n=0;n<16;n++){
            for(int i=0;i<19;i++)test(a,b,()->moving,i);
            inner.add(tokens[n+1]);
        }
        inner.clear();
        test(a,b,()->moving,0);
    }
    static final com.sun.management.ThreadMXBean BEAN=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    static void measure(MethodHandle h,String version,int cycle,int n)throws Throwable{
        Object result=tokens[0];int sum=0;
        long bytes=BEAN.getCurrentThreadAllocatedBytes(),start=System.nanoTime();
        for(int i=0;i<n;i++){
            result=(Object)h.invokeExact(i%41);
            if(result==tokens[1])sum++;
        }
        long wall=System.nanoTime()-start;
        bytes=BEAN.getCurrentThreadAllocatedBytes()-bytes;
        sink=result;
        check(sum==n/41*36,"Unexpected item");
        if(cycle>=0)System.out.printf(Locale.ROOT,"cycle=%d version=%s calls=%d bytes_per_call=%.3f wall_ms=%.3f%n",
                cycle,version,n,(double)bytes/n,wall/1e6);
    }
    static void benchmark(Inv a,Inv b)throws Throwable{
        var parts=ImmutableList.of(NonNullList.withSize(36,tokens[1]),NonNullList.withSize(4,tokens[2]),NonNullList.withSize(1,tokens[3]));
        var baseline=a.bind(parts);var candidate=b.bind(parts);
        for(int i=-4;i<4;i++){
            var n=i<0?41000:205000;
            if(i%2==0){measure(baseline,"baseline",i,n);measure(candidate,"candidate",i,n);}
            else{measure(candidate,"candidate",i,n);measure(baseline,"baseline",i,n);}
        }
    }
    static void loaderChecks()throws Exception{
        URL guava=ImmutableList.class.getProtectionDomain().getCodeSource().getLocation();
        URL helpers=InventoryParts.class.getProtectionDomain().getCodeSource().getLocation();
        Object regular=ImmutableList.of(0,1,2);
        try(var loader=new URLClassLoader(new URL[]{guava},null)){
            var lists=loader.loadClass(ImmutableList.class.getName());
            Object sameName=lists.getMethod("of",Object.class,Object.class,Object.class).invoke(null,0,1,2);
            check(sameName.getClass()!=regular.getClass()&&sameName.getClass().getName().equals(regular.getClass().getName()),
                  "Foreign Guava test");
            check(!InventoryParts.indexed(sameName),"Foreign container accepted");
        }
        try(var loader=new URLClassLoader(new URL[]{helpers},null)){
            var type=loader.loadClass(InventoryParts.class.getName());
            check(Boolean.FALSE.equals(type.getMethod("indexed",Object.class).invoke(null,regular)),
                  "Missing Guava accepted");
        }
        try(var loader=new URLClassLoader(new URL[]{helpers,guava},null){
            @Override public URL getResource(String key){
                if(key.endsWith("RegularImmutableList.class"))return super.getResource("com/google/common/collect/ImmutableList.class");
                return super.getResource(key);
            }
        }){
            var lists=loader.loadClass(ImmutableList.class.getName());
            var type=loader.loadClass(InventoryParts.class.getName());
            Object sameName=lists.getMethod("of",Object.class,Object.class,Object.class).invoke(null,0,1,2);
            check(Boolean.FALSE.equals(type.getMethod("indexed",Object.class).invoke(null,sameName)),
                  "Different Guava resource accepted");
        }
    }
    public static void main(String[] args)throws Throwable{
        check(InventoryParts.indexed(ImmutableList.of(1,2,3)),"Guava guard");
        check(!InventoryParts.indexed(new Odd(false))&&!InventoryParts.indexed(null),"Unknown list accepted");
        loaderChecks();
        var loader=new CheckInventory(CheckInventory.class.getClassLoader());
        loader.tokens();
        for(int flags:new int[]{0,ClassReader.EXPAND_FRAMES}){
            var a=new CheckInventory(loader).fixture(flags,false);
            var b=new CheckInventory(loader).fixture(flags,true);
            negative(flags);
            exercise(a,b);
            if(flags==0&&args.length>0)benchmark(a,b);
        }
        System.out.printf("jdk=%d readers=2 loader_cases=3 comparisons=%d eligible=%d fallback=%d rejected=%d mismatches=0%n",
                Runtime.version().feature(),calls,fast,slow,refused);
    }
}
