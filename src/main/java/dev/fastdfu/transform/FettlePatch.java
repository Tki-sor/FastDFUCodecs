package dev.fastdfu.transform;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

import static org.objectweb.asm.Opcodes.*;

/** Fettle 0.1.0 for NeoForge 1.21.1. One observation pair per plugin instance. */
public final class FettlePatch {
    private static final String INDEX = "com/tkisor/fettle/recipe/RecipeIndex";
    private static final String TYPE = INDEX + "$TypeIndex";
    private static final String ARENA = "dev/fastdfu/RecipeArena";
    private static final String TABLE = "L" + ARENA + ";";
    private static final String PAGES = "fastdfu$pages";

    private static final class Pinned {
        static final byte[] index = RadioPatch.verified(INDEX,
                "4b65d21d109fe75255d8a0bcff18270f02546d8deef48537fa35b4a55928e8fb");
        static final byte[] type = index == null ? null : RadioPatch.verified(TYPE,
                "2379516bc1141c28a855176e9eb19da2d83b2c6fb39fb1bd68d454dcb602ab99");
    }

    public static boolean available() { return Pinned.type != null; }

    static boolean anchor(String key) {
        return "FettleIndexAnchor".equals(key) || "FettleTypeAnchor".equals(key);
    }

    static boolean supports(String key, String target) {
        if (!anchor(key)) return false;
        String owner = "FettleIndexAnchor".equals(key) ? INDEX : TYPE;
        return owner.replace('/', '.').equals(target) && available();
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("Unverified Fettle recipe index or load order");
    }

    // Unseen -> observed -> consumed. A failed, duplicate or out-of-order
    // observation poisons this instance permanently. Do not retain a ClassNode.
    private int state;

    public synchronized void outer(ClassNode node) {
        int prior = state;
        state = -1;
        require(prior == 0 && available());
        check(node, INDEX, Pinned.index);
        state = 1;
    }

    public synchronized void apply(ClassNode node) {
        int prior = state;
        state = -1;
        require(prior == 1 && available());
        check(node, TYPE, Pinned.type);

        var finish = method(node, "finish", "()V");
        var mark = method(node, "mark", "(II)V");
        var candidates = method(node, "candidates", "(Lnet/minecraft/world/item/crafting/RecipeInput;[J)[J");
        var f = ops(finish);
        var m = ops(mark);
        var c = ops(candidates);
        int alloc = find(f, NEWARRAY);
        require(alloc > 0 && f.get(alloc - 1).getOpcode() == IMUL
                && f.get(alloc) instanceof IntInsnNode array && array.operand == T_LONG
                && f.get(alloc + 1) instanceof FieldInsnNode write && write.getOpcode() == PUTFIELD
                && TYPE.equals(write.owner) && "arena".equals(write.name) && "[J".equals(write.desc)
                && finish.maxLocals == 1);
        require(m.size() == 20 && m.get(10).getOpcode() == DUP2 && m.get(11).getOpcode() == LALOAD
                && m.get(17).getOpcode() == LOR && m.get(18).getOpcode() == LASTORE);
        int loop = -1;
        for (int i = 2; i < c.size(); i++) {
            if (c.get(i) instanceof VarInsnNode v && v.getOpcode() == ISTORE && v.var == 8) {
                require(loop < 0 && c.get(i - 1).getOpcode() == ICONST_0
                        && c.get(i - 2) instanceof VarInsnNode b && b.getOpcode() == ISTORE && b.var == 7);
                loop = i - 1;
            }
        }
        require(loop >= 0);

        // All guards precede the first edit. The three straight-line edits
        // introduce no branch target and require no frame recomputation.
        node.fields.add(new FieldNode(ACC_PRIVATE | ACC_SYNTHETIC, PAGES, TABLE, null, null));
        allocate(finish, f.get(alloc), f.get(alloc + 1));
        mark(mark, m);
        merge(candidates, c.get(loop));
    }

    private static MethodNode method(ClassNode node, String name, String desc) {
        var found = node.methods.stream().filter(m -> name.equals(m.name)).toList();
        require(found.size() == 1 && desc.equals(found.getFirst().desc));
        return found.getFirst();
    }

