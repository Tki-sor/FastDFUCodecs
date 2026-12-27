package net.minecraft.world.phys.shapes;

import dev.fastdfu.Stats;
import dev.fastdfu.transform.JoinPatch;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.core.Direction.Axis;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

/**
 * Offline 1.21.1 NeoForge join differential, using two isolated copies of the named game.
 * Run from the project root in PowerShell 7 with JDK 21 after building the release JAR.
 *
 * $game = 'game-tests/build/1.21.1-neoforge/moddev'
 * $mod = (Get-ChildItem 'build/libs/*+1.21.1-neoforge.jar' | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
 * $cp = @($mod, "$game/artifacts/neoforge-21.1.238.jar", (Get-Content "$game/gameTestServerLegacyClasspath.txt" -Raw).Trim().Replace("`r","").Replace("`n",";")) -join ';'
 * # Optional Lithium test, set LITHIUM_JAR to the 0.15.4+mc1.21.1 NeoForge JAR.
 * if ($env:LITHIUM_JAR) { $cp += ";$env:LITHIUM_JAR" }
 * javac -proc:none -cp $cp -d build/join-check scripts/Check-Join.java
 * java -Xmx256m '-Dfastdfucodecs.diagnostics=true' -cp "build/join-check;$cp" net.minecraft.world.phys.shapes.CheckJoin
 */
class CheckJoin {
    private static final String TARGET = "net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape";
    private static final String MERGER = "net.minecraft.world.phys.shapes.IndexMerger";
    static final String LITHIUM = "net.caffeinemc.mods.lithium.common.shapes.pairs.LithiumDoublePairList";

    private static void reject(ClassNode node) {
        try {
            JoinPatch.apply(node);
            throw new AssertionError("Accepted duplicate or incompatible join");
        } catch (IllegalStateException expected) {
            // The guard must reject any changes to its audited instructions.
        }
    }

    private static byte[] transform() throws Exception {
        var node = new ClassNode();
        new ClassReader(TARGET).accept(node, 0);
        for (String name : List.of("join", "isFull", "getIndex", "lambda$join$0")) {
            var method = node.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow();
            var nop = new InsnNode(Opcodes.NOP);
            method.instructions.insert(nop);
            reject(node);
            method.instructions.remove(nop);
        }
        JoinPatch.apply(node);
        reject(node);
        int redirects = 0;
        for (var method : node.methods) if (method.name.equals("join")) {
            for (var op : method.instructions) {
                if (op instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                        && call.owner.equals(node.name) && call.name.equals("fastdfu$join")) redirects++;
            }
        }
        if (redirects != 1) throw new AssertionError("Unexpected join redirects " + redirects);
        var out = new ClassWriter(0);
        node.accept(out);
        return out.toByteArray();
    }

    // Reproduce Lithium's "public net.minecraft.world.phys.shapes.IndexMerger"
    // access transformer in both loaders only when Lithium is on the classpath.
    private static byte[] publicMerger() throws Exception {
        if (CheckJoin.class.getClassLoader().getResource(LITHIUM.replace('.', '/') + ".class") == null) return null;
        var node = new ClassNode();
        new ClassReader(MERGER).accept(node, 0);
        node.access |= Opcodes.ACC_PUBLIC;
        var out = new ClassWriter(0);
        node.accept(out);
        return out.toByteArray();
    }

