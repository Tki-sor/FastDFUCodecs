package dev.fastdfu.transform;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import java.util.Arrays;

import static org.objectweb.asm.Opcodes.*;

/** Replace only the join in the original 1.21.1 path consumer, after relativize. */
public final class PackPathPatch {
    private static final String OWNER = "net/minecraft/server/packs/PathPackResources";
    private static final String PATH = "java/nio/file/Path";
    private static final String JOINER = "com/google/common/base/Joiner";
    private static final String STRING = "Ljava/lang/String;";
    private static final String BASE = "(L"+PATH+";"+STRING+"Lnet/minecraft/server/packs/PackResources$ResourceOutput;";
    private static final String CONSUMER = BASE+"L"+PATH+";)V";
    private static final String LAMBDA = "lambda$listPath$5";
    private static final String JOIN = "(Ljava/lang/Iterable;)"+STRING;
    private PackPathPatch() {}

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("unrecognized pack resource path join");
    }

    private static AbstractInsnNode[] body(MethodNode m, int access) {
        require(m != null && m.access == access && m.tryCatchBlocks.isEmpty());
        return Arrays.stream(m.instructions.toArray()).filter(i -> i.getOpcode()>=0)
                .toArray(AbstractInsnNode[]::new);
    }

    private static void call(AbstractInsnNode n,int op,String owner,String name,String desc) {
        require(n instanceof MethodInsnNode c && c.getOpcode()==op && c.itf==(op==INVOKEINTERFACE) &&
                c.owner.equals(owner) && c.name.equals(name) && c.desc.equals(desc));
    }

    private static void local(AbstractInsnNode n,int op,int slot) {
        require(n instanceof VarInsnNode v && v.getOpcode()==op && v.var==slot);
    }

    private static boolean consumer(InvokeDynamicInsnNode i) {
        return i.name.equals("accept") && i.desc.equals(BASE+")Ljava/util/function/Consumer;") &&
                i.bsm.getTag()==H_INVOKESTATIC && !i.bsm.isInterface() &&
                i.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory") && i.bsm.getName().equals("metafactory") &&
                i.bsm.getDesc().equals("(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;") &&
                i.bsmArgs.length==3 && Type.getMethodType("(Ljava/lang/Object;)V").equals(i.bsmArgs[0]) &&
                new Handle(H_INVOKESTATIC,OWNER,LAMBDA,CONSUMER,false).equals(i.bsmArgs[1]) &&
                Type.getMethodType("(L"+PATH+";)V").equals(i.bsmArgs[2]);
    }

    public static void apply(ClassNode target) {
        require(OWNER.equals(target.name));
        int fields=0, sites=0;
        for (var f:target.fields) if (f.name.equals("PATH_JOINER")) {
            require(f.access==(ACC_PRIVATE|ACC_STATIC|ACC_FINAL) && f.desc.equals("L"+JOINER+";") && f.value==null);
            fields++;
        }
        require(fields==1);
        MethodNode init=null, method=null;
        FieldInsnNode writer=null, reader=null;
        for (var m:target.methods) {
            if (m.name.equals("<clinit>")) {
                require(init==null && m.desc.equals("()V"));
                init=m;
            }
            if (m.name.equals(LAMBDA)) {
                require(method==null && m.desc.equals(CONSUMER));
                method=m;
            }
            for (var n:m.instructions) {
                if (n instanceof FieldInsnNode field && field.owner.equals(OWNER) && field.name.equals("PATH_JOINER")) {
                    require(field.desc.equals("L"+JOINER+";"));
                    if (n.getOpcode()==PUTSTATIC) { require(writer==null); writer=field; }
                    else { require(n.getOpcode()==GETSTATIC && reader==null); reader=field; }
                }
                if (n instanceof InvokeDynamicInsnNode i && consumer(i)) {
                    require(m.name.equals("listPath") && m.access==(ACC_PUBLIC|ACC_STATIC) &&
                            m.desc.equals("("+STRING+"L"+PATH+";Ljava/util/List;Lnet/minecraft/server/packs/PackResources$ResourceOutput;)V"));
                    sites++;
                }
            }
        }
        require(sites==1 && reader!=null && writer!=null);
        var c=body(init,ACC_STATIC);
        require(c.length==6 && c[4]==writer && c[5].getOpcode()==RETURN);
        call(c[0],INVOKESTATIC,"com/mojang/logging/LogUtils","getLogger","()Lorg/slf4j/Logger;");
        require(c[1] instanceof FieldInsnNode f && f.getOpcode()==PUTSTATIC && f.owner.equals(OWNER) &&
                f.name.equals("LOGGER") && f.desc.equals("Lorg/slf4j/Logger;"));
        require(c[2] instanceof LdcInsnNode value && "/".equals(value.cst));
        call(c[3],INVOKESTATIC,JOINER,"on","("+STRING+")L"+JOINER+";");

        var b=body(method,ACC_PRIVATE|ACC_STATIC|ACC_SYNTHETIC);
        require(b.length==33 && b[0]==reader);
        local(b[1],ALOAD,0);
        local(b[2],ALOAD,3);
        call(b[3],INVOKEINTERFACE,PATH,"relativize","(L"+PATH+";)L"+PATH+";");
        call(b[4],INVOKEVIRTUAL,JOINER,"join",JOIN);
        local(b[5],ASTORE,4);
        local(b[6],ALOAD,1);
        local(b[7],ALOAD,4);
        call(b[8],INVOKESTATIC,"net/minecraft/resources/ResourceLocation","tryBuild",
                "("+STRING+STRING+")Lnet/minecraft/resources/ResourceLocation;");
        // Do not allow a second control path to enter this prefix with a different stack.
        for (var n=method.instructions.getFirst();n!=b[8];n=n.getNext()) require(!(n instanceof FrameNode));
        // Same two operands and result. No new branch, field, saved path or extra resource lookup.
        method.instructions.set(b[4],new MethodInsnNode(INVOKESTATIC,"dev/fastdfu/PackPaths","join",
                "(L"+JOINER+";Ljava/lang/Iterable;)"+STRING,false));
    }
}
