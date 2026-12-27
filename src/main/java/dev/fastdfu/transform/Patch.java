package dev.fastdfu.transform;

import dev.fastdfu.Options;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static org.objectweb.asm.Opcodes.*;

/** Shared by the production Mixin anchors and the isolated differential test class path. */
public final class Patch {
    private static final String S = "com/mojang/serialization/", R = S + "codecs/RecordCodecBuilder";
    private static final String CODEC = S + "Codec", INSTANCE = R + "$Instance";
    private static final String OBJ = "Ljava/lang/Object;", FN = "Ljava/util/function/Function;";
    private static final String BUILDER = "L" + R + ";", MAP = "L" + S + "MapCodec;", MD = "L" + S + "MapDecoder;";
    private static final String RESULT = "L" + S + "DataResult;", OPS = "L" + S + "DynamicOps;";
    private static final String APP = "Lcom/mojang/datafixers/kinds/App;";
    private static final String AP4 = "(" + APP + APP + APP + APP + APP + ")" + APP;
    private static final String DECODE = "(" + OPS + "L" + S + "MapLike;)" + RESULT;
    private static final String DEV = "dev/fastdfu/", PLAN = DEV + "DecodePlan", P = "L" + PLAN + ";";
    private static final String STATE = "fastdfu$plan";
    private final Map<String, byte[]> originals = new HashMap<>();
    private final Map<String, String> anchors;

    public Patch() throws IOException {
        this(false, fingerprints());
    }

    // Mixin supplies binary names. Normalize our short manifest once instead of
    // allocating a new string for every target in a large modpack.
    static Map<String, String> fingerprints() throws IOException {
        var properties = new Properties();
        try (var in = resource("fastdfucodecs/classes.properties")) { properties.load(in); }
        var hashes = new HashMap<String, String>();
        for (var name : properties.stringPropertyNames()) {
            if (name.indexOf('.') >= 0) throw new IOException("Invalid DFU dependency " + name);
            hashes.put(name.replace('/', '.'), properties.getProperty(name));
        }
        return hashes;
    }

    Patch(boolean gameSide, Map<String, String> hashes) throws IOException {
        String decoder = new String(read("fastdfucodecs/decoder.txt"), StandardCharsets.UTF_8).strip();
        anchors = Options.PLAN
                ? Map.of(decoder, "DecodeAnchor", CODEC, "FieldAnchor", R, "FactoryAnchor", INSTANCE, "ApplyAnchor")
                : Map.of(decoder, "DecodeAnchor");
        for (var anchor : anchors.keySet()) {
            if (!hashes.containsKey(anchor.replace('/', '.'))) throw new IOException("Missing target fingerprints");
        }

        // Verify all dependencies on both loaders. Only the direct DFU transformer
        // ever re-reads the reference bytecode of its anchors.
        var digest = sha256();
        byte[] buffer = new byte[8192];
        for (var entry : hashes.entrySet()) {
            String name = entry.getKey().replace('.', '/');
            try (var in = resource(name + ".class")) {
                if (!gameSide && anchors.containsKey(name)) {
                    byte[] bytes = in.readAllBytes();
                    originals.put(name, bytes);
                    digest.update(bytes);
                } else {
                    for (int n; (n = in.read(buffer)) != -1;) digest.update(buffer, 0, n);
                }
            }
            // digest() resets the instance for the next dependency.
            if (!entry.getValue().equals(HexFormat.of().formatHex(digest.digest())))
                throw new IOException("DFU fingerprint changed: " + name);
        }
    }

    private static InputStream resource(String path) throws IOException {
        InputStream stream = Patch.class.getClassLoader().getResourceAsStream(path);
        if (stream == null) throw new IOException("Inaccessible resource " + path);
        return stream;
    }

