package dev.fastdfu.test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.datafixers.util.Function4;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiFunction;
import java.util.stream.Stream;

/** Run --record file on an unmodified class path, then --compare file in each test JVM. */
public final class Differential {
    private static final String VERSION = System.getProperty("fastdfucodecs.version", "unspecified");
    private static final long SEED = 0xDF04_2026L;
    private static final int SAMPLES = 10_000;
    private static final JsonOps JSON = JsonOps.INSTANCE;
    private static final List<String> KEYS = List.of("a", "b", "c", "d");
    private static final Fault FIRST = new Fault("first");
    private static final Fault CONSTRUCTOR = new Fault("constructor");
    private static int throwsCount;

    private static final class Fault extends RuntimeException {
        Fault(String message) { super(message); }
    }

    private record Quad(int a, String b, boolean c, int d) {
        Quad {
            if ("throw".equals(b)) {
                throwsCount++;
                throw CONSTRUCTOR;
            }
        }
    }

    private static MapCodec<Quad> standard() {
        return RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.INT.fieldOf("a").forGetter(Quad::a),
                Codec.STRING.fieldOf("b").forGetter(Quad::b),
                Codec.BOOL.fieldOf("c").forGetter(Quad::c),
                Codec.INT.fieldOf("d").forGetter(Quad::d)
        ).apply(i, Quad::new));
    }

    private static void check(boolean valid, Object evidence) {
        if (!valid) throw new AssertionError("DFU " + VERSION + " seed=" + SEED + " " + evidence);
    }

    private final MessageDigest digest = MessageDigest.getInstance("SHA-256");
    private final BufferedReader reference;
    private final BufferedWriter recording;
    private int line;

    private Differential(BufferedReader reference, BufferedWriter recording) throws NoSuchAlgorithmException {
        this.reference = reference;
        this.recording = recording;
    }

    private void observe(String value) throws IOException {
        line++;
        digest.update((value + "\n").getBytes(StandardCharsets.UTF_8));
        if (recording != null) {
            recording.write(value);
            recording.newLine();
        }
        if (reference != null) {
            var expected = reference.readLine();
            check(value.equals(expected), "line=" + line + " expected=" + expected + " actual=" + value);
        }
    }

    private static String describe(DataResult<?> result) {
        Lifecycle life = result.lifecycle();
        String tag = life instanceof Lifecycle.Deprecated d ? "deprecated(" + d.since() + ")" : life.toString();
        return result.result() + "|" + result.resultOrPartial() + "|" + tag + "|"
                + result.error().map(DataResult.Error::message).orElse("");
    }

    private static final class Access implements MapLike<JsonElement> {
        final List<String> reads = new ArrayList<>();
        final MapLike<JsonElement> input;
        boolean throwOnRead;

        Access(JsonObject object) { input = JSON.getMap(object).getOrThrow(); }

        @Override public JsonElement get(String key) {
            reads.add(key);
            if (throwOnRead) throw FIRST;
            return input.get(key);
        }

        @Override public JsonElement get(JsonElement key) {
            reads.add("element:" + key);
            return input.get(key);
        }

        @Override public Stream<Pair<JsonElement, JsonElement>> entries() {
            reads.add("entries");
            return input.entries();
        }

        @Override public String toString() { return input.toString(); }
    }

    // Independent oracle for field access and combination, outside RecordCodecBuilder.
    private static DataResult<Quad> oracle(Access input) {
        Function4<Integer, String, Boolean, Integer, Quad> fn = Quad::new;
        return DataResult.unbox(DataResult.instance().ap4(
                Decoder.unit(fn).decode(JSON, input),
                Codec.INT.fieldOf("a").decode(JSON, input),
                Codec.STRING.fieldOf("b").decode(JSON, input),
                Codec.BOOL.fieldOf("c").decode(JSON, input),
                Codec.INT.fieldOf("d").decode(JSON, input)));
    }

    private static String decode(MapCodec<Quad> map, JsonObject input) {
        var traced = new Access(input.deepCopy());
        try {
            var result = map == null ? oracle(traced) : map.decode(JSON, traced);
            return traced.reads + "|" + describe(result);
        } catch (RuntimeException ex) {
            throw new AssertionError("DFU " + VERSION + " seed=" + SEED
                    + " input=" + input + " reads=" + traced.reads, ex);
        }
    }

    // Greedily remove keys until no one-key reduction preserves the mismatch.
    private static AssertionError minimize(MapCodec<Quad> map, int index, JsonObject input) {
        JsonObject reduced = input.deepCopy();
        boolean changed;
        do {
            changed = false;
            for (String key : List.copyOf(reduced.keySet())) {
                JsonObject smaller = reduced.deepCopy();
                smaller.remove(key);
                if (!decode(null, smaller).equals(decode(map, smaller))) {
                    reduced = smaller;
                    changed = true;
                }
            }
        } while (changed);
        return new AssertionError("DFU " + VERSION + " seed=" + SEED + " sample=" + index
                + " input=" + input + " reduced=" + reduced + " original=" + decode(null, reduced)
                + " actual=" + decode(map, reduced));
    }

    private static JsonObject sample(Random rng, int index) {
        var keys = new ArrayList<>(KEYS);
        if (rng.nextBoolean()) keys.add("extra");
        Collections.shuffle(keys, rng);
        var obj = new JsonObject();
        for (String key : keys) {
            switch (key) {
                case "b" -> obj.addProperty(key, "v" + rng.nextInt(10_000));
                case "c" -> obj.addProperty(key, rng.nextBoolean());
                default -> obj.addProperty(key, rng.nextInt());
            }
        }
        if ((index & 1) != 0) {
            int damage = 1 + rng.nextInt(15);
            for (int i = 0; i < KEYS.size(); i++) {
                if ((damage & (1 << i)) == 0) continue;
                String key = KEYS.get(i);
                if (rng.nextBoolean()) obj.remove(key);
                else obj.add(key, new JsonObject());
            }
        }
        return obj;
    }

    private void randomCases(MapCodec<Quad> map) throws IOException {
        Random rng = new Random(SEED);
        var codec = map.codec();
        var keys = map.keys(JSON).map(JsonElement::getAsString).toList();
        // fieldOf exposes encoder and decoder keys, the compressor deduplicates them.
        check(keys.stream().distinct().toList().equals(KEYS), keys);
        observe("keys|" + keys);
        String diagnostic = map.toString();
        for (int n = 0; n < SAMPLES; n++) {
            var input = sample(rng, n);
            String expected = decode(null, input);
            String actual = decode(map, input);
            if (!actual.equals(expected)) throw minimize(map, n, input);
            DataResult<Quad> parsed = codec.parse(JSON, input.deepCopy());
            check(parsed.isSuccess() == ((n & 1) == 0), "sample=" + n + " input=" + input);
            String encoded = "";
            if (parsed.isSuccess()) {
                Quad value = parsed.getOrThrow();
                JsonElement plain = codec.encodeStart(JSON, value).getOrThrow();
                JsonElement packed = codec.encodeStart(JsonOps.COMPRESSED, value).getOrThrow();
                check(value.equals(codec.parse(JSON, plain).getOrThrow()), plain);
                check(value.equals(codec.parse(JsonOps.COMPRESSED, packed).getOrThrow()), packed);
                check(packed.getAsJsonArray().size() == 4, packed);
                for (int i = 0; i < KEYS.size(); i++) {
                    check(input.get(KEYS.get(i)).equals(packed.getAsJsonArray().get(i)), packed);
                }
                encoded = plain + "|" + packed;
            }
            observe(n + "|" + input + "|" + actual + "|" + describe(parsed) + "|" + encoded);
        }
        check(map.equals(map) && diagnostic.equals(map.toString()), "diagnostic changed");
    }

    private void thrown(MapCodec<Quad> map) throws IOException {
        var input = JsonParser.parseString("{\"a\":1,\"b\":\"throw\",\"c\":true,\"d\":4}").getAsJsonObject();
        for (boolean first : List.of(true, false)) {
            var traced = new Access(input.deepCopy());
            traced.throwOnRead = first;
            throwsCount = 0;
            try {
                map.decode(JSON, traced);
                throw new AssertionError("exception swallowed");
            } catch (Fault error) {
                check(error == (first ? FIRST : CONSTRUCTOR), error);
                check(traced.reads.equals(first ? List.of("a") : KEYS), traced.reads);
                check(throwsCount == (first ? 0 : 1), throwsCount);
                observe(input + "|" + error + "|" + traced.reads + "|" + throwsCount);
            }
        }
    }

    private record Four(int a, int b, int c, int d) {}

    private static MapCodec<Integer> counted(String key, StringBuilder log, boolean partial, boolean fail) {
        return new MapCodec<>() {
            @Override public <T> Stream<T> keys(DynamicOps<T> ops) { return Stream.of(ops.createString(key)); }
            @Override public <T> RecordBuilder<T> encode(Integer value, DynamicOps<T> ops, RecordBuilder<T> prefix) {
                return prefix.add(key, ops.createInt(value));
            }
            @Override public <T> DataResult<Integer> decode(DynamicOps<T> ops, MapLike<T> input) {
                log.append(key);
                if (fail && "a".equals(key)) throw FIRST;
                int n = KEYS.indexOf(key) + 1;
                if (partial && "b".equals(key)) {
                    return DataResult.error(() -> {
                        log.append("!");
                        return "partial b";
                    }, n, Lifecycle.deprecated(7));
                }
                return DataResult.success(n, n == 4 ? Lifecycle.deprecated(3) : Lifecycle.stable());
            }
        };
    }

    private void counts(boolean partial, boolean fail) throws IOException {
        StringBuilder log = new StringBuilder();
        int[] builds = {0};
        MapCodec<Four> map = RecordCodecBuilder.mapCodec(i -> {
            builds[0]++;
            return i.group(
                    counted("a", log, partial, fail).forGetter(Four::a),
                    counted("b", log, partial, fail).forGetter(Four::b),
                    counted("c", log, partial, fail).forGetter(Four::c),
                    counted("d", log, partial, fail).forGetter(Four::d)
            ).apply(i, RecordCodecBuilder.stable((Function4<Integer, Integer, Integer, Integer, Four>)
                    (a, b, c, d) -> {
                        log.append("C");
                        return new Four(a, b, c, d);
                    }));
        });
        check(builds[0] == 1, builds[0]);
        for (int n = 0; n < 512; n++) {
            log.setLength(0);
            try {
                var result = map.decode(JSON, new Access(new JsonObject()));
                // No stringification of result or evaluation of the supplier before these assertions.
                check(!fail && "abcdC".contentEquals(log), log);
                check(result.isError() == partial, log);
                check(result.resultOrPartial().orElseThrow().equals(new Four(1, 2, 3, 4)), log);
                check(result.lifecycle() instanceof Lifecycle.Deprecated d && d.since() == 3, log);
                check("abcdC".contentEquals(log), log);
                String description = describe(result);
                check((partial ? "abcdC!" : "abcdC").contentEquals(log), log);
                if (n == 511) observe(log + "|" + description);
            } catch (Fault error) {
                check(fail && error == FIRST && "a".contentEquals(log), log);
                if (n == 511) observe(log + "|" + error);
            }
        }
    }

    private void curry() throws IOException {
        var log = new StringBuilder();
        Function4<Integer, String, Boolean, Integer, Quad> fn = new Function4<>() {
            @Override public Quad apply(Integer a, String b, Boolean c, Integer d) {
                throw new AssertionError("custom curry2 bypassed");
            }
            @Override public BiFunction<Integer, String, BiFunction<Boolean, Integer, Quad>> curry2() {
                log.append("F");
                return (a, b) -> {
                    log.append("AB");
                    return (c, d) -> {
                        log.append("CD");
                        return new Quad(d, b, c, a);
                    };
                };
            }
        };
        Codec<Quad> codec = RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("a").forGetter(Quad::a),
                Codec.STRING.fieldOf("b").forGetter(Quad::b),
                Codec.BOOL.fieldOf("c").forGetter(Quad::c),
                Codec.INT.fieldOf("d").forGetter(Quad::d)
        ).apply(i, fn));
        var input = JsonParser.parseString("{\"a\":1,\"b\":\"v\",\"c\":true,\"d\":4}");
        for (int n = 0; n < 512; n++) {
            log.setLength(0);
            var quad = codec.parse(JSON, input).getOrThrow();
            check(new Quad(4, "v", true, 1).equals(quad) && "FABCD".contentEquals(log), log);
        }
        observe("custom curry2|" + log);
    }

    private record Tree(Quad item, int count, String label, Optional<Tree> child) {}

    private void complex() throws IOException {
        // Nested factory + dispatch + recursive field + missing default + optional.
        Codec<Tree> recursive = Codec.recursive("tree", self -> RecordCodecBuilder.create(i -> {
            MapCodec<Quad> nested = standard();
            Codec<Quad> dispatch = Codec.STRING.dispatch("type", v -> "quad", type -> nested);
            return i.group(dispatch.fieldOf("item").forGetter(Tree::item),
                    Codec.INT.optionalFieldOf("count", 1).forGetter(Tree::count),
                    Codec.STRING.fieldOf("label").forGetter(Tree::label),
                    self.optionalFieldOf("child").forGetter(Tree::child)
            ).apply(i, Tree::new);
        }));
        Quad item = new Quad(42, "hi", true, -3);
        Tree tree = new Tree(item, 1, "outer", Optional.of(new Tree(item, 3, "inner", Optional.empty())));
        JsonElement json = recursive.encodeStart(JSON, tree).getOrThrow();
        check(!json.getAsJsonObject().has("count"), json);
        for (int n = 0; n < 512; n++) check(tree.equals(recursive.parse(JSON, json).getOrThrow()), json);
        observe("tree|" + json + "|" + tree);
        var invalid = json.deepCopy().getAsJsonObject();
        invalid.add("count", new JsonPrimitive("oops"));
        var failed = recursive.parse(JSON, invalid);
        check(failed.isError(), invalid);
        observe(invalid + "|" + describe(failed));

        // A four-field candidate that is built but is not the actual root.
        Codec<Quad> constant = RecordCodecBuilder.create(i -> {
            i.group(Codec.INT.fieldOf("a").forGetter(Quad::a),
                    Codec.STRING.fieldOf("b").forGetter(Quad::b),
                    Codec.BOOL.fieldOf("c").forGetter(Quad::c),
                    Codec.INT.fieldOf("d").forGetter(Quad::d)).apply(i, Quad::new);
            return i.point(item);
        });
        for (int n = 0; n < 512; n++) check(item.equals(constant.parse(JSON, new JsonObject()).getOrThrow()), item);
        observe("constant|" + item);
    }

    private void parallel() throws Exception {
        int threads = 4;
        MapCodec<Quad> shared = standard();
        var ready = new CountDownLatch(threads);
        var results = new ArrayList<Future<Long>>();
        try (var workers = Executors.newFixedThreadPool(threads)) {
            for (int t = 0; t < threads; t++) {
                int worker = t;
                results.add(workers.submit(() -> {
                    ready.countDown();
                    ready.await();
                    long sum = 0;
                    for (int n = 0; n < 1024; n++) {
                        MapCodec<Quad> map = shared;
                        if ((n & 15) == 0) {
                            try {
                                RecordCodecBuilder.mapCodec(i -> { throw FIRST; });
                                throw new AssertionError("factory exception swallowed");
                            } catch (Fault ex) {
                                check(ex == FIRST, ex);
                            }
                            map = standard();
                        }
                        var input = new JsonObject();
                        input.addProperty("d", n);
                        input.addProperty("b", "w" + worker);
                        input.addProperty("a", worker);
                        input.addProperty("c", true);
                        var traced = new Access(input);
                        Quad got = map.decode(JSON, traced).getOrThrow();
                        check(got.equals(new Quad(worker, "w" + worker, true, n)), got);
                        check(KEYS.equals(traced.reads), traced.reads);
                        sum += got.a() + got.d();
                    }
                    return sum;
                }));
            }
            for (var result : results) observe("parallel|" + result.get());
        }
    }

    private void run() throws Exception {
        var map = standard();
        randomCases(map);
        thrown(map);
        counts(true, false);
        counts(false, true);
        counts(false, false);
        curry();
        complex();
        parallel();
        if (reference != null) check(reference.readLine() == null, "incomplete comparison");
        System.out.println("DFU=" + VERSION + " seed=" + SEED + " samples=" + SAMPLES
                + " observations=" + line + " sha256=" + HexFormat.of().formatHex(digest.digest()));
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            new Differential(null, null).run();
        } else if (args.length == 2 && "--record".equals(args[0])) {
            try (var out = Files.newBufferedWriter(Path.of(args[1]))) {
                new Differential(null, out).run();
            }
        } else if (args.length == 2 && "--compare".equals(args[0])) {
            try (var in = Files.newBufferedReader(Path.of(args[1]))) {
                new Differential(in, null).run();
            }
        } else throw new IllegalArgumentException("Expected [--record FILE | --compare FILE]");
    }
}
