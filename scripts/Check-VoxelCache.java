package net.minecraft.world.phys.shapes;

import dev.fastdfu.Stats;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import net.minecraft.core.Direction.Axis;

/**
 * Run with Check-VoxelCache.ps1. Each invocation compares every cell, axis coordinate
 * and boundary against an unmodified game loader. The script starts new JVMs between
 * cold writes, warm reads, input changes and broken-file cases.
 */
class CheckVoxelCache {
    private static long[] run(boolean patched, String mode, Map<String,byte[]> frames) throws Exception {
        // MeasureJoin.game supplies two isolated copies of the same named 1.21.1 classes.
        // Leave the loader open for lazy class resolution by the cache shutdown hook.
        var game = MeasureJoin.game(patched);
        Thread thread = Thread.currentThread();
        var parent = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(game);
            var fixture = Class.forName("net.minecraft.world.phys.shapes.VoxelCacheCases", true, game);
            var run = fixture.getDeclaredMethod("compare", boolean.class, String.class, Map.class);
            run.setAccessible(true);
            return (long[]) run.invoke(null, patched, mode, frames);
        } finally {
            thread.setContextClassLoader(parent);
        }
    }

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        var expected = new TreeMap<String,byte[]>();
        var actual = new TreeMap<String,byte[]>();
        run(false, mode, expected);
        var counts = run(true, mode, actual);
        if (expected.isEmpty() || !expected.keySet().equals(actual.keySet())) throw new AssertionError("Missing grids");
        var digest = MessageDigest.getInstance("SHA-256");
        for (var row : expected.entrySet()) {
            String label = row.getKey();
            if (!Arrays.equals(row.getValue(), actual.get(label))) throw new AssertionError("Mismatch in " + label);
            digest.update(row.getValue());
        }
        if (counts[0] == 0) throw new AssertionError("Missing join interception");
        switch (mode) {
            case "cold" -> {
                if (counts[1] != 0 || counts[2] == 0) throw new AssertionError("Expected cache creation");
            }
            case "warm", "changed" -> {
                if (counts[1] == 0 || counts[3] == 0) throw new AssertionError("No cached copy used on repeated inputs");
            }
            case "off" -> {
                if (counts[1] != 0 || counts[2] != 0 || counts[4] != 0) throw new AssertionError("Cache active when disabled");
            }
            case "corrupt", "truncated", "blocked" -> {
                if (counts[1] != 0) throw new AssertionError("Unexpected disk hit in " + mode);
            }
            case "writer", "baseline" -> { /* Always require exact parity. */ }
            default -> throw new IllegalArgumentException(mode);
        }
        System.out.printf(Locale.ROOT,
                "case=%s checks=%d mismatches=0 JOIN_OR=%d JOIN_DISK_HIT=%d JOIN_MEMORY_HIT=%d JOIN_STORED=%d repeat_disk_hits=%d sha256=%s%n",
                mode, actual.size(), counts[0], counts[1], counts[4], counts[2], counts[3],
                HexFormat.of().formatHex(digest.digest()));
    }
}

class VoxelCacheCases {
    private static Map<String,byte[]> frames;
    private static boolean counters;

    private static long count(String key) { return counters ? Stats.valueOf(key).count() : 0; }

    private static byte[] observe(DiscreteVoxelShape bits, VoxelShape shape) throws IOException {
        var sink = new ByteArrayOutputStream();
        var data = new DataOutputStream(sink);
        data.writeBoolean(bits.isEmpty());
        for (Axis axis : Axis.values()) {
            data.writeInt(bits.getSize(axis));
            data.writeInt(bits.firstFull(axis));
            data.writeInt(bits.lastFull(axis));
            if (shape != null) {
                var coords = shape.getCoords(axis);
                data.writeInt(coords.size());
                for (int i = 0; i < coords.size(); i++) data.writeLong(Double.doubleToRawLongBits(coords.getDouble(i)));
            }
        }
        int word = 0, used = 0;
        for (int x = 0; x < bits.getXSize(); x++) for (int y = 0; y < bits.getYSize(); y++) {
            for (int z = 0; z < bits.getZSize(); z++) {
                word = word << 1 | (bits.isFull(x,y,z) ? 1 : 0);
                if (++used == 8) { data.writeByte(word); used = word = 0; }
            }
        }
        if (used != 0) data.writeByte(word);
        return sink.toByteArray();
    }

    private static BitSetDiscreteVoxelShape union(DiscreteVoxelShape a, DiscreteVoxelShape b, BooleanOp op) {
        return BitSetDiscreteVoxelShape.join(a, b,
                new DiscreteCubeMerger(a.getXSize(), b.getXSize()),
                new DiscreteCubeMerger(a.getYSize(), b.getYSize()),
                new DiscreteCubeMerger(a.getZSize(), b.getZSize()), op);
    }

