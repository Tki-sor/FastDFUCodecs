package dev.fastdfu.test;

import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.sun.management.ThreadMXBean;
import dev.fastdfu.Stats;
import dev.fastdfu.transform.Plugin;
import java.lang.management.ManagementFactory;
import java.util.HashSet;
import java.util.Set;

/** One fresh JVM per observation. Plugin setup and the first hot decode are separate measurements. */
public final class StartupCosts {
    private static final ThreadMXBean ALLOC = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final java.lang.management.ClassLoadingMXBean CLASSES = ManagementFactory.getClassLoadingMXBean();
    private static long start, bytes, loaded;

    private static void begin() {
        loaded = CLASSES.getTotalLoadedClassCount();
        bytes = ALLOC.getCurrentThreadAllocatedBytes();
        start = System.nanoTime();
    }

    private static void end(String mode, String label, int anchors, long linkNanos) {
        long elapsed = System.nanoTime() - start;
        long allocated = ALLOC.getCurrentThreadAllocatedBytes() - bytes;
        long classes = CLASSES.getTotalLoadedClassCount() - loaded;
        System.out.printf("%s,%s,%d,%d,%d,%d,%d%n", mode, label, elapsed, allocated, classes, anchors, linkNanos);
    }

    private static final class Link {
        private record Quad(int a, int b, int c, int d) {}

        static void run(String label) {
            var codec = RecordCodecBuilder.<Quad>mapCodec(i -> i.group(
                    Codec.INT.fieldOf("a").forGetter(Quad::a), Codec.INT.fieldOf("b").forGetter(Quad::b),
                    Codec.INT.fieldOf("c").forGetter(Quad::c), Codec.INT.fieldOf("d").forGetter(Quad::d)
            ).apply(i, Quad::new));
            var json = JsonParser.parseString("{\"a\":1,\"b\":2,\"c\":3,\"d\":4}");
            var map = JsonOps.INSTANCE.getMap(json).getOrThrow();
            var expected = new Quad(1, 2, 3, 4);
            for (int n = 1; n < 256; n++) {
                if (!codec.decode(JsonOps.INSTANCE, map).getOrThrow().equals(expected)) throw new AssertionError();
            }
            if (Stats.COLD.count() != 255 || Stats.LINKED.count() != 0) throw new AssertionError(Stats.summary());
            begin();
            var got = codec.decode(JsonOps.INSTANCE, map).getOrThrow();
            end("link", label, 0, Stats.LINK_NANOS.count());
            if (!got.equals(expected) || Stats.LINKED.count() != 1 || Stats.EXECUTED.count() != 1)
                throw new AssertionError(Stats.summary());
        }
    }

    public static void main(String[] args) {
        if (args.length != 2 || !ALLOC.isThreadAllocatedMemorySupported() || !ALLOC.isThreadAllocatedMemoryEnabled())
            throw new IllegalArgumentException("Expected link|clean|overlap, label and allocation counters enabled");
        if (args[0].equals("link")) {
            Link.run(args[1]);
            return;
        }
        var others = new HashSet<String>();
        for (int i = 0; i < 2000; i++) others.add("net.minecraft.world.level.block.TestClass" + i);
        if (args[0].equals("overlap")) others.add("com.mojang.serialization.codecs.RecordCodecBuilder");
        else if (!args[0].equals("clean")) throw new IllegalArgumentException(args[0]);
        // Same ordering as MixinProcessor.prepareConfigs on Mixin 0.8.7.
        begin();
        var plugin = new Plugin();
        plugin.onLoad("dev.fastdfu.mixin");
        plugin.acceptTargets(Set.of(), others);
        var hooks = plugin.getMixins();
        end(args[0], args[1], hooks.size(), 0);
    }
}
