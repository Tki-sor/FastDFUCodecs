package probe;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.util.valueproviders.ClampedNormalFloat;
import net.minecraft.util.valueproviders.ClampedNormalInt;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import java.lang.management.ManagementFactory;
import java.util.Locale;

final class Probe {
    @jdk.jfr.Name("fastdfuprobe.Reload")
    @jdk.jfr.StackTrace(false)
    static final class Reload extends jdk.jfr.Event { int iteration; }

    private static void counters(String phase) {
        if (!Boolean.getBoolean("fastdfuprobe.expectMod") || !Boolean.getBoolean("fastdfuprobe.flight")) return;
        try {
            var summary = Class.forName("dev.fastdfu.Stats").getMethod("summary").invoke(null);
            System.out.println("[probe] " + phase + " " + summary);
        } catch (ReflectiveOperationException missingStats) {
            throw new AssertionError("could not observe the installed mod", missingStats);
        }
    }

    private record Row(int a, int b, int c, int d) {
        static final Codec<Row> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("a").forGetter(Row::a), Codec.INT.fieldOf("b").forGetter(Row::b),
                Codec.INT.fieldOf("c").forGetter(Row::c), Codec.INT.fieldOf("d").forGetter(Row::d)
        ).apply(i, Row::new));
    }

    static void run(GameTestHelper helper, Codec<ClampedNormalFloat> vanilla, Codec<ClampedNormalInt> ints) {
        var server = helper.getLevel().getServer();
        System.out.println("[probe] ready_ms=" + ManagementFactory.getRuntimeMXBean().getUptime());
        counters("before explicit decodes");
        long start = System.nanoTime();
        var registryOps = server.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (int i = 0; i < 384; i++) {
            var id = registryOps.createString("fastdfuprobe:coal_" + i);
            var holder = PlacedFeature.CODEC.parse(registryOps, id).getOrThrow();
            if (!holder.isBound() || !id.equals(PlacedFeature.CODEC.encodeStart(registryOps, holder).getOrThrow())) {
                throw new AssertionError("registry reference " + id);
            }
        }
        System.out.println("[probe] checked 384 placed feature references");
        if (Boolean.getBoolean("fastdfuprobe.timing")) {
            reload(helper);
            return;
        }
        SupportCheck.run();
        var data = JsonParser.parseString("{\"mean\":2.5,\"deviation\":1.0,\"min\":1.0,\"max\":4.0}");
        roundTrip(vanilla, JsonOps.INSTANCE, data);
        roundTrip(vanilla, NbtOps.INSTANCE, data);
        roundTrip(vanilla, registryOps, data);
        var invalid = data.deepCopy().getAsJsonObject();
        invalid.addProperty("max", -1);
        if (vanilla.parse(JsonOps.INSTANCE, invalid).error().isEmpty()) throw new AssertionError("lost validation");
        var intData = JsonParser.parseString("{\"mean\":3.5,\"deviation\":1.0,\"min_inclusive\":1,\"max_inclusive\":4}");
        roundTrip(ints, JsonOps.INSTANCE, intData);
        roundTrip(ints, NbtOps.INSTANCE, intData);
        roundTrip(ints, registryOps, intData);
        var invalidInt = intData.deepCopy().getAsJsonObject();
        invalidInt.addProperty("max_inclusive", -1);
        if (ints.parse(JsonOps.INSTANCE, invalidInt).error().isEmpty()) throw new AssertionError("lost validation");
        var row = new Row(1, 2, 3, 4);
        roundTrip(Row.CODEC, JsonOps.INSTANCE, Row.CODEC.encodeStart(JsonOps.INSTANCE, row).getOrThrow());
        if (!row.equals(Row.CODEC.parse(JsonOps.COMPRESSED,
                Row.CODEC.encodeStart(JsonOps.COMPRESSED, row).getOrThrow()).getOrThrow())) {
            throw new AssertionError("compressed round trip");
        }
        System.out.printf("[probe] round trips passed vanilla=ClampedNormalFloat,ClampedNormalInt row=4 ops=Json,NBT,Registry,compressed ms=%.3f%n",
                (System.nanoTime() - start) / 1e6);
        reload(helper);
    }

    private static void reload(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        int times = Integer.getInteger("fastdfuprobe.reloads", 2);
        boolean flight = Boolean.getBoolean("fastdfuprobe.flight");
        for (int i = 1; i <= times; i++) {
            Reload event = flight ? new Reload() : null;
            if (event != null) { event.iteration = i; event.begin(); }
            long start = System.nanoTime();
            server.reloadResources(server.getPackRepository().getSelectedIds()).join();
            long elapsed = System.nanoTime() - start;
            if (event != null) { event.end(); event.commit(); }
            System.out.printf(Locale.ROOT, "[probe] reload=%d ms=%.3f%n", i, elapsed / 1e6);
            counters("after reload " + i);
        }
        helper.succeed();
    }

    private static <T, V> void roundTrip(Codec<V> codec, DynamicOps<T> ops, JsonElement data) {
        T input = JsonOps.INSTANCE.convertTo(ops, data);
        T expected = codec.encodeStart(ops, codec.parse(ops, input).getOrThrow()).getOrThrow();
        if (!data.equals(ops.convertTo(JsonOps.INSTANCE, expected))) throw new AssertionError("content mismatch");
        for (int i = 0; i < 512; i++) {
            var output = codec.encodeStart(ops, codec.parse(ops, input).getOrThrow()).getOrThrow();
            if (!expected.equals(output)) throw new AssertionError("round trip " + i);
        }
    }
}
