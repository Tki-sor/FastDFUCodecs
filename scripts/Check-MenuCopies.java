package dev.fastdfu.transform;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.function.Supplier;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Run the real broadcastChanges body against tracing local stand-ins.
 * Compile with the mod jar, ASM core, tree, commons and Guava. Add the game
 * jar last at run time. Its classes are read as resources, never initialized.
 */
final class CheckMenuCopies extends ClassLoader {
    static final String OWNER=MenuCopyPatch.OWNER;
    static final String CALLBACK="org/spongepowered/asm/mixin/injection/callback/CallbackInfo";
    static final String HANDLER="handler$abc001$owo$syncOnSendContentUpdates";
    static final String DESC="(L"+CALLBACK+";)V";
    static int checks,rejected;
    static volatile long sink;
    static void require(boolean flag){if(!flag)throw new AssertionError();}
    static ClassNode load(int flags)throws Exception{
        var c=new ClassNode();
        try(var in=CheckMenuCopies.class.getClassLoader().getResourceAsStream(OWNER+".class")){
            new ClassReader(in).accept(c,flags);
        }
        return c;
    }
    static MethodNode method(ClassNode c,String name){
        return c.methods.stream().filter(m->m.name.equals(name)).findFirst().orElseThrow();
    }
    static String name(Class<?> type){return Type.getInternalName(type);}

    static ClassNode withCallback(int flags)throws Exception{
        var c=load(flags);
        var callback=new MethodNode(ACC_PRIVATE,HANDLER,DESC,null,null);
        callback.visitCode();
        callback.visitVarInsn(ALOAD,0);
        callback.visitVarInsn(ALOAD,1);
        callback.visitMethodInsn(INVOKEVIRTUAL,OWNER,"onSync","(Ljava/lang/Object;)V",false);
        callback.visitInsn(RETURN);
        callback.visitMaxs(2,2);
        callback.visitEnd();
        c.methods.add(callback);
        var m=method(c,"broadcastChanges");
        var ret=Arrays.stream(m.instructions.toArray()).filter(i->i.getOpcode()==RETURN).findFirst().orElseThrow();
        var tail=new InsnList();
        tail.add(new VarInsnNode(ALOAD,0));
        tail.add(new InsnNode(ACONST_NULL));
        tail.add(new MethodInsnNode(INVOKESPECIAL,OWNER,HANDLER,DESC,false));
        m.instructions.insertBefore(ret,tail);
        return c;
    }

