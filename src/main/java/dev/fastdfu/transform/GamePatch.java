package dev.fastdfu.transform;

import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.*;

import java.util.Arrays;
import java.util.List;

import static org.objectweb.asm.Opcodes.*;

/** Patch only the two audited game factories. No DFU class references during transformation. */
public final class GamePatch {
    private static final String PROVIDER = "net/minecraft/util/valueproviders/ClampedNormal";
    private static final String DF = "com/mojang/datafixers/", S = "com/mojang/serialization/";
    private static final String RCB = S + "codecs/RecordCodecBuilder", PRIM = S + "codecs/PrimitiveCodec";
    private static final String MAP = S + "MapCodec", P4 = DF + "Products$P4", APP = "L" + DF + "kinds/App;";
    private static final String F4 = "L" + DF + "util/Function4;", FN = "Ljava/util/function/Function;";
    private static final String FACTORY = "(L" + RCB + "$Instance;)" + APP;
    private static final String BRIDGE = "dev/fastdfu/GameFactory";

    private GamePatch() {}

    public static void apply(ClassNode node) {
        boolean integers = node.name.equals(PROVIDER + "Int");
        require(integers || node.name.equals(PROVIDER + "Float"), "unknown factory " + node.name);
        String[] keys = integers ? new String[]{"mean", "deviation", "min_inclusive", "max_inclusive"}
                                 : new String[]{"mean", "deviation", "min", "max"};
        List<AbstractInsnNode> init = body(node, "<clinit>", "()V", 6);
        Handle builder = lambda(init.get(0), node.name, FN, H_INVOKESTATIC, FACTORY);
        MethodInsnNode mapCodec = call(init.get(1), INVOKESTATIC, RCB, "mapCodec", "(" + FN + ")L" + MAP + ";");
        lambda(init.get(2), node.name, FN, H_INVOKESTATIC, "(L" + node.name + ";)L" + S + "DataResult;");
        call(init.get(3), INVOKEVIRTUAL, MAP, "validate", "(" + FN + ")L" + MAP + ";");
        require(init.get(4) instanceof FieldInsnNode write && write.getOpcode() == PUTSTATIC
            && write.owner.equals(node.name) && write.desc.equals("L" + MAP + ";")
            && (write.name.equals("CODEC") || write.name.equals("MAP_CODEC"))
            && init.get(5).getOpcode() == RETURN, "validated map assignment");
        boolean recordGetters = ((FieldInsnNode) init.get(4)).name.equals("MAP_CODEC");

        List<AbstractInsnNode> body = body(node, builder.getName(), FACTORY, 26);
        MethodInsnNode[] getters = new MethodInsnNode[4];
        require(loadInstance(body.get(0)) && loadInstance(body.get(22)), "builder instance");
        for (int i = 0; i < 4; i++) {
            int start = i * 5 + 1;
            boolean integer = integers && i >= 2;
            require(body.get(start) instanceof FieldInsnNode field && field.getOpcode() == GETSTATIC
                && field.owner.equals(S + "Codec") && field.desc.equals("L" + PRIM + ";")
                && field.name.equals(integer ? "INT" : "FLOAT"), "primitive " + i);
            require(body.get(start + 1) instanceof LdcInsnNode key && keys[i].equals(key.cst), "field key " + i);
            call(body.get(start + 2), INVOKEINTERFACE, PRIM, "fieldOf", "(Ljava/lang/String;)L" + MAP + ";");
            if (recordGetters) {
                Handle accessor = lambda(body.get(start + 3), node.name, FN, H_INVOKEVIRTUAL, integer ? "()I" : "()F");
                require(accessor.getName().equals(keys[i].replace("_inclusive", "Inclusive")), "record accessor " + i);
            } else {
                lambda(body.get(start + 3), node.name, FN, H_INVOKESTATIC,
                    "(L" + node.name + ";)Ljava/lang/" + (integer ? "Integer" : "Float") + ";");
            }
            getters[i] = call(body.get(start + 4), INVOKEVIRTUAL, MAP, "forGetter", "(" + FN + ")L" + RCB + ";");
        }
        call(body.get(21), INVOKEVIRTUAL, RCB + "$Instance", "group", "(" + APP.repeat(4) + ")L" + P4 + ";");
        Handle ctor = lambda(body.get(23), node.name, F4, H_NEWINVOKESPECIAL, integers ? "(FFII)V" : "(FFFF)V");
        require(ctor.getName().equals("<init>") && body.get(25).getOpcode() == ARETURN, "constructor and root");
        MethodInsnNode apply = call(body.get(24), INVOKEVIRTUAL, P4, "apply",
            "(L" + DF + "kinds/Applicative;" + F4 + ")" + APP);

        // No edits before every site passes. Each static call consumes the original receiver and arguments.
        redirect(mapCodec);
        for (MethodInsnNode getter : getters) redirect(getter);
        redirect(apply);
    }

    private static List<AbstractInsnNode> body(ClassNode owner, String name, String descriptor, int size) {
        var found = owner.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(descriptor)).toList();
        require(found.size() == 1, owner.name + "." + name + descriptor);
        MethodNode method = found.getFirst();
        var ops = Arrays.stream(method.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
        require((method.access & ACC_STATIC) != 0 && method.tryCatchBlocks.isEmpty() && ops.size() == size,
            owner.name + "." + name + " shape");
        return ops;
    }

    private static Handle lambda(AbstractInsnNode op, String owner, String type, int tag, String descriptor) {
        require(op instanceof InvokeDynamicInsnNode indy && indy.name.equals("apply") && indy.desc.equals("()" + type)
            && indy.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory") && indy.bsm.getName().equals("metafactory")
            && indy.bsmArgs.length == 3 && indy.bsmArgs[1] instanceof Handle h && h.getTag() == tag
            && h.getOwner().equals(owner) && h.getDesc().equals(descriptor), owner + " lambda " + descriptor);
        return (Handle) ((InvokeDynamicInsnNode) op).bsmArgs[1];
    }

    private static boolean loadInstance(AbstractInsnNode op) {
        return op instanceof VarInsnNode var && var.getOpcode() == ALOAD && var.var == 0;
    }

    private static MethodInsnNode call(AbstractInsnNode op, int opcode, String owner, String name, String descriptor) {
        require(op instanceof MethodInsnNode call && call.getOpcode() == opcode && call.owner.equals(owner)
            && call.name.equals(name) && call.desc.equals(descriptor), owner + "." + name + descriptor);
        return (MethodInsnNode) op;
    }

    private static void redirect(MethodInsnNode call) {
        if (call.getOpcode() != INVOKESTATIC) call.desc = "(L" + call.owner + ";" + call.desc.substring(1);
        call.owner = BRIDGE;
        call.setOpcode(INVOKESTATIC);
        call.itf = false;
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException("Unexpected ClampedNormal bytecode: " + reason);
    }
}
