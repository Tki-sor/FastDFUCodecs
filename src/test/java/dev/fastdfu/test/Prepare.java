package dev.fastdfu.test;

import dev.fastdfu.transform.Patch;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import java.nio.file.*;
import dev.fastdfu.Options;

/** Development only. Place four transformed classes ahead of unmodified DFU in a fresh JVM. */
public final class Prepare {
    public static void main(String[] args) throws Exception {
        Path base = Path.of(args[0]);
        var patch = new Patch();
        var anchors = patch.anchors();
        if (anchors.size() != (Options.PLAN ? 4 : 1)) throw new AssertionError(anchors);
        for (String name : anchors.keySet()) {
            var node = new ClassNode();
            new ClassReader(name).accept(node, 0);
            patch.apply(node);
            try {
                patch.apply(node);
                throw new AssertionError("Accepted double patch " + name);
            } catch (IllegalStateException conflict) {
                if (!conflict.getMessage().startsWith("Modified entry")) throw conflict;
            }
            var w = new ClassWriter(0);
            node.accept(w);
            Path file = base.resolve(name + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, w.toByteArray());
        }
    }
}
