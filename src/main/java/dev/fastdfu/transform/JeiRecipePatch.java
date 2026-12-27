package dev.fastdfu.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** JEI 19.64.0.454. Specialize the temporary exact-only index, never the two persistent indexes. */
public final class JeiRecipePatch {
    private static final String PREFIX = "mezz/jei/library/recipes/collect/";
    private static final String OWNER = PREFIX + "RecipeMap";
    private static final String INDEX = PREFIX + "IngredientUidIndex";
    private static final String KEYS = "dev/fastdfu/JeiRecipeKeys";
    private static final String TYPE = "Lmezz/jei/api/ingredients/IIngredientType;";
    private static final String OBJECT = "Ljava/lang/Object;";
    private static final String SINK = "Ljava/util/function/BiConsumer;";
    private static final String READ = "fastdfu$collectUid";
    private static final String WRITE = "fastdfu$recordUid";

    private JeiRecipePatch() {}

    private static final class Pinned {
        static final byte[] owner = RadioPatch.verified(OWNER,
                "00443CE7874DE28771ABB126B8DFDD84E8C0129744E743C68381AFA5010A5075");
        private static final String MAP = "it/unimi/dsi/fastutil/objects/Object2ObjectOpenHashMap";
        static final boolean ready = owner != null && RadioPatch.verified(INDEX,
                "AE87CBC96901CE8886F8F7400E7CA66004A25235FAAAA968CE8313C2A0784C54") != null
                && RadioPatch.verified(PREFIX + "MatchBuckets",
                "354283B3CF63140C1C4A1E654560517DBB5C2F819023177BF17BC33F90FA511D") != null
                && RadioPatch.verified(MAP,
                "C501FF49D1265304BA9FBF706968EEC7E7924573C2965B5983FCF0012F748E8D") != null
                && RadioPatch.verified(MAP + "$MapEntrySet",
                "6930A53F188BE51C6C99953432C5611C5BD6BE53963989B10AC9AB66A24A13CF") != null
                && RadioPatch.verified("it/unimi/dsi/fastutil/objects/Object2ObjectMap",
                "D37079D6AF931C20C3A9890876495E012EAADA7086B0889CD1073191D3CF8BD0") != null
                && RadioPatch.verified("it/unimi/dsi/fastutil/HashCommon",
                "9CFFF8B44BCA75B0AFABF2E89714236B302369781B2E08AD159871882BCF08BC") != null;
    }

    public static boolean available() { return Pinned.ready; }

    private static MethodNode method(ClassNode owner, String name) {
        return owner.methods.stream().filter(m -> name.equals(m.name)).findFirst().orElseThrow(
                () -> new IllegalStateException("Missing JEI method " + name));
    }

    private static List<AbstractInsnNode> code(MethodNode method) {
        return Arrays.stream(method.instructions.toArray()).filter(op -> op.getOpcode() >= 0).toList();
    }

    // Both new methods copy straight-line code from JEI itself. Thus the exact
    // helper, subtype, recipe and category calls and the original callback order survive.
    private static MethodNode helper(String name, String desc, List<AbstractInsnNode> ops, int locals) {
        var out = new MethodNode(ACC_PRIVATE | ACC_SYNTHETIC, name, desc, null, null);
        for (var op : ops) out.instructions.add(op.clone(Map.of()));
        out.maxLocals = locals;
        out.maxStack = 5;
        return out;
    }

    public static void apply(ClassNode owner) {
        if (!available() || !OWNER.equals(owner.name) || owner.version != V21 ||
                owner.methods.stream().anyMatch(m -> m.name.equals(READ) || m.name.equals(WRITE)))
            throw new IllegalStateException("Unsupported JEI recipe map");
        var original = new ClassNode();
        new ClassReader(Pinned.owner).accept(original, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!Arrays.equals(RadioPatch.methods(original), RadioPatch.methods(owner)))
            throw new IllegalStateException("Modified JEI recipe map");

        var add = method(owner, "addRecipe");
        var ops = code(add);
        var reads = code(method(owner, "addRecipeIngredient"));
        var writes = code(method(owner, "lambda$addRecipe$1"));
        if (!(ops.getFirst() instanceof TypeInsnNode create) || !INDEX.equals(create.desc) ||
                !(ops.get(2) instanceof MethodInsnNode ctor) || !INDEX.equals(ctor.owner) ||
                !(ops.get(ops.size() - 9) instanceof MethodInsnNode read) || !read.name.equals("addRecipeIngredient") ||
                !(ops.get(ops.size() - 3) instanceof InvokeDynamicInsnNode accept) || !accept.name.equals("accept") ||
                !(ops.get(ops.size() - 2) instanceof MethodInsnNode emit) || !emit.name.equals("forEach") ||
                !(reads.get(reads.size() - 4) instanceof InvokeDynamicInsnNode factory) || !factory.name.equals("get") ||
                !(writes.get(2) instanceof JumpInsnNode guard) || guard.getOpcode() != IFNULL)
            throw new IllegalStateException("Unexpected JEI index shape");

        // The original supplier always returns Boolean.TRUE and the callback checks only
        // that exact() is non-null. Keep the source methods untouched for other callers.
        var collect = helper(READ, "(Lmezz/jei/api/ingredients/ITypedIngredient;L" + KEYS + ";)V",
                reads.subList(0, reads.size() - 4), 6);
        collect.visitMethodInsn(INVOKEVIRTUAL, KEYS, "add", "(" + OBJECT + OBJECT + ")V", false);
        collect.visitInsn(RETURN);
        var record = helper(WRITE, "(Lmezz/jei/api/recipe/RecipeType;" + OBJECT + TYPE + OBJECT + ")V",
                writes.subList(3, writes.size()), 5);
        owner.methods.add(collect);
        owner.methods.add(record);
        create.desc = KEYS;
        ctor.owner = KEYS;
        read.name = READ;
        read.desc = collect.desc;
        accept.desc = accept.desc.substring(0, accept.desc.indexOf(')') + 1) + SINK;
        accept.bsmArgs = new Object[] {
                Type.getMethodType("(" + OBJECT + OBJECT + ")V"),
                new Handle(H_INVOKEVIRTUAL, OWNER, WRITE, record.desc, false),
                Type.getMethodType("(" + TYPE + OBJECT + ")V")
        };
        emit.owner = KEYS;
        emit.desc = "(" + SINK + ")V";
        for (var op : add.instructions)
            if (op instanceof FrameNode f && f.local != null) Collections.replaceAll(f.local, INDEX, KEYS);
        if (add.localVariables != null) for (var local : add.localVariables) {
            if (local.index == 4) {
                local.desc = "L" + KEYS + ";";
                local.signature = null;
            }
        }
    }
}
