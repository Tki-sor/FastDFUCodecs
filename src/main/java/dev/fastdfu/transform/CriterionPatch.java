package dev.fastdfu.transform;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.Arrays;
import java.util.List;

import static org.objectweb.asm.Opcodes.*;

/** Redirect only the xmap in the verified Criterion factory. */
public final class CriterionPatch {
    private static final String ADV = "net/minecraft/advancements/";
    private static final String CODEC = "com/mojang/serialization/Codec";
    private static final String C = "L" + CODEC + ";", FN = "Ljava/util/function/Function;";

    private CriterionPatch() {}

    public static void apply(ClassNode node) {
        String owner = node.name;
        boolean intermediary = owner.equals("net/minecraft/class_175");
        require(intermediary || owner.equals(ADV + "Criterion") || owner.equals(ADV + "triggers/Criterion"), owner);
        String trigger = intermediary ? "net/minecraft/class_179" : owner + "Trigger";
        String t = "L" + trigger + ";", c = "L" + owner + ";";
        String i = intermediary ? "Lnet/minecraft/class_184;" : "L" + ADV + "CriterionTriggerInstance;";
        String getter = intermediary ? "comp_1924" : "triggerInstance";
        MethodNode factory = method(node, intermediary ? "method_54935" : "criterionCodec", "(" + t + ")" + C);
        var ops = body(factory, true, 7);
        require((factory.access & ACC_PRIVATE) != 0 && load(ops.get(0), 0) && load(ops.get(2), 0)
                && ops.get(6).getOpcode() == ARETURN, "factory");
        call(ops.get(1), INVOKEINTERFACE, trigger, intermediary ? "method_54937" : "codec", "()" + C);
        Handle decode = lambda(ops.get(3), owner, t, H_INVOKESTATIC, "(" + t + i + ")" + c, "(" + i + ")" + c);
        Handle encode = lambda(ops.get(4), owner, "", H_INVOKEVIRTUAL, "()" + i, "(" + c + ")" + i);
        MethodInsnNode xmap = call(ops.get(5), INVOKEINTERFACE, CODEC, "xmap", "(" + FN + FN + ")" + C);

        var ctor = body(method(node, decode.getName(), decode.getDesc()), true, 6);
        require(ctor.get(0) instanceof TypeInsnNode type && type.getOpcode() == NEW && type.desc.equals(owner)
                && ctor.get(1).getOpcode() == DUP && load(ctor.get(2), 0) && load(ctor.get(3), 1)
                && ctor.get(5).getOpcode() == ARETURN, "decode");
        call(ctor.get(4), INVOKESPECIAL, owner, "<init>", "(" + t + i + ")V");
        var accessor = body(method(node, encode.getName(), encode.getDesc()), false, 3);
        require(encode.getName().equals(getter) && load(accessor.get(0), 0)
                && accessor.get(1) instanceof FieldInsnNode field && field.getOpcode() == GETFIELD
                && field.owner.equals(owner) && field.name.equals(getter) && field.desc.equals(i)
                && accessor.get(2).getOpcode() == ARETURN, "encode");

        factory.instructions.insertBefore(xmap, new VarInsnNode(ALOAD, 0));
        factory.maxStack = Math.max(4, factory.maxStack);
        xmap.setOpcode(INVOKESTATIC);
        xmap.owner = "dev/fastdfu/CriterionCodecs";
        xmap.desc = "(" + C + FN + FN + "Ljava/lang/Object;)" + C;
        xmap.itf = false;
    }

    private static MethodNode method(ClassNode node, String name, String desc) {
        var methods = node.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(desc)).toList();
        require(methods.size() == 1, name + desc);
        return methods.getFirst();
    }

    private static List<AbstractInsnNode> body(MethodNode method, boolean isStatic, int count) {
        var ops = Arrays.stream(method.instructions.toArray()).filter(op -> op.getOpcode() >= 0).toList();
        require(((method.access & ACC_STATIC) != 0) == isStatic && method.tryCatchBlocks.isEmpty()
                && ops.size() == count, method.name);
        return ops;
    }

    private static boolean load(AbstractInsnNode op, int index) {
        return op instanceof VarInsnNode var && var.getOpcode() == ALOAD && var.var == index;
    }

    private static MethodInsnNode call(AbstractInsnNode op, int opcode, String owner, String name, String desc) {
        require(op instanceof MethodInsnNode call && call.getOpcode() == opcode && call.owner.equals(owner)
                && call.name.equals(name) && call.desc.equals(desc) && call.itf == (opcode == INVOKEINTERFACE), name);
        return (MethodInsnNode) op;
    }

    private static Handle lambda(AbstractInsnNode op, String owner, String capture, int tag, String impl, String sam) {
        require(op instanceof InvokeDynamicInsnNode indy && indy.name.equals("apply") && indy.desc.equals("(" + capture + ")" + FN)
                && indy.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory") && indy.bsm.getName().equals("metafactory")
                && indy.bsmArgs.length == 3 && indy.bsmArgs[0].equals(Type.getMethodType("(Ljava/lang/Object;)Ljava/lang/Object;"))
                && indy.bsmArgs[1] instanceof Handle h && h.getTag() == tag && h.getOwner().equals(owner)
                && h.getDesc().equals(impl) && indy.bsmArgs[2].equals(Type.getMethodType(sam)), "lambda " + impl);
        return (Handle) ((InvokeDynamicInsnNode) op).bsmArgs[1];
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException("Unexpected Criterion bytecode: " + reason);
    }
}
