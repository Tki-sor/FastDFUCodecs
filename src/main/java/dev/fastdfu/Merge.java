package dev.fastdfu;

import com.mojang.datafixers.util.Function4;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DataResult.Success;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;

/** Takes already-evaluated results. No decoder, builder, or input can be invoked again here. */
public final class Merge {
    private Merge() {}

    private static final ClassValue<Boolean> DEFAULT_CURRY = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            if (!type.isHidden() || !type.isSynthetic()) return false;
            try {
                return type.getMethod("curry2").getDeclaringClass() == Function4.class;
            } catch (NoSuchMethodException | SecurityException | LinkageError unavailable) {
                return false;
            }
        }
    };

    static boolean knownFunction(Object function) {
        return function instanceof Function4 && DEFAULT_CURRY.get(function.getClass());
    }

    // Mojang names for NeoForge and unobfuscated releases, intermediary names for Fabric 1.21.1.
    // Check the defining loader as well. No game classes are loaded from the bootstrap plugin.
    private static final ClassValue<Boolean> GAME_OPS = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            if (type.getClassLoader() != Merge.class.getClassLoader()) return false;
            return switch (type.getName()) {
                case "net.minecraft.nbt.NbtOps", "net.minecraft.resources.RegistryOps",
                     "net.neoforged.neoforge.common.conditions.ConditionalOps",
                     "net.minecraft.class_2509", "net.minecraft.class_6903" -> true;
                default -> false;
            };
        }
    };

    static boolean supported(DynamicOps<?> ops) {
        return ops == JsonOps.INSTANCE || ops == JsonOps.COMPRESSED || (ops != null && GAME_OPS.get(ops.getClass()));
    }

    private static boolean plain(DataResult<?> r) {
        if (!(r instanceof Success<?> s) || s.value() == null) return false;
        Lifecycle l = s.lifecycle();
        return l == Lifecycle.stable() || l == Lifecycle.experimental() || l instanceof Lifecycle.Deprecated;
    }

    public static <A,B,C,D,R> DataResult<R> combine(DataResult.Instance instance,
            DataResult<Function4<A,B,C,D,R>> f, DataResult<A> a, DataResult<B> b,
            DataResult<C> c, DataResult<D> d, DynamicOps<?> ops) {
        if (Options.MERGE && supported(ops)) return combineSupported(instance, f, a, b, c, d);
        Stats.ORIGINAL_COMBINE.hit();
        return DataResult.unbox(instance.ap4(f, a, b, c, d));
    }

    // Plans validate the operation set before evaluating any child decoder.
    static <A,B,C,D,R> DataResult<R> combineSupported(DataResult.Instance instance,
            DataResult<Function4<A,B,C,D,R>> f, DataResult<A> a, DataResult<B> b,
            DataResult<C> c, DataResult<D> d) {
        if (Options.MERGE) {
            if (!plain(f) || !plain(a) || !plain(b) || !plain(c) || !plain(d)) {
                Stats.NON_PLAIN.hit();
            } else if (!knownFunction(((Success<?>) f).value())) {
                Stats.CUSTOM_FUNCTION.hit();
            } else {
                Stats.MERGED.hit();
                // Success.map preserves the lifecycle. Each ap2 evaluates apply before both adds.
                var tail = ((Success<Function4<A,B,C,D,R>>) f).value().curry2()
                        .apply(((Success<A>) a).value(), ((Success<B>) b).value());
                Lifecycle left = f.lifecycle().add(a.lifecycle()).add(b.lifecycle());
                R result = tail.apply(((Success<C>) c).value(), ((Success<D>) d).value());
                return new Success<>(result, left.add(c.lifecycle()).add(d.lifecycle()));
            }
        }
        Stats.ORIGINAL_COMBINE.hit();
        return DataResult.unbox(instance.ap4(f, a, b, c, d));
    }
}
