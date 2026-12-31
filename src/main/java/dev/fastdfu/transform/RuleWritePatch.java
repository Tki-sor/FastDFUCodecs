package dev.fastdfu.transform;

import dev.fastdfu.Options;
import java.util.Arrays;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Guard GameRules.register in the presence of Twilight Forest's asynchronous registrations. */
public final class RuleWritePatch {
    private static final String OWNER = "net/minecraft/world/level/GameRules";
    private static final String FOREST = "twilightforest/init/TFGameRules";
    private static final String TYPES = "GAME_RULE_TYPES";
    private static final String MAP = "Ljava/util/Map;";
    private static final String PUT = "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String DESC = "(Ljava/lang/String;L" + OWNER + "$Category;L" + OWNER + "$Type;)L" + OWNER + "$Key;";
    private RuleWritePatch() {}

    private static final class Pinned {
        static final byte[] original = load();
        private static byte[] load() {
            if (RadioPatch.verified(FOREST,
                    "91E1309528FC4F99D75966306F93D0D8B022666B995D2A96EA641802A4EB8F82") == null) return null;
            byte[] game = RadioPatch.verified(OWNER,
                    "97F8F91B475095519CD3441D98D79585CB3A771FCC82BC7C8D5554E62CB34570");
            return game != null ? game : RadioPatch.verified(OWNER,
                    "1DCF80F62206663E1587D5A7403AF0F5D115527158305F12A78FD8FF3F9E6045");
        }
    }

    public static boolean available() {
        return Options.RULE_WRITES && Pinned.original != null;
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("Unverified GameRules registration");
    }

    private static MethodNode register(ClassNode node) {
        MethodNode result = null;
        for (var m : node.methods) if ("register".equals(m.name) && DESC.equals(m.desc)) {
            require(result == null && (m.access == (ACC_PRIVATE | ACC_STATIC) || m.access == (ACC_PUBLIC | ACC_STATIC)));
            result = m;
        }
        require(result != null && result.tryCatchBlocks.isEmpty());
        return result;
    }

    private static byte[] code(MethodNode method) {
        var selected = new ClassNode();
        selected.methods.add(method);
        return RadioPatch.methods(selected);
    }

    private static AbstractInsnNode previous(AbstractInsnNode insn) {
        do { insn = insn.getPrevious(); } while (insn != null && insn.getOpcode() < 0);
        return insn;
    }

    private static MethodNode extractor(ClassNode node) {
        MethodNode body = null;
        for (var m : node.methods) if ("lambda$static$0".equals(m.name)
                && ("(L" + OWNER + "$Key;)Ljava/lang/String;").equals(m.desc)) {
            require(body == null && m.tryCatchBlocks.isEmpty());
            body = m;
        }
        require(body != null);
        return body;
    }

    private static boolean knownComparator(MethodInsnNode make, ClassNode original) {
        if (!(previous(make) instanceof MethodInsnNode compare) || compare.getOpcode() != INVOKESTATIC || !compare.itf
                || !"java/util/Comparator".equals(compare.owner) || !"comparing".equals(compare.name)
                || !"(Ljava/util/function/Function;)Ljava/util/Comparator;".equals(compare.desc)
                || !(previous(compare) instanceof InvokeDynamicInsnNode function)) return false;
        for (var m : original.methods) if ("<clinit>".equals(m.name)) for (var i : m.instructions) {
            if (i instanceof FieldInsnNode f && i.getOpcode() == PUTSTATIC && TYPES.equals(f.name)) {
                var source = previous(previous(previous(i)));
                return source instanceof InvokeDynamicInsnNode fn && fn.name.equals(function.name)
                        && fn.desc.equals(function.desc) && fn.bsm.equals(function.bsm)
                        && Arrays.equals(fn.bsmArgs, function.bsmArgs);
            }
        }
        return false;
    }

    public static void apply(ClassNode node) {
        require(available() && OWNER.equals(node.name) && node.version == V21 && (node.access & ACC_INTERFACE) == 0);
        var original = new ClassNode();
        new ClassReader(Pinned.original).accept(original, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        require(Arrays.equals(code(extractor(original)), code(extractor(node))));
        int fields = 0, assignments = 0;
        for (var f : node.fields) if (TYPES.equals(f.name)) {
            require(MAP.equals(f.desc) && (f.access & (ACC_STATIC | ACC_FINAL)) == (ACC_STATIC | ACC_FINAL));
            fields++;
        }
        for (var m : node.methods) for (var i : m.instructions) {
            if (i instanceof FieldInsnNode f && f.getOpcode() == PUTSTATIC && OWNER.equals(f.owner) && TYPES.equals(f.name)) {
                require("<clinit>".equals(m.name) && MAP.equals(f.desc)
                        && previous(i) instanceof MethodInsnNode make && make.getOpcode() == INVOKESTATIC && !make.itf
                        && "com/google/common/collect/Maps".equals(make.owner) && "newTreeMap".equals(make.name)
                        && "(Ljava/util/Comparator;)Ljava/util/TreeMap;".equals(make.desc)
                        && knownComparator(make, original));
                assignments++;
            }
        }
        require(fields == 1 && assignments == 1);
        MethodNode before = register(original), live = register(node);
        // NeoForge's access transformer exposes this private method to mods.
        before.access = live.access;
        require(Arrays.equals(code(before), code(live)));
        MethodInsnNode target = null;
        for (var i : live.instructions) {
            if (i instanceof MethodInsnNode call && call.getOpcode() == INVOKEINTERFACE && call.itf
                    && "java/util/Map".equals(call.owner) && "put".equals(call.name) && PUT.equals(call.desc)) {
                require(target == null);
                target = call;
            }
        }
        require(target != null);
        live.instructions.set(target, new MethodInsnNode(INVOKESTATIC, "dev/fastdfu/RuleWrites", "put",
                "(" + MAP + PUT.substring(1), false));
    }
}
