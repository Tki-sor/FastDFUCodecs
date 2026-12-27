package dev.fastdfu.transform;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

import static org.objectweb.asm.Opcodes.*;

/** Optional NeoForge 1.21.1 compatibility hook for a blocking radio directory request. */
public final class RadioPatch {
    private static final String LOADER = "earth/terrarium/adastra/common/utils/radio/StationLoader";
    private static final String WEB = "com/teamresourceful/resourcefullib/common/utils/WebUtils";
    private static final String WORK = "dev/fastdfu/StationWork";
    private static final String JSON = "Lcom/google/gson/JsonObject;";
    private static final String ACTION = "fastdfu$loadStations";
    private static final String SUPPLIER = "Ljava/util/function/Supplier;";
    private static final String CONSUMER = "Ljava/util/function/Consumer;";
    private static final Handle LAMBDA = new Handle(H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory",
        "metafactory", "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
            + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
            + "Ljava/lang/invoke/CallSite;", false);

    private RadioPatch() {}

    // Check resources without defining any game or optional mod classes.
    private static final class Pinned {
        static final byte[] loader = verified(LOADER, "45f5e0954075efa9cb16d0db8cb10090ac9e91f7a8af763ef4a38c101fdbd407");
        static final boolean ready = loader != null && verified(WEB,
                "c7633ce7076bd5c6ae4bf069719c53a42824ceba396f457d61e15323871022d7") != null;
    }

    public static boolean available() { return Pinned.ready; }

    static byte[] verified(String name, String expected) {
        try (var in = RadioPatch.class.getClassLoader().getResourceAsStream(name + ".class")) {
            if (in == null) return null;
            byte[] bytes = in.readNBytes(65536);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            return Arrays.equals(hash, HexFormat.of().parseHex(expected)) ? bytes : null;
        } catch (IOException | SecurityException | NoSuchAlgorithmException unavailable) {
            return null;
        }
    }

    // Compare the live methods too. Ignore line numbers and stack-map representation (expanded vs compressed).
    static byte[] methods(ClassNode node) {
        var out = new ClassWriter(0);
        out.visit(V21, ACC_PUBLIC, LOADER, null, "java/lang/Object", null);
        for (MethodNode method : node.methods) {
            var sink = new MethodVisitor(ASM9, out.visitMethod(method.access, method.name, method.desc, null, null)) {
                @Override public void visitFrame(int type, int n, Object[] locals, int m, Object[] stack) {}
                @Override public void visitLineNumber(int line, Label label) {}
            };
            // The writer resolves label offsets. Keep those temporary offsets out of the real transform.
            method.instructions.resetLabels();
            try {
                sink.visitCode();
                for (var block : method.tryCatchBlocks) block.accept(sink);
                method.instructions.accept(sink);
                sink.visitMaxs(0, 0);
                sink.visitEnd();
            } finally {
                method.instructions.resetLabels();
            }
        }
        out.visitEnd();
        return out.toByteArray();
    }

    public static void apply(ClassNode node) {
        if (!available() || !LOADER.equals(node.name)) throw new IllegalStateException("Unverified station loader");
        var original = new ClassNode();
        new ClassReader(Pinned.loader).accept(original, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!Arrays.equals(methods(original), methods(node))) throw new IllegalStateException("Modified station loader");

        MethodNode init = method(node, "init");
        MethodNode stations = method(node, "stations"), hasStation = method(node, "hasStation");
        var ops = Arrays.stream(init.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
        if (!(ops.get(0) instanceof MethodInsnNode read && read.name.equals("readLocalStations")
                && read.desc.equals("()" + JSON) && ops.get(1).getOpcode() == ASTORE))
            throw new IllegalStateException("Unexpected station initialization");

        // Retain the original request, decoding and list mutations in a private consumer. The local JSON
        // formerly introduced by the first ASTORE is now a method argument, including at the first frame.
        init.name = ACTION;
        init.access = ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC;
        init.desc = "(" + JSON + ")V";
        init.instructions.remove(read);
        init.instructions.remove(ops.get(1));
        for (var op : init.instructions) if (op instanceof FrameNode frame && frame.type == F_APPEND) {
            init.instructions.set(frame, new FrameNode(F_SAME, 0, null, 0, null));
            break;
        }

        var wrapper = node.visitMethod(ACC_PUBLIC | ACC_STATIC, "init", "()V", null, null);
        wrapper.visitCode();
        wrapper.visitInvokeDynamicInsn("get", "()" + SUPPLIER, LAMBDA, Type.getMethodType("()Ljava/lang/Object;"),
                new Handle(H_INVOKESTATIC, LOADER, read.name, read.desc, false), Type.getMethodType(read.desc));
        wrapper.visitInvokeDynamicInsn("accept", "()" + CONSUMER, LAMBDA, Type.getMethodType("(Ljava/lang/Object;)V"),
                new Handle(H_INVOKESTATIC, LOADER, ACTION, init.desc, false), Type.getMethodType(init.desc));
        wrapper.visitMethodInsn(INVOKESTATIC, WORK, "load", "(" + SUPPLIER + CONSUMER + ")V", false);
        wrapper.visitInsn(RETURN);
        wrapper.visitMaxs(2, 0);
        wrapper.visitEnd();
        stations.instructions.insert(new MethodInsnNode(INVOKESTATIC, WORK, "await", "()V", false));
        hasStation.instructions.insert(new MethodInsnNode(INVOKESTATIC, WORK, "await", "()V", false));
    }

    private static MethodNode method(ClassNode node, String name) {
        return node.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow();
    }
}
