package dev.fastdfu.transform;

import dev.fastdfu.Options;
import org.objectweb.asm.Label;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static org.objectweb.asm.Opcodes.*;

/** Specialize reader construction only at audited JSON consumers. Keep the original reader available. */
public final class JsonPatch {
    private static final String MC = "net/minecraft/", RES = MC + "server/packs/resources/";
    private static final String SOURCE = "dev/fastdfu/JsonSource", OPEN = "fastdfu$openJson", BRIDGE = "fastdfu$readJson";
    private static final String READER = "java/io/BufferedReader", UTF = "java/io/InputStreamReader";
    private static final String READ = "()Ljava/io/BufferedReader;", STREAM = "()Ljava/io/InputStream;";
    private static final String PARSE = "(Ljava/io/Reader;)Lcom/google/gson/JsonElement;";
    private static final String SCAN = "(L" + RES + "ResourceManager;Lnet/minecraft/resources/FileToIdConverter;"
        + "Lcom/mojang/serialization/DynamicOps;Lcom/mojang/serialization/Codec;Ljava/util/Map;";
    private static final String MODIFIER = "scanDirectoryWithModifier";
    private static final String[] IO = {"java/io/IOException"};
    private final boolean intermediary;
    private final String resource, read, open;

    private JsonPatch(boolean intermediary) {
        this.intermediary = intermediary;
        resource = intermediary ? MC + "class_3298" : RES + "Resource";
        read = intermediary ? "method_43039" : "openAsReader";
        open = intermediary ? "method_14482" : "open";
    }

    public static void apply(ClassNode node) {
        if (node.interfaces.contains(SOURCE) || node.methods.stream().anyMatch(m -> m.name.equals(OPEN) || m.name.equals(BRIDGE)))
            throw new IllegalStateException("Duplicate JSON patch " + node.name);
        var patch = new JsonPatch(node.name.startsWith(MC + "class_"));
        if (node.name.equals(patch.resource)) patch.source(node);
        else patch.consumer(node);
    }

    private void source(ClassNode node) {
        String supplier = intermediary ? MC + "class_7367" : RES + "IoSupplier";
        var stream = body(node, open, STREAM, 5);
        check(load(stream.get(0), 0) && field(stream.get(1), GETFIELD, resource,
                intermediary ? "field_38685" : "streamSupplier", "L" + supplier + ";")
            && call(stream.get(2), INVOKEINTERFACE, supplier, "get", "()Ljava/lang/Object;")
            && type(stream.get(3), CHECKCAST, "java/io/InputStream") && stream.get(4).getOpcode() == ARETURN, "open");
        var ops = body(node, read, READ, 10);
        check(type(ops.get(0), NEW, READER) && ops.get(1).getOpcode() == DUP
            && type(ops.get(2), NEW, UTF) && ops.get(3).getOpcode() == DUP
            && load(ops.get(4), 0) && call(ops.get(5), INVOKEVIRTUAL, resource, open, STREAM)
            && field(ops.get(6), GETSTATIC, "java/nio/charset/StandardCharsets", "UTF_8", "Ljava/nio/charset/Charset;")
            && call(ops.get(7), INVOKESPECIAL, UTF, "<init>", "(Ljava/io/InputStream;Ljava/nio/charset/Charset;)V")
            && call(ops.get(8), INVOKESPECIAL, READER, "<init>", "(Ljava/io/Reader;)V")
            && ops.get(9).getOpcode() == ARETURN, "openAsReader");

        node.interfaces.add(SOURCE);
        var out = node.visitMethod(ACC_PUBLIC | ACC_SYNTHETIC, OPEN, READ, null, IO);
        out.visitCode();
        if (Options.JSON_INPUT && !intermediary && node.version == V21) {
            // 1.21.1 NeoForge only. Retain the exact virtual Resource.open call,
            // original consumer, parser and try-with-resources close path.
            ops.get(4).accept(out);
            ops.get(5).accept(out);
            out.visitMethodInsn(INVOKESTATIC, "dev/fastdfu/JsonInput", "open",
                    "(Ljava/io/InputStream;)Ljava/io/BufferedReader;", false);
        } else {
            for (int i = 0; i < 8; i++) ops.get(i).accept(out);
            out.visitIntInsn(SIPUSH, 1024);
            out.visitMethodInsn(INVOKESPECIAL, READER, "<init>", "(Ljava/io/Reader;I)V", false);
        }
        out.visitMethodInsn(INVOKESTATIC, SOURCE, "opened", "()V", true);
        out.visitInsn(ARETURN);
        out.visitMaxs(6, 1);
        out.visitEnd();
    }

