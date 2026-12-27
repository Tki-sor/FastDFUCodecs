package dev.fastdfu;

import com.mojang.serialization.*;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.WrongMethodTypeException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLong;

/** Immutable decoder bindings, with a separate per-instance publication gate. */
public record DecodePlan(MapDecoder<?> original, MapDecoder<?> fn, MapDecoder<?> a, MapDecoder<?> b,
                         MapDecoder<?> c, MapDecoder<?> d, String origin, Gate gate) {
    private static final AtomicInteger LINKS = new AtomicInteger();
    private static final AtomicLong NANOS = new AtomicLong();

    static final class Gate {
        static final AtomicIntegerFieldUpdater<Gate> WARMUP =
                AtomicIntegerFieldUpdater.newUpdater(Gate.class, "warmup");
        volatile int warmup;
        volatile Runner runner;
    }

    private interface Runner {
        DataResult<?> run(DynamicOps<?> ops, MapLike<?> input) throws Throwable;
    }

    DecodePlan(MapDecoder<?> original, MapDecoder<?> fn, MapDecoder<?> a, MapDecoder<?> b,
               MapDecoder<?> c, MapDecoder<?> d, String origin) {
        this(original, fn, a, b, c, d, origin, new Gate());
    }

    void install() { ((PlanTarget) original).fastdfu$install(this); }

    /** null directs the injected prologue to fall through into the untouched decoder body. */
    public DataResult<?> attempt(DynamicOps<?> ops, MapLike<?> input) {
        if (!Merge.supported(ops)) {
            Stats.OTHER_OPS.hit();
            if (Options.DIAGNOSTICS && Stats.OTHER_OPS.count() == 1 && ops != null) {
                System.err.println("[fastdfucodecs] unsupported ops " + ops.getClass().getName() + " factory=" + origin);
            }
            return null;
        }
        Runner current = gate.runner;
        if (current == null) {
            int n = gate.warmup;
            if (n < 0 || !Gate.WARMUP.compareAndSet(gate, n, n == Options.THRESHOLD - 1 ? -1 : n + 1)
                    || n != Options.THRESHOLD - 1) {
                Stats.COLD.hit();
                return null;
            }
            current = link();
            if (current == null) return null;
            gate.runner = current;
            if (Options.DIAGNOSTICS) System.err.println("[fastdfucodecs] hot " + origin);
        }
        Stats.EXECUTED.hit();
        try {
            return current.run(ops, input);
        } catch (Throwable thrown) {
            // invokeExact has a checked Throwable signature. Preserve the identical throwable,
            // including a sneaky checked exception from a codec. This is never a fallback.
            throw DecodePlan.<RuntimeException>propagate(thrown);
        }
    }

    @SuppressWarnings("unchecked")
    private static <X extends Throwable> RuntimeException propagate(Throwable thrown) throws X {
        throw (X) thrown;
    }

    DataResult<?> combineOnly(DynamicOps<?> ops, MapLike<?> input) {
        return Merge.supported(ops) ? fixed(ops, input) : null;
    }

    private Runner link() {
        if (NANOS.get() >= Options.MAX_NANOS || LINKS.getAndIncrement() >= Options.MAX_LINKS) {
            Stats.BUDGET.hit();
            return null;
        }
        long start = System.nanoTime();
        try {
            Runner result;
            if (Options.HANDLES) {
                MethodHandle base = template;
                if (base == null) base = createTemplate();
                MethodHandle handle = base.bindTo(this);
                result = (ops, input) -> (DataResult<?>) handle.invokeExact(ops, input);
            } else {
                result = this::fixed;
            }
            Stats.LINKED.hit();
            return result;
        } catch (ReflectiveOperationException | WrongMethodTypeException | IllegalArgumentException | SecurityException ex) {
            Stats.LINK_FAILED.hit();
            if (Options.STRICT) throw new IllegalStateException("Cannot link verified ap4 plan", ex);
            if (Options.DIAGNOSTICS) System.err.println("[fastdfucodecs] link rejected " + ex);
            return null;
        } finally {
            long elapsed = System.nanoTime() - start;
            NANOS.addAndGet(elapsed);
            Stats.LINK_NANOS.add(elapsed);
        }
    }

    @SuppressWarnings({"unchecked","rawtypes"})
    private DataResult<?> fixed(DynamicOps ops, MapLike input) {
        return Merge.combineSupported(DataResult.instance(), fn.decode(ops, input), a.decode(ops, input),
                b.decode(ops, input), c.decode(ops, input), d.decode(ops, input));
    }

    // The immutable receiver already contains all five ordered decoders. Binding it once
    // avoids generating a series of high-arity collector and permutation adapters at startup.
    // Only the unbound template is shared. Each bound handle stays with its own gate.
    private static volatile MethodHandle template;

    private static synchronized MethodHandle createTemplate() throws ReflectiveOperationException {
        if (template == null) {
            var type = MethodType.methodType(DataResult.class, DynamicOps.class, MapLike.class);
            template = MethodHandles.lookup().findVirtual(DecodePlan.class, "fixed", type);
        }
        return template;
    }
}
