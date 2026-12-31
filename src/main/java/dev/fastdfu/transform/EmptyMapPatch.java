package dev.fastdfu.transform;

import dev.fastdfu.Options;
import java.util.Arrays;
import java.util.List;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Specialize just the copy of fastutil's immutable empty singleton. */
public final class EmptyMapPatch {
    private static final String OWNER = "net/minecraft/core/component/PatchedDataComponentMap";
    private static final String METHOD = "ensureMapOwnership";
    private static final String F = "it/unimi/dsi/fastutil/objects/";
    private static final String MAP = F + "Reference2ObjectMap";
    private static final String DESC = "L" + MAP + ";";
    private static final String ARRAY = F + "Reference2ObjectArrayMap";
    private static final String CI = "org/spongepowered/asm/mixin/injection/callback/CallbackInfo";

    private EmptyMapPatch() {}

    // 1.21.1 NeoForge 21.1.238 merged and 21.1.259 client, fastutil 8.5.12.
    private static final class Pins {
        static final boolean ready =
                RadioPatch.verified(OWNER, "8e2e4f6d466ccefada14f1d8bbce7ff158cd2cdbd0f3ea17fa4bbe442aa5b76f") != null
                && RadioPatch.verified(ARRAY, "3068d729ea403b4cd9e92efb7d2a0ef08ae612f7c761384d3937bf9ce2fb14e5") != null
                && RadioPatch.verified(MAP+"s", "852d0c9d7b3c3da0f71d312f2e738c41296b1dfe6ed98e8cbbd0a77d28baf104") != null
                && RadioPatch.verified(MAP+"s$EmptyMap", "8d5b43fa773c7371f28132c1435658e8a3442fd914676132dd09b3c07ba58445") != null
                && RadioPatch.verified(F+"Reference2ObjectFunctions$EmptyFunction", "f8100c1852dec0f51784107c8ed66172fb137c663f6ea3a1f0b96df7d4b942a9") != null
                && RadioPatch.verified(F+"ObjectArrays", "05e029ac15735dc4932bb42bd9a1a22a491adb57fefdb02222d27913b34dc7ec") != null;
    }

    public static boolean available() { return Options.EMPTY_MAP && Pins.ready; }

    private static boolean self(AbstractInsnNode i) {
        return i instanceof VarInsnNode v && v.getOpcode() == ALOAD && v.var == 0;
    }

    private static boolean field(AbstractInsnNode i, int op, String name, String desc) {
        return i instanceof FieldInsnNode f && f.getOpcode() == op && OWNER.equals(f.owner)
                && name.equals(f.name) && desc.equals(f.desc);
    }

    private static boolean constructor(AbstractInsnNode i, String owner, String desc) {
        return i instanceof MethodInsnNode c && c.getOpcode() == INVOKESPECIAL && !c.itf
                && owner.equals(c.owner) && "<init>".equals(c.name) && desc.equals(c.desc);
    }

    private static boolean allocate(AbstractInsnNode i, String owner) {
        return i instanceof TypeInsnNode t && t.getOpcode() == NEW && owner.equals(t.desc);
    }

    private static AbstractInsnNode executable(AbstractInsnNode i) {
        while (i != null && i.getOpcode() < 0) i = i.getNext();
        return i;
    }

    private static boolean header(List<AbstractInsnNode> head) {
        if (head.isEmpty()) return true;
        // Lithium's non-cancellable @Inject(HEAD) must still run before both field reads.
        if ((head.size() != 7 && head.size() != 3) || !self(head.getFirst())
                || !(head.getLast() instanceof MethodInsnNode h) || h.itf || !OWNER.equals(h.owner)
                || !(h.getOpcode() == INVOKESPECIAL || h.getOpcode() == INVOKEVIRTUAL)
                || !h.name.startsWith("handler$") || !h.name.endsWith("$trackBeforeChange")
                || !("(L" + CI + ";)V").equals(h.desc)) return false;
        if (head.size() == 3) return head.get(1).getOpcode() == ACONST_NULL;
        return allocate(head.get(1), CI) && head.get(2).getOpcode() == DUP
                && head.get(3) instanceof LdcInsnNode id && METHOD.equals(id.cst)
                && head.get(4).getOpcode() == ICONST_0
                && constructor(head.get(5), CI, "(Ljava/lang/String;Z)V");
    }

    private static boolean hasField(ClassNode node, String name, String desc) {
        var fields = node.fields.stream().filter(f -> name.equals(f.name)).toList();
        if (fields.size() != 1 || !desc.equals(fields.getFirst().desc)) return false;
        int access = fields.getFirst().access;
        // ATM10 widens only copyOnWrite to public. Reject any additional flags on either field.
        return access == ACC_PRIVATE || (access == ACC_PUBLIC && "copyOnWrite".equals(name));
    }

