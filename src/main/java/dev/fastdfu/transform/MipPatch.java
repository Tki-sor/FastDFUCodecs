package dev.fastdfu.transform;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import java.util.List;

import static org.objectweb.asm.Opcodes.*;

/** Check the actual merged Sodium helper, then redirect only the equal-alpha call. */
public final class MipPatch {
    private static final String GENERATOR = "net/minecraft/client/renderer/texture/MipmapGenerator";
    private static final String SODIUM = "net/caffeinemc/mods/sodium/";
    private static final String MIXIN = SODIUM + "mixin/features/textures/mipmaps/MipmapGeneratorMixin";
    private static final String ABGR = "net/minecraft/util/FastColor$ABGR32";
    private static final String API = "dev/fastdfu/MipColors";
    private static final String BLEND = "L" + API + "$Blend;";
    private static final String AVERAGE = "(III)I";
    private static final Handle FACTORY = new Handle(H_INVOKESTATIC,"java/lang/invoke/LambdaMetafactory",
            "metafactory","(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
            +"Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
            +"Ljava/lang/invoke/CallSite;",false);
    private MipPatch() {}

    private static final class Pinned {
        static final byte[] mixin = RadioPatch.verified(MIXIN,
                "8B4BFB3E5F4E1F134A7EFC37D8F34082E719B4724D4FB53167450D52D0197E7A");
        static final boolean verified = mixin != null && RadioPatch.verified(SODIUM + "client/util/color/ColorSRGB",
                "B5E8A5B8571DA1FDA63B14BB6D69DBF5BD091B0A769BD16F09B1AA11F6ADC6C8") != null
                && (RadioPatch.verified(ABGR,"729030241F9EDFF50213806B3486E8BAF3B35A32F5601F4B34FDE02FE812D8BA") != null
                    || RadioPatch.verified(ABGR,"C287B1CD709FBD7498C4CA4FBDD4BDEDB74266A12C1CFD92A1927298C6DA6BBC") != null);
    }
    public static boolean available() { return Pinned.verified; }

    private static List<AbstractInsnNode> code(MethodNode method) {
        return java.util.Arrays.stream(method.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
    }

    // A private @Unique method can be renamed by Mixin. Compare every effective
    // instruction and reject new handlers, branches, calls or constants.
    private static boolean same(MethodNode m, List<AbstractInsnNode> original) {
        if (!m.desc.equals(AVERAGE) || !m.tryCatchBlocks.isEmpty()
                || (m.access & (ACC_PRIVATE | ACC_STATIC | ACC_SYNCHRONIZED)) != (ACC_PRIVATE | ACC_STATIC)) return false;
        var live = code(m);
        if (live.size() != original.size()) return false;
        for (int i = 0; i < live.size(); i++) {
            var a = live.get(i);
            var b = original.get(i);
            if (a.getOpcode() != b.getOpcode()) return false;
            if (a instanceof InsnNode && b instanceof InsnNode) continue;
            if (a instanceof VarInsnNode x && b instanceof VarInsnNode y && x.var == y.var) continue;
            if (a instanceof LdcInsnNode x && b instanceof LdcInsnNode y && x.cst.equals(y.cst)) continue;
            if (a instanceof MethodInsnNode x && b instanceof MethodInsnNode y && x.itf == y.itf
                    && x.owner.equals(y.owner) && x.name.equals(y.name) && x.desc.equals(y.desc)) continue;
            return false;
        }
        return true;
    }

    public static void apply(ClassNode owner) {
        if (!available() || !owner.name.equals(GENERATOR)) throw new IllegalStateException("Unknown mipmap generator");
        var source = new ClassNode();
        new ClassReader(Pinned.mixin).accept(source, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        var reference = code(source.methods.stream().filter(m -> m.name.equals("averageRgb")
                && m.desc.equals(AVERAGE)).findFirst().orElseThrow());
        var matching = owner.methods.stream().filter(m -> same(m, reference)).toList();
        if (matching.size() != 1) throw new IllegalStateException("Missing or modified Sodium average");
        String name = matching.getFirst().name;
        MethodInsnNode call = null;
        MethodNode caller = null;
        for (MethodNode m : owner.methods) {
            if (!m.desc.equals("(II)I") || (m.access & (ACC_PRIVATE | ACC_STATIC)) != (ACC_PRIVATE | ACC_STATIC)) continue;
            for (var node : m.instructions) {
                if (node instanceof MethodInsnNode c && c.getOpcode() == INVOKESTATIC && !c.itf
                        && c.owner.equals(GENERATOR) && c.name.equals(name) && c.desc.equals(AVERAGE)) {
                    if (call != null) throw new IllegalStateException("Duplicate Sodium blend");
                    caller = m;
                    call = c;
                }
            }
        }
        if (call == null) throw new IllegalStateException("Missing Sodium blend");
        var type = Type.getMethodType(AVERAGE);
        var handle = new Handle(H_INVOKESTATIC, GENERATOR, name, AVERAGE, false);
        caller.instructions.insertBefore(call, new InvokeDynamicInsnNode("apply", "()" + BLEND, FACTORY, type, handle, type));
        call.owner = API;
        call.name = "average";
        call.desc = "(III" + BLEND + ")I";
        caller.maxStack++;
    }
}
