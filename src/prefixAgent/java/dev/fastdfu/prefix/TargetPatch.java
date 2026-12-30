package dev.fastdfu.prefix;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLongArray;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static dev.fastdfu.prefix.PrefixFilter.*;
import static org.objectweb.asm.Opcodes.*;

/** Only copied java.base helpers execute inside the Mixin module. */
final class TargetPatch {
    private static final String TABLE="fastdfu$targets_de67d6dc_v2";
    private static final String ARRAY="Ljava/util/concurrent/atomic/AtomicLongArray;";
    static final String HANDLE="fastdfu$targetHandle";
    static final String VH="Ljava/lang/invoke/VarHandle;";

    // C: one non-resettable table per defining class. A reentrant write before
    // initialization completes must prevent publication of an incomplete table.
    static volatile AtomicLongArray fastdfu$targets_de67d6dc_v2;
    private static boolean fastdfu$early;
    private static void fastdfu$initTargets() {
        try {
            AtomicLongArray table=new AtomicLongArray(1024);
            if (!fastdfu$early) fastdfu$targets_de67d6dc_v2=table;
        } catch (RuntimeException | LinkageError | OutOfMemoryError unavailable) {
            fastdfu$targets_de67d6dc_v2=null;
        }
    }
    private static void fastdfu$remember(String name) {
        if (name==null) return;
        AtomicLongArray table=fastdfu$targets_de67d6dc_v2;
        if (table==null) {
            fastdfu$early=true;
            return;
        }
        try {
            int h=name.hashCode(), i=(h>>>6)&1023;
            long mask=1L<<(h&63);
            for (;;) {
                long old=table.get(i);
                if ((old&mask)!=0 || table.compareAndSet(i,old,old|mask)) return;
            }
        } catch (RuntimeException | LinkageError | OutOfMemoryError unavailable) {
            // Readers dereference the volatile field, not a stale table snapshot.
            fastdfu$targets_de67d6dc_v2=null;
        }
    }

    // P: bind via an existing selected instance only. No direct symbolic field
    // reference to an optional C transform. No Class.forName, opens or agent state.
    private static VarHandle fastdfu$bindTargets(List<?> configs) {
        try {
            if (configs.isEmpty()) return null;
            Class<?> type=configs.get(0).getClass();
            var lookup=MethodHandles.lookup();
            Class<?> caller=lookup.lookupClass();
            if (type.getModule()!=caller.getModule() || type.getClassLoader()!=caller.getClassLoader()
                    || !type.getName().equals("org.spongepowered.asm.mixin.transformer.MixinConfig")) return null;
            for (int i=1;i<configs.size();i++)
                if (configs.get(i).getClass()!=type) return null;
            return lookup.findStaticVarHandle(type,TABLE,AtomicLongArray.class);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError | OutOfMemoryError unavailable) {
            return null;
        }
    }
    // A non-null return is the exact snapshot that predicted a negative. In
    // verify mode it is saved in a method local, never a global or thread-local.
    private static long[] fastdfu$negative(long[] stats,VarHandle handle,int count,String name) {
        if (stats==null || stats.length!=1032 || stats[1024]!=count) return null;
        try {
            if (handle!=null && name!=null) {
                AtomicLongArray table=(AtomicLongArray)handle.getVolatile();
                if (table!=null && table.length()==1024) {
                    int h=name.hashCode();
                    long word=table.get((h>>>6)&1023);
                    stats[1028]++;
                    if ((word&(1L<<(h&63)))!=0) return null;
                    stats[1029]++;
                    return stats;
                }
            }
        } catch (RuntimeException | LinkageError | OutOfMemoryError unavailable) { /* fall through */ }
        stats[1031]++;
        return null;
    }
    private static void fastdfu$hit(long[] prediction,Object previous) {
        if (prediction!=null && previous==null) prediction[1030]++;
    }

