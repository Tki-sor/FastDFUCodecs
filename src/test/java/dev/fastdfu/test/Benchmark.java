package dev.fastdfu.test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.sun.management.ThreadMXBean;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One JVM per mode. Includes the first measured pass and every warmup pass in the CSV. */
public final class Benchmark {
    private static final String VERSION = System.getProperty("fastdfucodecs.version", "unspecified");
    private static final String MODE = System.getProperty("bench.mode", "unspecified");
    private static final int THRESHOLD = Integer.getInteger("fastdfucodecs.threshold", 256);
    private static final int OPERATIONS = Integer.getInteger("bench.operations", 100_000);
    private static final int WARMUPS = Integer.getInteger("bench.warmups", 3);
    private static final int ROUNDS = Integer.getInteger("bench.rounds", 5);
    private static final ThreadMXBean ALLOCATIONS =
            ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final JsonOps JSON = JsonOps.INSTANCE;
    private static volatile DataResult<Quad> sink;
    private static volatile Codec<Quad> built;

    private record Quad(int a, String b, boolean c, int d) {}

    private static MapCodec<Quad> mapCodec() {
        return RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.INT.fieldOf("a").forGetter(Quad::a),
                Codec.STRING.fieldOf("b").forGetter(Quad::b),
                Codec.BOOL.fieldOf("c").forGetter(Quad::c),
                Codec.INT.fieldOf("d").forGetter(Quad::d)
        ).apply(i, Quad::new));
    }

    private static Codec<Quad> codec() {
        return RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("a").forGetter(Quad::a),
                Codec.STRING.fieldOf("b").forGetter(Quad::b),
                Codec.BOOL.fieldOf("c").forGetter(Quad::c),
                Codec.INT.fieldOf("d").forGetter(Quad::d)
        ).apply(i, Quad::new));
    }

    private static void factories() {
        Quad constant = new Quad(1, "v", true, 3);
        sink = DataResult.success(constant);
        measure("constant_factory", OPERATIONS, true, count -> {
            for (int n = 0; n < count; n++) built = RecordCodecBuilder.create(i -> i.point(constant));
        });
        if (!built.parse(JSON, new JsonObject()).getOrThrow().equals(constant)) throw new AssertionError();
        measure("quad_factory", OPERATIONS, true, count -> {
            for (int n = 0; n < count; n++) built = codec();
        });
        if (built.parse(JSON, inputs(false).getFirst()).getOrThrow().a() != 1024) throw new AssertionError();
    }

    private static List<JsonElement> inputs(boolean invalid) {
        var inputs = new ArrayList<JsonElement>();
        for (int n = 0; n < 64; n++) {
            var value = new JsonObject();
            value.addProperty("d", -1024 - n);
            value.addProperty("c", (n & 1) == 0);
            if (!invalid) value.addProperty("b", "value" + n);
            else if ((n & 1) == 0) value.add("b", new JsonObject());
            value.addProperty("a", n + 1024);
            inputs.add(value);
        }
        return List.copyOf(inputs);
    }

    @FunctionalInterface
    private interface Workload {
        void run(int operations);
    }

    private static void measure(String workload, int count, boolean success, Workload task) {
        for (int round = -WARMUPS; round <= ROUNDS; round++) {
            String phase = round < 0 ? "warmup" : round == 0 ? "settle" : "measure";
            long before = ALLOCATIONS.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            task.run(count);
            long nanos = System.nanoTime() - start;
            long bytes = ALLOCATIONS.getCurrentThreadAllocatedBytes() - before;
            if (sink.isSuccess() != success || bytes < 0) throw new AssertionError(workload);
            System.out.printf(Locale.ROOT, "%s,%s,%d,%s,%s,%d,%d,%d,%d,%.3f,%.3f%n",
                    VERSION, MODE, THRESHOLD, workload, phase, round, count,
                    nanos, bytes, (double) nanos / count, (double) bytes / count);
        }
    }

    public static void main(String[] args) {
        if (ALLOCATIONS == null || !ALLOCATIONS.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException("This JVM does not expose per-thread allocations");
        }
        if (!ALLOCATIONS.isThreadAllocatedMemoryEnabled()) ALLOCATIONS.setThreadAllocatedMemoryEnabled(true);
        if (OPERATIONS < 64 || WARMUPS < 0 || ROUNDS < 1) throw new IllegalArgumentException("benchmark scale");
        System.out.println("dfu,mode,threshold,workload,phase,round,operations,nanos,bytes,ns_per_op,bytes_per_op");
        if (Boolean.getBoolean("bench.factories")) {
            factories();
            return;
        }
        var good = inputs(false);
        var bad = inputs(true);
        List<MapLike<JsonElement>> maps = good.stream().map(json -> JSON.getMap(json).getOrThrow()).toList();
        var codec = codec();
        var mapCodec = mapCodec();
        measure("success", OPERATIONS, true, count -> {
            for (int n = 0; n < count; n++) sink = codec.parse(JSON, good.get(n & 63));
        });
        // Error suppliers stay lazy, just as when the caller only checks isSuccess().
        measure("error", OPERATIONS, false, count -> {
            for (int n = 0; n < count; n++) sink = codec.parse(JSON, bad.get(n & 63));
        });
        // New factory every eight decodes. Capture and construction costs are inside the timed region.
        measure("low_reuse", OPERATIONS, true, count -> {
            Codec<Quad> fresh = null;
            for (int n = 0; n < count; n++) {
                if ((n & 7) == 0) fresh = codec();
                sink = fresh.parse(JSON, good.get(n & 63));
            }
        });
        // Already materialized MapLike, isolates decoder and combination from map conversion.
        measure("high_reuse", OPERATIONS, true, count -> {
            for (int n = 0; n < count; n++) sink = mapCodec.decode(JSON, maps.get(n & 63));
        });
    }
}
