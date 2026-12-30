package net.minecraft.world.phys.shapes;

import dev.fastdfu.Stats;
import dev.fastdfu.transform.JoinPatch;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Arrays;
import net.minecraft.core.Direction.Axis;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Offline, dedicated empty working directory, two isolated copies of the actual named game classes.
 * Run 'seed' with 0.1.8, 'upgrade' and 'warm' with 0.1.9, then 'rollback' with 0.1.8.
 * A normal exit of the first JVM writes the v1 file. This fixture never edits a cache file.
 */
public final class CheckLegacyGrid {
    private static final String BASE = "net.minecraft.world.phys.shapes.DiscreteVoxelShape";
    private static final String CHILD = "net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape";

    private static ClassNode read(String name) throws Exception {
        var n = new ClassNode();
        new ClassReader(name).accept(n, ClassReader.SKIP_DEBUG);
        return n;
    }
    private static byte[] bytes(ClassNode n) {
        var writer = new ClassWriter(0);
        n.accept(writer);
        return writer.toByteArray();
    }
    private static ClassNode base(boolean legacy) throws Exception {
        var n = read(BASE);
        if (legacy) {
            // An observable third-party edit only in the original producer, never in the new consumer.
            var m = n.methods.stream().filter(i -> i.name.equals("isFullWide") && i.desc.equals("(III)Z"))
                    .findFirst().orElseThrow();
            m.instructions.clear();
            m.tryCatchBlocks.clear();
            m.instructions.add(new InsnNode(ICONST_0));
            m.instructions.add(new InsnNode(IRETURN));
            m.maxStack = 1;
        }
        return n;
    }
    private static byte[] patch(ClassNode parent, boolean legacy) throws Exception {
        var n = read(CHILD);
        if (legacy) {
            // Reflection keeps this source compilable after removal of the one-argument overload.
            JoinPatch.class.getMethod("apply", ClassNode.class).invoke(null, n);
        } else {
            Class<?> type = Class.forName("dev.fastdfu.transform.GridGuard");
            Object guard = type.getConstructor().newInstance();
            type.getMethod("observe", ClassNode.class).invoke(guard, parent);
            if (!(boolean)type.getMethod("allow", ClassNode.class).invoke(guard, n))
                throw new AssertionError("Use a supported named NeoForge game classpath");
            JoinPatch.class.getMethod("apply", ClassNode.class, type).invoke(null, n, guard);
        }
        return bytes(n);
    }
    private static long[] run(byte[] parent, byte[] replacement) throws Exception {
        var paths = System.getProperty("java.class.path").split(File.pathSeparator);
        URL[] urls = new URL[paths.length];
        for (int i=0; i<urls.length; i++) urls[i] = Path.of(paths[i]).toUri().toURL();
        var thread = Thread.currentThread();
        var original = thread.getContextClassLoader();
        // The hook may resolve VoxelCache classes on shutdown, as in scripts/Check-VoxelCache.java.
        var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (name.equals(BASE)) return defineClass(name, parent, 0, parent.length);
                if (name.equals(CHILD) && replacement != null)
                    return defineClass(name, replacement, 0, replacement.length);
                return super.findClass(name);
            }
        };
        try {
            thread.setContextClassLoader(loader);
            var test = Class.forName("net.minecraft.world.phys.shapes.LegacyGridCase", true, loader);
            var method = test.getDeclaredMethod("run");
            method.setAccessible(true);
            return (long[])method.invoke(null);
        } finally {
            thread.setContextClassLoader(original);
        }
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !Boolean.getBoolean("fastdfucodecs.diagnostics"))
            throw new IllegalArgumentException("Use -Dfastdfucodecs.diagnostics=true and seed, upgrade, warm or rollback");
        boolean legacy = switch (args[0]) {
            case "seed", "rollback" -> true;
            case "upgrade", "warm" -> false;
            default -> throw new IllegalArgumentException(args[0]);
        };
        var p = base(legacy);
        byte[] body = bytes(p);
        long[] expected = run(body, null);
        long[] actual = run(body, patch(p, legacy));
        System.out.printf("mode=%s control=%s actual=%s%n", args[0], Arrays.toString(expected), Arrays.toString(actual));
        if (expected[0] != (legacy ? 0 : 1024)) throw new AssertionError("Bad control");
        if (!Arrays.equals(expected, 0, 7, actual, 0, 7))
            throw new AssertionError("Reused a different producer's result");
        if (actual[7] == 0) throw new AssertionError("Join interception missing");
        if ("warm".equals(args[0]) || "rollback".equals(args[0])) {
            if (actual[8] != 1 || actual[9] != 0) throw new AssertionError("Expected only the current writer's disk hit");
        } else if (actual[8] != 0 || actual[9] != 1) {
            throw new AssertionError("Expected one new entry in a separate cache generation");
        }
    }
}

final class LegacyGridCase {
    static long[] run() {
        var left = new BitSetDiscreteVoxelShape(8,8,16);
        var right = new BitSetDiscreteVoxelShape(1,1,1);
        right.fill(0,0,0);
        var x = new DiscreteCubeMerger(8,1);
        var y = new DiscreteCubeMerger(8,1);
        var z = new DiscreteCubeMerger(16,1);
        var or = BooleanOp.OR;
        long intercept = Stats.JOIN_OR.count(), disk = Stats.JOIN_DISK_HIT.count(), stores = Stats.JOIN_STORED.count();
        var out = BitSetDiscreteVoxelShape.join(left, right, x, y, z, or);
        int filled = 0;
        for (int i=0; i<8; i++) for (int j=0; j<8; j++) for (int k=0; k<16; k++)
            if (out.isFull(i,j,k)) filled++;
        return new long[]{filled, out.firstFull(Axis.X), out.firstFull(Axis.Y), out.firstFull(Axis.Z),
                out.lastFull(Axis.X), out.lastFull(Axis.Y), out.lastFull(Axis.Z), Stats.JOIN_OR.count()-intercept,
                Stats.JOIN_DISK_HIT.count()-disk, Stats.JOIN_STORED.count()-stores};
    }
}
