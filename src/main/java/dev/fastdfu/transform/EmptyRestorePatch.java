package dev.fastdfu.transform;

import dev.fastdfu.Options;
import java.util.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * The two empty singletons meet in restorePatch. FerriteCore already replaces the temporary
 * owned map with exactly that singleton at RETURN. Never replace the Item or owo callbacks.
 */
final class EmptyRestorePatch {
    private static final String OWNER = "net/minecraft/core/component/PatchedDataComponentMap";
    private static final String DATA = "net/minecraft/core/component/DataComponentPatch";
    private static final String F = "it/unimi/dsi/fastutil/objects/";
    private static final String MAP = F + "Reference2ObjectMap";
    private static final String REF = "L" + MAP + ";";
    private static final String SUB = "net/caffeinemc/mods/lithium/common/util/change_tracking/ChangeSubscriber";
    private static final String CI = "org/spongepowered/asm/mixin/injection/callback/CallbackInfo";
    private static final String CB = "(L" + CI + ";)V";
    private static final String RESTORE = "(L" + DATA + ";)V";
    private static final String INV = "$invasiveopts$invasiveOpts$accessories$roundabout_collection$updateChangeValue_restorePatch";

    private EmptyRestorePatch() {}

    // EmptyMapPatch has already checked the game class, array map, singleton and zero-length arrays.
    private static final Map<String,String> EXTRA = Map.of(
            "AbstractReference2ObjectMap", "e08338f251b044ce364eb0e1bc2631e68c054f3ba023918f7023ae5eb6b99a37",
            "Reference2ObjectMap", "7f5916400c7fde93b65cd213528e47e0d31b8f616660f022d3904a384fe718b3",
            "ObjectSets", "e92d7b63e13a394c6ac4e446effb0e1c9c7237ba79b08450a78afe6ee62040f7",
            "ObjectSets$EmptySet", "3ad8b0e2f40d1ed5bcedb49d104d4810a88aba77fcc88d0386cb9cf0e1cd548e",
            "ObjectCollections$EmptyCollection", "3f4d12d1391d26e032a0a9b8c0baad981a65123b147ae630d1ff8cc8bd2a8702",
            "ObjectIterators", "f2b38d16d93198d54e7e782e3498f998b2009764bda009acb2010cdaf1263612",
            "ObjectIterators$EmptyIterator", "2a58e22403a2c115f30a0c5bd363c4f1948637dbef17b306c285366bdfbe4510");

    static boolean conflicts(String name) {
        String n = name.replace('.', '/');
        return n.startsWith(F) && EXTRA.containsKey(n.substring(F.length()));
    }

    private static void require(boolean pass, String reason) {
        if (!pass) throw new IllegalStateException(reason);
    }

    private static MethodNode method(ClassNode c, String name, String desc, int access) {
        MethodNode found = null;
        for (var m : c.methods) if (name.equals(m.name)) {
            require(found == null && desc.equals(m.desc) && (m.access & ~ACC_SYNTHETIC) == access
                    && m.tryCatchBlocks.isEmpty(), name);
            found = m;
        }
        require(found != null, name);
        return found;
    }

    private static List<AbstractInsnNode> ops(MethodNode m) {
        var list = new ArrayList<AbstractInsnNode>();
        for (var i : m.instructions) if (i.getOpcode() >= 0) list.add(i);
        return list;
    }
    private static boolean load(AbstractInsnNode i, int slot) {
        return i instanceof VarInsnNode v && v.getOpcode() == ALOAD && v.var == slot;
    }
    private static boolean field(AbstractInsnNode i, int op, String owner, String name, String desc) {
        return i instanceof FieldInsnNode f && op == f.getOpcode() && owner.equals(f.owner)
                && name.equals(f.name) && desc.equals(f.desc);
    }
    private static boolean call(AbstractInsnNode i, int op, String owner, String name, String desc) {
        return i instanceof MethodInsnNode m && m.getOpcode() == op && owner.equals(m.owner)
                && name.equals(m.name) && desc.equals(m.desc) && m.itf == (op == INVOKEINTERFACE);
    }
    private static boolean jump(AbstractInsnNode i, int op, AbstractInsnNode target) {
        if (!(i instanceof JumpInsnNode j) || op != j.getOpcode()) return false;
        AbstractInsnNode next = j.label;
        while (next != null && next.getOpcode() < 0) next = next.getNext();
        return next == target;
    }
    private static MethodNode hook(ClassNode c, AbstractInsnNode op, String suffix, String desc) {
        require(op instanceof MethodInsnNode, suffix);
        var m = (MethodInsnNode)op;
        require(m.name.startsWith("handler$") && m.name.endsWith(suffix)
                && (call(m, INVOKESPECIAL, OWNER, m.name, desc) || call(m, INVOKEVIRTUAL, OWNER, m.name, desc)), suffix);
        return method(c, m.name, desc, ACC_PRIVATE);
    }

