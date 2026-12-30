package dev.fastdfu;

import java.util.AbstractList;
import java.util.HashMap;
import java.util.List;

/** A short-lived table owned by exactly one ModernFix ModelLocationBuilder. */
public final class ModelVariants {
    private static final int MAX_SCHEMAS = 2048;
    private int remainingSlots = 262144;
    // Count UTF-16 code units independently of the VM's String encoding.
    // The table stays local to this builder and its current reload.
    private int remainingChars = 16 * 1024 * 1024;
    private final HashMap<List<List<String>>, String[]> variants = new HashMap<>();

    // Each axis is ModernFix's immutable list of lowercase "name=value" pairs. Its order
    // matters. In particular, two properties having the same name need not have the same
    // options. The model ID and output collection never enter the cache.
    public List<String> rows(List<List<String>> product, List<List<String>> axes, StringBuilder builder) {
        String[] cached = null;
        int size = product.size();
        if (size > 0 && size <= 16384 && axes.size() <= 32) {
            cached = variants.get(axes);
            if (cached == null && size <= remainingSlots && variants.size() < MAX_SCHEMAS && remainingChars > 0) {
                cached = new String[size];
                variants.put(List.copyOf(axes), cached);
                remainingSlots -= size;
            }
        }
        return new Rows(product, cached, builder);
    }

    // Render on demand in exactly Guava's cartesianProduct order. Interrupting Set.add
    // can leave empty slots, which are filled individually on a later visit.
    private final class Rows extends AbstractList<String> {
        private final List<List<String>> product;
        private final String[] cached;
        private final StringBuilder builder;

        Rows(List<List<String>> product, String[] cached, StringBuilder builder) {
            this.product = product;
            this.cached = cached;
            this.builder = builder;
        }

        @Override public int size() { return product.size(); }

        @Override public String get(int index) {
            if (cached != null && cached[index] != null) {
                Stats.MODEL_REUSE.hit();
                return cached[index];
            }
            builder.setLength(0);
            List<String> row = product.get(index);
            int width = row.size();
            for (int i = 0; i < width; i++) {
                if (i > 0) builder.append(',');
                builder.append(row.get(i));
            }
            String variant = builder.toString();
            if (cached != null && variant.length() <= remainingChars) {
                cached[index] = variant;
                remainingChars -= variant.length();
            }
            Stats.MODEL_BUILD.hit();
            return variant;
        }
    }
}