    private static byte[] read(String path) throws IOException {
        try (var stream = resource(path)) { return stream.readAllBytes(); }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    public Map<String, String> anchors() { return anchors; }

    public void apply(ClassNode node) {
        byte[] bytes = originals.get(node.name);
        if (bytes == null) throw new IllegalStateException("Unrecognized target " + node.name);
        var reference = new ClassNode();
        new ClassReader(bytes).accept(reference, 0);
        // Check the entire selected set before changing even one instruction.
        var targets = new ArrayList<MethodNode>();
        if (node.name.equals(CODEC)) {
            targets.add(verified(node, reference, "fieldOf", "(Ljava/lang/String;)" + MAP));
        } else if (node.name.equals(R)) {
            targets.add(verified(node, reference, "create", "(" + FN + ")L" + CODEC + ";"));
            targets.add(verified(node, reference, "mapCodec", "(" + FN + ")" + MAP));
            targets.add(verified(node, reference, "of", "(" + FN + MAP + ")" + BUILDER));
            targets.add(verified(node, reference, "point", "(" + OBJ + ")" + BUILDER));
        } else if (node.name.equals(INSTANCE)) {
            targets.add(verified(node, reference, "ap4", AP4));
        } else {
            targets.add(verified(node, reference, "decode", DECODE));
            if (node.fields.stream().anyMatch(f -> f.name.equals(STATE)) ||
                    node.methods.stream().anyMatch(m -> m.name.equals("fastdfu$install")))
                throw new IllegalStateException("Duplicate plan on " + node.name);
        }
        for (var m : targets) {
            switch (m.name) {
                case "create", "mapCodec" -> {
                    var apply = invocation(m, "java/util/function/Function", "apply");
                    m.instructions.set(apply, call("Capture", "apply", "(" + FN + OBJ + ")" + OBJ));
                }
                case "of" -> record(m, 1, "of", OBJ + MAP);
                case "point" -> record(m, 0, "point", OBJ + OBJ);
                case "fieldOf" -> record(m, 0, "field", MAP + "L" + CODEC + ";");
                case "ap4" -> captureRoot(m);
                case "decode" -> decode(node, m);
                default -> throw new AssertionError(m.name);
            }
        }
    }

    private static MethodNode verified(ClassNode target, ClassNode ref, String name, String desc) {
        MethodNode actual = unique(target, name, desc);
        if (!Arrays.equals(code(actual), code(unique(ref, name, desc))))
            throw new IllegalStateException("Modified entry " + target.name + "." + name + desc);
        return actual;
    }

    // Normalize away frames, debug labels, and remapper metadata. Retain operands, order and bootstrap arguments.
    private static byte[] code(MethodNode method) {
        var w = new ClassWriter(0);
        w.visit(V17, ACC_PUBLIC, "Check", null, "java/lang/Object", null);
        var out = w.visitMethod(ACC_PUBLIC, "test", method.desc, null, null);
        out.visitCode();
        for (var insn : method.instructions) if (insn.getOpcode() >= 0) insn.accept(out);
        out.visitMaxs(0, 0);
        out.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static MethodNode unique(ClassNode node, String name, String desc) {
        var matches = node.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(desc)).toList();
        if (matches.size() != 1 || !matches.getFirst().tryCatchBlocks.isEmpty())
            throw new IllegalStateException("Unexpected method " + node.name + "." + name);
        return matches.getFirst();
    }

    private static MethodInsnNode invocation(MethodNode method, String owner, String name) {
        MethodInsnNode found = null;
        for (var i : method.instructions) {
            if (i instanceof MethodInsnNode call && call.name.equals(name) && call.owner.equals(owner)) {
                if (found != null) throw new IllegalStateException("Multiple calls to " + name);
                found = call;
            }
        }
        if (found == null) throw new IllegalStateException("Missing call to " + name);
        return found;
    }

    private static MethodInsnNode call(String owner, String name, String desc) {
        return new MethodInsnNode(INVOKESTATIC, DEV + owner, name, desc, false);
    }

    private static VarInsnNode load(int index) { return new VarInsnNode(ALOAD, index); }

    private static void record(MethodNode m, int arg, String name, String args) {
        var extra = new InsnList();
        extra.add(new InsnNode(DUP));
        extra.add(load(arg));
        extra.add(call("Capture", name, "(" + args + ")V"));
        beforeReturn(m, extra);
    }

    private static void beforeReturn(MethodNode m, InsnList extra) {
        for (var i : m.instructions) if (i.getOpcode() == ARETURN) {
            m.instructions.insertBefore(i, extra);
            m.maxStack += 10;
            return;
        }
        throw new IllegalStateException("Missing return " + m.name);
    }

    private static void captureRoot(MethodNode m) {
        // Instance is a nestmate of RecordCodecBuilder. The verified ap4 has five App arguments.
        var extra = new InsnList();
        extra.add(new InsnNode(DUP));
        extra.add(new InsnNode(DUP));
        extra.add(new FieldInsnNode(GETFIELD, R, "decoder", MD));
        extra.add(load(1));
        extra.add(load(1));
        extra.add(new TypeInsnNode(CHECKCAST, R));
        extra.add(new FieldInsnNode(GETFIELD, R, "decoder", MD));
        for (int n = 2; n <= 5; n++) extra.add(load(n));
        extra.add(call("Capture", "ap4", "(" + OBJ + MD + OBJ + MD + OBJ.repeat(4) + ")V"));
        beforeReturn(m, extra);
    }

    private static void decode(ClassNode n, MethodNode m) {
        if (Options.MERGE) {
            var ap4 = invocation(m, S + "DataResult$Instance", "ap4");
            m.instructions.insertBefore(ap4, load(1));
            m.instructions.set(ap4, call("Merge", "combine",
                    "(L" + S + "DataResult$Instance;" + RESULT.repeat(5) + OPS + ")" + RESULT));
            m.maxStack++;
        }
        if (!Options.PLAN) return;
        n.interfaces.add(DEV + "PlanTarget");
        n.fields.add(new FieldNode(ACC_PRIVATE | ACC_VOLATILE | ACC_SYNTHETIC, STATE, P, null, null));
        var setter = n.visitMethod(ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC, "fastdfu$install", "(" + P + ")V", null, null);
        setter.visitCode();
        setter.visitVarInsn(ALOAD, 0);
        setter.visitVarInsn(ALOAD, 1);
        setter.visitFieldInsn(PUTFIELD, n.name, STATE, P);
        setter.visitInsn(RETURN);
        setter.visitMaxs(2, 2);
        setter.visitEnd();

        var head = new InsnList();
        LabelNode fallback = new LabelNode(), cold = new LabelNode();
        head.add(load(0));
        head.add(new FieldInsnNode(GETFIELD, n.name, STATE, P));
        head.add(new JumpInsnNode(IFNULL, fallback));
        head.add(load(0));
        head.add(new FieldInsnNode(GETFIELD, n.name, STATE, P));
        head.add(load(1));
        head.add(load(2));
        head.add(new MethodInsnNode(INVOKEVIRTUAL, PLAN, "attempt", DECODE, false));
        head.add(new InsnNode(DUP));
        head.add(new JumpInsnNode(IFNULL, cold));
        head.add(new InsnNode(ARETURN));
        head.add(cold);
        head.add(new FrameNode(F_SAME1, 0, null, 1, new Object[]{S + "DataResult"}));
        head.add(new InsnNode(POP));
        head.add(fallback);
        head.add(new FrameNode(F_SAME, 0, null, 0, null));
        m.instructions.insert(head);
    }
}