    private void consumer(ClassNode node) {
        var targets = new HashMap<String, MethodInsnNode>();
        boolean paired = node.name.equals(RES + "SimpleJsonResourceReloadListener")
            && node.methods.stream().anyMatch(m -> m.name.equals(MODIFIER));
        for (var m : node.methods) {
            var ops = instructions(m);
            for (int i = 0; i < ops.size(); i++) {
                if (!call(ops.get(i), INVOKEVIRTUAL, resource, read, READ)) continue;
                check(!targets.containsKey(m.name) && jsonUse(node, m, ops.subList(i + 1, ops.size()), paired),
                    node.name + "." + m.name);
                targets.put(m.name, (MethodInsnNode) ops.get(i));
            }
        }
        check(paired ? targets.keySet().equals(Set.of("scanDirectory", MODIFIER)) : targets.size() == 1,
            "unexpected JSON reader sites in " + node.name);
        String descriptor = "(L" + resource + ";)Ljava/io/BufferedReader;";
        var out = node.visitMethod(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, BRIDGE, descriptor, null, IO);
        out.visitCode();
        Label fallback = new Label();
        out.visitVarInsn(ALOAD, 0);
        out.visitTypeInsn(INSTANCEOF, SOURCE);
        out.visitJumpInsn(IFEQ, fallback);
        out.visitVarInsn(ALOAD, 0);
        out.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        out.visitLdcInsn(Type.getObjectType(resource));
        out.visitJumpInsn(IF_ACMPNE, fallback);
        out.visitVarInsn(ALOAD, 0);
        out.visitTypeInsn(CHECKCAST, SOURCE);
        out.visitMethodInsn(INVOKEINTERFACE, SOURCE, OPEN, READ, true);
        out.visitInsn(ARETURN);
        out.visitLabel(fallback);
        out.visitFrame(F_SAME, 0, null, 0, null);
        out.visitVarInsn(ALOAD, 0);
        targets.values().iterator().next().accept(out);
        out.visitInsn(ARETURN);
        out.visitMaxs(2, 1);
        out.visitEnd();
        for (var target : targets.values()) {
            target.setOpcode(INVOKESTATIC);
            target.owner = node.name;
            target.name = BRIDGE;
            target.desc = descriptor;
        }
    }