    // Each loader resolves every Minecraft and mod class from the same classpath.
    // The only difference is the in-memory definition of the targeted class.
    private static long run(byte[] replacement, List<byte[]> observations) throws Exception {
        String[] paths = System.getProperty("java.class.path").split(File.pathSeparator);
        URL[] urls = new URL[paths.length];
        for (int i = 0; i < paths.length; i++) urls[i] = Path.of(paths[i]).toUri().toURL();
        var thread = Thread.currentThread();
        var original = thread.getContextClassLoader();
        byte[] access = publicMerger();
        try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (replacement != null && name.equals(TARGET))
                    return defineClass(name, replacement, 0, replacement.length);
                if (access != null && name.equals(MERGER))
                    return defineClass(name, access, 0, access.length);
                return super.findClass(name);
            }
        }) {
            thread.setContextClassLoader(loader);
            var cases = Class.forName("net.minecraft.world.phys.shapes.JoinCases", true, loader);
            var run = cases.getDeclaredMethod("run", boolean.class, boolean.class, List.class);
            run.setAccessible(true);
            return (long) run.invoke(null, replacement != null, access != null, observations);
        } catch (InvocationTargetException error) {
            throw new AssertionError("Join checks failed with patch=" + (replacement != null), error.getCause());
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    public static void main(String[] args) throws Exception {
        var vanilla = new ArrayList<byte[]>();
        var modified = new ArrayList<byte[]>();
        run(null, vanilla);
        long hits = run(transform(), modified);
        if (vanilla.size() != modified.size() || hits == 0)
            throw new AssertionError("Missing observations or optimized joins");
        var digest = MessageDigest.getInstance("SHA-256");
        for (int i = 0; i < vanilla.size(); i++) {
            if (!Arrays.equals(vanilla.get(i), modified.get(i))) throw new AssertionError("Different join at index " + i);
            digest.update(vanilla.get(i));
        }
        System.out.println("1.21.1 NeoForge join checks=" + vanilla.size() + " mismatches=0 JOIN_OR=" + hits);
        System.out.println("sha256=" + HexFormat.of().formatHex(digest.digest()));
    }
}

class JoinCases {
    private static final int SEED = 0xDF013;
    private static final Random RANDOM = new Random(SEED);
    // All eight operations for which op(false, false) is false.
    private static final BooleanOp[] OPS = {BooleanOp.OR, BooleanOp.AND, BooleanOp.ONLY_FIRST,
            BooleanOp.ONLY_SECOND, BooleanOp.NOT_SAME, BooleanOp.FIRST, BooleanOp.SECOND, BooleanOp.FALSE};
    private static List<byte[]> rows;
    private static MessageDigest hash;
    private static Stats optimized;
    private static int empty, traced, exceptions, listCalls;

    private static long hits() { return optimized == null ? 0 : optimized.count(); }

    private static void value(long number) {
        for (int i = 0; i < 8; i++, number >>>= 8) hash.update((byte) number);
    }

    // Preserve exact empty sentinels as well as every interior cell and all axis boundaries.
    private static void observe(DiscreteVoxelShape bits) {
        if (bits.isEmpty()) empty++;
        value(bits.isEmpty() ? 1 : 0);
        for (Axis axis : Axis.values()) {
            value(bits.getSize(axis));
            value(bits.firstFull(axis));
            value(bits.lastFull(axis));
        }
        for (int x = 0; x < bits.getXSize(); x++) for (int y = 0; y < bits.getYSize(); y++)
            for (int z = 0; z < bits.getZSize(); z++) hash.update((byte) (bits.isFull(x,y,z) ? 1 : 0));
        rows.add(hash.digest());
    }

    private static void compare(VoxelShape a, VoxelShape b) {
        for (BooleanOp op : OPS) {
            long before = hits();
            var result = Shapes.joinUnoptimized(a, b, op);
            if (op != BooleanOp.OR && before != hits()) throw new AssertionError("Unexpected operation optimized");
            value(result instanceof CubeVoxelShape ? 1 : 0);
            for (Axis axis : Axis.values()) {
                var coords = result.getCoords(axis);
                value(coords.size());
                for (int i = 0; i < coords.size(); i++) value(Double.doubleToRawLongBits(coords.getDouble(i)));
            }
            observe(result.shape);
        }
    }

    private static double[] coords(int n) {
        double[] points = new double[n + 1];
        points[0] = RANDOM.nextDouble() - 0.5;
        for (int i = 1; i <= n; i++) points[i] = points[i - 1] + (0.25 + RANDOM.nextDouble()) / n;
        return points;
    }