    public static void apply(ClassNode node) { apply(node,false); }

    static void apply(ClassNode node, boolean restore) {
        if (!available() || !OWNER.equals(node.name) || node.version != V21
                || (node.access & (ACC_PUBLIC | ACC_FINAL | ACC_INTERFACE)) != (ACC_PUBLIC | ACC_FINAL)
                || !"java/lang/Object".equals(node.superName)
                || !hasField(node, "copyOnWrite", "Z") || !hasField(node, "patch", DESC))
            throw new IllegalStateException("Unverified component map");
        var methods = node.methods.stream().filter(m -> METHOD.equals(m.name)).toList();
        if (methods.size() != 1) throw new IllegalStateException("Missing or ambiguous ownership method");
        var m = methods.getFirst();
        var all = Arrays.stream(m.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
        int offset = all.size() - 14;
        if (!"()V".equals(m.desc) || m.access != ACC_PRIVATE || !m.tryCatchBlocks.isEmpty()
                || offset < 0 || !header(all.subList(0, offset)))
            throw new IllegalStateException("Changed ownership method");
        var ops = all.subList(offset, all.size());
        if (!self(ops.get(0)) || !field(ops.get(1), GETFIELD, "copyOnWrite", "Z")
                || !(ops.get(2) instanceof JumpInsnNode j) || j.getOpcode() != IFEQ
                || executable(j.label) != ops.get(13)
                || !self(ops.get(3)) || !allocate(ops.get(4), ARRAY) || ops.get(5).getOpcode() != DUP
                || !self(ops.get(6)) || !field(ops.get(7), GETFIELD, "patch", DESC)
                || !constructor(ops.get(8), ARRAY, "(" + DESC + ")V")
                || !field(ops.get(9), PUTFIELD, "patch", DESC) || !self(ops.get(10))
                || ops.get(11).getOpcode() != ICONST_0 || !field(ops.get(12), PUTFIELD, "copyOnWrite", "Z")
                || ops.get(13).getOpcode() != RETURN)
            throw new IllegalStateException("Changed ownership copy");
        boolean expanded = false, sawReturnFrame = false;
        for (var i : m.instructions) {
            if (i instanceof FrameNode frame) {
                if (sawReturnFrame || executable(i) != ops.get(13)
                        || (frame.type != F_SAME && frame.type != F_NEW)
                        || (frame.type == F_NEW && !List.of(OWNER).equals(frame.local))
                        || (frame.stack != null && !frame.stack.isEmpty()))
                    throw new IllegalStateException("Changed ownership frames");
                expanded = frame.type == F_NEW;
                sawReturnFrame = true;
            }
        }

        // Keep NEW, the original field read and the specialized non-singleton constructor in place.
        // On the empty arm only the source argument is discarded. The same fresh map is initialized
        // with shared zero-length arrays. The two stack entries refer to the same uninitialized NEW.
        var allocated = new LabelNode();
        var copy = new LabelNode();
        var store = new LabelNode();
        var branch = new InsnList();
        branch.add(new InsnNode(DUP));
        branch.add(new MethodInsnNode(INVOKESTATIC, MAP+"s", "emptyMap", "()" + DESC, false));
        branch.add(new JumpInsnNode(IF_ACMPNE, copy));
        branch.add(new InsnNode(POP));
        branch.add(new MethodInsnNode(INVOKESPECIAL, ARRAY, "<init>", "()V", false));
        if (Options.DIAGNOSTICS) {
            branch.add(new FieldInsnNode(GETSTATIC, "dev/fastdfu/Stats", "EMPTY_MAP", "Ldev/fastdfu/Stats;"));
            branch.add(new MethodInsnNode(INVOKEVIRTUAL, "dev/fastdfu/Stats", "hit", "()V", false));
        }
        branch.add(new JumpInsnNode(GOTO, store));
        branch.add(copy);
        int frameKind = expanded ? F_NEW : F_FULL;
        branch.add(new FrameNode(frameKind, 1, new Object[]{OWNER}, 4, new Object[]{OWNER, allocated, allocated, MAP}));
        m.instructions.insertBefore(ops.get(4), allocated);
        m.instructions.insertBefore(ops.get(8), branch);
        m.instructions.insertBefore(ops.get(9), store);
        m.instructions.insert(store, new FrameNode(frameKind, 1, new Object[]{OWNER}, 2, new Object[]{OWNER, ARRAY}));
        if (!sawReturnFrame) m.instructions.insertBefore(ops.get(13), new FrameNode(F_SAME, 0, null, 0, null));
        m.maxStack = Math.max(6, m.maxStack);
        if (restore) EmptyRestorePatch.install(node,m,offset,expanded);
    }
}
