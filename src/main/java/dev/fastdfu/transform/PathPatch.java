package dev.fastdfu.transform;

import org.objectweb.asm.tree.*;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

import static org.objectweb.asm.Opcodes.*;

/** Avoid constructing a cancellable callback when the verified Iris handler has no work. */
public final class PathPatch {
    private static final String TARGET = "net/minecraft/resources/ResourceLocation";
    private static final String IRIS = "net/irisshaders/iris/mixin/texture/MixinResourceLocation.class";
    private static final String CALLBACK = "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable";
    private static final String HANDLER = "(CL" + CALLBACK + ";)V";
    private PathPatch() {}

    private static final class Iris {
        static final boolean present = verify();
        static boolean verify() {
            try (var in = PathPatch.class.getClassLoader().getResourceAsStream(IRIS)) {
                if (in == null) return false;
                var sha = MessageDigest.getInstance("SHA-256").digest(in.readNBytes(65536));
                return HexFormat.of().formatHex(sha).equals("bfd47a4efaf326532fbf29c3db53d0444f1a37ac06f232025d8521a65b38eb53");
            } catch (IOException | NoSuchAlgorithmException | SecurityException ignored) {
                return false;
            }
        }
    }
    public static boolean available() { return Iris.present; }

    private static MethodNode method(ClassNode node, String name, String desc) {
        return node.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(desc)
                && (m.access & (ACC_STATIC | ACC_SYNCHRONIZED)) == ACC_STATIC && m.tryCatchBlocks.isEmpty())
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing path method " + name));
    }

    private static AbstractInsnNode[] ops(MethodNode m) {
        return Arrays.stream(m.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toArray(AbstractInsnNode[]::new);
    }
    private static boolean var(AbstractInsnNode i, int op, int slot) {
        return i instanceof VarInsnNode v && v.getOpcode() == op && v.var == slot;
    }
    private static boolean push(AbstractInsnNode i, int value) {
        return i instanceof IntInsnNode v && v.getOpcode() == BIPUSH && v.operand == value;
    }
    private static boolean call(AbstractInsnNode i, int op, String owner, String name, String desc) {
        return i instanceof MethodInsnNode m && m.getOpcode() == op && !m.itf
                && m.owner.equals(owner) && m.name.equals(name) && m.desc.equals(desc);
    }
    private static boolean jumpsTo(AbstractInsnNode i, int op, AbstractInsnNode dest) {
        if (!(i instanceof JumpInsnNode j) || j.getOpcode() != op) return false;
        AbstractInsnNode n = j.label;
        while (n != null && n.getOpcode() < 0) n = n.getNext();
        return n == dest;
    }
    private static boolean verifiedHandler(MethodNode handler) {
        var h = ops(handler);
        return h.length == 11 && var(h[0], ILOAD, 0) && push(h[1], 'A') && jumpsTo(h[2], IF_ICMPLT, h[10])
                && var(h[3], ILOAD, 0) && push(h[4], 'Z') && jumpsTo(h[5], IF_ICMPGT, h[10])
                && var(h[6], ALOAD, 1) && h[7].getOpcode() == ICONST_1
                && call(h[8], INVOKESTATIC, "java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;")
                && call(h[9], INVOKEVIRTUAL, CALLBACK, "setReturnValue", "(Ljava/lang/Object;)V")
                && h[10].getOpcode() == RETURN;
    }

    public static void apply(ClassNode node) {
        if (!available() || !TARGET.equals(node.name)) throw new IllegalStateException("Unverified Iris version");
        var path = method(node, "validPathChar", "(C)Z");
        var c = ops(path);
        // Check only this precise, cancellable HEAD injection. The original continuation may have
        // unrelated edits such as FTB Library's configurable validation of otherwise invalid paths.
        if (c.length < 16 || !(c[0] instanceof TypeInsnNode type) || type.getOpcode() != NEW
                || !type.desc.equals(CALLBACK) || c[1].getOpcode() != DUP
                || !(c[2] instanceof LdcInsnNode id) || !"validPathChar".equals(id.cst)
                || c[3].getOpcode() != ICONST_1
                || !call(c[4], INVOKESPECIAL, CALLBACK, "<init>", "(Ljava/lang/String;Z)V")
                || !(c[5] instanceof VarInsnNode store) || store.getOpcode() != ASTORE || store.var == 0
                || !var(c[6], ILOAD, 0) || !var(c[7], ALOAD, store.var)
                || !(c[8] instanceof MethodInsnNode invoke) || !invoke.name.endsWith("iris$allowInvalidPaths")
                || !call(invoke, INVOKESTATIC, TARGET, invoke.name, HANDLER)
                || !var(c[9], ALOAD, store.var) || !call(c[10], INVOKEVIRTUAL, CALLBACK, "isCancelled", "()Z")
                || !(c[11] instanceof JumpInsnNode jump) || jump.getOpcode() != IFEQ
                || !verifiedHandler(method(node, invoke.name, HANDLER))) {
            throw new IllegalStateException("Unexpected Iris path injection");
        }
        int resume = path.instructions.indexOf(jump.label);
        if (resume <= path.instructions.indexOf(jump)) throw new IllegalStateException("Unexpected continuation");
        for (var i = jump.label.getNext(); i != null; i = i.getNext()) {
            if (i instanceof VarInsnNode v && v.var == store.var)
                throw new IllegalStateException("Callback local reused");
        }
        // Both new branches go to the existing not-cancelled continuation. Leave uppercase
        // handling and the entire rest of ResourceLocation (including the DUMMY check) intact.
        var guard = new InsnList();
        guard.add(new InsnNode(ACONST_NULL));
        guard.add(new VarInsnNode(ASTORE, store.var));
        guard.add(new VarInsnNode(ILOAD, 0));
        guard.add(new IntInsnNode(BIPUSH, 'A'));
        guard.add(new JumpInsnNode(IF_ICMPLT, jump.label));
        guard.add(new VarInsnNode(ILOAD, 0));
        guard.add(new IntInsnNode(BIPUSH, 'Z'));
        guard.add(new JumpInsnNode(IF_ICMPGT, jump.label));
        path.instructions.insertBefore(c[0], guard);
    }
}