    private boolean jsonUse(ClassNode node, MethodNode method, List<AbstractInsnNode> next, boolean paired) {
        if (next.size() < 8 || !(next.getFirst() instanceof VarInsnNode store && store.getOpcode() == ASTORE)) return false;
        int slot = store.var;
        String manager = intermediary ? MC + "class_3300" : RES + "ResourceManager";
        String owner = node.name, name = method.name;
        if (owner.equals(intermediary ? MC + "class_3503" : MC + "tags/TagLoader")) {
            return name.equals(intermediary ? "method_33174" : "load")
                && method.desc.equals("(L" + manager + ";)Ljava/util/Map;") && load(next.get(1), slot)
                && (parser(next.get(2)) || (!intermediary && strict(next.get(2))));
        }
        if (owner.equals(intermediary ? MC + "class_7655" : MC + "resources/RegistryDataLoader")) {
            if (node.version != V21) return false;
            String signature = intermediary
                ? "(Lnet/minecraft/class_2385;Lcom/mojang/serialization/Decoder;Lnet/minecraft/class_6903;Lnet/minecraft/class_5321;Lnet/minecraft/class_3298;Lnet/minecraft/class_9248;)V"
                : "(Lnet/minecraft/core/WritableRegistry;Lcom/mojang/serialization/Decoder;Lnet/minecraft/resources/RegistryOps;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/server/packs/resources/Resource;Lnet/minecraft/core/RegistrationInfo;)V";
            return name.equals(intermediary ? "method_56915" : "loadElementFromResource")
                && method.desc.equals(signature) && load(next.get(1), slot) && parser(next.get(2));
        }
        if (!owner.equals(intermediary ? MC + "class_4309" : RES + "SimpleJsonResourceReloadListener")) return false;
        // NeoForge 26.1.2 has two coordinated entry points. Validate both before changing either.
        if (paired) {
            if (name.equals(MODIFIER) && method.desc.equals(SCAN + "Ljava/util/function/Consumer;)V"))
                return slot == 11 && load(next.get(1), 6) && load(next.get(2), 10) && load(next.get(3), slot)
                    && parser(next.get(4)) && call(next.get(5), INVOKEINTERFACE, "java/util/Map", "put",
                        "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
            return name.equals("scanDirectory") && method.desc.equals(SCAN + ")V")
                && conditionalCodec(method, next, slot) && parser(next.get(4));
        }
        if (name.equals(intermediary ? "method_51148" : "scanDirectory")
                && method.desc.equals("(L" + manager + ";Ljava/lang/String;Lcom/google/gson/Gson;Ljava/util/Map;)V")) {
            return load(next.get(1), 2) && load(next.get(2), slot) && next.get(3) instanceof LdcInsnNode type
                && Type.getObjectType("com/google/gson/JsonElement").equals(type.cst)
                && call(next.get(4), INVOKESTATIC, intermediary ? MC + "class_3518" : MC + "util/GsonHelper",
                    intermediary ? "method_15276" : "fromJson",
                    "(Lcom/google/gson/Gson;Ljava/io/Reader;Ljava/lang/Class;)Ljava/lang/Object;");
        }
        if (intermediary) return false;
        if (name.equals("scanDirectory") && strict(next.get(4)) && parseCodec(next.get(5))) {
            if (method.desc.equals(SCAN + ")Ljava/util/Map;")) return conditionalCodec(method, next, slot);
            return method.desc.equals(SCAN + ")V") && slot == 9
                && load(next.get(1), 3) && load(next.get(2), 2) && load(next.get(3), slot);
        }
        return name.equals("prepare") && method.desc.equals("(L" + manager + ";Lnet/minecraft/util/profiling/ProfilerFiller;)Ljava/util/Map;")
            && load(next.get(1), 0) && field(next.get(2), GETFIELD, owner, "codec", "Lcom/mojang/serialization/Codec;")
            && load(next.get(3), 0) && field(next.get(4), GETFIELD, owner, "ops", "Lcom/mojang/serialization/DynamicOps;")
            && load(next.get(5), slot) && strict(next.get(6));
    }

    private static boolean conditionalCodec(MethodNode method, List<AbstractInsnNode> next, int slot) {
        var ops = instructions(method);
        return (method.access & ACC_STATIC) != 0 && load(ops.getFirst(), 3)
            && call(ops.get(1), INVOKESTATIC, "net/neoforged/neoforge/common/conditions/ConditionalOps",
                "createConditionalCodec", "(Lcom/mojang/serialization/Codec;)Lcom/mojang/serialization/Codec;")
            && ops.get(2) instanceof VarInsnNode store && store.getOpcode() == ASTORE && store.var == 5
            && slot == 10 && load(next.get(1), 5) && load(next.get(2), 2) && load(next.get(3), slot)
            && parseCodec(next.get(5));
    }

    private static boolean parseCodec(AbstractInsnNode op) {
        return call(op, INVOKEINTERFACE, "com/mojang/serialization/Codec", "parse",
            "(Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;");
    }

    private static boolean parser(AbstractInsnNode op) {
        return call(op, INVOKESTATIC, "com/google/gson/JsonParser", "parseReader", PARSE);
    }

    private static boolean strict(AbstractInsnNode op) {
        return call(op, INVOKESTATIC, MC + "util/StrictJsonParser", "parse", PARSE);
    }

    private static List<AbstractInsnNode> instructions(MethodNode m) {
        return Arrays.stream(m.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
    }

    private static List<AbstractInsnNode> body(ClassNode node, String name, String desc, int size) {
        var methods = node.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(desc)).toList();
        check(methods.size() == 1, node.name + "." + name);
        var m = methods.getFirst();
        var ops = instructions(m);
        check((m.access & (ACC_PUBLIC | ACC_STATIC | ACC_SYNCHRONIZED)) == ACC_PUBLIC
            && m.tryCatchBlocks.isEmpty() && ops.size() == size, "modified " + name);
        return ops;
    }

    private static boolean type(AbstractInsnNode i, int op, String type) {
        return i instanceof TypeInsnNode n && n.getOpcode() == op && n.desc.equals(type);
    }

    private static boolean load(AbstractInsnNode i, int slot) {
        return i instanceof VarInsnNode n && i.getOpcode() == ALOAD && n.var == slot;
    }

    private static boolean field(AbstractInsnNode i, int op, String owner, String name, String desc) {
        return i instanceof FieldInsnNode n && i.getOpcode() == op && n.owner.equals(owner)
            && n.name.equals(name) && n.desc.equals(desc);
    }

    private static boolean call(AbstractInsnNode i, int op, String owner, String name, String desc) {
        return i instanceof MethodInsnNode n && i.getOpcode() == op && n.owner.equals(owner)
            && n.name.equals(name) && n.desc.equals(desc);
    }

    private static void check(boolean condition, String site) {
        if (!condition) throw new IllegalStateException("Unexpected JSON reader bytecode: " + site);
    }
}