    private static void lithium(ClassNode c, MethodNode own, int head) {
        var a = ops(own);
        require(head == 3 && own.maxLocals == 1 && load(a.get(0), 0) && a.get(1).getOpcode() == ACONST_NULL, "ownership head");
        var h = ops(hook(c, a.get(2), "$lithium$trackBeforeChange", CB));
        String sub = "L" + SUB + ";";
        var fields = c.fields.stream().filter(f -> f.name.equals("subscriber")).toList();
        require(fields.size() == 1 && sub.equals(fields.getFirst().desc) && fields.getFirst().access == ACC_PRIVATE, "subscriber");
        int n = h.size();
        require((n == 9 || n == 10) && load(h.get(0),0) && field(h.get(1),GETFIELD,OWNER,"subscriber",sub)
                && jump(h.get(2),IFNULL,h.getLast()) && load(h.get(3),0)
                && field(h.get(4),GETFIELD,OWNER,"subscriber",sub) && load(h.get(5),0)
                && (n == 9 || (h.get(6) instanceof TypeInsnNode cast && cast.getOpcode() == CHECKCAST && OWNER.equals(cast.desc)))
                && h.get(n-3).getOpcode() == ICONST_0 && call(h.get(n-2),INVOKEINTERFACE,SUB,
                    "lithium$notify","(Ljava/lang/Object;I)V") && h.getLast().getOpcode() == RETURN, "subscriber body");
    }

    private static void ferrite(ClassNode c, AbstractInsnNode hook) {
        var f = ops(hook(c, hook, "$ferritecore$saveMemoryIfEmpty", CB));
        require(f.size() == 11 && load(f.get(0),0) && field(f.get(1),GETFIELD,OWNER,"patch",REF)
                && call(f.get(2),INVOKEINTERFACE,MAP,"isEmpty","()Z") && jump(f.get(3),IFEQ,f.get(10))
                && load(f.get(4),0) && call(f.get(5),INVOKESTATIC,MAP+"s","emptyMap","()"+REF)
                && field(f.get(6),PUTFIELD,OWNER,"patch",REF) && load(f.get(7),0)
                && f.get(8).getOpcode() == ICONST_1 && field(f.get(9),PUTFIELD,OWNER,"copyOnWrite","Z")
                && f.get(10).getOpcode() == RETURN, "empty canonicalization");
    }

    private static void frame(InsnList dst, LabelNode label, boolean expand) {
        dst.add(label);
        dst.add(expand ? new FrameNode(F_NEW, 2, new Object[]{OWNER,DATA}, 0, null)
                : new FrameNode(F_SAME, 0, null, 0, null));
    }

    // Called once and only from EmptyMapPatch, after validating every ownership opcode and frame.
    // The original method remains untouched. Its three-instruction Lithium prefix is copied once.
    private static InsnList inline(MethodNode own, LabelNode clear, LabelNode tail, boolean expanded) {
        var entry = new InsnList();
        var original = new LabelNode();
        var fallback = new LabelNode();
        // Subscribers run the unmodified call, with the original stack and any synchronous reentrancy.
        entry.add(new VarInsnNode(ALOAD,0));
        entry.add(new FieldInsnNode(GETFIELD,OWNER,"subscriber","L"+SUB+";"));
        entry.add(new JumpInsnNode(IFNONNULL,original));
        // Keep a noncanonical destination (including a user map with overrides) on that call as well.
        entry.add(new VarInsnNode(ALOAD,0));
        entry.add(new FieldInsnNode(GETFIELD,OWNER,"patch",REF));
        entry.add(new MethodInsnNode(INVOKESTATIC,MAP+"s","emptyMap","()"+REF,false));
        entry.add(new JumpInsnNode(IF_ACMPNE,original));

        var labels = new IdentityHashMap<LabelNode,LabelNode>();
        for (var i : own.instructions) if (i instanceof LabelNode l) labels.put(l,new LabelNode());
        var first = ops(own).get(3);
        for (var i : own.instructions) {
            if (i instanceof LineNumberNode) continue;
            if (i == first) {
                // The actual callback prefix is already in entry. Re-read ownership and both map
                // references after it. No operation on a custom map, even isEmpty(), is speculated.
                entry.add(new VarInsnNode(ALOAD,0));
                entry.add(new FieldInsnNode(GETFIELD,OWNER,"copyOnWrite","Z"));
                entry.add(new JumpInsnNode(IFEQ,clear));
                entry.add(new VarInsnNode(ALOAD,1));
                entry.add(new JumpInsnNode(IFNULL,fallback));
                entry.add(new VarInsnNode(ALOAD,0));
                entry.add(new FieldInsnNode(GETFIELD,OWNER,"patch",REF));
                entry.add(new MethodInsnNode(INVOKESTATIC,MAP+"s","emptyMap","()"+REF,false));
                entry.add(new JumpInsnNode(IF_ACMPNE,fallback));
                entry.add(new VarInsnNode(ALOAD,1));
                entry.add(new FieldInsnNode(GETFIELD,DATA,"map",REF));
                entry.add(new VarInsnNode(ALOAD,0));
                entry.add(new FieldInsnNode(GETFIELD,OWNER,"patch",REF));
                entry.add(new JumpInsnNode(IF_ACMPNE,fallback));
                if (Options.DIAGNOSTICS) {
                    entry.add(new FieldInsnNode(GETSTATIC,"dev/fastdfu/Stats","EMPTY_RESTORE","Ldev/fastdfu/Stats;"));
                    entry.add(new MethodInsnNode(INVOKEVIRTUAL,"dev/fastdfu/Stats","hit","()V",false));
                }
                entry.add(new JumpInsnNode(GOTO,tail));
                frame(entry,fallback,expanded);
            }
            if (i.getOpcode() == RETURN) {
                entry.add(new JumpInsnNode(GOTO,clear));
                continue;
            }
            var clone = i.clone(labels);
            if (clone instanceof FrameNode f && (f.type == F_NEW || f.type == F_FULL)) {
                require(f.local != null && f.local.equals(List.of(OWNER)), "ownership locals");
                f.local = new ArrayList<>(List.of(OWNER,DATA));
            }
            entry.add(clone);
        }
        frame(entry,original,expanded);
        return entry;
    }

