package dev.fastdfu.test;

import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Function4;
import com.mojang.serialization.*;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.fastdfu.Merge;
import dev.fastdfu.Stats;

import java.util.Map;

/** Runs in a separate JVM with threshold=2 and maxLinks=1. */
public final class BoundaryCheck {
    private record Box(int a, int b, int c, int d) {}
    private static Codec<Box> codec() {
        return RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("a").forGetter(Box::a), Codec.INT.fieldOf("b").forGetter(Box::b),
                Codec.INT.fieldOf("c").forGetter(Box::c), Codec.INT.fieldOf("d").forGetter(Box::d)
        ).apply(i, Box::new));
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError(Stats.summary());
    }

    // The second candidate exceeds the small identity table. Return each root in turn,
    // even when both groups use the same field names and getter types.
    private static Codec<Box> twoRoots(boolean last) {
        return RecordCodecBuilder.create(i -> {
            var a = Codec.INT.fieldOf("a");
            var b = Codec.INT.fieldOf("b");
            var first = i.group(a.forGetter(Box::a), b.forGetter(Box::b),
                    Codec.INT.fieldOf("c").forGetter(Box::c), Codec.INT.fieldOf("d").forGetter(Box::d)
            ).apply(i, Box::new);
            var second = i.group(b.forGetter(Box::b), a.forGetter(Box::a),
                    Codec.INT.fieldOf("d").forGetter(Box::d), Codec.INT.fieldOf("c").forGetter(Box::c)
            ).apply(i, Box::new);
            return last ? second : first;
        });
    }

    public static void main(String[] args) {
        var first = codec();
        var second = codec();
        var expected = new Box(1, 2, 3, 4);
        var json = JsonParser.parseString("{\"a\":1,\"b\":2,\"c\":3,\"d\":4}");
        var java = Map.<String,Object>of("a",1, "b",2, "c",3, "d",4);
        for (int i = 0; i < 3; i++) require(first.parse(JavaOps.INSTANCE, java).getOrThrow().equals(expected));
        require(Stats.OTHER_OPS.count() == 3 && Stats.MERGED.count() == 0 && Stats.LINKED.count() == 0);
        require(first.parse(JsonOps.INSTANCE, json).getOrThrow().equals(expected));
        require(Stats.COLD.count() == 1 && Stats.EXECUTED.count() == 0);
        require(first.parse(JsonOps.INSTANCE, json).getOrThrow().equals(expected));
        require(Stats.EXECUTED.count() == 1 && Stats.LINKED.count() == 1);
        for (int i = 0; i < 10; i++) require(second.parse(JsonOps.INSTANCE, json).getOrThrow().equals(expected));
        require(Stats.BUDGET.count() == 1 && Stats.EXECUTED.count() == 1 && Stats.MERGED.count() == 12);
        require(first.parse(JavaOps.INSTANCE, java).getOrThrow().equals(expected));
        require(Stats.EXECUTED.count() == 1 && Stats.OTHER_OPS.count() == 4);
        require(first.parse(JsonOps.INSTANCE, json).getOrThrow().equals(expected));
        require(Stats.EXECUTED.count() == 2 && Stats.LINKED.count() == 1);
        var fn = DataResult.success((Function4<Integer,Integer,Integer,Integer,Box>) Box::new, Lifecycle.stable());
        var a = DataResult.success(1, Lifecycle.deprecated(7));
        var b = DataResult.success(2, Lifecycle.stable());
        var c = DataResult.success(3, Lifecycle.deprecated(3));
        var d = DataResult.success(4, Lifecycle.stable());
        var good = Merge.combine(DataResult.instance(), fn, a, b, c, d, JsonOps.INSTANCE);
        require(good.getOrThrow().equals(expected) && good.lifecycle() == c.lifecycle());
        // Null inside a Success is invalid for Optional.of. Verify the original exception path
        // is used with the exact existing objects, without calling the constructor.
        var bad = new DataResult.Success<Integer>(null, Lifecycle.stable());
        long before = Stats.ORIGINAL_COMBINE.count();
        try {
            Merge.combine(DataResult.instance(), fn, a, bad, c, d, JsonOps.INSTANCE);
            throw new AssertionError("invalid input accepted");
        } catch (NullPointerException expectedException) {
            require(Stats.ORIGINAL_COMBINE.count() == before + 1 && Stats.NON_PLAIN.count() == 1);
        }
        long recognized = Stats.RECOGNIZED.count(), rejected = Stats.NOT_ROOT.count();
        require(twoRoots(false).parse(JsonOps.INSTANCE, json).getOrThrow().equals(expected));
        require(twoRoots(true).parse(JsonOps.INSTANCE, json).getOrThrow().equals(new Box(2,1,4,3)));
        require(Stats.RECOGNIZED.count() == recognized + 2 && Stats.NOT_ROOT.count() == rejected + 2);
        System.out.println("Boundary checks passed " + Stats.summary());
    }
}