    // Import only self-contained helpers. Remap field owners and reject any
    // reference to a class outside the target and java.base.
    private static void copy(ClassNode target,Set<String> methods) throws Exception {
        var template=new ClassNode();
        try (var in=TargetPatch.class.getResourceAsStream("TargetPatch.class")) {
            new ClassReader(in).accept(template,ClassReader.SKIP_DEBUG|ClassReader.EXPAND_FRAMES);
        }
        int copied=0;
        for (var m:template.methods) if (methods.contains(m.name)) {
            for (var op:m.instructions) {
                if (op instanceof FieldInsnNode f) {
                    if (!f.owner.equals(template.name) || !target.name.equals(C)
                            || !(f.name.equals(TABLE) || f.name.equals("fastdfu$early"))) throw new IllegalStateException();
                    f.owner=C;
                }
                if (op instanceof InvokeDynamicInsnNode || op instanceof MethodInsnNode call && !call.owner.startsWith("java/"))
                    throw new IllegalStateException("foreign helper");
            }
            m.access|=ACC_SYNTHETIC;
            target.methods.add(m);
            copied++;
        }
        if (copied!=methods.size()) throw new IllegalStateException("helper count");
    }

    private static MethodNode method(ClassNode target,String name) {
        var all=target.methods.stream().filter(m->m.name.equals(name)).toList();
        if (all.size()!=1) throw new IllegalStateException(name);
        return all.getFirst();
    }
    private static MethodInsnNode call(MethodNode method,String owner,String name) {
        MethodInsnNode found=null;
        for (var op:method.instructions) if (op instanceof MethodInsnNode m && m.owner.equals(owner) && m.name.equals(name)) {
            if (found!=null) throw new IllegalStateException(name);
            found=m;
        }
        if (found==null) throw new IllegalStateException(name);
        return found;
    }

    static byte[] config(byte[] bytes) throws Exception {
        if (!exact(bytes,34572,CONFIG)) return null;
        var cls=new ClassNode();
        new ClassReader(bytes).accept(cls,ClassReader.EXPAND_FRAMES);
        if (!cls.name.equals(C) || (cls.access&ACC_FINAL)==0) return null;
        var writer=method(cls,"mixinsFor");
        var put=call(writer,"java/util/Map","put");
        if (!writer.desc.equals("(Ljava/lang/String;)Ljava/util/List;") || put.getOpcode()!=INVOKEINTERFACE
                || !(put.getPrevious() instanceof VarInsnNode list && list.getOpcode()==ALOAD && list.var==2)
                || !(list.getPrevious() instanceof VarInsnNode key && key.getOpcode()==ALOAD && key.var==1)
                || !(key.getPrevious() instanceof FieldInsnNode map && map.getOpcode()==GETFIELD
                     && map.owner.equals(C) && map.name.equals("mixinMapping"))) return null;
        cls.fields.add(new FieldNode(ACC_STATIC|ACC_VOLATILE|ACC_SYNTHETIC,TABLE,ARRAY,null,null));
        cls.fields.add(new FieldNode(ACC_PRIVATE|ACC_STATIC|ACC_SYNTHETIC,"fastdfu$early","Z",null,null));
        copy(cls,Set.of("fastdfu$initTargets","fastdfu$remember"));
        // Finish the original static initialization first. Neither helper touches P.
        var init=method(cls,"<clinit>");
        var end=init.instructions.getLast();
        while (end.getOpcode()<0) end=end.getPrevious();
        if (end.getOpcode()!=RETURN) return null;
        init.instructions.insertBefore(end,new MethodInsnNode(INVOKESTATIC,C,"fastdfu$initTargets","()V",false));
        // Keep the real map, key and value on stack. A failed put leaves a benign set bit.
        var mark=new InsnList();
        mark.add(new VarInsnNode(ALOAD,1));
        mark.add(new MethodInsnNode(INVOKESTATIC,C,"fastdfu$remember","(Ljava/lang/String;)V",false));
        writer.instructions.insertBefore(put,mark);
        var output=new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cls.accept(output);
        return output.toByteArray();
    }