    private static VoxelShape grid(int density, boolean uniform) {
        int x = 1 << RANDOM.nextInt(4), y = 1 << RANDOM.nextInt(4), z = 1 << RANDOM.nextInt(4);
        var bits = new BitSetDiscreteVoxelShape(x, y, z);
        for (int i = 0; i < x; i++) for (int j = 0; j < y; j++) for (int k = 0; k < z; k++) {
            if (RANDOM.nextInt(10) < density) bits.fill(i, j, k);
        }
        return uniform ? new CubeVoxelShape(bits) : new ArrayVoxelShape(bits, coords(x), coords(y), coords(z));
    }

    // Custom merger traces every callback and its return value. An eager second
    // enumeration would be visible even if the resulting occupied cells matched.
    private record Traced(IndexMerger delegate, int axis) implements IndexMerger {
        public DoubleList getList() { throw new AssertionError("Unexpected getList"); }
        public int size() { value(10 + axis); return delegate.size(); }
        public boolean forMergedIndexes(IndexConsumer action) {
            value(20 + axis);
            return delegate.forMergedIndexes((a,b,i) -> {
                value(a); value(b); value(i);
                boolean result = action.merge(a,b,i);
                value(result ? 1 : 0);
                return result;
            });
        }
    }

    private static void direct(int width) {
        IndexMerger x = new DiscreteCubeMerger(2,2);
        IndexMerger y = new DiscreteCubeMerger(3,3);
        IndexMerger z = new DiscreteCubeMerger(width,width);
        var a = new BitSetDiscreteVoxelShape(2,3,width);
        var b = new BitSetDiscreteVoxelShape(2,3,width);
        long start = hits();
        observe(BitSetDiscreteVoxelShape.join(a,b,x,y,z,BooleanOp.OR));
        a.fill(1, 2, width - 1);
        observe(BitSetDiscreteVoxelShape.join(a,b,x,y,z,BooleanOp.OR));
        b.fill(0, 0, 0);
        observe(BitSetDiscreteVoxelShape.join(a,b,x,y,z,BooleanOp.OR));
        if (optimized != null && hits() - start != (width <= 512 ? 3 : 0))
            throw new AssertionError("Unexpected width guard " + width);
        long before = hits();
        observe(BitSetDiscreteVoxelShape.join(new SubShape(a,0,0,0,2,3,width), b,x,y,z,BooleanOp.OR));
        observe(BitSetDiscreteVoxelShape.join(a, new SubShape(b,0,0,0,2,3,width),x,y,z,BooleanOp.OR));
        for (int i = 0; i < 3; i++) {
            observe(BitSetDiscreteVoxelShape.join(a,b, i == 0 ? new Traced(x,0) : x,
                    i == 1 ? new Traced(y,1) : y, i == 2 ? new Traced(z,2) : z, BooleanOp.OR));
        }
        int[] calls = {0};
        BooleanOp custom = (left, right) -> {
            calls[0]++;
            hash.update((byte) ((left ? 2 : 0) | (right ? 1 : 0)));
            return left || right;
        };
        observe(BitSetDiscreteVoxelShape.join(a,b,x,y,z,custom));
        if (calls[0] != 6 * width) throw new AssertionError("Operation count " + calls[0]);
        traced += calls[0];
        calls[0] = 0;
        var marker = new IllegalArgumentException("intentional custom op failure");
        try {
            BitSetDiscreteVoxelShape.join(a,b,x,y,z,(left,right) -> {
                if (++calls[0] == 5) throw marker;
                return left && right;
            });
            throw new AssertionError("Custom operation exception swallowed");
        } catch (IllegalArgumentException expected) {
            if (expected != marker || calls[0] != 5) throw new AssertionError("Exception changed or retried");
            exceptions++;
        }
        if (before != hits()) throw new AssertionError("Custom merger, shape or operation optimized");
    }

    // These mergers keep caller-provided lists. Even a DoubleArrayList subclass
    // can make the order and number of size() calls observable.
    private static final class TracedCoords extends DoubleArrayList {
        private final int id;
        int visits;
        TracedCoords(int id) {
            super(new double[]{id, id + 0.25, id + 0.5});
            this.id = id;
        }
        @Override public int size() {
            value(100 + id);
            visits++;
            return super.size();
        }
    }

