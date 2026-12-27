package dev.fastdfuprobe;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/** Test-only. All names below are public game APIs in the server namespace for that target. */
public final class Probe {
    private static final String MC = System.getProperty("probe.mc");
    private static final boolean OLD = "1.21.1".equals(MC);

    private static Class<?> game(String intermediary, String official) throws ClassNotFoundException {
        return Class.forName("net.minecraft." + (OLD ? intermediary : official));
    }

    private static Object value(Class<?> type, String intermediary, String official)
            throws ReflectiveOperationException {
        return type.getField(OLD ? intermediary : official).get(null);
    }

    private static <T, V> void verify(DynamicOps<T> ops, Codec<V> codec, JsonElement source) {
        T data = JsonOps.INSTANCE.convertTo(ops, source);
        for (int i = 0; i < 512; i++) {
            var result = codec.parse(ops, data).getOrThrow();
            var encoded = codec.encodeStart(ops, result).getOrThrow();
            if (!source.equals(ops.convertTo(JsonOps.INSTANCE, encoded))) {
                throw new AssertionError("Round trip failed for " + source + " via " + ops.getClass());
            }
        }
    }

    private record Row(int a, int b, int c, int d) {}

    private static <T> void checkGameCodec(DynamicOps<T> ops, Codec<?> codec, JsonElement input)
            throws ReflectiveOperationException {
        long runs = ProbeChecks.counter("EXECUTED");
        long merges = ProbeChecks.counter("MERGED");
        verify(ops, codec, input);
        long executed = ProbeChecks.counter("EXECUTED") - runs;
        long merged = ProbeChecks.counter("MERGED") - merges;
        String trace = "ClampedNormalInt ops=" + ops.getClass().getName()
                + " executed=" + executed + " merged=" + merged;
        long expected = ops == JsonOps.INSTANCE ? 512 - ProbeChecks.THRESHOLD + 1 : 512;
        if (executed != expected || merged != 512) throw new AssertionError(trace);
        System.out.println("[fabric-probe] " + trace);
    }

    @SuppressWarnings("unchecked")
    public static void run() throws ReflectiveOperationException {
        var gameCodec = (MapCodec<?>) value(game("class_6728", "util.valueproviders.ClampedNormalInt"),
                "field_35352", "MAP_CODEC");
        var nbt = (DynamicOps<?>) value(game("class_2509", "nbt.NbtOps"), "field_11560", "INSTANCE");
        var registries = value(game("class_7923", "core.registries.BuiltInRegistries"),
                "field_41167", "REGISTRY");
        var access = game("class_5455", "core.RegistryAccess")
                .getMethod(OLD ? "method_40302" : "fromRegistryOfRegistries", game("class_2378", "core.Registry"))
                .invoke(null, registries);
        var registryOps = (DynamicOps<JsonElement>) game("class_7225$class_7874", "core.HolderLookup$Provider")
                .getMethod(OLD ? "method_57093" : "createSerializationContext", DynamicOps.class)
                .invoke(access, JsonOps.INSTANCE);
        var items = value(game("class_7924", "core.registries.Registries"), "field_41197", "ITEM");
        var fixed = game("class_6899", (MC.equals("26.1.2") ? "resources" : "core.registries.codec")
                + ".RegistryFixedCodec");
        var itemCodec = (Codec<?>) fixed.getMethod(OLD ? "method_40400" : "create",
                game("class_5321", "resources.ResourceKey")).invoke(null, items);
        var data = JsonParser.parseString("{\"mean\":3.5,\"deviation\":1.0,\"min_inclusive\":1,\"max_inclusive\":4}");
        checkGameCodec(JsonOps.INSTANCE, gameCodec.codec(), data);
        checkGameCodec(nbt, gameCodec.codec(), data);
        checkGameCodec(registryOps, gameCodec.codec(), data);
        var invalid = data.deepCopy().getAsJsonObject();
        invalid.addProperty("max_inclusive", -1);
        if (gameCodec.codec().parse(JsonOps.INSTANCE, invalid).isSuccess()) throw new AssertionError("bounds");
        verify(registryOps, itemCodec, JsonParser.parseString("\"minecraft:stone\""));
        if (itemCodec.parse(registryOps, JsonParser.parseString("\"fastdfuprobe:missing\"")).isSuccess()) {
            throw new AssertionError("unknown item");
        }
        Codec<Row> row = RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("a").forGetter(Row::a), Codec.INT.fieldOf("b").forGetter(Row::b),
                Codec.INT.fieldOf("c").forGetter(Row::c), Codec.INT.fieldOf("d").forGetter(Row::d)
        ).apply(i, Row::new));
        verify(JsonOps.INSTANCE, row, JsonParser.parseString("{\"a\":1,\"b\":2,\"c\":3,\"d\":4}"));
        verify(JsonOps.COMPRESSED, row, JsonParser.parseString("[1,2,3,4]"));
        // Snapshot after all operations, while the game logger is still running.
        System.out.println(Class.forName("dev.fastdfu.Stats").getMethod("summary").invoke(null));
        System.out.println("[fabric-probe] PASS mc=" + MC + " loader=" + Codec.class.getClassLoader().getClass()
                + " module=" + Codec.class.getModule().getName()
                + " ClampedNormalInt=Json,Nbt,Registry,bounds row=Json,compressed holder=stone,missing");
    }
}
