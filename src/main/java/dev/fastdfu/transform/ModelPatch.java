package dev.fastdfu.transform;

import java.util.Arrays;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** ModernFix NeoForge 5.27.26 for 1.21.1. Keep each model constructor and Set.add call. */
public final class ModelPatch {
    private static final String OWNER = "org/embeddedt/modernfix/neoforge/dynresources/ModelLocationBuilder";
    private static final String CACHE = "dev/fastdfu/ModelVariants";
    private static final String FIELD = "fastdfu$variants";
    private static final String LIST = "Ljava/util/List;";
    private static final String BUILDER = "Ljava/lang/StringBuilder;";
    private static final byte[] ORIGINAL = RadioPatch.verified(OWNER,
            "EFE18C388DAD0F7EF924701989B71D67B325DF11D39A489B7A466CE43B834292");

    private ModelPatch() {}
    public static boolean available() { return ORIGINAL != null; }

    private static MethodNode method(ClassNode n, String name) {
        return n.methods.stream().filter(m -> m.name.equals(name)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing " + name));
    }

    private static MethodInsnNode call(MethodNode m, String owner, String name) {
        for (var i : m.instructions)
            if (i instanceof MethodInsnNode c && owner.equals(c.owner) && name.equals(c.name)) return c;
        throw new IllegalStateException("Missing " + name);
    }

    private static AbstractInsnNode before(AbstractInsnNode i, int count) {
        while (count-- > 0) {
            do { i = i.getPrevious(); } while (i != null && i.getOpcode() < 0);
            if (i == null) throw new IllegalStateException("Missing model instruction");
        }
        return i;
    }

    public static void apply(ClassNode node) {
        if (!available() || !OWNER.equals(node.name) || node.fields.stream().anyMatch(f -> FIELD.equals(f.name)))
            throw new IllegalStateException("Unsupported model builder");
        var reference = new ClassNode();
        new ClassReader(ORIGINAL).accept(reference, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!Arrays.equals(RadioPatch.methods(reference), RadioPatch.methods(node)))
            throw new IllegalStateException("Modified model builder");

        var init = method(node, "<init>");
        var end = Arrays.stream(init.instructions.toArray()).filter(i -> i.getOpcode() == RETURN).findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing builder constructor return"));
        var generate = method(node, "generateForBlock");
        var product = call(generate, "com/google/common/collect/Lists", "cartesianProduct");
        var start = before(call(generate, "java/lang/StringBuilder", "setLength"), 2);
        var model = call(generate, "net/minecraft/client/resources/model/ModelResourceLocation", "<init>");
        // ALOAD set, NEW model, DUP, ALOAD id, ALOAD builder, toString, <init>.
        var set = before(model, 6);
        var render = call(generate, "java/lang/StringBuilder", "toString");
        if (!(start instanceof VarInsnNode src && src.getOpcode() == ALOAD && src.var == 10)
                || !(set instanceof VarInsnNode dst && dst.getOpcode() == ALOAD && dst.var == 1)
                || before(model, 1) != render || generate.instructions.indexOf(start) >= generate.instructions.indexOf(set))
            throw new IllegalStateException("Unexpected model loop");

        node.fields.add(new FieldNode(ACC_PRIVATE | ACC_FINAL | ACC_SYNTHETIC, FIELD, "L" + CACHE + ";", null, null));
        var create = new InsnList();
        create.add(new VarInsnNode(ALOAD, 0));
        create.add(new TypeInsnNode(NEW, CACHE));
        create.add(new InsnNode(DUP));
        create.add(new MethodInsnNode(INVOKESPECIAL, CACHE, "<init>", "()V", false));
        create.add(new FieldInsnNode(PUTFIELD, OWNER, FIELD, "L" + CACHE + ";"));
        init.instructions.insertBefore(end, create);
        init.maxStack = Math.max(init.maxStack, 3);

        // Local 7 keeps the same erased List type and size. Its rows now return strings.
        var wrap = new InsnList();
        wrap.add(new VarInsnNode(ALOAD, 0));
        wrap.add(new FieldInsnNode(GETFIELD, OWNER, FIELD, "L" + CACHE + ";"));
        wrap.add(new InsnNode(SWAP));
        wrap.add(new VarInsnNode(ALOAD, 5));
        wrap.add(new VarInsnNode(ALOAD, 0));
        wrap.add(new FieldInsnNode(GETFIELD, OWNER, "builder", BUILDER));
        wrap.add(new MethodInsnNode(INVOKEVIRTUAL, CACHE, "rows", "(" + LIST + LIST + BUILDER + ")" + LIST, false));
        generate.instructions.insert(product, wrap);
        // Remove the inner string rendering loop, including its three stack-map frames.
        // Keep labels used by the local variable and line number tables.
        for (var i = start; i != set; ) {
            var next = i.getNext();
            if (i.getOpcode() >= 0 || i instanceof FrameNode) generate.instructions.remove(i);
            i = next;
        }
        if (generate.localVariables != null) generate.localVariables.removeIf(v -> v.index >= 12);
        var read = new InsnList();
        read.add(new VarInsnNode(ALOAD, 7));
        read.add(new VarInsnNode(ILOAD, 11));
        read.add(new MethodInsnNode(INVOKEINTERFACE, "java/util/List", "get", "(I)Ljava/lang/Object;", true));
        read.add(new TypeInsnNode(CHECKCAST, "java/lang/String"));
        generate.instructions.remove(before(render, 1));
        generate.instructions.insertBefore(render, read);
        generate.instructions.remove(render);
        generate.maxStack += 1;
    }
}
