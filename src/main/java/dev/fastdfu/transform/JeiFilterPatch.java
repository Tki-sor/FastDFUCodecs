package dev.fastdfu.transform;

import java.util.Arrays;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * JEI asks MezzConfig for category visibility repeatedly with fresh lists of strings.
 * Specialize the pure round trip and its two consistency checks on fixed
 * string lists. Leave snapshot identity, sorting, listeners and I/O with MezzConfig.
 */
public final class JeiFilterPatch {
    private static final String BASE = "net/mezzdev/config/";
    private static final String OWNER = BASE + "sorting/SortingConfig";
    private static final String STRING_SERIALIZER = BASE + "serializers/StringSerializer";
    private static final String API = BASE + "api/value/serializer/";
    private static final String FIELD = "L" + API + "IConfigValueSerializer;";
    private static final String HELPER = "dev/fastdfu/JeiFilterStrings";

    private JeiFilterPatch() {}

    // MezzConfig 0.6.8 in ATM10. The embedded 0.6.6 also has these exact class files.
    private static final class Pinned {
        static final byte[] original = RadioPatch.verified(OWNER,
                "4bf889993939f2dd3000dd6da8aab20a54d39d6a93e5ef6da7f92ed6a8bf4e32");
        static final boolean ready = original != null
                && RadioPatch.verified(STRING_SERIALIZER,
                        "3846e9a504773bd1ed31d4300a334898a4dbe6781bdceb1b4337ff306b145d62") != null
                && RadioPatch.verified(BASE + "file/ConfigFileValueAdapter",
                        "a6ae7f3cb7d591714168028b064fa80f3bc858068b4e4525a668f6170ae53608") != null
                && RadioPatch.verified(BASE + "file/ConfigFileValueCodec",
                        "8a3f99e5f0432b8310276193f3b48211c47a035820cf59cf1de1d45c476d2906") != null
                && RadioPatch.verified(BASE + "serializers/DeserializeResult",
                        "96342a7cd4ab5d043938aab84eea6ea21875f61366e0b8fdfe92e14a82fdc665") != null
                && RadioPatch.verified(API + "IConfigValueSerializer",
                        "68251de4dca6599e65025c237dc8eb33657e4d95c862d161daa0cdf3d46cf49a") != null
                && RadioPatch.verified(API + "IDeserializeResult",
                        "59ffc241933038626a2cec594e960201816177581e4cc45e0faea70e76c9dba2") != null
                && RadioPatch.verified(API + "IDeserializeResult$1",
                        "a09eb83daf977c7d588d3b599c569aa43b42a19dc1c288918b9d69f1a81d70f7") != null;
    }

    public static boolean available() { return Pinned.ready; }

    public static void apply(ClassNode node) {
        if (!available() || !OWNER.equals(node.name)
                || node.fields.stream().noneMatch(f -> f.name.equals("serializer")
                && f.desc.equals(FIELD) && f.access == (ACC_PRIVATE | ACC_FINAL)))
            throw new IllegalStateException("Unsupported MezzConfig sorting configuration");
        var original = new ClassNode();
        new ClassReader(Pinned.original).accept(original, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!Arrays.equals(RadioPatch.methods(original), RadioPatch.methods(node)))
            throw new IllegalStateException("Modified MezzConfig sorting configuration");
        var method = node.methods.stream().filter(m -> m.name.equals("getSerializedIdentity")
                && m.desc.equals("(Ljava/lang/Object;)Ljava/lang/String;")).findFirst().orElseThrow();
        var groups = node.methods.stream().filter(m -> m.name.equals("validateSerializedIdentities")
                && m.desc.equals("(Ljava/util/List;)V") && m.access == ACC_PRIVATE).findFirst().orElseThrow();
        if (dev.fastdfu.Options.JEI_GROUPS) {
            var fallback = new LabelNode();
            var check = requireStrings(fallback);
            check.add(new VarInsnNode(ALOAD, 1));
            check.add(new MethodInsnNode(INVOKESTATIC, HELPER, "identityGroups", "(Ljava/util/List;)Z", false));
            check.add(new JumpInsnNode(IFEQ, fallback));
            check.add(new InsnNode(RETURN));
            check.add(fallback);
            check.add(entryFrame(groups, "java/util/List"));
            groups.instructions.insert(check);
            groups.maxStack = Math.max(groups.maxStack, 2);
        }

        // All constructors require a non-null serializer. No getstatic of INSTANCE here:
        // checking a custom serializer must not initialize the built-in one.
        var fallback = new LabelNode();
        var direct = requireStrings(fallback);
        direct.add(new VarInsnNode(ALOAD, 1));
        direct.add(new MethodInsnNode(INVOKESTATIC, HELPER, "unquoted", "(Ljava/lang/Object;)Z", false));
        direct.add(new JumpInsnNode(IFEQ, fallback));

        // StringSerializer accepts and returns that same string. A nonempty match of
        // SAFE_UNQUOTED_VALUE is valid UTF-8, unchanged by strip(), and contains no JSON
        // opening delimiter or control character. Both validated round trips are identities.
        direct.add(new VarInsnNode(ALOAD, 1));
        direct.add(new TypeInsnNode(CHECKCAST, "java/lang/String"));
        direct.add(new InsnNode(ARETURN));
        direct.add(fallback);
        direct.add(entryFrame(method, "java/lang/Object"));
        method.instructions.insert(direct);
        method.maxStack = Math.max(method.maxStack, 2);
    }

    private static InsnList requireStrings(LabelNode fallback) {
        var out = new InsnList();
        out.add(new VarInsnNode(ALOAD, 0));
        out.add(new FieldInsnNode(GETFIELD, OWNER, "serializer", FIELD));
        out.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false));
        out.add(new LdcInsnNode(Type.getObjectType(STRING_SERIALIZER)));
        out.add(new JumpInsnNode(IF_ACMPNE, fallback));
        return out;
    }

    private static FrameNode entryFrame(MethodNode method, String argument) {
        for (var op : method.instructions) if (op instanceof FrameNode frame && frame.type == F_NEW)
            return new FrameNode(F_NEW, 2, new Object[]{OWNER, argument}, 0, null);
        return new FrameNode(F_SAME, 0, null, 0, null);
    }
}
