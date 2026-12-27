package dev.fastdfu;

import com.mojang.datafixers.Products.P4;
import com.mojang.datafixers.kinds.App;
import com.mojang.datafixers.kinds.Applicative;
import com.mojang.datafixers.kinds.K1;
import com.mojang.datafixers.util.Function4;
import com.mojang.serialization.*;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.mojang.serialization.codecs.RecordCodecBuilder.Instance;
import com.mojang.serialization.codecs.RecordCodecBuilder.Mu;

import java.util.IdentityHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

/** Narrow caller-side fallback for loaders where DFU itself cannot see the mod. */
public final class GameFactory {
    private static final ThreadLocal<GameFactory> CURRENT = new ThreadLocal<>();
    private final IdentityHashMap<Object, MapCodec<?>> fields = new IdentityHashMap<>();
    private Object instance, constructed, returned;
    private P4<?, ?, ?, ?, ?> group;
    private Function4<?, ?, ?, ?, ?> constructor;

    private GameFactory() {}

    public static <O> MapCodec<O> mapCodec(Function<Instance<O>, ? extends App<Mu<O>, O>> factory) {
        if (!Options.MERGE && !Options.PLAN) return RecordCodecBuilder.mapCodec(factory);
        var parent = CURRENT.get();
        var scope = new GameFactory();
        CURRENT.set(scope);
        try {
            Stats.FACTORY.hit();
            MapCodec<O> original = RecordCodecBuilder.mapCodec(instance -> {
                scope.instance = instance;
                App<Mu<O>, O> result = factory.apply(instance);
                scope.returned = result;
                return result;
            });
            return scope.finish(original, factory);
        } finally {
            if (parent == null) CURRENT.remove();
            else CURRENT.set(parent);
        }
    }

    public static <O, A> RecordCodecBuilder<O, A> forGetter(MapCodec<A> codec, Function<O, A> getter) {
        var node = codec.forGetter(getter);
        var scope = CURRENT.get();
        if (scope != null) scope.fields.put(node, codec);
        return node;
    }

    public static <F extends K1, A, B, C, D, O> App<F, O> apply(
            P4<F, A, B, C, D> group, Applicative<F, ?> instance, Function4<A, B, C, D, O> fn) {
        App<F, O> result = group.apply(instance, fn);
        Stats.FOUR.hit();
        var scope = CURRENT.get();
        if (scope != null && scope.instance == instance && Merge.knownFunction(fn)) {
            scope.group = group;
            scope.constructor = fn;
            scope.constructed = result;
        }
        return result;
    }

    private <O> MapCodec<O> finish(MapCodec<O> original, Object factory) {
        if (group == null || fields.size() != 4) {
            Stats.UNSUPPORTED.hit();
            return original;
        }
        if (constructed != returned) {
            Stats.NOT_ROOT.hit();
            return original;
        }
        // Removing each identity also rejects duplicated or substituted child nodes.
        var a = fields.remove(group.t1());
        var b = fields.remove(group.t2());
        var c = fields.remove(group.t3());
        var d = fields.remove(group.t4());
        if (a == null || b == null || c == null || d == null) {
            Stats.UNSUPPORTED.hit();
            return original;
        }
        String origin = Options.DIAGNOSTICS ? factory.getClass().getNestHost().getName() : "";
        DecodePlan plan = new DecodePlan(original, Decoder.unit(constructor), a, b, c, d, origin);
        Stats.RECOGNIZED.hit();
        if (Options.DIAGNOSTICS) System.err.println("[fastdfucodecs] recognized game factory " + origin);
        return new Planned<>(original, plan);
    }

    /** The game's original validate call still wraps this private, intermediate map codec. */
    private static final class Planned<O> extends MapCodec<O> {
        private final MapCodec<O> original;
        private final DecodePlan plan;

        Planned(MapCodec<O> original, DecodePlan plan) {
            this.original = original;
            this.plan = plan;
        }

        @Override @SuppressWarnings("unchecked")
        public <T> DataResult<O> decode(DynamicOps<T> ops, MapLike<T> input) {
            DataResult<?> result = Options.PLAN ? plan.attempt(ops, input) : plan.combineOnly(ops, input);
            return result != null ? (DataResult<O>) result : original.decode(ops, input);
        }

        @Override public <T> Stream<T> keys(DynamicOps<T> ops) { return original.keys(ops); }
        @Override public <T> KeyCompressor<T> compressor(DynamicOps<T> ops) { return original.compressor(ops); }
        @Override public <T> RecordBuilder<T> encode(O value, DynamicOps<T> ops, RecordBuilder<T> prefix) {
            return original.encode(value, ops, prefix);
        }
        @Override public String toString() { return original.toString(); }
    }
}
