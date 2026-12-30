package dev.fastdfu.transform;

import dev.fastdfu.Options;
import java.util.Arrays;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Apotheosis 8.9.0. Only the two terminal consumers of the canonical empty gem record. */
public final class EmptyGemsPatch {
    private static final String OWNER = "dev/shadowsoffire/apotheosis/socket/SocketedGems";
    private static final String EVENT = "dev/shadowsoffire/apothic_attributes/modifiers/StackAttributeModifiersEvent";
    private static final String LEVEL = "net/neoforged/neoforge/event/enchanting/GetEnchantmentLevelEvent";
    private static final String SELF = "L"+OWNER+";";
    private static final byte[] ORIGINAL = RadioPatch.verified(OWNER,
            "0c882fc6b6bbaad3dcabcf08571c37ca909b58067122f3492ce1b6f55dd128ea");

    private EmptyGemsPatch() {}

    public static boolean available() { return Options.EMPTY_GEMS && ORIGINAL != null; }

    private static boolean field(ClassNode n, String name, String desc, int access) {
        var matches = n.fields.stream().filter(f -> name.equals(f.name)).toList();
        return matches.size() == 1 && matches.getFirst().access == access && desc.equals(matches.getFirst().desc);
    }

    private static MethodNode terminal(ClassNode n, String name, String event) {
        var found = n.methods.stream().filter(m -> name.equals(m.name)).toList();
        if (found.size() != 1) throw new IllegalStateException("Ambiguous gem consumer");
        var method = found.getFirst();
        if (method.access != ACC_PUBLIC || !("(L"+event+";)V").equals(method.desc))
            throw new IllegalStateException("Changed gem consumer");
        for (var i : method.instructions) if (i instanceof FrameNode)
            throw new IllegalStateException("Unexpected gem consumer frame");
        return method;
    }

    public static void apply(ClassNode n) {
        if (!available() || !OWNER.equals(n.name) || n.version != V21 || !"java/lang/Record".equals(n.superName)
                || !field(n, "EMPTY", SELF, ACC_PUBLIC | ACC_STATIC | ACC_FINAL)
                || !field(n, "gems", "Lcom/google/common/collect/ImmutableList;", ACC_PRIVATE | ACC_FINAL))
            throw new IllegalStateException("Unverified SocketedGems");
        // The full comparison includes <clinit>, the record constructor, the stream factory,
        // both lambdas and both event consumers. An injected hook must prevent both edits.
        var original = new ClassNode();
        new ClassReader(ORIGINAL).accept(original, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (n.access != original.access || !Arrays.equals(RadioPatch.methods(n), RadioPatch.methods(original)))
            throw new IllegalStateException("Modified SocketedGems");
        var modifiers = terminal(n, "addModifiers", EVENT);
        var levels = terminal(n, "getEnchantmentLevels", LEVEL);
        guard(modifiers, EVENT);
        guard(levels, LEVEL);
    }

    private static void guard(MethodNode m, String event) {
        var keep = new LabelNode();
        var code = new InsnList();
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new FieldInsnNode(GETSTATIC, OWNER, "EMPTY", SELF));
        code.add(new JumpInsnNode(IF_ACMPNE, keep));
        if (Options.DIAGNOSTICS) {
            code.add(new FieldInsnNode(GETSTATIC, "dev/fastdfu/Stats", "EMPTY_GEMS", "Ldev/fastdfu/Stats;"));
            code.add(new MethodInsnNode(INVOKEVIRTUAL, "dev/fastdfu/Stats", "hit", "()V", false));
        }
        code.add(new InsnNode(RETURN));
        code.add(keep);
        code.add(new FrameNode(F_NEW, 2, new Object[]{OWNER, event}, 0, null));
        m.instructions.insert(code);
        m.maxStack = Math.max(m.maxStack, 2);
    }
}