    static void bind(InsnList code) {
        code.add(new VarInsnNode(ALOAD,0));
        code.add(new VarInsnNode(ALOAD,0));
        code.add(new FieldInsnNode(GETFIELD,P,"configs","Ljava/util/List;"));
        code.add(new MethodInsnNode(INVOKESTATIC,P,"fastdfu$bindTargets","(Ljava/util/List;)"+VH,false));
        code.add(new FieldInsnNode(PUTFIELD,P,HANDLE,VH));
    }
    static void processor(ClassNode cls,boolean verify) throws Exception {
        cls.fields.add(new FieldNode(ACC_PRIVATE|ACC_VOLATILE|ACC_SYNTHETIC,HANDLE,VH,null,null));
        copy(cls,verify ? Set.of("fastdfu$bindTargets","fastdfu$negative","fastdfu$hit")
                        : Set.of("fastdfu$bindTargets","fastdfu$negative"));
        guard(method(cls,"applyMixins"),verify,true);
        guard(method(cls,"couldTransformClass"),verify,false);
    }

    private static void guard(MethodNode m,boolean verify,boolean collect) {
        var has=call(m,C,"hasMixinsFor");
        if ((m.access&ACC_SYNCHRONIZED)==0 || !has.desc.equals("(Ljava/lang/String;)Z")
                || has.getNext().getOpcode()!=IFEQ) throw new IllegalStateException("target");
        AbstractInsnNode op=has;
        while (!(op instanceof MethodInsnNode c && c.owner.equals("java/util/Iterator") && c.name.equals("hasNext")))
            op=op.getPrevious();
        var exit=(JumpInsnNode)op.getNext();
        if (exit.getOpcode()!=IFEQ) throw new IllegalStateException("exhaustion");
        while (!(op instanceof FieldInsnNode f && f.getOpcode()==GETFIELD && f.owner.equals(P) && f.name.equals("configs")))
            op=op.getPrevious();
        if (!(op.getPrevious() instanceof VarInsnNode start && start.getOpcode()==ALOAD && start.var==0)
                || !(op.getNext() instanceof MethodInsnNode it && it.name.equals("iterator"))) throw new IllegalStateException("loop");
        var check=new InsnList();
        check.add(new VarInsnNode(ALOAD,0));
        check.add(new FieldInsnNode(GETFIELD,P,F,"[J"));
        check.add(new VarInsnNode(ALOAD,0));
        check.add(new FieldInsnNode(GETFIELD,P,HANDLE,VH));
        check.add(new VarInsnNode(ALOAD,0));
        check.add(new FieldInsnNode(GETFIELD,P,"configs","Ljava/util/List;"));
        check.add(new MethodInsnNode(INVOKEINTERFACE,"java/util/List","size","()I",true));
        check.add(new VarInsnNode(ALOAD,2));
        check.add(new MethodInsnNode(INVOKESTATIC,P,"fastdfu$negative","([J"+VH+"ILjava/lang/String;)[J",false));
        if (!verify) {
            // Reuse the exhaustion edge. Do not return before lock.pop or later callbacks.
            check.add(new JumpInsnNode(IFNONNULL,exit.label));
        } else {
            int local=m.maxLocals++;
            check.add(new VarInsnNode(ASTORE,local));
            // Preserve the entry-time verdict through the original loop. The old
            // exit and handlers discard the scratch local. No class hierarchy lookup.
            int frames=0;
            for (op=start;op!=exit.label;op=op.getNext()) if (op instanceof FrameNode frame) {
                if (frame.type!=F_NEW || frame.local.size()>local || frame.local.contains(LONG) || frame.local.contains(DOUBLE))
                    throw new IllegalStateException("target frame");
                while (frame.local.size()<local) frame.local.add(TOP);
                frame.local.add("[J");
                frames++;
            }
            if (frames!=(collect?3:2)) throw new IllegalStateException("loop frames");
            var hit=new InsnList();
            hit.add(new VarInsnNode(ALOAD,local));
            hit.add(collect ? new VarInsnNode(ALOAD,9) : new InsnNode(ACONST_NULL));
            hit.add(new MethodInsnNode(INVOKESTATIC,P,"fastdfu$hit","([JLjava/lang/Object;)V",false));
            m.instructions.insert(has.getNext(),hit);
        }
        m.instructions.insertBefore(start,check);
    }
}
