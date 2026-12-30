package dev.fastdfu.transform;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Retain vanilla join's construction and bounds. Only replace the interior traversal when eligible. */
public final class JoinPatch {
    private static final String TARGET = "net/minecraft/world/phys/shapes/BitSetDiscreteVoxelShape";
    private static final String FAST = "fastdfu$join";
    private static final String CODE = "0523fa00d52b56b1cf147f89fd0e5722ae7b9c68de7b9108fef6c03dfcba68f2";
    private JoinPatch() {}

    // Accessors in Lithium and FerriteCore do not edit the implementation. Hash just the
    // relevant instructions and resolved indy handles, independent of debug info and field order.
    static String fingerprint(ClassNode node) {
        var writer = new ClassWriter(0);
        writer.visit(V21, ACC_PUBLIC, TARGET, null, "java/lang/Object", null);
        node.methods.stream().filter(m -> m.name.equals("join") || m.name.startsWith("lambda$join$")
                || m.name.equals("getIndex") || m.name.equals("isFull"))
                .sorted(java.util.Comparator.comparing(m -> m.name + m.desc)).forEach(m -> {
            if (!m.tryCatchBlocks.isEmpty() || (m.access & (ACC_NATIVE | ACC_SYNCHRONIZED | ACC_ABSTRACT)) != 0)
                throw new IllegalStateException("unexpected join handler or modifier");
            var sink = writer.visitMethod(m.access & ACC_STATIC, m.name, m.desc, null, null);
            sink.visitCode();
            m.instructions.resetLabels();
            try {
                for (var ins : m.instructions) {
                    if (ins instanceof FrameNode || ins instanceof LineNumberNode) continue;
                    ins.accept(sink);
                }
                sink.visitMaxs(0,0);
                sink.visitEnd();
            } finally { m.instructions.resetLabels(); }
        });
        writer.visitEnd();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(writer.toByteArray()));
        } catch (NoSuchAlgorithmException ex) { throw new AssertionError(ex); }
    }

    public static void apply(ClassNode node, GridGuard guard) {
        // Even collecting the axes touches getters in a different order. An unknown
        // layout must keep the original join and must not publish the copy helper.
        if (guard == null || !guard.allow(node))
            throw new IllegalStateException("unverified voxel layout");
        if (!node.name.equals(TARGET) || node.version != V21 || (node.access & ACC_FINAL) == 0
                || node.methods.stream().anyMatch(m -> m.name.equals(FAST) || m.name.equals("fastdfu$copyGrid")) || !CODE.equals(fingerprint(node)))
            throw new IllegalStateException("unexpected bitset join");
        var source = new ClassNode();
        try (var in = JoinPatch.class.getClassLoader().getResourceAsStream("fastdfucodecs/join.template")) {
            if (in == null) throw new IllegalStateException("missing join template");
            new ClassReader(in).accept(source, ClassReader.SKIP_DEBUG);
        } catch (IOException ex) { throw new IllegalStateException(ex); }
        MethodNode fast = source.methods.stream().filter(m -> m.name.equals(FAST)).findFirst().orElseThrow();
        MethodNode copy = source.methods.stream().filter(m -> m.name.equals("fastdfu$copyGrid")).findFirst().orElseThrow();
        MethodNode method = node.methods.stream().filter(m -> m.name.equals("join")).findFirst().orElseThrow();
        // Vanilla is straight-line code. Pre-existing frames can invalidate the
        // new append frame or give two frames the same bytecode offset.
        for (var op : method.instructions) if (op instanceof FrameNode)
            throw new IllegalStateException("unexpected frame in join");
        var code = java.util.Arrays.stream(method.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
        int pos = 0;
        while (pos < code.size() && !(code.get(pos) instanceof InvokeDynamicInsnNode)) pos++;
        if (pos < 8 || pos+2 >= code.size() || code.get(pos+2).getOpcode() != POP)
            throw new IllegalStateException("unknown bitset traversal");
        var call = new InsnList();
        for (int i = pos-8; i < pos; i++) {
            if (code.get(i).getOpcode() != ALOAD) throw new IllegalStateException("unknown join arguments");
            call.add(code.get(i).clone(null));
        }
        call.add(new MethodInsnNode(INVOKESTATIC, TARGET, FAST, fast.desc, false));
        var done = new LabelNode();
        call.add(new JumpInsnNode(IFNE, done));
        method.instructions.insertBefore(code.get(pos-8), call);
        method.instructions.insert(code.get(pos+2), done);
        method.instructions.insert(done, new FrameNode(F_APPEND, 2, new Object[]{TARGET,"[I"}, 0, null));
        fast.access |= ACC_SYNTHETIC;
        node.methods.add(fast);
        if (dev.fastdfu.Options.MERRY) {
            copy.access |= ACC_SYNTHETIC;
            node.methods.add(copy);
        }
    }
}
