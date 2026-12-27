import dev.fastdfu.transform.GamePatch;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;

/** Checks launcher-produced game bytecode using the exact adapter in the packaged mod. */
class CheckGameTargets {
    public static void main(String[] args) throws Exception {
        for (String file : args) {
            Path path = Path.of(file);
            try (var jar = new JarFile(path.toFile(), false)) {
                for (String suffix : List.of("Float", "Int")) {
                    String owner = "net/minecraft/util/valueproviders/ClampedNormal" + suffix;
                    var entry = jar.getEntry(owner + ".class");
                    if (entry == null) throw new AssertionError("Missing " + owner);
                    var node = new ClassNode();
                    try (var in = jar.getInputStream(entry)) {
                        new ClassReader(in).accept(node, 0);
                    }
                    GamePatch.apply(node);
                    var out = new ClassWriter(0);
                    node.accept(out);
                    var result = new ClassNode();
                    new ClassReader(out.toByteArray()).accept(result, 0);
                    int count = 0;
                    for (var method : result.methods) for (var op : method.instructions)
                        if (op instanceof MethodInsnNode call && call.owner.equals("dev/fastdfu/GameFactory")) count++;
                    if (count != 6) throw new AssertionError("Unexpected bridge count " + count);
                    try {
                        GamePatch.apply(result);
                        throw new AssertionError("Duplicate patch accepted");
                    } catch (IllegalStateException conflict) {
                        System.out.println(path.getFileName() + " " + owner + " redirects=6 duplicate=rejected");
                    }
                }
            }
        }
    }
}