    private static void lists() {
        var a = new BitSetDiscreteVoxelShape(2,2,2);
        var b = new BitSetDiscreteVoxelShape(2,2,2);
        a.fill(1,1,1);
        b.fill(0,0,0);
        for (DoubleList list : List.of(new CubePointRange(2), new DoubleArrayList(new double[]{0,0.5,1}))) {
            var plain = new IdenticalMerger(list);
            long before = hits();
            observe(BitSetDiscreteVoxelShape.join(a,b,plain,plain,plain,BooleanOp.OR));
            if (optimized != null && hits() != before + 1) throw new AssertionError("Missed plain coordinates");
        }
        for (int axis = 0; axis < 3; axis++) for (int kind = 0; kind < 3; kind++) {
            var lower = new TracedCoords(0);
            var upper = new TracedCoords(1);
            var plain = new DiscreteCubeMerger(2,2);
            IndexMerger[] axes = {plain,plain,plain};
            axes[axis] = kind == 0 ? new IdenticalMerger(lower) : new NonOverlappingMerger(lower,upper, kind == 2);
            long before = hits();
            observe(BitSetDiscreteVoxelShape.join(a,b,axes[0],axes[1],axes[2],BooleanOp.OR));
            int expected = 1 + (1 << axis);
            if (hits() != before || lower.visits != expected || upper.visits != (kind == 0 ? 0 : expected))
                throw new AssertionError("Changed custom list handling at axis=" + axis + " kind=" + kind);
            listCalls += lower.visits + upper.visits;
        }
    }

    private static void lithium() throws Exception {
        var ctor = Class.forName(CheckJoin.LITHIUM).getConstructor(DoubleList.class, DoubleList.class,
                boolean.class, boolean.class);
        long before = hits();
        for (int n = 0; n < 128; n++) {
            var a = grid(1 + n % 10, false);
            var b = grid(10 - n % 10, false);
            var axes = new IndexMerger[3];
            for (var axis : Axis.values()) axes[axis.ordinal()] = (IndexMerger) ctor.newInstance(
                    a.getCoords(axis), b.getCoords(axis), true, true);
            observe(BitSetDiscreteVoxelShape.join(a.shape,b.shape,axes[0],axes[1],axes[2],BooleanOp.OR));
        }
        if (optimized != null && hits() == before) throw new AssertionError("Lithium never took fast path");
        System.out.println("Lithium pair-list checks=128 JOIN_OR=" + (hits() - before));
    }

    static long run(boolean patched, boolean hasLithium, List<byte[]> observations) throws Exception {
        if (patched) optimized = Stats.JOIN_OR;
        rows = observations;
        hash = MessageDigest.getInstance("SHA-256");
        for (int width : new int[]{1, 2, 3, 8, 31, 32, 63, 64, 65, 127, 128, 129, 511, 512, 513}) direct(width);
        lists();
        compare(Shapes.empty(), Shapes.block());
        compare(Shapes.INFINITY, Shapes.block());
        for (int i = 0; i < 512; i++) {
            compare(grid(i % 11, true), grid((i * 7 + 1) % 11, true));
            compare(grid(i % 11, false), grid((i * 5 + 2) % 11, false));
            var box = Shapes.box(0, 0, 0, 0.75, 1, 0.5);
            double boundary = 0.75 + (i % 5 - 2) * 0.75e-7;
            compare(box, Shapes.box(boundary, -0.1, 0.2, 1.4, RANDOM.nextDouble(), 0.9));
            compare(box.move(i % 2 == 0 ? 2 : -2, 0, 0), box);
        }
        if (hasLithium) lithium();
        if (empty == 0 || traced == 0 || exceptions == 0) throw new AssertionError("Missing coverage");
        System.out.println("patched=" + patched + " seed=" + SEED + " empty=" + empty
                + " custom_calls=" + traced + " list_calls=" + listCalls + " exceptions=" + exceptions);
        return hits();
    }
}
