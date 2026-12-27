import dev.fastdfu.transform.CriterionPatch;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.jar.JarFile;

import static org.objectweb.asm.Opcodes.*;

/** Supply launcher-produced game JARs as arguments. Classpath needs the mod, ASM and ASM Tree. */
class CheckCriterion {
    static final String ADV = "net/minecraft/advancements/";
    static final String CODEC = "Lcom/mojang/serialization/Codec;";

    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("Expected game JAR paths");
        for (String file : args) {
            Path path = Path.of(file);
            try (var jar = new JarFile(path.toFile(), false)) {
                String owner = List.of(ADV + "Criterion", ADV + "triggers/Criterion", "net/minecraft/class_175")
                    .stream().filter(c -> jar.getEntry(c + ".class") != null).findFirst().orElseThrow();
                boolean intermediary = owner.equals("net/minecraft/class_175");
                String codec = intermediary ? "method_54937" : "codec";
                if (intermediary) {
                    checkTrigger(jar, "net/minecraft/class_2066", codec, "$class_2068", "field_47263", "net/minecraft/class_174", "field_1195");
                    checkTrigger(jar, "net/minecraft/class_2119", codec, "$class_2121", "field_47333", "net/minecraft/class_174", "field_1207");
                } else {
                    String prefix = List.of("critereon", "criterion", "triggers").stream().map(p -> ADV + p + "/")
                        .filter(p -> jar.getEntry(p + "InventoryChangeTrigger.class") != null).findFirst().orElseThrow();
                    String holder = owner.substring(0, owner.lastIndexOf('/') + 1) + "CriteriaTriggers";
                    checkTrigger(jar, prefix + "InventoryChangeTrigger", codec, "$TriggerInstance", "CODEC", holder, "INVENTORY_CHANGED");
                    checkTrigger(jar, prefix + "RecipeUnlockedTrigger", codec, "$TriggerInstance", "CODEC", holder, "RECIPE_UNLOCKED");
                }
                var node = read(jar, owner);
                CriterionPatch.apply(node);
                var out = new ClassWriter(0);
                node.accept(out);
                var result = new ClassNode();
                new ClassReader(out.toByteArray()).accept(result, 0);
                int bridge = 0, original = 0;
                for (var method : result.methods) for (var op : method.instructions) {
                    if (!(op instanceof MethodInsnNode call)) continue;
                    if (call.owner.equals("dev/fastdfu/CriterionCodecs") && call.name.equals("xmap")
                            && call.getOpcode() == INVOKESTATIC && method.maxStack >= 4) bridge++;
                    if (call.name.equals(codec) && call.desc.equals("()" + CODEC) && call.getOpcode() == INVOKEINTERFACE) original++;
                }
                if (bridge != 1 || original != 1) throw new AssertionError("Unexpected calls " + bridge + "/" + original);
                reject(result);
                var modified = read(jar, owner);
                for (var method : modified.methods) for (var op : method.instructions)
                    if (op instanceof MethodInsnNode call && call.name.equals(codec)) call.name += "Changed";
                reject(modified);
                var changedField = read(jar, owner);
                for (var method : changedField.methods) for (var op : method.instructions)
                    if (op instanceof FieldInsnNode field && field.getOpcode() == GETFIELD) field.name += "Changed";
                reject(changedField);
                System.out.println(path.getFileName() + " " + owner + " codec=1 redirects=1 triggers=2 duplicate/changed=rejected");
            }
        }
    }

    static ClassNode read(JarFile jar, String name) throws Exception {
        var node = new ClassNode();
        try (var in = jar.getInputStream(jar.getEntry(name + ".class"))) {
            new ClassReader(in).accept(node, 0);
        }
        return node;
    }

    static void checkTrigger(JarFile jar, String type, String method, String suffix, String field,
                             String holder, String singleton) throws Exception {
        var node = read(jar, type);
        var getter = node.methods.stream().filter(m -> m.name.equals(method) && m.desc.equals("()" + CODEC))
                .findFirst().orElseThrow();
        var ops = Arrays.stream(getter.instructions.toArray()).filter(op -> op.getOpcode() >= 0).toList();
        if (ops.size() != 2 || !(ops.getFirst() instanceof FieldInsnNode get) || get.getOpcode() != GETSTATIC
                || !get.owner.equals(type + suffix) || !get.name.equals(field) || !get.desc.equals(CODEC)
                || ops.getLast().getOpcode() != ARETURN) throw new AssertionError("Unexpected getter " + type);
        var instance = read(jar, type + suffix);
        constant(instance, field, CODEC);
        var clinit = instance.methods.stream().filter(m -> m.name.equals("<clinit>")).findFirst().orElseThrow();
        var init = Arrays.stream(clinit.instructions.toArray()).filter(op -> op.getOpcode() >= 0).toList();
        if (init.size() != 4 || !(init.getFirst() instanceof InvokeDynamicInsnNode lambda)
                || !lambda.desc.equals("()Ljava/util/function/Function;")
                || !(init.get(1) instanceof MethodInsnNode create) || create.getOpcode() != INVOKESTATIC
                || !create.owner.equals("com/mojang/serialization/codecs/RecordCodecBuilder") || !create.name.equals("create")
                || !create.desc.equals("(Ljava/util/function/Function;)" + CODEC)
                || !(init.get(2) instanceof FieldInsnNode put) || put.getOpcode() != PUTSTATIC
                || !put.owner.equals(instance.name) || !put.name.equals(field) || !put.desc.equals(CODEC)
                || init.getLast().getOpcode() != RETURN) throw new AssertionError("Unexpected CODEC factory " + type);
        constant(read(jar, holder), singleton, "L" + type + ";");
    }

    static void constant(ClassNode node, String name, String desc) {
        int flags = ACC_PUBLIC | ACC_STATIC | ACC_FINAL;
        if (node.fields.stream().noneMatch(f -> f.name.equals(name) && f.desc.equals(desc) && (f.access & flags) == flags))
            throw new AssertionError("Unexpected field " + node.name + "." + name);
    }

    static void reject(ClassNode node) {
        try {
            CriterionPatch.apply(node);
            throw new AssertionError("Unexpected bytecode accepted");
        } catch (IllegalStateException expected) {}
    }
}
