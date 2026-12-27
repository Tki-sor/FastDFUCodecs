package dev.fastdfu;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapDecoder;
import java.util.IdentityHashMap;
import java.util.function.Function;

/** Tracks identities only within a single execution of create/mapCodec's function. */
public final class Capture {
    private static final ThreadLocal<Capture> CURRENT = new ThreadLocal<>();
    private static final Object VERIFIED_POINT = new Object();
    // Four field codecs, four getter nodes, one point and one root. Unrelated factories
    // never allocate a table. Large or multi-root builders retain identity lookup.
    private Object[] entries;
    private int used;
    private IdentityHashMap<Object, Object> large;
    private int roots;
    private final Object factory;

    private Capture(Object factory) { this.factory = factory; }

    private void put(Object key, Object value) {
        if (large == null) {
            if (entries == null) entries = new Object[20];
            if (used < entries.length) {
                entries[used++] = key;
                entries[used++] = value;
                return;
            }
            large = new IdentityHashMap<>();
            for (int i = 0; i < used; i += 2) large.put(entries[i], entries[i + 1]);
            entries = null;
        }
        large.put(key, value);
    }

    private Object get(Object key) {
        if (large != null) return large.get(key);
        for (int i = used - 2; i >= 0; i -= 2) {
            if (entries[i] == key) return entries[i + 1];
        }
        return null;
    }

    public static Object apply(Function<Object, Object> factory, Object instance) {
        Capture parent = CURRENT.get();
        Capture scope = new Capture(factory);
        CURRENT.set(scope);
        Stats.FACTORY.hit();
        try {
            Object root = factory.apply(instance);
            if (scope.roots != 0 && scope.get(root) instanceof DecodePlan plan) {
                Stats.NOT_ROOT.add(scope.roots - 1);
                Stats.RECOGNIZED.hit();
                if (Options.DIAGNOSTICS && Stats.RECOGNIZED.count() <= 16)
                    System.err.println("[fastdfucodecs] recognized " + plan.origin());
                plan.install();
            } else {
                Stats.NOT_ROOT.add(scope.roots);
            }
            return root;
        } finally {
            if (parent == null) CURRENT.remove();
            else CURRENT.set(parent);
        }
    }

    public static void field(MapCodec<?> field, Codec<?> codec) {
        Capture scope = CURRENT.get();
        if (scope != null && (codec == Codec.INT || codec == Codec.STRING || codec == Codec.BOOL
                || codec == Codec.FLOAT || codec == Codec.DOUBLE || codec == Codec.LONG
                || codec == Codec.BYTE || codec == Codec.SHORT)) {
            scope.put(field, field);
        }
    }

    public static void of(Object node, MapCodec<?> field) {
        Capture scope = CURRENT.get();
        if (scope != null && field != null && scope.get(field) == field) scope.put(node, field);
    }

    public static void point(Object node, Object fn) {
        Capture scope = CURRENT.get();
        if (scope != null && Merge.knownFunction(fn)) scope.put(node, VERIFIED_POINT);
    }

    public static void ap4(Object root, MapDecoder<?> original, Object fn, MapDecoder<?> unit,
                           Object a, Object b, Object c, Object d) {
        Stats.FOUR.hit();
        Capture s = CURRENT.get();
        if (s == null || !(original instanceof PlanTarget) || s.get(fn) != VERIFIED_POINT
                || !(s.get(a) instanceof MapCodec<?> first) || !(s.get(b) instanceof MapCodec<?> second)
                || !(s.get(c) instanceof MapCodec<?> third) || !(s.get(d) instanceof MapCodec<?> fourth)) {
            Stats.UNSUPPORTED.hit();
            return;
        }
        s.put(root, new DecodePlan(original, unit, first, second, third, fourth,
                Options.DIAGNOSTICS ? s.factory.getClass().getNestHost().getName() : ""));
        s.roots++;
    }
}
