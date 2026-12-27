package dev.fastdfu.transform;

import org.objectweb.asm.tree.*;

import java.util.Arrays;

import static org.objectweb.asm.Opcodes.*;

/** Main joins this single worker during 1.21.1 startup. Do not starve it behind background work. */
public final class BootstrapPatch {
    private static final String OWNER = "net/minecraft/util/datafix/DataFixers";
    private static final String BUILDER = "com/google/common/util/concurrent/ThreadFactoryBuilder";
    private static final String RESULT = "com/mojang/datafixers/DataFixerBuilder$Result";
    private static final String FUTURE = "java/util/concurrent/CompletableFuture";
    private static final String SIGNATURE = "(Ljava/util/Set;)L"+FUTURE+";";

    private BootstrapPatch() {}

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("unrecognized DataFixers.optimize executor");
    }

    private static void call(AbstractInsnNode insn, int opcode, String owner, String name, String descriptor) {
        require(insn instanceof MethodInsnNode m && m.getOpcode()==opcode && m.itf==(opcode==INVOKEINTERFACE)
                && owner.equals(m.owner) && name.equals(m.name) && descriptor.equals(m.desc));
    }

    private static void local(AbstractInsnNode insn, int opcode, int index) {
        require(insn instanceof VarInsnNode v && v.getOpcode()==opcode && v.var==index);
    }

    /** Check the entire live method before changing its one scheduling constant. */
    public static void apply(ClassNode target) {
        require(OWNER.equals(target.name));
        var matches=target.methods.stream()
                .filter(m -> "optimize".equals(m.name) && SIGNATURE.equals(m.desc)).toList();
        require(matches.size()==1);
        MethodNode method=matches.getFirst();
        require(method.access==(ACC_PUBLIC|ACC_STATIC) && method.tryCatchBlocks.isEmpty());
        var code=Arrays.stream(method.instructions.toArray()).filter(i -> i.getOpcode()>=0)
                .toArray(AbstractInsnNode[]::new);
        require(code.length==23);
        local(code[0],ALOAD,0);
        call(code[1],INVOKEINTERFACE,"java/util/Set","isEmpty","()Z");
        require(code[2] instanceof JumpInsnNode && code[2].getOpcode()==IFEQ);
        AbstractInsnNode dest=((JumpInsnNode)code[2]).label;
        while(dest!=null && dest.getOpcode()<0)dest=dest.getNext();
        require(dest==code[6] && code[3].getOpcode()==ACONST_NULL);
        call(code[4],INVOKESTATIC,FUTURE,"completedFuture","(Ljava/lang/Object;)L"+FUTURE+";");
        require(code[5].getOpcode()==ARETURN);
        require(code[6] instanceof TypeInsnNode t && t.getOpcode()==NEW && BUILDER.equals(t.desc));
        require(code[7].getOpcode()==DUP);
        call(code[8],INVOKESPECIAL,BUILDER,"<init>","()V");
        require(code[9] instanceof LdcInsnNode s && "Datafixer Bootstrap".equals(s.cst));
        call(code[10],INVOKEVIRTUAL,BUILDER,"setNameFormat","(Ljava/lang/String;)L"+BUILDER+";");
        require(code[11].getOpcode()==ICONST_1);
        call(code[12],INVOKEVIRTUAL,BUILDER,"setDaemon","(Z)L"+BUILDER+";");
        require(code[13].getOpcode()==ICONST_1);
        call(code[14],INVOKEVIRTUAL,BUILDER,"setPriority","(I)L"+BUILDER+";");
        call(code[15],INVOKEVIRTUAL,BUILDER,"build","()Ljava/util/concurrent/ThreadFactory;");
        call(code[16],INVOKESTATIC,"java/util/concurrent/Executors","newSingleThreadExecutor",
                "(Ljava/util/concurrent/ThreadFactory;)Ljava/util/concurrent/ExecutorService;");
        local(code[17],ASTORE,1);
        require(code[18] instanceof FieldInsnNode f && f.getOpcode()==GETSTATIC && OWNER.equals(f.owner)
                && "DATA_FIXER".equals(f.name) && ("L"+RESULT+";").equals(f.desc));
        local(code[19],ALOAD,0);
        local(code[20],ALOAD,1);
        call(code[21],INVOKEVIRTUAL,RESULT,"optimize",
                "(Ljava/util/Set;Ljava/util/concurrent/Executor;)L"+FUTURE+";");
        require(code[22].getOpcode()==ARETURN);

        // Thread.NORM_PRIORITY is 5. Preserve daemon, executor ownership, tasks,
        // return value, exceptions and Main's existing completion barrier.
        method.instructions.set(code[13],new InsnNode(ICONST_5));
    }
}
