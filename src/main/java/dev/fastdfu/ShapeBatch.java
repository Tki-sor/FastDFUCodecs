package dev.fastdfu;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.*;

/**
 * Scope is one verified generation loop. Only the ordered identities of inputs from the
 * same local arrays can hit. The block's map is still built in the original state order.
 */
public final class ShapeBatch implements Iterator<Object> {
    private final Iterator<?> source;
    private final List<?>[] keys = new List<?>[4];
    private final Object[] values = new Object[4];
    private int size;
    private MethodHandle copy;
    private boolean disabled;

    private ShapeBatch(Iterator<?> source) { this.source = source; }
    public static Iterator<?> wrap(Iterator<?> source) { return new ShapeBatch(source); }
    @Override public boolean hasNext() { return source.hasNext(); }
    @Override public Object next() { return source.next(); }

    private static boolean matches(List<?> a, List<?> b) {
        if (a.size() != b.size()) return false;
        for (int i=0; i<a.size(); i++) if (a.get(i) != b.get(i)) return false;
        return true;
    }

    private Object copyGrid(Object shape) throws Throwable {
        try {
            if (copy == null) {
                Class<?> grid = Class.forName("net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape",
                        false, shape.getClass().getClassLoader());
                copy = MethodHandles.lookup().findStatic(grid, "fastdfu$copyGrid",
                        MethodType.methodType(Object.class, Object.class));
            }
            return copy.invokeExact(shape);
        } catch (ReflectiveOperationException | LinkageError | SecurityException unavailable) {
            disabled = true;
            return null;
        }
    }

    public static Object combine(Collection<?> parts, Iterator<?> iter, MethodHandle original) throws Throwable {
        ShapeBatch batch = (ShapeBatch) iter;
        if (batch.disabled || !(parts instanceof ArrayList<?> list)) return original.invoke(parts);
        for (int i=0; i<batch.size; i++) {
            if (!matches(list, batch.keys[i])) continue;
            Object fresh = batch.copyGrid(batch.values[i]);
            if (fresh == null) break;
            Stats.MERRY_COPY.hit();
            return fresh;
        }
        Object result = original.invoke(parts);
        Stats.MERRY_BUILD.hit();
        if (!batch.disabled && batch.size < batch.keys.length && result != null) {
            // Never publish the prototype. Keep a detached copy for later states.
            Object saved = batch.copyGrid(result);
            if (saved != null) {
                batch.keys[batch.size] = list;
                batch.values[batch.size++] = saved;
            }
        }
        return result;
    }
}