    private static void bind(ClassNode c, MethodNode own, int head, boolean expanded) {
        var m = method(c,"restorePatch",RESTORE,ACC_PUBLIC);
        require(m.maxLocals == 2, "restore locals");
        var ops = ops(m);
        int start = ops.size() - 14;
        require(start == 0 || start == 4, "restore length " + ops.size());
        if (start == 4) {
            require(load(ops.get(0),0) && load(ops.get(1),1) && ops.get(2).getOpcode() == ACONST_NULL, "restore head");
            // This remains the first call regardless of any mutations or exceptions inside it.
            hook(c,ops.get(3),INV,"(L"+DATA+";L"+CI+";)V");
        }
        var x = ops.subList(start,ops.size());
        require(load(x.get(0),0) && call(x.get(1),INVOKEVIRTUAL,OWNER,"ensureMapOwnership","()V")
                && load(x.get(2),0) && field(x.get(3),GETFIELD,OWNER,"patch",REF)
                && call(x.get(4),INVOKEINTERFACE,MAP,"clear","()V")
                && load(x.get(5),0) && field(x.get(6),GETFIELD,OWNER,"patch",REF) && load(x.get(7),1)
                && field(x.get(8),GETFIELD,DATA,"map",REF) && call(x.get(9),INVOKEINTERFACE,MAP,"putAll","(Ljava/util/Map;)V")
                && load(x.get(10),0) && x.get(11).getOpcode() == ACONST_NULL && x.get(13).getOpcode() == RETURN, "restore body");
        for (var i : m.instructions) require(!(i instanceof FrameNode), "restore frames");
        ferrite(c,x.get(12));
        lithium(c,own,head);
        for (var pair : EXTRA.entrySet()) require(RadioPatch.verified(F+pair.getKey(),pair.getValue()) != null,pair.getKey());

        var clear = new LabelNode();
        var tail = new LabelNode();
        var entry = inline(own,clear,tail,expanded);
        var ready = new InsnList();
        var end = new InsnList();
        frame(ready, clear, expanded);
        frame(end, tail, expanded);
        // All verification and construction finished. Never mutate a tree on an unverified layout.
        m.instructions.insertBefore(x.get(0),entry);
        m.instructions.insertBefore(x.get(2),ready);
        m.instructions.insertBefore(x.get(10),end);
        m.maxStack = Math.max(m.maxStack,own.maxStack);
    }

    static void install(ClassNode c, MethodNode own, int head, boolean expanded) {
        if (!Options.EMPTY_RESTORE) return;
        try {
            bind(c,own,head,expanded);
            if (Options.DIAGNOSTICS) System.err.println("[fastdfucodecs] restore empty enabled");
        } catch (IllegalStateException unknown) {
            if (Options.DIAGNOSTICS) System.err.println("[fastdfucodecs] restore empty skipped " + unknown.getMessage());
        }
    }
}
