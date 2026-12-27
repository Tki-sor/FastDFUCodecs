package dev.fastdfu.transform;

import java.util.Arrays;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** ModernFix NeoForge 5.27.26 for 1.21.1. Change only the private top-level location set's allocation. */
public final class ModelSetPatch {
    private static final String PACKAGE = "org/embeddedt/modernfix/neoforge/dynresources/";
    private static final String OWNER = PACKAGE + "ModelBakeEventHelper";
    private static final String FIELD = "topLevelModelLocations";
    private static final String SET = "Ljava/util/Set;";
    private static final String LINKED = "it/unimi/dsi/fastutil/objects/ObjectLinkedOpenHashSet";
    private static final String ORDERED = "dev/fastdfu/ModelLocations";

    private ModelSetPatch() {}

    // The assumption that nobody mutates the set once built also depends on the classes
    // receiving it as a Set. Verify their resources without defining any game classes.
    private static final class Pinned {
        static final byte[] helper = RadioPatch.verified(OWNER,
                "f6f64371bcc72a08065e7691bb36ac982dabede3ed78d43e2d9958d926adee71");
        static final boolean ready = helper != null
                && RadioPatch.verified(PACKAGE + "ModelLocationBuilder",
                    "efe18c388dad0f7ef924701989b71d67b325df11d39a489b7a466ce43b834292") != null
                && RadioPatch.verified(OWNER + "$EmulatedModelRegistry",
                    "9477959cb04e6b4f1e29fc66722730c433874abae3a19de190f92d6fabeefdb5") != null
                && RadioPatch.verified(OWNER + "$DynamicModelEntrySet",
                    "81d71b7175ed621f81792db023d226fd7276798388249675b679e33096292940") != null
                && RadioPatch.verified(OWNER + "$DynamicModelEntrySet$1",
                    "f33d12fd27b267f78bcd8827639ce5cad1e849ec7bf60c6ac338fe637b9917f2") != null
                && RadioPatch.verified(OWNER + "$DynamicModelEntrySet$DynamicModelEntry",
                    "6d5f5c22b240765a1a55ae59e54f484326c2e96099824e8c0b9a4efdc32142dd") != null;
    }

    public static boolean available() { return Pinned.ready; }

    public static void apply(ClassNode node) {
        if (!available() || !OWNER.equals(node.name) || node.fields.stream().noneMatch(f ->
                FIELD.equals(f.name) && SET.equals(f.desc) && f.access == (ACC_PRIVATE | ACC_FINAL)))
            throw new IllegalStateException("Unsupported model location set");

        var original = new ClassNode();
        new ClassReader(Pinned.helper).accept(original, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!Arrays.equals(RadioPatch.methods(original), RadioPatch.methods(node)))
            throw new IllegalStateException("Modified model bake helper");

        var init = node.methods.stream().filter(m -> "<init>".equals(m.name)
                && "(Ljava/util/Map;)V".equals(m.desc)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing model bake helper constructor"));
        var ops = Arrays.stream(init.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
        for (int i = 0; i + 7 < ops.size(); i++) {
            if (ops.get(i) instanceof TypeInsnNode type && type.getOpcode() == NEW && LINKED.equals(type.desc)
                    && ops.get(i + 1).getOpcode() == DUP && ops.get(i + 5).getOpcode() == IADD
                    && ops.get(i + 6) instanceof MethodInsnNode call && call.getOpcode() == INVOKESPECIAL
                    && LINKED.equals(call.owner) && "<init>".equals(call.name) && "(I)V".equals(call.desc)
                    && ops.get(i + 7) instanceof FieldInsnNode store && store.getOpcode() == PUTFIELD
                    && OWNER.equals(store.owner) && FIELD.equals(store.name) && SET.equals(store.desc)) {
                type.desc = ORDERED;
                call.owner = ORDERED;
                return;
            }
        }
        throw new IllegalStateException("Unexpected model location set allocation");
    }
}