    private static List<AbstractInsnNode> ops(MethodNode method) {
        return Arrays.stream(method.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
    }

    private static int find(List<AbstractInsnNode> ops, int opcode) {
        for (int i = 0; i < ops.size(); i++) if (ops.get(i).getOpcode() == opcode) return i;
        return -1;
    }

    // Check both live classes, including every method (also constructors),
    // flags, descriptors, field layout, signatures, exception tables and nest.
    private static void check(ClassNode node, String owner, byte[] raw) {
        try {
            require(node != null && owner.equals(node.name) && node.version == V21);
            boolean expanded = false;
            for (var method : node.methods) for (var op : method.instructions)
                if (op instanceof FrameNode frame && frame.type == F_NEW) expanded = true;
            var original = new ClassNode();
            new ClassReader(raw).accept(original, expanded ? ClassReader.EXPAND_FRAMES : 0);
            require(node.access == original.access && Objects.equals(node.nestHostClass, original.nestHostClass)
                    && Objects.equals(node.nestMembers, original.nestMembers)
                    && node.fields.size() == original.fields.size() && node.methods.size() == original.methods.size()
                    && node.innerClasses.size() == original.innerClasses.size());
            // Check the full ASM flags before class-file serialization can
            // narrow them to u2. Unknown pseudo-flags are not supported.
            for (int i = 0; i < node.fields.size(); i++)
                require(node.fields.get(i).access == original.fields.get(i).access);
            for (int i = 0; i < node.methods.size(); i++)
                require(node.methods.get(i).access == original.methods.get(i).access);
            for (int i = 0; i < node.innerClasses.size(); i++) {
                var a = node.innerClasses.get(i);
                var b = original.innerClasses.get(i);
                require(a.access == b.access && Objects.equals(a.name, b.name)
                        && Objects.equals(a.outerName, b.outerName) && Objects.equals(a.innerName, b.innerName));
            }
            require(Arrays.equals(normalized(original), normalized(node)));
        } catch (IllegalStateException reject) {
            throw reject;
        } catch (RuntimeException malformed) {
            throw new IllegalStateException("Invalid Fettle recipe index class", malformed);
        }
    }

    // Re-emit both inputs with the same frame representation. Only source
    // mapping, line numbers and debug locals are irrelevant to this comparison.
    private static byte[] normalized(ClassNode node) {
        var writer = new ClassWriter(0);
        var filtered = new ClassVisitor(ASM9, writer) {
            @Override public void visitSource(String source, String debug) {}
            @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                    String signature, String[] exceptions) {
                var method = super.visitMethod(access, name, descriptor, signature, exceptions);
                return new MethodVisitor(ASM9, method) {
                    @Override public void visitLineNumber(int line, Label start) {}
                    @Override public void visitLocalVariable(String name, String descriptor, String signature,
                            Label start, Label end, int index) {}
                };
            }
        };
        for (var method : node.methods) method.instructions.resetLabels();
        try {
            node.accept(filtered);
            return writer.toByteArray();
        } finally {
            for (var method : node.methods) method.instructions.resetLabels();
        }
    }

    private static FieldInsnNode table() {
        return new FieldInsnNode(GETFIELD, TYPE, PAGES, TABLE);
    }

    // finish BCI 37. Stack before NEWARRAY is [this, original int length].
    // Assign both representations only after successful allocation. The
    // separate unindexed allocation and the original words calculation remain.
    private static void allocate(MethodNode method, AbstractInsnNode array, AbstractInsnNode store) {
        var before = new InsnList();
        before.add(new InsnNode(DUP));
        before.add(new VarInsnNode(ALOAD, 0));
        before.add(new FieldInsnNode(GETFIELD, TYPE, "itemCount", "I"));
        before.add(new VarInsnNode(ALOAD, 0));
        before.add(new FieldInsnNode(GETFIELD, TYPE, "words", "I"));
        before.add(new MethodInsnNode(INVOKESTATIC, ARENA, "create", "(III)" + TABLE, false));
        before.add(new VarInsnNode(ASTORE, 1));
        before.add(new VarInsnNode(ALOAD, 1));
        before.add(new MethodInsnNode(INVOKESTATIC, ARENA, "denseLength", "(I" + TABLE + ")I", false));
        method.instructions.insertBefore(array, before);
        var after = new InsnList();
        after.add(new VarInsnNode(ALOAD, 0));
        after.add(new VarInsnNode(ALOAD, 1));
        after.add(new FieldInsnNode(PUTFIELD, TYPE, PAGES, TABLE));
        method.instructions.insert(store, after);
        method.maxStack = Math.max(method.maxStack, 5);
        method.maxLocals = 2;
    }

    // mark BCI 15..24. Retain the exact index and bit arithmetic, replacing
    // only the primitive read/OR/write with a storage-aware equivalent.
    private static void mark(MethodNode method, List<AbstractInsnNode> ops) {
        var prefix = new InsnList();
        prefix.add(new VarInsnNode(ALOAD, 0));
        prefix.add(table());
        var code = method.instructions;
        code.insertBefore(ops.get(0), prefix);
        code.remove(ops.get(10));
        code.remove(ops.get(11));
        code.remove(ops.get(17));
        code.set(ops.get(18), new MethodInsnNode(INVOKESTATIC, ARENA, "mark", "(" + TABLE + "[JIJ)V", false));
        method.maxStack = Math.max(method.maxStack, 7);
    }

    // candidates BCI 130. After all slot callbacks and base calculation,
    // start the unchanged dense loop at 0, or at words after a paged OR.
    private static void merge(MethodNode method, AbstractInsnNode zero) {
        var call = new InsnList();
        call.add(new VarInsnNode(ALOAD, 0));
        call.add(table());
        call.add(new VarInsnNode(ALOAD, 2));
        call.add(new VarInsnNode(ILOAD, 7));
        call.add(new VarInsnNode(ALOAD, 0));
        call.add(new FieldInsnNode(GETFIELD, TYPE, "words", "I"));
        call.add(new MethodInsnNode(INVOKESTATIC, ARENA, "merge", "(" + TABLE + "[JII)I", false));
        method.instructions.insertBefore(zero, call);
        method.instructions.remove(zero);
        method.maxStack = Math.max(method.maxStack, 4);
    }
}