    public static final class Items extends ArrayList<Object>{}
    public static final class Stack {
        final int number;
        int calls;
        Stack(int number){this.number=number;}
        public Stack copy(){
            calls++;
            if(number==-1)throw new IllegalArgumentException("copy");
            if(number==-2)return null;
            return new Stack(number+1000*calls);
        }
    }
    public static final class Slot {
        Stack item;
        Slot(Stack stack){item=stack;}
        public Stack getItem(){return item;}
    }
    public static final class Data {
        boolean flag;
        Data(boolean f){flag=f;}
        public int get(){return flag?42:17;}
        public boolean checkAndClearUpdateFlag(){boolean old=flag;flag=false;return old;}
    }
    public static abstract class Fixture {
        public Items slots=new Items();
        public List<Data> dataSlots=new ArrayList<>();
        int behavior,depth,count;
        boolean trace=true;
        StringBuilder calls=new StringBuilder();
        final Stack[][] received=new Stack[2][70];
        public abstract void broadcastChanges();
        public final void triggerSlotListeners(int i,Stack stack,Supplier<Stack> copy){
            count+=stack.number;
            if(!trace)return;
            calls.append("L").append(i).append('.').append(stack.number);
            if((behavior&1)!=0){
                var result=copy.get();
                require(copy.get()==result);
                received[depth][i]=result;
                calls.append(result==null?"n":result.number);
            }
            if((behavior&4)!=0&&i==0&&depth==0){
                depth++;
                try{broadcastChanges();}finally{depth--;}
            }
            if((behavior&8)!=0&&i==1)throw new IllegalStateException("listener");
            if((behavior&16)!=0&&i==0&&slots.size()>1)slots.removeLast();
            if((behavior&32)!=0&&i==0)((Slot)slots.get(0)).item=new Stack(12);
        }
        public final void synchronizeSlotToRemote(int i,Stack stack,Supplier<Stack> copy){
            count+=stack.number;
            if(!trace)return;
            calls.append("R").append(i);
            if((behavior&2)!=0){
                var result=copy.get();
                require(copy.get()==result);
                if((behavior&1)!=0)require(result==received[depth][i]);
                calls.append(result==null?"n":result.number);
            }
        }
        public final void synchronizeCarriedToRemote(){if(trace)calls.append('C');}
        public final void updateDataSlotListeners(int i,int v){calls.append("U").append(i).append(v);}
        public final void synchronizeDataSlotToRemote(int i,int v){calls.append("D").append(i).append(v);}
        public final void onSync(Object callback){
            require(callback==null);
            calls.append("sync").append(depth);
        }
        void prepare(int n,int special,int actions){
            behavior=actions;
            for(int i=0;i<n;i++)slots.add(new Slot(i==0&&special==3?null:new Stack(i==0?-special:i)));
            dataSlots.add(new Data(false));dataSlots.add(new Data(true));
        }
        String result(){
            try{broadcastChanges();broadcastChanges();}
            catch(RuntimeException e){calls.append(e.getClass().getSimpleName()).append(e.getMessage());}
            for(Object o:slots)if(((Slot)o).item!=null)calls.append('#').append(((Slot)o).item.calls);
            return calls.toString();
        }
    }
    Class<? extends Fixture> define(ClassNode cls){
        String derived="verify/Concrete";
        var writer=new ClassWriter(0);
        writer.visit(V21,ACC_PUBLIC|ACC_SUPER,derived,null,name(Fixture.class),null);
        var init=writer.visitMethod(ACC_PUBLIC,"<init>","()V",null,null);
        init.visitCode();init.visitVarInsn(ALOAD,0);
        init.visitMethodInsn(INVOKESPECIAL,name(Fixture.class),"<init>","()V",false);
        init.visitInsn(RETURN);init.visitMaxs(1,1);init.visitEnd();
        var mapper=new SimpleRemapper(Map.of(OWNER,derived,MenuCopyPatch.STACK,name(Stack.class),CALLBACK,"java/lang/Object",
                "net/minecraft/core/NonNullList",name(Items.class),
                "net/minecraft/world/inventory/Slot",name(Slot.class),
                "net/minecraft/world/inventory/DataSlot",name(Data.class)));
        method(cls,"broadcastChanges").accept(new ClassRemapper(writer,mapper));
        for(var callback:cls.methods)if(callback.name.equals(HANDLER))callback.accept(new ClassRemapper(writer,mapper));
        writer.visitEnd();
        byte[] bytes=writer.toByteArray();
        return defineClass(null,bytes,0,bytes.length).asSubclass(Fixture.class);
    }
    static long bytes(Fixture f){
        f.trace=false;f.dataSlots.clear();
        for(int i=0;i<39;i++)f.slots.add(new Slot(new Stack(i+1)));
        for(int i=0;i<2500;i++)f.broadcastChanges();
        var bean=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        long before=bean.getCurrentThreadAllocatedBytes();
        for(int i=0;i<5000;i++)f.broadcastChanges();
        long allocated=bean.getCurrentThreadAllocatedBytes()-before;
        sink+=f.count;
        return allocated;
    }
    static void reject(ClassNode cls){
        byte[] before=RadioPatch.methods(cls);
        try{MenuCopyPatch.apply(cls);throw new AssertionError("Unexpected patch");}
        catch(IllegalStateException ok){require(Arrays.equals(before,RadioPatch.methods(cls)));rejected++;}
    }
    static void verify(int flags,boolean callback)throws Exception{
        var a=callback?withCallback(flags):load(flags);
        var original=new CheckMenuCopies().define(a).getConstructor();
        MenuCopyPatch.apply(a);
        var patched=new CheckMenuCopies().define(a).getConstructor();
        reject(a);
        for(int n:new int[]{0,1,3,39})for(int special=0;special<=3;special++)for(int behavior=0;behavior<64;behavior++){
            var x=original.newInstance();var y=patched.newInstance();
            x.prepare(n,special,behavior);y.prepare(n,special,behavior);
            var one=x.result();var two=y.result();
            if(!one.equals(two))throw new AssertionError(one+" vs "+two);
            if(n==0)require(one.contains("sync")==callback);
            checks++;
        }
        if(callback){
            var exposed=withCallback(flags);method(exposed,HANDLER).access=ACC_PUBLIC;reject(exposed);
            var foreign=withCallback(flags);
            for(var op:method(foreign,"broadcastChanges").instructions)if(op instanceof MethodInsnNode m&&HANDLER.equals(m.name))
                m.name="handler$abc001$other$syncOnSendContentUpdates";
            reject(foreign);
            var unsafe=withCallback(flags);
            method(unsafe,"broadcastChanges").instructions.insert(new InsnNode(NOP));reject(unsafe);
            var duplicate=withCallback(flags);
            duplicate.methods.add(method(duplicate,HANDLER));reject(duplicate);
            var synthetic=withCallback(flags);
            method(synthetic,HANDLER).access|=ACC_SYNTHETIC;
            MenuCopyPatch.apply(synthetic);
            return;
        }
        for(String entry:List.of("triggerSlotListeners","synchronizeSlotToRemote")){
            var unsafe=load(flags);var c=method(unsafe,entry);
            c.instructions.insert(new InsnNode(POP));
            c.instructions.insert(new VarInsnNode(ALOAD,3));reject(unsafe);
            var exposed=load(flags);method(exposed,entry).access=ACC_PUBLIC;reject(exposed);
            var wrapped=load(flags);
            method(wrapped,entry).instructions.insert(new InsnNode(NOP));MenuCopyPatch.apply(wrapped);
        }
        var shape=load(flags);method(shape,"broadcastChanges").instructions.insert(new InsnNode(NOP));reject(shape);
        var small=load(flags);method(small,"broadcastChanges").maxLocals=3;reject(small);
        reject(load(ClassReader.SKIP_FRAMES));
        for(int r=0;r<2;r++){
            long baseline,changed;
            if(r==0){baseline=bytes(original.newInstance());changed=bytes(patched.newInstance());}
            else {changed=bytes(patched.newInstance());baseline=bytes(original.newInstance());}
            System.out.printf("frames=%d pair=%d slots=195000 baseline_B=%d candidate_B=%d%n",flags,r+1,baseline,changed);
        }
    }
    public static void main(String[] args)throws Exception{
        require(MenuCopyPatch.available());
        for(int mode:new int[]{0,ClassReader.EXPAND_FRAMES}){
            verify(mode,false);
            verify(mode,true);
        }
        System.out.printf("jdk=%d checks=%d rejected=%d mismatches=0%n",Runtime.version().feature(),checks,rejected);
    }
}