    private static BitSetDiscreteVoxelShape pattern(int x, int y, int z, int index) {
        var grid = new BitSetDiscreteVoxelShape(x, y, z);
        var r = new Random(90257L + 31L * index);
        for (int k = 0; k < 800; k++) grid.fill(r.nextInt(x), r.nextInt(y), r.nextInt(z));
        return grid;
    }

    private static void mutations(boolean changed) throws IOException {
        // Same dimensions, bounding box and cardinality. BitSet.hashCode alone also collides
        // when the single interior bit of the first word moves by 32 positions.
        var a = new BitSetDiscreteVoxelShape(24, 24, 64);
        var b = new BitSetDiscreteVoxelShape(24, 24, 64);
        a.fill(0,0,1);
        a.fill(23,23,63);
        a.fill(0,0,changed ? 40 : 8);
        b.fill(13,15,12);
        b.fill(0,0,changed ? 17 : 49);
        var first = union(a,b,BooleanOp.OR);
        frames.put("before", observe(first, null));
        first.fill(0,0,0);
        var second = union(a,b,BooleanOp.OR);
        frames.put("after-return-mutation", observe(second, null));
        if (first == second || second.isFull(0,0,0)) throw new AssertionError("Result storage aliased");
        a.fill(7,11,17);
        frames.put("left-mutation", observe(union(a,b,BooleanOp.OR), null));
        b.fill(8,13,21);
        frames.put("right-mutation", observe(union(a,b,BooleanOp.OR), null));
        frames.put("other-operation", observe(union(a,b,BooleanOp.AND), null));
        frames.put("subshape", observe(union(new SubShape(a,0,0,0,24,24,64),b,BooleanOp.OR), null));
    }

    private static double[] coords(int n, double offset) {
        double[] result = new double[n + 1];
        for (int i = 0; i < result.length; i++) result[i] = offset + i / (double)n;
        return result;
    }

    private static void axisChanges(boolean changed) throws IOException {
        var p = pattern(20,21,22,15);
        var q = pattern(20,21,22,16);
        var a = new ArrayVoxelShape(p, coords(20,0), coords(21,0), coords(22,0));
        for (int axis = 0; axis < 3; axis++) {
            // Identical inputs and output dimensions across processes, different merger mappings.
            double shift = changed ? -0.01 : 0.01;
            var b = new ArrayVoxelShape(q, coords(20,axis==0 ? shift : 0),
                    coords(21,axis==1 ? shift : 0), coords(22,axis==2 ? shift : 0));
            var result = Shapes.joinUnoptimized(a,b,BooleanOp.OR);
            frames.put("shift-" + axis, observe(result.shape, result));
        }
    }

    private static void bounds() throws IOException {
        for (int width : new int[]{31,32,33,63,64,65,127,128,129,511,512,513}) {
            var a = new BitSetDiscreteVoxelShape(16,8,width);
            var b = new BitSetDiscreteVoxelShape(16,8,width);
            frames.put("empty-" + width, observe(union(a,b,BooleanOp.OR), null));
            a.fill(15,7,width - 1);
            frames.put("last-" + width, observe(union(a,b,BooleanOp.OR), null));
            b.fill(0,0,0);
            frames.put("ends-" + width, observe(union(a,b,BooleanOp.OR), null));
        }
        for (int width : new int[]{63,64,65}) {
            var a = pattern(128,128,width,2);
            var b = pattern(128,128,width,3);
            frames.put("volume-" + width, observe(union(a,b,BooleanOp.OR), null));
        }
    }

    private static void concurrent() throws Exception {
        var a = pattern(24,23,32,1);
        var b = pattern(24,23,32,2);
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<byte[]> join = () -> {
                start.await(10, TimeUnit.SECONDS);
                var grid = union(a,b,BooleanOp.OR);
                byte[] copy = observe(grid, null);
                grid.fill(0,0,0);
                return copy;
            };
            var jobs = pool.invokeAll(Collections.nCopies(16,join),30,TimeUnit.SECONDS);
            for (int i = 0; i < jobs.size(); i++) frames.put("parallel-" + i, jobs.get(i).get());
        }
    }

    static long[] compare(boolean patched, String mode, Map<String,byte[]> dest) throws Exception {
        frames = dest;
        counters = patched && !mode.equals("baseline");
        boolean changed = mode.equals("changed");
        mutations(changed);
        axisChanges(changed);
        bounds();
        long before = count("JOIN_DISK_HIT");
        for (int i = 0; i < 64; i++) {
            int k = changed ? 63 - i : i;
            int x = 18 + k % 11, y = 19 + k % 7, z = 32 + k % 17;
            var a = pattern(x,y,z,k);
            var b = pattern(x,y,z,100+k);
            frames.put("grid-" + k, observe(union(a,b,BooleanOp.OR), null));
        }
        long repeat = count("JOIN_DISK_HIT") - before;
        concurrent();
        return new long[]{Stats.JOIN_OR.count(), count("JOIN_DISK_HIT"), count("JOIN_STORED"), repeat,
                count("JOIN_MEMORY_HIT")};
    }
}
